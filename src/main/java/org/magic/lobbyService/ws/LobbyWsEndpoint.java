package org.magic.lobbyService.ws;

import java.time.Instant;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.magic.lobbyService.api.Lobby;
import org.magic.lobbyService.app.LobbyDbHandler;
import org.magic.lobbyService.app.LobbyService;

import io.quarkus.websockets.next.CloseReason;
import io.quarkus.websockets.next.OnClose;
import io.quarkus.websockets.next.OnOpen;
import io.quarkus.websockets.next.WebSocket;
import io.quarkus.websockets.next.WebSocketConnection;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;

/**
 * WebSocket endpoint that pushes lobby snapshots, updates, presence, and
 * closure events. REST remains the command surface; this endpoint is
 * read-only and authenticated by the ticket validated during the HTTP upgrade.
 */
@WebSocket(path = "/ws/lobby/{lobbyCode}", endpointId = LobbyWsUpgradeCheck.ENDPOINT_ID)
public class LobbyWsEndpoint {

    private static final Logger LOGGER = LogManager.getLogger(LobbyWsEndpoint.class);
    private static final int AUTH_FAILED_CODE = 4001;

    private final LobbyEventHub eventHub;
    private final LobbyDbHandler dbHandler;

    @Inject
    public LobbyWsEndpoint(final LobbyEventHub eventHub, final LobbyDbHandler dbHandler) {
        this.eventHub = eventHub;
        this.dbHandler = dbHandler;
    }

    /**
     * Registers the connection and returns the initial snapshot.
     *
     * @param connection the upgraded connection
     * @return the snapshot, or a null item when the connection is rejected
     */
    @OnOpen
    public Uni<LobbyEvent> open(final WebSocketConnection connection) {
        String lobbyCode = connection.pathParam("lobbyCode");
        LobbyWsTicket ticket = connection.userData().get(LobbyWsTicket.USER_DATA_KEY);
        if (ticket == null || !ticket.lobbyCode().equals(lobbyCode)) {
            return reject(connection, "Invalid lobby connection");
        }

        return dbHandler.findByCode(lobbyCode)
                .chain(lobby -> {
                    if (!playerPresent(lobby, ticket)) {
                        return Uni.createFrom().failure(
                                new IllegalStateException("Player is no longer in the lobby"));
                    }
                    return dbHandler.touchPlayer(lobbyCode, ticket.playerToken(), Instant.now())
                            .replaceWith(lobby);
                })
                .map(lobby -> {
                    eventHub.register(lobbyCode, connection, ticket);
                    Integer hostSlotIndex = LobbyService.hostSlotIndex(lobby);
                    eventHub.broadcastPresence(lobbyCode, hostSlotIndex, connection.id());
                    return eventHub.snapshot(lobbyCode, lobby, hostSlotIndex);
                })
                .onFailure().recoverWithUni(error -> {
                    LOGGER.debug("Closing lobby {} connection after open failure: {}",
                            lobbyCode, error.getMessage());
                    return reject(connection, "Unable to open lobby connection");
                });
    }

    /**
     * Removes the connection and notifies remaining clients of the changed
     * presence set.
     *
     * @param connection the closed connection
     */
    @OnClose
    public void close(final WebSocketConnection connection) {
        String lobbyCode = connection.pathParam("lobbyCode");
        if (lobbyCode != null && eventHub.unregister(lobbyCode, connection.id())) {
            eventHub.broadcastPresence(lobbyCode, null, null);
        }
    }

    private static boolean playerPresent(final Lobby lobby, final LobbyWsTicket ticket) {
        return lobby.getPlayers().stream()
                .anyMatch(player -> ticket.playerToken().equals(player.getPlayerToken()));
    }

    private Uni<LobbyEvent> reject(final WebSocketConnection connection, final String message) {
        LobbyEvent error = new LobbyEvent(
                LobbyEvent.ERROR,
                connection.pathParam("lobbyCode"),
                0,
                null,
                List.of(),
                null,
                Instant.now(),
                message);
        return connection.sendText(error)
                .chain(() -> connection.close(new CloseReason(AUTH_FAILED_CODE, message)))
                .onFailure().recoverWithUni(ignored -> Uni.createFrom().voidItem())
                .chain(() -> Uni.createFrom().<LobbyEvent>nullItem());
    }
}
