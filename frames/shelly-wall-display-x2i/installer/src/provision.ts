// Glassworks on the Wall Display X2i over adb, once the patched Android is up.
import type { PanelShell } from '@glassworks/adb';
import { Steps, applySettings, compileInBackground, dropAdmin, grantPermissions, isInstalled, type StepFn } from '@glassworks/app-adb';
import type { AppPhase, AppResult } from '@glassworks/kiln-core';
import { HOME, VENDOR_ADMIN, VENDOR_APPS, X2I_APP } from './app';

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
  const keptNewer = await r.installOrKeep('glassworks', o.apk, true, X2I_APP, { pushed: () => o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'install' }) });
  o.onPhase?.({ step: 'home' });
  r.step('Shelly\'s launcher');
  for (const pkg of VENDOR_APPS) await r.disable(pkg);
  await grantPermissions(r, X2I_APP);
  if (X2I_APP.admin) {
    const owner = await p.run(`dpm set-device-owner ${X2I_APP.admin}`);
    const first = (s: string) => s.trim().split(/\r?\n/).find((l) => l.trim().length > 0)?.trim() ?? '';
    if (owner.code === 0 && !/Exception|Error|Not allowed/i.test(owner.out)) {
      r.detail('device owner: ok');
    } else {
      const lines = (await p.run('dumpsys device_policy')).out.split(/\r?\n/);
      const wantAdmin = `admin=ComponentInfo{${X2I_APP.admin}}`;
      const alreadyOwner = lines.some((l, idx) => l.trim() === 'Device Owner:' && lines[idx + 1]?.trim() === wantAdmin);
      if (alreadyOwner) {
        r.detail('device owner: already set');
      } else {
        r.detail(`device owner failed: ${first(owner.out) || `exit ${owner.code}`}; ensuring active admin`);
        const adm = await p.run(`dpm set-active-admin ${X2I_APP.admin}`);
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
  await applySettings(r, { locale: o.locale, timezone: o.timezone, useTimeZoneAgent: true, clock24: o.clock24, now: o.now }, X2I_APP);
  const fastStart = await compileInBackground(r, X2I_APP, o.apk);
  return { ...(keptNewer ? { keptNewer } : {}), ...(fastStart ? { fastStart } : {}) };
}

export const LAST_MS = 15_000;

export interface UnprovisionOptions {
  /**
   * Queue a detached on-device `svc power reboot loader` in the same shell command as `pm enable cloud.shelly.stargate`.
   * Verified on real X2i silicon (2026-12-25):
   * 1. Survives Stargate immediately setting `adb_enabled=0` on 2.8.6+ so Kiln never loses the reboot trigger.
   * 2. `svc power reboot loader` runs Android's ShutdownThread, flushing PackageManagerService's 10 s debounced
   *    `package-restrictions.xml` synchronously before entering RockUSB Loader (`2207:330d`). An immediate `reboot:loader`
   *    bypasses shutdown and leaves Stargate `DISABLED_USER` + Device Owner on stock boot (stuck on FallbackHome).
   */
  rebootToLoader?: boolean;
}

export async function unprovision(
  p: PanelShell,
  on: StepFn = () => {},
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((res) => setTimeout(res, ms)),
  lastMs = LAST_MS,
  options: UnprovisionOptions = {},
): Promise<{ app: 'removed' | 'disabled' | 'running'; note: string; adbDropped?: boolean; inRecovery?: boolean }> {
  const r = new Steps(p, on);
  r.step('Glassworks');
  if (!(await dropAdmin(p, sleep, X2I_APP))) return { app: 'running', note: 'Glassworks kept its device admin, so Android won\'t remove it yet.' };
  let removed = /Success/.test(await r.try(`pm uninstall ${X2I_APP.package}`));
  if (!removed) {
    // A retry after an earlier partial Undo finds the package already uninstalled. A lost connection throws instead.
    if (!(await isInstalled(p, X2I_APP.package))) {
      removed = true;
    } else {
      const disOut = await r.try(`pm disable-user --user 0 ${X2I_APP.package}`);
      const isDisabled = /new state: disabled/i.test(disOut) ||
        (await r.try(`pm list packages -d ${X2I_APP.package}`)).includes(`package:${X2I_APP.package}`);
      if (!isDisabled) {
        return { app: 'running', note: 'Glassworks could not be removed or turned off.' };
      }
    }
  }
  r.step('Shelly\'s apps');
  const otherVendor = [...VENDOR_APPS].reverse().filter((pkg) => pkg !== 'cloud.shelly.stargate');
  for (const pkg of otherVendor) {
    const res = await p.run(`pm enable ${pkg}`);
    r.detail(`${res.out.includes(`Package ${pkg} new state: enabled`) ? 'enabled  ' : 'skip/err '} ${pkg}`);
  }
  const runBounded = async (cmd: string): Promise<{ out: string; code: number } | 'timeout'> => {
    const ctrl = new AbortController();
    const timer = setTimeout(() => { ctrl.abort(); }, lastMs);
    try {
      return await Promise.race([
        p.run(cmd, ctrl.signal),
        new Promise<'timeout'>((res) => {
          ctrl.signal.addEventListener('abort', () => { res('timeout'); }, { once: true });
        }),
      ]);
    } finally {
      clearTimeout(timer);
    }
  };
  const dpmVendor = `CLASSPATH=/system/framework/dpm.jar app_process /system/bin com.android.commands.dpm.Dpm set-device-owner ${VENDOR_ADMIN}`;
  if (options.rebootToLoader) {
    const cmd = `pm enable cloud.shelly.stargate && (nohup sh -c 'sleep 1; ${dpmVendor} >/dev/null 2>&1; sync; svc power reboot loader || reboot loader' >/dev/null 2>&1 </dev/null &)`;
    const enableRes = await runBounded(cmd);
    if (enableRes === 'timeout') {
      throw new Error('Timed out waiting to re-enable Shelly\'s launcher; reconnect and try again.');
    }
    const enabled = enableRes.out.includes('Package cloud.shelly.stargate new state: enabled');
    r.detail(`${enabled ? 'enabled  ' : 'skip/err '} cloud.shelly.stargate`);
    if (!enabled) throw new Error('Shelly\'s launcher could not be re-enabled; reconnect and try again.');
    r.step('Restart into recovery mode');
    r.detail('queued graceful shutdown into RockUSB Loader (svc power reboot loader)');
    return {
      app: removed ? 'removed' : 'disabled',
      note: removed
        ? 'Glassworks is removed, Shelly\'s launcher is back on, and the panel is restarting into recovery mode.'
        : 'Glassworks is turned off, Shelly\'s launcher is back on, and the panel is restarting into recovery mode.',
      inRecovery: true,
    };
  }
  // Enable Stargate first and require explicit confirmation: a timeout before confirmation cannot prove Stargate was re-enabled.
  const enableRes = await runBounded('pm enable cloud.shelly.stargate');
  if (enableRes === 'timeout') {
    throw new Error('Timed out waiting to re-enable Shelly\'s launcher; reconnect and try again.');
  }
  const enabled = enableRes.out.includes('Package cloud.shelly.stargate new state: enabled');
  r.detail(`${enabled ? 'enabled  ' : 'skip/err '} cloud.shelly.stargate`);
  if (!enabled) throw new Error('Shelly\'s launcher could not be re-enabled; reconnect and try again.');

  // Restore Stargate Device Owner next. If Stargate already started and disabled USB debugging, treat a timeout/disconnect here as adbDropped.
  let adbDropped = false;
  try {
    const dpmRes = await runBounded(dpmVendor);
    if (dpmRes === 'timeout') {
      adbDropped = true;
      r.detail('adb went quiet as Shelly\'s launcher started (it turns USB debugging off)');
    } else {
      r.detail(dpmRes.out.includes('Success: Device owner set') ? 'device owner: restored to Shelly' : 'device owner: skipped (older Shelly firmware or already set)');
    }
  } catch {
    adbDropped = true;
    r.detail('adb disconnected as Shelly\'s launcher started');
  }
  const base = removed
    ? { app: 'removed' as const, note: 'Glassworks is removed, and Shelly\'s launcher is ready once the original software is restored.' }
    : { app: 'disabled' as const, note: 'Glassworks is turned off, and Shelly\'s launcher is ready once the original software is restored.' };
  return adbDropped ? { ...base, adbDropped: true } : base;
}
