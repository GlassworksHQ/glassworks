// An outcome has no timestamp, free text, note, key or browser/device identifier. These are all the
// columns available on the wire. The Worker repeats the checks and increments a counter immediately.
import { knownKeys } from './kiln-report.mjs';

export const times = ['Under 1 min', '1–3 min', '3–5 min', '5–10 min', '10–20 min', '20 min or more'];
export function timeBucket(ms) {
  return [1, 3, 5, 10, 20].filter((minutes) => ms >= minutes * 60_000).length;
}
export function androidMajor(release) {
  if (typeof release !== 'string' || release.length > 12) return 0;
  const parts = release.trim().split('.');
  if (parts.length > 3 || !parts.every(part => /^\d{1,2}$/.test(part))) return 0;
  const version = Number(parts[0]);
  return version >= 5 && version <= 25 ? version : 0;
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
  launch: 'App startup',
  other: 'Unclassified stop',
};

const allowed = (list, key) => typeof key === 'string' && Object.hasOwn(list, key);
export function validOutcome(event, frames) {
  if (!event || !allowed(frames, event.frame)) return false;
  if (event.result === 'success') {
    return (
      knownKeys(event, ['result', 'frame', 'android', 'duration']) &&
      Number.isInteger(event.android) &&
      (event.android === 0 || (event.android >= 5 && event.android <= 25)) &&
      Number.isInteger(event.duration) &&
      event.duration >= 0 &&
      event.duration < times.length
    );
  }
  return (
    event.result === 'failure' &&
    knownKeys(event, ['result', 'frame', 'phase', 'reason', 'last']) &&
    allowed(phases, event.phase) &&
    allowed(errors, event.reason) &&
    allowed(lastSteps, event.last)
  );
}
