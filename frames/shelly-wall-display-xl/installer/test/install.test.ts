// The whole install on a simulated Wall Display XL, through the engine the wizard runs (kiln-core's InstallFlow): the
// order of the writes against the backup, every write read back, Copy B never written, and the panel left booting its
// own loader with the patched boot. Then undo, the same way back.
import { isMagiskPatched } from '@glassworks/bootpatch';
import { BCB_BYTES, checkRestorable, wipeMessage } from '@glassworks/kiln-core';
import { describe, expect, it } from 'vitest';
import { HOME, PKG, VENDOR_APPS } from '../src/app';
import { XL_OVERLAY } from '../src/overlay';
import { kilnFrame } from '../src/kiln';
import { XL_LAYOUT } from '../src/layout';
import { isTemporaryLoader } from '../src/recipe';
import { fakeXl, type FakeXl } from './fakes';
import { install, testRecipe, undo, type UsbEvent } from './run';

const equal = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);

describe('the install', async () => {
  const x = await fakeXl();
  const loader = x.layout.parts.uboot!.startLba;
  const copySectors = x.layout.loader.copyBytes / 512;
  const inCopyB = (e: UsbEvent) => e.lba < loader + 2 * copySectors && e.lba + e.sectors > loader + copySectors;
  const inCopyA = (e: UsbEvent) => e.lba >= loader && e.lba + e.sectors <= loader + copySectors;
  const inBoot = (e: UsbEvent) => e.lba >= x.layout.parts.boot!.startLba && e.lba < x.layout.parts.boot!.startLba + x.layout.parts.boot!.sectors;
  const run = await install(x);
  const writes = run.r.usb.filter((e) => e.kind === 'write');

  it('never writes Copy B, and writes only Copy A and boot', () => {
    expect(writes.filter(inCopyB)).toEqual([]);
    expect(writes.filter((e) => !inCopyA(e) && !inBoot(e))).toEqual([]);
    expect(equal(x.copyB(), x.stock)).toBe(true);
  });

  it('reads the GPT and the whole loader partition before its first write', () => {
    const first = run.r.usb.findIndex((e) => e.kind === 'write');
    const before = run.r.usb.slice(0, first).filter((e) => e.kind === 'read');
    expect(before.some((e) => e.lba === 0)).toBe(true);
    const readA = before.filter(inCopyA).reduce((n, e) => n + e.sectors, 0);
    const readB = before.filter(inCopyB).reduce((n, e) => n + e.sectors, 0);
    expect([readA, readB]).toEqual([copySectors, copySectors]);
  });

  it('writes the temporary loader to Copy A, reads both copies back, then restarts into it', () => {
    const resets = run.r.usb.map((e, i) => [e, i] as const).filter(([e]) => e.kind === 'reset').map(([, i]) => i);
    expect(resets).toHaveLength(2);
    const unlock = run.r.usb.slice(0, resets[0]);
    const wroteA = unlock.findIndex((e) => e.kind === 'write');
    expect(wroteA).toBeGreaterThan(0);
    const after = unlock.slice(wroteA);
    expect(after.filter((e) => e.kind === 'read' && inCopyA(e)).reduce((n, e) => n + e.sectors, 0)).toBeGreaterThanOrEqual(copySectors);
    expect(after.filter((e) => e.kind === 'read' && inCopyB(e)).reduce((n, e) => n + e.sectors, 0)).toBe(copySectors);
    // only the sectors the patch changes: 36 bytes in two places
    expect(unlock.filter((e) => e.kind === 'write').reduce((n, e) => n + e.sectors, 0)).toBeLessThanOrEqual(2);
    expect(run.r.logs.some((l) => l.includes('uboot_a flashed and verified (the temporary loader)'))).toBe(true);
  });

  it('stores the backup before writing boot, with the stock loader, boot and recovery whole', () => {
    const firstBootWrite = run.r.usb.findIndex((e) => e.kind === 'write' && inBoot(e));
    // beforeSave counts the USB events so far: the next one, the first boot write, came after it
    expect(run.r.beforeSave).toBeLessThanOrEqual(firstBootWrite);
    expect(firstBootWrite).toBeGreaterThan(0);
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    expect([...files.keys()]).toEqual(['gpt', 'uboot', 'uboot_a', 'boot', 'recovery', 'misc']);
    expect(equal(files.get('uboot_a')!, x.stock)).toBe(true);
    expect(equal(files.get('uboot')!.subarray(0, x.stock.length), x.stock) && equal(files.get('uboot')!.subarray(x.stock.length), x.stock)).toBe(true);
    expect(equal(files.get('boot')!, x.boot)).toBe(true);
    expect(equal(files.get('recovery')!, x.recovery)).toBe(true);
    expect(files.get('gpt')!.length).toBe(32 * 1024);
    expect(run.r.saved[0]!.meta.id).toMatch(/^shelly-xl-backup-\d{8}-\d{6}$/);
    expect(run.r.saved[0]!.meta.bootWasPatched).toBe(false);
  });

  it('reads boot twice before the backup, and reads every boot sector it wrote back', () => {
    expect(run.r.logs.some((l) => l.includes('boot read twice, hashes match'))).toBe(true);
    const bootWrites = writes.filter(inBoot).reduce((n, e) => n + e.sectors, 0);
    expect(bootWrites).toBe(x.layout.parts.boot!.sectors);
    const lastWrite = run.r.usb.map((e) => e.kind === 'write' && inBoot(e)).lastIndexOf(true);
    const readBack = run.r.usb.slice(lastWrite).filter((e) => e.kind === 'read' && inBoot(e)).reduce((n, e) => n + e.sectors, 0);
    expect(readBack).toBe(x.layout.parts.boot!.sectors);
  });

  it('patches boot for arm64 with its preinit on cache and the frame overlay, and writes it whole', async () => {
    expect(run.r.patched).toEqual([{
      abi: 'arm64-v8a',
      preinitDevice: 'cache',
      overlay: [XL_OVERLAY.rc, XL_OVERLAY.frameSh, XL_OVERLAY.loaderSh, XL_OVERLAY.agentLibSh, XL_OVERLAY.agentSh, XL_OVERLAY.updateSh, XL_OVERLAY.firstbootSh, XL_OVERLAY.magiskBusybox, XL_OVERLAY.verify, XL_OVERLAY.bundleKeys, XL_OVERLAY.adbKeys],
    }]);
    const boot = x.part('boot');
    expect(await isMagiskPatched(boot)).toBe(true);
    expect(run.result.bootSha256).toMatch(/^[0-9a-f]{64}$/);
  });

  it('puts the stock loader back in Copy A, reads both copies back, and restarts into Android', () => {
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(x.device.resetLog).toEqual([0, 0]);
    expect(x.device.unlocked).toBe(false);
    expect(x.device.bootedCopy).toBe('copyA');
    expect(run.r.logs.filter((l) => /uboot Copy B read back: stock/.test(l))).toHaveLength(2);
  });

  it('writes no vbmeta', () => {
    const vb = x.layout.parts.vbmeta!;
    expect(writes.filter((e) => e.lba >= vb.startLba && e.lba < vb.startLba + vb.sectors)).toEqual([]);
  });

  it('installs Glassworks, disables Shelly\'s launcher for user 0, and makes Glassworks the home activity', () => {
    const a = run.r.android;
    expect(a.installed.has(PKG)).toBe(true);
    expect([...a.disabled].sort()).toEqual([...VENDOR_APPS].sort());
    for (const p of VENDOR_APPS) expect(a.cmds).toContain(`pm disable-user --user 0 ${p}`);
    expect(a.cmds).toContain(`cmd package set-home-activity ${HOME}`);
    expect(a.home).toBe(HOME);
    expect(a.cmds.some((c) => /pm uninstall/.test(c))).toBe(false);
  });

  it('undo: unlocks again, puts the stock boot and loader back, each read back, Copy B untouched', async () => {
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    const miscBefore = x.part('misc');
    const w = await undo(x, files);
    expect(w.r.usb.filter((e) => e.kind === 'write').filter(inCopyB)).toEqual([]);
    expect(equal(x.part('boot'), x.boot)).toBe(true);
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(equal(x.copyB(), x.stock)).toBe(true);
    expect(x.device.unlocked).toBe(false);
    expect(w.r.logs).toEqual(expect.arrayContaining(['boot restored and verified', 'uboot_a restored and verified']));
    // keep: misc is never written
    const misc = x.layout.parts.misc!;
    expect(w.r.usb.filter((e) => e.kind === 'write' && e.lba >= misc.startLba && e.lba < misc.startLba + misc.sectors)).toEqual([]);
    expect(equal(x.part('misc'), miscBefore)).toBe(true);
  });
});

describe('undo, as it came from Shelly', () => {
  const inMisc = (x: FakeXl) => (e: UsbEvent) => e.kind === 'write' && e.lba >= x.layout.parts.misc!.startLba && e.lba < x.layout.parts.misc!.startLba + x.layout.parts.misc!.sectors;

  it('puts the stock boot and loader back, then asks the panel\'s recovery for a factory reset in misc, read back', async () => {
    const x = await fakeXl();
    const run = await install(x);
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    const miscBefore = x.part('misc');
    const w = await undo(x, files, { wipe: 'misc' });
    expect(equal(x.part('boot'), x.boot)).toBe(true);
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(equal(x.copyB(), x.stock)).toBe(true);
    const misc = x.part('misc');
    expect(equal(misc.subarray(0, BCB_BYTES), wipeMessage())).toBe(true);
    expect(equal(misc.subarray(BCB_BYTES), miscBefore.subarray(BCB_BYTES))).toBe(true); // the rest as it was
    // written last, after boot and Copy A, then the restart
    const writes = w.r.usb.filter((e) => e.kind === 'write');
    const firstMisc = writes.findIndex(inMisc(x));
    const lastOther = writes.reduce((last, e, i) => (inMisc(x)(e) ? last : i), -1);
    expect(firstMisc).toBeGreaterThan(lastOther);
    expect(w.r.logs.at(-1)).toMatch(/misc: factory reset requested for the next start/);
    expect(x.device.unlocked).toBe(false);
  });

  it('refuses a misc that already holds another bootloader message, before boot is written', async () => {
    const x = await fakeXl();
    const run = await install(x);
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    const { RockUsbDevice } = await import('@glassworks/rockusb');
    const other = new Uint8Array(512);
    other.set(new TextEncoder().encode('bootonce-bootloader'));
    await new RockUsbDevice(x.device).writeLba(x.layout.parts.misc!.startLba, other);
    const before = x.part('boot');
    await expect(undo(x, files, { wipe: 'misc' })).rejects.toThrow(/already has a pending recovery command \("bootonce-bootloader"\)/);
    expect(equal(x.part('boot'), before)).toBe(true);
    expect(equal(x.part('misc').subarray(0, 512), other)).toBe(true);
    // the restoreLoader path: Copy A stock again, so the panel starts Android as it is
    expect(equal(x.copyA(), x.stock)).toBe(true);
  });

  it('is what the frame declares: factory wipes through misc, which the layout lets Kiln write', () => {
    expect(kilnFrame.wayBack).toEqual({ depths: ['keep', 'factory'], wipe: { part: 'misc' } });
    expect(XL_LAYOUT.writable).toContain(kilnFrame.wayBack!.wipe!.part);
    expect(XL_LAYOUT.parts[kilnFrame.wayBack!.wipe!.part]).toBeDefined();
  });
});

describe('a run that stopped', () => {
  it('after the temporary loader went on: connects again, writes Copy A no more, and finishes', async () => {
    const x = await fakeXl({ copyA: 'temporary' });
    // the Loader the panel starts after a reset, with Kiln's loader in Copy A
    const run = await install(x);
    expect(run.r.logs.some((l) => l.includes('already Kiln\'s temporary loader; not written again'))).toBe(true);
    expect(equal(x.copyA(), x.stock)).toBe(true);
  });

  it('with Copy A partly written: writes the rest and finishes', async () => {
    const x = await fakeXl();
    // the first sector of the temporary loader landed, the rest didn't
    const partly = x.stock.slice();
    const at = x.stock.findIndex((b, i) => b !== x.temporary[i]);
    partly[at] = x.temporary[at]!;
    const { RockUsbDevice } = await import('@glassworks/rockusb');
    await new RockUsbDevice(x.device).writeLba(x.layout.parts.uboot!.startLba, partly);
    const run = await install(x);
    expect(run.r.logs.some((l) => l.includes('partly Kiln\'s temporary loader'))).toBe(true);
    expect(equal(x.copyA(), x.stock)).toBe(true);
  });

  it('the USB went in the middle of the unlock write: Try again finishes from what is on the panel', async () => {
    const x = await fakeXl();
    await expect(install(x, { failWriteAt: 0 })).rejects.toThrow(/disconnected/);
    expect(equal(x.copyB(), x.stock)).toBe(true);
    const again = await install(x);
    expect(again.r.saved).toHaveLength(1);
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(await isMagiskPatched(x.part('boot'))).toBe(true);
  });
});

describe('the backup undo refuses', () => {
  it('a backup whose boot is already patched, or whose Copy A is the temporary loader', async () => {
    const x = await fakeXl();
    const run = await install(x);
    const recipe = testRecipe(x);
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    await expect(checkRestorable(recipe.backup, files)).resolves.toBeUndefined();
    await expect(checkRestorable(recipe.backup, new Map(files).set('boot', x.part('boot')))).rejects.toThrow(/taken after an earlier install/);
    await expect(checkRestorable(recipe.backup, new Map(files).set('uboot_a', x.temporary))).rejects.toThrow(/loader is already modified/);
    expect(await isTemporaryLoader(x.temporary)).toBe(true);
    expect(await isTemporaryLoader(x.stock)).toBe(false);
  });

  it('a loader copy that isn\'t this panel\'s stock Copy B, before writing anything', async () => {
    const x = await fakeXl();
    const run = await install(x);
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    const other = x.stock.slice();
    other[other.length - 1]! ^= 1;
    const before = x.part('boot');
    await expect(undo(x, new Map(files).set('uboot_a', other))).rejects.toThrow(/not the stock loader this device holds in Copy B/);
    // Refused before boot was written, and Copy A is restored back to stock so the panel boots Android again.
    expect(equal(x.part('boot'), before)).toBe(true);
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(equal(x.copyB(), x.stock)).toBe(true);
  });

  it('undo succeeds even when no install-only assets are available', async () => {
    const x = await fakeXl();
    const run = await install(x);
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    await undo(x, files, { assets: {} });
    expect(equal(x.part('boot'), x.boot)).toBe(true);
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(equal(x.copyB(), x.stock)).toBe(true);
  });
});
