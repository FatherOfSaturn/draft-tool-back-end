package org.magic.lobbyService.api;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * Response containing a single-use WebSocket ticket and the path to connect
 * with. The ticket must be supplied as the {@code ticket} query parameter on
 * the WebSocket handshake.
 *
 * @param ticket        the single-use ticket value
 * @param expiresAt     when the ticket expires
 * @param websocketPath relative endpoint path including the ticket query
 */
@JsonPropertyOrder({ "ticket", "expiresAt", "websocketPath" })
public record WsTicketResponse(
    @JsonProperty("ticket") String ticket,
    @JsonProperty("expiresAt") Instant expiresAt,
    @JsonProperty("websocketPath") String websocketPath
) {
}
