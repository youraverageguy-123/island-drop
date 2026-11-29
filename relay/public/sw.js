// Island service worker:
//  - receives Android share-sheet shares (POST /share) and queues them for the page to send
//  - shows a notification when the PC sends something (Web Push, PROTOCOL.md "Phone notifications")
//  - streams downloads of any size straight to the phone's storage (GET /dl/<id>)
//  - keeps the app shell available offline
import { outboxAdd, kvDelete, kvGet, kvSet, seenAdd } from "/db.js";
import { decryptMeta } from "/crypto.js";
import { MSG_ID, discardReplay, isReplay, receiveParts, safeName, transferControl } from "/transfer.js";

const CACHE = "island-shell-v7";
const SHELL = ["/", "/app.js", "/crypto.js", "/db.js", "/transfer.js", "/styles.css", "/manifest.webmanifest",
  "/icons/icon-192.png", "/icons/icon-512.png"];

const pendingMeta = new Map();   // id -> decrypted meta, handed over by the page right before a download
const pendingShares = new Map(); // id -> share, handed to the page from memory (the database is only a backup)
const downloads = new Map();     // id -> transferControl of a streaming download (Pause / Decline from the page)

self.addEventListener("install", (event) => {
  event.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener("activate", (event) => {
  event.waitUntil((async () => {
    for (const key of await caches.keys()) if (key !== CACHE) await caches.delete(key);
    await self.clients.claim();
  })());
});

self.addEventListener("message", (event) => {
  const msg = event.data || {};
  if (msg.type === "dl" && typeof msg.id === "string" && MSG_ID.test(msg.id) && msg.meta && typeof msg.meta === "object") {
    pendingMeta.set(msg.id, msg.meta);
  }
  if (msg.type === "dl-control" && typeof msg.id === "string") {
    const control = downloads.get(msg.id);
    if (control && msg.action === "pause") control.pause();
    else if (control && msg.action === "resume") control.resume();
    else if (control && msg.action === "cancel") control.cancel();
  }
  // The send page asks for shares held in memory, and says when one is done with.
  if (msg.type === "shares" && event.ports && event.ports[0]) {
    event.ports[0].postMessage([...pendingShares.values()]);
  } else if (msg.type === "share-done" && typeof msg.id === "string") {
    pendingShares.delete(msg.id);
  }
  // "keepalive" messages exist only to keep this worker running during long downloads.
});

// Minimal multipart/form-data reader, used when the browser's own FormData parsing fails (seen with some
// Android share sources). Files come back as Blob slices of the one body buffer, so nothing is copied twice.
// Any part with a filename counts as a file, whatever its field name.
function parseMultipart(contentType, body) {
  const m = /^multipart\/form-data\s*;.*?\bboundary=(?:"([^"]+)"|([^;\s]+))/i.exec(contentType || "");
  // RFC 2046: 1-70 characters from a small set. Anything else (e.g. a one-byte boundary that matches
  // everywhere) is refused instead of scanned.
  const raw = m && (m[1] || m[2]);
  if (!raw || !/^[0-9A-Za-z'()+_,\-./:=? ]{1,70}$/.test(raw) || raw.endsWith(" ")) throw new TypeError("no multipart boundary");
  const first = new TextEncoder().encode("--" + raw);
  const delimiter = new TextEncoder().encode("\r\n--" + raw);   // later boundaries start on a new line
  // Linear scan: jump to each candidate first byte, then compare (boundaries are short).
  const find = (needle, from) => {
    for (let i = body.indexOf(needle[0], from); i >= 0 && i <= body.length - needle.length; i = body.indexOf(needle[0], i + 1)) {
      let j = 1;
      while (j < needle.length && body[i + j] === needle[j]) j++;
      if (j === needle.length) return i;
    }
    return -1;
  };
  const MAX_HEAD = 8192;   // a part's headers; real ones are a few hundred bytes
  const crlf2 = new Uint8Array([13, 10, 13, 10]);
  const dec = new TextDecoder();
  const fields = { files: [], title: "", text: "", url: "", seen: [] };
  const start = find(first, 0);
  if (start < 0) throw new TypeError("no multipart parts");
  let partStart = start + first.length;
  while (partStart < body.length) {
    if (body[partStart] === 45 && body[partStart + 1] === 45) break;            // "--": last boundary
    const headEnd = find(crlf2, partStart);
    if (headEnd < 0 || headEnd - partStart > MAX_HEAD) break;
    const head = dec.decode(body.subarray(partStart, headEnd));
    const next = find(delimiter, headEnd + 4);
    if (next < 0) break;
    const disposition = /^content-disposition:[^\r\n]*/im.exec(head)?.[0] || "";
    const name = /;\s*name="([^"]*)"/i.exec(disposition)?.[1] || "";
    const filename = /;\s*filename\*?=(?:UTF-8'')?"?([^";\r\n]*)"?/i.exec(disposition)?.[1];
    const ctype = /^content-type:\s*([^\r\n]+)/im.exec(head)?.[1]?.trim() || "application/octet-stream";
    const data = body.subarray(headEnd + 4, next);
    if (filename !== undefined) {
      let decoded = filename;
      try { decoded = decodeURIComponent(filename); } catch { /* keep as is */ }
      // Never a path: the name is only a suggestion (safeName again before it is sent or shown).
      fields.files.push(new File([data], safeName(decoded), { type: ctype }));
      if (fields.seen.length < 20) fields.seen.push(`${name.slice(0, 20)}=file(${data.length})`);
    } else {
      if (name === "title" || name === "text" || name === "url") fields[name] = dec.decode(data);
      if (fields.seen.length < 20) fields.seen.push(`${name.slice(0, 20)}=text(${data.length})`);
    }
    partStart = next + delimiter.length;
  }
  return fields;
}

const errName = (e) => (/^[A-Za-z]{1,40}$/.test(e && e.name) ? e.name : "Error");

// What a failed share looked like, so the page can say more than "nothing arrived". Kept only on this phone
// (the service worker's own database) and shown as plain text; it holds no file names or contents.
async function noteShare(diag) {
  try { await kvSet("shareDiag", { ...diag, at: Date.now() }); } catch { /* best effort */ }
}

function fromForm(form, diag, how) {
  diag.tried.push(`${how}:ok`);
  const files = [];
  diag.fields = [];
  for (const [key, value] of form.entries()) {
    const isFile = value && typeof value === "object" && "size" in value;
    // The manifest names the field "files", but a file under any name is taken rather than dropped.
    if (isFile) files.push(value);
    if (diag.fields.length < 20) diag.fields.push(`${String(key).slice(0, 20)}=${isFile ? `file(${value.size})` : `text(${String(value).length})`}`);
  }
  return {
    files,
    title: String(form.get("title") || ""),
    text: String(form.get("text") || ""),
    url: String(form.get("url") || ""),
  };
}

async function readShare(request, diag) {
  const contentType = request.headers.get("content-type") || "";
  const backup = request.clone();
  try {
    return fromForm(await request.formData(), diag, "form");
  } catch (e) {
    diag.tried.push(`form:${errName(e)}`);
  }
  // Read the copy once, then try the browser's parser on the bytes, then our own.
  let blob;
  try {
    blob = await backup.blob();
    diag.bytes = blob.size;
  } catch (e) {
    diag.tried.push(`body:${errName(e)}`);
    throw e;
  }
  try {
    return fromForm(await new Response(blob, { headers: { "content-type": contentType } }).formData(), diag, "bytes");
  } catch (e) {
    diag.tried.push(`bytes:${errName(e)}`);
  }
  try {
    const out = parseMultipart(contentType, new Uint8Array(await blob.arrayBuffer()));
    diag.tried.push("parser:ok");
    diag.fields = out.seen;
    return out;
  } catch (e) {
    diag.tried.push(`parser:${errName(e)}`);
    throw e;
  }
}

async function handleShare(request) {
  // The page shows `why`, and any web page can link to /?share=error&why=…, so it only ever carries a
  // stage code and an error name (the page shows nothing else; see app.js shareError).
  let stage = "read";
  const diag = {
    type: (request.headers.get("content-type") || "").split(";")[0].trim().slice(0, 60),
    length: Number(request.headers.get("content-length") || -1),
    chrome: (/Chrome\/[\d.]+/.exec(self.navigator.userAgent) || ["?"])[0],
    tried: [],
  };
  try {
    const { files, title, text, url } = await readShare(request, diag);
    // Some apps put the link in "text"; keep whatever we got, the page decides how to send it.
    const combined = [text, url].filter((s) => s.trim().length > 0).join("\n").trim();
    if (files.length === 0 && !combined) {
      await noteShare(diag);
      return Response.redirect("/?share=empty", 303);
    }
    stage = "keep";
    const item = { id: crypto.randomUUID(), created: Date.now(), files, title, text: files.length === 0 ? combined : "" };
    pendingShares.set(item.id, item);
    // Backup in case this worker is stopped before the page asks; a failure here doesn't matter.
    try { await outboxAdd(item); } catch { /* memory copy is enough */ }
    return Response.redirect("/send", 303);
  } catch (e) {
    console.warn("share failed", stage, e);
    await noteShare(diag);
    return Response.redirect(`/?share=error&why=${stage}.${errName(e)}`, 303);
  }
}

function contentDisposition(name) {
  const safe = safeName(name);   // no CR/LF, quotes, backslashes or path separators
  const ascii = safe.replace(/[^\x20-\x7e]/g, "_");
  const ext = encodeURIComponent(safe).replace(/['()*]/g, (c) => "%" + c.charCodeAt(0).toString(16).toUpperCase());
  return `attachment; filename="${ascii}"; filename*=UTF-8''${ext}`;
}

async function streamDownload(id) {
  const pair = await kvGet("pair");
  if (!pair) return new Response("Not paired", { status: 401 });
  let meta = pendingMeta.get(id);
  pendingMeta.delete(id);
  if (!meta) {
    // Started without the page's hand-over (e.g. the worker restarted): look it up ourselves.
    const res = await fetch(`/api/p/${pair.pairId}/inbox?for=phone`, {
      headers: { authorization: `Bearer ${pair.authToken}` }, cache: "no-store",
    });
    const items = res.ok ? (await res.json()).items : null;
    const item = Array.isArray(items) ? items.find((i) => i && i.id === id && typeof i.meta === "string") : null;
    if (!item) return new Response("Not found", { status: 404 });
    try {
      meta = await decryptMeta(pair.encKey, item.meta, "phone");
    } catch {
      return new Response("Unreadable", { status: 422 });
    }
  }
  // A stale or already-saved message is a replay by the relay: never save it, delete it instead.
  if (await isReplay(meta)) {
    await discardReplay(pair, id, meta);
    const progress = new BroadcastChannel("island-dl");
    progress.postMessage({ id, error: "Already received" });
    progress.close();
    return new Response("Already received", { status: 410 });
  }

  const progress = new BroadcastChannel("island-dl");
  const control = transferControl();
  downloads.set(id, control);
  const parts = receiveParts(pair, id, meta, (done, total) => progress.postMessage({ id, done, total }), control);
  const body = new ReadableStream({
    async pull(controller) {
      try {
        const { value, done } = await parts.next();
        if (done) {
          downloads.delete(id);
          progress.postMessage({ id, finished: true });
          progress.close();
          controller.close();
        } else if (value.length) {
          controller.enqueue(value);
        }
      } catch (e) {
        downloads.delete(id);
        progress.postMessage({ id, error: e.code === "declined" ? "Declined" : e.message || "Failed" });
        progress.close();
        controller.error(e);          // Chrome drops the unfinished download: nothing is left on the phone
      }
    },
    cancel() {
      // Cancelled in Chrome's download UI: same as Decline.
      control.cancel();
      downloads.delete(id);
      progress.postMessage({ id, error: "Declined" });
      progress.close();
      parts.return?.();
    },
  }, { highWaterMark: 1 });

  return new Response(body, {
    headers: {
      "content-type": "application/octet-stream",
      "content-disposition": contentDisposition(meta.name),
      "content-length": String(meta.size),
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
    },
  });
}

// ── notifications ────────────────────────────────────────────────────────────
function formatBytes(n) {
  if (n < 1024) return `${n} B`;
  const units = ["KB", "MB", "GB", "TB"];
  let v = n / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return `${v.toFixed(v < 10 ? 1 : 0)} ${units[i]}`;
}

const MAX_NOTIFICATIONS = 4;

// The push has no payload: look at the inbox and announce what's new. Chrome requires a notification for
// every push unless the app is on screen, so something is always shown otherwise.
async function onPush() {
  const windows = await self.clients.matchAll({ type: "window", includeUncontrolled: true });
  const onScreen = windows.find((c) => c.visibilityState === "visible");
  if (onScreen) {
    onScreen.postMessage({ type: "refresh" });
    return;
  }
  const pair = await kvGet("pair");
  let shown = 0;
  if (pair) {
    try {
      const res = await fetch(`/api/p/${pair.pairId}/inbox?for=phone`, {
        headers: { authorization: `Bearer ${pair.authToken}` }, cache: "no-store",
      });
      const items = res.ok ? (await res.json()).items : [];
      for (const item of Array.isArray(items) ? items : []) {
        if (!item || typeof item.id !== "string" || !MSG_ID.test(item.id) || typeof item.meta !== "string") continue;
        if ((await self.registration.getNotifications({ tag: item.id })).length > 0) { shown++; continue; }
        let meta;
        try { meta = await decryptMeta(pair.encKey, item.meta, "phone"); } catch { continue; }
        if (await isReplay(meta)) { await discardReplay(pair, item.id, meta); continue; }
        if (shown >= MAX_NOTIFICATIONS) break;
        const isText = meta.kind === "text";
        await self.registration.showNotification(isText ? "Text from your PC" : "From your PC", {
          body: isText ? "Tap to open it in Island." : `${safeName(meta.name)} · ${formatBytes(meta.size)}`,
          tag: item.id,
          icon: "/icons/icon-192.png",
          vibrate: [60, 40, 60],
          data: { id: item.id, np: meta.noncePrefix, t: meta.t },
          actions: [{ action: isText ? "open" : "save", title: isText ? "Open" : "Save" }, { action: "decline", title: "Decline" }],
        });
        shown++;
      }
    } catch {
      // fall through to the generic notification
    }
  }
  let testUntil = 0;
  try { testUntil = Number(await kvGet("pushTest")) || 0; } catch { /* none */ }
  if (shown === 0 && testUntil > Date.now()) {
    try { await kvDelete("pushTest"); } catch { /* ignore */ }
    await self.registration.showNotification("Notifications work ✓", {
      body: "Files from your PC will pop up like this.",
      tag: "island-test",
      icon: "/icons/icon-192.png",
      vibrate: [60, 40, 60],
      data: {},
    });
    return;
  }
  if (shown === 0) {
    await self.registration.showNotification("Island", {
      body: pair ? "Your PC sent something. Tap to see it." : "Open Island to pair with your PC again.",
      tag: "island-generic",
      icon: "/icons/icon-192.png",
      data: {},
    });
  }
}

self.addEventListener("push", (event) => {
  event.waitUntil(onPush());
});

// Tapping the notification (or its Save / Open button) opens Island and saves or opens that item.
self.addEventListener("notificationclick", (event) => {
  event.notification.close();
  const data = event.notification.data || {};
  const id = data.id;
  const valid = typeof id === "string" && MSG_ID.test(id);
  if (event.action === "decline") {
    // Rejected: delete it from the relay without downloading anything, and remember it as handled.
    event.waitUntil((async () => {
      const pair = await kvGet("pair");
      if (!pair || !valid) return;
      if (typeof data.np === "string") { try { await seenAdd(data.np, data.t); } catch { /* best effort */ } }
      try {
        await fetch(`/api/p/${pair.pairId}/file/${id}`, { method: "DELETE", headers: { authorization: `Bearer ${pair.authToken}` } });
      } catch { /* the relay expires it anyway */ }
      for (const c of await self.clients.matchAll({ type: "window", includeUncontrolled: true })) c.postMessage({ type: "refresh" });
    })());
    return;
  }
  event.waitUntil((async () => {
    const windows = await self.clients.matchAll({ type: "window", includeUncontrolled: true });
    const existing = windows.find((c) => new URL(c.url).origin === self.location.origin);
    if (existing) {
      await existing.focus();
      if (valid) existing.postMessage({ type: "open", id });
      return;
    }
    await self.clients.openWindow(valid ? `/?open=${id}` : "/");
  })());
});

self.addEventListener("fetch", (event) => {
  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin) return;

  if (url.pathname === "/share" && event.request.method === "POST") {
    event.respondWith(handleShare(event.request));
    return;
  }
  const dl = /^\/dl\/([0-9a-f-]{36})$/.exec(url.pathname);
  if (dl && event.request.method === "GET") {
    event.respondWith(streamDownload(dl[1]));
    return;
  }
  if (event.request.method !== "GET" || url.pathname.startsWith("/api/")) return;

  // Network first so updates land immediately; the cache only covers being offline.
  event.respondWith((async () => {
    try {
      const fresh = await fetch(event.request);
      if (fresh.ok && SHELL.includes(url.pathname)) {
        const cache = await caches.open(CACHE);
        cache.put(event.request, fresh.clone());
      }
      return fresh;
    } catch {
      const cached = await caches.match(event.request);
      if (cached) return cached;
      if (event.request.mode === "navigate") return (await caches.match("/")) || Response.error();
      return Response.error();
    }
  })());
});
