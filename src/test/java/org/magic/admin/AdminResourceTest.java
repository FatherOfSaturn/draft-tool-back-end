package org.magic.admin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.magic.accountService.api.Account;
import org.magic.accountService.api.Deck;
import org.magic.accountService.app.AccountDbHandler;
import org.magic.accountService.app.DeckDbHandler;
import org.magic.accountService.app.GameHistoryService;
import org.magic.common.api.DraftGameStats;
import org.magic.common.api.admin.AdminCheckResponse;
import org.magic.common.api.admin.DonationStatsResponse;
import org.magic.common.api.admin.ScryfallCacheStatusResponse;
import org.magic.common.external.ScryfallBulkDataService;
import org.magic.common.game.GameState;
import org.magic.donations.app.DonationService;
import org.magic.pyramidDraft.app.GameCoordination.GameCoordinationWorker;
import org.magic.statsService.app.DraftStatsService;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.smallrye.mutiny.Uni;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

@ExtendWith(MockitoExtension.class)
class AdminResourceTest {

    @Mock
    GameCoordinationWorker gameWorker;
    @Mock
    ScryfallBulkDataService bulkDataService;
    @Mock
    AccountDbHandler accountDbHandler;
    @Mock
    DeckDbHandler deckDbHandler;
    @Mock
    GameHistoryService gameHistoryService;
    @Mock
    DraftStatsService draftStatsService;
    @Mock
    DonationService donationService;

    AdminResource resource;

    @BeforeEach
    void setup() {
        resource = new AdminResource(gameWorker, bulkDataService, accountDbHandler, deckDbHandler,
                gameHistoryService, draftStatsService, donationService);
    }

    @Test
    void shouldGetDraftStats() {
        var stats = new DraftGameStats("pyramid", 100, 40);
        when(draftStatsService.getStats("pyramid")).thenReturn(Uni.createFrom().item(stats));

        DraftGameStats result = resource.getDraftStats("pyramid").await().indefinitely();

        assertEquals(stats, result);
    }

    @Test
    void shouldReturn400ForUnknownDraftType() {
        when(draftStatsService.getStats("sealed")).thenReturn(
                Uni.createFrom().failure(new IllegalArgumentException("Unsupported draft type: sealed")));

        WebApplicationException ex = assertThrows(WebApplicationException.class,
                () -> resource.getDraftStats("sealed").await().indefinitely());

        assertEquals(400, ex.getResponse().getStatus());
    }

    @Test
    void shouldGetAccountCount() {
        when(draftStatsService.getAccountCount()).thenReturn(Uni.createFrom().item(7L));

        assertEquals(7L, resource.getAccountCount().await().indefinitely());
    }

    @Test
    void shouldGetDonationSummary() {
        when(donationService.adminStats()).thenReturn(Uni.createFrom().item(
                new DonationStatsResponse(5000, 4000)));

        DonationStatsResponse stats = resource.getDonationSummary().await().indefinitely();

        assertEquals(5000, stats.totalDonatedCents());
        assertEquals(4000, stats.currentMonthlyCents());
    }

    @Test
    void shouldGetAdminStatus() {
        Response response = resource.getAdminStatus();

        assertEquals(200, response.getStatus());
        var check = (AdminCheckResponse) response.getEntity();
        assertTrue(check.isAdmin());
    }

    @Test
    void shouldGetAccountByIDWhenFound() {
        var account = new Account();
        account.setAccountID("acc-1");
        account.setDisplayName("Alice");

        when(accountDbHandler.findByIdOptional("acc-1")).thenReturn(Uni.createFrom().item(Optional.of(account)));

        Account result = resource.getAccountByID("acc-1").await().indefinitely();

        assertEquals("acc-1", result.getAccountID());
        assertEquals("Alice", result.getDisplayName());
    }

    @Test
    void shouldReturn404ForMissingAccountLookup() {
        when(accountDbHandler.findByIdOptional("missing")).thenReturn(Uni.createFrom().item(Optional.empty()));

        assertThrows(WebApplicationException.class,
                () -> resource.getAccountByID("missing").await().indefinitely());
    }

    @Test
    void shouldGetGameHistoryByID() {
        when(gameHistoryService.getGameHistoryByAccountID("acc-1")).thenReturn(Uni.createFrom().item(List.of()));

        List<org.magic.accountService.api.GameHistoryEntry> result =
                resource.getGameHistoryByID("acc-1").await().indefinitely();

        assertNotNull(result);
    }

    @Test
    void shouldGetDecksByID() {
        var deck = new Deck();
        deck.setDeckID("deck-1");
        deck.setAccountID("acc-1");

        when(deckDbHandler.findByAccountID("acc-1")).thenReturn(Uni.createFrom().item(List.of(deck)));

        List<Deck> result = resource.getDecksByID("acc-1").await().indefinitely();

        assertEquals(1, result.size());
        assertEquals("deck-1", result.get(0).getDeckID());
    }

    @Test
    void shouldDeleteDeckByIDWhenOwned() {
        var deck = new Deck();
        deck.setDeckID("deck-1");
        deck.setAccountID("acc-1");

        when(deckDbHandler.findByIdOptional("deck-1")).thenReturn(Uni.createFrom().item(Optional.of(deck)));
        lenient().when(deckDbHandler.deleteDeck("deck-1")).thenReturn(Uni.createFrom().voidItem());
        lenient().when(accountDbHandler.removeDeckFromAccount("acc-1", "deck-1"))
                .thenReturn(Uni.createFrom().voidItem());

        Response response = resource.deleteDeckByID("acc-1", "deck-1").await().indefinitely();

        assertEquals(204, response.getStatus());
        verify(deckDbHandler).deleteDeck("deck-1");
        verify(accountDbHandler).removeDeckFromAccount("acc-1", "deck-1");
    }

    @Test
    void shouldReturn404WhenDeletingMissingDeck() {
        when(deckDbHandler.findByIdOptional("deck-1")).thenReturn(Uni.createFrom().item(Optional.empty()));

        Response response = resource.deleteDeckByID("acc-1", "deck-1").await().indefinitely();

        assertEquals(404, response.getStatus());
        verify(deckDbHandler, never()).deleteDeck(any());
    }

    @Test
    void shouldReturn404WhenDeletingDeckOfAnotherAccount() {
        var deck = new Deck();
        deck.setDeckID("deck-1");
        deck.setAccountID("acc-other");

        when(deckDbHandler.findByIdOptional("deck-1")).thenReturn(Uni.createFrom().item(Optional.of(deck)));
        lenient().when(deckDbHandler.deleteDeck("deck-1")).thenReturn(Uni.createFrom().voidItem());
        lenient().when(accountDbHandler.removeDeckFromAccount("acc-1", "deck-1"))
                .thenReturn(Uni.createFrom().voidItem());

        Response response = resource.deleteDeckByID("acc-1", "deck-1").await().indefinitely();

        assertEquals(404, response.getStatus());
        verify(deckDbHandler, never()).deleteDeck(any());
    }

    @Test
    void shouldDeleteGamesWithStatus() {
        when(gameWorker.deleteGamesWithStatus(GameState.GAME_COMPLETE)).thenReturn(Uni.createFrom().item(Response.ok(5).build()));

        Response response = resource.deleteGamesWithStatus("game_complete").await().indefinitely();

        assertEquals(200, response.getStatus());
    }

    @Test
    void shouldReturn400ForInvalidGameState() {
        WebApplicationException ex = assertThrows(WebApplicationException.class,
                () -> resource.deleteGamesWithStatus("not-a-state").await().indefinitely());

        assertEquals(400, ex.getResponse().getStatus());
    }

    @Test
    void shouldGetCacheStatus() {
        when(bulkDataService.getStatus()).thenReturn(Uni.createFrom().item(
                new ScryfallBulkDataService.CacheStatus(true, 50000, "2026-07-29T21:10:03.341+00:00", "default_cards")));
        when(bulkDataService.isEnabled()).thenReturn(true);

        Response response = resource.getCacheStatus().await().indefinitely();

        assertEquals(200, response.getStatus());
        var status = (ScryfallCacheStatusResponse) response.getEntity();
        assertTrue(status.available());
        assertEquals(50000, status.cardCount());
    }

    @Test
    void shouldTriggerCacheRefresh() throws Exception {
        when(bulkDataService.triggerRefresh()).thenReturn(Uni.createFrom().item(50000));
        when(bulkDataService.getStatus()).thenReturn(Uni.createFrom().item(
                new ScryfallBulkDataService.CacheStatus(true, 50000, "2026-07-29T21:10:03.341+00:00", "default_cards")));
        when(bulkDataService.isEnabled()).thenReturn(true);

        Response response = resource.triggerCacheRefresh().await().indefinitely();

        assertEquals(200, response.getStatus());
        var status = (ScryfallCacheStatusResponse) response.getEntity();
        assertTrue(status.available());
    }

    @Test
    void shouldHandleCacheRefreshFailure() throws Exception {
        when(bulkDataService.triggerRefresh()).thenReturn(
                Uni.createFrom().failure(new IllegalStateException("Network error")));

        Response response = resource.triggerCacheRefresh().await().indefinitely();

        assertEquals(500, response.getStatus());
    }
}
