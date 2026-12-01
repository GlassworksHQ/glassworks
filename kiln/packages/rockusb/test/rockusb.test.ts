// SPDX-License-Identifier: MIT
import { describe, expect, it } from 'vitest';
import { RockUsbDevice, RockUsbError, SECTOR_SIZE, buildCbw, parseCsw } from '../src/index.ts';
import { FakeRockUsbDevice, buildGpt, buildUbootFit, type BuiltUbootFit } from './fakes.ts';

const WALL_LBA = 65536;

/** Pad a buffer up to a whole number of 512-byte sectors (LBA writes are sector-granular). */
function padToSectors(b: Uint8Array): Uint8Array {
  const n = Math.ceil(b.length / SECTOR_SIZE) * SECTOR_SIZE;
  const out = new Uint8Array(n);
  out.set(b);
  return out;
}

function dev(opts?: ConstructorParameters<typeof FakeRockUsbDevice>[0]): { d: RockUsbDevice; fake: FakeRockUsbDevice } {
  const fake = new FakeRockUsbDevice(opts);
  return { d: new RockUsbDevice(fake), fake };
}

describe('protocol framing', () => {
  it('builds a 31-byte CBW with the right signature, tag and flags', () => {
    const cbw = buildCbw(0x1234, 512, 0x80, 0, Uint8Array.of(0x14, 0, 0, 0, 0, 0, 0, 0, 1, 0));
    expect(cbw.length).toBe(31);
    expect(String.fromCharCode(...cbw.subarray(0, 4))).toBe('USBC');
    const v = new DataView(cbw.buffer);
    expect(v.getUint32(4, true)).toBe(0x1234);
    expect(v.getUint32(8, true)).toBe(512);
    expect(cbw[12]).toBe(0x80);
    expect(cbw[14]).toBe(10); // cbLength
  });

  it('parses a CSW and rejects a bad signature', () => {
    const b = new Uint8Array(13);
    new DataView(b.buffer).setUint32(0, 0x53425355, true);
    new DataView(b.buffer).setUint32(4, 7, true);
    expect(parseCsw(b).tag).toBe(7);
    b[0] = 0;
    expect(() => parseCsw(b)).toThrow(/signature/);
  });
});

describe('RockUsbDevice basic commands', () => {
  it('testUnitReady completes', async () => {
    const { d } = dev();
    await expect(d.testUnitReady()).resolves.toBeUndefined();
  });

  it('readFlashId returns the raw id', async () => {
    const { d, fake } = dev();
    expect(await d.readFlashId()).toEqual(fake.flashId);
  });

  it('readFlashInfo parses geometry fields', async () => {
    const { d, fake } = dev({ totalSectors: 61079552 });
    const info = await d.readFlashInfo();
    expect(info.totalSectors).toBe(61079552);
    expect(info.blockSizeSectors).toBe(1024);
    expect(info.manufacturerCode).toBe(0x15);
    expect(info.raw).toEqual(fake.flashInfo);
  });

  it('readChipInfo decodes the reversed four-byte id', async () => {
    const { d } = dev(); // chip bytes 38 36 35 33 -> "3568"
    expect((await d.readChipInfo()).chip).toBe('3568');
  });
});

describe('LBA read and write', () => {
  it('reads real bytes below the wall and chunks a long read', async () => {
    const { d, fake } = dev();
    const got = await d.readLba(0, 200); // > 128, so it chunks
    expect(got).toEqual(fake.rawSectors(0, 200));
    expect(got.length).toBe(200 * SECTOR_SIZE);
  });

  it('writes whole sectors and reads them back', async () => {
    const { d } = dev();
    const data = new Uint8Array(3 * SECTOR_SIZE).map((_, i) => (i * 5) & 0xff);
    await d.writeLba(1000, data);
    expect(await d.readLba(1000, 3)).toEqual(data);
  });

  it('refuses a write that is not a whole number of sectors', async () => {
    const { d } = dev();
    await expect(d.writeLba(0, new Uint8Array(500))).rejects.toThrow(RockUsbError);
  });

  it('writeLbaAndVerify passes on a clean write', async () => {
    const { d } = dev();
    const data = new Uint8Array(2 * SECTOR_SIZE).fill(0xab);
    await expect(d.writeLbaAndVerify(500, data)).resolves.toBeUndefined();
  });

  it('writeLbaAndVerify throws when the read-back differs', async () => {
    const { d } = dev({ faults: { corruptWrite: true } });
    const data = new Uint8Array(SECTOR_SIZE).fill(0x11);
    await expect(d.writeLbaAndVerify(500, data)).rejects.toThrow(/read-back mismatch/);
  });

  it('reports progress in sectors', async () => {
    const { d } = dev();
    const seen: number[] = [];
    await d.readLba(0, 300, (done, total) => { expect(total).toBe(300); seen.push(done); });
    expect(seen.at(-1)).toBe(300);
  });
});

describe('a failing status throws', () => {
  it('surfaces a non-zero CSW status', async () => {
    const { d } = dev({ faults: { cswStatus: 1 } });
    await expect(d.testUnitReady()).rejects.toThrow(/CSW status 1/);
  });
});

describe('reset', () => {
  it('records the subcode', async () => {
    const { d, fake } = dev();
    await d.reset(0);
    await d.reset(3);
    expect(fake.resetLog).toEqual([0, 3]);
  });
});

describe('the 32 MiB read wall and the SPL two-copy fallback', () => {
  // A stock and a read-unlocked Copy A, so the fake can model the whole dance.
  async function withUboot(): Promise<{ stock: BuiltUbootFit; patchedFit: Uint8Array }> {
    const stock = await buildUbootFit();
    // the "patched" Copy A: flip its guard branch, the one byte-level change the fake keys on
    const patchedFit = stock.fit.slice();
    new DataView(patchedFit.buffer).setUint32(stock.readGuardOffset!, 0x1400000a, true);
    return { stock, patchedFit };
  }

  it('fills reads at or across 32 MiB with 0xCC on a stock Copy A', async () => {
    const { stock, patchedFit } = await withUboot();
    const { d } = dev({ ubootStockA: stock.fit, ubootPatchedA: patchedFit });
    const capped = await d.readLba(WALL_LBA, 16);
    expect(capped.every((x) => x === 0xcc)).toBe(true);
    // a read entirely below the wall is real
    const below = await d.readLba(WALL_LBA - 16, 16);
    expect(below.some((x) => x !== 0xcc)).toBe(true);
  });

  it('lifts the wall after a read-unlocked Copy A is written and the device is reset', async () => {
    const { stock, patchedFit } = await withUboot();
    const { d, fake } = dev({ ubootStockA: stock.fit, ubootPatchedA: patchedFit });
    await d.writeLba(0x4000, padToSectors(patchedFit)); // write patched Copy A (2 MiB region start)
    await d.reset(0);
    expect(fake.bootedCopy).toBe('copyA');
    expect(fake.unlocked).toBe(true);
    const past = await d.readLba(WALL_LBA, 16);
    expect(past.every((x) => x === 0xcc)).toBe(false); // real bytes now
  });

  it('falls back to the stock Copy B when Copy A is corrupt, keeping the wall up', async () => {
    const { stock, patchedFit } = await withUboot();
    const { d, fake } = dev({ ubootStockA: stock.fit, ubootPatchedA: patchedFit });
    await d.writeLba(0x4000, new Uint8Array(0x1000 * SECTOR_SIZE).fill(0x5a)); // garbage Copy A
    await d.reset(0);
    expect(fake.bootedCopy).toBe('copyB');
    expect(fake.unlocked).toBe(false);
    const capped = await d.readLba(WALL_LBA, 16);
    expect(capped.every((x) => x === 0xcc)).toBe(true);
  });
});

describe('a full GPT read through the device', () => {
  it('reads the first sectors and the partition table is parseable', async () => {
    const gpt = buildGpt([{ name: 'uboot', startLba: 0x4000, sectors: 0x2000 }]);
    const { d } = dev({ gpt });
    const head = await d.readLba(0, Math.ceil(gpt.length / SECTOR_SIZE));
    expect(String.fromCharCode(...head.subarray(512, 520))).toBe('EFI PART');
  });
});
