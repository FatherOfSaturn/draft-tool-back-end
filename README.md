# Pyramid Draft Backend

Quarkus backend for the Pyramid Draft MTG cube drafting application.

## Draft formats

All formats are launched from a lobby (`POST /lobby`, `draftType` = `pyramid`,
`classic` or `burn`) or directly through their REST API:

- **pyramid** — `/game`, two-player pyramid draft.
- **classic** — `/classic-game`, rotisserie draft (one card per pass).
- **burn** — `/burn-game`, rotisserie draft where each turn drafts N cards and
  burns M cards from the pack before passing it on.

Burn draft lobby config keys, with defaults:

| key | default | meaning |
|---|---|---|
| `cubeID` | (required) | CubeCobra cube to draft |
| `packsPerPlayer` | 3 | packs dealt to each player |
| `cardsPerPack` | 15 | cards in each pack |
| `cardsDraftedPerPack` | 1 | cards a player drafts per turn |
| `cardsBurnedPerPack` | 1 | cards a player burns per turn |
| `remainderPolicy` | `burn_extras` | partial-pass handling: `burn_extras` or `draft_extras` |

The full frontend contract (schemas, turn rules, error codes, examples) is in
[`docs/burn-draft-api.md`](docs/burn-draft-api.md); a live OpenAPI document is
served at `/q/openapi` (Swagger UI at `/q/swagger-ui`).

Cube metadata can be looked up without downloading the full cube:

```http
GET /cube/{cubeID}
```

```json
{
  "cubeID": "my-cube",
  "cubeName": "My Cube",
  "cardCount": 360
}
```

Creation of a lobby resolves the cube, validates the player slots and pack
settings against its mainboard card count, and fills `config.cubeName` from the
cube when the request does not supply one. Classic and burn drafts require
`maxPlayers × packsPerPlayer × cardsPerPack <= cardCount`; pyramid drafts require
exactly two players and a cube that fits the supported pyramid pack plan.

Aggregate stats are available at `GET /stats/drafts/{pyramid|classic|burn}`:

```json
{
  "gameType": "burn",
  "totalGames": 100,
  "gamesCompleted": 40
}
```

`GET /stats/accounts` returns the total number of registered accounts as a bare
integer. Admin-authenticated equivalents live at `/admin/stats/drafts/{draftType}`
and `/admin/stats/accounts`.

Lobby state is pushed over a WebSocket instead of polled. REST remains the
command surface (create/join/leave/kick/start), while
`POST /lobby/{lobbyCode}/ws-ticket` issues a single-use ticket for
`/ws/lobby/{lobbyCode}`. The event protocol and frontend integration guide are
in [`docs/lobby-realtime-api.md`](docs/lobby-realtime-api.md). The realtime hub
and ticket store are in-process and assume the current single-backend
deployment; scaling out requires a shared bus and ticket store. Lobby cleanup
timings are configurable (`lobby.cleanup.*`), including an hourly hard-expiry
sweep that removes any lobby older than one hour by default.

The lobby browser uses `GET /lobby` and the public `/ws/lobbies` directory
socket. Lobbies can be public or private; private lobbies require a passkey to
join and store only a salted hash. The directory lists the creator's display
name, draft type, cube ID/name, player counts, and `createdAt`; clients derive
lobby age locally. Hosts are never reassigned: when the host leaves, or is
removed as stale, the lobby is deleted and its sockets are closed.

A turn is submitted as `POST /burn-game/{gameID}/draft` with
`{ "draftCardIds": [...], "burnCardIds": [...] }` and the `X-Player-Token`
header. When a pack holds fewer cards than the draft+burn quota, the turn drafts
as much of the draft quota as possible and the leftovers are burned
(`burn_extras`) or drafted too (`draft_extras`). Game creation is rejected when
`players × packsPerPlayer × cardsPerPack` exceeds the cube's card count.

## Frontend integration updates

The lobby-browser and private-lobby backend changes require the following
frontend work. The detailed wire contract is in
[`docs/lobby-realtime-api.md`](docs/lobby-realtime-api.md).

### Create lobby

- Add an optional display-name field. Omit `hostDisplayName` when it is blank;
  the backend stores `"Anonymous Player"`.
- Send `hostAccountID` only when the client already has an account ID; omit it
  for guests. It is no longer required.
- Add a public/private choice. For private lobbies, require a passkey (maximum
  64 characters) and send it with the create request:

  ```json
  {
    "draftType": "pyramid",
    "config": { "cubeID": "my-cube" },
    "hostDisplayName": "Alice",
    "privateLobby": true,
    "passkey": "friends-only"
  }
  ```

- Existing `Lobby` responses and events now include `creatorDisplayName` and
  `privateLobby`. Passkey fields are never returned. For the host, prefer
  `hostSlotIndex` from realtime events over `hostAccountID`, which may be a guest
  marker.
- `config.cubeName` is optional. When omitted or blank, the backend fills it
  from `GET /cube/{cubeID}`. The request returns `400` if the cube is missing or
  the player/pack settings do not fit it.

### Lobby browser

- Add a list view backed by `GET /lobby` and/or a single shared `/ws/lobbies`
  connection.
- Use `GET /lobby?draftType=pyramid&availableOnly=true&limit=50` for optional
  filters. Results contain only `WAITING` lobbies, newest first, with a maximum
  limit of 100.
- The dev profile allows `http://localhost:5180` and `http://127.0.0.1:5180`
  for both lobby WebSockets and REST CORS.
- Render `creatorDisplayName`, `draftType`, `cubeName` (falling back to
  `cubeID`), `currentPlayers`/`maxPlayers`, `vacantSlots`, `privateLobby`, and
  `createdAt`.
- Calculate lobby age locally from `createdAt` and refresh it with a client-side
  timer. Do not poll or expect server events solely to update age.
- Keep private lobbies visible in the list and show a private badge.
- Prompt for a passkey when joining a private lobby, send it as `passkey` in
  `POST /lobby/{lobbyCode}/join`, and handle `403` as a missing or incorrect
  passkey. Do not send a passkey to `GET /lobby/{lobbyCode}`.

### Directory WebSocket

- Connect to `/ws/lobbies` when using push instead of REST. It is public and
  read-only, so no ticket is required.
- On `lobby.directory.snapshot`, replace the whole list. On
  `lobby.directory.upsert`, replace the entry with the same `lobbyCode`. On
  `lobby.directory.removed`, delete that entry.
- Keep one directory socket for the app/session and reconnect with a fresh
  snapshot after disconnects. The handshake is rate-limited per IP, so use
  backoff and avoid creating a socket per component.
- The server does not send periodic age updates.

### Host and lobby closure

- Remove host-transfer/reassignment UI. A host leaving, or being cleaned up as
  stale, deletes the lobby for everyone.
- Handle `lobby.closed` and WebSocket close code `4004` by dropping local lobby
  state, stopping reconnects, and returning to the lobby list.
- Kicked or removed players receive `lobby.removed` and close code `4003`;
  return them to the lobby list as well.

## Reactive architecture

The request path is fully reactive (Mutiny end-to-end):

- REST resources return `Uni` and run on the event loop (Quarkus REST).
- Persistence uses reactive MongoDB Panache repositories
  (`ReactivePanacheMongoRepository`); workers and services chain `Uni`
  instead of wrapping blocking calls.
- The Scryfall cache is a reactive Panache repository; the bulk-data
  import (gzip download + line parsing) and Google ID-token verification
  are the only blocking operations left. They are explicitly dispatched
  to worker threads (`ManagedExecutor` / `runSubscriptionOn`).

Nothing on an HTTP request path may block an event-loop thread; if you
add a blocking client, offload it with `runSubscriptionOn` or convert it
to a reactive API.

## Running the tests

```bash
./gradlew build             # unit + architecture tests + coverage (no database needed)
./gradlew integrationTest   # MongoDB-backed end-to-end suites
```

The end-to-end suites are tagged `mongo` and excluded from `build`, so a CI
runner without a database still builds. Run `integrationTest` where MongoDB is
available; the address defaults to `mongodb://127.0.0.1:27017` and can be
overridden with `MONGO_TEST_CONNECTION_STRING` (e.g. a container service alias
such as `mongodb://mongodb:27017` in GitLab CI). GitHub Actions runs both
steps on an `ubuntu-24.04` runner with a `mongo:7.0.45` service container —
MongoDB 8.x refuses to start on Linux kernels 6.19–7.0.13 (SERVER-121912) and
the runner kernels are in that range, whereas 7.0 is supported on all kernels.

## Test coverage

The automated suites verify, against a real MongoDB:

- every REST endpoint and its exact JSON wire shape (field names/order) —
  these wire-format tests were captured against the pre-refactor code and
  have stayed green through the Quarkus 3.40/reactive migration;
- the Scryfall and CubeCobra integrations over **real HTTP**: the reactive
  REST clients are pointed at an in-process stub (`StubExternalApis`) that
  serves canned API responses, so config-key URL resolution, request
  building, JSON decoding, `Uni` completion and non-2xx failure handling
  are exercised end-to-end (including a full `POST /game` that downloads
  the cube over HTTP);
- the Scryfall card cache against real MongoDB: document shape, searchable
  `id`/`name` fields, full DTO round-trip, and cache-served reads with an
  unreachable API URL (proving no fallback call happens);
- lobby realtime behaviour: ticket issuance/single use, WebSocket handshake
  rejection, snapshots, pushed updates, presence, kicked-player removal, and
  lobby closure;
- local JWT issue/verify (HS256) and token revocation via the login flows.

Only these need manual verification after deployment: a real Google OAuth
login (the JWKS/RS256 path; tests use dev-mode tokens), live Scryfall
rate-limit behaviour (429/Retry-After), and the Scryfall bulk-data import
job (downloads hundreds of MB and is disabled in tests).

## Prerequisites

- Java 25 (Gradle 9.9 wrapper ships with the repo)
- Docker (for the local MongoDB/JSON-server compose stack)
- Node.js (for json-server)
- A MongoDB on `localhost:27017` for the integration tests (or Docker:
  `docker run -d -p 27017:27017 mongo:8`) — the test profile connects there
  directly instead of using Dev Services

## Quick Start

```bash
# Start MongoDB
docker compose -f src/main/docker/docker-compose.yml up -d

# Start json-server (dev only)
json-server --watch db.json

# Run the app
./gradlew clean build quarkusDev
```

## Profiles

| Profile | Use |
|---------|-----|
| `dev`   | Local development with json-server |
| `prod`  | Production with CubeCobra API |

Configure via `quarkus.profile` in `application.properties`.

## Testing the Account System

### Quick Start (Dev Mode)

The backend ships with a **dev mode** that bypasses Google JWT signature verification.
Dev mode is enabled by default in `application.properties` via `google.oauth.dev-mode=true`.

To test account endpoints with Insomnia:

1. Start the app: `./gradlew quarkusDev`
2. Open the included `insomnia-collection.json` in Insomnia
3. Run **Dev Resources → Generate Dev Token** — this creates a signed JWT with your desired user info
4. Copy the `idToken` from the response
5. Paste it into **Account Service → Login** (replace `<google-id-token>` with the copied value)
6. Run **Login** — the response contains the `accountID` to use in subsequent requests

You can customize the dev token with query parameters:
`GET /dev/token?sub=my-id&email=test@example.com&name=My+Name`

When `google.oauth.dev-mode=true`, the `GoogleTokenVerifier` parses the JWT header and payload
without verifying the cryptographic signature, so any properly-formed JWT will work.

### Full End-to-End with Real Google Tokens

For production or end-to-end testing with real Google authentication:

1.  Go to the [Google Cloud Console](https://console.cloud.google.com/)
2.  Create a project (or select an existing one)
3.  Navigate to **APIs & Services > Credentials**
4.  Click **Create Credentials > OAuth client ID**
5.  Choose **Web application** as the application type
6.  Add your front-end URL to **Authorized JavaScript origins** (e.g. `http://localhost:5173`)
7.  Add your front-end URL to **Authorized redirect URIs** (e.g. `http://localhost:5173`)
8.  Copy the generated **Client ID**
9.  Set it in `application.properties`:
    ```properties
    google.oauth.client-id=YOUR_CLIENT_ID
    google.oauth.dev-mode=false
    ```
10. Your front-end should use the [Google Identity Services library](https://developers.google.com/identity/gsi/web) to obtain an ID token, then POST it to `/account/login`.

To get a test ID token *without* a front-end:
- Visit [Google's OAuth 2.0 Playground](https://developers.google.com/oauthplayground/)
- Under "Scopes & APIs", enter `openid email profile` and click "Authorize APIs"
- Exchange the authorization code for tokens
- Use the `id_token` value in your login request

**Important:** The ID token must have `email_verified: true` for the backend to accept it.
Google only sets this for accounts with a verified email (most Google accounts qualify).

## Testing

```bash
./gradlew test
```

Coverage reports are generated at `build/reports/jacoco/test/html/index.html`.

## Build & Deploy

```bash
# Build native executable
./gradlew build -Dquarkus.package.type=native

# Docker build
docker build -f src/main/docker/Dockerfile.jvm -t pyramid-draft-backend .
```

## Runtime configuration (CORS and WebSocket origins)

Both the REST CORS allowlist and the lobby WebSocket Origin allowlist can be set
per container, with no rebuild:

```bash
docker run -d -p 8080:8080 \
  -e QUARKUS_PROFILE=prod \
  -e MONGO_CONNECTION="$MONGO_CONNECTION" \
  -e APP_JWT_SECRET="$APP_JWT_SECRET" \
  -e CORS_ORIGINS="https://app.example.com,https://staging.example.com" \
  -e LOBBY_WS_ALLOWED_ORIGINS="https://app.example.com,https://staging.example.com" \
  -e STRIPE_SECRET_KEY="$STRIPE_SECRET_KEY" \
  -e STRIPE_WEBHOOK_SECRET="$STRIPE_WEBHOOK_SECRET" \
  -e DONATION_SUCCESS_URL="https://app.example.com/donate/thanks?session_id={CHECKOUT_SESSION_ID}" \
  -e DONATION_CANCEL_URL="https://app.example.com/donate" \
  pyramid-draft-backend
```

| Variable | Purpose | Default when unset |
|----------|---------|--------------------|
| `CORS_ORIGINS` | Comma-separated origins for REST CORS | `prod`: `https://pyramiddraft.xyz,https://dev.pyramiddraft.xyz`; `dev`: none |
| `LOBBY_WS_ALLOWED_ORIGINS` | Comma-separated origins for lobby `/ws/lobby/{code}` and `/ws/lobbies` | `prod`: none (same-origin only); `dev`: localhost ports 3000/5173/5180 |
| `STRIPE_SECRET_KEY` | Restricted Stripe API key (Checkout Sessions write). Blank = donations fail closed (502) | none |
| `STRIPE_WEBHOOK_SECRET` | Webhook signing secret (`whsec_...`). Blank = every webhook fails verification (400) | none |
| `DONATION_SUCCESS_URL` | Frontend page Stripe returns the donor to; `{CHECKOUT_SESSION_ID}` is a literal Stripe placeholder | `https://pyramiddraft.xyz/donate/thanks?session_id={CHECKOUT_SESSION_ID}` |
| `DONATION_CANCEL_URL` | Frontend page for cancelled checkouts | `https://pyramiddraft.xyz/donate` |
| `RATE_LIMIT_TRUST_FORWARDED_HEADER` | Trust `X-Forwarded-For` when the direct peer is in `RATE_LIMIT_TRUSTED_PROXIES`; set `true` behind nginx | `false` |
| `RATE_LIMIT_TRUSTED_PROXIES` | Comma-separated direct proxy IPs allowed to supply `X-Forwarded-For` (the nginx container IP in Compose) | none |

Quarkus' own `QUARKUS_HTTP_CORS_ORIGINS` also works and takes precedence over
`CORS_ORIGINS`. Origins must include the scheme and port, and must match what the
browser sends exactly (e.g. `https://app.example.com`, not `app.example.com`).
Setting an empty value disables cross-origin access for that mechanism.

# BUGS
1. Multiface card data is strange, Meld structure different from Day/Night, not sure about other flips. Will need something to get image URL's in a good structure in the base Object.

# Cleanup
1. Think of a good way to create commonality between the cube cobra structure of cards, and scryfall structure of cards. Or, rip out cube cobra structure and only take ID's (Would lose preffered art in the cube if you do not use the cube data)