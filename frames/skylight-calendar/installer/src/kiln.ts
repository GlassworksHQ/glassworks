import { GENERIC } from '@glassworks/generic-android-installer';
import { kilnFrame as android, silentWords } from '@glassworks/generic-android-installer/kiln';
import type { UsbFrame } from '@glassworks/kiln-core';
import design from '../../design/frame.json';
import installer from '../../design/installer.json';
import { brand, credits, identifySkylight, identifyUsb, installSkylight, planSkylight, undoSkylight } from './index';

const d = installer.device;

export const kilnFrame: UsbFrame = {
  kind: 'usb',
  id: design.id,
  credits,
  ...d,
  apps: [GENERIC],
  brands: [brand],
  grants: android.grants,
  silent: (u, release) => silentWords(d, u, release),
  androidName: android.androidName,
  identifyUsb,
  identifyPicked: (id) => id === brand.id ? identifySkylight() : android.identifyPicked(),
  plan: planSkylight,
  install: installSkylight,
  undo: undoSkylight,
};
