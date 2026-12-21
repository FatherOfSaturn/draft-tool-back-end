package org.magic.donations;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.magic.donations.app.DonationService;
import org.magic.donations.external.StripeGateway;
import org.magic.donations.external.StripeGateway.StripeEvent;
import org.magic.donations.external.StripeGateway.StripeEventData;
import org.magic.donations.external.StripeGateway.StripeGatewayException;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.smallrye.mutiny.Uni;
import jakarta.ws.rs.core.Response;

@ExtendWith(MockitoExtension.class)
class StripeWebhookResourceTest {

    private static final String SECRET = "whsec_test_secret";

    @Mock
    StripeGateway stripe;
    @Mock
    DonationService donations;

    StripeWebhookResource resource;

    @BeforeEach
    void setup() {
        resource = new StripeWebhookResource(stripe, donations);
    }

    /**
     * Builds a Stripe-compatible signature header for the payload using the
     * scheme stripe-java verifies: t=<timestamp>,v1=<hmac-sha256(payload)>.
     */
    private static String signedHeader(String payload, String secret, Instant now) {
        try {
            long timestamp = now.getEpochSecond();
            String signedPayload = timestamp + "." + payload;
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    secret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
            String signature = java.util.HexFormat.of().formatHex(
                    mac.doFinal(signedPayload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return "t=" + timestamp + ",v1=" + signature;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void shouldReturn400OnBadSignature() {
        when(stripe.verifyWebhookEvent(any(), any()))
                .thenReturn(Uni.createFrom().failure(new StripeGatewayException("bad signature", null)));

        Response response = resource.handle("{}", "t=1,v1=deadbeef")
                .await().indefinitely();

        assertEquals(400, response.getStatus());
        verifyNoInteractions(donations);
    }

    @Test
    void shouldReturn200ForHandledCheckoutEvent() {
        StripeEvent event = new StripeEvent("checkout.session.completed", new StripeEventData(
                "cs_1", "pi_1", "acc-1", 5000L, null, "usd", "paid"));
        when(stripe.verifyWebhookEvent(any(), any())).thenReturn(Uni.createFrom().item(event));
        when(donations.recordCheckout(event)).thenReturn(Uni.createFrom().voidItem());

        Response response = resource.handle("{}", signedHeader("{}", SECRET, Instant.now()))
                .await().indefinitely();

        assertEquals(200, response.getStatus());
        verify(donations).recordCheckout(event);
    }

    @Test
    void shouldReturn200ForRefundAndDisputeEvents() {
        StripeEvent refund = new StripeEvent("charge.refunded", new StripeEventData(
                null, "pi_1", null, null, 5000L, "usd", null));
        when(stripe.verifyWebhookEvent(any(), any())).thenReturn(Uni.createFrom().item(refund));
        when(donations.applyRefund(refund.data())).thenReturn(Uni.createFrom().voidItem());

        assertEquals(200, resource.handle("{}", "sig").await().indefinitely().getStatus());
        verify(donations).applyRefund(refund.data());

        StripeEvent dispute = new StripeEvent("charge.dispute.created", new StripeEventData(
                null, "pi_1", null, 5000L, null, "usd", null));
        when(stripe.verifyWebhookEvent(any(), any())).thenReturn(Uni.createFrom().item(dispute));
        when(donations.flagDispute(dispute.data())).thenReturn(Uni.createFrom().voidItem());

        assertEquals(200, resource.handle("{}", "sig").await().indefinitely().getStatus());
        verify(donations).flagDispute(dispute.data());
    }

    @Test
    void shouldReturn200ForIgnoredEventTypes() {
        StripeEvent other = new StripeEvent("payout.created", new StripeEventData(
                null, null, null, null, null, null, null));
        when(stripe.verifyWebhookEvent(any(), any())).thenReturn(Uni.createFrom().item(other));

        Response response = resource.handle("{}", "sig").await().indefinitely();

        assertEquals(200, response.getStatus());
        verifyNoInteractions(donations);
    }

    @Test
    void shouldReturn500ForProcessingFailureSoStripeRetries() {
        StripeEvent event = new StripeEvent("checkout.session.completed", new StripeEventData(
                "cs_1", "pi_1", "acc-1", 5000L, null, "usd", "paid"));
        when(stripe.verifyWebhookEvent(any(), any())).thenReturn(Uni.createFrom().item(event));
        when(donations.recordCheckout(event))
                .thenReturn(Uni.createFrom().failure(new IllegalStateException("mongo down")));

        Response response = resource.handle("{}", "sig").await().indefinitely();

        assertEquals(500, response.getStatus());
    }
}
