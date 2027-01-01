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

### Links to open

A text whose `mime` is `text/uri-list` is one web link that its sender dropped on the island to be opened on the phone,
not only kept (also on the same Wi-Fi). The phone opens it only if it is a plain `http(s)` address, `t` is within two
minutes, and the phone is unlocked and in use; otherwise, and in older apps, it is an ordinary text. Senders use
`text/plain` again once two minutes have passed.

### Taking a file back

For a few seconds the sender of a file may ask for it back, with the signal `take-back` `{id}` (the id the phone knows
it by: the relay's `msgId`, or the message id on the same Wi-Fi). Through a relay the PC deletes the message there
first. The phone answers `took-back` `{id, how}`:

- `taken`: it was untouched, and is deleted (or stopped, if it was still arriving);
- `used`: it was opened, copied or pasted, or came more than 30 seconds ago, so it stays;
- `unknown`: the phone doesn't have it.

The same works the other way round. Once the PC has saved a file it says `returnable` `{id, seconds}`: for that long the
phone may ask with `take-back` `{id}`, and the PC answers `took-back` the same way. For the PC `used` also means: open in
a program right now, changed, renamed or moved. It puts the file into the Recycle Bin. Texts can't be taken back.

The phone only ever deletes a file that it received under that id in the last 30 seconds. A PC offers this only if the
phone's `status` signal lists `take-back` in `can` (words separated by spaces: what this app version understands).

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
| `unpair` | both | — | the pairing was removed. The phone forgets the PC and hangs up. If it wasn't reachable, the PC keeps that pairing's secret (encrypted, at most 14 days) only to connect once more and say so |

### Transfers
One connection per message. `id` = b64url of 8 random bytes, made once per message and kept for every retry; the receiver
remembers the ids it saved (in the same list as the relay's `noncePrefix`es), so a retry is never saved twice. A message that
is later sent through the relay instead gets a fresh `noncePrefix` there: on the relay it is part of the encryption nonce and
must never be used for two uploads. `type` is `file` or `text`. `offer` and `put` may carry `thumb`: b64url of a small JPEG or PNG
(at most 48 KiB, 512 px) to show while the real thing is on its way.
A file's `put` may carry `after` (how many files wait right behind it) and `rest` (their bytes together): the phone shows such
files as one. Both may change from file to file, and the phone never relies on them for anything but what it shows.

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

### Scanning with the phone's camera

If the phone's `can` lists `scan`, the PC may send `scan {id}` (`id`: 16 random bytes, base64url). The phone opens its own
camera app as from its icon, so the camera's document scanner is there; new pictures it saves are the pages (this needs access
to the photos; without it the camera is asked for one photo at a time, into a file Island made for it). Island has no camera
permission. It answers with
`scan-state {id, state, pages, name?}`:

- `open` the camera is open · `tap` a notification waits for a tap (the phone was locked) · `pages` that many so far
- `away` the camera was closed without a page: the PC takes its pill down, but a page can still come
- `making` with `name`, the file's name: `Scan, 1 page.jpg` or `Scan, 3 pages.pdf` · `cancelled`

`scan-stop {id}` from the PC ends the scan, unless its file is being made already. The camera app stays open.

The file itself then goes the normal way. The PC knows it by that name, once, for 10 minutes. A PDF from the app has one
page per photo and holds the JPEGs unchanged; the PC shows the first three without a PDF reader. Text and QR codes in photos
are read on the PC; a code gets a button only if it is a plain http(s) link without a user name in it.

### The phone as a slideshow's clicker

If the phone's `can` lists `click`, the PC sends `present {on, seconds}` when a slideshow starts (`seconds`: how long it has
been running) and `present {on: false}` when it ends. The phone answers `clicker {state}`: `tap` while it asks
whether it should be the clicker (nothing opens by itself), and `open` once the user said yes, which may be much later. Then, from the phone:

- `click {do}`: `next` or `back`. The PC presses Page Down or Page Up, and only while the slideshow is in front; otherwise
  it presses nothing and answers `present {on: true, behind: true}`.
- `laser {on, x, y}`: where the red dot is, 0 to 1 across the slide; `on: false` when it is let go. Only sent over the Wi-Fi
  connection, never through the relay. The dot goes out after a second without news.

Without a slideshow on screen the PC ignores all of these.

### Going on with a video

If the phone's `can` lists `watch`, the PC may send `watch {id, video, at}`: a random `id` as above, the 11 characters that
name a YouTube video, and the second it was at. The phone builds the address itself, so nothing but a YouTube video can be
opened this way. It answers `watching {id, state}`: `open`, or `tap` when a notification waits. The PC pauses the video when
it asks and plays it again if no answer comes within 6 seconds.

### The newest photos

Only over the Wi-Fi connection, and only while the phone's owner allows it (photo access, and the switch in the app). The
phone sends `shelf {photos, fresh?}` when the PC connects and whenever its five newest pictures change: `photos` holds
messages as in an `offer` (`id`, `name`, `size`, `mime`, `t`, `thumb`) plus `shot` (a screenshot); `fresh` is the `id` of
a screenshot taken this moment. An empty list takes everything away.

The PC fetches a picture with an ordinary `get` when it is copied or dragged out, never before. The `id`s are random and
made by the phone; anything it didn't list is answered with `no`. The PC keeps fetched pictures in its temporary folder for
a day, accepts only picture names, and marks them as coming from outside.

### The shared tray

Only over the Wi-Fi connection, and only while the PC's owner leaves it switched on. The app says `tray` in `can`; then the
PC sends `tray {items}` when the phone connects and whenever its File Tray changes, or `tray {off: true}`. Once it has that
list the phone answers with its own `tray {items}`. Each side always sends its whole list: at most 20 messages as in an
`offer` (`id`, `name`, `size`, `mime`, `t`, `thumb`), never paths, folders or pasted text.

`tray-get {id}` asks for one, and the other side sends it like any other file. `tray-drop {id}` takes one off the tray it
is on; the file itself stays. Both only work for an `id` the receiver listed itself. The `id`s are random and each side
makes its own, so a file that is on both is recognised by its name and size.

## A friend without the app

Files dropped on "A friend" are offered to one browser on the same network. This is the only time the PC listens on a
port: while the card with the QR code is up (at most 10 minutes, or until a download under way ends), and only on its
address in that network.

- The code is `http://<PC>:<port>/<22 characters>`: 128 random bits, new for every drop. Any other path is a 404.
- `/<token>` is a small page, `/<token>/0`, `/1`… the files (`GET`, `HEAD`, one `Range`), always as a download,
  `/<token>/i` a small picture and `/<token>/s` how far each file is.
- The first phone that starts a download is the only one from then on. A file counts as delivered when its last byte
  was sent and the other side closed the connection properly; then it can't be downloaded again.
- It is plain HTTP, because a browser would warn about a certificate it doesn't know. So someone who can listen in on
  the same Wi-Fi could read along. Between the PC and its own phone everything is encrypted; here it is not.

### Signing with a finger

If the phone's `can` lists `sign`, the PC may send `sign {id}` (`id`: 16 random bytes, base64url). The phone opens an empty
pad, or shows a notification while it is locked, and answers `signing {id, state, dots?}`: `tap` a notification waits ·
`open` the pad is open · `closed` it was left without a signature · `done` with `dots`, how many were sent in all.

While somebody writes, the ink comes as `ink {id, s, p}`: `s` counts the pieces from 0, `p` is a flat list of `x, y, width`
in 1/10000 of the pad's short side; a width of 0 lifts the pen. `ink {id, clear: true}` starts again. At most 100 dots are in a piece, so
it fits through a relay too. If the PC misses a piece it says `sign-again {id}` and gets everything from the start.
`sign-stop {id}` from the PC closes the pad. Neither side stores the signature: the phone forgets it when the pad is closed.

### What the PC watches, while nobody is there

If the phone's `can` lists `along`, the PC sends `along {items}` while it is locked or its screen is off and something is going
on, and `along {off: true}` when somebody is back. `items` is always the whole list, at most three that are going on and three
that are ready, each `{k, t, s, p?, left?, timer?, d?, r?}`: `k` a key that stays the same, `t` the name to show, `s` 0 going on,
1 waiting or paused, 2 something is wrong, 3 ready, `p` percent, `left` seconds, `d` bytes
that have arrived, `r` bytes a second (app 1.6.1 and later show both). One that is missing was stopped. With `timer` the
phone counts down by itself and says when it is over, also if the PC is out of reach.

It is sent when a percent changes (at most every 3 seconds, 10 through a relay), at once for news, and every 30 seconds as a sign of
life. After 95 seconds of silence the phone says when it last heard from the PC; after two hours it takes the list down.

### Tools that need both: numbers, tickets, the note, face down, the alarm, earbuds

The phone lists what it knows in `can`: `number`, `ticket`, `note`, `buds`, and `face` if it has the sensors. Its `status` also says
`alarm` (Unix ms of the next alarm, 0 for none) and, once it has measured it, `idle` (percent of battery it uses in an hour of lying
around). Everything is started by the PC, and only while the two are linked; the phone never dials, writes or switches by itself.

| kind | direction | fields | meaning |
|---|---|---|---|
| `status-request` | pc → phone | `wants` (words, may be missing) | the PC would like to hear by itself about `face`, and can show a `note`. The phone watches its sensors only while somebody wants to know |
| `number` | pc → phone | `id`, `how` (`call` or `write`), `number` (`+` and 5 to 15 digits) | show the dialer with this number in it, or a chat with it |
| `numbered` | phone → pc | `id`, `state` (`open` or `tap`) | it is on the screen, or waits in a notification |
| `ticket` | pc → phone | `id`, `n`, `of`, `sort`, `name`, `when`, `at` (Unix ms), `seat`, `size`, `bits` | one code of a ticket. `size` is 21 to 97 dots a side; `bits` is b64url of the dots row by row, the highest bit first, 1 = dark. The file itself follows as a normal message |
| `ticketed` | phone → pc | `id` | all `of` codes are kept there. They are deleted a day after `at` |
| `face` | phone → pc | `down` (bool) | it was laid on its face, or turned back |
| `note` | pc → phone | `on`, `text`, `changed` (only after a change: did it work?) | a note hangs on the locked PC, or doesn't any more |
| `note` | phone → pc | `text` (at most 90 letters) | write this on it instead. Ignored unless a note hangs there |
| `buds` | pc → phone | `id` | which Bluetooth earphones play this phone's sound? |
| `buds` | phone → pc | `id`, `name` (empty: none), `busy` (a call) | the answer |
| `buds-go` | pc → phone | `name` | they didn't come to the PC: lead the user to where they can be let go |
