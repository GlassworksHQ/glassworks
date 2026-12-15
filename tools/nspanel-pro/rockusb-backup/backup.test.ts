// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// Off-device checks for the backup page's core, against the simulated Loader in
// kiln/packages/rockusb/test/fakes.ts. Run:
//   node --experimental-transform-types tools/nspanel-pro/rockusb-backup/backup.test.ts
import { createHash } from 'node:crypto';
import assert from 'node:assert/strict';
import { RockUsbDevice, Opcode } from '../../../kiln/packages/rockusb/src/index.ts';
import { FakeRockUsbDevice, buildGpt } from '../../../kiln/packages/rockusb/test/fakes.ts';
import { Sha256 } from './sha256.ts';
import { inspect, streamAll, WINDOW_SECTORS } from './backup.ts';

let passed = 0;
async function check(name: string, fn: () => Promise<void> | void): Promise<void> {
  await fn();
  passed++;
  console.log(`ok - ${name}`);
}

// SHA-256 against node:crypto, across block boundaries and split updates.
await check('sha256 matches node:crypto', () => {
  for (const len of [0, 1, 55, 56, 63, 64, 65, 119, 120, 127, 128, 1000, 70_001]) {
    const data = new Uint8Array(len).map((_, i) => (i * 131 + 7) & 0xff);
    const want = createHash('sha256').update(data).digest('hex');
    assert.equal(new Sha256().update(data).digestHex(), want, `len ${len}, one update`);
    const s = new Sha256();
    for (let o = 0; o < len; o += 37) s.update(data.subarray(o, Math.min(len, o + 37)));
    assert.equal(s.digestHex(), want, `len ${len}, 37-byte updates`);
  }
});

const gpt = buildGpt([
  { name: 'uboot', startLba: 0x4000, sectors: 0x2000 },
  { name: 'boot', startLba: 0x22000, sectors: 0x10000 },
  { name: 'userdata', startLba: 0x40000, sectors: 0x8000 },
]);
const TOTAL = 0x48000 + 77; // not a multiple of the window

function fake(): FakeRockUsbDevice {
  return new FakeRockUsbDevice({ totalSectors: TOTAL, gpt });
}

/** Records every opcode the host sends, to prove the page never writes or resets. */
function spy(t: FakeRockUsbDevice): number[] {
  const seen: number[] = [];
  const orig = t.bulkOut.bind(t);
  t.bulkOut = async (data: Uint8Array) => {
    if (data.length === 31 && data[0] === 0x55 && data[1] === 0x53 && data[2] === 0x42 && data[3] === 0x43) seen.push(data[15]!);
    return orig(data);
  };
  return seen;
}

await check('inspect reads chip, size, GPT and detects the stock read wall', async () => {
  const t = fake();
  const f = await inspect(new RockUsbDevice(t));
  assert.equal(f.totalSectors, TOTAL);
  assert.equal(f.chip, '3568');
  assert.ok(Array.isArray(f.partitions));
  assert.deepEqual((f.partitions as { name: string }[]).map((p) => p.name), ['uboot', 'boot', 'userdata']);
  assert.equal(f.readWall, true, 'the fake caps reads past 32 MiB like Shelly U-Boot');
});

await check('streamAll hands every sector to the sink, in order, and hashes what it read', async () => {
  const t = fake();
  const dev = new RockUsbDevice(t);
  const parts: Uint8Array[] = [];
  let calls = 0;
  const sha = await streamAll(dev, TOTAL, async (c) => { parts.push(c.slice()); }, () => { calls++; });
  const all = Buffer.concat(parts);
  assert.equal(all.length, TOTAL * 512);
  assert.equal(calls, Math.ceil(TOTAL / WINDOW_SECTORS));
  assert.equal(sha, createHash('sha256').update(all).digest('hex'));
  // Byte-exact against a direct read of the same device.
  const direct = await dev.readLba(0, TOTAL);
  assert.ok(Buffer.from(direct).equals(all));
});

await check('a hash-only pass (no sink) gives the same hash', async () => {
  const dev = new RockUsbDevice(fake());
  const a = await streamAll(dev, TOTAL, undefined);
  const b = await streamAll(dev, TOTAL, async () => {});
  assert.equal(a, b);
});

await check('only read commands go to the device', async () => {
  const t = fake();
  const seen = spy(t);
  const dev = new RockUsbDevice(t);
  const f = await inspect(dev);
  await streamAll(dev, f.totalSectors, async () => {});
  const allowed = new Set<number>([Opcode.ReadChipInfo, Opcode.ReadFlashInfo, Opcode.ReadLba]);
  const bad = [...new Set(seen)].filter((op) => !allowed.has(op));
  assert.deepEqual(bad, [], `non-read opcodes sent: ${bad.map((o) => '0x' + o.toString(16)).join(', ')}`);
  assert.ok(seen.includes(Opcode.ReadLba));
});

await check("a Loader whose TEST_UNIT_READY carries a residue (Sonoff's U-Boot) still connects", async () => {
  const t = fake();
  t.faults = { cswResidue: 0x06000000, failOpcode: Opcode.TestUnitReady };
  const f = await inspect(new RockUsbDevice(t));
  assert.equal(f.totalSectors, TOTAL);
});

await check('a failing read stops the stream with an error', async () => {
  const t = fake();
  t.faults = { cswStatus: 1, failOpcode: Opcode.ReadLba };
  await assert.rejects(streamAll(new RockUsbDevice(t), TOTAL, async () => {}), /failed \(CSW status 1\)/);
});

await check('stop request ends the stream', async () => {
  let n = 0;
  await assert.rejects(streamAll(new RockUsbDevice(fake()), TOTAL, async () => {}, () => { n++; }, () => n >= 2), /stopped/);
});

console.log(`\n${passed} checks passed`);
