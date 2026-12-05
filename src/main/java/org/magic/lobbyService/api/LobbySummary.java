package org.magic.lobbyService.api;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * Lightweight public view of a waiting lobby used by the lobby browser and the
 * global lobby-directory WebSocket. It intentionally omits player tokens,
 * passkey material, and game configuration.
 *
 * @param lobbyCode          the lobby join code
 * @param draftType          the draft format
 * @param creatorDisplayName display name captured when the lobby was created
 * @param privateLobby       whether joining requires a passkey
 * @param currentPlayers     number of players currently in the lobby
 * @param minPlayers         minimum players required to start
 * @param maxPlayers         maximum player capacity
 * @param vacantSlots        remaining player slots
 * @param status             lobby status; the directory only lists WAITING lobbies
 * @param createdAt          creation timestamp; clients derive lobby age from this
 */
@JsonPropertyOrder({ "lobbyCode", "draftType", "creatorDisplayName", "privateLobby", "currentPlayers",
                     "minPlayers", "maxPlayers", "vacantSlots", "status", "createdAt" })
public record LobbySummary(
        @JsonProperty("lobbyCode") String lobbyCode,
        @JsonProperty("draftType") String draftType,
        @JsonProperty("creatorDisplayName") String creatorDisplayName,
        @JsonProperty("privateLobby") boolean privateLobby,
        @JsonProperty("currentPlayers") int currentPlayers,
        @JsonProperty("minPlayers") int minPlayers,
        @JsonProperty("maxPlayers") int maxPlayers,
        @JsonProperty("vacantSlots") int vacantSlots,
        @JsonProperty("status") LobbyStatus status,
        @JsonProperty("createdAt") Instant createdAt) {

    private static final String ANONYMOUS_PLAYER = "Anonymous Player";

    /** Builds a summary from a persisted lobby. */
    public static LobbySummary from(final Lobby lobby) {
        List<LobbyPlayer> players = lobby.getPlayers() == null ? List.of() : lobby.getPlayers();
        int currentPlayers = players.size();
        String creatorDisplayName = lobby.getCreatorDisplayName();
        if (creatorDisplayName == null || creatorDisplayName.isBlank()) {
            creatorDisplayName = players.stream()
                    .map(LobbyPlayer::getDisplayName)
                    .filter(name -> name != null && !name.isBlank())
                    .findFirst()
                    .orElse(ANONYMOUS_PLAYER);
        }
        return new LobbySummary(
                lobby.getLobbyCode(),
                lobby.getDraftType(),
                creatorDisplayName,
                lobby.isPrivateLobby(),
                currentPlayers,
                lobby.getMinPlayers(),
                lobby.getMaxPlayers(),
                Math.max(0, lobby.getMaxPlayers() - currentPlayers),
                lobby.getStatus(),
                lobby.getCreatedAt());
    }
}
