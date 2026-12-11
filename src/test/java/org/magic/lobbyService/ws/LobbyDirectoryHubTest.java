package org.magic.lobbyService.ws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.magic.lobbyService.api.Lobby;
import org.magic.lobbyService.api.LobbyPlayer;
import org.magic.lobbyService.api.LobbyStatus;
import org.magic.lobbyService.api.LobbySummary;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.quarkus.websockets.next.WebSocketConnection;
import io.smallrye.mutiny.Uni;

@ExtendWith(MockitoExtension.class)
class LobbyDirectoryHubTest {

    @Mock
    WebSocketConnection connection;

    private LobbyDirectoryHub hub;

    @BeforeEach
    void setup() {
        hub = new LobbyDirectoryHub();
        lenient().when(connection.id()).thenReturn("conn-1");
        lenient().when(connection.isOpen()).thenReturn(true);
        lenient().when(connection.sendText(any(LobbyDirectoryEvent.class)))
                .thenReturn(Uni.createFrom().voidItem());
        hub.register(connection);
    }

    @Test
    void shouldSendSnapshot() {
        LobbySummary summary = new LobbySummary("ABC12", "pyramid", "cube-1", "Test Cube", "Host", false,
                1, 2, 4, 3, LobbyStatus.WAITING, Instant.now());

        LobbyDirectoryEvent snapshot = hub.snapshot(List.of(summary));

        assertEquals(LobbyDirectoryEvent.SNAPSHOT, snapshot.type());
        assertEquals(List.of(summary), snapshot.lobbies());
        assertTrue(snapshot.revision() > 0);
    }

    @Test
    void shouldBroadcastUpsertAndRemoval() {
        Lobby lobby = new Lobby("ABC12", "pyramid", Map.of("cubeID", "cube-1"), "host-1",
                List.of(new LobbyPlayer("host-1", "Host", 0, "tok-host", Instant.now())),
                2, 4, null, LobbyStatus.WAITING, Instant.now(), null);

        hub.upsert(lobby);
        hub.removed(lobby.getLobbyCode());

        verify(connection, org.mockito.Mockito.times(2)).sendText(any(LobbyDirectoryEvent.class));
        assertTrue(hub.snapshot(List.of()).revision() > 1);
    }
}
