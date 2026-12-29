import { describe, expect, it } from 'vitest';
import {
  INTERRUPTED_BLOCK_BYTES, INTERRUPTED_HASH_BYTES, INTERRUPTED_MAX_TORN_BLOCKS,
  blockHashes, isInterruptedRestore, maxTornBlocks,
} from '../src/interrupted';

const BLK = INTERRUPTED_BLOCK_BYTES;

/** Build an `n`-block image (plus optional tail bytes) where block `i` is uniquely tagged by `tag` and `i`. */
function makeBlocks(blocks: number, tag: number, tail = 0): Uint8Array {
  const out = new Uint8Array(blocks * BLK + tail);
  const total = Math.ceil(out.length / BLK);
  for (let i = 0; i < total; i++) {
    const start = i * BLK;
    const end = Math.min(start + BLK, out.length);
    out.fill((tag + i * 17) & 0xff, start, end);
    out[start] = tag & 0xff;
    if (start + 1 < end) out[start + 1] = i & 0xff;
  }
  return out;
}

/** Build an image with `prefix` blocks from `backup`, `torn` torn blocks filled with `fillByte`, and the rest from `before`. */
function splice(backup: Uint8Array, before: Uint8Array, prefixBlocks: number, tornBlocks: number, fillByte = 0xee): Uint8Array {
  const out = before.slice();
  const prefixEnd = Math.min(prefixBlocks * BLK, out.length);
  out.set(backup.subarray(0, prefixEnd), 0);
  const tornEnd = Math.min((prefixBlocks + tornBlocks) * BLK, out.length);
  out.fill(fillByte, prefixEnd, tornEnd);
  return out;
}

describe('interrupted restore block-hash proof (interrupted.ts)', () => {
  it('blockHashes hashes each 64 KiB block (including a shorter last block) truncated to 16 bytes (32 hex chars)', async () => {
    const img = makeBlocks(3, 0x10, 1234);
    const hashes = await blockHashes(img);
    expect(hashes).toHaveLength(4);
    for (const h of hashes) {
      expect(h).toMatch(/^[0-9a-f]{32}$/);
      expect(h.length).toBe(INTERRUPTED_HASH_BYTES * 2);
    }
    expect(new Set(hashes).size).toBe(4);
    expect(await blockHashes(new Uint8Array(0))).toEqual([]);
  });

  it('accepts stops in the first, a middle, and the last block (with or without a shorter tail)', async () => {
    for (const tail of [0, 4096]) {
      const beforeImg = makeBlocks(24, 0x11, tail);
      const backupImg = makeBlocks(24, 0x88, tail);
      const before = await blockHashes(beforeImg);
      const n = before.length;

      // First block torn
      const atFirst = splice(backupImg, beforeImg, 0, 1);
      expect(await isInterruptedRestore(atFirst, backupImg, before, beforeImg.length)).toBe(true);

      // Middle block torn
      const atMid = splice(backupImg, beforeImg, 10, 1);
      expect(await isInterruptedRestore(atMid, backupImg, before, beforeImg.length)).toBe(true);

      // Last block torn
      const atLast = splice(backupImg, beforeImg, n - 1, 1);
      expect(await isInterruptedRestore(atLast, backupImg, before, beforeImg.length)).toBe(true);
    }
  });

  it('accepts torn spots of 0, 1, and 16 blocks (including erased 0x00 / 0xFF) and rejects 17 torn blocks', async () => {
    const beforeImg = makeBlocks(64, 0x22);
    const backupImg = makeBlocks(64, 0x77);
    const before = await blockHashes(beforeImg);

    expect(await isInterruptedRestore(splice(backupImg, beforeImg, 8, 0), backupImg, before, beforeImg.length)).toBe(true);
    expect(await isInterruptedRestore(splice(backupImg, beforeImg, 8, 1), backupImg, before, beforeImg.length)).toBe(true);
    expect(await isInterruptedRestore(splice(backupImg, beforeImg, 8, INTERRUPTED_MAX_TORN_BLOCKS), backupImg, before, beforeImg.length)).toBe(true);
    // Erased (all 0x00 or all 0xFF) blocks count as torn inside the exact same 16-block limit
    expect(await isInterruptedRestore(splice(backupImg, beforeImg, 8, 16, 0x00), backupImg, before, beforeImg.length)).toBe(true);
    expect(await isInterruptedRestore(splice(backupImg, beforeImg, 8, 16, 0xff), backupImg, before, beforeImg.length)).toBe(true);
    expect(await isInterruptedRestore(splice(backupImg, beforeImg, 8, 17, 0x00), backupImg, before, beforeImg.length)).toBe(false);
    expect(await isInterruptedRestore(splice(backupImg, beforeImg, 8, 17, 0xff), backupImg, before, beforeImg.length)).toBe(false);
    expect(await isInterruptedRestore(splice(backupImg, beforeImg, 8, INTERRUPTED_MAX_TORN_BLOCKS + 1), backupImg, before, beforeImg.length)).toBe(false);
  });

  it('allows a smaller torn spot on a small image, so another panel is never taken for a stopped restore', async () => {
    expect([4, 8, 16, 64, 256, 640].map(maxTornBlocks)).toEqual([1, 2, 4, 16, 16, 16]);
    for (const n of [4, 8, 16]) {
      const beforeImg = makeBlocks(n, 0x21);
      const backupImg = makeBlocks(n, 0x91);
      const before = await blockHashes(beforeImg);
      const most = maxTornBlocks(n);
      expect(await isInterruptedRestore(splice(backupImg, beforeImg, 1, most), backupImg, before, beforeImg.length)).toBe(true);
      expect(await isInterruptedRestore(splice(backupImg, beforeImg, 1, most + 1), backupImg, before, beforeImg.length)).toBe(false);
      expect(await isInterruptedRestore(makeBlocks(n, 0x55), backupImg, before, beforeImg.length)).toBe(false);
    }
  });

  it('rejects two separated torn spots, wrong block order, different lengths, and nothing written; accepts all written', async () => {
    const beforeImg = makeBlocks(32, 0x33);
    const backupImg = makeBlocks(32, 0x99);
    const before = await blockHashes(beforeImg);

    // Two torn spots too far apart (block 2 and block 20: a span of 19)
    const twoTorn = beforeImg.slice();
    twoTorn.set(backupImg.subarray(0, 2 * BLK), 0);
    twoTorn.fill(0xaa, 2 * BLK, 3 * BLK);
    twoTorn.fill(0xbb, 20 * BLK, 21 * BLK);
    expect(await isInterruptedRestore(twoTorn, backupImg, before, beforeImg.length)).toBe(false);

    // Wrong order: before at the front, backup at the back
    const reversed = backupImg.slice();
    reversed.set(beforeImg.subarray(0, 16 * BLK), 0);
    expect(await isInterruptedRestore(reversed, backupImg, before, beforeImg.length)).toBe(false);

    // Different lengths (installed vs backup, before hash count, or exact byte length)
    expect(await isInterruptedRestore(makeBlocks(31, 0x99), backupImg, before)).toBe(false);
    expect(await isInterruptedRestore(beforeImg, backupImg, before.slice(0, -1))).toBe(false);
    expect(await isInterruptedRestore(splice(backupImg, beforeImg, 5, 1), backupImg, before, beforeImg.length - 512)).toBe(false);

    // Nothing written (installed === before)
    expect(await isInterruptedRestore(beforeImg.slice(), backupImg, before, beforeImg.length)).toBe(false);

    // All written (installed === backup, and backup !== before)
    expect(await isInterruptedRestore(backupImg.slice(), backupImg, before, beforeImg.length)).toBe(true);

    // All written when backup === before (nothing actually changed from before)
    expect(await isInterruptedRestore(beforeImg.slice(), beforeImg.slice(), before, beforeImg.length)).toBe(false);
  });

  it('counts blocks equal in both backup and before for either side', async () => {
    const beforeImg = makeBlocks(24, 0x44);
    const backupImg = makeBlocks(24, 0xaa);
    // Make blocks 5..12 identical in both images (e.g. unchanged kernel pages or zero padding)
    backupImg.set(beforeImg.subarray(5 * BLK, 13 * BLK), 5 * BLK);
    const before = await blockHashes(beforeImg);

    // Stop cleanly inside the shared region (blocks 0..4 written from backup, 5..12 match both, 13..23 match before)
    const stoppedInShared = splice(backupImg, beforeImg, 5, 0);
    expect(await isInterruptedRestore(stoppedInShared, backupImg, before, beforeImg.length)).toBe(true);
  });

  it('accepts a second stop both earlier and later than the first when before is updated to the half-written boot', async () => {
    const initialImg = makeBlocks(32, 0x15);
    const backupImg = makeBlocks(32, 0x85);
    const before1 = await blockHashes(initialImg);

    // First stop at block 12 (block 12 torn)
    const half1 = splice(backupImg, initialImg, 12, 1, 0xd1);
    expect(await isInterruptedRestore(half1, backupImg, before1, initialImg.length)).toBe(true);

    // On Continue, before2 is recorded from half1
    const before2 = await blockHashes(half1);

    // Second stop EARLIER than first (block 4 torn; block 12 still has half1's torn bytes)
    const half2Earlier = splice(backupImg, half1, 4, 1, 0xd2);
    expect(await isInterruptedRestore(half2Earlier, backupImg, before2, half1.length)).toBe(true);

    // Second stop LATER than first (block 22 torn)
    const half2Later = splice(backupImg, half1, 22, 1, 0xd3);
    expect(await isInterruptedRestore(half2Later, backupImg, before2, half1.length)).toBe(true);
  });
});
