import { kilnFrame } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { SimPanel } from '@glassworks/sonoff-nspanel-pro-120-installer/sim';
import { usbWorld } from './android';
import type { Driver } from './harness';

export const nspanel: Driver = {
  id: kilnFrame.id, frame: kilnFrame.id, flow: 'install',
  world(k) {
    const panel = new SimPanel();
    return usbWorld(k, kilnFrame, panel, panel.apk, true);
  },
};
