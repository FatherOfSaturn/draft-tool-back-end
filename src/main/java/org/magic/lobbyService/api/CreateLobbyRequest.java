package org.magic.lobbyService.api;

import java.util.Map;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonProperty;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for creating a new lobby.
 *
 * @param draftType       the draft format (e.g. "pyramid", "classic")
 * @param config          opaque configuration key-value pairs (contents vary by draft type)
 * @param hostAccountID   optional account ID of the lobby host; omitted for anonymous hosts
 * @param hostDisplayName optional display name of the host; defaults to "Anonymous Player"
 * @param minPlayers      optional override for the minimum number of players; defaults per draft type
 * @param maxPlayers      optional override for the maximum number of players; defaults per draft type
 * @param privateLobby    whether the lobby requires a passkey to join
 * @param passkey         join passkey, required when {@code privateLobby} is true
 */
public record CreateLobbyRequest(
    @JsonProperty("draftType") @NotBlank @Size(max = 30) String draftType,
    @JsonProperty("config") @NotNull @Size(max = 50) Map<String, Object> config,
    @JsonProperty("hostAccountID") @Size(max = 100) String hostAccountID,
    @JsonProperty("hostDisplayName")
    @Size(max = 50)
    @Pattern(regexp = "[^\\p{Cntrl}]*", message = "hostDisplayName must not contain control characters")
    String hostDisplayName,
    @JsonProperty("minPlayers") @Min(2) @Max(12) Integer minPlayers,
    @JsonProperty("maxPlayers") @Min(2) @Max(12) Integer maxPlayers,
    @JsonProperty("privateLobby") boolean privateLobby,
    @JsonProperty("passkey") @Size(max = 64) String passkey
) {

    public CreateLobbyRequest {
        Objects.requireNonNull(draftType, "draftType is required for CreateLobbyRequest");
        Objects.requireNonNull(config, "config is required for CreateLobbyRequest");
    }

    /** Convenience constructor for public lobbies without a passkey. */
    public CreateLobbyRequest(final String draftType, final Map<String, Object> config,
                              final String hostAccountID, final String hostDisplayName,
                              final Integer minPlayers, final Integer maxPlayers) {
        this(draftType, config, hostAccountID, hostDisplayName, minPlayers, maxPlayers, false, null);
    }
}
