package org.magic.common.api;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * Aggregate game counts for a draft format.
 *
 * @param gameType       the draft type ({@code pyramid}, {@code classic}, or {@code burn})
 * @param totalGames     every persisted game of this type, regardless of state
 * @param gamesCompleted games whose state is {@code GAME_COMPLETE}
 */
@JsonPropertyOrder({"gameType", "totalGames", "gamesCompleted"})
public record DraftGameStats(
        String gameType,
        long totalGames,
        long gamesCompleted) {
}
