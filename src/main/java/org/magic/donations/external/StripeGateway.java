package org.magic.donations.external;

import org.magic.donations.api.Donation;

import io.smallrye.mutiny.Uni;

/**
 * Boundary to the Stripe payment provider. Implementations either call the
 * real stripe-java SDK ({@link StripeClient}) or serve as test fakes; the
 * donation service depends only on this interface.
 *
 * <p>All methods run blocking network work and are guaranteed by
 * implementations to execute off the event loop.</p>
 */
public interface StripeGateway {

    /**
     * Creates a Stripe-hosted Checkout Session for a one-time donation and
     * returns the hosted payment page URL to redirect the donor to.
     *
     * @param amountCents the donation amount in cents (validated by the caller)
     * @param accountID   the donor's account ID for attribution, or {@code null} for anonymous
     * @param email       the donor's email for the receipt, or {@code null} for anonymous
     * @return the Checkout Session URL
     * @throws StripeGatewayException when Stripe rejects the session creation
     */
    Uni<String> createCheckoutSession(long amountCents, String accountID, String email);

    /**
     * Verifies the webhook signature and parses the raw request body into a
     * typed event. A failed verification throws — callers translate that into
     * an HTTP 400 so Stripe does not retry tampered deliveries.
     *
     * @param payload          the raw request body (exact bytes Stripe sent)
     * @param signatureHeader  the {@code Stripe-Signature} header value
     * @return the verified event
     * @throws StripeGatewayException when the signature is missing or invalid
     */
    Uni<StripeEvent> verifyWebhookEvent(String payload, String signatureHeader);

    /** A parsed, signature-verified webhook event. */
    record StripeEvent(String type, StripeEventData data) {}

    /**
     * The fields this application needs from whichever Stripe object the event
     * carries. Normalized across checkout-session, charge-refund and
     * charge-dispute events so the service layer stays free of stripe-java types.
     */
    record StripeEventData(String sessionId, String paymentIntentId, String accountID,
                           Long amountCents, Long refundedCents, String currency,
                           String paymentStatus) {}

    /** Raised for signature failures and Stripe API errors. */
    class StripeGatewayException extends RuntimeException {
        public StripeGatewayException(final String message, final Throwable cause) {
            super(message, cause);
        }
    }
}
