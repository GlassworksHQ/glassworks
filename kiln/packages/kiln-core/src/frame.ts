// What Kiln's engine knows of a frame: its words (design/installer.json `words`), its drawings, and the few steps of its
// real install only code can say. Each frame's installer package declares one (`kilnFrame`) and Kiln reads it through
// the frames registry (packages/frames), so Kiln names no frame (issue 621).
import type { PanelShell } from '@glassworks/adb';
import type { AppId, FastStartJob } from '@glassworks/app-adb';
import type { AskKind } from './flow';
import type { Devices } from './flow';
import type { Looks, PanelReader, VersionCheck } from './reader';
import type { LoaderDevice, Recipe, StepCredits } from './recipe';
import type { RecoveryData } from './recovery';
import type { UsbUndoLeft } from './usb';

/** Done's Silent updates block for one state: a word in the grants list's colours (y on, n neutral, w attention), and one line. */
export interface SilentWords { word: string; tone: 'y' | 'n' | 'w'; line: string }

export interface AskCopy { title: string; body: string; pick: string }

/**
 * The sheet's words for each ask. The pick after the write (`adb`) has no title of the frame's: the app and the rest of
 * set-up are still to come, and Kiln says so itself on every frame. The pick after a reconnect (`reconnect`) is Kiln's own too.
 */
export type FrameAsks = Record<Exclude<AskKind, 'adb' | 'reconnect'>, AskCopy> & { adb: Omit<AskCopy, 'title'> };

/** One way to put a device into recovery mode when a frame offers more than one (e.g. ADB vs. hardware bridge). */
export interface RecoveryMethod {
  id: string;
  title: string;
  detail: string;
  steps: string[];
  note?: { title: string; body: string; scope?: 'power' | 'cable' | 'recovery'; link?: { text: string; href: string } };
  /** Whether to show the frame's animated recovery diagram beside `steps` (defaults to false when methods are used). */
  showRecovery?: boolean;
  /** Optional browser-assisted action before Connect (`adb-loader` calls `Panel.rebootToLoader()` over WebUSB ADB). */
  action?: 'adb-loader';
  /** 0-based index of the first step in `steps` that requires Kiln to be open (used to place the browser handoff before it). */
  kilnFromStep?: number;
}

/**
 * Windows has no driver of its own for the device's recovery mode, and its own docs say so: a browser there doesn't
 * even list the device before WinUSB is put on it once with Zadig. Kiln then makes that a numbered step before Connect,
 * and the first thing to try after an empty list. `id`: the USB ID as Zadig shows it. `after`: what brings the device
 * back once Zadig is done, its steps into recovery mode again (none given) or only the USB cable (`replug`). `stops`: the
 * maker's program that needs the driver Zadig replaces, and no longer sees the device without it.
 */
export interface WinUsb { id: string; after?: 'replug'; stops?: string }

/** installer.json's `winUsb`, checked where it comes in. */
export function winUsb(w: unknown, path: string): WinUsb {
  const { id, after, stops } = (w ?? {}) as Record<string, unknown>;
  if (typeof id !== 'string' || !/^[0-9A-F]{4} [0-9A-F]{4}$/.test(id)) throw new Error(`installer.json ${path}.id: the USB ID as Zadig shows it, like 1234 ABCD`);
  if (after !== undefined && after !== 'replug') throw new Error(`installer.json ${path}.after: replug, or none`);
  if (stops !== undefined && (typeof stops !== 'string' || !stops)) throw new Error(`installer.json ${path}.stops: the program's name, or none`);
  return { id, ...(after ? { after } : {}), ...(stops ? { stops } : {}) };
}

/** What Kiln's screens say for a frame: its installer.json `words`. */
export interface FrameWords {
  name: string;
  short: string;
  /** how a sentence names it, with its article (`the panel`); `the <short>` when it doesn't say */
  the?: string;
  /** the app's name as people see it */
  app: string;
  photoAlt: string;
  /** The name the browser's USB list shows at each "your turn". */
  asks: FrameAsks;
  /** The device in recovery mode, as the browser lists it. */
  felPick: string;
  /** What the device calls itself in the browser's list when it has to be picked again, as people saw it. Never translated. */
  pickNames?: { reconnect?: string; fastboot?: string };
  drivers: { win: string; winHelp?: string; linux: string; winUsb?: WinUsb };
  help: { recovery: string; undo: string; undoCli?: string; drivers: string; learn: string; pendingReset?: string };
  /**
   * Undo's two depths (UndoDepth), and `giveBack`, the step before recovery mode that puts the device back on its own
   * apps over adb. `lede`: what the Remove screen tells the person; `giving`: while it runs; `back`: when it's done;
   * `stillOn`: when the maker's apps are back on but our app is still active.
   */
  undo: {
    controllerSkipped?: { verified: string; next: string };
    factory: { title: string; detail: string; restored: string };
    keep: { title: string; detail: string; restored: string };
    giveBack: { lede: string; giving: string; back: string; stillOn: string };
  };
  /** Done's Silent updates block, by the state `updates` reads. */
  silent: Record<string, SilentWords>;
  /**
   * How long things usually take, in words ("about 10 minutes"): `total`, the whole install, and `steps`, by the id of a
   * step in installer.json's install flow. Only what the frame's docs or measurements say: a step without one shows no time.
   */
  time?: FrameTimes;
  /**
   * Putting the device in recovery mode by hand, one physical step each, the action in `**bold**`. Connect numbers them
   * beside the drawing, to tick off. Without them, the drawing's chips alone.
   */
  recoverySteps?: string[];
  /** 0-based index of the first step in `recoverySteps` that requires Kiln to be open (used to place the browser handoff before it). */
  kilnFromStep?: number;
  /** Number of leading steps in `recoverySteps` needed to physically reach an internal USB port (shown before ADB Undo steps). */
  usbAccessSteps?: number;
  /** Step appended after `usbAccessSteps` on Undo step 2 to plug the internal USB cable in and let the panel boot normally. */
  usbConnectStep?: string;
  /** Optional hardware warning shown prominently on the Connect screen (e.g. a USB cable requirement or mains warning). */
  recoveryNote?: { title: string; body: string; scope?: 'power' | 'cable' | 'recovery'; link?: { text: string; href: string } };
  /**
   * What gives the device enough power for its first start, where a computer's USB port may not: only a way that is known to
   * work with the USB cable connected. `title` and `body`: the advice once it restarts. `before`: one line before that.
   */
  power?: { title: string; body: string; before: string };
  /** Optional troubleshooting note shown on the error screen only after Connect fails (e.g. Android "No command"). */
  recoveryHelp?: { title: string; body: string };
  /**
   * Optional selectable ways to enter recovery mode (e.g. USB debugging on older vendor firmware vs. a hardware
   * bridge for any version). The first entry is selected by default.
   */
  recoveryMethods?: RecoveryMethod[];
}

/** How long a frame's install usually takes (FrameWords `time`). `why`: where the times come from. */
export interface FrameTimes { total?: string; steps?: Record<string, string>; why?: string }

/** The app's install phases, as the frame's setUp reports them: the rows "Installing" shows. `apk`: the frame's name for which APK. */
export type AppPhase =
  | { step: 'apk'; apk: string; stage: 'copy' | 'install'; /** while copying, 0-100 */ pct?: number }
  | { step: 'home' }
  | { step: 'prefs' }
  | { step: 'start' };

/** What the person chose on the settings step: kept, so going back to the step shows them again. */
export interface AppSettings { locale?: string; timezone?: string; clock24: boolean; keyboard: boolean }

/**
 * What the frame's setUp tells the wizard back. `switched.wifi` lost: the Wi-Fi step asks for it again.
 * `otherLaunchers`: apps left on the device that may take the screen, by package; Done names them.
 * `keptNewer`: the device already had this newer version of the app, which stayed; Done says so.
 * `fastStart`: the job that has Android prepare the app for a fast start; Done looks at what came of it.
 */
export interface AppResult { ip?: string; switched?: { wifi: 'kept' | 'resent' | 'lost'; ssid?: string }; otherLaunchers?: string[]; keptNewer?: string; fastStart?: FastStartJob }

export interface GiveBackResult {
  app: 'removed' | 'disabled' | 'running';
  note: string;
  inRecovery?: boolean;
  /** A separate launcher enable step can fail or lose USB after the app is already gone. */
  launcher?: 'enabled' | 'unconfirmed' | 'not-tried';
  adminRetained?: boolean;
  /** Settings of the device's own that couldn't be confirmed as put back. They never stop Undo; Done names them. */
  left?: UsbUndoLeft[];
}

export class LauncherError extends Error {
  constructor(readonly app: 'removed' | 'disabled', cause: unknown) {
    super(cause instanceof Error ? cause.message : String(cause), { cause });
  }
}

/** The steps of the frame's real install only code can say, from its installer package (kiln.ts). */
export interface FrameCode {
  recipe: Recipe<string, unknown, AppResult, LoaderDevice>;
  /**
   * The frame's own USB, when its connect step isn't FEL and its install step isn't fastboot (installer.json `transport`
   * `rockusb`): the loader device the Connect click opens, and the installer link the device comes back as. Without it,
   * FEL and U-Boot's fastboot. `requestLoader` must call navigator.usb.requestDevice() before its first await.
   */
  usb?: FrameUsb;
  /** The read-only check of a version whose partition table Kiln doesn't know. Needs `usb.requestReader`. */
  versionCheck?: VersionCheck;
  /** The app on the device. */
  appId: AppId;
  /** False when the frame uses its existing keyboard and ships no keyboard APK. */
  offersKeyboard?: boolean;
  /**
   * Read-only Android system properties carrying the maker's firmware version text (checked in order, with
   * `ro.build.display.id` as fallback). Never device-unique (no serial or MAC).
   */
  firmwareProps?: readonly string[];
  /**
   * Properties only a boot image of ours fills in, for its images from before the loader set `ro.glassworks.frame.id`: what
   * shows that the install ran on a device that has one of those. Never one that stays once the original boot image is back.
   */
  olderInstallProps?: readonly string[];
  /** The recipe's setUp options from the person's settings. `confirm` asks the person; `onPhase` reports progress. */
  appOptions(s: AppSettings, confirm: (question: string) => boolean, onPhase: (p: AppPhase) => void): unknown;
  /** The Wi-Fi network the device is on, read-only. */
  wifiName(p: PanelShell, signal?: AbortSignal): Promise<{ ssid?: string }>;
  /** Whether updates install with nobody at the device: one of `updateStates`, and a line for the log. Read-only. */
  updates(p: PanelShell, signal?: AbortSignal): Promise<{ state: string; log: string }>;
  /** Every state `updates` can give: each needs its `words.silent`. */
  updateStates: readonly string[];
  /** Skipping Android also skips restoring the firmware of a separate controller. */
  restoresControllerFirmwareOnRemoval?: boolean;
  /**
   * The maker's name, on a frame whose first start turns the maker's own launcher off before Glassworks is on: only
   * giveBack turns it back on, so without it the restored device may have no home app. The step says when to skip it, and Done how to get the launcher back.
   */
  launcherOffIfSkipped?: string;
  /** Display name when the recipe reports launcher enablement separately. */
  undoLauncher?: string;
  /** True when `giveBack()` automatically restarts the panel into recovery mode (`inRecovery: true`). */
  rebootsToRecoveryOnRemoval?: boolean;
  /**
   * Undo's `keep` depth: the device's own apps back, ours removed or disabled. `inRecovery`: it also restarted the device
   * into recovery mode by itself (e.g. `reboot:bootloader` where that lands in the loader), so the person needn't.
   */
  giveBack(p: PanelShell, on: GiveBackProgress): Promise<GiveBackResult>;
}

/** Report controller recovery separately because app removal can still fail afterward. */
export type GiveBackProgress = (step: string, detail?: string, completed?: 'controller-restored' | 'controller-unconfirmed') => void;

/** A frame's own USB for the wizard (FrameCode `usb`). */
export interface FrameUsb {
  requestLoader(beforeOpen?: () => Promise<void>): Promise<LoaderDevice>;
  knownInstaller: Devices['knownFastboot'];
  requestInstaller: Devices['requestFastboot'];
  /** A connection that can only read, to the panel picked in this click (reader.ts). */
  requestReader?(looks: Looks, signal?: AbortSignal): Promise<PanelReader>;
}

/**
 * ?demo=… and tests only: what only the frame knows of its simulated device (its installer's sim.ts), the recipe with
 * its hardware steps faked and what it logs. Never part of the frame Kiln installs; the demo path takes it beside it.
 */
export interface FrameSim {
  /** A simulated device with its own partition formats can keep the same in-memory device across steps. */
  requestInstaller?: Devices['requestFastboot'];
  /** Stateful Android side of that same in-memory device for the interactive demo. */
  android?: () => Promise<PanelShell>;
  recipe: Recipe<string, unknown, AppResult, LoaderDevice>;
  /** A made-up panel of an unknown version for the read-only check, and the boot change it is tried with. */
  versionCheck?: { requestReader: NonNullable<FrameUsb['requestReader']>; patch: Parameters<VersionCheck['run']>[1]['patch'] };
  /** getprop answers on a device whose software is current */
  props: Record<string, string>;
  /** the technical log of an install, for ?demo=install */
  installLog: string[];
  /** Done's backup line, for ?demo=done */
  backupInfo: string;
  /** The cards its simulated app's Panes step shows (the app's own, each pane's title and line), for ?demo=panes */
  panes?: { id: string; title: string; detail: string; on: boolean }[];
}

/** A frame and its simulated device, for ?demo=… and tests. */
export interface DemoFrame { frame: KilnFrame; sim: FrameSim }

export interface KilnFrame extends FrameWords, FrameCode {
  id: string;
  recovery: RecoveryData;
  photo: { src: string; width: number; height: number };
  /** The outside work each install phase uses (ids from frame.json `credits`). */
  credits: StepCredits;
  /**
   * installer.json `apk`: the recipe asset that is the app, taken at run time from the newest release of `line` (one of
   * the frame's `releases`), never from the files staged with Kiln's deploy. A file staged under that name (a local
   * `npm run stage`) still wins, for testing a build before its release.
   */
  apk?: { line: string; asset: string; abi?: 'arm64-v8a' | 'armeabi-v7a' };
  /** installer.json `wayBack` for undo (`frameWayBack`). Without it, both depths, factory first, and no wipe. */
  wayBack?: UndoWayBack;
}

/** The fields of a wizard `KilnFrame` that come from `design/installer.json` (`words`, `wayBack`, `apk`). */
export type FrameInstallerData = FrameWords & Pick<KilnFrame, 'wayBack' | 'apk'>;

/** installer.json's `apk`, checked where it comes in. */
export function frameApk(a: unknown): NonNullable<KilnFrame['apk']> {
  const o = a as { line?: unknown; asset?: unknown; abi?: unknown } | undefined;
  if (typeof o?.line !== 'string' || !o.line) throw new Error('installer.json apk.line: missing');
  if (typeof o?.asset !== 'string' || !o.asset) throw new Error('installer.json apk.asset: missing');
  if (o.abi !== undefined && o.abi !== 'arm64-v8a' && o.abi !== 'armeabi-v7a') {
    throw new Error(`installer.json apk.abi: unknown ABI ${String(o.abi)}`);
  }
  return { line: o.line, asset: o.asset, ...(o.abi ? { abi: o.abi } : {}) };
}

/**
 * Every field a wizard `KilnFrame` reads from `design/installer.json` (`words`, `wayBack`, `apk`), checked together
 * so a frame's `kiln.ts` cannot forward one and omit another (#1560).
 */
export function frameFromInstaller(installer: unknown, silent: readonly string[]): FrameInstallerData {
  const o = installer as { words?: unknown; wayBack?: unknown; apk?: unknown } | undefined;
  return {
    ...frameWords(o?.words, silent),
    ...(o?.wayBack !== undefined ? { wayBack: frameWayBack(o.wayBack) } : {}),
    ...(o?.apk !== undefined ? { apk: frameApk(o.apk) } : {}),
  };
}

/** Undo's two depths: `keep` gives the device back to its own apps over adb first; `factory` restores alone. */
export type UndoDepth = 'factory' | 'keep';

/**
 * Undo as the frame's installer.json `wayBack` declares it. `depths`: the choices Undo offers, in order; the first is
 * the default. `wipe`: the partition that takes Android's bootloader message, so `factory` ends in the device's own
 * factory reset at its next start (kiln-core wipe.ts) instead of asking the person to do one.
 */
export interface UndoWayBack { depths: readonly UndoDepth[]; wipe?: { part: string } }

const DEPTHS: readonly UndoDepth[] = ['factory', 'keep'];

/** installer.json's `wayBack`, checked where it comes in, for a frame whose way back is `restore-backup`. */
export function frameWayBack(w: unknown): UndoWayBack {
  const o = w as { how?: unknown; depths?: unknown; wipe?: { part?: unknown } } | undefined;
  if (o?.how !== 'restore-backup') throw new Error('installer.json wayBack.how: restore-backup');
  const depths = o.depths;
  if (!Array.isArray(depths) || !depths.length || depths.some((d) => !DEPTHS.includes(d)) || new Set(depths).size !== depths.length) {
    throw new Error(`installer.json wayBack.depths: one or both of ${DEPTHS.join(', ')}, each once`);
  }
  if (o.wipe === undefined) return { depths };
  if (typeof o.wipe?.part !== 'string' || !o.wipe.part) throw new Error('installer.json wayBack.wipe.part: missing');
  if (!depths.includes('factory')) throw new Error('installer.json wayBack.wipe: only the factory depth wipes, and it isn\'t offered');
  return { depths, wipe: { part: o.wipe.part } };
}

const TONES = new Set(['y', 'n', 'w']);

/**
 * installer.json's `words`, checked where they come in: a missing or misspelt one fails the build and the tests, not a
 * screen. `silent`: the states the frame's `updates` gives, each of which needs its words.
 */
export function frameWords(w: unknown, silent: readonly string[]): FrameWords {
  const need = (o: unknown, path: string, keys: string[]) => {
    for (const k of keys) {
      const v = (o as Record<string, unknown> | undefined)?.[k];
      if (typeof v !== 'string' || !v) throw new Error(`installer.json words.${path}${k}: missing`);
    }
  };
  need(w, '', ['name', 'short', 'app', 'photoAlt', 'felPick']);
  const o = w as FrameWords;
  const asks = (w as { asks?: Record<string, unknown> }).asks;
  for (const k of ['fastboot', 'connect'] satisfies AskKind[]) need(asks?.[k], `asks.${k}.`, ['title', 'body', 'pick']);
  need(asks?.adb, 'asks.adb.', ['body', 'pick']);
  if ('title' in o.asks.adb) throw new Error('installer.json words.asks.adb.title: Kiln says itself that the install isn\'t finished there');
  if (o.power !== undefined) need(o.power, 'power.', ['title', 'body', 'before']);
  need(o.drivers, 'drivers.', ['win', 'linux']);
  if (o.drivers.winHelp !== undefined) need(o.drivers, 'drivers.', ['winHelp']);
  if (o.drivers.winUsb !== undefined) winUsb(o.drivers.winUsb, 'words.drivers.winUsb');
  need(o.help, 'help.', ['recovery', 'undo', 'drivers', 'learn']);
  if (o.help.undoCli !== undefined) need(o.help, 'help.', ['undoCli']); // none on a frame without tested steps by hand
  if (o.help.pendingReset !== undefined) need(o.help, 'help.', ['pendingReset']);
  need(o.undo?.factory, 'undo.factory.', ['title', 'detail', 'restored']);
  need(o.undo?.keep, 'undo.keep.', ['title', 'detail', 'restored']);
  need(o.undo?.giveBack, 'undo.giveBack.', ['lede', 'giving', 'back', 'stillOn']);
  if (o.undo.controllerSkipped) need(o.undo.controllerSkipped, 'undo.controllerSkipped.', ['verified', 'next']);
  for (const k of silent) if (!o.silent?.[k]) throw new Error(`installer.json words.silent.${k}: missing`);
  for (const [k, s] of Object.entries(o.silent ?? {})) {
    need(s, `silent.${k}.`, ['word', 'line']);
    if (!TONES.has(s.tone)) throw new Error(`installer.json words.silent.${k}.tone: one of y, n, w`);
  }
  if (o.time !== undefined) {
    if (o.time.total !== undefined) need(o.time, 'time.', ['total']);
    need(o.time.steps ?? {}, 'time.steps.', Object.keys(o.time.steps ?? {}));
  }
  if (o.recoverySteps !== undefined && (!Array.isArray(o.recoverySteps) || !o.recoverySteps.length || o.recoverySteps.some((x) => typeof x !== 'string' || !x))) {
    throw new Error('installer.json words.recoverySteps: one non-empty line per step');
  }
  if (o.kilnFromStep !== undefined) {
    if (!Number.isInteger(o.kilnFromStep) || o.kilnFromStep < 0 || !o.recoverySteps || o.kilnFromStep >= o.recoverySteps.length) {
      throw new Error('installer.json words.kilnFromStep: must be a valid index into recoverySteps');
    }
  }
  if (o.usbAccessSteps !== undefined) {
    if (!Number.isInteger(o.usbAccessSteps) || o.usbAccessSteps < 1 || !o.recoverySteps || o.usbAccessSteps > o.recoverySteps.length) {
      throw new Error('installer.json words.usbAccessSteps: must be a valid prefix length of recoverySteps');
    }
  }
  if (o.usbConnectStep !== undefined && (typeof o.usbConnectStep !== 'string' || !o.usbConnectStep)) {
    throw new Error('installer.json words.usbConnectStep: must be a non-empty string');
  }
  if (o.recoveryNote !== undefined) {
    need(o.recoveryNote, 'recoveryNote.', ['title', 'body']);
    const scope: unknown = o.recoveryNote.scope;
    if (scope !== undefined && scope !== 'power' && scope !== 'cable' && scope !== 'recovery') {
      throw new Error(`installer.json words.recoveryNote.scope: unknown scope ${String(scope)}`);
    }
    if (o.recoveryNote.link !== undefined) need(o.recoveryNote.link, 'recoveryNote.link.', ['text', 'href']);
  }
  if (o.recoveryHelp !== undefined) {
    need(o.recoveryHelp, 'recoveryHelp.', ['title', 'body']);
  }
  if (o.recoveryMethods !== undefined) {
    if (!Array.isArray(o.recoveryMethods) || !o.recoveryMethods.length) {
      throw new Error('installer.json words.recoveryMethods: at least one method');
    }
    const ids = new Set<string>();
    for (const [i, m] of o.recoveryMethods.entries()) {
      const p = `recoveryMethods[${i}].`;
      need(m, p, ['id', 'title', 'detail']);
      if (ids.has(m.id)) throw new Error(`installer.json words.recoveryMethods: duplicate id ${m.id}`);
      ids.add(m.id);
      if (!Array.isArray(m.steps) || !m.steps.length || m.steps.some((x) => typeof x !== 'string' || !x)) {
        throw new Error(`installer.json words.${p}steps: one non-empty line per step`);
      }
      if (m.note !== undefined) {
        need(m.note, `${p}note.`, ['title', 'body']);
        if (m.note.link !== undefined) need(m.note.link, `${p}note.link.`, ['text', 'href']);
      }
      const showRecovery: unknown = m.showRecovery;
      if (showRecovery !== undefined && typeof showRecovery !== 'boolean') {
        throw new Error(`installer.json words.${p}showRecovery: must be boolean`);
      }
      const action: unknown = m.action;
      if (action !== undefined && action !== 'adb-loader') {
        throw new Error(`installer.json words.${p}action: unknown action ${String(action)}`);
      }
      const kilnFromStep: unknown = m.kilnFromStep;
      if (kilnFromStep !== undefined && (typeof kilnFromStep !== 'number' || !Number.isInteger(kilnFromStep) || kilnFromStep < 0 || kilnFromStep >= m.steps.length)) {
        throw new Error(`installer.json words.${p}kilnFromStep: must be a valid index into steps`);
      }
    }
  }
  return o;
}
