import { kilnFrame } from '@glassworks/skylight-calendar-installer/kiln';
import { kilnSim } from '@glassworks/skylight-calendar-installer/sim';
import { usbWorld } from './android';
import type { Driver } from './harness';

export const skylightCalendar: Driver = {
  id: kilnFrame.id,
  frame: kilnFrame.id,
  flow: 'install',
  world(k) {
    const { device, apk } = kilnSim.demo('run', { fast: true });
    return usbWorld(k, kilnFrame, device, apk);
  },
};
