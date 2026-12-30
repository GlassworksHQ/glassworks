// /amazon-fire-tablet's flow for the contract, on the engine's USB-debugging flow (UsbSession) with the
// Amazon Fire Tablet frame: Fire OS 8 (Android 11, API 30) Fire HD 10 over adb, Glassworks installed and granted.
import { kilnFrame as fireTabletFrame } from '@glassworks/amazon-fire-tablet-installer/kiln';
import { FakeAndroid, fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { usbWorld } from './android';
import type { Driver } from './harness';

export const amazonFireTablet: Driver = {
  id: 'amazon-fire-tablet',
  frame: 'amazon-fire-tablet',
  flow: 'install',
  world: (k) => usbWorld(
    k,
    fireTabletFrame,
    new FakeAndroid({
      manufacturer: 'Amazon',
      model: 'KFTUWI',
      release: '11',
      sdk: 30,
      abilist: 'arm64-v8a,armeabi-v7a,armeabi',
      hardware: 'mt8186',
    }),
    fakeGenericApk(),
  ),
};
