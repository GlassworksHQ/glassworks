// Glassworks for generic Android for Kiln (#621): the engine's USB-debugging flow (kiln-core UsbFrame) with this
// frame's words and release line from its design data (../../design/installer.json `device`) and its code here: the
// brands and their steps to turn on USB debugging (devices.ts), and the recipe that reads, installs and undoes (recipe.ts).
import type { UsbFrame } from '@glassworks/kiln-core';
import installer from '../../design/installer.json';
import { APPS, LEGACY_APIS, androidName } from './app';
import { identifyBrowser } from './browser';
import { BRANDS, identifyPicked, identifyUsb, type BrandId } from './devices';
import { SILENT_LINES, installGeneric, planInstall, undoGeneric } from './recipe';

const d = installer.device;
const { why: _, ...grants } = d.grants;

export const kilnFrame: UsbFrame = {
  kind: 'usb',
  silentLines: SILENT_LINES,
  id: 'generic-android',
  name: d.name,
  short: d.short,
  the: d.the,
  app: d.app,
  apk: { line: d.apk.line, abi: d.apk.abi, older: { line: installer.onDevice.lines.legacy, apis: LEGACY_APIS } },
  apps: APPS,
  needs: { release: d.needs.release, local: d.needs.local },
  off: d.off,
  // the brands drawn in the mockup; the rest get Android's general steps, as Other does
  brands: d.picks.map((id) => ({ id, name: BRANDS.find((b) => b.id === id)!.name })),
  grants,
  connect: d.connect,
  screenLock: d.screenLock,
  androidName,
  onDevice: { route: installer.onDevice.route, identify: identifyBrowser, lines: installer.onDevice.lines, needs: installer.onDevice.needs },
  identifyUsb,
  // a brand this frame doesn't list gets Android's general steps, as "Other" does
  identifyPicked: (brand) => identifyPicked(brand as BrandId | undefined),
  plan: planInstall,
  install: installGeneric,
  undo: undoGeneric,
};
