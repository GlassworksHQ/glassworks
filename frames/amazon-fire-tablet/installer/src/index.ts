// Amazon Fire Tablet installer recipe: guided, zero-boot-unlock WebUSB ADB wrapper around
// @glassworks/generic-android-installer for Fire HD 8 (10th/12th gen) and Fire HD 10 (9th/11th/13th gen)
// across Fire OS 7 (Android 9, API 28) and Fire OS 8 (Android 11, API 30).
//
// Safety invariants:
// - Zero bootloader unlock, zero root, zero partition writes, OTA updater packages untouched.
// - Every Fire OS setting and package tweak reads, validates, saves its prior state, and confirms
//   read-back before changing anything.
// - Protected packages on Fire OS 7.3.2.2+ / 8.3.1.9+ (com.amazon.firelauncher, com.amazon.kindle.kso)
//   are detected cleanly, their tentative backup key is removed, and install continues honestly.
// - Undo re-enables and verifies com.amazon.firelauncher BEFORE uninstalling Glassworks when Kiln
//   disabled it, refusing to uninstall Glassworks if the stock launcher cannot be confirmed enabled.
import type { PanelShell } from '@glassworks/adb';
import { ReadTimeout, Unconfirmed, answer, answerLines, change, changeStopped, firstLine, installGeneric, limitReads, mustAnswer, otherEnabledHome, planInstall, readBack, restoreStopped, stoppedAnswering, undoGeneric, whereUndoStopped, type RestoreAt } from '@glassworks/generic-android-installer';
import { Refused, type StepCredits, type UsbDebugSteps, type UsbIdentified, type UsbInstallOptions, type UsbInstalled, type UsbPlan, type UsbUndoLeft, type UsbUndoResult } from '@glassworks/kiln-core';

const AMAZON_ADB_DOCS = {
  title: 'Amazon: Connect to Fire Tablet through ADB',
  href: 'https://developer.amazon.com/docs/fire-tablets/connecting-adb-to-device.html',
};

/** Amazon Lab126 USB Vendor ID. */
export const AMAZON_USB_VID = 0x1949;

/** Amazon's stock Fire OS Home launcher (protected from ADB disable on Fire OS 7.3.2.2+ and 8.3.1.9+). */
export const FIRE_LAUNCHER_PKG = 'com.amazon.firelauncher';

/** Amazon Kindle Special Offers lockscreen ad package (protected from ADB disable on Fire OS 7.3.2.2+ and 8.3.1.9+). */
export const FIRE_KSO_PKG = 'com.amazon.kindle.kso';

/** Amazon OTA packages that Kiln deliberately never disables or modifies. */
export const FIRE_OTA_PKGS = [
  'com.amazon.device.software.ota',
  'com.amazon.device.software.ota.override',
  'com.amazon.settings.systemupdates',
  'com.amazon.kindle.otter.oobe.forced.ota',
] as const;

/** Backup keys in `settings secure` storing exact pre-Glassworks values for 1-click Undo. */
export const PREV_SCREENSAVER_KEY = 'glassworks_prev_screensaver_enabled';
export const PREV_STAY_AWAKE_KEY = 'glassworks_prev_stay_on_while_plugged_in';
export const PREV_LOCKSCREEN_AD_KEY = 'glassworks_prev_lockscreen_ad_enabled';
export const PREV_KSO_KEY = 'glassworks_prev_kso_state';
export const PREV_FIRE_LAUNCHER_KEY = 'glassworks_prev_firelauncher_state';

/** `Settings.Global.STAY_ON_WHILE_PLUGGED_IN`: AC (1) | USB (2) | Wireless (4) = 7 (covers Qi Plus docks). */
export const STAY_AWAKE_TARGET = '7';

/** Target Fire HD 8 & Fire HD 10 models covered by this frame, keyed by `ro.product.model`. */
export const FIRE_MODELS: Readonly<Record<string, { name: string; codename: string; fireOs: 7 | 8 }>> = {
  KFONWI: { name: 'Fire HD 8 (2020)', codename: 'onyx', fireOs: 7 },
  KFRAWI: { name: 'Fire HD 8 (2022)', codename: 'raspite', fireOs: 8 },
  KFRAPWI: { name: 'Fire HD 8 Plus / HD 8 3 GB (2022/2024)', codename: 'raspite', fireOs: 8 },
  KFRASWI: { name: 'Fire HD 8 4 GB (2024)', codename: 'raspite', fireOs: 8 },
  KFMAWI: { name: 'Fire HD 10 (2019)', codename: 'maverick', fireOs: 7 },
  KFTRWI: { name: 'Fire HD 10 (2021)', codename: 'trona', fireOs: 7 },
  KFTRPWI: { name: 'Fire HD 10 Plus (2021)', codename: 'trona', fireOs: 7 },
  KFTUWI: { name: 'Fire HD 10 (2023)', codename: 'tungsten', fireOs: 8 },
};

const FIRE_MODEL_MAP = new Map(Object.entries(FIRE_MODELS));

const BINARY_VALUES = ['0', '1', 'unset'] as const;
export type BinarySettingValue = (typeof BINARY_VALUES)[number];

const STAY_AWAKE_VALUES = ['0', '1', '2', '3', '4', '5', '6', '7', 'unset'] as const;
export type StayAwakeValue = (typeof STAY_AWAKE_VALUES)[number];

const PACKAGE_BACKUP_VALUES = ['enabled'] as const;
type PackageBackupValue = (typeof PACKAGE_BACKUP_VALUES)[number];

type SettingsNamespace = 'secure' | 'global';
type ReadResult<T> = { ok: true; value: T } | { ok: false; kind: 'error' | 'unknown'; reason: string };
type SavedRead<T> = { ok: true; value: T | 'none' | 'invalid' } | { ok: false; reason: string };
export type PackageState = 'enabled' | 'disabled' | 'absent';

function isAllowed<T extends string>(value: string, allowed: readonly T[]): value is T {
  return (allowed as readonly string[]).includes(value);
}

/** Parses a 0/1 Android settings value; `null` represents an unset/deleted key (`SettingsService`). */
export function parseBinarySetting(out: string): BinarySettingValue | undefined {
  const v = answer(out);
  if (v === '0' || v === '1') return v;
  if (v === 'null') return 'unset';
  return undefined;
}

/** Parses `settings get global stay_on_while_plugged_in` (3-bit mask 0..7 or `null` for unset). */
export function parseStayAwakeSetting(out: string): StayAwakeValue | undefined {
  const v = answer(out);
  if (v === 'null') return 'unset';
  if (/^[0-7]$/.test(v)) return v as StayAwakeValue;
  return undefined;
}

/** Returns true when `pm disable-user` output indicates a Fire OS 7.3.2.2+ / 8.3.x protected package lockout. */
export function isProtectedPackageError(out: string): boolean {
  return /cannot disable a protected package|protected package|DELETE_FAILED_INTERNAL_ERROR/i.test(out);
}

function hasPackageLine(out: string, pkg: string): boolean {
  return answerLines(out).includes(`package:${pkg}`);
}

async function readSaved<T extends string>(shell: PanelShell, key: string, allowed: readonly T[]): Promise<SavedRead<T>> {
  const res = await shell.run(`settings get secure ${key}`);
  if (res.code !== 0) return { ok: false, reason: firstLine(res.out) || `exit ${res.code}` };
  const v = answer(res.out);
  if (v === 'null') return { ok: true, value: 'none' };
  if (isAllowed(v, allowed)) return { ok: true, value: v };
  return { ok: true, value: 'invalid' };
}

async function writeAndVerifySaved<T extends string>(
  shell: PanelShell,
  key: string,
  value: T,
  allowed: readonly T[],
): Promise<{ ok: true } | { ok: false; reason: string }> {
  if (!isAllowed(value, allowed)) return { ok: false, reason: 'unexpected value' };
  const put = await shell.run(`settings put secure ${key} ${value}`);
  if (put.code !== 0) return { ok: false, reason: firstLine(put.out) || `exit ${put.code}` };
  const check = await readSaved(shell, key, allowed);
  if (!check.ok) return { ok: false, reason: `could not verify saved value (${check.reason})` };
  if (check.value !== value) return { ok: false, reason: `saved value read back as ${check.value}` };
  return { ok: true };
}

async function removeSavedCopy<T extends string>(shell: PanelShell, key: string, allowed: readonly T[]): Promise<boolean> {
  const del = await shell.run(`settings delete secure ${key}`);
  if (del.code !== 0) return false;
  const afterDel = await readSaved(shell, key, allowed);
  return afterDel.ok && afterDel.value === 'none';
}

interface SettingSpec<T extends string> {
  what: 'screensaver' | 'stay-awake' | 'lockscreen-ads';
  label: string;
  namespace: SettingsNamespace;
  settingKey: string;
  backupKey: string;
  allowed: readonly T[];
  targetValue: T;
  parse: (out: string) => T | undefined;
  formatApplied: (saved: T) => string;
  formatRestored: (value: T) => string;
}

const SCREENSAVER_SPEC: SettingSpec<BinarySettingValue> = {
  what: 'screensaver',
  label: 'system screensaver',
  namespace: 'secure',
  settingKey: 'screensaver_enabled',
  backupKey: PREV_SCREENSAVER_KEY,
  allowed: BINARY_VALUES,
  targetValue: '0',
  parse: parseBinarySetting,
  formatApplied: (saved) => `screensaver_enabled=0 (saved ${saved}, restored on Undo)`,
  formatRestored: (v) => (v === 'unset' ? 'screensaver_enabled deleted (was unset)' : `screensaver_enabled=${v}`),
};

const STAY_AWAKE_SPEC: SettingSpec<StayAwakeValue> = {
  what: 'stay-awake',
  label: 'keep awake while plugged in',
  namespace: 'global',
  settingKey: 'stay_on_while_plugged_in',
  backupKey: PREV_STAY_AWAKE_KEY,
  allowed: STAY_AWAKE_VALUES,
  targetValue: STAY_AWAKE_TARGET,
  parse: parseStayAwakeSetting,
  formatApplied: (saved) => `stay_on_while_plugged_in=${STAY_AWAKE_TARGET} (saved ${saved}, restored on Undo)`,
  formatRestored: (v) => (v === 'unset' ? 'stay_on_while_plugged_in deleted (was unset)' : `stay_on_while_plugged_in=${v}`),
};

const LOCKSCREEN_AD_SPEC: SettingSpec<BinarySettingValue> = {
  what: 'lockscreen-ads',
  label: 'lockscreen ads flag',
  namespace: 'global',
  settingKey: 'LOCKSCREEN_AD_ENABLED',
  backupKey: PREV_LOCKSCREEN_AD_KEY,
  allowed: BINARY_VALUES,
  targetValue: '0',
  parse: parseBinarySetting,
  formatApplied: (saved) => `LOCKSCREEN_AD_ENABLED=0 (saved ${saved}, restored on Undo)`,
  formatRestored: (v) => (v === 'unset' ? 'LOCKSCREEN_AD_ENABLED deleted (was unset)' : `LOCKSCREEN_AD_ENABLED=${v}`),
};

async function readSetting<T extends string>(shell: PanelShell, spec: SettingSpec<T>): Promise<ReadResult<T>> {
  const res = await shell.run(`settings get ${spec.namespace} ${spec.settingKey}`);
  if (res.code !== 0) return { ok: false, kind: 'error', reason: firstLine(res.out) || `exit ${res.code}` };
  const parsed = spec.parse(res.out);
  if (parsed === undefined) return { ok: false, kind: 'unknown', reason: `unrecognized value (${firstLine(res.out) || 'empty'})` };
  return { ok: true, value: parsed };
}

/** `unread`: the change went through, and reading it back failed. */
type Applied = { ok: true } | { ok: false; reason: string; unread?: true };

async function applySetting<T extends string>(shell: PanelShell, spec: SettingSpec<T>, value: T): Promise<Applied> {
  const cmd = value === 'unset'
    ? `settings delete ${spec.namespace} ${spec.settingKey}`
    : `settings put ${spec.namespace} ${spec.settingKey} ${value}`;
  const res = await change(shell.run(cmd));
  if (res.code !== 0) return { ok: false, reason: firstLine(res.out) || `exit ${res.code}` };
  const check = await readBack(readSetting(shell, spec));
  if (!check.ok) return { ok: false, reason: `could not read back (${check.reason})`, unread: true };
  if (check.value !== value) return { ok: false, reason: `read back as ${check.value}` };
  return { ok: true };
}

async function saveAndApplySetting<T extends string>(
  shell: PanelShell,
  spec: SettingSpec<T>,
  onStep?: (step: string, detail?: string) => void,
): Promise<void> {
  const saved = await readSaved(shell, spec.backupKey, spec.allowed);
  if (!saved.ok) {
    onStep?.(`Leaving ${spec.label} as it is`, `skipped (${saved.reason})`);
    return;
  }
  const current = await readSetting(shell, spec);
  if (!current.ok) {
    onStep?.(`Leaving ${spec.label} as it is`, `skipped (${current.reason})`);
    return;
  }
  if (current.value === spec.targetValue) {
    if (saved.value !== 'none' && saved.value !== 'invalid') {
      onStep?.(`Keeping saved ${spec.label}`, `already ${spec.targetValue} (will restore ${saved.value} on Undo)`);
    } else {
      onStep?.(`Leaving ${spec.label} as it is`, `already ${spec.targetValue} with no saved value`);
    }
    return;
  }
  if (saved.value !== current.value) {
    const wrote = await writeAndVerifySaved(shell, spec.backupKey, current.value, spec.allowed);
    if (!wrote.ok) {
      onStep?.(`Leaving ${spec.label} as it is`, `skipped (${wrote.reason})`);
      return;
    }
  }
  const applied = await applySetting(shell, spec, spec.targetValue);
  if (!applied.ok) {
    // If Fire OS refused the write and the setting stayed at its original value, remove any backup key we just created.
    const again = readSetting(shell, spec);
    const after = await (applied.unread ? readBack(again) : again);
    if (applied.unread && !(after.ok && after.value === current.value)) throw new Unconfirmed(applied.reason, false);
    if (after.ok && after.value === current.value && saved.value === 'none') {
      await removeSavedCopy(shell, spec.backupKey, spec.allowed);
    }
    onStep?.(`Leaving ${spec.label} as it is`, `not confirmed (${applied.reason})`);
    return;
  }
  onStep?.(`Configuring ${spec.label}`, spec.formatApplied(current.value));
}

async function restoreSetting<T extends string>(
  shell: PanelShell,
  spec: SettingSpec<T>,
  onStep?: (step: string, detail?: string) => void,
  restored?: string[],
  at: RestoreAt = {},
): Promise<UsbUndoLeft | undefined> {
  const saved = await readSaved(shell, spec.backupKey, spec.allowed);
  if (!saved.ok) {
    onStep?.(`Could not check ${spec.label}`, saved.reason);
    return { what: spec.what, why: 'unconfirmed' };
  }
  if (saved.value !== 'none' && saved.value !== 'invalid') at.got = 'saved';
  const current = await readSetting(shell, spec);
  if (saved.value === 'none' || saved.value === 'invalid') {
    if (!current.ok) {
      if (current.kind === 'error') {
        onStep?.(`Could not check ${spec.label}`, current.reason);
        return { what: spec.what, why: 'unconfirmed' };
      }
      onStep?.(`Leaving ${spec.label} as it is`, current.reason);
      return { what: spec.what, why: 'unknown' };
    }
    if (current.value === spec.targetValue) {
      const reason = saved.value === 'invalid'
        ? 'saved value was not recognized'
        : `currently ${spec.targetValue} with no saved previous value`;
      onStep?.(`Leaving ${spec.label} as it is`, reason);
      return { what: spec.what, why: 'unknown' };
    }
    return undefined;
  }
  if (!current.ok) {
    onStep?.(`Could not confirm restoring ${spec.label}`, `${current.reason}; kept saved value`);
    return { what: spec.what, why: 'unconfirmed' };
  }
  if (current.value !== spec.targetValue || saved.value === spec.targetValue) {
    at.got = 'settled';
    const cleaned = await removeSavedCopy(shell, spec.backupKey, spec.allowed);
    onStep?.(
      `Keeping current ${spec.label}`,
      cleaned
        ? `already ${current.value} (removed saved value)`
        : `already ${current.value} (saved key could not be removed)`,
    );
    return undefined;
  }
  const applied = await applySetting(shell, spec, saved.value);
  if (!applied.ok) {
    onStep?.(`Could not confirm restoring ${spec.label}`, `${applied.reason}; kept saved value`);
    return { what: spec.what, why: 'unconfirmed' };
  }
  restored?.push(spec.what);
  at.got = 'restored';
  const cleaned = await removeSavedCopy(shell, spec.backupKey, spec.allowed);
  onStep?.(
    `Restoring ${spec.label}`,
    cleaned ? spec.formatRestored(saved.value) : `${spec.formatRestored(saved.value)} (saved key could not be removed)`,
  );
  return undefined;
}

/**
 * Reads a package's enabled/disabled/absent state via exact-line `pm list packages -e` / `-d`.
 * Never relies on substring matching.
 */
export async function readPackageState(shell: PanelShell, pkg: string): Promise<ReadResult<PackageState>> {
  const enabled = await shell.run(`pm list packages -e ${pkg}`);
  if (enabled.code !== 0) return { ok: false, kind: 'error', reason: firstLine(enabled.out) || `exit ${enabled.code}` };
  if (hasPackageLine(enabled.out, pkg)) return { ok: true, value: 'enabled' };
  const disabled = await shell.run(`pm list packages -d ${pkg}`);
  if (disabled.code !== 0) return { ok: false, kind: 'error', reason: firstLine(disabled.out) || `exit ${disabled.code}` };
  if (hasPackageLine(disabled.out, pkg)) return { ok: true, value: 'disabled' };
  return { ok: true, value: 'absent' };
}

interface PackageSpec {
  what: 'firelauncher' | 'kso';
  pkg: string;
  label: string;
  backupKey: string;
}

const FIRE_LAUNCHER_SPEC: PackageSpec = {
  what: 'firelauncher',
  pkg: FIRE_LAUNCHER_PKG,
  label: 'Amazon Fire Launcher',
  backupKey: PREV_FIRE_LAUNCHER_KEY,
};

const FIRE_KSO_SPEC: PackageSpec = {
  what: 'kso',
  pkg: FIRE_KSO_PKG,
  label: 'Kindle Special Offers',
  backupKey: PREV_KSO_KEY,
};

/**
 * Attempts to reversibly disable a Fire OS system package (`com.amazon.firelauncher` or `com.amazon.kindle.kso`).
 * Saves `enabled` and verifies read-back BEFORE issuing `pm disable-user --user 0`.
 * On Fire OS 7.3.2.2+ and 8.3.1.9+ where Amazon protects the package, detects the refusal cleanly,
 * removes the tentative backup key and logs honestly. Throws when a read times out, and [Unconfirmed] when the package
 * went off and that couldn't be read back.
 */
async function saveAndDisablePackage(
  shell: PanelShell,
  spec: PackageSpec,
  onStep?: (step: string, detail?: string) => void,
): Promise<'disabled' | 'protected' | 'skipped'> {
  const saved = await readSaved(shell, spec.backupKey, PACKAGE_BACKUP_VALUES);
  if (!saved.ok) {
    onStep?.(`Leaving ${spec.label} as it is`, `skipped (${saved.reason})`);
    return 'skipped';
  }
  const state = await readPackageState(shell, spec.pkg);
  if (!state.ok) {
    onStep?.(`Leaving ${spec.label} as it is`, `skipped (${state.reason})`);
    return 'skipped';
  }
  if (state.value === 'absent') return 'skipped';
  if (state.value === 'disabled') {
    if (saved.value === 'enabled') {
      onStep?.(`Keeping saved ${spec.label}`, `${spec.pkg} already disabled (will re-enable on Undo)`);
    } else {
      onStep?.(`Leaving ${spec.label} as it is`, `${spec.pkg} already disabled with no saved record`);
    }
    return 'disabled';
  }
  const wrote = await writeAndVerifySaved(shell, spec.backupKey, 'enabled', PACKAGE_BACKUP_VALUES);
  if (!wrote.ok) {
    onStep?.(`Leaving ${spec.label} as it is`, `skipped (${wrote.reason})`);
    return 'skipped';
  }
  const res = await change(shell.run(`pm disable-user --user 0 ${spec.pkg}`));
  const took = res.code === 0 && !isProtectedPackageError(res.out);
  const now = readPackageState(shell, spec.pkg);
  const after = await (took ? readBack(now) : now);
  if (took && !after.ok) throw new Unconfirmed(after.reason, false);
  if (after.ok && after.value === 'disabled') {
    onStep?.(`Disabling ${spec.label}`, `${spec.pkg} disabled (saved state, re-enabled on Undo)`);
    return 'disabled';
  }
  // Package stayed enabled (or state unreadable): remove our tentative backup key when confirmed still enabled.
  if (after.ok && after.value === 'enabled') {
    await removeSavedCopy(shell, spec.backupKey, PACKAGE_BACKUP_VALUES);
  }
  if (isProtectedPackageError(res.out)) {
    onStep?.(
      `Leaving ${spec.label} enabled`,
      `${spec.pkg} is protected on this Fire OS build (7.3.2.2+ / 8.3.x); continuing without disabling it`,
    );
    return 'protected';
  }
  const reason = firstLine(res.out) || (after.ok ? `still ${after.value}` : after.reason);
  onStep?.(`Leaving ${spec.label} enabled`, `not disabled (${reason})`);
  return 'skipped';
}

/**
 * Re-enables a package previously disabled by Kiln, verifying it reads back as enabled before deleting
 * the backup key. Never throws.
 */
async function restorePackage(
  shell: PanelShell,
  spec: PackageSpec,
  onStep?: (step: string, detail?: string) => void,
  restored?: string[],
  at: RestoreAt = {},
): Promise<UsbUndoLeft | undefined> {
  const saved = await readSaved(shell, spec.backupKey, PACKAGE_BACKUP_VALUES);
  if (!saved.ok) {
    onStep?.(`Could not check ${spec.label}`, saved.reason);
    return { what: spec.what, why: 'unconfirmed' };
  }
  if (saved.value === 'enabled') at.got = 'saved';
  const state = await readPackageState(shell, spec.pkg);
  if (saved.value === 'none' || saved.value === 'invalid') {
    if (!state.ok) {
      onStep?.(`Could not check ${spec.label}`, state.reason);
      return { what: spec.what, why: 'unconfirmed' };
    }
    if (state.value === 'disabled') {
      onStep?.(
        `Leaving ${spec.label} as it is`,
        saved.value === 'invalid' ? 'saved record was not recognized' : `${spec.pkg} is disabled with no saved record`,
      );
      return { what: spec.what, why: 'unknown' };
    }
    return undefined;
  }
  if (!state.ok) {
    onStep?.(`Could not confirm restoring ${spec.label}`, `${state.reason}; kept saved value`);
    return { what: spec.what, why: 'unconfirmed' };
  }
  if (state.value === 'absent') {
    at.got = 'settled';
    const cleaned = await removeSavedCopy(shell, spec.backupKey, PACKAGE_BACKUP_VALUES);
    onStep?.(
      `Leaving ${spec.label} as it is`,
      cleaned ? `${spec.pkg} is not installed (removed saved record)` : `${spec.pkg} is not installed (saved key could not be removed)`,
    );
    return undefined;
  }
  if (state.value === 'enabled') {
    at.got = 'settled';
    const cleaned = await removeSavedCopy(shell, spec.backupKey, PACKAGE_BACKUP_VALUES);
    onStep?.(
      `Keeping current ${spec.label}`,
      cleaned ? `${spec.pkg} already enabled (removed saved record)` : `${spec.pkg} already enabled (saved key could not be removed)`,
    );
    return undefined;
  }
  const enabled = await shell.run(`pm enable ${spec.pkg}`);
  const after = await readPackageState(shell, spec.pkg);
  if (enabled.code !== 0 || !after.ok || after.value !== 'enabled') {
    const reason = firstLine(enabled.out) || (after.ok ? `read back as ${after.value}` : after.reason);
    onStep?.(`Could not confirm restoring ${spec.label}`, `${reason}; kept saved record`);
    return { what: spec.what, why: 'unconfirmed' };
  }
  restored?.push(spec.what);
  at.got = 'restored';
  const cleaned = await removeSavedCopy(shell, spec.backupKey, PACKAGE_BACKUP_VALUES);
  onStep?.(
    `Restoring ${spec.label}`,
    cleaned ? `${spec.pkg} enabled` : `${spec.pkg} enabled (saved key could not be removed)`,
  );
  return undefined;
}

/** Glassworks packages, which do not count as a user's replacement launcher. */
const GLASSWORKS_PKGS = new Set([
  'dev.glassworks.generic_android',
  'dev.glassworks.generic_android.legacy',
  'dev.glassworks.play',
]);

/**
 * Checks whether at least one enabled, non-Glassworks, non-FallbackHome HOME activity exists on the tablet.
 * Used as a fallback safety check before Undo uninstalls Glassworks when `com.amazon.firelauncher` is not enabled.
 */
export function hasOtherEnabledHome(shell: PanelShell): Promise<'yes' | 'no' | 'error'> {
  return otherEnabledHome(shell, GLASSWORKS_PKGS);
}

/**
 * Safety gate run BEFORE `undoGeneric` removes Glassworks:
 * Requires EITHER `com.amazon.firelauncher` confirmed enabled (re-enabling it first when Kiln saved
 * `enabled`) OR another enabled non-Glassworks, non-FallbackHome launcher confirmed via
 * `cmd package query-activities`. Throws before `pm uninstall` if neither holds so Undo can never
 * remove the tablet's last home screen.
 */
async function ensureFireLauncherBeforeUninstall(
  shell: PanelShell,
  onStep?: (step: string, detail?: string) => void,
  restored?: string[],
): Promise<UsbUndoLeft | undefined> {
  const saved = await readSaved(shell, FIRE_LAUNCHER_SPEC.backupKey, PACKAGE_BACKUP_VALUES);
  const state = await readPackageState(shell, FIRE_LAUNCHER_SPEC.pkg);

  if (saved.ok && saved.value === 'enabled') {
    if (state.ok && state.value === 'enabled') {
      const cleaned = await removeSavedCopy(shell, FIRE_LAUNCHER_SPEC.backupKey, PACKAGE_BACKUP_VALUES);
      onStep?.(
        `Keeping current ${FIRE_LAUNCHER_SPEC.label}`,
        cleaned ? `${FIRE_LAUNCHER_PKG} already enabled (removed saved record)` : `${FIRE_LAUNCHER_PKG} already enabled (saved key could not be removed)`,
      );
      return undefined;
    }
    if (state.ok && state.value === 'disabled') {
      const enabled = await shell.run(`pm enable ${FIRE_LAUNCHER_PKG}`);
      const after = await readPackageState(shell, FIRE_LAUNCHER_PKG);
      // without an exit code (-1) the read-back alone says it
      if (enabled.code <= 0 && after.ok && after.value === 'enabled') {
        restored?.push(FIRE_LAUNCHER_SPEC.what);
        const cleaned = await removeSavedCopy(shell, FIRE_LAUNCHER_SPEC.backupKey, PACKAGE_BACKUP_VALUES);
        onStep?.(
          `Restoring ${FIRE_LAUNCHER_SPEC.label}`,
          cleaned ? `${FIRE_LAUNCHER_PKG} enabled` : `${FIRE_LAUNCHER_PKG} enabled (saved key could not be removed)`,
        );
        return undefined;
      }
      const other = await hasOtherEnabledHome(shell);
      if (other === 'yes') {
        onStep?.(`Could not confirm restoring ${FIRE_LAUNCHER_SPEC.label}`, 'another enabled launcher is present; kept saved record');
        return { what: FIRE_LAUNCHER_SPEC.what, why: 'unconfirmed' };
      }
      throw new Error(
        `Could not confirm that ${FIRE_LAUNCHER_PKG} is enabled again, and no other home app was found. `
        + 'Keeping Glassworks installed so the Fire tablet is not left without a home screen. Reconnect and retry Undo.',
      );
    }
    // Saved 'enabled' but Fire Launcher is absent or unreadable: only proceed if another real launcher is enabled.
    const other = await hasOtherEnabledHome(shell);
    if (other === 'yes') {
      if (state.ok && state.value === 'absent') {
        await removeSavedCopy(shell, FIRE_LAUNCHER_SPEC.backupKey, PACKAGE_BACKUP_VALUES);
        onStep?.(`Leaving ${FIRE_LAUNCHER_SPEC.label} as it is`, `${FIRE_LAUNCHER_PKG} is not installed, but another launcher is enabled`);
        return undefined;
      }
      onStep?.(`Could not confirm restoring ${FIRE_LAUNCHER_SPEC.label}`, 'another enabled launcher is present; kept saved record');
      return { what: FIRE_LAUNCHER_SPEC.what, why: 'unconfirmed' };
    }
    throw new Error(
      `Could not confirm that ${FIRE_LAUNCHER_PKG} is enabled (and no other home app was found). `
      + 'Keeping Glassworks installed so the Fire tablet is not left without a home screen. Reconnect and retry Undo.',
    );
  }

  // No saved 'enabled' record from Kiln (none, invalid, or backup key unreadable).
  if (state.ok && state.value === 'enabled') return undefined;

  const other = await hasOtherEnabledHome(shell);
  if (other === 'yes') {
    if (!saved.ok || !state.ok) return { what: FIRE_LAUNCHER_SPEC.what, why: 'unconfirmed' };
    if (state.value === 'disabled') return { what: FIRE_LAUNCHER_SPEC.what, why: 'unknown' };
    return undefined;
  }

  const why = !state.ok
    ? `could not check ${FIRE_LAUNCHER_PKG} (${state.reason})`
    : `${FIRE_LAUNCHER_PKG} is ${state.value}`;
  throw new Error(
    `Cannot safely uninstall Glassworks because ${why} and no other enabled home app was found. `
    + `Re-enable ${FIRE_LAUNCHER_PKG} first (adb shell pm enable ${FIRE_LAUNCHER_PKG}) so the Fire tablet is not left without a home screen.`,
  );
}

/** How to turn on USB debugging on an Amazon Fire Tablet (Fire OS 7 & Fire OS 8). */
export const FIRE_DEBUG_STEPS: UsbDebugSteps = {
  unlock: {
    path: ['Settings', 'Device Options', 'About Fire Tablet'],
    tap: 'Serial Number',
    note: 'Tap Serial Number seven times until Developer Options appears under Device Options.',
  },
  debugging: [
    {
      path: ['Settings', 'Device Options', 'Developer Options', 'USB debugging'],
      when: 'Fire OS 7 and Fire OS 8',
      note: 'Turn on Developer Options first, then Enable ADB / USB debugging. On Windows, Chrome/Edge WebUSB needs WinUSB bound to Amazon VID 0x1949 (e.g. via Zadig).',
    },
  ],
  sources: [AMAZON_ADB_DOCS],
};

/** Identifies a Fire HD 8 / Fire HD 10 model from USB product name or `ro.product.model`. */
export function identifyFireTablet(d?: { productName?: string; model?: string }): UsbIdentified {
  const raw = (d?.model ?? d?.productName ?? '').trim();
  const known = FIRE_MODEL_MAP.get(raw);
  return {
    brand: { id: 'amazon', name: 'Amazon Fire' },
    model: { name: known?.name ?? (raw || 'Amazon Fire Tablet'), frame: 'amazon-fire-tablet' },
    steps: FIRE_DEBUG_STEPS,
    tested: Boolean(known),
    pick: false,
  };
}

/** Read-only install plan: refuses non-Amazon devices before writing anything, and preserves Fire HD 8 / HD 10 identity. */
export async function planFireTablet(shell: PanelShell, apk: Uint8Array): Promise<UsbPlan> {
  const plan = await planInstall(shell, apk);
  if (plan.device.manufacturer.trim().toLowerCase() !== 'amazon') {
    const label = [plan.device.manufacturer.trim(), plan.device.model.trim()].filter(Boolean).join(' ') || 'this device';
    throw new Refused(`This looks like ${label}, not an Amazon Fire tablet. Use Generic Android (/android) instead.`, { code: 'otherPage', args: { name: 'Amazon Fire Tablet', page: 'Android' } });
  }
  return { ...plan, identified: identifyFireTablet({ model: plan.device.model }) };
}

/**
 * Applies reversible post-install Fire OS tweaks (screensaver, stay-awake on power/dock only when
 * Device Admin was granted, lockscreen ad flag, and KSO package disable where unprotected).
 * Each item is independent and never throws. Once a read has timed out, the rest is left as it is.
 */
async function applyFireOsTweaks(
  shell: PanelShell,
  opts: { allowStayAwake: boolean; onStep?: (step: string, detail?: string) => void },
): Promise<void> {
  let late = false;
  const stopped = () => late;
  const failed = (label: string, e: unknown) => {
    late = stoppedAnswering(e);
    opts.onStep?.(...changeStopped(label, e));
  };
  const apply = async <T extends string>(spec: SettingSpec<T>) => {
    if (late) { opts.onStep?.(`Leaving ${spec.label} as it is`, 'skipped (the tablet stopped answering)'); return; }
    try {
      await saveAndApplySetting(shell, spec, opts.onStep);
    } catch (e) { failed(spec.label, e); }
  };
  await apply(SCREENSAVER_SPEC);
  if (opts.allowStayAwake || stopped()) {
    await apply(STAY_AWAKE_SPEC);
  } else {
    const at: RestoreAt = {};
    try {
      const saved = await readSaved(shell, STAY_AWAKE_SPEC.backupKey, STAY_AWAKE_SPEC.allowed);
      if (saved.ok && saved.value !== 'none' && saved.value !== 'invalid') {
        await restoreSetting(shell, STAY_AWAKE_SPEC, opts.onStep, undefined, at);
      } else {
        opts.onStep?.(`Leaving ${STAY_AWAKE_SPEC.label} as it is`, 'skipped (Device Admin was not granted; Android screen timeout stays active)');
      }
    } catch (e) {
      if (at.got === 'restored') { // it is back as it was: only removing the saved copy got no answer
        late = stoppedAnswering(e);
        opts.onStep?.(...restoreStopped(STAY_AWAKE_SPEC.label, at, e).line);
      } else failed(STAY_AWAKE_SPEC.label, e);
    }
  }
  await apply(LOCKSCREEN_AD_SPEC);
  if (late) { opts.onStep?.(`Leaving ${FIRE_KSO_SPEC.label} as it is`, 'skipped (the tablet stopped answering)'); return; }
  try {
    await saveAndDisablePackage(shell, FIRE_KSO_SPEC, opts.onStep);
  } catch (e) { failed(FIRE_KSO_SPEC.label, e); }
}

/**
 * Restores all post-install Fire OS tweaks during Undo (KSO package + screensaver + stay-awake +
 * lockscreen ads flag). Never throws; returns any settings left untouched so Kiln can report them. Once a read has timed
 * out, nothing more is sent: what is left counts as unconfirmed, and its saved value stays for another Undo.
 */
async function restoreFireOsTweaks(shell: PanelShell, onStep?: (step: string, detail?: string) => void, restored?: string[]): Promise<UsbUndoLeft[]> {
  const left: UsbUndoLeft[] = [];
  let late = false;
  const restore = async ({ what, label }: Pick<PackageSpec | SettingSpec<string>, 'what' | 'label'>, run: (at: RestoreAt) => Promise<UsbUndoLeft | undefined>) => {
    if (late) {
      onStep?.(`Could not check ${label}`, 'the tablet stopped answering');
      left.push({ what, why: 'unconfirmed' });
      return;
    }
    const at: RestoreAt = {};
    try {
      const res = await run(at);
      if (res) left.push(res);
    } catch (e) {
      late = stoppedAnswering(e);
      const stopped = restoreStopped(label, at, e);
      onStep?.(...stopped.line);
      if (stopped.left) left.push({ what, why: 'unconfirmed' });
    }
  };
  await restore(FIRE_KSO_SPEC, (at) => restorePackage(shell, FIRE_KSO_SPEC, onStep, restored, at));
  await restore(LOCKSCREEN_AD_SPEC, (at) => restoreSetting(shell, LOCKSCREEN_AD_SPEC, onStep, restored, at));
  await restore(STAY_AWAKE_SPEC, (at) => restoreSetting(shell, STAY_AWAKE_SPEC, onStep, restored, at));
  await restore(SCREENSAVER_SPEC, (at) => restoreSetting(shell, SCREENSAVER_SPEC, onStep, restored, at));
  return left;
}

/** How long Glassworks may take to come to the front, in looks a second apart, and for how many of them it has to stay there. */
const FRONT_LOOKS = 20, FRONT_STAYS = 4;

/**
 * Whether the app, started before, is on the screen and stays there: the same activity record in several looks, so an app
 * that crashes, or that Android starts again and again, doesn't count. `am start` can't say: it exits 0 when the app
 * couldn't start, and with -W it answers at once for an app in front, or waits without an end for one that isn't.
 */
async function staysInFront(shell: PanelShell, pkg: string, sleep: (ms: number) => Promise<void>): Promise<'yes' | 'never' | 'left'> {
  let record: string | undefined, seen = 0, ever = false;
  for (let i = 0; i < FRONT_LOOKS; i++) {
    if (i) await sleep(1000);
    const res = await shell.run('dumpsys activity activities');
    // Android 9 to 11 say mResumedActivity or ResumedActivity, later ones topResumedActivity
    const line = res.out.split(/\r?\n/).find((l) => /\b(?:mR|topR|R)esumedActivity\s*[:=]/.test(l) && l.includes(` ${pkg}/`));
    const now = line && /ActivityRecord\{(\w+)/.exec(line)?.[1];
    seen = now === undefined ? 0 : now === record ? seen + 1 : 1;
    record = now;
    ever ||= now !== undefined;
    if (seen >= FRONT_STAYS) return 'yes';
  }
  return ever ? 'left' : 'never';
}

/**
 * Before Amazon's launcher goes off: Glassworks is turned on, Android has it as a home app, and it is on the screen and
 * stays there. Read anew here. Throws otherwise.
 */
async function opensAsHome(shell: PanelShell, app: { package: string }, sleep: (ms: number) => Promise<void>): Promise<void> {
  const left = 'so it left Amazon\'s home screen on';
  let missing: string | undefined, front: 'yes' | 'never' | 'left' = 'never';
  try {
    const on = await shell.run(`pm list packages -e --user 0 ${app.package}`);
    if (on.code !== 0 || !hasPackageLine(on.out, app.package)) missing = 'it isn\'t turned on';
    else {
      const home = await shell.run(`cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME -p ${app.package}`);
      if (home.code !== 0 || !answerLines(home.out).at(-1)?.startsWith(`${app.package}/`)) missing = 'Android doesn\'t have it as a home app';
      else front = await staysInFront(shell, app.package, sleep);
    }
  } catch (e) {
    if (e instanceof ReadTimeout) throw e;
    throw new Error(`Check the cable, then try again. Glassworks is installed, but Kiln couldn't tell whether it opens (${e instanceof Error ? e.message : String(e)}), ${left}.`, { cause: e });
  }
  if (missing) throw new Error(`Restart the tablet, then try again. Glassworks is installed, but Kiln couldn't confirm that it opens (${missing}), ${left}.`);
  if (front !== 'yes') throw new Error(`Turn the tablet's screen on, then try again. Glassworks is installed, but it didn't ${front === 'left' ? 'stay in the front' : 'come to the front'}, ${left}.`);
}

/**
 * Installs Glassworks for generic Android on an Amazon Fire Tablet over WebUSB ADB:
 * 1. Runs `installGeneric` (reads ABI dynamically, installs matching APK, grants permissions, starts app).
 * 2. Immediately before `setHome`, attempts to reversibly disable `com.amazon.firelauncher` ONLY if
 *    Glassworks is not already the resolved HOME activity (succeeds on pre-7.3.2.2 / pre-8.3.1.9;
 *    gracefully skipped when Fire OS protects the launcher).
 * 3. Applies reversible Fire OS tweaks (screensaver, stay-awake on power/dock, lockscreen ad flag, KSO).
 */
export async function installFireTablet(p: PanelShell, o: UsbInstallOptions): Promise<UsbInstalled> {
  const shell = limitReads(p);
  // Refuse non-Amazon devices before generic install writes anything.
  await planFireTablet(shell, o.apk);
  const installed = await installGeneric(shell, {
    ...o,
    onSetHomeFailed: async ({ plan }) => {
      await opensAsHome(mustAnswer(shell), plan.app, o.sleep ?? ((ms) => new Promise((r) => { setTimeout(r, ms); })));
      try {
        const outcome = await saveAndDisablePackage(mustAnswer(shell), FIRE_LAUNCHER_SPEC, o.onStep);
        return outcome === 'disabled' ? { retry: 'Amazon\'s home screen is off' } : 'skip-chooser';
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        if (e instanceof Unconfirmed) throw new Error(`Check the cable, then run this again. Glassworks is installed. Kiln ${e.sent ? 'turned Amazon\'s home screen off, but the tablet didn\'t confirm it' : 'couldn\'t tell whether Amazon\'s home screen went off'} (${msg}).`, { cause: e });
        // its state is unknown: stop, and the same install again reads it anew
        throw e instanceof ReadTimeout ? e : new Error(`Check the cable, then try again. Glassworks is installed, but the tablet stopped answering (${msg}).`, { cause: e });
      }
    },
  });
  const adminGranted = installed.grants.some((g) => g.what === 'device-admin' && g.result === 'granted');
  await applyFireOsTweaks(mustAnswer(shell), { allowStayAwake: adminGranted, onStep: o.onStep });
  return {
    ...installed,
    plan: { ...installed.plan, identified: identifyFireTablet({ model: installed.plan.device.model }) },
  };
}

/**
 * 1-click Undo back to stock Fire OS:
 * 1. Confirms `com.amazon.firelauncher` (or another enabled launcher) is active BEFORE uninstalling Glassworks.
 * 2. Drops Device Admin and uninstalls Glassworks (`undoGeneric`).
 * 3. Restores `com.amazon.kindle.kso`, `LOCKSCREEN_AD_ENABLED`, `stay_on_while_plugged_in`, and
 *    `screensaver_enabled`, reporting any unknown or unconfirmed items cleanly on the Done screen.
 */
export async function undoFireTablet(
  p: PanelShell,
  o?: { onStep?: (step: string, detail?: string) => void; sleep?: (ms: number) => Promise<void> },
): Promise<UsbUndoResult> {
  const shell = limitReads(p);
  const restored: string[] = [];
  const preLeft = await ensureFireLauncherBeforeUninstall(shell, o?.onStep, restored).catch((e: unknown) => { throw whereUndoStopped(e, 'unknown'); });
  const result = await undoGeneric(shell, { ...o, allowDisabledVendorLauncher: true, moreToRestore: true });
  const postLeft = await restoreFireOsTweaks(mustAnswer(shell), o?.onStep, restored);
  const allLeft = [...(result.left ?? []), ...(preLeft ? [preLeft] : []), ...postLeft];
  return { ...result, ...(restored.length > 0 ? { restored } : {}), ...(allLeft.length > 0 ? { left: allLeft } : {}) };
}

/** Outside community research this frame stands on (matches frames/amazon-fire-tablet/design/frame.json `credits`). */
export const credits: StepCredits = {
  install: ['fire-toolbox', 'fire-tools'],
};
