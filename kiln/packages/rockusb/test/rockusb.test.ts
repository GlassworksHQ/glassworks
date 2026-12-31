// SPDX-License-Identifier: MIT
import { describe, expect, it, vi } from 'vitest';
import { Opcode, RockUsbDevice, RockUsbError, SECTOR_SIZE, WebUsbRockUsb, buildCbw, cdbLba, parseCsw, patchUbootReadLimit } from '../src/index.ts';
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
  it.each([NaN, 1.5])('refuses to round a non-integer LBA or sector count (%s)', (n) => {
    expect(() => cdbLba(Opcode.WriteLba, n, 1)).toThrow(/LBA/);
    expect(() => cdbLba(Opcode.ReadLba, 0, n)).toThrow(/sector count/);
  });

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
  it('tolerates a disconnect while waiting for reset status', async () => {
    const { d, fake } = dev();
    fake.bulkIn = async () => { throw new Error('disconnected'); };
    await d.reset(0);
    expect(fake.resetLog).toEqual([0]);
  });

  it('rejects a malformed status received during reset', async () => {
    const { d } = dev({ faults: { badCswSignature: true } });
    await expect(d.reset(0)).rejects.toThrow(/signature/);
  });

  it('records the subcode', async () => {
    const { d, fake } = dev();
    await d.reset(0);
    await d.reset(3);
    expect(fake.resetLog).toEqual([0, 3]);
  });
});

describe('the 32 MiB read wall and the SPL two-copy fallback', () => {
  // A stock and a properly re-hashed read-unlocked Copy A, so the fake models the whole dance.
  async function withUboot(): Promise<{ stock: BuiltUbootFit; patchedFit: Uint8Array }> {
    const stock = await buildUbootFit();
    const { patched: patchedFit } = await patchUbootReadLimit(stock.fit);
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

  it('falls back to stock Copy B when Copy A flips the branch without updating the FIT digest', async () => {
    const stock = await buildUbootFit();
    const stale = stock.fit.slice();
    new DataView(stale.buffer).setUint32(stock.readGuardOffset!, 0x1400000a, true);
    const { d, fake } = dev({ ubootStockA: stock.fit, ubootPatchedA: stale });
    await d.writeLba(0x4000, padToSectors(stale));
    await d.reset(0);
    expect(fake.bootedCopy).toBe('copyB');
    expect(fake.unlocked).toBe(false);
    const capped = await d.readLba(WALL_LBA, 16);
    expect(capped.every((x) => x === 0xcc)).toBe(true);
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

describe('BOT serialization, CSW residue, and transport timeout safety', () => {
  it('serializes concurrent commands on one RockUsbDevice instance', async () => {
    const { d } = dev();
    const [chip, flash, id] = await Promise.all([d.readChipInfo(), d.readFlashInfo(), d.readFlashId()]);
    expect(chip.chip).toBe('3568');
    expect(flash.totalSectors).toBe(70000);
    expect(id.length).toBe(5);
  });

  it('accepts a residue on TEST_UNIT_READY (no data phase; some Loaders put a progress count there)', async () => {
    const t = new FakeRockUsbDevice({ faults: { cswResidue: 0x06000000, failOpcode: Opcode.TestUnitReady } });
    await expect(new RockUsbDevice(t).testUnitReady()).resolves.toBeUndefined();
  });

  it('rejects a successful CSW with nonzero data residue on fixed-length reads', async () => {
    const { d } = dev({ faults: { cswResidue: 512 } });
    await expect(d.readLba(0, 1)).rejects.toThrow(/nonzero CSW residue \(512 bytes\)/);
  });

  function makeUsb(transferIn = async (): Promise<USBInTransferResult> => { throw new Error('unexpected read'); }) {
    return {
      opened: true,
      open: vi.fn(async () => {}),
      configuration: {
        interfaces: [{
          interfaceNumber: 0,
          alternate: { alternateSetting: 0 },
          alternates: [{
            alternateSetting: 0,
            interfaceClass: 0xff,
            endpoints: [
              { type: 'bulk', direction: 'in', endpointNumber: 1 },
              { type: 'bulk', direction: 'out', endpointNumber: 2 },
            ],
          }],
        }],
      },
      claimInterface: vi.fn(async () => {}),
      transferOut: async () => ({ status: 'ok', bytesWritten: 1 }),
      transferIn,
      releaseInterface: vi.fn(async () => {}),
      close: vi.fn(async () => {}),
    } as unknown as USBDevice;
  }

  it.each([0, -1, 0.5, NaN, Infinity])('rejects an invalid transfer size (%s) before touching USB', async (limit) => {
    const device = makeUsb();
    await expect(WebUsbRockUsb.open(device, limit)).rejects.toThrow(/maxOut/);
    expect(device.claimInterface).not.toHaveBeenCalled();
  });

  it.each([false, true])('unwinds its own claim on failed alternate selection (already open: %s)', async (opened) => {
    const device = makeUsb();
    Object.assign(device, { opened, selectAlternateInterface: async () => { throw new Error('selection failed'); } });
    Object.assign(device.configuration!.interfaces[0]!.alternate, { alternateSetting: 1 });
    await expect(WebUsbRockUsb.open(device)).rejects.toThrow('selection failed');
    expect(device.releaseInterface).toHaveBeenCalledWith(0);
    expect(device.close).toHaveBeenCalledTimes(opened ? 0 : 1);
  });

  it('does not release a pre-existing claim on setup failure', async () => {
    const device = makeUsb();
    Object.assign(device, { selectAlternateInterface: async () => { throw new Error('selection failed'); } });
    const iface = device.configuration!.interfaces[0]!;
    Object.assign(iface, { claimed: true });
    Object.assign(iface.alternate, { alternateSetting: 1 });
    await expect(WebUsbRockUsb.open(device)).rejects.toThrow('selection failed');
    expect(device.releaseInterface).not.toHaveBeenCalled();
    expect(device.close).not.toHaveBeenCalled();
  });

  it('closes a newly opened device with no matching interface', async () => {
    const device = makeUsb();
    Object.assign(device, { opened: false, configuration: { interfaces: [] } });
    await expect(WebUsbRockUsb.open(device)).rejects.toThrow(/interface/);
    expect(device.releaseInterface).not.toHaveBeenCalled();
    expect(device.close).toHaveBeenCalledOnce();
  });

  it('poisons a WebUsbRockUsb session after a timeout and stops on zero-length stalls', async () => {
    const stalled = await WebUsbRockUsb.open(makeUsb(() => new Promise(() => {})));
    await expect(stalled.bulkIn(13, 25)).rejects.toThrow(/timed out/);
    await expect(stalled.bulkOut(new Uint8Array([1]), 25)).rejects.toThrow(/close and reopen/);

    const emptyLoop = await WebUsbRockUsb.open(makeUsb(async () => {
      await new Promise((r) => setTimeout(r, 5));
      return { status: 'ok', data: new DataView(new ArrayBuffer(0)) };
    }));
    await expect(emptyLoop.bulkIn(13, 30)).rejects.toThrow(/timed out|no progress/);
  });
});

describe('answers an earlier session left', () => {
  /** A device with `queued` answers waiting, which it keeps over a close; a read of nothing waits until the next close. */
  function left(queued: Uint8Array[]) {
    const log: string[] = [];
    let cancel: (() => void)[] = [];
    const alternate = { alternateSetting: 0, interfaceClass: 0xff, endpoints: [{ type: 'bulk', direction: 'in', endpointNumber: 1 }, { type: 'bulk', direction: 'out', endpointNumber: 2 }] };
    const device = {
      opened: false, configuration: { interfaces: [{ interfaceNumber: 0, claimed: false, alternate, alternates: [alternate] }] },
      open: async () => { log.push('open'); }, claimInterface: async () => {}, releaseInterface: async () => {},
      close: async () => { log.push('close'); for (const c of cancel.splice(0)) c(); },
      transferOut: async () => { log.push('out'); return { status: 'ok', bytesWritten: 31 }; },
      transferIn: (_ep: number, length: number) => {
        log.push('in');
        const next = queued.shift();
        if (next && next.length > length) queued.unshift(next.subarray(length));
        if (next) return Promise.resolve({ status: 'ok', data: new DataView(next.slice(0, length).buffer) });
        return new Promise((_r, reject) => { cancel = [...cancel, () => reject(new DOMException('The transfer was cancelled.', 'AbortError'))]; });
      },
    };
    return { device: device as unknown as USBDevice, log, waiting: () => cancel.length };
  }

  it('are read until it is quiet, and nothing is sent', async () => {
    const d = left([new Uint8Array(65536), new Uint8Array(13)]);
    const t = await WebUsbRockUsb.open(d.device);
    expect(await t.drain(20)).toBe(65549);
    expect(d.log).not.toContain('out');
    // no read of its own stays behind to take the next answer
    expect(d.waiting()).toBe(0);
    expect(d.log.at(-1)).toBe('open');
  });

  it('frees a session that timed out, and gives up on a device that never stops', async () => {
    const quiet = left([]);
    const t = await WebUsbRockUsb.open(quiet.device);
    await expect(t.bulkIn(13, 5)).rejects.toThrow(/timed out/);
    expect(await t.drain(5)).toBe(0);
    await expect(t.bulkOut(new Uint8Array(31), 25)).resolves.toBeUndefined();
    const endless = left(Array.from({ length: 5000 }, () => new Uint8Array(65536)));
    const e = await WebUsbRockUsb.open(endless.device);
    await e.drain(20);
    expect(endless.log.filter((x) => x === 'in').length).toBeLessThan(2100);
    // however slowly it goes on, the click gets its answer
    const trickle = left([]);
    Object.assign(trickle.device, { transferIn: async () => { await new Promise((r) => setTimeout(r, 5)); return { status: 'ok', data: new DataView(new ArrayBuffer(512)) }; } });
    const slow = await WebUsbRockUsb.open(trickle.device);
    const from = Date.now();
    await slow.drain(20, 100);
    expect(Date.now() - from).toBeLessThan(400);
  });

  it('a device that comes back without its configuration gets it again', async () => {
    const d = left([]);
    const t = await WebUsbRockUsb.open(d.device);
    const { configuration } = d.device;
    const select = vi.fn(async () => { Object.assign(d.device, { configuration }); });
    Object.assign(d.device, { selectConfiguration: select, open: async () => { Object.assign(d.device, { configuration: null }); } });
    expect(await t.drain(5)).toBe(0);
    expect(select).toHaveBeenCalledWith(1);
  });

  it('are never taken for this session\'s: each starts at its own tag', async () => {
    const tags = await Promise.all(Array.from({ length: 8 }, async () => {
      const sent: Uint8Array[] = [];
      const d = new RockUsbDevice({ bulkOut: async (b) => { sent.push(b); }, bulkIn: async () => { throw new Error('stop'); }, close: async () => {} });
      await d.testUnitReady().catch(() => {});
      return new DataView(sent[0]!.buffer).getUint32(4, true);
    }));
    expect(new Set(tags).size).toBe(8);
    expect(tags).not.toContain(0);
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
