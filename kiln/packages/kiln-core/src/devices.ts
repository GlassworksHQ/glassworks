// The real USB devices behind kiln-core's Devices interface.
import { Panel } from '@glassworks/adb';
import { Fastboot } from '@glassworks/fastboot';
import type { Devices } from './flow';
import type { FrameUsb } from './frame';

/** One selection per session. Permission from an earlier run cannot identify a panel after a mode change. */
export function webUsbDevices(usb?: FrameUsb): Devices {
  let selection: { device?: USBDevice } = {};
  return {
    knownFastboot: usb?.knownInstaller ?? (async () => undefined),
    requestFastboot() {
      selection = {};
      return usb ? usb.requestInstaller() : Fastboot.request();
    },
    async knownAdb(key) {
      const current = selection;
      if (!current.device) return undefined;
      const panel = await Panel.connect(key, current.device, { authMs: 5000, exactDevice: true }).catch(() => undefined);
      if (selection === current) return panel;
      // A new pick started while this reconnect was pending.
      await panel?.close().catch(() => {});
      return undefined;
    },
    async requestAdb(key, options) {
      const current: { device?: USBDevice } = {};
      selection = current;
      const device = await Panel.pick();
      try {
        return await Panel.connect(key, device, { ...options, exactDevice: true });
      } finally {
        // Let polling retry this pick after authentication settles, even if Android wasn't ready yet.
        current.device = device;
      }
    },
  };
}
