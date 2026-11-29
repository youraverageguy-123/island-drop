// Writes the app icons as PNGs (no dependencies): an island pill on a dark tile.
//   node tools/make-icons.mjs
import { writeFileSync, mkdirSync } from "node:fs";
import { deflateSync } from "node:zlib";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";

const outDir = join(dirname(fileURLToPath(import.meta.url)), "..", "public", "icons");
mkdirSync(outDir, { recursive: true });

const CRC_TABLE = new Uint32Array(256).map((_, n) => {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  return c >>> 0;
});
function crc32(buf) {
  let c = 0xffffffff;
  for (const b of buf) c = CRC_TABLE[(c ^ b) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
function chunk(type, data) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length);
  const td = Buffer.concat([Buffer.from(type), data]);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(td));
  return Buffer.concat([len, td, crc]);
}
function png(size, rgba) {
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(size, 0);
  ihdr.writeUInt32BE(size, 4);
  ihdr[8] = 8; ihdr[9] = 6; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
  const raw = Buffer.alloc(size * (size * 4 + 1));
  for (let y = 0; y < size; y++) {
    raw[y * (size * 4 + 1)] = 0;
    rgba.copy(raw, y * (size * 4 + 1) + 1, y * size * 4, (y + 1) * size * 4);
  }
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk("IHDR", ihdr), chunk("IDAT", deflateSync(raw, { level: 9 })), chunk("IEND", Buffer.alloc(0)),
  ]);
}

// Signed distance to a rounded rectangle centred at (cx, cy).
function sdRoundRect(x, y, cx, cy, hw, hh, r) {
  const qx = Math.abs(x - cx) - (hw - r);
  const qy = Math.abs(y - cy) - (hh - r);
  return Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) - r;
}
const cover = (d) => Math.min(1, Math.max(0, 0.5 - d));

function draw(size, maskable) {
  const buf = Buffer.alloc(size * size * 4);
  const s = size / 512;
  const c = size / 2;
  // Maskable icons get cropped to a circle by the launcher, so keep the art in the inner 80%.
  const k = maskable ? 0.8 : 1;
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      const px = x + 0.5, py = y + 0.5;
      // Tile: full bleed for maskable, rounded square otherwise.
      const tile = maskable ? 1 : cover(sdRoundRect(px, py, c, c, 256 * s, 256 * s, 112 * s));
      const t = py / size;
      let r = 18 - 10 * t, g = 18 - 10 * t, b = 24 - 14 * t;
      // Island pill.
      const pill = cover(sdRoundRect(px, py, c, c, 190 * s * k, 66 * s * k, 66 * s * k));
      const rim = cover(sdRoundRect(px, py, c, c, 192 * s * k, 68 * s * k, 68 * s * k)) - pill;
      r = r * (1 - rim) + 52 * rim; g = g * (1 - rim) + 52 * rim; b = b * (1 - rim) + 62 * rim;
      r *= 1 - pill; g *= 1 - pill; b *= 1 - pill;
      // Accent dot (left) and a light "text" bar (right) inside the pill.
      const dot = cover(Math.hypot(px - (c - 108 * s * k), py - c) - 34 * s * k);
      r += (76 - r) * dot; g += (201 - g) * dot; b += (240 - b) * dot;
      const bar = cover(sdRoundRect(px, py, c + 46 * s * k, c, 92 * s * k, 14 * s * k, 14 * s * k));
      r += (240 - r) * bar; g += (240 - g) * bar; b += (244 - b) * bar;
      const i = (y * size + x) * 4;
      buf[i] = Math.round(r); buf[i + 1] = Math.round(g); buf[i + 2] = Math.round(b);
      buf[i + 3] = Math.round(255 * tile);
    }
  }
  return png(size, buf);
}

writeFileSync(join(outDir, "icon-192.png"), draw(192, false));
writeFileSync(join(outDir, "icon-512.png"), draw(512, false));
writeFileSync(join(outDir, "icon-maskable-512.png"), draw(512, true));
console.log("icons written to", outDir);
