// Glassworks on the Wall Display XL over adb: the `:shelly-xl` app (frames/shelly-wall-display-xl/android). The core's
// components live in dev.glassworks.*, so the activity and the admin are named under the app's own package.
import type { AppId } from '@glassworks/app-adb';

export const PKG = 'dev.glassworks.shelly_xl';
export const ACT = `${PKG}/dev.glassworks.MainActivity`;
/** The HOME activity-alias declared in :shelly-xl's AndroidManifest.xml (verified live with cmd package resolve-activity). */
export const HOME = `${PKG}/dev.glassworks.shellyxl.Launcher`;
export const ADMIN = `${PKG}/dev.glassworks.AdminReceiver`;
export const XL_APP: AppId = { package: PKG, activity: ACT, admin: ADMIN };

/**
 * Shelly's own apps that would take the screen from Glassworks: the Stargate launcher and its placeholder. The install
 * disables them for user 0 (`pm disable-user`, kept on the device, undone by `pm enable`); nothing is uninstalled.
 */
export const VENDOR_APPS = ['cloud.shelly.stargate', 'cloud.shelly.placeholder'] as const;

/**
 * Shelly Stargate 2.8.5+'s Device Owner receiver. Restoring it over adb during Undo ("keep its settings") lets
 * Android's DevicePolicyManagerService write /data/system/device_owner_2.xml and device_policies.xml cleanly before
 * stock boot.img goes back, avoiding Stargate 2.8.6's write-and-reboot loop on stock boot (#2346).
 */
export const VENDOR_ADMIN = 'cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver';
