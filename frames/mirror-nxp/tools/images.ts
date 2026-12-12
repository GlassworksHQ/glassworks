// The NXP Mirror's eMMC user area has 512-byte sectors. We accept only complete raw disk images.
import { parseGpt } from '../../../kiln/packages/rockusb/src/gpt.ts';

export type Part = 'super' | 'boot_a';
export const parts: Part[] = ['super', 'boot_a'];
export const MiB = 1024 ** 2;
export const chunkSize = 2 * MiB;
export type Range = { start: number; size: number };
export class Problem extends Error {}

export function validSize(part: Part, size: number) {
  return Number.isSafeInteger(size) && size % 512 === 0 &&
    (part === 'boot_a' ? size === 64 * MiB : size >= 256 * MiB && size <= 12 * 1024 * MiB);
}

export function checkHeader(part: Part, data: Uint8Array) {
  const v = new DataView(data.buffer, data.byteOffset, data.byteLength);
  // AOSP liblp/metadata_format.h: 4 KiB reserved, two geometry blocks, then primary metadata.
  const ok = data.length >= 16384 && (part === 'boot_a'
    ? new TextDecoder().decode(data.subarray(0, 8)) === 'ANDROID!'
    : v.getUint32(4096, true) === 0x616c4467 && v.getUint32(8192, true) === 0x616c4467 &&
      v.getUint32(12288, true) === 0x414c5030);
  if (!ok) throw new Problem('Unexpected Android image header. Check that this is a raw stock Mirror 1.1 image.');
}

export function layout(head: Uint8Array, size: number): Record<Part, Range> {
  const bad = new Problem('Expected a complete, uncompressed Mirror 1.1 user-area image with a valid partition table.');
  if (size % 512 || size < 13 * 1024 * MiB || size > 17 * 1024 * MiB) throw bad;
  let gpt;
  try { gpt = parseGpt(head); } catch { throw bad; }
  const h = new DataView(head.buffer, head.byteOffset + 512);
  const { partitionEntryLba, numberOfEntries, entrySize } = gpt.header;
  const tableSize = Math.ceil(numberOfEntries * entrySize / 512);
  const first = Number(h.getBigUint64(40, true));
  const last = Number(h.getBigUint64(48, true));
  if (h.getBigUint64(24, true) !== 1n || Number(h.getBigUint64(32, true)) !== size / 512 - 1 ||
      partitionEntryLba < 2 || first < partitionEntryLba + tableSize || last >= size / 512 - 1 - tableSize) throw bad;
  const ranges = new Map<string, Range>();
  let next = first;
  for (const p of gpt.partitions.sort((a, b) => a.startLba - b.startLba)) {
    if (p.startLba < next || p.endLba > last || ranges.has(p.name)) throw bad;
    ranges.set(p.name, { start: p.startLba * 512, size: p.bytes });
    next = p.endLba + 1;
  }
  const boot = ranges.get('boot_a');
  const system = ranges.get('super');
  if (!ranges.has('userdata') || !ranges.has('boot_b') || !boot || !system ||
      !validSize('super', system.size) || !validSize('boot_a', boot.size)) throw bad;
  return { super: system, boot_a: boot };
}
