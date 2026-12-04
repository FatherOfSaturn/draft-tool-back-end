package org.magic.lobbyService.api;

import com.fasterxml.jackson.annotation.JsonProperty;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request body for issuing a short-lived WebSocket ticket for a lobby player.
 *
 * @param playerToken the caller's own lobby token
 */
public record WsTicketRequest(
    @JsonProperty("playerToken") @NotBlank @Size(max = 64) String playerToken
) {
}
