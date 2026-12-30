import { Panel, type AdbKey } from '@glassworks/adb';
import { afterEach, expect, it, vi } from 'vitest';
import { KNOWN_ADB_MS, webUsbDevices } from '../src/devices';

afterEach(() => { vi.restoreAllMocks(); });

it('a device allowed earlier has a deadline to let this browser in: a silent one never holds up the question', async () => {
  const device = {} as USBDevice, key = {} as AdbKey;
  vi.spyOn(Panel, 'known').mockResolvedValue([device]);
  const connect = vi.spyOn(Panel, 'connect').mockResolvedValue({} as Panel);
  await webUsbDevices.knownAdb(key);
  expect(connect).toHaveBeenCalledWith(key, device, { authMs: KNOWN_ADB_MS });
});
