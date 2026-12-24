// Read-only preflight over an already authorized USB connection.
import type { PanelShell } from '@glassworks/adb';
import type { AppId } from '@glassworks/app-adb';
import { app } from '../../design/frame.json';

export const NSPANEL_APP = {
  package: app.id,
  activity: `${app.id}/${app.activity}`,
  admin: `${app.id}/${app.admin}`,
  home: `${app.id}/${app.home}`,
} satisfies AppId & { home: string };

/** The ABI this frame's APK ships: one arm64 build for the RK3326 (frames/sonoff-nspanel-pro-120/android). */
export const APK_ABI = 'arm64-v8a';

// Stock eWeLink launcher package; activity class moved from `.MainActivity` (3.7.0) to
// `com.coolkit.nspanelpro.ui.activity.MainActivity` (4.5.3). Accept any valid activity class under the stock package.
export const STOCK_PACKAGE = 'com.eWeLinkControlPanel';
export const STOCK_HOME = `${STOCK_PACKAGE}/.MainActivity`;
const IDENT = /^[A-Za-z_][A-Za-z0-9_$]*$/;

export function isStockHome(component: string): boolean {
  const slash = component.indexOf('/');
  if (slash === -1 || component.indexOf('/', slash + 1) !== -1) return false;
  if (component.slice(0, slash) !== STOCK_PACKAGE) return false;
  const raw = component.slice(slash + 1);
  const cls = raw.startsWith('.') ? raw.slice(1) : raw;
  return cls.length > 0 && cls.split('.').every((seg) => IDENT.test(seg));
}

function launcher(component: string) {
  if (component === NSPANEL_APP.home) return 'glassworks';
  if (isStockHome(component)) return 'stock';
  if (component === 'android/com.android.internal.app.ResolverActivity') return 'chooser';
  // Settings' direct-boot HOME: Android 8.1 shows it from sys.boot_completed until user 0's storage unlocks.
  if (/^com\.android\.settings\/(?:com\.android\.settings)?\.(?:FallbackHome|CryptKeeper)$/.test(component)) return 'starting';
  return 'other';
}

// Only expose the role, never the other administrator's name or the raw policy dump.
function owner(policy: string) {
  // [ \t]* rather than \s*: with /m, \s* at a line start could run across line breaks and backtrack.
  if (!/^[ \t]*Current Device Policy Manager state:/m.test(policy)) return 'unknown';
  const block = /^[ \t]*Device Owner:[ \t]*\r?\n[ \t]*admin=ComponentInfo\{([^}]+)\}/m.exec(policy);
  if (block) return block[1] === NSPANEL_APP.admin ? 'glassworks' : 'other';
  if (/Device Owner/i.test(policy)) return 'unknown';
  return /^[ \t]*Enabled Device Admins \(User 0(?:, provisioningState: \d+)?\):/m.test(policy) ? 'none' : 'unknown';
}

/** Recognizing a HOME candidate or policy is not permission to change either. */
/** checkAndroid's error when a read fails (Android still starting, or USB): the one worth trying again. */
export const UNREADABLE = 'Could not verify the panel over USB.';

export async function checkAndroid(panel: Pick<PanelShell, 'run'>, signal?: AbortSignal) {
  const read = async (command: string) => {
    const { code, out } = await panel.run(command, signal);
    if (code !== 0) throw new Error(UNREADABLE);
    return out.trim();
  };
  // Match NsPanelFrame's model check. The 86 also reports px30_evb.
  if (!/^NSPanel120P_[0-9]+\.[0-9]+\.[0-9]+$/.test(await read('getprop ro.product.version')) ||
      await read('getprop ro.product.device') !== 'px30_evb' ||
      await read('getprop ro.board.platform') !== 'rk3326' ||
      await read('getprop ro.build.version.sdk') !== '27') {
    throw new Error('Expected NSPanel Pro 120 on Android 8.1 (RK3326).');
  }
  const packages = await read(`pm list packages ${NSPANEL_APP.package}`);
  const home = await read('cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME');
  const policy = await read('dumpsys device_policy');
  return {
    installed: packages.split(/\r?\n/).includes(`package:${NSPANEL_APP.package}`),
    home: launcher(home.split(/\r?\n/).at(-1) ?? ''),
    deviceOwner: owner(policy),
  };
}
