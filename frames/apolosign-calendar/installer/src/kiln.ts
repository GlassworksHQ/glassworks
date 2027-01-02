// Apolosign Digital Calendar for Kiln: the engine's USB-debugging and on-device download flow (kiln-core UsbFrame),
// backed by Glassworks for generic Android (arm64-v8a) with no root or boot patch.
import type { UsbFrame } from '@glassworks/kiln-core';
import { APPS, SILENT_LINES, androidName, identifyBrowser } from '@glassworks/generic-android-installer';
import installer from '../../design/installer.json';
import { identifyApolosign, installApolosign, planApolosign, undoApolosign } from './index';

const d = installer.device;
const { why: _, ...grants } = d.grants;

export const kilnFrame: UsbFrame = {
  kind: 'usb',
  silentLines: SILENT_LINES,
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
  androidName,
  onDevice: { route: installer.onDevice.route, identify: identifyBrowser, lines: installer.onDevice.lines, needs: installer.onDevice.needs },
  identifyUsb: () => identifyApolosign(),
  identifyPicked: () => identifyApolosign(),
  plan: planApolosign,
  install: installApolosign,
  undo: undoApolosign,
};
