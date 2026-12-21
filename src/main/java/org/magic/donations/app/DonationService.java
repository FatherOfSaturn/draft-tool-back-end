package org.magic.donations.app;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.magic.accountService.app.AccountDbHandler;
import org.magic.common.api.admin.DonationStatsResponse;
import org.magic.donations.api.Donation;
import org.magic.donations.external.StripeGateway;
import org.magic.donations.external.StripeGateway.StripeEvent;
import org.magic.donations.external.StripeGateway.StripeEventData;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;

/**
 * Donation business logic: checkout-session creation with server-side amount
 * validation, webhook event recording (idempotent), refund/dispute handling,
 * and donor summary aggregation.
 *
 * <p>The webhook is the only path that records a donation — the browser
 * redirect back from Stripe is purely UX and carries no trust.</p>
 */
@ApplicationScoped
public class DonationService {
    private static final Logger LOGGER = LogManager.getLogger(DonationService.class);

    public static final String STATUS_SUCCEEDED = "succeeded";
    public static final String STATUS_PARTIALLY_REFUNDED = "partially_refunded";
    public static final String STATUS_REFUNDED = "refunded";
    public static final String STATUS_DISPUTED = "disputed";

    private final StripeGateway stripe;
    private final DonationDbHandler dbHandler;
    private final AccountDbHandler accountDbHandler;
    private final long minCents;
    private final long maxCents;

    @Inject
    public DonationService(final StripeGateway stripe,
                           final DonationDbHandler dbHandler,
                           final AccountDbHandler accountDbHandler,
                           @ConfigProperty(name = "donation.min-cents", defaultValue = "100")
                           final long minCents,
                           @ConfigProperty(name = "donation.max-cents", defaultValue = "100000")
                           final long maxCents) {
        this.stripe = stripe;
        this.dbHandler = dbHandler;
        this.accountDbHandler = accountDbHandler;
        this.minCents = minCents;
        this.maxCents = maxCents;
    }

    /**
     * Validates the amount and creates a Stripe-hosted Checkout Session.
     * The currency and product are fixed here — never accepted from the client.
     *
     * @param amountCents the donation amount in cents
     * @param accountID   the logged-in donor's account ID, or {@code null} for anonymous
     * @param email       the logged-in donor's email, or {@code null} for anonymous
     * @return the hosted Checkout page URL to redirect to
     * @throws BadRequestException when the amount is outside the configured range
     */
    public Uni<String> createCheckoutUrl(final long amountCents, final String accountID,
                                         final String email) {
        if (amountCents < minCents || amountCents > maxCents) {
            throw new BadRequestException(
                    "Donation amount must be between " + minCents + " and " + maxCents + " cents");
        }
        return stripe.createCheckoutSession(amountCents, accountID, email);
    }

    /**
     * Records a completed checkout and flags the donor. Safe to call repeatedly
     * for the same session: the unique index on {@code stripeSessionId} makes the
     * insert a no-op on webhook retries, and the donor flag update is idempotent.
     *
     * @param event the verified {@code checkout.session.completed}-family event
     * @return a completion marker (void)
     */
    public Uni<Void> recordCheckout(final StripeEvent event) {
        StripeEventData data = event.data();
        // Payment methods with delayed confirmation (e.g. bank debits) emit
        // checkout.session.completed while still processing; only "paid" money
        // is recorded. The async_payment_succeeded event catches it later.
        if (!"paid".equals(data.paymentStatus())) {
            LOGGER.info("Checkout session {} not paid yet ({}); ignoring",
                    data.sessionId(), data.paymentStatus());
            return Uni.createFrom().voidItem();
        }
        String accountID = normalize(data.accountID());
        Donation donation = Donation.builder()
                .stripeSessionId(data.sessionId())
                .paymentIntentId(data.paymentIntentId())
                .accountID(accountID)
                .amountCents(data.amountCents() != null ? data.amountCents() : 0L)
                .refundedCents(0L)
                .currency(data.currency() != null ? data.currency() : "usd")
                .status(STATUS_SUCCEEDED)
                .createdAt(Instant.now())
                .build();
        return dbHandler.insertIfAbsent(donation)
                .chain(created -> {
                    if (created) {
                        LOGGER.info("Recorded donation {} ({} cents, account={})",
                                donation.getStripeSessionId(), donation.getAmountCents(), accountID);
                    } else {
                        LOGGER.info("Donation {} already recorded; ignoring webhook retry",
                                donation.getStripeSessionId());
                    }
                    return flagDonor(accountID, donation.getStripeSessionId());
                });
    }

    /**
     * Applies a refund event to the matching donation.
     *
     * @param data the verified {@code charge.refunded} payload
     * @return void, or a failure when no donation matches (still surfaces as a
     *         logged warning at the resource layer, not a webhook retry loop)
     */
    public Uni<Void> applyRefund(final StripeEventData data) {
        String paymentIntentId = normalize(data.paymentIntentId());
        if (paymentIntentId == null) {
            LOGGER.warn("Refund event without payment_intent; cannot match a donation");
            return Uni.createFrom().voidItem();
        }
        return dbHandler.findByPaymentIntentId(paymentIntentId)
                .chain(donation -> {
                    long refunded = data.refundedCents() != null
                            ? data.refundedCents() : donation.getAmountCents();
                    String status = refunded >= donation.getAmountCents()
                            ? STATUS_REFUNDED : STATUS_PARTIALLY_REFUNDED;
                    return dbHandler.applyRefund(donation.getId(), refunded, status)
                            .invoke(ignored -> LOGGER.info("Refund applied to donation {}: {} cents ({})",
                                    donation.getId(), refunded, status));
                })
                // A refund for a donation we never recorded (or a lookup
                // failure) must not fail the webhook: Stripe would retry a 500
                // forever and the outcome would never change.
                .onFailure().invoke(failure -> LOGGER.warn(
                        "Refund for payment intent {} not applied: {}", paymentIntentId,
                        failure.getMessage()))
                .onFailure().recoverWithUni(Uni.createFrom().voidItem());
    }

    /** Marks the matching donation as disputed. */
    public Uni<Void> flagDispute(final StripeEventData data) {
        String paymentIntentId = normalize(data.paymentIntentId());
        if (paymentIntentId == null) {
            LOGGER.warn("Dispute event without payment_intent; cannot match a donation");
            return Uni.createFrom().voidItem();
        }
        return dbHandler.findByPaymentIntentId(paymentIntentId)
                .chain(donation -> dbHandler.markDisputed(donation.getId())
                        .invoke(ignored -> LOGGER.info("Donation {} marked disputed", donation.getId())))
                .onFailure().invoke(failure -> LOGGER.warn(
                        "Dispute for payment intent {} not applied: {}", paymentIntentId,
                        failure.getMessage()))
                .onFailure().recoverWithUni(Uni.createFrom().voidItem());
    }

    /**
     * The caller's donor summary: whether they have ever donated and their
     * lifetime net total (refunds subtracted, disputes excluded), computed on
     * read so it can never drift from the donation records.
     */
    public Uni<DonationSummary> summaryFor(final String accountID) {
        return dbHandler.lifetimeNetCents(accountID)
                .map(net -> new DonationSummary(net > 0, net, "usd"));
    }

    /** Admin dashboard aggregate: lifetime net and current calendar month net. */
    public Uni<DonationStatsResponse> adminStats() {
        Instant startOfMonth = Instant.now().truncatedTo(ChronoUnit.DAYS)
                .atOffset(ZoneOffset.UTC)
                .withDayOfMonth(1)
                .toInstant();
        return dbHandler.totalNetCents()
                .chain(total -> dbHandler.currentMonthlyNetCents(startOfMonth)
                        .map(monthly -> new DonationStatsResponse(total, monthly)));
    }

    private Uni<Void> flagDonor(final String accountID, final String sessionId) {
        if (accountID == null) {
            return Uni.createFrom().voidItem();
        }
        return accountDbHandler.markDonor(accountID)
                .invoke(flagged -> {
                    if (!flagged) {
                        LOGGER.warn("Donation {} references unknown account {}; needs manual review",
                                sessionId, accountID);
                    }
                })
                // A missing account must not fail the webhook (Stripe would
                // retry a 500 forever); the donation record itself is fine.
                .onFailure().recoverWithItem(Boolean.FALSE)
                .<Void>map(flagged -> null);
    }

    private static String normalize(final String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** The donor-facing summary returned by GET /donations/me. */
    public record DonationSummary(boolean donor, long lifetimeCents, String currency) {}
}
