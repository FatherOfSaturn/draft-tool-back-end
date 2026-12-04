package org.magic.lobbyService.ws;

import java.time.Instant;
import java.util.List;

import org.magic.lobbyService.api.Lobby;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * One message pushed to lobby WebSocket clients.
 *
 * <p>Events carry the full lobby state so a client can replace its local view
 * instead of trying to merge partial patches. {@code revision} increases per
 * lobby and per event; {@code onlineSlots} and {@code hostSlotIndex} are
 * derived presence, never persisted.</p>
 *
 * @param type          event type, e.g. {@code lobby.updated}
 * @param lobbyCode     the lobby
 * @param revision      monotonically increasing per-lobby event revision
 * @param hostSlotIndex current host slot, or {@code null} when unknown
 * @param onlineSlots   slots with at least one live connection
 * @param lobby         full lobby state for snapshot/updated events
 * @param occurredAt    server timestamp
 * @param message       human-readable detail for errors/closure
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({ "type", "lobbyCode", "revision", "hostSlotIndex", "onlineSlots",
                     "lobby", "occurredAt", "message" })
public record LobbyEvent(
        @JsonProperty("type") String type,
        @JsonProperty("lobbyCode") String lobbyCode,
        @JsonProperty("revision") long revision,
        @JsonProperty("hostSlotIndex") Integer hostSlotIndex,
        @JsonProperty("onlineSlots") List<Integer> onlineSlots,
        @JsonProperty("lobby") Lobby lobby,
        @JsonProperty("occurredAt") Instant occurredAt,
        @JsonProperty("message") String message) {

    public static final String SNAPSHOT = "lobby.snapshot";
    public static final String UPDATED = "lobby.updated";
    public static final String PRESENCE = "lobby.presence";
    public static final String CLOSED = "lobby.closed";
    public static final String REMOVED = "lobby.removed";
    public static final String ERROR = "error";
}
