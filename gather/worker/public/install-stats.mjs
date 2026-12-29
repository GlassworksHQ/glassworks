// An outcome has no timestamp, free text, note, key or browser/device identifier. These are all the
// columns available on the wire. The Worker repeats the checks and increments a counter immediately.
import { knownKeys } from './kiln-report.mjs';

// Illustrations for Kiln's privacy sheet. No device or installation state is consulted.
export const examples = {
  success: { frame: 'sonoff-nspanel-pro-gen2', result: 'success', firmware: '4.10.0', duration: 2 },
  failure: {
    frame: 'sonoff-nspanel-pro-gen2',
    result: 'failure',
    firmware: '4.10.0',
    phase: 'app',
    reason: 'apkInstall',
    last: 'copied',
  },
  tablet: { frame: 'generic-android', result: 'success', android: 13, duration: 0 },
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

export function firmwareBuild(frame, value) {
  if (frame === 'generic-android' || typeof value !== 'string' || value.length > 80) return;
  const prefix = tags.get(frame);
  const version = prefix && value.startsWith(prefix) ? value.slice(prefix.length) : value;
  if (/^\d{1,2}\.\d{1,3}\.\d{1,3}$/.test(version)) return version;
  const build = builds.get(frame);
  if (build && value.startsWith(build) && /^[a-f0-9]{7}$/.test(value.slice(build.length))) return value;
  if (frame === 'dahua-vth5341g' && /^V\d\.\d{3}\.\d{7}\.\d\.R\.20\d{6}$/.test(value)) return value;
  // Only the standard OS build id, even when the display string includes the board and signing type.
  return /(?:^| )([A-Z]{2}\d[A-Z]\.\d{6}\.\d{3})(?: |$)/.exec(value)?.[1];
}

// A sessionless check can predate a frame. Apply the same closed set of version formats there.
export function recognizedBuild(value) {
  for (const id of [...tags.keys(), ...builds.keys(), 'dahua-vth5341g']) {
    const version = firmwareBuild(id, value);
    if (version) return version;
  }
}

export function versionLabel(row) {
  if (row.frame === 'generic-android') return row.android ? 'Android ' + row.android : 'Android version unknown';
  return row.firmware ? 'Build ' + row.firmware : 'Build unknown';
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
  return { firmware: id };
}
export function usbVersionProp(frame) {
  return frame === 'generic-android' ? 'ro.build.version.release' : 'ro.build.fingerprint';
}
export function firmwareProps(frame) {
  if (frame === 'lululemon-mirror-1.1') return ['vendor.mirror.version'];
  if (frame === 'sonoff-nspanel-pro-120') return ['ro.product.version'];
  return [];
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
  apkCopy: 'App copy',
  apkInstall: 'App installation',
  grants: 'Permission setup',
  home: 'Home screen setup',
  prefs: 'App settings',
  launch: 'App startup',
  wrongFrame: 'Different supported panel',
  unsupportedDevice: 'Unsupported device or ABI',
  deviceCheck: 'Device check',
  other: 'Unclassified stop',
};

const allowed = (list, key) => typeof key === 'string' && Object.hasOwn(list, key);
export function validOutcome(event, frames) {
  if (!event || !allowed(frames, event.frame)) return false;
  if (
    event.android !== undefined &&
    (event.frame !== 'generic-android' || !Number.isInteger(event.android) || event.android < 5 || event.android > 25)
  )
    return false;
  if (event.firmware !== undefined && firmwareBuild(event.frame, event.firmware) !== event.firmware) return false;
  const common = ['result', 'frame', 'firmware', 'android'];
  if (event.result === 'success') {
    return (
      knownKeys(event, [...common, 'duration']) &&
      Number.isInteger(event.duration) &&
      event.duration >= 0 &&
      event.duration < times.length
    );
  }
  return (
    event.result === 'failure' &&
    knownKeys(event, [...common, 'phase', 'reason', 'last']) &&
    allowed(phases, event.phase) &&
    allowed(errors, event.reason) &&
    allowed(lastSteps, event.last)
  );
}
