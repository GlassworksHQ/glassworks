// Whether two of the emulator's screenshots show a visible difference. Node only: no image library, no writes.
import { inflateSync } from 'node:zlib';

const SIGNATURE = '89504e470d0a1a0a';

/** The pixels of an 8-bit RGB or RGBA [png] without interlacing, the kind `screencap` and Android's encoder write. */
export function decodePng(png) {
  if (png.subarray(0, 8).toString('hex') !== SIGNATURE) throw new Error('not a PNG');
  let head = null;
  const parts = [];
  for (let at = 8; at + 8 <= png.length;) {
    const size = png.readUInt32BE(at);
    const type = png.toString('latin1', at + 4, at + 8);
    const data = png.subarray(at + 8, at + 8 + size);
    if (type === 'IHDR') head = { width: data.readUInt32BE(0), height: data.readUInt32BE(4), depth: data[8], color: data[9], interlace: data[12] };
    if (type === 'IDAT') parts.push(data);
    at += size + 12;
  }
  const bpp = { 2: 3, 6: 4 }[head?.color];
  if (!bpp || head.depth !== 8 || head.interlace) throw new Error('a PNG this reader does not know');
  const { width, height } = head;
  const stride = width * bpp;
  const raw = inflateSync(Buffer.concat(parts), { maxOutputLength: (stride + 1) * height });
  if (raw.length !== (stride + 1) * height) throw new Error('a cut PNG');
  const px = Buffer.alloc(stride * height);
  for (let y = 0; y < height; y++) {
    const from = y * (stride + 1);
    const row = y * stride;
    const filter = raw[from];
    for (let i = 0; i < stride; i++) {
      const left = i >= bpp ? px[row + i - bpp] : 0;
      const up = y ? px[row + i - stride] : 0;
      let add = 0;
      if (filter === 1) add = left;
      else if (filter === 2) add = up;
      else if (filter === 3) add = (left + up) >> 1;
      else if (filter === 4) {
        const corner = y && i >= bpp ? px[row + i - stride - bpp] : 0;
        const p = left + up - corner;
        const [a, b, c] = [Math.abs(p - left), Math.abs(p - up), Math.abs(p - corner)];
        add = a <= b && a <= c ? left : b <= c ? up : corner;
      } else if (filter) throw new Error('a PNG filter that does not exist');
      px[row + i] = raw[from + 1 + i] + add;
    }
  }
  return { width, height, bpp, px };
}

/** Whether any color of any pixel is more than [tolerance] of 255 apart, or the sizes differ. One that can't be read differs. */
export function pixelsDiffer(a, b, tolerance = 8) {
  if (a.equals(b)) return false;
  let x, y;
  try {
    [x, y] = [decodePng(a), decodePng(b)];
  } catch {
    return true;
  }
  if (x.width !== y.width || x.height !== y.height) return true;
  for (let i = 0, j = 0; i < x.px.length; i += x.bpp, j += y.bpp) {
    for (let k = 0; k < 3; k++) if (Math.abs(x.px[i + k] - y.px[j + k]) > tolerance) return true;
  }
  return false;
}
