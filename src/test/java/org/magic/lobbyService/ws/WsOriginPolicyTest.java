package org.magic.lobbyService.ws;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.vertx.core.http.HttpServerRequest;

@ExtendWith(MockitoExtension.class)
class WsOriginPolicyTest {

    @Mock
    HttpServerRequest request;

    @Test
    void allowsConfiguredLocalhostFrontendOrigin() {
        when(request.getHeader("Origin")).thenReturn("http://localhost:5180");

        WsOriginPolicy policy = new WsOriginPolicy(
                "http://localhost:3000,http://localhost:5173,http://localhost:5180,http://127.0.0.1:5180");

        assertTrue(policy.isAllowed(request));
    }

    @Test
    void allowsConfiguredLoopbackFrontendOrigin() {
        when(request.getHeader("Origin")).thenReturn("http://127.0.0.1:5180");

        WsOriginPolicy policy = new WsOriginPolicy("http://127.0.0.1:5180");

        assertTrue(policy.isAllowed(request));
    }

    @Test
    void allowsConfiguredPublicHttpsOriginBehindAProxy() {
        // The backend sees http (nginx terminates TLS) but the browser sends https.
        when(request.getHeader("Origin")).thenReturn("https://pyramiddraft.xyz");

        WsOriginPolicy policy = new WsOriginPolicy("https://pyramiddraft.xyz");

        assertTrue(policy.isAllowed(request));
    }

    @Test
    void allowsOriginWithoutTrailingSlashConfigured() {
        when(request.getHeader("Origin")).thenReturn("https://pyramiddraft.xyz");

        WsOriginPolicy policy = new WsOriginPolicy(" https://pyramiddraft.xyz/ ");

        assertTrue(policy.isAllowed(request));
    }

    @Test
    void allowsMissingOriginForNonBrowserClients() {
        when(request.getHeader("Origin")).thenReturn(null);

        assertTrue(new WsOriginPolicy("https://pyramiddraft.xyz").isAllowed(request));
    }

    @Test
    void rejectsUnconfiguredOrigin() {
        when(request.getHeader("Origin")).thenReturn("https://evil.example");

        WsOriginPolicy policy = new WsOriginPolicy("http://localhost:5180");

        assertFalse(policy.isAllowed(request));
    }

    @Test
    void doesNotInferSameOriginFromHostHeader() {
        when(request.getHeader("Origin")).thenReturn("https://pyramiddraft.xyz");

        // Previously the http/https mismatch made this fail; it must still be
        // rejected when the allowlist is empty, not silently allowed.
        WsOriginPolicy policy = new WsOriginPolicy("");

        assertFalse(policy.isAllowed(request));
    }

    @Test
    void rejectsWithActionableReasonWhenNoOriginsConfigured() {
        when(request.getHeader("Origin")).thenReturn("https://pyramiddraft.xyz");

        String reason = new WsOriginPolicy("").rejectionReason(request);

        assertTrue(reason.contains("no allowed origins are configured"), reason);
        assertTrue(reason.contains("LOBBY_WS_ALLOWED_ORIGINS"), reason);
    }

    @Test
    void rejectionReasonListsAllowedOrigins() {
        when(request.getHeader("Origin")).thenReturn("https://evil.example");

        String reason = new WsOriginPolicy("https://pyramiddraft.xyz").rejectionReason(request);

        assertTrue(reason.contains("https://evil.example"), reason);
        assertTrue(reason.contains("https://pyramiddraft.xyz"), reason);
    }

    @Test
    void allowedRequestHasNoReason() {
        when(request.getHeader("Origin")).thenReturn("https://pyramiddraft.xyz");

        assertNull(new WsOriginPolicy("https://pyramiddraft.xyz").rejectionReason(request));
    }
}
