package org.magic.lobbyService.ws;

import java.time.Duration;
import java.util.Optional;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.magic.common.ClientIpResolver;
import org.magic.common.RateLimiter;

import io.quarkus.websockets.next.HttpUpgradeCheck;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpServerRequest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Guards the lobby WebSocket HTTP upgrade: validates the endpoint path, the
 * browser origin, a per-IP handshake budget, and the single-use ticket.
 *
 * <p>Ticket validation happens before the upgrade completes, so an invalid or
 * replayed ticket never results in an open WebSocket. The validated identity is
 * stored in the connection's user data for the endpoint callbacks.</p>
 */
@ApplicationScoped
public class LobbyWsUpgradeCheck implements HttpUpgradeCheck {

    public static final String ENDPOINT_ID = "lobbyEvents";

    private static final Logger LOGGER = LogManager.getLogger(LobbyWsUpgradeCheck.class);
    private static final java.util.regex.Pattern LOBBY_CODE = java.util.regex.Pattern.compile("[A-Z0-9]{8}");

    private final LobbyWsTicketService ticketService;
    private final RateLimiter rateLimiter;
    private final ClientIpResolver clientIpResolver;
    private final boolean rateLimitEnabled;
    private final int handshakeMax;
    private final Duration handshakeWindow;
    private final WsOriginPolicy originPolicy;

    @Inject
    public LobbyWsUpgradeCheck(
            final LobbyWsTicketService ticketService,
            final RateLimiter rateLimiter,
            final ClientIpResolver clientIpResolver,
            @ConfigProperty(name = "rate-limit.enabled", defaultValue = "true") final boolean rateLimitEnabled,
            @ConfigProperty(name = "rate-limit.lobby-ws.max", defaultValue = "60") final int handshakeMax,
            @ConfigProperty(name = "rate-limit.lobby-ws.window", defaultValue = "PT60S") final Duration handshakeWindow,
            @ConfigProperty(name = "lobby.ws.allowed-origins") final Optional<String> allowedOrigins) {
        this.ticketService = ticketService;
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver;
        this.rateLimitEnabled = rateLimitEnabled;
        this.handshakeMax = handshakeMax;
        this.handshakeWindow = handshakeWindow;
        this.originPolicy = new WsOriginPolicy(allowedOrigins.orElse(""));
    }

    @Override
    public boolean appliesTo(final String endpointId) {
        return ENDPOINT_ID.equals(endpointId);
    }

    @Override
    public Uni<CheckResult> perform(final HttpUpgradeContext context) {
        String lobbyCode = context.pathParam("lobbyCode");
        if (lobbyCode == null || !LOBBY_CODE.matcher(lobbyCode).matches()) {
            LOGGER.warn("Rejected lobby WebSocket upgrade: invalid lobby code {}", lobbyCode);
            return CheckResult.rejectUpgrade(400);
        }

        HttpServerRequest request = context.httpRequest();
        String originRejection = originPolicy.rejectionReason(request);
        if (originRejection != null) {
            LOGGER.warn("Rejected lobby WebSocket upgrade for {}: {}", lobbyCode, originRejection);
            return CheckResult.rejectUpgrade(403);
        }

        if (rateLimitEnabled) {
            String clientIp = clientIpResolver.fromHttpServerRequest(request);
            if (!rateLimiter.isAllowed("ws-lobby:" + clientIp, handshakeMax, handshakeWindow)) {
                LOGGER.warn("Rate-limited lobby WebSocket handshake from {}", clientIp);
                return CheckResult.rejectUpgrade(429);
            }
        }

        String ticket = request.getParam("ticket");
        return ticketService.redeem(ticket, lobbyCode)
                .map(identity -> {
                    context.userData().put(LobbyWsTicket.USER_DATA_KEY, identity);
                    return CheckResult.permitUpgradeSync();
                })
                .onFailure().recoverWithItem(error -> {
                    LOGGER.debug("Rejected lobby WebSocket upgrade for {}: {}", lobbyCode, error.getMessage());
                    return CheckResult.rejectUpgradeSync(401);
                });
    }

}
