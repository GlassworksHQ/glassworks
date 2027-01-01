// Meta Portal simulated device for Kiln (?demo=... and tests only).
// Addresses are RFC 5737 (192.0.2.x).
import type { UsbSim } from '@glassworks/kiln-core';
import { FakeAndroid, fakeGenericApk, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';
import { PREV_HOME_KEY } from './index';

export { PREV_HOME_KEY };

/** Meta / Facebook USB vendor ID with Portal product name over WebUSB. */
const PORTAL_USB = { vendorId: 0x2ec6, productName: 'Portal' };
export const STOCK_PORTAL_HOME = 'com.facebook.alohaapps.home/.HomeActivity';
export const STOCK_PORTAL_SETTINGS = 'com.android.settings/.Settings';

export interface SimMetaPortalOptions extends FakeAndroidOptions {
  /** Initial secure settings entries (e.g. saved `glassworks_prev_home`). */
  secure?: [string, string][];
  /** Component returned by `cmd package resolve-activity --brief -a android.settings.SETTINGS`, or null to fail. */
  settingsComponent?: string | null;
  /** Initial stock Home component when Glassworks is not installed. */
  stockHome?: string;
  /** Other enabled HOME activities returned by `cmd package query-activities` (defaults to `[stockHome]`). */
  otherHomes?: string[];
  /** Fail `cmd package query-activities --brief ... HOME` with exit code 1. */
  failQueryHomes?: boolean;
  /** Refuse `cmd package set-home-activity` for any target. */
  refuseAnySetHome?: boolean;
  /** Refuse `settings put secure glassworks_prev_home`. */
  refuseSaveHome?: boolean;
  /** Refuse `settings get secure glassworks_prev_home`. */
  failReadSavedHome?: boolean;
  /** Keep device admin active even when `remove_admin` is sent. */
  refuseDropAdmin?: boolean;
  /** Keep the package installed even after `pm uninstall` prints Success. */
  ghostAfterUninstall?: boolean;
  /** Custom `pm uninstall` output. */
  uninstallFails?: string;
}

/** Simulated Meta Portal: FakeAndroid with secure settings, Settings resolution, and arbitrary set-home-activity. */
export class SimMetaPortal extends FakeAndroid {
  readonly secure: Map<string, string>;
  private readonly simOpts: SimMetaPortalOptions;
  private restoredHome?: string;

  constructor(
    o: SimMetaPortalOptions = {},
    private readonly hold: RegExp = /^$/,
    private readonly delayMs = 0,
  ) {
    super({
      manufacturer: 'Facebook',
      model: 'Portal',
      productDevice: 'omni',
      release: '10',
      sdk: 29,
      abilist: 'arm64-v8a,armeabi-v7a,armeabi',
      hardware: 'qcom',
      ip: '192.0.2.42',
      ...o,
    });
    this.simOpts = o;
    this.secure = new Map(o.secure ?? []);
    this.otherHomes = o.otherHomes ?? [o.stockHome ?? STOCK_PORTAL_HOME];
    if (!o.installed) {
      this.home = o.stockHome ?? STOCK_PORTAL_HOME;
    }
  }

  override async run(cmd: string) {
    if (this.hold.test(cmd)) return new Promise<never>(() => {});
    if (this.delayMs) await new Promise<void>((r) => { setTimeout(r, this.delayMs); });

    if (cmd === 'cmd package resolve-activity --brief -a android.settings.SETTINGS') {
      this.cmds.push(cmd);
      if (this.simOpts.settingsComponent === null) {
        return { out: 'No activity found\n', code: 1 };
      }
      const comp = this.simOpts.settingsComponent ?? STOCK_PORTAL_SETTINGS;
      return { out: `priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n${comp}\n`, code: 0 };
    }
    const key = /^settings get secure (\S+)$/.exec(cmd)?.[1];
    if (key) {
      this.cmds.push(cmd);
      if (key === PREV_HOME_KEY && this.simOpts.failReadSavedHome) {
        return { out: 'Error: settings service unavailable\n', code: 1 };
      }
      return { out: `${this.secure.get(key) ?? 'null'}\n`, code: 0 };
    }
    const put = /^settings put secure (\S+) (\S+)$/.exec(cmd);
    if (put?.[1] && put[2]) {
      this.cmds.push(cmd);
      if (put[1] === PREV_HOME_KEY && this.simOpts.refuseSaveHome) {
        return { out: 'SecurityException: permission denied\n', code: 255 };
      }
      this.secure.set(put[1], put[2]);
      return { out: '', code: 0 };
    }
    const removed = /^settings delete secure (\S+)$/.exec(cmd)?.[1];
    if (removed) {
      this.cmds.push(cmd);
      this.secure.delete(removed);
      return { out: 'Deleted 1 rows\n', code: 0 };
    }
    const home = /^cmd package set-home-activity (\S+)$/.exec(cmd)?.[1];
    if (home) {
      if (this.simOpts.refuseAnySetHome) {
        this.cmds.push(cmd);
        return { out: 'Error: Failed to set default home.\n', code: 255 };
      }
      if (home === this.app.home) {
        this.restoredHome = undefined;
        return super.run(cmd);
      }
      this.cmds.push(cmd);
      this.home = home;
      this.restoredHome = home;
      return { out: 'Success\n', code: 0 };
    }
    if (cmd === 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME' && this.restoredHome) {
      this.cmds.push(cmd);
      return { out: `priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n${this.restoredHome}\n`, code: 0 };
    }
    if (cmd === 'cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME' && this.simOpts.failQueryHomes) {
      this.cmds.push(cmd);
      return { out: 'Error: package service unavailable\n', code: 1 };
    }
    if (this.simOpts.refuseDropAdmin && cmd.endsWith('--ez remove_admin true')) {
      this.cmds.push(cmd);
      return { out: `Starting: Intent { cmp=${this.app.activity} (has extras) }\n`, code: 0 };
    }
    if (cmd === `pm path ${this.app.package}`) {
      this.cmds.push(cmd);
      return this.installed ? { out: `package:/data/app/${this.app.package}/base.apk\n`, code: 0 } : { out: '', code: 1 };
    }
    if (cmd === `pm uninstall ${this.app.package}`) {
      if (this.simOpts.uninstallFails) {
        this.cmds.push(cmd);
        return { out: `${this.simOpts.uninstallFails}\n`, code: 1 };
      }
      if (this.simOpts.ghostAfterUninstall) {
        this.cmds.push(cmd);
        return { out: 'Success\n', code: 0 };
      }
      const res = await super.run(cmd);
      if (this.restoredHome) this.home = this.restoredHome;
      return res;
    }
    return super.run(cmd);
  }
}

export const kilnSim: UsbSim = {
  demo(name, { fast }) {
    const o: SimMetaPortalOptions = {};
    if (name === 'undo-done') {
      o.installed = 700;
      o.secure = [[PREV_HOME_KEY, STOCK_PORTAL_HOME]];
    }
    if (name === 'done-lock') o.lock = 'pin';
    if (name === 'own-frame') {
      Object.assign(o, {
        sdk: 29,
        release: '10',
        abilist: 'armeabi-v7a,armeabi',
        manufacturer: 'Allwinner',
        model: 'QUAD-CORE R818 EVB2',
        productDevice: 'evb',
        hardware: 'sun50iw10p1',
      });
    }
    if (name === 'error') o.installFails = 'Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]';
    const device = new SimMetaPortal(o, name === 'installing' ? /^cmd package set-home-activity / : /^$/, fast ? 0 : 60);
    const abi = name === 'own-frame' ? 'armeabi-v7a' : 'arm64-v8a';
    const perms = [
      'android.permission.RECORD_AUDIO',
      'android.permission.SYSTEM_ALERT_WINDOW',
      'android.permission.WRITE_SECURE_SETTINGS',
      'android.permission.READ_LOGS',
      'android.permission.INTERNET',
    ];
    return {
      device,
      apk: fakeGenericApk({ app: device.app, abis: [abi], perms }),
      apkName: `glassworks-generic-android-${abi}-test.apk`,
      release: { 'arm64-v8a': fakeGenericApk({ app: device.app, abis: ['arm64-v8a'], perms }) },
      usb: PORTAL_USB,
      known: true,
    };
  },
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: false },
  ],
};
