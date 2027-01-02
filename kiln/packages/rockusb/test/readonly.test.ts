// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
import { describe, expect, it, vi } from 'vitest';
import { CBW_FLAG_IN, CBW_FLAG_OUT, NotARead, Opcode, READ_COMMANDS, ReadOnlyRockUsb, RockUsbDevice, buildCbw, downloadMaskromBoot, type RockUsbTransport } from '../src/index.ts';
import { FakeRockUsbDevice } from './fakes.ts';

/** What reached the device. */
function wire(inner: RockUsbTransport = new FakeRockUsbDevice()) {
  const sent: Uint8Array[] = [];
  const control: number[] = [];
  const t = new ReadOnlyRockUsb({
    bulkOut: async (d) => { sent.push(d.slice()); await inner.bulkOut(d); }, bulkIn: (n) => inner.bulkIn(n),
    controlOut: async (_r, index) => { control.push(index); }, close: () => inner.close(),
  });
  return { t, dev: new RockUsbDevice(t), sent, control };
}

describe('a connection that only reads', () => {
  it('lets through the four reading commands and no other of all 256, in either direction', async () => {
    expect([...READ_COMMANDS].sort()).toEqual([Opcode.TestUnitReady, Opcode.ReadLba, Opcode.ReadFlashInfo, Opcode.ReadChipInfo].sort());
    for (let opcode = 0; opcode < 256; opcode++) {
      for (const flags of [CBW_FLAG_IN, CBW_FLAG_OUT]) {
        const sent: number[] = [];
        const t = new ReadOnlyRockUsb({ bulkOut: async (d) => { sent.push(d[15]!); }, bulkIn: async () => new Uint8Array(0), close: async () => {} });
        const out = t.bulkOut(buildCbw(1, 512, flags, 0, Uint8Array.of(opcode, 0, 0, 0, 0, 0)));
        if (READ_COMMANDS.includes(opcode) && flags === CBW_FLAG_IN) { await out; expect(sent).toEqual([opcode]); }
        else { await expect(out).rejects.toThrow(NotARead); expect(sent).toEqual([]); }
      }
    }
  });

  it('sends no data, whatever its length, and nothing that only looks like a command', async () => {
    const { t, sent } = wire();
    const read = buildCbw(1, 512, CBW_FLAG_IN, 0, Uint8Array.of(Opcode.ReadLba, 0, 0, 0, 0, 0, 0, 0, 1, 0));
    const damaged = read.slice();
    damaged[0] = 0;
    for (const d of [new Uint8Array(0), new Uint8Array(31), new Uint8Array(512), new Uint8Array(65536), damaged, read.subarray(0, 30)]) await expect(t.bulkOut(d)).rejects.toThrow(NotARead);
    expect(sent).toEqual([]);
  });

  it('reads away what an earlier session left, which sends nothing', async () => {
    const inner = new FakeRockUsbDevice(), { t, dev, sent } = wire(inner);
    expect(t.drain).toBeUndefined(); // this one can't
    const drain = vi.fn(async () => 525);
    let stale = true;
    const left = new ReadOnlyRockUsb({
      bulkOut: async (d) => { sent.push(d.slice()); await inner.bulkOut(d); },
      bulkIn: async (n) => { const d = await inner.bulkIn(n); return stale ? new Uint8Array(n) : d; },
      drain: async () => { stale = false; return drain(); }, close: async () => {},
    });
    const first = new RockUsbDevice(left);
    expect((await first.readChipInfoFirst()).chip).toBe((await dev.readChipInfo()).chip);
    expect(drain).toHaveBeenCalledTimes(1);
    expect(sent.every((d) => READ_COMMANDS.includes(d[15]!))).toBe(true);
  });

  it('reads as ever, and every changing call of the device class stops before anything is sent', async () => {
    const { t, dev, sent, control } = wire();
    await dev.testUnitReady();
    await dev.readChipInfo();
    await dev.readFlashInfo();
    expect(await dev.readLba(100, 2)).toHaveLength(1024);
    const before = sent.length;
    await expect(dev.writeLba(0, new Uint8Array(512))).rejects.toThrow(NotARead);
    await expect(dev.writeLbaAndVerify(0, new Uint8Array(512))).rejects.toThrow(NotARead);
    for (const subcode of [0, 3, 6]) await expect(dev.reset(subcode)).rejects.toThrow(NotARead);
    await expect(downloadMaskromBoot(t, new Uint8Array(4), new Uint8Array(4), { ddrDelayMs: 0 })).rejects.toThrow(NotARead);
    expect(sent).toHaveLength(before);
    expect(control).toEqual([]);
  });
});
