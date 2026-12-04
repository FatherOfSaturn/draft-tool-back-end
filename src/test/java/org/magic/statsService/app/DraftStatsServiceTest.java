package org.magic.statsService.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.magic.accountService.app.AccountDbHandler;
import org.magic.burnDraft.app.GameCoordination.BurnDraftDbHandler;
import org.magic.classicDraft.app.GameCoordination.ClassicDraftDbHandler;
import org.magic.common.api.DraftGameStats;
import org.magic.common.game.GameState;
import org.magic.pyramidDraft.app.GameCoordination.PyramidDraftDbHandler;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.smallrye.mutiny.Uni;

@ExtendWith(MockitoExtension.class)
class DraftStatsServiceTest {

    @Mock
    PyramidDraftDbHandler pyramidGames;
    @Mock
    ClassicDraftDbHandler classicGames;
    @Mock
    BurnDraftDbHandler burnGames;
    @Mock
    AccountDbHandler accounts;

    DraftStatsService service;

    @BeforeEach
    void setup() {
        service = new DraftStatsService(pyramidGames, classicGames, burnGames, accounts);
    }

    @Test
    void shouldGetPyramidStats() {
        when(pyramidGames.count()).thenReturn(Uni.createFrom().item(10L));
        when(pyramidGames.count("gameState = ?1", GameState.GAME_COMPLETE))
                .thenReturn(Uni.createFrom().item(4L));

        DraftGameStats stats = service.getStats("Pyramid").await().indefinitely();

        assertEquals(new DraftGameStats("pyramid", 10, 4), stats);
    }

    @Test
    void shouldGetClassicStats() {
        when(classicGames.count()).thenReturn(Uni.createFrom().item(20L));
        when(classicGames.count("gameState = ?1", GameState.GAME_COMPLETE))
                .thenReturn(Uni.createFrom().item(8L));

        DraftGameStats stats = service.getStats("classic").await().indefinitely();

        assertEquals(new DraftGameStats("classic", 20, 8), stats);
    }

    @Test
    void shouldGetBurnStats() {
        when(burnGames.count()).thenReturn(Uni.createFrom().item(30L));
        when(burnGames.count("gameState = ?1", GameState.GAME_COMPLETE))
                .thenReturn(Uni.createFrom().item(12L));

        DraftGameStats stats = service.getStats("burn").await().indefinitely();

        assertEquals(new DraftGameStats("burn", 30, 12), stats);
    }

    @Test
    void shouldGetAccountCount() {
        when(accounts.count()).thenReturn(Uni.createFrom().item(99L));

        assertEquals(99L, service.getAccountCount().await().indefinitely());
    }

    @Test
    void shouldRejectNullDraftType() {
        assertThrows(IllegalArgumentException.class,
                () -> service.getStats(null).await().indefinitely());
    }

    @Test
    void shouldRejectBlankDraftType() {
        assertThrows(IllegalArgumentException.class,
                () -> service.getStats("  ").await().indefinitely());
    }

    @Test
    void shouldRejectUnsupportedDraftType() {
        assertThrows(IllegalArgumentException.class,
                () -> service.getStats("sealed").await().indefinitely());
    }
}
