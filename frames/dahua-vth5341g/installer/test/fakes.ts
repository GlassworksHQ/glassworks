// Simulated Dahua VTH5341G-W for tests, Kiln's contract driver, and demo mode: PX30 MaskROM -> stock U-Boot Loader
// (no 32 MiB read wall, no uboot writes), Android 8.1 arm64 header v0 boot image, and synthetic adb shell.
import { appIsOn } from '@glassworks/app-adb/fakes';
import type { PanelShell } from '@glassworks/adb';
import { S_IFDIR, S_IFREG, bootImage, cpioNewc, elf, gzipStored, pattern } from '@glassworks/bootpatch/synth';
import type { RockUsbDirectLayout } from '@glassworks/kiln-core';
import { RockUsbDevice } from '@glassworks/rockusb';
import { FakeRockUsbDevice, buildGpt, type FakeFaults } from '@glassworks/rockusb/fakes';
import { DEBLOAT_MODULE_DIR, PKG, VENDOR_APPS } from '../src/app';
import { SIM_LAYOUT } from '../src/layout';
import { UPDATE_SERVICE_PROP } from '../src/updates';

export const EM_AARCH64 = 0xb7;
const enc = new TextEncoder();

export const chipInfo = (id: string) => Uint8Array.from([...enc.encode(id)].reverse().concat(new Array(12).fill(0)));

export function gptFor(l: RockUsbDirectLayout, change: Record<string, { startLba: number; sectors: number }> = {}): Uint8Array {
  const parts = { ...l.parts, ...change };
  return buildGpt(Object.entries(parts).map(([name, p]) => ({ name, ...p })));
}

export function arm64V0Boot(size: number, seed = 60): Uint8Array {
  const kernel = pattern(12000, seed);
  kernel.set(enc.encode('ARM\x64'), 0x38);
  return bootImage({
    version: 0, pageSize: 2048, kernel, second: pattern(4000, seed + 1), id: 'sha1', size,
    ramdisk: gzipStored(cpioNewc([
      { name: 'init', mode: S_IFREG | 0o750, data: elf(EM_AARCH64, pattern(5000, seed + 3)) },
      { name: 'system', mode: S_IFDIR | 0o755 },
      { name: 'init.rc', mode: S_IFREG | 0o750, data: 'on init\n' },
      { name: 'init.lamy.rc', mode: S_IFREG | 0o750, data: 'on post-fs-data\n    #setprop lamy.debug.adbshell.enable 1\n' },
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
export const BUNDLE_KEYS = enc.encode(`${'ab'.repeat(32)} ${'cd'.repeat(32)}\n`);

export const ROOT_FILES = {
  rc: enc.encode('service glassworks_agent /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh run agent\n    disabled\nservice glassworks_bundle /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh install\n    oneshot\n    disabled\n'),
  frameSh: enc.encode('FRAME_ID=dahua-vth5341g\nPKG=dev.glassworks.dahua_vth5341g\n'),
  loaderSh: enc.encode('#!/system/bin/sh\necho loader\n'),
  agentLibSh: enc.encode('# shared agent lib\n'),
  agentSh: enc.encode('#!/system/bin/sh\necho agent\n'),
  updateSh: enc.encode('#!/system/bin/sh\necho update\n'),
  firstbootSh: enc.encode('#!/system/bin/sh\necho firstboot\n'),
  verify: ARM64_VERIFY,
  bundleKeys: BUNDLE_KEYS,
};

export interface FakeVthOptions {
  layout?: RockUsbDirectLayout;
  chip?: string;
  gpt?: Uint8Array;
  boot?: Uint8Array;
  faults?: FakeFaults;
  startInMaskrom?: boolean;
}

export interface FakeVth {
  device: FakeRockUsbDevice & { isMaskrom: boolean; controlOut(req: number, index: number, data: Uint8Array): Promise<void>; controlCalls: number };
  layout: RockUsbDirectLayout;
  boot: Uint8Array;
  recovery: Uint8Array;
  part(name: string): Uint8Array;
}

export async function fakeVth(o: FakeVthOptions = {}): Promise<FakeVth> {
  const layout = o.layout ?? SIM_LAYOUT;
  const base = new FakeRockUsbDevice({
    totalSectors: 160_000,
    gpt: o.gpt ?? gptFor(layout),
    chipInfo: chipInfo(o.chip ?? 'PX30'),
    faults: o.faults,
    bootCopyA: async () => ({ copy: 'copyA', unlocked: true }),
  });
  base.unlocked = true;
  const boot = new Uint8Array(layout.parts.boot!.sectors * 512);
  boot.set(o.boot ?? arm64V0Boot(Math.min(boot.length, 0x60000)));
  const recovery = pattern(layout.parts.recovery!.sectors * 512, 7);
  const seed = new RockUsbDevice(base);
  await seed.writeLba(layout.parts.uboot!.startLba, pattern(2048, 1));
  await seed.writeLba(layout.parts.misc!.startLba, new Uint8Array(2048));
  await seed.writeLba(layout.parts.resource!.startLba, pattern(2048, 2));
  await seed.writeLba(layout.parts.boot!.startLba, boot);
  await seed.writeLba(layout.parts.recovery!.startLba, recovery);

  const device = Object.assign(base, {
    isMaskrom: o.startInMaskrom ?? false,
    controlCalls: 0,
    async controlOut(_req: number, index: number, _data: Uint8Array): Promise<void> {
      device.controlCalls++;
      if (index === 0x0472) device.isMaskrom = false;
    },
  });

  const sectors = (name: string) => layout.parts[name]!;
  return {
    device, layout, boot, recovery,
    part: (name) => device.rawSectors(sectors(name).startLba, sectors(name).sectors),
  };
}

export class FakeVthAndroid implements PanelShell {
  readonly cmds: string[] = [];
  readonly installed = new Set<string>(VENDOR_APPS);
  readonly disabled = new Set<string>();
  debloatModulePresent = true;
  home: string | undefined;
  admin = false;
  deviceOwner = false;
  loaderRebootQueued = false;

  constructor(private readonly o: { updates?: boolean; homeIgnored?: boolean; deviceOwnerFails?: string; activeAdminFails?: string } = {}) {}

  async push(): Promise<void> {}

  async run(cmd: string): Promise<{ out: string; code: number }> {
    this.cmds.push(cmd);
    if (cmd.includes(`rm -rf ${DEBLOAT_MODULE_DIR}`)) {
      this.debloatModulePresent = false;
      return { out: '', code: 0 };
    }
    if (cmd.includes('svc power reboot loader')) {
      this.loaderRebootQueued = true;
      return { out: '', code: 0 };
    }
    if (cmd.includes('; ')) {
      let out = '';
      for (const part of cmd.split('; ')) out += (await this.run(part)).out;
      return { out, code: 0 };
    }
    const ok = (out = '') => ({ out, code: 0 });
    let m: RegExpExecArray | null;
    if (/^pm install /.test(cmd)) { this.installed.add(PKG); return ok('Success\n'); }
    if ((m = /^pm path (\S+)$/.exec(cmd))) return this.installed.has(m[1]!) ? ok(`package:/data/app/${m[1]}/base.apk\n`) : { out: '', code: 1 };
    const on = appIsOn(cmd, PKG);
    if (on) return on;
    if ((m = /^pm list packages -d (\S+)$/.exec(cmd))) return ok(this.disabled.has(m[1]!) ? `package:${m[1]}\n` : '');
    if ((m = /^pm disable-user --user 0 (\S+)$/.exec(cmd))) {
      if (!this.installed.has(m[1]!)) return { out: `Error: Unknown package: ${m[1]}\n`, code: 1 };
      this.disabled.add(m[1]!);
      return ok(`Package ${m[1]} new state: disabled-user\n`);
    }
    if ((m = /^pm enable (\S+)$/.exec(cmd))) { this.disabled.delete(m[1]!); return ok(`Package ${m[1]} new state: enabled\n`); }
    if ((m = /^pm uninstall (\S+)$/.exec(cmd))) { const had = this.installed.delete(m[1]!); if (m[1] === PKG) this.home = undefined; return ok(had ? 'Success\n' : 'Failure [DELETE_FAILED_INTERNAL_ERROR]\n'); }
    if ((m = /^cmd package set-home-activity (\S+)$/.exec(cmd))) { if (!this.o.homeIgnored) this.home = m[1]; return ok('Success\n'); }
    if (cmd.startsWith('cmd package resolve-activity --brief')) {
      const stock = this.disabled.has('com.vth.launcher') ? 'com.android.settings/.FallbackHome' : 'com.vth.launcher/.MainActivity';
      return ok(`priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n${this.home ?? stock}\n`);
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
    if (cmd === `getprop ${UPDATE_SERVICE_PROP}`) return ok(this.o.updates === false ? '\n' : '1\n');
    return ok();
  }
}
