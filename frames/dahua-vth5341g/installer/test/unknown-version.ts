// A made-up VTH5341G-W with the 2020 partition table (#5751), for the read-only check's tests and its demo. Every file in it
// is invented: names and shapes as research/hardware.md describes the 2021 firmware, no byte of Dahua's.
import { patchBootImage } from '@glassworks/bootpatch';
import { bootId } from '@glassworks/bootpatch/boot-id';
import { S_IFDIR, S_IFREG, bootImage, cpioNewc, elf, gzipStored, pattern } from '@glassworks/bootpatch/synth';
import { Disk, MemoryStore, mkfs, type Ext4 } from '@glassworks/ext4';
import { openPanelReader, type Looks, type PanelReader } from '@glassworks/kiln-core';
import { Opcode, type RockUsbTransport } from '@glassworks/rockusb';
import { FakeRockUsbDevice, buildFdt, buildGpt, type GptSpec } from '@glassworks/rockusb/fakes';
import { APP_FOLDERS, PINS, SERVICES } from '../src/check';
import { VTH_LAYOUT } from '../src/layout';
import { vthRecipe } from '../src/recipe';
import { ARM64_BUSYBOX, ARM64_MAGISK, EM_AARCH64, ROOT_FILES, chipInfo } from './fakes';

const enc = new TextEncoder();
const ATTRS = { mode: 0o644, uid: 0, gid: 0 }, DIR = { mode: 0o755, uid: 0, gid: 2000 };

/** An address, a serial, a hex id, a number and a key, made up: none of it may ever be in a report. */
export const PERSONAL = { mail: 'alice@home.example', serial: '7F3K9ABC12', hex: '5ec2e7ab12cd34ef', number: '123456789012', key: 'q8/Zk-3_tYw9XcVb2NmLp0RsAa7/Uu' } as const;
const { mail, serial, hex, number, key } = PERSONAL;

/** A kernel module that isn't one: an ELF with the names it would need and have, and nothing else. */
export function fakeModule(needs: readonly string[], has: readonly string[], extra = '', made = 'vermagic=4.4.138 SMP preempt mod_unload aarch64\0depends=\0'): Uint8Array {
  const strings = enc.encode(`\0${[...needs, ...has].join('\0')}\0${extra}\0`), sectionNames = enc.encode('\0.symtab\0.strtab\0.shstrtab\0.modinfo\0');
  const info = enc.encode(made);
  const all = [...needs.map((n): [string, number] => [n, 0]), ...has.map((n): [string, number] => [n, 1])];
  const symbols = new Uint8Array(24 * (1 + all.length)), sv = new DataView(symbols.buffer);
  let name = 1;
  all.forEach(([n, where], i) => { sv.setUint32(24 * (i + 1), name, true); sv.setUint16(24 * (i + 1) + 6, where, true); name += n.length + 1; });
  const parts: [data: Uint8Array, type: number, name: number, link: number][] = [[new Uint8Array(0), 0, 0, 0], [symbols, 2, 1, 2], [strings, 3, 9, 0], [sectionNames, 3, 17, 0], [info, 1, 27, 0]];
  let at = 64;
  const places = parts.map(([d]) => { const here = at; at += Math.ceil(d.length / 8) * 8; return here; });
  const out = new Uint8Array(at + 64 * parts.length), v = new DataView(out.buffer);
  out.set([0x7f, 0x45, 0x4c, 0x46, 2, 1, 1]);
  v.setUint16(18, EM_AARCH64, true); v.setBigUint64(40, BigInt(at), true); v.setUint16(58, 64, true); v.setUint16(60, parts.length, true); v.setUint16(62, 3, true);
  parts.forEach(([d, type, label, link], i) => {
    out.set(d, places[i]!);
    const s = at + 64 * i;
    v.setUint32(s, label, true); v.setUint32(s + 4, type, true); v.setBigUint64(s + 24, BigInt(places[i]!), true); v.setBigUint64(s + 32, BigInt(d.length), true); v.setUint32(s + 40, link, true);
  });
  return out;
}

/** The owner's table, from the issue. */
export const TABLE_2020: GptSpec[] = (([
  ['uboot', 8192], ['trust', 8192], ['misc', 8192], ['resource', 32768], ['kernel', 65536], ['boot', 65536], ['recovery', 131072], ['backup', 229376], ['security', 8192], ['cache', 786432],
  ['system', 3145728], ['metadata', 32768], ['vendor', 786432], ['oem', 262144], ['logo', 16384], ['dhstorage', 16384], ['frp', 1024], ['userdata', 9649119],
]) as [string, number][]).reduce<GptSpec[]>((all, [name, sectors]) => {
  const last = all.at(-1);
  return [...all, { name, startLba: last ? last.startLba + last.sectors : 0x4000, sectors }];
}, []);
export const lbaOf = (name: string) => TABLE_2020.find((p) => p.name === name)!.startLba;

export function bmp(width: number, height: number): Uint8Array {
  const d = new Uint8Array(1078 + width * height);
  const v = new DataView(d.buffer);
  d.set(enc.encode('BM'));
  v.setUint32(2, d.length, true); v.setUint32(10, 1078, true); v.setUint32(14, 40, true);
  v.setInt32(18, width, true); v.setInt32(22, height, true); v.setUint16(26, 1, true); v.setUint16(28, 8, true);
  return d;
}

export async function rsce(files: [string, Uint8Array][]): Promise<Uint8Array> {
  let block = 1 + files.length;
  const at = files.map(([, d]) => { const here = block; block += Math.ceil(d.length / 512); return here; });
  const out = new Uint8Array(block * 512), v = new DataView(out.buffer);
  out.set(enc.encode('RSCE')); out[8] = 1; out[9] = 1; out[10] = 1; v.setUint32(12, files.length, true);
  for (const [i, [name, d]] of files.entries()) {
    const e = 512 * (1 + i);
    out.set(enc.encode('ENTR'), e); out.set(enc.encode(name), e + 4);
    out.set(new Uint8Array(await crypto.subtle.digest('SHA-256', d as Uint8Array<ArrayBuffer>)), e + 224);
    v.setUint32(e + 256, 32, true); v.setUint32(e + 260, at[i]!, true); v.setUint32(e + 264, d.length, true);
    out.set(d, at[i]! * 512);
  }
  return out;
}

const be = (...n: number[]) => { const d = new Uint8Array(n.length * 4); n.forEach((x, i) => { new DataView(d.buffer).setUint32(i * 4, x, false); }); return d; };
function dtb(model: string, pins: readonly number[]): Uint8Array {
  const prop = (name: string, data: Uint8Array) => ({ name, data: [...data] });
  const node = (name: string, props: ReturnType<typeof prop>[], children: unknown[] = []) => ({ name, props, children });
  return buildFdt(node('', [prop('model', enc.encode(`${model}\0`)), prop('compatible', enc.encode('rockchip,px30-ad-r35-mb\0rockchip,px30\0'))], [
    node('syscon@ff010000', [], [node('reboot-mode', [prop('mode-loader', be(0x5242c301)), prop('mode-bootloader', be(0x5242c301)), prop('mode-recovery', be(0x5242c303))])]),
    node('watchdog@ff1e0000', [prop('compatible', enc.encode('snps,dw-wdt\0')), prop('status', enc.encode('okay\0'))]),
    node('usb@ff300000', [prop('dr_mode', enc.encode('otg\0')), prop('status', enc.encode('okay\0'))]),
    ...(pins.length ? [node('dhgpio', [prop('gpio-status-export', be(...pins.flatMap((p) => [Math.floor(p / 32), p % 32, 0, p > 32 ? 1 : 0, 0])))])] : []),
  ]) as never).buf;
}

const DTS = 'arch/arm64/boot/dts/rockchip/';
const INIT_LAMY = `on post-fs-data
    insmod /vendor/lib/modules/lamydriver.ko
${SERVICES.slice(0, 4).map((s) => `service ${s} /system/bin/${s}\n    class main\n    user root\n`).join('\n')}
`;
const DIRS = ['acct', 'cache', 'config', 'data', 'dev', 'mnt', 'oem', 'proc', 'res', 'root', 'sbin', 'storage', 'sys', 'system', 'vendor'];
const TEXTS = ['init.environ.rc', 'init.usb.configfs.rc', 'init.usb.rc', 'init.zygote64_32.rc', 'nonplat_file_contexts', 'nonplat_hwservice_contexts', 'nonplat_property_contexts', 'nonplat_seapp_contexts',
  'nonplat_service_contexts', 'plat_file_contexts', 'plat_hwservice_contexts', 'plat_property_contexts', 'plat_seapp_contexts', 'plat_service_contexts', 'sepolicy', 'ueventd.rc', 'vndservice_contexts',
  'init.connectivity.rc', 'init.rk30board.bootmode.emmc.rc', 'init.rk30board.bootmode.nvme.rc', 'init.rk30board.bootmode.unknown.rc', 'init.rk30board.rc', 'init.rk30board.usb.rc',
  'ueventd.rk30board.rc', 'rk30xxnand_ko.ko.3.0.36+', 'drmboot.ko', 'fstab.rk30board.bootmode.unknown', 'verity_key'];

export interface Oddities {
  /** No `logo_kernel.bmp`, so our splash has no place. */
  noKernelLogo?: boolean;
  /** 1,024 bytes after the boot image's last block, as its owner found them: a repack would drop them. */
  tail?: boolean;
  /** A file that names the model. The real firmware has none: one package is for several models. */
  model?: string;
  /** What the last two starts with our boot image left in cache, and whether the power went while it was in use. */
  logs?: boolean;
  /** Files of a real version, for a look by hand. Never kept in the repository. */
  real?: { ko: Uint8Array; adbd: Uint8Array; prop: string; defaults: string; vendor: string };
  /** It runs our boot image already. */
  ours?: boolean;
  /** adbd with the switch that lets Kiln in, as from 2021 on. The 2020 one has none. */
  withSwitch?: boolean;
  /** Answers this many ms after every 64 KiB, like a real one: for the demo's progress. */
  pace?: number;
  /** Other alarm pins in the device tree the panel takes. */
  pins?: readonly number[];
  /** Its vendor has an init file that sets what a panic does, and starts a script that isn't there. */
  late?: boolean;
  /** Files and folders whose blocks can't be found, as `vendor/overlay`. */
  broken?: readonly string[];
  /** The USB setting of its vendor's build.prop, and its product's name. */
  usb?: string;
  product?: string;
  /** Somebody's own values in every place a report quotes from (PERSONAL). */
  personal?: boolean;
  /** More files and folders with long names than any real panel has. */
  long?: boolean;
}

export async function madeUpBoot(o: Oddities = {}): Promise<Uint8Array> {
  const ramdisk = cpioNewc([
    ...DIRS.map((name) => ({ name, mode: S_IFDIR | 0o755 })),
    { name: 'init', mode: S_IFREG | 0o750, data: elf(EM_AARCH64, new Uint8Array([...pattern(200_000, 31), ...enc.encode('\0/system/etc/selinux/plat_sepolicy.cil\0DHI-VTH5321G-W\0DHI-VTH5341G-W\0')])) },
    { name: 'init.rc', mode: S_IFREG | 0o750, data: 'import /init.lamy.rc\non post-fs-data\n    start vold\non property:sys.usb.config=adb\n    start adbd\non boot\n    setprop sys.usb.configfs 1\non load_persist_props_action\n    load_persist_props\nservice adbd /system/bin/adbd --root_seclabel=u:r:su:s0\n    class core\n    socket adbd stream 660 system system\n    disabled\n    seclabel u:r:adbd:s0\n' },
    { name: 'init.rockchip.rc', mode: S_IFREG | 0o750, data: 'on init\n    start watchdogd\nservice watchdogd /sbin/watchdogd 10 20\n    class core\n' },
    { name: 'init.lamy.rc', mode: S_IFREG | 0o750, data: INIT_LAMY },
    { name: 'prop.default', mode: S_IFREG | 0o600, data: 'ro.secure=1\nro.adb.secure=0\nro.debuggable=1\npersist.sys.usb.config=none\n' },
    { name: 'fstab.rk30board', mode: S_IFREG | 0o640, data: [['system', '/system', 'ext4', 'ro', 'wait,verify'], ['vendor', '/vendor', 'ext4', 'ro', 'wait,verify'], ['oem', '/oem', 'ext4', 'ro', 'wait,check'],
      ['cache', '/cache', 'ext4', 'noatime,nodiratime', 'wait,check'], ['metadata', '/metadata', 'ext4', 'noatime', 'wait,check'], ['userdata', '/data', 'f2fs', 'noatime', 'wait,check,notrim,encryptable=/metadata/key_file'],
      ['misc', '/misc', 'emmc', 'defaults', 'defaults'], ...(o.personal ? [[mail, `/mnt/${serial}`, 'ext4', 'ro', `wait,encryptable=${mail},token=hunter2,keydirectory=/data/${hex}`]] : [])].map(([p, ...rest]) => [`/dev/block/by-name/${p}`, ...rest].join(' ')).join('\n') },
    ...(o.personal ? [`init.${mail}.rc`, `photo-${number}.rc`, `${serial}.rc`, `${hex}.txt`, `a ${mail}`] : []).map((name) => ({ name, mode: S_IFREG | 0o644, data: `service lamy_${hex} /vendor/bin/${serial}\nservice dh${mail} /x\non boot\n    setprop lamy.debug.owner ${serial}\n    setprop lamy.root.key ${key}\n    insmod /vendor/${hex}/lamydriver.ko\n    setprop sys.usb.config ${number}\n` })),
    ...TEXTS.map((name, i) => ({ name, mode: S_IFREG | 0o644, data: `# ${name}\n${'x'.repeat(i)}\n` })),
    ...(o.long ? Array.from({ length: 300 }, (_, i) => ({ name: `some.quite.long.name.of.a.file.number.${i}.rc`, mode: S_IFREG | 0o644, data: `service lamy_service_number_${i} /x\n` })) : []),
  ]);
  const second = await rsce([
    ['rk-kernel.dtb', dtb(o.personal ? `Panel of ${mail} ${serial} ${hex}` : 'Rockchip PX30 AD R35 MB board v1', [33, ...PINS])], ...(o.personal ? [[`${mail}.dtb`, dtb('a', PINS)], [`logo-${number}.bmp`, bmp(8, 8)]] as [string, Uint8Array][] : []), [`${DTS}px30-snj2.dtb`, dtb('Rockchip PX30 AD R35 MB board v2', o.pins ?? PINS)], [`${DTS}px30-snj3.dtb`, dtb('Rockchip PX30 AD R35 MB board v2', PINS)],
    ['logo.bmp', bmp(1024, 600)], ...(o.noKernelLogo ? [] : [['logo_kernel.bmp', bmp(1024, 600)] as [string, Uint8Array]]),
  ]);
  const kernel = pattern(9_000_000, 60);
  kernel.set(enc.encode('ARM\x64'), 0x38);
  kernel.set(enc.encode(`Linux version 4.4.138${o.personal ? `-${mail}` : ''} (${o.personal ? mail : 'builder@example'}) (gcc version 6.3.1) #7 SMP PREEMPT ${o.personal ? `(${mail}) ${serial} ` : ''}Tue Jun 16 10:00:00 CST 2020\n\0`), 5_000_000);
  const config = gzipStored(enc.encode('CONFIG_PANIC_TIMEOUT=5\nCONFIG_WATCHDOG=y\nCONFIG_DW_WATCHDOG=y\n# CONFIG_PANIC_ON_OOPS is not set\nCONFIG_MODULE_UNLOAD=y\nCONFIG_BLK_DEV_INITRD=y\nCONFIG_RD_GZIP=y\n'));
  kernel.set(enc.encode('IKCFG_ST'), 6_000_000); kernel.set(config, 6_000_008); kernel.set(enc.encode('IKCFG_ED'), 6_000_008 + config.length);
  const packed = gzipStored(ramdisk);
  const img = bootImage({ version: 0, pageSize: 2048, kernel, ramdisk: packed, second, cmdline: `buildvariant=userdebug${o.personal ? ` androidboot.dsn=${serial} owner=Unit7x9 wifi.pwd=hunter2 androidboot.hardware=${serial}` : ''}`, id: 'sha1', size: 65536 * 512, ...(o.tail ? { tail: pattern(1024, 3) } : {}) });
  // the maker's own kind of checksum, which isn't the usual one
  img.set((await bootId('SHA-1', [kernel, packed, second])).map((x) => x ^ 0x5a), 576);
  return img;
}

/** Two starts as Magisk v31.1 writes them (native/src/core), with lines that must never be in a report. */
export const MAGISK_LOGS = {
  'magisk.log': `01-02 10:00:00.100   200   200 I : Magisk 31.1(31100) daemon started
01-02 10:00:00.120   200   200 I : * Device API level: 27
01-02 10:00:00.480   200   203 I : ** post-fs-data mode running
01-02 10:00:00.500   200   203 I : * Initializing Magisk environment
01-02 10:00:00.900   200   203 W : mount: preinit dir not found
01-02 10:00:01.000   200   203 W : mount: preinit dir not found
01-02 10:00:01.200   200   203 I : * Running post-fs-data.d scripts
01-02 10:00:01.300   200   203 I : glassworks_dahua_debloat: loading module files
01-02 10:00:01.400   200   203 D : su: request from uid=[10123] pid=[999] SECRET
01-02 10:00:01.500   200   203 E : open /data/x failed for 02:00:5e:10:20:30 at 192.0.2.7 id 5EC2E7AB12CD34EF
`,
  'magisk.log.bak': `01-02 09:59:30.100   200   200 I : Magisk 31.1(31100) daemon started
01-02 09:59:30.480   200   203 I : ** post-fs-data mode running
01-02 09:59:31.100   200   203 I : * Running post-fs-data.d scripts
01-02 09:59:36.900   200   203 I : ** late_start service mode running
01-02 09:59:55.000   200   203 I : ** boot-complete triggered
`,
};

async function filesystem(blocks: number, fill: (fs: Ext4) => Promise<void>, broken: readonly string[] = []): Promise<Disk> {
  const disk = new Disk(new MemoryStore(), 4096, blocks, { zeroed: true });
  const fs = await mkfs(disk, { journalBlocks: 1024, time: 1_592_272_800, uuid: new Uint8Array(16).fill(0x5a) });
  await fill(fs);
  for (const path of broken) { const n = await fs.inode(await fs.resolve(path)); n.iblock[0]! ^= 0xff; await fs.putInode(n); }
  await fs.flush();
  return disk;
}
const text = (s: string) => enc.encode(s);

export interface UnknownPanel {
  device: FakeRockUsbDevice;
  boot: Uint8Array;
  /** Every command that reached it: its opcode, and for a read where. */
  commands: { opcode: number; lba: number; sectors: number }[];
  reader(looks: Looks, signal?: AbortSignal): Promise<PanelReader>;
  /** From this command on the cable is out. */
  cutAt?: number;
}

export async function unknownPanel(o: Oddities = {}): Promise<UnknownPanel> {
  const device = new FakeRockUsbDevice({ totalSectors: 15_269_888, gpt: buildGpt(TABLE_2020), chipInfo: chipInfo('PX30') });
  device.unlocked = true;
  const stock = await madeUpBoot(o);
  const boot = o.ours ? await madeUpPatch(new Map([['boot', stock]]), true) : stock;
  const zeros = new Uint8Array(4096);
  device.writeSectors(lbaOf('boot'), boot);
  device.writeSectors(lbaOf('misc'), new Uint8Array(0x5000));
  const recovery = boot.slice(0, 4096);
  device.writeSectors(lbaOf('recovery'), recovery);
  const uboot = new Uint8Array(1 << 20);
  uboot.set(text('LOADER  '));
  uboot.set(text('U-Boot 2017.09-00009-g1234567 (May 18 2020 - 11:22:33 +0800)\0'), 300_000);
  for (let n = 0; n < 4; n++) device.writeSectors(lbaOf('uboot') + n * 2048, uboot);
  const f2fs = zeros.slice(), ext4 = zeros.slice();
  new DataView(f2fs.buffer).setUint32(1024, 0xf2f52010, true);
  new DataView(ext4.buffer).setUint16(1080, 0xef53, true);
  for (const [part, d] of [['oem', ext4], ['metadata', zeros], ['userdata', f2fs]] as const) device.writeSectors(lbaOf(part), d);
  // partitions no check may look into: a read of them would show up in `commands`, and this in a report
  for (const part of ['security', 'dhstorage', 'logo', 'frp', 'backup']) device.writeSectors(lbaOf(part), text('SECRET-UNIT-7F3K9'.padEnd(512, '.')));

  const brokenIn = (part: string) => (o.broken ?? []).filter((p) => p.startsWith(`${part}/`)).map((p) => p.slice(part.length));
  const system = await filesystem(16_384, async (fs) => {
    for (const dir of ['/app', '/priv-app', '/bin', '/media', '/etc', '/etc/init']) await fs.mkdir(dir, DIR);
    for (const [dir, names] of Object.entries(APP_FOLDERS)) for (const name of names) await fs.mkdir(`/${dir}/${name}`, DIR);
    for (const name of ['CustomerSettings', 'SettingsProvider', 'Shell', 'SystemUI', 'LamyElevator', ...(o.personal ? [mail, `Backup-${serial}`, `a${number}`, hex] : []), ...(o.long ? Array.from({ length: 200 }, (_, i) => `SomeQuiteLongFolderNameNumber${i}`) : [])]) await fs.mkdir(`/priv-app/${name}`, DIR);
    await fs.writeFile('/bin/adbd', o.real?.adbd ?? elf(EM_AARCH64, new Uint8Array([...pattern(300_000, 8), ...text(`\0${o.withSwitch ? 'lamy.debug.adbshell.enable' : 'nothing.here'}\0lamy.debug.adbpwd\0ro.adb.secure\0`), ...pattern(200_000, 9)])), { mode: 0o755, uid: 0, gid: 2000 });
    for (const name of SERVICES.slice(0, 4)) await fs.writeFile(`/bin/${name}`, new Uint8Array([...pattern(20_000, 7), ...text(name === 'lamy_base' ? '\0/dev/watchdog\0' : '\0')]), ATTRS);
    await fs.writeFile('/media/bootanimation.zip', pattern(5000, 4), ATTRS);
    if (o.real) await fs.writeFile('/etc/prop.default', text(o.real.defaults), ATTRS);
    await fs.writeFile('/build.prop', text(o.real?.prop ?? [`ro.build.display.id=px30_evb-userdebug 8.1.0 OPM8.190505.001 eng.${o.personal ? `alice.20200616 ${mail} ${serial}` : '20200616'} test-keys`, `ro.build.version.incremental=${o.personal ? `V4.400.${hex} ${key}` : 'V4.400.0000000.6.R.20200616'}`, 'ro.build.version.release=8.1.0',
      'ro.build.version.security_patch=2019-05-05', 'ro.build.type=userdebug', 'ro.build.tags=test-keys', `ro.product.model=${o.product ?? 'px30_evb'}`, 'ro.board.platform=rk3326',
      ...(o.personal ? [`ro.lamy.hwid=${serial}`, `ro.lamy.product.subtype=${mail}`, `ro.adb.secure=${serial}`] : []),
      ...(o.model ? [`ro.lamy.hwid=${o.model}`, `ro.lamy.product.subtype=${o.model}`] : []),
      'ro.serialno=SECRET-UNIT-7F3K9'].join('\n')), ATTRS);
  }, brokenIn('system'));
  const vendor = await filesystem(8192, async (fs) => {
    for (const dir of ['/lib', '/lib/modules', '/overlay', '/etc', '/etc/init']) await fs.mkdir(dir, DIR);
    await fs.writeFile('/lib/modules/lamydriver.ko', o.real?.ko ?? fakeModule(['register_pm_notifier', 'misc_register', 'misc_deregister', 'mod_timer', 'printk'], ['init_module', 'cleanup_module', ...(o.personal ? [`watchdog_${hex}`] : [])], '', o.personal ? `vermagic=4.4.1-${mail} SMP ${serial} preempt\0depends=${hex},${mail}\0` : undefined), ATTRS);
    if (o.late) await fs.writeFile('/etc/init/late.rc', text('on init\n    write /proc/sys/kernel/panic 20\nservice load /vendor/bin/load.sh\n    class core\n'), ATTRS);
    if (o.late) { await fs.mkdir('/etc/init/hw', DIR); await fs.writeFile('/etc/init/hw/late.rc', text('on boot\n    write /proc/sys/kernel/panic_on_oops 0\n'), ATTRS); }
    if (o.personal) for (const name of [`wifi-${hex}.ko`, mail]) { await fs.writeFile(`/lib/modules/${name}`, text('x'), ATTRS); await fs.mkdir(`/overlay/${name}`, DIR); }
    await fs.writeFile('/build.prop', text(o.real?.vendor ?? `persist.sys.usb.config=${o.personal ? serial : o.usb ?? 'mtp'}\nro.product.dahua.model=Snj\nro.lamy.version=V4.400.0000000.6.R\n`), ATTRS);
  }, brokenIn('vendor'));
  const cache = await filesystem(8192, async (fs) => {
    await fs.mkdir('/recovery', DIR);
    await fs.writeFile('/recovery/last_log', text('SECRET-UNIT-7F3K9 recovery\n'.repeat(400)), ATTRS);
    if (o.logs) for (const [name, body] of Object.entries(MAGISK_LOGS)) await fs.writeFile(`/${name}`, text(body), { ...ATTRS, time: 1_798_800_000 });
    await fs.writeFile('/somebody.txt', text('SECRET-UNIT-7F3K9 notes\n'.repeat(400)), ATTRS);
  });
  for (const [part, disk] of [['system', system], ['vendor', vendor], ['cache', cache]] as const) {
    for (let b = 0; b < disk.blocks; b++) if (disk.care.get(b)) device.writeSectors(lbaOf(part) + b * 8, await disk.read(b));
  }

  if (o.logs) {
    // in use when the power went: its journal waits
    const sb = device.rawSectors(lbaOf('cache'), 8);
    sb[1024 + 96]! |= 4;
    device.writeSectors(lbaOf('cache'), sb);
  }

  const commands: UnknownPanel['commands'] = [];
  const panel: UnknownPanel = {
    device, boot, commands,
    reader: (looks, signal) => {
      const wire: RockUsbTransport = {
        async bulkOut(d) {
          const v = new DataView(d.buffer, d.byteOffset, d.byteLength), opcode = d[15] ?? -1;
          if (panel.cutAt !== undefined && commands.length >= panel.cutAt) throw new DOMException('The device was disconnected.', 'NotFoundError');
          commands.push({ opcode, lba: opcode === Opcode.ReadLba ? v.getUint32(17) : 0, sectors: opcode === Opcode.ReadLba ? v.getUint16(22) : 0 });
          if (o.pace && commands.length % 4 === 0) await new Promise((r) => { setTimeout(r, 4 * (o.pace ?? 0)); });
          await device.bulkOut(d);
        },
        bulkIn: (n) => device.bulkIn(n), close: async () => {},
      };
      return openPanelReader(wire, VTH_LAYOUT, looks, signal);
    },
  };
  return panel;
}

/** The recipe's own boot change, with stand-ins for Magisk's binaries and our files. */
export async function madeUpPatch(backup: ReadonlyMap<string, Uint8Array>, branding: boolean): Promise<Uint8Array> {
  const recipe = vthRecipe({ busybox: async () => ARM64_BUSYBOX, patch: ({ boot, overlay, preinitDevice }) => patchBootImage({ boot, headerVersion: 0, magisk: ARM64_MAGISK, overlay, preinitDevice }) });
  const f: Partial<Record<string, Uint8Array>> = {
    magisk: new Uint8Array(4), 'vth-rc': ROOT_FILES.rc, 'vth-frame-sh': ROOT_FILES.frameSh, 'loader-sh': ROOT_FILES.loaderSh, 'agent-lib-sh': ROOT_FILES.agentLibSh, 'vth-agent-sh': ROOT_FILES.agentSh,
    'update-sh': ROOT_FILES.updateSh, 'firstboot-sh': ROOT_FILES.firstbootSh, 'xl-verify': ROOT_FILES.verify, 'bundle-keys': ROOT_FILES.bundleKeys, 'vth-splash': bmp(1024, 600),
  };
  return recipe.patchBoot({ backup: new Map(backup), branding, log: () => {}, hasAsset: async (n: string) => !!f[n], asset: async (n: string) => f[n] ?? new Uint8Array(4) } as unknown as Parameters<typeof recipe.patchBoot>[0]);
}
