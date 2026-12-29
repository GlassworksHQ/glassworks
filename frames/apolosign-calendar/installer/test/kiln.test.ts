import { describe, expect, it } from 'vitest';
import { FakeAndroid, fakeGenericApk, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';
import {
  PREV_OVERLAY_KEY,
  PREV_SCREENSAVER_KEY,
  VENDOR_SCREENSAVER_PKG,
  credits,
  identifyApolosign,
  installApolosign,
  parseOverlayMode,
  planApolosign,
  undoApolosign,
  type OverlayMode,
} from '../src/index';
import { kilnFrame } from '../src/kiln';
import { kilnSim } from '../src/sim';

/** FakeAndroid extended with secure settings and com.elclcd.screensaver appops tracking. */
class FakeApolosign extends FakeAndroid {
  secure = new Map<string, string>([['screensaver_enabled', '1']]);
  screensaverOverlay: OverlayMode = 'allow';
  /** Raw override for `appops get com.elclcd.screensaver SYSTEM_ALERT_WINDOW` when set. */
  overlayGetOut?: string;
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
      return this.hasVendorScreensaver
        ? { out: 'package:/system/priv-app/ElclcdScreensaver/ElclcdScreensaver.apk\n', code: 0 }
        : { out: '', code: 1 };
    }
    if (cmd === `appops get ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW`) {
      this.cmds.push(cmd);
      if (this.overlayGetOut !== undefined) return { out: this.overlayGetOut, code: 0 };
      return { out: `SYSTEM_ALERT_WINDOW: ${this.screensaverOverlay}\n`, code: 0 };
    }
    if ((m = new RegExp(`^appops set ${VENDOR_SCREENSAVER_PKG.replace(/\./g, '\\.')} SYSTEM_ALERT_WINDOW (allow|default|deny|ignore|foreground)$`).exec(cmd))) {
      this.cmds.push(cmd);
      const mode = m.at(1);
      if (mode !== undefined) this.screensaverOverlay = mode as OverlayMode;
      return { out: '', code: 0 };
    }
    return super.run(cmd);
  }
}

describe('parseOverlayMode (AOSP Android 15/16 AppOpsService output)', () => {
  it.each<[string, OverlayMode | undefined]>([
    ['No operations.\n', 'default'],
    ['No operations.\nDefault mode: default\n', 'default'],
    ['No operations.\nDefault mode: ignore\n', 'ignore'],
    ['No operations.\nDefault mode: allow\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: allow\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: default\n', 'default'],
    ['SYSTEM_ALERT_WINDOW: deny\n', 'deny'],
    ['SYSTEM_ALERT_WINDOW: ignore\n', 'ignore'],
    ['SYSTEM_ALERT_WINDOW: foreground\n', 'foreground'],
    ['SYSTEM_ALERT_WINDOW: allow; time=+2m10s ago; duration=+50ms\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: allow; time=+5s ago (running)\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: allow (allowed)\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: deny; rejectTime=+3s ago\n', 'deny'],
    ['Uid mode: SYSTEM_ALERT_WINDOW: allow\n', undefined],
    ['Uid mode: SYSTEM_ALERT_WINDOW: allow\nSYSTEM_ALERT_WINDOW: default\n', undefined],
    ['SYSTEM_ALERT_WINDOW: mode=9\n', undefined],
    ['No operations.\nDefault mode: mystery\n', undefined],
    ['No operations.\nExtra line\n', undefined],
    ['SYSTEM_ALERT_WINDOW: allow; unexpected text\n', undefined],
    ['Error: No UID for com.elclcd.screensaver in user 0\n', undefined],
    ['', undefined],
  ])('parses %j as %s', (raw, expected) => {
    expect(parseOverlayMode(raw)).toBe(expected);
  });
});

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
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');
    expect(tablet.screensaverOverlay).toBe('deny');

    // Re-running install preserves the original pre-Glassworks values ('1' and 'allow').
    await installApolosign(tablet, { apk, handoff: false });
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet.screensaverOverlay).toBe('deny');

    const { removed, left } = await undoApolosign(tablet);
    expect(removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
    expect(left).toBeUndefined();
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    expect(tablet.screensaverOverlay).toBe('allow');
  });

  it.each<OverlayMode>(['allow', 'default', 'deny', 'ignore', 'foreground'])('restores overlay mode %s back after Undo', async (initial) => {
    const tablet = new FakeApolosign();
    tablet.screensaverOverlay = initial;
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.screensaverOverlay).toBe('deny');
    const res = await undoApolosign(tablet);
    expect(tablet.screensaverOverlay).toBe(initial);
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    if (initial === 'deny') {
      // deny with no saved record cannot be distinguished from an old pre-fix install, so Undo reports it honestly.
      expect(res.left).toEqual([{ what: 'screensaver-overlay', why: 'unknown' }]);
    } else {
      expect(res.left).toBeUndefined();
    }
  });

  it('handles Android 15/16 "No operations.\\nDefault mode: default" and metadata lines on appops get', async () => {
    const tablet = new FakeApolosign();
    const orig = tablet.run.bind(tablet);
    let touched = false;
    tablet.run = async (cmd) => {
      if (cmd === `appops get ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW`) {
        tablet.cmds.push(cmd);
        return {
          out: touched
            ? `SYSTEM_ALERT_WINDOW: ${tablet.screensaverOverlay}; time=+12s ago\n`
            : 'No operations.\nDefault mode: default\n',
          code: 0,
        };
      }
      if (cmd.startsWith(`appops set ${VENDOR_SCREENSAVER_PKG} `)) touched = true;
      return orig(cmd);
    };
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('default');
    expect(tablet.screensaverOverlay).toBe('deny');
    const res = await undoApolosign(tablet);
    expect(res.left).toBeUndefined();
    expect(tablet.screensaverOverlay).toBe('default');
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
  });

  it('restores an unset screensaver_enabled setting back to unset after Undo', async () => {
    const tablet = new FakeApolosign();
    tablet.secure.clear();
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('unset');
    const res = await undoApolosign(tablet);
    expect(res.left).toBeUndefined();
    expect(tablet.secure.has('screensaver_enabled')).toBe(false);
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
  });

  it('changes nothing when saving the previous value is refused, while still allowing the other setting', async () => {
    const tablet = new FakeApolosign();
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => cmd.startsWith(`settings put secure ${PREV_SCREENSAVER_KEY} `)
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.screensaverOverlay).toBe('deny');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');

    const tablet2 = new FakeApolosign();
    const orig2 = tablet2.run.bind(tablet2);
    tablet2.run = async (cmd) => cmd.startsWith(`settings put secure ${PREV_OVERLAY_KEY} `)
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig2(cmd);
    await installApolosign(tablet2, { apk: fakeGenericApk(), handoff: false });
    expect(tablet2.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet2.screensaverOverlay).toBe('allow');
  });

  it('changes nothing when saving exits 0 but reads back differently', async () => {
    const tablet = new FakeApolosign();
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => cmd.startsWith('settings put secure glassworks_prev_')
      ? { out: '', code: 0 } // silently drops the write
      : orig(cmd);
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.screensaverOverlay).toBe('allow');
  });

  it.each([
    'Uid mode: SYSTEM_ALERT_WINDOW: allow\n',
    'Uid mode: SYSTEM_ALERT_WINDOW: allow\nSYSTEM_ALERT_WINDOW: default\n',
    'SYSTEM_ALERT_WINDOW: mode=9\n',
    'No operations.\nDefault mode: mystery\n',
    'Error: No UID for com.elclcd.screensaver\n',
  ])('leaves overlay untouched on unrecognized appops output: %j', async (raw) => {
    const tablet = new FakeApolosign();
    tablet.overlayGetOut = raw;
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.screensaverOverlay).toBe('allow');
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');

    // Undo restores screensaver_enabled cleanly and does not warn about the untouched overlay.
    const res = await undoApolosign(tablet);
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(res.left).toBeUndefined();
  });

  it('keeps saved values when restore is refused, reports unconfirmed, and finishes on retry', async () => {
    const tablet = new FakeApolosign();
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => (cmd.startsWith('settings put secure screensaver_enabled ') || cmd.startsWith(`appops set ${VENDOR_SCREENSAVER_PKG} `))
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);
    const logs: string[] = [];
    const first = await undoApolosign(tablet, { onStep: (s, d) => { logs.push(`${s} ${d ?? ''}`); } });
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');
    expect(first.left).toEqual([
      { what: 'screensaver', why: 'unconfirmed' },
      { what: 'screensaver-overlay', why: 'unconfirmed' },
    ]);
    expect(logs.join('\n')).not.toMatch(/Restoring system screensaver|Restoring Apolosign screensaver overlay/);

    // Once commands work again, running Undo again finishes restoring both and deletes saved keys.
    tablet.run = orig;
    const second = await undoApolosign(tablet);
    expect(second.left).toBeUndefined();
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.screensaverOverlay).toBe('allow');
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
  });

  it('keeps saved values when restore exits 0 but read-back is not confirmed', async () => {
    const tablet = new FakeApolosign();
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => (cmd.startsWith('settings put secure screensaver_enabled ') || cmd.startsWith(`appops set ${VENDOR_SCREENSAVER_PKG} `))
      ? { out: '', code: 0 } // silently ignores the restore
      : orig(cmd);
    const logs: string[] = [];
    const res = await undoApolosign(tablet, { onStep: (s, d) => { logs.push(`${s} ${d ?? ''}`); } });
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');
    expect(res.left).toEqual([
      { what: 'screensaver', why: 'unconfirmed' },
      { what: 'screensaver-overlay', why: 'unconfirmed' },
    ]);
    expect(logs.join('\n')).not.toMatch(/Restoring system screensaver|Restoring Apolosign screensaver overlay/);
  });

  it('updates the saved value when the owner changes a setting before a second install', async () => {
    const tablet = new FakeApolosign();
    tablet.secure.clear(); // starts unset
    tablet.screensaverOverlay = 'allow';
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('unset');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');

    // Owner changes both settings while Glassworks is installed.
    tablet.secure.set('screensaver_enabled', '1');
    tablet.screensaverOverlay = 'foreground';

    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('foreground');

    const res = await undoApolosign(tablet);
    expect(res.left).toBeUndefined();
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.screensaverOverlay).toBe('foreground');
  });

  it('handles leftover saved values after delete is refused during Undo', async () => {
    const tablet = new FakeApolosign();
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => cmd.startsWith('settings delete secure glassworks_prev_')
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);
    const undone = await undoApolosign(tablet);
    // Settings WERE restored, even though deleting the backup keys was refused.
    expect(undone.left).toBeUndefined();
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.screensaverOverlay).toBe('allow');
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');

    // Owner changes both settings, then installs again (with delete/put working).
    tablet.run = orig;
    tablet.secure.delete('screensaver_enabled');
    tablet.screensaverOverlay = 'ignore';
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('unset');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('ignore');
    const undone2 = await undoApolosign(tablet);
    expect(undone2.left).toBeUndefined();
    expect(tablet.secure.has('screensaver_enabled')).toBe(false);
    expect(tablet.screensaverOverlay).toBe('ignore');
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
  });

  it('leaves overlay alone on Undo for an old install (no overlay record), and does not save deny on new install over it', async () => {
    // 1. Old install from before this fix: saved screensaver_enabled, denied overlay without saving it.
    const old1 = new FakeApolosign({ installed: 700 });
    old1.secure.set('screensaver_enabled', '0');
    old1.secure.set(PREV_SCREENSAVER_KEY, '1');
    old1.screensaverOverlay = 'deny';

    const undone = await undoApolosign(old1);
    expect(old1.secure.get('screensaver_enabled')).toBe('1');
    expect(old1.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(old1.screensaverOverlay).toBe('deny'); // NOT reset to 'default'
    expect(undone.left).toEqual([{ what: 'screensaver-overlay', why: 'unknown' }]);

    // New install after that Undo (while overlay is still 'deny') must not save 'deny' as the owner's.
    await installApolosign(old1, { apk: fakeGenericApk(), handoff: false });
    expect(old1.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    expect(old1.screensaverOverlay).toBe('deny');
    const undone2 = await undoApolosign(old1);
    expect(old1.screensaverOverlay).toBe('deny');
    expect(undone2.left).toEqual([{ what: 'screensaver-overlay', why: 'unknown' }]);

    // 2. New install directly over an old install (without Undo in between) also never saves 'deny'.
    const old2 = new FakeApolosign({ installed: 700 });
    old2.secure.set('screensaver_enabled', '0');
    old2.secure.set(PREV_SCREENSAVER_KEY, '1');
    old2.screensaverOverlay = 'deny';
    await installApolosign(old2, { apk: fakeGenericApk(), handoff: false });
    expect(old2.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(old2.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    const undone3 = await undoApolosign(old2);
    expect(old2.secure.get('screensaver_enabled')).toBe('1');
    expect(old2.screensaverOverlay).toBe('deny');
    expect(undone3.left).toEqual([{ what: 'screensaver-overlay', why: 'unknown' }]);
  });

  it('finishes restoring settings on a second Undo after connection loss right after pm uninstall', async () => {
    const tablet = new FakeApolosign();
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });

    // Connection drops immediately after pm uninstall (inside undoGeneric before it checks legacy app).
    const orig = tablet.run.bind(tablet);
    let lost = false;
    tablet.run = async (cmd) => {
      if (lost) throw new Error('USB device disconnected');
      const res = await orig(cmd);
      if (cmd.startsWith('pm uninstall ')) lost = true;
      return res;
    };
    await expect(undoApolosign(tablet)).rejects.toThrow('USB device disconnected');
    expect(tablet.installed).toBeUndefined();
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet.screensaverOverlay).toBe('deny');
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');

    // Connection returns; Undo runs again with Glassworks already removed and finishes restoring both settings.
    tablet.run = orig;
    const second = await undoApolosign(tablet);
    expect(second.removed).toEqual([]);
    expect(second.left).toBeUndefined();
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.screensaverOverlay).toBe('allow');
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
  });

  it('finishes restoring settings on a second Undo after connection loss during restore', async () => {
    const tablet = new FakeApolosign();
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });

    // Connection drops right when restore starts (after undoGeneric finished).
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => {
      if (cmd.startsWith('settings ') || cmd.includes(VENDOR_SCREENSAVER_PKG)) {
        throw new Error('USB device disconnected');
      }
      return orig(cmd);
    };
    const first = await undoApolosign(tablet);
    expect(first.removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
    expect(first.left).toEqual([
      { what: 'screensaver', why: 'unconfirmed' },
      { what: 'screensaver-overlay', why: 'unconfirmed' },
    ]);
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');

    // Reconnect and run Undo again: Glassworks is already gone, and both settings finish restoring.
    tablet.run = orig;
    const second = await undoApolosign(tablet);
    expect(second.removed).toEqual([]);
    expect(second.left).toBeUndefined();
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.screensaverOverlay).toBe('allow');
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
  });

  it('completes install and undo cleanly when vendor screensaver is absent or refuses commands', async () => {
    const absent = new FakeApolosign();
    absent.hasVendorScreensaver = false;
    await installApolosign(absent, { apk: fakeGenericApk(), handoff: false });
    expect(absent.cmds.some((c) => c.startsWith(`appops set ${VENDOR_SCREENSAVER_PKG}`))).toBe(false);
    const undoneAbsent = await undoApolosign(absent);
    expect(undoneAbsent.left).toBeUndefined();

    const refused = new FakeApolosign();
    refused.failScreensaverCommands = true;
    const installed = await installApolosign(refused, { apk: fakeGenericApk(), handoff: false });
    expect(installed.home.state).toBe('set');
    const { removed } = await undoApolosign(refused);
    expect(removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
  });

  it('builds simulated Apolosign calendars for Kiln demos including undo-done and undo-done-left', async () => {
    const demo = kilnSim.demo('clean', { fast: true });
    expect(demo.usb.vendorId).toBe(0x2207);
    expect(demo.known).toBe(true);
    expect(kilnSim.panes?.some((p) => p.id === 'camera')).toBe(false);

    const cleanUndo = await undoApolosign(kilnSim.demo('undo-done', { fast: true }).device);
    expect(cleanUndo.removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
    expect(cleanUndo.left).toBeUndefined();

    const leftUndo = await undoApolosign(kilnSim.demo('undo-done-left', { fast: true }).device);
    expect(leftUndo.removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
    expect(leftUndo.left).toEqual([{ what: 'screensaver-overlay', why: 'unknown' }]);
  });
});
