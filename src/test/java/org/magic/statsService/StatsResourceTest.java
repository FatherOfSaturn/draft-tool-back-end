package org.magic.statsService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.magic.TestJson;
import org.magic.common.api.DraftGameStats;
import org.magic.statsService.app.DraftStatsService;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.smallrye.mutiny.Uni;
import jakarta.ws.rs.WebApplicationException;

@ExtendWith(MockitoExtension.class)
class StatsResourceTest {

    @Mock
    DraftStatsService statsService;

    StatsResource resource;

    @BeforeEach
    void setup() {
        resource = new StatsResource(statsService);
    }

    @Test
    void shouldGetDraftStats() {
        var stats = new DraftGameStats("burn", 100, 40);
        when(statsService.getStats("burn")).thenReturn(Uni.createFrom().item(stats));

        DraftGameStats result = resource.getDraftStats("burn").await().indefinitely();

        assertEquals(stats, result);
    }

    @Test
    void shouldReturn400ForUnsupportedDraftType() {
        when(statsService.getStats("sealed")).thenReturn(
                Uni.createFrom().failure(new IllegalArgumentException("Unsupported draft type: sealed")));

        WebApplicationException ex = assertThrows(WebApplicationException.class,
                () -> resource.getDraftStats("sealed").await().indefinitely());

        assertEquals(400, ex.getResponse().getStatus());
    }

    @Test
    void shouldGetAccountCount() {
        when(statsService.getAccountCount()).thenReturn(Uni.createFrom().item(123L));

        assertEquals(123L, resource.getAccountCount().await().indefinitely());
    }

    @Test
    void shouldSerializeStatsWithStableFieldNames() {
        var json = TestJson.mapper().valueToTree(new DraftGameStats("pyramid", 100, 40));

        assertEquals("pyramid", json.get("gameType").asText());
        assertEquals(100, json.get("totalGames").asLong());
        assertEquals(40, json.get("gamesCompleted").asLong());
    }
}
