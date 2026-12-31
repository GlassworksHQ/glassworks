// A stock D156 (150-CAL Calendar 15 or 150-FRM 15.6-inch photo frame) for ?demo= and the contract.
// Only the Android app changes during install and Undo.
import { FakeAndroid, fakeGenericApk, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';
import type { UsbSim } from '@glassworks/kiln-core';
import { STOCK_HOME_QUERY } from './index';

export class Calendar extends FakeAndroid {
  platform = 'rk356x';
  fingerprint = 'rockchip/D156/D156:12/AndroidS/D156.V0.10:userdebug/release-keys';
  stockHome = 'com.skylight/.Home';
  disabled = '';

  constructor(options: FakeAndroidOptions = {}, private readonly holdHome = false) {
    super({ manufacturer: 'rockchip', model: 'D156', hardware: 'rk30board', sdk: 32, release: '12', ...options });
    if (!this.installed) this.home = this.stockHome;
    this.otherHomes = [this.stockHome];
  }

  override async run(cmd: string) {
    if (this.holdHome && cmd.startsWith('cmd package set-home-activity ')) return new Promise<never>(() => {});
    this.otherHomes = /^com\.skylight\/[\w.$]+$/.test(this.stockHome) ? [this.stockHome] : [];
    const result = await super.run(cmd);
    if (cmd === 'getprop ro.board.platform') return { code: 0, out: `${this.platform}\n` };
    if (cmd === 'getprop ro.build.fingerprint') return { code: 0, out: `${this.fingerprint}\n` };
    if (cmd === STOCK_HOME_QUERY) return { code: 0, out: this.stockHome ? `${this.stockHome}\n` : '' };
    if (cmd === 'pm list packages -d --user 0 skylight.watchdog') return { code: 0, out: this.disabled };
    if (cmd === `pm uninstall ${this.app.package}` && !this.installed) this.home = this.stockHome;
    return result;
  }
}

export const kilnSim: UsbSim = {
  demo(name) {
    const o: FakeAndroidOptions = { ip: '192.0.2.15' };
    if (name === 'vendor') o.refuseSetHome = true;
    if (name === 'undo-done') o.installed = 600;
    if (name === 'done-refused') o.keepInstallOpOff = true;
    if (name === 'done-lock') o.lock = 'pin';
    if (name === 'error') o.installFails = 'Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]';
    const known = name !== 'brand';
    return {
      device: new Calendar(o, name === 'installing'),
      apk: fakeGenericApk(),
      apkName: 'glassworks-generic-android-arm64-v8a-test.apk',
      usb: { vendorId: 0x2207, productName: known ? 'D156' : 'Android' },
      known,
    };
  },
  panes: [
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: false },
  ],
};
