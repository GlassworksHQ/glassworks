// Amazon Fire Tablet simulated device for Kiln (?demo=... and tests only).
// Addresses are RFC 5737 (192.0.2.x).
import type { UsbSim } from '@glassworks/kiln-core';
import { BROWSERS } from '@glassworks/generic-android-installer/browsers';
import { FakeAndroid, fakeGenericApk, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';
import {
  AMAZON_USB_VID,
  FIRE_KSO_PKG,
  FIRE_LAUNCHER_PKG,
  PREV_FIRE_LAUNCHER_KEY,
  PREV_KSO_KEY,
  PREV_LOCKSCREEN_AD_KEY,
  PREV_SCREENSAVER_KEY,
  PREV_STAY_AWAKE_KEY,
  STAY_AWAKE_TARGET,
} from './index';

/** Amazon Lab126 VID with Fire HD 10 (13th Gen, 2023) model string over WebUSB. */
const FIRE_USB = { vendorId: AMAZON_USB_VID, productName: 'KFTUWI' };

interface SimFireState {
  secure: [string, string][];
  global: [string, string][];
  packages: Record<string, 'enabled' | 'disabled'>;
  protectedPkgs?: readonly string[];
  fireLauncherBlocksHome?: boolean;
}

/** Simulated Amazon Fire Tablet: FakeAndroid with Fire OS secure/global settings and package protection. */
class SimFireTablet extends FakeAndroid {
  private readonly secure: Map<string, string>;
  private readonly global: Map<string, string>;
  private readonly packages: Map<string, 'enabled' | 'disabled'>;
  private readonly protectedPkgs: Set<string>;
  private readonly fireLauncherBlocksHome: boolean;

  constructor(
    o: FakeAndroidOptions,
    private readonly hold: RegExp,
    private readonly delayMs: number,
    fire: SimFireState,
  ) {
    super(o);
    this.secure = new Map(fire.secure);
    this.global = new Map(fire.global);
    this.packages = new Map(Object.entries(fire.packages));
    this.protectedPkgs = new Set(fire.protectedPkgs ?? []);
    this.fireLauncherBlocksHome = Boolean(fire.fireLauncherBlocksHome);
  }

  override async run(cmd: string) {
    if (this.hold.test(cmd)) return new Promise<never>(() => {});
    if (this.delayMs) await new Promise<void>((r) => { setTimeout(r, this.delayMs); });
    if (this.fireLauncherBlocksHome && cmd.startsWith('cmd package set-home-activity ') && this.packages.get(FIRE_LAUNCHER_PKG) === 'enabled') {
      this.cmds.push(cmd);
      return { out: 'Error: com.amazon.firelauncher holds HOME\n', code: 1 };
    }
    if (this.fireLauncherBlocksHome && cmd.startsWith('cmd package resolve-activity ') && !cmd.includes(' -p ') && this.packages.get(FIRE_LAUNCHER_PKG) === 'enabled') {
      this.cmds.push(cmd);
      return { out: `priority=0\n${FIRE_LAUNCHER_PKG}/.Launcher\n`, code: 0 };
    }
    const getMatch = /^settings get (secure|global) (\S+)$/.exec(cmd);
    if (getMatch) {
      this.cmds.push(cmd);
      const ns = getMatch.at(1);
      const key = getMatch.at(2);
      const map = ns === 'secure' ? this.secure : this.global;
      return { out: `${key !== undefined ? (map.get(key) ?? 'null') : 'null'}\n`, code: 0 };
    }
    const putMatch = /^settings put (secure|global) (\S+) (\S+)$/.exec(cmd);
    if (putMatch) {
      this.cmds.push(cmd);
      const ns = putMatch.at(1);
      const key = putMatch.at(2);
      const val = putMatch.at(3);
      const map = ns === 'secure' ? this.secure : this.global;
      if (key !== undefined && val !== undefined) map.set(key, val);
      return { out: '', code: 0 };
    }
    const delMatch = /^settings delete (secure|global) (\S+)$/.exec(cmd);
    if (delMatch) {
      this.cmds.push(cmd);
      const ns = delMatch.at(1);
      const key = delMatch.at(2);
      const map = ns === 'secure' ? this.secure : this.global;
      if (key !== undefined) map.delete(key);
      return { out: 'Deleted 1 rows\n', code: 0 };
    }
    const listMatch = /^pm list packages (-e|-d) (\S+)$/.exec(cmd);
    if (listMatch) {
      this.cmds.push(cmd);
      const want = listMatch.at(1) === '-e' ? 'enabled' : 'disabled';
      const pkg = listMatch.at(2);
      return { out: pkg !== undefined && this.packages.get(pkg) === want ? `package:${pkg}\n` : '', code: 0 };
    }
    const disableMatch = /^pm disable-user --user 0 (\S+)$/.exec(cmd);
    if (disableMatch) {
      this.cmds.push(cmd);
      const pkg = disableMatch.at(1);
      if (pkg !== undefined && this.protectedPkgs.has(pkg)) {
        return { out: `Security exception: Cannot disable a protected package: ${pkg}\n`, code: 255 };
      }
      if (pkg !== undefined && this.packages.has(pkg)) this.packages.set(pkg, 'disabled');
      return { out: `Package ${pkg ?? ''} new state: disabled-user\n`, code: 0 };
    }
    const enableMatch = /^pm enable (\S+)$/.exec(cmd);
    if (enableMatch) {
      this.cmds.push(cmd);
      const pkg = enableMatch.at(1);
      if (pkg !== undefined && this.packages.has(pkg)) this.packages.set(pkg, 'enabled');
      return { out: `Package ${pkg ?? ''} new state: enabled\n`, code: 0 };
    }
    return super.run(cmd);
  }
}

export const kilnSim: UsbSim = {
  demo(name, { fast }) {
    const o: FakeAndroidOptions = {
      manufacturer: 'Amazon',
      model: 'KFTUWI',
      release: '11',
      sdk: 30,
      abilist: 'arm64-v8a,armeabi-v7a,armeabi',
      hardware: 'mt8186',
      ip: '192.0.2.31',
      picksAfter: 3,
    };
    let fire: SimFireState = {
      secure: [['screensaver_enabled', '1']],
      global: [
        ['stay_on_while_plugged_in', '0'],
        ['LOCKSCREEN_AD_ENABLED', '1'],
      ],
      packages: {
        [FIRE_LAUNCHER_PKG]: 'enabled',
        [FIRE_KSO_PKG]: 'enabled',
      },
      // Simulate Fire OS 8.3.x protected packages by default; set-home-activity still succeeds in demo unless 'vendor'.
      protectedPkgs: [FIRE_LAUNCHER_PKG, FIRE_KSO_PKG],
    };
    if (name === 'vendor') {
      Object.assign(o, { refuseGrant: ['android.permission.WRITE_SECURE_SETTINGS'], picksAfter: undefined });
      fire.fireLauncherBlocksHome = true;
    }
    if (name === 'done-old') {
      // Simulate 32-bit Fire HD 10 (2021) / Fire OS 7 (Android 9, API 28).
      Object.assign(o, { model: 'KFTRWI', release: '9', sdk: 28, abilist: 'armeabi-v7a,armeabi', hardware: 'mt8183' });
      fire.protectedPkgs = [];
    }
    if (name === 'undo-done') {
      o.installed = 600;
      fire = {
        secure: [
          ['screensaver_enabled', '0'],
          [PREV_SCREENSAVER_KEY, '1'],
          [PREV_STAY_AWAKE_KEY, '0'],
          [PREV_LOCKSCREEN_AD_KEY, '1'],
          [PREV_KSO_KEY, 'enabled'],
          [PREV_FIRE_LAUNCHER_KEY, 'enabled'],
        ],
        global: [
          ['stay_on_while_plugged_in', STAY_AWAKE_TARGET],
          ['LOCKSCREEN_AD_ENABLED', '0'],
        ],
        packages: {
          [FIRE_LAUNCHER_PKG]: 'disabled',
          [FIRE_KSO_PKG]: 'disabled',
        },
      };
    }
    if (name === 'undo-done-left') {
      o.installed = 600;
      fire = {
        secure: [
          ['screensaver_enabled', '0'],
          [PREV_SCREENSAVER_KEY, '1'],
          [PREV_STAY_AWAKE_KEY, '0'],
        ],
        global: [
          ['stay_on_while_plugged_in', STAY_AWAKE_TARGET],
          ['LOCKSCREEN_AD_ENABLED', '0'],
        ],
        packages: {
          [FIRE_LAUNCHER_PKG]: 'enabled',
          [FIRE_KSO_PKG]: 'enabled',
        },
      };
    }
    if (name === 'done-lock') o.lock = 'pin';
    if (name === 'own-frame') Object.assign(o, { sdk: 29, release: '10', abilist: 'armeabi-v7a,armeabi', manufacturer: 'Allwinner', model: 'QUAD-CORE R818 EVB2', hardware: 'sun50iw10p1' });
    if (name === 'error') o.installFails = 'Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]';
    const device = new SimFireTablet(o, name === 'installing' ? /^cmd package set-home-activity / : /^$/, fast ? 0 : 60, fire);
    const abi = name === 'own-frame' || name === 'done-old' ? 'armeabi-v7a' : 'arm64-v8a';
    return {
      device,
      apk: fakeGenericApk({ app: device.app, abis: [abi] }),
      apkName: `glassworks-generic-android-${abi}-test.apk`,
      release: {
        'arm64-v8a': fakeGenericApk({ app: device.app, abis: ['arm64-v8a'] }),
        'armeabi-v7a': fakeGenericApk({ app: device.app, abis: ['armeabi-v7a'] }),
      },
      usb: FIRE_USB,
      known: true,
    };
  },
  browsers: {
    known: BROWSERS.PIXEL_DESKTOP,
    branded: BROWSERS.GALAXY_TAB,
    phone: BROWSERS.GALAXY_PHONE,
    unknown: BROWSERS.UNKNOWN_DESKTOP,
    legacy: BROWSERS.NOUGAT_TAB,
    either: BROWSERS.OLD_CHROME_DESKTOP,
    'too-old': BROWSERS.LOLLIPOP,
    computer: BROWSERS.MAC,
    bits32: BROWSERS.GALAXY_TAB_A_2016_SAMSUNG,
  },
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'camera', title: 'Camera', detail: 'Front camera feed', on: false },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: false },
  ],
};
