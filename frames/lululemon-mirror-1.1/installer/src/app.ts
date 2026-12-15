// Glassworks on the lululemon Studio Mirror 1.1 over adb: the `:generic-android` app
// (frames/generic-android/android). Verified live on silicon in RAM (2026-12-12, research/hardware.md).
import type { AppId } from '@glassworks/app-adb';

export const PKG = 'dev.glassworks.generic_android';
export const ACT = `${PKG}/dev.glassworks.MainActivity`;
/** The HOME activity-alias declared in :generic-android's AndroidManifest.xml. */
export const HOME = `${PKG}/dev.glassworks.generic.Launcher`;
export const ADMIN = `${PKG}/dev.glassworks.AdminReceiver`;
export const MIRROR11_APP: AppId = { package: PKG, activity: ACT, admin: ADMIN };

/**
 * All 8 stock Mirror packages: co.mirror.elevator (persistent=true) keeps com.mirror.services and
 * com.mirror.watchdog alive, and com.mirror.services lock-tasks com.mirror.launcher when Device Owner.
 * Disabled for user 0 (`pm disable-user --user 0`, never uninstalled) so Undo stays reversible.
 */
export const VENDOR_APPS = [
  'com.mirror.launcher',
  'co.mirror.elevator',
  'com.mirror.services',
  'com.mirror.watchdog',
  'co.mirror.mirrorAp',
  'com.mirror.mirrorupdater',
  'co.mirror.datacap',
  'co.mirror.otaupdater',
] as const;
