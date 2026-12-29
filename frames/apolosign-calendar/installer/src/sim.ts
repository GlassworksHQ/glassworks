// Apolosign Digital Calendar simulated device for Kiln (?demo=... and tests only).
// Addresses are RFC 5737 (192.0.2.x).
import type { UsbSim } from '@glassworks/kiln-core';
import { BROWSERS } from '@glassworks/generic-android-installer/browsers';
import { FakeAndroid, fakeGenericApk, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';
import { PREV_OVERLAY_KEY, PREV_SCREENSAVER_KEY, VENDOR_SCREENSAVER_PKG, type OverlayMode } from './index';

/** Rockchip VID with Apolosign Calendar product string over WebUSB. */
const CALENDAR_USB = { vendorId: 0x2207, productName: 'Apolosign Calendar' };

const OVERLAY_SET_RE = new RegExp(`^appops set ${VENDOR_SCREENSAVER_PKG.replace(/\./g, '\\.')} SYSTEM_ALERT_WINDOW (allow|ignore|deny|default|foreground)$`);

/** Simulated Apolosign calendar: FakeAndroid with secure settings, vendor screensaver appops, and optional step hold. */
class SimApolosign extends FakeAndroid {
  private readonly secure: Map<string, string>;
  private screensaverOverlay: OverlayMode;

  constructor(
    o: FakeAndroidOptions,
    private readonly hold: RegExp,
    private readonly delayMs: number,
    screensaver: { secure: [string, string][]; overlay: OverlayMode },
  ) {
    super(o);
    this.secure = new Map(screensaver.secure);
    this.screensaverOverlay = screensaver.overlay;
  }

  override async run(cmd: string) {
    if (this.hold.test(cmd)) return new Promise<never>(() => {});
    if (this.delayMs) await new Promise<void>((r) => { setTimeout(r, this.delayMs); });
    let m: RegExpExecArray | null;
    if ((m = /^settings get secure (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      const key = m.at(1);
      return { out: `${key !== undefined ? (this.secure.get(key) ?? 'null') : 'null'}\n`, code: 0 };
    }
    if ((m = /^settings put secure (\S+) (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      const key = m.at(1);
      const val = m.at(2);
      if (key !== undefined && val !== undefined) this.secure.set(key, val);
      return { out: '', code: 0 };
    }
    if ((m = /^settings delete secure (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      const key = m.at(1);
      if (key !== undefined) this.secure.delete(key);
      return { out: 'Deleted 1 rows\n', code: 0 };
    }
    if (cmd === `pm path ${VENDOR_SCREENSAVER_PKG}`) {
      this.cmds.push(cmd);
      return { out: 'package:/system/priv-app/ElclcdScreensaver/ElclcdScreensaver.apk\n', code: 0 };
    }
    if (cmd === `appops get ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW`) {
      this.cmds.push(cmd);
      return { out: `SYSTEM_ALERT_WINDOW: ${this.screensaverOverlay}\n`, code: 0 };
    }
    if ((m = OVERLAY_SET_RE.exec(cmd))) {
      this.cmds.push(cmd);
      const mode = m.at(1);
      if (mode !== undefined) this.screensaverOverlay = mode as OverlayMode;
      return { out: '', code: 0 };
    }
    return super.run(cmd);
  }
}

export const kilnSim: UsbSim = {
  demo(name, { fast }) {
    const o: FakeAndroidOptions = {
      manufacturer: 'Electron',
      model: 'Apolosign Calendar',
      release: '16',
      sdk: 36,
      abilist: 'arm64-v8a,armeabi-v7a,armeabi',
      hardware: 'rk30board',
      ip: '192.0.2.21',
      picksAfter: 3,
    };
    let screensaver: { secure: [string, string][]; overlay: OverlayMode } = {
      secure: [['screensaver_enabled', '1']],
      overlay: 'allow',
    };
    if (name === 'vendor') Object.assign(o, { refuseSetHome: true, refuseGrant: ['android.permission.WRITE_SECURE_SETTINGS'], picksAfter: undefined });
    if (name === 'undo-done') {
      o.installed = 600;
      screensaver = {
        secure: [
          ['screensaver_enabled', '0'],
          [PREV_SCREENSAVER_KEY, '1'],
          [PREV_OVERLAY_KEY, 'allow'],
        ],
        overlay: 'deny',
      };
    }
    if (name === 'undo-done-left') {
      // Simulates an install from before Kiln saved the overlay permission: Undo leaves it as-is and tells the owner.
      o.installed = 600;
      screensaver = {
        secure: [
          ['screensaver_enabled', '0'],
          [PREV_SCREENSAVER_KEY, '1'],
        ],
        overlay: 'deny',
      };
    }
    if (name === 'done-refused') o.keepInstallOpOff = true;
    if (name === 'done-lock') o.lock = 'pin';
    if (name === 'own-frame') Object.assign(o, { sdk: 29, release: '10', abilist: 'armeabi-v7a,armeabi', manufacturer: 'Allwinner', model: 'QUAD-CORE R818 EVB2', hardware: 'sun50iw10p1' });
    if (name === 'error') o.installFails = 'Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]';
    const device = new SimApolosign(o, name === 'installing' ? /^cmd package set-home-activity / : /^$/, fast ? 0 : 60, screensaver);
    const abi = name === 'own-frame' ? 'armeabi-v7a' : 'arm64-v8a';
    return {
      device,
      apk: fakeGenericApk({ app: device.app, abis: [abi] }),
      apkName: `glassworks-generic-android-${abi}-test.apk`,
      release: { 'arm64-v8a': fakeGenericApk({ app: device.app, abis: ['arm64-v8a'] }) },
      usb: CALENDAR_USB,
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
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: false },
  ],
};
