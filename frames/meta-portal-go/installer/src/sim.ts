// Meta Portal Go simulated device for Kiln (?demo=... and tests only).
import type { UsbSim } from '@glassworks/kiln-core';
import { fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { PREV_HOME_KEY, STOCK_PORTAL_HOME, SimMetaPortal, type SimMetaPortalOptions } from '@glassworks/meta-portal-installer/sim';

export { PREV_HOME_KEY, STOCK_PORTAL_HOME };

/** Meta / Facebook USB vendor ID with Portal Go product name over WebUSB. */
const PORTAL_GO_USB = { vendorId: 0x2ec6, productName: 'Portal Go' };

export class SimMetaPortalGo extends SimMetaPortal {
  constructor(o: SimMetaPortalOptions = {}, hold: RegExp = /^$/, delayMs = 0) {
    super({ model: 'Portal Go', productDevice: 'terry', sdk: 29, release: '10', ...o }, hold, delayMs);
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
        abilist: 'arm64-v8a,armeabi-v7a,armeabi',
        manufacturer: 'Facebook',
        model: 'Portal',
        productDevice: 'omni',
        hardware: 'qcom',
      });
    }
    if (name === 'error') o.installFails = 'Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]';
    const device = new SimMetaPortalGo(o, name === 'installing' ? /^cmd package set-home-activity / : /^$/, fast ? 0 : 60);
    const perms = [
      'android.permission.RECORD_AUDIO',
      'android.permission.SYSTEM_ALERT_WINDOW',
      'android.permission.WRITE_SECURE_SETTINGS',
      'android.permission.READ_LOGS',
      'android.permission.INTERNET',
    ];
    return {
      device,
      apk: fakeGenericApk({ app: device.app, abis: ['arm64-v8a'], perms }),
      apkName: 'glassworks-generic-android-arm64-v8a-test.apk',
      release: { 'arm64-v8a': fakeGenericApk({ app: device.app, abis: ['arm64-v8a'], perms }) },
      usb: PORTAL_GO_USB,
      known: true,
    };
  },
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: false },
  ],
};
