// Builds and runs musicsense_test.cpp against namespace MusicSense extracted from the mod (the Song Map,
// ad-libs, the vocal meter and the beat clock):  node musicsense.mjs
import { execFileSync } from "node:child_process";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const compiler = process.env.WINDHAWK_COMPILER || "C:\\Program Files\\Windhawk\\Compiler";
const mod = readFileSync(join(here, "..", "dynamic-island-for-windows.wh.cpp"), "utf8");
const m = /\/\/ ==MusicSense begin==[\s\S]*?\/\/ ==MusicSense end==/.exec(mod);
if (!m) throw new Error("MusicSense block not found in the mod");
mkdirSync(join(here, "build"), { recursive: true });
writeFileSync(join(here, "build", "musicsense.inc"), m[0]);
const exe = join(here, "build", "musicsense_test.exe");
execFileSync(join(compiler, "bin", "clang++.exe"), ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O2", "-static",
  "-Wall", "-Wextra", "-Werror", "-Wno-unused-function", join(here, "musicsense_test.cpp"), "-o", exe], { stdio: "inherit", cwd: here });
execFileSync(exe, [], { stdio: "inherit", cwd: here });
