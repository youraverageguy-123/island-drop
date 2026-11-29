# Island Drop protocol (v2)

Single source of truth for the relay (`relay/src/index.ts`), the phone app (`relay/public/crypto.js`,
`relay/public/app.js`, `relay/public/sw.js`) and the PC side (`mod/dynamic-island-for-windows.wh.cpp`).
The relay only ever sees ciphertext and a hash of the auth token.

v2 stores data in the pair's Durable Object (no R2, so no payment method is needed) and streams:
a receiver can download parts while the sender is still uploading, and parts are deleted as soon as
they are acknowledged. The relay only holds a bounded buffer (`BUFFER_BYTES`, default 1 GiB), so files
of any size pass through as long as both devices are online. Small files simply wait in the buffer
until the receiver comes online (up to 24 h).

## Encoding
- `b64url` = base64url without padding (RFC 4648 §5).
- All integers in binary formats are big-endian.
- Strings are UTF-8.

## Pairing
Generated on the PC (BCryptGenRandom):

| value     | size     | form          |
|-----------|----------|---------------|
| `pairId`  | 16 bytes | b64url, 22 ch |
| `secret`  | 32 bytes | b64url, 43 ch |

Derived by both sides (`secret` here means the 32 raw bytes):

```
authToken = b64url( HMAC-SHA256(key = secret, msg = "island-auth-v1") )   // 43 chars
authHash  = hex( SHA-256( ASCII(authToken) ) )                           // 64 lowercase hex chars
encKey    = HMAC-SHA256(key = secret, msg = "island-enc-v1")              // 32 bytes, AES-256-GCM key
```

Pairing QR / link: `https://<worker>/p#<pairId>.<secret>` — the secret lives in the URL fragment, so it never
reaches the server. The phone stores derived keys only.

## Message format
A message is one file (or one shared text) going one way.

### Metadata
```json
{ "v": 2, "kind": "file" | "text", "name": "photo.jpg", "size": 123456,
  "mime": "image/jpeg", "noncePrefix": "<b64url of 8 bytes>", "chunk": 8388608, "t": 1795651200000 }
```
`kind: "text"` carries shared text or a link as the body (UTF-8); `name` is a suggested filename
(e.g. `shared-text.txt`), `mime` is `text/plain` (or `text/uri-list` for a single URL).

Encrypted for the server:
```
nonce = 12 random bytes
meta  = b64url( nonce ‖ AES-256-GCM(encKey, nonce, plaintext = UTF-8(JSON), aad = ASCII("island-meta-v2:" + to)) )
```
(AES-GCM output = ciphertext ‖ 16-byte tag.) `to` is the receiving role, `pc` or `phone` (the same value as
`send?to=`), so a message can't be bounced back to its sender or delivered the wrong way: the receiver decrypts
with its own role and the tag fails otherwise.

`t` is the sender's clock in Unix milliseconds when it created the message.

### Replay protection (receiver)
The relay could re-serve a message it already delivered. Receivers therefore:
1. reject meta whose `t` is more than **48 h** in the past or more than **6 h** in the future (stale), and
2. remember the `noncePrefix` of every message they finished saving, or discarded as stale or duplicate, until **48 h** after the later of the time they saw it and its `t`
   (persisted across restarts; a `t` up to 6 h ahead must not outlive its entry). A message whose `noncePrefix` is already remembered is a replay.

A stale or replayed message is not saved: the receiver deletes it from the relay (`DELETE /file/:msgId`) and
drops it silently. Meta that fails to decrypt is handled as before (unreadable).

### Body
- `CHUNK` = 8 MiB = 8 388 608 bytes of plaintext. `n = max(1, ceil(size / CHUNK))` blocks.
- Block `i` (0-based) covers plaintext bytes `[i*CHUNK, min(size, (i+1)*CHUNK))`. An empty file is one empty block.
- `nonce_i = noncePrefix (8 bytes) ‖ u32be(i)`.
- `aad_i = 0x01` for the last block (`i == n-1`), else `0x00`.
- `block_i = AES-256-GCM(encKey, nonce_i, plaintext_i, aad_i)` → `len(plaintext_i) + 16` bytes.
- Every non-final block is exactly `CHUNK + 16` bytes. Block `i` is uploaded and downloaded as **part `i + 1`**.
- From the ciphertext size alone: `parts = max(1, ceil(cipherSize / (CHUNK + 16)))`.

A receiver decrypts part by part, must see the final-AAD block last, and must check the total plaintext length
equals `size`. Any tag failure = reject the whole message.

## HTTP API
Base: `https://<worker>`. All `/api/p/:id/*` calls need `Authorization: Bearer <authToken>` (401 otherwise).
`:id` = pairId, `:msgId` = UUID, roles are `pc` and `phone`. JSON bodies use `Content-Type: application/json`.

| method + path | body | response |
|---|---|---|
| `POST /api/register` | `{pairId, authHash}` | 200 `{ok:true}` if new or same hash; 409 if a different hash is registered |
| `POST /api/p/:id/send?to=pc\|phone` | `{meta, size}` (`size` = total ciphertext bytes) | 200 `{msgId}`; pushes `{"type":"new","id"}` to the target role at once; 413 if over `MAX_BYTES` |
| `PUT /api/p/:id/part/:msgId?n=` | raw block bytes, `Content-Length` must equal the part's exact length | 200 `{ok:true}`; **429** = buffer full, retry (the server already waited up to 25 s for room); 404 = message deleted (receiver cancelled) |
| `GET /api/p/:id/part/:msgId?n=[&wait=1][&ack=k]` | — | 200 part bytes; **204** = not uploaded yet (with `wait=1` the server waits up to 25 s first), ask again; 410 = sender gave up (no upload for 10 min) or part already acknowledged; 404 = message gone. `ack=k` first frees parts `1..k` |
| `GET /api/p/:id/inbox?for=pc\|phone` | — | 200 `{items:[{id, meta, size, created, parts, received}]}` (oldest first; `received < parts` while still uploading) |
| `DELETE /api/p/:id/file/:msgId` | — | 200 `{ok:true}`. Receiver: after saving (frees what is left). Sender: to cancel |
| `POST /api/p/:id/hello?from=phone` | — | 200; pushes `{"type":"paired"}` to the `pc` role |
| `GET /api/p/:id/push` | — | 200 `{key, subscribed}`; `key` = b64url of the pair's VAPID public key (65-byte P-256 point), made on first use |
| `PUT /api/p/:id/push` | `{endpoint}` (a Web Push subscription endpoint, or `null` to stop) | 200; 400 unless `https` on a known push service host |
| `POST /api/p/:id/push?delay=0..10` | — | test notification: after `delay` s, one push; 200 `{status}` = the push service's HTTP status (0 = not sent); 409 if not subscribed |
| `DELETE /api/p/:id` | — | 200; unpair: deletes every message, the stored hash and the push subscription |
| `GET /api/p/:id/ws?for=pc\|phone` | WebSocket upgrade | 101 |

Receiver loop: for `n = 1..parts`: `GET part n` with `wait=1` and `ack=n-1`, retrying on 204; decrypt; write.
Then `DELETE file`. Sender loop: `POST send`, then `PUT` each part, retrying on 429 (show "waiting for the
other device"). There is no "complete" call: a message is complete once all its parts have arrived.

### Phone notifications (Web Push)
The phone subscribes with `applicationServerKey` = the pair's `key` and stores the subscription endpoint with
`PUT push`. On every `POST send?to=phone` the relay POSTs an **empty** push (no payload) to that endpoint with
`Authorization: vapid t=<ES256 JWT {aud: endpoint origin, exp: +12 h, sub: relay origin}>, k=<key>`,
`TTL: 86400`, `Urgency: high`. A 404/410 answer drops the subscription. The phone's service worker then reads
`/inbox?for=phone` and decrypts the metadata itself to show the notification, so neither the relay nor the push
service learns anything about the file. Allowed endpoint hosts: `fcm.googleapis.com`, `android.googleapis.com`,
`updates.push.services.mozilla.com`, `*.notify.windows.com`, `web.push.apple.com`.

### WebSocket
- Auth: `Authorization: Bearer <authToken>` header, or (browsers) subprotocols
  `Sec-WebSocket-Protocol: island.v1, <authToken>`; the server then selects `island.v1`.
- Server → client text frames: `{"type":"new","id":"<msgId>"}`, `{"type":"paired"}`,
  `{"type":"signal","data":"<signal>"}`, `{"type":"signal-sent","delivered":<n>}`. Clients ignore types they don't know.
- Client → server text frames: `ping` (keepalive) and `{"type":"signal","to":"pc"|"phone","data":"<signal>"}`.
- Keepalive: client sends the text frame `ping`, server answers `pong` (handled without waking the Durable Object).
- On (re)connect, clients re-check `/inbox`; the socket is a hint, the inbox is the truth.

### Signals
Small live messages that are not files: nothing is stored, and a signal for a device that isn't connected is lost.
The relay forwards a signal frame to every socket of the other role (never back to the sender's role) and
answers the sender with `signal-sent` = how many sockets got it. Frames over 4 KB, `data` that isn't 40–2800
b64url characters, and more than 120 signals a minute per pair are dropped silently.

```
signal = b64url( nonce(12) ‖ AES-256-GCM(encKey, nonce, plaintext = UTF-8(JSON), aad = ASCII("island-signal-v1:" + to)) )
JSON   = { "v": 1, "kind": "<kind>", "t": <sender clock, Unix ms>, "n": "<b64url of 12 random bytes>", ...fields }
```
A receiver drops a signal that doesn't decrypt for its own role, has `|t − now| > 2 min`, or repeats an `n` it saw
in the last 5 minutes (kept in memory only).

| kind | direction | fields | meaning |
|---|---|---|---|
| `status` | phone → pc | `battery` (0–100), `charging` (bool), `name` (device name) | the phone's battery; sent on connect, on plug / unplug, at 20 / 10 / 100 %, otherwise at most every 2 min while the level changes |
| `status-request` | pc → phone | — | "send a `status` now" (the PC just connected) |
| `ring` | pc → phone | — | ring loudly (alarm sound, even on silent) until stopped or 60 s |
| `ring-stop` | pc → phone | — | stop ringing |
| `ring-state` | phone → pc | `ringing` (bool) | the phone started or stopped ringing |
| `received` | pc → phone | `id` (the message's relay id) | the PC saved a message the phone sent (the phone's list shows "Delivered"). If the phone missed it, a sent message that is gone from `/inbox?for=pc` counts as delivered too |
| `clipboard` | pc → phone | `text`, `p` | automatic clipboard sync (off by default on the PC and on the phone): put `text` on the phone's clipboard. `p` is filler (`x` repeated) so that the JSON-escaped `text` plus `p` is always 1,900 bytes: every clipboard signal has the same length. Text longer than that once escaped is not synced (the user sends it as a `text` message with Ctrl+Alt+P). The PC never sends text a password manager marked private, and at most 20 a minute. The phone applies only a `t` newer than the last one it applied (kept across restarts), at most one every 2 s |

The PC never sends a signal whose `data` would be over 2,800 characters (the relay would drop it); the phone's
signals are far smaller. Receivers ignore kinds and fields they don't know. The relay still sees *when* a signal
is sent and which way, so it can tell that something was copied on the PC, never what.

## Limits and retention
- `BUFFER_BYTES` (default 1 GiB): unacknowledged bytes the relay holds per pair. Uploads wait (429) when full.
- `MAX_BYTES` (default 200 GiB): largest message.
- Complete messages nobody picked up are deleted after 24 h; unfinished uploads with no activity for 1 h are deleted.
- Cloudflare free plan, per day: 100 000 Worker requests and 100 000 storage rows written. One 8 MiB part is
  about 5 rows to store plus 5 to delete, so roughly 70–80 GB of transfers per day fit in the free plan.
