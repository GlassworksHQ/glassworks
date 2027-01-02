// Amazon Fire Tablet for Kiln: the engine's USB-debugging and on-device download flow (kiln-core UsbFrame),
// backed by Glassworks for generic Android (arm64-v8a or armeabi-v7a selected dynamically at runtime)
// with zero boot unlock, reversible Fire OS ADB tweaks, and 1-click Undo.
import type { UsbFrame } from '@glassworks/kiln-core';
import { APPS, SILENT_LINES, androidName, identifyBrowser } from '@glassworks/generic-android-installer';
import installer from '../../design/installer.json';
import { identifyFireTablet, installFireTablet, planFireTablet, undoFireTablet } from './index';

const d = installer.device;
const { why: _, ...grants } = d.grants;

export const kilnFrame: UsbFrame = {
  kind: 'usb',
  silentLines: SILENT_LINES,
  id: 'amazon-fire-tablet',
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
  noHome: d.noHome,
  androidName,
  onDevice: { route: installer.onDevice.route, identify: identifyBrowser, lines: installer.onDevice.lines, needs: installer.onDevice.needs },
  identifyUsb: (u) => identifyFireTablet(u),
  identifyPicked: () => identifyFireTablet(),
  plan: planFireTablet,
  install: installFireTablet,
  undo: undoFireTablet,
};
