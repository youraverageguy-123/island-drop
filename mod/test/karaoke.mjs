// Builds and runs karaoke_test.cpp against code extracted from the mod: the lyric structs, the LRCLIB
// lyricsfile parser, namespace KaraokeTiming and the lyrics cache file format (SerializeEntry /
// ParseEntry). It is built twice: as Windhawk builds it, and checked (UBSan, plus libc++'s debug
// hardening, which bounds-checks every string / vector index) for the hostile-input fuzz. Skip the
// checked build with KARAOKE_FAST=1.
// AddressSanitizer is not usable with Windhawk's toolchain: it targets msvcrt.dll, and its ASan runtime
// aborts at start-up ("real_memcpy != 0"); ASan on mingw needs a UCRT toolchain.
// node karaoke.mjs [lyrics-cache-file.lrc | lrclib-response.json]
import { execFileSync } from "node:child_process";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const compiler = process.env.WINDHAWK_COMPILER || "C:\\Program Files\\Windhawk\\Compiler";
const mod = readFileSync(join(here, "..", "dynamic-island-for-windows.wh.cpp"), "utf8");
const grab = (re, what, src = mod) => {
  const m = src.match(re);
  if (!m) throw new Error(`${what} not found in the mod`);
  return m[0];
};
const structs = grab(/struct LyricsWord \{[\s\S]*?\nstruct LyricsLine \{[\s\S]*?\n\};[\s\S]*?\ninline void RestoreJoinedWords[\s\S]*?\n\}\r?\n/, "LyricsWord/LyricsLine");
const lrc = grab(/namespace LrcFormat \{[\s\S]*?\}  \/\/ namespace LrcFormat/, "LrcFormat");
const parser = grab(/namespace LyricsFileYaml \{[\s\S]*?(?=\r?\nstd::vector<LyricsLine> ParsePlainLyrics)/, "ParseLyricsFile");
const karaoke = grab(/namespace KaraokeTiming \{[\s\S]*?\}  \/\/ namespace KaraokeTiming/, "KaraokeTiming");
const cacheSrc = grab(/namespace LyricsCache \{[\s\S]*?\}  \/\/ namespace LyricsCache/, "namespace LyricsCache");
const cache = [
  "namespace LyricsCache {",
  grab(/enum class Status \{ Found, NotFound \};/, "LyricsCache::Status", cacheSrc),
  grab(/struct Entry \{[\s\S]*?\n\};/, "LyricsCache::Entry", cacheSrc),
  grab(/std::string WideToUtf8\(const std::wstring& w\) \{[\s\S]*?\nuint64_t HashKey\(const std::wstring& key\) \{[\s\S]*?\n\}/, "cache helpers", cacheSrc),
  grab(/std::wstring SingleLine\(std::wstring s\) \{[\s\S]*?\n\}/, "SingleLine", cacheSrc),
  grab(/std::string SerializeEntry\([\s\S]*?\nbool ParseEntry\([\s\S]*?(?=\r?\n\r?\nenum class LoadResult)/, "SerializeEntry/ParseEntry", cacheSrc),
  "}  // namespace LyricsCache",
].join("\n\n");
mkdirSync(join(here, "build"), { recursive: true });
writeFileSync(join(here, "build", "karaoke.inc"), [structs, lrc, parser, karaoke, cache].join("\n\n"));

const clang = join(compiler, "bin", "clang++.exe");
const common = [
  "-target", "x86_64-w64-mingw32", "-std=c++23", "-municode", "-static",
  "-DUNICODE", "-D_UNICODE", "-Wall", "-Wextra", "-Wno-unused-function",
  join(here, "karaoke_test.cpp"),
];
const exe = join(here, "build", "karaoke_test.exe");
execFileSync(clang, [...common, "-O1", "-o", exe], { stdio: "inherit", cwd: here });
execFileSync(exe, process.argv.slice(2), { stdio: "inherit" });

if (!process.env.KARAOKE_FAST) {
  const checkedExe = join(here, "build", "karaoke_test_checked.exe");
  execFileSync(clang, [
    ...common, "-O1", "-g", "-DKARAOKE_CHECKED=1",
    "-fsanitize=undefined", "-fno-sanitize-recover=all",
    "-D_LIBCPP_HARDENING_MODE=_LIBCPP_HARDENING_MODE_DEBUG",
    "-o", checkedExe,
  ], { stdio: "inherit", cwd: here });
  console.log("\nagain with UBSan + bounds-checked libc++");
  execFileSync(checkedExe, process.argv.slice(2), { stdio: "inherit" });
}
