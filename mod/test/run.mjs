// Tests the mod's Island Drop core (C++) against the phone-side crypto (relay/public/crypto.js)
// and against a running relay (`npx wrangler dev` in relay/, default http://127.0.0.1:8787).
//   cd mod/test && npm install && node run.mjs
import { execFileSync, spawn } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { createServer } from "node:http";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import jsQR from "jsqr";
import {
  CHUNK, blockCount, cipherSize, decryptBlock, decryptMeta, derivePair, encryptBlock, encryptMeta,
  newMeta, newPairing, unb64u, b64u, encryptSignal, decryptSignal,
} from "../../relay/public/crypto.js";

const here = dirname(fileURLToPath(import.meta.url));
const BASE = (process.env.BASE || "http://127.0.0.1:8787").replace(/\/$/, "");
const compiler = "C:\\Program Files\\Windhawk\\Compiler";
let failures = 0;
const check = (cond, label) => {
  console.log(`  ${cond ? "ok  " : "FAIL"} ${label}`);
  if (!cond) failures++;
};

// 1. Extract the core block and build the harness.
const mod = readFileSync(join(here, "..", "dynamic-island-for-windows.wh.cpp"), "utf8");
const m = /\/\/ ==IslandDropCore begin==[\s\S]*?\/\/ ==IslandDropCore end==/.exec(mod);
if (!m) throw new Error("core block not found in the mod");
mkdirSync(join(here, "build"), { recursive: true });
writeFileSync(join(here, "build", "island_core.inc"), m[0]);
// A few glue functions from namespace IslandDrop, copied verbatim (each runs to the first "\n}\n").
const glueFns = ["std::wstring SanitizeName(std::wstring name) {", "void MarkFromInternet(const std::wstring& path) {"];
writeFileSync(join(here, "build", "glue.inc"), glueFns.map((sig) => {
  const at = mod.indexOf(sig);
  if (at < 0) throw new Error(`${sig} not found in the mod`);
  const end = /\r?\n\}\r?\n/g;
  end.lastIndex = at;
  return mod.slice(at, end.exec(mod).index) + "\n}\n";
}).join("\n"));
const exe = join(here, "build", "core_test.exe");
console.log("building harness");
execFileSync(join(compiler, "bin", "clang++.exe"), [
  "-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-municode", "-static",
  "-DUNICODE", "-D_UNICODE", "-DWINVER=0x0A00", "-D_WIN32_WINNT=0x0A00", "-DNTDDI_VERSION=0x0A000008",
  "-Wall", "-Wextra", "-Wno-unused-function",
  join(here, "core_test.cpp"), "-o", exe, "-lwinhttp", "-lbcrypt",
], { stdio: "inherit", cwd: here });

const run = (...args) => execFileSync(exe, args, { encoding: "utf8" }).trim();
// Async variant: needed whenever this process also serves the requests (the mock relay).
const runAsync = (...args) => new Promise((resolve, reject) => {
  const p = spawn(exe, args);
  let out = "";
  p.stdout.on("data", (d) => { out += d; });
  p.on("error", reject);
  p.on("exit", () => resolve(out.trim()));
});

// 2. Crypto interop with the phone code.
console.log("crypto interop");
const pairing = newPairing();
const keys = await derivePair(pairing.secret);
const vec = Object.fromEntries(run("vectors", pairing.pairId, pairing.secret).split("\n").map((l) => l.trim().split(" ")));
check(vec.authToken === keys.authToken, "auth token matches the phone");
check(vec.authHash === keys.authHash, "auth hash matches the phone");
const cMeta = await decryptMeta(keys.encKey, vec.meta, "phone");
check(cMeta.name === 'café "photo".jpg' && cMeta.size === 5 && cMeta.mime === "image/jpeg", "phone decrypts PC metadata");
check(cMeta.v === 2 && !cMeta.stale && Math.abs(cMeta.t - Date.now()) < 60000, "PC metadata is v 2 with the current time");
const rejects = async (p) => { try { await p; return false; } catch { return true; } };
check(await rejects(decryptMeta(keys.encKey, vec.meta, "pc")), "PC metadata (to phone) doesn't decrypt as \"pc\"");
const pt = await decryptBlock(keys.encKey, unb64u(cMeta.noncePrefix), 0, true, unb64u(vec.block));
check(new TextDecoder().decode(pt) === "hello", "phone decrypts a PC block");
const jsMeta = newMeta({ kind: "text", name: "ünïcode ✓.txt", size: 3, mime: "text/plain" });
const outMeta = run("decrypt-meta", pairing.pairId, pairing.secret, await encryptMeta(keys.encKey, jsMeta, "pc"));
check(outMeta === `kind=text name=ünïcode ✓.txt mime=text/plain size=3 prefix=${jsMeta.noncePrefix} t=${jsMeta.t} stale=0`,
  "PC decrypts phone metadata");
const pcRejects = (text, ...now) => { try { run("decrypt-meta", pairing.pairId, pairing.secret, text, ...now); return false; } catch { return true; } };
check(pcRejects(vec.meta), "PC rejects its own phone-bound metadata bounced back");
check(pcRejects(await encryptMeta(keys.encKey, jsMeta, "phone")), "PC rejects metadata encrypted for \"phone\"");
check(pcRejects(await encryptMeta(keys.encKey, { ...jsMeta, v: 1 }, "pc")), "PC rejects v 1 metadata (v2 AAD)");
{
  // A v1 message exactly as the old apps sent it (AAD "island-meta-v1", no t).
  const { v, t, ...rest } = jsMeta;
  const iv = randomBytes(12);
  const ct = new Uint8Array(await globalThis.crypto.subtle.encrypt(
    { name: "AES-GCM", iv, additionalData: new TextEncoder().encode("island-meta-v1") }, keys.encKey,
    new TextEncoder().encode(JSON.stringify({ v: 1, ...rest }))));
  check(v === 2 && typeof t === "number" && pcRejects(b64u(Buffer.concat([iv, ct]))), "PC rejects old v 1 metadata (v1 AAD)");
}
check(pcRejects(await encryptMeta(keys.encKey, { ...jsMeta, t: undefined }, "pc")) &&
  pcRejects(await encryptMeta(keys.encKey, { ...jsMeta, t: 1.5 }, "pc")) &&
  pcRejects(await encryptMeta(keys.encKey, { ...jsMeta, t: String(jsMeta.t) }, "pc")) &&
  pcRejects(await encryptMeta(keys.encKey, { ...jsMeta, chunk: 1024 }, "pc")),
  "PC rejects metadata without an integer t or with another chunk size");
{
  const H = 3600 * 1000, T = 1795651200000;
  const fixed = await encryptMeta(keys.encKey, { ...jsMeta, t: T }, "pc");
  const staleAt = (now) => /stale=1$/.test(run("decrypt-meta", pairing.pairId, pairing.secret, fixed, String(now)));
  check(!staleAt(T + 47 * H) && staleAt(T + 49 * H) && !staleAt(T - 5 * H) && staleAt(T - 7 * H),
    "PC flags t older than 48 h or more than 6 h ahead as stale");
  const phoneStale = async (now) => (await decryptMeta(keys.encKey, await encryptMeta(keys.encKey, { ...jsMeta, t: T }, "phone"), "phone", now)).stale;
  check(!(await phoneStale(T + 47 * H)) && await phoneStale(T + 49 * H), "phone applies the same window");
}
const jsBlock = await encryptBlock(keys.encKey, unb64u(jsMeta.noncePrefix), 7, false, new TextEncoder().encode("abc"));
check(run("decrypt-block", pairing.pairId, pairing.secret, jsMeta.noncePrefix, "7", "0", b64u(jsBlock)) === b64u(new TextEncoder().encode("abc")),
  "PC decrypts a phone block");
let wrongAad = false;
try { run("decrypt-block", pairing.pairId, pairing.secret, jsMeta.noncePrefix, "7", "1", b64u(jsBlock)); } catch { wrongAad = true; }
check(wrongAad, "PC rejects a block with the wrong final flag");
{
  // Signals (PROTOCOL.md "Signals"): phone battery, ring my phone.
  const sig = run("signal-enc", pairing.pairId, pairing.secret, "ring-state", '"ringing":true', "phone");
  const back = await decryptSignal(keys.encKey, sig, "phone");
  check(back.kind === "ring-state" && back.ringing === true && back.v === 1 && Math.abs(back.t - Date.now()) < 60000,
    "phone decrypts a PC signal");
  check(await rejects(decryptSignal(keys.encKey, sig, "pc")), "a PC signal for the phone doesn't decrypt as \"pc\"");
  const fromPhone = await encryptSignal(keys.encKey, "status", { battery: 42, charging: true, name: "S25 Ultra ✓" }, "pc");
  check(run("signal-dec", pairing.pairId, pairing.secret, fromPhone) === "kind=status battery=42 charging=1 name=S25 Ultra ✓",
    "PC decrypts a phone signal");
  const sigRejects = (...a) => { try { run("signal-dec", pairing.pairId, pairing.secret, ...a); return false; } catch { return true; } };
  check(sigRejects(await encryptSignal(keys.encKey, "status", {}, "phone")), "PC rejects a signal meant for the phone");
  check(sigRejects(fromPhone, String(Date.now() + 3 * 60_000)) && sigRejects(fromPhone, String(Date.now() - 3 * 60_000)),
    "PC rejects a signal more than 2 min off its clock");
  check(!sigRejects(fromPhone, String(Date.now() + 60_000)), "...and accepts one a minute off");
  check(run("signal-dec", pairing.pairId, pairing.secret, fromPhone, String(Date.now()), fromPhone).split("\n")[1].trim() === "REPLAY",
    "PC drops a replayed signal");
  check(sigRejects(await encryptSignal(keys.encKey, "x".repeat(40), {}, "pc")), "PC rejects an overlong kind");
  const tampered = fromPhone.slice(0, 20) + (fromPhone[20] === "A" ? "B" : "A") + fromPhone.slice(21);
  check(sigRejects(tampered), "PC rejects a tampered signal");
  // Clipboard sync, built by the PC's own ClipboardSignalFields: padded so every clipboard signal is the same
  // length (the relay can't tell a short code from a paragraph), under the relay's 2,800-character limit, and
  // refused when the escaped text wouldn't fit.
  const clip = (t) => run("signal-clip", pairing.pairId, pairing.secret, t);
  const shortSig = clip("123456");
  let longText = "";
  while (Buffer.byteLength(longText + 'Grüße "quoted" · ') <= 1700) longText += 'Grüße "quoted" · ';
  const longSig = clip(longText);
  check(shortSig.length === longSig.length && longSig.length <= 2800,
    `a 6-character and a ${Buffer.byteLength(longText)}-byte clipboard signal are both ${longSig.length} characters`);
  const longBack = await decryptSignal(keys.encKey, longSig, "phone");
  check(longBack.kind === "clipboard" && longBack.text === longText && /^x+$/.test(longBack.p),
    "phone reads the synced text intact (quotes and non-ASCII included); the filler is only x");
  check((await decryptSignal(keys.encKey, shortSig, "phone")).text === "123456", "short text arrives intact");
  check(clip("\t".repeat(1500)) === "TOOLONG" && clip("a".repeat(1899)) === "TOOLONG",
    "text too long once escaped is not synced (1,500 tabs, 1,899 letters)");
  check(clip("a".repeat(1898)) !== "TOOLONG", "...the longest plain text that fits is 1,898 characters");
}

// 3. QR codes decode to the exact text.
console.log("qr");
const texts = [
  "https://island-drop.example.workers.dev/p#c9YuOKlguIwdgqWgevRQWg.Wxj9X5fitUyP4j5RtvkcqQYpr9gZ8PGhWUejmr1iwbw",
  "http://127.0.0.1:8787/p#AAAAAAAAAAAAAAAAAAAAAA.BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB",
  "short",
  "https://a-really-long-subdomain-name-for-testing.someone-with-a-long-account.workers.dev/p#" + "x".repeat(66),
  "https://example.com/" + "y".repeat(260),
];
for (const text of texts) {
  const lines = run("qr", text).split("\n").map((l) => l.trim());
  const size = Number(lines[0]);
  const scale = 6, quiet = 4, dim = (size + quiet * 2) * scale;
  const rgba = new Uint8ClampedArray(dim * dim * 4).fill(255);
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      if (lines[1 + y][x] !== "1") continue;
      for (let dy = 0; dy < scale; dy++) {
        for (let dx = 0; dx < scale; dx++) {
          const i = (((y + quiet) * scale + dy) * dim + (x + quiet) * scale + dx) * 4;
          rgba[i] = rgba[i + 1] = rgba[i + 2] = 0;
        }
      }
    }
  }
  const decoded = jsQR(rgba, dim, dim);
  check(decoded && decoded.data === text, `QR v${(size - 17) / 4} decodes (${text.length} chars)`);
}

// 4. Input hardening (no relay needed).
console.log("hardening");
const enc = (s) => b64u(new TextEncoder().encode(s));
const dec = (s) => new TextDecoder().decode(unb64u(s));
check(run("safe-id", enc("0f8fad5b-d9cb-469f-a165-70867728950e")) === "ok", "a UUID msgId is accepted");
for (const bad of ["", "../../x", "..\\..\\x", "a:b", "a/b", "a?n=1", "a\u0000b", "a.part", "x".repeat(65)]) {
  check(run("safe-id", enc(bad)) === "bad", `msgId ${JSON.stringify(bad)} is rejected`);
}
check(run("endpoint", "https://island.example.workers.dev") === "ok", "https relay URL is accepted");
check(run("endpoint", "http://127.0.0.1:8787") === "ok" && run("endpoint", "http://localhost:8787") === "ok",
  "plain http is accepted for localhost");
check(run("endpoint", "http://island.example.workers.dev") === "bad" && run("endpoint", "http://192.168.1.5:8787") === "bad",
  "plain http is rejected for any other host");
check(run("endpoint", "ftp://example.com") === "bad", "other schemes are rejected");
const sanitize = (s) => dec(run("sanitize", enc(s)));
const names = [
  ["photo.jpg", "photo.jpg"], ["../../evil.txt", "evil.txt"], ["..\\..\\Startup\\x.bat", "x.bat"],
  ["C:\\Windows\\x.dll", "x.dll"], ["a.txt:Zone.Identifier", "a.txt_Zone.Identifier"], ["..", "file"],
  ["...", "file"], ["name. . ", "name"], ["CON", "_CON"], ["nul.txt", "_nul.txt"], ["COM1 .log", "_COM1 .log"],
  ["conin$", "_conin$"], ["LPT\u00B9.txt", "_LPT\u00B9.txt"], ["a\u0000b\u001f.txt", "a_b_.txt"],
  ["invoice\u202Efdp.exe", "invoice_fdp.exe"], ["shortcut.lnk", "shortcut.lnk.txt"], ["x.URL", "x.URL.txt"],
  ["desktop.ini", "desktop.ini.txt"], ["share.library-ms", "share.library-ms.txt"],
];
for (const [input, want] of names) check(sanitize(input) === want, `file name ${JSON.stringify(input)} -> ${JSON.stringify(want)}`);
const long = sanitize("a".repeat(300) + ".jpeg");
check(long.length === 160 && long.endsWith(".jpeg"), "very long names are cut to 160 chars keeping the extension");
const replayDir = mkdtempSync(join(tmpdir(), "island-replay-"));
const replayOut = run("replay-list", join(replayDir, "seen.txt"));
check(replayOut === "ok", `replay list prunes after 48 h, dedupes, caps its size, persists and clears (${replayOut})`);
rmSync(replayDir, { recursive: true, force: true });
const motwDir = mkdtempSync(join(tmpdir(), "island-motw-"));
writeFileSync(join(motwDir, "got.bin"), "x");
run("motw", join(motwDir, "got.bin"));
let zone = "";
try { zone = readFileSync(join(motwDir, "got.bin") + ":Zone.Identifier", "utf8"); } catch {}
check(/\[ZoneTransfer\]\r\nZoneId=3/.test(zone), "received files get Mark-of-the-Web (Zone.Identifier, ZoneId=3)");
rmSync(motwDir, { recursive: true, force: true });

// 4b. Galaxy Buds protocol core (framing, checksum, status parsing), with frames from a real Buds3 Pro.
console.log("galaxy buds core");
{
  const bm = /\/\/ ==BudsCore begin==[\s\S]*?\/\/ ==BudsCore end==/.exec(mod);
  if (!bm) throw new Error("BudsCore block not found in the mod");
  writeFileSync(join(here, "build", "buds_core.inc"), bm[0]);
  const budsExe = join(here, "build", "buds_core_test.exe");
  execFileSync(join(compiler, "bin", "clang++.exe"), [
    "-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-Wall", "-Wextra",
    join(here, "buds_core_test.cpp"), "-o", budsExe,
  ], { stdio: "inherit", cwd: here });
  let out;
  try { out = execFileSync(budsExe, { encoding: "utf8" }); } catch (e) { out = String(e.stdout || ""); }
  for (const line of out.split("\n").map((l) => l.trim()).filter((l) => /^(ok|FAIL) /.test(l))) {
    check(line.startsWith("ok "), line.replace(/^(ok|FAIL) /, ""));
  }
  check(/all buds checks passed/.test(out), "the buds core test ran to the end");
}

// 4c. Clipboard payloads for "Copy" on a received file (CF_HDROP and CF_DIB layouts).
console.log("clipboard payloads");
{
  const cm = /\/\/ ==ClipCore begin==[\s\S]*?\/\/ ==ClipCore end==/.exec(mod);
  if (!cm) throw new Error("ClipCore block not found in the mod");
  writeFileSync(join(here, "build", "clip_core.inc"), cm[0]);
  const clipExe = join(here, "build", "clip_test.exe");
  execFileSync(join(compiler, "bin", "clang++.exe"), [
    "-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-Wall", "-Wextra",
    join(here, "clip_test.cpp"), "-o", clipExe,
  ], { stdio: "inherit", cwd: here });
  let out;
  try { out = execFileSync(clipExe, { encoding: "utf8" }); } catch (e) { out = String(e.stdout || ""); }
  for (const line of out.split("\n").map((l) => l.trim()).filter((l) => /^(ok|FAIL) /.test(l))) {
    check(line.startsWith("ok "), line.replace(/^(ok|FAIL) /, ""));
  }
  check(/all clip checks passed/.test(out), "the clipboard payload test ran to the end");
}

// 4d. The sky: sun, moon, conditions and CPCB air quality maths, then the weather parsers on saved real answers.
console.log("sky and weather");
{
  const block = (name) => {
    const r = new RegExp(`// ==${name} begin==[\\s\\S]*?// ==${name} end==`).exec(mod);
    if (!r) throw new Error(`${name} block not found in the mod`);
    return r[0];
  };
  const struct = (name) => {
    const at = mod.indexOf(`struct ${name} {`);
    if (at < 0) throw new Error(`struct ${name} not found in the mod`);
    const end = /\r?\n\};\r?\n/g;
    end.lastIndex = at;
    return mod.slice(at, end.exec(mod).index) + "\n};\n";
  };
  writeFileSync(join(here, "build", "sky_core.inc"), block("SkyCore"));
  writeFileSync(join(here, "build", "sky_art.inc"), block("SkyArt"));
  writeFileSync(join(here, "build", "sky_ui.inc"), block("SkyUI"));
  writeFileSync(join(here, "build", "transfer_core.inc"), block("TransferCore"));
  writeFileSync(join(here, "build", "transfer_ui.inc"), block("TransferUI"));
  writeFileSync(join(here, "build", "weather_structs.inc"), struct("WeatherSnapshot") + struct("AirQualitySnapshot"));
  const wd = mod.indexOf("namespace WeatherData {");
  const wdEnd = mod.indexOf("}  // namespace WeatherData");
  if (wd < 0 || wdEnd < 0) throw new Error("namespace WeatherData not found in the mod");
  writeFileSync(join(here, "build", "weather_data.inc"), mod.slice(wd, wdEnd) + "}\n");
  const cc = join(compiler, "bin", "clang++.exe");
  const runTests = (src, exeName, extra, args, done) => {
    const exe = join(here, "build", exeName);
    execFileSync(cc, ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-Wall", "-Wextra",
      "-Wno-unused-function", ...extra, join(here, src), "-o", exe], { stdio: "inherit", cwd: here });
    let out;
    try { out = execFileSync(exe, args, { encoding: "utf8" }); } catch (e) { out = String(e.stdout || ""); }
    for (const line of out.split("\n").map((l) => l.trim()).filter((l) => /^(ok|FAIL) /.test(l))) {
      check(line.startsWith("ok "), line.replace(/^(ok|FAIL) /, ""));
    }
    check(done.test(out), `${src} ran to the end`);
  };
  runTests("sky_test.cpp", "sky_test.exe", [], [], /all sky checks passed/);
  runTests("transfer_test.cpp", "transfer_test.exe", [], [], /all transfer checks passed/);
  runTests("weather_test.cpp", "weather_test.exe", ["-DUNICODE", "-D_UNICODE", "-D_WIN32_WINNT=0x0A00"],
    [join(here, "fixtures")], /all weather checks passed/);
  // The contact sheet of every scene (look at it after changing SkyArt): build/sky_gallery.png
  const gallery = join(here, "build", "sky_gallery.exe");
  execFileSync(cc, ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-municode", "-Wall", "-Wextra",
    join(here, "sky_gallery.cpp"), "-o", gallery, "-ld2d1", "-ldwrite", "-lwindowscodecs", "-lole32"], { stdio: "inherit", cwd: here });
  const g = execFileSync(gallery, [join(here, "build", "sky_gallery.png")], { encoding: "utf8" });
  check(/draw 0x00000000 save 0x00000000/.test(g), "every sky scene draws without a Direct2D error (build/sky_gallery.png)");
  // The weather and air quality cards with sample views: build/card_gallery.png
  const cards = join(here, "build", "card_gallery.exe");
  execFileSync(cc, ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-municode", "-Wall", "-Wextra",
    join(here, "card_gallery.cpp"), "-o", cards, "-ld2d1", "-ldwrite", "-lwindowscodecs", "-lole32"], { stdio: "inherit", cwd: here });
  const cg = execFileSync(cards, [join(here, "build", "card_gallery.png")], { encoding: "utf8" });
  check(/draw 0x00000000 save 0x00000000/.test(cg), "the weather and air quality cards draw without a Direct2D error (build/card_gallery.png)");
  // The Transfers card in every layout, the posters and the collapsed rings: build/transfer_gallery.png
  const tg = join(here, "build", "transfer_gallery.exe");
  execFileSync(cc, ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-municode", "-Wall", "-Wextra",
    join(here, "transfer_gallery.cpp"), "-o", tg, "-ld2d1", "-ldwrite", "-lwindowscodecs", "-lole32", "-lshell32", "-luuid", "-lgdi32"],
    { stdio: "inherit", cwd: here });
  const tgo = execFileSync(tg, [join(here, "build", "transfer_gallery.png")], { encoding: "utf8" });
  check(/draw 0x00000000 save 0x00000000/.test(tgo), "every Transfers layout draws without a Direct2D error (build/transfer_gallery.png)");
  // Privacy: the Transfers code never logs (it sees file names, paths and window titles), apart from fixed strings.
  {
    const quiet = ["TransferCore", "TransferUI", "TrafficCollect", "TransferPause"].every((b) => !/Wh_Log\s*\(/.test(block(b)));
    check(quiet, "the Transfers blocks never call Wh_Log");
    const logs = mod.split(/\r?\n/).filter((l) => /Wh_Log\s*\(\s*L"Transfers/.test(l));
    check(logs.every((l) => /Wh_Log\s*\(\s*L"[^"%]*"\s*\)/.test(l)), "Transfers log lines are fixed text (no paths, titles or URLs)");
  }
  // The real collector on this PC for a few seconds: it starts, every tick returns, and it shuts down cleanly.
  writeFileSync(join(here, "build", "traffic_collect.inc"), block("TrafficCollect"));
  const probe = join(here, "build", "transfer_probe.exe");
  execFileSync(cc, ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-municode", "-Wall", "-Wextra",
    "-Wno-unused-function", "-DUNICODE", "-D_UNICODE", "-DWINVER=0x0A00", "-D_WIN32_WINNT=0x0A00", "-DNTDDI_VERSION=0x0A000008",
    join(here, "transfer_probe.cpp"), "-o", probe, "-lole32", "-loleaut32", "-luuid", "-liphlpapi", "-lversion", "-lshell32",
    "-lruntimeobject", "-lpropsys"], { stdio: "inherit", cwd: here });
  const po = execFileSync(probe, ["4"], { encoding: "utf8", timeout: 60000 });
  check(/\[ 3\] tick \d+ ms\s+supported=1/.test(po), "the Transfers collector reads per-app byte counters on this PC");
  check(/^shutdown ok/m.test(po), "the Transfers collector shuts down cleanly");
  // The history of finished downloads in transfers.dat: loaded newest first, missing files spotted, bad lines dropped,
  // written back on shutdown; not kept with the setting off; gone after Clear.
  {
    const store = join(here, "build", "history_test.dat");
    const wall = Math.floor(Date.now() / 1000) + 11644473600;   // seconds since 1601
    const real = join(here, "build", "transfer_probe.exe");
    const fixture = () => writeFileSync(store, [
      "island-transfers 1",
      `done ${wall - 3600} 1048576 0 0 Missing archive.zip\t${join(here, "build", "no-such-file.zip")}\tFree Download Manager\t\t`,
      `done ${wall - 60} 2700000 0 0 transfer_probe.exe\t${real}\tBrave\tC:\\Program Files\\BraveSoftware\\brave.exe\t`,
      `done ${wall - 2 * 86400} 89600000000 1091500 1 Cyberpunk 2077\t\tSteam\t\t`,
      `done ${wall - 120} 5 0 0 From a share\t\\\\server\\share\\x.zip\tChrome\t\t`,
      `done ${wall - 40 * 86400} 5 0 0 Too old.iso\t${real}\tChrome\t\t`,
      "done 12 oops",
      "",
    ].join("\n"), "utf8");
    const doneLines = () => readFileSync(store, "utf8").split(/\r?\n/).filter((l) => l.startsWith("done "));
    fixture();
    const h1 = execFileSync(probe, ["2", store], { encoding: "utf8", timeout: 60000 });
    const rows = h1.split(/\r?\n/).filter((l) => /^\s+H /.test(l));
    check(/^history 3$/m.test(h1), "the history loads the three good entries (a share, a 40-day-old one and a broken line are dropped)");
    check(rows.length === 3 && /transfer_probe\.exe/.test(rows[0]) && /Missing archive/.test(rows[1]) && /Cyberpunk/.test(rows[2]),
      "the history is newest first");
    check(/missing=0/.test(rows[0] || "") && /missing=1/.test(rows[1] || ""), "a file that is no longer there is marked missing");
    check(/game=1 app=1091500/.test(rows[2] || ""), "a game keeps its Steam app id");
    check(doneLines().length === 3, "the history is written back on shutdown");
    execFileSync(probe, ["2", store, "nohistory"], { encoding: "utf8", timeout: 60000 });
    check(doneLines().length === 0, "with \"Remember finished downloads\" off the saved list is deleted");
    fixture();
    const h3 = execFileSync(probe, ["2", store, "clear"], { encoding: "utf8", timeout: 60000 });
    check(/^history 0$/m.test(h3) && doneLines().length === 0, "Clear forgets the history, on disk too");
  }
  // Pausing without freezing, against a real fast flow. A job's speed limit doesn't apply to loopback, so the server
  // runs in WSL; without WSL (Ubuntu) this part is skipped.
  {
    const q = (args) => { try { return execFileSync("wsl.exe", args, { encoding: "utf16le", timeout: 60000 }); } catch { return ""; } };
    const hasUbuntu = /Ubuntu/.test(q(["-l", "-q"]).replace(/\0/g, ""));
    const ip = hasUbuntu ? String(execFileSync("wsl.exe", ["-d", "Ubuntu", "--", "sh", "-c", "hostname -I"], { encoding: "utf8", timeout: 60000 }))
      .trim().split(/\s+/)[0] : "";
    if (!ip) {
      console.log("  skip pause test (needs WSL with Ubuntu)");
    } else {
      writeFileSync(join(here, "build", "transfer_pause.inc"), block("TransferPause"));
      const fc = join(here, "build", "flow_client.exe");
      execFileSync(cc, ["-target", "x86_64-w64-mingw32", "-O1", "-static", "-Wall", join(here, "flow_client.cpp"), "-o", fc, "-lws2_32"],
        { stdio: "inherit", cwd: here });
      const pt = join(here, "build", "pause_test.exe");
      execFileSync(cc, ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-municode", "-Wall", "-Wextra",
        "-Wno-unused-function", "-DUNICODE", "-D_UNICODE", "-DWINVER=0x0A00", "-D_WIN32_WINNT=0x0A00", "-DNTDDI_VERSION=0x0A000008",
        join(here, "pause_test.cpp"), "-o", pt, "-lole32", "-loleaut32", "-luuid", "-liphlpapi", "-lversion", "-lshell32", "-lws2_32",
        "-lruntimeobject", "-lpropsys"], { stdio: "inherit", cwd: here });
      const script = String(execFileSync("wsl.exe", ["-d", "Ubuntu", "--", "wslpath", "-a", join(here, "flow.py").replace(/\\/g, "/")],
        { encoding: "utf8", timeout: 60000 })).trim();
      const ports = [55000 + Math.floor(Math.random() * 4000)];
      ports.push(ports[0] + 1);
      const servers = ports.map((p) => {
        const s = spawn("wsl.exe", ["-d", "Ubuntu", "--", "python3", script, "serve", String(p), "150"], { stdio: ["ignore", "pipe", "pipe"] });
        s.ready = new Promise((r) => { s.stdout.on("data", (d) => { if (/listening/.test(String(d))) r(true); }); setTimeout(() => r(false), 30000); });
        return s;
      });
      const up = (await Promise.all(servers.map((s) => s.ready))).every(Boolean);
      check(up, "the WSL flow servers listen");
      if (up) {
        let out;
        try { out = execFileSync(pt, [fc, ip, String(ports[0]), String(ports[1])], { encoding: "utf8", timeout: 180000, cwd: here }); }
        catch (e) { out = String(e.stdout || ""); }
        for (const line of out.split(/\r?\n/)) {
          const m = /^(ok  |FAIL) (.*)$/.exec(line);
          if (m) check(m[1] === "ok  ", m[2]);
          else if (/^\s+\S/.test(line)) console.log(`       ${line.trim()}`);
        }
        check(/all pause checks passed/.test(out), "pause_test ran to the end");
      }
      for (const s of servers) s.kill();
    }
  }
}

// 5. A hostile / flaky relay (a local mock speaking the same API).
console.log("mock relay");
{
  const mp = newPairing();
  const mk = await derivePair(mp.secret);
  const mlink = `${mp.pairId}.${mp.secret}`;
  const state = { inbox: { items: [] }, part: null, hits: {} };
  const server = createServer((req, res) => {
    const u = new URL(req.url, "http://x");
    if (u.pathname.endsWith("/inbox")) {
      res.writeHead(200, { "content-type": "application/json" });
      res.end(typeof state.inbox === "string" ? state.inbox : JSON.stringify(state.inbox));
      return;
    }
    const pm = /\/part\/([^/]+)$/.exec(u.pathname);
    if (pm && req.method === "GET") {
      const n = Number(u.searchParams.get("n"));
      state.hits[n] = (state.hits[n] || 0) + 1;
      state.part(n, state.hits[n], res);
      return;
    }
    res.writeHead(200, { "content-type": "application/json" });
    res.end('{"ok":true}');
  });
  await new Promise((r) => server.listen(0, "127.0.0.1", r));
  const MBASE = `http://127.0.0.1:${server.address().port}`;

  // Relay-chosen ids and numbers.
  state.inbox = '{"items":[{"id":"../../../evil","meta":"x"},{"id":"a\\u0000b","meta":"x"},{"id":"c:d","meta":"x"},' +
    '{"id":"0f8fad5b-d9cb-469f-a165-70867728950e","meta":"x","size":1e400,"parts":-5,"received":1e300}]}';
  const ib = await runAsync("inbox", MBASE, mlink);
  check(/count=1\b/.test(ib) && ib.includes("item 0f8fad5b-d9cb-469f-a165-70867728950e"), "inbox drops ids that could escape the partial folder");
  check(/size=9000000000000000 parts=1 received=9000000000000000/.test(ib), "absurd inbox numbers are clamped, not cast");

  // A 2-part message whose first part breaks off half way on the first try.
  const data = randomBytes(CHUNK + 1000);
  const meta = newMeta({ kind: "file", name: "flaky.bin", size: data.length, mime: "application/octet-stream" });
  const prefix = unb64u(meta.noncePrefix);
  const blocks = [];
  for (let i = 0; i < 2; i++) blocks.push(Buffer.from(await encryptBlock(mk.encKey, prefix, i, i === 1, data.subarray(i * CHUNK, Math.min(data.length, (i + 1) * CHUNK)))));
  const id = "11111111-2222-3333-4444-555555555555";
  state.inbox = { items: [{ id, meta: await encryptMeta(mk.encKey, meta, "pc"), size: cipherSize(data.length), parts: 2, received: 2 }] };
  state.hits = {};
  state.part = (n, hit, res) => {
    const body = blocks[n - 1];
    res.writeHead(200, { "content-type": "application/octet-stream", "content-length": body.length });
    if (n === 1 && hit === 1) {
      res.write(body.subarray(0, body.length >> 1), () => setTimeout(() => res.socket.destroy(), 50));
    } else {
      res.end(body);
    }
  };
  const mdir = mkdtempSync(join(tmpdir(), "island-mock-"));
  const flaky = await runAsync("recv", MBASE, mlink, mdir);
  check(/flaky\.bin .*status=200/.test(flaky) && state.hits[1] === 2 &&
    createHash("sha256").update(readFileSync(join(mdir, "flaky.bin"))).digest("hex") === createHash("sha256").update(data).digest("hex"),
    "a part that breaks off mid-block is retried from its start (not discarded as tampered)");

  // Truncation: the relay claims success but never delivers the final block.
  rmSync(join(mdir, "flaky.bin"), { force: true });
  // The next checks reuse this (now received) message: forget it, or it is skipped as a replay.
  rmSync(join(mdir, "seen.txt"), { force: true });
  state.hits = {};
  state.part = (n, hit, res) => {
    if (n === 1) { res.writeHead(200, { "content-length": blocks[0].length }); res.end(blocks[0]); return; }
    res.writeHead(200, { "content-length": 0 }); res.end();
  };
  const trunc = await runAsync("recv", MBASE, mlink, mdir);
  check(/status=[01] /.test(trunc), "a final part that never arrives is never reported as a finished file");

  // Replay / reordering: the relay serves block 0 again as part 2.
  rmSync(join(mdir, "flaky.bin"), { force: true });
  state.part = (n, hit, res) => { res.writeHead(200, { "content-length": blocks[0].length }); res.end(blocks[0]); };
  check(/status=1 /.test(await runAsync("recv", MBASE, mlink, mdir)), "a block served in the wrong position fails authentication");

  // Cancel() cuts the retry back-off short (shutdown only waits 3 s per thread).
  state.part = (n, hit, res) => { res.writeHead(500); res.end(); };
  const cancelled = await runAsync("recv-cancel", MBASE, mlink, "300");
  const elapsed = Number((/elapsed=(\d+)/.exec(cancelled) || [])[1]);
  check(/status=0/.test(cancelled) && elapsed < 900, `Cancel() interrupts the retry back-off (${elapsed} ms)`);

  check((await runAsync("ws-stop", MBASE, mlink)) === "refused", "WebSocket Connect() after Stop() refuses");

  server.close();
  rmSync(mdir, { recursive: true, force: true });
}

// 6. Protocol against the relay (v2: streaming parts).
console.log(`relay ${BASE}`);
try {
  await fetch(BASE + "/");
} catch {
  console.log("  relay not reachable, skipping network tests (start `npx wrangler dev` in relay/)");
  finish();
}

const pairOut = run("pair", BASE).split(" ");
check(pairOut[0] === "200", "PC registers a new pair");
const [pairId, secret] = pairOut[1].split(".");
const link = `${pairId}.${secret}`;
const pk = await derivePair(secret);
const api = (path, init = {}) => fetch(`${BASE}/api/p/${pairId}${path}`, {
  ...init, headers: { authorization: `Bearer ${pk.authToken}`, ...(init.headers || {}) },
});

// Phone side: create the message, then upload parts, retrying while the relay buffer is full.
// metaPatch overrides meta fields (e.g. t). Small messages keep their encrypted blocks for replaying.
async function phoneSend(bytes, name, kind = "file", mime = "application/octet-stream", metaPatch = {}) {
  const meta = { ...newMeta({ kind, name, size: bytes.length, mime }), ...metaPatch };
  const prefix = unb64u(meta.noncePrefix);
  const n = blockCount(bytes.length);
  const blocks = [];
  async function* source() {
    for (let i = 0; i < n; i++) {
      const ct = await encryptBlock(pk.encKey, prefix, i, i === n - 1, bytes.subarray(i * CHUNK, Math.min(bytes.length, (i + 1) * CHUNK)));
      if (bytes.length < CHUNK) blocks.push(ct);
      yield ct;
    }
  }
  const encMeta = await encryptMeta(pk.encKey, meta, "pc");
  const sent = await phoneSendRaw(encMeta, cipherSize(bytes.length), source());
  return { ...sent, encMeta, blocks };
}

// What a malicious relay can do: post the very same encrypted meta and blocks again.
async function phoneSendRaw(encMeta, size, blocks) {
  const { msgId } = await (await api("/send?to=pc", {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ meta: encMeta, size }),
  })).json();
  const upload = (async () => {
    let i = 0;
    for await (const ct of blocks) {
      i++;
      for (;;) {
        const r = await api(`/part/${msgId}?n=${i}`, { method: "PUT", body: ct });
        if (r.status === 200) break;
        if (r.status !== 429) throw new Error(`part ${i}: ${r.status}`);
      }
    }
  })();
  return { msgId, upload };
}
const pcInbox = async () => (await (await api("/inbox?for=pc")).json()).items;

// WebSocket push to the PC, then abort from another thread.
const wsProc = spawn(exe, ["ws", BASE, link, "4"]);
let wsOut = "";
wsProc.stdout.on("data", (d) => { wsOut += d; });
for (let i = 0; i < 50 && !wsOut.includes("connected"); i++) await new Promise((r) => setTimeout(r, 100));
check(wsOut.includes("connected"), "PC WebSocket connects (Authorization header)");
const dir = mkdtempSync(join(tmpdir(), "island-test-"));
const textSend = await phoneSend(new TextEncoder().encode("https://example.com"), "shared-link.txt", "text", "text/uri-list");
await textSend.upload;
await new Promise((r) => wsProc.on("exit", r));
check(wsOut.includes("pong"), "PC gets pong for its ping");
check(wsOut.includes(textSend.msgId), "PC gets the 'new' push");
check(wsOut.trim().endsWith("closed"), "Abort() unblocks the receive loop");
const recvText = run("recv", BASE, link, dir);
check(/recv shared-link\.txt kind=text .*status=200/.test(recvText) && readFileSync(join(dir, "shared-link.txt"), "utf8") === "https://example.com",
  "PC receives shared text");

console.log("replay protection");
{
  const H = 3600 * 1000;
  const old = await phoneSend(randomBytes(1000), "old.bin", "file", "application/octet-stream", { t: Date.now() - 49 * H });
  const ahead = await phoneSend(randomBytes(1000), "ahead.bin", "file", "application/octet-stream", { t: Date.now() + 7 * H });
  await Promise.all([old.upload, ahead.upload]);
  const rs = run("recv", BASE, link, dir);
  check(/skip old\.bin stale deleted=1/.test(rs) && !existsSync(join(dir, "old.bin")), "meta 49 h old is deleted, not saved");
  check(/skip ahead\.bin stale deleted=1/.test(rs) && !existsSync(join(dir, "ahead.bin")), "meta 7 h ahead is deleted, not saved");
  check((await pcInbox()).length === 0, "stale messages are gone from the relay");

  const data = randomBytes(5000);
  const once = await phoneSend(data, "once.bin");
  await once.upload;
  check(/recv once\.bin .*status=200/.test(run("recv", BASE, link, dir)) &&
    readFileSync(join(dir, "once.bin")).equals(data), "first delivery is saved");
  rmSync(join(dir, "once.bin"));  // a second save would bring it back
  const replay = await phoneSendRaw(once.encMeta, cipherSize(data.length), once.blocks);
  await replay.upload;
  check(replay.msgId !== once.msgId, "the relay accepts the replayed copy as a new message");
  // A new process: the replay list is read back from disk (survives a restart).
  const rr = run("recv", BASE, link, dir);
  check(/skip once\.bin replay deleted=1/.test(rr) && !/recv once/.test(rr) && !existsSync(join(dir, "once.bin")),
    "the same message delivered again (after a restart) is not saved a second time");
  check((await pcInbox()).length === 0, "the replayed copy is deleted from the relay");
}

console.log("streaming: PC downloads while the phone uploads");
const big = randomBytes(17 * 1024 * 1024 + 123);
const s1 = await phoneSend(big, "big file ✓.bin");
const [r1] = await Promise.all([runAsync("recv", BASE, link, dir), s1.upload]);
check(/recv big file ✓\.bin kind=file size=17825915 status=200 resumedAt=1 parts=3\/3/.test(r1), "PC streams a 3-part file");
check(createHash("sha256").update(readFileSync(join(dir, "big file ✓.bin"))).digest("hex") ===
  createHash("sha256").update(big).digest("hex"), "PC's file is byte-identical");
check((await (await api("/inbox?for=pc")).json()).items.length === 0, "PC's download removed it from the relay");

console.log("resume after a dropped download");
const movie = randomBytes(60 * 1024 * 1024 + 77);
const s2 = await phoneSend(movie, "movie.mkv", "file", "video/x-matroska");
const first = await runAsync("recv", BASE, link, dir, "5");
check(/status=0 .*parts=5\/8/.test(first), "first try stops after 5 parts (parts 1-4 already freed on the relay)");
const second = await runAsync("recv", BASE, link, dir);
await s2.upload;
check(/movie\.mkv .*status=200 resumedAt=6 parts=8\/8/.test(second), "second try resumes at part 6 and finishes");
check(createHash("sha256").update(readFileSync(join(dir, "movie.mkv"))).digest("hex") ===
  createHash("sha256").update(movie).digest("hex"), "resumed file is byte-identical");

console.log("PC -> phone");
const upload = join(dir, "from pc.bin");
const up = randomBytes(9 * 1024 * 1024);
writeFileSync(upload, up);
const sendProc = runAsync("send", BASE, link, upload);
let inbox = [];
for (let i = 0; i < 50 && inbox.length === 0; i++) {
  inbox = (await (await api("/inbox?for=phone")).json()).items;
  if (!inbox.length) await new Promise((r) => setTimeout(r, 100));
}
check(inbox.length === 1, "phone sees the PC's file as soon as it starts sending");
const meta = await decryptMeta(pk.encKey, inbox[0].meta, "phone");
check(meta.v === 2 && !meta.stale && Math.abs(meta.t - Date.now()) < 60000, "PC-sent metadata is v 2, fresh, for \"phone\"");
const got = [];
const parts = blockCount(meta.size);
for (let n = 1; n <= parts; n++) {
  for (;;) {
    const res = await api(`/part/${inbox[0].id}?n=${n}&wait=1`);
    if (res.status === 204) continue;
    got.push(await decryptBlock(pk.encKey, unb64u(meta.noncePrefix), n - 1, n === parts, new Uint8Array(await res.arrayBuffer())));
    break;
  }
}
await api(`/file/${inbox[0].id}`, { method: "DELETE" });
check((await sendProc).startsWith("send ok progress-updates=2"), "PC uploads in 2 parts with progress");
check(meta.name === "from pc.bin" && createHash("sha256").update(Buffer.concat(got)).digest("hex") ===
  createHash("sha256").update(up).digest("hex"), "phone decrypts the PC's file byte-identical");

await api("", { method: "DELETE" });
rmSync(dir, { recursive: true, force: true });
finish();

function finish() {
  console.log(failures ? `\n${failures} check(s) FAILED` : "\nall checks passed");
  process.exit(failures ? 1 : 0);
}