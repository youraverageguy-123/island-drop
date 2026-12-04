// Builds build\showcase.exe (the README pictures) and runs it:  node build-showcase.mjs [scene ...]
// The PNGs land in build\shots; showcase_board.py turns them into the README previews.
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const mod = join(here, "..", "dynamic-island-for-windows.wh.cpp");
const clang = join("C:\\Program Files\\Windhawk\\Compiler", "bin", "clang++.exe");
const libs = (/@compilerOptions\s+(.*)/.exec(readFileSync(mod, "utf8"))[1].match(/-l\S+/g)) || [];
const exe = join(here, "build", "showcase.exe");
execFileSync(clang, ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-municode", "-DUNICODE", "-D_UNICODE",
  "-DWINVER=0x0A00", "-D_WIN32_WINNT=0x0A00", "-D_WIN32_IE=0x0A00", "-DNTDDI_VERSION=0x0A000008", "-D__USE_MINGW_ANSI_STDIO=0",
  "-DWH_MOD", "-Wno-pragma-pack", join(here, "showcase.cpp"), "-o", exe, ...libs, "-luuid", "-lpropsys"], { stdio: "inherit", cwd: here });
execFileSync(exe, [mod, join(here, "build", "shots"), ...process.argv.slice(2)], { stdio: "inherit", cwd: here });
