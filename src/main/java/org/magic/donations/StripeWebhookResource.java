package org.magic.donations;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.magic.donations.app.DonationService;
import org.magic.donations.external.StripeGateway;
import org.magic.donations.external.StripeGateway.StripeEvent;
import org.magic.donations.external.StripeGateway.StripeGatewayException;

import io.smallrye.mutiny.Uni;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.eclipse.microprofile.openapi.annotations.tags.Tag;

/**
 * Receives Stripe webhook deliveries. The endpoint is public — the
 * {@code Stripe-Signature} header, verified against the endpoint's signing
 * secret over the raw request body, is its authentication. Any body-inspecting
 * or rewriting proxy in front of this path would break verification.
 *
 * <p>Response semantics Stripe relies on: <b>400</b> for a bad or missing
 * signature (no retry), <b>200</b> for handled and ignored events (no retry),
 * <b>500</b> for our own processing failures (Stripe retries with backoff for
 * up to three days, so brief downtime is harmless — recording is idempotent).</p>
 */
@Path("/stripe/webhook")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Stripe Webhook", description = "Stripe-signed donation event intake. Not for browser use.")
public class StripeWebhookResource {
    private static final Logger LOGGER = LogManager.getLogger(StripeWebhookResource.class);

    private final StripeGateway stripe;
    private final DonationService donations;

    @Inject
    public StripeWebhookResource(final StripeGateway stripe, final DonationService donations) {
        this.stripe = stripe;
        this.donations = donations;
    }

    /**
     * Verifies and processes one webhook event.
     *
     * @param payload the raw request body — must not be re-serialized upstream,
     *                or signature verification fails
     * @param sig     the {@code Stripe-Signature} header
     * @return 400 bad signature, 200 processed/ignored, 500 processing failure
     */
    @POST
    @PermitAll
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> handle(final String payload,
                                @HeaderParam("Stripe-Signature") final String sig) {
        return stripe.verifyWebhookEvent(payload, sig)
                .chain(this::process)
                .onFailure(StripeGatewayException.class).recoverWithItem(failure -> {
                    LOGGER.warn("Webhook signature verification failed: {}", failure.getMessage());
                    return Response.status(400).build();
                })
                .onFailure().recoverWithItem(failure -> {
                    LOGGER.error("Webhook processing failed", failure);
                    return Response.status(500).build();
                });
    }

    private Uni<Response> process(final StripeEvent event) {
        return switch (event.type()) {
            case "checkout.session.completed",
                 "checkout.session.async_payment_succeeded" ->
                donations.recordCheckout(event).replaceWith(Response.ok().build());
            case "charge.refunded" ->
                donations.applyRefund(event.data()).replaceWith(Response.ok().build());
            case "charge.dispute.created" ->
                donations.flagDispute(event.data()).replaceWith(Response.ok().build());
            default -> {
                LOGGER.debug("Ignoring unhandled Stripe event type {}", event.type());
                yield Uni.createFrom().item(Response.ok().build());
            }
        };
    }
}
