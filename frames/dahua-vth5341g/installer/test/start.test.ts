// The parts of the version check that read one thing each (#5751): Magisk's log, a kernel module, the init files, and what may
// be quoted from any of them.
import { describe, expect, it } from 'vitest';
import { clean, kernel, label, list, model, name, names, node, version } from '../src/clean';
import { logLines, readLog } from '../src/magisk-log';
import { lookAtModule, moduleLine } from '../src/module';
import { changedBy, configLine, driverLoads, memoryLine, rcLines, scripts, watchdogLine } from '../src/start';
import { APP_FOLDERS, SERVICES } from '../src/check';
import { MAGISK_LOGS, PERSONAL, fakeModule } from './unknown-version';

describe('Magisk\'s log', () => {
  it('tells its milestones with their seconds, and never quotes a line', () => {
    expect(logLines(MAGISK_LOGS['magisk.log'])).toBe('started 0.0, post-fs-data 0.4, environment 0.4, post-fs-data.d 1.1, our module 1.2; last 1.4 another line');
    expect(logLines(MAGISK_LOGS['magisk.log.bak'])).toBe('started 0.0, post-fs-data 0.4, post-fs-data.d 1.0, late_start 6.8, boot-complete 24.9, and nothing after it');
  });
  it('a folder that can\'t be read isn\'t a missing log', async () => {
    const fs = (readdir: () => Promise<{ name: string }[]>) => ({ readdir, exists: async () => false }) as never;
    expect(await readLog(fs(async () => [{ name: 'recovery' }]), 'magisk.log')).toBe('missing');
    await expect(readLog(fs(async () => { throw new Error('stopped after 120 s'); }), 'magisk.log')).rejects.toThrow('stopped after 120 s');
  });
  it('safe mode, an app\'s line, a clock that was set, and noise', () => {
    const line = (time: string, said: string) => `${time}   200   203 I : ${said}\n`;
    expect(logLines(line('01-01 08:00:00.000', 'Magisk 31.1(31100) daemon started') + line('01-01 08:00:01.000', '* Safe mode triggered') + line('01-01 08:00:02.000', 'su: request from uid=[10123] com.example.bank')))
      .toBe('started 0.0, SAFE MODE 1.0; last 2.0 another line');
    expect(logLines(line('01-01 08:00:00.000', 'Magisk 31.1(31100) daemon started') + line('06-02 08:00:01.000', '** late_start service mode running'))).toContain('late_start clock changed');
    expect(logLines('\0\0\0')).toBe('no line of Magisk\'s');
  });
});

it('nothing that looks like an address, a serial, a key or a network is quoted', () => {
  for (const s of ['androidboot.serialno=7F3K9ABC', 'x 02:00:5e:10:20:30', 'host 192.0.2.7', 'fe80::1ff:fe23:4567:890a', 'id 5ec2e7ab12cd34ef', 'psk="hunter2"', 'ssid: Maple House', 'token=abcdef', 'robin@example.com', `k ${'Qz'.repeat(20)}`])
    expect(clean(s), s).toMatch(/^[^[]{0,24}\[removed\]$/);
  expect(clean('insmod /vendor/lib/modules/lamydriver.ko')).toBe('insmod /vendor/lib/modules/lamydriver.ko');
  expect(clean('x'.repeat(20).concat(' ').repeat(20))).toHaveLength(90);
});

it('keys and base64 with any of its characters, and texts without an end, are taken out too', () => {
  for (const s of ['key=abc', 'wifi.pwd=abc', 'secret=abc', `id_${PERSONAL.hex}`, `x ${PERSONAL.key}`, 'x q8/Zk-3_tYw9XcVb2NmLp0Rs', PERSONAL.serial, `owner=${PERSONAL.serial}`, `/mnt/${PERSONAL.number}`]) expect(clean(s), s).toMatch(/^[^[]{0,24}\[removed\]$/);
  for (const s of ['userdata>/data f2fs wait,check,notrim,encryptable=/metadata/key_file', 'write /proc/sys/kernel/panic_on_oops 1', 'Rockchip PX30 AD R35 MB board v2', 'arch/arm64/boot/dts/rockchip/px30-snj2.dtb', 'class core, disabled, seclabel u:r:adbd:s0']) expect(clean(s)).toBe(s);
  const began = performance.now();
  clean('x'.repeat(1_000_000)); clean('a:'.repeat(500_000)); clean('serial '.repeat(150_000));
  expect(performance.now() - began).toBeLessThan(500);
});

it('a name is quoted when it can\'t be a unit\'s or a person\'s, and counted otherwise', () => {
  for (const known of [...SERVICES, ...APP_FOLDERS.app, ...APP_FOLDERS['priv-app'], 'framework-res__auto_generated_rro.apk', 'init.rk30board.bootmode.unknown.rc', 'dhcpcd_bt-pan', 'rk30xxnand_ko.ko.3.0.36+', 'res/images/charger/battery_scale.png']) expect(name(known)).toBe(known);
  expect(names(['LamyElevator', PERSONAL.mail, `a-${PERSONAL.number}`, PERSONAL.hex, 'two words', 'x'.repeat(80)])).toBe('LamyElevator other (5)');
  expect(names([])).toBe('none');
  // a value with several: one that can't be quoted doesn't hide the rest
  expect([list('mtp,adb'), list('adb'), list(`mtp,${PERSONAL.serial},adb`), list(PERSONAL.mail)]).toEqual(['mtp,adb', 'adb', 'mtp,another name,adb', 'another name']);
  // a product can have words, one space between them, and no longer than any other name
  expect([label('Rockchip PX30'), label('px30_evb')]).toEqual(['Rockchip PX30', 'px30_evb']);
  for (const no of [`Rockchip ${PERSONAL.serial}`, `Panel of ${PERSONAL.mail}`, 'token abc', 'two  spaces', 'word '.repeat(14).trim(), '']) expect(label(no), no).toBe('another name');
  expect([node('watchdog@ff1e0000'), node(PERSONAL.mail), node(`usb@${PERSONAL.hex}`)]).toEqual(['watchdog@ff1e0000', 'another name', 'another name']);
});

it('a kernel is told by its version, build and date', () => {
  const told = (build: string, r = '4.4.138') => kernel({ release: r, build });
  expect(told('#1 SMP PREEMPT Fri Apr 3 11:54:02 CST 2026')).toBe('4.4.138 #1 SMP PREEMPT Fri Apr 3 11:54:02 CST 2026');
  expect(told('#1 SMP PREEMPT Fri Apr  3 11:54:02 2026')).toBe('4.4.138 #1 SMP PREEMPT Fri Apr 3 11:54:02 2026');
  expect(told(`#9 ${PERSONAL.mail}`, `4.4.138-${PERSONAL.serial}`)).toBe('4.4.138 and a name #9 no date');
});

it('versions and models have a shape, and anything else in their place is left out', () => {
  for (const v of ['V4.400.0000003.0.R.20210721', 'px30_evb-userdebug 8.1.0 OPM8.190505.001 eng.20200616 test-keys', '2019-06-05', 'V4.400.0000000.6.R']) expect(version(v)).toBe(v);
  expect(version(`V4.400 ${PERSONAL.mail} eng.alice.20200616 ${PERSONAL.serial}`)).toBe('V4.400 [removed]');
  for (const m of ['DHI-VTH5341G-W', 'DHI-VTH5321GW-W', 'DH-VTH5341GS-W-V1', 'VTH5341G']) expect(model(m)).toBe(m);
  for (const m of [PERSONAL.serial, `DHI-VTH5341G-W-${PERSONAL.serial}`, 'Alice']) expect(model(m)).toBe('another name');
});

describe('a kernel module', () => {
  it('says what it takes and never gives back', () => {
    const d = fakeModule(['register_reboot_notifier', 'request_threaded_irq', 'free_irq', 'misc_register', 'watchdog_register_device'], ['init_module']);
    expect(moduleLine(d, '4.4.138')).toBe('for this kernel, cleanup NO, never gives back: reboot_notifier misc (1 others it does), watchdog names: watchdog_register_device');
    expect(moduleLine(d, '4.4.194')).toContain('for 4.4.138 SMP preempt mod_unload aarch64, ');
  });
  it('stops at tables that are far larger than any module has', () => {
    const d = fakeModule(['printk'], ['init_module']), v = new DataView(d.buffer), table = Number(v.getBigUint64(40, true));
    const many = new Uint8Array(table + 64 * 60_000); many.set(d);
    // 60,000 sections that are all the one symbol table
    for (let i = 5; i < 60_000; i++) many.copyWithin(table + 64 * i, table + 64, table + 128);
    new DataView(many.buffer).setUint16(60, 60_000, true);
    const symbols = new Uint8Array(d.length + 24 * 2_000_000); symbols.set(d);
    const sv = new DataView(symbols.buffer); sv.setBigUint64(table + 64 + 24, BigInt(d.length), true); sv.setBigUint64(table + 64 + 32, BigInt(24 * 2_000_000), true);
    for (const bad of [many, symbols]) { const began = performance.now(); expect(() => lookAtModule(bad)).toThrow(/too many/); expect(performance.now() - began).toBeLessThan(200); }
    expect(() => lookAtModule(fakeModule(['x'.repeat(5000)], []))).toThrow(/no symbol table/);
  });
  it('never trips over a damaged one', () => {
    const d = fakeModule(['printk'], ['init_module']);
    for (const bad of [new Uint8Array(0), new Uint8Array(500), d.slice(0, 100), d.slice(0, d.length - 10)]) expect(() => lookAtModule(bad)).toThrow(/no 64-bit ELF file|section table is damaged/);
    for (let i = 0; i < d.length; i++) { const x = d.slice(); x[i]! ^= 0xff; try { moduleLine(x); } catch (e) { expect(e).toBeInstanceOf(Error); } }
  });
});

describe('the init files', () => {
  const rc = rcLines(new Map([['init.rc', '# insmod /no.ko\non fs\n    insmod /a.ko\nservice load /vendor/bin/load.sh\n    class core\nservice watchdogd /sbin/watchdogd 10 20\n    class core\non init\n    start watchdogd\n    write /dev/watchdog V\n'], ['not-an.txt', 'on x\n insmod /b.ko']]));
  it('when the driver is loaded, by a line or by a script', () => {
    expect(scripts(rc)).toEqual(['/vendor/bin/load.sh']);
    expect(driverLoads(rc, [])).toBe('1 lines for other modules');
    expect(driverLoads(rc, ['/vendor/bin/load.sh'])).toBe('by script: service load /vendor/bin/load.sh @ service load (init.rc); 1 lines for other modules');
    expect(driverLoads([], [])).toBe('no line and no script of init loads a module');
    expect(driverLoads([], [], 2)).toBe('no line of init loads a module; 2 scripts of init couldn\'t be read');
  });
  it('who feeds a watchdog', () => {
    expect(watchdogLine(rc, 'none', new Map([['a', 'device'], ['b', 'no'], ['c', 'unread']])))
      .toBe('init: service watchdogd /sbin/watchdogd 10 20; write /dev/watchdog V @ on init (init.rc); start watchdogd @ on init (init.rc). device tree: none. /dev/watchdog in a of 2 programs. couldn\'t be read: c');
  });
});

it('a kernel without its config, a ramdisk that is too large, and who changed one', () => {
  expect(configLine(undefined, [])).toBe('no config found in the kernel. init: no panic line');
  const blocks = { kernel: { addr: 0x1000, size: 0x1000 }, ramdisk: { addr: 0x3000, size: 0x800 }, second: { addr: 0x4000, size: 0x100 } };
  expect(memoryLine(0x1800, blocks, 'initrd=0x62000001,0x1000')).toBe('new ramdisk 6144 bytes (was 2048), initrd= allows 4096, TOO LARGE, new overlaps: ramdisk and second');
  const has = (...names: string[]) => changedBy(new Map(names.map((n) => [n, { mode: 0, uid: 0, gid: 0, rdevMajor: 0, rdevMinor: 0, data: new Uint8Array(0) }])) as never);
  expect([has('init', 'sbin/watchdogd'), has('overlay.d/glassworks.rc', '.backup/.magisk'), has('.backup/.magisk'), has('sbin/su')]).toEqual([undefined, 'Glassworks', 'Magisk', 'another root tool']);
});
