package org.magic.lobbyService.ws;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void rejectsUnconfiguredOrigin() {
        when(request.getHeader("Origin")).thenReturn("https://evil.example");
        when(request.getHeader("Host")).thenReturn("localhost:8080");

        WsOriginPolicy policy = new WsOriginPolicy("http://localhost:5180");

        assertFalse(policy.isAllowed(request));
    }
}
