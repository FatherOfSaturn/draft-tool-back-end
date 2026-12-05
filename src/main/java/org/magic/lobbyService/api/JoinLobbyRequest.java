package org.magic.lobbyService.api;

import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonProperty;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for joining an existing lobby.
 *
 * @param accountID   the account ID of the joining player, or {@code null} for anonymous guests
 * @param displayName the display name of the joining player
 * @param passkey     join passkey, required only for private lobbies
 */
public record JoinLobbyRequest(
    @JsonProperty("accountID") @Size(max = 100) String accountID,
    @JsonProperty("displayName")
    @NotBlank
    @Size(max = 50)
    @Pattern(regexp = "[^\\p{Cntrl}]+", message = "displayName must not contain control characters")
    String displayName,
    @JsonProperty("passkey") @Size(max = 64) String passkey
) {

    public JoinLobbyRequest {
        Objects.requireNonNull(displayName, "displayName is required for JoinLobbyRequest");
    }

    /** Convenience constructor for public lobbies or private lobbies that supply a passkey separately. */
    public JoinLobbyRequest(final String accountID, final String displayName) {
        this(accountID, displayName, null);
    }
}
