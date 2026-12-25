// Apolosign Digital Calendar for Kiln: the engine's USB-debugging and on-device download flow (kiln-core UsbFrame),
// backed by Glassworks for generic Android (arm64-v8a) with no root or boot patch.
import type { SilentWords, UsbFrame, UsbSilentUpdates } from '@glassworks/kiln-core';
import { APPS, SILENT_LINES, androidName, identifyBrowser } from '@glassworks/generic-android-installer';
import installer from '../../design/installer.json';
import { identifyApolosign, installApolosign, planApolosign, undoApolosign } from './index';

const d = installer.device;
const { why: _, ...grants } = d.grants;

function silent(u: UsbSilentUpdates | undefined, release: string): SilentWords | null {
  if (!u) return { word: 'Not confirmed', tone: 'n', line: `Glassworks' Device page on ${d.the} says whether updates install by themselves.` };
  switch (u.state) {
    case 'allowed':
      return { word: 'On', tone: 'y', line: `Updates from Home Assistant install with nobody at ${d.the}. Kiln allowed “Install unknown apps” for Glassworks only. Undo takes it back.` };
    case 'old-android':
      return { word: 'A tap each', tone: 'n', line: `Android ${release} asks for a tap on each update. Updates still come from Home Assistant; someone taps Install on ${d.the}.` };
    case 'declined':
      return { word: 'A tap each', tone: 'n', line: `Each update waits for a tap on ${d.the}, as asked. Updates still come from Home Assistant.` };
    case 'refused':
      if (u.line === SILENT_LINES.off) return { word: `This ${d.short} said no`, tone: 'w', line: `This ${d.short}'s software keeps “Install unknown apps” off. Updates still come from Home Assistant, with a tap on ${d.the}.` };
      if (u.line === SILENT_LINES.allowed) return { word: 'Still on', tone: 'w', line: `Android kept “Install unknown apps” allowed from an earlier install, so updates still install with nobody at ${d.the}.` };
      return { word: 'Not confirmed', tone: 'n', line: `Kiln couldn't read “Install unknown apps” back. Glassworks' Device page on ${d.the} says which it is.` };
    case 'not-asked':
      return null;
  }
}

export const kilnFrame: UsbFrame = {
  kind: 'usb',
  id: 'apolosign-calendar',
  name: d.name,
  short: d.short,
  the: d.the,
  app: d.app,
  apk: { line: d.apk.line, abi: d.apk.abi },
  apps: APPS,
  needs: { release: d.needs.release, local: d.needs.local },
  off: d.off,
  brands: [],
  grants,
  connect: d.connect,
  screenLock: d.screenLock,
  silent,
  androidName,
  onDevice: { route: installer.onDevice.route, identify: identifyBrowser, lines: installer.onDevice.lines, needs: installer.onDevice.needs },
  identifyUsb: () => identifyApolosign(),
  identifyPicked: () => identifyApolosign(),
  plan: planApolosign,
  install: installApolosign,
  undo: undoApolosign,
};
