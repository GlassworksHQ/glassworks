// Glassworks on the lululemon Studio Mirror 1.1 over adb, once patched stock Android 10 is up:
// installs :generic-android, disables all 8 stock Mirror packages for user 0 (never uninstalled),
// grants permissions, sets Glassworks as HOME, and applies the user's locale/timezone/clock settings.
//
// Android 10 allows legacy Wi-Fi APIs with SYSTEM_ALERT_WINDOW (verified live 2026-12-12: BLE Improv
// advertises and joins Wi-Fi with zero Device Owner required), so we only set active admin if available
// for screen-off (`dpm.lockNow()`).
import type { PanelShell } from '@glassworks/adb';
import { Steps, answerLines, applySettings, compileInBackground, dropAdmin, grantPermissions, isInstalled, type StepFn } from '@glassworks/app-adb';
import type { AppPhase, AppResult } from '@glassworks/kiln-core';
import { HOME, MIRROR11_APP, VENDOR_APPS } from './app';

export interface ProvisionOptions {
  apk: Uint8Array;
  locale?: string;
  timezone?: string;
  clock24?: boolean;
  /** Host clock, for a panel that never reached NTP. */
  now?: number;
  onPhase?: (p: AppPhase) => void;
}

/** What Android opens for HOME, as `cmd package resolve-activity --brief` prints it (its last line). */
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
  const keptNewer = await r.installOrKeep('glassworks', o.apk, true, MIRROR11_APP, { pushed: () => o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'install' }), the: 'the Mirror' });
  o.onPhase?.({ step: 'home' });
  r.step('Mirror\'s apps');
  for (const pkg of VENDOR_APPS) await r.disable(pkg);
  await grantPermissions(r, MIRROR11_APP);
  if (MIRROR11_APP.admin) {
    const adm = await p.run(`dpm set-active-admin ${MIRROR11_APP.admin}`);
    if (adm.code === 0 && !/Exception|Error|Not allowed/i.test(adm.out)) {
      r.detail('active admin: ok');
    } else {
      r.detail(`active admin skipped: ${adm.out.trim() || `exit ${adm.code}`}`);
    }
  }
  r.step('Home screen');
  await r.run(`cmd package set-home-activity ${HOME}`);
  const home = await homeActivity(p);
  if (home !== HOME && home !== brief(HOME)) {
    throw new Error(`Android still opens ${home || 'nothing'} for the home screen, not Glassworks`);
  }
  r.detail(`home: ${home}`);
  o.onPhase?.({ step: 'prefs' });
  o.onPhase?.({ step: 'start' });
  await applySettings(r, { locale: o.locale, timezone: o.timezone, useTimeZoneAgent: true, clock24: o.clock24, now: o.now }, MIRROR11_APP);
  const fastStart = await compileInBackground(r, MIRROR11_APP, o.apk);
  return { ...(keptNewer ? { keptNewer } : {}), ...(fastStart ? { fastStart } : {}) };
}

/**
 * Undo's "keep its settings": re-enables all 8 stock Mirror apps, drops Glassworks' device admin, and
 * removes or disables Glassworks so Android returns to Mirror's own launcher.
 */
export async function unprovision(
  p: PanelShell,
  on: StepFn = () => {},
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((res) => setTimeout(res, ms)),
): Promise<{ app: 'removed' | 'disabled' | 'running'; note: string }> {
  const r = new Steps(p, on);
  r.step('Mirror\'s apps');
  for (const pkg of VENDOR_APPS) await r.enable(pkg);
  r.step('Glassworks');
  if (!(await dropAdmin(p, sleep, MIRROR11_APP))) {
    return { app: 'running', note: 'Glassworks kept its device admin, so Android won\'t remove it yet.' };
  }
  const out = await r.try(`pm uninstall ${MIRROR11_APP.package}`);
  // a try after a lost connection finds it already gone
  if (/Success/.test(out) || !(await isInstalled(p, MIRROR11_APP.package))) {
    return { app: 'removed', note: 'Glassworks is removed, and Mirror\'s launcher is the home screen again.' };
  }
  const off = await r.try(`pm disable-user --user 0 ${MIRROR11_APP.package}`);
  if (!/new state: disabled/i.test(off) && !answerLines(await r.try(`pm list packages -d ${MIRROR11_APP.package}`)).includes(`package:${MIRROR11_APP.package}`)) {
    return { app: 'running', note: 'Glassworks could not be removed or turned off.' };
  }
  return { app: 'disabled', note: 'Glassworks is turned off, and Mirror\'s launcher is the home screen again.' };
}
