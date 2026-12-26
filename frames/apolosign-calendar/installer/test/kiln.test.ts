import { describe, expect, it } from 'vitest';
import { FakeAndroid, fakeGenericApk, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';
import { VENDOR_SCREENSAVER_PKG, credits, identifyApolosign, installApolosign, planApolosign, undoApolosign } from '../src/index';
import { kilnFrame } from '../src/kiln';
import { kilnSim } from '../src/sim';

/** FakeAndroid extended with secure settings and com.elclcd.screensaver appops tracking. */
class FakeApolosign extends FakeAndroid {
  secure = new Map<string, string>([['screensaver_enabled', '1']]);
  screensaverOverlay: 'allow' | 'deny' | 'default' = 'allow';
  hasVendorScreensaver = true;
  failScreensaverCommands = false;

  constructor(o: FakeAndroidOptions = {}) {
    super({
      manufacturer: 'Electron',
      model: 'Apolosign Calendar',
      release: '16',
      sdk: 36,
      abilist: 'arm64-v8a,armeabi-v7a,armeabi',
      hardware: 'rk30board',
      ...o,
    });
  }

  override async run(cmd: string) {
    if (this.failScreensaverCommands && (cmd.startsWith('settings ') || cmd.includes(VENDOR_SCREENSAVER_PKG))) {
      this.cmds.push(cmd);
      return { out: 'SecurityException: denied\n', code: 255 };
    }
    let m: RegExpExecArray | null;
    if ((m = /^settings get secure (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      return { out: `${this.secure.get(m[1]!) ?? 'null'}\n`, code: 0 };
    }
    if ((m = /^settings put secure (\S+) (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      this.secure.set(m[1]!, m[2]!);
      return { out: '', code: 0 };
    }
    if ((m = /^settings delete secure (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      this.secure.delete(m[1]!);
      return { out: '', code: 0 };
    }
    if (cmd === `pm path ${VENDOR_SCREENSAVER_PKG}`) {
      this.cmds.push(cmd);
      return this.hasVendorScreensaver
        ? { out: 'package:/system/priv-app/ElclcdScreensaver/ElclcdScreensaver.apk\n', code: 0 }
        : { out: '', code: 1 };
    }
    if ((m = new RegExp(`^appops set ${VENDOR_SCREENSAVER_PKG.replace(/\./g, '\\.')} SYSTEM_ALERT_WINDOW (deny|default)$`).exec(cmd))) {
      this.cmds.push(cmd);
      this.screensaverOverlay = m[1] as 'deny' | 'default';
      return { out: '', code: 0 };
    }
    return super.run(cmd);
  }
}

describe('apolosign-calendar installer', () => {
  it('declares empty credits and identifies without a brand picker', () => {
    expect(credits).toEqual({});
    const id = identifyApolosign();
    expect(id.pick).toBe(false);
    expect(id.tested).toBe(true);
    expect(id.model).toEqual({ name: 'Apolosign Digital Calendar', frame: 'apolosign-calendar' });
    expect(kilnFrame.id).toBe('apolosign-calendar');
    expect(kilnFrame.kind).toBe('usb');
  });

  it('plans, installs without reporting a camera grant, disables the vendor screensaver reversibly, and undoes cleanly', async () => {
    const tablet = new FakeApolosign();
    const apk = fakeGenericApk();
    const plan = await planApolosign(tablet, apk);
    expect(plan.identified.model?.frame).toBe('apolosign-calendar');
    expect(plan.abi).toBe('arm64-v8a');

    const phases: string[] = [];
    const installed = await installApolosign(tablet, {
      apk,
      handoff: false,
      onPhase: (p) => {
        phases.push(p.step);
        if (p.step === 'granted') expect(p.grants.some((g) => g.what === 'camera')).toBe(false);
      },
    });
    expect(installed.plan.identified.model?.frame).toBe('apolosign-calendar');
    expect(installed.home.state).toBe('set');
    expect(installed.grants.some((g) => g.what === 'camera')).toBe(false);
    expect(phases).toContain('granted');
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet.secure.get('glassworks_prev_screensaver_enabled')).toBe('1');
    expect(tablet.screensaverOverlay).toBe('deny');

    // Re-running install preserves the original pre-Glassworks screensaver_enabled value ('1').
    await installApolosign(tablet, { apk, handoff: false });
    expect(tablet.secure.get('glassworks_prev_screensaver_enabled')).toBe('1');
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');

    const { removed } = await undoApolosign(tablet);
    expect(removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.secure.has('glassworks_prev_screensaver_enabled')).toBe(false);
    expect(tablet.screensaverOverlay).toBe('default');
  });

  it('completes install and undo cleanly when vendor screensaver is absent or refuses commands', async () => {
    const absent = new FakeApolosign();
    absent.hasVendorScreensaver = false;
    await installApolosign(absent, { apk: fakeGenericApk(), handoff: false });
    expect(absent.cmds.some((c) => c.startsWith(`appops set ${VENDOR_SCREENSAVER_PKG}`))).toBe(false);

    const refused = new FakeApolosign();
    refused.failScreensaverCommands = true;
    const installed = await installApolosign(refused, { apk: fakeGenericApk(), handoff: false });
    expect(installed.home.state).toBe('set');
    const { removed } = await undoApolosign(refused);
    expect(removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
  });

  it('builds a simulated Apolosign calendar for Kiln demos', () => {
    const demo = kilnSim.demo('clean', { fast: true });
    expect(demo.usb.vendorId).toBe(0x2207);
    expect(demo.known).toBe(true);
    expect(kilnSim.panes?.some((p) => p.id === 'camera')).toBe(false);
  });
});
