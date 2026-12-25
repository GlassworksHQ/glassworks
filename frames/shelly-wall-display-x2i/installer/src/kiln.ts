import type { PanelShell } from '@glassworks/adb';
import { wifiSsid } from '@glassworks/app-adb';
import { frameFromInstaller, webRockUsb, type AppPhase, type AppSettings, type KilnFrame, type RecoveryData } from '@glassworks/kiln-core';
import photo from '../../../../docs/img/shelly-x2i-recovery-connector.webp';
import design from '../../design/frame.json';
import installer from '../../design/installer.json';
import recovery from '../../design/recovery.json';
import { X2I_APP } from './app';
import { credits } from './credits';
import { X2I_LAYOUT } from './layout';
import { unprovision } from './provision';
import { shellyX2i, temporaryLoader, type SetUpOptions } from './recipe';
import { readRootUpdates, type RootUpdates } from './updates';

const UPDATE_STATES: Record<RootUpdates['state'], true> = { on: true, missing: true, unknown: true };

export const code = {
  recipe: shellyX2i,
  appId: X2I_APP,
  offersKeyboard: false,
  appOptions: (s: AppSettings, _confirm: (q: string) => boolean, onPhase: (p: AppPhase) => void): SetUpOptions => ({
    locale: s.locale, timezone: s.timezone, clock24: s.clock24, now: Date.now(), onPhase,
  }),
  wifiName: (p: PanelShell, signal?: AbortSignal) => wifiSsid(p, signal),
  async updates(p: PanelShell, signal?: AbortSignal) {
    const u = await readRootUpdates(p, signal);
    return { state: u.state, log: u.state === 'unknown' ? `silent updates: not read back (${u.detail})` : `silent updates: update service ${u.state === 'on' ? 'in place' : 'missing'}` };
  },
  updateStates: Object.keys(UPDATE_STATES),
  // X2i has no external Loader button (bottom pinhole G is nRESET). On Jenna, `adb reboot bootloader` enters
  // locked U-Boot Fastboot, whereas `adb reboot loader` (`reboot:loader`) lands straight in RockUSB Loader.
  // Only reboot when ADB stayed responsive after re-enabling Stargate; if Stargate dropped ADB first or ADB
  // refuses the reboot service, do not report `inRecovery: true`.
  giveBack: async (p: PanelShell, on: (step: string, detail?: string) => void) => {
    const r = await unprovision(p, on);
    if (r.app === 'running' || r.adbDropped || !p.rebootToLoader) return r;
    on('Restart into recovery mode');
    try {
      await p.rebootToLoader();
    } catch {
      on('Restart into recovery mode', 'panel refused automatic restart; enter RockUSB Loader manually');
      return r;
    }
    return { ...r, inRecovery: true };
  },
};

export const kilnFrame: KilnFrame = {
  id: design.id,
  ...frameFromInstaller(installer, code.updateStates),
  recovery: recovery as unknown as RecoveryData,
  photo: photo as unknown as KilnFrame['photo'],
  credits,
  ...code,
  usb: webRockUsb(X2I_LAYOUT, temporaryLoader),
};
