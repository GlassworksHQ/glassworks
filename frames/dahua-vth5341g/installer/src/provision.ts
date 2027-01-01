// Glassworks on the Dahua VTH5341G-W over adb, once the patched Android 8.1 boot image is up.
import type { PanelShell } from '@glassworks/adb';
import { Steps, applySettings, compileInBackground, dropAdmin, grantPermissions, isInstalled, type StepFn } from '@glassworks/app-adb';
import type { AppPhase, AppResult } from '@glassworks/kiln-core';
import { DEBLOAT_MODULE_DIR, HOME, OVERLAYS_MODULE_DIR, VENDOR_APPS, VTH_APP } from './app';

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
  return pkg && cls && cls.startsWith(`${pkg}.`) ? `${pkg}/${cls.slice(pkg.length)}` : activity;
};

export async function provision(p: PanelShell, o: ProvisionOptions, onStep: StepFn = () => {}): Promise<AppResult> {
  const r = new Steps(p, onStep);
  r.step('Install Glassworks');
  o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'copy' });
  const keptNewer = await r.installOrKeep('glassworks', o.apk, true, VTH_APP, { pushed: () => o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'install' }) });
  o.onPhase?.({ step: 'home' });
  r.step('Dahua apps');
  for (const pkg of VENDOR_APPS) await r.disable(pkg);
  await grantPermissions(r, VTH_APP);
  if (VTH_APP.admin) {
    const owner = await p.run(`dpm set-device-owner ${VTH_APP.admin}`);
    const first = (s: string) => s.trim().split(/\r?\n/).find((l) => l.trim().length > 0)?.trim() ?? '';
    if (owner.code === 0 && !/Exception|Error|Not allowed/i.test(owner.out)) {
      r.detail('device owner: ok');
    } else {
      const lines = (await p.run('dumpsys device_policy')).out.split(/\r?\n/);
      const wantAdmin = `admin=ComponentInfo{${VTH_APP.admin}}`;
      const alreadyOwner = lines.some((l, idx) => l.trim() === 'Device Owner:' && lines[idx + 1]?.trim() === wantAdmin);
      if (alreadyOwner) {
        r.detail('device owner: already set');
      } else {
        r.detail(`device owner failed: ${first(owner.out) || `exit ${owner.code}`}; ensuring active admin`);
        const adm = await p.run(`dpm set-active-admin ${VTH_APP.admin}`);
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
  await r.try(`cmd package set-home-activity ${HOME}`);
  const home = await homeActivity(p);
  if (home !== HOME && home !== brief(HOME)) throw new Error(`Android still opens ${home || 'nothing'} for the home screen, not Glassworks`);
  r.detail(`home: ${home}`);
  o.onPhase?.({ step: 'prefs' });
  o.onPhase?.({ step: 'start' });
  await r.try('settings put global auto_time 1');
  // Let Android create a HOME task before the protected settings command reaches MainActivity.
  const opened = await r.try(`am start -W -a android.intent.action.MAIN -c android.intent.category.HOME -p ${VTH_APP.package}`).catch(() => '');
  r.detail(`Open HOME: ${opened.trim() || 'no response'}`);
  await applySettings(r, { locale: o.locale, timezone: o.timezone, useTimeZoneAgent: true, clock24: o.clock24, now: o.now }, VTH_APP);
  const fastStart = await compileInBackground(r, VTH_APP, o.apk);
  return { ...(keptNewer ? { keptNewer } : {}), ...(fastStart ? { fastStart } : {}) };
}

export const LAST_MS = 15_000;

export interface UnprovisionOptions {
  /** Queue detached `svc power reboot loader || reboot loader` after re-enabling stock Dahua apps. */
  rebootToLoader?: boolean;
}

export async function unprovision(
  p: PanelShell,
  on: StepFn = () => {},
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((res) => setTimeout(res, ms)),
  _lastMs = LAST_MS,
  options: UnprovisionOptions = {},
): Promise<{ app: 'removed' | 'disabled' | 'running'; note: string; inRecovery?: boolean }> {
  const r = new Steps(p, on);
  r.step('Glassworks');
  if (!(await dropAdmin(p, sleep, VTH_APP))) {
    return { app: 'running', note: 'Glassworks kept its device admin, so Android won\'t remove it yet.' };
  }
  let removed = /Success/.test(await r.try(`pm uninstall ${VTH_APP.package}`));
  if (!removed) {
    // A retry after an earlier partial Undo finds the package already uninstalled. A lost connection throws instead.
    if (!(await isInstalled(p, VTH_APP.package))) {
      removed = true;
    } else {
      const disOut = await r.try(`pm disable-user --user 0 ${VTH_APP.package}`);
      const isDisabled = /new state: disabled/i.test(disOut) ||
        (await r.try(`pm list packages -d ${VTH_APP.package}`)).includes(`package:${VTH_APP.package}`);
      if (!isDisabled) {
        return { app: 'running', note: 'Glassworks could not be removed or turned off.' };
      }
    }
  }
  r.step('Dahua apps');
  await r.try(`su -c "rm -rf ${DEBLOAT_MODULE_DIR} ${OVERLAYS_MODULE_DIR}"`);
  for (const pkg of [...VENDOR_APPS].reverse()) {
    const res = await p.run(`pm enable ${pkg}`);
    const label = res.out.includes(`Package ${pkg} new state: enabled`)
      ? 'enabled  '
      : /Unknown package/i.test(res.out)
        ? 'masked   '
        : 'skip/err ';
    r.detail(`${label} ${pkg}`);
  }
  if (options.rebootToLoader) {
    const reboot = await p.run('su -c "sync; (nohup sh -c \'sleep 1; svc power reboot loader || reboot loader\' >/dev/null 2>&1 < /dev/null &)"');
    r.step('Restart into recovery mode');
    if (reboot.code === 0) {
      r.detail('queued graceful shutdown into stock U-Boot RockUSB Loader');
      return {
        app: removed ? 'removed' : 'disabled',
        note: removed
          ? 'Glassworks is removed, Dahua\'s apps are back on, and the panel is restarting into recovery mode.'
          : 'Glassworks is turned off, Dahua\'s apps are back on, and the panel is restarting into recovery mode.',
        inRecovery: true,
      };
    }
    const reason = reboot.out.trim().split(/\r?\n/).find((l) => l.trim().length > 0)?.trim() || `exit ${reboot.code}`;
    r.detail(`could not queue loader reboot (${reason})`);
    return {
      app: removed ? 'removed' : 'disabled',
      note: removed
        ? 'Glassworks is removed and Dahua\'s apps are back on, but the panel did not restart into recovery mode automatically. Retry or bridge TP1–TP2 to enter recovery.'
        : 'Glassworks is turned off and Dahua\'s apps are back on, but the panel did not restart into recovery mode automatically. Retry or bridge TP1–TP2 to enter recovery.',
    };
  }
  return {
    app: removed ? 'removed' : 'disabled',
    note: removed
      ? 'Glassworks is removed, and Dahua\'s apps are ready once the original boot image is restored.'
      : 'Glassworks is turned off, and Dahua\'s apps are ready once the original boot image is restored.',
  };
}
