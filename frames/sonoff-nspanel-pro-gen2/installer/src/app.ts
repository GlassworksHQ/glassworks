// Glassworks on the SONOFF NSPanel Pro (Gen 2) over adb: the `:nspanel-pro-gen2` app (frames/sonoff-nspanel-pro-gen2/android).
import type { AppId } from '@glassworks/app-adb';

export const PKG = 'dev.glassworks.nspanel_pro_gen2';
export const ACT = `${PKG}/dev.glassworks.MainActivity`;
export const HOME = `${PKG}/dev.glassworks.nspanelgen2.Launcher`;
export const ADMIN = `${PKG}/dev.glassworks.AdminReceiver`;
export const GEN2_APP: AppId = { package: PKG, activity: ACT, admin: ADMIN };

export const VENDOR_APPS = ['com.eWeLinkControlPanel'] as const;
export const HOME_HOLD = '/data/local/tmp/glassworks-home-hold';
