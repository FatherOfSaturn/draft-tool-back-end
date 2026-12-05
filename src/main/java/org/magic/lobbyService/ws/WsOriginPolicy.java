package org.magic.lobbyService.ws;

import java.net.URI;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import io.vertx.core.http.HttpServerRequest;

/**
 * Shared browser-origin policy for lobby WebSocket upgrades.
 *
 * <p>Requests without an {@code Origin} header (non-browser clients and tests)
 * are allowed. When an allowlist is configured, an origin must match it or the
 * request's own host.</p>
 */
final class WsOriginPolicy {

    private final Set<String> allowedOrigins;

    WsOriginPolicy(final String configured) {
        this.allowedOrigins = parseOrigins(configured);
    }

    boolean isAllowed(final HttpServerRequest request) {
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
                .map(WsOriginPolicy::stripTrailingSlash)
                .collect(Collectors.toUnmodifiableSet());
    }
}
