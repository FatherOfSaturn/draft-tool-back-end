package org.magic.lobbyService.ws;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.magic.lobbyService.api.Lobby;
import org.magic.lobbyService.api.LobbyPlayer;
import org.magic.lobbyService.app.LobbyDbHandler;

import io.quarkus.scheduler.Scheduled;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Issues and redeems short-lived, single-use WebSocket tickets.
 *
 * <p>A ticket is bound to one lobby and one player token. It is consumed when
 * the HTTP upgrade is checked, so it cannot be replayed even if it appears in
 * an access log. Tickets are process-local because the deployment runs a
 * single backend; scaling out would require a shared ticket store.</p>
 */
@ApplicationScoped
public class LobbyWsTicketService {

    private static final Logger LOGGER = LogManager.getLogger(LobbyWsTicketService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final LobbyDbHandler dbHandler;
    private final Duration ticketTtl;
    private final Map<String, TicketEntry> tickets = new ConcurrentHashMap<>();

    @Inject
    public LobbyWsTicketService(
            final LobbyDbHandler dbHandler,
            @ConfigProperty(name = "lobby.ws.ticket-ttl", defaultValue = "PT30S") final Duration ticketTtl) {
        this.dbHandler = dbHandler;
        this.ticketTtl = ticketTtl;
    }

    /**
     * Issues a ticket for a player who currently belongs to the lobby.
     *
     * @param lobbyCode   the lobby to connect to
     * @param playerToken the caller's player token
     * @return the issued ticket
     */
    public Uni<IssuedTicket> issue(final String lobbyCode, final String playerToken) {
        if (playerToken == null || playerToken.isBlank()) {
            return Uni.createFrom().failure(new IllegalArgumentException("playerToken is required"));
        }
        return dbHandler.findByCode(lobbyCode)
                .map(lobby -> {
                    requirePlayer(lobby, playerToken);
                    String value = newTicketValue();
                    Instant expiresAt = Instant.now().plus(ticketTtl);
                    tickets.put(value, new TicketEntry(lobbyCode, playerToken, expiresAt));
                    return new IssuedTicket(value, expiresAt);
                });
    }

    /**
     * Validates and consumes a ticket for the given lobby. The returned
     * identity is attached to the WebSocket connection by the upgrade check.
     *
     * @param ticket    the raw ticket value
     * @param lobbyCode the lobby from the endpoint path
     * @return the validated player identity
     */
    public Uni<LobbyWsTicket> redeem(final String ticket, final String lobbyCode) {
        if (ticket == null || ticket.isBlank()) {
            return Uni.createFrom().failure(new IllegalArgumentException("Missing WebSocket ticket"));
        }

        // remove() is the atomic single-use gate: concurrent redemptions of the
        // same value can never both succeed.
        TicketEntry entry = tickets.remove(ticket);
        Instant now = Instant.now();
        if (entry == null || entry.expiresAt().isBefore(now)) {
            return Uni.createFrom().failure(new IllegalArgumentException("Invalid or expired WebSocket ticket"));
        }
        if (!entry.lobbyCode().equals(lobbyCode)) {
            return Uni.createFrom().failure(new IllegalArgumentException("WebSocket ticket is for another lobby"));
        }

        return dbHandler.findByCode(lobbyCode)
                .map(lobby -> {
                    LobbyPlayer player = requirePlayer(lobby, entry.playerToken());
                    return new LobbyWsTicket(lobbyCode, entry.playerToken(), player.getSlotIndex(), entry.expiresAt());
                });
    }

    @Scheduled(every = "PT1M")
    void cleanupExpiredTickets() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(entry -> {
            boolean expired = entry.getValue().expiresAt().isBefore(now);
            if (expired) {
                LOGGER.debug("Discarding expired lobby WebSocket ticket");
            }
            return expired;
        });
    }

    private static LobbyPlayer requirePlayer(final Lobby lobby, final String playerToken) {
        return lobby.getPlayers().stream()
                .filter(player -> playerToken.equals(player.getPlayerToken()))
                .findFirst()
                .orElseThrow(() -> new SecurityException(
                        "playerToken does not belong to a player in lobby " + lobby.getLobbyCode()));
    }

    private static String newTicketValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Issued ticket details returned to the REST caller.
     *
     * @param ticket    the single-use ticket value
     * @param expiresAt the expiry instant
     */
    public record IssuedTicket(String ticket, Instant expiresAt) {
    }

    private record TicketEntry(String lobbyCode, String playerToken, Instant expiresAt) {
    }
}
