# Island Drop protocol (v2)

Two ways for the phone and the PC to talk: directly on the same Wi-Fi (the default, see "Same Wi-Fi" at the end) and
through an optional relay for when they are apart (everything before that).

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

## Same Wi-Fi (v1)
The default way the two devices talk: straight to each other on the local network, with no relay, account or
internet. The relay above is optional and only used while the devices can't reach each other directly. Both ways
use the same pairing, but separate keys and separate message ids.

**The phone listens and the PC always calls.** The PC opens no port, so Windows never shows a firewall question.

```
lanKey = HMAC-SHA256(key = secret, msg = "island-lan-v1")                  // 32 bytes
tag(label, data) = HMAC-SHA256(key = lanKey, msg = ASCII(label) ‖ data)
```

### Pairing without a relay
Pairing link / QR: `island://p#<pairId>.<secret>`. The phone stores the pairing and starts listening; the PC keeps
searching while the code is on screen. The first connection whose handshake succeeds is the pairing. A link with
a relay (`https://<worker>/p#…`) pairs both ways at once.

### Finding the phone
UDP port 47825. The PC asks from every adapter that leads somewhere (up, IPv4, has a gateway, Wi-Fi or cable, no VPN
tunnel), each time in more than one way, because networks block different ones: multicast 239.255.77.77,
the subnet's broadcast address, 255.255.255.255, the gateway (on a hotspot that is the phone) and the address that
worked last time; now and then every address of a small (/24 or less) network.

```
question = "ISLQ" ‖ 0x01 ‖ nonce(16) ‖ tag("find", nonce)[0..16)                       // 37 bytes
answer   = "ISLA" ‖ 0x01 ‖ u16be(tcpPort) ‖ tag("here", nonce ‖ u16be(tcpPort))[0..16)  // 23 bytes
```
The phone answers the sender directly and only when the tag is right, so it stays silent to everyone else on the
network. It listens on all its networks and joins the multicast group again whenever they change.

### Connection
TCP to `tcpPort`. The PC has 10 s to finish the handshake; the phone keeps at most 16 connections.

```
PC    → "ISL1" ‖ np(32 random bytes)
phone → nq(32 random bytes) ‖ tag("phone", np ‖ nq)
PC    → tag("pc", np ‖ nq)
toPhone = tag("to-phone", np ‖ nq)      toPc = tag("to-pc", np ‖ nq)         // AES-256-GCM keys, new each time
```
Either side drops the connection if the other's tag is wrong. From there on everything is in frames:

```
frame = u32be(length of the rest) ‖ AES-256-GCM(key of this direction, nonce = u32be(0) ‖ u64be(counter), type ‖ body)
```
`counter` starts at 0 in each direction and goes up by one per frame, so a frame can't be repeated, dropped or
reordered unnoticed. `type` is one byte: `J` = a JSON object, `D` = file bytes (1 to 1 048 576). The length is at most
1 048 576 + 17. A frame that fails to decrypt ends the connection. Both sides ignore JSON kinds and fields they don't know.

The PC's first frame says what the connection is for: `{"kind":"control"}`, `put` or `get`.

### Control connection
One, kept open. It carries the signals above as plain JSON frames (`{"kind":"status",…}`; no `t`/`n`, the channel already
prevents replays) and:

| kind | direction | fields | meaning |
|---|---|---|---|
| `hello` | both, first | `name` | the device's name, for display |
| `ping` / `pong` | pc → phone / answer | — | every 15 s; 40 s of silence = gone, close and search again |
| `offer` | phone → pc | `id`, `type`, `name`, `size`, `mime`, `t` | something to fetch with `get`; everything unsent is offered again after each connect |
| `withdraw` | phone → pc | `id` | cancelled on the phone |
| `received` | pc → phone | `id` | an offer that was saved before (the answer to the last try got lost) |
| `refuse` | pc → phone | `id`, `why` | the PC can't take it: without this a closed connection means "offer it again" |
| `unpair` | both | — | the pairing was removed |

### Transfers
One connection per message. `id` = b64url of 8 random bytes, made once per message and kept for every retry; the receiver
remembers the ids it saved (in the same list as the relay's `noncePrefix`es), so a retry is never saved twice. A message that
is later sent through the relay instead gets a fresh `noncePrefix` there: on the relay it is part of the encryption nonce and
must never be used for two uploads. `type` is `file` or `text`. `offer` and `put` may carry `thumb`: b64url of a small JPEG or PNG
(at most 48 KiB, 512 px) to show while the real thing is on its way.

```
PC sends:   {"kind":"put","id","type","name","size","mime","t"}  →  {"kind":"go","from":n} | {"kind":"no","why"}
            D frames for bytes [n, size)                          →  {"kind":"saved"} | {"kind":"no","why"}
PC fetches: {"kind":"get","id","from":n}                          →  {"kind":"go","size"} + D frames | {"kind":"no","why"}
            {"kind":"saved"} | {"kind":"no","why"}                →
```
- `from` is how much the receiver already has from an interrupted try; the sender continues there.
- The receiver counts the bytes itself: more than `size`, or an end before it, is a failure and never a saved file.
- A receiver may take its time (asking first, paused, writing to disk): it just doesn't read or answer. The sender
  waits as long as the control connection is alive.
- `{"kind":"cancel"}` from the sender, between D frames, means "throw it away". A connection that simply breaks
  keeps the partial file for the next try.
- `why`: `have` (already saved: counts as delivered), `declined`, `gone`, `full` (no room), `failed`.

### What this protects
Both sides prove they know the pairing secret, and everything after the handshake is encrypted and can't be changed or
replayed. Someone on the same network can see that the two devices talk and how much, not what. As on the relay, someone who
later gets hold of the pairing secret could read traffic they recorded earlier.
