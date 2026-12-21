package org.magic.donations.api;

import jakarta.validation.constraints.Positive;

/**
 * Request body for POST /donations/checkout. Only the amount is supplied by
 * the client — currency, product, and the donor identity (if any) are decided
 * server-side.
 */
public record CheckoutRequest(@Positive long amountCents) {}
