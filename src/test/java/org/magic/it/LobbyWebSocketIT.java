package org.magic.it;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.magic.common.cube.CubeDownloader;

import com.fasterxml.jackson.databind.JsonNode;

import io.quarkus.test.InjectMock;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.mutiny.Uni;

/**
 * End-to-end tests for the lobby WebSocket: ticket auth, snapshot, pushed
 * updates, presence, and lobby closure.
 */
@QuarkusTest
@Tag("mongo")
class LobbyWebSocketIT {

    private static final Duration WAIT = Duration.ofSeconds(10);

    @InjectMock
    CubeDownloader cubeDownloader;

    @TestHTTPResource
    URI baseUri;

    @BeforeEach
    void stubCube() {
        when(cubeDownloader.getCubeForCubeID(anyString()))
                .thenReturn(Uni.createFrom().item(It.cube("ZachCube.json")));
    }

    private record LobbyCtx(String code, String hostToken) {
    }

    private record Client(WebSocket socket, QueueingListener listener) {
        JsonNode await() throws InterruptedException {
            return listener.poll();
        }
    }

    @Test
    void shouldPushUpdatesPresenceAndClosure() throws Exception {
        LobbyCtx ctx = createLobby();
        String hostTicket = ticket(ctx.code(), ctx.hostToken());

        Client host = connect(ctx.code(), hostTicket);
        JsonNode snapshot = host.await();
        assertEquals("lobby.snapshot", snapshot.get("type").asText());
        assertEquals(ctx.code(), snapshot.get("lobbyCode").asText());
        assertEquals(0, snapshot.get("hostSlotIndex").asInt());
        assertEquals(List.of(0), slots(snapshot));
        assertEquals(1, snapshot.get("lobby").get("players").size());

        // Tickets are single use: replaying the handshake must be rejected.
        assertHandshakeRejected(ctx.code(), hostTicket);

        JsonNode join = join(ctx.code(), "Guest B");
        String guestToken = join.get("playerToken").asText();

        JsonNode updated = host.await();
        assertEquals("lobby.updated", updated.get("type").asText());
        assertEquals(2, updated.get("lobby").get("players").size());
        assertEquals(List.of(0), slots(updated));

        Client guest = connect(ctx.code(), ticket(ctx.code(), guestToken));
        JsonNode guestSnapshot = guest.await();
        assertEquals("lobby.snapshot", guestSnapshot.get("type").asText());
        assertEquals(List.of(0, 1), slots(guestSnapshot));

        JsonNode presence = host.await();
        assertEquals("lobby.presence", presence.get("type").asText());
        assertEquals(List.of(0, 1), slots(presence));

        guest.socket().sendClose(WebSocket.NORMAL_CLOSURE, "done").join();

        JsonNode afterDisconnect = host.await();
        assertEquals("lobby.presence", afterDisconnect.get("type").asText());
        assertEquals(List.of(0), slots(afterDisconnect));

        leave(ctx.code(), ctx.hostToken());

        JsonNode closed = host.await();
        assertEquals("lobby.closed", closed.get("type").asText());
        assertTrue(closed.get("message").asText().contains("closed"));
    }

    @Test
    void shouldNotifyAndCloseKickedPlayer() throws Exception {
        LobbyCtx ctx = createLobby();
        String guestToken = join(ctx.code(), "Guest B").get("playerToken").asText();

        Client guest = connect(ctx.code(), ticket(ctx.code(), guestToken));
        awaitType(guest, "lobby.snapshot");

        Client host = connect(ctx.code(), ticket(ctx.code(), ctx.hostToken()));
        awaitType(host, "lobby.snapshot");

        given()
                .contentType("application/json")
                .body("{\"playerToken\": \"%s\", \"targetSlotIndex\": 1}".formatted(ctx.hostToken()))
                .when().post("/lobby/{lobbyCode}/kick", ctx.code())
                .then()
                .statusCode(200);

        JsonNode removed = awaitType(guest, "lobby.removed");
        assertTrue(removed.get("message").asText().contains("removed"));

        JsonNode updated = awaitType(host, "lobby.updated");
        assertEquals(1, updated.get("lobby").get("players").size());
        assertEquals(List.of(0), slots(updated));
    }

    @Test
    void shouldRejectInvalidTicket() {
        LobbyCtx ctx = createLobby();
        assertHandshakeRejected(ctx.code(), "not-a-real-ticket");
    }

    private LobbyCtx createLobby() {
        JsonNode response = It.tree(given()
                .contentType("application/json")
                .body("""
                      {
                        "draftType": "pyramid",
                        "config": {"cubeID": "it-ws-cube", "numberOfDoubleDraftPicksPerPlayer": 0},
                        "hostAccountID": "acct-ws-host",
                        "hostDisplayName": "Host",
                        "minPlayers": 2,
                        "maxPlayers": 2
                      }""")
                .when().post("/lobby")
                .then()
                .statusCode(201)
                .extract().asString());
        return new LobbyCtx(response.get("lobby").get("lobbyCode").asText(),
                response.get("playerToken").asText());
    }

    private String ticket(final String lobbyCode, final String playerToken) {
        JsonNode response = It.tree(given()
                .contentType("application/json")
                .body("{\"playerToken\": \"%s\"}".formatted(playerToken))
                .when().post("/lobby/{lobbyCode}/ws-ticket", lobbyCode)
                .then()
                .statusCode(200)
                .extract().asString());
        It.assertFieldOrder(response, List.of("ticket", "expiresAt", "websocketPath"));
        return response.get("ticket").asText();
    }

    private JsonNode join(final String lobbyCode, final String displayName) {
        return It.tree(given()
                .contentType("application/json")
                .body("{\"displayName\": \"%s\"}".formatted(displayName))
                .when().post("/lobby/{lobbyCode}/join", lobbyCode)
                .then()
                .statusCode(200)
                .extract().asString());
    }

    private void leave(final String lobbyCode, final String playerToken) {
        given()
                .contentType("application/json")
                .body("{\"playerToken\": \"%s\"}".formatted(playerToken))
                .when().post("/lobby/{lobbyCode}/leave", lobbyCode)
                .then()
                .statusCode(200);
    }

    private Client connect(final String lobbyCode, final String ticket) {
        QueueingListener listener = new QueueingListener();
        WebSocket socket = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .connectTimeout(WAIT)
                .buildAsync(wsUri(lobbyCode, ticket), listener)
                .join();
        return new Client(socket, listener);
    }

    private void assertHandshakeRejected(final String lobbyCode, final String ticket) {
        CompletionException error = assertThrows(CompletionException.class,
                () -> HttpClient.newHttpClient()
                        .newWebSocketBuilder()
                        .connectTimeout(WAIT)
                        .buildAsync(wsUri(lobbyCode, ticket), new QueueingListener())
                        .join());
        assertTrue(error.getCause() instanceof WebSocketHandshakeException,
                "expected a handshake failure, got " + error.getCause());
        WebSocketHandshakeException handshake = (WebSocketHandshakeException) error.getCause();
        assertEquals(401, handshake.getResponse().statusCode());
    }

    private URI wsUri(final String lobbyCode, final String ticket) {
        return URI.create("ws://%s:%d/ws/lobby/%s?ticket=%s".formatted(
                baseUri.getHost(), baseUri.getPort(), lobbyCode, ticket));
    }

    private static JsonNode awaitType(final Client client, final String type) throws InterruptedException {
        for (int attempt = 0; attempt < 8; attempt++) {
            JsonNode event = client.await();
            if (type.equals(event.get("type").asText())) {
                return event;
            }
        }
        throw new AssertionError("Timed out waiting for " + type);
    }

    private static List<Integer> slots(final JsonNode event) {
        return java.util.stream.StreamSupport.stream(event.get("onlineSlots").spliterator(), false)
                .map(JsonNode::asInt)
                .toList();
    }

    private static final class QueueingListener implements WebSocket.Listener {

        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final StringBuilder partial = new StringBuilder();

        @Override
        public void onOpen(final WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(final WebSocket webSocket, final CharSequence data,
                                         final boolean last) {
            partial.append(data);
            if (last) {
                messages.add(partial.toString());
                partial.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        JsonNode poll() throws InterruptedException {
            String message = messages.poll(WAIT.toSeconds(), TimeUnit.SECONDS);
            if (message == null) {
                throw new AssertionError("Timed out waiting for a WebSocket event");
            }
            return It.tree(message);
        }
    }
}
