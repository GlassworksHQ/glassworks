// Glassworks on any Android device, over adb (#403). No root, no image, no backup of partitions: Kiln
// installs the app as a normal app and changes nothing else but what the person can change back in
// Settings (permissions, the home app). Undo removes the app.
//
// 1. Read the device (read-only). Refuse below Android 6.
// 2. Check the APK: Glassworks for API 26+, its legacy build for 23-25, with code for this processor.
// 3. Install it, or update it in place when the same app is there.
// 4. Grant what adb's shell can, and read each one back. A grant a vendor build refuses is reported, not fatal.
//    On Android 12+, unless the person says no, allow "Install unknown apps" too, so updates install with nobody
//    at the device (#422). Below 12 only a device owner skips the tap, which Kiln doesn't offer yet (#403).
// 5. Start it, then make it the home screen: `cmd package set-home-activity` on Android 7+, else Android's
//    chooser and one "Always" tap. Checked by package, as the Mirror's recipe does (#411).
// 6. Hand over to setup over the LAN (#34): the app's setup channel gives its address, Kiln links its page.
// 7. Read whether the device has a PIN, pattern or password (#522), for Done's advice. Read-only.
import type { PanelShell } from '@glassworks/adb';
import { ConnectionEnded, OtherKey, Steps, answer, answerLines, apkInfo, apkPermissions, ReadTimeout, compileInBackground, dropAdmin, firstLine, isDowngrade, isInstalled, kioskVersion, limitReads, mustAnswer, overlayAllowed, startApp, type ApkInfo, type FastStartJob, type StepFn } from '@glassworks/app-adb';
import { parsePreferredHome } from '@glassworks/lululemon-mirror-installer';
import { SETUP_SOCKET, SetupChannel, type SetupState } from '@glassworks/setup-channel';
import { APPS, MIN_API, androidName, appFor, type GenericApp } from './app';
import { OwnFrameRefused, Refused, type UsbUndoLeft, type UsbUndoResult } from '@glassworks/kiln-core';
import { OWN_FRAMES, identifyAdb, ownFrame, type Identified } from './devices';

/** What adb reads off the device before anything changes. */
export interface DeviceFacts {
  sdk: number;
  release: string;
  /** ro.product.cpu.abilist, preferred first */
  abis: string[];
  manufacturer: string;
  model: string;
  fingerprint: string;
  /** ro.hardware: how a frame's own app knows its device (ownFrame); empty when the read failed */
  hardware: string;
}

export interface AppVersion { name?: string; code: number }

/** Refused before anything changed on the device; OwnFrameRefused, for a device with a frame of its own (kiln-core's). */
export { OwnFrameRefused, Refused };

/** What install will do, worked out read-only. */
export interface Plan {
  device: DeviceFacts;
  identified: Identified;
  app: GenericApp;
  apk: ApkInfo;
  /** the device ABI the APK's code runs as; undefined for an APK without native code */
  abi?: string;
  /** the same app, already there: install updates it in place */
  installed?: AppVersion;
}

/** One permission or power the app asks for, and whether adb could give it. */
export interface Grant {
  what: 'microphone' | 'camera' | 'notifications' | 'secure-settings' | 'overlay' | 'device-admin' | 'presence';
  /** `granted`: read back as on; `not-asked`: this build doesn't ask for it; `refused`: the device said no */
  result: 'granted' | 'not-asked' | 'refused';
  /** for `refused`: what the device answered, one line */
  detail?: string;
}

export interface HomeResult {
  /** `set-home-activity`: adb set it (Android 7+); `chooser`: Android's chooser and the person's "Always" tap */
  how: 'set-home-activity' | 'chooser';
  state: 'set' | 'unconfirmed';
  /** what Android opens as the home screen now, when it says */
  home?: string;
  /** why set-home-activity didn't do it, when the chooser took over */
  note?: string;
}

/** The app's setup page on the LAN (#34), or why there is none. */
export interface Handoff { setupPage?: string; ip?: string; why?: string }

/**
 * Whether updates install with nobody at the device (#422), as Kiln left it. `line` is what the app's Device page
 * and Home Assistant's *Silent updates* say (core SilentUpdates), for Kiln's Done screen.
 */
export interface SilentUpdatesResult {
  /**
   * `allowed`: "Install unknown apps" read back as allowed (Android 12+); `declined`: the person kept a tap per
   * update; `refused`: the device didn't take the change (asked to allow it, or to take back an earlier allow);
   * `old-android`: below Android 12; `not-asked`: this build doesn't ask
   */
  state: 'allowed' | 'declined' | 'refused' | 'old-android' | 'not-asked';
  line: string;
  /** for `refused`: what the device answered, one line */
  detail?: string;
}

/**
 * The device's screen lock (#522): `secure` with a PIN, pattern or password, `none` with None or Swipe. Undefined
 * when Kiln can't tell, and then Done says nothing.
 */
export type ScreenLock = 'secure' | 'none';

export interface GenericInstalled { plan: Plan; app: AppVersion; updated: boolean; keptNewer?: string; grants: Grant[]; silentUpdates: SilentUpdatesResult; home: HomeResult; handoff: Handoff; screenLock?: ScreenLock; fastStart?: FastStartJob }

/** The parts of install the screen follows, in order. `home` with `pick`: waiting for the person's tap. */
export type GenericPhase =
  | { step: 'read' }
  | { step: 'apk'; stage: 'copy' | 'install' }
  /** `kept`: the newer version the device already had, which stayed */
  | { step: 'grant'; kept?: string }
  | { step: 'updates' }
  /** each grant and silent updates, as read back from the device */
  | { step: 'granted'; grants: Grant[]; silentUpdates: SilentUpdatesResult }
  | { step: 'start' }
  | { step: 'home'; how: 'set-home-activity' | 'chooser'; pick?: string }
  | { step: 'handoff' };

export interface GenericOptions {
  apk: Uint8Array;
  haUrl?: string;
  /** e.g. en-US; the app applies it */
  locale?: string;
  onStep?: StepFn;
  onPhase?: (phase: GenericPhase) => void;
  sleep?: (ms: number) => Promise<void>;
  /** how long to wait for the "Always" tap in Android's chooser; default 3 minutes */
  homeTimeoutMs?: number;
  /** how many times to try the app's setup channel after it starts; default 10, a second apart */
  setupTries?: number;
  /** Android 12+: allow "Install unknown apps", so updates install by themselves (#422). Default on */
  silentUpdates?: boolean;
  /**
   * Hand over to the app's setup page over the LAN at the end (default). Off when Kiln's standard flow sets the device
   * up next over the same USB (issue 621): it arms the setup page itself, at Done.
   */
  handoff?: boolean;
  /** Frame id allowed to bypass `ownFrame` refusal when running from that frame's own page. */
  allowOwnFrame?: string;
  /** Pass `-g` to `pm install -r` (default true). Set false to grant only the explicit permissions below. */
  grantAllOnInstall?: boolean;
  /** Grants to skip during `pm grant` and report as `not-asked` (e.g. `['camera', 'device-admin']`). */
  skipGrants?: readonly Grant['what'][];
  /** Additional runtime/shell permissions to grant via `pm grant` and read back from `dumpsys package` (e.g. `READ_LOGS` on Portal). */
  extraPermissions?: readonly { what: Grant['what']; permission: string }[];
  /** Allow falling back to Android's Home chooser if `set-home-activity` fails (default true). */
  homeChooser?: boolean;
  /** Skip changing the Home app altogether and report `home.state = 'unconfirmed'` with this note. */
  skipSetHomeNote?: string;
  /**
   * Optional hook called when `cmd package set-home-activity` does not make Glassworks the resolved
   * home screen (Android 7+). Return `'retry'` to try `set-home-activity` once more (skipping the
   * chooser if it still doesn't take), `'skip-chooser'` to finish immediately with `state: 'unconfirmed'`
   * (for OSes where no Android home chooser exists), or `'chooser'` for the default chooser wait.
   */
  onSetHomeFailed?: (ctx: { plan: Plan; note: string }) => Promise<{ retry: string } | 'skip-chooser' | 'chooser'>;
}

const defaultSleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
const prop = async (p: PanelShell, k: string) => answer((await p.run(`getprop ${k}`)).out);
const HOME_INTENT = '-a android.intent.action.MAIN -c android.intent.category.HOME';
/** The app's web port: its Manage and setup pages (#34). */
const WEB_PORT = 8099;

/** Read-only: what the device is. Writes nothing, so it is safe on any device. */
export async function readDevice(p: PanelShell): Promise<DeviceFacts> {
  return {
    sdk: Number(await prop(p, 'ro.build.version.sdk')) || 0,
    release: await prop(p, 'ro.build.version.release'),
    abis: (await prop(p, 'ro.product.cpu.abilist')).split(',').map((a) => a.trim()).filter(Boolean),
    manufacturer: await prop(p, 'ro.product.manufacturer'),
    model: await prop(p, 'ro.product.model'),
    fingerprint: await prop(p, 'ro.build.fingerprint'),
    hardware: await (async () => { const r = await p.run('getprop ro.hardware'); return r.code === 0 ? answer(r.out) : ''; })(),
  };
}

/**
 * Read-only: the build this device needs, and whether `apk` is it. Throws Refused (nothing changed) on a device
 * with a frame of its own (OwnFrameRefused), below Android 6, for an APK that isn't Glassworks, for the other build, or for an APK without code for this
 * processor.
 */
export async function planInstall(p: PanelShell, apk: Uint8Array, o: { allowOwnFrame?: string } = {}): Promise<Plan> {
  const device = await readDevice(p);
  // without ro.hardware Kiln can't rule out a frame of its own (the S1), so it doesn't guess
  if (!device.hardware) throw new Refused('Kiln couldn\'t read this device\'s hardware (ro.hardware), so it can\'t tell whether it is a panel with its own install, such as the Aqara S1 Plus. Unplug it, plug it in again and try again.');
  let own = ownFrame({ hardware: device.hardware });
  if (!own && OWN_FRAMES.some((f) => f.models?.some((m) => m.toLowerCase() === device.model.trim().toLowerCase()))) {
    const productDevice = await prop(p, 'ro.product.device');
    own = ownFrame({ hardware: device.hardware, device: productDevice, model: device.model });
  }
  if (own && own.frame !== o.allowOwnFrame) {
    const article = /^[aeiou]/i.test(own.name) ? 'an' : 'a';
    throw new OwnFrameRefused(own, `This is ${article} ${own.name}, which has its own install in Kiln (${own.route}). Glassworks for Android would take its app's place as the home screen.`);
  }
  const app = appFor(device.sdk);
  if (!app) {
    throw new Refused(`Glassworks needs Android 6 (API ${MIN_API}) or newer, and this device runs Android ${device.release || androidName(device.sdk)} (API ${device.sdk || '?'}).`);
  }
  let info: ApkInfo;
  try {
    info = await apkInfo(apk);
  } catch (e) {
    throw new Refused(`${(e as Error).message}.`);
  }
  const which = APPS.find((a) => a.package === info.package);
  if (!which) throw new Refused(`This APK is ${info.package}, not Glassworks: pick ${app.name} (${app.package}).`);
  if (which !== app) {
    throw new Refused(`This APK is ${which.name}, for Android ${androidName(which.apis.min)}${which.apis.max ? ` to ${androidName(which.apis.max)}` : ' and newer'}. This device runs Android ${androidName(device.sdk)}: pick ${app.name} (${app.package}).`);
  }
  const min = info.minSdk ?? 1;
  if (typeof min !== 'number' || min > device.sdk) throw new Refused(`This APK needs Android API ${min}, and this device runs API ${device.sdk}.`);
  const abi = info.abis.length ? device.abis.find((a) => info.abis.includes(a)) : undefined;
  if (info.abis.length && device.abis.length && !abi) {
    throw new Refused(`This APK has code for ${info.abis.join(', ')}, and this device runs ${device.abis.join(', ')}: pick the APK for ${device.abis[0]}.`);
  }
  const installed = await kioskVersion(p, undefined, app);
  return { device, identified: identifyAdb(device), app, apk: info, ...(abi ? { abi } : {}), ...(installed ? { installed } : {}) };
}

/** pm's refusals, said plainly. The APK was only copied, so nothing on the device changed. */
function installError(out: string, app: GenericApp): Error {
  const why = /\[?(INSTALL_[A-Z_]+|Failure \[[^\]]+\])/.exec(out)?.[1] ?? (out.trim() || 'no answer');
  if (/UPDATE_INCOMPATIBLE|INCONSISTENT_CERTIFICATES/.test(out)) {
    return new Refused(`${app.name} on this device is signed with another key, so Android won't update it. Uninstall it first (its settings go with it), then install this one. (${why})`);
  }
  if (/USER_RESTRICTED/.test(out)) return new Refused(`The device refused an install over USB. Some vendor builds have an "Install via USB" switch in Developer options: turn it on and try again. (${why})`);
  if (/INSUFFICIENT_STORAGE/.test(out)) return new Refused(`The device is out of space for ${app.name}. (${why})`);
  if (/NO_MATCHING_ABIS/.test(out)) return new Refused(`This APK has no code for this device's processor. (${why})`);
  return new Error(`installing ${app.name} failed: ${why}`);
}

/**
 * Android 13 (API 33): the first where notifications are a runtime permission, off until granted. Below it the
 * permission doesn't exist and `pm grant` refuses it.
 */
export const NOTIFICATIONS_API = 33;
const NOTIFICATIONS = 'android.permission.POST_NOTIFICATIONS';

/**
 * Each permission adb's shell can grant, if this build asks for it: microphone, camera and, on Android 13+,
 * notifications (runtime permissions; Samsung's One UI won't let an app whose notifications are off turn the screen
 * on, #1930), secure settings (the Bluetooth proxy turns Location on with them), the overlay (an app-op), and the
 * device admin it turns the screen off with. Each is read back from the device: a vendor build may answer 0 and still not
 * grant it.
 */
async function grant(
  r: Steps,
  app: GenericApp,
  apk: Uint8Array,
  sdk: number,
  skip: ReadonlySet<Grant['what']> = new Set(),
  extraPermissions: readonly { what: Grant['what']; permission: string }[] = [],
): Promise<Grant[]> {
  const asks = new Set(await apkPermissions(apk, sdk));
  if (sdk < NOTIFICATIONS_API) asks.delete(NOTIFICATIONS);
  const pkg = app.package;
  const PERMS: [Grant['what'], string][] = [
    ['microphone', 'android.permission.RECORD_AUDIO'],
    ['camera', 'android.permission.CAMERA'],
    ['notifications', NOTIFICATIONS],
    ['secure-settings', 'android.permission.WRITE_SECURE_SETTINGS'],
    ...extraPermissions.map((e): [Grant['what'], string] => [e.what, e.permission]),
  ];
  const answers = new Map<Grant['what'], string>();
  r.step('Permissions');
  for (const [what, perm] of PERMS) {
    if (skip.has(what) || !asks.has(perm)) continue;
    const res = await r.p.run(`pm grant ${pkg} ${perm}`);
    if (res.code !== 0 || /Exception|not allowed|Error/i.test(res.out)) answers.set(what, firstLine(res.out) || `exit ${res.code}`);
  }
  const overlay = !skip.has('overlay') && asks.has('android.permission.SYSTEM_ALERT_WINDOW');
  if (overlay) {
    const res = await r.p.run(`appops set ${pkg} SYSTEM_ALERT_WINDOW allow`);
    if (res.code !== 0 || /Exception|Error/i.test(res.out)) answers.set('overlay', firstLine(res.out) || `exit ${res.code}`);
  }
  const admin = !skip.has('device-admin') && !!app.admin;
  if (admin && app.admin) {
    const res = await r.p.run(`dpm set-active-admin ${app.admin}`);
    if (res.code !== 0 || !/Success/.test(res.out)) answers.set('device-admin', firstLine(res.out) || `exit ${res.code}`);
  }

  // read back: what Android says now, whatever the commands answered
  const p = mustAnswer(r.p);
  const read = async (cmd: string) => {
    try { return (await p.run(cmd)).out; } catch (e) {
      throw e instanceof ConnectionEnded ? new Error(`Check the cable, then try again. ${app.name} is installed, but the connection ended before Kiln could read what Android allows it (${cmd}).`, { cause: e }) : e;
    }
  };
  const dump = await read(`dumpsys package ${pkg}`);
  const ops = overlay ? await read(`appops get ${pkg} SYSTEM_ALERT_WINDOW`) : '';
  const admins = admin ? await read('dumpsys device_policy') : '';
  const out: Grant[] = [];
  const result = (what: Grant['what'], on: boolean): Grant =>
    on ? { what, result: 'granted' } : { what, result: 'refused', detail: answers.get(what) ?? 'Android says it is still off' };
  for (const [what, perm] of PERMS) {
    if (skip.has(what) || !asks.has(perm)) { out.push({ what, result: 'not-asked' }); continue; }
    out.push(result(what, new RegExp(`${perm.replace(/\./g, '\\.')}: granted=true`).test(dump)));
  }
  out.push(overlay ? result('overlay', overlayAllowed(ops)) : { what: 'overlay', result: 'not-asked' });
  out.push(admin ? result('device-admin', admins.includes(`${app.package}/`)) : { what: 'device-admin', result: 'not-asked' });
  for (const g of out) r.detail(`${g.result.padEnd(9)} ${g.what}${g.detail ? `: ${g.detail}` : ''}`);
  return out;
}

/** Android 12 (API 31): the first where an app can update itself without a tap (core Platform.canInstallWithoutUserAction). */
export const SILENT_UPDATES_API = 31;
const INSTALL_OP = 'REQUEST_INSTALL_PACKAGES';

/**
 * The words core SilentUpdates uses for each answer Kiln can leave. `unknown` when Kiln couldn't read the app-op
 * back: the app's own Device page and Home Assistant's *Silent updates* still say which it is.
 */
export const SILENT_LINES = {
  allowed: 'Yes: Android 12 or newer lets the app update itself',
  off: 'No: Android needs “Install unknown apps” allowed for the app',
  old: (release: string) => `No: Android ${release} asks for a tap on each update`,
  unknown: 'Not confirmed: Kiln couldn\'t read “Install unknown apps” back. The panel\'s Device page says which it is',
} as const;

/** "Install unknown apps" for the app, as `appops get` answers; `failed` when it doesn't. */
async function readInstallOp(p: PanelShell, app: GenericApp): Promise<'allow' | 'off' | { failed: string }> {
  const res = await p.run(`appops get ${app.package} ${INSTALL_OP}`).catch((e: unknown) => { if (e instanceof ReadTimeout) return e; throw e; });
  if (res instanceof ReadTimeout) return { failed: 'the device didn\'t answer in time' };
  if (res.code !== 0) return { failed: `couldn't read it: ${firstLine(res.out) || `exit ${res.code}`}` };
  return new RegExp(`${INSTALL_OP}: allow`).test(res.out) ? 'allow' : 'off';
}

/**
 * Silent updates (#422): on Android 12+, `appops set <app> REQUEST_INSTALL_PACKAGES allow`, read back. The app asks
 * Android for no user action on its own updates (core UpdateManager), and Android allows it only with this on.
 * The app is the only thing it lets install, and it installs only its own release, checked by hash and key.
 */
async function silentUpdates(r: Steps, app: GenericApp, apk: Uint8Array, device: DeviceFacts, want: boolean): Promise<SilentUpdatesResult> {
  if (device.sdk < SILENT_UPDATES_API) return { state: 'old-android', line: SILENT_LINES.old(device.release || androidName(device.sdk)) };
  const asks = new Set(await apkPermissions(apk, device.sdk));
  if (!asks.has('android.permission.REQUEST_INSTALL_PACKAGES') || !asks.has('android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION')) {
    return { state: 'not-asked', line: SILENT_LINES.off };
  }
  if (!want) {
    // Android keeps the op across an in-place update: an earlier install's "allow" would stay (CodeRabbit on #432).
    // A read that fails leaves it unknown, so the result says so rather than "declined".
    const before = await readInstallOp(r.p, app);
    if (before !== 'off') {
      if (before !== 'allow') return { state: 'refused', line: SILENT_LINES.unknown, detail: before.failed };
      r.step('Updates ask for a tap');
      await r.p.run(`appops set ${app.package} ${INSTALL_OP} default`);
      const after = await readInstallOp(r.p, app);
      if (after !== 'off') {
        r.detail('Install unknown apps: not taken back');
        return after === 'allow'
          ? { state: 'refused', line: SILENT_LINES.allowed, detail: 'Android still allows it from an earlier install' }
          : { state: 'refused', line: SILENT_LINES.unknown, detail: after.failed };
      }
    }
    r.detail('silent updates: kept a tap per update');
    return { state: 'declined', line: SILENT_LINES.off };
  }
  r.step('Silent updates');
  const res = await r.p.run(`appops set ${app.package} ${INSTALL_OP} allow`);
  const now = await readInstallOp(r.p, app);
  if (now === 'allow') { r.detail('Install unknown apps: allowed'); return { state: 'allowed', line: SILENT_LINES.allowed }; }
  if (now !== 'off') { r.detail(`Install unknown apps: ${now.failed}`); return { state: 'refused', line: SILENT_LINES.unknown, detail: now.failed }; }
  const detail = (res.code !== 0 || /Exception|Error/i.test(res.out) ? firstLine(res.out) : '') || `exit ${res.code}, and Android says it is still off`;
  r.detail(`Install unknown apps: refused: ${detail}`);
  return { state: 'refused', line: SILENT_LINES.off, detail };
}

/**
 * Undo for silent updates alone (#422's Kiln screen E): "Install unknown apps" back to Android's default, read back.
 * Removing the app (undoGeneric) takes it away too. Throws if Android still allows it.
 */
export async function undoSilentUpdates(p: PanelShell, o: { onStep?: StepFn } = {}): Promise<{ app?: GenericApp }> {
  const r = new Steps(p, o.onStep);
  for (const app of APPS) {
    if (!(await kioskVersion(p, undefined, app))) continue;
    r.step('Updates ask for a tap again');
    await r.run(`appops set ${app.package} ${INSTALL_OP} default`);
    const now = await r.run(`appops get ${app.package} ${INSTALL_OP}`);
    if (new RegExp(`${INSTALL_OP}: allow`).test(now)) throw new Error(`Android still lets ${app.name} install apps. Turn it off in Settings → Apps → ${app.name} → Install unknown apps.`);
    return { app };
  }
  r.step('Glassworks is not on this device');
  return {};
}

/**
 * The home screen Android resolves HOME to now: `cmd package resolve-activity` (Android 7+), else the "Always"
 * pick. Read-only. Undefined when the lookup fails or names no component.
 */
export async function currentHome(p: PanelShell, sdk: number): Promise<string | undefined> {
  if (sdk >= 24) return (await readHome(p)).home;
  return parsePreferredHome((await p.run('dumpsys package preferred-activities')).out);
}

/** [currentHome] on Android 7+, or why it can't be read: that isn't "another app is the home screen". */
async function readHome(p: PanelShell): Promise<{ home: string; why?: undefined } | { home?: undefined; why: string }> {
  const r = await p.run(`cmd package resolve-activity --brief ${HOME_INTENT}`);
  const last = answerLines(r.out).at(-1) ?? '';
  if (r.code === 0 && /^[\w.]+\/[\w.$]+$/.test(last)) return { home: last };
  return { why: firstLine(r.out) || `exit ${r.code}` };
}

/**
 * Makes the app the home screen. Android 7+: `cmd package set-home-activity`, read back by package (Android
 * resolves HOME to the Launcher alias). If that is refused or doesn't take (a vendor build), and on Android 6,
 * Android's chooser opens and the person taps Glassworks and Always.
 */
async function setHome(p: PanelShell, r: Steps, app: GenericApp, plan: Plan, o: GenericOptions): Promise<HomeResult> {
  const sdk = plan.device.sdk;
  const ours = (h?: string) => !!h && h.startsWith(`${app.package}/`);
  const phase = o.onPhase ?? (() => {});
  const sleep = o.sleep ?? defaultSleep;
  r.step(`Make ${app.name} the home screen`);
  if (o.skipSetHomeNote) {
    phase({ step: 'home', how: 'set-home-activity' });
    r.detail(o.skipSetHomeNote);
    return { how: 'set-home-activity', state: 'unconfirmed', note: o.skipSetHomeNote };
  }
  let note: string | undefined;
  if (sdk >= 24) {
    phase({ step: 'home', how: 'set-home-activity' });
    const trySetHome = async (): Promise<{ ok: true; home: string } | { ok: false; home?: string; note: string; unread?: string }> => {
      const res = await p.run(`cmd package set-home-activity ${app.home}`);
      const { home, why } = await readHome(p);
      if (home && ours(home)) return { ok: true, home };
      return {
        ok: false,
        ...(home ? { home } : {}),
        ...(why === undefined ? {} : { unread: why }),
        note: res.code !== 0 || !/Success/i.test(res.out)
          ? `set-home-activity: ${firstLine(res.out) || `exit ${res.code}`}`
          : `set-home-activity answered, but Android opens ${home ?? 'something else'}`,
      };
    };
    const first = await trySetHome();
    if (first.ok) { r.detail(`home screen: ${first.home}`); return { how: 'set-home-activity', state: 'set', home: first.home }; }
    note = first.note;
    r.detail(note);
    if (o.homeChooser === false) {
      return { how: 'set-home-activity', state: 'unconfirmed', ...(first.home ? { home: first.home } : {}), ...(note ? { note } : {}) };
    }
    if (o.onSetHomeFailed) {
      // the hook may turn the maker's own home screen off: never without knowing which one Android opens now
      if (first.unread !== undefined) throw new Error(`Check the cable, then try again. Kiln couldn't read which home screen Android opens (${first.unread}), so it left the others as they are. ${app.name} is installed.`);
      const action = await o.onSetHomeFailed({ plan, note });
      if (typeof action === 'object') {
        const second = await trySetHome().catch((e: unknown) => ({ ok: false as const, note: '', unread: e instanceof ReadTimeout ? `no answer to ${e.cmd}` : e instanceof Error ? e.message : String(e) }));
        // what the hook did stays: the same install again finds it and goes on, and Undo takes it back
        if (!second.ok && second.unread !== undefined) throw new Error(`Check the cable, then run this again. ${app.name} is installed and ${action.retry}, but Kiln couldn't read which home screen Android opens (${second.unread}).`);
        if (second.ok) { r.detail(`home screen: ${second.home}`); return { how: 'set-home-activity', state: 'set', home: second.home }; }
        note = second.note;
        r.detail(note);
        return { how: 'set-home-activity', state: 'unconfirmed', ...(note ? { note } : {}) };
      }
      if (action === 'skip-chooser') {
        return { how: 'set-home-activity', state: 'unconfirmed', ...(note ? { note } : {}) };
      }
    }
  } else {
    const home = await currentHome(p, sdk);
    if (ours(home)) { r.detail('home screen already set'); return { how: 'chooser', state: 'set', home }; }
    if (o.homeChooser === false) {
      return { how: 'set-home-activity', state: 'unconfirmed', ...(home ? { home } : {}), note: 'Home chooser disabled' };
    }
  }
  phase({ step: 'home', how: 'chooser', pick: app.name });
  await r.run(`am start ${HOME_INTENT}`);
  const until = Date.now() + (o.homeTimeoutMs ?? 180_000);
  for (;;) {
    // no answer yet is no choice yet: the person may still be at Android's question
    const home = await currentHome(p, sdk).catch((e: unknown) => { if (e instanceof ReadTimeout) return undefined; throw e; });
    if (ours(home)) { r.detail(`home screen: ${home}`); return { how: 'chooser', state: 'set', home, ...(note ? { note } : {}) }; }
    if (Date.now() >= until) {
      r.detail(`home screen not confirmed (Android opens ${home ?? 'the chooser'})`);
      return { how: 'chooser', state: 'unconfirmed', ...(home ? { home } : {}), ...(note ? { note } : {}) };
    }
    await sleep(2000);
  }
}

/**
 * The hand-off to setup over the LAN (#34), as Kiln's S1 wizard does it at Done: the app's setup channel
 * through adb gives its Wi-Fi address, and `pairing.arm` opens pairing for 30 minutes, so the page at
 * http://<address>:8099/setup pairs. No page when the device isn't on Wi-Fi, or the app has no channel.
 */
export async function handOff(p: PanelShell, o: { tries?: number; sleep?: (ms: number) => Promise<void> } = {}): Promise<Handoff> {
  if (!p.openStream) return { why: 'This connection has no stream to the app.' };
  const sleep = o.sleep ?? defaultSleep;
  let c: SetupChannel | undefined;
  let st: SetupState | undefined;
  for (let i = 0; i < (o.tries ?? 10) && !c; i++) {
    try {
      const ch = new SetupChannel(await p.openStream(SETUP_SOCKET));
      try { st = await ch.getState(); c = ch; } catch { await ch.close().catch(() => {}); }
    } catch { /* not listening yet */ }
    if (!c) await sleep(1000);
  }
  if (!c || !st) return { why: 'The app didn\'t answer on its setup channel.' };
  try {
    if (!st.ip) return { why: 'The device isn\'t on Wi-Fi yet.' };
    const armed = await c.armPairing().catch(() => undefined);
    if (!armed?.ip) return { ip: st.ip, why: 'This version of the app has no setup page.' };
    return { ip: armed.ip, setupPage: `http://${armed.ip}:${WEB_PORT}/setup` };
  } finally {
    await c.close().catch(() => {});
  }
}

/**
 * The screen lock of [user] in `dumpsys lock_settings` (research/screen-lock.md), which prints a block per user. Android
 * 11 and 15 name it (`CredentialType: Pin`, `None`, `PIN`, `NONE`); Android 8.0 doesn't, and its gatekeeper `SID` is 0
 * without a credential. Android 15 keeps a SID without one, but names the type. Without [user], only a dump of user 0
 * alone answers. Undefined otherwise, also for a type it doesn't know.
 */
export function parseScreenLock(dump: string, user?: number): ScreenLock | undefined {
  const users = [...dump.matchAll(/^\s*User (\d+)\s*$/gm)].map((m) => Number(m[1]));
  const id = user ?? (users.length === 1 && users[0] === 0 ? 0 : undefined);
  if (id === undefined) return undefined;
  const block = new RegExp(`^\\s*User ${id}\\s*$([\\s\\S]*?)(?=^\\s*User \\d+\\b|^\\S|(?![\\s\\S]))`, 'm').exec(dump)?.[1] ?? '';
  const type = /^[ \t]*CredentialType:[ \t]*(\S*)/m.exec(block)?.[1];
  if (type !== undefined) return /^(none|-1)$/i.test(type) ? 'none' : /^(pin|password|pattern)$/i.test(type) ? 'secure' : undefined;
  const sid = /^\s*SID\s*[:=]\s*([0-9a-f]+)\s*$/im.exec(block)?.[1];
  if (sid) return /^0+$/.test(sid) ? 'none' : 'secure';
  return undefined;
}

/**
 * Read-only: the screen lock (#522) of the user on the screen (`am get-current-user`, the one the app runs as). The
 * dump has the device's own IDs, so only the answer is logged. Optional and after the install: a dropped connection
 * here leaves the lock unknown, not the install failed.
 */
async function readScreenLock(r: Steps): Promise<ScreenLock | undefined> {
  let stalled = false;
  const quiet = async (cmd: string) => (stalled ? undefined : r.p.run(cmd).catch((e: unknown) => { stalled = e instanceof ReadTimeout; return undefined; }));
  const current = await quiet('am get-current-user');
  const id = current?.code === 0 ? answer(current.out) : '';
  const user = /^\d+$/.test(id) ? Number(id) : undefined;
  const res = await quiet('dumpsys lock_settings');
  const lock = res?.code === 0 ? parseScreenLock(res.out, user) : undefined;
  r.detail(`screen lock: ${lock === 'secure' ? 'a PIN, pattern or password' : lock === 'none' ? 'none or swipe' : 'unknown'}`);
  return lock;
}

/**
 * Installs Glassworks (or its legacy build) on any Android 6+ device, grants what adb can, makes it the home
 * screen and hands over to setup. Throws Refused, with nothing changed, when the device or the APK is wrong.
 */
export async function installGeneric(shell: PanelShell, o: GenericOptions): Promise<GenericInstalled> {
  const p = limitReads(shell);
  const r = new Steps(p, o.onStep);
  const phase = o.onPhase ?? (() => {});
  phase({ step: 'read' });
  r.step('Reading the device');
  const plan = await planInstall(p, o.apk, o.allowOwnFrame ? { allowOwnFrame: o.allowOwnFrame } : undefined);
  const { device, app } = plan;
  r.detail(`${device.manufacturer} ${device.model}, Android ${device.release} (API ${device.sdk}), ${device.abis.join(', ')}`);
  r.detail(`${plan.identified.model?.name ?? plan.identified.brand?.name ?? 'untested device'}; APK ${plan.apk.package}${plan.abi ? ` for ${plan.abi}` : ''}`);

  r.step(plan.installed ? `Update ${app.name} (${plan.installed.name ?? plan.installed.code})` : `Install ${app.name}`);
  phase({ step: 'apk', stage: 'copy' });
  const out = await r.tryInstall('glassworks', o.apk, o.grantAllOnInstall ?? true, () => { phase({ step: 'apk', stage: 'install' }); });
  const keptNewer = isDowngrade(out) ? await r.keepNewer(o.apk, app).catch((e: unknown) => { throw e instanceof OtherKey ? new Refused(e.message) : e; }) : undefined;
  if (!keptNewer && !/Success/.test(out)) throw installError(out, app);
  await r.ensureOn(app, 'the device');
  const version = await kioskVersion(p, undefined, app);
  if (!version) throw new Error(`Android says it installed the APK, but ${app.name} (${app.package}) isn't there.`);
  r.detail(`${app.name} ${version.name ?? ''} (${version.code}) ${keptNewer ? 'kept' : plan.installed ? 'updated' : 'installed'}`);

  phase({ step: 'grant', ...(keptNewer ? { kept: keptNewer } : {}) });
  const grants = await grant(r, app, o.apk, device.sdk, new Set(o.skipGrants ?? []), o.extraPermissions ?? []);

  phase({ step: 'updates' });
  const silent = await silentUpdates(r, app, o.apk, device, o.silentUpdates ?? true);
  phase({ step: 'granted', grants, silentUpdates: silent });

  phase({ step: 'start' });
  r.step(`Start ${app.name}`);
  await startApp(r, o, app);

  const home = await setHome(p, r, app, plan, o);

  let handoff: Handoff = {};
  if (o.handoff !== false) {
    phase({ step: 'handoff' });
    r.step('Hand over to setup');
    handoff = await handOff(p, { tries: o.setupTries, sleep: o.sleep });
    r.detail(handoff.setupPage ? `setup page: ${handoff.setupPage}` : handoff.why ?? '');
  }
  const screenLock = await readScreenLock(r);
  const fastStart = await compileInBackground(r, app, o.apk);
  return { plan, app: version, updated: !!plan.installed && !keptNewer, ...(keptNewer ? { keptNewer } : {}), grants, silentUpdates: silent, home, handoff, ...(screenLock ? { screenLock } : {}), ...(fastStart ? { fastStart } : {}) };
}

const FIRE_LAUNCHER_PKG = 'com.amazon.firelauncher';

/** A read that failed, as an answer that says nothing. One that timed out stops Undo instead: it is no answer at all. */
const unlessLate = (e: unknown): undefined => { if (e instanceof ReadTimeout) throw e; return undefined; };

async function isConfirmedNonFireDevice(p: PanelShell): Promise<boolean> {
  const mfg = await p.run('getprop ro.product.manufacturer').catch(unlessLate);
  const brand = mfg?.code === 0 ? answer(mfg.out) : '';
  if (!brand || brand.toLowerCase() === 'amazon') return false;
  const pkgs = await p.run(`pm list packages ${FIRE_LAUNCHER_PKG}`).catch(unlessLate);
  if (pkgs?.code !== 0) return false;
  return !pkgs.out.split(/\r?\n/).some((line) => line.trim() === `package:${FIRE_LAUNCHER_PKG}`);
}

/**
 * Read-only: whether an enabled app besides [ours] answers HOME. Settings' FallbackHome is only Android's empty stand-in.
 * `no` needs an answer that lists one of [ours], which is installed: without it, the list isn't whole.
 */
export async function otherEnabledHome(p: PanelShell, ours: ReadonlySet<string>): Promise<'yes' | 'no' | 'error'> {
  const res = await p.run(`cmd package query-activities --brief ${HOME_INTENT}`);
  if (res.code !== 0) return 'error';
  let listed = false;
  for (const line of answerLines(res.out)) {
    const m = /^([\w.]+)\/([\w.$]+)$/.exec(line);
    if (!m) continue;
    const pkg = m.at(1);
    const cls = m.at(2);
    if (pkg === undefined || cls === undefined) continue;
    if (ours.has(pkg)) listed = true;
    else if (pkg !== 'com.android.settings' || !/(?:^|\.)FallbackHome$/.test(cls)) return 'yes';
  }
  return listed ? 'no' : 'error';
}

/** Refuses when removing Glassworks would take the last home screen, whoever turned the other one off. */
async function keepLastHome(p: PanelShell): Promise<void> {
  const other = await otherEnabledHome(p, new Set(APPS.map((a) => a.package))).catch((e: unknown) => { unlessLate(e); return 'error' as const; });
  if (other === 'no') {
    throw new Refused('No other home app is on, so removing Glassworks would leave this device without a home screen. On an Amazon Fire tablet, use Amazon Fire Tablet Undo (/amazon-fire-tablet). On any other device, turn on or install another launcher first, then retry Undo.');
  }
  if (other === 'error' && !(await isConfirmedNonFireDevice(p))) {
    throw new Refused('Could not check whether another home app is on. Keeping Glassworks installed so the device is not left without a home screen. Reconnect and retry Undo. On an Amazon Fire tablet, use Amazon Fire Tablet Undo (/amazon-fire-tablet).');
  }
}

/**
 * Undo: the app's device admin taken back, the app removed. Android then opens the home app it had, or
 * asks. Throws if the app stays installed.
 *
 * `moreToRestore`: the caller puts settings back after this. A connection lost once an app is removed then stays an
 * error, so the caller's Undo runs again and finishes. Without it nothing is left to do, and the result says what was
 * removed and what couldn't be checked.
 *
 * A read that times out before an app is removed stops Undo: nothing that follows may rest on it.
 */
export async function undoGeneric(shell: PanelShell, o: { onStep?: StepFn; sleep?: (ms: number) => Promise<void>; allowDisabledVendorLauncher?: boolean; moreToRestore?: boolean } = {}): Promise<UsbUndoResult> {
  const found: Found = { removed: [] };
  try { return await undoWith(limitReads(shell), o, found); } catch (e) { throw whereUndoStopped(e, found.removed.length ? 'removed' : found.there ? 'there' : 'unknown'); }
}

/** What Undo knows so far. `there`: Android said that the app is on the device. */
interface Found { removed: GenericApp[]; there?: true }

/** [e], or when a read got no answer, how far Undo got and that running it again finishes it. `app`: only what was really read. */
export function whereUndoStopped(e: unknown, app: 'removed' | 'there' | 'unknown'): unknown {
  if (!(e instanceof ReadTimeout || e instanceof ConnectionEnded)) return e;
  const silent = `The device didn't answer${e instanceof ReadTimeout ? ' in time' : ''} (${e.cmd})`;
  return new ReadTimeout(e.cmd, 0, app === 'unknown'
    ? `Check the cable, then run Undo again. ${silent}, so Kiln couldn't check what's left to undo. Nothing was removed this time.`
    : app === 'removed' ? `Check the cable, then run Undo again to finish. Glassworks was removed, but the device didn't answer after that (${e.cmd}).`
    : `Check the cable, then run Undo again. ${silent}, so Glassworks is still installed.`);
}

async function undoWith(p: PanelShell, o: NonNullable<Parameters<typeof undoGeneric>[1]>, found: Found): Promise<UsbUndoResult> {
  const { removed } = found;
  const r = new Steps(p, o.onStep);
  if (!o.allowDisabledVendorLauncher) {
    let prev: { out: string; code: number } | undefined;
    let readErr: string | undefined;
    try {
      prev = await p.run('settings get secure glassworks_prev_firelauncher_state');
    } catch (e) {
      unlessLate(e);
      readErr = e instanceof Error ? e.message : 'read failed';
    }
    const lines = answerLines(prev?.out ?? '');
    if (lines.includes('enabled')) {
      throw new Refused('Kiln disabled Amazon Fire Launcher when installing Glassworks. Use Amazon Fire Tablet Undo (/amazon-fire-tablet) so the stock launcher is re-enabled before Glassworks is removed.');
    }
    if (!prev || prev.code !== 0) {
      if (!(await isConfirmedNonFireDevice(p))) {
        const why = readErr ?? lines.at(0) ?? `exit ${prev?.code ?? 'error'}`;
        throw new Refused(`Could not check whether Kiln disabled Amazon Fire Launcher (${why}). Keeping Glassworks installed so the device is not left without a home screen. Reconnect and retry Undo.`);
      }
    } else if (lines.length !== 1 || lines.at(0) !== 'null') {
      throw new Refused(`Unexpected saved Amazon Fire Launcher state (${lines.join(', ') || 'empty'}). Use Amazon Fire Tablet Undo (/amazon-fire-tablet) so the stock launcher is checked before Glassworks is removed.`);
    }
  }
  const left: UsbUndoLeft[] = [];
  for (const app of APPS) {
    // no version read: gone only when Android says so, not when the connection was
    try {
      if (!(await kioskVersion(p, undefined, app)) && !(await isInstalled(p, app.package))) continue;
    } catch (e) {
      // what is already removed is told, never lost with a failed check of the other app
      if (!removed.length || o.moreToRestore) throw e;
      r.step(`Could not check ${app.name}. If installed, remove it in Android Settings.`);
      left.push({ what: 'glassworks-apk', why: 'unknown' });
      continue;
    }
    found.there = true;
    if (!removed.length && !o.allowDisabledVendorLauncher) await keepLastHome(p);
    r.step(`Removing ${app.name}`);
    r.detail(await dropAdmin(mustAnswer(p), o.sleep ?? defaultSleep, app) ? 'device admin removed' : 'device admin still active: removing the app may fail');
    await r.try(`am force-stop ${app.package}`);
    const { out, code } = await p.run(`pm uninstall ${app.package}`);
    // no exit code: Android may have done it, or not
    if (code < 0) throw new Error(`Check the cable, then run Undo again. The connection ended while ${app.name} was being removed, so Kiln couldn't tell whether it's gone.`);
    if (!/Success/.test(out)) throw new Error(`${app.name} could not be removed: ${firstLine(out) || 'no answer'}. Open Settings → Security → Device admin apps, turn ${app.name} off, then try again.`);
    removed.push(app);
  }
  if (!removed.length) r.step('Neither the standard nor the legacy Glassworks APK was found.');
  // Play has its own package. Check it only for the report, never as an uninstall target.
  const play = 'dev.glassworks.play';
  const check = await p.run(`pm list packages ${play}`).catch(() => undefined);
  if (check?.code !== 0) {
    r.step('Could not check the Google Play version. If installed, remove it in Android Settings.');
    return { removed, left: [...left, { what: 'google-play', why: 'unknown' }] };
  }
  if (check.out.split(/\r?\n/).includes(`package:${play}`)) {
    r.step('The Google Play version is still installed. Remove it in Android Settings.');
    return { removed, left: [...left, { what: 'google-play', why: 'manual' }] };
  }
  return { removed, ...(left.length ? { left } : {}) };
}
