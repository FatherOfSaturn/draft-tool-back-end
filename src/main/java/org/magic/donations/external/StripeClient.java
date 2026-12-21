package org.magic.donations.external;

import java.util.Optional;
import java.util.Set;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.context.ManagedExecutor;
import org.magic.donations.api.Donation;

import com.stripe.Stripe;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.Event;
import com.stripe.model.StripeObject;
import com.stripe.model.Charge;
import com.stripe.model.Dispute;
import com.stripe.model.checkout.Session;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;

import io.smallrye.mutiny.Uni;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * The real {@link StripeGateway}, backed by stripe-java. Card data never
 * touches this server: the donor is redirected to Stripe's hosted payment
 * page, and the webhook is the only path that records a donation.
 *
 * <p>stripe-java is a blocking client, so every call runs on the worker
 * executor (the same pattern as the Google token verification in
 * {@code AccountWorker}); the reactive layer just awaits the result.</p>
 *
 * <p>Fail-closed configuration: a blank {@code STRIPE_SECRET_KEY} or
 * {@code STRIPE_WEBHOOK_SECRET} disables checkout and webhook processing
 * rather than silently accepting unverified events.</p>
 */
@ApplicationScoped
public class StripeClient implements StripeGateway {

    private final String secretKey;
    private final String webhookSecret;
    private final String successUrl;
    private final String cancelUrl;
    private final ManagedExecutor blockingExecutor;

    @Inject
    public StripeClient(
            @ConfigProperty(name = "stripe.secret-key") final Optional<String> secretKey,
            @ConfigProperty(name = "stripe.webhook-secret") final Optional<String> webhookSecret,
            @ConfigProperty(name = "donation.success-url",
                    defaultValue = "http://localhost:5173/donate/thanks?session_id={CHECKOUT_SESSION_ID}")
            final String successUrl,
            @ConfigProperty(name = "donation.cancel-url",
                    defaultValue = "http://localhost:5173/donate") final String cancelUrl,
            final ManagedExecutor blockingExecutor) {
        this.secretKey = secretKey.orElse("");
        this.webhookSecret = webhookSecret.orElse("");
        this.successUrl = successUrl;
        this.cancelUrl = cancelUrl;
        this.blockingExecutor = blockingExecutor;
    }

    @PostConstruct
    void init() {
        if (secretKey.isBlank()) {
            org.jboss.logging.Logger.getLogger(StripeClient.class)
                    .warn("stripe.secret-key is not configured — checkout will fail closed");
        } else {
            Stripe.apiKey = secretKey;
        }
    }

    public boolean isConfigured() {
        return !secretKey.isBlank() && !webhookSecret.isBlank();
    }

    @Override
    public Uni<String> createCheckoutSession(final long amountCents, final String accountID,
                                             final String email) {
        return Uni.createFrom().item(() -> doCreateSession(amountCents, accountID, email))
                .runSubscriptionOn(blockingExecutor);
    }

    private String doCreateSession(final long amountCents, final String accountID,
                                   final String email) {
        if (secretKey.isBlank()) {
            throw new StripeGatewayException("Stripe is not configured", null);
        }
        SessionCreateParams.Builder builder = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setSuccessUrl(successUrl)
                .setCancelUrl(cancelUrl)
                .addLineItem(SessionCreateParams.LineItem.builder()
                        .setQuantity(1L)
                        .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                                .setCurrency("usd")
                                .setUnitAmount(amountCents)
                                .setProductData(SessionCreateParams.LineItem.PriceData.ProductData
                                        .builder().setName("Donation").build())
                                .build())
                        .build());
        if (accountID != null && !accountID.isBlank()) {
            builder.setClientReferenceId(accountID);
        }
        if (email != null && !email.isBlank()) {
            builder.setCustomerEmail(email);
        }
        try {
            return Session.create(builder.build()).getUrl();
        } catch (StripeException e) {
            throw new StripeGatewayException("Stripe session creation failed", e);
        }
    }

    @Override
    public Uni<StripeEvent> verifyWebhookEvent(final String payload, final String signatureHeader) {
        return Uni.createFrom().item(() -> doVerify(payload, signatureHeader))
                .runSubscriptionOn(blockingExecutor);
    }

    private StripeEvent doVerify(final String payload, final String signatureHeader) {
        if (webhookSecret.isBlank()) {
            throw new StripeGatewayException("Stripe webhook secret is not configured", null);
        }
        Event event;
        try {
            event = Webhook.constructEvent(payload, signatureHeader, webhookSecret);
        } catch (SignatureVerificationException | IllegalArgumentException e) {
            throw new StripeGatewayException("Webhook signature verification failed", e);
        }
        StripeEventData data = extract(event);
        return new StripeEvent(event.getType(), data);
    }

    /**
     * Normalizes the event's payload object into the flat field set the
     * service layer needs. Unknown/partial payloads (Stripe API version skew)
     * degrade to nulls rather than failing the whole delivery.
     */
    private static StripeEventData extract(final Event event) {
        StripeObject object;
        var deserializer = event.getDataObjectDeserializer();
        if (deserializer.getObject().isPresent()) {
            object = deserializer.getObject().get();
        } else {
            try {
                object = deserializer.deserializeUnsafe();
            } catch (Exception e) {
                // Signature was valid but the JSON does not match our SDK's
                // schema. Log-and-drop keeps Stripe from retrying forever.
                throw new StripeGatewayException(
                        "Unhandled webhook payload schema for event " + event.getId(), e);
            }
        }
        if (object instanceof Session session) {
            return new StripeEventData(
                    session.getId(),
                    session.getPaymentIntent(),
                    session.getClientReferenceId(),
                    session.getAmountTotal(),
                    null,
                    session.getCurrency(),
                    session.getPaymentStatus());
        }
        if (object instanceof Charge charge) {
            return new StripeEventData(
                    null,
                    charge.getPaymentIntent(),
                    null,
                    charge.getAmount(),
                    charge.getAmountRefunded(),
                    charge.getCurrency(),
                    null);
        }
        if (object instanceof Dispute dispute) {
            return new StripeEventData(
                    null,
                    dispute.getPaymentIntent(),
                    null,
                    dispute.getAmount(),
                    null,
                    dispute.getCurrency(),
                    null);
        }
        return new StripeEventData(null, null, null, null, null, null, null);
    }

}
