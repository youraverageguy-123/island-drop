// Builds build\mockups.exe (animated mockups of features not built yet) and runs it:  node build-mockups.mjs [mockup ...]
// The frames land in build\mock\<name>; mockup_gif.py turns them into GIFs.
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const mod = join(here, "..", "dynamic-island-for-windows.wh.cpp");
const clang = join("C:\\Program Files\\Windhawk\\Compiler", "bin", "clang++.exe");
const libs = (/@compilerOptions\s+(.*)/.exec(readFileSync(mod, "utf8"))[1].match(/-l\S+/g)) || [];
// MOCKUPS_SRC picks the source (qol_mockups.cpp). MOCKUPS_EXE / MOCKUPS_OUT: build and write elsewhere while another run (a long sweep) holds mockups.exe.
const exe = join(here, "build", process.env.MOCKUPS_EXE || "mockups.exe");
execFileSync(clang, ["-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static", "-municode", "-DUNICODE", "-D_UNICODE",
  "-DWINVER=0x0A00", "-D_WIN32_WINNT=0x0A00", "-D_WIN32_IE=0x0A00", "-DNTDDI_VERSION=0x0A000008", "-D__USE_MINGW_ANSI_STDIO=0",
  "-DWH_MOD", "-Wno-pragma-pack", join(here, process.env.MOCKUPS_SRC || "mockups.cpp"), "-o", exe, ...libs, "-luuid", "-lpropsys"], { stdio: "inherit", cwd: here });
execFileSync(exe, [mod, join(here, "build", process.env.MOCKUPS_OUT || "mock"), ...process.argv.slice(2)], { stdio: "inherit", cwd: here });
