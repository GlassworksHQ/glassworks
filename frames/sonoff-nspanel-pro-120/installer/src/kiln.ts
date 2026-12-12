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

export const code = {
  recipe: nspanel,
  appId: NSPANEL_APP,
  offersKeyboard: false,
  appOptions: (s: AppSettings, _confirm: (q: string) => boolean, onPhase: (p: AppPhase) => void): SetUpOptions => ({
    locale: s.locale, timezone: s.timezone, clock24: s.clock24, now: Date.now(), onPhase,
  }),
  wifiName: (p: PanelShell, signal?: AbortSignal) => wifiSsid(p, signal),
  // This development image has no silent update service: every update is a fresh Kiln install.
  async updates() {
    return { state: 'missing', log: 'silent updates: none (development build)' };
  },
  updateStates: ['missing'],
  giveBack: (p: PanelShell, on: (step: string, detail?: string) => void) => unprovision(p, on),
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
