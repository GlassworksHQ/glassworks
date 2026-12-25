// Apolosign Digital Calendar installer recipe: thin wrapper around @glassworks/generic-android-installer
// for the 15.6", 21.5", and 27" RK3576 wall calendars (Android 15-16, no root, no camera).
import type { PanelShell } from '@glassworks/adb';
import { installGeneric, planInstall, undoGeneric } from '@glassworks/generic-android-installer';
import type { UsbApp, UsbDebugSteps, UsbIdentified, UsbInstallOptions, UsbInstalled, UsbPlan } from '@glassworks/kiln-core';

const ANDROID_DOCS = {
  title: 'Android Developers: Configure on-device developer options',
  href: 'https://developer.android.com/studio/debug/dev-options',
};

/** Apolosign's vendor screensaver app, which draws a full-screen clock/agenda overlay over Android dreams. */
export const VENDOR_SCREENSAVER_PKG = 'com.elclcd.screensaver';
const PREV_SCREENSAVER_KEY = 'glassworks_prev_screensaver_enabled';

/** How to turn on USB debugging on an Apolosign Digital Calendar (Android 15-16). */
export const APOLOSIGN_STEPS: UsbDebugSteps = {
  unlock: {
    path: ['Settings', 'About tablet'],
    tap: 'Build number',
    note: 'Switch from Calendar Mode to Android Mode first if Settings is hidden.',
  },
  debugging: [
    {
      path: ['Settings', 'System', 'Developer options', 'USB debugging'],
      when: 'Android 15 and newer',
      note: 'Use a USB-A to USB-C data cable. If the calendar does not prompt to allow this computer, install from its own browser instead.',
    },
  ],
  sources: [ANDROID_DOCS],
};

/** Every unit on /apolosign-calendar is an Apolosign Digital Calendar; no brand picker needed. */
export function identifyApolosign(): UsbIdentified {
  return {
    brand: { id: 'apolosign', name: 'Apolosign' },
    model: { name: 'Apolosign Digital Calendar', frame: 'apolosign-calendar' },
    steps: APOLOSIGN_STEPS,
    tested: true,
    pick: false,
  };
}

/** Read-only install plan, preserving Apolosign Digital Calendar identity for Kiln's Done card. */
export async function planApolosign(shell: PanelShell, apk: Uint8Array): Promise<UsbPlan> {
  const plan = await planInstall(shell, apk);
  return { ...plan, identified: identifyApolosign() };
}

/**
 * Best-effort reversible suppression of Apolosign's screensaver overlay (com.elclcd.screensaver):
 * 1. Saves the prior `screensaver_enabled` value (once, so re-running install keeps the stock value)
 *    and sets `settings put secure screensaver_enabled 0` so Android dreams do not trigger the overlay.
 * 2. If `com.elclcd.screensaver` is installed, denies its `SYSTEM_ALERT_WINDOW` appop.
 * Never throws so an unsupported firmware build still finishes installing Glassworks.
 */
async function disableVendorScreensaver(shell: PanelShell, onStep?: (step: string, detail?: string) => void): Promise<void> {
  try {
    const saved = (await shell.run(`settings get secure ${PREV_SCREENSAVER_KEY}`)).out.trim();
    if (!saved || saved === 'null') {
      const prev = (await shell.run('settings get secure screensaver_enabled')).out.trim();
      if (prev === '0' || prev === '1') {
        await shell.run(`settings put secure ${PREV_SCREENSAVER_KEY} ${prev}`);
      }
    }
    const off = await shell.run('settings put secure screensaver_enabled 0');
    onStep?.(
      'Disabling system screensaver',
      off.code === 0 ? 'screensaver_enabled=0 (restored on Undo)' : `skipped (${off.out.trim() || `exit ${off.code}`})`,
    );
  } catch {
    // Non-fatal vendor quirk mitigation.
  }
  try {
    const has = await shell.run(`pm path ${VENDOR_SCREENSAVER_PKG}`);
    if (has.code === 0 && /^package:/m.test(has.out)) {
      const deny = await shell.run(`appops set ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW deny`);
      onStep?.(
        'Disabling Apolosign screensaver overlay',
        deny.code === 0 ? `${VENDOR_SCREENSAVER_PKG} overlay denied` : `skipped (${deny.out.trim() || `exit ${deny.code}`})`,
      );
    }
  } catch {
    // Non-fatal vendor quirk mitigation.
  }
}

/** Reverses disableVendorScreensaver() during Undo. Never throws. */
async function restoreVendorScreensaver(shell: PanelShell, onStep?: (step: string, detail?: string) => void): Promise<void> {
  try {
    const has = await shell.run(`pm path ${VENDOR_SCREENSAVER_PKG}`);
    if (has.code === 0 && /^package:/m.test(has.out)) {
      const restored = await shell.run(`appops set ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW default`);
      onStep?.(
        'Restoring Apolosign screensaver overlay',
        restored.code === 0 ? `${VENDOR_SCREENSAVER_PKG} overlay restored` : `skipped (${restored.out.trim() || `exit ${restored.code}`})`,
      );
    }
  } catch {
    // Best-effort undo.
  }
  try {
    const prev = (await shell.run(`settings get secure ${PREV_SCREENSAVER_KEY}`)).out.trim();
    if (prev === '0' || prev === '1') {
      await shell.run(`settings put secure screensaver_enabled ${prev}`);
      await shell.run(`settings delete secure ${PREV_SCREENSAVER_KEY}`);
      onStep?.('Restoring system screensaver', `screensaver_enabled=${prev}`);
    }
  } catch {
    // Best-effort undo.
  }
}

/**
 * Installs Glassworks for generic Android on an Apolosign Digital Calendar, omitting Camera from the
 * reported grants because the Digital Calendar models have no built-in camera, and reversibly disabling
 * Android's screensaver and Apolosign's screensaver overlay.
 */
export async function installApolosign(shell: PanelShell, o: UsbInstallOptions): Promise<UsbInstalled> {
  const { onPhase } = o;
  const installed = await installGeneric(shell, {
    ...o,
    onPhase: onPhase
      ? (phase) => onPhase(phase.step === 'granted' ? { ...phase, grants: phase.grants.filter((g) => g.what !== 'camera') } : phase)
      : undefined,
  });
  await disableVendorScreensaver(shell, o.onStep);
  return {
    ...installed,
    plan: { ...installed.plan, identified: identifyApolosign() },
    grants: installed.grants.filter((g) => g.what !== 'camera'),
  };
}

/** Removes Glassworks and restores any screensaver settings changed during install. */
export async function undoApolosign(
  shell: PanelShell,
  o?: { onStep?: (step: string, detail?: string) => void; sleep?: (ms: number) => Promise<void> },
): Promise<{ removed: UsbApp[] }> {
  const result = await undoGeneric(shell, o);
  await restoreVendorScreensaver(shell, o?.onStep);
  return result;
}

/** The outside work each step stands on (kiln-core StepCredits): none, the app and Android's own tools only. */
export const credits = {};
