import { parseGpt, RockUsbDevice, openWebUsbRockUsb, rockUsbFilters } from '@glassworks/rockusb';
import { AdbAuthTimeout, AdbBusy, loadOrCreateAdbKey, Panel } from '@glassworks/adb';
import { AdbDefaultInterfaceFilter, findUsbInterface } from '@yume-chan/adb-daemon-webusb';
import { Fastboot } from '@glassworks/fastboot';
import { FEL_FILTER, FelDevice } from '@glassworks/fel';
import { androidResults, layoutResults } from './recipes.mjs';

export async function readLayout(device) {
  const chip = await device.readChipInfo();
  if (chip.chip !== '3326') throw Error('Different chip');
  const capacity = await device.readFlashInfo();
  const { partitions } = parseGpt(await device.readLba(0, 64));
  return layoutResults(partitions, capacity.totalSectors);
}
export async function android(check, panel, progress) {
  const out = [];
  for (const cmd of check.commands) {
    try {
      progress?.(out.length + 1, check.commands.length);
      const r = await panel.run(cmd, AbortSignal.timeout(cmd.startsWith('dumpsys ') ? 15000 : 5000));
      out.push(r.code === 0 ? r.out : undefined);
    } catch {
      break;
    }
  }
  return androidResults(check, out);
}
async function connectedRead(check, device, progress) {
  if (device.opened) throw Error('Busy');
  let connection;
  try {
    if (check.usb === 'Loader') {
      connection = new RockUsbDevice(await openWebUsbRockUsb(device));
      return await readLayout(connection);
    }
    connection = await Panel.connect(await loadOrCreateAdbKey(), device, { authMs: 15000 });
    return await android(check, connection, progress);
  } finally {
    if (connection) await connection.close();
    else if (device.opened) await device.close().catch(() => {});
  }
}

const hex = (id) => id.toString(16).padStart(4, '0');

export async function inspectDevice(check, device, includeAndroid, progress) {
  const usb = ['USB vendor/product', hex(device.vendorId) + ':' + hex(device.productId)];
  if (!findUsbInterface(device, AdbDefaultInterfaceFilter)) return [usb, ['ADB', 'No interface visible']];
  if (!includeAndroid || !check.commands.length) return [usb, ['ADB', 'Interface visible, skipped']];
  if (device.opened) return [usb, ['ADB', 'Busy']];
  try {
    const rows = await connectedRead(check, device, progress);
    return [usb, ['ADB', 'Connected'], ...rows];
  } catch (error) {
    const status =
      error instanceof AdbBusy
        ? 'Busy'
        : error instanceof AdbAuthTimeout
          ? 'Authorization timed out'
          : 'Could not connect';
    return [usb, ['ADB', status]];
  }
}

export async function read(check) {
  const device =
    check.usb === 'Loader' ? await navigator.usb.requestDevice({ filters: rockUsbFilters() }) : await Panel.pick();
  return connectedRead(check, device);
}

const fastboot = { classCode: 255, subclassCode: 66, protocolCode: 3 };
const filters = { usb: [], fastboot: [fastboot], rockusb: rockUsbFilters(), fel: [FEL_FILTER] };

async function recovery(path, device, restart = false) {
  if (device.opened) throw Error('Busy');
  let session;
  try {
    if (path === 'fastboot' && findUsbInterface(device, fastboot)) {
      session = await Fastboot.fromDevice(device);
      if (restart) return await session.reboot();
      const protocol = await session.getvar('version');
      const slots = await session.getvar('slot-count').catch(() => '');
      return [
        ['Fastboot protocol', /^\d{1,2}\.\d{1,3}$/.test(protocol) ? protocol : 'Unknown'],
        ['Fastboot slots', /^[1-9]$/.test(slots) ? slots : 'Unknown'],
      ];
    }
    if (path === 'fel' && device.vendorId === FEL_FILTER.vendorId && device.productId === FEL_FILTER.productId) {
      session = await FelDevice.fromDevice(device);
      const version = await session.version();
      if (version.signature !== 'AWUSBFEX') throw Error('Unexpected FEL response');
      return [['Allwinner chip type', '0x' + hex(version.socId)]];
    }
    if (
      path === 'rockusb' &&
      device.vendorId === filters.rockusb[0].vendorId &&
      device.usbVersionSubminor % 2 === 1 &&
      !findUsbInterface(device, AdbDefaultInterfaceFilter) &&
      !findUsbInterface(device, fastboot)
    ) {
      session = new RockUsbDevice(await openWebUsbRockUsb(device));
      if (restart) return await session.reset(0);
      const { chip } = await session.readChipInfo();
      const flash = await session.readFlashInfo().catch(() => null);
      return [
        ['Rockchip type', /^\d{4}$/.test(chip) ? chip : 'Unknown'],
        ['Storage', flash?.totalSectors ? Math.round(flash.totalSectors / 2048) + ' MiB' : 'Unknown'],
      ];
    }
    throw Error('Wrong device mode');
  } finally {
    if (session && !(restart && path === 'fastboot')) await session.close();
    else if (device.opened) await device.close().catch(() => {});
  }
}

export const rates = [115200, 1500000];
export async function listen(port, baudRate) {
  if (!rates.includes(baudRate)) throw Error('Invalid speed');
  await port.open({ baudRate });
  try {
    const reader = port.readable.getReader();
    const timer = setTimeout(() => reader.cancel().catch(() => {}), 5000);
    let sample = '';
    try {
      while (sample.length < 65536) {
        const { value, done } = await reader.read();
        if (done) break;
        sample += new TextDecoder().decode(value.subarray(0, 65536 - sample.length));
      }
    } finally {
      clearTimeout(timer);
      reader.releaseLock();
    }
    const markers = ['U-Boot', 'Linux version', 'Starting kernel', 'Android'].filter((s) => sample.includes(s));
    return [
      ['Serial speed', String(baudRate)],
      ['Serial', markers.join(', ') || (sample ? 'Data, no recognized markers' : 'No data observed')],
    ];
  } finally {
    await port.close();
  }
}

// Offer a single restart for the exact device just checked. Never search for
// another panel after a disconnect or treat a lost reply as proof of the mode.
function restartOnce(path, device) {
  let used = false;
  return async () => {
    if (used) throw Error('Already requested');
    used = true;
    if (device.opened || !(await navigator.usb.getDevices()).includes(device)) throw Error('Device changed');
    if (path !== 'usb') return recovery(path, device, true);
    const panel = await Panel.connect(await loadOrCreateAdbKey(), device, { authMs: 15000 });
    try {
      if (!(await navigator.usb.getDevices()).includes(device)) throw Error('Device changed');
      await panel.rebootToBootloader();
    } finally {
      await panel.close().catch(() => {});
    }
  };
}

export async function runPath(check, path, includeAndroid, baudRate, progress) {
  if (!check.paths.includes(path)) throw Error('Not in this script');
  if (path === 'serial') return { rows: await listen(await navigator.serial.requestPort(), baudRate) };
  const device = await navigator.usb.requestDevice({ filters: filters[path] });
  const rows =
    path === 'usb' ? await inspectDevice(check, device, includeAndroid, progress) : await recovery(path, device);
  const allowRestart =
    check.modeSwitch &&
    (path === check.modeSwitch ||
      (path === 'usb' && rows.some(([key, value]) => key === 'ADB' && value === 'Connected')));
  return { rows, restart: allowRestart ? restartOnce(path, device) : undefined };
}
