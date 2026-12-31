// The Wall Display XL for Kiln: its real install as the shared wizard runs it, over the RockUSB Loader. The words and
// drawings are its design data (../../design), its recipe is recipe.ts, and its USB is kiln-core's RockUSB link with
// this panel's layout. Kiln reads it through the frames registry (packages/frames). The simulated device is sim.ts.
import type { PanelShell } from '@glassworks/adb';
import { wifiSsid } from '@glassworks/app-adb';
import { frameFromInstaller, webRockUsb, type AppPhase, type AppSettings, type KilnFrame, type RecoveryData } from '@glassworks/kiln-core';
import photo from '../../../../docs/img/shelly-xl-recovery-button.webp';
import design from '../../design/frame.json';
import installer from '../../design/installer.json';
import recovery from '../../design/recovery.json';
import { XL_APP } from './app';
import { credits } from './credits';
import { XL_LAYOUT } from './layout';
import { unprovision } from './provision';
import { shellyXl, temporaryLoader, type SetUpOptions } from './recipe';
import { readRootUpdates, type RootUpdates } from './updates';

/** Every state readRootUpdates gives; a new one fails the typecheck here until it is added. */
const UPDATE_STATES: Record<RootUpdates['state'], true> = { on: true, missing: true, unknown: true };

export const code = {
  recipe: shellyXl,
  appId: XL_APP,
  firmwareProps: ['ro.build.version.incremental'] as const,
  appOptions: (s: AppSettings, _confirm: (q: string) => boolean, onPhase: (p: AppPhase) => void): SetUpOptions => ({
    locale: s.locale, timezone: s.timezone, clock24: s.clock24, now: Date.now(), onPhase,
  }),
  wifiName: (p: PanelShell, signal?: AbortSignal) => wifiSsid(p, signal),
  async updates(p: PanelShell, signal?: AbortSignal) {
    const u = await readRootUpdates(p, signal);
    return { state: u.state, log: u.state === 'unknown' ? `silent updates: not read back (${u.detail})` : `silent updates: update service ${u.state === 'on' ? 'in place' : 'missing'}` };
  },
  updateStates: Object.keys(UPDATE_STATES),
  // glassworks_firstboot.sh disables Stargate before Glassworks is installed; only unprovision enables it again
  launcherOffIfSkipped: design.brand,
  rebootsToRecoveryOnRemoval: true,
  // Queue `svc power reboot loader` atomically with `pm enable cloud.shelly.stargate` so (1) it survives Stargate
  // turning USB debugging off on 2.8.5/2.8.6+ and (2) ShutdownThread flushes package-restrictions.xml before Loader.
  giveBack: (p: PanelShell, on: (step: string, detail?: string) => void) =>
    unprovision(p, on, undefined, undefined, { rebootToLoader: true }),
};

export const kilnFrame: KilnFrame = {
  id: design.id,
  ...frameFromInstaller(installer, code.updateStates),
  recovery: recovery as unknown as RecoveryData,
  // Next gives a static image as { src, width, height }; Vite (the tests) as its URL
  photo: photo as unknown as KilnFrame['photo'],
  credits,
  ...code,
  usb: webRockUsb(XL_LAYOUT, temporaryLoader),
};
