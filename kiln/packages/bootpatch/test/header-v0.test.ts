import { createHash } from 'node:crypto';
import { gzipSync } from 'node:zlib';
import { expect, it } from 'vitest';
import { readBootImage, repackBootImage } from '../src/bootimage';
import { isMagiskPatched } from '../src/index';
import { bootImage, cpioNewc, pattern, S_IFREG } from './vectors/synth';

function image(ramdisk: Uint8Array, avb = false) {
  return bootImage({ version: 0, pageSize: 2048, kernel: pattern(5000, 1), second: pattern(3030, 2),
    ramdisk, id: 'sha1', size: 65536, avb });
}

it('requires explicit v0 selection and hashes only the three v0 blocks', async () => {
  const raw = image(gzipSync('initial'));
  raw.fill(0xab, 1632, 1660);
  expect(() => readBootImage(raw)).toThrow(/header version/);
  const b = readBootImage(raw, 0);
  const ramdisk = new Uint8Array(gzipSync(pattern(6000, 3)));
  const out = await repackBootImage(b, ramdisk);
  const parsed = readBootImage(out, 0);
  expect(parsed.kernel).toEqual(b.kernel);
  expect(parsed.ramdisk).toEqual(ramdisk);
  expect(parsed.second).toEqual(b.second);
  expect(out.slice(1632, 1660)).toEqual(raw.slice(1632, 1660));
  const hash = createHash('sha1');
  for (const block of [b.kernel, ramdisk, b.second]) {
    const size = Buffer.alloc(4);
    size.writeUInt32LE(block.length);
    hash.update(block).update(size);
  }
  expect(Buffer.from(out.slice(576, 596))).toEqual(hash.digest());
});

it('rejects v0 with AVB or unaccounted trailing bytes', () => {
  expect(() => readBootImage(image(gzipSync('test'), true), 0)).toThrow(/AVB/);
  const raw = image(gzipSync('test'));
  raw[raw.length - 1] = 1;
  expect(() => readBootImage(raw, 0)).toThrow(/last block/);
});

it('accepts 0 to 3 trailing zero alignment bytes on 4-byte-aligned v0 ramdisks while still checking gzip integrity', async () => {
  const byMod = new Map<number, Uint8Array>();
  for (let n = 1; n < 400 && byMod.size < 4; n++) {
    const gzip = new Uint8Array(gzipSync(cpioNewc([{ name: 'init', mode: S_IFREG | 0o755, data: pattern(n, 1) }])));
    if (!byMod.has(gzip.length % 4)) byMod.set(gzip.length % 4, gzip);
  }
  expect(byMod.size).toBe(4);
  for (const [mod, gzip] of byMod) {
    const pad = (4 - mod) % 4;
    const padded = new Uint8Array(gzip.length + pad);
    padded.set(gzip);
    expect(padded.length % 4).toBe(0);
    await expect(isMagiskPatched(image(padded), 0)).resolves.toBe(false);
    if (pad > 0) {
      // Non-zero trailing alignment byte is refused.
      padded[padded.length - 1] = 1;
      await expect(isMagiskPatched(image(padded), 0)).rejects.toThrow(/gunzip/);
      padded[padded.length - 1] = 0;
    }
    // Flipped CRC byte inside the gzip trailer is still refused.
    padded[gzip.length - 8] = padded[gzip.length - 8]! ^ 1;
    await expect(isMagiskPatched(image(padded), 0)).rejects.toThrow(/gunzip/);
  }
});
