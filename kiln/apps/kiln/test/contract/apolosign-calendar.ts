// /apolosign-calendar's flow for the contract, on the engine's USB-debugging flow (UsbSession) with the
// Apolosign Digital Calendar frame: Android 16 RK3576 wall display over adb, Glassworks installed and granted.
import { kilnFrame as apolosignFrame } from '@glassworks/apolosign-calendar-installer/kiln';
import { FakeAndroid, fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { usbWorld } from './android';
import type { Driver } from './harness';

export const apolosignCalendar: Driver = {
  id: 'apolosign-calendar',
  frame: 'apolosign-calendar',
  flow: 'install',
  world: (k) => usbWorld(
    k,
    apolosignFrame,
    new FakeAndroid({
      manufacturer: 'Electron',
      model: 'Apolosign Calendar',
      release: '16',
      sdk: 36,
      abilist: 'arm64-v8a,armeabi-v7a,armeabi',
      hardware: 'rk30board',
    }),
    fakeGenericApk(),
  ),
};
