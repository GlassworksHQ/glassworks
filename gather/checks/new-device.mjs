import { details } from './android-details.mjs';
import { bringupFields, observations, profiles } from './bringup.mjs';
export { profiles } from './bringup.mjs';

// Only bounded values and known feature names go into a reply. In particular,
// USB names and Android model strings can contain an owner's name or serial.
const features = new Map([
  ['touchscreen', 'Touch'],
  ['microphone', 'Microphone'],
  ['camera.any', 'Camera'],
  ['sensor.light', 'Ambient light'],
  ['sensor.proximity', 'Proximity'],
  ['sensor.ambient_temperature', 'Temperature'],
  ['sensor.relative_humidity', 'Humidity'],
  ['bluetooth_le', 'Bluetooth LE'],
  ['usb.host', 'USB host'],
]);

function hardware(value) {
  const found = new Set(value.split('\n').map((line) => line.trim()));
  if (![...found].some((line) => line.startsWith('feature:'))) return false;
  return (
    [...features]
      .filter(([name]) => found.has('feature:android.hardware.' + name))
      .map(([, label]) => label)
      .join(', ') || 'None of the checked features'
  );
}

const abis = new Set(['arm64-v8a', 'armeabi-v7a', 'armeabi', 'x86_64', 'x86', 'riscv64']);
// The same versioned vocabulary builds the MCP preview and the owner's page.
// A link selects IDs only. Neither commands nor question text come from it.
export const questions = {
  model: ['Make and model (omit serial numbers)'],
  port: ['Accessible USB port', ['USB-C', 'Micro-USB', 'Mini-USB', 'USB-A', 'Other', 'None visible']],
  computer: ['Computer', ['Windows', 'macOS', 'Linux', 'ChromeOS', 'Other']],
  usage: ['Screen use', ['Part of a working appliance', 'Detached from an appliance', 'Standalone screen']],
  zigbee: ['Zigbee hardware', ['Built in', 'External USB adapter', 'None visible']],
  power: ['Normal power source', ['Appliance', 'Power adapter', 'USB', 'Battery', 'Other']],
  ...observations,
};
function androidRelease(value) {
  if (value.length > 8) return false;
  const parts = value.split('.');
  return parts.length <= 3 && parts.every((part) => /^\d{1,2}$/.test(part)) && value;
}

export const fields = {
  ...details,
  ...bringupFields,
  'adb-version': [
    ['Android', 'getprop ro.build.version.release', androidRelease],
    ['Android API', 'getprop ro.build.version.sdk', (s) => /^\d{1,3}$/.test(s) && s],
  ],
  'adb-platform': [
    [
      'Platform',
      'getprop ro.board.platform',
      (s) =>
        /^(?:(?:rk|mt|msm|sdm|sm|sun|exynos|ums|sp|px)\d{2,5}[a-z]{0,2}|imx|qcom|amlogic|rockchip|bengal|trinket|kona|ceres)$/i.test(
          s,
        ) && s,
    ],
    [
      'CPU architectures',
      'getprop ro.product.cpu.abilist',
      (s) => [...new Set(s.split(',').filter((abi) => abis.has(abi)))].join(', '),
    ],
  ],
  'adb-display': [['Screen', 'wm size', (s) => /^Physical size: (\d{2,5}x\d{2,5})\r?$/m.exec(s)?.[1]]],
  'adb-features': [['Features reported by Android', 'pm list features', hardware]],
  'adb-memory': [
    [
      'Usable RAM',
      'cat /proc/meminfo',
      (s) => {
        const kb = /^MemTotal:\s+(\d{1,10}) kB\r?$/m.exec(s)?.[1];
        return kb && Math.round(Number(kb) / 1024) + ' MiB';
      },
    ],
  ],
};
export const connections = {
  usb: ['USB', 'Read the USB vendor and product IDs and look for the Android debugging interface (ADB).'],
  fastboot: [
    'Fastboot',
    'Only in Fastboot. Read the protocol version and slot count (getvar version, getvar slot-count).',
  ],
  rockusb: ['RockUSB', 'Only in Rockchip Loader. Read the chip type and storage capacity.'],
  fel: ['FEL', 'Only in Allwinner FEL. Read the chip type with the FEL version request.'],
  serial: [
    'Serial',
    'Only use an already connected receive-only adapter. Opening a port can toggle control lines. Listen for up to 5 seconds without sending text. Only boot markers are reported.',
  ],
};
const defaults = [
  'model',
  'port',
  'computer',
  'usage',
  'usb',
  'adb-version',
  'adb-platform',
  'adb-display',
  'adb-features',
];
const ids = [...Object.keys(questions), ...Object.keys(connections), ...Object.keys(fields)];
export const label = /^[A-Za-z0-9][A-Za-z0-9 +._()'-]{0,79}$/;
export const scriptSchema = {
  profile: {
    type: 'string',
    enum: Object.keys(profiles),
    description:
      'Select a bring-up pass instead of steps. Profiles expand to reviewed ids. Use quick for short ADB windows, installed or undo to verify an outcome, and handback before returning a panel.',
  },
  device: {
    type: 'string',
    pattern: label.source,
    description: 'Public product name only. Never include a serial number or private details.',
  },
  modeSwitch: {
    type: 'string',
    enum: ['fastboot', 'rockusb'],
    description:
      'Optional, only when requested. Offer a separately confirmed ADB bootloader restart and return to normal boot on a detached or standalone device. Specify the expected bootloader mode. Never assume a model supports it.',
  },
  steps: {
    type: 'array',
    minItems: 1,
    maxItems: ids.length,
    uniqueItems: true,
    items: { type: 'string', enum: ids },
    description:
      'Pick questions, transports and Android checks. Android checks include USB identification. For an extended Android report include adb-version, adb-platform, adb-boot, adb-policy, adb-apps, adb-sensors and adb-partitions. Only include recovery transports the owner already has available. Serial only listens.',
  },
};
const version = 'new-device-v1';
export function script(args) {
  const {
    device,
    profile,
    steps = profile === undefined ? defaults : profiles[profile]?.steps,
    modeSwitch,
  } = args ?? {};
  if (
    !args ||
    typeof args !== 'object' ||
    Array.isArray(args) ||
    Object.keys(args).some((k) => !Object.hasOwn(scriptSchema, k)) ||
    (profile !== undefined &&
      (args.steps !== undefined || typeof profile !== 'string' || !Object.hasOwn(profiles, profile))) ||
    (device !== undefined && (typeof device !== 'string' || !label.test(device))) ||
    !Array.isArray(steps) ||
    !steps.length ||
    steps.length > ids.length ||
    new Set(steps).size !== steps.length ||
    steps.some((s) => !ids.includes(s))
  )
    throw Error('Use a public product name and unique Gather step IDs from gather_steps.');
  if (modeSwitch !== undefined && !scriptSchema.modeSwitch.enum.includes(modeSwitch))
    throw Error('Unknown bootloader mode.');
  const selected = [...steps];
  if (modeSwitch) {
    for (const step of ['usage', 'adb-version', modeSwitch]) if (!selected.includes(step)) selected.push(step);
  }
  const reads = selected.flatMap((id) => (Object.hasOwn(fields, id) ? fields[id] : []));
  const paths = selected.filter((id) => Object.hasOwn(connections, id) && !(reads.length && id === 'usb'));
  if (reads.length) paths.unshift('usb');
  return {
    id: version,
    name: device || 'New device',
    title: device ? 'Check ' + device : 'Check a new device',
    usb: paths.map((id) => connections[id][0]).join(', ') + (reads.length ? ' + optional ADB' : '') || 'Questions only',
    tool: 'adb',
    description:
      'Make a report you can review and share. Everything runs locally. No account, live session or installation needed.',
    modeSwitch,
    requires: modeSwitch
      ? 'Optional bootloader restart requested. Expected mode is ' +
        connections[modeSwitch][0] +
        '. This interrupts normal operation. Skip it on working appliances or if you don’t know how to return to normal startup.'
      : paths.length
        ? 'Use desktop Chrome or Edge. Choose only your own device. Skip any connection that isn’t already available. Don’t restart the device or change modes.'
        : 'Answer what you know. Leave out serial numbers, addresses and QR codes.',
    questions: selected.filter((id) => Object.hasOwn(questions, id)),
    paths,
    reads,
    commands: reads.map(([, command]) => command),
    steps,
    fragment: [
      version,
      steps.join(',') + (modeSwitch ? '~' + modeSwitch : ''),
      ...(device ? [encodeURIComponent(device)] : []),
    ].join('/'),
  };
}
export const newDevice = script({});
export function fromFragment(fragment) {
  if (fragment.length > 1024) return;
  const [id, plan, device, extra] = fragment.split('/');
  const [steps, modeSwitch, invalid] = (plan ?? '').split('~');
  if (id !== version || !steps || invalid !== undefined || extra !== undefined) return;
  try {
    return script({
      steps: steps.split(','),
      modeSwitch,
      device: device === undefined ? undefined : decodeURIComponent(device),
    });
  } catch {
    return;
  }
}
export function deviceResults(check, outputs) {
  return check.reads.map(([label, , parse], i) => {
    const value = outputs[i];
    return [label, value === undefined ? 'Read unavailable' : parse(value.trim()) || 'Read, not recognized'];
  });
}
export function scriptFile(check) {
  if (!check.steps) return { version: check.id };
  return {
    version,
    ...(check.name !== 'New device' && { device: check.name }),
    ...(check.modeSwitch && { modeSwitch: check.modeSwitch }),
    steps: [...check.steps],
  };
}
export function makeScript(origin, args) {
  const check = script(args);
  const url = origin + '/check#' + check.fragment;
  return {
    url,
    script: scriptFile(check),
    ...(args.profile && {
      frameScript: { title: profiles[args.profile].title, steps: check.steps, modeSwitch: check.modeSwitch },
    }),
    cli: ['node', 'gather/cli.mjs', 'plan', url],
    questions: check.questions.map((id) => questions[id][0]),
    connections: check.paths.map((id) => connections[id][1]),
    optionalAdb: check.commands,
    optionalRestarts: check.modeSwitch
      ? ['ADB reboot:bootloader', check.modeSwitch === 'fastboot' ? 'Fastboot reboot' : 'RockUSB reset(0)']
      : [],
    message:
      'Could you check ' +
      (args.device || 'your device') +
      ' with Gather? ' +
      url +
      (check.modeSwitch ? ' This includes an optional restart. Skip it on working appliances.' : '') +
      ' Skip anything unavailable. Nothing is sent automatically. Please review the report and paste it back here without private details.',
  };
}
