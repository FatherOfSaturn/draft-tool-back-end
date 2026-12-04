package org.magic.lobbyService.ws;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.magic.lobbyService.api.Lobby;
import org.magic.lobbyService.app.LobbyDbHandler;

import io.quarkus.scheduler.Scheduled;
import io.quarkus.websockets.next.CloseReason;
import io.quarkus.websockets.next.WebSocketConnection;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * In-process registry of lobby WebSocket connections and the single publisher
 * for lobby realtime events.
 *
 * <p>This is deliberately process-local: the deployment runs one backend. If
 * the service is ever scaled horizontally, this hub needs a shared bus (for
 * example Redis pub/sub or MongoDB change streams) so events reach clients on
 * other instances.</p>
 */
@ApplicationScoped
public class LobbyEventHub {

    private static final Logger LOGGER = LogManager.getLogger(LobbyEventHub.class);
    private static final int LOBBY_CLOSED_CODE = 4004;
    private static final int PLAYER_REMOVED_CODE = 4003;

    private final Map<String, Room> rooms = new ConcurrentHashMap<>();
    private final LobbyDbHandler dbHandler;

    @Inject
    public LobbyEventHub(final LobbyDbHandler dbHandler) {
        this.dbHandler = dbHandler;
    }

    /**
     * Adds a validated connection to a lobby room.
     *
     * @param lobbyCode  the lobby
     * @param connection the WebSocket connection
     * @param ticket     the validated player identity
     */
    public void register(final String lobbyCode, final WebSocketConnection connection, final LobbyWsTicket ticket) {
        rooms.computeIfAbsent(lobbyCode, code -> new Room())
                .connections.put(connection.id(), new ConnectionState(connection, ticket));
    }

    /**
     * Removes a connection from its room.
     *
     * @param lobbyCode    the lobby
     * @param connectionId the WebSocket connection id
     * @return {@code true} when a connection was removed
     */
    public boolean unregister(final String lobbyCode, final String connectionId) {
        AtomicBoolean removed = new AtomicBoolean(false);
        rooms.computeIfPresent(lobbyCode, (code, room) -> {
            if (room.connections.remove(connectionId) != null) {
                removed.set(true);
            }
            return room.connections.isEmpty() ? null : room;
        });
        return removed.get();
    }

    /**
     * @param lobbyCode the lobby
     * @return sorted slot indexes with at least one live connection
     */
    public List<Integer> onlineSlots(final String lobbyCode) {
        Room room = rooms.get(lobbyCode);
        return room == null ? List.of() : slots(room);
    }

    private static List<Integer> slots(final Room room) {
        return room.connections.values().stream()
                .map(state -> state.ticket().slotIndex())
                .distinct()
                .sorted(Comparator.naturalOrder())
                .toList();
    }

    /**
     * Builds the initial snapshot for a newly connected client.
     *
     * @param lobbyCode     the lobby
     * @param lobby         the current lobby state
     * @param hostSlotIndex the current host slot, or {@code null}
     * @return the snapshot event
     */
    public LobbyEvent snapshot(final String lobbyCode, final Lobby lobby, final Integer hostSlotIndex) {
        return event(room(lobbyCode), LobbyEvent.SNAPSHOT, lobbyCode, lobby, hostSlotIndex, null);
    }

    /**
     * Pushes a full lobby state change to every connected client.
     *
     * @param lobby         the updated lobby
     * @param hostSlotIndex the current host slot, or {@code null}
     */
    public void broadcastUpdated(final Lobby lobby, final Integer hostSlotIndex) {
        if (lobby == null) {
            return;
        }
        Room room = rooms.get(lobby.getLobbyCode());
        if (room == null) {
            return;
        }
        broadcast(room, event(room, LobbyEvent.UPDATED, lobby.getLobbyCode(), lobby, hostSlotIndex, null), null);
    }

    /**
     * Pushes a presence-only change to connected clients.
     *
     * @param lobbyCode            the lobby
     * @param hostSlotIndex        the current host slot, or {@code null}
     * @param excludedConnectionId connection to omit, or {@code null}
     */
    public void broadcastPresence(final String lobbyCode, final Integer hostSlotIndex,
                                  final String excludedConnectionId) {
        Room room = rooms.get(lobbyCode);
        if (room == null) {
            return;
        }
        broadcast(room, event(room, LobbyEvent.PRESENCE, lobbyCode, null, hostSlotIndex, null),
                excludedConnectionId);
    }

    /**
     * Closes every connection belonging to a player who was removed from the
     * lobby (left, kicked, or cleaned up as stale). Remaining clients receive a
     * presence update.
     *
     * @param lobbyCode   the lobby
     * @param playerToken the removed player's token
     * @param message     close detail for the removed player
     */
    public void disconnectPlayer(final String lobbyCode, final String playerToken, final String message) {
        Room room = rooms.get(lobbyCode);
        if (room == null || playerToken == null) {
            return;
        }

        List<ConnectionState> removed = new ArrayList<>();
        room.connections.entrySet().removeIf(entry -> {
            if (playerToken.equals(entry.getValue().ticket().playerToken())) {
                removed.add(entry.getValue());
                return true;
            }
            return false;
        });
        if (removed.isEmpty()) {
            return;
        }
        if (room.connections.isEmpty()) {
            rooms.remove(lobbyCode, room);
        }

        LobbyEvent removedEvent = event(room, LobbyEvent.REMOVED, lobbyCode, null, null, message);
        for (ConnectionState state : removed) {
            WebSocketConnection connection = state.connection();
            if (!connection.isOpen()) {
                continue;
            }
            connection.sendText(removedEvent)
                    .chain(() -> connection.close(new CloseReason(PLAYER_REMOVED_CODE, message)))
                    .subscribe().with(ignored -> {
                    }, error -> LOGGER.debug("Failed to close removed player's lobby connection: {}",
                            error.getMessage()));
        }

        if (!room.connections.isEmpty()) {
            broadcast(room, event(room, LobbyEvent.PRESENCE, lobbyCode, null, null, null), null);
        }
    }

    /**
     * Sends a final event and closes every connection in a deleted lobby.
     *
     * @param lobbyCode the lobby that no longer exists
     * @param message   close detail for clients
     */
    public void broadcastClosed(final String lobbyCode, final String message) {
        Room room = rooms.remove(lobbyCode);
        if (room == null) {
            return;
        }
        LobbyEvent event = event(room, LobbyEvent.CLOSED, lobbyCode, null, null, message);
        for (ConnectionState state : List.copyOf(room.connections.values())) {
            WebSocketConnection connection = state.connection();
            if (!connection.isOpen()) {
                continue;
            }
            connection.sendText(event)
                    .chain(() -> connection.close(new CloseReason(LOBBY_CLOSED_CODE, message)))
                    .subscribe().with(ignored -> {
                    }, error -> LOGGER.debug("Failed to close lobby {} connection: {}",
                            lobbyCode, error.getMessage()));
        }
    }

    /**
     * Keeps persisted player heartbeats fresh while connections stay open. The
     * existing stale-player cleanup can therefore keep using {@code lastPollAt}
     * without the frontend polling.
     */
    @Scheduled(every = "PT20S")
    Uni<Void> touchOnlinePlayers() {
        Instant now = Instant.now();
        Map<String, Touch> unique = new LinkedHashMap<>();
        rooms.forEach((lobbyCode, room) -> room.connections.values().forEach(state -> {
            String playerToken = state.ticket().playerToken();
            unique.putIfAbsent(lobbyCode + '\u0000' + playerToken, new Touch(lobbyCode, playerToken));
        }));

        List<Touch> touches = new ArrayList<>(unique.values());
        return touchSequentially(touches, 0, now);
    }

    private Uni<Void> touchSequentially(final List<Touch> touches, final int index, final Instant now) {
        if (index >= touches.size()) {
            return Uni.createFrom().voidItem();
        }
        Touch touch = touches.get(index);
        return dbHandler.touchPlayer(touch.lobbyCode(), touch.playerToken(), now)
                .onFailure().recoverWithUni(error -> {
                    LOGGER.debug("Heartbeat write failed for lobby {}: {}",
                            touch.lobbyCode(), error.getMessage());
                    return Uni.createFrom().voidItem();
                })
                .chain(() -> touchSequentially(touches, index + 1, now));
    }

    private Room room(final String lobbyCode) {
        return rooms.computeIfAbsent(lobbyCode, code -> new Room());
    }

    private LobbyEvent event(final Room room, final String type, final String lobbyCode,
                             final Lobby lobby, final Integer hostSlotIndex, final String message) {
        return new LobbyEvent(
                type,
                lobbyCode,
                room.revision.incrementAndGet(),
                hostSlotIndex,
                slots(room),
                lobby,
                Instant.now(),
                message);
    }

    private void broadcast(final Room room, final LobbyEvent event, final String excludedConnectionId) {
        for (ConnectionState state : List.copyOf(room.connections.values())) {
            WebSocketConnection connection = state.connection();
            if (!connection.isOpen() || connection.id().equals(excludedConnectionId)) {
                continue;
            }
            connection.sendText(event).subscribe().with(ignored -> {
            }, error -> LOGGER.debug("Failed to send {} to {}: {}",
                    event.type(), connection.id(), error.getMessage()));
        }
    }

    private static final class Room {
        private final AtomicLong revision = new AtomicLong();
        private final Map<String, ConnectionState> connections = new ConcurrentHashMap<>();
    }

    private record ConnectionState(WebSocketConnection connection, LobbyWsTicket ticket) {
    }

    private record Touch(String lobbyCode, String playerToken) {
    }
}
