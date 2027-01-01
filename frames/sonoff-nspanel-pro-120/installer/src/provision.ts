// Glassworks on the NSPanel Pro 120 over adb, once the patched Android is up: install it, grant what adb can, take the
// screen from eWeLink (kept installed so the original launcher can come back), make it the home activity so Android
// shows no chooser, then hand over to set-up. Undo's "keep its settings" gives the screen back the same way, in
// reverse. Everything here reads before it writes, and refuses an unexpected panel before changing anything.
import type { PanelShell } from '@glassworks/adb';
import { applySettings, apkHome, apkInfo, compileInBackground, dropAdmin, kioskVersion, LEAVE_ON, q, RADIO_OFF_MS, RADIO_POLL_MS, restoreRadioOff, Steps, type StepFn } from '@glassworks/app-adb';
import { Refused, sha256Hex, type AppPhase, type AppResult, type GiveBackProgress, type UsbGrant, type UsbIdentified, type UsbPlan } from '@glassworks/kiln-core';
import design from '../../design/frame.json';
import { APK_ABI, checkAndroid, isStockHome, NSPANEL_APP, STOCK_PACKAGE, UNREADABLE } from './app';

const app = { ...NSPANEL_APP, name: design.name };
const pkg = app.package;
const stock = STOCK_PACKAGE;
const wait = (ms: number) => new Promise<void>((done) => setTimeout(done, ms));

/** The panel as Kiln identifies it on this page: no brand picker, nothing to tap beyond what the flow declares. */
export function identify(): UsbIdentified {
  return {
    brand: { name: design.brand, id: 'sonoff' }, model: { name: design.name, frame: design.id },
    tested: false, pick: false, steps: { unlock: { path: [], tap: '' }, debugging: [], sources: [] },
  };
}

async function read(p: PanelShell, command: string) {
  const r = await p.run(command);
  if (r.code !== 0) throw new Error(`${LEAVE_ON} Android could not confirm the panel state over the USB connection.`);
  return r.out.trim();
}

/** How long the checks wait for Android to settle after boot: the animation can still be up when adb answers. */
const SETTLE_MS = 90_000;
const SETTLE_STEP_MS = 2_000;

async function inspect(p: PanelShell, sleep: (ms: number) => Promise<void> = wait) {
  // Android 8.1 sets sys.boot_completed before user 0's storage unlocks; until then HOME is Settings' FallbackHome,
  // not eWeLink (seen on the first panel run, 2026-12-12). Wait that out instead of calling it unexpected.
  // Package services can still be starting too: a read that fails is retried within the same wait. A panel that
  // answers, but isn't this frame, still fails at once.
  const look = () => checkAndroid(p).catch((e: unknown) => {
    if (e instanceof Error && e.message === UNREADABLE) return e;
    throw e;
  });
  const booting = async (s: Awaited<ReturnType<typeof look>>) =>
    s instanceof Error || s.home === 'starting' || await read(p, 'getprop sys.boot_completed') !== '1';
  let state = await look();
  for (let waited = 0; waited < SETTLE_MS && await booting(state); waited += SETTLE_STEP_MS) {
    await sleep(SETTLE_STEP_MS);
    state = await look();
  }
  if (state instanceof Error) throw state;
  if (await booting(state) || await read(p, 'am get-current-user') !== '0')
    throw new Refused('Wait for Android to finish booting as the primary user.');
  if (await read(p, 'getprop ro.adb.secure') !== '1' || await read(p, 'getprop ro.secure') !== '1' ||
      !/^(?:0|-1)?$/.test(await read(p, 'getprop service.adb.tcp.port')) ||
      !/^(?:0|-1)?$/.test(await read(p, 'getprop persist.adb.tcp.port')))
    throw new Refused('This install requires authenticated USB debugging with network debugging off.');
  if (state.deviceOwner !== 'none') throw new Refused('Android did not confirm that the panel has no device owner.');
  if (state.home === 'other' || (!state.installed && state.home !== 'stock')) {
    // Name what Android resolved (a package/activity, nothing unit-unique), so a refusal on a real panel says why.
    const found = (await read(p, 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME'))
      .split(/\r?\n/).at(-1)?.trim() || 'nothing';
    throw new Refused(`The current home screen is unexpected (Android chose ${found}). Keep the existing launcher.`);
  }
  if (!(await read(p, `pm list packages -e ${stock}`)).split(/\r?\n/).includes(`package:${stock}`))
    throw new Refused('eWeLink must be enabled for Undo.');
  await stockHome(p);
  return state;
}

async function installedHash(p: PanelShell) {
  const path = await read(p, `pm path ${pkg}`);
  if (!/^package:\/data\/app\/[\w.+=~-]+\/base\.apk$/.test(path)) throw new Error('Could not verify the installed APK path.');
  return (await read(p, `sha256sum ${path.slice(8)}`)).split(/\s/)[0];
}

// Same read-only health contract as NsPanelAgent.version(). Undo must also work when the agent is down.
// init starts the agent only once Android is up, and the agent writes the radio's firmware by itself when an earlier switch
// was cut short. So Kiln waits for it, and says to restart the panel only when it is known not to run (RadioStop's rule).
async function checkAgent(p: PanelShell, sleep: (ms: number) => Promise<void>, installing = false) {
  let frame = '', state = '', version = '';
  for (let waited = 0; ; waited += SETTLE_STEP_MS) {
    frame = await read(p, 'getprop ro.glassworks.frame.id');
    state = await read(p, 'getprop init.svc.glassworks_agent');
    version = await read(p, 'getprop sys.glassworks.agent.version');
    if (frame === design.id && state === 'running' && /^[1-9][0-9]*$/.test(version)) return;
    if (waited >= SETTLE_MS) break;
    await sleep(SETTLE_STEP_MS);
  }
  // What Android reported (none of it unit-unique), so a refusal on a real panel says which link broke.
  const seen = `frame ${frame || 'unset'}, agent ${state || 'not started'}, version ${version || 'none'}`;
  const why = state === '' || state === 'stopped'
    ? `Restart the panel, then try again. Kiln couldn't confirm that the NSPanel frame agent is running (${seen}).`
    : `${LEAVE_ON} Kiln couldn't confirm that the NSPanel frame agent is ready (${seen}), and it may be writing the radio's firmware.`;
  if (installing) throw new Error(`${why} ${undoNote()}`);
  throw new Refused(why);
}

// Keep the agent out of a launcher handover, even if Kiln disconnects halfway through: with this file there, it doesn't
// repair the home screen. So never while Glassworks is the home screen and stays it.
const HOME_HOLD = '/data/local/tmp/glassworks-home-hold';

/** Where Kiln notes the location providers it turned on (shell-owned, kept across restarts), so Undo turns off only those. */
export const LOCATION_NOTE = '/data/local/tmp/glassworks-location';
const PROVIDERS = ['network', 'gps'] as const;
type Provider = (typeof PROVIDERS)[number];

async function providers(p: PanelShell) {
  return (await read(p, 'settings get secure location_providers_allowed')).split(',').map((x) => x.trim()).filter((x) => x && x !== 'null');
}

/**
 * Location on, for the app's Bluetooth proxy and setup hotspot: Android 8 to 12 give an app Bluetooth scan results, and
 * let it open a local-only hotspot, only while Location is on. On 8.x Location's mode is worked out from
 * location_providers_allowed, where `+name` adds one provider. A panel with any provider on is left as it is. Otherwise
 * the providers Kiln adds are noted first (a re-run keeps the first run's note), so Undo puts Location back off.
 */
async function locationOn(p: PanelShell): Promise<'already' | 'turned-on' | 'refused'> {
  if ((await providers(p)).length) return 'already';
  if ((await p.run(`cat ${LOCATION_NOTE} 2>/dev/null`)).code !== 0) await read(p, `echo ${PROVIDERS.join(',')} > ${LOCATION_NOTE}`);
  for (const x of PROVIDERS) await p.run(`settings put secure location_providers_allowed +${x}`);
  return (await providers(p)).length ? 'turned-on' : 'refused';
}

/** Undo: the providers Kiln turned on, off again. Nothing noted (Location was already on): nothing changes. */
async function locationBack(p: PanelShell): Promise<boolean> {
  const noted = await p.run(`cat ${LOCATION_NOTE} 2>/dev/null`);
  if (noted.code !== 0) return false;
  const added = noted.out.trim().split(',').filter((x): x is Provider => (PROVIDERS as readonly string[]).includes(x));
  for (const x of added) await p.run(`settings put secure location_providers_allowed -${x}`);
  await read(p, `rm -f ${LOCATION_NOTE}`);
  return added.length > 0;
}

/** The way out when trying again doesn't help. */
const undoNote = (settings = true) => `If that doesn't help, run Undo first and then install again. Undo removes the app${settings ? ' and your settings' : ''}.`;

/** What the install will do, worked out read-only. Throws (and writes nothing) on an APK or panel that doesn't match. */
export async function plan(p: PanelShell, apk: Uint8Array, sleep: (ms: number) => Promise<void> = wait): Promise<UsbPlan> {
  return (await look(p, apk, sleep)).plan;
}

/** [plan], and whether Glassworks is the home screen already. */
async function look(p: PanelShell, apk: Uint8Array, sleep: (ms: number) => Promise<void>): Promise<{ plan: UsbPlan; ours: boolean }> {
  const state = await inspect(p, sleep);
  await checkAgent(p, sleep);
  const abis = (await read(p, 'getprop ro.product.cpu.abilist')).split(',');
  const info = await apkInfo(apk);
  const homes = await apkHome(apk);
  if (info.package !== pkg || typeof info.minSdk !== 'number' || info.minSdk > 27 ||
      !abis.includes(APK_ABI) || !info.abis.includes(APK_ABI) ||
      homes.on.length !== 1 || homes.on[0] !== design.app.home)
    throw new Refused('Choose the ARM64 NSPanel Pro 120 APK for Android 8.1.');
  const installed = state.installed ? await kioskVersion(p, undefined, app) : undefined;
  if (state.installed && !installed) throw new Refused(`${LEAVE_ON} Kiln couldn't read which Glassworks is on it.`);
  return { ours: state.home === 'glassworks', plan: { app, identified: identify(), abi: APK_ABI, installed,
    device: { abis, sdk: 27, release: '8.1', manufacturer: design.brand, model: design.name } } };
}

async function foreground(p: PanelShell, target: string, sleep: typeof wait) {
  for (let i = 0; i < 12; i++) {
    await sleep(500);
    const visible = (await read(p, 'dumpsys activity activities')).split(/\r?\n/).some((line) =>
      /\bmResumedActivity:/.test(line) && line.includes(` ${target}/`));
    if (visible) return;
  }
  throw new Error('Try again. Android could not confirm the launcher is running.');
}

/** Resolve eWeLink's HOME activity on this firmware (`.MainActivity` on 3.7.0, `com.coolkit...MainActivity` on 4.5.3). */
async function stockHome(p: PanelShell): Promise<string> {
  const found = (await read(p, `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME -p ${stock}`))
    .split(/\r?\n/).at(-1)?.trim() ?? '';
  if (!isStockHome(found)) throw new Refused('Could not resolve eWeLink home activity for Undo.');
  return found;
}

async function home(p: PanelShell, to: 'stock' | 'glassworks', sleep: typeof wait) {
  const component = to === 'stock' ? await stockHome(p) : app.home;
  await read(p, `cmd package set-home-activity '${component}'`);
  if ((await checkAndroid(p)).home !== to) throw new Error('Android did not keep the selected home screen.');
  await read(p, 'am start -W -a android.intent.action.MAIN -c android.intent.category.HOME');
  await foreground(p, to === 'stock' ? stock : pkg, sleep);
}

/**
 * The hold, then eWeLink as the home screen, in one command. Without eWeLink as the home screen after that (Glassworks,
 * Android's chooser or another app), the hold goes again, so the agent goes on repairing it. `nohup`: Kiln's commands have
 * a terminal on Android 8.1, and the shell on it gets SIGHUP when the cable goes (adbd, shell_service.cpp), which could
 * stop it right after the hold. In the foreground it still gives the exit code. Read in Android's source, not tried on a panel.
 */
async function holdForStock(p: PanelShell, component: string) {
  const script = `touch ${HOME_HOLD}; cmd package set-home-activity ${q(component)}; ` +
    `if ! cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | grep -q '^${stock}/'; then rm -f ${HOME_HOLD}; fi`;
  await read(p, `nohup sh -c ${q(script)} </dev/null >/dev/null 2>&1`);
}

/** Gives the screen back to eWeLink. The hold stays only when eWeLink has it: each try sets it and takes it away again otherwise. */
async function backToStock(p: PanelShell, sleep: typeof wait) {
  const component = await stockHome(p);
  await holdForStock(p, component);
  // the agent may have been repairing the home screen just then: once more, with the hold in place
  if ((await checkAndroid(p)).home !== 'stock') await holdForStock(p, component);
  if ((await checkAndroid(p)).home !== 'stock') throw new Error('Android did not keep the selected home screen.');
  await read(p, 'am start -W -a android.intent.action.MAIN -c android.intent.category.HOME');
  await foreground(p, stock, sleep);
}

/**
 * The APK on the panel, over the build that is there, if one is: `pm install -r` keeps its data and settings. Android
 * decides about that build. It refuses to go back to an older version (then the newer one stays, and its version is the
 * answer), and to take an app signed with another key. Nothing is ever uninstalled here.
 */
async function putApp(p: PanelShell, steps: Steps, o: ProvisionOptions, phase: (p: AppPhase) => void, there?: { name?: string; code: number }): Promise<string | undefined> {
  const sha = await sha256Hex(o.apk);
  if (there && await installedHash(p) === sha) { await steps.ensureOn(app); return undefined; }
  steps.step(there ? 'Update Glassworks' : 'Install Glassworks');
  phase({ step: 'apk', apk: 'kiosk', stage: 'copy' });
  let shown = -1;
  const kept = await steps.installOrKeep('glassworks-nspanel120', o.apk, false, app, {
    pushed: () => { phase({ step: 'apk', apk: 'kiosk', stage: 'install' }); },
    copying: (done, total) => {
      const pct = Math.floor((done * 100) / total);
      if (pct !== shown) { shown = pct; phase({ step: 'apk', apk: 'kiosk', stage: 'copy', pct }); }
    },
  });
  if (!kept && await installedHash(p) !== sha) throw new Error(`Try again. The app on the panel isn't the one Kiln sent (APK read-back failed). ${undoNote(!!there)}`);
  return kept;
}

export interface ProvisionOptions {
  apk: Uint8Array;
  locale?: string;
  timezone?: string;
  clock24?: boolean;
  now?: number;
  onStep?: StepFn;
  onPhase?: (p: AppPhase) => void;
  sleep?: (ms: number) => Promise<void>;
}

/**
 * Install or update the app and give it the screen, keeping eWeLink for Undo. Requires the 120 on Android 8.1
 * with authenticated USB debugging and no device owner.
 */
export async function provision(p: PanelShell, o: ProvisionOptions): Promise<AppResult> {
  const phase = o.onPhase ?? (() => {});
  const sleep = o.sleep ?? wait;
  const { plan: checked, ours } = await look(p, o.apk, sleep);
  const steps = new Steps(p, o.onStep, true);
  const undo = undoNote(!!checked.installed);
  // Glassworks has the screen already: nothing is handed over, and the agent goes on repairing it if Kiln stops here.
  await read(p, `${ours ? 'rm -f' : 'touch'} ${HOME_HOLD}`);
  const keptNewer = await putApp(p, steps, o, phase, checked.installed);
  steps.step('Permissions');
  phase({ step: 'home' });
  await p.run(`pm grant ${pkg} android.permission.RECORD_AUDIO`);
  // the Bluetooth proxy's scan and the setup hotspot (Android 8.1 asks for location for both), as on the Mirror
  for (const perm of ['ACCESS_FINE_LOCATION', 'ACCESS_COARSE_LOCATION']) await p.run(`pm grant ${pkg} android.permission.${perm}`);
  const granted = await read(p, `dumpsys package ${pkg}`);
  const mic = /android\.permission\.RECORD_AUDIO: granted=true/.test(granted);
  const location = /android\.permission\.ACCESS_FINE_LOCATION: granted=true/.test(granted);
  const locationMode = await locationOn(p);
  if (!(await read(p, 'dumpsys device_policy')).includes(app.admin)) await p.run(`dpm set-active-admin ${app.admin}`);
  const admin = (await read(p, 'dumpsys device_policy')).includes(app.admin);
  if (!admin) throw new Error(`Try again. Android didn't confirm the screen lock admin. ${undo}`);
  const grants: UsbGrant[] = [
    { what: 'microphone', result: mic ? 'granted' : 'refused' },
    { what: 'location', result: location ? 'granted' : 'refused' },
    { what: 'location-on', result: locationMode === 'refused' ? 'refused' : 'granted', detail: locationMode === 'turned-on' ? 'turned on by Kiln; Undo turns it off' : undefined },
    { what: 'device-admin', result: 'granted' },
  ];
  steps.detail(grants.map((g) => `${g.what}: ${g.result}${g.detail ? ` (${g.detail})` : ''}`).join(', '));
  phase({ step: 'prefs' });
  await applySettings(steps, { ...o, useTimeZoneAgent: true }, app);
  phase({ step: 'start' });
  steps.step('Home screen');
  await read(p, `am start -W -n ${app.home}`);
  await foreground(p, pkg, sleep);
  await checkAgent(p, sleep, true);
  try {
    await home(p, 'glassworks', sleep);
  } catch {
    try {
      await backToStock(p, sleep);
    } catch { throw new Error(`${LEAVE_ON} Kiln couldn't confirm either home screen. ${undo}`); }
    throw new Error(`Try again. Glassworks didn't stay the home screen, so eWeLink is back. ${undo}`);
  }
  await read(p, `rm -f ${HOME_HOLD}`);
  const fastStart = await compileInBackground(steps, app, o.apk);
  return { ...(keptNewer ? { keptNewer } : {}), ...(fastStart ? { fastStart } : {}) };
}

/**
 * The reasons after which the agent leaves the radio alone until its mode changes or it starts again: what zr_switch leaves
 * in ZR_FAILED on the way back to SONOFF's firmware (tools/root/glassworks_modes.sh). The
 * last one is glassworks_radio.sh's: SONOFF's firmware is on the radio, and only its own service is missing. A test holds
 * the list to the scripts.
 */
export const RADIO_STOPPED: readonly string[] = [
  'incorrect SONOFF rollback snapshot',
  'SONOFF cube service did not stop, no write',
  'unrecognized radio, no write',
  'could not record recovery state',
  'could not confirm Gecko 2.x bootloader, no write',
  'switch failed, previous radio firmware running',
  'recovery failed, keep power connected and check Gecko',
  "SONOFF's Zigbee stack did not come back; restart the panel",
];

/**
 * Undo's "keep its settings": restores stock Zigbee NCP firmware if another radio role was active, puts eWeLink back
 * as the home screen, drops Glassworks' admin, and removes the app. The stock boot and loader go back after this, from
 * the backup.
 */
export async function unprovision(
  p: PanelShell,
  onStep: GiveBackProgress = () => {},
  sleep: (ms: number) => Promise<void> = wait,
  radioMs = RADIO_OFF_MS,
  radioPollMs = RADIO_POLL_MS,
): Promise<{ app: 'removed' | 'disabled' | 'running'; note: string }> {
  const off = ' Location is off again, as it was.';
  const installed = (await inspect(p, sleep)).installed;
  const steps = new Steps(p, onStep);
  // Restore the EFR32MG21 back to SONOFF's Zigbee NCP before handing HOME back to eWeLink or removing Glassworks.
  const radio = await restoreRadioOff(p, steps, sleep, { timeoutMs: radioMs, pollMs: radioPollMs, stoppedFor: RADIO_STOPPED, app: pkg });
  onStep('', undefined, `controller-${radio}`);
  if (!installed) {
    await read(p, `rm -f ${HOME_HOLD}`);
    const back = await locationBack(p);
    return { app: 'removed', note: `Glassworks was not installed, so eWeLink stays as the home screen.${back ? off : ''}` };
  }
  onStep('Restore eWeLink');
  await read(p, `touch ${HOME_HOLD}`);
  await home(p, 'stock', sleep);
  if ((await read(p, 'dumpsys device_policy')).includes(app.admin) && !await dropAdmin(p, sleep, app))
    throw new Error('Android has not released screen lock admin. Keep the app and retry Undo.');
  // Releasing admin can bring Glassworks to the front.
  await home(p, 'stock', sleep);
  const before = await checkAndroid(p);
  if (before.deviceOwner !== 'none' || before.home !== 'stock' || (await read(p, 'dumpsys device_policy')).includes(app.admin))
    throw new Error('Could not verify eWeLink and admin removal. The app was left installed.');
  onStep('Remove Glassworks');
  if (await read(p, `pm uninstall ${pkg}`) !== 'Success') throw new Error('Android did not remove the app.');
  const after = await checkAndroid(p);
  if (after.installed || after.home !== 'stock') throw new Error('Could not confirm Undo. Check the panel before restarting.');
  await read(p, `rm -f ${HOME_HOLD}`);
  const back = await locationBack(p);
  return { app: 'removed', note: `Glassworks is removed, and eWeLink is the home screen again.${back ? off : ''}` };
}
