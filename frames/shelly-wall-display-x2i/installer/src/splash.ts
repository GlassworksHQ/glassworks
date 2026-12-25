// Builds all four Rockchip U-Boot RSCE orientation splashes (logo.bmp, logo90.bmp, logo180.bmp, logo270.bmp)
// from a single 8-bit indexed landscape-rotated (90° CW) bootlogo.bmp so U-Boot matches Android's
// accelerometer-selected display orientation (0° / 90° / 180° / 270°) without shipping 4 separate branding assets.
import { checkSplashBmp } from '@glassworks/bootpatch';

interface DecodedBmp {
  width: number;
  height: number;
  header: Uint8Array; // 14-byte file header + DIB header + palette
  pixels: Uint8Array; // top-down, 1 byte per pixel (palette index)
}

function decode8BitBmp(bmp: Uint8Array): DecodedBmp {
  const info = checkSplashBmp(bmp);
  if (info.bpp !== 8) {
    throw new Error(`Expected 8-bit indexed BMP, got ${info.bpp}-bit.`);
  }
  const v = new DataView(bmp.buffer, bmp.byteOffset, bmp.byteLength);
  const pixelOffset = v.getUint32(10, true);
  const { width, height, compression, topDown } = info;
  const pixels = new Uint8Array(width * height);

  if (compression === 0) {
    const stride = (width + 3) & ~3;
    for (let row = 0; row < height; row++) {
      const dstY = topDown ? row : height - 1 - row;
      const srcOff = pixelOffset + row * stride;
      pixels.set(bmp.subarray(srcOff, srcOff + width), dstY * width);
    }
  } else {
    // BI_RLE8
    let i = pixelOffset;
    let x = 0;
    let row = 0;
    while (i + 1 < bmp.length) {
      const n = v.getUint8(i);
      const b = v.getUint8(i + 1);
      i += 2;
      if (n > 0) {
        if (row < height) {
          const dstY = topDown ? row : height - 1 - row;
          const end = Math.min(width, x + n);
          pixels.fill(b, dstY * width + x, dstY * width + end);
        }
        x += n;
      } else if (b === 0) {
        x = 0;
        row++;
      } else if (b === 1) {
        break;
      } else if (b === 2) {
        if (i + 1 >= bmp.length) break;
        x += v.getUint8(i);
        row += v.getUint8(i + 1);
        i += 2;
      } else {
        // Absolute run of `b` literal bytes, padded to an even byte count.
        const avail = Math.min(b, bmp.length - i);
        if (row < height && x < width) {
          const dstY = topDown ? row : height - 1 - row;
          const copy = Math.min(avail, width - x);
          pixels.set(bmp.subarray(i, i + copy), dstY * width + x);
        }
        x += b;
        i += b + (b & 1);
      }
    }
  }

  return { width, height, header: bmp.subarray(0, pixelOffset), pixels };
}

function encodeRle8Bmp(header: Uint8Array, width: number, height: number, pixels: Uint8Array): Uint8Array {
  const pv = new DataView(pixels.buffer, pixels.byteOffset, pixels.byteLength);
  const chunks: number[] = [];
  for (let y = height - 1; y >= 0; y--) {
    const rowStart = y * width;
    let x = 0;
    while (x < width) {
      const val = pv.getUint8(rowStart + x);
      let run = 1;
      while (run < 255 && x + run < width && pv.getUint8(rowStart + x + run) === val) {
        run++;
      }
      chunks.push(run, val);
      x += run;
    }
    chunks.push(0, 0); // EOL
  }
  chunks.push(0, 1); // EOF

  const out = new Uint8Array(header.length + chunks.length);
  out.set(header, 0);
  out.set(chunks, header.length);
  const v = new DataView(out.buffer, out.byteOffset, out.byteLength);
  v.setUint32(2, out.length, true); // bfSize
  v.setUint32(10, header.length, true); // bfOffBits
  v.setInt32(18, width, true); // biWidth
  v.setInt32(22, height, true); // biHeight (positive = bottom-up)
  v.setUint16(28, 8, true); // biBitCount
  v.setUint32(30, 1, true); // BI_RLE8
  v.setUint32(34, chunks.length, true); // biSizeImage
  checkSplashBmp(out);
  return out;
}

function rotate180(src: Uint8Array, w: number, h: number): Uint8Array {
  const dst = new Uint8Array(w * h);
  const sv = new DataView(src.buffer, src.byteOffset, src.byteLength);
  const dv = new DataView(dst.buffer, dst.byteOffset, dst.byteLength);
  for (let y = 0; y < h; y++) {
    const srcRow = (h - 1 - y) * w;
    const dstRow = y * w;
    for (let x = 0; x < w; x++) {
      dv.setUint8(dstRow + x, sv.getUint8(srcRow + (w - 1 - x)));
    }
  }
  return dst;
}

/** Crops the centered s×s square and rotates it 90° CCW (turns a 90° CW landscape splash into upright 0° portrait). */
function centerSquareCcw(src: Uint8Array, w: number, h: number): { size: number; pixels: Uint8Array } {
  const s = Math.min(w, h);
  const x0 = (w - s) >> 1;
  const y0 = (h - s) >> 1;
  const dst = new Uint8Array(s * s);
  const sv = new DataView(src.buffer, src.byteOffset, src.byteLength);
  const dv = new DataView(dst.buffer, dst.byteOffset, dst.byteLength);
  for (let dy = 0; dy < s; dy++) {
    const sx = x0 + s - 1 - dy;
    const dstRow = dy * s;
    for (let dx = 0; dx < s; dx++) {
      dv.setUint8(dstRow + dx, sv.getUint8((y0 + dx) * w + sx));
    }
  }
  return { size: s, pixels: dst };
}

/** Crops the centered s×s square and rotates it 90° CW (turns a 90° CW landscape splash into flipped 180° portrait). */
function centerSquareCw(src: Uint8Array, w: number, h: number): { size: number; pixels: Uint8Array } {
  const s = Math.min(w, h);
  const x0 = (w - s) >> 1;
  const y0 = (h - s) >> 1;
  const dst = new Uint8Array(s * s);
  const sv = new DataView(src.buffer, src.byteOffset, src.byteLength);
  const dv = new DataView(dst.buffer, dst.byteOffset, dst.byteLength);
  for (let dy = 0; dy < s; dy++) {
    const sx = x0 + dy;
    const dstRow = dy * s;
    for (let dx = 0; dx < s; dx++) {
      dv.setUint8(dstRow + dx, sv.getUint8((y0 + s - 1 - dx) * w + sx));
    }
  }
  return { size: s, pixels: dst };
}

/**
 * Derives all four X2i U-Boot orientation BMPs from `bootlogo.bmp` (which is stored rotated 90° CW, matching
 * `logo90.bmp` / `ORIENTATION_90`):
 * - `logo90.bmp`:  original 720×1440 (90° CW, `ORIENTATION_90`)
 * - `logo270.bmp`: 180° rotated 720×1440 (90° CCW, `ORIENTATION_270`)
 * - `logo.bmp`:    center 720×720 rotated 90° CCW (0° upright portrait)
 * - `logo180.bmp`: center 720×720 rotated 90° CW (180° flipped portrait)
 */
export function buildX2iSplashes(bmp90: Uint8Array): Record<'logo.bmp' | 'logo90.bmp' | 'logo180.bmp' | 'logo270.bmp', Uint8Array> {
  const { width, height, header, pixels } = decode8BitBmp(bmp90);
  const rot270 = encodeRle8Bmp(header, width, height, rotate180(pixels, width, height));
  const sq0 = centerSquareCcw(pixels, width, height);
  const rot0 = encodeRle8Bmp(header, sq0.size, sq0.size, sq0.pixels);
  const sq180 = centerSquareCw(pixels, width, height);
  const rot180 = encodeRle8Bmp(header, sq180.size, sq180.size, sq180.pixels);
  return {
    'logo.bmp': rot0,
    'logo90.bmp': bmp90,
    'logo180.bmp': rot180,
    'logo270.bmp': rot270,
  };
}
