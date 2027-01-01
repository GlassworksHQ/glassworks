// The whole install on a simulated NSPanel Pro 120, through the engine the wizard runs (kiln-core's InstallFlow): the
// order of the writes against the backup, every write read back, Copy B never written, and the panel left booting its
// own loader with the patched boot. Then undo, the same way back.
import { isMagiskPatched } from '@glassworks/bootpatch';
import { BackupRefused, backupFile, backupZip, checkRestorable, InstallFlow } from '@glassworks/kiln-core';
import { describe, expect, it } from 'vitest';
import { NSPANEL_APP } from '../src/app';
import { kilnFrame } from '../src/kiln';
import { SIM_LAYOUT } from '../src/stock';
import { isTemporaryLoader } from '../src/uboot';
import { fakeNspanel } from './fakes';
import { install, testRecipe, undo, world, type UsbEvent } from './run';

const equal = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);

describe('the install', async () => {
  const x = await fakeNspanel();
  const stockBoot = x.part('boot');
  const stockRecovery = x.part('recovery');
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
    // only the sectors the patch changes: the header, the read guard's sector and the BOOT_LOADER compare's
    expect(unlock.filter((e) => e.kind === 'write').reduce((n, e) => n + e.sectors, 0)).toBeLessThanOrEqual(3);
    expect(run.r.logs.some((l) => l.includes('uboot_a flashed and verified (the temporary loader)'))).toBe(true);
  });

  it('persists and reads back both original loader copies before the first write', () => {
    const snapshot = run.r.checkpoint!;
    expect(snapshot.verifiedAt).toBeLessThanOrEqual(run.r.usb.findIndex(e => e.kind === 'write'));
    expect(snapshot.files.map(f => f.part)).toEqual(['uboot']);
    const data = snapshot.files[0]!.data;
    expect(equal(data.subarray(0, x.stock.length), x.stock) && equal(data.subarray(x.stock.length), x.stock)).toBe(true);
  });

  it.each([false, true])('stops on a failed save or corrupt storage before any write (Undo %s)', async forUndo => {
    for (const failure of ['save', 'read']) {
      const panel = await fakeNspanel();
      const w = world(panel);
      if (failure === 'save') w.deps.backups.save = async () => { throw new Error('out of space'); };
      else w.deps.backups.files = async () => {
        const files = w.r.checkpoint!.files;
        files[0]!.data.fill(0);
        return files;
      };
      const flow = new InstallFlow(testRecipe(panel), w.deps, w.ui);
      const err = await flow.bootFromFel(w.loader(), { forUndo }).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(BackupRefused);
      if (failure === 'save') {
        expect((err as Error).message).toBe('Could not save the loader in browser storage. Nothing was written.');
        expect(((err as Error).cause as Error)?.message).toBe('out of space');
        expect(w.r.logs.some((l) => l.includes('out of space'))).toBe(true);
      } else {
        expect((err as Error).message).toBe('The saved loader does not match the panel. Nothing was written.');
      }
      expect(w.r.usb.every(e => e.kind === 'read')).toBe(true);
    }
  });

  it('stores the backup before writing boot, with the stock loader, boot and recovery whole', () => {
    const firstBootWrite = run.r.usb.findIndex((e) => e.kind === 'write' && inBoot(e));
    expect(run.r.beforeSave).toBeLessThanOrEqual(firstBootWrite);
    expect(firstBootWrite).toBeGreaterThan(0);
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    expect([...files.keys()]).toEqual(['gpt', 'uboot', 'uboot_a', 'boot', 'recovery', 'misc']);
    expect(equal(files.get('uboot_a')!, x.stock)).toBe(true);
    expect(equal(files.get('uboot')!.subarray(0, x.stock.length), x.stock) && equal(files.get('uboot')!.subarray(x.stock.length), x.stock)).toBe(true);
    expect(equal(files.get('boot')!, stockBoot)).toBe(true);
    expect(equal(files.get('recovery')!, stockRecovery)).toBe(true);
    expect(files.get('gpt')!.length).toBe(32 * 1024);
    expect(run.r.saved[0]!.meta.id).toMatch(/^nspanel-pro-120-backup-\d{8}-\d{6}$/);
    expect(run.r.saved[0]!.meta.bootWasPatched).toBe(false);
  });

  it('accepts a complete wizard backup and refuses a conflicting separate loader copy', async () => {
    const { files, meta } = run.r.saved[0]!;
    const plan = testRecipe(x).backup;
    const backup = await plan.readUndoBackup!(backupZip(meta, files));
    await checkRestorable(plan, backup.files);
    const wrongTable = await backupFile('gpt', new Uint8Array(x.layout.gptSectors * 512));
    await expect(plan.readUndoBackup!(backupZip(meta, files.map(f => f.part === 'gpt' ? wrongTable : f)))).rejects.toThrow();
    const bad = await backupFile('uboot_a', new Uint8Array(x.stock.length));
    await expect(plan.readUndoBackup!(backupZip(meta, files.map(f => f.part === bad.part ? bad : f)))).rejects.toThrow(/disagree/);
  });

  it('reads the kernel\'s own line out of a backup ZIP, which Undo compares with the panel\'s', async () => {
    const { files, meta } = run.r.saved[0]!;
    const plan = testRecipe(x).backup;
    const boot = stockBoot.slice();
    boot.set(new TextEncoder().encode('Linux version 4.4.194 (builder@maker) (gcc 6.3) #7 SMP PREEMPT Mon Jan 5 10:11:12 CST 2026\n\0'), new DataView(boot.buffer).getUint32(36, true) + 64);
    const named = await backupFile('boot', boot);
    const back = await plan.readUndoBackup!(backupZip(meta, files.map((f) => (f.part === 'boot' ? named : f))));
    expect(plan.kernelLine?.(back.files.get('boot')!)).toEqual({ release: '4.4.194', build: '#7 SMP PREEMPT Mon Jan 5 10:11:12 CST 2026' });
  });

  it('reads boot twice before the backup, and reads every boot sector it wrote back', () => {
    expect(run.r.logs.some((l) => l.includes('boot read twice, hashes match'))).toBe(true);
    const bootWrites = writes.filter(inBoot).reduce((n, e) => n + e.sectors, 0);
    expect(bootWrites).toBe(x.layout.parts.boot!.sectors);
    const lastWrite = run.r.usb.map((e) => e.kind === 'write' && inBoot(e)).lastIndexOf(true);
    const readBack = run.r.usb.slice(lastWrite).filter((e) => e.kind === 'read' && inBoot(e)).reduce((n, e) => n + e.sectors, 0);
    expect(readBack).toBe(x.layout.parts.boot!.sectors);
  });

  it('patches the v0 boot for arm64 with the frame overlay, and writes it whole', async () => {
    expect(run.r.patched).toEqual([{
      abi: 'arm64-v8a', preinitDevice: undefined, headerVersion: 0,
      overlay: [
        'overlay.d/glassworks.rc', 'overlay.d/sbin/glassworks_frame.sh', 'overlay.d/sbin/glassworks_loader.sh',
        'overlay.d/sbin/glassworks_agent_lib.sh', 'overlay.d/sbin/glassworks_agent.sh', 'overlay.d/sbin/glassworks_update.sh',
        'overlay.d/sbin/glassworks_firstboot.sh', 'overlay.d/sbin/magisk-busybox', 'overlay.d/sbin/glassworks_verify',
        'overlay.d/sbin/glassworks_bundle.keys', 'overlay.d/sbin/glassworks_adb_keys',
        'overlay.d/sbin/glassworks_radio.sh', 'overlay.d/sbin/glassworks_serial_bridge',
        'overlay.d/sbin/glassworks_modes.sh', 'overlay.d/sbin/radio-tool', 'overlay.d/sbin/otbr-agent',
        'overlay.d/sbin/ot-ctl', 'overlay.d/sbin/rcp.gbl', 'overlay.d/sbin/router.gbl',
        'overlay.d/sbin/hotspot-name.apk',
      ],
    }]);
    expect(await isMagiskPatched(x.part('boot'), 0)).toBe(true);
    expect(run.result.bootSha256).toMatch(/^[0-9a-f]{64}$/);
  });

  it('puts the stock loader back in Copy A, reads both copies back, and restarts into Android', () => {
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(x.device.resetLog).toEqual([0, 0]);
    expect(x.device.unlocked).toBe(false);
    expect(x.device.bootedCopy).toBe('copyA');
    expect(run.r.logs.filter((l) => /uboot Copy B read back: stock/.test(l))).toHaveLength(2);
  });

  it('writes neither the resource nor the kernel partition', () => {
    for (const name of ['resource', 'kernel'] as const) {
      const p = SIM_LAYOUT.parts[name]!;
      expect(writes.filter((e) => e.lba >= p.startLba && e.lba < p.startLba + p.sectors)).toEqual([]);
    }
  });

  it('installs Glassworks, keeps eWeLink, and makes Glassworks the home activity', () => {
    const a = run.r.android;
    expect(a.installed).toBe(true);
    expect(a.home).toBe(NSPANEL_APP.home);
    expect(a.calls.some((c) => /pm uninstall|pm disable-user/.test(c))).toBe(false);
    expect(a.calls).toContain(`cmd package set-home-activity '${NSPANEL_APP.home}'`);
  });

  it('undo: unlocks again, puts the stock boot and loader back, each read back, Copy B untouched', async () => {
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    const miscBefore = x.part('misc');
    const resetsBefore = x.device.resetLog.length;
    const w = await undo(x, files);
    // One normal reset into the temporary loader, then one into stock after verifying both copies.
    expect(x.device.resetLog.slice(resetsBefore)).toEqual([0, 0]);
    expect(w.r.usb.at(-1)?.kind).toBe('reset');
    expect(x.device.bootedCopy).toBe('copyA');
    const lastWrite = w.r.usb.map(e => e.kind).lastIndexOf('write');
    const verified = w.r.usb.slice(lastWrite + 1, -1);
    // Copy A also gets a read-back of the last changed sector before the two whole copies.
    expect(verified.filter(inCopyA).reduce((n, e) => n + e.sectors, 0)).toBeGreaterThanOrEqual(copySectors);
    expect(verified.filter(inCopyB).reduce((n, e) => n + e.sectors, 0)).toBe(copySectors);
    expect(w.r.usb.filter((e) => e.kind === 'write').filter(inCopyB)).toEqual([]);
    expect(equal(x.part('boot'), stockBoot)).toBe(true);
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(equal(x.copyB(), x.stock)).toBe(true);
    expect(x.device.unlocked).toBe(false);
    expect(w.r.logs).toEqual(expect.arrayContaining(['boot restored and verified', 'uboot_a restored and verified']));
    // misc is read for the record and never written
    const misc = x.layout.parts.misc!;
    expect(w.r.usb.filter((e) => e.kind === 'write' && e.lba >= misc.startLba && e.lba < misc.startLba + misc.sectors)).toEqual([]);
    expect(equal(x.part('misc'), miscBefore)).toBe(true);
  });
});

describe('undo leaves the panel\'s key and data partitions alone', () => {
  it('declares no wipe partition and refuses writing anything but boot', () => {
    expect(kilnFrame.wayBack).toEqual({ depths: ['keep'] });
    expect(kilnFrame.wayBack?.wipe).toBeUndefined();
    expect(SIM_LAYOUT.writable).toEqual(['boot']);
  });

  it('refuses a wipe request to misc because misc is not writable in the layout', async () => {
    const x = await fakeNspanel();
    const run = await install(x);
    const files = new Map(run.r.saved[0]!.files.map((f) => [f.part, f.data]));
    const miscBefore = x.part('misc');
    await expect(undo(x, files, { wipe: 'misc' })).rejects.toThrow(/Kiln doesn't write misc on this device/);
    expect(equal(x.part('misc'), miscBefore)).toBe(true);
  });
});

describe('a run that stopped', () => {
  it('after the temporary loader went on: connects again, writes Copy A no more, and finishes', async () => {
    const x = await fakeNspanel();
    const { RockUsbDevice } = await import('@glassworks/rockusb');
    await new RockUsbDevice(x.device).writeLba(x.layout.parts.uboot!.startLba, x.temporary);
    const run = await install(x);
    expect(run.r.logs.some((l) => l.includes('already Kiln\'s temporary loader; not written again'))).toBe(true);
    expect(equal(x.copyA(), x.stock)).toBe(true);
  });

  it('with Copy A partly written: writes the rest and finishes', async () => {
    const x = await fakeNspanel();
    // the first changed sector of the temporary loader landed, the rest didn't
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
    const x = await fakeNspanel();
    await expect(install(x, { failWriteAt: 0 })).rejects.toThrow(/disconnected/);
    expect(equal(x.copyB(), x.stock)).toBe(true);
    const again = await install(x);
    expect(again.r.saved).toHaveLength(1);
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(await isMagiskPatched(x.part('boot'), 0)).toBe(true);
  });
});

describe('the backup undo refuses', () => {
  it('a backup whose boot is already patched, or whose Copy A is the temporary loader', async () => {
    const x = await fakeNspanel();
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
    const x = await fakeNspanel();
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
});

describe('eMMC userdata size variants (#2410)', () => {
  it('installs end-to-end when userdata is larger than the minSectors floor (6,961,119 and 7,288,768 sectors)', async () => {
    const { buildGpt } = await import('@glassworks/rockusb/fakes');
    for (const sectors of [6_961_119, 7_288_768]) {
      const gpt = buildGpt(Object.entries(SIM_LAYOUT.parts).map(([name, p]) =>
        ({ name, startLba: p.startLba, sectors: name === 'userdata' ? sectors : p.sectors })));
      const x = await fakeNspanel({ gpt });
      const run = await install(x);
      expect(run.r.logs.some((l) => l.includes('partition sizes OK (NSPanel Pro 120)'))).toBe(true);
      expect(await isMagiskPatched(x.part('boot'), 0)).toBe(true);
      expect(equal(x.copyA(), x.stock)).toBe(true);
    }
  });
});
