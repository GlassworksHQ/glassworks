import type { PanelShell } from '@glassworks/adb';
import { app, fakeApk, HOME_ACTIVITY } from '@glassworks/app-adb/fakes';
import { sha256Hex, type UsbSim } from '@glassworks/kiln-core';
import { NSPANEL_APP as a, STOCK_HOME } from './app';

export function testApk() {
  return fakeApk(a.package, { minSdk: 26, libs: { 'arm64-v8a': { 'libdemo.so': new Uint8Array([1]) } },
    home: app(HOME_ACTIVITY({ name: a.home.split('/')[1]! })) });
}

export class SimPanel implements PanelShell {
  home = STOCK_HOME;
  visible = STOCK_HOME;
  admin = false;
  installed = false;
  apk = testApk();
  calls: string[] = [];
  props: Record<string, string> = {
    'ro.product.version': 'NSPanel120P_3.7.0', 'ro.product.device': 'px30_evb', 'ro.board.platform': 'rk3326',
    'ro.build.version.sdk': '27', 'ro.product.cpu.abilist': 'arm64-v8a,armeabi-v7a', 'sys.boot_completed': '1',
    'ro.adb.secure': '1', 'ro.secure': '1', 'service.adb.tcp.port': '-1',
  };
  async push(_path: string, data: Uint8Array, _mode?: number) { this.apk = data; }
  async run(cmd: string) {
    this.calls.push(cmd);
    const ok = (out = '') => ({ out, code: 0 });
    if (cmd.startsWith('getprop ')) return ok(this.props[cmd.slice(8)] ?? '');
    if (cmd === 'am get-current-user') return ok('0');
    if (cmd === 'pm list packages -e com.eWeLinkControlPanel') return ok('package:com.eWeLinkControlPanel');
    if (cmd === `pm list packages ${a.package}`) return ok(this.installed ? `package:${a.package}` : '');
    if (cmd.startsWith('cmd package resolve-activity')) return ok(this.home);
    if (cmd === 'dumpsys device_policy') return ok('Current Device Policy Manager state:\n  Enabled Device Admins (User 0, provisioningState: 0):\n' + (this.admin ? a.admin : ''));
    if (cmd.startsWith('pm install ')) { this.installed = true; return ok('Success'); }
    if (cmd === `pm path ${a.package}` && this.installed) return ok(`package:/data/app/${a.package}-demo/base.apk`);
    if (cmd.startsWith('sha256sum ')) return ok(await sha256Hex(this.apk));
    if (cmd === `dumpsys package ${a.package}` && this.installed)
      return ok('versionName=0.1.0\nversionCode=1\nandroid.permission.RECORD_AUDIO: granted=true');
    if (cmd === `dpm set-active-admin ${a.admin}`) { this.admin = true; return ok(); }
    if (cmd === `am start -n ${a.activity} --ez remove_admin true`) { this.admin = false; return ok(); }
    if (cmd.startsWith('cmd package set-home-activity ')) { this.home = cmd.split(' ').at(-1)!; return ok(); }
    if (cmd === `am start -W -n ${a.home}`) { this.visible = a.home; return ok(); }
    if (cmd.startsWith('am start -W -a android.intent.action.MAIN')) { this.visible = this.home; return ok(); }
    if (cmd === 'dumpsys activity activities') return ok(`mResumedActivity: ActivityRecord{demo u0 ${this.visible} t1}`);
    if (cmd === `pm uninstall ${a.package}` && !this.admin) { this.installed = false; return ok('Success'); }
    if (cmd.startsWith('pm grant ') || cmd.startsWith('rm -f ') || cmd.startsWith('settings ') || cmd.startsWith('am start -n ')) return ok();
    if (cmd === 'date +%s') return ok(String(Math.floor(Date.now() / 1000)));
    return { code: 1, out: '' };
  }
}

export const kilnSim: UsbSim = {
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Assist and timers', on: true },
    { id: 'sendspin', title: 'Music', detail: 'A Sendspin speaker', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'On-screen alerts', on: false },
  ],
  demo(name) {
    const device = new SimPanel();
    if (name.startsWith('undo')) { device.home = a.home; device.installed = device.admin = true; }
    if (name === 'error') device.props['ro.adb.secure'] = '0';
    return { device, apk: device.apk, apkName: 'glassworks-demo.apk', usb: { vendorId: 0x2207 }, known: true };
  },
};
