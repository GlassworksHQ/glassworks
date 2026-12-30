// The NSPanel Pro 120 for Kiln: its real install as the shared wizard runs it, over the RockUSB Loader. The words and
// drawings are its design data (../../design), its recipe is recipe.ts, and its USB is kiln-core's RockUSB link with
// this panel's layout. Kiln reads it through the frames registry (packages/frames). The simulated device is sim.ts.
import type { PanelShell } from '@glassworks/adb';
import { wifiSsid } from '@glassworks/app-adb';
import { frameFromInstaller, webRockUsb, type AppPhase, type AppSettings, type KilnFrame, type RecoveryData } from '@glassworks/kiln-core';
import photo from '../../research/board-recovery.webp';
import design from '../../design/frame.json';
import installer from '../../design/installer.json';
import recovery from '../../design/recovery.json';
import { NSPANEL_APP } from './app';
import { LAYOUT } from './stock';
import { nspanel, type SetUpOptions } from './recipe';
import { temporaryLoader } from './uboot';
import { unprovision } from './provision';
import { readRootUpdates, type RootUpdates } from './updates';

/** Every state readRootUpdates gives; a new one fails the typecheck here until it is added. */
const UPDATE_STATES: Record<RootUpdates['state'], true> = { on: true, missing: true, unknown: true };

export const code = {
  recipe: nspanel,
  appId: NSPANEL_APP,
  offersKeyboard: false,
  firmwareProps: ['ro.product.version'] as const,
  appOptions: (s: AppSettings, _confirm: (q: string) => boolean, onPhase: (p: AppPhase) => void): SetUpOptions => ({
    locale: s.locale, timezone: s.timezone, clock24: s.clock24, now: Date.now(), onPhase,
  }),
  wifiName: (p: PanelShell, signal?: AbortSignal) => wifiSsid(p, signal),
  // The boot image's glassworks_update service installs app updates without Android's confirmation (glassworks.rc).
  async updates(p: PanelShell, signal?: AbortSignal) {
    const u = await readRootUpdates(p, signal);
    return { state: u.state, log: u.state === 'unknown' ? `silent updates: not read back (${u.detail})` : `silent updates: update service ${u.state === 'on' ? 'in place' : 'missing'}` };
  },
  updateStates: Object.keys(UPDATE_STATES),
  // eWeLink back and Glassworks gone, then straight into the Loader: this kernel's reboot-mode maps `bootloader` to
  // BOOT_LOADER (0x5242c301), which U-Boot turns into RockUSB (research/hardware.md, "Loader again after a reset").
  // The Connect screen keeps the UBOOT pad steps for when it doesn't come up.
  restoresControllerFirmwareOnRemoval: true,
  rebootsToRecoveryOnRemoval: true,
  giveBack: async (p: PanelShell, on: (step: string, detail?: string) => void) => {
    const r = await unprovision(p, on);
    if (r.app !== 'removed' || !p.rebootToBootloader) return r;
    on('Restart into recovery mode');
    await p.rebootToBootloader();
    return { ...r, inRecovery: true };
  },
};

export const kilnFrame: KilnFrame = {
  id: design.id,
  ...frameFromInstaller(installer, code.updateStates),
  recovery: recovery as unknown as RecoveryData,
  // Next gives a static image as { src, width, height }; Vite (the tests) as its URL
  photo: photo as unknown as KilnFrame['photo'],
  credits: {},
  ...code,
  usb: webRockUsb(LAYOUT, temporaryLoader),
};
