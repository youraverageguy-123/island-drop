// Builds island-host.exe: the real mod source + a stand-in Windhawk API (host.cpp).
//   node build-host.mjs
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const mod = join(here, "..", "..", "dynamic-island-for-windows.wh.cpp");
const compiler = "C:\\Program Files\\Windhawk\\Compiler";
const libs = (/@compilerOptions\s+(.*)/.exec(readFileSync(mod, "utf8"))[1].match(/-l\S+/g)) || [];
const common = ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-DUNICODE", "-D_UNICODE",
  "-DWINVER=0x0A00", "-D_WIN32_WINNT=0x0A00", "-D_WIN32_IE=0x0A00", "-DNTDDI_VERSION=0x0A000008",
  "-D__USE_MINGW_ANSI_STDIO=0", "-DWH_MOD", "-Wno-pragma-pack"];
const out = join(here, "..", "build");
const clang = join(compiler, "bin", "clang++.exe");
console.log("compiling mod");
execFileSync(clang, [...common, "-c", "-x", "c++", mod, "-include", join(here, "host_api.h"), "-o", join(out, "mod.o")], { stdio: "inherit" });
console.log("compiling host + linking");
execFileSync(clang, [...common, "-municode", "-static", join(here, "host.cpp"), join(out, "mod.o"),
  "-o", join(out, "island-host.exe"), ...libs], { stdio: "inherit" });
console.log("built", join(out, "island-host.exe"));
