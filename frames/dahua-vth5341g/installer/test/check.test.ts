// The read-only check of an unknown version (#5751) on a made-up panel: what its report says, that it only ever reads, where
// it may look, and that nothing on the panel or in its files can stop the report.
import { readFileSync } from 'node:fs';
import { gzipSync } from 'node:zlib';
import { NotARead, Opcode, READ_COMMANDS } from '@glassworks/rockusb';
import type { Looks } from '@glassworks/kiln-core';
import { describe, expect, it, vi } from 'vitest';
import { ADB_SWITCH, APP_FOLDERS, LOOKS, PINS, SERVICES, TEXT_MAX, fit, versionCheck } from '../src/check';
import { PERSONAL, TABLE_2020, lbaOf, madeUpBoot, madeUpPatch, unknownPanel, type Oddities, type UnknownPanel } from './unknown-version';

const run = async (p: UnknownPanel, o: Partial<Parameters<typeof versionCheck.run>[1]> = {}) => versionCheck.run(await p.reader(LOOKS, o.signal), { patch: madeUpPatch, connected: 'through the boot ROM, picked again', ...o });
// each of these reads 32 MiB twice and packs a boot image again
vi.setConfig({ testTimeout: 30_000 });
const reports = new Map<string, Promise<{ p: UnknownPanel } & Awaited<ReturnType<typeof run>>>>();
/** The report on such a panel, made once for all tests that only look at it. */
const made = (o: Oddities = {}) => {
  const key = JSON.stringify(o);
  const report = reports.get(key) ?? unknownPanel(o).then(async (p) => {
    // a clock that stands: how long it took is in the report, and a digit more would cut another word
    const clock = vi.spyOn(Date, 'now').mockReturnValue(1_800_000_000_000);
    try { return { p, ...await run(p) }; } finally { clock.mockRestore(); }
  });
  reports.set(key, report);
  return report;
};
const line = (text: string, label: string) => text.split('\n').find((l) => l.startsWith(`${label}: `)) ?? `no line ${label}`;
/** The lines that are always there. The lists (second stage, device trees, ramdisk, fstab) go first when there is no room, and the report names them. */
const LABELS = ['Model', 'Boot', 'Header', 'Command line', 'Kernel', 'Dry run', 'Driver load', 'Driver', 'Watchdog', 'Kernel config', 'Restart codes', 'USB', 'USB set by init', 'Init and Magisk', 'Memory', 'Magisk logs', 'Alarm pins', 'Boot props', 'System', 'Vendor', 'Version', 'Init', 'U-Boot', 'Others'];
const DECIDE = ['Model', 'Dry run', 'Driver load', 'Driver', 'Watchdog', 'Kernel config', 'Restart codes', 'USB', 'Magisk logs', 'System'];

describe('the report on a 2020 panel', () => {
  it('answers everything on the list, whole and within one report', async () => {
    const { text, backup, p } = await made();
    expect(text.length).toBeLessThanOrEqual(TEXT_MAX);
    expect(text).not.toMatch(/couldn't tell|not read/);
    expect(text).toContain('Chip PX30, flash 15269888 sectors. Connected through the boot ROM, picked again.');
    expect(text).toContain('as 2021 up to security, then cache+c0000 system+300000 metadata+8000 vendor+c0000 oem+40000 logo+4000 dhstorage+4000 frp+400 userdata+933bdf');
    for (const label of LABELS) expect(text, label).toContain(`\n${label}: `);
    expect(line(text, 'Boot')).toMatch(/^Boot: 2 reads equal, sha256:[\da-f]{64}$/);
    expect(line(text, 'Header')).toMatch(/v0, page 2048, kernel 9000000@.*checksum not ours, as in 2021, ends at 0x[\da-f]+, after it empty, signed: no/);
    expect(line(text, 'Kernel')).toBe('Kernel: 4.4.138 #7 SMP PREEMPT Tue Jun 16 10:00:00 CST 2020, arm64 yes');
    expect(line(text, 'Dry run')).toMatch(/^Dry run: fits, \d+ KiB free of 32768 KiB, nothing else in the ramdisk changed, Undo's comparison match$/);
    expect(line(text, 'Second stage')).toBe('Second stage: 5 files, checksums ok; logo.bmp 1024x600x8, logo_kernel.bmp 1024x600x8');
    expect(line(text, 'Device trees')).toMatch(/rk-kernel\.dtb: "Rockchip PX30 AD R35 MB board v1"; px30-snj2\.dtb px30-snj3\.dtb: "Rockchip PX30 AD R35 MB board v2"$/);
    expect(line(text, 'Alarm pins')).toBe('Alarm pins: the same 10 as 2021');
    expect(line(text, 'Model')).toBe("Model: can't be read here, no file names it. Its /init knows DHI-VTH5321G-W DHI-VTH5341G-W");
    expect(line(text, 'Driver load')).toBe('Driver load: insmod /vendor/lib/modules/lamydriver.ko @ on post-fs-data (init.lamy.rc)');
    expect(line(text, 'Driver')).toMatch(/^Driver: lamydriver\.ko \d+ bytes, sha256:[\da-f]{64}, for this kernel, cleanup yes, never gives back: pm_notifier timer \(1 others it does\), watchdog names: none$/);
    expect(line(text, 'Watchdog')).toMatch(/^Watchdog: init: service watchdogd \/sbin\/watchdogd 10 20; start watchdogd @ on init \(init\.rockchip\.rc\)\. device tree: watchdog@ff1e0000 okay\. \/dev\/watchdog in lamy_base of 5 programs$/);
    expect(line(text, 'Kernel config')).toMatch(/^Kernel config: PANIC_TIMEOUT=5, on: WATCHDOG DW_WATCHDOG .*off: PANIC_ON_OOPS/);
    expect(line(text, 'Restart codes')).toBe('Restart codes: loader 5242c301, bootloader 5242c301, recovery 5242c303 (all 3 device trees agree)');
    expect(line(text, 'USB')).toMatch(/persist\.sys\.usb\.config=none, then mtp\. device tree: usb@ff300000 otg okay\. adbd started on sys\.usb\.config=adb$/);
    expect(line(text, 'USB set by init')).toBe('USB set by init: setprop sys.usb.configfs 1 @ on boot (init.rc)');
    expect(line(text, 'Init and Magisk')).toMatch(/split policy yes, selinux_version no, two-stage no/);
    expect(line(text, 'Memory')).toMatch(/new ramdisk \d+ bytes \(was \d+\), no initrd= limit, new overlaps: none$/);
    expect(line(text, 'Magisk logs')).toBe('Magisk logs: magisk.log missing | magisk.log.bak missing | folder /magisk no');
    expect(line(text, 'System')).toContain(`has ${ADB_SWITCH}: no`);
    expect(line(text, 'System')).toMatch(/all 22 there; others: LamyElevator$/);
    expect(line(text, 'Vendor')).toContain('modules: lamydriver.ko');
    expect(line(text, 'Version')).toContain('incremental=V4.400.0000000.6.R.20200616');
    expect(line(text, 'Init')).toMatch(/^Init: switches: no lamy\.debug or lamy\.root line\. adbd: class core.*triggers we need: both there\. services we stop: missing lamykeystore lamypropserver lrcserver lamykillprocess; others: none/);
    expect(line(text, 'Others')).toContain('cache ext4, metadata zeros, oem ext4, userdata f2fs; misc asks for nothing at 0x0 and 0x4000; recovery v0');
    expect(backup?.boot).toEqual(p.boot);
    // the whole of it, to read, and for Gather's own test (gather/worker/test/every-report.test.mjs)
    await expect(`${text}\n`).toMatchFileSnapshot('./version-report.txt');
  });

  it('names the alarm pins that differ, from the device tree the panel takes', async () => {
    expect(line((await made({ pins: [17, 33, 99, 101, 103, 104, 105, 108, 110, 111] })).text, 'Alarm pins')).toBe('Alarm pins: missing 13, also 33');
  });

  it('counts in what the init files of system and vendor say, and a script it couldn\'t read', async () => {
    const { text } = await made({ late: true });
    expect(line(text, 'Kernel config')).toMatch(/init: write \/proc\/sys\/kernel\/panic 20 @ on init \(late\.rc\); write \/proc\/sys\/kernel\/panic_on_oops 0 @ on boot \(late\.rc\)$/); // two files of one name
    expect(line(text, 'Driver load')).toMatch(/\(init\.lamy\.rc\); 1 script of init couldn't be read$/);
  });

  it('says whether adb is on, and the product\'s name, as they are written', async () => {
    const { text } = await made({ usb: 'mtp,adb', product: 'Rockchip PX30' });
    expect(line(text, 'USB')).toContain('persist.sys.usb.config=none, then mtp,adb.');
    expect(line(text, 'Version')).toContain('product.model=Rockchip PX30');
  });

  it('says so when adbd has the one switch without which Kiln never gets in, as it does from 2021 on', async () => {
    expect(line((await made({ withSwitch: true })).text, 'System')).toContain(`has ${ADB_SWITCH}: yes`);
  });

  it.each<[Oddities, RegExp]>([
    [{ noKernelLogo: true }, /^Dry run: stops: This boot image is missing expected splash entries \(logo_kernel\.bmp\)\. Nothing was written\. Without our splash: the same$/],
  ])('%o: the exact step at which our change stops, and all the rest', async (o, why) => {
    const { text, backup } = await made(o);
    expect(line(text, 'Dry run')).toMatch(why);
    expect(text.match(/.*couldn't tell.*/g)).toEqual(['Memory: couldn\'t tell (the dry run made no ramdisk)']);
    expect(backup).toBeDefined();
  });

  it('fits a panel with far more files too, and keeps the answers that decide', async () => {
    const { text } = await made({ long: true });
    expect(text.length).toBeLessThanOrEqual(TEXT_MAX);
    expect(text).toContain('(cut)');
    expect(line(text, 'Dry run')).toContain("Undo's comparison match");
    expect(line(text, 'System')).toContain(`has ${ADB_SWITCH}: no`);
    for (const label of LABELS) expect(text, label).toContain(`\n${label}: `);
    for (const label of DECIDE) expect(line(text, label), label).not.toContain('(cut)');
    expect(text).toMatch(/\nCut for room: Ramdisk, /);
  });

  it('goes on past the leftover bytes, with both ways to treat them, and an install still stops there', async () => {
    const { text, p, backup } = await made({ tail: true, logs: true });
    expect(line(text, 'Header')).toContain('after it data');
    expect(line(text, 'Leftover')).toMatch(/^Leftover: 1024 bytes at 0x9f7800 after the last block, unknown, \d+ different byte values, sha256:[\da-f]{64}$/);
    expect(line(text, 'Dry run')).toMatch(/^Dry run: an install stops at the leftover\. Dropped: fits, \d+ KiB free of 32768 KiB, .*Undo's comparison match\. Kept behind the new end: fits, \d+ KiB free, Undo's comparison match$/);
    await expect(madeUpPatch(new Map([['boot', p.boot]]), true)).rejects.toThrow(/data after its last block/);
    expect(backup?.boot).toEqual(p.boot); // all of it, as it was
  });

  it('says which model it read, and never takes one for the other or guesses', async () => {
    expect(line((await made({ ours: true, model: 'DHI-VTH5321GW-W' })).text, 'Model')).toBe('Model: DHI-VTH5321GW-W (hwid and subtype). ATTENTION: NOT the DHI-VTH5341G-W that was picked');
    expect(line((await made({ model: 'DHI-VTH5341G-W' })).text, 'Model')).toBe('Model: DHI-VTH5341G-W (hwid and subtype), as picked');
  });

  it('says first that the startup software is already ours, and offers it to nobody as a way back', async () => {
    const { text, changed, backup } = await made({ ours: true, model: 'DHI-VTH5321GW-W' });
    expect(text.split('\n')[3]).toMatch(/^ATTENTION: its startup software was already changed by Glassworks\./);
    expect(changed).toBe(true);
    expect(backup).toBeUndefined();
    expect((await made()).changed).toBeUndefined();
  });

  it('asks for what our boot files really use', () => {
    const read = (f: string) => readFileSync(new URL(`../../tools/root/${f}`, import.meta.url), 'utf8');
    const sh = read('glassworks_frame.sh'), rc = read('glassworks.rc');
    const words = (name: string) => sh.split('\n').find((l) => l.startsWith(`${name}="`))?.split('"').at(1)?.split(' ') ?? [];
    expect(words('DAHUA_APP_DIRS')).toEqual(APP_FOLDERS.app);
    expect(words('DAHUA_PRIV_APP_DIRS')).toEqual(APP_FOLDERS['priv-app']);
    expect([...words('DAHUA_OUTPUT_GPIOS'), ...words('DAHUA_INPUT_GPIOS')].map(Number)).toEqual(PINS);
    expect([...rc.matchAll(/^ {4}stop (\S+)$/gm)].map(([, s]) => s)).toEqual(SERVICES);
    expect(rc).toContain(`setprop ${ADB_SWITCH} 1`);
  });
});

describe('nothing of a person or of one unit gets into the report', () => {
  it('whatever the panel\'s files, folders, versions and device trees are called', async () => {
    const { text } = await made({ personal: true });
    for (const s of [...Object.values(PERSONAL), 'alice', 'hunter2', 'home.example', 'unit7x9', PERSONAL.key.slice(0, 12)]) expect(text.split('\n').filter((l) => l.toLowerCase().includes(s.toLowerCase())), s).toEqual([]);
    // and what is the version's own is still there
    expect(line(text, 'Kernel')).toBe('Kernel: 4.4.138 and a name #7 SMP PREEMPT Tue Jun 16 10:00:00 CST 2020, arm64 yes');
    expect(line(text, 'Command line')).toBe('Command line: buildvariant=userdebug androidboot.hardware=[removed] other (3)');
    expect(line(text, 'Model')).toMatch(/ATTENTION: NOT the DHI-VTH5341G-W/);
    expect(line(text, 'System')).toMatch(/all 22 there; others: LamyElevator other \(4\)$/);
    expect(line(text, 'Vendor')).toBe('Vendor: modules: lamydriver.ko other (2), overlays: other (2)');
    expect(line(text, 'Version')).toContain('display.id=px30_evb-userdebug 8.1.0 OPM8.190505.001 [removed] test-keys');
    expect(line(text, 'Driver')).toContain('for 4.4.1 and a name SMP preempt, depends on other (2)');
  });
});

describe('it only reads, and only where it may', () => {
  const FORBIDDEN = ['security', 'dhstorage', 'logo', 'frp', 'backup', 'trust', 'resource', 'kernel'];

  it('no other command reaches the panel, and no read leaves the places on the list', async () => {
    for (const o of [{}, { tail: true, logs: true }, { long: true }]) {
      const { p, text } = await made(o);
      expect([...new Set(p.commands.map((c) => c.opcode))].every((c) => READ_COMMANDS.includes(c))).toBe(true);
      expect(p.device.resetLog).toEqual([]);
      for (const { opcode, lba, sectors } of p.commands) {
        if (opcode !== Opcode.ReadLba) continue;
        if (lba + sectors <= 64) continue; // the partition table
        const part = TABLE_2020.find((x) => lba >= x.startLba && lba + sectors <= x.startLba + x.sectors);
        expect(part, `a read at 0x${lba.toString(16)}`).toBeDefined();
        expect(FORBIDDEN).not.toContain(part!.name);
        expect((lba + sectors - part!.startLba) * 512, part!.name).toBeLessThanOrEqual(LOOKS[part!.name]!);
      }
      expect(text).not.toContain('SECRET');
      expect(text).not.toContain('5a5a5a5a');
      const reads = (part: string) => { const from = lbaOf(part); return p.commands.filter((c) => c.opcode === Opcode.ReadLba && c.lba >= from && c.lba < from + TABLE_2020.find((x) => x.name === part)!.sectors).map((c) => [(c.lba - from) * 512, c.sectors * 512] as const); };
      // misc: the two places for a waiting request, and nothing between them
      expect(reads('misc')).toEqual([[0, 2048], [0x4000, 2048]]);
      // cache: no block of any file but the two logs ever leaves the panel
      const others = reads('cache').filter(([at, n]) => new TextDecoder('latin1').decode(p.device.rawSectors(lbaOf('cache') + at / 512, n / 512)).includes('SECRET-UNIT'));
      expect(others).toEqual([]);
      expect(reads('cache').length).toBeGreaterThan(2);
    }
  });

  it('the connection itself refuses the rest, whoever asks', async () => {
    const p = await unknownPanel();
    const panel = await p.reader(LOOKS);
    for (const part of [...FORBIDDEN, 'nothing-like-it', 'constructor']) await expect(panel.read(part, 0, 512)).rejects.toThrow(/isn't read there|there is no/);
    await expect(panel.read('userdata', 4096, 512)).rejects.toThrow("userdata isn't read there");
    await expect(panel.read('boot', -512, 512)).rejects.toThrow("boot isn't read there");
    for (const [at, n] of [[NaN, 512], [0, NaN], [0.5, 512]] as const) await expect(panel.read('boot', at, n)).rejects.toThrow("boot isn't read there");
    const all: Looks = { boot: Infinity };
    await expect((await p.reader(all)).read('boot', 32 * 1024 * 1024, 512)).rejects.toThrow("boot isn't read there");
    expect(Object.keys(panel).filter((k) => /write|flash|reset|reboot|erase/i.test(k))).toEqual([]);
    expect(NotARead).toBeDefined();
  });
});

describe('what couldn\'t be read is never said to be missing, none or as it should be', () => {
  it('folders of vendor and system, and the rest of their lines stays', async () => {
    const { text } = await made({ broken: ['vendor/lib/modules', 'vendor/overlay', 'system/priv-app', 'system/media'] });
    expect(line(text, 'Vendor')).toBe('Vendor: modules: couldn\'t be read, overlays: couldn\'t be read');
    expect(line(text, 'System')).toMatch(/^System: adbd \d+ bytes, has .*\. Boot animation not known\. App folders we mask: priv-app couldn't be read, all others there; others: none$/);
    expect(line(text, 'Driver')).toMatch(/^Driver: couldn't tell \(/);
  });

  it('init files: every line that is made of them says first that some are missing', async () => {
    for (const broken of [['vendor/etc/init/late.rc'], ['vendor/etc/init/hw']]) {
      const { text } = await made({ late: true, broken });
      for (const label of ['Driver load', 'Watchdog', 'Kernel config', 'USB', 'USB set by init', 'Init']) expect(line(text, label), label).toContain(`${label}: (not all read: 1 init file or folder) `);
      expect(line(text, 'Version')).not.toContain('not all read');
    }
  });

  it('files with properties', async () => {
    const one = (await made({ broken: ['system/build.prop'] })).text;
    for (const label of ['Model', 'Version', 'Boot props', 'USB']) expect(line(one, label), label).toMatch(/^[\w -]+: \(not all read: 1 file with properties\) /);
    expect(line(one, 'Version')).toContain('lamy.version=V4.400.0000000.6.R');
    const p = await unknownPanel({ broken: ['system/build.prop', 'vendor/build.prop'] });
    p.device.writeSectors(lbaOf('boot'), new Uint8Array(1 << 20).fill(7));
    const none = (await run(p)).text;
    expect(line(none, 'Boot props')).toBe('Boot props: couldn\'t tell (no file with properties could be read)');
    expect(line(none, 'Version')).toBe('Version: couldn\'t tell (no file with properties could be read)');
    expect(line(none, 'Kernel')).toBe('Kernel: couldn\'t tell (the boot image couldn\'t be taken apart)');
    for (const label of ['Init', 'Kernel config', 'USB']) expect(line(none, label), label).toMatch(/not all read: the ramdisk|couldn't tell/);
    expect(none).not.toContain('Device trees: none');
  });

  it('a whole partition', async () => {
    const p = await unknownPanel();
    p.device.writeSectors(lbaOf('vendor'), new Uint8Array(65536).fill(9));
    const { text } = await run(p);
    for (const label of ['Driver load', 'Kernel config', 'Init', 'Version', 'Model']) expect(line(text, label), label).toMatch(/^[\w ]+: \(not all read: vendor\) /);
  });

  it('the second stage', async () => {
    const p = await unknownPanel(), b = await madeUpBoot(), v = new DataView(b.buffer), up = (n: number) => Math.ceil(n / 2048) * 2048;
    b[2048 + up(v.getUint32(8, true)) + up(v.getUint32(16, true)) + 512]! ^= 0xff;
    p.device.writeSectors(lbaOf('boot'), b);
    const { text } = await run(p);
    for (const label of ['Restart codes', 'Alarm pins']) expect(line(text, label)).toBe(`${label}: couldn't tell (the second stage couldn't be taken apart)`);
    expect(text).not.toContain('Device trees: none');
  });

  it('a Loader that answers with cc for the other partitions', async () => {
    const p = await unknownPanel();
    for (const [part, n] of [['uboot', 4 << 20], ['misc', 0x5000], ['recovery', 4096]] as const) p.device.writeSectors(lbaOf(part), new Uint8Array(n).fill(0xcc));
    const { text } = await run(p);
    expect(line(text, 'U-Boot')).toBe('U-Boot: every byte is cc: this Loader doesn\'t let it be read');
    expect(line(text, 'Others')).toMatch(/; misc can't be read \(all cc\); recovery can't be read \(all cc\)$/);
  });

  it('a property that no file has isn\'t as in 2021', async () => {
    const real = { ko: new Uint8Array(0), adbd: new Uint8Array(4), prop: 'x=1', defaults: '', vendor: 'y=1' };
    expect(line((await made({ real })).text, 'Version')).toBe('Version: none named');
    expect(line((await made({ real: { ...real, prop: 'ro.product.model=px30_evb' } })).text, 'Version')).toBe('Version: as 2021');
  });
});

describe('whatever goes wrong, there is a report', () => {
  it.each<[string, number, RegExp, boolean]>([
    ['in the first read of boot', 100, /^Boot: couldn't tell \(The device was disconnected\)/m, false],
    ['in the second read', 700, /^Boot: read once only, sha256:/m, false],
    ['while it looks into system', 1035, /^Dry run: fits/m, true],
  ])('the cable goes %s', async (_when, cutAt, says, backup) => {
    const p = await unknownPanel();
    p.cutAt = cutAt;
    const r = await run(p);
    expect(r.text).toMatch(says);
    expect(r.text).toContain('Others: not read, the connection was lost');
    if (backup) for (const label of ['System', 'Driver load', 'Version', 'Init']) expect(line(r.text, label), label).toMatch(/the connection was lost/);
    expect(!!r.backup).toBe(backup);
    for (const label of LABELS) expect(r.text, label).toContain(`\n${label}: `);
  });

  it('two reads that differ: no dry run, and nothing offered as a way back', async () => {
    const p = await unknownPanel();
    const read = p.device.bulkIn.bind(p.device);
    let boots = 0;
    p.device.bulkIn = async (n) => { const d = await read(n); const c = p.commands.at(-1)!; if (n > 512 && c.lba === lbaOf('boot') && ++boots === 2) { const x = d.slice(); x[1000]! ^= 1; return x; } return d; };
    const r = await run(p);
    expect(line(r.text, 'Boot')).toMatch(/2 reads differ from byte 0x3e8, first sha256:/);
    expect(line(r.text, 'Dry run')).toContain('not tried');
    expect(r.backup).toBeUndefined();
  });

  it('a Loader that answers boot with cc', async () => {
    const p = await unknownPanel();
    p.device.writeSectors(lbaOf('boot'), new Uint8Array(32 * 1024 * 1024).fill(0xcc));
    const r = await run(p);
    expect(line(r.text, 'Boot')).toBe("Boot: every byte is cc: this Loader doesn't let it be read");
    expect(line(r.text, 'System')).toContain(`has ${ADB_SWITCH}: no`);
    expect(r.backup).toBeUndefined();
  });

  it.each<[string, (p: UnknownPanel) => Promise<void> | void]>([
    ['noise for a boot image', (p) => { p.device.writeSectors(lbaOf('boot'), new Uint8Array(1 << 20).fill(7)); }],
    ['a header whose sizes run past the end', async (p) => { const b = await madeUpBoot(); new DataView(b.buffer).setUint32(8, 0xffffff00, true); p.device.writeSectors(lbaOf('boot'), b); }],
    ['a ramdisk that unpacks without end', async (p) => {
      const b = await madeUpBoot(), v = new DataView(b.buffer), at = 2048 + Math.ceil(v.getUint32(8, true) / 2048) * 2048, bomb = new Uint8Array(gzipSync(new Uint8Array(80 << 20)));
      b.set(bomb, at); b.fill(0, at + bomb.length, at + v.getUint32(16, true)); v.setUint32(16, bomb.length, true); p.device.writeSectors(lbaOf('boot'), b);
    }],
    ['a system that is no filesystem', (p) => { p.device.writeSectors(lbaOf('system'), new Uint8Array(65536).fill(9)); }],
    ['a system whose superblock lies', (p) => { const d = p.device.rawSectors(lbaOf('system'), 8); new DataView(d.buffer).setUint32(1024 + 24, 60, true); p.device.writeSectors(lbaOf('system'), d); }],
    ['a system whose root folder is a tree that points to itself', (p) => {
      const at = lbaOf('system'), get = (block: number) => p.device.rawSectors(at + block * 8, 8), put = (block: number, d: Uint8Array) => { p.device.writeSectors(at + block * 8, d); };
      const node = (v: DataView, o: number, entries: number, depth: number) => { v.setUint16(o, 0xf30a, true); v.setUint16(o + 2, entries, true); v.setUint16(o + 6, depth, true); for (let e = 0; e < entries; e++) { v.setUint32(o + 16 + e * 12, 16_000, true); v.setUint16(o + 20 + e * 12, 0, true); } };
      const size = new DataView(get(0).slice().buffer).getUint16(1024 + 88, true), table = new DataView(get(1).slice().buffer).getUint32(8, true);
      const inodes = get(table).slice(), loop = new Uint8Array(4096);
      node(new DataView(inodes.buffer), size + 40, 1, 1); node(new DataView(loop.buffer), 0, 2, 1);
      put(table, inodes); put(16_000, loop);
    }],
    ['a system whose folders point nowhere', (p) => { for (let b = 1; b < 600; b++) p.device.writeSectors(lbaOf('system') + b * 8, new Uint8Array(4096).fill(0xff)); }],
  ])('%s', async (_what, damage) => {
    const p = await unknownPanel();
    await damage(p);
    const r = await run(p);
    for (const label of LABELS) expect(r.text, label).toContain(`\n${label}: `);
    expect(r.text).toMatch(/couldn't tell|no boot image|no Android boot image/);
    expect(line(r.text, 'Others')).toContain('userdata f2fs');
    expect(r.text.length).toBeLessThanOrEqual(TEXT_MAX);
  });

  it('a ramdisk that unpacks without end isn\'t unpacked a second time without a limit', async () => {
    const p = await unknownPanel();
    const b = await madeUpBoot(), v = new DataView(b.buffer), at = 2048 + Math.ceil(v.getUint32(8, true) / 2048) * 2048, bomb = new Uint8Array(gzipSync(new Uint8Array(80 << 20)));
    b.set(bomb, at); b.fill(0, at + bomb.length, at + v.getUint32(16, true)); v.setUint32(16, bomb.length, true); p.device.writeSectors(lbaOf('boot'), b);
    const patch = vi.fn(madeUpPatch);
    const r = await run(p, { patch });
    expect(patch).not.toHaveBeenCalled();
    expect(line(r.text, 'Dry run')).toBe('Dry run: not tried, as its ramdisk wasn\'t unpacked (it unpacks to more than 64 MiB)');
    // so nobody knows whether it was changed before, and it isn't offered as the original
    expect(r.text.split('\n')[3]).toBe('Whether its startup software was changed before isn\'t known.');
    expect([r.backup, r.changed]).toEqual([undefined, undefined]);
  });

  it('a stop ends it in system too, where one file that can\'t be read is passed over', async () => {
    const stop = new AbortController();
    const p = await unknownPanel();
    await expect(run(p, { signal: stop.signal, onProgress: (s, x) => { if (s === 'system' && x > 0) stop.abort(); } })).rejects.toThrow();
  });

  it('ends at once when it is stopped', async () => {
    const stop = new AbortController();
    const p = await unknownPanel();
    await expect(run(p, { signal: stop.signal, onProgress: (_s, x) => { if (x > 0.1) stop.abort(); } })).rejects.toThrow();
    expect(p.commands.length).toBeLessThan(200);
  });
});

describe('fit', () => {
  const long = (n: number) => 'word '.repeat(n / 5).trim();
  it('cuts the longest lines first, and never what has to stay', () => {
    const text = fit([{ text: 'keep this', keep: 20 }, { text: `long: ${long(500)}`, keep: 50 }], 200);
    expect(text.length).toBeLessThanOrEqual(200);
    expect(text).toMatch(/^keep this\nlong: word .*\(cut\)\nCut for room: long\.$/);
    // a list whose first words say nothing goes whole, and is named
    expect(fit([{ text: 'keep this', keep: 20 }, { text: `list: ${long(500)}`, keep: 0, rank: 2 }], 90)).toBe('keep this\nCut for room: list.');
  });
  it('takes more of what doesn\'t decide before it goes on with what does', () => {
    const text = fit([{ text: `decides: ${long(300)}`, keep: 310, rank: 0 }, { text: `other: ${long(300)}`, keep: 250 }], 480);
    expect(text).toContain(`decides: ${long(300)}\n`);
    expect(text).toMatch(/Cut for room: other\.$/);
  });
  it('says of every line that it was cut, also when all of them are as long as they can be', () => {
    for (const keep of [20, 130, 480]) {
      const parts = Array.from({ length: 30 }, (_, i) => ({ text: `Line ${i}: ${long(900)} end${i}`, keep, rank: (i % 3) as 0 | 1 | 2 }));
      const text = fit(parts);
      expect(text.length).toBeLessThanOrEqual(TEXT_MAX);
      const named = / Cut for room: (.*)\.$/.exec(text.replace(/\n/g, ' '))?.[1]?.split(', ') ?? [];
      parts.forEach((p, i) => { const there = text.split('\n').find((l) => l.startsWith(`Line ${i}: `)); if (there !== p.text) expect(named, `Line ${i}`).toContain(`Line ${i}`); if (i % 3 !== 2) expect(there, `Line ${i}`).toBeDefined(); });
    }
  });
  it('ends with lines that have no space to cut at, and takes no more away than it has to', () => {
    const text = fit([{ text: `list: ${'x'.repeat(500)}`, keep: 0, rank: 2 }, { text: `a: ${'y'.repeat(300)}`, keep: 300 }], 400);
    expect(text.length).toBeLessThanOrEqual(400);
    expect(text).toMatch(/Cut for room: .*list/);
    const near = fit([{ text: `first: ${'x'.repeat(300)}`, keep: 50 }, { text: 'second', keep: 10 }], 310);
    expect(near.length).toBeGreaterThan(290);
    expect(fit([{ text: 'x'.repeat(50), keep: 50 }], 10).length).toBeLessThanOrEqual(10);
  });
});
