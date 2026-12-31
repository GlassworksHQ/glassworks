// An outcome has no timestamp or browser/device identifier. Only a stop can include error text. These are all the
// columns available on the wire. The Worker repeats the checks and increments a counter immediately.
import { knownKeys } from './kiln-report.mjs';

// Illustrations for Kiln's privacy sheet. No device or installation state is consulted.
export const examples = {
  success: {
    frame: 'sonoff-nspanel-pro-gen2',
    result: 'success',
    firmware: '4.10.0',
    build: 'RD2A.211001.002',
    try: 1,
    system: 'macos',
    kiln: '202612301942-c52a8e6',
    duration: 2,
  },
  failure: {
    frame: 'sonoff-nspanel-pro-gen2',
    result: 'failure',
    firmware: '4.10.0',
    build: 'RD2A.211001.002',
    try: 2,
    system: 'windows',
    kiln: '202612301942-c52a8e6',
    phase: 'app',
    reason: 'apkInstall',
    detail: 'Error: Failure [INSTALL_FAILED_INVALID_APK]',
    last: 'copied',
  },
  undo: {
    frame: 'aqara-s1-plus',
    flow: 'undo',
    result: 'success',
    step: 'done',
    last: 'restored',
    choice: 'factory',
    source: 'browser',
    skippedRemove: true,
    radio: 'skipped',
    check: 'readBack',
    startup: 'unchecked',
  },
  abandoned: {
    frame: 'sonoff-nspanel-pro-gen2',
    result: 'abandoned',
    try: 1,
    system: 'linux',
    kiln: '202612301942-c52a8e6',
    phase: 'boot',
    reason: 'tabClosed',
    last: 'connected',
    step: 'read',
  },
  download: {
    frame: 'generic-android',
    result: 'download',
    apkLine: 'generic',
    abi: 'arm64-v8a',
    android: 14,
  },
};

export const times = ['Under 1 min', '1–3 min', '3–5 min', '5–10 min', '10–20 min', '20 min or more'];
export function timeBucket(ms) {
  return [1, 3, 5, 10, 20].filter((minutes) => ms >= minutes * 60_000).length;
}
export function androidMajor(release) {
  if (typeof release !== 'string' || release.length > 12) return 0;
  const parts = release.trim().split('.');
  if (parts.length > 3 || !parts.every((part) => /^\d{1,2}$/.test(part))) return 0;
  const version = Number(parts[0]);
  return version >= 5 && version <= 25 ? version : 0;
}
// A firmware property is arbitrary text. Retain only a recognized release/build format. Never accept
// a device fingerprint, arbitrary suffix, full getprop output, or a hash of an unknown value.
const tags = new Map([
  ['sonoff-nspanel-pro-gen2', 'ns_relay_'],
  ['sonoff-nspanel-pro-120', 'NSPanel120P_'],
  ['shelly-wall-display-x1i', 'shelly_x1i_'],
  ['shelly-wall-display-x2i', 'shelly_x2_'],
]);
const builds = new Map([
  ['shelly-wall-display-xl', 'vBlake.'],
  ['shelly-wall-display-x1i', 'vCally.'],
  ['shelly-wall-display-x2i', 'vJenna.'],
]);

export function firmwareVersion(frame, value) {
  if (frame === 'generic-android' || typeof value !== 'string' || value.length > 80) return;
  const trimmed = value.trim();
  const prefix = tags.get(frame);
  let version = prefix && trimmed.startsWith(prefix) ? trimmed.slice(prefix.length) : trimmed;
  if (builds.has(frame)) {
    const dash = version.indexOf('-');
    if (dash > 0 && /^[a-f0-9]{6,12}$/i.test(version.slice(dash + 1))) version = version.slice(0, dash);
  }
  if (/^\d{1,2}\.\d{1,3}\.\d{1,3}$/.test(version)) return version;
  if (frame === 'aqara-s1-plus' && /^\d{1,2}\.\d{1,3}\.\d{1,3}_\d{4}\.\d{4}$/.test(trimmed)) return trimmed;
  if (frame === 'dahua-vth5341g' && /^V\d\.\d{3}\.\d{7}\.\d\.R\.20\d{6}$/.test(trimmed)) return trimmed;
}

export function osBuild(frame, value) {
  if (frame === 'generic-android' || typeof value !== 'string' || value.length > 80) return;
  const trimmed = value.trim();
  const build = builds.get(frame);
  if (build && trimmed.startsWith(build) && /^[a-f0-9]{7}$/.test(trimmed.slice(build.length))) return trimmed;
  if (frame === 'aqara-s1-plus' && /^eng\.[a-z0-9_-]{1,20}\.20\d{6}\.\d{6}$/.test(trimmed)) return trimmed;
  // Only the standard OS build id, even when the display string includes the board and signing type.
  return /(?:^| )([A-Z]{2}\d[A-Z]\.\d{6}\.\d{3})(?: |$)/.exec(trimmed)?.[1];
}

export function firmwareBuild(frame, value) {
  return firmwareVersion(frame, value) ?? osBuild(frame, value);
}

export function firmwareFromPackage(frame, dump) {
  if (typeof dump !== 'string') return;
  const match = /versionName=([^\s]+)/.exec(dump);
  return match ? firmwareVersion(frame, match[1]) : undefined;
}

export function firmwareFromVendorProp(frame, out) {
  if (frame !== 'aqara-s1-plus' || typeof out !== 'string') return;
  const fields = new Map();
  for (const line of out.replace(/\r/g, '').split('\n')) {
    const eq = line.indexOf('=');
    if (eq > 0) fields.set(line.slice(0, eq).trim(), line.slice(eq + 1).trim());
  }
  const fw = fields.get('ro.sys.fw_ver');
  if (!fw || !/^\d{1,2}\.\d{1,3}\.\d{1,3}$/.test(fw)) return;
  const buildNum = fields.get('ro.sys.build_num');
  const zbVer = fields.get('zb_ver');
  if (buildNum && zbVer && /^\d{4}$/.test(buildNum) && /^\d{4}$/.test(zbVer)) return fw + '_' + buildNum + '.' + zbVer;
  return fw;
}

// A sessionless check can predate a frame. Apply the same closed set of version formats there.
export function recognizedBuild(value) {
  for (const id of [...tags.keys(), ...builds.keys(), 'aqara-s1-plus', 'dahua-vth5341g']) {
    const version = firmwareBuild(id, value);
    if (version) return version;
  }
}

export function versionLabel(row) {
  if (row.frame === 'generic-android') return row.android ? 'Android ' + row.android : 'Android version unknown';
  const fw = row.firmware;
  const build = row.build;
  if (fw && build && fw !== build) return 'FW ' + fw + ' · Build ' + build;
  if (build) return 'Build ' + build;
  if (fw) return osBuild(row.frame, fw) === fw ? 'Build ' + fw : 'FW ' + fw;
  return 'Version unknown';
}
export function usbVersion(frame, device) {
  if (frame === 'generic-android') {
    const android = androidMajor(device.release);
    return android ? { android } : {};
  }
  // USB-only frames may share the generic installer. Extract just the public OS build id locally.
  const raw = device.fingerprint;
  if (typeof raw !== 'string' || raw.length > 200) return {};
  const id = raw.split(':')[1]?.split('/')[1];
  if (!id || !/^[A-Z]{2}\d[A-Z]\.\d{6}\.\d{3}$/.test(id)) return {};
  return { build: id };
}
export function usbVersionProp(frame) {
  return frame === 'generic-android' ? 'ro.build.version.release' : 'ro.build.fingerprint';
}
export function firmwareProps(frame) {
  if (frame === 'lululemon-mirror-1.1') return ['vendor.mirror.version'];
  if (frame === 'sonoff-nspanel-pro-120') return ['ro.product.version'];
  return [];
}
export function versionSources(frame) {
  if (frame === 'generic-android') return { buildProps: [], firmwareProps: [] };
  if (frame === 'aqara-s1-plus') {
    return {
      buildProps: ['ro.build.version.incremental', 'ro.build.display.id', 'ro.build.id'],
      firmwareProps: [],
      firmwareCmd: "grep -E '^(ro\\.sys\\.fw_ver|ro\\.sys\\.build_num|zb_ver)=' /vendor/etc/build.prop",
    };
  }
  if (builds.has(frame)) {
    return {
      buildProps: ['ro.build.version.incremental', 'ro.build.id'],
      firmwareProps: ['ro.product.version'],
      firmwarePkg: 'cloud.shelly.stargate',
    };
  }
  if (frame === 'sonoff-nspanel-pro-gen2') {
    return { buildProps: ['ro.build.id', 'ro.build.display.id'], firmwareProps: ['ro.build.display.id', 'ro.product.version'] };
  }
  if (frame === 'sonoff-nspanel-pro-120') {
    return { buildProps: ['ro.build.id', 'ro.build.display.id'], firmwareProps: ['ro.product.version'] };
  }
  if (frame === 'dahua-vth5341g') {
    return { buildProps: ['ro.build.id', 'ro.build.version.incremental', 'ro.build.display.id'], firmwareProps: ['ro.product.lamy.version'] };
  }
  if (frame === 'lululemon-mirror-1.1') {
    return { buildProps: ['ro.build.id', 'ro.build.display.id'], firmwareProps: ['vendor.mirror.version'] };
  }
  return { buildProps: ['ro.build.id', 'ro.build.display.id'], firmwareProps: [] };
}
export const phases = {
  connect: 'Connect',
  boot: 'Start installer',
  backup: 'Backup',
  patch: 'Prepare',
  flash: 'Write',
  verify: 'Verify',
  startup: 'Start Android',
  app: 'Install app',
  setup: 'Set up',
  download: 'Download',
};
export const lastSteps = {
  none: 'No confirmed milestone',
  connected: 'Device connected',
  matched: 'Boot reads matched',
  backup: 'Backup verified',
  written: 'Write verified',
  restored: 'Loader restored',
  android: 'Android started',
  copied: 'App copied',
  installed: 'App installed',
};

// Where the connect part stopped.
export const steps = {
  pick: 'Choosing the device',
  open: 'Opening the device',
  read: 'First read',
  copy: 'Checking the loader’s copies',
  write: 'Sending the loader',
  restart: 'Restarting',
  return: 'Coming back after the restart',
};
// The parts of an install each of them can be in: writing the loader already counts as a write.
const stepPhases = {
  pick: ['connect'],
  open: ['connect'],
  read: ['boot'],
  copy: ['boot'],
  write: ['boot', 'flash'],
  restart: ['boot', 'flash'],
  return: ['boot'],
};
export const stepFits = (step, phase) => allowed(steps, step) && stepPhases[step].includes(phase);
export const systems = {
  windows: 'Windows',
  macos: 'macOS',
  linux: 'Linux',
  chromeos: 'ChromeOS',
  android: 'Android',
  other: 'Other system',
};
// Which try of an install this was, as far as the open page knows: 1st, 2nd, 3rd to 5th, later.
export const tryRanges = ['1 try', '2 tries', '3 to 5 tries', 'more tries'];

/** When this version of Kiln was made, from its name: `202612301942-c52a8e6`, a UTC time and a short commit. */
export function kilnBuildTime(value) {
  const m = typeof value === 'string' && /^(20\d\d)(\d\d)(\d\d)(\d\d)(\d\d)-[0-9a-f]{7}$/.exec(value);
  if (!m) return;
  const at = Date.UTC(m[1], m[2] - 1, m[3], m[4], m[5]);
  return new Date(at).toISOString().replace(/\D/g, '').startsWith(value.slice(0, 12)) ? at : undefined;
}

export const errors = {
  layout: 'Layout check',
  backupRead: 'Read interrupted',
  bootMismatch: 'Boot reads differ',
  bootInspect: 'Boot inspection',
  backupSave: 'Browser storage',
  backupVerify: 'Stored copy check',
  bootPrepare: 'Image preparation',
  appDownload: 'App download',
  writePlan: 'Write plan',
  flash: 'Write interrupted',
  verify: 'Read-back check',
  restart: 'Restart unconfirmed',
  bootTail: 'Unexpected boot data',
  resourceTail: 'Unexpected resource data',
  missingLogo: 'Expected logo absent',
  missingKernelLogo: 'Second logo absent',
  assetDownload: 'Installer download',
  assetMismatch: 'Installer file mismatch',
  noRelease: 'No release available',
  startup: 'Startup unconfirmed',
  loaderRecovery: 'Loader restoration unconfirmed',
  usbDenied: 'USB access denied',
  usbClaimed: 'USB held by another program',
  usbNotPicked: 'Device picker canceled',
  usbLost: 'USB connection lost',
  adbAuth: 'ADB authorization failed',
  secureBoot: 'Secure boot enabled',
  stillAndroid: 'Panel still in Android',
  maskrom: 'MaskROM indicated (older Kiln)',
  maskromSilent: 'MaskROM indicated, no USB answer',
  maskromGarbled: 'MaskROM indicated, unexpected USB answer',
  maskromRefused: 'MaskROM indicated, command refused',
  maskromLost: 'MaskROM indicated, USB connection lost',
  usbSilent: 'No answer over USB',
  usbGarbled: 'Unexpected answer over USB',
  loaderRefused: 'Loader refused a command',
  browserKey: 'Browser key unavailable',
  loaderCheck: 'Loader check failed',
  loaderStart: 'Temporary loader did not start',
  loaderReconnect: 'Installer did not reconnect',
  wrongPanel: 'Unexpected device or chip',
  apkCopy: 'App copy',
  apkInstall: 'App installation',
  apkConflict: 'App signature or version conflict',
  apkRestricted: 'USB install blocked by device',
  storageFull: 'Device out of space',
  grants: 'Permission setup',
  home: 'Home screen setup',
  prefs: 'App settings',
  launch: 'App startup',
  appUnreachable: 'App setup channel unreachable',
  wifiSetup: 'Wi-Fi setup',
  bundleLost: 'Stored install bundle lost',
  wrongFrame: 'Different supported panel',
  unsupportedDevice: 'Unsupported device or ABI',
  deviceCheck: 'Device check',
  other: 'Unclassified stop',
};

export const abandonReasons = {
  usbNotPicked: 'Device picker canceled',
  tabClosed: 'Tab closed or navigated away',
  leftFlow: 'Left install flow',
};

export const apkLines = {
  generic: 'Android 8+',
  legacy: 'Android 6–7',
};
export const apkAbis = {
  'arm64-v8a': '64-bit',
  'armeabi-v7a': '32-bit',
};

const allowed = (list, key) => typeof key === 'string' && Object.hasOwn(list, key);
export const detailLimit = 600;
export const undoSteps = {
  backup: 'Find or pick a backup', remove: 'Remove Glassworks', recovery: 'Connect in recovery mode',
  restore: 'Restore', verify: 'Read back', done: 'Done',
};

function validUndo(event) {
  const common = ['frame', 'flow', 'result', 'step', 'last', 'source', 'choice', 'skippedRemove', 'radio'];
  if (!allowed(undoSteps, event.step) || !allowed(lastSteps, event.last) ||
      ![undefined, 'browser', 'file'].includes(event.source) || ![undefined, 'keep', 'factory'].includes(event.choice) ||
      (event.skippedRemove !== undefined && typeof event.skippedRemove !== 'boolean') ||
      ![undefined, 'restored', 'skipped', 'unconfirmed'].includes(event.radio)) return false;
  if (event.result === 'success') {
    return knownKeys(event, [...common, 'check', 'startup']) && event.step === 'done' && event.last === 'restored' &&
      ['readBack', 'accepted', 'removed'].includes(event.check) && [undefined, 'unchecked', 'confirmed'].includes(event.startup);
  }
  return knownKeys(event, [...common, 'reason', 'detail']) &&
    ((event.result === 'failure' && allowed(errors, event.reason)) ||
     (event.result === 'abandoned' && (allowed(abandonReasons, event.reason) || event.reason === 'other')));
}

export function validOutcome(event, frames) {
  if (!event || !allowed(frames, event.frame)) return false;
  if (
    event.android !== undefined &&
    (event.frame !== 'generic-android' || !Number.isInteger(event.android) || event.android < 5 || event.android > 25)
  )
    return false;
  if (event.firmware !== undefined && firmwareBuild(event.frame, event.firmware) !== event.firmware) return false;
  if (event.build !== undefined && osBuild(event.frame, event.build) !== event.build) return false;
  if (event.firmware !== undefined && event.build !== undefined && event.firmware === event.build) return false;
  if (event.kiln !== undefined && kilnBuildTime(event.kiln) === undefined) return false;
  if (event.system !== undefined && !allowed(systems, event.system)) return false;
  if (event.detail !== undefined && (typeof event.detail !== 'string' || event.detail.length > detailLimit)) return false;
  if (event.flow === 'undo') return validUndo(event);
  if (event.step !== undefined && !stepFits(event.step, event.phase)) return false;
  if (event.try !== undefined && (!Number.isInteger(event.try) || event.try < 1 || event.try > tryRanges.length))
    return false;
  // closing the browser's list tries nothing
  if (event.reason === 'usbNotPicked' && event.result === 'abandoned' && event.try !== undefined) return false;
  const version = ['result', 'frame', 'firmware', 'build', 'android'];
  const common = [...version, 'kiln', 'system', 'try'];
  if (event.result === 'success') {
    return (
      knownKeys(event, [...common, 'duration']) &&
      Number.isInteger(event.duration) &&
      event.duration >= 0 &&
      event.duration < times.length
    );
  }
  if (event.result === 'download') {
    return (
      knownKeys(event, [...version, 'apkLine', 'abi']) &&
      allowed(apkLines, event.apkLine) &&
      allowed(apkAbis, event.abi)
    );
  }
  if (event.result === 'abandoned') {
    return (
      knownKeys(event, [...common, 'phase', 'reason', 'last', 'step', 'detail']) &&
      allowed(phases, event.phase) &&
      (allowed(abandonReasons, event.reason) || event.reason === 'other') &&
      allowed(lastSteps, event.last)
    );
  }
  return (
    event.result === 'failure' &&
    knownKeys(event, [...common, 'phase', 'reason', 'last', 'step', 'detail']) &&
    allowed(phases, event.phase) &&
    allowed(errors, event.reason) &&
    allowed(lastSteps, event.last)
  );
}
