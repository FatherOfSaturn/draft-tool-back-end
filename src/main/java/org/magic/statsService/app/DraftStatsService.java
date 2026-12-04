package org.magic.statsService.app;

import java.util.Locale;

import org.magic.accountService.app.AccountDbHandler;
import org.magic.burnDraft.app.GameCoordination.BurnDraftDbHandler;
import org.magic.classicDraft.app.GameCoordination.ClassicDraftDbHandler;
import org.magic.common.api.DraftGameStats;
import org.magic.common.game.GameState;
import org.magic.pyramidDraft.app.GameCoordination.PyramidDraftDbHandler;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Read-only aggregate statistics across the draft formats and the account
 * collection. Counts are delegated to each feature's MongoDB repository so the
 * stats endpoint does not need to know the persisted document shapes.
 */
@ApplicationScoped
public class DraftStatsService {

    public static final String PYRAMID = "pyramid";
    public static final String CLASSIC = "classic";
    public static final String BURN = "burn";

    private final PyramidDraftDbHandler pyramidGames;
    private final ClassicDraftDbHandler classicGames;
    private final BurnDraftDbHandler burnGames;
    private final AccountDbHandler accounts;

    @Inject
    public DraftStatsService(final PyramidDraftDbHandler pyramidGames,
                             final ClassicDraftDbHandler classicGames,
                             final BurnDraftDbHandler burnGames,
                             final AccountDbHandler accounts) {
        this.pyramidGames = pyramidGames;
        this.classicGames = classicGames;
        this.burnGames = burnGames;
        this.accounts = accounts;
    }

    /**
     * Returns stats for a draft type. Accepted values are {@code pyramid},
     * {@code classic}, and {@code burn}, case-insensitively.
     *
     * @param draftType the draft format name
     * @return the aggregate counts, or a failed Uni with {@link IllegalArgumentException}
     *         when the type is missing or unsupported
     */
    public Uni<DraftGameStats> getStats(final String draftType) {
        if (draftType == null || draftType.isBlank()) {
            return Uni.createFrom().failure(new IllegalArgumentException("draftType is required"));
        }
        return switch (draftType.trim().toLowerCase(Locale.ROOT)) {
            case PYRAMID -> getPyramidStats();
            case CLASSIC -> getClassicStats();
            case BURN -> getBurnStats();
            default -> Uni.createFrom().failure(
                    new IllegalArgumentException("Unsupported draft type: " + draftType));
        };
    }

    public Uni<DraftGameStats> getPyramidStats() {
        return stats(PYRAMID, pyramidGames.count(),
                pyramidGames.count("gameState = ?1", GameState.GAME_COMPLETE));
    }

    public Uni<DraftGameStats> getClassicStats() {
        return stats(CLASSIC, classicGames.count(),
                classicGames.count("gameState = ?1", GameState.GAME_COMPLETE));
    }

    public Uni<DraftGameStats> getBurnStats() {
        return stats(BURN, burnGames.count(),
                burnGames.count("gameState = ?1", GameState.GAME_COMPLETE));
    }

    public Uni<Long> getAccountCount() {
        return accounts.count();
    }

    private static Uni<DraftGameStats> stats(final String gameType,
                                             final Uni<Long> totalGames,
                                             final Uni<Long> gamesCompleted) {
        return Uni.combine().all().unis(totalGames, gamesCompleted).asTuple()
                .map(counts -> new DraftGameStats(
                        gameType, counts.getItem1(), counts.getItem2()));
    }
}
