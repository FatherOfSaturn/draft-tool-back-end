# Donations API (Stripe)

One-time donations via Stripe-hosted Checkout. Card data never touches this
server: donors are redirected to Stripe's hosted payment page, and the signed
webhook (`POST /api/stripe/webhook`) is the only path that records a donation.
The browser redirect back to the site is purely UX.

```
Browser              Quarkus                            Stripe
-------              -------                            ------
POST /api/donations/checkout   →  creates Checkout Session
          ←  { url }
redirect ───────────────────────────────────────────────►  hosted payment page
                                                                    │
POST /api/stripe/webhook  ◄─────────────────────  checkout.session.completed
  (signature verified)          insert donation (idempotent), mark donor
redirect to success_url ◄────  (Stripe bounces the browser back)
```

## Endpoints

| Method | Path (backend) | Public URL | Auth | Purpose |
|---|---|---|---|---|
| POST | `/donations/checkout` | `/api/donations/checkout` | anonymous or JWT | Validate amount, create Checkout Session, return `{url}` |
| GET | `/donations/me` | `/api/donations/me` | JWT (`user`) | `{donor, lifetimeCents, currency}` — net of refunds, disputes excluded; separate per-subject rate limit |
| POST | `/stripe/webhook` | `/api/stripe/webhook` | Stripe signature | Record refunds/disputes; never called by browsers |

Note: nginx strips the `/api/` prefix when proxying to the backend
(`proxy_pass http://backend:8080/`), so backend resource paths omit it.

### POST /donations/checkout

```json
{ "amountCents": 2500 }
```

- Amount is validated server-side (`donation.min-cents` = 100,
  `donation.max-cents` = 100000). Out-of-range → `400`.
- Currency (`usd`) and product are fixed server-side; the client can never
  supply them.
- Identity comes only from the verified JWT (Google sub → account), never from
  the body. Logged-in donors get their `accountID` attached to the Checkout
  Session as `client_reference_id` and their email attached for the receipt.
  A valid `Authorization: Bearer <jwt>` is verified even though checkout is
  open to anonymous callers (the endpoint resolves the deferred security
  identity; proactive auth is disabled). Invalid, expired, or revoked tokens
  return `401` rather than silently falling back to anonymous.
- `502` when Stripe rejects session creation or `STRIPE_SECRET_KEY` is not
  configured (fail closed).
- Rate-limited per real client IP (`rate-limit.donations.*`, 5/min by
  default). Authenticated reads (`GET /donations/me`) use a separate
  per-JWT-subject bucket (`rate-limit.donations-read.*`, 60/min) so checkout
  attempts cannot exhaust the donor summary budget.

### POST /api/stripe/webhook

Subscribed events:

- `checkout.session.completed` / `checkout.session.async_payment_succeeded` —
  record the donation (only when `payment_status == "paid"`); the unique index
  on `stripeSessionId` makes webhook retries safe (a replay is a no-op). The
  donor's `Account.donor` flag is set when the session carried an `accountID`.
- `charge.refunded` — sets `refundedCents` and
  `refunded`/`partially_refunded` status; refunds reduce the lifetime total.
- `charge.dispute.created` — marks the donation `disputed`; disputed donations
  are excluded from all totals.

Response codes: `400` bad/missing signature (no retry), `200` handled or
ignored (no retry), `500` internal failure (Stripe retries with backoff for up
to ~3 days — recording is idempotent, so retries are safe).

The raw request body is required: any proxy that re-serializes the body breaks
signature verification.

## Data

`donations` collection (see `org.magic.donations.api.Donation`):
`stripeSessionId` (unique), `paymentIntentId`, `accountID` (null = anonymous),
`amountCents`, `refundedCents`, `currency`, `status`
(`succeeded|partially_refunded|refunded|disputed`), `createdAt`.

Indexes created at startup: unique `stripeSessionId`, `paymentIntentId`,
`accountID`, `createdAt`.

The donor flag lives on the `Accounts` document (`donor: true`) and is exposed
in `GET /account` for badges. Lifetime totals are computed from the donations
collection on read, so they can never drift from refunds.

Admin: `GET /admin/stats/donations` →
`{totalDonatedCents, currentMonthlyCents}` (net, disputed excluded; monthly =
current UTC calendar month).

## Configuration

```properties
stripe.secret-key=${STRIPE_SECRET_KEY:}          # restricted API key: Checkout Sessions write
stripe.webhook-secret=${STRIPE_WEBHOOK_SECRET:}  # whsec_... from the webhook endpoint
donation.success-url=${DONATION_SUCCESS_URL:https://pyramiddraft.xyz/donate/thanks?session_id={CHECKOUT_SESSION_ID}}
donation.cancel-url=${DONATION_CANCEL_URL:https://pyramiddraft.xyz/donate}
donation.min-cents=100
donation.max-cents=100000
```

Both Stripe values must only ever live in environment variables. Blank values
fail closed (checkout 502, webhook 400).

Behind nginx, set `RATE_LIMIT_TRUST_FORWARDED_HEADER=true` and
`RATE_LIMIT_TRUSTED_PROXIES` to the nginx/frontend container's IP (the direct
peer address the backend sees) so rate limits use the real client IP. The
resolver only trusts `X-Forwarded-For` from those peers and walks the header
from the right, skipping trusted hops, so a client-supplied spoofed prefix is
ignored. Do not expose the backend port directly to untrusted networks while
forwarded-header trust is enabled unless you also restrict the trusted proxy
list to the actual proxy addresses.

Stripe dashboard setup, local testing with the Stripe CLI (`stripe listen
--forward-to localhost:8080/api/stripe/webhook`), test cards, and the go-live
checklist are described in the project donation plan document. Webhook events
to subscribe: `checkout.session.completed`,
`checkout.session.async_payment_succeeded`, `charge.refunded`,
`charge.dispute.created`.
