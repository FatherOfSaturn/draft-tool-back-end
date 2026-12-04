package org.magic.statsService;

import org.magic.common.api.DraftGameStats;
import org.magic.statsService.app.DraftStatsService;

import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

/**
 * Public aggregate statistics for draft games and accounts.
 */
@Path("/stats")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Stats", description = "Public aggregate counts for draft games and accounts.")
public class StatsResource {

    private final DraftStatsService statsService;

    @Inject
    public StatsResource(final DraftStatsService statsService) {
        this.statsService = statsService;
    }

    /**
     * Returns total and completed game counts for a draft type.
     *
     * @param draftType {@code pyramid}, {@code classic}, or {@code burn}
     * @return the aggregate counts, or 400 for an unknown draft type
     */
    @GET
    @Path("/drafts/{draftType}")
    @Operation(summary = "Get draft game stats",
            description = "Returns the total number of games and the number of completed games for a draft type. " +
                    "Supported types are pyramid, classic, and burn.")
    public Uni<DraftGameStats> getDraftStats(
            @PathParam("draftType") @Size(max = 20) final String draftType) {
        return statsService.getStats(draftType)
                .onFailure(IllegalArgumentException.class)
                .transform(failure -> new WebApplicationException(failure, Response.Status.BAD_REQUEST));
    }

    /**
     * Returns the total number of registered accounts.
     *
     * @return the account count
     */
    @GET
    @Path("/accounts")
    @Operation(summary = "Get account count",
            description = "Returns the total number of registered accounts.")
    public Uni<Long> getAccountCount() {
        return statsService.getAccountCount();
    }
}
