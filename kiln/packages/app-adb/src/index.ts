// Glassworks over adb, the steps that are the same on every frame: install the APK, grant what adb's
// shell can grant, start the app with the Home Assistant URL, read its version, and take back its
// device admin before it is removed. Each frame's recipe adds its own steps around these
// (frames/<id>/installer). The same "try" (never fails) vs "run" (must succeed) split as the
// reference CLI's install.sh.
import type { PanelShell } from '@glassworks/adb';
import { ImprovSerialClient } from '@glassworks/improv-serial';
import { answer, answerLines, firstLine } from './answer';
import { apkCertificates } from './apk';
import { apkIsa, prepare, type FastStartJob } from './fastStart';
import { ConnectionEnded, ReadTimeout, mustAnswer } from './limits';

export { answer, answerLines, firstLine } from './answer';
export { canJudge, readFastStart, type FastStart, type FastStartJob } from './fastStart';

/**
 * Which app the steps below act on: its package, the activity adb starts it with (and whose extras
 * it trusts from adb), and its device admin if it has one. Each frame names its own app, in its
 * installer (frames/<id>/installer).
 */
export interface AppId { package: string; activity: string; admin?: string }

/** The app's ImprovAdbServer socket (ImprovSerialServer.SOCKET). */
export const IMPROV_SOCKET = 'localabstract:s1kiosk_improv';

/** A step heading, or with an empty step, a detail line under it. */
export type StepFn = (step: string, detail?: string) => void;

/** Shell-quotes one argument (single quotes). */
export function q(s: string): string {
  return `'${s.replace(/'/g, `'\\''`)}'`;
}

/** Android refused an APK because the app on the device is newer. It checks this before the signing key. */
export const isDowngrade = (pmOut: string): boolean => pmOut.includes('INSTALL_FAILED_VERSION_DOWNGRADE');

/** The app on the device has another signing key than the APK, so Android will never update it from this one. */
export class OtherKey extends Error {
  constructor(readonly there: string) {
    super(`Install the build ${there} came from, or run Undo first and then install again. Android can't update it from this one, because it was signed with another key. Your settings are still there; Undo removes them.`);
  }
}

/** What to do first when an agent may be writing the radio's firmware. */
export const LEAVE_ON = 'Leave the panel on and plugged in, then try again in a few minutes.';

/** Commands on the device, with the step log. */
export class Steps {
  /**
   * `radioAgent`: a frame agent on this device writes its radio's firmware by itself, right after a start too. Then a stop
   * may say "restart" or "check the cable" only when that agent is known not to run (RadioStop's rule).
   */
  constructor(readonly p: PanelShell, private readonly onStep: StepFn = () => {}, private readonly radioAgent = false) {}

  /** How a stop that lost the connection begins. */
  private lost(usual: string): string { return this.radioAgent ? LEAVE_ON : usual; }
  /** A read that got no answer in time, with the same beginning. */
  private slow<E>(e: E): E | ReadTimeout {
    return this.radioAgent && e instanceof ReadTimeout ? new ReadTimeout(e.cmd, 0, `${LEAVE_ON} The panel didn't answer in time (${e.cmd}).`) : e;
  }
  step(s: string) { this.onStep(s); }
  detail(s: string) { this.onStep('', s); }
  /** Must succeed. */
  async run(cmd: string): Promise<string> {
    const r = await this.p.run(cmd);
    if (r.code !== 0) throw new Error(`panel command failed (${r.code}): ${cmd}\n${r.out.trim()}`);
    return r.out;
  }
  /** Never fails (idempotent steps such as re-granting). */
  async try(cmd: string): Promise<string> {
    return (await this.p.run(cmd)).out;
  }
  async install(name: string, apk: Uint8Array, grant: boolean, pushed?: () => void, copying?: (done: number, total: number) => void) {
    const out = await this.tryInstall(name, apk, grant, pushed, copying);
    if (!/Success/.test(out)) throw new Error(`installing ${name} failed: ${out.trim()}`);
  }
  /**
   * Installs Glassworks over the one that is there, if any: `pm install -r` keeps its data and settings. When the one there
   * is newer, Android refuses, and that one stays: its version is the answer. Nothing is ever uninstalled here. Either way
   * Android can open the app when this returns ([ensureOn]). `the`: the device in the errors.
   */
  async installOrKeep(name: string, apk: Uint8Array, grant: boolean, app: AppId,
    o: { the?: string; pushed?: () => void; copying?: (done: number, total: number) => void } = {}): Promise<string | undefined> {
    const the = o.the ?? 'the panel';
    const there = async () => { const v = await kioskVersion(this.p, undefined, app).catch(() => undefined); return v && `Glassworks ${versionName(v)}`; };
    const full = async (why: string) => {
      const kept = await there();
      return new Error(`Free up space on ${the}, then try again. There's no room for Glassworks (${why}).${kept ? ` ${kept} and its settings are still there.` : ''}`);
    };
    let out: string;
    try { out = await this.tryInstall(name, apk, grant, o.pushed, o.copying); } catch (e) {
      throw e instanceof Error && /no space left|ENOSPC/i.test(e.message) ? await full(e.message) : e;
    }
    if (/Success/.test(out) || isDowngrade(out)) {
      const kept = isDowngrade(out) ? await this.keepNewer(apk, app) : undefined;
      await this.ensureOn(app, the);
      return kept;
    }
    const why = out.trim();
    if (/INSUFFICIENT_STORAGE/.test(out)) throw await full(why);
    const kept = await there();
    if (/UPDATE_INCOMPATIBLE/.test(out)) throw new OtherKey(kept ?? 'the Glassworks on it');
    throw new Error(`Try again. Android couldn't ${kept ? 'update' : 'install'} Glassworks (${why}).${kept ? ` ${kept} and its settings are still there.` : ''}`);
  }
  /**
   * After a refused downgrade: the version of the app that stays. Read-only. Throws [OtherKey] when it has another key:
   * kept, it could never be updated from here.
   */
  async keepNewer(apk: Uint8Array, app: AppId): Promise<string> {
    const p = mustAnswer(this.p);
    const { there, alike } = await (async () => {
      const v = await kioskVersion(p, undefined, app);
      return { there: v, alike: v && await sameSigner(p, app, apk) };
    })().catch((e: unknown) => {
      throw e instanceof ConnectionEnded ? new Error(`${this.lost('Check the cable, then try again.')} The connection ended before Kiln could tell whether the newer Glassworks can stay (${e.cmd}).`, { cause: e }) : this.slow(e);
    });
    if (!there) throw new Error(`${this.lost('Reconnect the device, then try again.')} Kiln couldn't read which Glassworks is on it.`);
    const version = versionName(there);
    if (alike === false) throw new OtherKey(`Glassworks ${version}`);
    this.detail(`Glassworks ${version} is already there, newer than this one: kept${alike ? '' : ' (its signing key could not be compared)'}`);
    return version;
  }
  /**
   * Makes sure that Android can open the app, before anything of the maker's is turned off for it: installed and turned on
   * for the main user, read as an exact line. Our own Undo turns the app off where it can't remove it, and neither a kept
   * newer app nor, on Android 8.1 to 11, `pm install -r` turns it on again. Then Kiln does, for this package only, and
   * reads it back. Throws unless Android says that it is on: a lost answer is never a yes.
   */
  async ensureOn(app: AppId, the = 'the panel'): Promise<void> {
    const p = mustAnswer(this.p), pkg = app.package;
    const listed = async (on: boolean) => {
      const cmd = `pm list packages ${on ? '-e ' : ''}--user 0 ${pkg}`;
      const r = await p.run(cmd);
      if (r.code !== 0) throw new Error(`${cmd}: ${firstLine(r.out) || `exit ${r.code}`}`);
      return answerLines(r.out).includes(`package:${pkg}`);
    };
    let said = '';
    const ask = async (cmd: string) => { const r = await p.run(`${cmd} --user 0 ${pkg}`); said = firstLine(r.out) || `exit ${r.code}`; };
    try {
      if (await listed(true)) return;
      if (!(await listed(false))) await ask('pm install-existing');
      if (!(await listed(true))) await ask('pm enable');
      if (await listed(true)) { this.detail('Glassworks was turned off: on again'); return; }
    } catch (e) {
      if (e instanceof ReadTimeout) throw this.slow(e);
      throw new Error(`${this.lost('Check the cable, then try again.')} Kiln couldn't tell whether Glassworks is turned on (${e instanceof Error ? e.message : String(e)}), so it stopped before changing any of ${the}'s own apps.`, { cause: e });
    }
    const first = this.radioAgent && await agentMayRun(p) ? LEAVE_ON : `Restart ${the}, then try again.`;
    throw new Error(`${first} Android keeps Glassworks turned off (${said}), so Kiln stopped before changing any of ${the}'s own apps. If that doesn't help, turn it on from a computer: adb shell pm enable --user 0 ${pkg}`);
  }
  /**
   * pm install -r; returns pm's output either way (the caller decides what a failure means), and throws without an exit
   * code: the connection ended, so nobody knows whether Android did it. `pushed`: the APK is on the
   * device. `copying`: bytes copied so far, while it goes over.
   */
  async tryInstall(name: string, apk: Uint8Array, grant: boolean, pushed?: () => void, copying?: (done: number, total: number) => void): Promise<string> {
    const tmp = `/data/local/tmp/${name}.apk`;
    try {
      await this.p.push(tmp, apk, 0o644, copying);
      pushed?.();
      const { out, code } = await this.p.run(`pm install -r ${grant ? '-g ' : ''}${tmp}`);
      if (code < 0 && !/Success/.test(out)) throw new Error(`${this.lost('Check the cable, then try again.')} The connection ended during the install, so Kiln couldn't tell whether the app is on the device.`);
      return out;
    } finally {
      await this.try(`rm -f ${tmp}`).catch(() => {}); // the device may be gone: what stopped it is the error to show
    }
  }
  /** debloat.sh op disable: skip packages the firmware already disabled itself (state 2). */
  async disable(pkg: string) {
    const listed = await this.try(`pm list packages -d ${pkg}`);
    if (listed.split(/\r?\n/).some((l) => l.trim() === `package:${pkg}`)) { this.detail(`already   ${pkg} (disabled)`); return; }
    const r = await this.p.run(`pm disable-user --user 0 ${pkg}`);
    this.detail(`${r.code === 0 ? 'disabled ' : 'skip/err '} ${pkg}`);
  }
  async enable(pkg: string) {
    const r = await this.p.run(`pm enable ${pkg}`);
    this.detail(`${r.code === 0 ? 'enabled  ' : 'skip/err '} ${pkg}`);
  }
}

/**
 * Glassworks' version on the device, from `dumpsys package` (read-only); undefined when it isn't
 * installed. `signal` cancels the read.
 */
export async function kioskVersion(p: PanelShell, signal: AbortSignal | undefined, app: AppId): Promise<{ name?: string; code: number } | undefined> {
  const dump = (await p.run(`dumpsys package ${app.package}`, signal)).out;
  const code = /versionCode=(\d+)/.exec(dump)?.[1];
  const name = /versionName=(\S+)/.exec(dump)?.[1];
  return code ? { name: name === 'null' ? undefined : name, code: Number(code) } : undefined;
}

/** How a version is named: some builds have only a number. */
const versionName = (v: { name?: string; code: number }) => v.name ?? `build ${v.code}`;

/**
 * Whether the installed app was signed with [apk]'s key. `dumpsys package` prints the hash of its certificate (AOSP
 * PackageSignatures, Signature.hashCode: Java's Arrays.hashCode of the DER), and the APK names the certificate itself.
 * Undefined when either doesn't say, or names several. Android's downgrade check comes before its key check, so a
 * refused older APK says nothing about the key (PackageManagerService, Android 8.1).
 */
export async function sameSigner(p: PanelShell, app: AppId, apk: Uint8Array): Promise<boolean | undefined> {
  const dump = (await p.run(`dumpsys package ${app.package}`)).out;
  const own = dump.split(`Package [${app.package}]`).at(1) ?? '';
  // `signatures=PackageSignatures{<id> [<hash>]}`, or from Android 9 `{<id> version:<n>, signatures:[<hash>], past signatures:[]}`
  const line = own.split('\n').map((l) => l.trim()).find((l) => l.startsWith('signatures=PackageSignatures{')) ?? '';
  const from = line.indexOf('['), to = line.indexOf(']', from);
  const there = line.slice(from + 1, Math.max(from + 1, to)); // cut off before the `]`: part of a hash isn't one
  if (from < 0 || !there || [...there].some((c) => !'0123456789abcdef'.includes(c))) return undefined;
  const certs = apkCertificates(apk);
  if (certs.length !== 1) return undefined;
  return certs.some((cert) => (cert.reduce((h, b) => (Math.imul(31, h) + ((b << 24) >> 24)) | 0, 1) >>> 0).toString(16) === there);
}

/**
 * Whether Android still has [pkg], turned off or not. Read-only. For an app it doesn't have, `pm path` prints nothing and
 * exits 1 (or 0). Everything else throws: an error it prints, or no exit code at all (-1), which is what a lost
 * connection looks like. An empty answer alone must never pass for "removed".
 */
export async function isInstalled(p: PanelShell, pkg: string): Promise<boolean> {
  const r = await p.run(`pm path ${pkg}`);
  const lines = answerLines(r.out);
  if (r.code === 0 && lines.some((l) => l.startsWith('package:'))) return true;
  if ((r.code === 0 || r.code === 1) && !lines.length) return false;
  const why = r.code < 0 ? 'the connection ended' : lines.at(0) ?? `exit ${r.code}`;
  throw new Error(`Could not check whether ${pkg} is still installed (${why}). Reconnect and try again.`);
}

export async function deviceInfo(p: PanelShell): Promise<{ model: string; sdk: string }> {
  const model = (await p.run('getprop ro.product.model')).out.trim();
  const sdk = (await p.run('getprop ro.build.version.sdk')).out.trim();
  return { model, sdk };
}

/**
 * Whether the app may draw over other apps, from `appops get <package> SYSTEM_ALERT_WINDOW`. A "Uid mode:" line, when
 * there is one, overrides the package's own (AppOpsService); "No operations." means nobody allowed it.
 */
export function overlayAllowed(out: string): boolean {
  const uid = /^Uid mode: SYSTEM_ALERT_WINDOW: (\w+)/m.exec(out)?.[1];
  return (uid ?? /^\s*SYSTEM_ALERT_WINDOW: (\w+)/m.exec(out)?.[1]) === 'allow';
}

/**
 * What the app asks for that adb's shell can grant: microphone and camera (runtime permissions),
 * secure settings and the language (development permissions), the overlay, and the device admin
 * it locks the screen with. Each is a `try`: a device that refuses one still gets the rest, and
 * a refused `pm grant` or overlay is noted in the technical log. The overlay is read back, since `appops set` can
 * exit 0 without it: the app needs it for the code Manage asks for and, on Android 10, to change Wi-Fi.
 */
export async function grantPermissions(r: Steps, app: AppId): Promise<void> {
  const pkg = app.package;
  r.step('Permissions');
  const grant = async (perm: string) => {
    const res = await r.p.run(`pm grant ${pkg} android.permission.${perm}`);
    if (res.code !== 0 || /Exception|Error/i.test(res.out)) r.detail(`${perm}: not granted (${res.out.trim().split('\n')[0] || `exit ${res.code}`})`);
  };
  await grant('RECORD_AUDIO');
  await grant('CAMERA');
  await grant('WRITE_SECURE_SETTINGS');
  const set = (await r.try(`appops set ${pkg} SYSTEM_ALERT_WINDOW allow`)).trim().split('\n')[0];
  if (!overlayAllowed(await r.try(`appops get ${pkg} SYSTEM_ALERT_WINDOW`))) {
    r.detail(`SYSTEM_ALERT_WINDOW: not allowed (${set || 'Android says it is still off'})`);
  }
  await grant('CHANGE_CONFIGURATION');   // language from the installer
  if (app.admin) await r.try(`dpm set-active-admin ${app.admin}`);
}

/**
 * Apps that may take the screen from ours, by package: installed by a person (not in the system image), and either a
 * home screen or one that starts at boot and may draw over other apps (from Android 10 a boot receiver needs that to
 * open a screen). Read-only, and never fails: `known` (ours and the maker's) are left out. Nothing here disables them,
 * since only the person knows whether they still want one.
 */
export async function otherLaunchers(r: Steps, app: AppId, known: readonly string[] = []): Promise<string[]> {
  const lines = async (cmd: string) => (await r.try(cmd)).split(/\r?\n/).map((l) => l.trim());
  const components = async (cmd: string) => new Set((await lines(cmd)).flatMap((l) => /^([\w.]+)\/[\w.$]+$/.exec(l)?.[1] ?? []));
  const own = (await lines('pm list packages -3 -e')).flatMap((l) => /^package:([\w.]+)$/.exec(l)?.[1] ?? []);
  const homes = await components('cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME');
  const boots = await components('cmd package query-receivers --brief -a android.intent.action.BOOT_COMPLETED');
  const overlays = new Set(await lines('cmd appops query-op SYSTEM_ALERT_WINDOW allow'));
  const found = own.filter((p) => p !== app.package && !known.includes(p) && (homes.has(p) || (boots.has(p) && overlays.has(p)))).sort();
  if (found.length) {
    r.step('Other launchers');
    for (const p of found) r.detail(`${homes.has(p) ? 'home screen' : 'starts at boot'}: ${p} (left as it is)`);
  }
  return found;
}

/** Starts the app, handing it the Home Assistant URL and the language when given. */
export async function startApp(r: Steps, opts: { haUrl?: string; locale?: string }, app: AppId): Promise<void> {
  const extras = [opts.haUrl ? `--es url ${q(opts.haUrl)}` : '', opts.locale ? `--es set_locale ${q(opts.locale)}` : ''].filter(Boolean);
  await r.run(`am start -n ${app.activity}${extras.length ? ` ${extras.join(' ')}` : ''}`);
}

/** How long the device may take to answer when a job is started: only that is waited for. */
const START_MS = 10_000;

/** What the compile needs free to start, in kB: the update service's own limit (frame-agent/glassworks_update.sh). */
const COMPILE_MIN_KB = 300 * 1024;

/**
 * Compiles the app's start path on the device, as the frame agent does after an update: a plain `pm install` compiles
 * nothing, and Android's own optimizer waits for an idle night that a wall panel rarely has
 * (docs/research/art-start-path.md). The app's baseline profile is written first, since that is what it compiles.
 *
 * Runs on the device by itself, after this returns: nothing waits for it, and it goes on once Kiln lets go of adb. It
 * starts after the app's first seconds and once there is memory for it (up to about 3 minutes), and Android runs it at
 * background priority. A device that loses power first just stays as it was, until its next update. Never fails: a device
 * that is unplugged, or doesn't answer in time (`limit`, one for each command, told which one starts the job), has no job, and its install stays a success.
 * Android 6 compiles the whole app as it installs it, so it is skipped there. The result is in logcat, tag `Kiln`.
 *
 * `installed`: the APK that went on, or an earlier job for it. The answer is what readFastStart needs to look, once
 * it is through, at what Android really prepared; none when no job was started.
 */
export async function compileInBackground(r: Steps, app: AppId, installed: Uint8Array | FastStartJob, limit?: (starts: boolean) => AbortSignal): Promise<FastStartJob | undefined> {
  const ask = async (cmd: string, starts = false) => {
    const own = new AbortController();
    const timer = limit ? undefined : setTimeout(() => { own.abort(new Error('the device didn\'t answer in time')); }, START_MS);
    const signal = limit?.(starts) ?? own.signal;
    signal.throwIfAborted();
    const late = new Promise<never>((_, no) => { signal.addEventListener('abort', () => { no(signal.reason as Error); }, { once: true }); });
    const answered = r.p.run(cmd, signal);
    answered.catch(() => {}); // after the limit nobody waits for it
    try { return await Promise.race([answered, late]); } finally { clearTimeout(timer); }
  };
  const sdk = Number(answer(await ask('getprop ro.build.version.sdk').then((x) => x.out, () => '')));
  if (!(sdk >= 24)) return undefined;
  const job = [
    'i=0',
    `while sleep 20; m=$(sed -n "s/^MemAvailable: *\\([0-9]*\\) kB.*/\\1/p" /proc/meminfo); [ "\${m:-0}" -lt ${COMPILE_MIN_KB} ]; do i=$((i+1)); [ $i -lt 10 ] || { log -t Kiln "compile $$: skipped, low memory"; exit; }; done`,
    `am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n ${app.package}/androidx.profileinstaller.ProfileInstallReceiver`,
    `log -t Kiln "compile $$: $(cmd package compile -m speed-profile -f ${app.package} 2>&1)"`,
  ].join('; ');
  r.step('Compile the app in the background');
  // the job's process, and how long the device has been on: so Kiln can tell later that it ended, and not by a restart
  const res = await ask(`nohup sh -c ${q(job)} </dev/null >/dev/null 2>&1 & echo "$! $(cat /proc/uptime)"`, true).catch((e: unknown) => ({ out: '', code: e instanceof Error ? e.message : String(e) }));
  r.detail(res.code === 0 ? 'started on the device; it takes a few minutes' : `not started (${typeof res.code === 'number' ? `exit ${res.code}` : res.code})`);
  if (res.code !== 0) return undefined;
  const [, pid, uptime] = /^(\d+) (\d+\.?\d*)/m.exec(res.out) ?? [];
  const { isa, want } = installed instanceof Uint8Array ? { isa: apkIsa(installed), want: prepare(installed) } : installed;
  return { app, sdk, ...(isa ? { isa } : {}), at: Date.now(), ...(pid && uptime ? { pid: Number(pid), uptime: Number(uptime) } : {}), want };
}

/**
 * The Wi-Fi network the device is on, read-only, from `dumpsys wifi`'s `mWifiInfo` (Android 6 to 14 print it, quoted
 * from 10 on). Undefined when it isn't on one, or Android doesn't say: a frame with a reader of its own uses that.
 */
export async function wifiSsid(p: PanelShell, signal?: AbortSignal): Promise<{ ssid?: string }> {
  // up to the `, BSSID` that ends it, as printed: a network's name may hold spaces at its ends, commas and quotes
  const m = /mWifiInfo SSID: (?:"(.*?)"|(.*?)), BSSID/.exec((await p.run('dumpsys wifi', signal)).out);
  const ssid = m?.[1] ?? m?.[2];
  return ssid && ssid !== '<unknown ssid>' ? { ssid } : {};
}

/**
 * The person's language, time zone, 12- or 24-hour clock and the time itself, on a device whose app is already on (the standard flow's App step on a
 * frame whose install put the app on, issue 621). The same commands a frame's provisioning runs after an install, each a `try`: a vendor build
 * that refuses one still gets the rest. Then the app starts again with the language, which it applies itself.
 */
export async function applySettings(r: Steps, s: { locale?: string; timezone?: string; useTimeZoneAgent?: boolean; clock24?: boolean; now?: number }, app: AppId): Promise<void> {
  if (s.timezone && !/^[A-Za-z0-9_+\-/]+$/.test(s.timezone)) throw new Error(`bad time zone ${s.timezone}`);
  if (s.locale && !/^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$/.test(s.locale)) throw new Error(`bad locale ${s.locale}`);
  if (s.now !== undefined && !(Number.isSafeInteger(s.now) && s.now > 0)) throw new Error(`bad time ${s.now}`);
  // the clock, from this computer's, only when the device's is more than a minute off: one that never reached a time server
  // (no network yet, or none it can reach) starts in 1970. Its own network time takes over when it gets one
  if (s.now !== undefined) {
    const dev = Number((await r.try('date +%s')).trim());
    if (!Number.isFinite(dev) || Math.abs(dev * 1000 - s.now) > 60_000) {
      r.step('Clock');
      await r.try(`service call alarm 2 i64 ${s.now}`);
      r.detail(`now ${(await r.try('date')).trim() || 'unknown'}`);
    }
  }
  if (s.timezone) {
    r.step(`Time zone ${s.timezone}`);
    await r.try('settings put global auto_time_zone 0');
    await r.try(`service call alarm 3 s16 ${q(s.timezone)}`);
    if (s.useTimeZoneAgent) {
      // A rejected request must be visible without interrupting the other independent preferences.
      try {
        await r.run(`setprop persist.glassworks.timezone ${q(s.timezone)}`);
      } catch {
        r.detail('Could not save the time zone with the frame agent. Check the time zone on the panel.');
      }
    }
    r.detail(`now ${(await r.try('getprop persist.sys.timezone')).trim() || 'unknown'}`);
  }
  if (s.locale) {
    r.step(`Language ${s.locale}`);
    await r.try(`settings put system system_locales ${q(s.locale)}`); // Android 7 and later read it at boot; the app applies it now
  }
  if (s.clock24 !== undefined) {
    r.step(`${s.clock24 ? '24' : '12'}-hour clock`);
    await r.try(`settings put system time_12_24 ${s.clock24 ? 24 : 12}`);
  }
  r.step('Start the app');
  await startApp(r, { locale: s.locale }, app);
}

/** Whether Android still lists the app's device admin: by its component (pkg/cls), since a bare package also matches one that starts with it. */
const holdsAdmin = async (p: PanelShell, app: AppId) => (await p.run('dumpsys device_policy')).out.includes(`${app.package}/`);

/**
 * Android refuses to uninstall (or disable) an active device admin, and adb's shell can't remove one: Android 6's `dpm` has
 * no command for it, and from 7 on it takes only a `testOnly` app's. So the app is asked to drop it (`remove_admin`, on an
 * activity that only the shell may start), and this waits until it has. False if it still holds it after 30 s.
 *
 * It is asked again every 4 s: up to 1.3.0-beta.2 the app does nothing with the first one when that is what starts it.
 */
export async function dropAdmin(p: PanelShell, sleep: (ms: number) => Promise<void>, app: AppId): Promise<boolean> {
  for (let i = 0; i < 60; i++) {
    if (i % 8 === 0) await p.run(`am start -n ${app.activity} --ez remove_admin true`);
    if (!(await holdsAdmin(p, app))) return true;
    await sleep(500);
  }
  return false;
}

/** Nobody turned the app's device admin off on the device, so Android keeps the app. */
export class AdminKept extends Error {
  override name = 'AdminKept';
  constructor(name: string) { super(`Turn ${name} off under Device admin apps in the device's Settings, then run Undo again. Android doesn't remove it before that.`); }
}

/** How long Undo waits for someone to turn the device admin off. */
const BY_HAND_MS = 10 * 60_000;

/**
 * For an app that can't drop its device admin itself, such as one that crashes when it starts: opens Settings' list of device
 * admin apps on the device, and waits until someone has turned the app off there. False if nobody has after ten minutes.
 * Android 6 to 16 all let adb open the list, but not the app's own page in it. Without the list, Settings' Security page.
 */
export async function adminByHand(p: PanelShell, sleep: (ms: number) => Promise<void>, app: AppId): Promise<boolean> {
  const list = await p.run('am start -n com.android.settings/.DeviceAdminSettings');
  if (list.code !== 0 || /Error|Exception/.test(list.out)) await p.run('am start -a android.settings.SECURITY_SETTINGS');
  for (let ms = 0; ms < BY_HAND_MS; ms += 1000) {
    if (!(await holdsAdmin(p, app))) return true;
    await sleep(1000);
  }
  return false;
}

export const RADIO_OFF_MS = 90_000;
export const RADIO_POLL_MS = 1_000;
export const RADIO_FW_MS = 240_000;
export const RADIO_CMD_MS = 15_000;

export interface RestoreRadioOptions {
  /** Restart `glassworks_agent` after setting `persist.glassworks.radio_mode off` (for agents that read mode only at start). */
  restartAgent?: boolean;
  /** Also check `sys.glassworks.radio.fw` and flash `stock` via `files/radio/fw-request` if non-stock firmware is loaded. */
  stockFirmware?: {
    appPackage: string;
    fwTimeoutMs?: number;
    /** The last words of an agent that gave up, in any mode: it runs, but takes no request until it starts again. */
    gaveUp?: readonly string[];
  };
  /**
   * The reasons after which this frame's agent holds still with the mode off, until the mode changes or it starts again.
   * Undo then says to restart the panel. Name only those: an agent may be writing firmware again after any other error.
   */
  stoppedFor?: readonly string[];
  /** False while something else on the panel is being written, or went wrong in a way that a restart makes worse. Read-only. */
  mayRestart?: (run: (cmd: string) => Promise<{ out: string; code: number }>) => Promise<boolean>;
  /** Glassworks' package: whether an earlier Undo removed it, or turned it off, says what a left-over mode means. */
  app?: string;
  timeoutMs?: number;
  pollMs?: number;
  cmdTimeoutMs?: number;
}

const isRadioStatusOff = (status: string): boolean => status === 'ok off' || status.startsWith('ok off:');

const isStockFwStatus = (fw: string): boolean =>
  fw === '' || /^(?:idle|ok) stock\b/.test(fw) || /\b(?:restored|rolled back to) stock\b/.test(fw);

/**
 * Whether the frame agent runs, or may start any moment, read-only. Its service is `disabled`, so init.svc stays empty until
 * the first start, on a Glassworks boot image too: only without the loader's frame id does empty mean that none comes.
 */
async function agentMayRun(p: PanelShell): Promise<boolean> {
  try {
    const said = async (prop: string) => { const r = await p.run(`getprop ${prop}`); return r.code === 0 ? r.out.trim() : undefined; };
    const state = await said('init.svc.glassworks_agent');
    return state !== 'stopped' && !(state === '' && await said('ro.glassworks.frame.id') === '');
  } catch { return true; }
}

/**
 * What helps when Undo's radio step stops. The rule: the agent writes the radio's firmware by itself, also right after a
 * start, so nothing here may advise a restart or a look at the cable unless it is known not to be writing, nor about to.
 * `restart` and `reinstall` are for an agent that isn't there or has stopped for good, `flash` and `noImage` for one that runs
 * and was asked nothing; every other stop says to leave the panel on.
 */
const RADIO_ADVICE = {
  restart: 'Restart your panel, then try Undo again. Glassworks is still installed, and Undo checks the radio again first.',
  booting: 'Leave your panel on and plugged in until it has finished starting, then try Undo again.',
  wait: 'Leave your panel on and plugged in, then try Undo again in a few minutes. Glassworks may still be putting the original radio firmware back.',
  reinstall: "Install Glassworks again, then try Undo again. Kiln needs it running to put the original radio firmware back.",
  flash: 'In Home Assistant, choose the original image under "Radio firmware image" and press "Flash radio firmware". Then try Undo again.',
  // the image is the maker's, on a part of the system that neither Glassworks nor a factory reset writes
  noImage: 'Use a factory reset to go on. It brings the original software back and erases the panel\'s settings, but the radio keeps its current firmware: the panel has no copy of the original one.',
} as const;

export class RadioStop extends Error {
  /** `detail`: what was seen, for the log and the stats; the page shows its own words for `advice`. */
  constructor(readonly advice: keyof typeof RADIO_ADVICE, readonly detail: string, o?: ErrorOptions) {
    super(`${detail}. ${RADIO_ADVICE[advice]}`, o);
    this.name = 'RadioStop';
  }

  /** The agent may be writing the radio's firmware, now or in a moment: nothing that cuts the power may come next. */
  get mayWrite(): boolean { return this.advice === 'booting' || this.advice === 'wait'; }
}

/**
 * How long an old status can stand after the agent started again: its first look pauses the maker's services (up to 6 s
 * each), prepares the image and stops the maker's app before it says "applying", about half a minute at worst.
 */
const RADIO_STALE_MS = 45_000;
/** A loader that failed sets no frame id, and init starts the agent all the same: a moment after Android is up. */
const NO_AGENT_MS = 5_000;
/** How long an agent that runs may take to say which firmware the radio has: one of its first words. */
const FW_SAID_MS = 15_000;
/** An agent that gave up never speaks again; one that just started does at once. */
const GAVE_UP_MS = 5_000;

/**
 * Undo pre-flight for frames with an on-board radio: before removing Glassworks or handing the screen back to the
 * vendor app, switch `persist.glassworks.radio_mode` back to `off` and wait for `sys.glassworks.radio.status` to
 * report `ok off` (which restores stock radio firmware or releases the radio stack). When `stockFirmware` is set and
 * non-stock radio firmware was flashed, also request a `stock` firmware restore and wait for `ok stock`. No-op
 * (read-only `getprop`s only) when already `off` and on stock firmware. `unconfirmed`: Undo may go on, but nothing said that
 * the radio has its original firmware.
 */
export async function restoreRadioOff(
  p: PanelShell,
  r: Steps,
  sleep: (ms: number) => Promise<void>,
  opts: RestoreRadioOptions = {},
): Promise<'restored' | 'unconfirmed'> {
  const timeoutMs = opts.timeoutMs ?? RADIO_OFF_MS;
  const pollMs = opts.pollMs ?? RADIO_POLL_MS;
  const cmdTimeoutMs = opts.cmdTimeoutMs ?? RADIO_CMD_MS;
  const { stockFirmware } = opts;
  let begun = false;
  const runCmd = async (cmd: string): Promise<{ out: string; code: number }> => {
    const c = new AbortController();
    const t = setTimeout(() => { c.abort(new Error(`Timed out waiting for the panel over ADB (${cmd})`)); }, cmdTimeoutMs);
    try {
      return await p.run(cmd, c.signal);
    } catch (cause) {
      // from here on the agent may be writing, and a lost connection doesn't stop it
      if (begun) throw new RadioStop('wait', cause instanceof Error ? cause.message.replace(/\.$/, '') : String(cause), { cause });
      throw cause;
    } finally {
      clearTimeout(t);
    }
  };
  const prop = async (name: string) => (await runCmd(`getprop ${name}`)).out.trim();
  let mode = '', status = '', fw = '';
  const look = async () => {
    mode = await prop('persist.glassworks.radio_mode');
    status = await prop('sys.glassworks.radio.status');
    fw = stockFirmware ? await prop('sys.glassworks.radio.fw') : '';
  };
  const needsModeOff = () => (mode !== '' && (mode !== 'off' || !isRadioStatusOff(status))) || (status !== '' && !isRadioStatusOff(status));
  const needsStockFw = () => stockFirmware !== undefined && !isStockFwStatus(fw);
  const agent = () => prop('init.svc.glassworks_agent');
  /** Polls until `done` or the time is up, and says which. */
  const until = async (ms: number, done: () => Promise<boolean>) => {
    for (let waited = 0; ; waited += pollMs) {
      if (await done()) return true;
      if (waited >= ms) return false;
      await sleep(pollMs);
    }
  };
  /** Whether the app is removed, or turned off. Only a listing that worked can say so. */
  const gone = async (pkg: string) => {
    if (!/^[a-zA-Z0-9_.]+$/.test(pkg)) throw new Error(`bad package ${pkg}`);
    const l = await runCmd(`pm list packages -e ${pkg}`);
    return l.code === 0 && !l.out.split(/\r?\n/).some((x) => x.trim() === `package:${pkg}`);
  };
  const restart = async (detail: string) => new RadioStop(!opts.mayRestart || await opts.mayRestart(runCmd) ? 'restart' : 'wait', detail);
  const switchOff = async () => {
    const set = await runCmd('setprop persist.glassworks.radio_mode off');
    if (set.code !== 0) throw new RadioStop('wait', 'Could not switch radio mode to off before Undo');
  };

  await look();
  const untouched = () => !needsModeOff() && !needsStockFw();
  // Properties start empty with the panel: an agent that said nothing may not have started yet, and it starts writing by
  // itself once it does. So nothing it hasn't said counts as an answer until Android is up and it runs.
  const silent = status === '';
  const up = async () => await prop('sys.boot_completed') === '1';
  // The boot image's loader sets this while init waits for it, long before Android is up. The agent's own init.svc can't
  // say it: its service is `disabled`, so that stays empty until the first start, on a Glassworks boot image too.
  const ours = async () => await prop('ro.glassworks.frame.id') !== '';
  const booted = !silent || await up();
  if (booted && untouched() && !(silent && stockFirmware && await ours())) return 'restored';

  begun = true;
  r.step('Radio firmware');
  let state = '';
  const notRunning = (android: 'up' | 'starting') => `The frame agent is not running to restore stock radio firmware (Android ${android}, agent ${state || 'never started'})`;
  if (!booted && !await until(timeoutMs, up)) throw new RadioStop('booting', notRunning('starting'));
  if (silent && !await until(Math.min(NO_AGENT_MS, timeoutMs), async () => await ours() || await agent() !== '')) {
    // No Glassworks in this boot image, so no agent comes and nothing writes the radio. The mode may be one from before.
    await look();
    if (untouched()) return 'restored';
    // Most likely from an Undo that got as far as the app, which it takes off only once the radio is back. But Undo also sets
    // "off" before that, and an app can be removed by hand: so go on, and say that the radio isn't confirmed.
    if (mode === 'off' && opts.app && await gone(opts.app)) return 'unconfirmed';
    throw new RadioStop('reinstall', `Glassworks isn't in the panel's boot software, so Kiln couldn't confirm the radio's original firmware (mode ${mode || 'unset'})`);
  }
  if (!await until(timeoutMs, async () => { state = await agent(); return state === 'running'; })) {
    if (silent) await look();
    if (untouched()) return 'restored'; // nothing was ever asked of this radio
    // never started, or stopped: a restart starts it, and until then nothing runs. Anything else: init is starting it again.
    throw state === '' || state === 'stopped' ? await restart(notRunning('up')) : new RadioStop('booting', notRunning('up'));
  }
  if (silent) await look();
  if (stockFirmware) {
    const quit = () => status.startsWith('error ') && Boolean(stockFirmware.gaveUp?.some((why) => status.endsWith(`: ${why}`)));
    if (quit() && !await until(Math.min(GAVE_UP_MS, timeoutMs), async () => { await look(); return !quit(); }) && (needsStockFw() || fw === '')) {
      await switchOff(); // the next start reads the mode: one it doesn't know would end it there again
      throw await restart(status);
    }
    if (fw === '') await until(Math.min(FW_SAID_MS, timeoutMs), async () => { await look(); return fw !== ''; });
    // an agent that finds an interrupted flash at its start restores stock first: never on top of that
    if (!await until(stockFirmware.fwTimeoutMs ?? RADIO_FW_MS, async () => { if (fw.startsWith('flashing')) await look(); return !fw.startsWith('flashing'); })) {
      throw new RadioStop('wait', `The frame agent is still writing radio firmware (${fw})`);
    }
  }
  if (!needsModeOff() && !needsStockFw()) return 'restored';
  const flashes = needsStockFw();

  if (needsModeOff()) await switchOff();

  // When explicit stock-firmware flashing is enabled, fw-request stops all radio services and restarts the agent with
  // persist.glassworks.radio_mode already set to off (also clearing any FW_HOLD state from an interrupted flash).
  if (flashes && stockFirmware) {
    // the agent names its images only after it has hashed them, a moment after it says which one the radio has
    let match: RegExpExecArray | null = null;
    await until(Math.min(FW_SAID_MS, timeoutMs), async () => {
      match = /(?:^|\s)stock:([0-9a-f]{12,64}):\S+/.exec(await prop('sys.glassworks.radio.fw_targets'));
      return match !== null;
    });
    match = match as RegExpExecArray | null;
    if (!match?.[1]) throw new RadioStop('noImage', `Non-stock radio firmware is installed (${fw}), but no stock rollback target was found`);
    const sha = match[1];
    const pkg = stockFirmware.appPackage;
    if (!/^[a-zA-Z0-9_.]+$/.test(pkg)) throw new Error(`bad package ${pkg}`);
    const dataDir = `/data/data/${pkg}`;
    const filesDir = `${dataDir}/files`;
    const reqCmd = `su -c 'u=$(stat -c %u:%g ${dataDir}) && mkdir -p ${filesDir}/radio && printf "stock %s\\n" ${sha} > ${filesDir}/radio/fw-request.tmp && chown "$u" ${filesDir} ${filesDir}/radio ${filesDir}/radio/fw-request.tmp && chmod 600 ${filesDir}/radio/fw-request.tmp && mv -f ${filesDir}/radio/fw-request.tmp ${filesDir}/radio/fw-request'`;
    const req = await runCmd(reqCmd);
    if (req.code !== 0) {
      throw new RadioStop('flash', `Non-stock radio firmware is installed (${fw}) and could not be restored over ADB`);
    }
    r.detail(`restoring stock radio firmware (was ${fw})`);
    const fwTimeoutMs = stockFirmware.fwTimeoutMs ?? RADIO_FW_MS;
    let lastFw = fw;
    let sawFwChange = false;
    let fwRestored = false;
    for (let waited = 0; waited < fwTimeoutMs; waited += pollMs) {
      lastFw = (await runCmd('getprop sys.glassworks.radio.fw')).out.trim();
      if (lastFw !== fw) sawFwChange = true;
      if (/^ok stock\b/.test(lastFw)) {
        r.detail(`stock radio firmware restored (${lastFw})`);
        fwRestored = true;
        break;
      }
      if (lastFw.startsWith('error ') && sawFwChange) {
        throw new RadioStop('wait', `Radio firmware did not return to stock (${lastFw})`);
      }
      await sleep(pollMs);
    }
    if (!fwRestored) {
      throw new RadioStop('wait', `Timed out waiting for stock radio firmware to restore (last status: ${lastFw || 'none'})`);
    }
  }

  // Confirm `ok off` both when switching mode to off and after a stock-firmware flash restarts the agent.
  if (opts.restartAgent && !flashes) {
    const again = await runCmd('setprop ctl.restart glassworks_agent');
    if (again.code !== 0) {
      throw new RadioStop('wait', 'Could not restart the frame agent to turn the radio off before Undo');
    }
  }
  r.detail(`restoring stock radio state (was ${mode || status})`);
  // If status was already `ok off` before this step (in-flight mode switch or post-flash agent restart), give the
  // agent one poll interval to react before accepting `ok off`.
  if (isRadioStatusOff(status)) await sleep(pollMs);
  let last = status;
  let sawStatusChange = false;
  let restored = false;
  for (let waited = 0; waited < timeoutMs; waited += pollMs) {
    last = (await runCmd('getprop sys.glassworks.radio.status')).out.trim();
    if (last !== status) sawStatusChange = true;
    if (isRadioStatusOff(last)) {
      r.detail(`stock radio restored (${last})`);
      restored = true;
      break;
    }
    // Ignore a stale error from before this Undo attempt until the agent publishes a new status.
    const stopped = opts.stoppedFor?.some((why) => last === `error off: ${why}`);
    if (stopped && (sawStatusChange || (mode === 'off' && waited >= Math.min(RADIO_STALE_MS, timeoutMs / 2)))) {
      throw await restart(last);
    }
    if (last.startsWith('error ') && sawStatusChange) {
      throw new RadioStop('wait', `Radio firmware did not return to stock (${last})`);
    }
    await sleep(pollMs);
  }
  if (!restored) {
    throw new RadioStop('wait', `Timed out waiting for stock radio firmware to restore (last status: ${last || 'none'})`);
  }
  return 'restored';
}

export { ManifestError, apkCertificates, apkHome, apkInfo, apkPermissions, apkPackage, axmlAttribute, axmlTree, zipEntry, zipNames, type ApkInfo, type AxmlElement, type AxmlValue } from './apk';

/**
 * Gives the app a Wi-Fi network over its Improv socket, once it listens (it starts with the app).
 * True when the app says it joined. The password goes only into the Improv packet: never into a
 * command line, a log line or an error.
 */
export async function sendWifi(p: PanelShell, ssid: string, password: string, sleep: (ms: number) => Promise<void>, waitMs = 90_000): Promise<boolean> {
  if (!p.openStream) return false;
  const until = Date.now() + waitMs;
  while (Number.parseInt((await p.run(`grep -c ' @s1kiosk_improv$' /proc/net/unix`)).out.trim(), 10) <= 0) {
    if (Date.now() > until) return false;
    await sleep(1500);
  }
  let stream: Awaited<ReturnType<NonNullable<PanelShell['openStream']>>>;
  try { stream = await p.openStream(IMPROV_SOCKET); } catch { return false; } // the socket refused: not joined, as below
  const c = new ImprovSerialClient(stream, { deviceLabel: 'device' });
  try {
    await c.requestState(5000);
    await c.provision(ssid, password);
    return true;
  } catch {
    return false;
  } finally {
    await c.close().catch(() => {});
  }
}

/**
 * The app's secret hand-over (core SecretHandoverServer.SOCKET): adb only, never the LAN. It carried the ESPHome API key
 * over a reflash first (#574), and keeps that name; since #584 it carries the Home Assistant sign-in too.
 */
export const API_KEY_SOCKET = 'localabstract:glassworks_api_key';

/** One request line, one reply line, over a fresh connection to the hand-over socket. */
async function keyRequest(p: PanelShell, line: string, timeoutMs = 10_000): Promise<string> {
  const s = await p.openStream!(API_KEY_SOCKET);
  try {
    return await new Promise<string>((resolve, reject) => {
      let got = '';
      const t = setTimeout(() => reject(new Error('the app didn\'t answer on its hand-over socket')), timeoutMs);
      s.onData((b) => {
        got += new TextDecoder().decode(b);
        const i = got.indexOf('\n');
        if (i >= 0) { clearTimeout(t); resolve(got.slice(0, i).trim()); }
      });
      s.write(new TextEncoder().encode(`${line}\n`)).catch((e) => { clearTimeout(t); reject(e); });
    });
  } finally {
    await s.close().catch(() => {});
  }
}

/** Whether the app listens on its hand-over socket now (an app older than #574 never does). */
export async function apiKeySocketUp(p: PanelShell): Promise<boolean> {
  return Number.parseInt((await p.run(`grep -c ' @glassworks_api_key$' /proc/net/unix`)).out.trim(), 10) > 0;
}

export { ConnectionEnded, READ_MS, ReadTimeout, SLOW_MS, Unconfirmed, change, changeStopped, isRead, limitReads, mustAnswer, readBack, restoreStopped, stoppedAnswering, type RestoreAt, type Limits } from './limits';

/** What the running app can hand over. */
export interface Carries { apiKey: boolean; signIn: boolean }

/**
 * Asks the running app what it can hand over (`carries`, which answers with no secret). An app from #574, before
 * #584, refuses the request but carries the API key; an older one has no socket and carries nothing.
 */
export async function handoverCarries(p: PanelShell, replyMs = 10_000): Promise<Carries> {
  const none = { apiKey: false, signIn: false };
  if (!p.openStream || !(await apiKeySocketUp(p))) return none;
  try {
    const r = await keyRequest(p, 'carries', replyMs);
    if (r === 'refused unknown request') return { apiKey: true, signIn: false };
    const words = r.startsWith('carries ') ? r.split(' ').slice(1) : [];
    return { apiKey: words.includes('api_key'), signIn: words.includes('signin') };
  } catch {
    return none;
  }
}

/**
 * One secret from the running app, as base64 text: `request` asks, the reply is `<word> <base64>`. Undefined when
 * there is nothing to carry; throws when the app holds one it can't read now. The reply's first word only goes into
 * an error: never anything that could hold the secret.
 */
async function readSecret(p: PanelShell, request: string, word: string, pattern: RegExp, what: string, replyMs: number,
  o: { socket?: 'required' } = {}): Promise<string | undefined> {
  if (!p.openStream || !(await apiKeySocketUp(p))) {
    // a caller that saw the socket listen: one gone now is an app that restarted or stopped, not an app with no secret
    if (o.socket === 'required') throw new Error(`the app's hand-over socket closed before Kiln could read ${what === 'an API key' ? 'the key' : 'the sign-in'}`);
    return undefined;
  }
  const r = await keyRequest(p, request, replyMs);
  if (r === 'none') return undefined;
  const m = new RegExp(`^${word} (${pattern.source})$`).exec(r);
  if (m) return m[1];
  throw new Error(r === 'unreadable' ? `the app has ${what} but can't read it right now (its key store is down)`
    : `the app's hand-over socket gave an unexpected answer (${r.split(' ')[0] || 'empty'})`);
}

/**
 * The ESPHome API key Home Assistant provisioned, as base64 text, read from the running app before a reflash wipes
 * it. Undefined when there is nothing to carry: no app of ours listens (none, or one older than #574), or the app has
 * no key. Throws when the app has a key but it can't be read now (its key store is down, or the socket didn't answer):
 * a flash then would lose it. It is a secret: never put it in a log line, an error or a command line.
 */
export async function readApiKey(p: PanelShell, replyMs = 10_000, o: { socket?: 'required' } = {}): Promise<string | undefined> {
  return readSecret(p, 'get', 'key', /[A-Za-z0-9+/]{43}=/, 'an API key', replyMs, o);
}

/**
 * The Home Assistant sign-in (its refresh token, as base64 text), read from the running app before a signing-key
 * switch uninstalls it (#584). Only from an app whose `carries` lists `signin`: an older one answers `get-signin` with
 * a refusal, which throws here. Undefined when the app isn't signed in; throws when it can't read its sign-in now. It
 * is a secret: never put it in a log line, an error or a command line.
 */
export async function readSignIn(p: PanelShell, replyMs = 10_000): Promise<string | undefined> {
  return readSecret(p, 'get-signin', 'signin', /[A-Za-z0-9+/]+={0,2}/, 'a sign-in', replyMs);
}

/**
 * Refusals that may clear within the hand-back's wait: the key store was down, or the write failed. The others (a
 * different value is set, no sign-in to carry it into, not a key) are final.
 */
const PASSING = /^refused (the key store isn't available right now|the .+ can't be stored right now)$/;

/**
 * Sends `line` until the app answers `ok` (true), refuses for good (false), or `waitMs` has passed (false). A
 * refusal that may pass is tried again until then. Never throws.
 */
async function handOver(p: PanelShell, line: string, sleep: (ms: number) => Promise<void>, waitMs: number, replyMs: number): Promise<boolean> {
  if (!p.openStream) return false;
  const until = Date.now() + waitMs;
  for (;;) {
    try {
      if (await apiKeySocketUp(p)) {
        const r = await keyRequest(p, line, replyMs);
        if (r === 'ok') return true;
        if (r.startsWith('refused ') && !PASSING.test(r)) return false; // a different value, or no sign-in: final
      }
    } catch { /* the socket failed or didn't answer: try again */ }
    if (Date.now() > until) return false;
    await sleep(1500);
  }
}

/**
 * Hands `key` (from readApiKey) to the freshly flashed or switched app, once its socket listens (it starts with the
 * app). True when the app took it. A connection that fails or doesn't answer is tried again until `waitMs` has passed:
 * the app may have stored the key before its reply was lost, and then a retry gets `ok` for the same key. False when
 * it never took it. The key goes only into the socket, never a command line or a log.
 */
export async function handOverApiKey(p: PanelShell, key: string, sleep: (ms: number) => Promise<void>, waitMs = 90_000, replyMs = 10_000): Promise<boolean> {
  return handOver(p, `set ${key}`, sleep, waitMs, replyMs);
}

/**
 * Hands the sign-in (from readSignIn) to the switched app, as handOverApiKey does the key. The app takes it only into
 * the sign-in its copied data holds, and shows the dashboard. The token goes only into the socket.
 */
export async function handOverSignIn(p: PanelShell, signIn: string, sleep: (ms: number) => Promise<void>, waitMs = 90_000, replyMs = 10_000): Promise<boolean> {
  return handOver(p, `set-signin ${signIn}`, sleep, waitMs, replyMs);
}

/**
 * Tells the app the installer has handed over all it will (#608): it stops keeping the secrets its old Keystore key
 * sealed locked for the hand-over, and drops the ones nobody handed over. One try, never throws: without it the wait
 * ends by itself after 15 minutes. False when the app didn't say ok (an app from before this, or no answer).
 */
export async function handOverDone(p: PanelShell, replyMs = 10_000): Promise<boolean> {
  try {
    return !!p.openStream && (await apiKeySocketUp(p)) && (await keyRequest(p, 'done', replyMs)) === 'ok';
  } catch {
    return false;
  }
}

/**
 * A secret's fingerprint as the app logs it (NoiseKeys.fingerprint): the first 2 bytes of the SHA-256 of its bytes
 * (`b64` decoded), in hex. Reveals nothing. For the API key and the sign-in alike.
 */
export async function apiKeyFingerprint(b64: string): Promise<string> {
  const raw = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
  return [...new Uint8Array(await crypto.subtle.digest('SHA-256', raw)).slice(0, 2)].map((b) => b.toString(16).padStart(2, '0')).join('');
}
