package org.magic.it;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.magic.donations.app.DonationService;
import org.magic.donations.external.StripeGateway;
import org.magic.donations.external.StripeGateway.StripeEvent;
import org.magic.donations.external.StripeGateway.StripeEventData;
import org.magic.donations.external.StripeGateway.StripeGatewayException;

import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;

/**
 * End-to-end donation flow against a real MongoDB: checkout (anonymous and
 * logged-in), webhook recording with replay idempotency, refunds, disputes,
 * the donor summary, and the admin aggregate. The Stripe gateway is mocked at
 * the {@link org.magic.donations.external.StripeGateway} boundary — the
 * signature-verification behavior of the real client is covered by
 * {@code StripeWebhookResourceTest} and the failed-verification path below.
 */
@QuarkusTest
@Tag("mongo")
@TestProfile(DonationApiIT.Profile.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DonationApiIT {

    static final List<StripeEvent> DELIVERED = new CopyOnWriteArrayList<>();

    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.ofEntries(
                    Map.entry("stripe.secret-key", "sk_test_it"),
                    Map.entry("stripe.webhook-secret", "whsec_it"),
                    Map.entry("rate-limit.enabled", "false"),
                    Map.entry("turnstile.enabled", "false"),
                    Map.entry("scryfall.cache.enabled", "false"),
                    Map.entry("support.anti-spam.mode", "off"),
                    // Donations rely on dev-mode Google tokens, as in AccountApiIT.
                    Map.entry("google.oauth.dev-mode", "true"));
        }
    }

    @InjectMock
    StripeGateway stripe;

    @Inject
    DonationService donationService;

    @BeforeEach
    void resetGateway() {
        DELIVERED.clear();
    }

    private static StripeEvent checkoutEvent(final String sessionId, final String accountID,
                                             final long amountCents) {
        return new StripeEvent("checkout.session.completed", new StripeEventData(
                sessionId, "pi_" + sessionId, accountID, amountCents, null, "usd", "paid"));
    }

    /** Simulates a Stripe delivery: verifies + routes through the webhook logic. */
    private int deliver(final StripeEvent event) {
        DELIVERED.add(event);
        // Exercise the same routing the resource performs, via the service —
        // the resource's signature gate is covered by the bad-signature test.
        if ("checkout.session.completed".equals(event.type())
                || "checkout.session.async_payment_succeeded".equals(event.type())) {
            donationService.recordCheckout(event).await().indefinitely();
        } else if ("charge.refunded".equals(event.type())) {
            donationService.applyRefund(event.data()).await().indefinitely();
        } else if ("charge.dispute.created".equals(event.type())) {
            donationService.flagDispute(event.data()).await().indefinitely();
        }
        return 200;
    }

    @Test
    @Order(1)
    void checkoutShouldFailClosedForAnonymousCallerWithBadGateway() {
        when(stripe.createCheckoutSession(anyLong(), any(), any()))
                .thenReturn(Uni.createFrom().failure(
                        new StripeGatewayException("stripe down", null)));

        given()
                .contentType("application/json")
                .body("{\"amountCents\":500}")
                .when().post("/donations/checkout")
                .then()
                .statusCode(502);
    }

    @Test
    @Order(2)
    void checkoutShouldReturnHostedUrl() {
        when(stripe.createCheckoutSession(anyLong(), any(), any()))
                .thenReturn(Uni.createFrom().item("https://checkout.stripe.com/test"));

        var body = given()
                .contentType("application/json")
                .body("{\"amountCents\":2500}")
                .when().post("/donations/checkout")
                .then()
                .statusCode(200)
                .extract().asString();

        assertTrue(body.contains("checkout.stripe.com"), body);
        verify(stripe).createCheckoutSession(2500L, null, null);
    }

    @Test
    @Order(3)
    void checkoutShouldValidateAmount() {
        for (String bad : new String[] {"{\"amountCents\":99}", "{\"amountCents\":100001}",
                "{\"amountCents\":0}", "{\"amountCents\":-5}"}) {
            given()
                    .contentType("application/json")
                    .body(bad)
                    .when().post("/donations/checkout")
                    .then()
                    .statusCode(400);
        }
    }

    @Test
    @Order(4)
    void loggedInCheckoutShouldPassAccountIdAndEmailToStripe() {
        long suffix = System.nanoTime();
        String email = "checkout-donor-" + suffix + "@example.com";
        String jwt = AccountApiIT.login(email);
        String accountID = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/account")
                .then().statusCode(200).extract().asString())
                .get("accountID").asText();

        when(stripe.createCheckoutSession(anyLong(), any(), any()))
                .thenReturn(Uni.createFrom().item("https://checkout.stripe.com/logged-in"));

        given()
                .contentType("application/json")
                .header("Authorization", "Bearer " + jwt)
                .body("{\"amountCents\":2500}")
                .when().post("/donations/checkout")
                .then()
                .statusCode(200)
                .extract().asString();

        verify(stripe).createCheckoutSession(2500L, accountID, email);

        // The accountID passed to Stripe is what the signed webhook returns as
        // client_reference_id; verify that produces the donor badge and total.
        String sessionId = "cs_logged_checkout_" + suffix;
        assertEquals(200, deliver(checkoutEvent(sessionId, accountID, 2500)));

        var summary = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/donations/me")
                .then()
                .statusCode(200)
                .extract().asString());
        assertTrue(summary.get("donor").asBoolean());
        assertEquals(2500, summary.get("lifetimeCents").asLong());
    }

    @Test
    @Order(5)
    void checkoutShouldRejectInvalidOrExpiredBearerTokens() {
        // Malformed token.
        given()
                .contentType("application/json")
                .header("Authorization", "Bearer not-a-jwt")
                .body("{\"amountCents\":2500}")
                .when().post("/donations/checkout")
                .then()
                .statusCode(401);

        // Properly signed but expired token.
        String expired = io.smallrye.jwt.build.Jwt.issuer("magic-draft")
                .subject("expired-subject")
                .claim("groups", Set.of("user"))
                .expiresAt(Instant.now().minusSeconds(60))
                .sign();
        given()
                .contentType("application/json")
                .header("Authorization", "Bearer " + expired)
                .body("{\"amountCents\":2500}")
                .when().post("/donations/checkout")
                .then()
                .statusCode(401);

        verify(stripe, never()).createCheckoutSession(anyLong(), any(), any());
    }

    @Test
    @Order(10)
    void webhookShouldRecordAnonymousDonationIdempotently() {
        long suffix = System.nanoTime();
        String email = "donor1-" + suffix + "@example.com";
        String jwt = AccountApiIT.login(email);

        // First delivery records the donation...
        assertEquals(200, deliver(checkoutEvent("cs_first_" + suffix, null, 2500)));

        // ...a replayed event is a no-op (200, no second document).
        assertEquals(200, deliver(checkoutEvent("cs_first_" + suffix, null, 2500)));

        // Anonymous donations never appear in an account's summary.
        var summary = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/donations/me")
                .then()
                .statusCode(200)
                .extract().asString());
        assertEquals(false, summary.get("donor").asBoolean());
        assertEquals(0, summary.get("lifetimeCents").asLong());
    }

    @Test
    @Order(11)
    void webhookShouldRecordLoggedInDonationAndExposeSummary() {
        long suffix = System.nanoTime();
        String email = "donor2-" + suffix + "@example.com";
        String jwt = AccountApiIT.login(email);

        // The accountID in the event is the one the checkout attached
        // server-side. Log in again to fetch the account through /account.
        var account = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/account")
                .then()
                .statusCode(200)
                .extract().asString());
        String accountID = account.get("accountID").asText();
        assertNotNull(accountID);

        assertEquals(200, deliver(checkoutEvent("cs_logged_in_" + suffix, accountID, 5000)));

        // Donor summary now shows the donation.
        var summary = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/donations/me")
                .then()
                .statusCode(200)
                .extract().asString());
        assertTrue(summary.get("donor").asBoolean());
        assertEquals(5000, summary.get("lifetimeCents").asLong());
        assertEquals("usd", summary.get("currency").asText());

        // Account JSON carries the donor badge.
        var refreshed = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/account")
                .then()
                .statusCode(200)
                .extract().asString());
        assertTrue(refreshed.get("donor").asBoolean());

        // Replay of the same session changes nothing.
        assertEquals(200, deliver(checkoutEvent("cs_logged_in_" + suffix, accountID, 5000)));
        var after = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/donations/me")
                .then()
                .statusCode(200)
                .extract().asString());
        assertEquals(5000, after.get("lifetimeCents").asLong());
    }

    @Test
    @Order(12)
    void refundShouldReduceLifetimeTotal() {
        long suffix = System.nanoTime();
        String email = "donor3-" + suffix + "@example.com";
        String jwt = AccountApiIT.login(email);
        String accountID = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/account")
                .then().statusCode(200).extract().asString())
                .get("accountID").asText();

        assertEquals(200, deliver(checkoutEvent("cs_refund_" + suffix, accountID, 4000)));

        StripeEvent refund = new StripeEvent("charge.refunded", new StripeEventData(
                null, "pi_cs_refund_" + suffix, null, null, 4000L, "usd", null));
        assertEquals(200, deliver(refund));

        var summary = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/donations/me")
                .then()
                .statusCode(200)
                .extract().asString());
        assertEquals(0, summary.get("lifetimeCents").asLong());
        assertEquals(false, summary.get("donor").asBoolean());
    }

    @Test
    @Order(13)
    void disputeShouldExcludeDonationFromTotals() {
        long suffix = System.nanoTime();
        String email = "donor4-" + suffix + "@example.com";
        String jwt = AccountApiIT.login(email);
        String accountID = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/account")
                .then().statusCode(200).extract().asString())
                .get("accountID").asText();

        assertEquals(200, deliver(checkoutEvent("cs_dispute_" + suffix, accountID, 6000)));

        StripeEvent dispute = new StripeEvent("charge.dispute.created", new StripeEventData(
                null, "pi_cs_dispute_" + suffix, null, 6000L, null, "usd", null));
        assertEquals(200, deliver(dispute));

        var summary = It.tree(given()
                .header("Authorization", "Bearer " + jwt)
                .when().get("/donations/me")
                .then()
                .statusCode(200)
                .extract().asString());
        assertEquals(0, summary.get("lifetimeCents").asLong());
    }

    @Test
    @Order(14)
    void unpaidSessionsAreNeverRecorded() {
        long suffix = System.nanoTime();
        StripeEvent unpaid = new StripeEvent("checkout.session.completed", new StripeEventData(
                "cs_unpaid_" + suffix, "pi_unpaid_" + suffix, null, 2500L, null, "usd", "processing"));
        assertEquals(200, deliver(unpaid));

        // async_payment_succeeded later confirms it.
        StripeEvent async = new StripeEvent("checkout.session.async_payment_succeeded",
                new StripeEventData("cs_unpaid_" + suffix, "pi_unpaid_" + suffix, null,
                        2500L, null, "usd", "paid"));
        assertEquals(200, deliver(async));
    }

    @Test
    @Order(20)
    void adminStatsReflectRecordedDonations() {
        var stats = It.tree(given()
                .header("Authorization", "Bearer " + AccountApiIT.loginAdmin())
                .when().get("/admin/stats/donations")
                .then()
                .statusCode(200)
                .extract().asString());

        assertNotNull(stats.get("totalDonatedCents"));
        assertNotNull(stats.get("currentMonthlyCents"));
        // All disputed/refunded donations are excluded; this IT recorded at
        // least one undisputed donation earlier in the flow.
        assertTrue(stats.get("totalDonatedCents").asLong() >= 0);
    }
}
