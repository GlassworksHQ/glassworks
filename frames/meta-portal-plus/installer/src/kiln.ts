// Meta Portal+ for Kiln: shares the prepared USB-debugging flow (Allow prompt) and unrooted Portal recipe.
import type { SilentWords, UsbFrame, UsbSilentUpdates } from '@glassworks/kiln-core';
import { APPS, androidName } from '@glassworks/generic-android-installer';
import installer from '../../design/installer.json';
import { identifyMetaPortalPlus, installMetaPortalPlus, planMetaPortalPlus, undoMetaPortalPlus } from './index';

const d = installer.device;
const { why: _, ...grants } = d.grants;

function silent(_u: UsbSilentUpdates | undefined, release: string): SilentWords {
  const version = release || '9–10';
  return {
    word: 'Update over USB',
    tone: 'n',
    line: `Android ${version} asks for a tap on in-app updates, and Meta's verifier may block updates from Home Assistant (untested). Update over USB with Kiln.`,
  };
}

export const kilnFrame: UsbFrame = {
  kind: 'usb',
  id: 'meta-portal-plus',
  name: d.name,
  short: d.short,
  the: d.the,
  app: d.app,
  apk: { line: d.apk.line, abi: d.apk.abi },
  apps: APPS,
  needs: { release: d.needs.release, local: d.needs.local },
  off: d.off,
  noHome: d.noHome,
  prepared: d.prepared,
  brands: [],
  grants,
  connect: d.connect,
  screenLock: d.screenLock,
  silent,
  androidName,
  identifyUsb: () => identifyMetaPortalPlus(),
  identifyPicked: () => identifyMetaPortalPlus(),
  plan: planMetaPortalPlus,
  install: installMetaPortalPlus,
  undo: undoMetaPortalPlus,
};
