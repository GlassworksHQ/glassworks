// The wizard's state: which screen, the "your turn" sheet, progress, logs, and each setup phase's
// data. Every change goes through `reduce`; the rail, the stack, the plain log and the chip are
// derived from it by the selectors below, so a screen never keeps its own copy.
import type { DetectedFrame } from '@glassworks/frames/catalog';
import { LOADER_KEPT, LOADER_PUT_BACK, type AskKind, type BackupMeta, type Heard, type PartState, type PendingResetKind, type Phase, type Progress, type SerialStopWhy } from '@glassworks/kiln-core';
import { type PaneChanges, validHaUrl, type SetupState } from '@glassworks/setup-channel';
import type { Go } from '../components/Nav';
import { kilnText as t } from '../i18n/kiln';
import { cap } from '../i18n/made';
import { SET_UP, type SetUpStep } from './routes';
import type { SilentWords } from '../components/SilentUpdates';
import type { Diagnosis } from './diagnosis';
import type { AppPhase, AppSettings, GiveBackResult, KilnFrame, UndoDepth, UsbUndoLeft } from '@glassworks/kiln-core';

export type Flow = 'install' | 'undo';
/**
 * What an earlier step did to the panel: `written`, a run started writing; `apps`, the panel was (being)
 * given back to its own apps; `unknown`, this browser tab can't remember (its storage is blocked), so an
 * earlier page load may have done either.
 */
export type Changed = 'written' | 'apps' | 'unknown';
const OUTRANKS: Record<Changed, number> = { unknown: 0, apps: 1, written: 2 };
export type Screen = 'connect' | 'firing' | 'setup' | 'done' | 'undo' | 'undo-remove' | 'error';

export interface Network { ssid: string; rssi: number; secure: boolean }

export type { AppSettings };

/** What the setup step shows, one phase at a time (Glassworks over adb). */
export type Setup =
  /** `typical`: how long it usually takes, in the frame's words ("1–2 minutes"), where they say */
  /** `appNext`: the app may not be on the device yet, and going on installs it */
  | { phase: 'waiting'; note: string; typical?: string; appNext?: true }
  /**
   * The person leaves the rest of set-up for later. `written`: this install wrote the system just now, and the app is still to
   * come; without it, nobody knows what is on the device. `ending`: Kiln still lets go of a device it was looking at.
   */
  | { phase: 'later'; written?: true; ending?: true }
  /** `installing`: the app is going in; provision's AppPhases so far, the last one now */
  /** `apply`: the app is on already (a frame whose install put it on): the step applies the settings, no install */
  | { phase: 'settings'; installing?: AppPhase[]; error?: string; update: boolean; apply?: true; chosen?: AppSettings }
  | {
      phase: 'wifi';
      /** the panel is on Wi-Fi already (the app's setup state has an address); `ssid` when Android says which */
      on?: { ip: string; ssid?: string };
      /** the person chose to use another network than `on` */
      changing?: boolean;
      /** undefined while the panel scans */
      networks?: Network[];
      status: string;
      hint?: string;
      unreachable?: boolean;
      joining?: { ssid: string; step: 'sent' | 'join' | 'ok' | 'err'; error?: string; /** it never left this page */ unsent?: boolean };
      /** `lan`: on the panel's own page, over its setup channel (issue 197). Kiln's wizard sends it over USB. */
      over?: 'lan';
      /** Once sent on the panel's own page: what happens next, as this page can't see the outcome. */
      joinNote?: string;
    }
  /** signingIn: a sign-in window is open (Kiln's), or the page is leaving for the sign-in (the panel's setup page), and the panel isn't signed in yet */
  | { phase: 'ha'; ha: SetupState['ha']; note?: string; error?: string; busy?: boolean; signingIn?: boolean }
  | { phase: 'shards'; shards: NonNullable<SetupState['shards']>; error?: string; busy?: boolean }
  /** The Panes step: a switch per card the app offers (`SetupState.panes`), as the person set them. */
  | { phase: 'panes'; panes: NonNullable<SetupState['panes']>; error?: string; busy?: boolean; /** What the panel refused: asked for again, though it may have stored it. */ refused?: PaneChanges }
  | { phase: 'radio'; radio: SetupState['radio']; note: string; error?: string; busy?: boolean; /** The mode the panel was asked for and says it couldn't take. */ failed?: string }
  | { phase: 'radio-next'; plan: RadioPlan };

export interface RadioStep {
  title: string;
  body: string;
  kv?: [string, string, boolean?][];
  link?: string;
  /** the screen's one ember action: `link` as a button with this label (Finish is quieter then) */
  primary?: string;
  /** how to get what the step needs, under it */
  how?: { title: string; body: string; link: string; linkText: string };
}
export interface RadioPlan {
  title: string;
  lead: string;
  steps: RadioStep[];
  /** a way that isn't recommended (an older app's), behind "More help" */
  more?: RadioStep[];
}

export interface Failure {
  /** Fixed facts from the operation that failed, scoped to this attempt. */
  diagnosis?: Diagnosis;
  /** Only the backup saved by the install that stopped, never an older tab record. */
  backup?: DoneState['backup'];
  title: string;
  /** what happened and how to fix it, in one paragraph: for announcements and the failure report */
  body: string;
  /** the screen's two parts of `body` (explain.ts): what happened, then how to fix it, in its own callout */
  happened?: string;
  fix?: string;
  /** whether anything may have reached the panel's storage before it stopped */
  wrote: boolean;
  tips: [string, string][];
  raw: string;
  /** the rail step it failed on */
  at: number;
  /** true when Connect failed to find or open the device, so Failure shows recovery and driver help */
  connectHelp?: boolean;
  /** Show the frame’s recovery steps. Android is a wrong pick, MaskROM is a hint from an unanswered chip query. */
  startOver?: 'android' | 'maskrom' | 'again';
  /** The wait at the serial console stopped (kiln-core serial.ts): the frame's note on its adapter goes along. */
  serial?: SerialStopWhy;
  /** The chip a panel in its Loader named, when it isn't the chosen frame's and nothing was written (wrongChip.ts). */
  otherChip?: string;
  /** The chip and partition table of a panel whose layout isn't the chosen frame's, for the report: names, starts and sizes only. Nothing was written. */
  partitions?: string;
  /** Set when Keep or Install stopped for a waiting bootloader command in `misc` (no write, no restart). */
  pendingReset?: { kind: PendingResetKind; command: string };
  /** True when a flash temporary loader stayed on the panel because boot may not start. */
  loaderKept?: boolean;
  /** True when a RAM-only recovery connection (e.g. FEL/MaskROM) stayed open in this tab with no flash loader. */
  recoveryOpen?: boolean;
  /** Set when recovery-mode boot comparison stopped before writing (mismatch or unreadable installed boot). */
  bootCheckStop?: {
    kind: 'mismatch' | 'unreadable';
    installedSha256?: string;
    summary?: string;
    diffs?: readonly string[];
    /** True when a restore of this same backup stopped partway in this tab after writing had begun. */
    interrupted?: boolean;
    /** True when recovery mode (and any temporary loader) stayed open because boot may not start. */
    loaderKept?: boolean;
  };
}

export interface UndoBackupOption {
  id: string;
  /** ISO timestamp (or empty when unavailable). */
  created: string;
  firmware?: string;
  fileCount: number;
  /**
   * Present when this saved backup failed a check:
   * - `damaged`: checksum or size mismatch (disabled)
   * - `refused`: failed restorable checks (disabled)
   * - `unreadable`: browser storage read error (stays clickable to retry)
   */
  problem?: 'damaged' | 'refused' | 'unreadable';
}

export interface UndoState {
  /** where the backup comes from; undefined until one is chosen and checked */
  source?: 'browser' | 'file';
  inBrowser?: string;
  /** True when this browser holds at least one candidate backup record (stays true if a file is picked while loading). */
  hasBrowserBackups?: boolean;
  /** Currently selected browser backup id when `source === 'browser'`. */
  selectedId?: string;
  /** Date of the selected browser backup (ISO string or empty). */
  selectedDate?: string;
  /** Recorded firmware version of the selected browser backup, if known. */
  selectedFirmware?: string;
  /** Deduplicated browser backups (newest first); shown as a picker when 2+ or when damaged/unreadable. */
  browserBackups?: UndoBackupOption[];
  /** Browser backup currently being read and verified on pick (shows "Checking…" on that row). */
  checkingId?: string;
  /** True only when Kiln automatically picked the active browser backup (cleared on manual pick). */
  autoPicked?: boolean;
  /** One-sentence note when the newest saved backup was damaged, unreadable, or unusable so an older one was selected. */
  fallbackNote?: string;
  file?: string;
  ready: boolean;
  /** browser backups or a picked backup file are being checked */
  checking?: boolean;
  /** The depth picked on Undo; unset, the frame's first (`undoDepth`). */
  depth?: UndoDepth;
  /** The give-back over adb finished: the device is on its own apps again. Belongs to the panel; stays across backup picks. */
  appsBack: boolean;
  /** The controller step finished on this panel, even if app removal stopped afterward. */
  controllerRestored?: boolean; // false: removal went on, but nothing confirmed the controller
  /**
   * The radio may be written until `until` (ms since 1970), as far as Kiln knows: see RADIO_HOLD_MS. `wait`: the page says to
   * leave the panel on, so nothing on it may lead to recovery mode.
   */
  radioHold?: { until: number; wait: boolean };
  /** Verified outcome of the app step when `appsBack` is true (`'removed'` or `'disabled'`); undefined if skipped or failed. */
  appOutcome?: 'removed' | 'disabled';
  /** True once an Undo restore started writing boot after removal; survives retries until restored, install starts, or LOADER_PUT_BACK proves boot is whole. */
  bootWriteStarted?: boolean;
  /** True when browser storage holds an interrupted-restore fingerprint for this frame type (UI hint only; Loader's boot check still decides). */
  interruptedHint?: boolean;
  /** True when Connect was reached via "Go to recovery" from a saved interrupted-restore hint (refuse writing if Loader finds a whole boot). */
  resumingInterrupted?: boolean;
  /** Kept separately from transient USB messages when returning to backup selection. */
  removal?: UndoState['note'];
  /** The give-back also restarted the device into recovery mode itself (FrameCode `giveBack`'s `inRecovery`). */
  inRecovery?: boolean;
  /**
   * The give-back was tried on this panel, whatever came of it (no device picked, adb gone, the app still on).
   * Enough for "factory", whose reset removes what it couldn't. Opening Undo again only keeps `tried` when
   * `giveBackStarted` or `appsBack` is true (never a cancelled device list or an earlier skip).
   */
  tried?: boolean;
  /** True only once give-back actually started touching the panel (never on a cancelled device list or skip). */
  giveBackStarted?: boolean;
  /** Remove Glassworks was skipped on purpose (factory/no-wipe only), as opposed to tried and stopped short. */
  skipped?: boolean;
  /** Set when a waiting bootloader command in `misc` stopped Install or Undo: never send the user to Remove Glassworks. */
  resetWaiting?: true;
  /**
   * Set when the panel runs other firmware than the chosen backup's, by the version read over adb, or by the `kernel`.
   * `unknown`: nothing says either way, so the person is asked before Glassworks is removed.
   */
  firmwareMismatch?: { panel?: string; backup?: string; kernel?: true; matchingId?: string; unknown?: true };
  /** `link`: a way forward when undo here can't go on, e.g. undoing by hand */
  /** `usable`: an error that leaves the backup already in use ready, so Continue stays on. */
  /** `fits`: the saved backup `sub` offers, which the page names by its date instead of its id. */
  note?: { kind: 'busy' | 'ok' | 'err'; title: string; sub: string; link?: { href: string; text: string }; usable?: boolean; fits?: string };
  /** What the give-back couldn't confirm it put back (GiveBackResult `left`), for Done. */
  left?: readonly UsbUndoLeft[];
}

/**
 * Whether Android prepared the app for a fast start (issue 4769), read back once its job is through. `why`: the job gave up,
 * as the device was short of memory. `again`: the person had it done once more, so Done offers no further try.
 */
export interface FastStartState { state: 'checking' | 'yes' | 'no' | 'unknown'; why?: 'memory'; again?: true }

export interface DoneState {
  /** Boot verification alone cannot confirm the radio firmware. */
  radioWarning?: 'skipped' | 'unconfirmed';
  /** Remove Glassworks was skipped on a frame whose own launcher only that step turns back on: the maker's name. Done then says how to get it back, whether it is off or not. */
  launcherOff?: string;
  /** Undo's log on Done, for a frame whose Undo has more to tell than its parts (BackupPlan.erasesStorage). */
  showLog?: true;
  /** Settings Undo couldn't confirm are back as they were: named here. */
  left?: readonly UsbUndoLeft[];
  removal?: UndoState['removal'];
  title: string;
  /** What Undo gave back. An install's Done says what is left to do instead (Installed.tsx). */
  body?: string;
  /** What is left in Home Assistant after an install, as far as the app says. */
  ha?: DoneHa;
  /** The device's Manage page (`http://<address>:8099/`, #34), when the app on it has one: Done hands off to it. */
  managePage?: string;
  backup?: { name: string; info: string; hint: string; error?: string; diagnostic?: true; modified?: true };
  /** Whether the app's updates install by themselves, as read back from the device (issue 422). */
  updates?: SilentWords;
  /** The read-back's state (the key of [updates] in the frame's `silent`), so Done can say it in the page's language. */
  updatesState?: string;
  /** Apps left on the device that may take the screen from ours, by package (AppResult). */
  otherLaunchers?: string[];
  /** The home screen isn't Glassworks' yet. */
  homeLeft?: HomeLeft;
  /** The newer version of the app the device had already, which stayed. */
  keptNewer?: string;
  /** Whether the app opens fast, once Kiln knows; none when the install started no such job (Android 6), or after a reload. */
  fastStart?: FastStartState;
}

/**
 * Home Assistant on an install's Done. `left`: what is still to do, read live from the app. Without it, `added` says that
 * Home Assistant has the device; without both, an older app that doesn't say. `url`: its devices page.
 */
export interface DoneHa { left?: 'wifi' | 'sign-in' | 'add'; added?: true; signedIn?: boolean; url?: string }

/** The same as the app's setup state says it. */
export function doneHa(st: Pick<SetupState, 'ip' | 'online' | 'ha'>): DoneHa {
  const { added, signedIn, url } = st.ha;
  const left = !(st.online ?? !!st.ip) ? 'wifi' : added ? undefined : !signedIn ? 'sign-in' : added === false ? 'add' : undefined;
  return { ...(left ? { left } : {}), ...(added ? { added: true } : {}), signedIn, ...(url && validHaUrl(url) ? { url: `${new URL(url).origin}/config/integrations` } : {}) };
}

/** Why the home button doesn't open Glassworks. `held`: the app Android won't turn off for Kiln, by name; `opened`: the activity that opened instead. */
export interface HomeLeft { held?: string; opened?: string }

/** Set-up follows an install of the app alone: what it left undone, and whether Done was reached (`finished`). */
export interface AppInstall { homeLeft?: HomeLeft; finished?: true }

/** What an install's Done has left to do, in its order: the home screen, a backup that is only in this browser, then Home Assistant. */
export const stillLeft = (s: Pick<WizardState, 'done' | 'downloaded'>): ('home' | 'backup' | 'ha')[] => [
  ...(s.done?.homeLeft ? ['home' as const] : []),
  ...(s.done?.backup && `${s.downloaded}.zip` !== s.done.backup.name ? ['backup' as const] : []),
  ...(s.done?.ha?.left ? ['ha' as const] : []),
];

/**
 * Done's Silent updates words in the page's language: the read-back's state looked up in [silent], the display frame's
 * words (useDisplayFrame, the frame's words file over its English), else the words the session kept.
 */
export const shownUpdates = (d: DoneState, silent?: Record<string, SilentWords>): SilentWords | undefined =>
  (d.updatesState !== undefined && silent && Object.hasOwn(silent, d.updatesState) ? silent[d.updatesState] : undefined) ?? d.updates;

/** A backup a run in this tab saved: what Done offers. The serial stays in IndexedDB only. */
export type SavedBackup = Omit<BackupMeta, 'serial'>;

export interface Part { state: PartState; size?: number; sha256?: string; pct?: number }

export interface SetupOffers { panes: boolean; shards: boolean; dashboard: boolean }

/** Outcome of Connect's optional browser-assisted ADB reboot into Loader (`RecoveryMethod.action === 'adb-loader'`). */
export interface LoaderRestartState {
  phase: 'busy' | 'ok' | 'err';
  message?: string;
}

export interface WizardState extends Partial<SetupOffers> {
  flow: Flow;
  screen: Screen;
  /** `notPicked`: the browser's list closed with nothing picked, so the panel may not have been in it yet */
  ask?: { kind: AskKind; busy: boolean; error?: string; notPicked?: boolean };
  progress: { overall: number; phase: Phase; title: string; sub: string; started: number };
  /** Set while the device has to be switched on so Kiln can catch it, with what Kiln hears of it (kiln-core serial.ts). */
  heard?: Heard;
  /** a write was flashed and verified: from here on, a failure has changed the panel */
  wrote: boolean;
  /**
   * a write may have started: the first flash or verify progress. A failure from here on may have
   * changed the panel, even before any write is verified (explain.ts says so).
   */
  touched: boolean;
  /**
   * this attempt stopped before any main partition, and Kiln put back what its connect step wrote and read it back
   * (kiln-core's LOADER_PUT_BACK): `wrote` and `touched` are cleared, and `changed` is what it was when the run started.
   */
  putBack: boolean;
  /**
   * True when an Undo stop kept recovery mode (and any temporary loader) open so the panel stays reachable
   * while boot may not start (`kiln-core`'s `LOADER_KEPT`).
   */
  loaderKept: boolean;
  /** `changed` when this run started: what a put-back returns it to. */
  changedAtStart?: Changed;
  /**
   * an earlier step may have changed the panel, and no run has reached Done since: `written`, a run
   * started writing; `apps`, the panel was (being) given back to its own apps. Unlike `wrote` and
   * `touched`, which are this attempt's, a new attempt (go, start) keeps it, and the registry keeps it
   * for the browser tab across sessions: a later failure must not say nothing was written.
   */
  changed?: Changed;
  /**
   * The latest backup a run in this browser tab saved. Like `changed`, the registry keeps it for the tab
   * across sessions and reloads, so Done offers it after any session's set-up, not only the one that
   * installed.
   */
  backup?: SavedBackup;
  /** True once the current run saved its backup (so Firing can offer an early download without showing an older run's). */
  backupSavedThisRun?: boolean;
  /** The way into recovery mode chosen on Connect (KilnFrame.recoveryMethods), for its steps after a stop and on Try again. */
  recoveryMethod?: string;
  log: string[];
  parts: [string, Part][];
  setup: Setup;
  /** The id of the backup that was downloaded: until then, the only copy may be this browser's. */
  downloaded?: string;
  undo: UndoState;
  failure?: Failure;
  done?: DoneState;
  /** A clicked action is running; its buttons are off until it ends (Session.click). */
  busy?: string;
  /** A different dedicated frame detected over ADB before anything was written (shown in WrongFrameDialog). */
  wrongFrame?: DetectedFrame;
  /** The device that came back may not be the one set-up started on: `other`, it isn't; `unsure`, only the person can tell. */
  samePanel?: 'other' | 'unsure';
  /** Nothing shows that the frame's own install ran on the connected device, so set-up stopped. `app`: our app is on it. */
  needsInstall?: { app: boolean };
  /** Progress/result of Connect's optional WebUSB ADB reboot into Loader. */
  loaderRestart?: LoaderRestartState;
  /** True when the frame's release line has no stable release yet and Kiln will install its newest beta (issue 4902). */
  releaseBeta?: boolean;
}

export type Action =
  | { type: 'go'; screen: Screen; flow?: Flow }
  | { type: 'start'; flow: Flow; now: number }
  | { type: 'progress'; p: Progress }
  | { type: 'heard'; heard?: Heard }
  | { type: 'log'; line: string }
  | { type: 'partition'; part: string; state: PartState; info: Omit<Part, 'state'> }
  | { type: 'ask'; kind: AskKind }
  | { type: 'ask-busy' }
  | { type: 'ask-error'; error: string; notPicked?: boolean }
  | { type: 'ask-end' }
  | { type: 'setup'; setup: Setup }
  | { type: 'undo'; patch: Partial<UndoState> }
  | { type: 'recovery-method'; id: string }
  | { type: 'fail'; failure: Failure }
  | { type: 'done'; done: DoneState }
  | { type: 'busy'; busy?: string }
  | { type: 'changed'; by: Changed }
  | { type: 'backup'; backup: SavedBackup }
  /** The backup with this id went to the person's downloads. */
  | { type: 'downloaded'; id: string }
  /** A write this attempt had announced was refused before its first byte (kiln-core StorageNotErased). */
  | { type: 'nothing-written' }
  | { type: 'offered'; steps: SetupOffers }
  | { type: 'wrong-frame'; detected?: DetectedFrame }
  | { type: 'same-panel'; ask?: 'other' | 'unsure' }
  | { type: 'needs-install'; app: boolean }
  | { type: 'loader-restart'; state?: LoaderRestartState }
  | { type: 'release-beta'; beta: boolean };

export const LOG_LIMIT = 400;

export function initial(flow: Flow = 'install'): WizardState {
  return {
    flow,
    screen: flow === 'undo' ? 'undo' : 'connect',
    progress: { overall: 0, phase: 'boot', title: t('wizard.progress.starting'), sub: '', started: 0 },
    wrote: false,
    touched: false,
    putBack: false,
    loaderKept: false,
    log: [],
    parts: [],
    setup: { phase: 'waiting', note: '' },
    undo: { ready: false, appsBack: false, tried: false },
  };
}

export function reduce(s: WizardState, a: Action): WizardState {
  switch (a.type) {
    case 'go': {
      // `wrote` and `touched` are this attempt's. Leaving the Error screen (Try again, Undo) starts the
      // next attempt clean; `changed` keeps the panel's history.
      const left = s.screen === 'error' ? { wrote: false, touched: false, putBack: false, loaderKept: false } : {};
      return { ...s, ...left, screen: a.screen, flow: a.flow ?? s.flow, ask: undefined, heard: undefined, loaderRestart: undefined, needsInstall: undefined };
    }
    case 'recovery-method': return { ...s, recoveryMethod: a.id };
    case 'start':
      return {
        ...s, flow: a.flow, screen: 'firing', ask: undefined, heard: undefined, loaderRestart: undefined, wrote: false, touched: false, putBack: false, loaderKept: false, changedAtStart: s.changed,
        log: [], parts: [], failure: undefined, backupSavedThisRun: false,
        // an install changes what undo would give back: a give-back before it no longer counts
        ...(a.flow === 'install' ? { undo: { ready: false, appsBack: false, tried: false, ...(s.undo.resetWaiting ? { resetWaiting: true as const } : {}) } } : {}),
        progress: { overall: 0, phase: 'boot', title: t('wizard.progress.starting'), sub: '', started: a.now },
      };
    case 'progress': {
      // Progress never goes backwards, even when the flow's phases alternate.
      const overall = Math.max(s.progress.overall, Math.min(1, a.p.overall));
      // kiln-core reports flash and verify only from inside a write (flashVerified)
      const touched = s.touched || a.p.phase === 'flash' || a.p.phase === 'verify';
      return { ...s, touched, changed: touched ? 'written' : s.changed, progress: { ...s.progress, overall, phase: a.p.phase, title: a.p.title, sub: a.p.sub } };
    }
    case 'heard':
      return s.heard === a.heard ? s : { ...s, heard: a.heard };
    case 'log': {
      const log = [...s.log, a.line].slice(-LOG_LIMIT);
      // the temporary loader went back on, verified: this attempt left the panel as it found it, and it restarted into Android
      if (a.line.endsWith(LOADER_PUT_BACK)) {
        return {
          ...s,
          log,
          wrote: false,
          touched: false,
          putBack: true,
          changed: s.changedAtStart,
          undo: (s.undo.appsBack || s.undo.inRecovery || s.undo.bootWriteStarted || s.undo.resumingInterrupted)
            ? { ...s.undo, appsBack: false, inRecovery: false, bootWriteStarted: false, resumingInterrupted: false }
            : s.undo,
        };
      }
      if (a.line.endsWith(LOADER_KEPT)) {
        return {
          ...s,
          log,
          wrote: false,
          touched: false,
          loaderKept: true,
        };
      }
      const wrote = s.wrote || /(flashed|restored) and verified/.test(a.line);
      return { ...s, log, wrote, changed: wrote ? 'written' : s.changed };
    }
    case 'nothing-written':
      return { ...s, wrote: false, touched: false, changed: s.changedAtStart };
    case 'partition': {
      const was = s.parts.find(([p]) => p === a.part)?.[1];
      const part: Part = { ...was, ...a.info, state: a.state };
      const parts = was ? s.parts.map(([p, x]): [string, Part] => [p, p === a.part ? part : x]) : [...s.parts, [a.part, part] as [string, Part]];
      return { ...s, parts };
    }
    case 'ask':
      return { ...s, ask: { kind: a.kind, busy: false } };
    case 'ask-busy':
      return s.ask ? { ...s, ask: { ...s.ask, busy: true, error: undefined, notPicked: undefined } } : s;
    case 'ask-error':
      return s.ask ? { ...s, ask: { ...s.ask, busy: false, error: a.error, notPicked: a.notPicked } } : s;
    case 'ask-end':
      return { ...s, ask: undefined };
    case 'setup':
      return { ...s, screen: 'setup', setup: a.setup };
    case 'undo':
      return { ...s, undo: { ...s.undo, ...a.patch } };
    case 'fail':
      return {
        ...s,
        screen: 'error',
        ask: undefined,
        heard: undefined,
        failure: a.failure,
        ...(a.failure.pendingReset ? { undo: { ...s.undo, resetWaiting: true } } : {}),
      };
    case 'done':
      return {
        ...s,
        screen: 'done',
        ask: undefined,
        done: a.done,
        changed: undefined,
        // A finished restore belongs to that panel; clear give-back state so a second Undo for another panel starts fresh.
        ...(s.flow === 'undo' ? { undo: { ready: false, appsBack: false, tried: false } } : {}),
      };
    case 'busy':
      return { ...s, busy: a.busy };
    case 'backup':
      return { ...s, backup: a.backup, backupSavedThisRun: true };
    case 'downloaded':
      return { ...s, downloaded: a.id };
    case 'offered':
      return !!s.panes === a.steps.panes && !!s.shards === a.steps.shards && !!s.dashboard === a.steps.dashboard ? s : { ...s, ...a.steps };
    case 'wrong-frame':
      return { ...s, wrongFrame: a.detected, ask: undefined };
    case 'same-panel':
      return { ...s, samePanel: a.ask, ask: undefined };
    case 'needs-install':
      return { ...s, needsInstall: { app: a.app }, ask: undefined };
    case 'loader-restart':
      return { ...s, loaderRestart: a.state };
    case 'release-beta':
      return s.releaseBeta === a.beta ? s : { ...s, releaseBeta: a.beta };
    case 'changed': // a write outranks the apps, and both outrank not knowing
      return { ...s, changed: s.changed && OUTRANKS[s.changed] > OUTRANKS[a.by] ? s.changed : a.by };
  }
}

// ---- derived views ------------------------------------------------------------------------------

/** The rail's steps by flow, named in English (shown through useText). */
export const STEPS: Record<Flow, readonly string[]> = {
  install: [t('wizard.rail.panel'), t('wizard.rail.connect'), t('wizard.rail.install'), t('wizard.rail.setUp'), t('wizard.rail.done')],
  undo: [t('wizard.rail.backup'), t('wizard.rail.removeGlassworks'), t('wizard.rail.recovery'), t('wizard.rail.restore'), t('wizard.rail.done')],
};

export type RailMark = 'done' | 'now' | 'turn' | 'bad' | 'todo';

/** The rail's step for a screen; the picker (step 0 of an install) is its own page. */
export function railIndex(s: WizardState): number {
  if (s.screen === 'error') return s.failure?.at ?? 1;
  if (s.needsInstall) return 1; // the install is still to come
  const at: Record<Flow, Partial<Record<Screen, number>>> = {
    install: { connect: 1, firing: 2, setup: 3, done: 4 },
    undo: { undo: 0, 'undo-remove': 1, connect: 2, firing: 3, done: 4 },
  };
  return at[s.flow][s.screen] ?? 0;
}

/** Set up's own steps on the rail: routes.ts SET_UP, named. */
const setUpName = (step: (typeof SET_UP)[number]) => t(`wizard.rail.sub.${step}`);
const SET_UP_AT: Record<Setup['phase'], number> = { waiting: 0, later: 0, settings: 0, wifi: 1, ha: 2, shards: 3, panes: 4, radio: 5, 'radio-next': 5 };

export interface RailStep {
  name: string;
  mark: RailMark;
  /** during set-up, its own steps; `route` is the step's (routes.ts), for going back to it */
  sub?: { name: string; mark: RailMark; route: (typeof SET_UP)[number]; go?: Go }[];
  /** A done step the person can return to, and how (docs/design/kiln/navigation.md). Only while nothing runs. */
  go?: Go;
  /** A done step behind a write: no way back to it (the shell's `lock` says why). */
  lock?: boolean;
}

/**
 * Set up's own steps on the rail, marked by where set-up is: `steps`, the ones this frame's set-up has (the standard
 * flow's, less what the frame's data leaves out; standard.ts).
 */
export function setUpSub(setup: Setup, steps: readonly SetUpStep[] = SET_UP, dashboard = false): NonNullable<RailStep['sub']> {
  const at = SET_UP_AT[setup.phase];
  return SET_UP.map((route, j) => ({ name: dashboard && route === 'home-assistant' ? t('wizard.rail.sub.dashboard') : setUpName(route), route, mark: j < at ? 'done' as const : j > at ? 'todo' as const : 'now' as const }))
    .filter((x) => steps.includes(x.route));
}

/** The set-up steps this session shows: the frame's (`steps`, its data), Shards and Panes once the app offers them. */
export const setUpSteps = (s: Pick<WizardState, 'panes' | 'shards'>, steps: readonly SetUpStep[] = SET_UP): SetUpStep[] =>
  steps.filter((x) => (x !== 'panes' && x !== 'shards') || s[x]);

/** `steps`: the frame's set-up steps (standard/frame.ts). */
export function rail(s: WizardState, steps: readonly SetUpStep[] = SET_UP): RailStep[] {
  const now = railIndex(s);
  const all = s.screen === 'done';
  return STEPS[s.flow].map((name, i) => ({
    name,
    mark: all || i < now ? 'done' : i > now ? 'todo' : s.screen === 'error' ? 'bad' : s.ask ? 'turn' : 'now',
    ...(s.flow === 'install' && s.screen === 'setup' && !s.needsInstall && i === now ? { sub: setUpSub(s.setup, setUpSteps(s, steps), s.dashboard) } : {}),
  }));
}

/**
 * The rail of a frame whose install ran on its own screens (a device frame's page): those steps, done, then Set up
 * with the frame's set-up steps, and Done. An error here is set-up's.
 */
export function standardRail(s: WizardState, before: readonly string[], steps: readonly SetUpStep[]): RailStep[] {
  const names = [...before, t('wizard.rail.setUp'), t('wizard.rail.done')];
  const all = s.screen === 'done';
  const now = names.length - 2;
  return names.map((name, i) => ({
    name,
    mark: all || i < now ? 'done' : i > now ? 'todo' : s.screen === 'error' ? 'bad' : s.ask ? 'turn' : 'now',
    ...(s.screen === 'setup' && i === now ? { sub: setUpSub(s.setup, setUpSteps(s, steps), s.dashboard) } : {}),
  }));
}

/**
 * How many layers of the stack have set above Kiln's floor: 1 once the panel runs our installer, 2
 * once the new software is written, 3 with the app in, 4 when done.
 */
export function stackLevel(s: WizardState): number {
  const fired = s.progress.overall >= 0.6 || s.wrote ? 2 : s.progress.overall > 0 ? 1 : 0;
  switch (s.screen) {
    case 'done': return 4;
    case 'setup': return 3;
    case 'firing':
    case 'error': return fired;
    default: return 0;
  }
}

export interface Milestone { text: string; done: boolean }

const ORDER: Phase[] = ['boot', 'backup', 'patch', 'flash', 'verify'];

/** The plain log: what is done and what is happening, in words, not partition names. */
export function milestones(s: WizardState, panelName: string, writesLoader = false, proveOriginal = true): Milestone[] {
  const { overall, phase } = s.progress;
  // A writing connect step (e.g. RockUSB temporary loader) reports phase 'flash' while overall <= 0.05 so a failure
  // knows flash was touched, but visually it is still the loader step, not the final write step.
  const at = overall <= 0.05 ? 0 : ORDER.indexOf(phase);
  const restarting = overall >= 0.98;
  const backupSaved = at >= 2 || Boolean(s.backupSavedThisRun && s.backup && !s.backup.checkpoint);
  const rows: [string, boolean, boolean, string?][] = s.flow === 'undo'
    ? [
        [t('wizard.log.found', { short: panelName }), overall > 0, overall >= 0.01],
        [t('wizard.log.undo.started'), overall >= 0.01, at >= 3],
        [proveOriginal ? t('wizard.log.undo.restoring') : t('wizard.log.undo.restoringNeutral'), at >= 3, restarting],
        [t('wizard.log.restarting'), restarting, false],
      ]
    : [
        [t('wizard.log.found', { short: panelName }), overall > 0, overall >= 0.01],
        [writesLoader ? t('wizard.log.startedTemporary') : t('wizard.log.started'), overall >= 0.01, at >= 1],
        [backupSaved ? t('wizard.log.backedUp') : t('wizard.log.backingUp'), at >= 1, backupSaved],
        [t('wizard.log.prepared'), at >= 2, at >= 3],
        [t('wizard.log.writing'), at >= 3, restarting],
        [t('wizard.log.restarting'), restarting, false],
      ];
  return rows.filter(([, reached]) => reached).map(([text, , done]) => ({ text, done }));
}

/**
 * Every step of the firing, the ones still to come too, in plain present-tense words: the install screen's list
 * (components/Kit Progress). `done` and `reached` as milestones() has them.
 */
/**
 * Set-up's wait for the device's first start after the install, with how long it usually takes where the frame's words
 * say (`time.steps.first-boot`).
 */
export function firstStart(f: Pick<KilnFrame, 'time' | 'the' | 'short'>): Extract<Setup, { phase: 'waiting' }> {
  const the = f.the ?? `the ${f.short}`;
  const typical = f.time?.steps?.['first-boot'];
  return { phase: 'waiting', appNext: true, note: cap(t('wizard.firstStart', { the })), ...(typical ? { typical } : {}) };
}

/** `step`: the install flow's step a row belongs to, where it maps to one (installer.json), so its time can be said. */
export function firingSteps(s: WizardState, panelName: string, writesLoader = false, proveOriginal = true): { text: string; reached: boolean; done: boolean; step?: string }[] {
  const { overall, phase } = s.progress;
  // A writing connect step (e.g. RockUSB temporary loader) reports phase 'flash' while overall <= 0.05 so a failure
  // knows flash was touched, but visually it is still the loader step, not the final write step.
  const at = overall <= 0.05 ? 0 : ORDER.indexOf(phase);
  const restarting = overall >= 0.98;
  const rows: [string, boolean, boolean, string?][] = s.flow === 'undo'
    ? [
        [t('wizard.firing.find', { short: panelName }), overall > 0, overall >= 0.01],
        [t('wizard.firing.undo.start'), overall >= 0.01, at >= 3],
        [proveOriginal ? t('wizard.firing.undo.restore') : t('wizard.firing.undo.restoreNeutral'), at >= 3, restarting],
        [t('wizard.firing.restart'), restarting, false],
      ]
    : [
        [t('wizard.firing.find', { short: panelName }), overall > 0, overall >= 0.01],
        [writesLoader ? t('wizard.firing.startTemporary') : t('wizard.firing.start'), overall >= 0.01, at >= 1],
        [proveOriginal ? t('wizard.firing.backUp') : t('wizard.firing.backUpNeutral'), at >= 1, at >= 2],
        [t('wizard.firing.prepare'), at >= 2, at >= 3],
        [t('wizard.firing.write'), at >= 3, restarting],
        [t('wizard.firing.restart'), restarting, false, 'first-boot'],
      ];
  return rows.map(([text, reached, done, step]) => ({ text, reached, done, ...(step ? { step } : {}) }));
}

/** "68% · ~3 min": the estimate once there is enough to go on. */
export function eta(s: WizardState, now: number): string {
  const { overall, started } = s.progress;
  const pct = `${Math.floor(overall * 100)}%`;
  const elapsed = (now - started) / 1000;
  if (overall < 0.08 || overall >= 0.97 || elapsed < 20) return pct;
  const left = (elapsed / overall) * (1 - overall);
  return left > 90 ? t('wizard.eta.minutes', { pct, min: Math.round(left / 60) }) : left > 15 ? t('wizard.eta.underMinute', { pct }) : pct;
}

/** Whether leaving the page now could interrupt a write or an active Undo boot check (the leave-page warning). */
export const busyWriting = (s: WizardState) =>
  s.screen === 'firing' && (s.progress.phase !== 'boot' || (s.flow === 'undo' && s.progress.overall >= 0.05));

/** The app is going in, or its settings are: the device needs the cable and this page until that is through. */
export const installingApp = (s: WizardState) => s.screen === 'setup' && s.setup.phase === 'settings' && !!s.setup.installing;

/** An install wrote the system, and the panel is still to be picked for the app: nothing runs, but it isn't finished. */
export const waitingForPick = (s: WizardState) => !s.needsInstall && (s.ask?.kind === 'adb' || (s.screen === 'setup' && s.setup.phase === 'waiting' && !!s.setup.appNext && s.wrote));

/** Undo's depths for a frame, in the order Undo offers them (installer.json `wayBack.depths`). */
export const undoDepths = (frame: Pick<KilnFrame, 'wayBack'>): readonly UndoDepth[] => frame.wayBack?.depths ?? ['factory', 'keep'];

/** The depth Undo goes to: the one picked, else the frame's first. */
export const undoDepth = (u: Pick<UndoState, 'depth'>, frame: Pick<KilnFrame, 'wayBack'>): UndoDepth => {
  const offered = undoDepths(frame);
  return u.depth && offered.includes(u.depth) ? u.depth : offered[0]!;
};

/** Whether the frame offers a factory-reset depth that wipes user data. */
export const undoCanFactoryReset = (frame: Pick<KilnFrame, 'wayBack'>): boolean =>
  !!frame.wayBack?.wipe && undoDepths(frame).includes('factory');

/**
 * How long a radio stop counts. The frame agent writes the radio's firmware by itself, and recovery mode starts with the
 * panel unplugged, so after a stop that says it may be writing, or a restart that makes it try again, nothing leads there and
 * a lost connection is no sign of a dead panel. A radio that was read and is fine ends it; so does this time, as an agent can
 * repeat a harmless error forever and nobody may be locked in.
 */
export const RADIO_HOLD_MS = 5 * 60_000;
export const undoRadioHeld = (u: Pick<UndoState, 'radioHold'>): boolean => !!u.radioHold && Date.now() < u.radioHold.until;

/** Whether the Remove Glassworks step offers a skip/rescue path straight to recovery mode. A panel that may not start keeps it. */
export const undoCanSkipRemove = (u: Pick<UndoState, 'depth' | 'radioHold'>, frame: Pick<KilnFrame, 'wayBack'>): boolean =>
  (undoDepth(u, frame) === 'factory' || !frame.wayBack?.wipe) && !(undoRadioHeld(u) && u.radioHold?.wait);

export function removalNote(r: GiveBackResult, frame: KilnFrame): NonNullable<UndoState['note']> {
  const launcher = frame.undoLauncher;
  const active = r.app === 'running';
  if (!launcher || !r.launcher) {
    return { kind: active ? 'err' : 'ok', title: active ? frame.undo.giveBack.stillOn : frame.undo.giveBack.back, sub: r.note };
  }
  if (active) {
    const sub = r.adminRetained ? t('undo.result.admin', { launcher }) : t('undo.result.active', { launcher });
    return { kind: 'err', title: t('undo.result.running'), sub };
  }
  const title = r.app === 'disabled' ? t('undo.result.disabled') : t('undo.result.removed');
  const sub = r.launcher === 'enabled' ? t('undo.result.enabled', { launcher }) : t('undo.result.unknown', { launcher });
  return { kind: r.launcher === 'enabled' ? 'ok' : 'err', title, sub };
}

/** Only a deliberate skip or an already pending reset tells us the radio step was skipped. */
export function undoRadio(u: UndoState, frame: KilnFrame): DoneState['radioWarning'] | 'restored' {
  if (!frame.restoresControllerFirmwareOnRemoval) return undefined;
  if (u.controllerRestored ?? u.appsBack) return 'restored';
  return u.skipped || u.resetWaiting ? 'skipped' : 'unconfirmed';
}

export function undoDone(u: UndoState, frame: KilnFrame): DoneState {
  const skipped = u.skipped && !u.appsBack;
  const body = frame.undo[skipped ? 'factory' : undoDepth(u, frame)].restored;
  const radio = undoRadio(u, frame);
  const leftOver = u.appsBack && u.left?.length && undoDepth(u, frame) === 'keep' ? { left: u.left } : {};
  if (radio && radio !== 'restored') {
    return { title: t('undo.done.bootOnly'), body, radioWarning: radio, ...leftOver };
  }
  if (u.appsBack && u.removal) {
    return { title: t('undo.restored.title'), body: t('undo.result.restarting'), removal: u.removal };
  }
  return { title: t('undo.restored.title'), body, ...leftOver, ...(skipped && frame.launcherOffIfSkipped ? { launcherOff: frame.launcherOffIfSkipped } : {}) };
}

/** Whether Undo's Continue goes on to recovery mode: the give-back is behind it, as far as this depth needs. */
export const undoGivenBack = (u: Pick<UndoState, 'depth' | 'appsBack' | 'tried' | 'skipped' | 'resetWaiting' | 'radioHold'>, frame: Pick<KilnFrame, 'wayBack'>): boolean =>
  Boolean(u.resetWaiting) || u.appsBack || (!undoRadioHeld(u) && (!!u.skipped || (undoDepth(u, frame) === 'factory' && !!u.tried)));
