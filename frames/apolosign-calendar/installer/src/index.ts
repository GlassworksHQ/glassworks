// Apolosign Digital Calendar installer recipe: thin wrapper around @glassworks/generic-android-installer
// for the 15.6", 21.5", and 27" RK3576 wall calendars (Android 15-16, no root, no camera).
import type { PanelShell } from '@glassworks/adb';
import { installGeneric, planInstall, undoGeneric } from '@glassworks/generic-android-installer';
import type { UsbDebugSteps, UsbIdentified, UsbInstallOptions, UsbInstalled, UsbPlan } from '@glassworks/kiln-core';

const ANDROID_DOCS = {
  title: 'Android Developers: Configure on-device developer options',
  href: 'https://developer.android.com/studio/debug/dev-options',
};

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
 * Installs Glassworks for generic Android on an Apolosign Digital Calendar, omitting Camera from the
 * reported grants because the Digital Calendar models have no built-in camera.
 */
export async function installApolosign(shell: PanelShell, o: UsbInstallOptions): Promise<UsbInstalled> {
  const { onPhase } = o;
  const installed = await installGeneric(shell, {
    ...o,
    onPhase: onPhase
      ? (phase) => onPhase(phase.step === 'granted' ? { ...phase, grants: phase.grants.filter((g) => g.what !== 'camera') } : phase)
      : undefined,
  });
  return {
    ...installed,
    plan: { ...installed.plan, identified: identifyApolosign() },
    grants: installed.grants.filter((g) => g.what !== 'camera'),
  };
}

export { undoGeneric as undoApolosign };

/** The outside work each step stands on (kiln-core StepCredits): none, the app and Android's own tools only. */
export const credits = {};
