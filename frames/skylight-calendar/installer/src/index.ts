import type { PanelShell } from '@glassworks/adb';
import {
  GENERIC, Refused, answer, answerLines, installGeneric, limitReads, planInstall, readDevice, undoGeneric, whereUndoStopped,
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

// USB is only a hint for the instructions. A Rockchip vendor ID alone identifies many different products,
// and retail SKUs (150-CAL / 150-FRM) span both RK3566 D156 and unsupported RK3562 / AY7222A boards.
export function identifySkylight(): UsbIdentified {
  return { brand, model: { name: design.name, frame: design.id }, steps, tested: false, pick: false };
}

export const identifyUsb: UsbFrame['identifyUsb'] = ({ vendorId, productName }) =>
  vendorId === 0x2207 && /^(?:rockchip )?D156$/i.test(productName?.trim() ?? '')
    ? identifySkylight()
    : { steps, tested: false, pick: true, why: 'USB did not identify a D156. Retail SKU alone does not confirm the board; check the model and firmware before continuing.' };

export const STOCK_HOME_QUERY = 'cmd package query-activities --components --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME -c android.intent.category.DEFAULT -p com.skylight';

// Ask Android for an enabled fallback, even on an update or Undo when Glassworks already owns HOME.
// Some stock builds have no separate watchdog. Neither package is ever changed.
// Fails closed on RK3562 / AY7222A boards, non-Android-12 builds, and firmware whose Home package is not com.skylight.
async function checkD156(p: PanelShell, device: DeviceFacts): Promise<void> {
  // D156.V0.10 and D156.V1.3 report Android 12 with SDK 32 (12L) and ro.board.platform=rk356x.
  const platform = await p.run('getprop ro.board.platform');
  if (device.hardware !== 'rk30board' || platform.code !== 0 || answer(platform.out) !== 'rk356x' ||
      !device.fingerprint.startsWith('rockchip/D156/D156:12/AndroidS/') ||
      ![31, 32].includes(device.sdk) || !device.abis.includes(installer.device.apk.abi)) {
    throw new Refused('This install needs a D156 Skylight Calendar 15 (150-CAL) or 15.6-inch photo frame (150-FRM) on the RK3566 (rk356x) board running 64-bit stock Android 12. Retail SKU alone does not confirm compatible hardware; check the board and firmware.');
  }
  const user = await p.run('am get-current-user');
  if (user.code !== 0 || answer(user.out) !== '0') throw new Refused('Switch to the Skylight’s owner profile and try again.');
  const home = await p.run(STOCK_HOME_QUERY);
  if (home.code !== 0 || !answerLines(home.out).some((line) => /^com\.skylight\/[\w.$]+$/.test(line))) {
    throw new Refused('Kiln could not find Skylight (com.skylight) as an available Home app. Check that Skylight is installed and enabled before changing the launcher; firmware using a different launcher package is not yet supported.');
  }
  const disabled = await p.run('pm list packages -d --user 0 skylight.watchdog');
  if (disabled.code !== 0) throw new Refused('Kiln could not check the Skylight watchdog. Reconnect the Skylight and try again.');
  if (answerLines(disabled.out).length > 0) throw new Refused('The Skylight watchdog may be disabled. Check that it is enabled for the owner profile before continuing.');
}

async function checkPlan(p: PanelShell, plan: Plan): Promise<void> {
  await checkD156(p, plan.device);
  if (plan.abi !== installer.device.apk.abi) throw new Refused('Choose the arm64-v8a build of Glassworks for Android.');
}

export async function planSkylight(p: PanelShell, apk: Uint8Array): Promise<UsbPlan> {
  const shell = limitReads(p);
  const plan = await planInstall(shell, apk);
  await checkPlan(shell, plan);
  return { ...plan, identified: identifySkylight() };
}

export async function installSkylight(p: PanelShell, o: UsbInstallOptions): Promise<UsbInstalled> {
  const shell = limitReads(p);
  const installed = await installGeneric(shell, { ...o, checkPlan: (plan) => checkPlan(shell, plan) });
  return { ...installed, plan: { ...installed.plan, identified: identifySkylight() } };
}

export const undoSkylight: UsbFrame['undo'] = async (p, o) => {
  const shell = limitReads(p);
  await checkD156(shell, await readDevice(shell)).catch((e: unknown) => { throw whereUndoStopped(e, 'unknown'); });
  return undoGeneric(shell, { ...o, apps: [GENERIC] });
};
