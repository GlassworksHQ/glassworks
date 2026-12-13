// Glassworks on the Wall Display XL over adb, once the patched Android is up: install it, grant what adb can, take the
// screen from Shelly's launcher (disabled for user 0, never uninstalled), make it the home activity so Android shows no
// chooser, then the person's settings. Undo's "keep its settings" gives the screen back the same way, in reverse.
import type { PanelShell } from '@glassworks/adb';
import { Steps, applySettings, dropAdmin, grantPermissions, type StepFn } from '@glassworks/app-adb';
import type { AppPhase, AppResult } from '@glassworks/kiln-core';
import { HOME, VENDOR_APPS, XL_APP } from './app';

export interface ProvisionOptions {
  apk: Uint8Array;
  locale?: string;
  timezone?: string;
  clock24?: boolean;
  /** This computer's clock, for a panel that never reached a time server. */
  now?: number;
  onPhase?: (p: AppPhase) => void;
}

/** What Android opens for HOME, as `cmd package resolve-activity --brief` prints it (its last line). */
export async function homeActivity(p: PanelShell): Promise<string> {
  const out = (await p.run('cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME')).out;
  return out.trim().split(/\r?\n/).at(-1)?.trim() ?? '';
}

/** The activity as `resolve-activity` prints it: `pkg/.Cls` when the class is under the package. */
const brief = (activity: string) => {
  const [pkg, cls] = activity.split('/');
  return cls?.startsWith(`${pkg}.`) ? `${pkg}/${cls.slice(pkg!.length)}` : activity;
};

export async function provision(p: PanelShell, o: ProvisionOptions, onStep: StepFn = () => {}): Promise<AppResult> {
  const r = new Steps(p, onStep);
  r.step('Install Glassworks');
  o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'copy' });
  await r.install('glassworks', o.apk, true, () => o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'install' }));
  o.onPhase?.({ step: 'home' });
  r.step('Shelly\'s launcher');
  for (const pkg of VENDOR_APPS) await r.disable(pkg);
  await grantPermissions(r, XL_APP);
  // Android 11 restricts WifiManager.addNetwork() to the device owner (SYSTEM_ALERT_WINDOW is no longer enough, unlike
  // Android 10). Stock Blake has zero accounts and device_admin enabled, so Improv joins Wi-Fi directly without waiting
  // on suggestions; `remove_admin` clears device owner on Undo. Log any failure and retry active admin so screen-off
  // (`dpm.lockNow()`) is never silently left broken.
  if (XL_APP.admin) {
    const owner = await p.run(`dpm set-device-owner ${XL_APP.admin}`);
    const first = (s: string) => s.trim().split(/\r?\n/).find((l) => l.trim().length > 0)?.trim() ?? '';
    const esc = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    if (owner.code === 0 && !/Exception|Error|Not allowed/i.test(owner.out)) {
      r.detail('device owner: ok');
    } else {
      const policy = (await p.run('dumpsys device_policy')).out;
      if (new RegExp(`Device Owner:[ \\t]*\\r?\\n[ \\t]*admin=ComponentInfo\\{${esc(XL_APP.admin)}\\}`).test(policy)) {
        r.detail('device owner: already set');
      } else {
        r.detail(`device owner failed: ${first(owner.out) || `exit ${owner.code}`}; ensuring active admin`);
        const adm = await p.run(`dpm set-active-admin ${XL_APP.admin}`);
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
  await r.run(`cmd package set-home-activity ${HOME}`);
  const home = await homeActivity(p);
  if (home !== HOME && home !== brief(HOME)) throw new Error(`Android still opens ${home || 'nothing'} for the home screen, not Glassworks`);
  r.detail(`home: ${home}`);
  o.onPhase?.({ step: 'prefs' });
  o.onPhase?.({ step: 'start' });
  await applySettings(r, { locale: o.locale, timezone: o.timezone, clock24: o.clock24, now: o.now }, XL_APP);
  return {};
}

/**
 * How long Undo's last command waits for adb. Stargate turns USB debugging off as it starts (`adb_enabled=0`, see
 * research/hardware.md), so the command that brings it back may never answer.
 */
export const LAST_MS = 15_000;

/**
 * Undo's "keep its settings": Glassworks' device admin dropped and the app removed, then Shelly's apps enabled again
 * and HOME started, so Android's home is Stargate again. The stock boot and loader go back after this, from the backup.
 * Shelly's apps come back last, in one command, Stargate after its placeholder: Stargate switches adb off as soon as it
 * runs, so nothing that needs an answer can follow it.
 */
export async function unprovision(p: PanelShell, on: StepFn = () => {}, sleep: (ms: number) => Promise<void> = (ms) => new Promise((res) => setTimeout(res, ms)), lastMs = LAST_MS):
  Promise<{ app: 'removed' | 'disabled' | 'running'; note: string }> {
  const r = new Steps(p, on);
  r.step('Glassworks');
  if (!(await dropAdmin(p, sleep, XL_APP))) return { app: 'running', note: 'Glassworks kept its device admin, so Android won\'t remove it yet.' };
  const removed = /Success/.test(await r.try(`pm uninstall ${XL_APP.package}`));
  if (!removed) await r.try(`pm disable-user --user 0 ${XL_APP.package}`);
  r.step('Shelly\'s apps');
  const back = `${[...VENDOR_APPS].reverse().map((pkg) => `pm enable ${pkg}`).join('; ')}; am start -a android.intent.action.MAIN -c android.intent.category.HOME`;
  let stop = () => {};
  const gone = new Promise<undefined>((res) => { const t = setTimeout(res, lastMs); stop = () => clearTimeout(t); });
  const out = await Promise.race([p.run(back).then((x) => x.out, () => undefined), gone]).finally(() => stop());
  if (out === undefined) r.detail('adb went quiet as Shelly\'s launcher started (it turns USB debugging off)');
  else for (const pkg of VENDOR_APPS) r.detail(`${out.includes(`Package ${pkg} new state: enabled`) ? 'enabled  ' : 'skip/err '} ${pkg}`);
  return removed
    ? { app: 'removed', note: 'Glassworks is removed, and Shelly\'s launcher is the home screen again.' }
    : { app: 'disabled', note: 'Glassworks is turned off, and Shelly\'s launcher is the home screen again.' };
}
