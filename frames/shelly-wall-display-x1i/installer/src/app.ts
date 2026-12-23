// Glassworks on the Wall Display X1i over adb: the `:shelly-x1i` app (frames/shelly-wall-display-x1i/android).
import type { AppId } from '@glassworks/app-adb';

export const PKG = 'dev.glassworks.shelly_x1i';
export const ACT = `${PKG}/dev.glassworks.MainActivity`;
export const HOME = `${PKG}/dev.glassworks.shellyx1i.Launcher`;
export const ADMIN = `${PKG}/dev.glassworks.AdminReceiver`;
export const X1I_APP: AppId = { package: PKG, activity: ACT, admin: ADMIN };

export const VENDOR_APPS = ['cloud.shelly.stargate', 'cloud.shelly.placeholder'] as const;
export const VENDOR_ADMIN = 'cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver';
