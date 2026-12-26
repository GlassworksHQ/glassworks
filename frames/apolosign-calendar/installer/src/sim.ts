// Apolosign Digital Calendar simulated device for Kiln (?demo=... and tests only).
// Addresses are RFC 5737 (192.0.2.x).
import type { UsbSim } from '@glassworks/kiln-core';
import { BROWSERS } from '@glassworks/generic-android-installer/browsers';
import { FakeAndroid, fakeGenericApk, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';

/** Rockchip VID with Apolosign Calendar product string over WebUSB. */
const CALENDAR_USB = { vendorId: 0x2207, productName: 'Apolosign Calendar' };

/** Holds one command forever, so the screen stays on the step that runs it. */
class Held extends FakeAndroid {
  constructor(o: FakeAndroidOptions, private readonly hold: RegExp, private readonly delayMs: number) { super(o); }
  override async run(cmd: string) {
    if (this.hold.test(cmd)) return new Promise<never>(() => {});
    if (this.delayMs) await new Promise((r) => setTimeout(r, this.delayMs));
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
    if (name === 'vendor') Object.assign(o, { refuseSetHome: true, refuseGrant: ['android.permission.WRITE_SECURE_SETTINGS'], picksAfter: undefined });
    if (name === 'undo-done') o.installed = 600;
    if (name === 'done-refused') o.keepInstallOpOff = true;
    if (name === 'done-lock') o.lock = 'pin';
    if (name === 'own-frame') Object.assign(o, { sdk: 29, release: '10', abilist: 'armeabi-v7a,armeabi', manufacturer: 'Allwinner', model: 'QUAD-CORE R818 EVB2', hardware: 'sun50iw10p1' });
    if (name === 'error') o.installFails = 'Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]';
    const device = new Held(o, name === 'installing' ? /^cmd package set-home-activity / : /^$/, fast ? 0 : 60);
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
