// Glassworks on the Wall Display X1i over adb, once the patched Android is up.
import type { PanelShell } from '@glassworks/adb';
import { Steps, applySettings, dropAdmin, grantPermissions, type StepFn } from '@glassworks/app-adb';
import type { AppPhase, AppResult } from '@glassworks/kiln-core';
import { HOME, VENDOR_ADMIN, VENDOR_APPS, X1I_APP } from './app';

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
  await grantPermissions(r, X1I_APP);
  if (X1I_APP.admin) {
    const owner = await p.run(`dpm set-device-owner ${X1I_APP.admin}`);
    const first = (s: string) => s.trim().split(/\r?\n/).find((l) => l.trim().length > 0)?.trim() ?? '';
    if (owner.code === 0 && !/Exception|Error|Not allowed/i.test(owner.out)) {
      r.detail('device owner: ok');
    } else {
      const lines = (await p.run('dumpsys device_policy')).out.split(/\r?\n/);
      const wantAdmin = `admin=ComponentInfo{${X1I_APP.admin}}`;
      const alreadyOwner = lines.some((l, idx) => l.trim() === 'Device Owner:' && lines[idx + 1]?.trim() === wantAdmin);
      if (alreadyOwner) {
        r.detail('device owner: already set');
      } else {
        r.detail(`device owner failed: ${first(owner.out) || `exit ${owner.code}`}; ensuring active admin`);
        const adm = await p.run(`dpm set-active-admin ${X1I_APP.admin}`);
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
  await applySettings(r, { locale: o.locale, timezone: o.timezone, useTimeZoneAgent: true, clock24: o.clock24, now: o.now }, X1I_APP);
  return {};
}

export const LAST_MS = 15_000;

export async function unprovision(p: PanelShell, on: StepFn = () => {}, sleep: (ms: number) => Promise<void> = (ms) => new Promise((res) => setTimeout(res, ms)), lastMs = LAST_MS):
  Promise<{ app: 'removed' | 'disabled' | 'running'; note: string }> {
  const r = new Steps(p, on);
  r.step('Glassworks');
  if (!(await dropAdmin(p, sleep, X1I_APP))) return { app: 'running', note: 'Glassworks kept its device admin, so Android won\'t remove it yet.' };
  const removed = /Success/.test(await r.try(`pm uninstall ${X1I_APP.package}`));
  if (!removed) await r.try(`pm disable-user --user 0 ${X1I_APP.package}`);
  r.step('Shelly\'s apps');
  const dpmVendor = `CLASSPATH=/system/framework/dpm.jar app_process /system/bin com.android.commands.dpm.Dpm set-device-owner ${VENDOR_ADMIN}`;
  const back = `${[...VENDOR_APPS].reverse().map((pkg) => `pm enable ${pkg}`).join('; ')}; ${dpmVendor}`;
  let stop = () => {};
  const gone = new Promise<undefined>((res) => { const t = setTimeout(res, lastMs); stop = () => clearTimeout(t); });
  const out = await Promise.race([p.run(back).then((x) => x.out, () => undefined), gone]).finally(() => stop());
  if (out === undefined) {
    r.detail('adb went quiet as Shelly\'s launcher started (it turns USB debugging off)');
  } else {
    for (const pkg of VENDOR_APPS) r.detail(`${out.includes(`Package ${pkg} new state: enabled`) ? 'enabled  ' : 'skip/err '} ${pkg}`);
    r.detail(out.includes('Success: Device owner set') ? 'device owner: restored to Shelly' : 'device owner: skipped (older Shelly firmware or already set)');
  }
  return removed
    ? { app: 'removed', note: 'Glassworks is removed, and Shelly\'s launcher is ready once the original software is restored.' }
    : { app: 'disabled', note: 'Glassworks is turned off, and Shelly\'s launcher is ready once the original software is restored.' };
}
