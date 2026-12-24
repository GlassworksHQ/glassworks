// SPDX-License-Identifier: MIT
// What a .gwp says it is, read from the zip itself: its manifest.json, and the key line of its SIGNATURE. It verifies
// nothing: the marketplace and the panel do.
import { inflateRawSync } from 'node:zlib';
import { stop } from './panel.ts';

/** Larger than either file may be (shard-format's own limits). */
const MOST = 1024 * 1024;

/** One file of the zip [bytes], or an Error for a person. */
export function unzip(bytes: Buffer, name: string): Buffer {
  const broken = () => stop("That isn't a shard package.");
  try {
    const end = bytes.lastIndexOf(Buffer.from('PK\x05\x06', 'latin1'));
    if (end < 0) throw broken();
    let at = bytes.readUInt32LE(end + 16);
    for (let n = bytes.readUInt16LE(end + 10); n > 0; n--) {
      if (bytes.readUInt32LE(at) !== 0x02014b50) throw broken();
      const length = bytes.readUInt16LE(at + 28);
      if (bytes.toString('utf8', at + 46, at + 46 + length) === name) {
        const local = bytes.readUInt32LE(at + 42);
        const from = local + 30 + bytes.readUInt16LE(local + 26) + bytes.readUInt16LE(local + 28);
        const data = bytes.subarray(from, from + bytes.readUInt32LE(at + 20));
        return bytes.readUInt16LE(at + 10) === 0 ? data : inflateRawSync(data, { maxOutputLength: MOST });
      }
      at += 46 + length + bytes.readUInt16LE(at + 30) + bytes.readUInt16LE(at + 32);
    }
  } catch (e) {
    // Offsets that lead outside it, or data that doesn't inflate.
    if (e instanceof RangeError || (e as NodeJS.ErrnoException).code?.startsWith('Z_')) throw broken();
    throw e;
  }
  throw broken();
}

/** The package's manifest, and the public key it's signed with. */
export function facts(bytes: Buffer): { manifest: Partial<Record<string, unknown>>; key: string } {
  const key = /^key (.+)$/m.exec(unzip(bytes, 'SIGNATURE').toString('latin1'))?.[1] ?? '';
  return { manifest: JSON.parse(unzip(bytes, 'manifest.json').toString('utf8')) as Partial<Record<string, unknown>>, key };
}
