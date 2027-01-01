// /meta-portal-plus's flow for the contract, on the engine's USB-debugging flow (UsbSession) with
// Meta Portal+ (14" 2nd gen cipher): Android 10 over adb, Meta Home saved, Glassworks installed and granted.
import { kilnFrame as metaPortalPlusFrame } from '@glassworks/meta-portal-plus-installer/kiln';
import { SimMetaPortalPlus } from '@glassworks/meta-portal-plus-installer/sim';
import { fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { usbWorld } from './android';
import type { Driver } from './harness';

export const metaPortalPlus: Driver = {
  id: 'meta-portal-plus',
  frame: 'meta-portal-plus',
  flow: 'install',
  world: (k) => usbWorld(
    k,
    metaPortalPlusFrame,
    new SimMetaPortalPlus(),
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
