// Meta Portal Go installer wrapper: shares the unrooted Meta Portal recipe from @glassworks/meta-portal-installer,
// scoped to the battery-powered Portal Go codename (`terry`, hardware model TN49KC, FCC ID 2AGOZ-H38W, Android 10 / API 29, arm64-v8a).
import type { PanelShell } from '@glassworks/adb';
import type { UsbInstallOptions } from '@glassworks/kiln-core';
import {
  PREV_HOME_KEY,
  assertPortalIdentity,
  credits,
  identifyMetaPortal,
  installMetaPortal,
  planMetaPortal,
  undoMetaPortal,
} from '@glassworks/meta-portal-installer';

export { PREV_HOME_KEY, credits };

export const assertPortalGoIdentity = (shell: PanelShell) => assertPortalIdentity(shell, 'meta-portal-go');
export const identifyMetaPortalGo = (label = 'Meta Portal Go') => identifyMetaPortal(label, 'meta-portal-go');
export const planMetaPortalGo = (shell: PanelShell, apk: Uint8Array) => planMetaPortal(shell, apk, 'meta-portal-go');
export const installMetaPortalGo = (shell: PanelShell, o: UsbInstallOptions) => installMetaPortal(shell, o, 'meta-portal-go');
export const undoMetaPortalGo = (
  shell: PanelShell,
  o?: { onStep?: (step: string, detail?: string) => void; sleep?: (ms: number) => Promise<void> },
) => undoMetaPortal(shell, o, 'meta-portal-go');
