package org.magic.lobbyService.ws;

import java.time.Instant;

import io.quarkus.websockets.next.UserData;

/**
 * A validated lobby WebSocket identity, attached to a connection's user data
 * by {@link LobbyWsUpgradeCheck} and read by {@link LobbyWsEndpoint}.
 *
 * <p>The player token is never sent back to the client; it is only retained
 * server-side for targeted heartbeat writes.</p>
 *
 * @param lobbyCode    the lobby this connection belongs to
 * @param playerToken  the player's lobby token
 * @param slotIndex    the player's stable slot index
 * @param expiresAt    the ticket expiry that authorized the connection
 */
public record LobbyWsTicket(
        String lobbyCode,
        String playerToken,
        int slotIndex,
        Instant expiresAt) {

    /** Connection user-data key for the validated lobby identity. */
    public static final UserData.TypedKey<LobbyWsTicket> USER_DATA_KEY =
            new UserData.TypedKey<>("lobbyWsTicket");
}
