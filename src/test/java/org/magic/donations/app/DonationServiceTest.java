package org.magic.donations.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.magic.accountService.app.AccountDbHandler;
import org.magic.donations.api.Donation;
import org.magic.donations.app.DonationService.DonationSummary;
import org.magic.donations.external.StripeGateway;
import org.magic.donations.external.StripeGateway.StripeEvent;
import org.magic.donations.external.StripeGateway.StripeEventData;
import org.magic.donations.external.StripeGateway.StripeGatewayException;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.smallrye.mutiny.Uni;
import jakarta.ws.rs.BadRequestException;

@ExtendWith(MockitoExtension.class)
class DonationServiceTest {

    @Mock
    StripeGateway stripe;
    @Mock
    DonationDbHandler dbHandler;
    @Mock
    AccountDbHandler accountDbHandler;

    DonationService service;

    @BeforeEach
    void setup() {
        service = new DonationService(stripe, dbHandler, accountDbHandler, 100, 100000);
    }

    private static StripeEvent checkoutEvent(String sessionId, String accountID, String paymentStatus) {
        return new StripeEvent("checkout.session.completed", new StripeEventData(
                sessionId, "pi_123", accountID, 5000L, null, "usd", paymentStatus));
    }

    // ---- createCheckoutUrl ----

    @Test
    void shouldCreateCheckoutUrlForValidAmount() {
        when(stripe.createCheckoutSession(5000L, "acc-1", "a@example.com"))
                .thenReturn(Uni.createFrom().item("https://checkout.stripe.com/x"));

        assertEquals("https://checkout.stripe.com/x",
                service.createCheckoutUrl(5000L, "acc-1", "a@example.com").await().indefinitely());
    }

    @Test
    void shouldRejectAmountBelowMinimum() {
        assertThrows(BadRequestException.class,
                () -> service.createCheckoutUrl(99, null, null));
        verifyNoInteractions(stripe);
    }

    @Test
    void shouldRejectAmountAboveMaximum() {
        assertThrows(BadRequestException.class,
                () -> service.createCheckoutUrl(100001, null, null));
        verifyNoInteractions(stripe);
    }

    @Test
    void shouldAcceptBoundaryAmounts() {
        when(stripe.createCheckoutSession(anyLong(), any(), any()))
                .thenReturn(Uni.createFrom().item("url"));

        service.createCheckoutUrl(100, null, null).await().indefinitely();
        service.createCheckoutUrl(100000, null, null).await().indefinitely();

        verify(stripe, times(2)).createCheckoutSession(anyLong(), any(), any());
    }

    // ---- recordCheckout ----

    @Test
    void shouldRecordPaidCheckoutAndFlagDonor() {
        Donation donation = Donation.builder().stripeSessionId("cs_1").build();
        when(dbHandler.insertIfAbsent(any(Donation.class)))
                .thenReturn(Uni.createFrom().item(true));
        when(accountDbHandler.markDonor("acc-1")).thenReturn(Uni.createFrom().item(true));

        service.recordCheckout(checkoutEvent("cs_1", "acc-1", "paid")).await().indefinitely();

        var captor = ArgumentCaptor.forClass(Donation.class);
        verify(dbHandler).insertIfAbsent(captor.capture());
        Donation saved = captor.getValue();
        assertEquals("cs_1", saved.getStripeSessionId());
        assertEquals("pi_123", saved.getPaymentIntentId());
        assertEquals("acc-1", saved.getAccountID());
        assertEquals(5000L, saved.getAmountCents());
        assertEquals(0L, saved.getRefundedCents());
        assertEquals("usd", saved.getCurrency());
        assertEquals("succeeded", saved.getStatus());
        assertNotNull(saved.getCreatedAt());
        verify(accountDbHandler).markDonor("acc-1");
    }

    @Test
    void shouldIgnoreUnpaidCheckoutSessions() {
        service.recordCheckout(checkoutEvent("cs_1", "acc-1", "unpaid")).await().indefinitely();

        verifyNoInteractions(dbHandler);
        verifyNoInteractions(accountDbHandler);
    }

    @Test
    void shouldRecordAnonymousDonationWithoutFlagging() {
        when(dbHandler.insertIfAbsent(any(Donation.class)))
                .thenReturn(Uni.createFrom().item(true));

        service.recordCheckout(checkoutEvent("cs_2", null, "paid")).await().indefinitely();

        var captor = ArgumentCaptor.forClass(Donation.class);
        verify(dbHandler).insertIfAbsent(captor.capture());
        assertNull(captor.getValue().getAccountID());
        verifyNoInteractions(accountDbHandler);
    }

    @Test
    void shouldTolerateDuplicateWebhookDelivery() {
        when(dbHandler.insertIfAbsent(any(Donation.class)))
                .thenReturn(Uni.createFrom().item(false));
        when(accountDbHandler.markDonor("acc-1")).thenReturn(Uni.createFrom().item(true));

        // Replayed checkout.session.completed: no second document, donor flag still ensured.
        service.recordCheckout(checkoutEvent("cs_1", "acc-1", "paid")).await().indefinitely();

        verify(dbHandler, times(1)).insertIfAbsent(any(Donation.class));
        verify(accountDbHandler).markDonor("acc-1");
    }

    @Test
    void shouldWarnButNotFailWhenDonorAccountIsUnknown() {
        when(dbHandler.insertIfAbsent(any(Donation.class)))
                .thenReturn(Uni.createFrom().item(true));
        when(accountDbHandler.markDonor("ghost")).thenReturn(Uni.createFrom().item(false));

        // Unknown accountID must not fail the webhook (Stripe would retry a 500 forever).
        service.recordCheckout(checkoutEvent("cs_3", "ghost", "paid")).await().indefinitely();

        verify(accountDbHandler).markDonor("ghost");
    }

    @Test
    void shouldSurviveDonorFlagFailure() {
        when(dbHandler.insertIfAbsent(any(Donation.class)))
                .thenReturn(Uni.createFrom().item(true));
        when(accountDbHandler.markDonor("acc-1"))
                .thenReturn(Uni.createFrom().failure(new IllegalStateException("db down")));

        service.recordCheckout(checkoutEvent("cs_1", "acc-1", "paid")).await().indefinitely();

        verify(dbHandler).insertIfAbsent(any(Donation.class));
    }

    // ---- refunds / disputes ----

    @Test
    void shouldApplyFullRefund() {
        Donation donation = Donation.builder()
                .id("d1").paymentIntentId("pi_123").amountCents(5000).refundedCents(0)
                .status("succeeded").build();
        when(dbHandler.findByPaymentIntentId("pi_123"))
                .thenReturn(Uni.createFrom().item(donation));

        StripeEventData refund = new StripeEventData(
                null, "pi_123", null, null, 5000L, "usd", null);
        service.applyRefund(refund).await().indefinitely();

        verify(dbHandler).applyRefund("pi_123", 5000L, "refunded");
    }

    @Test
    void shouldApplyPartialRefund() {
        Donation donation = Donation.builder()
                .id("d1").paymentIntentId("pi_123").amountCents(5000).refundedCents(0)
                .status("succeeded").build();
        when(dbHandler.findByPaymentIntentId("pi_123"))
                .thenReturn(Uni.createFrom().item(donation));

        StripeEventData refund = new StripeEventData(
                null, "pi_123", null, null, 2000L, "usd", null);
        service.applyRefund(refund).await().indefinitely();

        verify(dbHandler).applyRefund("pi_123", 2000L, "partially_refunded");
    }

    @Test
    void shouldIgnoreRefundWithoutPaymentIntent() {
        service.applyRefund(new StripeEventData(null, null, null, null, 100L, "usd", null))
                .await().indefinitely();

        verifyNoInteractions(dbHandler);
    }

    @Test
    void shouldSwallowRefundForUnknownPayment() {
        when(dbHandler.findByPaymentIntentId("pi_missing"))
                .thenReturn(Uni.createFrom().failure(
                        new IllegalStateException("No donation recorded for payment intent pi_missing")));

        StripeEventData refund = new StripeEventData(
                null, "pi_missing", null, null, 100L, "usd", null);
        service.applyRefund(refund).await().indefinitely();

        verify(dbHandler, never()).applyRefund(anyString(), anyLong(), anyString());
    }

    @Test
    void shouldFlagDispute() {
        Donation donation = Donation.builder()
                .id("d1").paymentIntentId("pi_123").amountCents(5000).build();
        when(dbHandler.findByPaymentIntentId("pi_123"))
                .thenReturn(Uni.createFrom().item(donation));

        StripeEventData dispute = new StripeEventData(
                null, "pi_123", null, 5000L, null, "usd", null);
        service.flagDispute(dispute).await().indefinitely();

        verify(dbHandler).markDisputed("pi_123");
    }

    // ---- summaries ----

    @Test
    void shouldSummarizeDonor() {
        when(dbHandler.lifetimeNetCents("acc-1")).thenReturn(Uni.createFrom().item(3000L));

        DonationSummary summary = service.summaryFor("acc-1").await().indefinitely();

        assertTrue(summary.donor());
        assertEquals(3000L, summary.lifetimeCents());
        assertEquals("usd", summary.currency());
    }

    @Test
    void shouldReportNonDonorWhenNetIsZero() {
        when(dbHandler.lifetimeNetCents("acc-2")).thenReturn(Uni.createFrom().item(0L));

        DonationSummary summary = service.summaryFor("acc-2").await().indefinitely();

        assertFalse(summary.donor());
        assertEquals(0L, summary.lifetimeCents());
    }

    // ---- admin stats ----

    @Test
    void shouldBuildAdminStats() {
        when(dbHandler.totalNetCents()).thenReturn(Uni.createFrom().item(50000L));
        when(dbHandler.currentMonthlyNetCents(any(Instant.class)))
                .thenReturn(Uni.createFrom().item(4000L));

        var stats = service.adminStats().await().indefinitely();

        assertEquals(50000L, stats.totalDonatedCents());
        assertEquals(4000L, stats.currentMonthlyCents());
    }
}
