// /meta-portal's flow for the contract, on the engine's USB-debugging flow (UsbSession) with the
// Meta Portal tabletop frame: Android 10 (omni) over adb, Meta Home saved, Glassworks installed and granted.
import { kilnFrame as metaPortalFrame } from '@glassworks/meta-portal-installer/kiln';
import { SimMetaPortal } from '@glassworks/meta-portal-installer/sim';
import { fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { usbWorld } from './android';
import type { Driver } from './harness';

export const metaPortal: Driver = {
  id: 'meta-portal',
  frame: 'meta-portal',
  flow: 'install',
  world: (k) => usbWorld(
    k,
    metaPortalFrame,
    new SimMetaPortal(),
    fakeGenericApk({
      perms: [
        'android.permission.RECORD_AUDIO',
        'android.permission.SYSTEM_ALERT_WINDOW',
        'android.permission.WRITE_SECURE_SETTINGS',
        'android.permission.READ_LOGS',
        'android.permission.INTERNET',
      ],
    }),
  ),
};
