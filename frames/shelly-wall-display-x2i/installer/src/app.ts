// Glassworks on the Wall Display X2i over adb: the `:shelly-x2i` app (frames/shelly-wall-display-x2i/android).
import type { AppId } from '@glassworks/app-adb';

export const PKG = 'dev.glassworks.shelly_x2i';
export const ACT = `${PKG}/dev.glassworks.MainActivity`;
export const HOME = `${PKG}/dev.glassworks.shellyx2i.Launcher`;
export const ADMIN = `${PKG}/dev.glassworks.AdminReceiver`;
export const X2I_APP: AppId = { package: PKG, activity: ACT, admin: ADMIN };

export const VENDOR_APPS = ['cloud.shelly.stargate', 'cloud.shelly.placeholder'] as const;
export const VENDOR_ADMIN = 'cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver';
