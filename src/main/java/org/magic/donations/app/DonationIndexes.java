package org.magic.donations.app;

import org.magic.donations.api.Donation;

import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

/**
 * Creates the donation collection indexes at startup. The unique index on
 * {@code stripeSessionId} is the webhook idempotency guarantee — it must exist
 * before the first event is processed, and index creation is idempotent so it
 * is safe on every boot.
 */
@ApplicationScoped
public class DonationIndexes {

    void onStart(@Observes final StartupEvent event, final DonationDbHandler dbHandler) {
        var collection = dbHandler.mongoCollection();
        collection.createIndex(Indexes.ascending("stripeSessionId"),
                        new IndexOptions().unique(true))
                .chain(ignored -> collection.createIndex(Indexes.ascending("paymentIntentId")))
                .chain(ignored -> collection.createIndex(Indexes.ascending("accountID")))
                .chain(ignored -> collection.createIndex(Indexes.ascending("createdAt")))
                .await().indefinitely();
    }
}
