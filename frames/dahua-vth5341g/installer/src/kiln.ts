import type { PanelShell } from '@glassworks/adb';
import { wifiSsid } from '@glassworks/app-adb';
import { frameFromInstaller, webRockUsbMaskrom, type AppPhase, type AppSettings, type KilnFrame, type RecoveryData } from '@glassworks/kiln-core';
import photo from '../../../../docs/img/dahua-vth5341g-recovery-board.webp';
import design from '../../design/frame.json';
import installer from '../../design/installer.json';
import recovery from '../../design/recovery.json';
import { VTH_APP } from './app';
import { versionCheck } from './check';
import { credits } from './credits';
import { VTH_LAYOUT } from './layout';
import { unprovision } from './provision';
import { dahuaVth5341g, type SetUpOptions } from './recipe';
import { readRootUpdates, type RootUpdates } from './updates';

const UPDATE_STATES: Record<RootUpdates['state'], true> = { on: true, missing: true, unknown: true };

export const code = {
  recipe: dahuaVth5341g,
  versionCheck,
  appId: VTH_APP,
  offersKeyboard: false,
  firmwareProps: ['ro.product.lamy.version', 'ro.build.version.incremental'] as const,
  appOptions: (s: AppSettings, _confirm: (q: string) => boolean, onPhase: (p: AppPhase) => void): SetUpOptions => ({
    locale: s.locale, timezone: s.timezone, clock24: s.clock24, now: Date.now(), onPhase,
  }),
  wifiName: (p: PanelShell, signal?: AbortSignal) => wifiSsid(p, signal),
  async updates(p: PanelShell, signal?: AbortSignal) {
    const u = await readRootUpdates(p, signal);
    return {
      state: u.state,
      log: u.state === 'unknown' ? `silent updates: not read back (${u.detail})` : `silent updates: update service ${u.state === 'on' ? 'in place' : 'missing'}`,
    };
  },
  updateStates: Object.keys(UPDATE_STATES),
  rebootsToRecoveryOnRemoval: true,
  giveBack: (p: PanelShell, on: (step: string, detail?: string) => void) =>
    unprovision(p, on, undefined, undefined, { rebootToLoader: true }),
};

export const kilnFrame: KilnFrame = {
  id: design.id,
  ...frameFromInstaller(installer, code.updateStates),
  recovery: recovery as unknown as RecoveryData,
  photo: photo as unknown as KilnFrame['photo'],
  credits,
  ...code,
  usb: webRockUsbMaskrom(VTH_LAYOUT),
};
