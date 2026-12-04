# Lobby realtime API

This document is the frontend contract for lobby state after polling was
replaced by a WebSocket push channel. REST is still the command surface; the
socket is read-only and pushes authoritative lobby snapshots, updates, presence,
and closure.

- Polling `GET /lobby/{lobbyCode}` as the primary state mechanism is deprecated.
- `GET /lobby/{lobbyCode}` remains available as a fallback and for compatibility.
- Existing create/join/leave/kick/start REST requests and responses are
  unchanged.

---

## Lifecycle

```text
1. POST /lobby                     -> { lobby, playerToken }
2. POST /lobby/{code}/ws-ticket    -> { ticket, expiresAt, websocketPath }
3. Connect to websocketPath        -> lobby.snapshot
4. Mutations use REST commands     -> lobby.updated pushed to every socket
5. Players connect/disconnect      -> lobby.presence pushed to remaining sockets
6. Lobby deleted                   -> lobby.closed, then server closes the socket
```

Keep the `playerToken` from create/join. It is the credential used to request a
ticket and to issue REST commands. The ticket is **single use** and must never
be reused or cached for a reconnect.

---

## 1. Issue a WebSocket ticket

```http
POST /lobby/{lobbyCode}/ws-ticket
Content-Type: application/json

{
  "playerToken": "..."
}
```

Success: `200 OK`

```json
{
  "ticket": "h3K...base64url...",
  "expiresAt": "2026-12-04T12:00:30Z",
  "websocketPath": "/ws/lobby/ABCD1234?ticket=h3K...base64url..."
}
```

| Status | Meaning |
|---|---|
| `400` | `playerToken` missing or blank |
| `403` | The token does not belong to a player in this lobby |
| `404` | The lobby does not exist |
| `429` | Too many lobby requests from this client |

Ticket properties:

- 256 bits of randomness, URL-safe base64.
- Valid for 30 seconds by default (`lobby.ws.ticket-ttl`).
- Consumed atomically during the WebSocket handshake.
- Bound to one lobby and one player token.
- Issued only while that player is still in the lobby.

Because the ticket is consumed before the upgrade completes, replaying it —
including from an access log — fails.

---

## 2. Open the WebSocket

Use the `websocketPath` returned by the ticket endpoint:

```text
ws://host/ws/lobby/{lobbyCode}?ticket={ticket}
wss://host/ws/lobby/{lobbyCode}?ticket={ticket}
```

Use `wss` whenever the page is served over HTTPS. The ticket is in the query
string because browsers cannot set custom headers on a WebSocket handshake.

Handshake failures happen before a socket is opened:

| HTTP status | Meaning |
|---|---|
| `400` | Malformed lobby code |
| `401` | Missing, expired, reused, or wrong-lobby ticket |
| `403` | Origin not allowed |
| `429` | Handshake rate limit exceeded |

After a successful upgrade, the server sends one `lobby.snapshot` immediately.
The client does not need to send an authentication or subscribe message.

---

## 3. Event envelope

Every server message is a JSON object:

```json
{
  "type": "lobby.updated",
  "lobbyCode": "ABCD1234",
  "revision": 7,
  "hostSlotIndex": 0,
  "onlineSlots": [0, 2],
  "lobby": { "...": "same shape as the REST Lobby" },
  "occurredAt": "2026-12-04T12:00:00Z"
}
```

- `revision` increases for every event in a lobby. A socket delivers events in
  order; the revision is useful when reconciling a REST command response with a
  pushed event.
- `hostSlotIndex` is the current host slot, or `null` if no host can be resolved.
  Prefer it over matching `hostAccountID`, which is a hashed marker for guests.
- `onlineSlots` is a sorted list of slot indexes with at least one live
  connection. Multiple tabs for one player count as one slot.
- `lobby` is the complete lobby state, identical to the REST `Lobby` shape.
  Replace local state with it; do not merge patches.
- `occurredAt` is the server timestamp.

Fields that do not apply to an event are omitted.

---

## 4. Event types

### `lobby.snapshot`

Sent once after connecting.

```json
{
  "type": "lobby.snapshot",
  "lobbyCode": "ABCD1234",
  "revision": 1,
  "hostSlotIndex": 0,
  "onlineSlots": [0],
  "lobby": {
    "lobbyCode": "ABCD1234",
    "draftType": "pyramid",
    "config": { "cubeID": "my-cube" },
    "hostAccountID": "acct-1",
    "players": [
      {
        "accountID": "acct-1",
        "displayName": "Alice",
        "slotIndex": 0,
        "lastPollAt": "2026-12-04T11:59:50Z"
      }
    ],
    "minPlayers": 2,
    "maxPlayers": 12,
    "gameID": null,
    "status": "WAITING",
    "createdAt": "2026-12-04T11:59:45Z",
    "hostAloneSince": null
  },
  "occurredAt": "2026-12-04T12:00:00Z"
}
```

Treat the snapshot as authoritative: replace local lobby state, then apply later
events.

### `lobby.updated`

Sent after a successful join, leave, kick, host reassignment, start, or
stale-player cleanup. The `lobby` field contains the full new state.

When `status` becomes `STARTED`, navigate to the game using `lobby.gameID`.
There is no separate `lobby.started` event.

### `lobby.presence`

Sent when the set of connected players changes. It has no `lobby` field.

```json
{
  "type": "lobby.presence",
  "lobbyCode": "ABCD1234",
  "revision": 5,
  "hostSlotIndex": 0,
  "onlineSlots": [0, 1],
  "occurredAt": "2026-12-04T12:00:05Z"
}
```

`hostSlotIndex` may be `null` on a presence event generated by a disconnect, so
clients should keep their last known host unless a snapshot/update supersedes
it.

### `lobby.closed`

Sent before the server closes a deleted lobby. The server then closes with code
`4004`.

```json
{
  "type": "lobby.closed",
  "lobbyCode": "ABCD1234",
  "revision": 12,
  "onlineSlots": [0],
  "occurredAt": "2026-12-04T12:05:00Z",
  "message": "Lobby closed after inactivity"
}
```

Clients should stop reconnecting and return to the lobby list/landing page.

### `lobby.removed`

Sent to a player who was kicked, left, or was cleaned up as stale, just before
that player's socket is closed with code `4003`. The lobby itself may still
exist for the remaining players.

```json
{
  "type": "lobby.removed",
  "lobbyCode": "ABCD1234",
  "revision": 14,
  "onlineSlots": [0],
  "occurredAt": "2026-12-04T12:06:00Z",
  "message": "You were removed from the lobby"
}
```

### `error`

Sent only when the connection cannot finish opening. The server then closes with
code `4001`.

```json
{
  "type": "error",
  "lobbyCode": "ABCD1234",
  "revision": 0,
  "onlineSlots": [],
  "occurredAt": "2026-12-04T12:00:00Z",
  "message": "Invalid lobby connection"
}
```

---

## 5. Presence and heartbeats

- A player is online while they have at least one authenticated WebSocket
  connection.
- The server sends WebSocket pings every 20 seconds. Browsers answer pings
  automatically, so the frontend does **not** send heartbeat messages.
- While connected, the server persists the player's heartbeat in MongoDB. The
  configurable stale-player cleanup therefore does not remove active players.
- After a disconnect, the player becomes offline immediately in
  `onlineSlots`, but their player record is retained for up to the stale-player
  timeout so a quick reconnect does not lose their seat.
- A lobby with only its host remaining is deleted after the configurable
  host-alone timeout.
- Every lobby, regardless of status, is hard-deleted once it is older than the
  configurable max lobby age. This hourly safety net prevents abandoned lobby
  documents from lingering indefinitely.
- The client should not send commands over the socket. Commands stay on REST.

---

## 6. Reconnect behavior

Reconnect with a **fresh ticket** every time:

```text
disconnect -> wait with backoff -> POST ws-ticket -> open new socket -> snapshot
```

Recommended policy:

- Reconnect on abnormal closures and network errors.
- Use exponential backoff with jitter, e.g. 1s, 2s, 4s, 8s, capped at 30s.
- Reset the backoff after a successful snapshot.
- Request a new ticket on every attempt; never reuse a ticket.
- On `4004` / `lobby.closed`, stop reconnecting.
- On `4003` / `lobby.removed`, stop reconnecting and return to the lobby list.
- On `4001`, request a new ticket once; if it still fails, stop and surface the
  error.
- On `403`, do not retry in a loop — the page origin is not allowed.

Because the snapshot is authoritative, a reconnect automatically repairs any
missed events.

---

## 7. REST command fallback

If WebSockets are unavailable, keep using the existing REST API:

```http
GET /lobby/{lobbyCode}
X-Player-Token: <playerToken>
```

This returns the same `Lobby` shape and now persists the heartbeat. It does not
provide `hostSlotIndex` or `onlineSlots`; presence indicators should be hidden or
treated as unknown in fallback mode.

Polling is a fallback only. Prefer the socket whenever it is available.

---

## 8. Minimal JavaScript client

```js
async function openLobbySocket(lobbyCode, playerToken, onEvent) {
  const ticketResponse = await fetch(`/lobby/${lobbyCode}/ws-ticket`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ playerToken }),
  });
  if (!ticketResponse.ok) {
    throw new Error(`Ticket request failed: ${ticketResponse.status}`);
  }

  const { websocketPath } = await ticketResponse.json();
  const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
  const socket = new WebSocket(`${scheme}://${location.host}${websocketPath}`);

  socket.addEventListener('message', (message) => {
    const event = JSON.parse(message.data);
    onEvent(event);
  });

  return socket;
}
```

Example event handling:

```js
function handleLobbyEvent(event) {
  switch (event.type) {
    case 'lobby.snapshot':
    case 'lobby.updated':
      setLobby(event.lobby);
      setHostSlot(event.hostSlotIndex);
      setOnlineSlots(event.onlineSlots);
      if (event.lobby.status === 'STARTED') {
        navigateToGame(event.lobby.gameID);
      }
      break;
    case 'lobby.presence':
      setOnlineSlots(event.onlineSlots);
      break;
    case 'lobby.closed':
      setLobby(null);
      stopReconnecting();
      navigateToLobbyList();
      break;
    case 'lobby.removed':
      setLobby(null);
      stopReconnecting();
      navigateToLobbyList();
      break;
    case 'error':
      console.error('Lobby socket error:', event.message);
      break;
  }
}
```

---

## 9. Security notes

- Tickets are single-use and expire in 30 seconds.
- Invalid tickets are rejected during the HTTP upgrade, before a socket opens.
- Browser `Origin` is checked. By default, same-origin is allowed and
  cross-origin is rejected. Configure additional origins with
  `LOBBY_WS_ALLOWED_ORIGINS` (comma-separated, e.g.
  `https://app.example.com,https://staging.example.com`).
- Handshakes are rate-limited per client IP.
- Use `wss` in production.
- The ticket appears in the access-log URL, but it is consumed during the
  handshake and can never be replayed.

The realtime hub and ticket store are process-local. The current deployment is a
single backend instance. If the backend is scaled horizontally, both need a
shared store/bus (for example Redis pub/sub and a shared ticket store) or sticky
routing.

---

## 10. Configuration

| Property | Default | Purpose |
|---|---|---|
| `lobby.cleanup.stale-player-timeout` | `PT60S` | Remove players without a heartbeat for this long |
| `lobby.cleanup.host-alone-timeout` | `PT5M` | Delete a lobby that has only its host for this long |
| `lobby.cleanup.max-lobby-age` | `PT1H` | Hard delete any lobby older than this, checked hourly |
| `lobby.ws.ticket-ttl` | `PT30S` | Ticket lifetime |
| `lobby.ws.allowed-origins` | empty | Extra browser origins; empty means same-origin only |
| `LOBBY_WS_ALLOWED_ORIGINS` | — | Environment override for the origin allowlist |
| `rate-limit.lobby-ws.max` | `60` | Handshakes per client IP per window |
| `rate-limit.lobby-ws.window` | `PT60S` | Handshake rate-limit window |
| `rate-limit.enabled` | `true` | Master switch for REST and handshake limits |
| `quarkus.websockets-next.server.auto-ping-interval` | `20s` | Server ping interval |
| `quarkus.websockets-next.server.max-message-size` | `16384` | Max inbound frame size |
| `quarkus.websockets-next.server.max-pending-messages` | `16` | Per-connection backpressure |
| `quarkus.http.limits.max-connections` | `1000` | Total HTTP/WebSocket connection cap |

---

## 11. Close codes

| Code | Meaning |
|---|---|
| `4001` | Connection could not be established/authenticated after upgrade |
| `4003` | Player was removed from the lobby (left, kicked, or stale) |
| `4004` | Lobby was deleted or expired |
| `1000` | Normal client disconnect |
| `1001` | Server going away |
| `1011` | Unexpected server error |
