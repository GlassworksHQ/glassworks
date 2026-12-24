import { parseGpt, RockUsbDevice, openWebUsbRockUsb, rockUsbFilters } from '@glassworks/rockusb';
import { loadOrCreateAdbKey, Panel } from '@glassworks/adb';
import { androidResults, layoutResults } from './recipes.mjs';

export async function readLayout(device) {
  const chip = await device.readChipInfo();
  if (chip.chip !== '3326') throw Error('Different chip');
  const capacity = await device.readFlashInfo();
  const { partitions } = parseGpt(await device.readLba(0, 64));
  return layoutResults(partitions, capacity.totalSectors);
}
export async function android(check, panel) {
  const out = [];
  for (const cmd of check.commands) {
    try {
      const r = await panel.run(cmd, AbortSignal.timeout(5000));
      out.push(r.code === 0 ? r.out : undefined);
    } catch {
      break;
    }
  }
  return androidResults(check, out);
}
export async function read(check) {
  const loader = check.usb === 'Loader';
  const device = loader ? await navigator.usb.requestDevice({ filters: rockUsbFilters() }) : await Panel.pick();
  if (device.opened) throw Error('Busy');
  let connection;
  try {
    if (loader) {
      connection = new RockUsbDevice(await openWebUsbRockUsb(device));
      return await readLayout(connection);
    }
    connection = await Panel.connect(await loadOrCreateAdbKey(), device, { authMs: 15000 });
    return await android(check, connection);
  } finally {
    if (connection) await connection.close();
    else if (device.opened) await device.close().catch(() => {});
  }
}
