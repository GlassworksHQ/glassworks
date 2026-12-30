// The real USB devices behind kiln-core's Devices interface.
import { Panel, type AdbKey } from '@glassworks/adb';
import { Fastboot } from '@glassworks/fastboot';
import type { Devices } from './flow';

/** How long a device this browser was allowed before may take to let it in. One that waits for a tap is asked for instead. */
export const KNOWN_ADB_MS = 15_000;

export const webUsbDevices: Devices = {
  async knownFastboot() {
    const [d] = await Fastboot.known();
    return d ? Fastboot.fromDevice(d) : undefined;
  },
  requestFastboot: () => Fastboot.request(),
  async knownAdb(key: AdbKey) {
    const [d] = await Panel.known();
    return d ? Panel.connect(key, d, { authMs: KNOWN_ADB_MS }) : undefined;
  },
  async knownAdbCount() {
    return (await Panel.known()).length;
  },
  requestAdb: (key: AdbKey, o?: { authMs?: number; after?: Promise<unknown> }) => Panel.connect(key, undefined, o),
};
