// frames/aqara-s1-plus/tools/install.sh (and frames/aqara-s1-plus/tools/debloat/debloat.sh) over adb from the browser. Same steps, same order,
// same "try" (never fails) vs "run" (must succeed) split. Wake-word models are not pushed from here:
// their license (CC BY-NC-SA) keeps them out of our hosting and GitHub sends no CORS headers, so the
// kiosk app downloads them on the panel itself.
import type { PanelShell } from '@glassworks/adb';
import { OtherKey, RADIO_FW_MS, RADIO_OFF_MS, RADIO_POLL_MS, Steps, answer, compileInBackground, deviceInfo, dropAdmin, grantPermissions, isDowngrade, kioskVersion as appVersion, q, restoreRadioOff, startApp, type StepFn, type FastStartJob } from '@glassworks/app-adb';
import type { GiveBackProgress, UsbUndoLeft } from '@glassworks/kiln-core';
import { ACT, PKG, S1_KIOSK } from './app';
import {
  type Carried, type SwitchOutcome, type SwitchPlan, handBackSecrets, isKeyMismatch, openApiPort, panelWifi, planSwitch, resendWifi, switchSigningKey, wifiAtRisk,
} from './switch';

export { deviceInfo, q, type StepFn } from '@glassworks/app-adb';
export { PKG } from './app';

/** The S1 app's version on the panel (read-only); undefined when it isn't installed. */
export const kioskVersion = (p: PanelShell, signal?: AbortSignal) => appVersion(p, signal, S1_KIOSK);

const LAUNCHER = 'com.aqara.inhome.launcher';
const AQARA_HOME = `${LAUNCHER}/.MainActivity`;
const BAIDU_IME = 'com.baidu.input_auto';

/** debloat.sh SAFE: cloud/telemetry, OTA, extra apps, factory/test, Aqara voice. */
export const DEBLOAT = [
  'com.aqara.inhome.manager',
  'com.lumi.ota',
  'com.aqara.inhome.vassistant',
  'com.aqara.inhome.embedded_chat',
  'com.aqara.music',
  'com.lumi.siri',
  'com.lumi.dream',
  'com.lumi.aging',
  'com.lumi.factory',
] as const;

/** Aqara's radio + cloud services, started again on undo (provider-first order, frames/aqara-s1-plus/docs/radio.md). */
const AQARA_SERVICES = ['zigbee_cpcd', 'zigbee_socat', 'zigbee_zigbeed', 'zigbee_host', 'zigbee_agent', 'ha_matter', 'ha_master'];

/** Each APK provision installs: Glassworks, and the on-screen keyboard when the recipe has it. */
export type AppApk = 'kiosk' | 'keyboard';

/**
 * What the panel is doing while the app goes in, at the commands that start each part:
 * `apk` `copy`, an APK is pushed, then `install`, its `pm install` runs (for Glassworks on Android 10 it
 * returns only after dex2oat has optimised it, about 22 s on an S1, frames/aqara-s1-plus/research/web-installer.md
 * §7.1, while Android stops and restarts the app twice); `home`, permissions, home app, DND and the
 * debloat; `prefs`, time zone, language and clock; `start`, the app starts with them (once more).
 */
export type AppPhase =
  | { step: 'apk'; apk: AppApk; stage: 'copy' | 'install' }
  | { step: 'home' }
  | { step: 'prefs' }
  | { step: 'start' };

export interface ProvisionOptions {
  kioskApk: Uint8Array;
  haUrl?: string;
  /** e.g. America/Los_Angeles; the UI offers the browser's own. */
  timezone?: string;
  /** e.g. en-US. Sent to the kiosk app, which applies it (needs CHANGE_CONFIGURATION, granted below). */
  locale?: string;
  /** 24-hour clock (true) or 12-hour (false); unchanged if undefined. */
  clock24?: boolean;

  keyboardApk?: Uint8Array;
  debloat?: boolean;   // default true
  dndOff?: boolean;    // default true

  /**
   * Called when Android refuses the APK because the installed Glassworks has another signing key (a
   * debug build): resolve true to switch (switch.ts: uninstall + install, data kept with root, Wi-Fi
   * re-sent), false to stop with nothing changed. Without it, provision stops.
   */
  confirmSwitch?: (plan: SwitchPlan) => Promise<boolean>;

  /** Called as each AppPhase begins, in order. */
  onPhase?: (phase: AppPhase) => void;
}

/** What a signing-key switch did (provision's result, when there was one). */
export interface SwitchResult {
  dataKept: boolean;
  /** The HA sign-in and the API key (#584): kept (handed to the new app), lost, or none (there was none to carry). */
  signIn: Exclude<Carried, 'carry'>;
  apiKey: Exclude<Carried, 'carry'>;
  /** kept: never at risk; resent: sent to the new app; lost: the Wi-Fi step has to ask for it. */
  wifi: 'kept' | 'resent' | 'lost';
  ssid?: string;
  notes: string[];
}

/** What provision found and did: the panel's Wi-Fi address, if it has one, and any key switch. */
/** `keptNewer`: the panel had this newer version of the app, which stayed. `fastStart`: the job compileInBackground started. */
export interface Provisioned { ip?: string; switched?: SwitchResult; keptNewer?: string; fastStart?: FastStartJob }

/** Android won't update the installed Glassworks with this APK (other signing key), and no switch was made. */
export class KeyMismatchError extends Error {
  constructor(readonly plan: SwitchPlan) {
    super(`Glassworks on the panel is ${plan.debugBuild ? 'a development build, ' : ''}signed with a different key, so Android won't update it in place. Nothing was changed.`);
  }
}

export interface WifiNetwork { ssid: string; rssi: number; secure: boolean }

/**
 * Parses the "Latest scan results" table of `dumpsys wifi` (Android 10):
 *   BSSID  Frequency  RSSI  Age(sec)  SSID  Flags
 * The SSID may contain spaces: it is whatever lies between the age and the first `[` of the flags.
 * Returns one entry per SSID (strongest signal), strongest first; hidden networks are skipped.
 */
export function parseWifiScan(dump: string): WifiNetwork[] {
  const i = dump.indexOf('Latest scan results:');
  if (i < 0) return [];
  const best = new Map<string, WifiNetwork>();
  for (const line of dump.slice(i).split(/\r?\n/).slice(1)) {
    const m = /^\s*([0-9a-f]{2}(?::[0-9a-f]{2}){5})\s+\d+\s+(-?\d+)\s+[\d.>]+\s+(.*?)\s*(\[.*)?$/i.exec(line);
    if (!m) { if (best.size && line.trim() === '') break; continue; }
    const ssid = m[3]!.trim();
    if (!ssid) continue;
    const rssi = Number(m[2]);
    const secure = /WPA|WEP|SAE|EAP|PSK/.test(m[4] ?? '');
    const prev = best.get(ssid);
    if (!prev || rssi > prev.rssi) best.set(ssid, { ssid, rssi, secure });
  }
  return [...best.values()].sort((a, b) => b.rssi - a.rssi);
}

/** Turns Wi-Fi on and reads what the panel can see (best effort: empty if nothing yet). */
export async function scanWifi(p: PanelShell, sleep: (ms: number) => Promise<void> = (ms) => new Promise((r) => setTimeout(r, ms))): Promise<WifiNetwork[]> {
  await p.run('svc wifi enable');
  for (let i = 0; i < 6; i++) {
    const found = parseWifiScan((await p.run('dumpsys wifi')).out);
    if (found.length) return found;
    await sleep(2500);
  }
  return [];
}

export async function provision(p: PanelShell, opts: ProvisionOptions, onStep: StepFn = () => {},
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((r) => setTimeout(r, ms))): Promise<Provisioned> {
  const r = new Steps(p, onStep, true);
  r.step('Device');
  const { model, sdk } = await deviceInfo(p);
  r.detail(`model=${model} sdk=${sdk}`);
  if (sdk !== '29') r.detail('WARNING: expected Android 10 (sdk 29); continuing');

  const phase = opts.onPhase ?? (() => {});
  r.step('Install kiosk app');
  phase({ step: 'apk', apk: 'kiosk', stage: 'copy' });
  let sw: SwitchOutcome | undefined;
  const pmOut = await r.tryInstall('glassworks', opts.kioskApk, true, () => phase({ step: 'apk', apk: 'kiosk', stage: 'install' }));
  if (!/Success/.test(pmOut)) {
    if (isDowngrade(pmOut)) {
      const keptNewer = await r.keepNewer(opts.kioskApk, S1_KIOSK).catch((e: unknown) => {
        // not the shared advice: Undo leaves the app there when it may have saved the Wi-Fi, and the next install would end here again
        throw e instanceof OtherKey ? new Error(`Install a build at least as new as the one on the panel (${e.there}): Kiln can switch to that one. Android won't put this older one over it, and it was signed with another key. Or remove it by hand: run Undo, then "adb uninstall ${PKG}" on a computer, and install again. The panel then forgets its Wi-Fi, and your settings go too.`, { cause: e }) : e;
      });
      return { ...await afterInstall(p, r, opts, phase, undefined, sleep), keptNewer };
    }
    if (!isKeyMismatch(pmOut)) throw new Error(`installing Glassworks failed: ${pmOut.trim()}`);
    const plan = await planSwitch(p);
    r.detail(`installed Glassworks has another signing key${plan.debugBuild ? ' (development build)' : ''}; root: ${plan.root ? 'yes' : 'no'}; Wi-Fi saved by Glassworks: ${plan.wifi.owner === 'kiosk' ? 'yes' : plan.wifi.owner === 'unknown' ? 'maybe' : 'no'}`);
    if (!opts.confirmSwitch || !(await opts.confirmSwitch(plan))) throw new KeyMismatchError(plan);
    r.step('Switch to this build (remove the old one, install this one)');
    sw = await switchSigningKey(p, opts.kioskApk, plan, (d) => r.detail(d), sleep);
    sw.notes.forEach((n) => r.detail(n));
  }

  try {
    return await afterInstall(p, r, opts, phase, sw, sleep);
  } catch (e) {
    // A step after the switch failed: the new app still needs the sign-in and key it was carrying, or they are gone.
    if (sw && (sw.signIn === 'carry' || sw.apiKey === 'carry')) {
      r.step('Sign-in and encryption key to the new app');
      await r.try(`am start -n ${ACT}`);
      await handBackSecrets(p, sw, (d) => r.detail(d), sleep).catch(() => {});
    }
    if (sw) await openApiPort(p, sw, (d) => r.detail(d)).catch(() => {});
    throw e;
  }
}

/** Everything after the app is installed (or switched): permissions, HOME, preferences, the start, the hand-backs. */
async function afterInstall(p: PanelShell, r: Steps, opts: ProvisionOptions, phase: (ph: AppPhase) => void,
  sw: SwitchOutcome | undefined, sleep: (ms: number) => Promise<void>): Promise<Provisioned> {
  await r.ensureOn(S1_KIOSK); // before Aqara's launcher goes off
  phase({ step: 'home' });
  await grantPermissions(r, S1_KIOSK);
  // PackageInstaller fallback on Android 10 (without the root update service): Aqara's ROM ships no Android Settings
  // app to grant "Install unknown apps" from Android's refusal dialog (#908).
  await r.try(`appops set ${PKG} REQUEST_INSTALL_PACKAGES allow`);

  r.step('Make the kiosk the HOME app');
  await r.run(`cmd package set-home-activity ${ACT}`);

  if (opts.dndOff ?? true) {
    r.step('Disable Aqara DND screen-off (the kiosk handles night mode)');
    await r.try('service call A_device_control 7 i32 0 i32 0');
  }

  if (opts.debloat ?? true) {
    r.step('De-bloat (reversible pm disable-user)');
    for (const pkg of DEBLOAT) await r.disable(pkg);
    await r.disable(LAUNCHER); // after the kiosk became HOME
  }

  if (opts.keyboardApk) {
    r.step('Keyboard');
    phase({ step: 'apk', apk: 'keyboard', stage: 'copy' });
    const out = await r.tryInstall('keyboard', opts.keyboardApk, false, () => { phase({ step: 'apk', apk: 'keyboard', stage: 'install' }); });
    if (isDowngrade(out)) r.detail('a newer keyboard is already there: kept');
    else if (!/Success/.test(out)) throw new Error(`installing keyboard failed: ${out.trim()}`);
    const ime = (await r.try('ime list -a -s')).split(/\r?\n/).map((l) => l.trim()).find((l) => l && !l.includes('baidu'));
    if (ime) {
      await r.run(`ime enable ${q(ime)}`);
      await r.run(`ime set ${q(ime)}`);
      await r.try(`pm disable-user --user 0 ${BAIDU_IME}`);
    }
  }

  phase({ step: 'prefs' });
  if (opts.timezone) {
    if (!/^[A-Za-z0-9_+\-/]+$/.test(opts.timezone)) throw new Error(`bad time zone ${opts.timezone}`);
    r.step(`Time zone ${opts.timezone}`);
    await r.run('settings put global auto_time_zone 0');
    await r.run(`service call alarm 3 s16 ${q(opts.timezone)}`);
    // Kept by the root helper (v4): Aqara's SystemManager resets the zone at every boot (frames/aqara-s1-plus/docs/install.md).
    await r.run(`setprop persist.s1kiosk.timezone ${q(opts.timezone)}`);
  }
  if (opts.locale && !/^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$/.test(opts.locale)) throw new Error(`bad locale ${opts.locale}`);
  if (opts.locale) {
    r.step(`Language ${opts.locale}`);
    await r.run(`settings put system system_locales ${q(opts.locale)}`); // read at boot; the app applies it now
  }
  if (opts.clock24 !== undefined) {
    r.step(`${opts.clock24 ? '24' : '12'}-hour clock`);
    await r.run(`settings put system time_12_24 ${opts.clock24 ? 24 : 12}`);
  }

  phase({ step: 'start' });
  r.step('Start the kiosk');
  await startApp(r, opts, S1_KIOSK);

  let switched: SwitchResult | undefined;
  if (sw) {
    // Before the Wi-Fi: joining a network can restart the app, and the sign-in shows the dashboard at once.
    let carried = { signIn: sw.signIn, apiKey: sw.apiKey };
    if (sw.signIn === 'carry' || sw.apiKey === 'carry') {
      r.step('Sign-in and encryption key to the new app');
      carried = await handBackSecrets(p, sw, (d) => r.detail(d), sleep);
    }
    await openApiPort(p, sw, (d) => r.detail(d));
    const settled = (c: Carried): SwitchResult['signIn'] => (c === 'carry' ? 'lost' : c);
    let wifi: SwitchResult['wifi'] = sw.wifi === 'resend' ? 'lost' : sw.wifi;
    if (sw.secret) {
      r.step('Saved Wi-Fi to the new app');
      if (await resendWifi(p, sw.secret, (d) => r.detail(d), sleep)) wifi = 'resent';
    }
    switched = { dataKept: sw.dataKept, signIn: settled(carried.signIn), apiKey: settled(carried.apiKey), wifi, ssid: sw.ssid, notes: sw.notes };
  }

  const fastStart = await compileInBackground(r, S1_KIOSK, opts.kioskApk);

  // A factory-fresh panel has no Wi-Fi yet (no wlan0), and one unplugged by now doesn't say: not an error, the app is on it.
  const m = /inet (\d+\.\d+\.\d+\.\d+)/.exec(await r.try('ip -4 -o addr show wlan0 2>/dev/null').catch(() => ''));
  return { ...(m?.[1] ? { ip: m[1] } : {}), ...(switched ? { switched } : {}), ...(fastStart ? { fastStart } : {}) };
}

const KEYBOARD_PKG = 'rkr.simplekeyboard.inputmethod';
const HOME_QUERY = 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME';

/** What undo did with Glassworks itself, from the exit status of each step. */
export interface UndoResult {
  /** disabled: kept for its Wi-Fi, or Android would not remove it. running: Android would not disable it either. */
  app: 'removed' | 'disabled' | 'running';
  /** One plain sentence for the user. */
  note: string;
  /** Android settings the frame agent had changed that Undo couldn't confirm are back: Done names them. */
  left?: UsbUndoLeft[];
}

/** Android's network check ("Block Aqara cloud" turns it off) and its 7-day adb key limit: glassworks_agent.sh, 0 for both. */
const NETWORK_CHECK = 'captive_portal_mode';
const KEY_LIMIT = 'adb_allowed_connection_time';
const BLOCK_PROP = 'persist.glassworks.aqara_block';
const BLOCK_STATUS = 'sys.glassworks.aqara.block';
/** How often Undo looks, a second apart, whether the agent has put the network check back (its loop takes 3 s or more). */
const BLOCK_TRIES = 20;
/** The same after a first look that failed. */
const BLOCK_RETRIES = 6;
/** Looks before an `off` counts that the agent already said before the switch went off: it may be in a loop that read `on`. */
const BLOCK_SETTLE = 8;
/** No look at the network check takes longer, however slow each answer is. */
const LOOK_MS = 30_000;
/** One of these commands takes no longer; without an answer the setting counts as not confirmed. */
const SETTING_MS = 10_000;

const limited = async (p: PanelShell, cmd: string, until = Infinity) => {
  const ms = Math.min(SETTING_MS, until - Date.now());
  if (ms <= 0) throw new Error(`no time left for: ${cmd}`);
  const ctrl = new AbortController();
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      p.run(cmd, ctrl.signal),
      new Promise<never>((_, reject) => { timer = setTimeout(() => { reject(new Error(`no answer to: ${cmd}`)); ctrl.abort(); }, ms); }),
    ]);
  } finally {
    clearTimeout(timer);
  }
};
const readGlobal = async (p: PanelShell, key: string, until?: number) => {
  const r = await limited(p, `settings get global ${key}`, until);
  if (r.code !== 0) throw new Error(`could not read ${key}`);
  return answer(r.out);
};
const readProp = async (p: PanelShell, key: string, until?: number) => {
  const r = await limited(p, `getprop ${key}`, until);
  if (r.code !== 0) throw new Error(`could not read ${key}`);
  return answer(r.out);
};

/**
 * One look at the network check, before Glassworks goes and once more when it's gone (`firstFailed`: the first one
 * wasn't confirmed). True: it is as it was before the agent's block, and nothing will turn it off again.
 *
 * The app writes the block's switch at every start and may have written `on` just now, with the agent not having seen
 * it yet. So a switch that is on always goes off, whatever the agent and the value say. Then the agent, which alone knows
 * the old value, puts it back. It says off even if that failed, so the value decides: a check still 0 isn't confirmed.
 * A 0 without the block could be the owner's own, so Undo never writes the value itself.
 */
async function networkCheckBack(p: PanelShell, sleep: (ms: number) => Promise<void>, firstFailed = false): Promise<boolean> {
  const until = Date.now() + LOOK_MS;
  try {
    const on = !['', 'off'].includes(await readProp(p, BLOCK_PROP, until));
    const status = await readProp(p, BLOCK_STATUS, until);
    const back = async () => await readGlobal(p, NETWORK_CHECK, until) !== '0';
    // never set, the switch counts as on: then the agent's word says whether the block is
    if (!on && (['', 'off'].includes(status) || await back())) return await back();
    if ((await limited(p, `setprop ${BLOCK_PROP} off`, until)).code !== 0) return false;
    if (status === '') return await back(); // no agent has run since the panel started
    const settle = status === 'off' ? BLOCK_SETTLE : 1;
    const tries = Math.max(settle, firstFailed ? BLOCK_RETRIES : BLOCK_TRIES);
    for (let i = 1; i <= tries; i++) {
      await sleep(1000);
      if (i >= settle && await readProp(p, BLOCK_STATUS, until) === 'off') return await back();
    }
  } catch { /* not confirmed */ }
  return false;
}

/** Android's own limit again (unset), as install.sh --undo does. Any other value than the agent's 0 stays. False: not confirmed. */
async function keyLimitBack(p: PanelShell): Promise<boolean> {
  try {
    if (await readGlobal(p, KEY_LIMIT) !== '0') return true;
    await limited(p, `settings delete global ${KEY_LIMIT}`);
    return await readGlobal(p, KEY_LIMIT) !== '0';
  } catch {
    return false;
  }
}

/** What the agent says before it sleeps for good (tools/radio/glassworks_agent.sh): only a restart of the panel helps then. */
export const AGENT_GAVE_UP: readonly string[] = ['giving up after repeated failures', 'unknown mode'];

/** The boot writer's states that say by themselves that boot is whole: it never ran, or read boot back as an image it knows. */
export const BOOT_WRITER_WHOLE: readonly string[] = ['', 'restored', 'installed'];
/**
 * The boot writer's codes (tools/root/glassworks_bootwriter.sh) after which a restart is harmless: that run wrote nothing, or
 * boot was read back as the image it had written. Every other code holds, new ones too: after some of them boot may be torn
 * (GW_BW_RECOVER, GW_BW_UNEXPECTED_BOOT, GW_BW_BACKUP_MISMATCH), holds something nobody can name (GW_BW_BOOT_CHANGED), or
 * couldn't be read, and then the panel wouldn't come up again. A test reads the codes from the script.
 */
export const BOOT_WRITER_RESTART_SAFE: readonly string[] = [
  // stopped before the write
  'GW_BW_MAKE_DIR', 'GW_BW_NO_APP', 'GW_BW_MISSING_FILE', 'GW_BW_WORK_SPACE', 'GW_BW_UNPACK', 'GW_BW_NO_VERIFIER', 'GW_BW_PAD',
  'GW_BW_SPACE', 'GW_BW_STAGED', 'GW_BW_BACKUP_WRITE', 'GW_BW_STORE_SIGNATURE', 'GW_BW_SAVE_STATE',
  'GW_BW_NO_BUNDLE', 'GW_BW_NO_SIGNATURE', 'GW_BW_COPY_SIGNATURE', 'GW_BW_VERIFY_BUNDLE', 'GW_BW_NOT_PATCHED', 'GW_BW_NO_LOADER',
  'GW_BW_NO_SERVICES', 'GW_BW_PATCH_FAILED', 'GW_BW_UPGRADE_FAILED', 'GW_BW_TOO_LARGE', 'GW_BW_READ_PATCH', 'GW_BW_PART_CHANGED',
  'GW_BW_HEADER_CHANGED', 'GW_BW_RAMDISK_CHANGED', 'GW_BW_MISSING_PATCH',
  // boot read back as the image written
  'GW_BW_NOT_BOOTED', 'GW_BW_RESTART_STATE',
];
/**
 * Whether the boot writer lets the panel restart. Its record names why it ended by a code on the second line. Any other
 * state may still write, and a record Kiln can't read, or that is about another state, says nothing: then it holds.
 */
export async function bootWriterAllowsRestart(run: (cmd: string) => Promise<{ out: string; code: number }>): Promise<boolean> {
  const said = (await run('getprop sys.s1kiosk.bootwriter.status')).out.trim();
  if (BOOT_WRITER_WHOLE.includes(said)) return true;
  if (!['error', 'refused', 'waiting'].includes(said)) return false;
  const record = await run('cat /data/glassworks-pub/boot-writer');
  const [first = '', second = ''] = record.out.split(/\r?\n/);
  const code = /^(GW_BW_[A-Z_]+)(?: |$)/.exec(second)?.[1];
  return record.code === 0 && first.startsWith(`${said} `) && code !== undefined && BOOT_WRITER_RESTART_SAFE.includes(code);
}

/**
 * install.sh --undo: Aqara's apps, launcher, DND, keyboard and radio/cloud services back, and Glassworks
 * removed or disabled. The kiosk is a device admin, and Android refuses to disable or uninstall an active admin,
 * so it first asks the app to drop that and waits until it has. Ends by checking that HOME really is
 * Aqara's launcher again, and throws if not (rather than claiming success with the kiosk on screen),
 * unless Glassworks could not be turned off: then it is still a HOME app, and the result says so.
 * HOME being Aqara's says nothing about Glassworks, so the result says what happened to it.
 */
export async function unprovision(
  p: PanelShell,
  onStep: GiveBackProgress = () => {},
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((r) => setTimeout(r, ms)),
  radioMs = RADIO_OFF_MS,
  radioPollMs = RADIO_POLL_MS,
  radioFwMs = RADIO_FW_MS,
): Promise<UndoResult> {
  const r = new Steps(p, onStep);
  // Restore radio mode to off (restarting glassworks_agent) and flash Aqara stock RCP firmware if non-stock was loaded.
  const radio = await restoreRadioOff(p, r, sleep, {
    restartAgent: true,
    stockFirmware: { appPackage: PKG, fwTimeoutMs: radioFwMs, gaveUp: AGENT_GAVE_UP },
    mayRestart: bootWriterAllowsRestart,
    app: PKG,
    timeoutMs: radioMs,
    pollMs: radioPollMs,
  });
  onStep('Removing Glassworks\' device admin', undefined, `controller-${radio}`);
  const adminGone = await dropAdmin(p, sleep, S1_KIOSK);
  r.detail(adminGone ? 'device admin removed' : 'device admin still active: removing the app may fail');

  r.step('Bringing back Aqara\'s apps');
  for (const pkg of DEBLOAT) await r.enable(pkg);
  await r.enable(LAUNCHER);
  // after the launcher is enabled again: set-home-activity fails on a disabled package
  await r.try(`cmd package set-home-activity ${AQARA_HOME}`);
  await r.try('service call A_device_control 7 i32 1 i32 0');
  await r.try(`pm enable ${BAIDU_IME}`);
  await r.try(`ime set ${BAIDU_IME}/.ImeService`);

  r.step('Putting back Android\'s network check');
  const checkBack = await networkCheckBack(p, sleep);

  r.step('Removing Glassworks');
  await r.try(`am force-stop ${PKG}`);
  // Android 10 forgets every Wi-Fi network an app saved when the app is uninstalled, and Glassworks
  // saves the panel's Wi-Fi itself. Then it is disabled instead, which keeps the network.
  const wifi = await panelWifi(p);
  const disable = async () => {
    const d = await p.run(`pm disable-user --user 0 ${PKG}`);
    if (d.code !== 0) r.detail(`could not disable Glassworks (${d.out.trim() || `exit ${d.code}`})`);
    return d.code === 0;
  };
  const removed: UndoResult = { app: 'removed', note: 'Glassworks is removed.' };
  // pm refuses to disable a package that isn't there: an earlier undo that stopped at the HOME check
  // removed it. Only a listing that worked can say it's gone.
  const notOff = async (): Promise<UndoResult> => {
    const l = await p.run(`pm list packages ${PKG}`);
    return l.code === 0 && !l.out.split(/\r?\n/).some((x) => x.trim() === `package:${PKG}`)
      ? removed
      : { app: 'running', note: 'Android would not turn Glassworks off. It is still installed, so the panel may start it again or ask which home screen to use.' };
  };
  let result: UndoResult;
  if (wifiAtRisk(wifi)) {
    const net = `the panel's Wi-Fi${wifi.ssid ? ` (${wifi.ssid})` : ''}`;
    if (await disable()) {
      r.detail(wifi.owner === 'kiosk'
        ? `kept Glassworks installed but disabled: it saved ${net}, and Android forgets that network when Glassworks is uninstalled`
        : `kept Glassworks installed but disabled: the installer can't tell who saved ${net}, and if Glassworks did, Android forgets it when Glassworks is uninstalled`);
      result = { app: 'disabled', note: 'Glassworks is installed but turned off, so the panel keeps its Wi-Fi.' };
    } else result = await notOff();
  } else if (/Success/.test(await r.try(`pm uninstall ${PKG}`))) {
    result = removed;
  } else if (await disable()) {
    // the app restarts itself (foreground service): uninstall, or at least disable it
    r.detail('could not uninstall Glassworks; disabled it instead');
    result = { app: 'disabled', note: 'Android would not remove Glassworks, so it is turned off instead.' };
  } else result = await notOff();
  if ((await r.try(`pm list packages ${KEYBOARD_PKG}`)).includes(`package:${KEYBOARD_PKG}`)) {
    await r.try(`pm uninstall ${KEYBOARD_PKG}`);
  }
  // Glassworks sets the block itself, so it can be on again until the app is gone: look once more. The key limit last: the
  // agent sets it whenever it starts, and Undo may have restarted it for the radio.
  const left: UsbUndoLeft[] = [];
  if (!(await networkCheckBack(p, sleep, !checkBack))) left.push({ what: 'network-check', why: 'unconfirmed' });
  if (!(await keyLimitBack(p))) left.push({ what: 'adb-key-timeout', why: 'unconfirmed' });
  for (const x of left) r.detail(`not confirmed: ${x.what}`);
  if (left.length) result = { ...result, left };
  // ha_master is Aqara's cloud link, which the kiosk blocked; the radio services it kept stopped
  for (const svc of AQARA_SERVICES) await r.try(`setprop ctl.start ${svc}`);

  r.step('Checking the panel opens Aqara\'s home screen');
  const home = (await r.try(HOME_QUERY)).trim().split(/\r?\n/).pop() ?? '';
  if (home.startsWith(`${LAUNCHER}/`)) {
    await r.try('am start -a android.intent.action.MAIN -c android.intent.category.HOME');
    return result;
  }
  // Glassworks still enabled is still a HOME app, so HOME is the chooser (or Glassworks): the result
  // says that, not the HOME error.
  if (result.app === 'running') return result;
  throw new Error(`the panel's home screen is still ${home || 'unknown'}, not Aqara's launcher`);
}
