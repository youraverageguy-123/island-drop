// Receiving a message part by part (PROTOCOL.md v2). Shared by the page and the service worker.
import { CHUNK, TAG, blockCount, decryptBlock, unb64u } from "/crypto.js";
import { seenAdd, seenHas } from "/db.js";

const ACK_EVERY = 4;           // free relay storage every few parts (each ack is a storage write)
const NETWORK_RETRIES = 6;

// Message ids come from the relay (untrusted): only ever put a real UUID into a URL path.
export const MSG_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

// A file name that is safe to send or save: no path separators, control or Windows-reserved
// characters, not "." / "..", and of bounded length.
export function safeName(name, fallback = "file") {
  const s = [...String(name ?? "").replace(/[\x00-\x1f\x7f/\\:*?"<>|]/g, "_")].slice(0, 200).join("").trim();
  return /^\.*$/.test(s) ? fallback : s;
}

// Reads exactly `expected` bytes of a part, refusing more (the relay controls the body length).
async function readPart(res, expected) {
  if (!res.body) {
    if (expected !== 0) throw new Error("part too short");
    return new Uint8Array(0);
  }
  const out = new Uint8Array(expected);
  let off = 0;
  const reader = res.body.getReader();
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      if (off + value.length > expected) throw new Error("part too long");
      out.set(value, off);
      off += value.length;
    }
  } catch (e) {
    reader.cancel().catch(() => {});
    throw e;
  }
  if (off !== expected) throw new Error("part too short");
  return out;
}

export class TransferError extends Error {
  constructor(message, code) {
    super(message);
    this.code = code;          // "gone" | "stopped" | "unpaired" | "network" | "crypto" | "declined"
  }
}

// Pause / resume / decline for one receive. Pausing stops after the part in flight; declining aborts at
// once. onChange(action) lets the page mirror the actions to the service worker's copy.
export function transferControl() {
  const abort = new AbortController();
  let wake = null;
  const listeners = [];
  const c = {
    paused: false,
    cancelled: false,
    signal: abort.signal,
    onChange(fn) { listeners.push(fn); },
    pause() { if (c.cancelled) return; c.paused = true; listeners.forEach((fn) => fn("pause")); },
    resume() { c.paused = false; if (wake) { wake(); wake = null; } listeners.forEach((fn) => fn("resume")); },
    cancel() {
      if (c.cancelled) return;
      c.cancelled = true;
      c.paused = false;
      abort.abort();
      if (wake) { wake(); wake = null; }
      listeners.forEach((fn) => fn("cancel"));
    },
    async wait() {
      while (c.paused && !c.cancelled) await new Promise((r) => { wake = r; });
      if (c.cancelled) throw new TransferError("Declined", "declined");
    },
  };
  return c;
}

// Replay protection (PROTOCOL.md): a message that is stale or whose noncePrefix we already saved or
// discarded must not be saved again. `meta` comes from decryptMeta (which sets `stale`).
export async function isReplay(meta) {
  if (meta.stale) return true;
  try { return await seenHas(meta.noncePrefix); } catch { return false; }
}

// Drops a stale/replayed message: remember it, then delete it from the relay. Never throws.
export async function discardReplay(pair, id, meta) {
  try { await seenAdd(meta.noncePrefix, meta.t); } catch { /* best effort */ }
  if (typeof id !== "string" || !MSG_ID.test(id)) return;
  try { await api(pair, `/file/${id}`, { method: "DELETE" }); } catch { /* the relay expires it anyway */ }
}

function api(pair, path, init = {}) {
  return fetch(`/api/p/${pair.pairId}${path}`, {
    ...init,
    cache: "no-store",
    headers: { authorization: `Bearer ${pair.authToken}`, ...(init.headers || {}) },
  });
}

// Async generator of decrypted parts. Waits for parts that are still being uploaded.
// onProgress(partsDone, parts) after each part. Deletes the message on the relay when finished.
// control (optional): a transferControl() to pause or decline it.
export async function* receiveParts(pair, id, meta, onProgress, control) {
  if (typeof id !== "string" || !MSG_ID.test(id)) throw new TransferError("It was cancelled or expired", "gone");
  const prefix = unb64u(meta.noncePrefix);
  const parts = blockCount(meta.size);
  // Exact ciphertext length of part n, from the encrypted meta (never from relay-supplied sizes).
  const partLen = (n) => (n < parts ? CHUNK + TAG : meta.size - (parts - 1) * CHUNK + TAG);
  let produced = 0;
  let acked = 0;
  // Acks are batched (each is a storage write), but everything before `n` is acked whenever we had
  // to wait: the sender may be blocked on a full relay buffer.
  let lastWaited = false;
  for (let n = 1; n <= parts; n++) {
    let failures = 0;
    for (;;) {
      const ack = n - 1 > acked && (n - 1 - acked >= ACK_EVERY || lastWaited) ? n - 1 : 0;
      let res;
      if (control) await control.wait();
      try {
        res = await api(pair, `/part/${id}?n=${n}&wait=1${ack ? `&ack=${ack}` : ""}`, { signal: control?.signal });
      } catch {
        if (control?.cancelled) throw new TransferError("Declined", "declined");
        if (++failures > NETWORK_RETRIES) throw new TransferError("Connection lost", "network");
        await new Promise((r) => setTimeout(r, 1000 * failures));
        continue;
      }
      if (ack && res.status !== 401) acked = ack;
      lastWaited = res.status === 204;
      if (res.status === 204) continue;                 // not uploaded yet, the relay already waited
      if (res.status === 401) throw new TransferError("This phone is no longer paired", "unpaired");
      if (res.status === 404) throw new TransferError("It was cancelled or expired", "gone");
      if (res.status === 410) throw new TransferError("The sender stopped", "stopped");
      if (!res.ok) {
        if (++failures > NETWORK_RETRIES) throw new TransferError(`Relay error ${res.status}`, "network");
        await new Promise((r) => setTimeout(r, 1000 * failures));
        continue;
      }
      let plain;
      try {
        plain = await decryptBlock(pair.encKey, prefix, n - 1, n === parts, await readPart(res, partLen(n)));
      } catch {
        if (control?.cancelled) throw new TransferError("Declined", "declined");
        throw new TransferError("Failed its integrity check", "crypto");
      }
      produced += plain.length;
      if (onProgress) onProgress(n, parts);
      yield plain;
      break;
    }
  }
  if (produced !== meta.size) throw new TransferError("Size mismatch", "crypto");
  // Fully received (the consumer has taken every part): remember it so the relay can't replay it.
  try { await seenAdd(meta.noncePrefix, meta.t); } catch { /* best effort */ }
  try {
    await api(pair, `/file/${id}`, { method: "DELETE" });
  } catch {
    // the relay expires it anyway
  }
  await closeNotification(id);
}

// Removes the "From your PC" notification for a message once it has been saved.
export async function closeNotification(id) {
  try {
    const reg = self.registration ?? (await navigator.serviceWorker?.getRegistration());
    for (const n of (await reg?.getNotifications({ tag: id })) ?? []) n.close();
  } catch {
    // no notifications here
  }
}
