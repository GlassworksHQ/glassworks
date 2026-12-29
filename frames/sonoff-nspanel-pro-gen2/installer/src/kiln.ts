import type { PanelShell } from '@glassworks/adb';
import { wifiSsid } from '@glassworks/app-adb';
import { frameFromInstaller, webRockUsb, type AppPhase, type AppSettings, type KilnFrame, type RecoveryData } from '@glassworks/kiln-core';
import design from '../../design/frame.json';
import installer from '../../design/installer.json';
import recovery from '../../design/recovery.json';
import photo from '../../research/board-recovery.webp';
import { GEN2_APP } from './app';
import { credits } from './credits';
import { GEN2_LAYOUT } from './layout';
import { unprovision } from './provision';
import { sonoffGen2, temporaryLoader, type SetUpOptions } from './recipe';
import { readRootUpdates, type RootUpdates } from './updates';

const UPDATE_STATES: Record<RootUpdates['state'], true> = { on: true, missing: true, unknown: true };

export const code = {
  recipe: sonoffGen2,
  appId: GEN2_APP,
  firmwareProps: ['ro.build.display.id', 'ro.product.version'] as const,
  appOptions: (s: AppSettings, _confirm: (q: string) => boolean, onPhase: (p: AppPhase) => void): SetUpOptions => ({
    locale: s.locale, timezone: s.timezone, clock24: s.clock24, now: Date.now(), onPhase,
  }),
  wifiName: (p: PanelShell, signal?: AbortSignal) => wifiSsid(p, signal),
  async updates(p: PanelShell, signal?: AbortSignal) {
    const u = await readRootUpdates(p, signal);
    return { state: u.state, log: u.state === 'unknown' ? `silent updates: not read back (${u.detail})` : `silent updates: update service ${u.state === 'on' ? 'in place' : 'missing'}` };
  },
  updateStates: Object.keys(UPDATE_STATES),
  restoresControllerFirmwareOnRemoval: true,
  undoLauncher: 'eWeLink',
  giveBack: (p: PanelShell, on: (step: string, detail?: string) => void) => unprovision(p, on),
};

export const kilnFrame: KilnFrame = {
  id: design.id,
  ...frameFromInstaller(installer, code.updateStates),
  recovery: recovery as unknown as RecoveryData,
  photo: photo as unknown as KilnFrame['photo'],
  credits,
  ...code,
  usb: webRockUsb(GEN2_LAYOUT, temporaryLoader),
};
