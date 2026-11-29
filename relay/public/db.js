// Tiny IndexedDB wrapper shared by the page and the service worker.
//   kv:     "pair" -> { pairId, authToken, encKey (non-extractable CryptoKey), pairedAt }
//   outbox: id -> { id, created, files: File[], text?, title? }   (shares waiting to be sent)
//   seen:   noncePrefix -> { noncePrefix, t: max(seen at, meta.t) }   (saved or discarded messages; kept 48 h past t)

const DB_NAME = "island";
const DB_VERSION = 2;
export const SEEN_TTL_MS = 48 * 3600 * 1000;

function open() {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains("kv")) db.createObjectStore("kv");
      if (!db.objectStoreNames.contains("outbox")) db.createObjectStore("outbox", { keyPath: "id" });
      if (!db.objectStoreNames.contains("seen")) {
        db.createObjectStore("seen", { keyPath: "noncePrefix" }).createIndex("t", "t");
      }
    };
    req.onsuccess = () => {
      // Let a newer page or worker upgrade the database instead of being blocked by us.
      req.result.onversionchange = () => req.result.close();
      resolve(req.result);
    };
    req.onerror = () => reject(req.error);
  });
}

async function run(store, mode, fn) {
  const db = await open();
  try {
    return await new Promise((resolve, reject) => {
      const tx = db.transaction(store, mode);
      const result = fn(tx.objectStore(store));
      tx.oncomplete = () => resolve(result && "result" in result ? result.result : undefined);
      tx.onerror = () => reject(tx.error);
      tx.onabort = () => reject(tx.error);
    });
  } finally {
    db.close();
  }
}

export const kvGet = (key) => run("kv", "readonly", (s) => s.get(key));
export const kvSet = (key, value) => run("kv", "readwrite", (s) => s.put(value, key));
export const kvDelete = (key) => run("kv", "readwrite", (s) => s.delete(key));

export const outboxAdd = (item) => run("outbox", "readwrite", (s) => s.put(item));
export const outboxAll = () => run("outbox", "readonly", (s) => s.getAll());
export const outboxDelete = (id) => run("outbox", "readwrite", (s) => s.delete(id));

// Replay protection (PROTOCOL.md): remembers a message's noncePrefix until SEEN_TTL_MS after the later of
// when we saw it and its meta `t` (a `t` up to 6 h ahead isn't stale yet, so its entry must outlive that).
// Entries store that later time as `t`; older ones are pruned.
export async function seenHas(noncePrefix, now = Date.now()) {
  const hit = await run("seen", "readonly", (s) => s.get(String(noncePrefix)));
  return !!hit && hit.t >= now - SEEN_TTL_MS;
}
export const seenAdd = (noncePrefix, metaT, now = Date.now()) => run("seen", "readwrite", (s) => {
  s.put({ noncePrefix: String(noncePrefix), t: Math.max(now, Number.isSafeInteger(metaT) ? metaT : 0) });
  const old = s.index("t").openCursor(IDBKeyRange.upperBound(now - SEEN_TTL_MS, true));
  old.onsuccess = () => {
    const cursor = old.result;
    if (cursor) { cursor.delete(); cursor.continue(); }
  };
});
export const seenAll = () => run("seen", "readonly", (s) => s.getAll());
