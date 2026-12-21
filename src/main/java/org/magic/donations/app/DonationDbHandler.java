package org.magic.donations.app;

import java.time.Instant;

import org.bson.Document;
import org.bson.conversions.Bson;
import org.magic.common.mongo.ReactiveMongo;
import org.magic.donations.api.Donation;

import com.mongodb.MongoWriteException;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;

import io.quarkus.mongodb.panache.reactive.ReactivePanacheMongoRepository;
import io.quarkus.mongodb.FindOptions;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Reactive repository for donations. Writes are insert-if-absent keyed on the
 * unique {@code stripeSessionId} index, so a webhook replay can never create a
 * second donation document; refund and dispute updates are targeted {@code $set}
 * operations (mirrors {@code SupportDbHandler}).
 */
@ApplicationScoped
public class DonationDbHandler implements ReactivePanacheMongoRepository<Donation> {

    /**
     * Inserts the donation unless a document for the same Checkout Session
     * already exists (webhook retry). Duplicate-key errors are swallowed and
     * reported as {@code false}; anything else fails.
     *
     * @param donation the donation parsed from the webhook event
     * @return {@code true} when a new document was created, {@code false} when
     *         the session was already recorded
     */
    public Uni<Boolean> insertIfAbsent(final Donation donation) {
        // Panache assigns a server-side ObjectId when id is null, which cannot
        // be decoded back into the String id field; assign a string hex id so
        // later reads (refund/dispute lookups) decode cleanly.
        if (donation.getId() == null) {
            donation.setId(new org.bson.types.ObjectId().toHexString());
        }
        return persist(donation)
                .replaceWith(true)
                .onFailure(MongoWriteException.class).recoverWithUni(throwable -> {
                    MongoWriteException writeException = (MongoWriteException) throwable;
                    if (writeException.getError().getCategory()
                            == com.mongodb.ErrorCategory.DUPLICATE_KEY) {
                        return Uni.createFrom().item(false);
                    }
                    return Uni.createFrom().failure(writeException);
                });
    }

    /** Looks a donation up by the Stripe PaymentIntent used on refund/dispute events. */
    public Uni<Donation> findByPaymentIntentId(final String paymentIntentId) {
        return ReactiveMongo.requiredOptional(
                find("paymentIntentId = ?1", paymentIntentId).firstResultOptional(),
                () -> new IllegalStateException(
                        "No donation recorded for payment intent " + paymentIntentId));
    }

    /** All donations made by one account, newest first (empty for anonymous-only donors). */
    public Uni<java.util.List<Donation>> findByAccountID(final String accountID) {
        return mongoCollection()
                .find(Filters.eq("accountID", accountID),
                        new FindOptions().sort(Sorts.descending("createdAt")))
                .collect().asList();
    }

    /** Applies a refund amount to the donation matching a PaymentIntent. */
    public Uni<Void> applyRefund(final String paymentIntentId, final long refundedCents,
                                 final String status) {
        Bson update = Updates.combine(
                Updates.set("refundedCents", refundedCents),
                Updates.set("status", status));
        return mongoCollection().updateOne(Filters.eq("paymentIntentId", paymentIntentId), update)
                .replaceWithVoid();
    }

    /** Marks the donation matching a PaymentIntent as disputed. */
    public Uni<Void> markDisputed(final String paymentIntentId) {
        return mongoCollection().updateOne(Filters.eq("paymentIntentId", paymentIntentId),
                Updates.set("status", "disputed")).replaceWithVoid();
    }

    /**
     * Aggregates the caller's lifetime net total (amount minus refunds,
     * excluding disputed donations) in cents.
     */
    public Uni<Long> lifetimeNetCents(final String accountID) {
        return sumNetCents(accountID, null);
    }

    /**
     * Aggregates the net total donated across all accounts in the current
     * calendar month (UTC) in cents.
     */
    public Uni<Long> currentMonthlyNetCents(final Instant startOfMonth) {
        return sumNetCents(null, Filters.gte("createdAt", startOfMonth));
    }

    /**
     * Aggregates the lifetime net total donated across all accounts in cents.
     */
    public Uni<Long> totalNetCents() {
        return sumNetCents(null, null);
    }

    private Uni<Long> sumNetCents(final String accountID, final Bson timeFilter) {
        var matchConditions = new java.util.ArrayList<Bson>();
        if (accountID != null) {
            matchConditions.add(Filters.eq("accountID", accountID));
        }
        if (timeFilter != null) {
            matchConditions.add(timeFilter);
        }
        // Disputed donations are excluded from totals until the dispute resolves.
        matchConditions.add(Filters.ne("status", "disputed"));
        var match = Filters.and(matchConditions);
        var project = com.mongodb.client.model.Projections.computed("netCents",
                new Document("$subtract", java.util.List.of("$amountCents",
                        new Document("$ifNull", java.util.List.of("$refundedCents", 0L)))));
        var group = Aggregates.group(null, Accumulators.sum("net", "$netCents"));
        return mongoCollection()
                .aggregate(java.util.List.of(
                        Aggregates.match(match), Aggregates.project(project), group), Document.class)
                .collect().asList()
                .map(results -> results.isEmpty() ? 0L
                        : ((Number) results.get(0).getOrDefault("net", 0L)).longValue());
    }
}
