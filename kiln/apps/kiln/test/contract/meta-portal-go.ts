// /meta-portal-go's flow for the contract, on the engine's USB-debugging flow (UsbSession) with
// Meta Portal Go (10" battery-powered terry): Android 10 over adb, Meta Home saved, Glassworks installed and granted.
import { kilnFrame as metaPortalGoFrame } from '@glassworks/meta-portal-go-installer/kiln';
import { SimMetaPortalGo } from '@glassworks/meta-portal-go-installer/sim';
import { fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { usbWorld } from './android';
import type { Driver } from './harness';

export const metaPortalGo: Driver = {
  id: 'meta-portal-go',
  frame: 'meta-portal-go',
  flow: 'install',
  world: (k) => usbWorld(
    k,
    metaPortalGoFrame,
    new SimMetaPortalGo(),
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
