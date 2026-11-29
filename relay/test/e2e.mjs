// End-to-end test against a running relay (default: `npx wrangler dev` on 127.0.0.1:8787).
// Plays both roles with the same crypto module the phone app uses.
//   node test/e2e.mjs                       SMALL_BUFFER=1 also checks backpressure (start wrangler with
//                                           --var BUFFER_BYTES:16777216; adds ~25 s)
//   PUSH_TEST_PORT=8799 also checks real push delivery (start wrangler with
//                                           --var PUSH_TEST_ORIGIN:http://127.0.0.1:8799)
//   node test/e2e.mjs --pair                prints a /p# pairing link for trying the phone app by hand
import { createHash, randomBytes as nodeRandom } from "node:crypto";
import { createServer } from "node:http";
import {
  CHUNK, blockCount, cipherSize, decryptMeta, decryptBlock, derivePair, encryptBlock, encryptMeta,
  newMeta, newPairing, unb64u, TAG, encryptSignal, decryptSignal,
} from "../public/crypto.js";

const BASE = (process.env.BASE || "http://127.0.0.1:8787").replace(/\/$/, "");
let failures = 0;
const sha = (b) => createHash("sha256").update(b).digest("hex");

function check(cond, label) {
  if (cond) console.log(`  ok   ${label}`);
  else { failures++; console.log(`  FAIL ${label}`); }
}

function client(pairId, authToken) {
  return async (method, path, { json, body } = {}) => {
    const headers = { authorization: `Bearer ${authToken}` };
    if (json !== undefined) headers["content-type"] = "application/json";
    return fetch(`${BASE}/api/p/${pairId}${path}`, { method, headers, body: json !== undefined ? JSON.stringify(json) : body });
  };
}

async function register(pairId, authHash) {
  return fetch(`${BASE}/api/register`, {
    method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ pairId, authHash }),
  });
}

// Creates the message, then uploads every part, retrying while the relay's buffer is full.
async function send(call, encKey, to, bytes, { kind = "file", name = "test.bin", mime, stopAfter } = {}) {
  const meta = newMeta({ kind, name, size: bytes.length, mime });
  const prefix = unb64u(meta.noncePrefix);
  const res = await call("POST", `/send?to=${to}`, {
    json: { meta: await encryptMeta(encKey, meta, to), size: cipherSize(bytes.length) },
  });
  if (!res.ok) throw new Error(`send ${res.status}`);
  const { msgId } = await res.json();
  const upload = (async () => {
    const blocks = blockCount(bytes.length);
    let waits = 0;
    for (let i = 0; i < blocks; i++) {
      if (stopAfter !== undefined && i >= stopAfter) return { waits, stopped: true };
      const plain = bytes.subarray(i * CHUNK, Math.min(bytes.length, (i + 1) * CHUNK));
      const cipher = await encryptBlock(encKey, prefix, i, i === blocks - 1, plain);
      for (;;) {
        const r = await call("PUT", `/part/${msgId}?n=${i + 1}`, { body: cipher });
        if (r.status === 200) break;
        if (r.status === 429) { waits++; continue; }
        throw Object.assign(new Error(`part ${i + 1}: ${r.status}`), { status: r.status });
      }
    }
    return { waits };
  })();
  return { msgId, upload, meta };
}

// Streams one message part by part (acking as it goes), then deletes it. role: the receiver's own role.
async function receive(call, encKey, item, role) {
  const meta = await decryptMeta(encKey, item.meta, role);
  const prefix = unb64u(meta.noncePrefix);
  const parts = blockCount(meta.size);
  const out = [];
  let waited = 0;
  for (let n = 1; n <= parts; n++) {
    for (;;) {
      const ack = n > 1 ? `&ack=${n - 1}` : "";
      const r = await call("GET", `/part/${item.id}?n=${n}&wait=1${ack}`);
      if (r.status === 204) { waited++; continue; }
      if (r.status !== 200) throw Object.assign(new Error(`get part ${n}: ${r.status}`), { status: r.status });
      out.push(await decryptBlock(encKey, prefix, n - 1, n === parts, new Uint8Array(await r.arrayBuffer())));
      break;
    }
  }
  await call("DELETE", `/file/${item.id}`);
  const bytes = Buffer.concat(out);
  if (bytes.length !== meta.size) throw new Error("size mismatch");
  return { meta, bytes, waited };
}

async function inbox(call, role) {
  return (await (await call("GET", `/inbox?for=${role}`)).json()).items;
}

function openSocket(pairId, authToken, role) {
  const ws = new WebSocket(`${BASE.replace(/^http/, "ws")}/api/p/${pairId}/ws?for=${role}`, ["island.v1", authToken]);
  const messages = [];
  const waiters = [];
  ws.addEventListener("message", (e) => {
    messages.push(e.data);
    for (const w of waiters.splice(0)) w();
  });
  const opened = new Promise((resolve, reject) => {
    ws.addEventListener("open", () => resolve(), { once: true });
    ws.addEventListener("error", () => reject(new Error("ws error")), { once: true });
  });
  const next = async (pred, ms = 5000) => {
    const deadline = Date.now() + ms;
    for (;;) {
      const hit = messages.find(pred);
      if (hit !== undefined) { messages.splice(messages.indexOf(hit), 1); return hit; }
      const left = deadline - Date.now();
      if (left <= 0) return null;
      await new Promise((r) => { waiters.push(r); setTimeout(r, left); });
    }
  };
  return { ws, opened, next };
}

async function main() {
  const pairing = newPairing();
  const keys = await derivePair(pairing.secret);
  const { pairId } = pairing;

  if (process.argv.includes("--pair")) {
    const r = await register(pairId, keys.authHash);
    console.log(r.ok ? `${BASE}/p#${pairId}.${pairing.secret}` : `register failed: ${r.status}`);
    console.log(`PC token for this pair: ${keys.authToken}`);
    return;
  }

  console.log(`relay: ${BASE}`);
  const call = client(pairId, keys.authToken);

  console.log("pairing");
  check((await register(pairId, keys.authHash)).status === 200, "register new pair");
  check((await register(pairId, keys.authHash)).status === 200, "register again with the same key");
  const other = await derivePair(newPairing().secret);
  check((await register(pairId, other.authHash)).status === 409, "register with a different key is rejected (409)");
  check((await client(pairId, other.authToken)("GET", "/inbox?for=pc")).status === 401, "wrong token gets 401");
  check((await fetch(`${BASE}/api/p/${pairId}/inbox?for=pc`)).status === 401, "no token gets 401");

  console.log("hardening");
  const stranger = newPairing().pairId;
  check((await client(stranger, keys.authToken)("GET", "/inbox?for=pc")).status === 401, "unregistered pair id gets 401");
  check((await client(stranger, keys.authToken)("POST", "/send?to=pc", { json: { meta: "A".repeat(60), size: 100 } })).status === 401,
    "cannot send to an unregistered pair id");
  const wsRefused = (protocols) => new Promise((resolve) => {
    const ws = new WebSocket(`${BASE.replace(/^http/, "ws")}/api/p/${pairId}/ws?for=pc`, protocols);
    ws.addEventListener("open", () => { ws.close(); resolve(false); }, { once: true });
    ws.addEventListener("error", () => resolve(true), { once: true });
  });
  check(await wsRefused([]), "WebSocket upgrade without a token is refused");
  check(await wsRefused(["island.v1", other.authToken]), "WebSocket upgrade with a wrong subprotocol token is refused");
  const huge = JSON.stringify({ pairId: stranger, authHash: other.authHash, pad: "x".repeat(64 * 1024) });
  check((await fetch(`${BASE}/api/register`, { method: "POST", headers: { "content-type": "application/json" }, body: huge })).status === 400,
    "oversized register body is refused (400)");
  check((await register(stranger, "nothex")).status === 400, "malformed register body is refused (400)");
  check((await call("GET", "/../../register")).status !== 200, "path tricks do not reach other routes");
  const page = await fetch(`${BASE}/p`);
  const csp = page.headers.get("content-security-policy") || "";
  check(page.status === 200 && csp.includes("frame-ancestors 'none'") && page.headers.get("x-frame-options") === "DENY" &&
    csp.includes("script-src 'self'") &&
    page.headers.get("x-content-type-options") === "nosniff" && page.headers.get("referrer-policy") === "no-referrer",
    "app pages carry CSP (no framing), X-Frame-Options DENY, nosniff and no-referrer");
  const js = await fetch(`${BASE}/app.js`);
  check(js.status === 200 && /javascript/.test(js.headers.get("content-type") || ""), "app scripts are still served");
  check(js.headers.get("x-content-type-options") === "nosniff", "static scripts are served with nosniff");
  const apiRes = await call("GET", "/inbox?for=pc");
  check(apiRes.headers.get("cache-control") === "no-store" && apiRes.headers.get("x-content-type-options") === "nosniff",
    "API responses are no-store and nosniff");

  const pc = openSocket(pairId, keys.authToken, "pc");
  await pc.opened;
  check(true, "pc WebSocket connected (subprotocol auth)");
  pc.ws.send("ping");
  check((await pc.next((m) => m === "pong")) === "pong", "ping gets pong");

  const smallBuffer = process.env.SMALL_BUFFER === "1";
  const firstMb = smallBuffer ? 12 : 20;  // must fit in the relay buffer, nobody downloads yet
  const firstParts = Math.ceil(firstMb / 8);
  console.log(`phone -> pc, ${firstMb} MB file uploaded first, picked up later`);
  const big = new Uint8Array(nodeRandom(firstMb * 1024 * 1024));
  const s1 = await send(call, keys.encKey, "pc", big, { name: "photo 1.jpg", mime: "image/jpeg" });
  check((await pc.next((m) => m.includes(s1.msgId))) !== null, "pc got a 'new' push as soon as the upload started");
  await s1.upload;
  let items = await inbox(call, "pc");
  check(items.length === 1 && items[0].parts === firstParts && items[0].received === firstParts, `inbox shows ${firstParts} of ${firstParts} parts`);
  const r1 = await receive(call, keys.encKey, items[0], "pc");
  check(r1.meta.name === "photo 1.jpg" && sha(r1.bytes) === sha(big), "downloaded file decrypts to identical bytes");
  check((await inbox(call, "pc")).length === 0, "pc inbox empty afterwards");
  check((await call("GET", `/part/${s1.msgId}?n=1`)).status === 404, "deleted message is gone (404)");

  console.log("pass-through: 60 MB streamed while the receiver downloads");
  const movie = new Uint8Array(nodeRandom(60 * 1024 * 1024 + 4321));
  const s2 = await send(call, keys.encKey, "pc", movie, { name: "movie.mkv", mime: "video/x-matroska" });
  items = await inbox(call, "pc");
  check(items[0].received < items[0].parts, "receiver sees the message while it is still uploading");
  const [up2, r2] = await Promise.all([s2.upload, receive(call, keys.encKey, items[0], "pc")]);
  check(sha(r2.bytes) === sha(movie), `streamed file is byte-identical (receiver waited ${r2.waited}x, sender ${up2.waits}x)`);

  if (process.env.SMALL_BUFFER === "1") {
    console.log("backpressure (small buffer)");
    const t = Date.now();
    const s3 = await send(call, keys.encKey, "pc", new Uint8Array(nodeRandom(30 * 1024 * 1024)), { name: "wait.bin" });
    const up3 = await Promise.race([s3.upload, new Promise((r) => setTimeout(() => r("timeout"), 40000))]);
    check(up3 === "timeout" || up3.waits > 0, `sender is held back while nobody downloads (${Math.round((Date.now() - t) / 1000)} s)`);
    await call("DELETE", `/file/${s3.msgId}`);
    const late = await s3.upload.then(() => null, (e) => e);
    check(late && late.status === 404, "receiver cancelling stops the sender (404)");
  }

  console.log("pc -> phone, text and an empty file");
  const text = new TextEncoder().encode("https://example.com/article?id=42");
  const t1 = await send(call, keys.encKey, "phone", text, { kind: "text", name: "shared-link.txt", mime: "text/uri-list" });
  const t2 = await send(call, keys.encKey, "phone", new Uint8Array(0), { name: "empty.txt", mime: "text/plain" });
  await Promise.all([t1.upload, t2.upload]);
  items = await inbox(call, "phone");
  check(items.length === 2, "phone inbox has 2 items");
  const rt = await receive(call, keys.encKey, items.find((i) => i.id === t1.msgId), "phone");
  check(rt.meta.kind === "text" && Buffer.from(rt.bytes).toString() === "https://example.com/article?id=42", "text round trip");
  const re = await receive(call, keys.encKey, items.find((i) => i.id === t2.msgId), "phone");
  check(re.bytes.length === 0, "empty file round trip");

  console.log("metadata binding and freshness");
  const fails = async (f) => { try { await f(); return false; } catch { return true; } };
  const m0 = newMeta({ name: "m.bin", size: 5 });
  const forPc = await encryptMeta(keys.encKey, m0, "pc");
  const forPhone = await encryptMeta(keys.encKey, m0, "phone");
  check(!(await fails(() => decryptMeta(keys.encKey, forPc, "pc"))) && !(await fails(() => decryptMeta(keys.encKey, forPhone, "phone"))),
    "meta decrypts for the role it was sent to");
  check(await fails(() => decryptMeta(keys.encKey, forPc, "phone")), "meta sent to the pc fails to decrypt as the phone");
  check(await fails(() => decryptMeta(keys.encKey, forPhone, "pc")), "meta sent to the phone fails to decrypt as the pc");
  check(await fails(() => encryptMeta(keys.encKey, m0, "nobody")) && await fails(() => decryptMeta(keys.encKey, forPc, "")),
    "unknown roles are refused");
  // The relay bounces a phone->pc message back to the phone: the phone can't read it.
  const bounce = await call("POST", "/send?to=phone", { json: { meta: forPc, size: cipherSize(5) } });
  const bounceId = (await bounce.json()).msgId;
  const bounced = (await inbox(call, "phone")).find((i) => i.id === bounceId);
  check(bounced && await fails(() => decryptMeta(keys.encKey, bounced.meta, "phone")), "a message bounced back by the relay is unreadable");
  await call("DELETE", `/file/${bounceId}`);
  const now = Date.now();
  const at = async (t) => (await decryptMeta(keys.encKey, await encryptMeta(keys.encKey, { ...m0, t }, "phone"), "phone")).stale;
  check((await at(now)) === false, "meta created now is not stale");
  check((await at(now - 49 * 3600 * 1000)) === true, "meta 49 h old is stale");
  check((await at(now - 47 * 3600 * 1000)) === false, "meta 47 h old is not stale");
  check((await at(now + 7 * 3600 * 1000)) === true, "meta 7 h in the future is stale");
  check((await at(now + 5 * 3600 * 1000)) === false, "meta 5 h in the future is not stale");
  check((await decryptMeta(keys.encKey, forPhone, "phone", now + 49 * 3600 * 1000)).stale === true, "decryptMeta honours its `now` argument");
  check(await fails(async () => decryptMeta(keys.encKey, await encryptMeta(keys.encKey, { ...m0, v: 1 }, "phone"), "phone")),
    "old-format meta (v: 1) is rejected");
  const { t: _t, ...noTime } = m0;
  check(await fails(async () => decryptMeta(keys.encKey, await encryptMeta(keys.encKey, noTime, "phone"), "phone")),
    "meta without a timestamp is rejected");
  check(m0.v === 2 && Number.isSafeInteger(m0.t) && Math.abs(m0.t - Date.now()) < 60_000, "newMeta emits v: 2 and the current time");
  const replayMeta = (await send(call, keys.encKey, "phone", new Uint8Array(3))).meta;
  const replayItems = await inbox(call, "phone");
  const metas = await Promise.all(replayItems.map((i) => decryptMeta(keys.encKey, i.meta, "phone")));
  check(metas.length === 1 && metas[0].noncePrefix === replayMeta.noncePrefix, "receiver sees the sender's noncePrefix (replay key)");
  for (const i of replayItems) await call("DELETE", `/file/${i.id}`);

  console.log("integrity");
  const small = new Uint8Array(nodeRandom(1000));
  const s4 = await send(call, keys.encKey, "pc", small);
  await s4.upload;
  const wrongLen = await call("PUT", `/part/${s4.msgId}?n=1`, { body: new Uint8Array(10) });
  check(wrongLen.status === 400, "a part with the wrong length is refused");
  check((await call("PUT", `/part/${s4.msgId}?n=2`, { body: new Uint8Array(1016) })).status === 400, "a part number past the end is refused");
  let badN = true;
  for (const n of ["0", "-1", "1.5", "abc", "", "NaN", "1e400"]) {
    if ((await call("GET", `/part/${s4.msgId}?n=${n}`)).status !== 400) badN = false;
  }
  check(badN, "invalid part numbers are refused (400)");
  check((await call("GET", `/part/${s4.msgId}?n=1&ack=-5`)).status === 200 && (await call("GET", `/part/${s4.msgId}?n=1&ack=abc`)).status === 200,
    "garbage ack values are ignored");
  check((await call("PUT", `/part/${s4.msgId}?n=1`, { body: new Uint8Array(1016) })).status === 200, "re-uploading a held part is a no-op");
  check((await call("POST", "/send?to=pc", { json: { meta: "A".repeat(60), size: -5 } })).status === 400 &&
    (await call("POST", "/send?to=pc", { json: { meta: "A".repeat(60), size: 1e300 } })).status === 400 &&
    (await call("POST", "/send?to=pc", { json: { meta: "A".repeat(60), size: "100" } })).status === 400,
    "invalid sizes are refused (400)");
  check((await call("POST", "/send?to=pc", { json: { meta: "A".repeat(60), size: 1e15 } })).status === 413, "over MAX_BYTES is refused (413)");
  check((await call("POST", "/send?to=nobody", { json: { meta: "A".repeat(60), size: 100 } })).status === 400, "unknown target is refused");
  items = await inbox(call, "pc");
  const meta4 = await decryptMeta(keys.encKey, items[0].meta, "pc");
  const block = new Uint8Array(await (await call("GET", `/part/${s4.msgId}?n=1`)).arrayBuffer());
  const tampered = block.slice(); tampered[10] ^= 1;
  const prefix = unb64u(meta4.noncePrefix);
  check(block.length === 1000 + TAG && !(await fails(() => decryptBlock(keys.encKey, prefix, 0, true, block))), "part decrypts");
  check(await fails(() => decryptBlock(keys.encKey, prefix, 0, true, tampered)), "tampered part fails to decrypt");
  check(await fails(() => decryptBlock(keys.encKey, prefix, 0, false, block)), "part without the final flag fails");
  await call("DELETE", `/file/${s4.msgId}`);

  console.log("phone notifications (Web Push)");
  const pk = await (await call("GET", "/push")).json();
  check(typeof pk.key === "string" && unb64u(pk.key).length === 65 && unb64u(pk.key)[0] === 4 && pk.subscribed === false,
    "pair gets its own VAPID key (P-256), not subscribed yet");
  check((await (await call("GET", "/push")).json()).key === pk.key, "the push key stays the same");
  check((await fetch(`${BASE}/api/p/${pairId}/push`)).status === 401, "push settings need the pair token");
  for (const bad of ["http://fcm.googleapis.com/fcm/send/x", "https://evil.example/push",
    "https://fcm.googleapis.com.evil.example/x", "https://user:pw@fcm.googleapis.com/x",
    "https://fcm.googleapis.com:8443/x", "javascript:alert(1)", 42, "https://fcm.googleapis.com/" + "x".repeat(3000)]) {
    check((await call("PUT", "/push", { json: { endpoint: bad } })).status === 400,
      `push endpoint refused: ${String(bad).slice(0, 46)}`);
  }
  check((await call("PUT", "/push", { json: { endpoint: "https://fcm.googleapis.com/fcm/send/abc:def" } })).ok &&
    (await (await call("GET", "/push")).json()).subscribed === true, "a real push service endpoint is accepted");
  check((await call("PUT", "/push", { json: { endpoint: null } })).ok &&
    (await (await call("GET", "/push")).json()).subscribed === false, "notifications can be turned off");
  check((await call("POST", "/push")).status === 409, "a test notification needs a subscription");

  const pushPort = Number(process.env.PUSH_TEST_PORT || 0);
  if (pushPort) {
    const hits = [];
    let reply = 201;
    let location = null;
    const server = createServer((req, res) => {
      let bytes = 0;
      req.on("data", (c) => { bytes += c.length; });
      req.on("end", () => {
        hits.push({ headers: req.headers, bytes });
        res.writeHead(reply, location ? { location } : {});
        res.end();
      });
    });
    await new Promise((r) => server.listen(pushPort, "127.0.0.1", r));
    // Stands in for an arbitrary host a push service redirect could point at.
    const elsewhere = [];
    const sink = createServer((req, res) => { elsewhere.push(req.url); req.resume(); res.writeHead(201); res.end(); });
    await new Promise((r) => sink.listen(0, "127.0.0.1", r));
    const waitHits = async (count) => {
      for (let i = 0; i < 60 && hits.length < count; i++) await new Promise((r) => setTimeout(r, 100));
      return hits.length >= count;
    };
    check((await call("PUT", "/push", { json: { endpoint: `http://127.0.0.1:${pushPort}/push/abc` } })).ok,
      "test push endpoint accepted (PUSH_TEST_ORIGIN)");
    const toPhone = await send(call, keys.encKey, "phone", small);
    await toPhone.upload;
    check(await waitHits(1), "sending to the phone pings its push service");
    const head = hits[0]?.headers || {};
    const vapid = /^vapid t=([^,]+), k=(\S+)$/.exec(head.authorization || "");
    check(!!vapid && vapid[2] === pk.key, "the push carries VAPID auth with the pair's key");
    if (vapid) {
      const [h64, c64, s64] = vapid[1].split(".");
      const pub = await crypto.subtle.importKey("raw", unb64u(pk.key), { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
      const valid = await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, pub, unb64u(s64),
        new TextEncoder().encode(`${h64}.${c64}`));
      const claims = JSON.parse(new TextDecoder().decode(unb64u(c64)));
      const nowSec = Date.now() / 1000;
      check(valid, "VAPID JWT signature verifies");
      check(claims.aud === `http://127.0.0.1:${pushPort}` && claims.exp > nowSec && claims.exp <= nowSec + 24 * 3600 &&
        /^https?:\/\//.test(claims.sub), "JWT audience, expiry and contact are right");
    }
    check(hits[0]?.bytes === 0 && Number(head.ttl) > 0, "the push has no payload (nothing about the file) and a TTL");
    const toPc = await send(call, keys.encKey, "pc", small);
    await toPc.upload;
    await new Promise((r) => setTimeout(r, 800));
    check(hits.length === 1, "sending to the PC doesn't notify the phone");
    const t0 = Date.now();
    const test = await (await call("POST", "/push?delay=1")).json();
    check(test.status === 201 && Date.now() - t0 >= 900 && hits.length === 2,
      "test notification is pushed after the delay and reports the push service's answer");
    for (const code of [307, 302]) {
      reply = code;
      location = `http://127.0.0.1:${sink.address().port}/stolen`;
      const redirected = await (await call("POST", "/push")).json();
      check(redirected.status === code && elsewhere.length === 0,
        `a ${code} from the push service is not followed to another host`);
    }
    check((await (await call("GET", "/push")).json()).subscribed === true, "a redirect does not drop the subscription");
    reply = 201;
    location = null;
    check((await call("PUT", "/push", { json: { endpoint: "http://127.0.0.1:1/push/abc" } })).status === 400,
      "only the exact PUSH_TEST_ORIGIN is allowed, not other local ports");
    hits.length = 1;
    reply = 410;
    const expired = await send(call, keys.encKey, "phone", small);
    await expired.upload;
    await waitHits(2);
    await new Promise((r) => setTimeout(r, 300));
    check((await (await call("GET", "/push")).json()).subscribed === false, "an expired subscription (410) is dropped");
    server.close();
    sink.close();
    for (const m of [toPhone, toPc, expired]) await call("DELETE", `/file/${m.msgId}`);
  }

  console.log("signals");
  {
    const phone = openSocket(pairId, keys.authToken, "phone");
    await phone.opened;
    const before = (await inbox(call, "pc")).length + (await inbox(call, "phone")).length;
    const status = await encryptSignal(keys.encKey, "status", { battery: 81, charging: true, name: "Galaxy ✓" }, "pc");
    phone.ws.send(JSON.stringify({ type: "signal", to: "pc", data: status }));
    const got = await pc.next((m) => m.includes('"signal"'));
    const s = got && await decryptSignal(keys.encKey, JSON.parse(got).data, "pc");
    check(s && s.kind === "status" && s.battery === 81 && s.charging === true && s.name === "Galaxy ✓",
      "a phone signal reaches the pc and decrypts there");
    const sent = await phone.next((m) => m.includes('"signal-sent"'));
    check(sent && JSON.parse(sent).delivered === 1, "the sender is told how many sockets got it");
    check(await (async () => { try { await decryptSignal(keys.encKey, JSON.parse(got).data, "phone"); return false; } catch { return true; } })(),
      "a signal for the pc doesn't decrypt as the phone");
    check(await (async () => { try { await decryptSignal(keys.encKey, status, "pc", Date.now() + 5 * 60_000); return false; } catch { return true; } })(),
      "a signal more than 2 min old is refused");

    pc.ws.send(JSON.stringify({ type: "signal", to: "phone", data: await encryptSignal(keys.encKey, "ring", {}, "phone") }));
    const ring = await phone.next((m) => m.includes('"signal"'));
    check(ring && (await decryptSignal(keys.encKey, JSON.parse(ring).data, "phone")).kind === "ring", "a pc signal reaches the phone");

    // Clipboard sync's largest signal (1,500 bytes of text) is forwarded; one past the 2,800-character limit is not.
    const clipSig = await encryptSignal(keys.encKey, "clipboard", { text: "é".repeat(750) }, "phone");
    pc.ws.send(JSON.stringify({ type: "signal", to: "phone", data: clipSig }));
    const clip = await phone.next((m) => m.includes('"signal"'));
    check(clipSig.length <= 2800 && clip && (await decryptSignal(keys.encKey, JSON.parse(clip).data, "phone")).text === "é".repeat(750),
      `a 1,500-byte clipboard signal (${clipSig.length} characters) reaches the phone`);
    pc.ws.send(JSON.stringify({ type: "signal", to: "phone", data: "A".repeat(2801) }));
    check((await phone.next((m) => m.includes('"signal"'), 800)) === null, "a 2,801-character signal is dropped");

    pc.ws.send(JSON.stringify({ type: "signal", to: "pc", data: status }));
    check((await pc.next((m) => m.includes('"type":"signal"'), 800)) === null, "a signal is never echoed back to the sender's role");
    pc.ws.send(JSON.stringify({ type: "signal", to: "phone", data: "too-short" }));
    pc.ws.send(JSON.stringify({ type: "signal", to: "phone", data: "A".repeat(3000) }));
    pc.ws.send("not json");
    pc.ws.send(JSON.stringify({ type: "new", id: "x" }));
    check((await phone.next((m) => m.includes('"signal"') || m.includes('"new"'), 800)) === null, "malformed or oversized signals are dropped");
    check((await phone.next(() => true, 300)) === null, "nothing else reaches the phone");
    pc.ws.send("ping");
    check((await pc.next((m) => m === "pong")) === "pong", "the socket still works after junk frames");
    check((await inbox(call, "pc")).length + (await inbox(call, "phone")).length === before, "signals are never stored");

    // Rate limit: 120 a minute per pair, the rest dropped.
    const burst = await encryptSignal(keys.encKey, "status", { battery: 1 }, "pc");
    for (let i = 0; i < 130; i++) phone.ws.send(JSON.stringify({ type: "signal", to: "pc", data: burst }));
    let delivered = 0;
    while (await pc.next((m) => m.includes('"type":"signal"'), 1500)) delivered++;
    check(delivered > 0 && delivered < 130, `the relay rate-limits a flood of signals (${delivered} of 130 got through)`);
    while (await phone.next((m) => m.includes("signal-sent"), 200)) { /* drain */ }
    phone.ws.close();
  }

  console.log("hello + unpair");
  check((await call("POST", "/hello?from=phone")).ok, "phone says hello");
  check((await pc.next((m) => m.includes('"paired"'))) !== null, "pc got a 'paired' push");
  const s5 = await send(call, keys.encKey, "pc", small);
  await s5.upload;
  const s6 = await send(call, keys.encKey, "pc", small, { stopAfter: 0 });
  await s6.upload;
  const closed = new Promise((r) => pc.ws.addEventListener("close", (e) => r(e.code), { once: true }));
  const poll = call("GET", `/part/${s6.msgId}?n=1&wait=1`);
  await new Promise((r) => setTimeout(r, 500));
  check((await call("DELETE", "")).ok, "unpair wipes the pair");
  check((await poll).status === 404, "a long-poll waiting during unpair ends with 404");
  check((await Promise.race([closed, new Promise((r) => setTimeout(() => r(null), 5000))])) === 4001, "unpair closes the pair's WebSockets (4001)");
  check((await call("GET", "/inbox?for=pc")).status === 401, "old token is refused after unpair");
  check((await call("GET", `/part/${s5.msgId}?n=1`)).status === 401, "old messages are unreachable after unpair");
  check((await register(pairId, keys.authHash)).ok, "same pairId can register again after unpair");
  check((await inbox(call, "pc")).length === 0, "re-registered pair starts empty");
  check((await (await call("GET", "/push")).json()).key !== pk.key, "a re-registered pair gets a fresh push key");
  await call("DELETE", "");
  pc.ws.close();

  console.log(failures ? `\n${failures} check(s) FAILED` : "\nall checks passed");
  process.exit(failures ? 1 : 0);
}

main().catch((e) => { console.error(e); process.exit(1); });
