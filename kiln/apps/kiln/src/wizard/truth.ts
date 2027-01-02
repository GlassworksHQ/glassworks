// One pure module for what is actually true about backup state, identification, and failure advice,
// shared by the wizard screens, stage illustrations, failure log exports, and live announcements so they never disagree.
import { INSTALLERS } from '@glassworks/frames/catalog';
import { translator } from '@glassworks/i18n';
import type { ImageRecipe, KilnFrame, WinUsb } from '@glassworks/kiln-core';
import type { AppState } from '../device/appSession';
import type { ImageState } from '../device/imageSession';
import type { TabletScreen } from '../device/onDevice/model';
import type { UsbState } from '../device/usbSession';
import en from '../i18n/catalogs/kiln/en.json';
import { madeFrom } from '../i18n/made';
import type { useKilnT } from '../i18n/kiln';
import type { useText } from '../i18n/I18n';
import type { DoneState, WizardState } from './state';
import { needsReview } from './diagnosis';
import { wrongPanel, type WrongPanel } from './wrongChip';

export type ClientOs = 'win' | 'linux' | 'cros' | 'mac' | 'other';
export type BackupStatus = 'none' | 'loader-only' | 'in-progress' | 'saved';
export type FailurePrimaryAction = 'undo' | 'retry' | 'choose-backup' | 'continue-restore' | 'choose-undo' | 'by-hand' | 'review' | 'finish-factory' | 'help' | 'choose-panel';
export type UndoPrimaryAction = 'continue' | 'choose-file' | 'wait';

type KilnT = ReturnType<typeof useKilnT>;
type TextFn = ReturnType<typeof useText>;
export type TruthFrame = Pick<KilnFrame, 'drivers' | 'help' | 'recovery' | 'recoveryHelp' | 'recoveryMethods' | 'power' | 'recoveryNote' | 'recoverySteps' | 'restoresControllerFirmwareOnRemoval' | 'usbAccessSteps' | 'recipe' | 'short' | 'versionCheck'> & {
  app?: KilnFrame['app'];
  the?: KilnFrame['the'];
  wayBack?: KilnFrame['wayBack'];
  undo?: KilnFrame['undo'];
  id?: KilnFrame['id'];
};

const EN_KEY_BY_TEXT = new Map<string, string>(
  Object.entries(en as Record<string, string>).map(([k, v]) => [v, k]),
);

const { t: enTranslator } = translator('en', en, en);
/** Non-registering English lookup for offline text exports (e.g. failureLog in registry.ts). */
export const englishKilnT = ((key: string, args?: Parameters<typeof enTranslator>[1]) => enTranslator(key, args)) as unknown as KilnT;

/** Return the Kiln catalog key a string came from without registering anything in made.ts. */
function madeKey(s: string | undefined): string | undefined {
  if (!s) return undefined;
  const m = madeFrom(s);
  if (m && m.ns === 'kiln') return m.key;
  return EN_KEY_BY_TEXT.get(s);
}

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

/**
 * True only when the real panel is known to be showing Glassworks' welcome screen right now:
 * a touch wall panel on the Wi-Fi step, after the app's Improv socket has answered with scanned networks,
 * while the panel has no Wi-Fi yet and no join has been sent (SetupOverlay keeps Welcome up for 20 s on
 * touch panels until tapped or helped; no-touch frames auto-advance in 3 s, so we never claim it there).
 */
export function showsPanelWelcome(
  s: Pick<WizardState, 'screen' | 'setup'>,
  touch?: boolean,
): boolean {
  if (s.screen !== 'setup' || touch === false) return false;
  if (s.setup.phase !== 'wifi') return false;
  return !s.setup.unreachable
    && !s.setup.on
    && !s.setup.joining
    && s.setup.networks !== undefined
    && s.setup.over !== 'lan';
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
export function isConnectNotFound(f: WizardState['failure'], flow: WizardState['flow'] = 'install'): boolean {
  const pickAt = flow === 'undo' ? 2 : 1;
  return Boolean(f && f.connectHelp && f.at === pickAt && !f.wrote && !f.raw && madeKey(f.title) === 'explain.notFound.title');
}

/**
 * Before a frame's temporary loader is written, Kiln saves a copy of the panel's own (kiln-core's bootFromFel). When that
 * copy fails its check, the engine raises BackupRefused too, on Undo as well: it's about that copy, never the backup to restore.
 * The sentences are matched whole: a recipe that refuses the chosen backup's loader ends its own with "Nothing was written." too.
 */
const LOADER_STORAGE_REFUSED = /^(Cannot verify browser storage|Could not save the loader in browser storage|The saved loader does not match the panel)\. Nothing was written\.$/;
const LOADER_COPY_REFUSED = /^(Cannot verify browser storage|Could not save the loader in browser storage|Empty loader backup|The saved loader does not match the panel|Incomplete loader read)\. Nothing was written\.$/;
export function isLoaderCopyRefused(f: WizardState['failure']): boolean {
  return Boolean(f && madeKey(f.title) === 'explain.backupRefused.title' && LOADER_COPY_REFUSED.test(f.raw));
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
    const key = madeKey(backup.hint);
    if (key === 'done.backup.original' || key === 'backup.demoHint') {
      return t('done.backup.savedNeutral');
    }
  }
  return tx(backup.hint);
}

/**
 * Done screen heading, shared by Done and announce().
 * Never claims "Original software is restored." on frames that cannot prove factory-original status.
 */
export function doneTitle(
  d: Pick<DoneState, 'title'>,
  proveOriginal: boolean,
  t: KilnT,
  tx: TextFn,
): string {
  if (!proveOriginal && madeKey(d.title) === 'undo.restored.title') {
    return t('undo.restored.title.neutral');
  }
  return tx(d.title);
}

export interface UndoTruth {
  canProveOriginal: boolean;
  refused: boolean;
  usable: boolean;
  unreadable: boolean;
  badFile: boolean;
  appsBack: boolean;
  /** Eyebrow state: "App step done" only when appsBack is true; earlier panel changes show "Restore from backup". */
  eyebrow: 'clean' | 'changed' | 'apps-done';
  /** True when an earlier attempt or Remove Glassworks already changed the panel (never say "Nothing written yet"). */
  panelAlreadyChanged: boolean;
  /** True only when the backup note itself should render the file picker button (never alongside a card that already shows it). */
  fileButtonInNote: boolean;
  /** Stage aside indicator on Undo / UndoRemove: never 'missing' ("No copy yet") beside a refused or loading backup. */
  stageAside: 'kept' | 'missing' | 'none';
  /** True only when a restorable backup passed verification AND the frame restores `boot`. */
  labelAsOriginal: boolean;
  /** Single ember action on Undo step 1 (Backup), or 'wait' while checking saved backups / files. */
  primaryAction: UndoPrimaryAction;
}

/**
 * Single source of truth for Undo & Remove screens, stage plates, and headings across every wizard frame.
 */
export function undoTruth(
  s: Pick<WizardState, 'screen' | 'changed' | 'wrote' | 'touched' | 'undo'>,
  frame?: Pick<KilnFrame, 'recipe'>,
): UndoTruth {
  const proveOrig = canProveOriginal(frame);
  const u = s.undo;
  const checking = Boolean(u.checking || u.checkingId);
  const refused = Boolean(u.note?.kind === 'err' && !u.note.usable);
  const usable = Boolean(u.ready && !refused && !checking);
  const unreadable = Boolean(!u.ready && !checking && u.note?.kind === 'err' && madeKey(u.note.title) === 'undo.browserBackup.title');
  const badFile = Boolean(u.source === 'file' && !u.ready && !checking && u.file);
  const appsBack = Boolean(u.appsBack);
  const panelAlreadyChanged = Boolean(s.changed || s.wrote || s.touched || appsBack);
  const eyebrow: 'clean' | 'changed' | 'apps-done' = appsBack ? 'apps-done' : panelAlreadyChanged ? 'changed' : 'clean';
  const saved = u.browserBackups ?? [];
  const hasPickerList = (u.source === 'browser' && saved.length > 1)
    || (!u.source && (saved.length > 1 || saved.some((o) => o.problem)));
  const hasBackupCard = Boolean(
    (u.source === 'browser' && u.inBrowser)
    || (u.source === 'file' && u.ready && u.file)
    || hasPickerList
    || checking
    || badFile
    || !u.note,
  );
  const fileButtonInNote = Boolean(!hasBackupCard && (unreadable || (!u.source && refused)));
  const passedCheck = Boolean(
    usable && (
      s.screen === 'undo-remove'
      || s.screen === 'connect'
      || s.screen === 'firing'
      || s.screen === 'done'
      || appsBack
      || u.note?.kind === 'ok'
    ),
  );
  const stageAside: 'kept' | 'missing' | 'none' = refused ? 'none' : u.ready ? 'kept' : checking ? 'none' : 'missing';
  const labelAsOriginal = Boolean(proveOrig && (s.screen === 'firing' || s.screen === 'done' || passedCheck));
  const primaryAction: UndoPrimaryAction = usable ? 'continue' : checking ? 'wait' : 'choose-file';

  return {
    canProveOriginal: proveOrig,
    refused,
    usable,
    unreadable,
    badFile,
    appsBack,
    eyebrow,
    panelAlreadyChanged,
    fileButtonInNote,
    stageAside,
    labelAsOriginal,
    primaryAction,
  };
}

export interface ChoiceTruth {
  /** True when the recipe keeps the maker's system and saves a restore point before changing it. */
  keepsSystem: boolean;
  /** True when this is a community image maintained outside Glassworks. */
  community: boolean;
  /** Stage aside indicator: silver plate when a restore point keeps the original system, dashed outline when not kept, or none when `from` already replaced the maker's system. */
  stageAside: 'kept' | 'missing' | 'none';
}

/**
 * Single source of truth for the image choice screen and stage from the recipe's own flags (`choices.ts`).
 */
export function choiceTruth(
  recipe: Pick<ImageRecipe, 'mode' | 'community'>,
  from?: Pick<ImageRecipe, 'mode' | 'community'>,
): ChoiceTruth {
  const keepsSystem = recipe.mode === 'in-place';
  const fromReplaced = Boolean(from && from.mode !== 'in-place');
  return {
    keepsSystem,
    community: Boolean(recipe.community),
    stageAside: fromReplaced ? 'none' : keepsSystem ? 'kept' : 'missing',
  };
}

export type DeviceStageSpec =
  | { kind: 'device'; dim: boolean; off: boolean }
  | { kind: 'recovery'; off: boolean; wait: boolean }
  | { kind: 'panel'; screen: 'awake' | 'welcome' | 'dark'; lamp: 'warm' | 'cool' | 'off'; aside: 'kept' | 'missing' | 'none'; asideLabel?: 'original' | 'backup' | 'not-kept' }
  | { kind: 'stack'; ember: readonly [number, number, number]; off: boolean; aside: 'kept' | 'missing' | 'none'; asideLabel?: 'original' | 'backup'; coolTop?: boolean; undoReturn?: 'mid' | 'done'; undoLabel?: 'backup' };

export interface OnDeviceStageSpec {
  lamp: 'warm' | 'cool' | 'off';
  coolTop: boolean;
}

/**
 * Single source of truth for the stage across every screen of an image/in-place device flow.
 * Never claims a saved restore point before `restorePoint.status === 'ready'`, never shows `"No copy yet"` beside a
 * refused or unreadable restore point, keeps the device's drawing consistent with the choice, uses a dark screen while
 * waiting in fastboot/adb or for community images, and keeps the Glassworks layer stack empty for community images. A
 * restore point that an earlier install had changed already is a backup, never "Your original".
 */
export function imageStageTruth(...a: Parameters<typeof imageStage>): DeviceStageSpec {
  const [s] = a;
  const spec = imageStage(...a);
  if (!(s.screen === 'undo' ? s.undo?.kind === 'changed' : s.restorePoint?.notOriginal && s.restorePoint.notOriginal !== 'partly') || (spec.kind !== 'stack' && spec.kind !== 'panel')) return spec;
  return { ...spec, ...(spec.asideLabel === 'original' ? { asideLabel: 'backup' as const } : {}), ...(spec.kind === 'stack' && spec.undoReturn ? { undoLabel: 'backup' as const } : {}) };
}

function imageStage(
  s: Pick<ImageState, 'screen' | 'resumed' | 'round' | 'work' | 'fastboot' | 'restarted' | 'connectError' | 'connecting' | 'receive' | 'restorePoint' | 'undo' | 'key'>,
  recipe: Pick<ImageRecipe, 'mode' | 'community'>,
  from?: Pick<ImageRecipe, 'mode' | 'community'>,
  hasRecovery = false,
): DeviceStageSpec {
  const inPlace = recipe.mode === 'in-place';
  const savedRestore = inPlace && s.restorePoint?.status === 'ready';

  if (s.resumed) {
    return {
      kind: 'stack',
      ember: s.resumed === 'flashed' ? [1, 1, 0] : [1, 0, 0],
      off: false,
      aside: savedRestore ? 'kept' : 'none',
      asideLabel: 'original',
    };
  }

  switch (s.screen) {
    case 'choose': {
      const ct = choiceTruth(recipe, from);
      return {
        kind: 'panel',
        screen: recipe.community ? 'dark' : 'awake',
        lamp: 'warm',
        aside: ct.stageAside,
        asideLabel: ct.keepsSystem ? 'original' : 'not-kept',
      };
    }
    case 'image':
      return { kind: 'panel', screen: 'awake', lamp: 'warm', aside: 'none' };
    case 'download':
      return { kind: 'panel', screen: recipe.community ? 'dark' : 'awake', lamp: 'warm', aside: 'none' };
    case 'keep': {
      const unreachable = s.key?.state === 'unreachable' && !s.key.restarted;
      const off = unreachable || Boolean(s.connectError);
      // Once Kiln has restarted it, its dashboard is gone: the screen is dark until fastboot answers.
      const restarted = s.key?.state === 'held' || s.key?.state === 'none' || (s.key?.state === 'unreachable' && s.key.restarted === true)
        || (s.key?.state === 'reading' && s.key.at === 2);
      return { kind: 'panel', screen: restarted ? 'dark' : 'awake', lamp: off ? 'off' : 'warm', aside: 'none' };
    }
    case 'fastboot': {
      if (s.fastboot && !s.fastboot.ok) return { kind: 'panel', screen: 'dark', lamp: 'off', aside: 'none' };
      const again = inPlace && s.round === 2;
      if (!s.restarted && !again && hasRecovery) {
        return { kind: 'recovery', off: Boolean(s.connectError), wait: Boolean(s.connecting) };
      }
      return { kind: 'panel', screen: 'dark', lamp: s.connectError ? 'off' : 'warm', aside: 'none' };
    }
    case 'confirm':
      if (recipe.community) return { kind: 'panel', screen: 'dark', lamp: 'warm', aside: 'none' };
      return { kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' };
    case 'receive': {
      const st = s.receive?.stage ?? 'waiting-boot';
      if (st === 'error' || st === 'lna-denied' || st === 'wifi-unreachable') {
        return { kind: 'stack', ember: [0, 0, 0], off: true, aside: 'none' };
      }
      if (st === 'transferring' || st === 'verifying' || st === 'cache-hit' || st === 'connecting') {
        return { kind: 'stack', ember: [1, 0, 0], off: false, aside: 'none' };
      }
      return { kind: 'panel', screen: 'dark', lamp: 'warm', aside: 'none' };
    }
    case 'restore-point': {
      const st = s.restorePoint?.status ?? 'saving';
      if (st === 'error') return { kind: 'stack', ember: [0, 0, 0], off: true, aside: 'none' };
      return {
        kind: 'stack',
        ember: [1, 0, 0],
        off: false,
        aside: st === 'ready' ? 'kept' : 'missing',
        asideLabel: 'original',
      };
    }
    case 'working': {
      if (recipe.community) return { kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' };
      const step = s.work?.step ?? '';
      const ember: readonly [number, number, number] = step === 'app-install' || step === 'first-boot' || step === 'hand-back'
        ? [1, 1, 1]
        : step.startsWith('flash') || step === 'restart'
          ? [1, 1, 0]
          : [1, 0, 0];
      return { kind: 'stack', ember, off: false, aside: savedRestore ? 'kept' : 'none', asideLabel: 'original' };
    }
    case 'adb':
      return {
        kind: 'panel',
        screen: 'dark',
        lamp: s.connectError ? 'off' : 'warm',
        aside: savedRestore ? 'kept' : 'none',
        asideLabel: 'original',
      };
    case 'done':
      return { kind: 'panel', screen: recipe.community ? 'dark' : 'awake', lamp: recipe.community ? 'warm' : 'cool', aside: 'none' };
    case 'undo': {
      const u = s.undo ?? { at: 'start' as const };
      if (u.at === 'done') return { kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none', undoReturn: 'done' };
      if (u.at === 'startup' || u.at === 'restart-error') return { kind: 'panel', screen: 'dark', lamp: u.at === 'startup' ? 'warm' : 'off', aside: 'none' };
      if (u.at === 'working') return { kind: 'stack', ember: [1, 0, 0], off: false, aside: 'none', undoReturn: 'mid' };
      if (u.refused) return { kind: 'stack', ember: [0, 0, 0], off: true, aside: 'none' };
      if (u.at === 'error') return { kind: 'stack', ember: [0, 0, 0], off: true, aside: u.source ? 'kept' : 'none', asideLabel: 'original' };
      if (u.at === 'fastboot') {
        const failed = Boolean(u.error || s.connectError);
        if (!u.restarted && hasRecovery) return { kind: 'recovery', off: failed, wait: Boolean(s.connecting) };
        return { kind: 'panel', screen: 'dark', lamp: failed ? 'off' : 'warm', aside: 'none' };
      }
      return {
        kind: 'stack',
        ember: [0, 0, 0],
        off: false,
        coolTop: true,
        aside: u.error || u.checking || u.needs || (u.options && !u.source) ? 'none' : u.source ? 'kept' : 'missing',
        asideLabel: 'original',
      };
    }
    default:
      return { kind: 'stack', ember: [0, 0, 0], off: true, aside: savedRestore ? 'kept' : 'none', asideLabel: 'original' };
  }
}

/** Single source of truth for the stage across every screen of the app-only flow. */
export function appStageTruth(s: Pick<AppState, 'screen' | 'flow' | 'report' | 'connectError'>): DeviceStageSpec {
  switch (s.screen) {
    case 'off':
      return { kind: 'panel', screen: 'dark', lamp: 'off', aside: 'none' };
    case 'pick':
      return { kind: 'panel', screen: 'dark', lamp: s.connectError ? 'off' : 'warm', aside: 'none' };
    case 'checks': {
      const bad = Boolean(s.report && !s.report.ok);
      return { kind: 'panel', screen: 'dark', lamp: bad ? 'off' : 'warm', aside: 'none' };
    }
    case 'working':
      return s.flow === 'undo'
        ? { kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' }
        : { kind: 'stack', ember: [0, 0, 1], off: false, aside: 'none' };
    case 'done':
      return s.flow === 'undo'
        ? { kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' }
        : { kind: 'panel', screen: 'awake', lamp: 'cool', aside: 'none' };
    default:
      return { kind: 'stack', ember: [0, 0, 0], off: true, aside: 'none' };
  }
}

/** Single source of truth for the stage across every screen of the USB-debugging flow. */
export function usbStageTruth(s: Pick<UsbState, 'screen' | 'flow' | 'granted' | 'findError' | 'connectError' | 'own'>): DeviceStageSpec {
  switch (s.screen) {
    case 'off':
      return { kind: 'device', dim: true, off: true };
    case 'find':
    case 'named':
    case 'brand':
    case 'debug':
    case 'allow': {
      const failed = Boolean(s.findError || s.connectError);
      return { kind: 'device', dim: failed, off: failed };
    }
    case 'working':
      return s.flow === 'undo'
        ? { kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' }
        : { kind: 'stack', ember: [0, 0, 1], off: false, aside: 'none' };
    case 'done':
      return s.flow === 'undo'
        ? { kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' }
        : { kind: 'panel', screen: 'awake', lamp: 'cool', aside: 'none' };
    default:
      return s.own
        ? { kind: 'device', dim: true, off: true }
        : { kind: 'stack', ember: [0, 0, 0], off: true, aside: 'none' };
  }
}

/** Single source of truth for the stage lamp across the on-device tablet flow (one consistent device drawing per flow). */
export function onDeviceStageTruth(screen: TabletScreen, releaseFailed: boolean): OnDeviceStageSpec {
  if (screen === 'too-old' || releaseFailed) return { lamp: 'off', coolTop: false };
  if (screen === 'setup' || screen === 'kiln') return { lamp: 'cool', coolTop: true };
  return { lamp: 'warm', coolTop: false };
}

/** Frame- and OS-specific step texts for Nothing found, shared by Failure and announce(). */
/** The frame says itself which cable and hub it needs (a panel that needs a powered one): Kiln's own "not a hub" would contradict it. */
const ownCableAdvice = (frame?: Partial<Pick<KilnFrame, 'recoveryNote'>>) => frame?.recoveryNote?.scope === 'cable';

/** The way chosen on Connect, or the first, without the last steps where Kiln has its own button: Try again leads there. */
function startOverSteps(s: Pick<WizardState, 'recoveryMethod' | 'failure'>, frame?: Partial<TruthFrame>): FailureAdvice['startOver'] {
  // The internal port is already accessible. Keep the power warning and the steps for entering Loader.
  if (s.failure?.startOver === 'maskrom' && frame?.usbAccessSteps && frame.recoveryNote?.scope === 'power' && frame.recoverySteps) {
    return { title: frame.recoveryNote.body, steps: frame.recoverySteps.slice(frame.usbAccessSteps) };
  }
  const methods = frame?.recoveryMethods;
  const method = methods?.find((m) => m.id === s.recoveryMethod) ?? methods?.[0];
  if (!method) return frame?.recoverySteps?.length ? { steps: frame.recoverySteps } : undefined;
  const steps = method.action === 'adb-loader' ? method.steps?.slice(0, method.kilnFromStep) : method.steps;
  return steps?.length ? { title: method.title, steps } : undefined;
}

/** `winUsb`: this computer needs the frame's one-time USB setup before its browser can list the device, so that comes first. */
export interface NotFoundSteps { winUsb?: WinUsb; step1: string; step2: string; step3: string; showGuide: boolean }

export function notFoundStepTexts(
  t: KilnT,
  os: ClientOs,
  frame?: Partial<Pick<KilnFrame, 'drivers' | 'recovery' | 'recoveryMethods' | 'recoveryNote'>>,
): NotFoundSteps {
  const isUart = Boolean(frame?.recovery?.uart);
  const step1 = isUart ? t('failure.notPicked.step1.uart')
    : ownCableAdvice(frame) ? t('failure.notPicked.step1.cable') : t('failure.notPicked.step1');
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
  if (os === 'win' && frame?.drivers?.winUsb) {
    return { winUsb: frame.drivers.winUsb, step1, step2, step3: t('failure.notPicked.step3.other'), showGuide: true };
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
  primaryAction: FailurePrimaryAction;
  secondaryUndo: boolean;
  secondaryRetry: boolean;
  secondaryChooseBackup: boolean;
  /** Restoring by hand, offered next to the leading action: opens More help, where the frame's own command is. */
  secondaryByHand: boolean;
  title: string;
  /** What happened, in the words of this flow: an undo never writes the new software, and a verified write may be the temporary loader only. */
  happened: string;
  fix: string;
  announceBody: string;
  /** The frame's steps into recovery mode, when the panel has to go there again; `title`: which of its ways. */
  startOver?: { title?: string; steps: readonly string[] };
  /** The panel in the Loader isn't the chosen one: which it may be, and what to compare. */
  wrongPanel?: WrongPanel;
  driver?: string;
  driverOs: 'win' | 'linux' | 'other';
  notFoundSteps: NotFoundSteps;
  tips: [string, string][];
}

/**
 * Single source of truth for Failure screen copy, driver note, More help tips, primary CTA, failure log export, and
 * live announcement. Never registers anything in made.ts so repeated evaluations in any language stay identical.
 */
export function failureAdvice(
  s: Pick<WizardState, 'flow' | 'progress' | 'backup' | 'backupSavedThisRun' | 'touched' | 'wrote' | 'ask' | 'failure' | 'recoveryMethod'> & {
    undo?: Partial<Pick<WizardState['undo'], 'ready' | 'appsBack' | 'appOutcome'>>;
  },
  os: ClientOs,
  frame: Partial<TruthFrame> | undefined,
  t: KilnT,
  tx: TextFn,
  canUndo = false,
  reportsEnabled = false,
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
      secondaryChooseBackup: false,
      secondaryByHand: false,
      title: '',
      happened: '',
      fix: '',
      announceBody: '',
      driverOs,
      notFoundSteps,
      tips: [],
    };
  }

  const pickAt = s.flow === 'undo' ? 2 : 1;
  const titleKey = madeKey(f.title);
  const happenedKey = madeKey(f.happened);
  const fixKey = madeKey(f.fix);

  const connectNotFound = isConnectNotFound(f, s.flow);
  const isDenied = titleKey === 'explain.denied.title';
  const isClaimed = titleKey === 'explain.claimed.title';
  const loaderCopyRefused = isLoaderCopyRefused(f);
  const loaderStorageRefused = Boolean(loaderCopyRefused && LOADER_STORAGE_REFUSED.test(f.raw));
  // on an install nothing is restored, so a refused copy is always one Kiln just made: try again
  const copyRefused = titleKey === 'explain.backupRefused.title' && (loaderCopyRefused || s.flow === 'install');
  const isBootCheckStop = Boolean(
    f.bootCheckStop
    || titleKey === 'explain.bootMismatch.title'
    || titleKey === 'explain.bootUnreadable.title',
  );
  const isBackupRefused = titleKey === 'explain.backupRefused.title' && !copyRefused;
  const isStorage = titleKey === 'explain.storage.title' || titleKey === 'explain.storageRefused.title' || titleKey === 'explain.storageCopy.title';
  // the same try would stop at the same place: the way on is the Undo page (an older copy to delete), or someone's help
  const copyFull = titleKey === 'explain.storageCopy.title';
  const cantFlush = fixKey === 'explain.storageRefused.fixFlush' || fixKey === 'explain.writesStopped.fixFlush';
  // an install the device refused before a write: installing again is the way on, also when this try or an earlier one wrote
  const writesRefused = titleKey === 'explain.writesRefused.title' || titleKey === 'explain.writesStopped.title';
  const appOutcome = s.undo?.appOutcome;
  const appRemovedPreBootStop = Boolean(
    s.flow === 'undo'
    && (isBootCheckStop || isBackupRefused)
    && !f.bootCheckStop?.interrupted
    && (appOutcome === 'removed' || appOutcome === 'disabled')
    && !s.wrote
    && !s.touched
    && happenedKey !== 'explain.said.written'
    && happenedKey !== 'explain.said.maybe'
    && happenedKey !== 'explain.said.earlierWrote',
  );
  const appName = frame?.app ?? t('landing.android.brandPrefix');
  const happened = appRemovedPreBootStop
    ? (f.loaderKept || f.bootCheckStop?.loaderKept
      ? (appOutcome === 'disabled'
        ? t('explain.said.bootStopDisabledLoaderKept', { app: appName })
        : t('explain.said.bootStopRemovedLoaderKept', { app: appName }))
      : f.recoveryOpen
        ? (appOutcome === 'disabled'
          ? t('explain.said.bootStopDisabledRecoveryOpen', { app: appName })
          : t('explain.said.bootStopRemovedRecoveryOpen', { app: appName }))
        : (appOutcome === 'disabled'
          ? t('explain.said.bootStopDisabled', { app: appName })
          : t('explain.said.bootStopRemoved', { app: appName })))
    : s.flow === 'undo' && happenedKey === 'explain.said.written' ? t('failure.undo.written')
    : s.flow === 'undo' && happenedKey === 'explain.said.maybe' ? t('failure.undo.maybe')
    : tx(f.happened ?? '');
  const isWipeRefused = titleKey === 'explain.wipeRefused.title' || happenedKey === 'explain.said.wipeRefused';
  const isWipeFailed = titleKey === 'explain.wipeFailed.title';
  const pendingReset = f.pendingReset;
  const canFinishFactory = Boolean(
    pendingReset?.kind === 'own-wipe'
    && canUndo
    && frame?.wayBack?.wipe
    && frame.wayBack.depths.includes('factory'),
  );
  const isSerialConnect = Boolean(frame?.recovery?.uart && f.at === pickAt);
  const serialRefused = isSerialConnect && (isDenied || isClaimed || f.serial === 'held');

  const bTruth = backupTruth(s, frame?.recipe ? { recipe: frame.recipe } : undefined);
  // A backup taken after an earlier install can't undo it: checkRestorable refuses it, so it never counts as the way back.
  const patchedBackup = Boolean(s.backup && !s.backup.checkpoint && s.backup.bootWasPatched);
  const hasRunFullBackup = Boolean((f.backup && !f.backup.diagnostic) || bTruth.hasFullBackup) && !patchedBackup;
  const patchedThisRun = bTruth.hasFullBackup && patchedBackup;
  const hasStoredFullBackup = Boolean(s.backup && !s.backup.checkpoint && !patchedBackup);
  const hasUndoBackup = Boolean(s.flow === 'undo' && s.undo?.ready && !isBackupRefused);
  // An earlier try wrote and this one didn't: its full backup came first on frames that don't write a loader first.
  const earlierOnly = happenedKey === 'explain.said.earlierWrote' || happenedKey === 'explain.said.earlierApps';
  const earlierGuaranteedBackup = Boolean(earlierOnly && !frame?.recipe?.fel.writes && !patchedBackup);
  const backupKnown = hasRunFullBackup || hasStoredFullBackup || hasUndoBackup || earlierGuaranteedBackup;
  const wroteBeforeBackup = Boolean(f.wrote && !backupKnown);

  // Driver note: suppress Windows Fastboot/WinUSB note on a serial-port refusal so it never contradicts serial advice.
  const driver = f.connectHelp && frame?.drivers && driverOs !== 'other' && !(serialRefused && driverOs === 'win')
    ? (driverOs === 'win' ? (frame.drivers.winHelp ?? frame.drivers.win) : frame.drivers.linux)
    : undefined;

  // Resolve fix text without registering anything in made.ts:
  // 1) Refused backup / refused wipe / failed wipe keep their own specific instructions.
  // 2) Serial-port refusals use serial advice (never WinUSB); missing-driver refusals replace only the driver sentence.
  // 3) When something was written and no full backup is known, lead with Try again instead of naming a saved backup.
  let fix = fixKey === 'explain.maskrom.fix' && !reportsEnabled
    ? t('explain.maskrom.fixOffline') : tx(f.fix ?? '');
  if (pendingReset) {
    if (pendingReset.kind === 'own-wipe') {
      fix = canFinishFactory
        ? t('explain.pendingReset.own.fix')
        : t('explain.pendingReset.own.fixNoUndo');
    } else {
      fix = pendingReset.kind === 'clear-first' ? t('explain.pendingReset.first.fix')
        : pendingReset.kind === 'ask-first' ? t('explain.pendingReset.ask.fix') : t('explain.pendingReset.other.fix');
    }
  } else if (isBootCheckStop) {
    fix = appRemovedPreBootStop
      ? (f.bootCheckStop?.kind === 'unreadable' || titleKey === 'explain.bootUnreadable.title'
        ? t('explain.bootUnreadable.fixAfterRemove')
        : t('explain.bootMismatch.fixAfterRemove'))
      : tx(f.fix ?? '');
  } else if (f.loaderKept && s.flow === 'install') {
    fix = tx(f.fix ?? '');
  } else if (isBackupRefused) {
    fix = t('explain.backupRefused.fixUndo');
  } else if (copyRefused) {
    fix = loaderStorageRefused
      ? t('explain.loaderStorage.fix')
      : f.wrote && s.flow === 'install'
        ? t('explain.fix.retryNoBackup')
        : t('explain.backupRefused.fixInstallClean');
  } else if (isWipeRefused) {
    fix = t('explain.wipeRefused.fix');
  } else if (isWipeFailed) {
    fix = t('explain.wipeFailed.fix');
  } else if (f.loaderKept) {
    fix = tx(f.fix ?? '');
  } else if (frame?.restoresControllerFirmwareOnRemoval && (fixKey === 'explain.fix.installed' || fixKey === 'explain.slowStart.fix'
    || (fixKey === 'explain.disconnected.fix' && (happenedKey === 'explain.said.installed' || (s.flow === 'install' && f.at >= 3))))) {
    // its first minutes, or a new radio role from set-up, may write the radio: nothing there says to unplug it or to use another port
    fix = t('explain.fix.installedRadio');
  } else if (!isStorage) { // an erase that failed keeps its own fix
    if (isDenied) {
      const replacement = isSerialConnect
        ? t('explain.denied.fixSerial')
        : !driver
          ? t('explain.denied.fixNoDriver')
          : undefined;
      if (replacement) {
        const genericDriverText = t('explain.denied.fix');
        if (fixKey === 'explain.denied.fix') {
          fix = replacement;
        } else if (genericDriverText && fix.includes(genericDriverText)) {
          fix = fix.replace(genericDriverText, replacement);
        }
      }
    } else if (isSerialConnect && isClaimed && (fixKey === 'explain.claimed.fix' || fixKey === 'explain.otherProgram.fix')) {
      fix = t('explain.denied.fixSerial');
    }
    if (ownCableAdvice(frame) && (fixKey === 'explain.disconnected.fix' || fixKey === 'explain.unsteady.fix')) fix = t('explain.cable.fix');
    if (wroteBeforeBackup && (fixKey === 'explain.fix.undo' || fixKey === 'explain.fix.thenUndo')) {
      fix = patchedThisRun ? t('explain.fix.retryPatched') : t('explain.fix.retryNoBackup');
    }
  }

  if (f.partitions && frame?.versionCheck && s.flow === 'install') fix = `${t('versionCheck.offer')} ${t('versionCheck.time')}`;
  const wrong = f.otherChip ? wrongPanel(frame?.id, f.otherChip) : undefined;
  // one other panel has that chip, or the maker has no other to compare with
  if (wrong?.looksLike) fix = t('wrongPanel.looksLikeFix');
  else if (wrong && !wrong.compare.length) fix = t('explain.unknownPanel.fix');

  // Tips in "More help": replace WinUSB tip for serial ports and saved-backup tips when no backup exists or was refused.
  const tips: [string, string][] = f.tips.map(([title, body]) => {
    const tk = madeKey(title);
    if (isSerialConnect && tk === 'explain.tips.clean.driver.title') {
      return [t('explain.tips.clean.serial.title'), t('explain.tips.clean.serial.body')];
    }
    // after an install the radio comes first: another cable or port only once it can't be written any more
    if (frame?.restoresControllerFirmwareOnRemoval && s.flow === 'install' && f.at >= 3 && tk === 'explain.tips.clean.cable.title') {
      return [t('ask.unseen.wait.radio.title'), `${t('ask.unseen.wait.radio')} ${t('ask.unseen.after')} ${tx(title)} ${tx(body)}`];
    }
    if (ownCableAdvice(frame) && tk === 'explain.tips.clean.cable.title') return [tx(title), t('explain.tips.clean.cable.own')];
    if (isBackupRefused) {
      if (tk === 'explain.tips.written.recovery.title') {
        return [tx(title), t('explain.tips.written.recoveryRefused.body')];
      }
      if (tk === 'explain.tips.written.backup.title') {
        return [t('explain.tips.written.backupRefused.title'), t('explain.tips.written.backupRefused.body')];
      }
    }
    if (wroteBeforeBackup || (copyRefused && s.flow === 'install')) {
      if (tk === 'explain.tips.written.recovery.title') {
        return [tx(title), t('explain.tips.written.recoveryRetry.body')];
      }
      if (tk === 'explain.tips.written.backup.title') {
        return patchedThisRun
          ? [t('explain.tips.written.backupRefused.title'), t('explain.tips.written.backupRefused.body')]
          : [t('explain.tips.written.noBackup.title'), t('explain.tips.written.noBackup.body')];
      }
    }
    return [tx(title), tx(body)];
  });

  let primaryAction: FailurePrimaryAction;
  let secondaryUndo = false;
  let secondaryRetry = false;
  let secondaryChooseBackup = false;
  let secondaryByHand = false;

  if (pendingReset) {
    primaryAction = canFinishFactory ? 'finish-factory' : 'help';
    secondaryRetry = pendingReset.kind === 'clear-first';
  } else if (wrong) {
    primaryAction = 'choose-panel';
    secondaryRetry = true;
  } else if (f.partitions) {
    primaryAction = 'review'; // the same table stops every try
  } else if (f.bootCheckStop?.interrupted) {
    primaryAction = 'continue-restore';
    secondaryChooseBackup = true;
  } else if (isBootCheckStop) {
    primaryAction = 'choose-backup';
  } else if (isBackupRefused) {
    primaryAction = 'choose-backup';
    secondaryByHand = true;
  } else if (isWipeRefused) {
    primaryAction = 'choose-undo';
  } else if (cantFlush) {
    primaryAction = 'help';
  } else if (copyFull) {
    primaryAction = 'undo';
  } else if (copyRefused || writesRefused || f.serial) { // Undo would wait at the same wires
    primaryAction = 'retry';
    secondaryUndo = Boolean((f.wrote || f.loaderKept) && s.flow === 'install' && canUndo);
  } else if (s.flow === 'install' && !f.wrote && !s.touched && !s.wrote && f.diagnosis && needsReview(f.diagnosis)) {
    primaryAction = 'review';
    secondaryUndo = Boolean(f.loaderKept && canUndo);
  } else {
    primaryAction = f.wrote && !wroteBeforeBackup ? 'undo' : 'retry';
    secondaryUndo = (wroteBeforeBackup || Boolean(f.loaderKept && s.flow === 'install')) && canUndo;
    secondaryRetry = primaryAction === 'undo';
  }

  const startOver = f.startOver ? startOverSteps(s, frame) : undefined;
  const spoken = startOver?.steps.map((step) => step.replace(/\*\*|`/g, '')).join(' ');
  const announceBody = connectNotFound
    ? `${happened} ${notFoundSteps.winUsb ? `${t('winUsb.titleEmpty')} ` : ''}${notFoundSteps.step1} ${notFoundSteps.step2} ${notFoundSteps.step3}`.trim()
    : f.happened && fix
      ? [happened, fix, startOver?.title && tx(startOver.title), spoken].filter(Boolean).join(' ')
      : tx(f.body);

  return {
    connectNotFound,
    wroteBeforeBackup,
    primaryAction,
    secondaryUndo,
    secondaryRetry,
    secondaryChooseBackup,
    secondaryByHand,
    title: loaderCopyRefused ? t('failure.loaderCopy.title') : wrong?.looksLike ? t('wrongPanel.looksLike', { name: wrong.looksLike.name }) : tx(f.title),
    happened,
    fix,
    announceBody,
    ...(startOver ? { startOver } : {}),
    ...(wrong ? { wrongPanel: wrong } : {}),
    driver,
    driverOs,
    notFoundSteps,
    tips,
  };
}
