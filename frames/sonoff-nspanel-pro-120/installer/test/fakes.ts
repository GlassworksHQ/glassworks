// A simulated NSPanel Pro 120 for the tests, Kiln's contract driver and the demo: its RockUSB Loader is rockusb's
// FakeRockUsbDevice with this frame's legacy "LOADER  " copies (the 32 MiB read wall, the two copies, Loader again
// after a reset with the temporary loader in Copy A), a GPT laid out as the frame's layout says, a synthetic arm64
// v0 boot image, and a small adb shell that keeps what provisioning changes. Everything is made up here: no SONOFF
// bytes.
import type { PanelShell } from '@glassworks/adb';
import { app as appManifest, fakeApk, HOME_ACTIVITY, appIsOn } from '@glassworks/app-adb/fakes';
import { S_IFDIR, S_IFREG, bootImage, cpioNewc, elf, gzipStored, pattern } from '@glassworks/bootpatch/synth';
import type { RockUsbLayout } from '@glassworks/kiln-core';
import { sha256Hex } from '@glassworks/kiln-core';
import { RockUsbDevice, inspectLoaderImage } from '@glassworks/rockusb';
import { FakeRockUsbDevice, buildGpt, buildLoaderImage, type FakeFaults } from '@glassworks/rockusb/fakes';
import { NSPANEL_APP as a, STOCK_HOME, STOCK_PACKAGE } from '../src/app';
import { SIM_LAYOUT, TOTAL_SECTORS } from '../src/stock';
import { loaderFrom } from '../src/uboot';

export const EM_AARCH64 = 0xb7;
const enc = new TextEncoder();
const eq = (x: Uint8Array, y: Uint8Array) => x.length === y.length && x.every((b, i) => b === y[i]);

/** The chip info a Loader sends: the id's four ASCII digits, reversed, then zeros. */
export const chipInfo = (id: string) => Uint8Array.from([...enc.encode(id)].reverse().concat(new Array(12).fill(0)));

/** A stock legacy loader copy and Kiln's temporary loader made of it (the read guard lifted, Loader on reset, re-sealed). */
export async function loaders(copyBytes: number): Promise<{ stock: Uint8Array; temporary: Uint8Array }> {
  const { copy } = await buildLoaderImage({ autoLoader: true });
  const stock = new Uint8Array(copyBytes);
  stock.set(copy);
  return { stock, temporary: await loaderFrom(null)(stock) };
}

/** A GPT with the layout's partitions, at the layout's starts and sizes. */
export function gptFor(l: RockUsbLayout, change: Record<string, { startLba: number; sectors: number }> = {}): Uint8Array {
  return buildGpt(Object.entries({ ...l.parts, ...change }).map(([name, p]) => ({ name, ...p })));
}

/** An arm64 boot image (header v0, a gzip cpio ramdisk whose /init is AArch64), `size` bytes. */
export function bootV0(size: number, seed = 80): Uint8Array {
  const kernel = pattern(12000, seed);
  kernel.set(enc.encode('ARM\x64'), 0x38);
  return bootImage({
    version: 0, pageSize: 2048, kernel, second: pattern(4000, seed + 1), size, id: 'sha1',
    ramdisk: gzipStored(cpioNewc([
      { name: 'init', mode: S_IFREG | 0o750, data: elf(EM_AARCH64, pattern(5000, seed + 3)) },
      { name: 'system', mode: S_IFDIR | 0o755 },
      { name: 'init.rc', mode: S_IFREG | 0o750, data: 'on init\n' },
    ])),
  });
}

export function testApk() {
  return fakeApk(a.package, {
    minSdk: 26, libs: { 'arm64-v8a': { 'libdemo.so': new Uint8Array([1]) } },
    home: appManifest(HOME_ACTIVITY({ name: a.home.split('/')[1]! })),
  });
}

/** A made-up hotspot-name overlay: a zip with a manifest, all the boot patch checks. */
export const HOTSPOT_NAME_APK = fakeApk('dev.glassworks.overlay.nspanel_pro_120.hotspotname', { minSdk: 27 });

/** Magisk's arm64 binaries and busybox, made up: what a test patch takes in place of the APK's. */
export const ARM64_MAGISK = {
  magiskinit: elf(EM_AARCH64, pattern(1500, 90)),
  magisk: elf(EM_AARCH64, pattern(6000, 91)),
  initLd: elf(EM_AARCH64, pattern(800, 92)),
};
export const ARM64_BUSYBOX = elf(EM_AARCH64, pattern(500, 93));

const encText = (s: string) => enc.encode(s);
/** The root side's files, made up, as the overlay checks them. */
export const ROOT_FILES = {
  rc: encText('service glassworks_agent /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh run agent\n    disabled\nservice glassworks_firstboot /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh run firstboot\n    oneshot\n    disabled\n'),
  frameSh: encText('FRAME_ID=sonoff-nspanel-pro-120\nPKG=dev.glassworks.nspanel_pro_120\n'),
  agentSh: encText('#!/system/bin/sh\necho agent\n'),
  radioSh: encText('# radio helper\n'),
  /** A made-up arm64 ELF standing in for glassworks_serial_bridge-aarch64 (the overlay checks the machine only). */
  serialBridge: elf(EM_AARCH64, encText('serial-bridge')),
  modesSh: encText('glassworks_modes.sh'),
  radioTool: elf(EM_AARCH64, encText('radio-tool')),
  otbrAgent: elf(EM_AARCH64, encText('otbr-agent')),
  otCtl: elf(EM_AARCH64, encText('ot-ctl')),
  rcp: encText('rcp.gbl'),
  router: encText('router.gbl'),
  loaderSh: encText('#!/system/bin/sh\necho loader\n'),
  agentLibSh: encText('# shared agent lib\n'),
  updateSh: encText('#!/system/bin/sh\necho update\n'),
  firstbootSh: encText('#!/system/bin/sh\necho firstboot\n'),
  /** A made-up arm64 ELF standing in for glassworks_verify-pq-aarch64 (the overlay checks the machine only). */
  verify: elf(EM_AARCH64, encText('verify --hybrid')),
  bundleKeys: encText(`${'ab'.repeat(32)} ${'cd'.repeat(32)}\n`),
};

/** The adb shell the tests and the contract keep their app state in. */
export class SimPanel implements PanelShell {
  stockHome = STOCK_HOME;
  home = STOCK_HOME;
  visible = STOCK_HOME;
  admin = false;
  installed = false;
  apk = testApk();
  /** The installed APK, while it is another build than `apk`. An update replaces it and keeps the app's data. */
  other?: { apk: Uint8Array; name: string; code: number };
  /** The installed app's key, as `dumpsys package` prints it: the certificate's hash. */
  signature = '';
  /** Why Android refuses `pm install -r` of `apk` (INSTALL_FAILED_…). */
  installRefusal?: string;
  calls: string[] = [];
  /** The cable goes while the hold for eWeLink is set: the shell gets SIGHUP after its first step, unless `nohup` keeps it. */
  cableGoesAtHold = false;
  private unplugged = false;
  /** Glassworks is still the home screen after this many tries to give it to eWeLink (the agent repaired it). */
  keepsHome = 0;
  /** Android asks which home screen to use instead. */
  chooser = false;
  /** location_providers_allowed, comma-separated; stock off by default. */
  providers = '';
  /** Files under /data/local/tmp, by path. */
  files: Record<string, string> = {};
  radioRestorePolls = 2;
  radioRestoreError?: string;
  private radioPolls = 0;
  props: Record<string, string> = {
    'ro.product.version': 'NSPanel120P_3.7.0', 'ro.product.device': 'px30_evb', 'ro.board.platform': 'rk3326',
    'ro.build.version.sdk': '27', 'ro.product.cpu.abilist': 'arm64-v8a,armeabi-v7a', 'sys.boot_completed': '1',
    'ro.glassworks.frame.id': 'sonoff-nspanel-pro-120', 'init.svc.glassworks_agent': 'running',
    'sys.glassworks.agent.version': '1',
    'ro.adb.secure': '1', 'ro.secure': '1', 'service.adb.tcp.port': '-1',
  };
  async push(_path: string, data: Uint8Array, _mode?: number, onProgress?: (done: number, total: number) => void) {
    // in quarters, as adb's copy reports it
    for (let q = 1; q <= 4; q++) onProgress?.(Math.floor((data.length * q) / 4), data.length);
    this.apk = data;
  }
  async run(cmd: string) {
    if (this.unplugged) throw new Error('unplugged');
    this.calls.push(cmd);
    const ok = (out = '') => ({ out, code: 0 });
    if (cmd === 'setprop persist.glassworks.radio_mode off') {
      this.props['persist.glassworks.radio_mode'] = 'off';
      this.props['sys.glassworks.radio.status'] = 'applying off: uploading ncp, keep power connected';
      this.radioPolls = 0;
      return ok();
    }
    if (cmd === 'getprop sys.glassworks.radio.status') {
      if (this.props['persist.glassworks.radio_mode'] === 'off' && (this.props['sys.glassworks.radio.status'] ?? '').startsWith('applying off')) {
        this.radioPolls++;
        if (this.radioPolls >= this.radioRestorePolls) {
          this.props['sys.glassworks.radio.status'] = this.radioRestoreError ?? 'ok off';
        }
      }
      return ok(this.props['sys.glassworks.radio.status'] ?? '');
    }
    // the hold and eWeLink in one command: the panel finishes it, whatever happens to the cable
    const nohup = /^nohup sh -c '(.*)' <\/dev\/null >\/dev\/null 2>&1$/.exec(cmd)?.[1]?.replaceAll("'\\''", "'");
    const stock = /^(touch \S+); (cmd package set-home-activity \S+); if ! cmd package resolve-activity [^|]* \| grep -q '\^([\w.]+)\/'; then (rm -f \S+); fi$/.exec(nohup ?? cmd);
    if (stock) {
      const [, touch, set, eWeLink, rm] = stock as unknown as [string, string, string, string, string];
      await this.run(touch);
      if (!this.cableGoesAtHold || nohup !== undefined) {
        if (this.keepsHome > 0) this.keepsHome--; else await this.run(set);
        if (this.chooser) this.home = 'android/com.android.internal.app.ResolverActivity';
        if (!this.home.startsWith(`${eWeLink}/`)) await this.run(rm);
      }
      if (!this.cableGoesAtHold) return ok();
      this.unplugged = true;
      throw new Error('unplugged');
    }
    if (cmd.startsWith('getprop ')) return ok(this.props[cmd.slice(8)] ?? '');
    if (cmd === 'am get-current-user') return ok('0');
    const on = appIsOn(cmd, a.package);
    if (on) return on;
    if (cmd === 'pm list packages -e com.eWeLinkControlPanel') return ok('package:com.eWeLinkControlPanel');
    if (cmd === `pm list packages ${a.package}`) return ok(this.installed ? `package:${a.package}` : '');
    if (cmd === `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME -p ${STOCK_PACKAGE}`) return ok(this.stockHome);
    if (cmd.startsWith('cmd package resolve-activity')) return ok(this.home);
    if (cmd === 'dumpsys device_policy') return ok('Current Device Policy Manager state:\n  Enabled Device Admins (User 0, provisioningState: 0):\n' + (this.admin ? a.admin : ''));
    if (cmd.startsWith('pm install ')) {
      if (this.installRefusal) return { code: 1, out: `Failure [${this.installRefusal}]` };
      this.installed = true;
      this.other = undefined;
      return ok('Success');
    }
    if (cmd === `pm path ${a.package}` && this.installed) return ok(`package:/data/app/${a.package}-demo/base.apk`);
    if (cmd.startsWith('sha256sum ')) return ok(await sha256Hex(this.other?.apk ?? this.apk));
    if (cmd === `dumpsys package ${a.package}` && this.installed)
      return ok(`  Package [${a.package}] (5a1b2c):\nversionName=${this.other?.name ?? '0.1.0'}\nversionCode=${this.other?.code ?? 1}\nandroid.permission.RECORD_AUDIO: granted=true\nandroid.permission.ACCESS_FINE_LOCATION: granted=true\n    signatures=PackageSignatures{8f2a1c0 [${this.signature}]}`);
    if (cmd === 'settings get secure location_providers_allowed') return ok(this.providers);
    const provider = /^settings put secure location_providers_allowed ([+-])(\w+)$/.exec(cmd);
    if (provider) {
      const set = new Set(this.providers.split(',').filter(Boolean));
      if (provider[1] === '+') set.add(provider[2]!); else set.delete(provider[2]!);
      this.providers = [...set].join(',');
      return ok();
    }
    const cat = /^cat (\/data\/local\/tmp\/\S+) 2>\/dev\/null$/.exec(cmd);
    if (cat) return cat[1]! in this.files ? ok(this.files[cat[1]!]) : { code: 1, out: '' };
    const echo = /^echo (\S+) > (\/data\/local\/tmp\/\S+)$/.exec(cmd);
    if (echo) { this.files[echo[2]!] = `${echo[1]}\n`; return ok(); }
    if (cmd === 'touch /data/local/tmp/glassworks-home-hold') { this.files[cmd.slice(6)] = ''; return ok(); }
    const rm = /^rm -f (\/data\/local\/tmp\/\S+)$/.exec(cmd);
    if (rm) { delete this.files[rm[1]!]; return ok(); }
    if (cmd === `dpm set-active-admin ${a.admin}`) { this.admin = true; return ok(); }
    if (cmd === `am start -n ${a.activity} --ez remove_admin true`) { this.admin = false; return ok(); }
    if (cmd.startsWith('cmd package set-home-activity ')) {
      const arg = cmd.slice('cmd package set-home-activity '.length);
      this.home = arg.startsWith("'") && arg.endsWith("'") ? arg.slice(1, -1) : arg;
      return ok();
    }
    if (cmd === `am start -W -n ${a.home}`) { this.visible = a.home; return ok(); }
    if (cmd.startsWith('am start -W -a android.intent.action.MAIN')) { this.visible = this.home; return ok(); }
    if (cmd === 'dumpsys activity activities') return ok(`mResumedActivity: ActivityRecord{demo u0 ${this.visible} t1}`);
    if (cmd === `pm uninstall ${a.package}` && !this.admin) { this.installed = false; return ok('Success'); }
    if (cmd.startsWith('pm grant ') || cmd.startsWith('rm -f ') || cmd.startsWith('settings ') || cmd.startsWith('am start -n ')) return ok();
    if (cmd === 'date +%s') return ok(String(Math.floor(Date.now() / 1000)));
    return { code: 1, out: '' };
  }
}

export interface FakeNspanelOptions {
  layout?: RockUsbLayout;
  /** The chip id its Loader reports. Default 3326. */
  chip?: string;
  /** Another partition table in place of the layout's. */
  gpt?: Uint8Array;
  /** Copy A at the start: stock (default), Kiln's temporary loader, or something else. */
  copyA?: Uint8Array;
  /** A different stock loader in Copy B. */
  copyB?: Uint8Array;
  /** The boot partition's bytes. */
  boot?: Uint8Array;
  faults?: FakeFaults;
}

export interface FakeNspanel {
  device: FakeRockUsbDevice;
  android: SimPanel;
  layout: RockUsbLayout;
  stock: Uint8Array;
  temporary: Uint8Array;
  /** Copy A of the loader partition, as it is now. */
  copyA(): Uint8Array;
  /** Copy B of the loader partition, as it is now. */
  copyB(): Uint8Array;
  /** A partition's bytes, by the layout's name. */
  part(name: string): Uint8Array;
}

/**
 * The panel: a Loader whose reset reads Copy A as a legacy image (a valid seal, then stock or our temporary loader;
 * a copy that doesn't verify falls back to Copy B, as the miniloader does), the GPT at the frame's starts and sizes,
 * and the boot image in place.
 */
export async function fakeNspanel(o: FakeNspanelOptions = {}): Promise<FakeNspanel> {
  const layout = o.layout ?? SIM_LAYOUT;
  const { stock, temporary } = await loaders(layout.loader.copyBytes);
  const copyB = o.copyB ?? stock;
  const copyA = o.copyA ?? stock;
  const device = new FakeRockUsbDevice({
    totalSectors: TOTAL_SECTORS,
    chipInfo: chipInfo(o.chip ?? '3326'),
    gpt: o.gpt ?? gptFor(layout),
    faults: o.faults,
    bootCopyA: async (copy) => {
      try { await inspectLoaderImage(copy); } catch { return { copy: 'copyB', unlocked: false }; }
      if (eq(copy, temporary)) return { copy: 'copyA', unlocked: true }; // read-unlocked Copy A booted
      if (eq(copy, stock)) return { copy: 'copyA', unlocked: false }; // stock Copy A: wall stays
      return { copy: 'copyB', unlocked: false };
    },
  });
  const dev = new RockUsbDevice(device);
  const uboot = layout.parts.uboot!;
  await dev.writeLba(uboot.startLba, copyA);
  await dev.writeLba(uboot.startLba + layout.loader.copyBytes / 512, copyB);
  await dev.writeLba(layout.parts.boot!.startLba, o.boot ?? bootV0(layout.parts.boot!.sectors * 512));
  // a stock panel's misc is blank (no pending recovery command), and the factory-depth check reads it first
  await dev.writeLba(layout.parts.misc!.startLba, new Uint8Array(layout.parts.misc!.sectors * 512));
  const bytes = (lba: number, sectors: number) => device.rawSectors(lba, sectors);
  return {
    device, android: new SimPanel(), layout, stock, temporary,
    copyA: () => bytes(uboot.startLba, layout.loader.copyBytes / 512),
    copyB: () => bytes(uboot.startLba + layout.loader.copyBytes / 512, layout.loader.copyBytes / 512),
    part(name: string) {
      const p = (layout.parts as Record<string, { startLba: number; sectors: number }>)[name];
      if (!p) throw new Error(`no partition ${name}`);
      return bytes(p.startLba, p.sectors);
    },
  };
}
