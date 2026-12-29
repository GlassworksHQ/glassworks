import { execFile } from 'node:child_process';
import { setTimeout as delay } from 'node:timers/promises';
import { androidResults } from '../checks/recipes.mjs';
import { connections } from '../checks/new-device.mjs';
import { trackChild } from './bench-transports.mjs';

export const tools = {
  adb: 'adb -d get-state and adb devices -l, then only the selected reads on one USB transport',
  fastboot: 'fastboot devices, then getvar version and getvar slot-count',
  rockusb: 'rkdeveloptool ld, then rci and rfi in Loader only',
  fel: 'sunxi-fel -l, then ver for a single FEL device',
  usb: 'Check one --usb-id VVVV:PPPP with lsusb (Linux) or system_profiler (macOS)',
};

// No program, command, host, selector or device path is accepted from a script. Native errors may include
// identifiers. They never reach stdout, stderr or a report. A timeout ends this pass, including the remaining reads.
function execute(bin, args, timeout = 5000) {
  return new Promise((resolve, reject) => {
    // eslint-disable-next-line security/detect-child-process -- fixed tools and arguments below, no shell
    const child = execFile(
      bin,
      args,
      { shell: false, windowsHide: true, timeout, maxBuffer: 2 * 1024 * 1024, killSignal: 'SIGKILL' },
      (err, stdout, stderr) => {
        untrack();
        if (err && (err.killed || typeof err.code !== 'number')) return reject(Error());
        resolve({ ok: !err, stdout, stderr });
      },
    );
    const untrack = trackChild(child);
  });
}

export function available(check) {
  if (!check.paths) return check.tool === 'adb' ? ['adb'] : [];
  return [...(check.commands.length ? ['adb'] : []), ...check.paths.filter((p) => p !== 'serial')];
}

async function android(check, run, wait) {
  const end = Date.now() + wait * 1000;
  let id;
  do {
    const state = await run('adb', ['-d', 'get-state'], 2500);
    if (state.ok && state.stdout.trim() === 'device') {
      const devices = await run('adb', ['devices', '-l']);
      // Pin the transport, not a serial. Never reselect after a lost connection.
      const list = devices.stdout.split(/\r?\n/).filter((s) => /^\S+\s+device\s+/.test(s));
      const usb = list.filter((s) => /\susb:\S+/.test(s));
      if (!devices.ok || usb.length !== 1) break;
      id = /\stransport_id:(\d{1,10})\b/.exec(usb[0])?.[1];
      if (id) break;
    }
    if (Date.now() >= end) break;
    await delay(Math.min(250, end - Date.now()));
  } while (Date.now() < end);
  if (!id) return [['ADB', 'No single USB device']];
  const out = [];
  for (const command of check.commands) {
    try {
      const result = await run('adb', ['-t', id, 'shell', command], command.startsWith('dumpsys ') ? 15000 : 5000);
      if (!result.ok && /(?:error:|offline|unauthorized|closed|disconnect)/i.test(result.stderr)) break;
      out.push(result.ok ? result.stdout : undefined);
    } catch {
      break;
    }
  }
  return [['ADB', 'Connected'], ...androidResults(check, out)];
}

const lines = (text) => text.split(/\r?\n/).filter((s) => s.trim());
const failed = (path) => [[connections[path][0], 'Wrong mode or multiple devices']];

async function fastboot(run) {
  const list = await run('fastboot', ['devices', '-l']);
  const rows = lines(list.stdout);
  if (!list.ok || rows.length !== 1 || !/\sfastboot\s+usb:\S+/.test(rows[0])) return failed('fastboot');
  const get = async (field, pattern) => {
    const r = await run('fastboot', ['getvar', field]);
    return (r.ok && pattern.exec(r.stdout + '\n' + r.stderr)?.[1]) || 'Unknown';
  };
  return [
    ['Fastboot protocol', await get('version', /^version:\s*(\d{1,2}\.\d{1,3})\s*$/m)],
    ['Fastboot slots', await get('slot-count', /^slot-count:\s*([1-9])\s*$/m)],
  ];
}

function rockchip(text) {
  const name = /\bChip Info:\s*(?:RK)?(\d{4}|PX30)\b/i.exec(text)?.[1];
  if (name) return name.toUpperCase();
  const bytes = text.split('Chip Info:', 2)[1]?.trim().split(/\s+/, 4);
  if (bytes?.length !== 4 || !bytes.every((byte) => /^3[0-9]$/.test(byte))) return 'Unknown';
  return bytes.reverse().map((byte) => byte[1]).join('');
}

async function loader(run) {
  const list = await run('rkdeveloptool', ['ld']);
  const devices = lines(list.stdout).filter((s) => s.includes('DevNo='));
  if (!list.ok || devices.length !== 1 || !/\bLoader\b/i.test(devices[0]) || /maskrom/i.test(devices[0]))
    return failed('rockusb');
  const chip = await run('rkdeveloptool', ['rci']);
  if (!chip.ok) return [['RockUSB', 'Read unavailable']];
  const storage = await run('rkdeveloptool', ['rfi']);
  const size = storage.ok && /\bFlash Size:\s*(\d{1,7})\s*MB\b/i.exec(storage.stdout)?.[1];
  return [
    ['Rockchip type', rockchip(chip.stdout)],
    ['Storage', size ? size + ' MiB' : 'Unknown'],
  ];
}

async function fel(run) {
  const list = await run('sunxi-fel', ['-l']);
  const rows = lines(list.stdout);
  if (!list.ok || rows.length !== 1 || !/^USB device\b.*\bAllwinner\b/i.test(rows[0])) return failed('fel');
  const response = await run('sunxi-fel', ['ver']);
  const soc = response.ok && /\bAWUSBFEX\s+soc=0*([a-f0-9]{4})\b/i.exec(response.stdout)?.[1];
  return [['Allwinner chip type', soc ? '0x' + soc.toLowerCase() : 'Unknown']];
}

function usbCount(entries, id) {
  if (!Array.isArray(entries)) return 0;
  return entries.reduce((total, item) => {
    const vendor = /^0x([a-f0-9]{4})\b/i.exec(item.vendor_id)?.[1];
    const product = /^0x([a-f0-9]{4})\b/i.exec(item.product_id)?.[1];
    return total + Number((vendor + ':' + product).toLowerCase() === id) + usbCount(item._items, id);
  }, 0);
}

async function usb(run, id, platform) {
  if (!/^[\da-f]{4}:[\da-f]{4}$/.test(id)) throw Error();
  let n;
  if (platform === 'darwin') {
    const result = await run('system_profiler', ['SPUSBDataType', '-json'], 15000);
    if (result.ok) n = usbCount(JSON.parse(result.stdout).SPUSBDataType, id);
  } else if (platform === 'linux') {
    const result = await run('lsusb', ['-d', id]);
    if (result.ok) n = lines(result.stdout).filter((line) => line.toLowerCase().includes(' id ' + id + ' ')).length;
  }
  return n === 1
    ? [
        ['USB vendor/product', id],
        ['USB', 'One matching entry'],
      ]
    : [['USB', 'No single USB device']];
}

export async function collect(check, { via, wait, usbId }, run = execute, platform = process.platform) {
  if (!available(check).includes(via)) throw Error('Transport not selected.');
  try {
    switch (via) {
      case 'adb':
        return await android(check, run, wait);
      case 'fastboot':
        return await fastboot(run);
      case 'rockusb':
        return await loader(run);
      case 'fel':
        return await fel(run);
      case 'usb':
        return await usb(run, usbId, platform);
    }
  } catch {
    return [[via === 'adb' ? 'ADB' : connections[via][0], 'Read unavailable']];
  }
}
