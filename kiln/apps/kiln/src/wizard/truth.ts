// One pure module for what is actually true about backup state, identification, and failure advice,
// shared by the wizard screens, stage illustrations, and live announcements so they never disagree.
import { INSTALLERS } from '@glassworks/frames/catalog';
import type { KilnFrame } from '@glassworks/kiln-core';
import { kilnText, type useKilnT } from '../i18n/kiln';
import type { useText } from '../i18n/I18n';
import type { DoneState, WizardState } from './state';

export type ClientOs = 'win' | 'linux' | 'cros' | 'mac' | 'other';
export type BackupStatus = 'none' | 'loader-only' | 'in-progress' | 'saved';

type KilnT = ReturnType<typeof useKilnT>;
type TextFn = ReturnType<typeof useText>;
export type TruthFrame = Pick<KilnFrame, 'drivers' | 'help' | 'recovery' | 'recoveryHelp' | 'recoveryMethods' | 'recipe' | 'short'>;

/** Detect client OS from navigator.userAgent (never called during SSR render). */
export function detectClientOs(ua = typeof navigator === 'undefined' ? '' : navigator.userAgent): ClientOs {
  if (/CrOS/i.test(ua)) return 'cros';
  if (/Windows/i.test(ua)) return 'win';
  if (/Android/i.test(ua)) return 'other';
  if (/Linux/i.test(ua)) return 'linux';
  if (/Mac OS X|Macintosh/i.test(ua)) return 'mac';
  return 'other';
}

/** True when a frame's restore list includes `boot`, so `bootWasPatched` proves factory-original status. */
export function canProveOriginal(frame?: Pick<KilnFrame, 'recipe'>): boolean {
  return frame ? frame.recipe.backup.restore.includes('boot') : true;
}

/** True while Kiln is still identifying / catching the panel over USB or UART before chip/prompt verification passes (install & Undo). */
export function isIdentifying(s: Pick<WizardState, 'screen' | 'progress'>): boolean {
  return s.screen === 'firing' && s.progress.phase === 'boot' && s.progress.overall > 0 && s.progress.overall < 0.01;
}

/** True when `felPick` uniquely identifies a single Kiln frame across the catalog (rather than a shared loader VID:PID). */
export function hasUniqueLoaderPick(felPick: string): boolean {
  let count = 0;
  for (const inst of Object.values(INSTALLERS)) {
    const pick = (inst.words as { felPick?: string } | undefined)?.felPick;
    if (pick === felPick) count++;
  }
  return count === 1;
}

/** True when Failure represents a cancelled / empty recovery chooser (NotFoundError), never an empty-message SecurityError or USB refusal. */
export function isConnectNotFound(f: WizardState['failure']): boolean {
  return Boolean(f && f.connectHelp && f.at === 1 && !f.wrote && !f.raw && f.title === kilnText('explain.notFound.title'));
}

export interface BackupTruth {
  status: BackupStatus;
  canProveOriginal: boolean;
  hasFullBackup: boolean;
  isProvedOriginal: boolean;
  /** True only while Undo is actively verifying written partitions, never while starting the loader or waiting for reconnect. */
  undoVerifying: boolean;
}

/**
 * Single source of truth for backup state during Firing, Failure, and stage rendering.
 * Distinguishes no backup, loader-only checkpoint, active backup read, and confirmed full backup.
 */
export function backupTruth(
  s: Pick<WizardState, 'flow' | 'progress' | 'backup' | 'backupSavedThisRun' | 'touched' | 'wrote' | 'ask'>,
  frame?: Pick<KilnFrame, 'recipe'>,
): BackupTruth {
  const proveOrig = canProveOriginal(frame);
  const hasFullBackup = Boolean(s.backupSavedThisRun && s.backup && !s.backup.checkpoint);
  const writesLoader = Boolean(frame?.recipe.fel.writes);
  const hasCheckpoint = Boolean(frame?.recipe.fel.checkpoint);

  let status: BackupStatus = 'none';
  if (hasFullBackup) {
    status = 'saved';
  } else if (s.flow === 'install' && s.progress.phase === 'backup' && s.progress.overall > 0.05) {
    status = 'in-progress';
  } else if (
    s.backup?.checkpoint
    || (s.flow === 'install' && writesLoader && hasCheckpoint && (s.touched || s.wrote || s.progress.phase === 'flash' || s.progress.overall > 0.01))
  ) {
    status = 'loader-only';
  }

  return {
    status,
    canProveOriginal: proveOrig,
    hasFullBackup,
    isProvedOriginal: hasFullBackup && proveOrig && !s.backup?.bootWasPatched,
    undoVerifying: s.flow === 'undo' && !s.ask && s.progress.phase === 'verify' && s.progress.overall < 0.98,
  };
}

/**
 * Safety reassurance line shown on Firing, derived solely from `backupTruth` and frame recipe flags.
 * Loader-writing frames stay loader-aware through the entire backup phase until `status === 'saved'`.
 */
export function firingSafetyNote(
  s: Pick<WizardState, 'flow' | 'progress' | 'backup' | 'backupSavedThisRun' | 'touched' | 'wrote' | 'ask'>,
  frame: Pick<KilnFrame, 'recipe' | 'short'>,
  t: KilnT,
): { text: string; warn: boolean; truth: BackupTruth } {
  const truth = backupTruth(s, frame);
  if (s.flow === 'undo') {
    return { text: t('firing.note.undo'), warn: false, truth };
  }
  if (truth.status === 'saved') {
    return { text: t('firing.note.saved'), warn: false, truth };
  }
  const writesLoader = Boolean(frame.recipe.fel.writes);
  const hasCheckpoint = Boolean(frame.recipe.fel.checkpoint);
  if (writesLoader) {
    if (truth.status === 'in-progress') {
      return {
        text: hasCheckpoint ? t('firing.note.loaderBackupCheckpoint') : t('firing.note.loaderBackup'),
        warn: true,
        truth,
      };
    }
    return {
      text: hasCheckpoint ? t('firing.note.checkpoint') : t('firing.note.loader'),
      warn: true,
      truth,
    };
  }
  return { text: t('firing.note.backup', { short: frame.short }), warn: true, truth };
}

/**
 * Backup download hint for Installing, Done, and Failure.
 * Replaces "Your original software is backed up" with a neutral hint for frames whose metadata cannot prove factory-original status.
 */
export function backupHint(
  backup: NonNullable<DoneState['backup']>,
  proveOriginal: boolean,
  t: KilnT,
  tx: TextFn,
): string {
  if (!proveOriginal && !backup.diagnostic) {
    if (backup.hint === kilnText('done.backup.original') || backup.hint === kilnText('backup.demoHint')) {
      return t('done.backup.savedNeutral');
    }
  }
  return tx(backup.hint);
}

/** Frame- and OS-specific step texts for Nothing found, shared by Failure and announce(). */
export function notFoundStepTexts(
  t: KilnT,
  os: ClientOs,
  frame?: Partial<Pick<KilnFrame, 'drivers' | 'recovery' | 'recoveryMethods'>>,
): { step1: string; step2: string; step3: string; showGuide: boolean } {
  const isUart = Boolean(frame?.recovery?.uart);
  const step1 = isUart ? t('failure.notPicked.step1.uart') : t('failure.notPicked.step1');
  const step2 = isUart
    ? t('failure.notPicked.step2.uart')
    : frame?.recoveryMethods?.some((m) => m.action === 'adb-loader')
      ? t('failure.notPicked.step2.adb')
      : frame?.recovery?.button?.bridge
        ? t('failure.notPicked.step2.bridge')
        : t('failure.notPicked.step2.button');
  if (isUart) {
    if (os === 'win' && frame?.drivers?.win) return { step1, step2, step3: frame.drivers.win, showGuide: true };
    if (os === 'linux' && frame?.drivers?.linux) return { step1, step2, step3: frame.drivers.linux, showGuide: true };
    return { step1, step2, step3: t('failure.notPicked.step3.uartOther'), showGuide: false };
  }
  if (os === 'win') {
    return {
      step1,
      step2,
      step3: frame?.drivers?.winHelp ?? t('failure.notPicked.step3.win'),
      showGuide: true,
    };
  }
  if (os === 'linux') {
    return { step1, step2, step3: t('failure.notPicked.step3.linux'), showGuide: true };
  }
  if (os === 'cros') {
    return { step1, step2, step3: t('failure.notPicked.step3.cros'), showGuide: false };
  }
  if (os === 'mac') {
    return { step1, step2, step3: t('failure.notPicked.step3.mac'), showGuide: false };
  }
  return { step1, step2, step3: t('failure.notPicked.step3.other'), showGuide: false };
}

export interface FailureAdvice {
  connectNotFound: boolean;
  wroteBeforeBackup: boolean;
  primaryAction: 'undo' | 'retry';
  secondaryUndo: boolean;
  secondaryRetry: boolean;
  fix: string;
  announceBody: string;
  driver?: string;
  driverOs: 'win' | 'linux' | 'other';
  notFoundSteps: { step1: string; step2: string; step3: string; showGuide: boolean };
  tips: [string, string][];
}

/**
 * Single source of truth for Failure screen copy, driver note, More help tips, primary CTA, and live announcement.
 * Both Failure and announce() call this so the visible UI and screen reader always agree.
 */
export function failureAdvice(
  s: Pick<WizardState, 'flow' | 'progress' | 'backup' | 'backupSavedThisRun' | 'touched' | 'wrote' | 'ask' | 'failure'>,
  os: ClientOs,
  frame: Partial<TruthFrame> | undefined,
  t: KilnT,
  tx: TextFn,
  canUndo = false,
): FailureAdvice {
  const f = s.failure;
  const driverOs: 'win' | 'linux' | 'other' = os === 'win' || os === 'linux' ? os : 'other';
  const notFoundSteps = notFoundStepTexts(t, os, frame);
  if (!f) {
    return {
      connectNotFound: false,
      wroteBeforeBackup: false,
      primaryAction: 'retry',
      secondaryUndo: false,
      secondaryRetry: false,
      fix: '',
      announceBody: '',
      driverOs,
      notFoundSteps,
      tips: [],
    };
  }

  const connectNotFound = isConnectNotFound(f);
  const isDenied = f.title === kilnText('explain.denied.title');
  const isSerialConnect = Boolean(frame?.recovery?.uart && f.at === 1);
  const bTruth = backupTruth(s, frame?.recipe ? { recipe: frame.recipe } : undefined);
  const hasRunFullBackup = Boolean((f.backup && !f.backup.diagnostic) || bTruth.hasFullBackup);
  // An earlier try wrote and this one didn't: its full backup came first, so Undo leads. Only where a loader is written
  // before the backup may that try have left none; there Undo leads when Kiln knows of a full backup.
  const earlierOnly = f.happened === kilnText('explain.said.earlierWrote') || f.happened === kilnText('explain.said.earlierApps');
  const earlierBackup = !frame?.recipe?.fel.writes || Boolean(s.backup && !s.backup.checkpoint);
  const wroteBeforeBackup = Boolean(s.flow === 'install' && f.wrote && !hasRunFullBackup && !(earlierOnly && earlierBackup));

  // Driver note: suppress Windows Fastboot/WinUSB note on a serial-port refusal so it never contradicts serial advice.
  const driver = f.connectHelp && frame?.drivers && driverOs !== 'other' && !(isSerialConnect && isDenied && driverOs === 'win')
    ? (driverOs === 'win' ? (frame.drivers.winHelp ?? frame.drivers.win) : frame.drivers.linux)
    : undefined;

  // Resolve fix text:
  // 1) Never overwrite an entire recovery fix after a write; replace only the generic driver sentence when present.
  // 2) On a loader write before any full backup exists, lead with Try again instead of assuming a saved Undo backup.
  let fix = tx(f.fix ?? '');
  if (isDenied) {
    const replacement = isSerialConnect
      ? t('explain.denied.fixSerial')
      : !driver
        ? t('explain.denied.fixNoDriver')
        : undefined;
    if (replacement) {
      const genericDriverKey = kilnText('explain.denied.fix');
      const genericDriverText = tx(genericDriverKey);
      if (f.fix === genericDriverKey) {
        fix = replacement;
      } else if (genericDriverText && fix.includes(genericDriverText)) {
        fix = fix.replace(genericDriverText, replacement);
      }
    }
  } else if (isSerialConnect && f.title === kilnText('explain.claimed.title') && f.fix === kilnText('explain.claimed.fix')) {
    fix = t('explain.denied.fixSerial');
  }
  const undoFixes = [kilnText('explain.fix.undo'), kilnText('explain.fix.thenUndo', { fix: kilnText('explain.notFound.fix') })];
  if (wroteBeforeBackup && undoFixes.includes(f.fix ?? '')) {
    fix = t('explain.fix.retryNoBackup');
  }

  // Tips in "More help": replace WinUSB tip for serial ports and saved-backup tips when no backup exists from this run.
  const driverTipTitle = kilnText('explain.tips.clean.driver.title');
  const recoveryTipTitle = kilnText('explain.tips.written.recovery.title');
  const backupTipTitle = kilnText('explain.tips.written.backup.title');
  const tips: [string, string][] = f.tips.map(([title, body]) => {
    if (isSerialConnect && title === driverTipTitle) {
      return [t('explain.tips.clean.serial.title'), t('explain.tips.clean.serial.body')];
    }
    if (wroteBeforeBackup && title === recoveryTipTitle) {
      return [tx(title), t('explain.tips.written.recoveryRetry.body')];
    }
    if (wroteBeforeBackup && title === backupTipTitle) {
      return [t('explain.tips.written.noBackup.title'), t('explain.tips.written.noBackup.body')];
    }
    return [tx(title), tx(body)];
  });

  const primaryAction: 'undo' | 'retry' = f.wrote && !wroteBeforeBackup ? 'undo' : 'retry';
  const secondaryUndo = wroteBeforeBackup && canUndo;
  const secondaryRetry = primaryAction === 'undo';

  const announceBody = connectNotFound
    ? `${tx(f.happened ?? '')} ${notFoundSteps.step1} ${notFoundSteps.step2} ${notFoundSteps.step3}`.trim()
    : f.happened && fix
      ? `${tx(f.happened)} ${fix}`.trim()
      : tx(f.body);

  return {
    connectNotFound,
    wroteBeforeBackup,
    primaryAction,
    secondaryUndo,
    secondaryRetry,
    fix,
    announceBody,
    driver,
    driverOs,
    notFoundSteps,
    tips,
  };
}
