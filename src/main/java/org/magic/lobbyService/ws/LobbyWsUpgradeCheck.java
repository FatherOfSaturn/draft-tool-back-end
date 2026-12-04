package org.magic.lobbyService.ws;

import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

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
    private final Set<String> allowedOrigins;

    @Inject
    public LobbyWsUpgradeCheck(
            final LobbyWsTicketService ticketService,
            final RateLimiter rateLimiter,
            final ClientIpResolver clientIpResolver,
            @ConfigProperty(name = "rate-limit.enabled", defaultValue = "true") final boolean rateLimitEnabled,
            @ConfigProperty(name = "rate-limit.lobby-ws.max", defaultValue = "60") final int handshakeMax,
            @ConfigProperty(name = "rate-limit.lobby-ws.window", defaultValue = "PT60S") final Duration handshakeWindow,
            @ConfigProperty(name = "lobby.ws.allowed-origins", defaultValue = "") final String allowedOrigins) {
        this.ticketService = ticketService;
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver;
        this.rateLimitEnabled = rateLimitEnabled;
        this.handshakeMax = handshakeMax;
        this.handshakeWindow = handshakeWindow;
        this.allowedOrigins = parseOrigins(allowedOrigins);
    }

    @Override
    public boolean appliesTo(final String endpointId) {
        return ENDPOINT_ID.equals(endpointId);
    }

    @Override
    public Uni<CheckResult> perform(final HttpUpgradeContext context) {
        String lobbyCode = context.pathParam("lobbyCode");
        if (lobbyCode == null || !LOBBY_CODE.matcher(lobbyCode).matches()) {
            return CheckResult.rejectUpgrade(400);
        }

        HttpServerRequest request = context.httpRequest();
        if (!originAllowed(request)) {
            return CheckResult.rejectUpgrade(403);
        }

        if (rateLimitEnabled) {
            String clientIp = clientIpResolver.fromHttpServerRequest(request);
            if (!rateLimiter.isAllowed("ws-lobby:" + clientIp, handshakeMax, handshakeWindow)) {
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

    /**
     * Browsers send an {@code Origin} header. Requests without one (non-browser
     * clients and tests) are allowed. When an allowlist is configured, an
     * origin must match it or the request's own host.
     */
    private boolean originAllowed(final HttpServerRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return true;
        }
        String normalized = stripTrailingSlash(origin.trim());
        if (allowedOrigins.contains(normalized)) {
            return true;
        }
        String host = request.getHeader("Host");
        if (host == null || host.isBlank()) {
            return false;
        }
        try {
            URI originUri = URI.create(normalized);
            URI hostUri = URI.create(request.scheme() + "://" + host);
            return equalsIgnoreCase(originUri.getHost(), hostUri.getHost())
                    && effectivePort(originUri) == effectivePort(hostUri);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static int effectivePort(final URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) || "wss".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static boolean equalsIgnoreCase(final String left, final String right) {
        return left != null && left.equalsIgnoreCase(right);
    }

    private static String stripTrailingSlash(final String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    private static Set<String> parseOrigins(final String configured) {
        if (configured == null || configured.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(configured.split(","))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(LobbyWsUpgradeCheck::stripTrailingSlash)
                .collect(Collectors.toUnmodifiableSet());
    }
}
