// Builds and runs netease_test.cpp against the NetEase lyrics parsers extracted from the mod
// (// ==NetEaseLyrics begin/end==), with UBSan and bounds-checked libc++.
// node netease.mjs [saved-lyric-response.json ...]   (real answers are parsed and summarised)
import { execFileSync } from "node:child_process";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const compiler = process.env.WINDHAWK_COMPILER || "C:\\Program Files\\Windhawk\\Compiler";
const mod = readFileSync(join(here, "..", "dynamic-island-for-windows.wh.cpp"), "utf8");
const grab = (re, what) => {
  const m = mod.match(re);
  if (!m) throw new Error(`${what} not found in the mod`);
  return m[0];
};
const structs = grab(/struct LyricsWord \{[\s\S]*?\nstruct LyricsLine \{[\s\S]*?\n\};[\s\S]*?\ninline void RestoreJoinedWords[\s\S]*?\n\}\r?\n/, "LyricsWord/LyricsLine");
const netease = grab(/\/\/ ==NetEaseLyrics begin==[\s\S]*?\/\/ ==NetEaseLyrics end==/, "NetEaseLyrics");
mkdirSync(join(here, "build"), { recursive: true });
writeFileSync(join(here, "build", "netease.inc"), [structs, netease].join("\n\n"));

const clang = join(compiler, "bin", "clang++.exe");
const exe = join(here, "build", "netease_test.exe");
execFileSync(clang, [
  "-target", "x86_64-w64-mingw32", "-std=c++23", "-municode", "-static",
  "-DUNICODE", "-D_UNICODE", "-Wall", "-Wextra", "-Wno-unused-function",
  "-O1", "-g", "-fsanitize=undefined", "-fno-sanitize-recover=all",
  "-D_LIBCPP_HARDENING_MODE=_LIBCPP_HARDENING_MODE_DEBUG",
  join(here, "netease_test.cpp"), "-o", exe,
], { stdio: "inherit", cwd: here });
execFileSync(exe, process.argv.slice(2), { stdio: "inherit" });
