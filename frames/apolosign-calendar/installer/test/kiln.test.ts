import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { withNewer } from '@glassworks/app-adb/fakes';
import { isRead } from '@glassworks/generic-android-installer';
import { loseEach, FakeAndroid, fakeGenericApk, type Cut, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';
import {
  PREV_OVERLAY_KEY,
  PREV_SCREENSAVER_KEY,
  VENDOR_SCREENSAVER_PKG,
  credits,
  identifyApolosign,
  installApolosign,
  parseOverlayMode,
  planApolosign,
  undoApolosign as realUndo,
  type OverlayMode,
} from '../src/index';
import { kilnFrame } from '../src/kiln';
import { kilnSim } from '../src/sim';

/** Every Undo here: a setting it left, couldn't tell or couldn't confirm is never named as put back. */
const undoApolosign: typeof realUndo = async (...args) => {
  const r = await realUndo(...args);
  for (const x of r.left ?? []) expect(r.restored ?? []).not.toContain(x.what);
  return r;
};

/** What Android's linker writes into any command's output on some builds. */
const NOISE = 'WARNING: linker: libexample.so has text relocations. This is wasting memory and prevents security hardening. Please fix.\n';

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
    if ((m = /^appops set (\S+) SYSTEM_ALERT_WINDOW (allow|default|deny|ignore|foreground)$/.exec(cmd)) && m.at(1) === VENDOR_SCREENSAVER_PKG) {
      this.cmds.push(cmd);
      const mode = m.at(2);
      if (mode !== undefined) this.screensaverOverlay = mode as OverlayMode;
      return { out: '', code: 0 };
    }
    return super.run(cmd);
  }
}

const wroteScreensaver = (cmds: readonly string[]) =>
  cmds.some((c) => c.startsWith('settings put secure screensaver_enabled ') || c === 'settings delete secure screensaver_enabled');
const wroteOverlay = (cmds: readonly string[]) =>
  cmds.some((c) => c.startsWith(`appops set ${VENDOR_SCREENSAVER_PKG} `));
const deletedKey = (cmds: readonly string[], key: string) =>
  cmds.includes(`settings delete secure ${key}`);

describe('parseOverlayMode (AOSP Android 15/16 AppOpsService output)', () => {
  it.each<[string, OverlayMode | undefined]>([
    ['No operations.\nDefault mode: default\n', 'default'],
    ['No operations.\nDefault mode: ignore\n', 'ignore'],
    [`${NOISE}No operations.\n${NOISE}Default mode: ignore\n`, 'ignore'],
    [`SYSTEM_ALERT_WINDOW: deny; rejectTime=+3s ago\n${NOISE}`, 'deny'],
    [NOISE, undefined],
    ['WARNING: something else\nSYSTEM_ALERT_WINDOW: deny\n', undefined],
    ['No operations.\nDefault mode: allow\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: allow\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: default\n', 'default'],
    ['SYSTEM_ALERT_WINDOW: deny\n', 'deny'],
    ['SYSTEM_ALERT_WINDOW: ignore\n', 'ignore'],
    ['SYSTEM_ALERT_WINDOW: foreground\n', 'foreground'],
    ['SYSTEM_ALERT_WINDOW: allow; time=+2m10s ago; duration=+50ms\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: allow; time=+5s ago (running)\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: allow (running)\n', 'allow'],
    ['SYSTEM_ALERT_WINDOW: deny; rejectTime=+3s ago\n', 'deny'],
    ['No operations.\n', undefined],
    ['SYSTEM_ALERT_WINDOW: allow (allowed)\n', undefined],
    ['SYSTEM_ALERT_WINDOW: allow (running) extra\n', undefined],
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

  it.each<Exclude<OverlayMode, 'deny'>>(['allow', 'default', 'ignore', 'foreground'])('restores overlay mode %s back after Undo', async (initial) => {
    const tablet = new FakeApolosign();
    tablet.screensaverOverlay = initial;
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.screensaverOverlay).toBe('deny');
    const res = await undoApolosign(tablet);
    expect(tablet.screensaverOverlay).toBe(initial);
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    expect(res.left).toBeUndefined();
  });

  it('reports the remaining Play app alongside a screensaver setting', async () => {
    const tablet = new FakeApolosign({ play: true });
    tablet.screensaverOverlay = 'deny';
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect((await undoApolosign(tablet)).left).toEqual([
      { what: 'google-play', why: 'manual' },
      { what: 'screensaver-overlay', why: 'unknown' },
    ]);
  });

  it('leaves overlay mode deny untouched on install and reports unknown on Undo', async () => {
    const tablet = new FakeApolosign();
    tablet.screensaverOverlay = 'deny';
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.screensaverOverlay).toBe('deny');
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    expect(wroteOverlay(tablet.cmds)).toBe(false);

    tablet.cmds.length = 0;
    const res = await undoApolosign(tablet);
    expect(tablet.screensaverOverlay).toBe('deny');
    expect(wroteOverlay(tablet.cmds)).toBe(false);
    expect(res.left).toEqual([{ what: 'screensaver-overlay', why: 'unknown' }]);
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
    expect(wroteScreensaver(tablet.cmds)).toBe(false);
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
    expect(wroteOverlay(tablet2.cmds)).toBe(false);
  });

  it('changes nothing on install when reading the saved key fails, saved value is unrecognized while off, or current screensaver is an error or unrecognized', async () => {
    // 1. Saved key fails to read -> neither setting changed.
    const t1 = new FakeApolosign();
    const orig1 = t1.run.bind(t1);
    t1.run = async (cmd) => cmd.startsWith('settings get secure glassworks_prev_')
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig1(cmd);
    await installApolosign(t1, { apk: fakeGenericApk(), handoff: false });
    expect(t1.secure.get('screensaver_enabled')).toBe('1');
    expect(t1.screensaverOverlay).toBe('allow');
    expect(wroteScreensaver(t1.cmds)).toBe(false);
    expect(wroteOverlay(t1.cmds)).toBe(false);

    // 2. Saved value unrecognized ('garbage') while setting is already off -> untouched.
    const t2 = new FakeApolosign();
    t2.secure.set('screensaver_enabled', '0');
    t2.secure.set(PREV_SCREENSAVER_KEY, 'garbage');
    t2.screensaverOverlay = 'deny';
    t2.secure.set(PREV_OVERLAY_KEY, 'garbage');
    await installApolosign(t2, { apk: fakeGenericApk(), handoff: false });
    expect(t2.secure.get(PREV_SCREENSAVER_KEY)).toBe('garbage');
    expect(t2.secure.get(PREV_OVERLAY_KEY)).toBe('garbage');
    expect(wroteScreensaver(t2.cmds)).toBe(false);
    expect(wroteOverlay(t2.cmds)).toBe(false);

    // 3. Saved value unrecognized ('garbage') while setting is not off -> overwritten with verified current, then turned off.
    const t3 = new FakeApolosign();
    t3.secure.set(PREV_SCREENSAVER_KEY, 'garbage');
    t3.secure.set(PREV_OVERLAY_KEY, 'garbage');
    await installApolosign(t3, { apk: fakeGenericApk(), handoff: false });
    expect(t3.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(t3.secure.get('screensaver_enabled')).toBe('0');
    expect(t3.secure.get(PREV_OVERLAY_KEY)).toBe('allow');
    expect(t3.screensaverOverlay).toBe('deny');

    // 4. Current screensaver_enabled returns error -> screensaver untouched, overlay still works.
    const t4 = new FakeApolosign();
    const orig4 = t4.run.bind(t4);
    t4.run = async (cmd) => cmd === 'settings get secure screensaver_enabled'
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig4(cmd);
    await installApolosign(t4, { apk: fakeGenericApk(), handoff: false });
    expect(t4.secure.get('screensaver_enabled')).toBe('1');
    expect(t4.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(wroteScreensaver(t4.cmds)).toBe(false);
    expect(t4.screensaverOverlay).toBe('deny');

    // 5. Current screensaver_enabled returns unrecognized '2' -> screensaver untouched, overlay still works.
    const t5 = new FakeApolosign();
    t5.secure.set('screensaver_enabled', '2');
    await installApolosign(t5, { apk: fakeGenericApk(), handoff: false });
    expect(t5.secure.get('screensaver_enabled')).toBe('2');
    expect(t5.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(wroteScreensaver(t5.cmds)).toBe(false);
    expect(t5.screensaverOverlay).toBe('deny');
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
    expect(wroteScreensaver(tablet.cmds)).toBe(false);
    expect(wroteOverlay(tablet.cmds)).toBe(false);
  });

  it.each([
    'No operations.\n',
    'SYSTEM_ALERT_WINDOW: allow (allowed)\n',
    'Uid mode: SYSTEM_ALERT_WINDOW: allow\n',
    'Uid mode: SYSTEM_ALERT_WINDOW: allow\nSYSTEM_ALERT_WINDOW: default\n',
    'SYSTEM_ALERT_WINDOW: mode=9\n',
    'No operations.\nDefault mode: mystery\n',
    'Error: No UID for com.elclcd.screensaver\n',
  ])('leaves overlay untouched on unrecognized appops output during install and reports unknown on Undo: %j', async (raw) => {
    const tablet = new FakeApolosign();
    tablet.overlayGetOut = raw;
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.screensaverOverlay).toBe('allow');
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    expect(wroteOverlay(tablet.cmds)).toBe(false);
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');

    // Undo restores screensaver_enabled cleanly; for unrecognized overlay with nothing saved, Undo changes nothing and reports unknown.
    tablet.cmds.length = 0;
    const res = await undoApolosign(tablet);
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(wroteOverlay(tablet.cmds)).toBe(false);
    expect(res.left).toEqual([{ what: 'screensaver-overlay', why: 'unknown' }]);
  });

  describe('Undo rule table (writes only when current is our "off" and saved is valid)', () => {
    it('saved valid + current not our "off" (owner newer choice): leaves current untouched, removes copy, no note', async () => {
      // Overlay: saved default, owner changed to allow. Screensaver: saved unset, owner changed to 1.
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set(PREV_SCREENSAVER_KEY, 'unset');
      tablet.secure.set('screensaver_enabled', '1');
      tablet.secure.set(PREV_OVERLAY_KEY, 'default');
      tablet.screensaverOverlay = 'allow';

      const res = await undoApolosign(tablet);
      expect(res.left).toBeUndefined();
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
      expect(tablet.secure.get('screensaver_enabled')).toBe('1');
      expect(tablet.screensaverOverlay).toBe('allow');
      expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
      expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    });

    it('saved valid + current already equals saved: does not write setting, removes copy, no note', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set(PREV_SCREENSAVER_KEY, '1');
      tablet.secure.set('screensaver_enabled', '1');
      tablet.secure.set(PREV_OVERLAY_KEY, 'allow');
      tablet.screensaverOverlay = 'allow';

      const res = await undoApolosign(tablet);
      expect(res.left).toBeUndefined();
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
      expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
      expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    });

    it('saved valid and already our "off" + current is our "off": does not write setting, removes copy, no note', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set(PREV_SCREENSAVER_KEY, '0');
      tablet.secure.set('screensaver_enabled', '0');
      tablet.secure.set(PREV_OVERLAY_KEY, 'deny');
      tablet.screensaverOverlay = 'deny';

      const res = await undoApolosign(tablet);
      expect(res.left).toBeUndefined();
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
      expect(tablet.secure.get('screensaver_enabled')).toBe('0');
      expect(tablet.screensaverOverlay).toBe('deny');
      expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
      expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    });

    it('saved valid + current not understood (Uid mode / mode=9 / 2): changes nothing, keeps copy, unconfirmed', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set(PREV_SCREENSAVER_KEY, '1');
      tablet.secure.set('screensaver_enabled', '2');
      tablet.secure.set(PREV_OVERLAY_KEY, 'allow');
      tablet.overlayGetOut = 'Uid mode: SYSTEM_ALERT_WINDOW: allow\n';

      const res = await undoApolosign(tablet);
      expect(res.left).toEqual([
        { what: 'screensaver', why: 'unconfirmed' },
        { what: 'screensaver-overlay', why: 'unconfirmed' },
      ]);
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
      expect(deletedKey(tablet.cmds, PREV_SCREENSAVER_KEY)).toBe(false);
      expect(deletedKey(tablet.cmds, PREV_OVERLAY_KEY)).toBe(false);
      expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
      expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');

      // Also mode=9 for overlay.
      const tablet2 = new FakeApolosign({ installed: 700 });
      tablet2.secure.set(PREV_SCREENSAVER_KEY, '1');
      tablet2.secure.set('screensaver_enabled', '0');
      tablet2.secure.set(PREV_OVERLAY_KEY, 'allow');
      tablet2.overlayGetOut = 'SYSTEM_ALERT_WINDOW: mode=9\n';
      const res2 = await undoApolosign(tablet2);
      expect(res2.left).toEqual([{ what: 'screensaver-overlay', why: 'unconfirmed' }]);
      expect(wroteOverlay(tablet2.cmds)).toBe(false);
      expect(tablet2.secure.get(PREV_OVERLAY_KEY)).toBe('allow');
    });

    it('saved valid + current read error: changes nothing, keeps copy, unconfirmed', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set(PREV_SCREENSAVER_KEY, '1');
      tablet.secure.set('screensaver_enabled', '0');
      tablet.secure.set(PREV_OVERLAY_KEY, 'allow');
      tablet.screensaverOverlay = 'deny';
      const orig = tablet.run.bind(tablet);
      tablet.run = async (cmd) => (cmd === 'settings get secure screensaver_enabled' || cmd === `appops get ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW`)
        ? { out: 'SecurityException: denied\n', code: 255 }
        : orig(cmd);

      const res = await undoApolosign(tablet);
      expect(res.left).toEqual([
        { what: 'screensaver', why: 'unconfirmed' },
        { what: 'screensaver-overlay', why: 'unconfirmed' },
      ]);
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
      expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
      expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');
    });

    it('saved not recognized (2 / garbage) + current our "off": changes nothing, keeps copy, unknown', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set(PREV_SCREENSAVER_KEY, '2');
      tablet.secure.set('screensaver_enabled', '0');
      tablet.secure.set(PREV_OVERLAY_KEY, 'garbage');
      tablet.screensaverOverlay = 'deny';

      const res = await undoApolosign(tablet);
      expect(res.left).toEqual([
        { what: 'screensaver', why: 'unknown' },
        { what: 'screensaver-overlay', why: 'unknown' },
      ]);
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
      expect(deletedKey(tablet.cmds, PREV_SCREENSAVER_KEY)).toBe(false);
      expect(deletedKey(tablet.cmds, PREV_OVERLAY_KEY)).toBe(false);
    });

    it('saved not recognized + current not our "off": changes nothing, no note', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set(PREV_SCREENSAVER_KEY, '2');
      tablet.secure.set('screensaver_enabled', '1');
      tablet.secure.set(PREV_OVERLAY_KEY, 'garbage');
      tablet.screensaverOverlay = 'allow';

      const res = await undoApolosign(tablet);
      expect(res.left).toBeUndefined();
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
      expect(deletedKey(tablet.cmds, PREV_SCREENSAVER_KEY)).toBe(false);
      expect(deletedKey(tablet.cmds, PREV_OVERLAY_KEY)).toBe(false);
    });

    it('saved not recognized + current read error: changes nothing, unconfirmed', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set(PREV_SCREENSAVER_KEY, 'garbage');
      tablet.secure.set(PREV_OVERLAY_KEY, 'garbage');
      const orig = tablet.run.bind(tablet);
      tablet.run = async (cmd) => (cmd === 'settings get secure screensaver_enabled' || cmd === `appops get ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW`)
        ? { out: 'SecurityException: denied\n', code: 255 }
        : orig(cmd);

      const res = await undoApolosign(tablet);
      expect(res.left).toEqual([
        { what: 'screensaver', why: 'unconfirmed' },
        { what: 'screensaver-overlay', why: 'unconfirmed' },
      ]);
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
    });

    it('saved not recognized + current not understood: changes nothing, unknown', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set(PREV_SCREENSAVER_KEY, 'garbage');
      tablet.secure.set('screensaver_enabled', '2');
      tablet.secure.set(PREV_OVERLAY_KEY, 'garbage');
      tablet.overlayGetOut = 'Uid mode: SYSTEM_ALERT_WINDOW: allow\n';

      const res = await undoApolosign(tablet);
      expect(res.left).toEqual([
        { what: 'screensaver', why: 'unknown' },
        { what: 'screensaver-overlay', why: 'unknown' },
      ]);
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
    });

    it('saved none + current our "off" (0 / deny): changes nothing, unknown', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set('screensaver_enabled', '0');
      tablet.screensaverOverlay = 'deny';

      const res = await undoApolosign(tablet);
      expect(res.left).toEqual([
        { what: 'screensaver', why: 'unknown' },
        { what: 'screensaver-overlay', why: 'unknown' },
      ]);
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
    });

    it('saved none + current not our "off": changes nothing, no note', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set('screensaver_enabled', '1');
      tablet.screensaverOverlay = 'allow';

      const res = await undoApolosign(tablet);
      expect(res.left).toBeUndefined();
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
    });

    it('saved none + current read error: changes nothing, unconfirmed', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      const orig = tablet.run.bind(tablet);
      tablet.run = async (cmd) => (cmd === 'settings get secure screensaver_enabled' || cmd === `appops get ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW`)
        ? { out: 'SecurityException: denied\n', code: 255 }
        : orig(cmd);

      const res = await undoApolosign(tablet);
      expect(res.left).toEqual([
        { what: 'screensaver', why: 'unconfirmed' },
        { what: 'screensaver-overlay', why: 'unconfirmed' },
      ]);
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
    });

    it('saved none + current not understood (2 / Uid mode): changes nothing, unknown', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set('screensaver_enabled', '2');
      tablet.overlayGetOut = 'Uid mode: SYSTEM_ALERT_WINDOW: allow\n';

      const res = await undoApolosign(tablet);
      expect(res.left).toEqual([
        { what: 'screensaver', why: 'unknown' },
        { what: 'screensaver-overlay', why: 'unknown' },
      ]);
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
    });

    it('saved key itself fails to read: changes nothing, unconfirmed', async () => {
      const tablet = new FakeApolosign({ installed: 700 });
      tablet.secure.set('screensaver_enabled', '0');
      tablet.screensaverOverlay = 'deny';
      const orig = tablet.run.bind(tablet);
      tablet.run = async (cmd) => cmd.startsWith('settings get secure glassworks_prev_')
        ? { out: 'SecurityException: denied\n', code: 255 }
        : orig(cmd);

      const res = await undoApolosign(tablet);
      expect(res.left).toEqual([
        { what: 'screensaver', why: 'unconfirmed' },
        { what: 'screensaver-overlay', why: 'unconfirmed' },
      ]);
      expect(wroteScreensaver(tablet.cmds)).toBe(false);
      expect(wroteOverlay(tablet.cmds)).toBe(false);
      expect(deletedKey(tablet.cmds, PREV_SCREENSAVER_KEY)).toBe(false);
      expect(deletedKey(tablet.cmds, PREV_OVERLAY_KEY)).toBe(false);
    });
  });

  it('removes a saved overlay copy quietly when the vendor screensaver app is gone, and reports unconfirmed on pm path error', async () => {
    // App uninstalled after install -> saved overlay copy is removed, no note, second Undo is also quiet.
    const gone = new FakeApolosign({ installed: 700 });
    gone.hasVendorScreensaver = false;
    gone.secure.set('screensaver_enabled', '0');
    gone.secure.set(PREV_SCREENSAVER_KEY, '1');
    gone.secure.set(PREV_OVERLAY_KEY, 'allow');

    const first = await undoApolosign(gone);
    expect(first.left).toBeUndefined();
    expect(gone.secure.get('screensaver_enabled')).toBe('1');
    expect(gone.secure.has(PREV_OVERLAY_KEY)).toBe(false);
    expect(wroteOverlay(gone.cmds)).toBe(false);

    gone.cmds.length = 0;
    const second = await undoApolosign(gone);
    expect(second.left).toBeUndefined();
    expect(wroteOverlay(gone.cmds)).toBe(false);
    expect(deletedKey(gone.cmds, PREV_OVERLAY_KEY)).toBe(false);

    // pm path errors -> unconfirmed, saved overlay copy kept.
    const pmErr = new FakeApolosign({ installed: 700 });
    pmErr.secure.set('screensaver_enabled', '0');
    pmErr.secure.set(PREV_SCREENSAVER_KEY, '1');
    pmErr.secure.set(PREV_OVERLAY_KEY, 'allow');
    const orig = pmErr.run.bind(pmErr);
    pmErr.run = async (cmd) => cmd === `pm path ${VENDOR_SCREENSAVER_PKG}`
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);

    const res = await undoApolosign(pmErr);
    expect(res.left).toEqual([{ what: 'screensaver-overlay', why: 'unconfirmed' }]);
    expect(pmErr.secure.get('screensaver_enabled')).toBe('1');
    expect(pmErr.secure.get(PREV_OVERLAY_KEY)).toBe('allow');
    expect(wroteOverlay(pmErr.cmds)).toBe(false);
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
    expect(wroteOverlay(old1.cmds)).toBe(false);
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

  it.each<[string, (out: string) => string]>([
    ['before', (out) => NOISE + out],
    ['after', (out) => out + NOISE],
    ['around, with CRLF', (out) => (NOISE + out + NOISE).replace(/\n/g, '\r\n')],
  ])('adb\'s linker warnings %s every answer: saves, turns off and restores the same', async (_, around) => {
    const tablet = new FakeApolosign();
    const plain = tablet.run.bind(tablet);
    tablet.run = async (cmd) => { const r = await plain(cmd); return { ...r, out: around(r.out) }; };
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    expect([tablet.secure.get('screensaver_enabled'), tablet.screensaverOverlay]).toEqual(['0', 'deny']);
    expect([tablet.secure.get(PREV_SCREENSAVER_KEY), tablet.secure.get(PREV_OVERLAY_KEY)]).toEqual(['1', 'allow']);
    expect((await undoApolosign(tablet)).left).toBeUndefined();
    expect([tablet.secure.get('screensaver_enabled'), tablet.screensaverOverlay]).toEqual(['1', 'allow']);
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY) || tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
  });

  it('a connection lost while Kiln looks for the vendor screensaver keeps the saved overlay setting', async () => {
    const tablet = new FakeApolosign();
    await installApolosign(tablet, { apk: fakeGenericApk(), handoff: false });
    const run = tablet.run.bind(tablet);
    // adb's stream ends without an exit code (kiln/packages/adb/src/run.ts)
    tablet.run = async (cmd) => (cmd === `pm path ${VENDOR_SCREENSAVER_PKG}` ? { out: '', code: -1 } : run(cmd));
    expect((await undoApolosign(tablet)).left).toEqual([{ what: 'screensaver-overlay', why: 'unconfirmed' }]);
    expect(tablet.secure.get(PREV_OVERLAY_KEY)).toBe('allow');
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
    expect(second).toEqual({ removed: [], restored: ['screensaver', 'screensaver-overlay'] });
    expect((await undoApolosign(tablet)).restored).toBeUndefined(); // a third time puts nothing back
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
    expect(second).toEqual({ removed: [], restored: ['screensaver', 'screensaver-overlay'] });
    expect((await undoApolosign(tablet)).restored).toBeUndefined(); // a third time puts nothing back
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.screensaverOverlay).toBe('allow');
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_OVERLAY_KEY)).toBe(false);
  });

  it('completes install and undo cleanly when vendor screensaver is absent or refuses commands', async () => {
    const absent = new FakeApolosign();
    absent.hasVendorScreensaver = false;
    await installApolosign(absent, { apk: fakeGenericApk(), handoff: false });
    expect(wroteOverlay(absent.cmds)).toBe(false);
    const undoneAbsent = await undoApolosign(absent);
    expect(undoneAbsent.left).toBeUndefined();

    const refused = new FakeApolosign();
    refused.failScreensaverCommands = true;
    const installed = await installApolosign(refused, { apk: fakeGenericApk(), handoff: false });
    expect(installed.home.state).toBe('set');
    const { removed, left } = await undoApolosign(refused);
    expect(removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
    expect(left).toEqual([
      { what: 'screensaver', why: 'unconfirmed' },
      { what: 'screensaver-overlay', why: 'unconfirmed' },
    ]);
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

describe('answers that get lost', () => {
  /** Nothing rests on these: the background compile is skipped, the Play version isn't known. What follows asks for itself. */
  const ASIDE = ['getprop ro.build.version.sdk', 'pm list packages dev.glassworks.play'];
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });
  const advance = (ms: number) => vi.advanceTimersByTimeAsync(ms);
  const writes = (cmds: string[]) => cmds.filter((c) => !isRead(c));

  it('install: a setting Kiln got no answer about stays, and so does the one after it', async () => {
    const lost = await loseEach(() => new FakeApolosign(), (p) => installApolosign(p, { apk: fakeGenericApk(), handoff: false }), isRead, advance);
    const settings = lost.filter((x) => x.before.includes('dumpsys lock_settings') && !ASIDE.includes(x.cmd));
    expect(settings.length).toBeGreaterThan(5);
    for (const x of settings) { expect(x.error, x.cmd).toBeUndefined(); expect(writes(x.after), x.cmd).toEqual([]); }
  });

  const HOW = [['no answer', undefined], ['a lost connection', new Error('disconnected')], ['a stream that ended', 'ended'], ['a stream that ended before the command ran', 'ended before']] as const;
  /** Every command of [act] cut off or lost, one at a time, each with its log. The changes themselves are never lost without an answer: those wait. */
  const eachCut = async (make: () => FakeAndroid, act: (p: FakeAndroid, onStep: (s: string, d?: string) => void) => Promise<unknown>, cut?: Cut) => {
    const logs: string[][] = [];
    const lost = await loseEach(make, (p) => { const log: string[] = []; logs.push(log); return act(p, (s, d) => log.push(d === undefined ? s : `${s}: ${d}`)); }, (c) => (cut ? !c.startsWith('push ') : isRead(c)), advance, cut);
    return lost.map((x, i) => ({ ...x, log: logs[i + 1]!, text: logs[i + 1]!.join('\n') }));
  };

  it.each(HOW)('install, %s: nothing is sent after it, and only what is still untouched counts as left as it is', async (_, cut) => {
    const lost = await eachCut(() => new FakeApolosign(), (p, onStep) => installApolosign(p, { apk: fakeGenericApk(), handoff: false, onStep }), cut);
    let seen = 0;
    for (const x of lost) {
      if (!x.before.includes('dumpsys lock_settings') || ASIDE.includes(x.cmd) || /compile/.test(x.cmd)) continue;
      expect(x.after, x.cmd).toEqual([]);
      for (const [change, label] of [['settings put secure screensaver_enabled 0', 'system screensaver'], [`appops set ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW deny`, 'Apolosign screensaver overlay']] as const) {
        if (![...x.before, x.cmd].includes(change) || x.log.some((l) => l.startsWith(`Disabling ${label}`))) continue;
        seen++;
        expect(x.text, x.cmd).not.toContain(`Leaving ${label} as it is`);
        expect(x.text, x.cmd).toContain(change === x.cmd ? `Kiln couldn't tell whether ${label} changed` : `Changed ${label}, but the tablet didn't confirm it`);
      }
    }
    expect(seen).toBeGreaterThanOrEqual(2);
  });

  it.each(HOW)('Undo, %s: "kept saved value" only when one was read and not touched', async (_, cut) => {
    // [saved values, the overlay now]: ours, nothing saved, and changed since by its owner
    for (const [saved, overlay] of [[true, 'deny'], [false, 'deny'], [true, 'ignore']] as const) {
      const device = () => {
        const p = new FakeApolosign({ installed: 700 });
        p.secure.set('screensaver_enabled', overlay === 'deny' ? '0' : '1');
        p.screensaverOverlay = overlay;
        if (saved) { p.secure.set(PREV_SCREENSAVER_KEY, '1'); p.secure.set(PREV_OVERLAY_KEY, 'allow'); }
        return p;
      };
      const lost = (await eachCut(device, (p, onStep) => undoApolosign(p, { onStep }), cut)).filter((x) => !x.error && x.before.some((c) => c.startsWith('pm uninstall')) && !x.cmd.includes('play'));
      expect(lost.length).toBeGreaterThan(4);
      for (const x of lost) {
        expect(x.after, x.cmd).toEqual([]);
        const left = JSON.stringify((x.value as { left?: unknown } | undefined)?.left ?? []);
        for (const [label, what, key] of [['system screensaver', 'screensaver', PREV_SCREENSAVER_KEY], ['Apolosign screensaver overlay', 'screensaver-overlay', PREV_OVERLAY_KEY]] as const) {
          const read = x.before.includes(`settings get secure ${key}`), removing = [...x.before, x.cmd].includes(`settings delete secure ${key}`);
          const lines = x.log.filter((l) => l.includes(label)).join('\n');
          if (!read || removing || !saved) expect(lines, `${x.cmd}, ${label}`).not.toMatch(/kept saved/);
          else if (!/^(?:Restoring|Keeping)/.test(lines)) expect(lines, `${x.cmd}, ${label}`).toMatch(/kept saved/);
          if (removing) expect(left, `${x.cmd}, ${label}`).not.toContain(`"${what}"`);
          else if (!read) { expect(lines, `${x.cmd}, ${label}`).toMatch(/^Could not check/); expect(left).toContain(`"${what}"`); }
        }
      }
    }
  });

  it('install: a change whose confirmation got no answer isn\'t "left as it is"', async () => {
    const logs: string[][] = [];
    const lost = await loseEach(() => new FakeApolosign(), (p) => { const log: string[] = []; logs.push(log); return installApolosign(p, { apk: fakeGenericApk(), handoff: false, onStep: (s) => log.push(s) }); }, isRead, advance);
    const after = (change: string) => lost.flatMap((x, i) => (x.before.at(-1) === change ? [logs[i + 1]!] : []));
    for (const [change, label] of [['settings put secure screensaver_enabled 0', 'system screensaver'], [`appops set ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW deny`, 'Apolosign screensaver overlay']] as const) {
      expect(after(change)).toHaveLength(1);
      expect(after(change)[0]).toContain(`Changed ${label}, but the tablet didn't confirm it`);
      expect(after(change)[0]).not.toContain(`Leaving ${label} as it is`);
    }
  });

  it('Undo: the app stays until every answer is there, and afterwards nothing more is changed', async () => {
    const installed = () => {
      const p = new FakeApolosign({ installed: 700 });
      p.secure.set('screensaver_enabled', '0');
      p.secure.set(PREV_SCREENSAVER_KEY, '1');
      p.secure.set(PREV_OVERLAY_KEY, 'allow');
      p.screensaverOverlay = 'deny';
      return p;
    };
    const lost = await loseEach(installed, (p) => undoApolosign(p), isRead, advance);
    for (const x of lost) {
      if (!ASIDE.includes(x.cmd)) expect(writes(x.after), x.cmd).toEqual([]);
      if (!x.before.some((c) => c.startsWith('pm uninstall'))) expect(x.error?.message, x.cmd).toMatch(x.before.includes('dumpsys package dev.glassworks.generic_android') ? /^Check the cable, then run Undo again\..*still installed/ : /^Check the cable, then run Undo again\..*Nothing was removed this time/);
      // the last setting is back, and only removing its saved copy got no answer
      else if (!x.after.length && x.before.at(-1) === `settings delete secure ${PREV_OVERLAY_KEY}`) expect(x.value, x.cmd).toMatchObject({ restored: ['screensaver', 'screensaver-overlay'] });
      else expect(x.error?.message ?? JSON.stringify(x.value), x.cmd).toMatch(/run Undo again to finish|unconfirmed|unknown/);
    }
  });
});

it.each([undefined, 'off'] as const)('a newer Glassworks stays on the calendar, with the vendor\'s screensaver off (it was: %s)', async (state) => {
  const p = withNewer(new FakeApolosign({ installed: 700 }), 'dev.glassworks.generic_android', { version: '1.4.0', state });
  expect(await installApolosign(p, { apk: fakeGenericApk(), handoff: false })).toMatchObject({ keptNewer: '1.4.0', updated: false, home: { state: 'set' } });
  expect(p.secure.get('screensaver_enabled')).toBe('0');
});
