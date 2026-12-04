package org.magic.lobbyService.ws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.magic.lobbyService.api.Lobby;
import org.magic.lobbyService.api.LobbyPlayer;
import org.magic.lobbyService.api.LobbyStatus;
import org.magic.lobbyService.app.LobbyDbHandler;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.smallrye.mutiny.Uni;

@ExtendWith(MockitoExtension.class)
class LobbyWsTicketServiceTest {

    @Mock
    LobbyDbHandler dbHandler;

    LobbyWsTicketService service;

    @BeforeEach
    void setup() {
        service = new LobbyWsTicketService(dbHandler, Duration.ofSeconds(30));
    }

    @Test
    void shouldIssueAndRedeemSingleUseTicket() {
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby()));

        LobbyWsTicketService.IssuedTicket issued = service.issue("ABC12", "tok-0").await().indefinitely();
        LobbyWsTicket identity = service.redeem(issued.ticket(), "ABC12").await().indefinitely();

        assertEquals("ABC12", identity.lobbyCode());
        assertEquals("tok-0", identity.playerToken());
        assertEquals(0, identity.slotIndex());
        assertTrue(service.issue("ABC12", "tok-0").await().indefinitely().ticket()
                .length() >= 40);
    }

    @Test
    void shouldRejectTicketReuse() {
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby()));

        LobbyWsTicketService.IssuedTicket issued = service.issue("ABC12", "tok-0").await().indefinitely();
        service.redeem(issued.ticket(), "ABC12").await().indefinitely();

        assertThrows(IllegalArgumentException.class,
                () -> service.redeem(issued.ticket(), "ABC12").await().indefinitely());
    }

    @Test
    void shouldRejectTicketForAnotherLobby() {
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby()));

        LobbyWsTicketService.IssuedTicket issued = service.issue("ABC12", "tok-0").await().indefinitely();

        assertThrows(IllegalArgumentException.class,
                () -> service.redeem(issued.ticket(), "ZZZZ9999").await().indefinitely());
    }

    @Test
    void shouldRejectUnknownPlayer() {
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby()));

        assertThrows(SecurityException.class,
                () -> service.issue("ABC12", "not-a-player").await().indefinitely());
    }

    @Test
    void shouldRejectExpiredTicket() {
        service = new LobbyWsTicketService(dbHandler, Duration.ofSeconds(-1));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby()));

        LobbyWsTicketService.IssuedTicket issued = service.issue("ABC12", "tok-0").await().indefinitely();

        assertThrows(IllegalArgumentException.class,
                () -> service.redeem(issued.ticket(), "ABC12").await().indefinitely());
    }

    private Lobby lobby() {
        List<LobbyPlayer> players = new ArrayList<>();
        players.add(new LobbyPlayer("acc-0", "P0", 0, "tok-0", Instant.now()));
        players.add(new LobbyPlayer("acc-1", "P1", 1, "tok-1", Instant.now()));
        return new Lobby(
                "ABC12",
                "pyramid",
                Map.of("cubeID", "cube-1"),
                "acc-0",
                players,
                2,
                4,
                null,
                LobbyStatus.WAITING,
                Instant.now(),
                null);
    }
}
