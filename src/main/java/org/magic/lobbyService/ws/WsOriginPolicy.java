package org.magic.lobbyService.ws;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import io.vertx.core.http.HttpServerRequest;

/**
 * Shared browser-origin policy for lobby WebSocket upgrades.
 *
 * <p>Requests without an {@code Origin} header (non-browser clients and tests)
 * are allowed. Otherwise the origin must appear verbatim in the configured
 * allowlist.</p>
 *
 * <p>Deliberately does <em>not</em> reconstruct a same-origin URL from
 * {@code request.scheme()} and the {@code Host} header: behind a TLS-
 * terminating proxy such as nginx the backend sees plain {@code http} while the
 * browser sends an {@code https} origin, which made every proxied handshake
 * fail. Configure the public origins explicitly instead.</p>
 */
final class WsOriginPolicy {

    private final Set<String> allowedOrigins;

    WsOriginPolicy(final String configured) {
        this.allowedOrigins = parseOrigins(configured);
    }

    /** @return {@code null} when allowed, otherwise a human-readable reason */
    String rejectionReason(final HttpServerRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return null;
        }
        String normalized = stripTrailingSlash(origin.trim());
        if (allowedOrigins.contains(normalized)) {
            return null;
        }
        if (allowedOrigins.isEmpty()) {
            return "origin " + normalized + " rejected: no allowed origins are configured"
                    + " (set LOBBY_WS_ALLOWED_ORIGINS to a comma-separated list)";
        }
        return "origin " + normalized + " rejected: not in allowed origins " + allowedOrigins;
    }

    boolean isAllowed(final HttpServerRequest request) {
        return rejectionReason(request) == null;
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
                .map(WsOriginPolicy::stripTrailingSlash)
                .collect(Collectors.toUnmodifiableSet());
    }
}
