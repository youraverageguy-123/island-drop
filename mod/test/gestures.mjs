// Builds and runs gestures_test.cpp against the mod's touchpad gestures: the two-finger song swipe and the edge slides.
// node gestures.mjs
import { execFileSync } from "node:child_process";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const compiler = process.env.WINDHAWK_COMPILER || "C:\\Program Files\\Windhawk\\Compiler";
const mod = readFileSync(join(here, "..", "dynamic-island-for-windows.wh.cpp"), "utf8");
const block = (name) => {
  const m = new RegExp(`// ==${name} begin==[\\s\\S]*?// ==${name} end==`).exec(mod);
  if (!m) throw new Error(`${name} block not found in the mod`);
  return m[0];
};
mkdirSync(join(here, "build"), { recursive: true });
writeFileSync(join(here, "build", "gestures.inc"), block("Gestures"));
const exe = join(here, "build", "gestures_test.exe");
execFileSync(join(compiler, "bin", "clang++.exe"), [
  "-target", "x86_64-w64-mingw32", "-std=c++23", "-O1", "-static",
  "-Wall", "-Wextra", "-Wno-unused-function", "-Wno-unused-parameter",
  join(here, "gestures_test.cpp"), "-o", exe,
], { stdio: "inherit", cwd: here });
execFileSync(exe, [], { stdio: "inherit" });
