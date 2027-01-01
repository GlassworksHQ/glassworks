// Glassworks for generic Android's simulated device for Kiln, for ?demo=… and tests only (#621): a tablet behind the
// real recipe, set up as each of the engine's demos needs it (kiln/apps/kiln/src/device/usbDemo.ts). Never part of the
// frame Kiln installs (kiln.ts). Addresses are RFC 5737 (192.0.2.x).
import type { UsbSim } from '@glassworks/kiln-core';
import { GENERIC, LEGACY, type GenericApp } from './app';
import { BROWSERS } from '../test/browsers';
import { FakeAndroid, fakeGenericApk, type FakeAndroidOptions } from '../test/fakes';

/** A Pixel Tablet over WebUSB, before USB debugging is on. */
const PIXEL = { vendorId: 0x18d1, productName: 'Pixel Tablet' };
/** A Galaxy Tab A 10.1 over WebUSB: Samsung's vendor ID and its usual product name */
const GALAXY = { vendorId: 0x04e8, productName: 'SAMSUNG_Android' };
/**
 * A 64-bit chip with a 32-bit userspace: a Galaxy Tab A 10.1 (SM-T580, Exynos 7870) on Samsung's Android 8.1, as
 * issue 700 reports it. Its abilist names no 64-bit ABI, so only the armeabi-v7a build installs.
 */
export const SAMSUNG_32BIT: FakeAndroidOptions = {
  manufacturer: 'samsung', model: 'SM-T580', release: '8.1.0', sdk: 27, abilist: 'armeabi-v7a,armeabi', hardware: 'samsungexynos7870',
};

/** A Nexus 7 (2013) on its last Android, 6.0.1: it takes the legacy build. */
const NEXUS_7: FakeAndroidOptions = {
  manufacturer: 'asus', model: 'Nexus 7', release: '6.0.1', sdk: 23, abilist: 'armeabi-v7a,armeabi', hardware: 'flo',
};
/** A line's APK for each ABI the frame ships. */
const builds = (app: GenericApp) => Object.fromEntries((['arm64-v8a', 'armeabi-v7a'] as const).map((a) => [a, fakeGenericApk({ app, abis: [a] })]));

/** A no-name tablet that keeps its chip maker's vendor ID (Allwinner): Kiln asks for its brand */
const NO_NAME = { vendorId: 0x1f3a, productName: 'Android' };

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
    const unknown = name === 'done-untested' || name === 'done-old' || name === 'brand' || name === 'debug-generic';
    const o: FakeAndroidOptions = unknown
      ? { manufacturer: 'Teclast', model: 'P20HD', release: '13', sdk: 33, ip: '192.0.2.11', picksAfter: 3 }
      : { ip: '192.0.2.10', picksAfter: 3 };
    if (name === 'vendor') Object.assign(o, { refuseSetHome: true, refuseGrant: ['android.permission.WRITE_SECURE_SETTINGS'], picksAfter: undefined });
    if (name === 'undo-done' || name === 'undo-done-mixed') o.installed = 600;
    // an older device whose app can't drop its device admin: someone turns it off in Settings, or nobody does
    if (name === 'undo-admin' || name === 'undo-admin-kept') Object.assign(o, NEXUS_7, { installed: 600, adminByHand: 'never' });
    if (name === 'undo-done-play' || name === 'undo-done-mixed') o.play = true;
    // issue 422's Done block: Android 9 (a tap each), and a build that keeps "Install unknown apps" off
    if (name === 'done-old') Object.assign(o, { release: '9', sdk: 28 });
    if (name === 'done-refused') o.keepInstallOpOff = true;
    // issue 522: a tablet with a PIN
    if (name === 'done-lock') o.lock = 'pin';
    // a device with a frame of its own and USB debugging on, as the S1 reads (AqaraS1Plus.kt, 2026-11-14)
    if (name === 'own-frame') Object.assign(o, { sdk: 29, release: '10', abilist: 'armeabi-v7a,armeabi', manufacturer: 'Allwinner', model: 'QUAD-CORE R818 EVB2', hardware: 'sun50iw10p1' });
    // issue 700: the release flow on a 64-bit chip with a 32-bit userspace
    if (name === 'done-32bit') Object.assign(o, SAMSUNG_32BIT);
    if (name === 'done-legacy' || name === 'error-legacy') Object.assign(o, NEXUS_7);
    if (name === 'error') o.installFails = 'Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]';
    const device = new Held(o, name === 'installing' ? /^cmd package set-home-activity / : /^$/, fast || name === 'undo-admin-kept' ? 0 : 60); // undo-admin-kept looks 600 times before it stops
    const abi = name === 'own-frame' || name === 'done-32bit' || device.app === LEGACY ? 'armeabi-v7a' : 'arm64-v8a';
    return {
      device, apk: fakeGenericApk({ app: device.app, abis: [abi] }), apkName: `glassworks-generic-android-${abi}-test.apk`,
      // the release's build for each ABI the frame ships (design/frame.json `abis`)
      release: builds(GENERIC), older: builds(LEGACY),
      usb: unknown ? NO_NAME : name === 'done-32bit' ? GALAXY : PIXEL, known: !unknown,
    };
  },
  // the on-device page's demo roles, each one of the detection tests' browsers
  browsers: {
    known: BROWSERS.PIXEL_DESKTOP, branded: BROWSERS.GALAXY_TAB, phone: BROWSERS.GALAXY_PHONE, unknown: BROWSERS.UNKNOWN_DESKTOP,
    legacy: BROWSERS.NOUGAT_TAB, either: BROWSERS.OLD_CHROME_DESKTOP, 'too-old': BROWSERS.LOLLIPOP, computer: BROWSERS.MAC,
    bits32: BROWSERS.GALAXY_TAB_A_2016_SAMSUNG,
  },
  /** The cards Glassworks' Panes step shows on a tablet (each pane's PaneChoice). */
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: false },
    { id: 'camera', title: 'Camera', detail: 'Sees you walk up', on: false },
  ],
};
