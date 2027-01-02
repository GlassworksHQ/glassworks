// The RockUSB loader and installer link (src/rockusb.ts) on rockusb's simulated Loader, with a made-up layout and a
// made-up temporary loader: what is read before the first write, that Copy B is never written, that every write is read
// back, and what each refuses. Names no frame: a frame brings its layout and its loader patch.
import { Opcode, RockUsbDevice, RockUsbError, SECTOR_SIZE, UnexpectedAnswer, patchUbootReadLimit, type RockUsbTransport } from '@glassworks/rockusb';
import { FakeRockUsbDevice, buildGpt, buildUbootFit } from '@glassworks/rockusb/fakes';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { InstallFlow, restoreFromBackup, type FlowUi } from '../src/flow';
import type { Recipe } from '../src/recipe';
import { LoaderNotStarted, LoaderStopped, RockUsbDirectInstaller, RockUsbInstaller, RockUsbLoader, copyAState, webRockUsb, webRockUsbMaskrom, type LoaderStopWhy, type RockUsbLayout } from '../src/rockusb';

const COPY = 64 * 1024;
const LAYOUT: RockUsbLayout = {
  chips: ['3568'],
  gptSectors: 34,
  parts: { uboot: { startLba: 0x4000, sectors: 0x2000 }, boot: { startLba: 0xc800, sectors: 256 }, recovery: { startLba: 0xc900, sectors: 64 } },
  loader: { part: 'uboot', copyBytes: COPY },
  readWall: { lba: 65536, sectors: 4, fill: 0xcc },
  writable: ['boot'],
};
const make = async (stock: Uint8Array) => (await patchUbootReadLimit(stock, { autoLoader: true })).patched;
const equal = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);

/** A Loader whose two loader copies are the same stock FIT, padded to the copy size, with the layout's GPT. */
async function device() {
  const { fit } = await buildUbootFit({ autoLoader: true });
  const stock = new Uint8Array(COPY);
  stock.set(fit);
  const temporary = await make(stock);
  // the fake keeps its copies 2 MiB apart; this layout's copies are 64 KiB, so Copy B is written here by hand
  const fake = new FakeRockUsbDevice({ gpt: buildGpt(Object.entries(LAYOUT.parts).map(([name, p]) => ({ name, ...p }))), ubootStockA: stock, ubootPatchedA: temporary });
  await new RockUsbDevice(fake).writeLba(0x4000 + COPY / SECTOR_SIZE, stock);
  const writes: number[] = [];
  const t: RockUsbTransport = {
    bulkOut: async (d) => { if (d.length === 31 && d[15] === 0x15) writes.push(new DataView(d.buffer, d.byteOffset + 15).getUint32(2, false)); return fake.bulkOut(d); },
    bulkIn: (n) => fake.bulkIn(n),
    close: async () => {},
  };
  const copyB = () => fake.rawSectors(0x4000 + COPY / SECTOR_SIZE, COPY / SECTOR_SIZE);
  return { fake, stock, temporary, t, writes, copyB, copyA: () => fake.rawSectors(0x4000, COPY / SECTOR_SIZE) };
}

describe('Copy A', () => {
  it('is stock, the temporary loader, partly it, or refused', () => {
    const s = Uint8Array.of(1, 2, 3, 4), t = Uint8Array.of(1, 9, 3, 9);
    expect(copyAState(s, s, t)).toBe('stock');
    expect(copyAState(t, s, t)).toBe('temporary');
    expect(copyAState(Uint8Array.of(1, 9, 3, 4), s, t)).toBe('partly');
    expect(() => copyAState(Uint8Array.of(7, 2, 3, 4), s, t)).toThrow(/neither the stock loader/);
  });
});

describe('the loader and the link', () => {
  it('reads first, writes only changed Copy A sectors, reads both copies back, never writes Copy B', async () => {
    const d = await device();
    const loader = new RockUsbLoader(d.t);
    const found = await loader.read(LAYOUT, make);
    expect(found.state).toBe('stock');
    expect(d.writes).toEqual([]);
    await loader.unlock(LAYOUT, () => {});
    expect(equal(d.copyA(), d.temporary)).toBe(true);
    expect(equal(d.copyB(), d.stock)).toBe(true);
    expect(d.writes.every((lba) => lba >= 0x4000 && lba < 0x4000 + COPY / SECTOR_SIZE)).toBe(true);
    expect(d.fake.unlocked).toBe(true);
  });

  it('still reports an explicit reset failure after verifying the loader', async () => {
    const d = await device();
    const loader = new RockUsbLoader(d.t);
    await loader.read(LAYOUT, make);
    d.fake.faults = { failOpcode: Opcode.ResetDevice, cswStatus: 1 };
    await expect(loader.unlock(LAYOUT, () => {})).rejects.toThrow(/CSW status 1/);
  });

  async function installer() {
    const d = await device();
    const loader = new RockUsbLoader(d.t);
    await loader.read(LAYOUT, make);
    await loader.unlock(LAYOUT, () => {});
    const link = await RockUsbInstaller.open(d.t, LAYOUT, make);
    return { d, link };
  }

  it('says that its loader didn\'t start, by kind, when the device came back with its own', async () => {
    const d = await device();
    await expect(RockUsbInstaller.open(d.t, LAYOUT, make)).rejects.toBeInstanceOf(LoaderNotStarted); // Copy A still stock
    await new RockUsbDevice(d.fake).writeLba(0x4000, d.temporary);
    await expect(RockUsbInstaller.open(d.t, LAYOUT, make)).rejects.toBeInstanceOf(LoaderNotStarted); // written, but it isn't what runs
    // the loader that lives in RAM: still in MaskROM, or a stock one with its read wall
    await expect(RockUsbDirectInstaller.open({ ...d.t, isMaskrom: true }, LAYOUT)).rejects.toBeInstanceOf(LoaderNotStarted);
    await expect(RockUsbDirectInstaller.open(d.t, LAYOUT)).rejects.toBeInstanceOf(LoaderNotStarted);
    // a device that isn't the one Kiln expects is another matter
    const other = { ...LAYOUT, chips: ['1234'] };
    for (const open of [RockUsbInstaller.open(d.t, other, make), RockUsbDirectInstaller.open(d.t, other)]) {
      await expect(open.catch((e: unknown) => e)).resolves.not.toBeInstanceOf(LoaderNotStarted);
    }
  });

  it('enters verification when the first read-back fails before reporting any bytes', async () => {
    const { d, link } = await installer();
    d.fake.faults = { failOpcode: Opcode.ReadLba, badCswSignature: true };
    const progress = vi.fn();
    await expect(link.flashVerified('boot', new Uint8Array(SECTOR_SIZE), progress)).rejects.toThrow(/bad signature/);
    expect(progress).toHaveBeenLastCalledWith('verify', 0, LAYOUT.parts.boot!.sectors * SECTOR_SIZE);
  });

  it.each([false, true])('closes the installer after reset (malformed reply: %s)', async (malformed) => {
    const { d, link } = await installer();
    d.t.close = vi.fn(async () => {});
    d.fake.faults = { failOpcode: Opcode.ResetDevice, badCswSignature: malformed };
    if (malformed) await expect(link.reboot()).rejects.toThrow(/bad signature/);
    else await link.reboot();
    expect(d.t.close).toHaveBeenCalledTimes(1);
  });

  it.each(['read', 'restart'])('keeps the right failure if loader recovery gets a malformed %s reply', async (stage) => {
    const { d, link } = await installer();
    const plan = { parts: ['boot'], restore: ['boot'], idPrefix: 'b', db: 'b', isPatched: async () => false };
    const logs: string[] = [];
    d.fake.faults = { failOpcode: stage === 'read' ? Opcode.ReadLba : Opcode.ResetDevice, badCswSignature: true };
    const undo = restoreFromBackup(plan, link, new Map(), (s) => logs.push(s), undefined, async (fb) => {
      await fb.flashVerified('uboot_a', d.stock);
      await fb.reboot();
    });
    if (stage === 'read') {
      await expect(undo).rejects.toThrow(/couldn't automatically restore.*bad signature/);
      expect(d.fake.resetLog).toEqual([0]);
    } else {
      await expect(undo).rejects.toThrow(/^this backup is missing boot$/);
      expect(logs.some((s) => s.includes('bad signature'))).toBe(true);
      expect(equal(d.copyA(), d.stock)).toBe(true);
    }
  });

  it.each([false, true])('backs up, installs and restores through InstallFlow (malformed restart replies: %s)', async (malformed) => {
    const d = await device();
    d.fake.faults = { failOpcode: Opcode.ResetDevice, badCswSignature: malformed };
    const bootSize = LAYOUT.parts.boot!.sectors * SECTOR_SIZE;
    await new RockUsbDevice(d.fake).writeLba(0xc800, new Uint8Array(bootSize).fill(7));
    const recipe: Recipe<'x', unknown, object, RockUsbLoader> = {
      fel: { checkChip: async (l) => (await l.read(LAYOUT, make)).chip, loader: [], boot: (l, _x, on) => l.unlock(LAYOUT, on), writes: { title: 't', sub: 's' } },
      checkLayout: async () => 'ok',
      backup: { parts: ['gpt', 'uboot', 'uboot_a', 'boot'], restore: ['boot', 'uboot_a'], idPrefix: 'b', db: 'b', isPatched: async (b) => b[0] === 9 },
      patching: '',
      patchBoot: async ({ backup }) => { const b = backup.get('boot')!.slice(0, 4096); b[0] = 9; return b; },
      writesBeforeBoot: async () => [],
      writesAfterBoot: async ({ backup }) => [{ part: 'uboot_a', data: backup.get('uboot_a')!, what: 'back' }],
      setUp: async () => ({}),
    };
    const saved: Map<string, Uint8Array>[] = [];
    const progress: string[] = [];
    const logs: string[] = [];
    const ui: FlowUi = { log: (s) => logs.push(s), progress: (p) => progress.push(p.phase), partition: () => {}, ask: (_k, a) => a() };
    const link = () => RockUsbInstaller.open(d.t, LAYOUT, make);
    const deps = {
      asset: async () => new Uint8Array(), hasAsset: async () => false, key: { publicKey: 'QAAAA' } as never, sleep: async () => {},
      backups: { save: async (_m: unknown, files: { part: string; data: Uint8Array }[]) => { saved.push(new Map(files.map((f) => [f.part, f.data]))); }, original: async () => undefined },
      devices: { knownFastboot: link, requestFastboot: link, knownAdb: async () => undefined, requestAdb: () => new Promise<never>(() => {}) },
    };
    const flow = new InstallFlow(recipe, deps, ui);
    await flow.bootFromFel(new RockUsbLoader(d.t));
    expect(progress).toContain('flash'); // a writing boot counts as a write
    await flow.install(await flow.connectFastboot());
    expect(equal(d.copyA(), d.stock)).toBe(true);
    expect(equal(d.copyB(), d.stock)).toBe(true);
    expect(d.fake.rawSectors(0xc800, 1)[0]).toBe(9);
    expect(d.fake.rawSectors(0xc800 + 8, 1).every((b) => b === 0)).toBe(true); // written whole: the rest of the partition zeroed
    expect(equal(saved[0]!.get('uboot_a')!, d.stock)).toBe(true);
    expect(saved[0]!.get('boot')!.every((b) => b === 7)).toBe(true);
    // undo
    const again = new InstallFlow(recipe, deps, ui);
    await again.bootFromFel(new RockUsbLoader(d.t));
    await restoreFromBackup(recipe.backup, await again.connectFastboot(), saved[0]!, ui.log);
    expect(d.fake.resetLog).toEqual([0, 0, 0, 0]);
    expect(logs.filter((s) => /verified.*restart.*bad signature.*turn the power off and on/i.test(s))).toHaveLength(malformed ? 4 : 0);
    expect(d.fake.rawSectors(0xc800, LAYOUT.parts.boot!.sectors).every((b) => b === 7)).toBe(true);
    expect(equal(d.copyA(), d.stock)).toBe(true);
    expect(d.writes.some((lba) => lba >= 0x4000 + COPY / SECTOR_SIZE && lba < 0x4000 + 2 * COPY / SECTOR_SIZE)).toBe(false);
  });

  it('refuses another chip and another layout before reading the loader', async () => {
    const d = await device();
    await expect(new RockUsbLoader(d.t).read({ ...LAYOUT, chips: ['3399'] }, make)).rejects.toThrow(/the chip says 3568, not 3399/);
    await expect(new RockUsbLoader(d.t).read({ ...LAYOUT, parts: { ...LAYOUT.parts, boot: { startLba: 1, sectors: 1 } } }, make)).rejects.toThrow(/boot is at LBA/);
    expect(d.writes).toEqual([]);
  });

  it('minSectors checks exact startLba and a lower bound on size for trailing partitions', async () => {
    const { checkRockUsbLayout } = await import('../src/rockusb');
    const { parseGpt } = await import('@glassworks/rockusb');
    const flex: RockUsbLayout = {
      ...LAYOUT,
      parts: { ...LAYOUT.parts, userdata: { startLba: 0x10000, sectors: 1000, minSectors: true } },
    };
    const makeGpt = (startLba: number, sectors: number) => parseGpt(buildGpt([
      ...Object.entries(LAYOUT.parts).map(([name, p]) => ({ name, ...p })),
      { name: 'userdata', startLba, sectors },
    ]));
    expect(checkRockUsbLayout(makeGpt(0x10000, 1000), flex)).toContain('partition layout OK');
    expect(checkRockUsbLayout(makeGpt(0x10000, 5000), flex)).toContain('partition layout OK');
    expect(() => checkRockUsbLayout(makeGpt(0x10000, 999), flex)).toThrow(/at least 1000/);
    expect(() => checkRockUsbLayout(makeGpt(0x10001, 5000), flex)).toThrow(/userdata is at LBA 0x10001/);
  });

  it('a writing boot must be put back: InstallFlow refuses a recipe whose after-boot write it doesn\'t back up', async () => {
    const d = await device();
    const recipe = {
      fel: { checkChip: async () => '', loader: [], boot: async () => {} },
      checkLayout: async () => 'ok',
      backup: { parts: ['boot'], restore: ['boot'], idPrefix: 'b', db: 'b', isPatched: async () => false },
      patching: '', patchBoot: async () => Uint8Array.of(1), writesBeforeBoot: async () => [],
      writesAfterBoot: async () => [{ part: 'uboot_a', data: d.stock, what: '' }], setUp: async () => ({}),
    } as unknown as Recipe<'x', unknown, object>;
    const fb = { log: () => {}, getvar: async () => '', partitionSize: async () => 4, readPartition: async () => Uint8Array.of(0, 0, 0, 0), flashVerified: async () => { throw new Error('wrote'); }, reboot: async () => {} };
    const flow = new InstallFlow(recipe, { asset: async () => new Uint8Array(), hasAsset: async () => false, key: { publicKey: '' } as never, backups: { save: async () => {}, original: async () => undefined }, devices: {} as never }, { log: () => {}, progress: () => {}, partition: () => {}, ask: (_k, a) => a() });
    await expect(flow.install(fb as never)).rejects.toThrow(/writes uboot_a without backing it up/);
  });
});

describe('why the Loader check stopped', () => {
  const stopOf = async (t: RockUsbTransport) => new RockUsbLoader(t).read(LAYOUT, make).then(() => undefined, (e: unknown) => e);
  const say = (e: unknown): RockUsbTransport => ({ bulkOut: async () => {}, bulkIn: async () => { throw e; }, close: async () => {} });
  const timedOut = async () => {
    const { WebUsbRockUsb } = await import('@glassworks/rockusb');
    const alternate = { alternateSetting: 0, interfaceClass: 0xff, endpoints: [{ type: 'bulk', direction: 'in', endpointNumber: 1 }, { type: 'bulk', direction: 'out', endpointNumber: 2 }] };
    const t = await WebUsbRockUsb.open({ opened: true, configuration: { interfaces: [{ interfaceNumber: 0, claimed: true, alternate, alternates: [alternate] }] }, transferIn: () => new Promise(() => {}) } as unknown as USBDevice);
    return t.bulkIn(13, 5).catch((e: unknown) => e);
  };

  it.each<[LoaderStopWhy, () => unknown]>([
    ['silent', timedOut],
    ['garbled', () => new UnexpectedAnswer('USB read failed (babble)')],
    ['lost', () => new Error('USB read failed (stall)')],
    ['lost', () => new DOMException('A transfer error has occurred.', 'NetworkError')],
    ['lost', () => new DOMException('The device was disconnected.', 'NotFoundError')],
  ])('%s', async (why, make) => {
    const cause = await make();
    const e = await stopOf(say(cause));
    expect(e).toBeInstanceOf(LoaderStopped);
    expect(e).toMatchObject({ why, cause, message: (cause as Error).message });
    expect(await stopOf({ ...say(cause), isMaskrom: true })).toMatchObject({ why, cause, maskromHint: true });
  });

  it.each([['refused', { cswStatus: 1 }], ['garbled', { badCswSignature: true }], ['garbled', { cswResidue: 4 }]] as const)('%s: %o', async (why, faults) => {
    const d = await device();
    d.fake.faults = faults;
    expect(await stopOf(d.t)).toMatchObject({ why });
    expect(await stopOf({ ...d.t, isMaskrom: true })).toMatchObject({ why, maskromHint: true });
  });

  it('a chip reply rules out MaskROM, even if the next read fails', async () => {
    const d = await device();
    const wire = { ...d.t, isMaskrom: true, bulkOut: async (data: Uint8Array) => {
      if (data[15] === Opcode.ReadLba) throw new Error('USB read failed (stall)');
      return d.t.bulkOut(data);
    } };
    expect(await stopOf(wire)).toMatchObject({ why: 'lost', maskromHint: false });
    expect(await stopOf({ ...d.t, isMaskrom: true })).toBeUndefined();
  });

  it('a patch that fails is the loader\'s, whatever its error looks like, and so is Kiln\'s own mistake', async () => {
    const d = await device();
    const patch = async () => { throw new DOMException('The operation failed for an operation-specific reason', 'OperationError'); };
    const e = await new RockUsbLoader(d.t).read(LAYOUT, patch).catch((x: unknown) => x);
    expect(e).not.toBeInstanceOf(LoaderStopped);
    expect((e as Error).message).toMatch(/can't take Kiln's temporary change/);
    const range = await new RockUsbLoader(d.t).read({ ...LAYOUT, gptSectors: 1.5 }, make).catch((x: unknown) => x);
    expect(range).toBeInstanceOf(RockUsbError);
    expect(range).not.toBeInstanceOf(LoaderStopped);
  });

  it('leaves what Kiln itself refuses as it is', async () => {
    const d = await device();
    const e = await new RockUsbLoader(d.t).read({ ...LAYOUT, chips: ['3326'] }, make).catch((x: unknown) => x);
    expect(e).not.toBeInstanceOf(LoaderStopped);
    expect((e as Error).message).toMatch(/the chip says 3568/);
  });
});

describe('the browser\'s list', () => {
  const usbDevice = (productId: number) => ({ vendorId: 0x2207, productId, opened: false, configuration: { interfaces: [] }, open: vi.fn(async () => {}), close: vi.fn(async () => {}) });
  const links = { webRockUsb: () => webRockUsb(LAYOUT, make), webRockUsbMaskrom: () => webRockUsbMaskrom({ ...LAYOUT }) };
  const plugged = (picked: object | undefined, known: object[] = []) => { vi.stubGlobal('navigator', { usb: { requestDevice: async () => picked, getDevices: async () => known } }); };
  afterEach(() => { vi.unstubAllGlobals(); });

  it.each(Object.entries(links))('%s: a panel still in Android isn\'t opened', async (_name, link) => {
    for (const id of [0x0001, 0x0006, 0x0007, 0x0011]) {
      const d = usbDevice(id);
      plugged(d);
      await expect(link().requestLoader()).rejects.toMatchObject({ why: 'android' });
      await expect(link().requestInstaller()).rejects.toMatchObject({ why: 'android' });
      expect(d.open).not.toHaveBeenCalled();
    }
  });

  it.each(Object.entries(links))('%s: any other Rockchip ID is opened, known or not', async (_name, link) => {
    for (const id of [0x330d, 0x350a, 0x330c, 0x0100]) {
      const d = usbDevice(id);
      plugged(d);
      await expect(link().requestLoader()).rejects.toThrow(/interface/); // this one has none
      expect(d.open).toHaveBeenCalledTimes(1);
    }
  });

  it('webRockUsbMaskrom: a Loader that nobody picked, without a restart before it, is left to the person', async () => {
    const loader = usbDevice(0x330d);
    plugged(undefined, [loader]);
    expect(await links.webRockUsbMaskrom().knownInstaller()).toBeUndefined();
    expect(loader.open).not.toHaveBeenCalled();
  });

  it.each([['webRockUsb', links.webRockUsb]] as const)('%s: after the restart, another panel in Android doesn\'t hide the Loader', async (_name, link) => {
    const android = usbDevice(0x0006), loader = usbDevice(0x350a);
    plugged(undefined, [android]);
    expect(await link().knownInstaller()).toBeUndefined();
    plugged(undefined, [android, loader]);
    await expect(link().knownInstaller()).rejects.toThrow(/interface/);
    expect(android.open).not.toHaveBeenCalled();
    expect(loader.open).toHaveBeenCalledTimes(1);
  });
});
