package org.magic.lobbyService.ws;

import java.time.Instant;
import java.util.List;

import org.magic.lobbyService.api.LobbySummary;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * One public lobby-directory WebSocket message.
 *
 * <p>The directory is a small key-value stream ordered by {@code revision}:
 * a snapshot replaces all known lobbies, an upsert replaces one summary, and a
 * removal deletes one lobby code. Time-based fields are deliberately absent;
 * clients derive lobby age from each summary's {@code createdAt}.</p>
 *
 * @param type       event type
 * @param revision   monotonically increasing directory revision
 * @param lobbies    full directory contents for a snapshot
 * @param lobby      one updated summary for an upsert
 * @param lobbyCode  removed lobby code
 * @param occurredAt server timestamp
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({ "type", "revision", "lobbies", "lobby", "lobbyCode", "occurredAt" })
public record LobbyDirectoryEvent(
        @JsonProperty("type") String type,
        @JsonProperty("revision") long revision,
        @JsonProperty("lobbies") List<LobbySummary> lobbies,
        @JsonProperty("lobby") LobbySummary lobby,
        @JsonProperty("lobbyCode") String lobbyCode,
        @JsonProperty("occurredAt") Instant occurredAt) {

    public static final String SNAPSHOT = "lobby.directory.snapshot";
    public static final String UPSERT = "lobby.directory.upsert";
    public static final String REMOVED = "lobby.directory.removed";
}
