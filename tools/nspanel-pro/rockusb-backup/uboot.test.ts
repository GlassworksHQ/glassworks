// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// Off-device checks for the U-Boot read-wall patch, against the simulated Loader. The U-Boot here is
// synthetic: made-up payload bytes with the guard's instruction words placed in them, sealed the way
// the real header is. No vendor bytes. Run:
//   node --experimental-transform-types tools/nspanel-pro/rockusb-backup/uboot.test.ts
import { createHash } from 'node:crypto';
import assert from 'node:assert/strict';
import { RockUsbDevice, Opcode } from '../../../kiln/packages/rockusb/src/index.ts';
import { FakeRockUsbDevice } from '../../../kiln/packages/rockusb/test/fakes.ts';
import {
  COPY_A_LBA, COPY_B_LBA, COPY_SECTORS, STOCK_PAYLOAD_SHA256,
  changedSectors, parseLoader, patch, readUboot, restore, rkCrc32, sealValid,
} from './uboot.ts';

let passed = 0;
async function check(name: string, fn: () => Promise<void> | void): Promise<void> {
  await fn();
  passed++;
  console.log(`ok - ${name}`);
}

const SIZE = 120_000; // payload bytes
const GUARD = 0xe9b4; // same payload offset as the real one, so the patch lands in sector 120
const LOAD = 0x200000;

/** A sealed synthetic "LOADER  " copy, 2 MiB, with the guard pattern once. */
function buildStock(guards = 1): { copy: Uint8Array; pin: string } {
  const copy = new Uint8Array(COPY_SECTORS * 512);
  copy.set(new TextEncoder().encode('LOADER  '), 0);
  const v = new DataView(copy.buffer);
  v.setUint32(16, LOAD, true);
  v.setUint32(20, SIZE, true);
  v.setUint32(28, 32, true);
  for (let i = 0; i < SIZE; i++) copy[2048 + i] = (i * 197 + 11) & 0xff;
  const put = (off: number, words: number[]) => words.forEach((w, k) => v.setUint32(2048 + off + k * 4, w, true));
  for (let g = 0; g < guards; g++) {
    const off = GUARD + g * 0x400;
    put(off - 4, [0xf140409f /* cmp x4, #16, lsl #12 */, 0x54000149 /* b.ls #40 */, 0xaa0203f3, 0x52801981 /* mov w1, #0xcc */]);
  }
  const payload = copy.subarray(2048, 2048 + SIZE);
  const tail = Buffer.alloc(12);
  tail.writeUInt32LE(LOAD, 0); tail.writeUInt32LE(SIZE, 4); tail.writeUInt32LE(32, 8);
  const hash = createHash('sha256').update(payload).update(tail).digest();
  v.setUint32(24, rkCrc32(payload), true);
  copy.set(hash, 32);
  return { copy, pin: hash.toString('hex') };
}

async function panel(a: Uint8Array, b: Uint8Array, faults = {}): Promise<{ t: FakeRockUsbDevice; dev: RockUsbDevice; writes: number[] }> {
  const t = new FakeRockUsbDevice({ totalSectors: 40_000 });
  const dev = new RockUsbDevice(t);
  await dev.writeLba(COPY_A_LBA, a);
  await dev.writeLba(COPY_B_LBA, b);
  t.faults = faults;
  // Record every write's LBA range from here on.
  const writes: number[] = [];
  const orig = t.bulkOut.bind(t);
  t.bulkOut = async (data: Uint8Array) => {
    if (data.length === 31 && data[15] === Opcode.WriteLba) {
      const lba = (data[17]! << 24) | (data[18]! << 16) | (data[19]! << 8) | data[20]!;
      const n = (data[22]! << 8) | data[23]!;
      for (let i = 0; i < n; i++) writes.push(lba + i);
    }
    return orig(data);
  };
  return { t, dev, writes };
}

const quiet = () => {};

await check('Rockchip CRC-32 matches a known vector', () => {
  // "123456789" under poly 0x04C10DB7, MSB-first, init 0, no xorout.
  assert.equal(rkCrc32(new TextEncoder().encode('123456789')).toString(16), (() => {
    let c = 0;
    for (const x of new TextEncoder().encode('123456789')) {
      c ^= x << 24;
      for (let k = 0; k < 8; k++) c = c & 0x80000000 ? ((c << 1) ^ 0x04c10db7) >>> 0 : (c << 1) >>> 0;
    }
    return (c >>> 0).toString(16);
  })());
});

await check('the shipped pin is the analyzed U-Boot', () => {
  assert.equal(STOCK_PAYLOAD_SHA256, '38b96a1b8173c1e2fe0901b690aaec9305fa69552fe40bb7e98fb1ba9245f539');
});

await check('stock copies read as stock, with the guard found', async () => {
  const { copy, pin } = buildStock();
  assert.ok(await sealValid(copy));
  const { dev } = await panel(copy, copy);
  const st = await readUboot(dev, pin);
  assert.equal(st.a, 'stock'); assert.equal(st.b, 'stock'); assert.equal(st.guard, GUARD);
});

await check('patch writes exactly two sectors of Copy A, code first, header last, and never Copy B', async () => {
  const { copy, pin } = buildStock();
  const { dev, writes } = await panel(copy, copy);
  await patch(dev, quiet, pin);
  assert.deepEqual(writes, [COPY_A_LBA + Math.floor((2048 + GUARD) / 512), COPY_A_LBA]);
  const st = await readUboot(dev, pin);
  assert.equal(st.a, 'patched'); assert.equal(st.b, 'stock');
  assert.ok(await sealValid(st.copyA));
  const diff = changedSectors(copy, st.copyA);
  assert.deepEqual(diff, [0, 120]);
  assert.equal(new DataView(st.copyA.buffer).getUint32(2048 + GUARD, true), 0x1400000a);
});

await check('restore brings Copy A back byte-identical to stock', async () => {
  const { copy, pin } = buildStock();
  const { dev } = await panel(copy, copy);
  await patch(dev, quiet, pin);
  await restore(dev, quiet, pin);
  const a = await dev.readLba(COPY_A_LBA, COPY_SECTORS);
  assert.ok(Buffer.from(a).equals(Buffer.from(copy)));
});

await check('patch twice is a no-op the second time; restore on stock writes nothing', async () => {
  const { copy, pin } = buildStock();
  const p = await panel(copy, copy);
  await patch(p.dev, quiet, pin);
  const before = p.writes.length;
  await assert.rejects(patch(p.dev, quiet, pin), /both must be stock/);
  assert.equal(p.writes.length, before);
  const q = await panel(copy, copy);
  await restore(q.dev, quiet, pin);
  assert.equal(q.writes.length, 0);
});

await check('refuses an unknown U-Boot (pin mismatch) without writing', async () => {
  const { copy } = buildStock();
  const { dev, writes } = await panel(copy, copy);
  await assert.rejects(patch(dev, quiet), /both must be stock/); // default pin = the real one
  assert.equal(writes.length, 0);
});

await check('refuses when the guard occurs twice', async () => {
  const { copy, pin } = buildStock(2);
  const { dev, writes } = await panel(copy, copy);
  await assert.rejects(patch(dev, quiet, pin));
  assert.equal(writes.length, 0);
});

await check('refuses when Copy B is damaged, for patch and for restore', async () => {
  const { copy, pin } = buildStock();
  const bad = copy.slice(); bad[2048 + 100] ^= 0xff;
  const { dev, writes } = await panel(copy, bad);
  await assert.rejects(patch(dev, quiet, pin), /Copy B is other/);
  await assert.rejects(restore(dev, quiet, pin), /Copy B is other/);
  assert.equal(writes.length, 0);
});

await check('a corrupted write is caught by read-back and the header is never written', async () => {
  const { copy, pin } = buildStock();
  const { dev, writes } = await panel(copy, copy, { corruptWrite: true });
  await assert.rejects(patch(dev, quiet, pin), /read-back mismatch/);
  assert.deepEqual(writes, [COPY_A_LBA + 120]); // stopped after the code sector; Copy A's seal now fails, so Copy B boots
  const b = await dev.readLba(COPY_B_LBA, COPY_SECTORS);
  assert.ok(Buffer.from(b).equals(Buffer.from(copy)));
});

await check('a patch that stopped partway reads as partial, and restore rebuilds Copy A from Copy B', async () => {
  const { copy, pin } = buildStock();
  const p = await panel(copy, copy, { corruptWrite: true });
  await assert.rejects(patch(p.dev, quiet, pin), /read-back mismatch/);
  p.t.faults = {};
  const st = await readUboot(p.dev, pin);
  assert.equal(st.a, 'partial'); assert.equal(st.b, 'stock');
  await assert.rejects(patch(p.dev, quiet, pin), /both must be stock/);
  await restore(p.dev, quiet, pin);
  const a = await p.dev.readLba(COPY_A_LBA, COPY_SECTORS);
  assert.ok(Buffer.from(a).equals(Buffer.from(copy)));
});

await check('a Copy A changed outside the patch sectors stays refused', async () => {
  const { copy, pin } = buildStock();
  const other = copy.slice(); other[2048 + 100] ^= 0xff; // payload sector 4, not one the patch writes
  const { dev, writes } = await panel(other, copy);
  assert.equal((await readUboot(dev, pin)).a, 'other');
  await assert.rejects(restore(dev, quiet, pin), /neither stock nor our patch/);
  assert.equal(writes.length, 0);
});

await check('parseLoader reads the header fields', () => {
  const { copy, pin } = buildStock();
  const h = parseLoader(copy);
  assert.equal(h.size, SIZE); assert.equal(h.loadAddr, LOAD); assert.equal(h.hash, pin); assert.equal(h.signTag, 0);
});

console.log(`\n${passed} checks passed`);
