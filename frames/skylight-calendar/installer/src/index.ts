import type { PanelShell } from '@glassworks/adb';
import {
  GENERIC, Refused, installGeneric, planInstall, readDevice, undoGeneric,
  type DeviceFacts, type Plan,
} from '@glassworks/generic-android-installer';
import type { StepCredits, UsbDebugSteps, UsbFrame, UsbIdentified, UsbInstalled, UsbInstallOptions, UsbPlan } from '@glassworks/kiln-core';
import design from '../../design/frame.json';
import installer from '../../design/installer.json';

export const credits: StepCredits = {
  connect: ['calendar-max-adb', 'd156-report'],
  install: ['photo-frame-dashboard', 'd156-report'],
};

export const brand = { id: 'skylight', name: design.brand };
const steps: UsbDebugSteps = {
  unlock: {
    path: ['Android Settings', 'About tablet'],
    tap: 'Build number',
    note: 'Skylight may hide Android Settings. If you cannot open them and USB debugging is off, stop here. See the D156 guide below.',
  },
  debugging: [{
    path: ['Settings', 'System', 'Developer options', 'USB debugging'],
    note: 'If asked, allow this computer. Keep both Skylight and its watchdog enabled, including after setup.',
  }],
  sources: [
    { title: 'D156 guide', href: 'https://github.com/GlassworksHQ/glassworks/blob/main/frames/skylight-calendar/README.md#install' },
    { title: 'Android Developers', href: 'https://developer.android.com/studio/debug/dev-options' },
  ],
};

// USB is only a hint for the instructions. A Rockchip vendor ID alone identifies many different products.
export function identifySkylight(): UsbIdentified {
  return { brand, model: { name: design.name, frame: design.id }, steps, tested: false, pick: false };
}

export const identifyUsb: UsbFrame['identifyUsb'] = ({ vendorId, productName }) =>
  vendorId === 0x2207 && /^(?:rockchip )?D156$/i.test(productName?.trim() ?? '')
    ? identifySkylight()
    : { steps, tested: false, pick: true, why: 'USB did not identify a D156. Check the model on the calendar before continuing.' };

// Ask Android for an enabled fallback, even on an update or Undo when Glassworks already owns HOME.
// Some stock builds have no separate watchdog. Neither package is ever changed.
async function checkCalendar(p: PanelShell, device: DeviceFacts): Promise<void> {
  // D156.V0.10 reports Android 12 with SDK 32 (12L).
  if (device.hardware !== 'rk30board' || !device.fingerprint.startsWith('rockchip/D156/D156:12/AndroidS/') ||
      ![31, 32].includes(device.sdk) || !device.abis.includes(installer.device.apk.abi)) {
    throw new Refused('This install needs a Skylight Calendar 15 (D156) running 64-bit stock Android 12. Check the model and firmware.');
  }
  const user = await p.run('am get-current-user');
  if (user.code !== 0 || user.out.trim() !== '0') throw new Refused('Switch to the calendar’s owner profile and try again.');
  const home = await p.run('cmd package query-activities --components --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME -c android.intent.category.DEFAULT -p com.skylight');
  if (home.code !== 0 || !/^com\.skylight\/[\w.$]+$/m.test(home.out.trim())) {
    throw new Refused('Kiln could not find Skylight as an available Home app. Check that Skylight is installed and enabled before changing the launcher.');
  }
  const disabled = await p.run('pm list packages -d --user 0 skylight.watchdog');
  if (disabled.code !== 0) throw new Refused('Kiln could not check the Skylight watchdog. Reconnect the calendar and try again.');
  if (disabled.out.trim()) throw new Refused('The Skylight watchdog may be disabled. Check that it is enabled for the owner profile before continuing.');
}

async function checkPlan(p: PanelShell, plan: Plan): Promise<void> {
  await checkCalendar(p, plan.device);
  if (plan.abi !== installer.device.apk.abi) throw new Refused('Choose the arm64-v8a build of Glassworks for Android.');
}

export async function planSkylight(p: PanelShell, apk: Uint8Array): Promise<UsbPlan> {
  const plan = await planInstall(p, apk);
  await checkPlan(p, plan);
  return { ...plan, identified: identifySkylight() };
}

export async function installSkylight(p: PanelShell, o: UsbInstallOptions): Promise<UsbInstalled> {
  const installed = await installGeneric(p, { ...o, checkPlan: (plan) => checkPlan(p, plan) });
  return { ...installed, plan: { ...installed.plan, identified: identifySkylight() } };
}

export const undoSkylight: UsbFrame['undo'] = async (p, o) => {
  await checkCalendar(p, await readDevice(p));
  return undoGeneric(p, { ...o, apps: [GENERIC] });
};
