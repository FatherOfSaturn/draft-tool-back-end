package org.magic.lobbyService.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.magic.common.cube.CubeInfo;
import org.magic.common.cube.CubeInfoService;
import org.magic.lobbyService.api.CreateLobbyRequest;
import org.magic.lobbyService.api.JoinLobbyRequest;
import org.magic.lobbyService.api.JoinLobbyResponse;
import org.magic.lobbyService.api.KickPlayerRequest;
import org.magic.lobbyService.api.LeaveLobbyRequest;
import org.magic.lobbyService.api.Lobby;
import org.magic.lobbyService.api.LobbyPlayer;
import org.magic.lobbyService.api.LobbyStatus;
import org.magic.lobbyService.api.StartGameRequest;
import org.magic.lobbyService.ws.LobbyDirectoryHub;
import org.magic.lobbyService.ws.LobbyEventHub;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.inject.Instance;
import jakarta.ws.rs.NotFoundException;

@ExtendWith(MockitoExtension.class)
class LobbyServiceTest {

    @Mock
    LobbyDbHandler dbHandler;

    @Mock
    DraftTypeHandler pyramidHandler;

    @Mock
    DraftTypeHandler classicHandler;

    @Mock
    LobbyEventHub eventHub;

    @Mock
    LobbyDirectoryHub directoryHub;

    @Mock
    CubeInfoService cubeInfoService;

    LobbyCleanupSettings cleanupSettings;

    LobbyService service;

    @BeforeEach
    void setup() {
        cleanupSettings = new LobbyCleanupSettings(
                Duration.ofSeconds(60), Duration.ofMinutes(5), Duration.ofHours(1));
        lenient().when(dbHandler.insertLobby(any())).thenReturn(Uni.createFrom().voidItem());
        lenient().when(dbHandler.updateLobby(any())).thenReturn(Uni.createFrom().voidItem());
        lenient().when(dbHandler.deleteLobby(any())).thenReturn(Uni.createFrom().voidItem());
        lenient().when(pyramidHandler.draftType()).thenReturn("pyramid");
        lenient().when(pyramidHandler.defaultMinPlayers()).thenReturn(2);
        lenient().when(pyramidHandler.defaultMaxPlayers()).thenReturn(2);
        lenient().when(classicHandler.draftType()).thenReturn("classic");
        lenient().when(classicHandler.defaultMinPlayers()).thenReturn(4);
        lenient().when(classicHandler.defaultMaxPlayers()).thenReturn(12);
        lenient().when(cubeInfoService.getCubeInfo(anyString()))
                .thenReturn(Uni.createFrom().item(new CubeInfo("cube-1", "Test Cube", 360)));
    }

    @Test
    void shouldRoutePyramidLobbyToPyramidHandler() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        when(pyramidHandler.startGame(eq("cube-1"), anyList(), anyMap()))
                .thenReturn(Uni.createFrom().item("game-123"));

        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        Lobby result = service.startGame("ABC12", new StartGameRequest("tok-0")).await().indefinitely();

        assertEquals("game-123", result.getGameID());
        assertEquals(LobbyStatus.STARTED, result.getStatus());
        verify(pyramidHandler).startGame(eq("cube-1"), anyList(), eq(lobby.getConfig()));
        verify(dbHandler, atLeast(2)).updateLobby(any());
    }

    @Test
    void shouldRouteClassicLobbyToClassicHandler() {
        Lobby lobby = lobby("classic", 4, 12, 4);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        when(classicHandler.startGame(eq("cube-1"), anyList(), anyMap()))
                .thenReturn(Uni.createFrom().item("classic-game-1"));

        service = new LobbyService(dbHandler, instanceOf(classicHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        Lobby result = service.startGame("ABC12", new StartGameRequest("tok-0")).await().indefinitely();

        assertEquals("classic-game-1", result.getGameID());
        assertEquals(LobbyStatus.STARTED, result.getStatus());
        verify(classicHandler).startGame(eq("cube-1"), anyList(), eq(lobby.getConfig()));
        assertEquals(Map.of("cubeID", "cube-1"), result.getConfig());
    }

    @Test
    void shouldPassPlayersInSlotOrderToHandler() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        lobby.getPlayers().get(0).setSlotIndex(1);
        lobby.getPlayers().get(1).setSlotIndex(0);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        when(pyramidHandler.startGame(anyString(), anyList(), anyMap()))
                .thenReturn(Uni.createFrom().item("game-123"));

        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        service.startGame("ABC12", new StartGameRequest("tok-0")).await().indefinitely();

        ArgumentCaptor<List<LobbyPlayer>> captor = ArgumentCaptor.forClass(List.class);
        verify(pyramidHandler).startGame(anyString(), captor.capture(), anyMap());
        List<LobbyPlayer> passed = captor.getValue();
        assertEquals(0, passed.get(0).getSlotIndex());
        assertEquals(1, passed.get(1).getSlotIndex());
    }

    @Test
    void shouldResetLobbyToWaitingWhenDraftTypeIsUnknown() {
        Lobby lobby = lobby("bogus", 4, 12, 4);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));

        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        assertThrows(IllegalStateException.class,
                () -> service.startGame("ABC12", new StartGameRequest("tok-0")).await().indefinitely());

        assertEquals(LobbyStatus.WAITING, lobby.getStatus());
        verify(dbHandler, times(2)).updateLobby(lobby);
        verify(pyramidHandler, never()).startGame(anyString(), anyList(), anyMap());
    }

    @Test
    void shouldResetLobbyToWaitingWhenHandlerFails() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        when(pyramidHandler.startGame(anyString(), anyList(), anyMap()))
                .thenReturn(Uni.createFrom().failure(new RuntimeException("boom")));

        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.startGame("ABC12", new StartGameRequest("tok-0")).await().indefinitely());

        assertEquals("Game creation failed: boom", ex.getMessage());
        assertEquals(LobbyStatus.WAITING, lobby.getStatus());
    }

    @Test
    void shouldCreatePrivateLobbyWithHashedPasskeyAndCreatorName() {
        when(dbHandler.lobbyExists(anyString())).thenReturn(Uni.createFrom().item(false));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        JoinLobbyResponse response = service.createLobby(new CreateLobbyRequest(
                "pyramid", Map.of("cubeID", "cube-1"), "host-1", "Host", 2, 2, true, "friends-only"))
                .await().indefinitely();

        Lobby lobby = response.lobby();
        assertTrue(lobby.isPrivateLobby());
        assertEquals("Host", lobby.getCreatorDisplayName());
        assertNotNull(lobby.getPasskeySalt());
        assertNotNull(lobby.getPasskeyHash());
        assertFalse(lobby.getPasskeyHash().contains("friends-only"));
        assertTrue(PasskeyHasher.matches("friends-only", lobby.getPasskeySalt(), lobby.getPasskeyHash()));
        verify(directoryHub).upsert(lobby);
    }

    @Test
    void shouldRejectPrivateLobbyCreationWithoutPasskey() {
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        LobbyValidationException ex = assertThrows(LobbyValidationException.class,
                () -> service.createLobby(new CreateLobbyRequest(
                        "pyramid", Map.of("cubeID", "cube-1"), "host-1", "Host", 2, 2, true, "  "))
                        .await().indefinitely());

        assertTrue(ex.getMessage().contains("passkey"));
        verify(dbHandler, never()).insertLobby(any());
    }

    @Test
    void shouldDefaultAnonymousHostNameAndGuestIdentity() {
        when(dbHandler.lobbyExists(anyString())).thenReturn(Uni.createFrom().item(false));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        JoinLobbyResponse response = service.createLobby(createLobbyRequest("pyramid", null, null,
                null, null)).await().indefinitely();

        Lobby lobby = response.lobby();
        assertEquals("Anonymous Player", lobby.getCreatorDisplayName());
        assertEquals("Anonymous Player", lobby.getPlayers().get(0).getDisplayName());
        assertNull(lobby.getPlayers().get(0).getAccountID());
        assertTrue(lobby.getHostAccountID().startsWith("guest-"));
    }

    @Test
    void shouldRejectPrivateLobbyJoinWithoutOrWithWrongPasskey() {
        Lobby lobby = privateLobby("secret");
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        SecurityException missing = assertThrows(SecurityException.class,
                () -> service.joinLobby("ABC12", new JoinLobbyRequest("acc-9", "New"))
                        .await().indefinitely());
        assertTrue(missing.getMessage().contains("passkey"));

        SecurityException wrong = assertThrows(SecurityException.class,
                () -> service.joinLobby("ABC12", new JoinLobbyRequest("acc-9", "New", "wrong"))
                        .await().indefinitely());
        assertTrue(wrong.getMessage().contains("passkey"));
        verify(dbHandler, never()).updateLobby(any());
    }

    @Test
    void shouldJoinPrivateLobbyWithCorrectPasskey() {
        Lobby lobby = privateLobby("secret");
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        JoinLobbyResponse response = service.joinLobby(
                "ABC12", new JoinLobbyRequest("acc-9", "New", "secret")).await().indefinitely();

        assertEquals(2, response.lobby().getPlayers().size());
        verify(directoryHub).upsert(lobby);
    }

    @Test
    void shouldApplyPyramidDefaultsOnLobbyCreation() {
        when(dbHandler.lobbyExists(anyString())).thenReturn(Uni.createFrom().item(false));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        JoinLobbyResponse response = service.createLobby(createLobbyRequest("pyramid", null, null)).await().indefinitely();

        assertEquals(2, response.lobby().getMinPlayers());
        assertEquals(2, response.lobby().getMaxPlayers());
        assertEquals("host-1", response.lobby().getHostAccountID());
        assertNotNull(response.playerToken());
        assertEquals(response.playerToken(), response.lobby().getPlayers().get(0).getPlayerToken());
        assertNotNull(response.lobby().getHostAloneSince());
    }

    @Test
    void shouldApplyClassicDefaultsOnLobbyCreation() {
        when(dbHandler.lobbyExists(anyString())).thenReturn(Uni.createFrom().item(false));
        service = new LobbyService(dbHandler, instanceOf(classicHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        JoinLobbyResponse response = service.createLobby(createLobbyRequest("classic", null, null)).await().indefinitely();

        assertEquals(4, response.lobby().getMinPlayers());
        assertEquals(12, response.lobby().getMaxPlayers());
    }

    @Test
    void shouldPopulateCubeNameFromLookupWhenMissing() {
        when(dbHandler.lobbyExists(anyString())).thenReturn(Uni.createFrom().item(false));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        JoinLobbyResponse response = service.createLobby(createLobbyRequest("pyramid", 2, 2)).await().indefinitely();

        assertEquals("Test Cube", response.lobby().getConfig().get("cubeName"));
        assertEquals("cube-1", response.lobby().getConfig().get("cubeID"));
    }

    @Test
    void shouldKeepSuppliedCubeName() {
        when(dbHandler.lobbyExists(anyString())).thenReturn(Uni.createFrom().item(false));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);
        CreateLobbyRequest request = new CreateLobbyRequest(
                "pyramid", Map.of("cubeID", "cube-1", "cubeName", "  My Cube  "),
                "host-1", "Host", 2, 2);

        JoinLobbyResponse response = service.createLobby(request).await().indefinitely();

        assertEquals("My Cube", response.lobby().getConfig().get("cubeName"));
    }

    @Test
    void shouldMapMissingCubeToValidationFailure() {
        when(cubeInfoService.getCubeInfo(anyString()))
                .thenReturn(Uni.createFrom().failure(new NotFoundException("Cube not found: cube-1")));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        LobbyValidationException ex = assertThrows(LobbyValidationException.class,
                () -> service.createLobby(createLobbyRequest("pyramid", 2, 2)).await().indefinitely());

        assertTrue(ex.getMessage().contains("Cube not found"));
        verify(dbHandler, never()).insertLobby(any());
    }

    @Test
    void shouldRejectLobbyWhenHandlerValidationFails() {
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);
        doThrow(new LobbyValidationException("Cube too small"))
                .when(pyramidHandler).validateLobbyConfig(eq(2), eq(2), anyMap(), eq(360));

        LobbyValidationException ex = assertThrows(LobbyValidationException.class,
                () -> service.createLobby(createLobbyRequest("pyramid", 2, 2)).await().indefinitely());

        assertTrue(ex.getMessage().contains("Cube too small"));
        verify(dbHandler, never()).insertLobby(any());
    }

    @Test
    void shouldRejectPyramidLobbyWithMoreThanTwoPlayerSlots() {
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        LobbyValidationException ex = assertThrows(LobbyValidationException.class,
                () -> service.createLobby(createLobbyRequest("pyramid", 2, 3)).await().indefinitely());

        assertTrue(ex.getMessage().contains("supports between 2 and 2"));
        verify(cubeInfoService, never()).getCubeInfo(anyString());
        verify(dbHandler, never()).insertLobby(any());
    }

    @Test
    void shouldRejectLobbyWithoutCubeID() {
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);
        CreateLobbyRequest request = new CreateLobbyRequest(
                "pyramid", Map.of(), "host-1", "Host", 2, 2);

        LobbyValidationException ex = assertThrows(LobbyValidationException.class,
                () -> service.createLobby(request).await().indefinitely());

        assertTrue(ex.getMessage().contains("cubeID is required"));
        verify(dbHandler, never()).insertLobby(any());
    }

    @Test
    void shouldRejectInvalidCubeID() {
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);
        CreateLobbyRequest request = new CreateLobbyRequest(
                "pyramid", Map.of("cubeID", "not a cube"), "host-1", "Host", 2, 2);

        LobbyValidationException ex = assertThrows(LobbyValidationException.class,
                () -> service.createLobby(request).await().indefinitely());

        assertTrue(ex.getMessage().contains("cubeID in lobby config is invalid"));
        verify(cubeInfoService, never()).getCubeInfo(anyString());
        verify(dbHandler, never()).insertLobby(any());
    }

    @Test
    void shouldRejectInvertedPlayerBounds() {
        service = new LobbyService(dbHandler, instanceOf(classicHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        LobbyValidationException ex = assertThrows(LobbyValidationException.class,
                () -> service.createLobby(createLobbyRequest("classic", 8, 4)).await().indefinitely());

        assertTrue(ex.getMessage().contains("minPlayers must be less than or equal to maxPlayers"));
        verify(cubeInfoService, never()).getCubeInfo(anyString());
    }

    @Test
    void shouldKeepExplicitPlayerOverridesOnLobbyCreation() {
        when(dbHandler.lobbyExists(anyString())).thenReturn(Uni.createFrom().item(false));
        service = new LobbyService(dbHandler, instanceOf(classicHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        JoinLobbyResponse response = service.createLobby(createLobbyRequest("classic", 4, 8)).await().indefinitely();

        assertEquals(4, response.lobby().getMinPlayers());
        assertEquals(8, response.lobby().getMaxPlayers());
    }

    @Test
    void shouldRejectStartWhenCallerIsNotHost() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.startGame("ABC12", new StartGameRequest("some-other-token")).await().indefinitely());

        assertEquals("Only the host can start the game", ex.getMessage());
        verify(dbHandler, never()).updateLobby(any());
    }

    @Test
    void shouldRejectJoinWhenAccountAlreadyInLobby() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.joinLobby("ABC12", new JoinLobbyRequest("acc-0", "New Name")).await().indefinitely());

        assertEquals("Already in lobby", ex.getMessage());
    }

    @Test
    void shouldRejectJoinWhenDisplayNameAlreadyTakenCaseInsensitive() {
        Lobby lobby = lobby("pyramid", 2, 2, 1);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.joinLobby("ABC12", new JoinLobbyRequest("acc-9", "  p0  ")).await().indefinitely());

        assertEquals("That name is already taken in this lobby", ex.getMessage());
    }

    @Test
    void shouldRejectJoinWhenLobbyIsFull() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.joinLobby("ABC12", new JoinLobbyRequest("acc-9", "New Name")).await().indefinitely());

        assertEquals("Lobby is full", ex.getMessage());
    }

    @Test
    void shouldRejectJoinWhenDisplayNameIsBlank() {
        Lobby lobby = lobby("pyramid", 2, 2, 1);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.joinLobby("ABC12", new JoinLobbyRequest(null, "   ")).await().indefinitely());

        assertEquals("displayName cannot be blank", ex.getMessage());
    }

    @Test
    void shouldJoinLobbyWithTrimmedName() {
        Lobby lobby = lobby("pyramid", 2, 2, 1);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        JoinLobbyResponse response = service.joinLobby("ABC12", new JoinLobbyRequest("acc-9", "  New Player  "))
                .await().indefinitely();

        assertEquals(2, response.lobby().getPlayers().size());
        LobbyPlayer joined = response.lobby().getPlayers().get(1);
        assertEquals("New Player", joined.getDisplayName());
        assertEquals(response.playerToken(), joined.getPlayerToken());
        assertNull(response.lobby().getHostAloneSince());
        verify(dbHandler).updateLobby(lobby);
    }

    @Test
    void shouldRejectKickWhenNotHost() {
        Lobby lobby = lobbyWithHost("host-1", new LobbyPlayer(null, "Guest", 1, "tok-guest", Instant.now()));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.kickPlayer("ABC12", new KickPlayerRequest("someone-else", 1)).await().indefinitely());

        assertEquals("Only the host can kick players", ex.getMessage());
        verify(dbHandler, never()).updateLobby(any());
    }

    @Test
    void shouldRejectKickWhenTargetSlotNotFound() {
        Lobby lobby = lobbyWithHost("host-1", new LobbyPlayer(null, "Guest", 1, "tok-guest", Instant.now()));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.kickPlayer("ABC12", new KickPlayerRequest("tok-host", 99)).await().indefinitely());

        assertTrue(ex.getMessage().contains("not found in lobby ABC12"));
    }

    @Test
    void shouldRejectKickWhenTargetIsHost() {
        Lobby lobby = lobbyWithHost("host-1", new LobbyPlayer(null, "Guest", 1, "tok-guest", Instant.now()));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.kickPlayer("ABC12", new KickPlayerRequest("tok-host", 0)).await().indefinitely());

        assertEquals("The host cannot be kicked from the lobby", ex.getMessage());
    }

    @Test
    void shouldRejectKickWhenLobbyNotWaiting() {
        Lobby lobby = lobbyWithHost("host-1", new LobbyPlayer(null, "Guest", 1, "tok-guest", Instant.now()));
        lobby.setStatus(LobbyStatus.STARTED);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.kickPlayer("ABC12", new KickPlayerRequest("tok-host", 1)).await().indefinitely());

        assertTrue(ex.getMessage().contains("in status STARTED"));
    }

    @Test
    void shouldKickPlayerAndStartHostAloneClockWhenOnlyHostRemains() {
        Lobby lobby = lobbyWithHost("host-1", new LobbyPlayer(null, "Guest", 1, "tok-guest", Instant.now()));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        Lobby result = service.kickPlayer("ABC12", new KickPlayerRequest("tok-host", 1)).await().indefinitely();

        assertEquals(1, result.getPlayers().size());
        assertEquals("host-1", result.getPlayers().get(0).getAccountID());
        assertNotNull(result.getHostAloneSince());
        verify(dbHandler).updateLobby(lobby);
    }

    @Test
    void shouldKickPlayerWithoutStartingHostAloneClockWhenOthersRemain() {
        Lobby lobby = lobbyWithHost("host-1",
                new LobbyPlayer(null, "Guest", 1, "tok-guest-1", Instant.now()),
                new LobbyPlayer(null, "Guest 2", 2, "tok-guest-2", Instant.now()));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        Lobby result = service.kickPlayer("ABC12", new KickPlayerRequest("tok-host", 1)).await().indefinitely();

        assertEquals(2, result.getPlayers().size());
        assertNull(result.getHostAloneSince());
    }

    @Test
    void shouldLeaveLobbyByToken() {
        Lobby lobby = lobbyWithHost("host-1", new LobbyPlayer(null, "Guest", 1, "tok-guest", Instant.now()));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        Lobby result = service.leaveLobby("ABC12", new LeaveLobbyRequest("tok-guest")).await().indefinitely();

        assertEquals(1, result.getPlayers().size());
        assertEquals("host-1", result.getPlayers().get(0).getAccountID());
        assertNotNull(result.getHostAloneSince());
        verify(dbHandler).updateLobby(lobby);
    }

    @Test
    void shouldDeleteLobbyWhenHostLeaves() {
        Lobby lobby = lobbyWithHost("host-1", new LobbyPlayer(null, "Guest", 1, "tok-guest", Instant.now()));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        Lobby result = service.leaveLobby("ABC12", new LeaveLobbyRequest("tok-host")).await().indefinitely();

        assertEquals("ABC12", result.getLobbyCode());
        verify(dbHandler).deleteLobby("ABC12");
        verify(dbHandler, never()).updateLobby(any());
        verify(eventHub).broadcastClosed("ABC12", "Lobby closed because the host left");
        verify(directoryHub).removed("ABC12");
    }

    @Test
    void shouldDeleteLobbyWhenHostIsRemovedAsStale() {
        Lobby lobby = lobby("pyramid", 2, 3, 2);
        lobby.getPlayers().get(0).setLastPollAt(Instant.now().minus(Duration.ofMinutes(5)));
        lobby.getPlayers().get(1).setLastPollAt(Instant.now());
        when(dbHandler.findLobbiesByStatus(LobbyStatus.WAITING))
                .thenReturn(Uni.createFrom().item(List.of(lobby)));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        service.heartbeatCleanup().await().indefinitely();

        verify(dbHandler).deleteLobby("ABC12");
        verify(dbHandler, never()).updateLobby(any());
        verify(eventHub).broadcastClosed("ABC12", "Lobby closed after host inactivity");
        verify(directoryHub).removed("ABC12");
    }

    @Test
    void shouldListWaitingLobbiesNewestFirstWithFilters() {
        Instant now = Instant.now();
        Lobby older = lobby("pyramid", 2, 4, 2);
        older.setLobbyCode("OLDER01");
        older.setCreatedAt(now.minusSeconds(60));
        older.setCreatorDisplayName("Old Host");
        older.setConfig(Map.of("cubeID", " cube-1 ", "cubeName", " Old Cube "));

        Lobby newer = lobby("classic", 4, 12, 4);
        newer.setLobbyCode("NEWER01");
        newer.setCreatedAt(now);
        newer.setPrivateLobby(true);

        Lobby full = lobby("pyramid", 2, 2, 2);
        full.setLobbyCode("FULL001");
        full.setCreatedAt(now.minusSeconds(30));
        full.setConfig(Map.of("cubeID", 5, "cubeName", " "));

        when(dbHandler.findLobbiesByStatus(LobbyStatus.WAITING))
                .thenReturn(Uni.createFrom().item(List.of(older, newer, full)));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        var all = service.listLobbies(null, false, 10).await().indefinitely();
        assertEquals(List.of("NEWER01", "FULL001", "OLDER01"),
                all.stream().map(s -> s.lobbyCode()).toList());
        assertEquals("Old Host", all.get(2).creatorDisplayName());
        assertEquals("cube-1", all.get(2).cubeID());
        assertEquals("Old Cube", all.get(2).cubeName());
        assertNull(all.get(1).cubeID());
        assertNull(all.get(1).cubeName());
        assertTrue(all.get(0).privateLobby());
        assertEquals(8, all.get(0).vacantSlots());

        var filtered = service.listLobbies("PYRAMID", true, 10).await().indefinitely();
        assertEquals(List.of("OLDER01"), filtered.stream().map(s -> s.lobbyCode()).toList());
    }

    @Test
    void shouldRejectLeaveWhenTokenDoesNotMatchAnyPlayer() {
        Lobby lobby = lobbyWithHost("host-1", new LobbyPlayer(null, "Guest", 1, "tok-guest", Instant.now()));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.leaveLobby("ABC12", new LeaveLobbyRequest("some-other-token")).await().indefinitely());

        assertTrue(ex.getMessage().contains("No player in lobby ABC12 matches the provided token"));
        verify(dbHandler, never()).updateLobby(any());
    }

    @Test
    void shouldPersistHeartbeatWhenPollingWithToken() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        when(dbHandler.touchPlayer(eq("ABC12"), eq("tok-0"), any(Instant.class)))
                .thenReturn(Uni.createFrom().voidItem());
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        service.getLobby("ABC12", "tok-0").await().indefinitely();

        verify(dbHandler).touchPlayer(eq("ABC12"), eq("tok-0"), any(Instant.class));
    }

    @Test
    void shouldNotWriteHeartbeatWithoutPlayerToken() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        service.getLobby("ABC12", null).await().indefinitely();

        verify(dbHandler, never()).touchPlayer(anyString(), anyString(), any(Instant.class));
    }

    @Test
    void shouldRejectLeaveWithoutToken() {
        Lobby lobby = lobbyWithHost("host-1", new LobbyPlayer(null, "Guest", 1, "tok-guest", Instant.now()));
        when(dbHandler.findByCode("ABC12")).thenReturn(Uni.createFrom().item(lobby));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.leaveLobby("ABC12", new LeaveLobbyRequest(null)).await().indefinitely());

        assertEquals("playerToken is required to leave the lobby", ex.getMessage());
        verify(dbHandler, never()).updateLobby(any());
    }

    @Test
    void shouldPersistHostAloneClockOnHeartbeatSweep() {
        Lobby lobby = lobby("pyramid", 2, 2, 1);
        lobby.getPlayers().get(0).setLastPollAt(Instant.now());
        when(dbHandler.findLobbiesByStatus(LobbyStatus.WAITING))
                .thenReturn(Uni.createFrom().item(List.of(lobby)));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        service.heartbeatCleanup().await().indefinitely();

        assertNotNull(lobby.getHostAloneSince());
        verify(dbHandler).updateLobby(lobby);
    }

    @Test
    void shouldClearHostAloneClockWhenAnotherPlayerIsPresent() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        lobby.getPlayers().forEach(player -> player.setLastPollAt(Instant.now()));
        lobby.setHostAloneSince(Instant.now().minus(Duration.ofMinutes(10)));
        when(dbHandler.findLobbiesByStatus(LobbyStatus.WAITING))
                .thenReturn(Uni.createFrom().item(List.of(lobby)));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        service.heartbeatCleanup().await().indefinitely();

        assertNull(lobby.getHostAloneSince());
        verify(dbHandler).updateLobby(lobby);
    }

    @Test
    void shouldDeleteLobbyWhenHostAloneTimeoutExceeded() {
        Lobby lobby = lobby("pyramid", 2, 2, 1);
        lobby.getPlayers().get(0).setLastPollAt(Instant.now());
        lobby.setHostAloneSince(Instant.now().minus(Duration.ofMinutes(6)));
        when(dbHandler.findLobbiesByStatus(LobbyStatus.WAITING))
                .thenReturn(Uni.createFrom().item(List.of(lobby)));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        service.heartbeatCleanup().await().indefinitely();

        verify(dbHandler).deleteLobby("ABC12");
        verify(dbHandler, never()).updateLobby(any());
        verify(eventHub).broadcastClosed("ABC12", "Lobby closed after inactivity");
    }

    @Test
    void shouldDeleteLobbiesOlderThanMaxLifetime() {
        Lobby lobby = lobby("pyramid", 2, 2, 2);
        when(dbHandler.findLobbiesCreatedBefore(any(Instant.class)))
                .thenReturn(Uni.createFrom().item(List.of(lobby)));
        service = new LobbyService(dbHandler, instanceOf(pyramidHandler), eventHub, directoryHub, cleanupSettings, cubeInfoService);

        service.maxLifetimeCleanup().await().indefinitely();

        verify(dbHandler).deleteLobby("ABC12");
        verify(eventHub).broadcastClosed("ABC12", "Lobby expired");
    }

    private Lobby lobbyWithHost(final String hostAccountID, final LobbyPlayer... others) {
        List<LobbyPlayer> players = new java.util.ArrayList<>();
        players.add(new LobbyPlayer(hostAccountID, "Host", 0, "tok-host", Instant.now()));
        players.addAll(java.util.List.of(others));
        return new Lobby(
                "ABC12",
                "pyramid",
                Map.of("cubeID", "cube-1"),
                hostAccountID,
                players,
                2,
                2,
                null,
                LobbyStatus.WAITING,
                Instant.now(),
                null);
    }

    @SuppressWarnings("unchecked")
    private Instance<DraftTypeHandler> instanceOf(final DraftTypeHandler... handlers) {
        Instance<DraftTypeHandler> instance = mock(Instance.class);
        lenient().when(instance.stream()).thenReturn(List.of(handlers).stream());
        return instance;
    }

    private CreateLobbyRequest createLobbyRequest(final String draftType,
                                                  final Integer minPlayers,
                                                  final Integer maxPlayers) {
        return createLobbyRequest(draftType, minPlayers, maxPlayers, "host-1", "Host");
    }

    private CreateLobbyRequest createLobbyRequest(final String draftType,
                                                  final Integer minPlayers,
                                                  final Integer maxPlayers,
                                                  final String hostAccountID,
                                                  final String hostDisplayName) {
        return new CreateLobbyRequest(draftType, Map.of("cubeID", "cube-1"), hostAccountID, hostDisplayName,
                minPlayers, maxPlayers);
    }

    private Lobby privateLobby(final String passkey) {
        Lobby lobby = lobby("pyramid", 2, 3, 1);
        PasskeyHasher.HashedPasskey hashed = PasskeyHasher.hash(passkey);
        lobby.setPrivateLobby(true);
        lobby.setPasskeySalt(hashed.salt());
        lobby.setPasskeyHash(hashed.hash());
        return lobby;
    }

    private Lobby lobby(final String draftType, final int minPlayers, final int maxPlayers, final int playerCount) {
        List<LobbyPlayer> players = new java.util.ArrayList<>(java.util.stream.IntStream.range(0, playerCount)
                .mapToObj(i -> new LobbyPlayer("acc-" + i, "P" + i, i, "tok-" + i, Instant.now()))
                .toList());
        return new Lobby(
                "ABC12",
                draftType,
                Map.of("cubeID", "cube-1"),
                "acc-0",
                players,
                minPlayers,
                maxPlayers,
                null,
                LobbyStatus.WAITING,
                Instant.now(),
                null);
    }
}
