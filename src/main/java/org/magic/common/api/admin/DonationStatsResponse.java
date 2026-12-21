package org.magic.common.api.admin;

/**
 * Admin dashboard donation summary, in integer cents. Lifetime net subtracts
 * refunds and excludes disputed donations; the monthly figure covers the
 * current UTC calendar month with the same rules.
 */
public record DonationStatsResponse(long totalDonatedCents, long currentMonthlyCents) {}
