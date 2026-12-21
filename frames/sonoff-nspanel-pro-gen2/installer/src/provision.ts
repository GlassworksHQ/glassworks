// Glassworks on the SONOFF NSPanel Pro (Gen 2) over adb, once the patched Android is up.
import type { PanelShell } from '@glassworks/adb';
import { Steps, applySettings, dropAdmin, grantPermissions, type StepFn } from '@glassworks/app-adb';
import type { AppPhase, AppResult } from '@glassworks/kiln-core';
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
  const r = new Steps(p, onStep);
  // Hold HOME while provisioning so an interrupted install never lets the agent take HOME early.
  await r.try(`touch ${HOME_HOLD}`);
  r.step('Install Glassworks');
  o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'copy' });
  await r.install('glassworks', o.apk, true, () => o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'install' }));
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
  return {};
}

export const LAST_MS = 15_000;
export const RADIO_OFF_MS = 90_000;
export const RADIO_POLL_MS = 1_000;

async function restoreRadioNcp(
  p: PanelShell,
  r: Steps,
  sleep: (ms: number) => Promise<void>,
  timeoutMs: number,
  pollMs: number,
): Promise<void> {
  const mode = (await p.run('getprop persist.glassworks.radio_mode')).out.trim();
  const status = (await p.run('getprop sys.glassworks.radio.status')).out.trim();
  const needsRestore = (mode !== '' && mode !== 'off') || (status !== '' && status !== 'ok off');
  if (!needsRestore) return;

  r.step('Radio firmware');
  const agentState = (await p.run('getprop init.svc.glassworks_agent')).out.trim();
  if (agentState !== 'running') {
    throw new Error('The frame agent is not running to restore Zigbee NCP firmware. Restart the panel and retry Undo.');
  }
  const set = await p.run('setprop persist.glassworks.radio_mode off');
  if (set.code !== 0) {
    throw new Error('Could not switch radio mode to off before Undo. Reconnect and try again.');
  }
  r.detail(`restoring Zigbee NCP firmware (was ${mode || status})`);
  let last = status;
  for (let waited = 0; waited < timeoutMs; waited += pollMs) {
    last = (await p.run('getprop sys.glassworks.radio.status')).out.trim();
    if (last === 'ok off') {
      r.detail('Zigbee NCP firmware restored (ok off)');
      return;
    }
    if (last.startsWith('error ')) {
      throw new Error(`Radio firmware did not return to Zigbee NCP (${last}). Keep power connected and retry Undo.`);
    }
    await sleep(pollMs);
  }
  throw new Error(`Timed out waiting for Zigbee NCP firmware to restore (last status: ${last || 'none'}). Keep power connected and retry Undo.`);
}

export async function unprovision(
  p: PanelShell,
  on: StepFn = () => {},
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((res) => { setTimeout(res, ms); }),
  lastMs = LAST_MS,
  radioMs = RADIO_OFF_MS,
  radioPollMs = RADIO_POLL_MS,
): Promise<{ app: 'removed' | 'disabled' | 'running'; note: string }> {
  const r = new Steps(p, on);
  // Restore the EFR32MG24 back to Zigbee NCP before removing Glassworks or handing HOME back to eWeLink.
  await restoreRadioNcp(p, r, sleep, radioMs, radioPollMs);
  r.step('Glassworks');
  if (!(await dropAdmin(p, sleep, GEN2_APP))) return { app: 'running', note: 'Glassworks kept its device admin, so Android won\'t remove it yet.' };
  const removed = /Success/.test(await r.try(`pm uninstall ${GEN2_APP.package}`));
  if (!removed) {
    const disOut = await r.try(`pm disable-user --user 0 ${GEN2_APP.package}`);
    const isDisabled = /new state: disabled/i.test(disOut) ||
      (await r.try(`pm list packages -d ${GEN2_APP.package}`)).includes(`package:${GEN2_APP.package}`);
    if (!isDisabled) {
      return { app: 'running', note: 'Glassworks could not be removed or turned off.' };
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
  const outcome = await Promise.race([
    p.run(`pm enable ${vendor}`).then((x) => ({ kind: 'done' as const, out: x.out, code: x.code })),
    gone.then(() => ({ kind: 'timeout' as const })),
  ]).finally(() => { stop(); });
  if (outcome.kind === 'timeout') {
    r.detail('adb went quiet as SONOFF\'s app started (it turns USB debugging off)');
  } else {
    const enabled = outcome.code === 0 && outcome.out.includes(`Package ${vendor} new state: enabled`);
    r.detail(`${enabled ? 'enabled  ' : 'skip/err '} ${vendor}`);
    if (!enabled) throw new Error('SONOFF\'s app could not be re-enabled; reconnect and try again.');
  }
  return removed
    ? { app: 'removed', note: 'Glassworks is removed, and eWeLink is ready once the original software is restored.' }
    : { app: 'disabled', note: 'Glassworks is turned off, and eWeLink is ready once the original software is restored.' };
}
