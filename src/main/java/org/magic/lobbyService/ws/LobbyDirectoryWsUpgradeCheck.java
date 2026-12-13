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
 * Guards the public lobby-directory WebSocket upgrade with the browser-origin
 * policy and a per-IP handshake budget. Directory data is public, so no ticket
 * is required.
 */
@ApplicationScoped
public class LobbyDirectoryWsUpgradeCheck implements HttpUpgradeCheck {

    public static final String ENDPOINT_ID = "lobbyDirectory";

    private static final Logger LOGGER = LogManager.getLogger(LobbyDirectoryWsUpgradeCheck.class);

    private final RateLimiter rateLimiter;
    private final ClientIpResolver clientIpResolver;
    private final boolean rateLimitEnabled;
    private final int handshakeMax;
    private final Duration handshakeWindow;
    private final WsOriginPolicy originPolicy;

    @Inject
    public LobbyDirectoryWsUpgradeCheck(
            final RateLimiter rateLimiter,
            final ClientIpResolver clientIpResolver,
            @ConfigProperty(name = "rate-limit.enabled", defaultValue = "true") final boolean rateLimitEnabled,
            @ConfigProperty(name = "rate-limit.lobby-directory-ws.max", defaultValue = "10") final int handshakeMax,
            @ConfigProperty(name = "rate-limit.lobby-directory-ws.window", defaultValue = "PT60S")
            final Duration handshakeWindow,
            @ConfigProperty(name = "lobby.ws.allowed-origins") final Optional<String> allowedOrigins) {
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
        HttpServerRequest request = context.httpRequest();
        String originRejection = originPolicy.rejectionReason(request);
        if (originRejection != null) {
            LOGGER.warn("Rejected lobby-directory WebSocket upgrade: {}", originRejection);
            return CheckResult.rejectUpgrade(403);
        }
        if (rateLimitEnabled) {
            String clientIp = clientIpResolver.fromHttpServerRequest(request);
            if (!rateLimiter.isAllowed("ws-lobby-directory:" + clientIp, handshakeMax, handshakeWindow)) {
                LOGGER.debug("Rate-limited lobby-directory WebSocket handshake from {}", clientIp);
                return CheckResult.rejectUpgrade(429);
            }
        }
        return Uni.createFrom().item(CheckResult.permitUpgradeSync());
    }
}
