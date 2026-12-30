// Apolosign Digital Calendar installer recipe: thin wrapper around @glassworks/generic-android-installer
// for the 15.6", 21.5", and 27" RK3576 wall calendars (Android 15-16, no root, no camera).
import type { PanelShell } from '@glassworks/adb';
import { Unconfirmed, answer, answerLines, firstLine, installGeneric, isInstalled, limitReads, planInstall, readBack, stoppedAnswering, undoGeneric } from '@glassworks/generic-android-installer';
import type { UsbDebugSteps, UsbIdentified, UsbInstallOptions, UsbInstalled, UsbPlan, UsbUndoLeft, UsbUndoResult } from '@glassworks/kiln-core';

const ANDROID_DOCS = {
  title: 'Android Developers: Configure on-device developer options',
  href: 'https://developer.android.com/studio/debug/dev-options',
};

/** Apolosign's vendor screensaver app, which draws a full-screen clock/agenda overlay over Android dreams. */
export const VENDOR_SCREENSAVER_PKG = 'com.elclcd.screensaver';
export const PREV_SCREENSAVER_KEY = 'glassworks_prev_screensaver_enabled';
export const PREV_OVERLAY_KEY = 'glassworks_prev_screensaver_overlay';

const SCREENSAVER_VALUES = ['0', '1', 'unset'] as const;
export type ScreensaverValue = (typeof SCREENSAVER_VALUES)[number];

/** Exact `AppOpsManager.MODE_NAMES` accepted by `appops set` (AOSP Android 15/16). */
const OVERLAY_MODES = ['allow', 'ignore', 'deny', 'default', 'foreground'] as const;
export type OverlayMode = (typeof OVERLAY_MODES)[number];

type ReadResult<T> = { ok: true; value: T } | { ok: false; kind: 'error' | 'unknown'; reason: string };
type SavedRead<T> = { ok: true; value: T | 'none' | 'invalid' } | { ok: false; reason: string };

/**
 * Parses `settings get secure screensaver_enabled` output.
 * Android's `SettingsService` prints `null` when a setting has never been set or was deleted.
 */
function parseScreensaverSetting(out: string): ScreensaverValue | undefined {
  const v = answer(out);
  if (v === '0' || v === '1') return v;
  if (v === 'null') return 'unset';
  return undefined;
}

/**
 * Parses `appops get <pkg> SYSTEM_ALERT_WINDOW` output from AOSP Android 15/16's `AppOpsService`.
 * Accepts only package-mode states that `appops set <pkg> SYSTEM_ALERT_WINDOW <mode>` can restore
 * exactly:
 * - `"No operations."` followed by `"Default mode: <mode>"` (AOSP 15/16 always prints both lines
 *   for a named operation; bare `"No operations."` is rejected).
 * - A single `"SYSTEM_ALERT_WINDOW: <mode>"` line, optionally followed by access/reject metadata
 *   such as `; time=... ago`, `; rejectTime=... ago`, `; duration=...`, or ` (running)`.
 * Rejects any `"Uid mode:"` output (UID mode overrides package mode and is shared across a UID),
 * out-of-range `"mode=<n>"` values, errors, or unexpected extra lines.
 */
export function parseOverlayMode(out: string): OverlayMode | undefined {
  const lines = answerLines(out);
  if (lines.length === 0 || lines.length > 2) return undefined;
  const first = lines.at(0);
  if (first === undefined) return undefined;
  if (first === 'No operations.') {
    if (lines.length !== 2) return undefined;
    const second = lines.at(1);
    if (second === undefined) return undefined;
    const def = /^Default mode:\s*(allow|ignore|deny|default|foreground)$/.exec(second)?.at(1);
    return def !== undefined ? (def as OverlayMode) : undefined;
  }
  if (lines.length !== 1) return undefined;
  const m = /^SYSTEM_ALERT_WINDOW:\s*(allow|ignore|deny|default|foreground)(?:$|;\s*[a-zA-Z]+=|\s+\(running\)$)/.exec(first)?.at(1);
  return m !== undefined ? (m as OverlayMode) : undefined;
}

function isAllowed<T extends string>(value: string, allowed: readonly T[]): value is T {
  return (allowed as readonly string[]).includes(value);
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

async function readScreensaver(shell: PanelShell): Promise<ReadResult<ScreensaverValue>> {
  const res = await shell.run('settings get secure screensaver_enabled');
  if (res.code !== 0) return { ok: false, kind: 'error', reason: firstLine(res.out) || `exit ${res.code}` };
  const parsed = parseScreensaverSetting(res.out);
  if (parsed === undefined) return { ok: false, kind: 'unknown', reason: `unrecognized value (${firstLine(res.out) || 'empty'})` };
  return { ok: true, value: parsed };
}

/** `unread`: the change went through, and reading it back failed. */
type Applied = { ok: true } | { ok: false; reason: string; unread?: true };

async function applyScreensaver(shell: PanelShell, value: ScreensaverValue): Promise<Applied> {
  const cmd = value === 'unset'
    ? 'settings delete secure screensaver_enabled'
    : `settings put secure screensaver_enabled ${value}`;
  const res = await shell.run(cmd);
  if (res.code !== 0) return { ok: false, reason: firstLine(res.out) || `exit ${res.code}` };
  const check = await readBack(readScreensaver(shell));
  if (!check.ok) return { ok: false, reason: `could not read back (${check.reason})`, unread: true };
  if (check.value !== value) return { ok: false, reason: `read back as ${check.value}` };
  return { ok: true };
}

async function readOverlay(shell: PanelShell): Promise<ReadResult<OverlayMode>> {
  const res = await shell.run(`appops get ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW`);
  if (res.code !== 0) return { ok: false, kind: 'error', reason: firstLine(res.out) || `exit ${res.code}` };
  const parsed = parseOverlayMode(res.out);
  if (parsed === undefined) return { ok: false, kind: 'unknown', reason: `unrecognized appops output (${firstLine(res.out) || 'empty'})` };
  return { ok: true, value: parsed };
}

async function applyOverlay(shell: PanelShell, mode: OverlayMode): Promise<Applied> {
  if (!isAllowed(mode, OVERLAY_MODES)) return { ok: false, reason: 'unexpected mode' };
  const res = await shell.run(`appops set ${VENDOR_SCREENSAVER_PKG} SYSTEM_ALERT_WINDOW ${mode}`);
  if (res.code !== 0) return { ok: false, reason: firstLine(res.out) || `exit ${res.code}` };
  const check = await readBack(readOverlay(shell));
  if (!check.ok) return { ok: false, reason: `could not read back (${check.reason})`, unread: true };
  if (check.value !== mode) return { ok: false, reason: `read back as ${check.value}` };
  return { ok: true };
}

async function hasVendorScreensaver(shell: PanelShell): Promise<'present' | 'absent' | { error: string }> {
  try {
    return (await isInstalled(shell, VENDOR_SCREENSAVER_PKG)) ? 'present' : 'absent';
  } catch (e) {
    return { error: e instanceof Error ? e.message : 'read failed' };
  }
}

interface SettingSpec<T extends string> {
  what: 'screensaver' | 'screensaver-overlay';
  label: string;
  backupKey: string;
  allowed: readonly T[];
  offValue: T;
  readCurrent: (shell: PanelShell) => Promise<ReadResult<T>>;
  applyValue: (shell: PanelShell, value: T) => Promise<Applied>;
  formatDisabled: (saved: T) => string;
  formatRestored: (value: T) => string;
}

const SCREENSAVER_SPEC: SettingSpec<ScreensaverValue> = {
  what: 'screensaver',
  label: 'system screensaver',
  backupKey: PREV_SCREENSAVER_KEY,
  allowed: SCREENSAVER_VALUES,
  offValue: '0',
  readCurrent: readScreensaver,
  applyValue: applyScreensaver,
  formatDisabled: (saved) => `screensaver_enabled=0 (saved ${saved}, restored on Undo)`,
  formatRestored: (v) => (v === 'unset' ? 'screensaver_enabled deleted (was unset)' : `screensaver_enabled=${v}`),
};

const OVERLAY_SPEC: SettingSpec<OverlayMode> = {
  what: 'screensaver-overlay',
  label: 'Apolosign screensaver overlay',
  backupKey: PREV_OVERLAY_KEY,
  allowed: OVERLAY_MODES,
  offValue: 'deny',
  readCurrent: readOverlay,
  applyValue: applyOverlay,
  formatDisabled: (saved) => `${VENDOR_SCREENSAVER_PKG} overlay denied (saved ${saved}, restored on Undo)`,
  formatRestored: (v) => `${VENDOR_SCREENSAVER_PKG} overlay=${v}`,
};

async function saveAndDisable<T extends string>(
  shell: PanelShell,
  spec: SettingSpec<T>,
  onStep?: (step: string, detail?: string) => void,
): Promise<void> {
  const saved = await readSaved(shell, spec.backupKey, spec.allowed);
  if (!saved.ok) {
    onStep?.(`Leaving ${spec.label} as it is`, `skipped (${saved.reason})`);
    return;
  }
  const current = await spec.readCurrent(shell);
  if (!current.ok) {
    onStep?.(`Leaving ${spec.label} as it is`, `skipped (${current.reason})`);
    return;
  }
  if (current.value === spec.offValue) {
    if (saved.value !== 'none' && saved.value !== 'invalid') {
      onStep?.(`Keeping saved ${spec.label}`, `already ${spec.offValue} (will restore ${saved.value} on Undo)`);
    } else {
      onStep?.(`Leaving ${spec.label} as it is`, `already ${spec.offValue} with no saved value`);
    }
    return;
  }
  // Current is not our "off": save it (overwriting any stale or leftover saved value) and read it back before changing.
  if (saved.value !== current.value) {
    const wrote = await writeAndVerifySaved(shell, spec.backupKey, current.value, spec.allowed);
    if (!wrote.ok) {
      onStep?.(`Leaving ${spec.label} as it is`, `skipped (${wrote.reason})`);
      return;
    }
  }
  const off = await spec.applyValue(shell, spec.offValue);
  if (!off.ok) {
    if (off.unread) throw new Unconfirmed(off.reason, false);
    onStep?.(`Leaving ${spec.label} as it is`, `not confirmed (${off.reason})`);
    return;
  }
  onStep?.(`Disabling ${spec.label}`, spec.formatDisabled(current.value));
}

async function removeSavedCopy<T extends string>(shell: PanelShell, spec: SettingSpec<T>): Promise<boolean> {
  const del = await shell.run(`settings delete secure ${spec.backupKey}`);
  if (del.code !== 0) return false;
  const afterDel = await readSaved(shell, spec.backupKey, spec.allowed);
  return afterDel.ok && afterDel.value === 'none';
}

async function restoreSetting<T extends string>(
  shell: PanelShell,
  spec: SettingSpec<T>,
  onStep?: (step: string, detail?: string) => void,
  restored?: string[],
): Promise<UsbUndoLeft | undefined> {
  const saved = await readSaved(shell, spec.backupKey, spec.allowed);
  if (!saved.ok) {
    onStep?.(`Could not confirm restoring ${spec.label}`, `${saved.reason}; kept saved value`);
    return { what: spec.what, why: 'unconfirmed' };
  }
  const current = await spec.readCurrent(shell);
  if (saved.value === 'none' || saved.value === 'invalid') {
    if (!current.ok) {
      if (current.kind === 'error') {
        onStep?.(`Could not check ${spec.label}`, current.reason);
        return { what: spec.what, why: 'unconfirmed' };
      }
      onStep?.(`Leaving ${spec.label} as it is`, current.reason);
      return { what: spec.what, why: 'unknown' };
    }
    if (current.value === spec.offValue) {
      const reason = saved.value === 'invalid'
        ? 'saved value was not recognized'
        : `currently ${spec.offValue} with no saved previous value`;
      onStep?.(`Leaving ${spec.label} as it is`, reason);
      return { what: spec.what, why: 'unknown' };
    }
    return undefined;
  }
  // Valid saved value: only write when current reads exactly our "off".
  if (!current.ok) {
    onStep?.(`Could not confirm restoring ${spec.label}`, `${current.reason}; kept saved value`);
    return { what: spec.what, why: 'unconfirmed' };
  }
  if (current.value !== spec.offValue) {
    const cleaned = await removeSavedCopy(shell, spec);
    onStep?.(
      `Keeping current ${spec.label}`,
      cleaned
        ? `already ${current.value} (removed saved value)`
        : `already ${current.value} (saved key could not be removed)`,
    );
    return undefined;
  }
  if (saved.value === spec.offValue) {
    const cleaned = await removeSavedCopy(shell, spec);
    onStep?.(
      `Keeping current ${spec.label}`,
      cleaned
        ? `already ${spec.offValue} (removed saved value)`
        : `already ${spec.offValue} (saved key could not be removed)`,
    );
    return undefined;
  }
  const applied = await spec.applyValue(shell, saved.value);
  if (!applied.ok) {
    onStep?.(`Could not confirm restoring ${spec.label}`, `${applied.reason}; kept saved value`);
    return { what: spec.what, why: 'unconfirmed' };
  }
  restored?.push(spec.what);
  const cleaned = await removeSavedCopy(shell, spec);
  onStep?.(
    `Restoring ${spec.label}`,
    cleaned ? spec.formatRestored(saved.value) : `${spec.formatRestored(saved.value)} (saved key could not be removed)`,
  );
  return undefined;
}

/** How to turn on USB debugging on an Apolosign Digital Calendar (Android 15-16). */
export const APOLOSIGN_STEPS: UsbDebugSteps = {
  unlock: {
    path: ['Settings', 'About tablet'],
    tap: 'Build number',
    note: 'Switch from Calendar Mode to Android Mode first if Settings is hidden.',
  },
  debugging: [
    {
      path: ['Settings', 'System', 'Developer options', 'USB debugging'],
      when: 'Android 15 and newer',
      note: 'Use a USB-A to USB-C data cable. If the calendar does not prompt to allow this computer, install from its own browser instead.',
    },
  ],
  sources: [ANDROID_DOCS],
};

/** Every unit on /apolosign-calendar is an Apolosign Digital Calendar; no brand picker needed. */
export function identifyApolosign(): UsbIdentified {
  return {
    brand: { id: 'apolosign', name: 'Apolosign' },
    model: { name: 'Apolosign Digital Calendar', frame: 'apolosign-calendar' },
    steps: APOLOSIGN_STEPS,
    tested: true,
    pick: false,
  };
}

/** Read-only install plan, preserving Apolosign Digital Calendar identity for Kiln's Done card. */
export async function planApolosign(shell: PanelShell, apk: Uint8Array): Promise<UsbPlan> {
  const plan = await planInstall(shell, apk);
  return { ...plan, identified: identifyApolosign() };
}

/**
 * Best-effort reversible suppression of Apolosign's screensaver overlay (com.elclcd.screensaver):
 * 1. Reads `screensaver_enabled`, saves its prior value (including `'unset'` when `null`) to
 *    `glassworks_prev_screensaver_enabled`, verifies read-back, and only then sets `screensaver_enabled=0`.
 * 2. If `com.elclcd.screensaver` is installed, reads its `SYSTEM_ALERT_WINDOW` package app-op mode, saves it
 *    to `glassworks_prev_screensaver_overlay`, verifies read-back, and only then sets it to `deny`.
 * Each setting is independent; an unrecognized answer or failed save leaves that setting untouched. Never throws.
 */
async function disableVendorScreensaver(shell: PanelShell, onStep?: (step: string, detail?: string) => void): Promise<void> {
  const failed = (label: string, e: unknown) => {
    const msg = e instanceof Error ? e.message : 'unexpected error';
    if (e instanceof Unconfirmed) onStep?.(`Changed ${label}, but the tablet didn't confirm it`, `${msg}; kept saved value for Undo`);
    else onStep?.(`Leaving ${label} as it is`, `skipped (${msg})`);
  };
  try {
    await saveAndDisable(shell, SCREENSAVER_SPEC, onStep);
  } catch (e) {
    failed(SCREENSAVER_SPEC.label, e);
    if (stoppedAnswering(e)) return; // it stopped answering: the overlay stays as it is too
  }
  try {
    const pkg = await hasVendorScreensaver(shell);
    if (pkg === 'present') {
      await saveAndDisable(shell, OVERLAY_SPEC, onStep);
    } else if (pkg !== 'absent') {
      onStep?.(`Leaving ${OVERLAY_SPEC.label} as it is`, `skipped (${pkg.error})`);
    }
  } catch (e) { failed(OVERLAY_SPEC.label, e); }
}

/**
 * Reverses `disableVendorScreensaver()` during Undo: writes a setting only when it currently reads
 * our "off" and a valid prior value is saved, confirms read-back, and then deletes its backup key.
 * A newer owner choice is kept (with the copy removed), and an unrecognized answer changes nothing.
 * Never throws; returns any settings left as they are so Kiln can tell the owner on the Done screen.
 */
async function restoreVendorScreensaver(shell: PanelShell, onStep?: (step: string, detail?: string) => void, restored?: string[]): Promise<UsbUndoLeft[]> {
  const left: UsbUndoLeft[] = [];
  const failed = ({ what, label }: typeof SCREENSAVER_SPEC | typeof OVERLAY_SPEC, e: unknown) => {
    // it is back as it was: only removing the saved copy got no answer
    if (restored?.includes(what)) { onStep?.(`Restoring ${label}`, 'done (saved key could not be removed)'); return; }
    const msg = e instanceof Error ? e.message : 'unexpected error';
    onStep?.(`Could not confirm restoring ${label}`, `${msg}; kept saved value`);
    left.push({ what, why: 'unconfirmed' });
  };
  try {
    const res = await restoreSetting(shell, SCREENSAVER_SPEC, onStep, restored);
    if (res) left.push(res);
  } catch (e) {
    failed(SCREENSAVER_SPEC, e);
    if (stoppedAnswering(e)) {
      // it stopped answering: nothing more is sent, and both saved values stay for another Undo
      left.push({ what: OVERLAY_SPEC.what, why: 'unconfirmed' });
      return left;
    }
  }
  try {
    const pkg = await hasVendorScreensaver(shell);
    if (pkg === 'present') {
      const res = await restoreSetting(shell, OVERLAY_SPEC, onStep, restored);
      if (res) left.push(res);
    } else if (pkg === 'absent') {
      const saved = await readSaved(shell, OVERLAY_SPEC.backupKey, OVERLAY_SPEC.allowed);
      if (saved.ok && saved.value !== 'none') {
        const cleaned = await removeSavedCopy(shell, OVERLAY_SPEC);
        onStep?.(
          `Leaving ${OVERLAY_SPEC.label} as it is`,
          cleaned
            ? `${VENDOR_SCREENSAVER_PKG} is not installed (removed saved value)`
            : `${VENDOR_SCREENSAVER_PKG} is not installed (saved key could not be removed)`,
        );
      }
    } else {
      onStep?.(`Could not confirm restoring ${OVERLAY_SPEC.label}`, `${pkg.error}; kept saved value`);
      left.push({ what: OVERLAY_SPEC.what, why: 'unconfirmed' });
    }
  } catch (e) { failed(OVERLAY_SPEC, e); }
  return left;
}

/**
 * Installs Glassworks for generic Android on an Apolosign Digital Calendar, omitting Camera from the
 * reported grants because the Digital Calendar models have no built-in camera, and reversibly disabling
 * Android's screensaver and Apolosign's screensaver overlay.
 */
export async function installApolosign(p: PanelShell, o: UsbInstallOptions): Promise<UsbInstalled> {
  const shell = limitReads(p);
  const { onPhase } = o;
  const installed = await installGeneric(shell, {
    ...o,
    onPhase: onPhase
      ? (phase) => { onPhase(phase.step === 'granted' ? { ...phase, grants: phase.grants.filter((g) => g.what !== 'camera') } : phase); }
      : undefined,
  });
  await disableVendorScreensaver(shell, o.onStep);
  return {
    ...installed,
    plan: { ...installed.plan, identified: identifyApolosign() },
    grants: installed.grants.filter((g) => g.what !== 'camera'),
  };
}

/** Removes Glassworks and restores any screensaver settings changed during install. */
export async function undoApolosign(
  p: PanelShell,
  o?: { onStep?: (step: string, detail?: string) => void; sleep?: (ms: number) => Promise<void> },
): Promise<UsbUndoResult> {
  const shell = limitReads(p);
  const result = await undoGeneric(shell, { ...o, moreToRestore: true });
  const restored: string[] = [];
  const left = [...(result.left ?? []), ...await restoreVendorScreensaver(shell, o?.onStep, restored)];
  return { ...result, ...(restored.length > 0 ? { restored } : {}), ...(left.length > 0 ? { left } : {}) };
}

/** The outside work each step stands on (kiln-core StepCredits): none, the app and Android's own tools only. */
export const credits = {};
