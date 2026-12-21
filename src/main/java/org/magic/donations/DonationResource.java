package org.magic.donations;

import java.util.Optional;

import org.magic.accountService.api.Account;
import org.magic.accountService.app.AccountDbHandler;
import org.magic.donations.api.CheckoutRequest;
import org.magic.donations.api.CheckoutResponse;
import org.magic.donations.app.DonationService;
import org.magic.donations.app.DonationService.DonationSummary;
import org.magic.donations.external.StripeGateway.StripeGatewayException;

import io.smallrye.mutiny.Uni;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

/**
 * REST resource for donations. Anonymous and logged-in donors both use the
 * Stripe-hosted Checkout page; card data never reaches this server. The
 * caller's identity comes only from the verified JWT — never from the request
 * body — and the webhook is the sole path that records a donation.
 */
@Path("/donations")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Donations", description = "Stripe-hosted one-time donations. Checkout is anonymous or " +
        "authenticated; refunds and disputes are handled via the signed Stripe webhook.")
public class DonationResource {

    private final DonationService donationService;
    private final AccountDbHandler accountDbHandler;

    @Inject
    public DonationResource(final DonationService donationService,
                            final AccountDbHandler accountDbHandler) {
        this.donationService = donationService;
        this.accountDbHandler = accountDbHandler;
    }

    /**
     * Starts a checkout for the requested amount. Works anonymous or logged
     * in; for logged-in donors the account ID and email are attached
     * server-side from the JWT.
     *
     * @param request         the donation amount in cents
     * @param securityContext the caller's security context (anonymous for guests)
     * @return the hosted Checkout URL to redirect to
     */
    @POST
    @Path("/checkout")
    @PermitAll
    @Consumes(MediaType.APPLICATION_JSON)
    @Operation(summary = "Start a donation checkout",
            description = "Validates the amount and creates a Stripe-hosted Checkout Session. "
                    + "Returns the hosted payment page URL. Works anonymous or authenticated; "
                    + "identity is taken from the JWT, never from the request body.")
    public Uni<CheckoutResponse> checkout(@Valid final CheckoutRequest request,
                                          @Context final SecurityContext securityContext) {
        return resolveCaller(securityContext)
                .chain(account -> donationService.createCheckoutUrl(
                        request.amountCents(),
                        account.map(Account::getAccountID).orElse(null),
                        account.map(Account::getEmail).orElse(null)))
                .map(CheckoutResponse::new)
                .onFailure(StripeGatewayException.class).transform(
                        failure -> new WebApplicationException("Payment provider error", 502));
    }

    /**
     * Returns the authenticated caller's donor summary: whether they have ever
     * donated and their lifetime net total after refunds.
     *
     * @param securityContext the caller's security context
     * @return the donor summary
     */
    @GET
    @Path("/me")
    @RolesAllowed("user")
    @Operation(summary = "Get own donation summary",
            description = "Returns whether the caller has donated and their lifetime net total "
                    + "(refunds subtracted) in cents.")
    public Uni<DonationSummary> mine(@Context final SecurityContext securityContext) {
        return resolveCaller(securityContext)
                .chain(account -> {
                    String accountID = account.map(Account::getAccountID).orElse(null);
                    if (accountID == null) {
                        // Authenticated JWT whose account record is gone.
                        return Uni.createFrom().item(new DonationSummary(false, 0, "usd"));
                    }
                    return donationService.summaryFor(accountID);
                });
    }

    /**
     * Resolves the JWT subject (Google sub) to the account record. Anonymous
     * callers and unknown subjects yield an empty Optional, which the service
     * treats as an anonymous donation.
     */
    private Uni<Optional<Account>> resolveCaller(final SecurityContext securityContext) {
        var principal = securityContext.getUserPrincipal();
        if (principal == null || principal.getName() == null || principal.getName().isBlank()) {
            return Uni.createFrom().item(Optional.empty());
        }
        return accountDbHandler.findByGoogleSub(principal.getName());
    }
}
