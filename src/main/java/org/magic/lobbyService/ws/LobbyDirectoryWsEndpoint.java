package org.magic.lobbyService.ws;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.magic.lobbyService.app.LobbyService;

import io.quarkus.websockets.next.CloseReason;
import io.quarkus.websockets.next.OnClose;
import io.quarkus.websockets.next.OnOpen;
import io.quarkus.websockets.next.WebSocket;
import io.quarkus.websockets.next.WebSocketConnection;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;

/**
 * Public read-only WebSocket that pushes the lobby directory as it changes.
 * Clients receive a snapshot on connect and then upsert/removal events. The
 * socket carries no private data and does not require a ticket.
 */
@WebSocket(path = "/ws/lobbies", endpointId = LobbyDirectoryWsUpgradeCheck.ENDPOINT_ID)
public class LobbyDirectoryWsEndpoint {

    private static final Logger LOGGER = LogManager.getLogger(LobbyDirectoryWsEndpoint.class);
    private static final int MAX_DIRECTORY_LOBBIES = 100;

    private final LobbyDirectoryHub directoryHub;
    private final LobbyService lobbyService;

    @Inject
    public LobbyDirectoryWsEndpoint(final LobbyDirectoryHub directoryHub, final LobbyService lobbyService) {
        this.directoryHub = directoryHub;
        this.lobbyService = lobbyService;
    }

    /**
     * Registers the connection and returns the current directory snapshot.
     *
     * @param connection the upgraded connection
     * @return the snapshot event
     */
    @OnOpen
    public Uni<LobbyDirectoryEvent> open(final WebSocketConnection connection) {
        directoryHub.register(connection);
        return lobbyService.listLobbies(null, false, MAX_DIRECTORY_LOBBIES)
                .map(directoryHub::snapshot)
                .onFailure().recoverWithUni(error -> {
                    LOGGER.debug("Closing lobby-directory connection after open failure: {}",
                            error.getMessage());
                    directoryHub.unregister(connection.id());
                    return connection.close(new CloseReason(1011, "Unable to open lobby directory"))
                            .onFailure().recoverWithUni(ignored -> Uni.createFrom().voidItem())
                            .chain(() -> Uni.createFrom().<LobbyDirectoryEvent>nullItem());
                });
    }

    /**
     * Removes the connection from the directory room.
     *
     * @param connection the closed connection
     */
    @OnClose
    public void close(final WebSocketConnection connection) {
        directoryHub.unregister(connection.id());
    }
}
