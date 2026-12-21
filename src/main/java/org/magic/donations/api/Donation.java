package org.magic.donations.api;

import java.time.Instant;

import org.bson.codecs.pojo.annotations.BsonId;
import org.bson.codecs.pojo.annotations.BsonProperty;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import io.quarkus.mongodb.panache.common.MongoEntity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A single completed donation. One document per Stripe Checkout Session; the
 * unique index on {@code stripeSessionId} is what makes webhook retries safe —
 * a replayed {@code checkout.session.completed} event hits a duplicate key and
 * is treated as already-recorded, never as a second donation.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@JsonPropertyOrder({ "id", "stripeSessionId", "paymentIntentId", "accountID",
                     "amountCents", "refundedCents", "currency", "status", "createdAt" })
@MongoEntity(collection = "donations")
public class Donation {

    @BsonId
    @JsonIgnore
    private String id;

    /** Stripe Checkout Session ID — the webhook idempotency key (unique index). */
    @BsonProperty("stripeSessionId")
    private String stripeSessionId;

    /** Stripe PaymentIntent ID — used to match refund and dispute events. */
    @BsonProperty("paymentIntentId")
    private String paymentIntentId;

    /** Owning account ID, or {@code null} for an anonymous donor. */
    @BsonProperty("accountID")
    private String accountID;

    @BsonProperty("amountCents")
    private long amountCents;

    @BsonProperty("refundedCents")
    private long refundedCents;

    /** Always "usd" with the current checkout setup. */
    @BsonProperty("currency")
    private String currency;

    /** succeeded | partially_refunded | refunded | disputed */
    @BsonProperty("status")
    private String status;

    @BsonProperty("createdAt")
    private Instant createdAt;
}
