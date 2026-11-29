// Island phone app: pairing, sending (share target + picker) and the inbox of files from the PC.
import {
  CHUNK, b64u, blockCount, cipherSize, decryptMeta, derivePair, encryptBlock,
  encryptMeta, newMeta, unb64u,
} from "/crypto.js";
import { kvDelete, kvGet, kvSet, outboxAll, outboxDelete } from "/db.js";
import { MSG_ID, discardReplay, isReplay, receiveParts, safeName, transferControl } from "/transfer.js";

const PARALLEL_PARTS = 2;
const PART_RETRIES = 5;
const STALL_GIVE_UP_MS = 15 * 60 * 1000;     // relay full and the PC not downloading for this long
const IN_MEMORY_LIMIT = 512 * 1024 * 1024;   // bigger downloads need the service worker (streams to storage)
const AUTO_RECEIVE_MAX = 2 * 1024 ** 3;      // bigger files from the PC wait for a tap on Save (storage)
const TEXT_INLINE_MAX = 1024 * 1024;         // bigger "text" messages are saved as a file, not shown
const SHARE_MAX_AGE_MS = 30 * 60 * 1000;     // share-sheet items older than this are dropped, not offered

// ── tiny DOM helper (never innerHTML: names come from the other device) ──────
function h(tag, attrs = {}, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v == null || v === false) continue;
    if (k.startsWith("on")) el.addEventListener(k.slice(2), v);
    else if (k === "class") el.className = v;
    else el.setAttribute(k, v === true ? "" : String(v));
  }
  for (const c of children.flat()) {
    if (c == null || c === false) continue;
    el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return el;
}

const app = document.getElementById("app");
const pill = document.getElementById("pill");
const pillDot = document.getElementById("pill-dot");
const pillText = document.getElementById("pill-text");

function setPill(text, state = "", wide = false) {
  pillText.textContent = text;
  pillDot.className = "dot" + (state ? " " + state : "");
  pill.classList.toggle("wide", wide);
}

function formatBytes(n) {
  if (n < 1024) return `${n} B`;
  const units = ["KB", "MB", "GB"];
  let v = n / 1024, i = 0;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return `${v < 10 ? v.toFixed(1) : Math.round(v)} ${units[i]}`;
}

function iconFor(meta) {
  if (!meta) return "?";
  if (meta.kind === "text") return "✎";
  const m = meta.mime || "";
  if (m.startsWith("image/")) return "▣";
  if (m.startsWith("video/")) return "▶";
  if (m.startsWith("audio/")) return "♪";
  if (m === "application/pdf") return "▤";
  return "◆";
}

// ── install prompt ───────────────────────────────────────────────────────────
let installEvent = null;
window.addEventListener("beforeinstallprompt", (e) => {
  e.preventDefault();
  installEvent = e;
  document.dispatchEvent(new Event("island-installable"));
});
const isStandalone = () => matchMedia("(display-mode: standalone)").matches;

// ── service worker ───────────────────────────────────────────────────────────
if ("serviceWorker" in navigator) {
  navigator.serviceWorker.register("/sw.js", { type: "module" }).catch((e) => console.warn("SW", e));
}

// ── API ──────────────────────────────────────────────────────────────────────
let pair = null; // { pairId, authToken, encKey }

async function api(path, { method = "GET", body, json } = {}) {
  const headers = { authorization: `Bearer ${pair.authToken}` };
  if (json !== undefined) headers["content-type"] = "application/json";
  const res = await fetch(`/api/p/${pair.pairId}${path}`, {
    method, headers, body: json !== undefined ? JSON.stringify(json) : body, cache: "no-store",
  });
  if (res.status === 401) {
    const err = new Error("This phone is no longer paired. Pair it again from the PC.");
    err.unpaired = true;
    throw err;
  }
  if (!res.ok) throw new Error(`Server said ${res.status}`);
  return res;
}

// Resolves with the HTTP status (0 = network error). onProgress(bytesSent).
function putPart(path, bytes, onProgress) {
  return new Promise((resolve) => {
    const xhr = new XMLHttpRequest();
    xhr.open("PUT", `/api/p/${pair.pairId}${path}`);
    xhr.setRequestHeader("authorization", `Bearer ${pair.authToken}`);
    xhr.upload.onprogress = (e) => onProgress(e.loaded);
    xhr.onload = () => resolve(xhr.status);
    xhr.onerror = () => resolve(0);
    xhr.ontimeout = () => resolve(0);
    xhr.send(bytes);
  });
}

// Sends one Blob (file or text) to the PC, streaming through the relay.
// onProgress(fraction, waiting): `waiting` is true while the relay is full and the PC hasn't caught up.
async function sendBlob(blob, { kind = "file", name, mime }, onProgress) {
  // Names come from other apps via the share sheet: never send path separators or control characters.
  const meta = newMeta({ kind, name: safeName(name), size: blob.size, mime: mime || blob.type });
  const prefix = unb64u(meta.noncePrefix);
  const total = cipherSize(blob.size);
  const res = await api("/send?to=pc", {
    method: "POST", json: { meta: await encryptMeta(pair.encKey, meta, "pc"), size: total },
  });
  const { msgId } = await res.json();
  if (typeof msgId !== "string" || !MSG_ID.test(msgId)) throw new Error("The server sent a bad reply");

  const blocks = blockCount(blob.size);
  const sent = new Array(blocks).fill(0);
  let waiting = false;
  let lastProgressAt = Date.now();
  const report = () => onProgress(sent.reduce((a, b) => a + b, 0) / total, waiting);
  let next = 0;
  let stop = null;

  async function worker() {
    while (next < blocks && !stop) {
      const i = next++;
      const plain = new Uint8Array(await blob.slice(i * CHUNK, Math.min(blob.size, (i + 1) * CHUNK)).arrayBuffer());
      const cipher = await encryptBlock(pair.encKey, prefix, i, i === blocks - 1, plain);
      let networkFailures = 0;
      for (;;) {
        if (stop) return;
        const status = await putPart(`/part/${msgId}?n=${i + 1}`, cipher, (loaded) => { sent[i] = loaded; report(); });
        if (status === 200) {
          sent[i] = cipher.length;
          waiting = false;
          lastProgressAt = Date.now();
          report();
          break;
        }
        sent[i] = 0;
        if (status === 429) {
          // The relay is holding as much as it will; the PC needs to download some first.
          waiting = true;
          report();
          if (Date.now() - lastProgressAt > STALL_GIVE_UP_MS) {
            stop = new Error("The PC isn't receiving. Make sure it's on and Island Drop is enabled.");
            return;
          }
          continue;
        }
        if (status === 401) { stop = Object.assign(new Error("This phone is no longer paired. Pair it again from the PC."), { unpaired: true }); return; }
        if (status === 404) { stop = new Error("Cancelled on the PC"); return; }
        if (++networkFailures > PART_RETRIES) { stop = new Error("Connection lost"); return; }
        await new Promise((r) => setTimeout(r, 1500 * networkFailures));
      }
    }
  }
  await Promise.all(Array.from({ length: Math.min(PARALLEL_PARTS, blocks) }, worker));
  if (stop) {
    api(`/file/${msgId}`, { method: "DELETE" }).catch(() => {});
    throw stop;
  }
  onProgress(1, false);
  return msgId;
}

async function withWakeLock(fn) {
  let lock = null;
  try { lock = await navigator.wakeLock?.request("screen"); } catch { /* not allowed */ }
  try { return await fn(); } finally { try { await lock?.release(); } catch { /* ignore */ } }
}

// ── pairing ──────────────────────────────────────────────────────────────────
async function loadPair() {
  pair = (await kvGet("pair")) || null;
  return pair;
}

async function pairFromFragment() {
  const frag = location.hash.slice(1);
  history.replaceState(null, "", "/p"); // never leave the secret in the address bar / history
  const m = /^([A-Za-z0-9_-]{22})\.([A-Za-z0-9_-]{43})$/.exec(frag);
  if (!m) return false;
  const { authToken, encKey } = await derivePair(m[2]);
  const candidate = { pairId: m[1], authToken, encKey, pairedAt: Date.now() };
  const commit = async () => {
    const previous = pair;
    pair = candidate;
    try {
      await api("/hello?from=phone", { method: "POST" }); // checks the token and tells the PC
      await kvSet("pair", pair);
    } catch (e) {
      pair = previous;
      throw e;
    }
  };
  // Any web page can navigate here with its own link: never silently replace an existing pairing
  // (the phone would then send everything shared to someone else's PC). Returns `commit` to ask first.
  const current = await kvGet("pair");
  if (current && current.pairId !== candidate.pairId) return commit;
  await commit();
  return true;
}

// ── views ────────────────────────────────────────────────────────────────────
function render(...nodes) {
  app.replaceChildren(...nodes.filter((n) => n != null && n !== false));
}

function viewUnpaired(message) {
  setPill("Not paired", "bad");
  render(h("section", { class: "card hero" },
    h("div", { class: "big" }, "⇄"),
    h("h1", {}, "Pair with your PC"),
    h("p", {}, "On the PC, right-click the Dynamic Island and choose “Pair phone…”, then scan the code with this phone's camera."),
    message && h("p", { class: "danger" }, message)));
}

function viewConfirmPair(commit) {
  setPill("Already paired", "busy");
  const error = h("p", { class: "danger", hidden: true });
  const keep = async () => {
    history.replaceState(null, "", "/");
    if (await loadPair()) viewHome(); else viewUnpaired();
  };
  const replace = h("button", { class: "primary", onclick: async () => {
    replace.disabled = true;
    try {
      await commit();
      viewPaired();
    } catch (e) {
      replace.disabled = false;
      error.hidden = false;
      error.textContent = e.unpaired
        ? "The PC doesn't recognise this code. Show a fresh QR on the PC and rescan."
        : `Pairing failed: ${e.message}`;
    }
  } }, "Replace pairing");
  render(h("section", { class: "card hero" },
    h("div", { class: "big" }, "⇄"),
    h("h1", {}, "Pair with a different PC?"),
    h("p", {}, "This phone is already paired with a PC. Only replace it if you just scanned the code shown on your own PC."),
    error,
    h("div", { class: "row-buttons" }, replace, h("button", { onclick: keep }, "Keep current"))));
}

function installCard() {
  if (isStandalone()) return null;
  const card = h("section", { class: "card" },
    h("h2", {}, "Install Island"),
    h("p", {}, "Installing adds “Island” to the share sheet, so you can send any file from Gallery, Files or other apps."));
  const btn = h("button", { class: "primary block", onclick: async () => {
    if (!installEvent) return;
    installEvent.prompt();
    await installEvent.userChoice;
    installEvent = null;
    card.remove();
  } }, "Install app");
  const hint = h("p", { class: "note" }, "In Chrome: menu ⋮ → “Add to home screen” → Install.");
  const update = () => card.replaceChildren(card.children[0], card.children[1], installEvent ? btn : hint);
  card.append(installEvent ? btn : hint);
  document.addEventListener("island-installable", update);
  return card;
}

// ── notifications (Web Push) ────────────────────────────────────────────────
// The relay pings this phone's push address when the PC sends something; the service worker then
// shows "From your PC: <name>" (it decrypts the name itself). See PROTOCOL.md "Phone notifications".
const pushSupported = () => "serviceWorker" in navigator && "PushManager" in window && "Notification" in window;

// Every step of turning notifications on can hang on a phone (Chrome's quiet permission UI shows no
// prompt in an installed app, FCM registration can stall, the service worker may not be active), so
// each one has a time limit and its own message saying what to do.
const NOTIFY_MS = { probe: 3000, permission: 15_000, worker: 10_000, server: 15_000, subscription: 10_000, subscribe: 25_000 };

class StepError extends Error {
  constructor(step, message) { super(message); this.step = step; }
}

// Runs fn() (a promise-returning step) with a time limit; rejects with StepError(step, message) on timeout.
function step(name, fn, ms, message) {
  let timer = 0;
  return Promise.race([
    new Promise((resolve) => resolve(fn())).finally(() => clearTimeout(timer)),
    new Promise((_, reject) => { timer = setTimeout(() => reject(new StepError(name, message)), ms); }),
  ]);
}

const siteSettingsHint = () =>
  `allow notifications in Chrome › ⋮ › Settings › Site settings › Notifications › ${location.host}, then come back to Island.`;
const NOTIFY_TEXT = {
  prompt: () => `Chrome didn't show the permission prompt: ${siteSettingsHint()}`,
  dismissed: () => `Notifications weren't allowed. If you didn't see a prompt, ${siteSettingsHint()}`,
  blocked: () => `Notifications are blocked for Island: long-press the Island icon › App info › Notifications, or ${siteSettingsHint()}`,
  worker: "Island's background service isn't running, so notifications can't be set up. Close Island completely (swipe it away in Recents) and open it again.",
  subscription: "Chrome didn't answer when asked for Island's push subscription. Close Chrome and Island completely and try again.",
  subscribe: "Google's push service didn't answer (is Google Play services restricted? Settings › Apps › Google Play services › Battery › Unrestricted; a VPN or Private DNS can also block it).",
};

// Server calls inside the notification steps: a hang or network error names the server.
function serverStep(what, fn) {
  return step("server", fn, NOTIFY_MS.server, `The Island server didn't answer (${what}). Check the phone's connection and try again.`)
    .catch((e) => {
      if (e instanceof StepError || e.unpaired) throw e;
      throw new StepError("server", `The Island server couldn't ${what}: ${e.message}`);
    });
}

// The real permission. In an installed app (WebAPK) Android owns the permission and
// Notification.permission can still say "default" although Android allows notifications, so the
// Permissions API and the push manager are asked too: any "granted" wins.
async function notifyPermission() {
  if (!pushSupported()) return "unsupported";
  const seen = [Notification.permission === "default" ? "prompt" : Notification.permission];
  const probe = async (fn) => {
    try { const s = await step("probe", fn, NOTIFY_MS.probe, "timeout"); if (typeof s === "string") seen.push(s); } catch { /* unknown */ }
  };
  await Promise.all([
    probe(async () => (await navigator.permissions?.query({ name: "notifications" }))?.state),
    probe(async () => {
      const reg = await navigator.serviceWorker.getRegistration();
      return reg?.pushManager ? reg.pushManager.permissionState({ userVisibleOnly: true }) : null;
    }),
  ]);
  if (seen.includes("granted")) return "granted";
  return seen.includes("denied") ? "denied" : "prompt";
}

// ask = true: the user tapped "Turn on" (call this synchronously from the tap, so Chrome still sees the
// gesture). ask = false: just keep an allowed subscription connected, never prompts.
// renew = true: drop the current subscription first (the push service said it expired).
// Resolves true when subscribed, false when not allowed (ask = false). Throws a StepError naming the step.
async function enablePush(ask, renew = false) {
  if (!pushSupported() || !pair) return false;
  const asked = ask && Notification.permission !== "granted" ? Notification.requestPermission() : null;
  let permission = await notifyPermission();
  if (permission !== "granted" && asked) {
    // An answer that comes after we gave up (the user found the prompt late) still connects.
    asked.then((p) => { if (p === "granted") syncNotify(); }, () => {});
    let answer = null;
    try {
      answer = await step("permission", () => asked, NOTIFY_MS.permission, "");
    } catch { /* no answer: look at the real state below */ }
    permission = await notifyPermission();
    if (permission === "denied" || (permission !== "granted" && answer === "denied")) throw new StepError("permission", NOTIFY_TEXT.blocked());
    if (permission !== "granted") throw new StepError("permission", answer === null ? NOTIFY_TEXT.prompt() : NOTIFY_TEXT.dismissed());
  }
  if (permission === "denied" && ask) throw new StepError("permission", NOTIFY_TEXT.blocked());
  if (permission !== "granted") return false;

  const reg = await step("worker", () => navigator.serviceWorker.ready, NOTIFY_MS.worker, NOTIFY_TEXT.worker);
  const { key } = await serverStep("give its push key", async () => (await api("/push")).json());
  if (typeof key !== "string" || unb64u(key).length !== 65) throw new StepError("server", "The Island server sent a bad push key.");
  let sub = await step("subscription", () => reg.pushManager.getSubscription(), NOTIFY_MS.subscription, NOTIFY_TEXT.subscription);
  // Subscribed for another pairing (re-paired since): start over with this pair's key.
  if (sub && (renew || !sub.options.applicationServerKey || b64u(sub.options.applicationServerKey) !== key)) {
    await step("subscription", () => sub.unsubscribe(), NOTIFY_MS.subscription, NOTIFY_TEXT.subscription);
    sub = null;
  }
  if (!sub) {
    try {
      sub = await step("subscribe", () => reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: unb64u(key) }),
        NOTIFY_MS.subscribe, NOTIFY_TEXT.subscribe);
    } catch (e) {
      if (e instanceof StepError) throw e;
      if (e && e.name === "NotAllowedError") throw new StepError("permission", NOTIFY_TEXT.blocked());
      throw new StepError("subscribe", `Google's push service refused to register Island (${(e && e.message) || e}). Is Google Play services up to date and unrestricted?`);
    }
  }
  if (!sub || typeof sub.endpoint !== "string") throw new StepError("subscribe", NOTIFY_TEXT.subscribe);
  await serverStep("save this phone's push address", () => api("/push", { method: "PUT", json: { endpoint: sub.endpoint } }));
  return true;
}

// Re-checks on every open and whenever Island comes back on screen (the user may have changed the
// permission in Android settings meanwhile). Never prompts. Views listen for "island-notify".
let notifySync = null;
let lastNotifyError = "";
function syncNotify() {
  if (!notifySync) {
    notifySync = (async () => {
      try {
        await enablePush(false);
        lastNotifyError = "";
      } catch (e) {
        lastNotifyError = e.message || String(e);
      } finally {
        notifySync = null;
        document.dispatchEvent(new Event("island-notify"));
      }
    })();
  }
  return notifySync;
}

// The "Turn on" / "Connect" buttons. The button is always enabled again, with what went wrong.
async function turnOnNotifications(btn, note) {
  btn.disabled = true;
  note.hidden = false;
  note.textContent = "Turning on notifications…";
  let ok = false;
  try {
    ok = await enablePush(true);   // starts Chrome's prompt before the first await (still the tap's gesture)
    note.textContent = ok ? "Notifications are on." : "Notifications weren't allowed.";
  } catch (err) {
    note.textContent = err instanceof StepError || err.unpaired ? err.message : `Couldn't turn on notifications: ${err.message}`;
  } finally {
    btn.disabled = false;
  }
  return ok;
}

// The card on the "Paired" screen.
function notifyCard() {
  if (!pushSupported()) return null;
  const slot = h("div", { hidden: true });
  const fill = async () => {
    const state = await notifyState();
    if (!slot.isConnected) return;
    if (state === "on" || state === "unsupported") { slot.replaceChildren(); slot.hidden = true; return; }
    slot.hidden = false;
    if (state === "blocked") {
      slot.replaceChildren(h("section", { class: "card" },
        h("h2", {}, "Notifications are off"),
        h("p", { class: "note" }, NOTIFY_TEXT.blocked())));
      return;
    }
    const status = h("p", { class: "note", hidden: !lastNotifyError }, lastNotifyError);
    const btn = h("button", { class: "primary block", onclick: async () => {
      if (await turnOnNotifications(btn, status)) { slot.replaceChildren(); slot.hidden = true; setPill("Notifications on", "ok"); }
    } }, state === "off" ? "Turn on notifications" : "Connect notifications");
    slot.replaceChildren(h("section", { class: "card" },
      h("h2", {}, "Get notified"),
      h("p", {}, state === "off"
        ? "See a notification the moment your PC sends something, like AirDrop. Tap it to save."
        : "Notifications are allowed for Island. Connect them so files from your PC pop up."),
      btn, status));
  };
  const onChange = () => { if (slot.isConnected) fill(); else document.removeEventListener("island-notify", onChange); };
  syncNotify().then(() => { fill(); document.addEventListener("island-notify", onChange); });
  return slot;
}

function viewPaired() {
  setPill("Paired", "ok");
  render(h("section", { class: "card hero" },
    h("div", { class: "big" }, "✓"),
    h("h1", {}, "Paired with your PC"),
    h("p", {}, "Your PC's island should show “Phone paired”.")),
  notifyCard(),
  installCard(),
  h("button", { class: "block", onclick: () => { history.replaceState(null, "", "/"); viewHome(); } }, "Done"));
}

// One progress row for a file being sent.
function sendRow(name, size) {
  const sub = h("div", { class: "sub" }, `${formatBytes(size)} · waiting`);
  const fill = h("i");
  const row = h("div", { class: "item" },
    h("div", { class: "icon" }, "↑"),
    h("div", { class: "min" }, h("div", { class: "name" }, name), sub, h("div", { class: "bar" }, fill)),
    h("span"));
  return {
    row,
    progress(f, waiting) {
      fill.style.width = `${Math.round(f * 100)}%`;
      sub.textContent = `${formatBytes(size)} · ${Math.round(f * 100)}%` + (waiting ? " · waiting for the PC to catch up…" : "");
    },
    done() { row.classList.add("done"); fill.style.width = "100%"; sub.textContent = `${formatBytes(size)} · sent ✓`; },
    error(msg) { row.classList.add("error"); sub.textContent = msg; },
  };
}

// Sends a list of {blob, kind, name, mime}. Returns true when all succeeded.
async function sendAll(entries, list) {
  let ok = true;
  setPill(`Sending ${entries.length === 1 ? "1 item" : entries.length + " items"}`, "busy", true);
  await withWakeLock(async () => {
    for (const e of entries) {
      const ui = sendRow(e.name, e.blob.size);
      list.append(ui.row);
      try {
        const text = e.kind === "text" && e.blob.size <= 1024 * 1024 ? await e.blob.text() : null;
        const msgId = await sendBlob(e.blob, e, (f, waiting) => ui.progress(f, waiting));
        ui.done();
        historyAdd({ id: `out-${msgId}`, dir: "out", status: "sent", msgId, at: Date.now(), kind: e.kind,
          name: safeName(e.name), mime: e.mime || e.blob.type, size: e.blob.size, text });
        setTimeout(checkSentDelivered, 20_000);
      } catch (err) {
        ok = false;
        ui.error(err.message || "Failed");
        if (err.unpaired) break;
      }
    }
  });
  setPill(ok ? "Sent to PC ✓" : "Some items failed", ok ? "ok" : "bad", true);
  return ok;
}

function entriesFromShare(item) {
  const entries = (item.files || []).map((f) => ({ blob: f, kind: "file", name: f.name || "file", mime: f.type }));
  if (item.text) {
    const isUrl = /^https?:\/\/\S+$/i.test(item.text.trim());
    entries.push({
      blob: new Blob([item.text], { type: "text/plain" }),
      kind: "text",
      name: isUrl ? "shared-link.txt" : (item.title ? `${item.title.slice(0, 40)}.txt` : "shared-text.txt"),
      mime: isUrl ? "text/uri-list" : "text/plain",
    });
  }
  return entries;
}

// Shares from the share sheet: the service worker hands them over from memory; the database holds a
// backup copy (and anything left from an earlier visit). Merged by id.
async function sharesWaiting() {
  const fromWorker = await new Promise((resolve) => {
    const worker = navigator.serviceWorker?.controller;
    if (!worker) return resolve([]);
    const channel = new MessageChannel();
    const timer = setTimeout(() => resolve([]), 1500);
    channel.port1.onmessage = (e) => { clearTimeout(timer); resolve(Array.isArray(e.data) ? e.data : []); };
    worker.postMessage({ type: "shares" }, [channel.port2]);
  });
  let saved = [];
  try { saved = await outboxAll(); } catch { /* database unavailable: memory copies only */ }
  const byId = new Map();
  for (const item of [...saved, ...fromWorker]) if (item && typeof item.id === "string") byId.set(item.id, item);
  return [...byId.values()];
}

async function shareDone(id) {
  navigator.serviceWorker?.controller?.postMessage({ type: "share-done", id });
  try { await outboxDelete(id); } catch { /* wasn't stored */ }
}

async function viewSend() {
  const list = h("div", { class: "list" });
  const back = h("button", { class: "block", onclick: () => { history.replaceState(null, "", "/"); viewHome(); } }, "Done");
  render(h("section", { class: "card" }, h("h2", {}, "Sending to PC"), list), back);
  // Any web page can navigate a form POST to /share. Left-overs from an earlier visit are dropped, so a
  // page can't park a file that later rides along, pre-confirmed, with the user's own share.
  const all = await sharesWaiting();
  const fresh = (item) => Number.isFinite(item.created) && Date.now() - item.created < SHARE_MAX_AGE_MS;
  for (const item of all) if (!fresh(item)) await shareDone(item.id);
  const queued = all.filter(fresh).sort((a, b) => a.created - b.created);
  if (queued.length === 0) {
    list.append(h("div", { class: "empty" }, "Nothing waiting to send."));
    setPill("Paired", "ok");
    return;
  }
  // Any web page can POST a form to /share, so nothing leaves the phone until the user confirms here.
  const entries = queued.flatMap((item) => entriesFromShare(item));
  const preview = h("div", { class: "list" }, entries.map((e) => h("div", { class: "item" },
    h("div", { class: "icon" }, e.kind === "text" ? "✎" : "◆"),
    h("div", { class: "min" }, h("div", { class: "name" }, safeName(e.name)), h("div", { class: "sub" }, formatBytes(e.blob.size))),
    h("span"))));
  setPill(`${entries.length === 1 ? "1 item" : entries.length + " items"} to send`, "busy", true);
  const discard = h("button", { onclick: async () => {
    for (const item of queued) await shareDone(item.id);
    history.replaceState(null, "", "/");
    viewHome();
  } }, "Discard");
  const confirm = h("div", { class: "row-buttons" },
    h("button", { class: "primary", onclick: async () => {
      confirm.remove();
      preview.remove();
      for (const item of queued) {
        const ok = await sendAll(entriesFromShare(item), list);
        if (ok) await shareDone(item.id);
      }
    } }, "Send to PC"),
    discard);
  list.append(preview, confirm);
}

// ── inbox (files sent from the PC) ───────────────────────────────────────────
let inboxList = null;
let socket = null;
let socketRetry = 1000;
let pingTimer = 0;

// ── receiving ────────────────────────────────────────────────────────────────
// One path for the list rows, the "From your PC" card and notifications. While Island is on screen,
// anything new from the PC is received straight away (AirDrop-style); the card offers Pause and Decline,
// and tapping anywhere else just hides it. Declining stops the transfer and deletes it from the relay:
// nothing is kept on the phone.
const receiving = new Map();   // id -> job
const announced = new Set();   // ids already auto-received or shown this session
const autoQueue = [];
let autoBusy = false;

async function autoReceiveOn() {
  try { return (await kvGet("autoReceive")) !== false; } catch { return true; }
}

// openId: a message to open or save right away (the user tapped its notification).
async function refreshInbox(openId) {
  if (!inboxList) return;
  let items;
  try {
    items = (await (await api("/inbox?for=phone")).json()).items;
    if (!Array.isArray(items)) throw new Error("bad inbox");
    // The relay is untrusted: ids end up in URL paths, so accept only UUIDs (no "../" tricks).
    items = items.filter((it) => it && typeof it.id === "string" && MSG_ID.test(it.id) && typeof it.meta === "string");
  } catch (e) {
    if (e.unpaired) { await kvDelete("pair"); viewUnpaired(e.message); return; }
    inboxList.replaceChildren(h("div", { class: "empty" }, "Couldn't reach the server."));
    return;
  }
  const rows = [];
  const fresh = [];
  for (const it of items) {
    let meta = null;
    try { meta = await decryptMeta(pair.encKey, it.meta, "phone"); } catch { /* shown as unreadable */ }
    // Stale or already saved: the relay is replaying it. Drop it silently (PROTOCOL.md "Replay protection").
    if (meta && await isReplay(meta)) { await discardReplay(pair, it.id, meta); continue; }
    const row = inboxRow(it, meta);
    rows.push(row);
    if (meta && !announced.has(it.id)) fresh.push({ it, meta });
  }
  // Rows of finished receives stay until the next refresh, so the "saved ✓" is visible.
  const finished = [...inboxList.querySelectorAll(".item.done, .item.declined")]
    .filter((r) => !rows.some((n) => n.dataset.id === r.dataset.id));
  if (rows.length === 0 && finished.length === 0) {
    inboxList.replaceChildren(h("div", { class: "empty" }, "Nothing from the PC right now."));
  } else {
    inboxList.replaceChildren(...finished, ...rows);
  }
  for (const r of rows) receiving.get(r.dataset.id)?.attach(r.view);  // list rebuilt: reconnect progress

  if (openId) {
    const target = rows.find((r) => r.dataset.id === openId);
    if (target) {
      announced.add(openId);
      target.scrollIntoView({ block: "center" });
      startReceive(target.item, target.meta, { card: true });
    }
  }
  if (document.visibilityState === "visible" && await autoReceiveOn()) {
    for (const f of fresh) {
      if (announced.has(f.it.id)) continue;
      announced.add(f.it.id);
      autoQueue.push(f);
    }
    runAutoQueue();
  }
}

async function runAutoQueue() {
  if (autoBusy) return;
  autoBusy = true;
  try {
    while (autoQueue.length) {
      const { it, meta } = autoQueue.shift();
      // Very big files would fill the phone's storage without asking: offer them instead.
      if (meta.size > AUTO_RECEIVE_MAX) { offerReceive(it, meta); continue; }
      await startReceive(it, meta, { card: true });
    }
  } finally {
    autoBusy = false;
  }
}

function inboxRow(it, meta) {
  const received = Number(it.received) || 0, partsTotal = Number(it.parts) || 0;
  const uploading = received < partsTotal;
  const sizeText = meta ? formatBytes(meta.size) : "";
  const sub = h("div", { class: "sub" },
    !meta ? "Can't decrypt" : uploading ? `${sizeText} · still coming from the PC (${Math.round((received / partsTotal) * 100)}%)` : `${sizeText} · from PC`);
  const fill = h("i");
  const bar = h("div", { class: "bar", hidden: true }, fill);
  const actions = h("span");
  const details = h("div", { class: "min" }, h("div", { class: "name" }, meta ? meta.name : "Unreadable item"), sub, bar);
  const row = h("div", { class: "item" }, h("div", { class: "icon" }, iconFor(meta)), details, actions);
  row.dataset.id = it.id;
  row.item = it;
  row.meta = meta;

  if (!meta) {
    actions.append(h("button", { onclick: async () => {
      try { await api(`/file/${it.id}`, { method: "DELETE" }); } catch { /* expires anyway */ }
      row.remove();
    } }, "Remove"));
    return row;
  }

  const get = h("button", { class: "primary", onclick: () => startReceive(it, meta, { card: false }) },
    meta.kind === "text" ? "Open" : "Save");
  actions.append(get);

  // Mirrors a running receive (see startReceive).
  row.view = {
    update(state, job) {
      row.classList.remove("error");
      if (state.phase === "receiving") {
        bar.hidden = false;
        fill.style.width = `${Math.round(state.fraction * 100)}%`;
        sub.textContent = `${sizeText} · ${state.paused ? "paused" : `${Math.round(state.fraction * 100)}%`}`;
        actions.replaceChildren(
          h("button", { onclick: () => (job.control.paused ? job.control.resume() : job.control.pause()) },
            job.control.paused ? "Resume" : "Pause"),
          h("button", { onclick: () => job.control.cancel() }, "Decline"));
      } else if (state.phase === "done") {
        row.classList.add("done");
        fill.style.width = "100%";
        sub.textContent = `${sizeText} · saved to ${state.where} ✓`;
        actions.replaceChildren();
      } else if (state.phase === "text") {
        row.classList.add("done");
        bar.hidden = true;
        sub.textContent = state.copied ? "Text from PC · copied" : "Text from PC";
        details.querySelector(".text-preview")?.remove();
        details.append(h("div", { class: "text-preview" }, state.text));
        actions.replaceChildren(...textActions(state.text));
      } else if (state.phase === "declined") {
        row.classList.add("declined");
        bar.hidden = true;
        sub.textContent = "Declined · not saved";
        actions.replaceChildren();
      } else if (state.phase === "error") {
        row.classList.add("error");
        sub.textContent = state.message;
        actions.replaceChildren(get);
        get.disabled = false;
      }
    },
  };
  return row;
}

function textActions(text) {
  const out = [h("button", { onclick: () => navigator.clipboard.writeText(text).catch(() => {}) }, "Copy")];
  const t = text.trim();
  if (/^https?:\/\/\S+$/i.test(t)) out.push(h("a", { class: "btn", href: t, target: "_blank", rel: "noopener noreferrer" }, "Open"));
  return out;
}

async function startReceive(it, meta, { card = false } = {}) {
  const running = receiving.get(it.id);
  if (running) { if (card) running.attach(receiveCard(running)); return; }
  // The same message may be listed twice (the relay re-sent it) and one copy was saved since.
  if (await isReplay(meta)) {
    await discardReplay(pair, it.id, meta);
    inboxList?.querySelector(`[data-id="${it.id}"]`)?.remove();
    return;
  }
  const job = {
    it, meta,
    control: transferControl(),
    views: new Set(),
    state: { phase: "receiving", fraction: 0, paused: false },
    attach(view) { if (view) { job.views.add(view); view.update(job.state, job); } },
    emit(patch) {
      Object.assign(job.state, patch, { paused: job.control.paused });
      for (const v of job.views) v.update(job.state, job);
    },
  };
  job.control.onChange(() => job.emit({}));
  receiving.set(it.id, job);
  job.attach(inboxList?.querySelector(`[data-id="${it.id}"]`)?.view);
  if (card) job.attach(receiveCard(job));
  const progress = (done, total) => job.emit({ fraction: total ? done / total : 0 });
  try {
    if (meta.kind === "text" && meta.size <= TEXT_INLINE_MAX) {
      const blob = await withWakeLock(() => download(it.id, meta, progress, job.control));
      const text = await blob.text();
      let copied = false;
      if (document.hasFocus()) {
        try { await navigator.clipboard.writeText(text); copied = true; } catch { /* not allowed now: Copy button */ }
      }
      job.emit({ phase: "text", text, copied });
      historyAdd({ id: it.id, kind: "text", name: safeName(meta.name), size: meta.size, at: Date.now(), text });
    } else {
      const saved = await saveFile(it.id, meta, progress, job.control);
      job.emit({ phase: "done", where: saved.where });
      historyAdd({ id: it.id, kind: "file", name: saved.file || safeName(meta.name), size: meta.size,
        mime: String(meta.mime || "").slice(0, 200), at: Date.now(), where: saved.where, inFolder: !!saved.file });
    }
  } catch (e) {
    if (e.code === "declined" || job.control.cancelled) {
      await discardReplay(pair, it.id, meta);   // deletes it from the relay and remembers it as handled
      job.emit({ phase: "declined" });
    } else {
      job.emit({ phase: "error", message: e.code === "unpaired" ? e.message : `Failed: ${e.message}` });
    }
  } finally {
    receiving.delete(it.id);
  }
}

// A file too big to receive automatically: the card asks first (Save / Decline); nothing is downloaded.
function offerReceive(it, meta) {
  const offer = {
    it, meta, control: null, views: new Set(), state: { phase: "offer" },
    attach(view) { if (view) { offer.views.add(view); view.update(offer.state, offer); } },
    emit(patch) { Object.assign(offer.state, patch); for (const v of offer.views) v.update(offer.state, offer); },
    save() { hideCard(); startReceive(it, meta, { card: true }); },
    async decline() {
      offer.emit({ phase: "declined" });
      await discardReplay(pair, it.id, meta);   // deletes it from the relay and remembers it as handled
      inboxList?.querySelector(`[data-id="${it.id}"]`)?.view?.update({ phase: "declined" });
    },
  };
  offer.attach(receiveCard(offer));
}

// ── the "From your PC" card ──────────────────────────────────────────────────
// Small, at the bottom, never blocks the app: tap anywhere else or swipe it down to hide it (the file
// keeps coming). Hides itself shortly after the file is saved.
let cardEl = null;
let cardJob = null;
let cardHideTimer = 0;

function hideCard() {
  clearTimeout(cardHideTimer);
  if (!cardEl) return;
  const el = cardEl;
  cardEl = null;
  if (cardJob) cardJob.views.delete(cardJob.cardView);
  cardJob = null;
  el.classList.remove("show");
  setTimeout(() => el.remove(), 300);
}

document.addEventListener("pointerdown", (e) => {
  if (cardEl && !cardEl.contains(e.target)) hideCard();
}, true);

function receiveCard(job) {
  if (cardJob === job && cardEl) return null;
  hideCard();
  const { meta } = job;
  const sizeText = formatBytes(meta.size);
  const isText = meta.kind === "text";
  const sub = h("div", { class: "sub" }, `${sizeText} · receiving`);
  const fill = h("i");
  const bar = h("div", { class: "bar" }, fill);
  const buttons = h("div", { class: "sheet-buttons" });
  const preview = h("div", { class: "text-preview", hidden: true });
  const el = h("div", { class: "sheet", role: "status" },
    h("div", { class: "grip" }),
    h("div", { class: "sheet-head" },
      h("div", { class: "icon" }, iconFor(meta)),
      h("div", { class: "min" },
        h("div", { class: "sheet-title" }, isText ? "Text from your PC" : "From your PC"),
        h("div", { class: "name" }, safeName(meta.name)),
        sub)),
    bar, preview, buttons);

  // Swipe down to hide.
  let startY = null;
  el.addEventListener("touchstart", (e) => { startY = e.touches[0].clientY; }, { passive: true });
  el.addEventListener("touchmove", (e) => {
    if (startY !== null && e.touches[0].clientY - startY > 40) { startY = null; hideCard(); }
  }, { passive: true });

  const view = {
    update(state) {
      clearTimeout(cardHideTimer);
      if (state.phase === "offer") {
        bar.hidden = true;
        sub.textContent = `${sizeText} · large file, save it?`;
        buttons.replaceChildren(
          h("button", { class: "primary", onclick: () => job.save() }, "Save"),
          h("button", { class: "decline", onclick: () => job.decline() }, "Decline"));
      } else if (state.phase === "receiving") {
        bar.hidden = false;
        fill.style.width = `${Math.round(state.fraction * 100)}%`;
        sub.textContent = `${sizeText} · ${state.paused ? "paused" : `receiving ${Math.round(state.fraction * 100)}%`}`;
        buttons.replaceChildren(
          h("button", { onclick: () => (job.control.paused ? job.control.resume() : job.control.pause()) },
            job.control.paused ? "Resume" : "Pause"),
          h("button", { class: "decline", onclick: () => job.control.cancel() }, "Decline"));
      } else if (state.phase === "done") {
        el.classList.add("done");
        fill.style.width = "100%";
        sub.textContent = `${sizeText} · saved to ${state.where} ✓`;
        buttons.replaceChildren();
        cardHideTimer = setTimeout(hideCard, 2500);
      } else if (state.phase === "text") {
        el.classList.add("done");
        bar.hidden = true;
        sub.textContent = state.copied ? "Copied · ready to paste" : "Received";
        preview.hidden = false;
        preview.textContent = state.text;
        buttons.replaceChildren(...textActions(state.text));
        cardHideTimer = setTimeout(hideCard, 10000);
      } else if (state.phase === "declined") {
        sub.textContent = "Declined · not saved";
        bar.hidden = true;
        buttons.replaceChildren();
        cardHideTimer = setTimeout(hideCard, 1500);
      } else if (state.phase === "error") {
        el.classList.add("error");
        sub.textContent = state.message;
        buttons.replaceChildren();
        cardHideTimer = setTimeout(hideCard, 5000);
      }
    },
  };
  job.cardView = view;
  cardJob = job;
  cardEl = el;
  document.body.append(el);
  requestAnimationFrame(() => el.classList.add("show"));
  navigator.vibrate?.(30);
  return view;
}

// ── received history ─────────────────────────────────────────────────────────
// What arrived from the PC, newest first, kept on this phone only (IndexedDB). Removing an entry never
// touches the file. Files saved into the chosen folder can be opened again; Chrome's Downloads can't be
// reached from a web page, so those just say where they went.
const HISTORY_MAX = 200;
const HISTORY_TEXT_MAX = 65536;
const HISTORY_SHORT = 8;
let historyList = null;
let historyExpanded = false;
let historyChain = Promise.resolve();

async function historyAll() {
  try {
    const list = await kvGet("history");
    return Array.isArray(list) ? list.filter((e) => e && typeof e.id === "string" && typeof e.name === "string") : [];
  } catch {
    return [];
  }
}

// Read-modify-write, one at a time (two receives can finish together).
function historyUpdate(change) {
  historyChain = historyChain.then(async () => {
    try { await kvSet("history", change(await historyAll()).slice(0, HISTORY_MAX)); } catch { /* storage unavailable */ }
    renderHistory();
  });
  return historyChain;
}

function historyAdd(entry) {
  if (entry.text != null) entry.text = String(entry.text).slice(0, HISTORY_TEXT_MAX);
  return historyUpdate((list) => [entry, ...list.filter((e) => e.id !== entry.id)]);
}

function timeAgo(at) {
  const s = Math.max(0, (Date.now() - at) / 1000);
  if (s < 60) return "just now";
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  const d = new Date(at);
  const time = d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  if (s < 86400 && d.getDate() === new Date().getDate()) return `today ${time}`;
  if (s < 2 * 86400) return `yesterday ${time}`;
  return d.toLocaleDateString([], { day: "numeric", month: "short" }) + ` ${time}`;
}

async function openFromFolder(entry) {
  const dir = await saveFolderHandle();
  if (!dir) throw new Error("Island can't reach the folder any more. Choose it again in Settings.");
  let file;
  try {
    file = await (await dir.getFileHandle(entry.name)).getFile();
  } catch {
    throw new Error(`${entry.name} was moved or deleted.`);
  }
  // Android's share sheet lists the apps that can open it.
  if (navigator.canShare?.({ files: [file] })) {
    try { await navigator.share({ files: [file] }); } catch (e) { if (e.name !== "AbortError") throw e; }
    return;
  }
  const url = URL.createObjectURL(file);
  window.open(url, "_blank", "noopener");
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}

// Sent items wait in the PC's inbox until the PC saves them (and deletes them from the relay), so one that is
// gone from it has arrived. After about a day the relay drops unclaimed items itself: those say so.
let lastDeliveryCheck = 0;
async function checkSentDelivered() {
  if (!pair || Date.now() - lastDeliveryCheck < 8000) return;
  const pending = (await historyAll()).filter((e) => e.dir === "out" && e.status === "sent" && MSG_ID.test(e.msgId || ""));
  if (pending.length === 0) return;
  lastDeliveryCheck = Date.now();
  let waiting;
  try {
    const items = (await (await api("/inbox?for=pc")).json()).items;
    if (!Array.isArray(items)) return;
    waiting = new Set(items.map((it) => it && it.id));
  } catch {
    return;
  }
  const done = new Map(pending.filter((e) => !waiting.has(e.msgId))
    .map((e) => [e.id, Date.now() - e.at > 23 * 3600 * 1000 ? "expired" : "delivered"]));
  if (done.size) await historyUpdate((list) => list.map((e) => (done.has(e.id) ? { ...e, status: done.get(e.id) } : e)));
}

const SENT_STATE = { sent: "Waiting for the PC", delivered: "Delivered ✓", expired: "Not picked up" };

function historyRow(e) {
  const isText = e.kind === "text";
  const out = e.dir === "out";
  const sub = h("div", { class: "sub" }, out
    ? [`↑ To PC · ${SENT_STATE[e.status] || "Sent"}`, isText ? null : formatBytes(Number(e.size) || 0), timeAgo(e.at)]
      .filter(Boolean).join(" · ")
    : isText ? `↓ Text from PC · ${timeAgo(e.at)}`
    : ["↓ " + formatBytes(Number(e.size) || 0), timeAgo(e.at), e.where ? (e.inFolder ? e.where : `in ${e.where}`) : null]
      .filter(Boolean).join(" · "));
  const actions = h("span", { class: "actions" });
  const details = h("div", { class: "min" },
    h("div", { class: "name" }, isText ? String(e.text || "").trim().replace(/\s+/g, " ").slice(0, 160) : e.name), sub);
  const row = h("div", { class: "item history" }, h("div", { class: "icon" }, iconFor({ kind: e.kind, mime: e.mime })), details, actions);
  if (isText && e.text != null) {
    actions.append(...textActions(String(e.text || "")));
  } else if (e.inFolder && !out) {
    actions.append(h("button", { onclick: async () => {
      try { await openFromFolder(e); } catch (err) { sub.textContent = err.message; row.classList.add("error"); }
    } }, "Open"));
  }
  actions.append(h("button", { class: "ghost", title: "Remove from list", "aria-label": "Remove from list",
    onclick: () => historyUpdate((list) => list.filter((x) => x.id !== e.id)) }, "×"));
  return row;
}

async function renderHistory() {
  const target = historyList;     // the card on screen now (viewHome builds a new one each time)
  if (!target) return;
  const all = await historyAll();
  if (target !== historyList) return;
  const shown = historyExpanded ? all : all.slice(0, HISTORY_SHORT);
  const rows = shown.map(historyRow);
  if (all.length > HISTORY_SHORT) {
    rows.push(h("button", { class: "block", onclick: () => { historyExpanded = !historyExpanded; renderHistory(); } },
      historyExpanded ? "Show less" : `Show all ${all.length}`));
  }
  historyList.replaceChildren(...(rows.length ? rows
    : [h("div", { class: "empty" }, "Nothing yet. What you send to the PC (↑, with whether it arrived) and what it sends you (↓) shows up here.")]));
  historyList.closest("section")?.querySelector(".clear")?.toggleAttribute("hidden", all.length === 0);
  if (all.some((e) => e.dir === "out" && e.status === "sent")) checkSentDelivered();
}

function historyCard() {
  historyList = h("div", { class: "list" });
  const clear = h("button", { class: "ghost clear", hidden: true, onclick: () => {
    if (confirm("Clear the list? The files stay where they were saved.")) historyUpdate(() => []);
  } }, "Clear");
  const card = h("section", { class: "card" }, h("div", { class: "card-head" }, h("h2", {}, "History"), clear), historyList);
  renderHistory();
  return card;
}

// ── where files go ───────────────────────────────────────────────────────────
// A folder picked in Island (where Chrome supports it), else Chrome's Downloads (Chrome can ask for a
// folder each time: Settings > Downloads > "Ask where to save files").
const canPickFolder = () => typeof window.showDirectoryPicker === "function";

async function saveFolderHandle() {
  if (!canPickFolder()) return null;
  let dir = null;
  try { dir = await kvGet("saveDir"); } catch { return null; }
  if (!dir || typeof dir.queryPermission !== "function") return null;
  let permission = await dir.queryPermission({ mode: "readwrite" });
  if (permission !== "granted" && navigator.userActivation?.isActive) {
    permission = await dir.requestPermission({ mode: "readwrite" });
  }
  return permission === "granted" ? dir : null;
}

async function uniqueName(dir, name) {
  const dot = name.lastIndexOf(".");
  const base = dot > 0 ? name.slice(0, dot) : name;
  const ext = dot > 0 ? name.slice(dot) : "";
  for (let i = 0; i < 1000; i++) {
    const candidate = i ? `${base} (${i})${ext}` : name;
    try { await dir.getFileHandle(candidate); } catch { return candidate; }
  }
  return `${base}-${Date.now()}${ext}`;
}

// Streams the decrypted file into the chosen folder. Declined or failed = the file is removed again.
async function writeToFolder(dir, id, meta, onProgress, control) {
  const name = await uniqueName(dir, safeName(meta.name));
  const handle = await dir.getFileHandle(name, { create: true });
  const out = await handle.createWritable();
  try {
    for await (const part of receiveParts(pair, id, meta, onProgress, control)) await out.write(part);
    await out.close();
    return name;
  } catch (e) {
    try { await out.abort(); } catch { /* already closed */ }
    try { await dir.removeEntry(name); } catch { /* never created */ }
    throw e;
  }
}

// Saves a file from the PC; returns where it went: { where } for "saved to …", plus { file } (the name it
// got) when it went into the chosen folder, where Island can open it again later.
async function saveFile(id, meta, onProgress, control) {
  const dir = await saveFolderHandle();
  if (dir) {
    const file = await withWakeLock(() => writeToFolder(dir, id, meta, onProgress, control));
    return { where: dir.name, file };
  }
  if (navigator.serviceWorker?.controller) {
    await withWakeLock(() => saveViaWorker(id, meta, onProgress, control));
    return { where: "Downloads" };
  }
  if (meta.size > IN_MEMORY_LIMIT) {
    throw new Error("Too big to save here. Open Island from the home-screen icon and try again.");
  }
  const blob = await withWakeLock(() => download(id, meta, onProgress, control));
  saveBlob(blob, meta.name);
  return { where: "Downloads" };
}

// Small files: decrypt into memory.
async function download(id, meta, onProgress, control) {
  const parts = [];
  for await (const plain of receiveParts(pair, id, meta, onProgress, control)) parts.push(plain);
  return new Blob(parts, { type: meta.mime || "application/octet-stream" });
}

// Any size: the service worker streams the decrypted file straight into Chrome's download, so a
// 70 GB movie never has to fit in memory. Pause / Decline are passed on to the worker.
function saveViaWorker(id, meta, onProgress, control) {
  return new Promise((resolve, reject) => {
    const worker = navigator.serviceWorker.controller;
    const channel = new BroadcastChannel("island-dl");
    const keepAlive = setInterval(() => worker.postMessage({ type: "keepalive" }), 10_000);
    control?.onChange((action) => worker.postMessage({ type: "dl-control", id, action }));
    const finish = (fn, arg) => {
      clearInterval(keepAlive);
      channel.close();
      setTimeout(() => frame.remove(), 60_000);
      fn(arg);
    };
    channel.onmessage = (e) => {
      const msg = e.data || {};
      if (msg.id !== id) return;
      if (msg.error) finish(reject, Object.assign(new Error(msg.error), msg.error === "Declined" ? { code: "declined" } : {}));
      else if (msg.finished) finish(resolve);
      else if (msg.total) onProgress(msg.done, msg.total);
    };
    worker.postMessage({ type: "dl", id, meta });
    const frame = h("iframe", { hidden: true, src: `/dl/${id}` });
    document.body.append(frame);
  });
}

function saveBlob(blob, name) {
  const url = URL.createObjectURL(blob);
  const a = h("a", { href: url, download: name });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}

// ── settings card: where files go, auto-receive, notifications ───────────────
async function settingsCard() {
  const card = h("section", { class: "card" }, h("h2", {}, "Receiving"));

  // Save location.
  const where = h("div", { class: "setting" });
  const renderWhere = async () => {
    let dir = null;
    try { dir = canPickFolder() ? await kvGet("saveDir") : null; } catch { /* none */ }
    const label = h("div", { class: "min" }, h("div", { class: "name" }, "Save files to"),
      h("div", { class: "sub" }, dir ? dir.name : "Downloads"));
    if (canPickFolder()) {
      const pick = h("button", { onclick: async () => {
        try {
          const chosen = await window.showDirectoryPicker({ id: "island", mode: "readwrite", startIn: "downloads" });
          await kvSet("saveDir", chosen);
          renderWhere();
        } catch { /* cancelled */ }
      } }, dir ? "Change" : "Choose folder");
      const reset = dir && h("button", { onclick: async () => { await kvDelete("saveDir"); renderWhere(); } }, "Use Downloads");
      where.replaceChildren(label, h("div", { class: "setting-buttons" }, pick, reset || null));
    } else {
      where.replaceChildren(label,
        h("p", { class: "note left" }, "To pick a folder for each file, turn on Chrome ⋮ › Settings › Downloads › “Ask where to save files”."));
    }
  };
  await renderWhere();

  // Auto-receive.
  const auto = h("input", { type: "checkbox", checked: await autoReceiveOn(),
    onchange: async () => { try { await kvSet("autoReceive", auto.checked); } catch { /* ignore */ } } });
  const autoRow = h("label", { class: "setting toggle" },
    h("div", { class: "min" }, h("div", { class: "name" }, "Receive automatically"),
      h("div", { class: "sub" }, "While Island is open, files from the PC save right away. You can still pause or decline.")),
    auto);

  card.append(where, autoRow, await notifyRow());
  return card;
}

// Never hangs: every check has a time limit.
async function notifyState() {
  if (!pushSupported()) return "unsupported";
  const permission = await notifyPermission();
  if (permission === "denied") return "blocked";
  if (permission !== "granted") return "off";
  try {
    const reg = await step("worker", () => navigator.serviceWorker.ready, NOTIFY_MS.probe * 2, NOTIFY_TEXT.worker);
    const sub = await step("subscription", () => reg.pushManager.getSubscription(), NOTIFY_MS.probe * 2, NOTIFY_TEXT.subscription);
    const { subscribed } = await step("server", async () => (await api("/push")).json(), NOTIFY_MS.server, "server");
    return sub && subscribed ? "on" : "broken";
  } catch {
    return "unknown";
  }
}

async function notifyRow() {
  const row = h("div", { class: "setting" });
  const status = h("div", { class: "sub" });
  const note = h("p", { class: "note left", hidden: true });
  const wrap = h("div", {}, row, note);
  let busy = false;   // a tap is being handled: don't redraw under it
  const render = async () => {
    const state = await notifyState();
    const label = h("div", { class: "min" }, h("div", { class: "name" }, "Notifications"), status);
    const buttons = h("div", { class: "setting-buttons" });
    status.textContent = {
      on: "On · files from your PC pop up even when Island is closed",
      off: "Off · you only see files when Island is open",
      blocked: "Blocked for Island",
      broken: "Allowed · not connected yet",
      unsupported: "Not available in this browser",
      unknown: "Allowed · couldn't check the connection",
    }[state];
    if (state === "off" || state === "broken" || state === "unknown") {
      if (state !== "off" && lastNotifyError && note.hidden) { note.hidden = false; note.textContent = lastNotifyError; }
      const btn = h("button", { class: "primary", onclick: async () => {
        busy = true;
        try { await turnOnNotifications(btn, note); } finally { busy = false; }
        await render();
      } }, state === "off" ? "Turn on" : "Connect");
      buttons.append(btn);
    } else if (state === "on") {
      if (note.textContent === lastNotifyError) note.hidden = true;
      const btn = h("button", { onclick: async () => {
        btn.disabled = true;
        busy = true;
        note.hidden = false;
        note.textContent = "Sending a test in 5 seconds. Go to your home screen now: it should pop up.";
        try {
          await kvSet("pushTest", Date.now() + 60_000);
          const res = await serverStep("send the test", async () => (await api("/push?delay=5", { method: "POST" })).json());
          if (res.status >= 200 && res.status < 300) {
            note.textContent = "The push service accepted the test. If nothing popped up, allow notifications for Island in Android settings (Apps › Island › Notifications).";
          } else if (res.status === 404 || res.status === 410 || res.status === 403) {
            await enablePush(false, true);
            note.textContent = "The phone's push address had expired; it's renewed now. Try the test again.";
          } else {
            note.textContent = `The push service refused the test (${res.status || res.error || "no answer"}).`;
          }
        } catch (err) {
          note.textContent = `Test failed: ${err.message}`;
        } finally {
          btn.disabled = false;
          busy = false;
        }
      } }, "Send test");
      buttons.append(btn);
    } else if (state === "blocked") {
      note.hidden = false;
      note.textContent = NOTIFY_TEXT.blocked();
    }
    row.replaceChildren(label, buttons);
  };
  // Re-checked whenever Island comes back on screen or a late permission answer arrives.
  let attached = false;
  const onChange = () => {
    if (attached && !wrap.isConnected) { document.removeEventListener("island-notify", onChange); return; }
    if (!busy) render();
  };
  document.addEventListener("island-notify", onChange);
  await render();
  setTimeout(() => { attached = true; }, 0);
  return wrap;
}

function connectSocket() {
  if (!pair || socket || document.visibilityState !== "visible") return;
  const proto = location.protocol === "https:" ? "wss:" : "ws:";
  const ws = new WebSocket(`${proto}//${location.host}/api/p/${pair.pairId}/ws?for=phone`, ["island.v1", pair.authToken]);
  socket = ws;
  ws.onopen = () => {
    socketRetry = 1000;
    refreshInbox();
    clearInterval(pingTimer);
    pingTimer = setInterval(() => { try { ws.send("ping"); } catch { /* closing */ } }, 45_000);
  };
  ws.onmessage = (e) => {
    try {
      const msg = JSON.parse(e.data);
      if (msg.type === "new") refreshInbox();
    } catch { /* "pong" */ }
  };
  ws.onclose = () => {
    clearInterval(pingTimer);
    socket = null;
    if (document.visibilityState === "visible") {
      setTimeout(connectSocket, socketRetry);
      socketRetry = Math.min(socketRetry * 2, 60_000);
    }
  };
}

// The service worker asks the open app to refresh (a push arrived) or to open a tapped notification.
navigator.serviceWorker?.addEventListener("message", (e) => {
  const msg = e.data || {};
  if (msg.type === "refresh") refreshInbox();
  else if (msg.type === "open" && typeof msg.id === "string" && MSG_ID.test(msg.id)) refreshInbox(msg.id);
});

document.addEventListener("visibilitychange", () => {
  if (document.visibilityState === "visible") {
    refreshInbox();
    connectSocket();
    checkSentDelivered();
    if (pair) syncNotify();   // the permission may have been changed in Android settings meanwhile
  } else if (socket) socket.close();
});

function viewHome(notice, openId) {
  setPill("Paired", "ok");
  const settingsSlot = h("div");
  settingsCard().then((card) => settingsSlot.replaceWith(card)).catch(() => {});
  inboxList = h("div", { class: "list" }, h("div", { class: "empty" }, "Loading…"));
  const picker = h("input", { type: "file", multiple: true, hidden: true, onchange: async () => {
    const files = [...picker.files];
    picker.value = "";
    if (files.length === 0) return;
    sendList.replaceChildren();
    await sendAll(files.map((f) => ({ blob: f, kind: "file", name: f.name, mime: f.type })), sendList);
  } });
  const sendList = h("div", { class: "list" });

  render(
    notice && h("section", { class: "card" }, h("p", { class: "danger" }, notice)),
    h("section", { class: "card" },
      h("h2", {}, "From your PC"),
      h("p", {}, "Drop files on the “Send to phone” half of the island. They show up here."),
      inboxList),
    historyCard(),
    h("section", { class: "card" },
      h("h2", {}, "Send to PC"),
      h("p", {}, "Use Share → Island from any app, or pick files here."),
      h("div", { class: "row-buttons" },
        h("button", { class: "primary", onclick: () => picker.click() }, "Pick files"),
        h("button", { onclick: () => pasteAndSend(sendList) }, "Paste & send")),
      picker, sendList),
    settingsSlot,
    installCard(),
    h("p", { class: "note" }, "Files are end-to-end encrypted. The server only stores ciphertext and deletes it within 24 hours."));

  refreshInbox(openId);
  connectSocket();
}

// Sends the clipboard's text to the PC (lands on the PC's clipboard). Reading it needs this tap.
async function pasteAndSend(list) {
  let text = "";
  try {
    text = await navigator.clipboard.readText();
  } catch {
    list.replaceChildren(h("div", { class: "empty" }, "Island wasn't allowed to read the clipboard. Allow it when Chrome asks, or use Share → Island."));
    return;
  }
  if (!text.trim()) {
    list.replaceChildren(h("div", { class: "empty" }, "The clipboard is empty."));
    return;
  }
  const isUrl = /^https?:\/\/\S+$/i.test(text.trim());
  list.replaceChildren();
  await sendAll([{ blob: new Blob([text], { type: "text/plain" }), kind: "text",
    name: isUrl ? "shared-link.txt" : "Text from phone.txt", mime: isUrl ? "text/uri-list" : "text/plain" }], list);
}

// The service worker's share error (/?share=error&why=<stage>.<ErrorName>). Any web page can open
// that URL with its own `why`, so only those two known parts are ever shown, never free text.
function shareError(why) {
  const m = /^(read|keep)\.([A-Za-z]{1,40})$/.exec(why || "");
  const stage = m ? { read: "reading the share", keep: "keeping it for the app" }[m[1]] : "";
  return `Couldn't take that share${m ? ` (${stage}: ${m[2]})` : ""}. Try again, or use Pick files.`;
}

// What the service worker saw for the last failed share (its own record, written moments ago), as text.
async function shareDetails() {
  try {
    const d = await kvGet("shareDiag");
    if (!d || typeof d !== "object" || !(Date.now() - d.at < 5 * 60_000)) return "";
    await kvDelete("shareDiag");
    const list = (a) => (Array.isArray(a) ? a.map(String).join(", ").slice(0, 300) : "");
    return ` Details: ${String(d.chrome).slice(0, 30)}, ${String(d.type).slice(0, 60) || "no type"}, ` +
      `${d.length >= 0 ? `${d.length} bytes` : "length unknown"}; tried ${list(d.tried) || "nothing"}; ` +
      `fields ${list(d.fields) || "none"}.`;
  } catch {
    return "";
  }
}

// ── boot ─────────────────────────────────────────────────────────────────────
(async () => {
  const path = location.pathname;
  const params = new URLSearchParams(location.search);

  // Never run inside someone else's frame (clickjacking the pair / send buttons).
  if (window.top !== window.self) {
    if (path === "/p") history.replaceState(null, "", "/p");
    app.replaceChildren(h("p", { class: "note" }, "Open Island directly."));
    return;
  }

  if (path === "/p") {
    try {
      if (location.hash.length > 1) {
        setPill("Pairing…", "busy");
        const result = await pairFromFragment();
        if (result === true) return viewPaired();
        if (typeof result === "function") return viewConfirmPair(result);
        return viewUnpaired("That pairing code looks incomplete. Show the QR again and rescan.");
      }
    } catch (e) {
      pair = null;
      return viewUnpaired(e.unpaired
        ? "The PC doesn't recognise this code. Show a fresh QR on the PC and rescan."
        : `Pairing failed: ${e.message}`);
    }
  }

  if (!(await loadPair())) return viewUnpaired(path === "/send" ? "Pair first, then share again." : null);
  if (path === "/send") return viewSend();

  // Keep the push subscription pointed at this pairing (cheap; never prompts). Uses the real permission
  // state, not just Notification.permission (see notifyPermission).
  syncNotify();

  const share = params.get("share");
  const open = params.get("open");
  if (share || open) history.replaceState(null, "", "/");
  let notice = share === "nosw" ? "Sharing didn't reach the app yet. Open Island once (or reinstall it), then share again."
    : share === "error" ? shareError(params.get("why"))
    : share === "empty" ? "Chrome opened Island but didn't hand over the file. Island's share settings were just updated: " +
      "remove Island from your home screen and add it again from Chrome, then share again. Or use Pick files."
    : null;
  if (share === "empty" || share === "error") notice += await shareDetails();
  viewHome(notice, open && MSG_ID.test(open) ? open : undefined);
})();
