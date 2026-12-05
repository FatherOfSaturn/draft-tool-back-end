package org.magic.lobbyService.ws;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.magic.lobbyService.api.Lobby;
import org.magic.lobbyService.api.LobbyStatus;
import org.magic.lobbyService.api.LobbySummary;

import io.quarkus.websockets.next.WebSocketConnection;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * In-process registry for the public lobby-directory WebSocket and publisher
 * for directory changes.
 *
 * <p>The directory has one global room. As with {@link LobbyEventHub}, this is
 * process-local because the deployment runs a single backend; horizontal
 * scaling would require a shared event bus.</p>
 */
@ApplicationScoped
public class LobbyDirectoryHub {

    private static final Logger LOGGER = LogManager.getLogger(LobbyDirectoryHub.class);

    private final Map<String, WebSocketConnection> connections = new ConcurrentHashMap<>();
    private final AtomicLong revision = new AtomicLong();

    /** Registers a public directory connection. */
    public void register(final WebSocketConnection connection) {
        connections.put(connection.id(), connection);
    }

    /** Removes a public directory connection. */
    public boolean unregister(final String connectionId) {
        return connections.remove(connectionId) != null;
    }

    /** Builds the initial snapshot for a newly connected client. */
    public LobbyDirectoryEvent snapshot(final List<LobbySummary> lobbies) {
        return new LobbyDirectoryEvent(
                LobbyDirectoryEvent.SNAPSHOT,
                revision.incrementAndGet(),
                List.copyOf(lobbies),
                null,
                null,
                Instant.now());
    }

    /**
     * Publishes a waiting lobby's summary. Non-waiting or null lobbies are
     * treated as removals so a stale entry cannot remain in a client's cache.
     */
    public void upsert(final Lobby lobby) {
        if (lobby == null || lobby.getLobbyCode() == null) {
            return;
        }
        if (lobby.getStatus() != LobbyStatus.WAITING) {
            removed(lobby.getLobbyCode());
            return;
        }
        LobbySummary summary = LobbySummary.from(lobby);
        broadcast(new LobbyDirectoryEvent(
                LobbyDirectoryEvent.UPSERT,
                revision.incrementAndGet(),
                null,
                summary,
                null,
                Instant.now()));
    }

    /** Publishes removal of a lobby from the public directory. */
    public void removed(final String lobbyCode) {
        if (lobbyCode == null) {
            return;
        }
        broadcast(new LobbyDirectoryEvent(
                LobbyDirectoryEvent.REMOVED,
                revision.incrementAndGet(),
                null,
                null,
                lobbyCode,
                Instant.now()));
    }

    private void broadcast(final LobbyDirectoryEvent event) {
        if (connections.isEmpty()) {
            return;
        }
        for (WebSocketConnection connection : List.copyOf(connections.values())) {
            if (!connection.isOpen()) {
                connections.remove(connection.id(), connection);
                continue;
            }
            connection.sendText(event).subscribe().with(ignored -> {
            }, error -> LOGGER.debug("Failed to send {} to directory connection {}: {}",
                    event.type(), connection.id(), error.getMessage()));
        }
    }
}
