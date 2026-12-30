// A simulated SONOFF NSPanel Pro (Gen 2) for tests, Kiln's contract driver and the demo: RK3326/PX30-S RockUSB Loader
// with legacy "LOADER  " copies (32 MiB read wall, dual copies, auto-Loader reset), Android 11 arm64 v2 boot image,
// and a small adb shell keeping provisioning state. Everything is synthetic: no SONOFF bytes.
import { appIsOn } from '@glassworks/app-adb/fakes';
import type { PanelShell } from '@glassworks/adb';
import { S_IFDIR, S_IFREG, bootImage, cpioNewc, elf, gzipStored, pattern } from '@glassworks/bootpatch/synth';
import type { RockUsbLayout } from '@glassworks/kiln-core';
import { RockUsbDevice, inspectLoaderImage } from '@glassworks/rockusb';
import { FakeRockUsbDevice, buildGpt, buildLoaderImage, type FakeFaults } from '@glassworks/rockusb/fakes';
import { HOME_HOLD, PKG, VENDOR_APPS } from '../src/app';
import { SIM_LAYOUT } from '../src/layout';
import { temporaryLoader } from '../src/recipe';
import { UPDATE_SERVICE_PROP } from '../src/updates';

export const EM_AARCH64 = 0xb7;
const enc = new TextEncoder();
const eq = (x: Uint8Array, y: Uint8Array) => x.length === y.length && x.every((b, i) => b === y[i]);

export const chipInfo = (id: string) => Uint8Array.from([...enc.encode(id)].reverse().concat(new Array(12).fill(0)));

export async function loaders(copyBytes: number): Promise<{ stock: Uint8Array; temporary: Uint8Array }> {
  const { copy } = await buildLoaderImage({ autoLoader: true });
  const stock = new Uint8Array(copyBytes);
  stock.set(copy);
  return { stock, temporary: await temporaryLoader(stock) };
}

export function gptFor(l: RockUsbLayout, change: Record<string, { startLba: number; sectors: number }> = {}): Uint8Array {
  const parts = { security: { startLba: 0x2000, sectors: 0x2000 }, ...l.parts, ...change };
  return buildGpt(Object.entries(parts).map(([name, p]) => ({ name, ...p })));
}

export function arm64Boot(size: number, seed = 80): Uint8Array {
  const kernel = pattern(12000, seed);
  kernel.set(enc.encode('ARM\x64'), 0x38);
  return bootImage({
    version: 2, pageSize: 2048, kernel, second: pattern(4000, seed + 1), dtb: pattern(2500, seed + 2), id: 'sha1', size,
    ramdisk: gzipStored(cpioNewc([
      { name: 'init', mode: S_IFREG | 0o750, data: elf(EM_AARCH64, pattern(5000, seed + 3)) },
      { name: 'system', mode: S_IFDIR | 0o755 },
      { name: 'init.rc', mode: S_IFREG | 0o750, data: 'on init\n' },
    ])),
  });
}

export const ARM64_MAGISK = {
  magiskinit: elf(EM_AARCH64, pattern(1500, 90)),
  magisk: elf(EM_AARCH64, pattern(6000, 91)),
  initLd: elf(EM_AARCH64, pattern(800, 92)),
};
export const ARM64_BUSYBOX = elf(EM_AARCH64, pattern(500, 93));
const hybridVerifyBody = pattern(600, 94);
hybridVerifyBody.set(enc.encode('--hybrid'), 64);
export const ARM64_VERIFY = elf(EM_AARCH64, hybridVerifyBody);
export const ARM64_SERIAL_BRIDGE = elf(EM_AARCH64, pattern(550, 95));
export const ARM64_RADIO_TOOL = elf(EM_AARCH64, pattern(520, 96));
export const ARM64_OTBR_AGENT = elf(EM_AARCH64, pattern(540, 97));
export const ARM64_OT_CTL = elf(EM_AARCH64, pattern(530, 98));
export const BUNDLE_KEYS = enc.encode(`${'ab'.repeat(32)} ${'cd'.repeat(32)}\n`);

export const ROOT_FILES = {
  rc: enc.encode('service glassworks_agent /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh run agent\n    disabled\nservice glassworks_bundle /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh install\n    oneshot\n    disabled\n'),
  frameSh: enc.encode('FRAME_ID=sonoff-nspanel-pro-gen2\nPKG=dev.glassworks.nspanel_pro_gen2\n'),
  loaderSh: enc.encode('#!/system/bin/sh\necho loader\n'),
  agentLibSh: enc.encode('# shared agent lib\n'),
  agentSh: enc.encode('#!/system/bin/sh\necho agent\n'),
  radioSh: enc.encode('# shared NSPanel radio helper\n'),
  serialBridge: ARM64_SERIAL_BRIDGE,
  modesSh: enc.encode('# shared NSPanel radio modes helper\n'),
  radioTool: ARM64_RADIO_TOOL,
  otbrAgent: ARM64_OTBR_AGENT,
  otCtl: ARM64_OT_CTL,
  ncp: pattern(64, 99),
  rcp: pattern(64, 100),
  router: pattern(64, 101),
  updateSh: enc.encode('#!/system/bin/sh\necho update\n'),
  firstbootSh: enc.encode('#!/system/bin/sh\necho firstboot\n'),
  verify: ARM64_VERIFY,
  bundleKeys: BUNDLE_KEYS,
};

export interface FakeGen2Options {
  layout?: RockUsbLayout;
  chip?: string;
  gpt?: Uint8Array;
  copyA?: 'stock' | 'temporary' | 'other';
  boot?: Uint8Array;
  faults?: FakeFaults;
}

export interface FakeGen2 {
  device: FakeRockUsbDevice;
  layout: RockUsbLayout;
  stock: Uint8Array;
  temporary: Uint8Array;
  boot: Uint8Array;
  recovery: Uint8Array;
  copyA(): Uint8Array;
  copyB(): Uint8Array;
  part(name: string): Uint8Array;
}

const requirePart = (layout: RockUsbLayout, name: string) => {
  const part = layout.parts[name];
  if (!part) throw new Error(`Simulated layout is missing required partition '${name}'`);
  return part;
};

export async function fakeGen2(o: FakeGen2Options = {}): Promise<FakeGen2> {
  const layout = o.layout ?? SIM_LAYOUT;
  const copy = layout.loader.copyBytes;
  const { stock, temporary } = await loaders(copy);
  const device = new FakeRockUsbDevice({
    totalSectors: 70_000,
    gpt: o.gpt ?? gptFor(layout),
    chipInfo: chipInfo(o.chip ?? '3326'),
    faults: o.faults,
    bootCopyA: async (bytes) => {
      try { await inspectLoaderImage(bytes); } catch { return { copy: 'copyB', unlocked: false }; }
      if (eq(bytes, temporary)) return { copy: 'copyA', unlocked: true };
      if (eq(bytes, stock)) return { copy: 'copyA', unlocked: false };
      return { copy: 'copyB', unlocked: false };
    },
  });
  const bootPart = requirePart(layout, 'boot');
  const recoveryPart = requirePart(layout, 'recovery');
  const loaderPart = requirePart(layout, layout.loader.part);
  const boot = new Uint8Array(bootPart.sectors * 512);
  boot.set(o.boot ?? arm64Boot(Math.min(boot.length, 0x60000)));
  const recovery = pattern(recoveryPart.sectors * 512, 7);
  const seed = new RockUsbDevice(device);
  const loaderLba = loaderPart.startLba;
  await seed.writeLba(loaderLba, stock);
  await seed.writeLba(loaderLba + copy / 512, stock);
  await seed.writeLba(bootPart.startLba, boot);
  await seed.writeLba(recoveryPart.startLba, recovery);
  if (layout.parts.misc) await seed.writeLba(layout.parts.misc.startLba, new Uint8Array(2048));
  if (o.copyA === 'temporary') await seed.writeLba(loaderLba, temporary);
  if (o.copyA === 'other') {
    const other = stock.slice();
    other[copy - 1] = (other[copy - 1] ?? 0) ^ 0xff;
    other[0] = (other[0] ?? 0) ^ 0xff;
    await seed.writeLba(loaderLba, other);
  }
  const sectors = (name: string) => requirePart(layout, name);
  return {
    device, layout, stock, temporary, boot, recovery,
    copyA: () => device.rawSectors(loaderLba, copy / 512),
    copyB: () => device.rawSectors(loaderLba + copy / 512, copy / 512),
    part: (name) => device.rawSectors(sectors(name).startLba, sectors(name).sectors),
  };
}

export class FakeGen2Android implements PanelShell {
  readonly cmds: string[] = [];
  readonly installed = new Set<string>(VENDOR_APPS);
  readonly disabled = new Set<string>();
  home: string | undefined;
  homeHold = false;
  admin = false;
  deviceOwner = false;
  adbOff = false;
  radioMode: string;
  radioStatus: string;
  agentRunning: boolean;
  private radioPolls = 0;
  constructor(private readonly o: {
    updates?: boolean;
    homeIgnored?: boolean;
    deviceOwnerFails?: string;
    activeAdminFails?: string;
    ewelinkKillsAdb?: boolean;
    radioMode?: string;
    radioStatus?: string;
    radioRestorePolls?: number;
    radioRestoreError?: string;
    agentRunning?: boolean;
  } = {}) {
    this.radioMode = o.radioMode ?? 'off';
    this.radioStatus = o.radioStatus ?? 'ok off';
    this.agentRunning = o.agentRunning ?? true;
  }

  async push(): Promise<void> {}

  async run(cmd: string): Promise<{ out: string; code: number }> {
    if (this.adbOff) return new Promise(() => {});
    if (cmd.includes('; ')) {
      let out = '';
      for (const part of cmd.split('; ')) out += (await this.run(part)).out;
      return { out, code: 0 };
    }
    this.cmds.push(cmd);
    if (cmd === `touch ${HOME_HOLD}`) { this.homeHold = true; return { out: '', code: 0 }; }
    if (cmd === `rm -f ${HOME_HOLD}`) { this.homeHold = false; return { out: '', code: 0 }; }
    if (cmd === 'pm enable com.eWeLinkControlPanel' && this.o.ewelinkKillsAdb) {
      this.disabled.delete('com.eWeLinkControlPanel');
      this.adbOff = true;
      return new Promise(() => {});
    }
    const ok = (out = '') => ({ out, code: 0 });
    let m: RegExpExecArray | null;
    if (/^pm install /.test(cmd)) { this.installed.add(PKG); return ok('Success\n'); }
    if ((m = /^pm path (\S+)$/.exec(cmd)) && m[1]) return this.installed.has(m[1]) ? ok(`package:/data/app/${m[1]}/base.apk\n`) : { out: '', code: 1 };
    const on = appIsOn(cmd, PKG);
    if (on) return on;
    if ((m = /^pm list packages -d (\S+)$/.exec(cmd)) && m[1]) return ok(this.disabled.has(m[1]) ? `package:${m[1]}\n` : '');
    if ((m = /^pm disable-user --user 0 (\S+)$/.exec(cmd)) && m[1]) { this.disabled.add(m[1]); return ok(`Package ${m[1]} new state: disabled-user\n`); }
    if ((m = /^pm enable (\S+)$/.exec(cmd)) && m[1]) { this.disabled.delete(m[1]); return ok(`Package ${m[1]} new state: enabled\n`); }
    if ((m = /^pm uninstall (\S+)$/.exec(cmd)) && m[1]) { const had = this.installed.delete(m[1]); if (m[1] === PKG) this.home = undefined; return ok(had ? 'Success\n' : 'Failure [DELETE_FAILED_INTERNAL_ERROR]\n'); }
    if ((m = /^cmd package set-home-activity (\S+)$/.exec(cmd)) && m[1]) { if (!this.o.homeIgnored) this.home = m[1]; return ok('Success\n'); }
    if (cmd.startsWith('cmd package resolve-activity --brief')) {
      const vendor = this.disabled.has('com.eWeLinkControlPanel') ? 'com.android.settings/.FallbackHome' : 'com.eWeLinkControlPanel/.MainActivity';
      return ok(`priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n${this.home ?? vendor}\n`);
    }
    if (cmd.startsWith('dpm set-device-owner')) {
      if (this.o.deviceOwnerFails) return { out: this.o.deviceOwnerFails, code: 1 };
      if (this.deviceOwner) return { out: 'java.lang.IllegalStateException: Trying to set the device owner, but device owner is already set.\n', code: 1 };
      this.admin = true;
      this.deviceOwner = true;
      return ok();
    }
    if (cmd.startsWith('dpm set-active-admin')) {
      if (this.o.activeAdminFails) return { out: this.o.activeAdminFails, code: 1 };
      this.admin = true;
      return ok();
    }
    if (cmd.includes('remove_admin')) { this.admin = false; this.deviceOwner = false; return ok('Starting: Intent\n'); }
    if (cmd === 'dumpsys device_policy') {
      const owner = this.deviceOwner ? `  Device Owner:\n    admin=ComponentInfo{${PKG}/dev.glassworks.AdminReceiver}\n` : '';
      return ok(this.admin ? `${owner}  Enabled Device Admins:\n    ${PKG}/dev.glassworks.AdminReceiver:\n` : '');
    }
    if (cmd === 'date +%s') return ok(`${Math.floor(Date.now() / 1000)}\n`);
    if (cmd === 'getprop sys.boot_completed') return ok('1\n');
    if (cmd === 'getprop init.svc.glassworks_agent') return ok(this.agentRunning ? 'running\n' : 'stopped\n');
    if (cmd === 'getprop persist.glassworks.radio_mode') return ok(`${this.radioMode}\n`);
    if (cmd === 'setprop persist.glassworks.radio_mode off') {
      this.radioMode = 'off';
      this.radioStatus = 'applying off: uploading ncp, keep power connected';
      this.radioPolls = 0;
      return ok();
    }
    if (cmd === 'getprop sys.glassworks.radio.status') {
      if (this.radioMode === 'off' && this.radioStatus.startsWith('applying off')) {
        this.radioPolls++;
        if (this.radioPolls >= (this.o.radioRestorePolls ?? 2)) {
          this.radioStatus = this.o.radioRestoreError ?? 'ok off';
        }
      }
      return ok(`${this.radioStatus}\n`);
    }
    if (cmd === `getprop ${UPDATE_SERVICE_PROP}`) return ok(this.o.updates === false ? '\n' : '1\n');
    return ok();
  }
}
