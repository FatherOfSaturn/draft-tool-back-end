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
| GET | `/donations/me` | `/api/donations/me` | JWT (`user`) | `{donor, lifetimeCents, currency}` — net of refunds, disputes excluded |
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
- `502` when Stripe rejects session creation; `503` fail-closed when
  `STRIPE_SECRET_KEY` is not configured.
- Rate-limited per IP (`rate-limit.donations.*`).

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
fail closed (checkout 503, webhook 400).

Stripe dashboard setup, local testing with the Stripe CLI (`stripe listen
--forward-to localhost:8080/api/stripe/webhook`), test cards, and the go-live
checklist are described in the project donation plan document. Webhook events
to subscribe: `checkout.session.completed`,
`checkout.session.async_payment_succeeded`, `charge.refunded`,
`charge.dispute.created`.
