// Glassworks on the Wall Display XL over adb, once the patched Android is up: install it, grant what adb can, take the
// screen from Shelly's launcher (disabled for user 0, never uninstalled), make it the home activity so Android shows no
// chooser, then the person's settings. Undo's "keep its settings" gives the screen back the same way, in reverse.
import type { PanelShell } from '@glassworks/adb';
import { Steps, applySettings, compileInBackground, dropAdmin, grantPermissions, isInstalled, otherLaunchers, type StepFn } from '@glassworks/app-adb';
import type { AppPhase, AppResult } from '@glassworks/kiln-core';
import { HOME, VENDOR_ADMIN, VENDOR_APPS, XL_APP } from './app';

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
  const keptNewer = await r.installOrKeep('glassworks', o.apk, true, XL_APP, { pushed: () => o.onPhase?.({ step: 'apk', apk: 'kiosk', stage: 'install' }) });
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
  const others = await otherLaunchers(r, XL_APP, VENDOR_APPS);
  o.onPhase?.({ step: 'prefs' });
  o.onPhase?.({ step: 'start' });
  await applySettings(r, { locale: o.locale, timezone: o.timezone, useTimeZoneAgent: true, clock24: o.clock24, now: o.now }, XL_APP);
  const fastStart = await compileInBackground(r, XL_APP, o.apk);
  return { ...(others.length ? { otherLaunchers: others } : {}), ...(keptNewer ? { keptNewer } : {}), ...(fastStart ? { fastStart } : {}) };
}

/**
 * How long Undo's last command waits for adb. Stargate turns USB debugging off as it starts (`adb_enabled=0`, see
 * research/hardware.md), so the command that brings it back may never answer.
 */
export const LAST_MS = 15_000;

export interface UnprovisionOptions {
  /**
   * Queue a detached on-device `svc power reboot loader` in the same shell command as `pm enable cloud.shelly.stargate`.
   * 1. Survives Stargate immediately setting `adb_enabled=0` on 2.8.5/2.8.6+ so Kiln never loses the reboot trigger.
   * 2. `svc power reboot loader` runs Android's ShutdownThread, flushing PackageManagerService's 10 s debounced
   *    `package-restrictions.xml` synchronously before entering RockUSB Loader (`2207:350a`). An immediate `reboot:loader`
   *    bypasses shutdown and leaves Stargate `DISABLED_USER` + Device Owner on stock boot (stuck on FallbackHome).
   */
  rebootToLoader?: boolean;
}

/**
 * Undo's "keep its settings": Glassworks' device admin dropped and the app removed, then Shelly's apps enabled again
 * and Stargate's Device Owner restored (best-effort, for Shelly 2.8.5+) directly through dpm.jar (bypassing boot
 * frame 0.2.1's /system/bin/dpm guard so Android's DevicePolicyManagerService writes device_owner_2.xml and
 * device_policies.xml cleanly before stock boot.img is restored).
 *
 * Intentionally does NOT launch Stargate (`am start ... HOME`) while Glassworks' boot image is still flashed: on
 * Shelly 2.8.5/2.8.6, starting Stargate before stock boot is restored lets it turn USB debugging off and reboot back
 * into Glassworks' boot image, where first-boot provisioning sees Glassworks uninstalled and re-disables both Shelly
 * packages (#2346). Step 2 restores stock boot.img and reboots directly into Stargate.
 */
export async function unprovision(
  p: PanelShell,
  on: StepFn = () => {},
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((res) => setTimeout(res, ms)),
  lastMs = LAST_MS,
  options: UnprovisionOptions = {},
): Promise<{ app: 'removed' | 'disabled' | 'running'; note: string; adbDropped?: boolean; inRecovery?: boolean }> {
  const r = new Steps(p, on);
  r.step('Glassworks');
  if (!(await dropAdmin(p, sleep, XL_APP))) return { app: 'running', note: 'Glassworks kept its device admin, so Android won\'t remove it yet.' };
  let removed = /Success/.test(await r.try(`pm uninstall ${XL_APP.package}`));
  if (!removed) {
    // A retry after an earlier partial Undo finds the package already uninstalled. A lost connection throws instead.
    if (!(await isInstalled(p, XL_APP.package))) {
      removed = true;
    } else {
      const disOut = await r.try(`pm disable-user --user 0 ${XL_APP.package}`);
      const isDisabled = /new state: disabled/i.test(disOut) ||
        (await r.try(`pm list packages -d ${XL_APP.package}`)).includes(`package:${XL_APP.package}`);
      if (!isDisabled) {
        return { app: 'running', note: 'Glassworks could not be removed or turned off.' };
      }
    }
  }
  r.step('Shelly\'s apps');
  // Enable non-launcher vendor apps first so an early USB disconnect throws instead of looking like Stargate dropping ADB.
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
  const enableRes = await runBounded('pm enable cloud.shelly.stargate');
  if (enableRes === 'timeout') {
    throw new Error('Timed out waiting to re-enable Shelly\'s launcher; reconnect and try again.');
  }
  const enabled = enableRes.out.includes('Package cloud.shelly.stargate new state: enabled');
  r.detail(`${enabled ? 'enabled  ' : 'skip/err '} cloud.shelly.stargate`);
  if (!enabled) throw new Error('Shelly\'s launcher could not be re-enabled; reconnect and try again.');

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
