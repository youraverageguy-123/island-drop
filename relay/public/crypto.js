// Island Drop crypto (PROTOCOL.md). Runs in the browser and in Node (test/e2e.mjs imports it).

export const CHUNK = 8 * 1024 * 1024;
export const TAG = 16;
const enc = new TextEncoder();
const dec = new TextDecoder();
const subtle = globalThis.crypto.subtle;

export function b64u(bytes) {
  const u8 = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let s = "";
  for (let i = 0; i < u8.length; i += 0x8000) s += String.fromCharCode(...u8.subarray(i, i + 0x8000));
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export function unb64u(text) {
  const s = text.replace(/-/g, "+").replace(/_/g, "/");
  const bin = atob(s + "===".slice((s.length + 3) % 4));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export function randomBytes(n) {
  return globalThis.crypto.getRandomValues(new Uint8Array(n));
}

export function hex(bytes) {
  return [...new Uint8Array(bytes)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function hmac(keyBytes, label) {
  const key = await subtle.importKey("raw", keyBytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return new Uint8Array(await subtle.sign("HMAC", key, enc.encode(label)));
}

// What the PC generates. Exported for the test, which plays the PC.
export function newPairing() {
  return { pairId: b64u(randomBytes(16)), secret: b64u(randomBytes(32)) };
}

// secret: b64url string of 32 bytes. encKey is a non-extractable AES-GCM CryptoKey.
export async function derivePair(secret) {
  const raw = unb64u(secret);
  if (raw.length !== 32) throw new Error("bad secret");
  const authToken = b64u(await hmac(raw, "island-auth-v1"));
  const authHash = hex(await subtle.digest("SHA-256", enc.encode(authToken)));
  const encKey = await subtle.importKey("raw", await hmac(raw, "island-enc-v1"), { name: "AES-GCM" }, false,
    ["encrypt", "decrypt"]);
  return { authToken, authHash, encKey };
}

// Meta is bound to the receiving role ("pc" | "phone"), so it can't be bounced back to its sender.
function metaAad(to) {
  if (to !== "pc" && to !== "phone") throw new Error("bad role");
  return enc.encode(`island-meta-v2:${to}`);
}

export const META_MAX_AGE_MS = 48 * 3600 * 1000;
export const META_MAX_SKEW_MS = 6 * 3600 * 1000;

// to: the receiving role.
export async function encryptMeta(encKey, meta, to) {
  const iv = randomBytes(12);
  const ct = new Uint8Array(await subtle.encrypt({ name: "AES-GCM", iv, additionalData: metaAad(to) }, encKey,
    enc.encode(JSON.stringify(meta))));
  const out = new Uint8Array(12 + ct.length);
  out.set(iv);
  out.set(ct, 12);
  return b64u(out);
}

// to: our own role. Throws if it isn't for us or is malformed. Sets meta.stale when `t` is outside the
// accepted window (PROTOCOL.md "Replay protection"): callers then delete it without saving.
export async function decryptMeta(encKey, text, to, now = Date.now()) {
  const raw = unb64u(text);
  const pt = await subtle.decrypt({ name: "AES-GCM", iv: raw.subarray(0, 12), additionalData: metaAad(to) }, encKey,
    raw.subarray(12));
  const meta = JSON.parse(dec.decode(pt));
  if (!meta || typeof meta !== "object" || meta.v !== 2 || meta.chunk !== CHUNK || !Number.isSafeInteger(meta.size) ||
      meta.size < 0 || typeof meta.noncePrefix !== "string" || unb64u(meta.noncePrefix).length !== 8 ||
      !Number.isSafeInteger(meta.t)) {
    throw new Error("unsupported metadata");
  }
  // Callers treat these as strings (DOM text, download names, headers).
  meta.kind = meta.kind === "text" ? "text" : "file";
  if (typeof meta.name !== "string") meta.name = "file";
  if (typeof meta.mime !== "string") meta.mime = "application/octet-stream";
  meta.stale = meta.t < now - META_MAX_AGE_MS || meta.t > now + META_MAX_SKEW_MS;
  return meta;
}

// Signals (PROTOCOL.md "Signals"): small encrypted messages forwarded over the WebSocket, never stored.
// Bound to the receiving role like meta, and only accepted within ±2 min of the receiver's clock.
export const SIGNAL_MAX_SKEW_MS = 120 * 1000;

function signalAad(to) {
  if (to !== "pc" && to !== "phone") throw new Error("bad role");
  return enc.encode(`island-signal-v1:${to}`);
}

// fields: extra members, e.g. { battery: 80, charging: true }. to: the receiving role.
export async function encryptSignal(encKey, kind, fields, to, now = Date.now()) {
  const body = { ...fields, v: 1, kind, t: now, n: b64u(randomBytes(12)) };
  const iv = randomBytes(12);
  const ct = new Uint8Array(await subtle.encrypt({ name: "AES-GCM", iv, additionalData: signalAad(to) }, encKey,
    enc.encode(JSON.stringify(body))));
  const out = new Uint8Array(12 + ct.length);
  out.set(iv);
  out.set(ct, 12);
  return b64u(out);
}

// to: our own role. Throws if it isn't for us, is malformed or is outside the clock window. Callers also
// drop a signal whose `n` they saw in the last few minutes (a replay).
export async function decryptSignal(encKey, text, to, now = Date.now()) {
  if (typeof text !== "string" || text.length > 4096) throw new Error("bad signal");
  const raw = unb64u(text);
  const pt = await subtle.decrypt({ name: "AES-GCM", iv: raw.subarray(0, 12), additionalData: signalAad(to) }, encKey,
    raw.subarray(12));
  const s = JSON.parse(dec.decode(pt));
  if (!s || typeof s !== "object" || s.v !== 1 || typeof s.kind !== "string" || s.kind.length > 32 ||
      !Number.isSafeInteger(s.t) || typeof s.n !== "string" || !/^[A-Za-z0-9_-]{16}$/.test(s.n)) {
    throw new Error("unsupported signal");
  }
  if (Math.abs(s.t - now) > SIGNAL_MAX_SKEW_MS) throw new Error("stale signal");
  return s;
}

export function blockCount(size) {
  return Math.max(1, Math.ceil(size / CHUNK));
}

export function cipherSize(size) {
  return size + blockCount(size) * TAG;
}

function blockNonce(prefix, index) {
  const iv = new Uint8Array(12);
  iv.set(prefix);
  new DataView(iv.buffer).setUint32(8, index, false);
  return iv;
}

const AAD_LAST = new Uint8Array([1]);
const AAD_MID = new Uint8Array([0]);

export async function encryptBlock(encKey, prefix, index, last, plain) {
  return new Uint8Array(await subtle.encrypt(
    { name: "AES-GCM", iv: blockNonce(prefix, index), additionalData: last ? AAD_LAST : AAD_MID }, encKey, plain));
}

export async function decryptBlock(encKey, prefix, index, last, cipher) {
  return new Uint8Array(await subtle.decrypt(
    { name: "AES-GCM", iv: blockNonce(prefix, index), additionalData: last ? AAD_LAST : AAD_MID }, encKey, cipher));
}

// New per-message metadata (before encryption).
export function newMeta({ kind = "file", name, size, mime }) {
  return { v: 2, kind, name, size, mime: mime || "application/octet-stream", noncePrefix: b64u(randomBytes(8)),
    chunk: CHUNK, t: Date.now() };
}

// Decrypts a ciphertext ReadableStream (or async iterable of Uint8Array) block by block.
// Yields plaintext Uint8Arrays. Throws on any tag failure, truncation or trailing data.
export async function* decryptStream(encKey, meta, source) {
  const prefix = unb64u(meta.noncePrefix);
  const blocks = blockCount(meta.size);
  const full = CHUNK + TAG;
  // Pending pieces are kept as a list and joined once per block, so a block is copied once,
  // not once per network read.
  let pieces = [];
  let pending = 0;
  let index = 0;
  let produced = 0;

  const expectLen = (i) => (i < blocks - 1 ? full : meta.size - (blocks - 1) * CHUNK + TAG);
  const take = (len) => {
    const out = new Uint8Array(len);
    let off = 0;
    while (off < len) {
      const p = pieces[0];
      const n = Math.min(p.length, len - off);
      out.set(p.subarray(0, n), off);
      off += n;
      if (n === p.length) pieces.shift();
      else pieces[0] = p.subarray(n);
    }
    pending -= len;
    return out;
  };

  const iterable = source && typeof source.getReader === "function" ? readerIterable(source) : source;
  for await (const piece of iterable) {
    const chunk = piece instanceof Uint8Array ? piece : new Uint8Array(piece);
    if (chunk.length === 0) continue;
    pieces.push(chunk);
    pending += chunk.length;
    while (index < blocks && pending >= expectLen(index)) {
      const plain = await decryptBlock(encKey, prefix, index, index === blocks - 1, take(expectLen(index)));
      produced += plain.length;
      index++;
      yield plain;
    }
    if (index === blocks && pending > 0) throw new Error("trailing data");
  }
  if (index !== blocks || pending !== 0 || produced !== meta.size) throw new Error("truncated");
}

async function* readerIterable(stream) {
  const reader = stream.getReader();
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) return;
      yield value;
    }
  } finally {
    reader.releaseLock();
  }
}
