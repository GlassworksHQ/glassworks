// Glassworks on the Dahua VTH5341G-W over adb: the `:dahua-vth5341g` app (frames/dahua-vth5341g/android).
import type { AppId } from '@glassworks/app-adb';

export const PKG = 'dev.glassworks.dahua_vth5341g';
export const ACT = `${PKG}/dev.glassworks.MainActivity`;
export const HOME = `${PKG}/dev.glassworks.dahuavth.Launcher`;
export const ADMIN = `${PKG}/dev.glassworks.AdminReceiver`;
export const VTH_APP: AppId = { package: PKG, activity: ACT, admin: ADMIN };

/** Reversible Magisk module directory that masks persistent stock Dahua apps in RAM without editing /system. */
export const DEBLOAT_MODULE_DIR = '/data/adb/modules/glassworks_dahua_debloat';
export const OVERLAYS_MODULE_DIR = '/data/adb/modules/glassworks_dahua_overlays';

/** Stock Dahua/VTH/Lamy packages disabled during install and re-enabled during Undo (keeps com.android.settings). */
export const VENDOR_APPS = [
  'android.lamy.proxyserver',
  'android.lamy.server',
  'com.android.lamy.ethernet',
  'com.android.lamy.exnetwork',
  'com.dahua.palbridge',
  'com.dahuatech.factorytest',
  'com.dahuatech.rpcserver',
  'com.lamy.alarmserver',
  'com.lamy.audioservice',
  'com.lamy.dvrserver',
  'com.lamy.lamyconfigmanager',
  'com.lamy.lamyencoder',
  'com.lamy.logserver',
  'com.lamy.talkserver',
  'com.lamy.usermanagerservice',
  'com.lamy.vthprovision',
  'com.vth.alarm',
  'com.vth.information',
  'com.vth.launcher',
  'com.vth.monitor',
  'com.vth.settings',
  'com.vth.talk',
] as const;
