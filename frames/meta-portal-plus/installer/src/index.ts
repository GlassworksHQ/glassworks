// Meta Portal+ installer wrapper: shares the unrooted Meta Portal recipe from @glassworks/meta-portal-installer,
// scoped to Portal+ codenames (`cipher` 14" 2nd gen, `ohana` 15.6" 1st gen).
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

export const assertPortalPlusIdentity = (shell: PanelShell) => assertPortalIdentity(shell, 'meta-portal-plus');
export const identifyMetaPortalPlus = (label = 'Meta Portal+') => identifyMetaPortal(label, 'meta-portal-plus');
export const planMetaPortalPlus = (shell: PanelShell, apk: Uint8Array) => planMetaPortal(shell, apk, 'meta-portal-plus');
export const installMetaPortalPlus = (shell: PanelShell, o: UsbInstallOptions) => installMetaPortal(shell, o, 'meta-portal-plus');
export const undoMetaPortalPlus = (
  shell: PanelShell,
  o?: { onStep?: (step: string, detail?: string) => void; sleep?: (ms: number) => Promise<void> },
) => undoMetaPortal(shell, o, 'meta-portal-plus');
