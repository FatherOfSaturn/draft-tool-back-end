package org.magic.donations.api;

/**
 * Response for POST /donations/checkout: the Stripe-hosted payment page URL
 * the browser should redirect to.
 */
public record CheckoutResponse(String url) {}
