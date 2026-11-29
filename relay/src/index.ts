// Island Drop relay (protocol v2, see ../../PROTOCOL.md).
//
// No R2: each pair's Durable Object stores the encrypted parts in its own SQLite database and
// hands them to the receiver as they arrive (pass-through). Parts are deleted once acknowledged,
// and uploads wait while more than BUFFER_BYTES are held, so a file of any size streams through
// a bounded buffer while both devices are online. Everything stored is ciphertext.

import { DurableObject } from "cloudflare:workers";

export interface Env {
  PAIRS: DurableObjectNamespace<PairDO>;
  ASSETS: Fetcher;
  MAX_BYTES: string;
  BUFFER_BYTES: string;
  PUSH_TEST_ORIGIN?: string;                   // local tests only: an extra allowed push endpoint origin
}

type Role = "pc" | "phone";

const PAIR_RE = /^[A-Za-z0-9_-]{22}$/;
const TOKEN_RE = /^[A-Za-z0-9_-]{43}$/;
const HASH_RE = /^[0-9a-f]{64}$/;
const MSG_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const META_RE = /^[A-Za-z0-9_-]{40,4096}$/;

const CHUNK = 8 * 1024 * 1024;
const TAG = 16;
const BLOCK = CHUNK + TAG;                   // every part except the last is exactly this long
const ROW = 2 * 1024 * 1024 - 4096;          // SQLite rows in Durable Objects are capped at 2 MB
const HOLD_MS = 25_000;                      // long-poll / backpressure wait per request
const STALL_MS = 10 * 60_000;                // no upload for this long = sender gave up
const INCOMPLETE_TTL_MS = 60 * 60_000;       // unfinished uploads are deleted after this much silence
const RETENTION_MS = 24 * 60 * 60_000;       // finished messages nobody picked up
const ALARM_EVERY_MS = 30 * 60_000;
const MAX_MESSAGES = 64;
const ACTIVE_WRITE_MS = 30_000;              // how often `active` is persisted while uploading
const MAX_JSON = 16 * 1024;                  // JSON request bodies (register, send) are tiny
const PUSH_TTL_SEC = 24 * 3600;              // matches RETENTION_MS: a notification for a gone file is useless
const SIGNAL_RE = /^[A-Za-z0-9_-]{40,2800}$/; // an encrypted signal (≤ 2 KB of ciphertext), b64url
const MAX_SIGNAL_FRAME = 4096;
const SIGNALS_PER_MINUTE = 120;              // per pair, both directions together

// Web Push services the phone's browser may hand us. Anything else is refused, so the relay can't be
// used to make requests to arbitrary hosts.
const PUSH_HOSTS = [
  /^fcm\.googleapis\.com$/, /^android\.googleapis\.com$/,       // Chrome, Edge on Android
  /^updates\.push\.services\.mozilla\.com$/,                     // Firefox
  /^[a-z0-9-]+\.notify\.windows\.com$/,                          // Edge on Windows
  /^web\.push\.apple\.com$/,                                     // Safari
];
const TEST_ORIGIN_RE = /^http:\/\/(127\.0\.0\.1|localhost|\[::1\]):[0-9]{1,5}$/;

function b64u(bytes: ArrayBuffer | Uint8Array): string {
  const u8 = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let s = "";
  for (const b of u8) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function pushEndpointAllowed(value: unknown, env: Env): value is string {
  if (typeof value !== "string" || value.length > 2048) return false;
  let u: URL;
  try {
    u = new URL(value);
  } catch {
    return false;
  }
  if (u.username || u.password) return false;
  // The test origin is honoured only for a loopback http origin, so setting the var by mistake on a
  // deployed relay can't open it to arbitrary hosts.
  if (env.PUSH_TEST_ORIGIN && TEST_ORIGIN_RE.test(env.PUSH_TEST_ORIGIN) && u.origin === env.PUSH_TEST_ORIGIN) return true;
  return u.protocol === "https:" && u.port === "" && PUSH_HOSTS.some((re) => re.test(u.hostname));
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json", "cache-control": "no-store", "x-content-type-options": "nosniff" },
  });
}

// The PWA's pages (index.html, also served for /p, /share and any unknown path): no third-party code,
// no framing at all (the app refuses to run framed anyway), no referrer. Matches the meta CSP in index.html.
function withPageHeaders(res: Response, url: URL): Response {
  const out = new Response(res.body, res);
  const ws = `${url.protocol === "https:" ? "wss:" : "ws:"}//${url.host}`;
  out.headers.set("content-security-policy",
    "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob: data:; " +
    `connect-src 'self' ${ws}; worker-src 'self'; frame-src 'self'; manifest-src 'self'; object-src 'none'; ` +
    "base-uri 'none'; form-action 'self'; frame-ancestors 'none'");
  out.headers.set("x-content-type-options", "nosniff");
  out.headers.set("x-frame-options", "DENY");
  out.headers.set("referrer-policy", "no-referrer");
  return out;
}

function fail(status: number, error: string): Response {
  return json({ error }, status);
}

function asRole(value: string | null): Role | null {
  return value === "pc" || value === "phone" ? value : null;
}

function partCount(size: number): number {
  return Math.max(1, Math.ceil(size / BLOCK));
}

function partLength(size: number, n: number): number {
  const parts = partCount(size);
  return n < parts ? BLOCK : size - (parts - 1) * BLOCK;
}

async function sha256Hex(text: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function timingSafeEqualHex(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

// Token from "Authorization: Bearer x", or from the WebSocket subprotocol list "island.v1, x".
function readToken(req: Request): { token: string; viaProtocol: boolean } | null {
  const auth = req.headers.get("authorization");
  if (auth && auth.startsWith("Bearer ")) return { token: auth.slice(7).trim(), viaProtocol: false };
  const protocols = (req.headers.get("sec-websocket-protocol") ?? "").split(",").map((s) => s.trim());
  if (protocols.includes("island.v1")) {
    const token = protocols.find((p) => p !== "island.v1" && p.length > 0);
    if (token) return { token, viaProtocol: true };
  }
  return null;
}

// Parses a JSON body of at most MAX_JSON bytes (anything bigger is refused without buffering it).
async function readJson<T>(req: Request): Promise<T | null> {
  try {
    if (!req.body || Number(req.headers.get("content-length") ?? 0) > MAX_JSON) return null;
    const reader = req.body.getReader();
    const chunks: Uint8Array[] = [];
    let total = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_JSON) {
        await reader.cancel().catch(() => {});
        return null;
      }
      chunks.push(value);
    }
    const bytes = new Uint8Array(total);
    let off = 0;
    for (const c of chunks) {
      bytes.set(c, off);
      off += c.byteLength;
    }
    return JSON.parse(new TextDecoder().decode(bytes)) as T;
  } catch {
    return null;
  }
}

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    const url = new URL(req.url);
    const path = url.pathname;

    // The service worker normally intercepts the share target. If it is not installed yet,
    // the POST lands here: send the user to the app, which explains what to do.
    if (path === "/share") {
      if (req.method === "POST") return Response.redirect(new URL("/?share=nosw", url).toString(), 303);
      return withPageHeaders(await env.ASSETS.fetch(req), url);
    }

    if (path === "/api/register") {
      if (req.method !== "POST") return fail(405, "method");
      const body = await readJson<{ pairId?: string; authHash?: string }>(req);
      if (!body || typeof body.pairId !== "string" || !PAIR_RE.test(body.pairId) ||
          typeof body.authHash !== "string" || !HASH_RE.test(body.authHash)) {
        return fail(400, "bad register body");
      }
      const ok = await env.PAIRS.get(env.PAIRS.idFromName(body.pairId)).register(body.authHash);
      return ok ? json({ ok: true }) : fail(409, "pair already registered with a different key");
    }

    // Pages routed here by `run_worker_first` (see wrangler.jsonc) get the security headers.
    if (path !== "/api" && !path.startsWith("/api/")) return withPageHeaders(await env.ASSETS.fetch(req), url);

    const m = /^\/api\/p\/([^/]+)(?:\/.*)?$/.exec(path);
    if (!m) return fail(404, "not found");
    if (!PAIR_RE.test(m[1])) return fail(400, "bad pair id");
    // Everything for a pair is handled by its Durable Object; bodies stream straight through.
    return env.PAIRS.get(env.PAIRS.idFromName(m[1])).fetch(req);
  },
} satisfies ExportedHandler<Env>;

interface MessageRow {
  id: string;
  target: Role;
  meta: string;
  size: number;
  parts: number;
  created: number;
  active: number;
  acked: number;
}

export class PairDO extends DurableObject<Env> {
  private sql: SqlStorage;
  private waiters = new Map<string, Set<() => void>>();
  private stored = -1;                         // bytes held in `chunks`, loaded lazily
  private activeWritten = new Map<string, number>();
  private signalTimes: number[] = [];          // when recent signals were forwarded (rate limit, memory only)
  // Tables exist only once the pair registered. Requests for unknown pair ids (anyone can send those)
  // must not write anything, or each one would leave a stored Durable Object behind.
  private ready = false;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    if (this.sql.exec("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'auth'").toArray().length > 0) {
      this.schema();
    }
    // Keepalives are answered without waking the object.
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  private schema(): void {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS auth (id INTEGER PRIMARY KEY CHECK (id = 1), hash TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS messages (
        id TEXT PRIMARY KEY, target TEXT NOT NULL, meta TEXT NOT NULL, size INTEGER NOT NULL,
        parts INTEGER NOT NULL, created INTEGER NOT NULL, active INTEGER NOT NULL, acked INTEGER NOT NULL DEFAULT 0);
      CREATE TABLE IF NOT EXISTS chunks (
        msg TEXT NOT NULL, n INTEGER NOT NULL, seq INTEGER NOT NULL, data BLOB NOT NULL,
        PRIMARY KEY (msg, n, seq)) WITHOUT ROWID;
      CREATE TABLE IF NOT EXISTS push (
        id INTEGER PRIMARY KEY CHECK (id = 1), jwk TEXT NOT NULL, pub TEXT NOT NULL, endpoint TEXT);
    `);
    this.ready = true;
  }

  // ── RPC from the Worker ────────────────────────────────────────────────────
  register(authHash: string): boolean {
    if (!this.ready) this.schema();
    const row = this.sql.exec<{ hash: string }>("SELECT hash FROM auth WHERE id = 1").toArray()[0];
    if (!row) {
      this.sql.exec("INSERT INTO auth (id, hash) VALUES (1, ?)", authHash);
      return true;
    }
    return timingSafeEqualHex(row.hash, authHash);
  }

  // ── helpers ────────────────────────────────────────────────────────────────
  private async verify(token: string): Promise<boolean> {
    if (!this.ready) return false;
    const row = this.sql.exec<{ hash: string }>("SELECT hash FROM auth WHERE id = 1").toArray()[0];
    return !!row && timingSafeEqualHex(row.hash, await sha256Hex(token));
  }

  private message(id: string): MessageRow | null {
    if (!this.ready) return null;                // unpaired while this request was waiting
    const row = this.sql.exec<Record<string, SqlStorageValue>>("SELECT * FROM messages WHERE id = ?", id).toArray()[0];
    return row ? (row as unknown as MessageRow) : null;
  }

  private storedBytes(): number {
    if (this.stored < 0) {
      this.stored = this.sql.exec<{ b: number | null }>("SELECT SUM(length(data)) AS b FROM chunks").one().b ?? 0;
    }
    return this.stored;
  }

  private hasPart(id: string, n: number): boolean {
    return this.sql.exec("SELECT 1 FROM chunks WHERE msg = ? AND n = ? AND seq = 0", id, n).toArray().length > 0;
  }

  private received(m: MessageRow): number {
    const held = this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM chunks WHERE msg = ? AND seq = 0 AND n > ?",
      m.id, m.acked).one().c;
    return m.acked + held;
  }

  private dropChunks(where: string, ...args: SqlStorageValue[]): void {
    const freed = this.sql.exec<{ b: number | null }>(`SELECT SUM(length(data)) AS b FROM chunks WHERE ${where}`, ...args)
      .one().b ?? 0;
    if (freed > 0) {
      this.sql.exec(`DELETE FROM chunks WHERE ${where}`, ...args);
      if (this.stored >= 0) this.stored = Math.max(0, this.stored - freed);
      this.notify("space");
    }
  }

  private deleteMessage(id: string): void {
    this.dropChunks("msg = ?", id);
    this.sql.exec("DELETE FROM messages WHERE id = ?", id);
    this.activeWritten.delete(id);
    for (const key of [...this.waiters.keys()]) if (key.startsWith(id + ":")) this.notify(key);
    this.notify("space");
  }

  // Waits for notify(key), up to `ms`. Resolves true if notified.
  private wait(key: string, ms: number): Promise<boolean> {
    return new Promise((resolve) => {
      let set = this.waiters.get(key);
      if (!set) {
        set = new Set();
        this.waiters.set(key, set);
      }
      const bucket = set;
      const done = (notified: boolean) => {
        clearTimeout(timer);
        bucket.delete(wake);
        if (bucket.size === 0 && this.waiters.get(key) === bucket) this.waiters.delete(key);
        resolve(notified);
      };
      const wake = () => done(true);
      const timer = setTimeout(() => done(false), ms);
      bucket.add(wake);
    });
  }

  private notify(key: string): void {
    const set = this.waiters.get(key);
    if (set) for (const wake of [...set]) wake();
  }

  private push(role: Role, payload: unknown): void {
    const text = JSON.stringify(payload);
    for (const ws of this.ctx.getWebSockets(role)) {
      try {
        ws.send(text);
      } catch {
        // socket is closing
      }
    }
  }

  private async ensureAlarm(): Promise<void> {
    if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(Date.now() + ALARM_EVERY_MS);
  }

  private bufferCap(): number {
    return Math.max(2 * BLOCK, Number(this.env.BUFFER_BYTES) || 1024 * 1024 * 1024);
  }

  // ── HTTP ───────────────────────────────────────────────────────────────────
  async fetch(req: Request): Promise<Response> {
    const url = new URL(req.url);
    const rest = url.pathname.split("/").filter((s) => s.length > 0).slice(3);  // after api/p/:id
    const action = rest[0] ?? "";
    const msgId = rest[1] ?? "";
    if (rest.length > 2 || (msgId && !MSG_RE.test(msgId))) return fail(404, "not found");

    const auth = readToken(req);
    if (!auth || !TOKEN_RE.test(auth.token) || !(await this.verify(auth.token))) return fail(401, "unauthorized");

    switch (`${req.method} ${action}`) {
      case "POST send": return this.send(req, url);
      case "PUT part": return this.putPart(req, url, msgId);
      case "GET part": return this.getPart(url, msgId);
      case "GET inbox": {
        const role = asRole(url.searchParams.get("for"));
        if (!role) return fail(400, "bad role");
        const rows = this.sql.exec<Record<string, SqlStorageValue>>(
          "SELECT * FROM messages WHERE target = ? ORDER BY created", role).toArray() as unknown as MessageRow[];
        return json({
          items: rows.map((r) => ({
            id: r.id, meta: r.meta, size: r.size, created: r.created, parts: r.parts, received: this.received(r),
          })),
        });
      }
      case "DELETE file": {
        if (!msgId) return fail(404, "not found");
        this.deleteMessage(msgId);
        return json({ ok: true });
      }
      case "GET push": {
        const pub = await this.pushKey();
        const row = this.sql.exec<{ endpoint: string | null }>("SELECT endpoint FROM push WHERE id = 1").one();
        return json({ key: pub, subscribed: !!row.endpoint });
      }
      case "PUT push": {
        const body = await readJson<{ endpoint?: unknown }>(req);
        if (!body || (body.endpoint !== null && !pushEndpointAllowed(body.endpoint, this.env))) {
          return fail(400, "bad push endpoint");
        }
        await this.pushKey();
        this.sql.exec("UPDATE push SET endpoint = ? WHERE id = 1", body.endpoint ?? null);
        return json({ ok: true });
      }
      case "POST push": {
        // Test notification from the phone's settings: after `delay` s (so the user can leave the app),
        // push once and report what the push service answered.
        const delay = Math.min(10, Math.max(0, Math.floor(Number(url.searchParams.get("delay")) || 0)));
        const row = this.sql.exec<{ endpoint: string | null }>("SELECT endpoint FROM push WHERE id = 1").toArray()[0];
        if (!row || !row.endpoint) return fail(409, "not subscribed");
        if (delay) await new Promise((r) => setTimeout(r, delay * 1000));
        return json({ status: await this.webPush(url.origin) });
      }
      case "POST hello":
        this.push("pc", { type: "paired" });
        return json({ ok: true });
      case "DELETE ": {
        // Drop the whole database (and the cleanup alarm) so nothing of the pair stays stored.
        this.ready = false;
        this.stored = 0;
        this.activeWritten.clear();
        await this.ctx.storage.deleteAlarm();
        await this.ctx.storage.deleteAll();
        this.ready = false;                      // in case a register() slipped in before the wipe
        for (const key of [...this.waiters.keys()]) this.notify(key);
        for (const ws of this.ctx.getWebSockets()) {
          try {
            ws.close(4001, "unpaired");
          } catch {
            // ignore
          }
        }
        return json({ ok: true });
      }
      case "GET ws": {
        const role = asRole(url.searchParams.get("for"));
        if (!role) return fail(400, "bad role");
        if (req.headers.get("upgrade")?.toLowerCase() !== "websocket") return fail(426, "websocket expected");
        const pair = new WebSocketPair();
        const [client, server] = Object.values(pair);
        this.ctx.acceptWebSocket(server, [role]);
        const headers = new Headers();
        if (auth.viaProtocol) headers.set("sec-websocket-protocol", "island.v1");
        return new Response(null, { status: 101, webSocket: client, headers });
      }
    }
    return fail(404, "not found");
  }

  private async send(req: Request, url: URL): Promise<Response> {
    const to = asRole(url.searchParams.get("to"));
    if (!to) return fail(400, "bad target");
    const body = await readJson<{ meta?: string; size?: number }>(req);
    const maxBytes = Number(this.env.MAX_BYTES) || 200 * 1024 ** 3;
    if (!body || typeof body.meta !== "string" || !META_RE.test(body.meta) ||
        typeof body.size !== "number" || !Number.isSafeInteger(body.size) || body.size < TAG) {
      return fail(400, "bad send body");
    }
    if (body.size > maxBytes) return fail(413, "too large");
    if (this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM messages").one().c >= MAX_MESSAGES) {
      return fail(429, "too many waiting messages");
    }
    const id = crypto.randomUUID();
    const now = Date.now();
    this.sql.exec("INSERT INTO messages (id, target, meta, size, parts, created, active) VALUES (?, ?, ?, ?, ?, ?, ?)",
      id, to, body.meta, body.size, partCount(body.size), now, now);
    this.activeWritten.set(id, now);
    await this.ensureAlarm();
    this.push(to, { type: "new", id });
    if (to === "phone") this.ctx.waitUntil(this.webPush(url.origin));
    return json({ msgId: id });
  }

  // Reads (and discards) the request body before answering, so a client still uploading gets a clean
  // status code instead of a connection reset.
  private async drained(req: Request, res: Response): Promise<Response> {
    try {
      if (!req.bodyUsed) await req.arrayBuffer();
    } catch {
      // client went away
    }
    return res;
  }

  private async putPart(req: Request, url: URL, id: string): Promise<Response> {
    return this.drained(req, await this.putPartInner(req, url, id));
  }

  private async putPartInner(req: Request, url: URL, id: string): Promise<Response> {
    let m = id ? this.message(id) : null;
    if (!m) return fail(404, "unknown message");
    const n = Number(url.searchParams.get("n"));
    if (!Number.isInteger(n) || n < 1 || n > m.parts) return fail(400, "bad part number");
    const len = partLength(m.size, n);
    if (Number(req.headers.get("content-length")) !== len) return fail(400, `part ${n} must be ${len} bytes`);
    if (n <= m.acked || this.hasPart(id, n)) return json({ ok: true, duplicate: true });

    // Backpressure: wait (bounded) for the receiver to free room.
    const deadline = Date.now() + HOLD_MS;
    while (this.storedBytes() + len > this.bufferCap()) {
      const left = deadline - Date.now();
      if (left <= 0 || !(await this.wait("space", left))) {
        if (this.storedBytes() + len > this.bufferCap()) return fail(429, "buffer full, retry");
      }
      m = this.message(id);
      if (!m) return fail(404, "message deleted");
    }

    const body = new Uint8Array(await req.arrayBuffer());
    if (body.byteLength !== len) return fail(400, "short part");
    m = this.message(id);
    if (!m) return fail(404, "message deleted");
    if (n <= m.acked || this.hasPart(id, n)) return json({ ok: true, duplicate: true });

    this.ctx.storage.transactionSync(() => {
      for (let off = 0, seq = 0; off < len || seq === 0; off += ROW, seq++) {
        this.sql.exec("INSERT INTO chunks (msg, n, seq, data) VALUES (?, ?, ?, ?)",
          id, n, seq, body.subarray(off, Math.min(len, off + ROW)).slice().buffer);
        if (len === 0) break;
      }
    });
    this.stored = this.storedBytes() + len;

    const now = Date.now();
    if (now - (this.activeWritten.get(id) ?? 0) > ACTIVE_WRITE_MS) {
      this.sql.exec("UPDATE messages SET active = ? WHERE id = ?", now, id);
      this.activeWritten.set(id, now);
    }
    this.notify(`${id}:${n}`);
    return json({ ok: true });
  }

  private async getPart(url: URL, id: string): Promise<Response> {
    let m = id ? this.message(id) : null;
    if (!m) return fail(404, "unknown message");
    const n = Number(url.searchParams.get("n"));
    if (!Number.isInteger(n) || n < 1 || n > m.parts) return fail(400, "bad part number");

    const ack = Number(url.searchParams.get("ack") ?? 0);
    if (Number.isInteger(ack) && ack > m.acked && ack < n) {
      this.dropChunks("msg = ? AND n <= ?", id, ack);
      this.sql.exec("UPDATE messages SET acked = ? WHERE id = ?", ack, id);
      m.acked = ack;
    }
    if (n <= m.acked) return fail(410, "already acknowledged");

    // A receiver asking for part n that hasn't arrived is done with everything before it. Free that
    // now: the sender may be blocked on a full buffer waiting for exactly this.
    if (!this.hasPart(id, n) && n - 1 > m.acked) {
      this.dropChunks("msg = ? AND n < ?", id, n);
      this.sql.exec("UPDATE messages SET acked = ? WHERE id = ?", n - 1, id);
      m.acked = n - 1;
    }

    if (!this.hasPart(id, n) && url.searchParams.get("wait") === "1") {
      await this.wait(`${id}:${n}`, HOLD_MS);
      m = this.message(id);
      if (!m) return fail(404, "message deleted");
    }

    const rows = this.sql.exec<{ data: ArrayBuffer }>(
      "SELECT data FROM chunks WHERE msg = ? AND n = ? ORDER BY seq", id, n).toArray();
    if (rows.length === 0) {
      const lastActive = Math.max(m.active, this.activeWritten.get(id) ?? 0);
      if (Date.now() - lastActive > STALL_MS) return fail(410, "sender stopped");
      return new Response(null, { status: 204, headers: { "cache-control": "no-store" } });
    }
    const len = rows.reduce((a, r) => a + r.data.byteLength, 0);
    const out = new Uint8Array(len);
    let off = 0;
    for (const r of rows) {
      out.set(new Uint8Array(r.data), off);
      off += r.data.byteLength;
    }
    return new Response(out, {
      headers: { "content-type": "application/octet-stream", "content-length": String(len), "cache-control": "no-store" },
    });
  }

  // ── Web Push (phone notifications) ──────────────────────────────────────────
  // Each pair has its own VAPID key, made on first use. The push carries no payload: the phone's service
  // worker fetches its inbox and decrypts the names itself, so the push service learns nothing either.
  private async pushKey(): Promise<string> {
    const have = this.sql.exec<{ pub: string }>("SELECT pub FROM push WHERE id = 1").toArray()[0];
    if (have) return have.pub;
    const pairKeys = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true,
      ["sign", "verify"]) as CryptoKeyPair;
    const jwk = await crypto.subtle.exportKey("jwk", pairKeys.privateKey);
    const raw = await crypto.subtle.exportKey("raw", pairKeys.publicKey) as ArrayBuffer;
    this.sql.exec("INSERT OR IGNORE INTO push (id, jwk, pub, endpoint) VALUES (1, ?, ?, NULL)",
      JSON.stringify(jwk), b64u(raw));
    return this.sql.exec<{ pub: string }>("SELECT pub FROM push WHERE id = 1").one().pub;
  }

  // Returns the push service's HTTP status (0 = not sent / network error).
  private async webPush(origin: string): Promise<number> {
    if (!this.ready) return 0;
    const row = this.sql.exec<{ jwk: string; pub: string; endpoint: string | null }>(
      "SELECT jwk, pub, endpoint FROM push WHERE id = 1").toArray()[0];
    if (!row || !row.endpoint || !pushEndpointAllowed(row.endpoint, this.env)) return 0;
    try {
      const endpoint = new URL(row.endpoint);
      const enc = new TextEncoder();
      const now = Math.floor(Date.now() / 1000);
      const head = b64u(enc.encode(JSON.stringify({ typ: "JWT", alg: "ES256" })));
      const claims = b64u(enc.encode(JSON.stringify({ aud: endpoint.origin, exp: now + 12 * 3600, sub: origin })));
      const key = await crypto.subtle.importKey("jwk", JSON.parse(row.jwk), { name: "ECDSA", namedCurve: "P-256" },
        false, ["sign"]);
      const sig = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, key, enc.encode(`${head}.${claims}`));
      const res = await fetch(row.endpoint, {
        method: "POST",
        headers: {
          authorization: `vapid t=${head}.${claims}.${b64u(sig)}, k=${row.pub}`,
          ttl: String(PUSH_TTL_SEC),
          urgency: "high",
        },
        body: new Uint8Array(0),
        // Never follow a redirect: the allowlist checked only this URL, and a 3xx (from any path on an
        // allowed host) must not turn the relay into a POST proxy to wherever it points.
        redirect: "manual",
      });
      await res.body?.cancel();
      // The subscription is gone (app uninstalled, notifications revoked): stop sending.
      if ((res.status === 404 || res.status === 410) && this.ready) {
        this.sql.exec("UPDATE push SET endpoint = NULL WHERE id = 1 AND endpoint = ?", row.endpoint);
      }
      if (res.status >= 300) console.log(`push service answered ${res.status} (${endpoint.host})`);
      return res.status;
    } catch {
      // best effort: the phone still sees the file next time it opens Island
      return 0;
    }
  }

  // Signals (PROTOCOL.md "Signals"): tiny encrypted messages such as the phone's battery level or "ring my
  // phone", forwarded to the other role's sockets and never stored. "ping" never gets here (auto-response).
  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): void {
    if (!this.ready || typeof message !== "string" || message.length > MAX_SIGNAL_FRAME) return;
    let msg: { type?: unknown; to?: unknown; data?: unknown };
    try {
      msg = JSON.parse(message);
    } catch {
      return;
    }
    if (!msg || typeof msg !== "object" || msg.type !== "signal") return;
    const from = asRole(this.ctx.getTags(ws)[0] ?? null);
    const to = asRole(typeof msg.to === "string" ? msg.to : null);
    if (!from || !to || to === from || typeof msg.data !== "string" || !SIGNAL_RE.test(msg.data)) return;
    const now = Date.now();
    this.signalTimes = this.signalTimes.filter((t) => now - t < 60_000);
    if (this.signalTimes.length >= SIGNALS_PER_MINUTE) return;   // a looping client must not flood the other side
    this.signalTimes.push(now);
    this.push(to, { type: "signal", data: msg.data });
    try {
      ws.send(JSON.stringify({ type: "signal-sent", delivered: this.ctx.getWebSockets(to).length }));
    } catch {
      // sender's socket is closing
    }
  }

  webSocketClose(ws: WebSocket, code: number, reason: string): void {
    try {
      ws.close(code === 1005 ? 1000 : code, reason);
    } catch {
      // already closed
    }
  }

  async alarm(): Promise<void> {
    if (!this.ready) return;
    const now = Date.now();
    const rows = this.sql.exec<Record<string, SqlStorageValue>>("SELECT * FROM messages").toArray() as unknown as MessageRow[];
    for (const m of rows) {
      const complete = this.received(m) >= m.parts;
      const lastActive = Math.max(m.active, this.activeWritten.get(m.id) ?? 0);
      if ((complete && now - m.created > RETENTION_MS) || (!complete && now - lastActive > INCOMPLETE_TTL_MS) ||
          now - m.created > 2 * RETENTION_MS) {
        this.deleteMessage(m.id);
      }
    }
    if (this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM messages").one().c > 0) {
      await this.ctx.storage.setAlarm(now + ALARM_EVERY_MS);
    }
  }
}
