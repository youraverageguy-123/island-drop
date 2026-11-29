// Node helper for the Android tests: plays the PC (or produces crypto vectors) with the same crypto module
// the phone web app uses (relay/public/crypto.js), so the Kotlin code is checked against it.
//   node peer.mjs vectors                                  -> JSON test vectors on stdout
//   node peer.mjs verify-meta <secret> <meta> <role>       -> decrypted meta as JSON
//   node peer.mjs verify-block <secret> <prefix> <index> <last 0|1> <cipherB64u>  -> {sha, size}
//   node peer.mjs pc-send <base> <pairId> <secret> <size> <name> [holdMs]  -> {msgId, sha}; with holdMs, part 1
//        is uploaded, then the rest after holdMs
//   node peer.mjs pc-receive <base> <pairId> <secret> [timeoutMs]  -> {name, size, sha, kind, text?}
import { createHash } from "node:crypto";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const C = await import(pathToFileURL(join(here, "..", "..", "relay", "public", "crypto.js")).href);
const sha = (b) => createHash("sha256").update(b).digest("hex");
const out = (v) => process.stdout.write(JSON.stringify(v));
const [mode, ...a] = process.argv.slice(2);
const bytesOf = (size, seed) => { const b = new Uint8Array(size); for (let i = 0; i < size; i++) b[i] = (i * seed + 11) & 255; return b; };

if (mode === "vectors") {
  const pairing = C.newPairing();
  const keys = await C.derivePair(pairing.secret);
  const small = new TextEncoder().encode("hello from node ✓");
  const metaPhone = C.newMeta({ kind: "file", name: "vacation photo é.jpg", size: small.length, mime: "image/jpeg" });
  const metaPc = C.newMeta({ kind: "text", name: "shared-text.txt", size: 3, mime: "text/plain" });
  const block = await C.encryptBlock(keys.encKey, C.unb64u(metaPhone.noncePrefix), 0, true, small);
  const two = bytesOf(C.CHUNK + 1000, 7);
  const twoMeta = C.newMeta({ kind: "file", name: "two.bin", size: two.length });
  const p = C.unb64u(twoMeta.noncePrefix);
  const b0 = await C.encryptBlock(keys.encKey, p, 0, false, two.subarray(0, C.CHUNK));
  const b1 = await C.encryptBlock(keys.encKey, p, 1, true, two.subarray(C.CHUNK));
  const stale = { ...C.newMeta({ name: "old.txt", size: 1 }), t: Date.now() - 49 * 3600 * 1000 };
  out({
    secret: pairing.secret, pairId: pairing.pairId, authToken: keys.authToken, authHash: keys.authHash,
    metaForPhone: await C.encryptMeta(keys.encKey, metaPhone, "phone"), metaPhone,
    metaForPc: await C.encryptMeta(keys.encKey, metaPc, "pc"),
    staleForPhone: await C.encryptMeta(keys.encKey, stale, "phone"),
    v1Meta: await (async () => { // old format with the v2 AAD: must be rejected
      const m = { ...metaPhone, v: 1 }; return C.encryptMeta(keys.encKey, m, "phone"); })(),
    block: C.b64u(block), blockSha: sha(small),
    twoMeta: await C.encryptMeta(keys.encKey, twoMeta, "phone"), twoB0: C.b64u(b0), twoB1: C.b64u(b1), twoSha: sha(two),
  });
} else if (mode === "signal-enc") {
  const [secret, kind, fieldsJson, to, nowText] = a;
  const keys = await C.derivePair(secret);
  out({ signal: await C.encryptSignal(keys.encKey, kind, JSON.parse(fieldsJson), to, nowText ? Number(nowText) : Date.now()) });
} else if (mode === "signal-dec") {
  const [secret, signal, role] = a;
  const keys = await C.derivePair(secret);
  out(await C.decryptSignal(keys.encKey, signal, role));
} else if (mode === "verify-meta") {
  const [secret, meta, role] = a;
  const keys = await C.derivePair(secret);
  out(await C.decryptMeta(keys.encKey, meta, role));
} else if (mode === "verify-block") {
  const [secret, prefix, index, last, cipher] = a;
  const keys = await C.derivePair(secret);
  const plain = await C.decryptBlock(keys.encKey, C.unb64u(prefix), Number(index), last === "1", C.unb64u(cipher));
  out({ sha: sha(plain), size: plain.length });
} else if (mode === "pc-send") {
  const [base, pairId, secret, sizeText, name, holdMs] = a;
  const keys = await C.derivePair(secret);
  const auth = { authorization: `Bearer ${keys.authToken}` };
  const bytes = bytesOf(Number(sizeText), 13);
  const meta = C.newMeta({ name, size: bytes.length, mime: "application/octet-stream" });
  const r = await fetch(`${base}/api/p/${pairId}/send?to=phone`, { method: "POST", headers: { ...auth, "content-type": "application/json" },
    body: JSON.stringify({ meta: await C.encryptMeta(keys.encKey, meta, "phone"), size: C.cipherSize(bytes.length) }) });
  const { msgId } = await r.json();
  const prefix = C.unb64u(meta.noncePrefix);
  const n = C.blockCount(bytes.length);
  for (let i = 0; i < n; i++) {
    if (i === 1 && holdMs) await new Promise((res) => setTimeout(res, Number(holdMs)));
    const block = await C.encryptBlock(keys.encKey, prefix, i, i === n - 1, bytes.subarray(i * C.CHUNK, Math.min(bytes.length, (i + 1) * C.CHUNK)));
    for (;;) {
      const put = await fetch(`${base}/api/p/${pairId}/part/${msgId}?n=${i + 1}`, { method: "PUT", headers: auth, body: block });
      if (put.status !== 429) break;
      await new Promise((res) => setTimeout(res, 500));
    }
  }
  out({ msgId, sha: sha(bytes) });
} else if (mode === "pc-receive") {
  const [base, pairId, secret, timeoutMs] = a;
  const keys = await C.derivePair(secret);
  const auth = { authorization: `Bearer ${keys.authToken}` };
  const deadline = Date.now() + Number(timeoutMs || 30000);
  let item;
  while (!item && Date.now() < deadline) {
    const r = await fetch(`${base}/api/p/${pairId}/inbox?for=pc`, { headers: auth });
    item = (await r.json()).items[0];
    if (!item) await new Promise((res) => setTimeout(res, 300));
  }
  if (!item) { out({ error: "nothing arrived" }); process.exit(1); }
  const meta = await C.decryptMeta(keys.encKey, item.meta, "pc");
  const n = C.blockCount(meta.size);
  const parts = [];
  for (let i = 1; i <= n; i++) {
    for (;;) {
      const r = await fetch(`${base}/api/p/${pairId}/part/${item.id}?n=${i}&wait=1${i > 1 ? `&ack=${i - 1}` : ""}`, { headers: auth });
      if (r.status === 204) continue;
      if (r.status !== 200) { out({ error: `part ${i}: ${r.status}` }); process.exit(1); }
      parts.push(await C.decryptBlock(keys.encKey, C.unb64u(meta.noncePrefix), i - 1, i === n, new Uint8Array(await r.arrayBuffer())));
      break;
    }
  }
  await fetch(`${base}/api/p/${pairId}/file/${item.id}`, { method: "DELETE", headers: auth });
  const all = Buffer.concat(parts.map((p) => Buffer.from(p)));
  out({ name: meta.name, size: all.length, sha: sha(all), kind: meta.kind, text: meta.kind === "text" ? all.toString("utf8") : undefined });
} else {
  console.error("unknown mode");
  process.exit(2);
}
