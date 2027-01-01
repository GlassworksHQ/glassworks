// Glassworks on the SONOFF NSPanel Pro (Gen 2) over adb, once the patched Android is up.
import type { PanelShell } from '@glassworks/adb';
import { RADIO_OFF_MS, RADIO_POLL_MS, Steps, applySettings, compileInBackground, dropAdmin, grantPermissions, isInstalled, restoreRadioOff, type StepFn } from '@glassworks/app-adb';
import { LauncherError, type AppPhase, type AppResult, type GiveBackProgress, type GiveBackResult } from '@glassworks/kiln-core';
import { GEN2_APP, HOME, HOME_HOLD, VENDOR_APPS } from './app';

export interface ProvisionOptions {
  apk: Uint8Array;
  locale?: string;
  timezone?: string;
  clock24?: boolean;
  now?: number;
  onPhase?: (p: AppPhase) => void;
}

export async function homeActivity(p: PanelShell): Promise<string> {
  const out = (await p.run('cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME')).out;
  return out.trim().split(/\r?\n/).at(-1)?.trim() ?? '';
}

const brief = (activity: string) => {
  const slash = activity.indexOf('/');
  if (slash <= 0) return activity;
  const pkg = activity.slice(0, slash);
  const cls = activity.slice(slash + 1);
  return cls.startsWith(`${pkg}.`) ? `${pkg}/${cls.slice(pkg.length)}` : activity;
};

export async function provision(p: PanelShell, o: ProvisionOptions, onStep: StepFn = () => {}): Promise<AppResult> {
  const r = new Steps(p, onStep, true);
  // Hold HOME while provisioning so an interrupted install never lets the agent take HOME early. Not when Glassworks has
  // it already: with a hold left behind, the agent wouldn't repair the home screen.
  const before = await homeActivity(p);
  await r.try(`${before === HOME || before === brief(HOME) ? 'rm -f' : 'touch'} ${HOME_HOLD}`);
  r.step('Install Glassworks');
  o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'copy' });
  const keptNewer = await r.installOrKeep('glassworks', o.apk, true, GEN2_APP, { pushed: () => o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'install' }) });
  o.onPhase?.({ step: 'home' });
  r.step('SONOFF\'s app');
  for (const pkg of VENDOR_APPS) await r.disable(pkg);
  await grantPermissions(r, GEN2_APP);
  if (GEN2_APP.admin) {
    const owner = await p.run(`dpm set-device-owner ${GEN2_APP.admin}`);
    const first = (s: string) => s.trim().split(/\r?\n/).find((l) => l.trim().length > 0)?.trim() ?? '';
    if (owner.code === 0 && !/Exception|Error|Not allowed/i.test(owner.out)) {
      r.detail('device owner: ok');
    } else {
      const lines = (await p.run('dumpsys device_policy')).out.split(/\r?\n/);
      const wantAdmin = `admin=ComponentInfo{${GEN2_APP.admin}}`;
      const alreadyOwner = lines.some((l, idx) => l.trim() === 'Device Owner:' && lines[idx + 1]?.trim() === wantAdmin);
      if (alreadyOwner) {
        r.detail('device owner: already set');
      } else {
        r.detail(`device owner failed: ${first(owner.out) || `exit ${owner.code}`}; ensuring active admin`);
        const adm = await p.run(`dpm set-active-admin ${GEN2_APP.admin}`);
        if (adm.code === 0 && !/Exception|Error|Not allowed/i.test(adm.out)) {
          r.detail('active admin: ok');
        } else {
          const reason = first(adm.out) || `exit ${adm.code}`;
          r.detail(`active admin failed: ${reason}`);
          throw new Error(`Glassworks could not obtain device admin (${reason})`);
        }
      }
    }
  }
  r.step('Home screen');
  await r.try(`rm -f ${HOME_HOLD}`);
  await r.run(`cmd package set-home-activity ${HOME}`);
  const home = await homeActivity(p);
  if (home !== HOME && home !== brief(HOME)) throw new Error(`Android still opens ${home || 'nothing'} for the home screen, not Glassworks`);
  r.detail(`home: ${home}`);
  o.onPhase?.({ step: 'prefs' });
  o.onPhase?.({ step: 'start' });
  await applySettings(r, { locale: o.locale, timezone: o.timezone, useTimeZoneAgent: true, clock24: o.clock24, now: o.now }, GEN2_APP);
  const fastStart = await compileInBackground(r, GEN2_APP, o.apk);
  return { ...(keptNewer ? { keptNewer } : {}), ...(fastStart ? { fastStart } : {}) };
}

export const LAST_MS = 15_000;
export { RADIO_OFF_MS, RADIO_POLL_MS };

/**
 * The reasons after which the agent leaves the radio alone until its mode changes or it starts again: what zr_switch leaves
 * in ZR_FAILED on the way back to SONOFF's firmware (the NSPanel Pro 120's glassworks_modes.sh, which this panel uses too).
 * The last one is glassworks_radio.sh's: SONOFF's firmware is on the radio, and only its own service is missing.
 * A test holds the list to the scripts.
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

export async function unprovision(
  p: PanelShell,
  on: GiveBackProgress = () => {},
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((res) => { setTimeout(res, ms); }),
  lastMs = LAST_MS,
  radioMs = RADIO_OFF_MS,
  radioPollMs = RADIO_POLL_MS,
): Promise<GiveBackResult> {
  const r = new Steps(p, on);
  // Restore the EFR32MG24 back to Zigbee NCP before removing Glassworks or handing HOME back to eWeLink.
  const radio = await restoreRadioOff(p, r, sleep, { timeoutMs: radioMs, pollMs: radioPollMs, stoppedFor: RADIO_STOPPED, app: GEN2_APP.package });
  on('Glassworks', undefined, `controller-${radio}`);
  if (!(await dropAdmin(p, sleep, GEN2_APP))) return { app: 'running', launcher: 'not-tried', adminRetained: true, note: 'Glassworks kept its device admin, so Android won\'t remove it yet.' };
  // A retry after an earlier partial Undo finds the package already uninstalled. A lost connection throws instead.
  const removed = /Success/.test(await r.try(`pm uninstall ${GEN2_APP.package}`)) || !(await isInstalled(p, GEN2_APP.package));
  if (!removed) {
    const disOut = await r.try(`pm disable-user --user 0 ${GEN2_APP.package}`);
    const isDisabled = /new state: disabled/i.test(disOut) ||
      (await r.try(`pm list packages -d ${GEN2_APP.package}`)).includes(`package:${GEN2_APP.package}`);
    if (!isDisabled) {
      return { app: 'running', launcher: 'not-tried', note: 'Glassworks could not be removed or turned off.' };
    }
  }
  r.step('SONOFF\'s app');
  await r.try(`touch ${HOME_HOLD}`);
  const vendor = VENDOR_APPS[0];
  let stop = () => {};
  const gone = new Promise<'timeout'>((res) => {
    const t = setTimeout(() => { res('timeout'); }, lastMs);
    stop = () => { clearTimeout(t); };
  });
  const app = removed ? 'removed' : 'disabled';
  const note = removed ? 'Glassworks is removed.' : 'Glassworks is turned off but still installed.';
  try {
    const outcome = await Promise.race([
      p.run(`pm enable ${vendor}`).then((x) => ({ kind: 'done' as const, out: x.out, code: x.code })),
      gone.then(() => ({ kind: 'timeout' as const })),
    ]).finally(() => { stop(); });
    if (outcome.kind === 'timeout') {
      r.detail('adb went quiet while enabling eWeLink (status unconfirmed)');
      return { app, launcher: 'unconfirmed', note: `${note} Could not confirm whether eWeLink was enabled.` };
    }
    const enabled = outcome.code === 0 && outcome.out.includes(`Package ${vendor} new state: enabled`);
    r.detail(`${enabled ? 'enabled  ' : 'skip/err '} ${vendor}`);
    if (!enabled) throw new Error('SONOFF\'s app could not be re-enabled; reconnect and try again.');
    return { app, launcher: 'enabled', note: `${note} Android enabled eWeLink.` };
  } catch (cause) {
    throw new LauncherError(app, cause);
  }
}
