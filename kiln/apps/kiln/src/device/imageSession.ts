// An image over fastboot, then Glassworks' first start over adb (issue 579), outside React: the engine's image flow
// for a frame that declares one (its `imageFlow`). The person picks an image: Glassworks, first and the default, or a
// community image. Each is a recipe of data (the frame's `imageFlow.recipes`) that this session runs step by step, inside
// Kiln's safety steps (kiln-core plan()). Kiln downloads every file through its download route and checks it against the
// release's SHA-256 before anything goes near the device. A download Kiln can't serve is Kiln's bug: the screen says
// so, with Try again and Report this, and never asks the person to download a file. Glassworks is built from the
// checked image by the frame's builder and finishes over adb with this browser's key; a community image goes on as its
// release has it. A device that runs Glassworks already can go through `keep` first (issue 580): Kiln reads Home
// Assistant's ESPHome key from the running app over adb and gives it back at the first start.
import { BACKUP_PREFIXES } from '@glassworks/frames/catalog';
import { UndoMeasurement } from '../report/undo';
import { AdbAuthTimeout, AdbBusy, pemToPkcs8, type PanelShell } from '@glassworks/adb';
import { apiKeyFingerprint, apiKeySocketUp, kioskVersion, q, readApiKey } from '@glassworks/app-adb';
import { askAdb, nothingPicked } from './adbAsk';
import { kilnText as t } from '../i18n/kiln';
import { imageFailure, InstallMeasurement } from '../report/installs';
import type { Stop } from '../report/tries';
import { cap as capText } from '../i18n/made';
import { pickedNothing } from './say';
import { backupError } from '../wizard/backupReason';
import { hostOs, usbRefusal, usbRefusalText } from '../wizard/explain';
import {
  ProxyError, RestoreRefused, WrongImage, adbKeyStep, cap, checkInPlace, checkRestorePoint, defaultImage, deviceFileState, fileStateAmong, imageFromLink, parseSparseWrites, plan, readNamedBackupZip, recordRestoreFiles, sha256Hex, sourceFile, systemKeyStep, wifiStep,
  type DeviceFrame, type FastbootLike, type FastbootReport, type FirstStart, type ImageFile, type ImageMaker, type ImageRecipe, type InPlaceCode, type NamedPart, type ReadBackFile,
  fittingOptions, optionsDiffer, readRestorePoint, recorded, restoreOptions, type ChangedByInstall, type KeptRestorePoint, type RestoreOption,
  type PlannedStep, type PrepareStep, type RestoredFile,
} from '@glassworks/kiln-core';
import { buildAgentPageUrl, type BluetoothLike } from './channels';
import { InPlaceReceiver, UnverifiedBundle, fallbackWords, fromHexString, hotspotUrls, inPlaceId, madeOf, memoryInPlaceStore, newSecret, restorePointZip, sameRestorePoint, toHexString, type InPlaceStore, type Received } from './inPlace';
import type { ReceiveChannel, ReceiveProgress, ReceiveStage } from './InPlaceScreens';


export type { ImageMaker };

export interface ImageDeps {
  frame: DeviceFrame;
  images: ImageMaker;
  /** Kiln's download route (the frame's `imageFlow.proxy`). None: every download fails, as a bug to report. */
  refract?: string;
  /** What this page can install, Glassworks first (the frame's `imageFlow.recipes`). */
  recipes?: readonly ImageRecipe[];
  /** The page's address query: `?image=<id>` opens that community image's install. */
  search?: string;
  /** The browser's device list for the device's fastboot, inside the click. */
  requestFastboot(): Promise<FastbootLike>;
  /**
   * The browser's device list for the device's adb, inside the click: after the first boot, and before the flash to
   * read Home Assistant's key (issue 580). Throws AdbAuthTimeout when the device hasn't let this browser's key in within
   * `authMs`: the frame's `timings.authMs` for the read before the flash, `firstStartAuthMs` for the first start's first try.
   * `onPicked`: called when the list closes on a device, before it lets the key in.
   */
  requestAdb(o?: { authMs?: number; onPicked?: () => void }): Promise<PanelShell>;
  /**
   * adb again on the device requestAdb picked, with no list: while the device is still starting it refuses this
   * browser's key (adbd answers before it reads the adb_keys in the new userdata), so Kiln asks again. Each call gives
   * up after `timings.authMs`, closing the device, so a key left pending can't hold the loop.
   */
  reopenAdb?(o?: { authMs?: number }): Promise<PanelShell>;
  /** Whether the last requestAdb picked a device: one that failed before the list (no key yet, no WebUSB) isn't retried. */
  adbPicked?(): boolean;
  /** How many times Kiln asks again, 5 s apart (default 60). */
  adbTries?: number;
  /** How long Kiln keeps asking, from the first refusal (default five minutes of the first start); each try gets what's left. */
  adbWindowMs?: number;
  /**
   * Whether this browser has flashed a device before, kept across visits (no secret: a flag). Only that browser's key
   * gets in over adb, so Continue opens the keep step for it (issue 580). None: never.
   */
  flashedHere?: { get(): boolean; set(): void };
  /**
   * Told when the tab starts and stops holding Home Assistant's key (issue 580), so the page can ask before it closes.
   * The session outlives its screen (Kiln's registry), so this follows the session, not the screen.
   */
  holdingKey?(on: boolean): void;
  /**
   * Prepares a connection with another key (PKCS#8): a community image's own published key, for its
   * `wifi-on` step. Called when the key is read; the connector it returns opens the browser's device
   * list inside the Connect click. Used for that one connection; never stored.
   */
  adbWithKey?(pkcs8: Uint8Array): () => Promise<PanelShell>;
  /** This browser's adb public key line, once loaded. */
  adbKey(): string | undefined;
  /** The app's APK (Glassworks' legacy build, from its release or a local file), checked by the page. */
  apk(): Uint8Array | undefined;
  /** Why there is no APK yet when it comes from the release (AppSession.releaseBlocked). */
  apkBlocked?(): string | undefined;
  /** The boot animation, when Kiln has one staged. */
  bootAnimation?(): Promise<Uint8Array | undefined>;
  /** The settings APK the frame's image starts with (its `imageFlow.assets.settings`), when Kiln has it staged: a first boot with nothing to tap. */
  settings?(): Promise<Uint8Array | undefined>;
  /** The framework overlay APK the frame's image starts with (its `imageFlow.assets.framework`), when Kiln has it staged. */
  framework?(): Promise<Uint8Array | undefined>;
  sleep?: (ms: number) => Promise<void>;
  /** A simulated device needs no wait for the app's socket. */
  simulated?: boolean;
  /**
   * Glassworks' first start is through: the standard flow takes the device from here (its App step first). The session
   * keeps what the first start found, for Done's lines about the home screen and Home Assistant's key.
   */
  handOver?(panel: PanelShell): void;
  /**
   * Where the install got to, kept for this browser tab across page loads (Kiln's resume after a reload, issue 621):
   * `written`, a write started; `flashed`, the device restarted into what was written and its first start is left.
   * None: a reload forgets.
   */
  progress?: DeviceProgress;
  /** What Kiln last read of a device's files on its way back over USB, kept across a reload. None: only while the page is open. */
  seen?: Seen;
  /**
   * An in-place recipe's storage (the frame's `storage.inPlaceDb`): its bundles and restore points, kept across visits.
   * None: kept in memory for this page load only (demos and tests).
   */
  inPlaceStore?: InPlaceStore;
  /** Web Bluetooth for the `receive` step (navigator.bluetooth by default; a simulated agent's in demos and tests). */
  bluetooth?: BluetoothLike;
  /** fetch for the agent's HTTP server on the local network (the page's by default). */
  agentFetch?: typeof fetch;
  /** The browser's local network permission, read before a LAN transfer. */
  localNetworkPermission?: () => Promise<PermissionState | null>;
  /** The staged assets an in-place stage needs (its `inPlace.assets`), each checked by its SHA-256. */
  stagedAssets?(names: readonly string[]): Promise<Record<string, Uint8Array>>;
  /** The stage's secret: this browser's in the app (browserStageSecret), a new one each run by default. */
  secret?(): Uint8Array;
  /** Bluetooth's stall watchdog for the receive step (tests shorten it). */
  bleStallMs?: number;
  /** The local network transfer's time limit (tests shorten it). */
  lanTimeoutMs?: number;
  /** How often the receive screen checks for the device's own Wi-Fi (tests shorten it). */
  hotspotPollMs?: number;
}

/**
 * A device install's mark across page loads (ImageDeps `progress`, AppDeps `progress`). `image`: the recipe it wrote. An
 * in-place recipe's: `staged`, the device restarted into its setup agent (with the run's `secret`, kept in this tab only
 * until the bundle is in, and the device's `serial`); `received`, the bundle is in this browser (`serial`, `digest`),
 * and `wrote`, the files of its second fastboot session already written, so a reload doesn't write them again; `bundle`,
 * the SHA-256 of the whole bundle those writes were built from, so a resume builds the rest from the same blocks;
 * `began`, the writes started (finished or not), so a lost bundle after one of them offers the way back. `staged` is set
 * once the stage's write is done, before its restart. `flashed` keeps the `serial` and the bundle's `digest`, so the app
 * installs on the device that was written and its way back finds this run's restore point, and `readBack`, the files
 * the writes changed (the frame's build said), which Kiln reads back over adb before the app's install, after a reload
 * too. `undo`: its way back has
 * started writing (`serial`, the device it writes; `digest`, the restore image's SHA-256; `restore`, where this browser
 * keeps that restore point, if it could), so a reload or a retry goes on with the same way back on the same device,
 * never with the install it is undoing.
 */
export type ProgressMark = { at: 'written' | 'flashed' | 'staged' | 'received' | 'undo'; image?: string; secret?: string; serial?: string; digest?: string; bundle?: string;
  wrote?: string[]; began?: string[]; restore?: { serial: string; digest: string }; readBack?: ReadBackFile[];
  /** `received`, `flashed`: the restore point of this run, as this browser keeps it (InPlaceStore putRestore: another of the same services.jar can sit beside it). */
  point?: string;
  /** `staged`: the device's own Wi-Fi was gone (the frame's `ownWifiGone`), so its agent got the person's network. */
  noOwnWifi?: boolean;
  /** `staged`, with `noOwnWifi`: the device's address on that network before the restart (the frame's `lanAddress`). */
  lanHost?: string };
const MARKS: readonly ProgressMark['at'][] = ['written', 'flashed', 'staged', 'received', 'undo'];
export interface DeviceProgress { get(): ProgressMark | undefined; set(m: ProgressMark | undefined): void }

/**
 * A file Kiln read over USB on the way back: `path` was `sha256` ('' when it was gone). `unplaced`: an install made it of
 * one of these originals (their SHA-256), but no restore point here records where that install put it. `elsewhere`:
 * nothing says that it was this device; it may have been another one.
 */
export interface SeenFile { path: string; sha256: string; unplaced?: string[]; elsewhere?: true }
/**
 * What was last read on one device. Which one, only its restore points say (`points`, each by restorePointId), when they
 * are here: never its serial, nor its hash. No `files`: its system was written since, which outdates older ones that
 * nothing told apart from it.
 */
export interface SeenDevice { points: string[]; files: SeenFile[] }
export interface Seen { get(): readonly SeenDevice[]; set(l: readonly SeenDevice[]): void }
const memorySeen = (): Seen => { let l: readonly SeenDevice[] = []; return { get: () => l, set: (x) => { l = x; } }; };
const strings = (x: unknown): x is string[] => Array.isArray(x) && x.every((y) => typeof y === 'string');
const isSeen = (x: unknown): x is SeenDevice => {
  const { points, files } = (x ?? {}) as Partial<SeenDevice>;
  return strings(points) && Array.isArray(files) && files.every((f) => typeof f?.path === 'string' && typeof f.sha256 === 'string' && (f.unplaced === undefined || strings(f.unplaced)) && (f.elsewhere === undefined || f.elsewhere === true));
};

/**
 * Seen in the tab's sessionStorage under `key`, and in memory where a browser blocks it. After a write that failed (no
 * room, say) the stored list is older than what was seen since, so memory counts until one works again. The older list
 * stays for a reload: it only ever rules a restore point out.
 */
export function sessionSeen(key: string): Seen {
  const here = memorySeen();
  let behind = false;
  return {
    get: () => {
      if (behind) return here.get();
      try {
        const v: unknown = JSON.parse(sessionStorage.getItem(key) ?? 'null');
        return Array.isArray(v) && v.every(isSeen) ? v : here.get();
      } catch { return here.get(); }
    },
    set: (l) => { here.set(l); try { if (l.length) sessionStorage.setItem(key, JSON.stringify(l)); else sessionStorage.removeItem(key); behind = false; } catch { behind = true; } },
  };
}

/** A mark in the tab's sessionStorage under `key`; a browser that blocks it forgets, as a reload without storage does. */
export function sessionProgress(key: string): DeviceProgress {
  return {
    get: () => {
      try {
        const v = JSON.parse(sessionStorage.getItem(key) ?? 'null') as ProgressMark | null;
        return v && MARKS.includes(v.at) ? v : undefined;
      } catch { return undefined; }
    },
    set: (m) => { try { if (m) sessionStorage.setItem(key, JSON.stringify(m)); else sessionStorage.removeItem(key); } catch { /* storage off */ } },
  };
}

/** `image`: Glassworks' download and settings; `download`: a community image's. */
/** `done`: a community image's end (Glassworks' is the standard flow's Done). */
/** An in-place recipe's: `receive`, the bundle from the device's agent; `restore-point`, kept before any system write; `undo`, its way back. */
export type ImageScreen = 'choose' | 'image' | 'download' | 'keep' | 'fastboot' | 'confirm' | 'working' | 'adb' | 'done' | 'error' | 'receive' | 'restore-point' | 'undo';
export type WorkStep = PrepareStep | 'system-key' | 'adb-key' | 'wifi' | 'flash-system' | 'flash-userdata' | 'restart' | 'first-boot' | 'hand-back' | 'wifi-on'
  | 'stage' | 'in-place' | 'app-install';

/** The receive step's screen (InPlaceScreens ReceiveScreen). */
export interface ReceiveView {
  stage: ReceiveStage;
  channel: ReceiveChannel | null;
  progress: ReceiveProgress | null;
  /** The agent's own page, where the bundle can be downloaded by hand. */
  pageUrl: string | null;
  /** `pageUrl` is the device's address from before the restart (the frame's `lanAddress`), not one the agent gave. */
  pageGuessed?: boolean;
  /** Why Kiln moved to another channel, said calmly. */
  fallback: string | null;
  error: string | null;
  bluetooth: boolean;
  /** The device's own Wi-Fi network, when it opens one (the frame's `hotspot`): the person joins it for the transfer. */
  network: string | null;
  /** Whether the agent answers on that network: this computer has joined it. */
  joined: boolean;
  /** Why the last try over that network failed: the browser blocked the local network, or nothing answered. */
  wifiFailed?: 'lna-denied' | 'unreachable';
}

/** The restore point's screen (InPlaceScreens RestorePointScreen). */
export interface RestoreView {
  status: 'saving' | 'verifying' | 'ready' | 'error'; digest: string | null;
  /** The person confirmed the copy is saved on this computer (this run, or before a reload): Continue opens. */
  downloaded: boolean;
  /** The copy was handed to the browser as a download; the browser can't say it landed, so the person confirms it. */
  offered?: boolean;
  error: string | null; filename: string;
  /** This browser has no room for it. Nothing older was deleted to make some. */
  full?: boolean;
  /**
   * It doesn't hold the original system: Glassworks was on the device already. `kept`: this browser has the original's
   * restore point too, and the way back uses that one; `missing`: it doesn't.
   */
  notOriginal?: 'kept' | 'missing' | 'partly';
}

/** A restore point as the way back knows it: `key`, where this browser keeps it (none for a zip the person picked). */
type BadRestore = { why: string; error: unknown; sums?: Record<string, string>; digest?: string };
type KnownRestore = KeptRestorePoint & { key?: { serial: string; digest: string }; device?: string; saved?: string };

/** The way back from an in-place install (installer.json `wayBack.how` restore-blocks). */
export interface UndoView {
  at: 'start' | 'fastboot' | 'working' | 'error' | 'restart-error' | 'startup' | 'done';
  /** Where the restore point comes from: this browser, or a zip the person picked. None yet: neither. */
  source?: 'browser' | 'file';
  fileName?: string;
  /** Kiln restarted the device into fastboot over adb. */
  restarted?: boolean;
  error?: string;
  /** Nothing here Kiln can go back with: the person picks a zip. */
  needs?: 'first';
  /** What the device has after it, when that isn't its whole original system: all but another file of it (`partly`), or an earlier install's system (`changed`). */
  kind?: 'partly' | 'changed';
  /** Several restore points Kiln could write, which differ (`differ`, optionsDiffer): the device's files decide over USB, or the person does. `chosen`: which one. */
  options?: readonly { made: string; kind: 'original' | 'partly' | 'changed' }[];
  differ?: ReturnType<typeof optionsDiffer>;
  chosen?: number;
  /** The device's files fit every one of the options, so only the person can choose. */
  fitAll?: boolean;
  /** Another restore point of this device can't be read or isn't whole: it could say that the system was replaced, so Kiln goes on where it can compare the device's files, or once the person took the `risk`. */
  blocked?: boolean;
  /** Why this browser couldn't list its restore points. The picked zips go on without them, `blocked`: another one could be among them. */
  unlisted?: string;
  /** `blocked` by one that holds, or may hold, the same first file: over USB nothing tells them apart, so only its zip lifts that there. */
  onlyZip?: boolean;
  risk?: boolean;
  /** Read over USB, the device has a file this restore point's system doesn't record (`unknown`: not written, by the buttons only once the person took the `risk`), or an install's whose place none records (`unplaced`). `name`: the file. `elsewhere`: Kiln can't tell whether it read it on this device or on another. */
  misfit?: { why: 'unknown' | 'unplaced'; name: string; elsewhere?: true };
  /** It goes on with a stopped install's own restore point's system: that one recorded the device right before the write. */
  run?: boolean;
  /** The connected device isn't the one the page was about: this is its own restore point, which nobody has looked at yet. */
  switched?: boolean;
  /** The restore point holds no copy of a file an install can change, and Kiln hasn't looked at the device's. */
  bare?: boolean;
  /** Kiln compared the device's files with the restore point, over adb. */
  compared?: boolean;
  /** `changed`: the person said they know that it isn't the original system. */
  understood?: boolean;
  /** Kiln is still reading this browser's restore points or the zip just picked, or comparing them with the device's files. */
  checking?: boolean;
  /** The zip the person picked is a later install's: Kiln recognizes the device's files by it, and restores the original. */
  helped?: boolean;
  /** This browser couldn't keep the picked zip (no room, say): the person holds the only copy, so the page says to keep it. */
  notKept?: boolean;
  /** A check before the first write found the restore point doesn't fit: why. Nothing was written (restore.ts). */
  refused?: string;
  x?: number;
}
/**
 * Home Assistant's ESPHome key across a reflash (issue 580): read from the running app before the flash, given back at the
 * first start. The key itself never goes in the state or the log, only its 4-hex fingerprint; the session holds it in
 * memory until the hand-back.
 */
export type KeyStep =
  /** 0: Glassworks answers over USB, 1: the key is read, 2: the device restarts into fastboot */
  | { state: 'reading'; at: 0 | 1 | 2 }
  /** read, and the device is restarting into fastboot */
  | { state: 'held'; fingerprint: string }
  /** the app answered with no key (Home Assistant hasn't added this device), or no Glassworks: nothing to keep */
  | { state: 'none' }
  /**
   * no adb (another browser installed it, or it doesn't start), or an app from before the hand-over. `restarted`: Kiln
   * restarted an old app's device into fastboot itself
   */
  | { state: 'unreachable'; why: 'no-adb' | 'old-app'; app?: string; restarted?: boolean }
  /** after the first start */
  | { state: 'handed'; fingerprint: string }
  | { state: 'refused'; fingerprint: string };


/**
 * One file of the picked image. `error`: Kiln's route couldn't serve it; `bad`: the bytes came but
 * aren't the release's (deleted). Both are Kiln's bug, never the person's.
 */
export interface FileCheck { name: string; size: number; state: 'waiting' | 'downloading' | 'ok' | 'bad' | 'error'; progress: number; error?: string }

export interface ImageState {
  screen: ImageScreen;
  /** An earlier page load wrote to the device (its `progress` says): the screens say so, and nothing claims it is untouched. */
  changed?: boolean;
  /** The picked image's id. */
  picked: string;
  /** The community images are shown on the choice. */
  open: boolean;
  /** The choice was opened from this image's way back. */
  from?: string;
  /** Arrived by `?image=<id>`: no choice step. */
  link: boolean;
  /** The picked image's files, in the order its recipe downloads them. */
  files: FileCheck[];
  /** A community image's Wi-Fi, saved in its userdata (Glassworks' Wi-Fi is set-up's, after the first start). */
  wifi: { ssid: string; password: string };
  fastboot?: FastbootReport;
  connecting?: boolean;
  connectError?: string;
  /** A device is picked and hasn't let this browser in yet: it is still starting, and Kiln waits and asks again. */
  adbWaiting?: boolean;
  understood: boolean;
  work?: { step: WorkStep; x: number };
  firstBoot?: FirstStart;
  key?: KeyStep;
  /** A community image's Wi-Fi: `saved` once the network is in its userdata, then `on` or `unconfirmed` after wifi-on. */
  communityWifi?: 'saved' | 'on' | 'unconfirmed';
  /** build zeros as RAW blocks: the retry for a bootloader that refused a FILL chunk */
  noFill?: boolean;
  /** the HOME fix on Done is running */
  fixing?: boolean;
  /** the device took the restart into fastboot over adb (restartToFastboot): Connect next */
  restarted?: boolean;
  /** the error came while writing: offer the retry without FILL */
  flashFailed?: boolean;
  /** the error came at a community image's wifi-on, after it was installed: offer Connect again, not a reinstall */
  wifiOnFailed?: boolean;
  /** An in-place recipe's fastboot session: 1 for the stage, 2 for the install after the bundle is in. */
  round?: 1 | 2;
  receive?: ReceiveView;
  /** The bundle came over the device's own Wi-Fi: the next screen says this computer can go back to its usual network. */
  leftHotspot?: boolean;
  restorePoint?: RestoreView;
  undo?: UndoView;
  /** An in-place install's Start over, asked: the screen shows what it resets before it does (startOver). */
  startingOver?: boolean;
  /**
   * This page load opened on an earlier one's mark (a reload, the tab reopened): the resume screen shows over the step
   * it resumes on, until Continue or another screen (docs/design/kiln/navigation.md).
   */
  resumed?: ProgressMark['at'];
  /**
   * An in-place install stopped because this browser no longer has its bundle: `restart` while nothing of its second
   * session is written (Try again starts the install over), `restore` once something is (the way back, on the restore point).
   */
  bundleLost?: 'restart' | 'restore';
  /**
   * An in-place install's read back after its restart found a file that isn't what Kiln wrote: the system didn't take
   * the change. Nothing was installed; the way back is the one way on.
   */
  notTaken?: boolean;
  error?: string;
  /** what the error was a stop of, for its private report */
  stopped?: Stop;
  log: string[];
}

/** The person went on to fastboot by hand while the keep step's read ran. */
class Skipped extends Error {}
/** An in-place install's read back after its restart: a file isn't what Kiln wrote. */
class NotTaken extends Error {}

/** How long one file's read back over adb may take before Kiln counts it unreadable (a 2.4 MB file takes about a second). */
const READ_BACK_MS = 60_000;

/** `p.pull(path)` with a deadline: a device that stops answering is an error after `ms`, not a wait forever. */
async function pullWithin(p: PanelShell, path: string, size: number | undefined, ms: number): Promise<Uint8Array> {
  const c = new AbortController();
  const stalled = new Promise<never>((_, reject) => c.signal.addEventListener('abort', () => reject(c.signal.reason), { once: true }));
  const timer = setTimeout(() => c.abort(new Error(`no answer in ${Math.round(ms / 1000)} s`)), ms);
  try {
    return await Promise.race([p.pull!(path, { signal: c.signal, ...(size !== undefined ? { maxBytes: size } : {}) }), stalled]);
  } finally {
    clearTimeout(timer);
  }
}
/** An in-place install's bundle that this browser no longer has (or no longer the same one): it can't be built from again. */
class BundleLost extends Error {}

/**
 * One adb command with a stall watchdog: a device that stops answering ends in an error after `ms`, not a wait forever
 * (Kiln's engine contract). The command's stream is closed through the signal.
 */
export async function within(p: PanelShell, cmd: string, ms: number, the: string): Promise<{ out: string; code: number }> {
  const c = new AbortController();
  const stalled = new Promise<never>((_, reject) => c.signal.addEventListener('abort', () => reject(c.signal.reason), { once: true }));
  const timer = setTimeout(() => c.abort(new Error(`${the} didn't answer \`${cmd}\` in ${Math.round(ms / 1000)} s`)), ms);
  try {
    return await Promise.race([p.run(cmd, c.signal), stalled]);
  } finally {
    clearTimeout(timer);
  }
}

/** `p` with each shell command bounded by the frame's `readMs` (its stall watchdog), for reads that pass no signal of their own. */
function bounded(p: PanelShell, f: DeviceFrame): PanelShell {
  return {
    run: (cmd, signal) => (signal ? p.run(cmd, signal) : within(p, cmd, f.timings.readMs, f.the)),
    push: (path, data, mode) => p.push(path, data, mode),
    ...(p.openStream ? { openStream: (service: string) => p.openStream!(service) } : {}),
    ...(p.pull ? { pull: (path: string, o?: { maxBytes?: number }) => pullWithin(p, path, o?.maxBytes, READ_BACK_MS) } : {}),
  };
}

/** The device's board, read over adb before Kiln reads from it or restarts it: anything else isn't this frame. */
async function checkBoard(p: PanelShell, f: DeviceFrame): Promise<void> {
  const board = (await bounded(p, f).run('getprop ro.board.platform')).out.trim();
  if (board !== f.board) throw new Error(board ? t('image.error.board', { the: f.the, board, need: f.board }) : t('image.error.boardUnknown', { the: f.the, need: f.board }));
}

/** A restore point's own name for itself: when it was made and what it writes, the same for the copy this browser keeps and its zip. Not from its manifest, which holds the serial's hash. */
const restorePointId = async (p: KnownRestore) => sha256Hex(new TextEncoder().encode([p.made, ...await Promise.all(p.files.filter((f) => f.filename.endsWith('.sparse')).map((f) => sha256Hex(f.data)))].join('\n')));

/** A file's name, for the sentences. */
const nameOf = (path: string) => path.slice(path.lastIndexOf('/') + 1) || path;

const waiting = (r: ImageRecipe): FileCheck[] => r.files.map((f) => ({ name: f.name, size: f.size, state: 'waiting', progress: 0 }));

export class ImageSession {
  readonly undoStats = new UndoMeasurement();
  readonly recipes: readonly ImageRecipe[];
  state: ImageState;
  private listeners = new Set<() => void>();
  private fb?: FastbootLike;
  private panel?: PanelShell;
  /** What Kiln made (no prototype: a recipe's names never meet Object's own) */
  private made: Record<string, Blob> = Object.create(null);
  private runs = 0;
  /** A connector with a community image's published adb key, checked, held in memory for its wifi-on step only. */
  private imageConnect?: () => Promise<PanelShell>;
  /** Bumped when the picked image or the way to it changes: a fastboot check started before then is ignored. */
  private selected = 0;
  /** Home Assistant's ESPHome key from before the flash (issue 580). A secret: never in the state, the log or an error */
  private apiKey?: string;
  /** an old app's device, connected, for its restart into fastboot */
  private running?: PanelShell;
  /** The keep step's read in progress: skipKeep bumps `gen`, and the read then lets go of `p` and changes nothing */
  private read: { gen: number; p?: PanelShell; got?: { key: string; fingerprint: string } } = { gen: 0 };
  /** An in-place recipe's run: where it pauses for the person (an index into writes()), and what it holds meanwhile. */
  private cursor?: number;
  /** The stage's secret: in this tab only, until the bundle is in. Never in the state, the log or an error */
  private secret?: Uint8Array;
  /** A bundle that failed only its signature, waiting on the person's Continue anyway. */
  private unverified?: UnverifiedBundle;
  /** The device's fastboot serial: the bundle, the second session and the app's install must be the same device's. Never in the log */
  private serial?: string;
  /** `sha256`: the whole bundle's, checked again when a resume reads it back out of storage. */
  private bundle?: { bytes?: Uint8Array; digest: string; sha256?: string; extents?: readonly { physical: number; length: number }[] };
  private restore?: { files: NamedPart[]; partition: string; sparse: string };
  /** An in-place run's second-session files written so far (the `received` mark's `wrote`): a resume skips them. */
  private wrote = new Set<string>();
  /** The planned step that stopped with an error: Try again runs it again, not the one after it. */
  private stoppedAt?: number;
  /** The receive attempt running now: Cancel, or a newer attempt, aborts it, and nothing it finishes counts after that. */
  private receiving?: AbortController;
  private receiver?: InPlaceReceiver;
  /** The watch for the device's own Wi-Fi on the receive screen (watchHotspot). */
  private watching?: AbortController;
  private storeMemo?: InPlaceStore;
  /** The way back's restore point: the restore image, its partition and manifest. */
  private undoFiles?: { files: NamedPart[]; sparse: NamedPart; manifest?: Record<string, unknown> };
  /** What the way back could write (restore.ts restoreOptions), and the one it goes on with. */
  private undoOptions: readonly RestoreOption<KnownRestore>[] = [];
  private undoPoint?: RestoreOption<KnownRestore>;
  /** Which look at the restore points is the last one asked for: one still reading then changes nothing. */
  private undoTurn = 0;
  /** The look at this browser's own restore points that the page opened with: made again when a zip picked meanwhile can't be used. */
  private undoLook?: () => Promise<void>;
  /** The page as it was before the zip still being read, for when that one can't be used. None: undoLook wasn't through. */
  private undoWas?: UndoView;
  private readonly seenHere = memorySeen();
  /** The restore points the way back is open with, all of one device, and what was read of its files (`seen`). */
  private undoHere: readonly KnownRestore[] = [];
  /** The ones of that device that can't be used. */
  private undoBad: readonly BadRestore[] = [];
  private undoSeen: readonly SeenFile[] = [];
  private readonly compared = new Map<string, Promise<boolean>>();
  private get seen(): Seen { return this.d.seen ?? this.seenHere; }
  /** The restore point zips picked while this page is open: one can explain what another doesn't record. */
  private pickedRestores: KnownRestore[] = [];
  /** For the statistics: the restore points this browser listed, whose names never go out, and the error behind the one the page shows (`said`). */
  private undoListed: readonly { serial: string; digest: string }[] = [];
  private undoError?: { said: string; error: unknown };
  /** Where this browser keeps this run's restore point: its digest there. In the run's marks too (`point`), as nothing else tells it from another one of the same services.jar. */
  private restoreAt?: string;
  /** Where this browser keeps the way back's restore point (its store key), once it is one this browser kept. */
  private undoKey?: { serial: string; digest: string };
  /** The device's files were each read over adb and found as the restore point expects, before this restart (checkUndoDevice). */
  private undoDeviceChecked = false;
  /**
   * An in-place run's second-session writes started so far, finished or not (the `received` mark's `began`): once one
   * has, Start over isn't honest, and a lost bundle offers the way back.
   */
  private began = new Set<string>();
  /** The files an in-place run's writes changed, as its build said: read back over adb before the app's install (the `flashed` mark's `readBack`). */
  private readBack?: ReadBackFile[];
  /** This run's number: Start over begins another, and a save still running for the one before changes nothing. */
  private run = 0;
  /** The run whose restore point was saved here and read back: Continue writes only for it. */
  private savedFor?: number;

  /** The frame this session installs. */
  get frame() { return this.d.frame; }

  constructor(private readonly d: ImageDeps) {
    this.recipes = d.recipes ?? d.frame.imageFlow.recipes;
    const linked = imageFromLink(this.recipes, d.search ?? '');
    const first = linked ?? defaultImage(this.recipes);
    this.state = { screen: linked ? 'download' : 'choose', picked: first.id, open: !!linked, link: !!linked, files: waiting(first),
      wifi: { ssid: '', password: '' }, understood: false, log: [] };
    // a reload: an image written and restarted goes straight to its last step over adb, with no download and no fastboot
    // (Glassworks' first start; a community image's Wi-Fi on, with this browser's key, or with a published key that went
    // with the restart's cleanup, so that step then says to switch Wi-Fi on in the image's own Settings). A write that
    // didn't finish starts again from the image, saying an earlier try changed the device
    const mark = d.progress?.get();
    const wrote = mark && this.recipes.find((r) => r.id === mark.image);
    // an in-place recipe resumes where it paused: on receive (its agent runs already), on its second fastboot (the bundle
    // is in this browser), or on its app's install
    const inPlace = wrote?.mode === 'in-place';
    const secret = inPlace && mark?.at === 'staged' && mark.secret ? fromHexString(mark.secret) : undefined;
    if (inPlace && mark?.at === 'staged' && secret && mark.serial) {
      this.secret = secret;
      this.serial = mark.serial;
      this.noOwnWifi = !!mark.noOwnWifi;
      // only an address (IPv4 or IPv6), so a changed mark can't turn the download link into another page
      this.lanHost = mark.noOwnWifi && typeof mark.lanHost === 'string' && /^[0-9a-fA-F.:]+$/.test(mark.lanHost) ? mark.lanHost : undefined;
      this.state = { ...this.state, screen: 'receive', picked: wrote.id, files: waiting(wrote), changed: true, round: 1, receive: this.receiveView('ready'), resumed: 'staged' };
      this.cursor = this.indexOf(wrote, 'receive');
      setTimeout(() => this.watchHotspot(), 0);
    } else if (inPlace && mark?.at === 'received' && mark.serial && mark.digest) {
      this.serial = mark.serial;
      this.bundle = { digest: mark.digest, ...(mark.bundle ? { sha256: mark.bundle } : {}) };
      if (typeof mark.point === 'string') this.restoreAt = mark.point;
      this.wrote = new Set(Array.isArray(mark.wrote) ? mark.wrote.filter((x): x is string => typeof x === 'string') : []);
      this.began = new Set([...this.wrote, ...(Array.isArray(mark.began) ? mark.began.filter((x): x is string => typeof x === 'string') : [])]);
      this.state = { ...this.state, screen: 'fastboot', picked: wrote.id, files: waiting(wrote), changed: true, round: 2, resumed: 'received' };
      this.cursor = this.indexOf(wrote, 'fastboot');
    } else if (mark?.at === 'flashed' && wrote) {
      this.state = { ...this.state, screen: 'adb', picked: wrote.id, open: wrote.community, files: waiting(wrote), changed: true, resumed: 'flashed', ...(inPlace ? { round: 2 as const } : {}) };
      if (inPlace) {
        this.cursor = this.indexOf(wrote, 'app-install');
        if (mark.serial) this.serial = mark.serial;
        if (mark.digest) this.bundle = { digest: mark.digest }; // only to find this run's restore point for its way back
        if (typeof mark.point === 'string') this.restoreAt = mark.point;
        if (Array.isArray(mark.readBack)) this.readBack = mark.readBack.filter((x): x is ReadBackFile => typeof x?.path === 'string' && typeof x?.sha256 === 'string');
      }
    } else if (inPlace && mark?.at === 'undo') {
      this.undoStats.begin(this.frame.id, 'backup', this.d.simulated);
      this.undoStats.progress('backup', 'written', { choice: 'factory', source: mark.restore ? 'browser' : undefined });
      // the way back had started writing: it opens again, on the restore point this browser kept, and writes all of it
      // again (undoFlash); the install it was undoing never resumes
      this.state = { ...this.state, screen: 'undo', picked: wrote.id, files: waiting(wrote), changed: true, undo: { at: 'start', ...(mark.restore ? { checking: true } : {}) } };
      // that way back's own restore point, never another one this browser kept (another device's, say); gone, the
      // person picks its download
      const restore = mark.restore;
      if (restore) void this.lookFirst(() => this.loadRestore(restore));
    // the image whose write didn't finish, picked again (not the one the choice starts on)
    } else if (mark) this.state = { ...this.state, changed: true, resumed: 'written', ...(wrote ? { picked: wrote.id, open: wrote.community, files: waiting(wrote) } : {}) };
  }

  subscribe = (l: () => void) => { this.listeners.add(l); return () => { this.listeners.delete(l); }; };
  get = () => this.state;
  private held = false;
  private readonly stats = new InstallMeasurement();
  private lastError?: unknown;
  /** Screen changes so far: a restart asked for on one visit to the fastboot screen doesn't run on a later one. */
  private visits = 0;
  /** Connections asked for so far (a restart, a key read, fastboot, adb): a restart changes the state only while it is the latest. */
  private connects = 0;
  private set(patch: Partial<ImageState>) {
    // Try again after a stop: another try of the same install, whose finish counts
    if (patch.screen === 'undo' && this.state.screen !== 'undo' && this.d.frame.imageFlow.inPlace)
      this.undoStats.begin(this.frame.id, 'backup', this.d.simulated);
    if (patch.screen && patch.screen !== 'undo' && this.state.screen === 'undo') this.undoStats.leave();
    // not while a click still compares or checks: the page shows the step before it meanwhile
    const undo = patch.connecting ?? this.state.connecting ? undefined : patch.undo;
    if (undo?.at === 'start') {
      // an error the page only goes on showing isn't another stop
      if (undo.error && undo.error !== this.state.undo?.error)
        this.undoStats.fail(this.undoError?.said === undo.error ? this.undoError.error : undo.error, this.undoErrorContext(), 'backupVerify');
      this.undoStats.progress('backup', undo.source ? 'backup' : 'none', { source: undo.source });
    }
    if (undo?.at === 'fastboot') this.undoStats.progress('recovery', 'backup', {
      source: undo.source, skippedRemove: undo.restarted === false || undefined,
    });
    if (patch.screen === 'working' && !this.state.undo) this.stats.goesOn('patch', 'connected');
    if (patch.screen === 'error' && !this.state.undo) {
      const step = patch.work?.step ?? this.state.work?.step;
      const { phase, code, last } = imageFailure(
        step,
        {
          notTaken: patch.notTaken,
          bundleLost: patch.bundleLost !== undefined,
          wifiOnFailed: patch.wifiOnFailed,
        },
        this.lastError,
      );
      patch = { ...patch, stopped: this.stats.fail(phase, code, last, undefined, this.lastError ?? patch.error, {
        connection: this.panel ?? this.fb ?? this.stats.connection, serial: this.serial, ...this.state.wifi,
      }) };
    } else if (this.stats.active && patch.work?.step) {
      const { phase, last } = imageFailure(patch.work.step, {});
      this.stats.progress(phase, last);
    } else if (this.stats.active && patch.screen === 'adb') {
      this.stats.progress('startup', 'written');
    }
    if (patch.screen !== undefined && patch.screen !== this.state.screen) {
      this.visits++;
      // another screen: the resume screen has done its job
      if (this.state.resumed && !('resumed' in patch)) patch = { ...patch, resumed: undefined };
    }
    this.state = { ...this.state, ...patch };
    const held = this.holdsKey();
    if (held !== this.held) { this.held = held; this.d.holdingKey?.(held); }
    for (const l of this.listeners) l();
  }
  private log = (step: string, detail?: string) => this.set({ log: [...this.state.log, step || `  ${detail}`].slice(-400) });

  /**
   * A connection that failed, in words: a device the browser listed but couldn't open, or another program holds, in
   * calm words (the browser's own message goes in the log), else the error's message. `fastboot`: the screen shows the
   * frame's one-time USB setup (DeviceFrame `drivers`), which a refused fastboot connection points to.
   */
  /** Lets go of a fastboot connection nothing goes on with, so the next Connect opens the device fresh; never throws. */
  private letGo(fb: FastbootLike | undefined) {
    if (!fb) return;
    if (this.fb === fb) this.fb = undefined;
    try { void fb.close?.()?.catch(() => {}); } catch { /* already gone */ }
  }

  private connectWords(e: unknown, fastboot = false): string {
    const r = usbRefusal(e);
    const raw = e instanceof Error ? e.message : String(e);
    if (nothingPicked(e)) return t('ask.notPicked');
    if (!r) return raw;
    this.log('', `USB: ${raw}`);
    // the setup line is on screen only on a system that needs one (UsbSetup): otherwise the words don't point to it
    const o = hostOs();
    return usbRefusalText(r, this.d.frame.the, fastboot && o !== 'other' && !!this.d.frame.drivers?.[o]);
  }

  /** The picked image's recipe. */
  get recipe(): ImageRecipe { return this.recipes.find((r) => r.id === this.state.picked) ?? this.recipes[0]!; }
  recipeOf(id: string): ImageRecipe | undefined { return this.recipes.find((r) => r.id === id); }

  setWifi(wifi: Partial<ImageState['wifi']>) { this.set({ wifi: { ...this.state.wifi, ...wifi } }); }
  understand(understood: boolean) { this.set({ understood }); }

  /** On the choice: picking writes nothing and downloads nothing. */
  pick(id: string) {
    const r = this.recipeOf(id);
    if (!r || this.state.screen !== 'choose' || r.id === this.state.picked) return;
    this.selected++;
    void this.forget();
    this.set({ picked: r.id, files: waiting(r) });
  }

  /** Shows or hides the community images; hiding them while one is picked goes back to the image the choice starts on. */
  showCommunity(open: boolean) {
    if (!open && this.recipe.community) this.pick(defaultImage(this.recipes).id);
    this.set({ open });
  }

  /** Continue on the choice: Glassworks' screen, or the community image's download. */
  choose() {
    if (this.state.screen !== 'choose') return;
    this.set({ screen: this.recipe.community ? 'download' : 'image' });
  }

  /** "Install Glassworks instead", from a community image's screens: its own screen, nothing downloaded for it yet. */
  toGlassworks() {
    this.stats.abandonCurrent('leftFlow');
    this.undoStats.leave();
    this.selected++;
    // the Glassworks install the choice starts on (the recommended one), not simply the first
    const g = defaultImage(this.recipes.filter((r) => !r.community));
    void this.forget();
    this.set({ picked: g.id, files: waiting(g), screen: 'image', link: false, fastboot: undefined, understood: false, error: undefined });
  }

  /** Back to the choice from an image's first screen. */
  backToChoice() {
    this.selected++;
    this.set({ screen: 'choose', link: false, fastboot: undefined, understood: false, connectError: undefined });
  }

  /**
   * Done's way back: the choice again, with the other image picked and the community images shown
   * when it is one. A fresh install from the files on: nothing of the last one carries over.
   */
  wayBack(id: string) {
    this.stats.abandonCurrent('leftFlow');
    this.undoStats.leave();
    const r = this.recipeOf(id);
    if (!r) return;
    const from = this.state.picked;
    this.panel = undefined;
    this.made = Object.create(null);
    this.selected++;
    // a fresh install: an earlier one's key outcome (handed, refused, none…) goes; a key still held for a hand-back stays
    const key = this.state.key?.state === 'held' ? this.state.key : undefined;
    this.set({ screen: 'choose', picked: r.id, from, open: r.community, link: false, files: waiting(r), fastboot: undefined, understood: false, communityWifi: undefined,
      work: undefined, firstBoot: undefined, key, error: undefined, flashFailed: false, noFill: false });
  }

  /**
   * Drops what an earlier pick downloaded: the worker keeps one image's files at a time. The worker
   * stops a download in flight and runs the discard before anything sent after it.
   */
  private async forget() {
    this.runs++;
    this.made = Object.create(null);
    if (this.state.files.some((f) => f.state !== 'waiting')) await this.d.images.discard().catch(() => {});
  }

  /**
   * `?image=<id>` on a page whose kept session is idle: open that image's install, as a new session
   * would. A session that is writing, or waiting for the first start, stays as it is.
   */
  followLink(search: string) {
    const linked = imageFromLink(this.recipes, search);
    if (!linked || this.state.screen === 'working' || this.state.screen === 'adb' || (this.state.link && this.state.picked === linked.id)) return;
    this.selected++; // a link that changes the install: a fastboot check from before it is ignored
    const key = this.endKeepRead(); // and a key read from before it stops (PR 596 review)
    if (linked.id !== this.state.picked) void this.forget();
    this.set({ screen: 'download', picked: linked.id, open: true, link: true, from: undefined, key, connecting: false,
      files: linked.id === this.state.picked ? this.state.files : waiting(linked), fastboot: undefined, understood: false, error: undefined });
  }

  /**
   * Downloads the picked image's files one after the other, each checked against its SHA-256 as it
   * arrives. Files already checked stay; Try again carries on from the first that isn't.
   */
  async download(): Promise<void> {
    const r = this.recipe;
    const run = ++this.runs;
    const patched = new Set(r.steps.flatMap((s) => (s.do === 'patch' ? [s.file] : [])));
    const at = (i: number, patch: Partial<FileCheck>) => {
      if (run !== this.runs) return;
      this.set({ files: this.state.files.map((f, k) => (k === i ? { ...f, ...patch } : k > i && f.state !== 'ok' ? { ...f, state: 'waiting', progress: 0, error: undefined } : f)) });
    };
    for (const step of r.steps) {
      if (step.do !== 'download') continue;
      const i = r.files.findIndex((f) => f.name === step.file);
      const want = r.files[i]!;
      if (this.state.files[i]?.state === 'ok') continue;
      at(i, { state: 'downloading', progress: 0, error: undefined });
      try {
        if (!this.d.refract) throw new ProxyError(t('image.error.noRoute'));
        const url = `${this.d.refract}/${want.refract}`;
        const progress = (x: number) => at(i, { state: 'downloading', progress: x });
        if (patched.has(want.name)) await this.d.images.fetch(url, progress);
        else await this.d.images.download(url, want, progress);
        if (run !== this.runs) return;
        at(i, { state: 'ok', progress: 1 });
        this.log('', `${want.name} downloaded through Refract, SHA-256 ${want.sha256} as published`);
      } catch (e) {
        if (run !== this.runs) return;
        const bad = e instanceof WrongImage;
        const why = (e as Error).message;
        this.log('', `${want.name}: ${why}`);
        at(i, { state: bad ? 'bad' : 'error', progress: 0, error: why });
        return;
      }
    }
  }

  /** Why Continue can't go on to fastboot yet, or undefined when it can. */
  blocked(): string | undefined {
    const s = this.state;
    const left = s.files.find((f) => f.state !== 'ok');
    if (left) return t('image.blocked.download', { name: left.name });
    if (this.recipe.community) return this.recipe.steps.some((x) => x.do === 'wifi') ? this.wifiBlocked() : undefined;
    if (this.inPlace) { const w = this.wifiBlocked(); if (w) return w; }
    if (!this.d.apk()) return this.d.apkBlocked?.() ?? t('image.blocked.apk');
    return undefined;
  }

  /** The network as wpa_supplicant can save it, or why not: refused here, before anything is built (wpaSupplicantConf). */
  private wifiBlocked(): string | undefined {
    const { ssid, password } = this.state.wifi;
    if (!ssid !== !password && !ssid) return t('image.blocked.ssid');
    // the password is saved as WPA's PSK in userdata
    if (ssid && new TextEncoder().encode(ssid).length > 32) return t('image.blocked.ssidLong');
    if (ssid && password && !/^[\x20-\x7e]{8,63}$/.test(password) && !/^[0-9a-fA-F]{64}$/.test(password)) {
      return t('image.blocked.password');
    }
    return undefined;
  }

  /** The planned steps that will actually run: a community image's Wi-Fi steps only when the person gave a network. */
  private runningSteps(steps: PlannedStep[]): PlannedStep[] {
    return this.recipe.community && !this.state.wifi.ssid ? steps.filter((x) => x.do !== 'wifi' && x.do !== 'wifi-on') : steps;
  }

  /** Continue: fastboot, or the keep step first in a browser that has flashed a device before (it alone gets in over adb). */
  toFastboot() {
    if (this.blocked()) return;
    this.stoppedAt = undefined; // a run from its first screen: nothing of an earlier stop carries on
    if (!this.recipe.community && !this.inPlace && !this.state.key && this.d.flashedHere?.get()) this.toKeep();
    else this.set({ screen: 'fastboot', connectError: undefined, restarted: false, ...(this.inPlace ? { round: 1 as const } : {}) });
  }

  /** The step before the flash, for a device that runs Glassworks (issue 580). A key read earlier stays until a new one is read. */
  toKeep() { if (!this.blocked()) this.set({ screen: 'keep', key: this.apiKey ? this.state.key : undefined, connectError: undefined }); }

  /** Going on with fastboot by hand: a key read already stays, to give back after the flash; Done says what HA does. */
  skipKeep() {
    this.set({ screen: 'fastboot', key: this.endKeepRead(), connecting: false, connectError: undefined });
  }

  /**
   * Ends a keep-step read still running: its connection goes, and whatever it does next is dropped, so it can't restart
   * the device or store a key afterwards (PR 603 review). Gives the key state to go on with: a key it had read already
   * stays, held for the hand-back; a read with nothing yet leaves none, never `reading`.
   */
  private endKeepRead(): KeyStep | undefined {
    let k = this.state.key;
    const { got, p } = this.read;
    this.read = { gen: this.read.gen + 1 };
    void p?.close?.().catch(() => {});
    void this.running?.close?.().catch(() => {});
    this.running = undefined;
    if (k?.state === 'reading') {
      if (got) { this.apiKey = got.key; k = { state: 'held', fingerprint: got.fingerprint }; } else k = undefined;
    }
    return k;
  }

  /** Whether the tab holds a key that would be lost if it closed now (the page warns before it leaves). */
  holdsKey(): boolean { return !!this.apiKey && this.state.key?.state === 'held'; }

  /**
   * Inside the click, on the keep step: the device over adb with this browser's key, read-only, then Home Assistant's
   * key from the app (readApiKey, as flash-node does), then the restart into fastboot. Nothing is written. A key the app
   * has but can't hand over now stops here, before the restart: a flash would lose it.
   */
  async readKey(): Promise<void> {
    const req = this.d.requestAdb({ authMs: this.d.frame.timings.authMs });
    const gen = this.read.gen + 1;
    this.read = { gen };
    this.connects++;
    this.set({ connecting: true, connectError: undefined, key: { state: 'reading', at: 0 } });
    let p: PanelShell;
    try {
      p = await req;
    } catch (e) {
      if (gen !== this.read.gen) return; // skipped meanwhile
      if (e instanceof AdbAuthTimeout) {
        this.log('', `adb: ${this.d.frame.the} didn't let this browser's key in`);
        this.set({ connecting: false, key: { state: 'unreachable', why: 'no-adb' } });
      } else {
        this.set({ connecting: false, key: undefined, connectError: this.connectWords(e) });
      }
      return;
    }
    if (gen !== this.read.gen) { await p.close?.().catch(() => {}); return; }
    this.read.p = p;
    this.set({ connecting: false });
    const sleep = this.d.sleep ?? ((ms: number) => new Promise<void>((r) => setTimeout(r, ms)));
    /** after each wait on the device: stop if the person went on to fastboot by hand meanwhile */
    const live = () => { if (gen !== this.read.gen) throw new Skipped(); };
    const r = bounded(p, this.d.frame); // every read below ends in an error if the device stops answering; the catch lets go of p
    try {
      this.log('Reading Home Assistant\'s key from Glassworks');
      await checkBoard(r, this.d.frame);
      live();
      const app = await kioskVersion(r, undefined, this.d.frame.app);
      live();
      this.log('', app ? `${this.d.frame.app.name} ${app.name ?? app.code}` : `no ${this.d.frame.app.name} on ${this.d.frame.the}`);
      // the app opens its socket as it starts: a device still starting gets a little time, an app older than issue 574 never opens it
      let up = !!app && !!p.openStream && await apiKeySocketUp(r);
      for (let i = 0; app && p.openStream && !up && i < 10; i++) { await sleep(2000); live(); up = await apiKeySocketUp(r); }
      live();
      if (app && !up) {
        this.log('', 'no API key socket: an app from before the hand-over (issue 574)');
        this.running = p;
        this.read = { gen };
        this.set({ key: { state: 'unreachable', why: 'old-app', app: app.name ?? String(app.code) } });
        return;
      }
      this.set({ key: { state: 'reading', at: 1 } });
      // read as late as the app still runs, so a key HA changed meanwhile is the one carried
      // the socket listened just now: one gone by the read is an app that restarted, so stop rather than carry nothing
      const key = up ? await readApiKey(r, undefined, { socket: 'required' }) : undefined;
      const fingerprint = key ? await apiKeyFingerprint(key) : undefined;
      live(); // before it saves anything: a read skipped meanwhile must not write into the next one's record
      if (key && fingerprint) this.read.got = { key, fingerprint };
      this.log('', fingerprint ? `Home Assistant API key read, fingerprint ${fingerprint}, held in this tab only` : 'no Home Assistant API key to keep');
      this.set({ key: { state: 'reading', at: 2 } });
      await this.restart(p);
      live();
      this.read = { gen };
      this.apiKey = key;
      // restarted: "Fastboot by hand" from here (skipKeep) lands on Connect, not on another restart
      this.set({ key: fingerprint ? { state: 'held', fingerprint } : { state: 'none' }, restarted: true });
    } catch (e) {
      // skipped, or overtaken by a newer read: let go of this connection only, and leave the state to the newer one
      if (e instanceof Skipped || gen !== this.read.gen) { await p.close?.().catch(() => {}); return; }
      this.read = { gen };
      // the reply's first word at most (readApiKey): no key material in the message
      this.log('Stopped', (e as Error).message);
      // let go of the connection, so Try again starts a clean one on the same device
      await p.close?.().catch(() => {});
      this.set({ key: undefined, connectError: t('image.keep.readFailed', { reason: (e as Error).message, the: this.d.frame.the }) });
    }
  }

  /** An old app's device (no key to read): Kiln restarts it into fastboot, then the person connects fastboot. */
  async restartOld(): Promise<void> {
    const k = this.state.key;
    const p = this.running;
    if (k?.state !== 'unreachable' || !p) { this.skipKeep(); return; }
    this.connects++;
    this.set({ connecting: true, connectError: undefined });
    try {
      await this.restart(p);
      this.running = undefined;
      this.set({ connecting: false, key: { ...k, restarted: true }, restarted: true });
    } catch (e) {
      this.set({ connecting: false, connectError: this.connectWords(e) });
    }
  }

  /**
   * Inside the click, on the fastboot screen: a device that lets this browser's key in over adb (it runs Glassworks from
   * this browser) restarts into fastboot, with no button inside its case. Glassworks' own install goes through the keep
   * step instead (toKeep), which reads Home Assistant's key first and then restarts the same way.
   */
  async restartToFastboot(): Promise<void> {
    if (this.state.connecting) return;
    const req = this.d.requestAdb({ authMs: this.d.frame.timings.authMs });
    this.set({ connecting: true, connectError: undefined, restarted: false });
    // this restart counts only while it is the latest one and its visit to the screen lasts: an older one, or one whose
    // screen was left (Back, maybe Continue back to it), lets go of its connection and changes nothing
    const restart = ++this.connects;
    const visit = this.visits;
    const latest = () => restart === this.connects;
    const mine = () => latest() && visit === this.visits;
    let p: PanelShell | undefined;
    try {
      p = await req;
      if (!mine()) { void p.close?.().catch(() => {}); if (latest()) this.set({ connecting: false }); return; }
      await checkBoard(p, this.d.frame);
      if (!mine()) { void p.close?.().catch(() => {}); if (latest()) this.set({ connecting: false }); return; }
      const { gone, host } = await this.ownWifiGone(p);
      if (!mine()) { void p.close?.().catch(() => {}); if (latest()) this.set({ connecting: false }); return; }
      await this.restart(p);
      if (mine()) { this.noOwnWifi = gone; this.lanHost = host; }
      if (latest()) this.set({ connecting: false, restarted: mine() });
    } catch (e) {
      void p?.close?.().catch(() => {}); // a refusal (not the device) or a failed restart: let go of the connection
      if (!mine()) { if (latest()) this.set({ connecting: false }); return; }
      this.set({ connecting: false, connectError: e instanceof AdbAuthTimeout ? this.d.frame.words['fastboot.notLetIn'] : this.connectWords(e) });
    }
  }

  /**
   * For an in-place recipe whose device opens its own Wi-Fi: whether an earlier install turned that off (the frame's
   * `ownWifiGone`, over adb). A reinstall then gives the agent the person's network instead.
   */
  private async ownWifiGone(p: PanelShell): Promise<{ gone: boolean; host?: string }> {
    const c = this.inPlace ? this.d.frame.imageFlow.inPlace : undefined;
    if (!c?.channels.lan?.hotspot || !c.ownWifiGone) return { gone: false };
    // bounded like every read before the restart: a device that stops answering ends the check (as no: the hotspot
    // path, as before this check), and the restart goes on
    const gone = await c.ownWifiGone(bounded(p, this.d.frame)).catch(() => false);
    if (!gone) return { gone };
    this.log(`${cap(this.d.frame.the)}'s own Wi-Fi network is off since its earlier install`);
    this.log('', 'the setup helper joins your Wi-Fi network instead, and Kiln reaches it there or over Bluetooth');
    // where the helper is likely found on that network: the download by hand's address when Bluetooth can't say
    const host = await c.lanAddress?.(bounded(p, this.d.frame)).catch(() => undefined);
    return host ? { gone, host } : { gone };
  }

  /**
   * From an error while writing or building: the device is still in fastboot, so back to Connect, with nothing to
   * restart. Files the error made Kiln drop (a missing stored file, a build that lost its source) download again first.
   */
  reconnectFastboot() {
    if (this.state.files.some((x) => x.state !== 'ok')) { this.retry(); return; }
    this.set({ screen: 'fastboot', error: undefined, work: undefined, fastboot: undefined, understood: false, flashFailed: false, restarted: true });
  }

  // ---- an in-place recipe (images.ts mode in-place: stage, receive, in-place, app-install) ----

  /** The picked recipe changes the stock software in place. */
  get inPlace(): boolean { return this.recipe.mode === 'in-place'; }

  /** The frame's in-place code: a recipe in-place mode on a frame without it is a frame bug. */
  private code(): InPlaceCode {
    const c = this.d.frame.imageFlow.inPlace;
    if (!c) throw new Error(`${cap(this.d.frame.the)} has no in-place code for ${this.recipe.name}.`);
    return c;
  }

  /**
   * This run's device no longer opens its own Wi-Fi (the frame's `ownWifiGone`, read over adb before the restart into
   * fastboot): its agent gets the person's network, and is reached over it or Bluetooth.
   */
  private noOwnWifi = false;
  /** With [noOwnWifi]: the device's address on the person's network before the restart (the frame's `lanAddress`). */
  private lanHost?: string;
  /** This run's agent described itself over Bluetooth: its own page (or none) stands, never [lanHost]'s guess. */
  private agentSaid = false;

  private store(): InPlaceStore { return this.d.inPlaceStore ?? (this.storeMemo ??= memoryInPlaceStore()); }

  /**
   * The `n`th (from 0) planned step of `kind` in `r`'s writes (plan() after the warning): the first session's fastboot
   * comes before the warning, so the second session's is the first one here.
   */
  private indexOf(r: ImageRecipe, kind: PlannedStep['do'], n = 0): number {
    const all = plan(r);
    const steps = all.slice(all.findIndex((x) => x.do === 'confirm') + 1);
    let seen = -1;
    return steps.findIndex((x) => x.do === kind && ++seen === n);
  }

  private receiveView(stage: ReceiveStage, patch: Partial<ReceiveView> = {}): ReceiveView {
    const h = this.hotspot();
    const kept = this.state?.receive;
    const guess = !kept?.pageUrl && !h && !this.agentSaid ? this.guessedPage() : null;
    return {
      stage, channel: null, progress: null, pageUrl: kept?.pageUrl ?? h?.page ?? guess, ...(guess || (kept?.pageUrl && kept.pageGuessed) ? { pageGuessed: true } : {}), fallback: null, error: null,
      bluetooth: this.state?.receive?.bluetooth ?? true, network: h?.ssid ?? null, joined: this.state?.receive?.joined ?? false, ...patch,
    };
  }

  /** The agent's page at the device's address from before the restart ([lanHost]), when there's no better one. */
  private guessedPage(): string | null {
    const lan = this.d.frame.imageFlow.inPlace?.channels.lan;
    return this.inPlace && this.noOwnWifi && this.lanHost && lan ? buildAgentPageUrl(this.lanHost, lan.port, lan.pagePath) : null;
  }

  /** The device's own Wi-Fi and the agent's addresses on it, when the frame declares one and the serial is known. */
  private hotspot() {
    return this.recipe && this.inPlace && !this.noOwnWifi ? hotspotUrls(this.d.frame.imageFlow.inPlace?.channels.lan, this.serial) : null;
  }

  /**
   * The frame's in-place code as this run reaches its agent: without the device's own Wi-Fi when the frame said it's
   * gone, so the receive step works as on a device that has none (the person's network, or Bluetooth).
   */
  private reach(): InPlaceCode {
    const c = this.code();
    if (!this.noOwnWifi || !c.channels.lan?.hotspot) return c;
    const { hotspot: _gone, ...lan } = c.channels.lan;
    return { ...c, channels: { ...c.channels, lan } };
  }

  /**
   * While the receive screen waits for the person, checks every few seconds whether the agent answers on the device's
   * own Wi-Fi, so the screen can say this computer joined it. One watch at a time; it ends when the screen moves on.
   */
  private watchHotspot(): void {
    if (!this.hotspot() || this.watching) return;
    const watch = (this.watching = new AbortController());
    const waiting = () => this.state.screen === 'receive' && (this.state.receive?.stage === 'waiting-boot' || this.state.receive?.stage === 'ready');
    void (async () => {
      try {
        while (!watch.signal.aborted && this.state.screen === 'receive') {
          if (waiting() && this.serial) {
            const ok = await this.receiverOf(this.receiveStep().channels).hotspotReachable(this.serial, watch.signal);
            if (watch.signal.aborted) return;
            if (waiting() && ok !== this.state.receive!.joined) {
              this.log('', ok ? 'this computer reaches the setup agent on the device\'s own Wi-Fi' : 'the setup agent stopped answering on the device\'s own Wi-Fi');
              this.set({ receive: { ...this.state.receive!, joined: ok, ...(ok ? { stage: 'ready' as const } : {}) } });
            }
          }
          await new Promise((r) => setTimeout(r, this.d.hotspotPollMs ?? 3000));
        }
      } finally {
        if (this.watching === watch) this.watching = undefined;
      }
    })();
  }

  /**
   * Runs an in-place recipe's planned steps from `from` (an index into writes()), until one waits on the person: the
   * restart into the agent (receive), the second fastboot, the restore point, and the app's install over adb. Each
   * pause keeps its place (`cursor`); its screen's button carries on from the next step.
   */
  private async runFrom(from: number): Promise<void> {
    const r = this.recipe;
    const steps = this.writes();
    const work = (step: WorkStep, x: number) => this.set({ work: { step, x } });
    const network = this.state.wifi.ssid ? { ssid: this.state.wifi.ssid, password: this.state.wifi.password } : undefined;
    let i = from;
    this.stoppedAt = undefined;
    try {
      for (; i < steps.length; i++) {
        const step = steps[i]!;
        const fb = this.fb;
        switch (step.do) {
          case 'backup':
            this.log(`Backup: Kiln keeps a restore point of every block it changes in the system, before it changes any. App data starts fresh.`);
            break;
          case 'stage': {
            if (!fb || !this.state.fastboot) throw new Error(`${cap(this.d.frame.the)} isn't connected in fastboot mode.`);
            const adbKey = this.d.adbKey();
            if (!adbKey) throw new Error('Kiln has no adb key for this browser yet. Reload the page and try again.');
            const code = this.code();
            this.set({ screen: 'working', round: 1 });
            work('stage', 0);
            this.log('Preparing the setup agent');
            // a new run: the stage's secret, and a new receiver (what an earlier run's agent said is that run's, not this one's)
            this.receiving?.abort();
            this.receiving = undefined;
            this.receiver = undefined;
            this.agentSaid = false;
            this.restore = undefined;
            this.restoreAt = undefined;
            if (this.state.leftHotspot) this.set({ leftHotspot: undefined });
            this.wrote = new Set();
            this.began = new Set();
            this.secret = (this.d.secret ?? newSecret)();
            const assets = code.assets?.length ? await (this.d.stagedAssets?.(code.assets) ?? Promise.resolve({})) : {};
            // a device with its own Wi-Fi gets the person's network only in the final install: one that joins it might
            // not open its own, and the transfer goes over that one
            // (unless the frame said its own Wi-Fi is gone: then the agent can only be reached over the person's)
            const stageNetwork = code.channels.lan?.hotspot && !this.noOwnWifi ? undefined : network;
            this.made[step.makes] = await code.stage({ adbKey, userdataBytes: this.state.fastboot.userdataBytes, secret: this.secret, assets, ...(stageNetwork ? { wifi: stageNetwork } : {}) });
            work('stage', 1);
            this.log('', stageNetwork ? 'the setup agent, this browser\'s adb key, its signing secret and your network, on a fresh userdata' : 'the setup agent, this browser\'s adb key and its signing secret, on a fresh userdata');
            this.d.progress?.set({ at: 'written', image: r.id });
            break;
          }
          case 'flash': {
            if (!fb) throw new Error(`${cap(this.d.frame.the)} isn't connected in fastboot mode.`);
            // the second session's writes are checkpointed one by one: after a reload, one already written isn't written again
            const checkpointed = !!this.restore;
            if (checkpointed && this.wrote.has(step.file)) {
              this.log(`Flashing ${step.partition}`);
              this.log('', 'already written before this page reloaded, so not written again');
              break;
            }
            const blob = this.made[step.file];
            if (!blob) throw new Error(`Kiln has no ${step.file} to write. Nothing more was written.`);
            const id = `flash-${step.partition}` as WorkStep;
            this.log(`Flashing ${step.partition}${step.partition === this.restore?.partition ? ' (only the blocks the restore point covers)' : ''}`);
            this.set({ flashFailed: true, screen: 'working' });
            work(id, 0);
            // started, before the first byte: a write that stops partway may have changed the device already, so from
            // here on Start over isn't offered, after a reload too (the mark says so)
            if (checkpointed) { this.began.add(step.file); this.markReceived(); }
            if (this.restore) await this.outdateSeen(this.restore.files).catch(() => undefined); // its system changes now
            await fb.flashBlob(step.partition, blob, (x) => work(id, x));
            this.log('', `${step.partition}: ${(blob.size / 2 ** 20).toFixed(1)} MiB written`);
            if (checkpointed) { this.wrote.add(step.file); this.markReceived(); }
            // the stage's write is done: a reload from here on resumes on receive (its agent starts with any restart,
            // the stage being on userdata), never staging again
            else if (this.state.round === 1 && this.secret && this.serial && steps[i + 1]?.do === 'restart' && steps[i + 2]?.do === 'receive') {
              this.d.progress?.set({ at: 'staged', image: r.id, secret: toHexString(this.secret), serial: this.serial, ...(this.noOwnWifi ? { noOwnWifi: true, ...(this.lanHost ? { lanHost: this.lanHost } : {}) } : {}) });
            }
            break;
          }
          case 'restart': {
            if (!fb) throw new Error(`${cap(this.d.frame.the)} isn't connected in fastboot mode.`);
            this.set({ flashFailed: false });
            work('restart', 1);
            this.log(`Restarting ${this.d.frame.the}`);
            await fb.reboot();
            this.fb = undefined;
            this.made = Object.create(null);
            const next = steps[i + 1]?.do;
            if (next === 'receive' && this.secret && this.serial) {
              this.d.progress?.set({ at: 'staged', image: r.id, secret: toHexString(this.secret), serial: this.serial, ...(this.noOwnWifi ? { noOwnWifi: true, ...(this.lanHost ? { lanHost: this.lanHost } : {}) } : {}) });
            } else if (next === 'app-install') {
              this.restore = undefined;
              this.wrote = new Set();
              this.began = new Set();
              this.d.flashedHere?.set(); // this browser's key is in what it wrote: the keep step can read it next time
              this.d.progress?.set({ at: 'flashed', image: r.id, ...(this.serial ? { serial: this.serial } : {}), ...(this.bundle ? { digest: this.bundle.digest } : {}),
                ...(this.restoreAt ? { point: this.restoreAt } : {}), ...(this.readBack ? { readBack: this.readBack } : {}) });
            }
            break;
          }
          case 'receive':
            this.cursor = i;
            this.set({ screen: 'receive', work: undefined, receive: this.receiveView('waiting-boot', { joined: false, bluetooth: await this.receiverOf(step.channels).bluetoothAvailable().catch(() => false) }) });
            this.watchHotspot();
            return;
          case 'fastboot':
            this.cursor = i;
            this.set({ screen: 'fastboot', round: 2, work: undefined, fastboot: undefined, restarted: false, connectError: undefined });
            return;
          case 'in-place': {
            if (!fb || !this.serial) throw new Error(`${cap(this.d.frame.the)} isn't connected in fastboot mode.`);
            const adbKey = this.d.adbKey();
            if (!adbKey) throw new Error('Kiln has no adb key for this browser yet. Reload the page and try again.');
            this.set({ screen: 'working', round: 2 });
            work('in-place', 0);
            const bundle = await this.bundleBytes();
            this.log('Building the changes from the bundle');
            const flashes = steps.slice(i + 1).filter((x): x is Extract<PlannedStep, { do: 'flash' }> => x.do === 'flash');
            const partitionBytes: Record<string, number> = {};
            for (const x of flashes) partitionBytes[x.partition] ??= await fb.partitionSize(x.partition);
            const code = this.code();
            const assets = code.buildAssets?.length ? await (this.d.stagedAssets?.(code.buildAssets) ?? Promise.resolve({})) : {};
            const built = await code.build(bundle.bytes, { adbKey, userdataBytes: this.state.fastboot?.userdataBytes ?? partitionBytes.userdata ?? 0, partitionBytes, serial: this.serial, assets, ...(network ? { wifi: network } : {}) });
            for (const m of step.makes) if (!built.writes[m]) throw new Error(`the frame's build made no ${m}`);
            this.readBack = built.readBack?.map((x) => ({ path: x.path, sha256: x.sha256.toLowerCase(), ...(x.size !== undefined ? { size: x.size } : {}) })) ?? [];
            // Kiln's own check before any byte is written: the surgical write (the first one after the restore point) changes
            // only the blocks the bundle names, and the restore puts back exactly those
            const surgical = flashes.find((x) => step.makes.includes(x.file))!;
            const write = await blobBytes(built.writes[surgical.file]!);
            const restore = await blobBytes(built.restore);
            checkInPlace({ write, restore, extents: bundle.extents, partitionBytes: partitionBytes[surgical.partition]! });
            const touched = parseSparseWrites(write).ranges.reduce((n, x) => n + (x.end - x.start), 0);
            this.log('', `checked: the write changes ${touched} bytes of ${surgical.partition}, all inside the bundle's file, and the restore puts back exactly those`);
            this.made = Object.assign(Object.create(null) as Record<string, Blob>, built.writes);
            const enc = new TextEncoder();
            const sparse = `${step.restore}.sparse`;
            // the restore point names the device it is for (the SHA-256 of its fastboot serial, never the serial): the way
            // back writes it nowhere else
            const deviceIdHash = await sha256Hex(enc.encode(this.serial.trim()));
            if (built.manifest?.deviceIdHash !== undefined && built.manifest.deviceIdHash !== deviceIdHash) throw new Error('The frame\'s restore point names another device than this one. Nothing more was written.');
            const kept = [{ filename: sparse, data: restore }, ...Object.entries(built.files ?? {}).map(([filename, data]) => ({ filename, data }))];
            // each file's size and SHA-256 as made now: the way back checks the restore point against them before it
            // writes, since nothing it writes can be read back after (restore.ts)
            const manifest = { ...built.manifest, deviceIdHash, kiln: { files: await recordRestoreFiles(kept) } };
            this.restore = {
              partition: surgical.partition,
              sparse,
              files: [kept[0]!, { filename: 'manifest.json', data: enc.encode(`${JSON.stringify(manifest, null, 2)}\n`) }, ...kept.slice(1)],
            };
            work('in-place', 1);
            break;
          }
          case 'restore-point':
            this.cursor = i;
            this.set({ screen: 'restore-point', work: undefined, restorePoint: { status: 'saving', digest: null, downloaded: false, error: null, filename: `${this.restore?.sparse ?? `${step.restore}.sparse`}` } });
            void this.saveRestorePoint();
            return;
          case 'app-install':
            this.cursor = i;
            this.set({ screen: 'adb', work: undefined });
            return;
          case 'way-back':
            break;
          default:
            throw new Error(`Kiln can't run "${step.do}" in an in-place install.`);
        }
      }
    } catch (e) {
      this.cursor = i;
      this.stoppedAt = i;
      this.log('Stopped', (e as Error).message);
      // a bundle this browser no longer has can't be built from again: Try again starts the install over while nothing of
      // the second session is written yet, and once something is, the way back opens on the restore point kept before it
      const lost = e instanceof BundleLost ? (this.wrote.size || this.began.size ? 'restore' as const : 'restart' as const) : undefined;
      const why = lost === 'restart' ? t('image.bundle.restart', { reason: (e as Error).message }, ['reason']) : (e as Error).message;
      this.lastError = e;
      this.set({ screen: 'error', error: why, bundleLost: lost, ...(this.state.work ? {} : { work: { step: steps[i]?.do === 'in-place' ? 'in-place' : 'stage', x: 0 } }) });
    }
  }

  /** The `received` mark, with the second session's writes started and finished so far. */
  private markReceived() {
    if (!this.serial || !this.bundle) return;
    this.d.progress?.set({ at: 'received', image: this.recipe.id, serial: this.serial, digest: this.bundle.digest,
      ...(this.bundle.sha256 ? { bundle: this.bundle.sha256 } : {}), wrote: [...this.wrote], began: [...this.began],
      ...(this.restoreAt ? { point: this.restoreAt } : {}) });
  }

  /** The bundle, from memory or this browser's storage (a reload after it came). */
  private async bundleBytes(): Promise<{ bytes: Uint8Array; extents: readonly { physical: number; length: number }[] }> {
    const b = this.bundle;
    if (!b || !this.serial) throw new BundleLost(t('image.bundle.none'));
    if (b.bytes && b.extents) return { bytes: b.bytes, extents: b.extents };
    const bytes = await this.store().getBundle(this.serial, b.digest);
    if (!bytes) throw new BundleLost(t('image.bundle.gone'));
    // the whole bundle, not only its file's digest: a later copy of the same file at other blocks (kept under the same
    // name) must not build the rest of a run whose first writes went to these
    if (b.sha256 && await sha256Hex(bytes) !== b.sha256) throw new BundleLost(t('image.bundle.other'));
    // checked again as it comes out of storage: the secret is gone, so as a kept copy
    const r = await this.code().readBundle(bytes, { secret: new Uint8Array(32), serial: this.serial, kept: true });
    if (r.digest !== b.digest) throw new BundleLost(t('image.bundle.mismatch'));
    this.bundle = { bytes, digest: r.digest, sha256: b.sha256, extents: r.extents };
    return { bytes, extents: r.extents };
  }

  private receiverOf(channels: readonly ('lan' | 'ble' | 'file')[]): InPlaceReceiver {
    return this.receiver ??= new InPlaceReceiver({
      code: this.reach(), store: this.store(), channels, bluetooth: this.d.bluetooth, fetchImpl: this.d.agentFetch,
      localNetworkPermission: this.d.localNetworkPermission, ...(this.d.bleStallMs ? { ble: { stallTimeoutMs: this.d.bleStallMs } } : {}),
      ...(this.d.lanTimeoutMs ? { lanTimeoutMs: this.d.lanTimeoutMs } : {}),
    });
  }

  private receiveStep(): Extract<PlannedStep, { do: 'receive' }> {
    return this.writes().find((x): x is Extract<PlannedStep, { do: 'receive' }> => x.do === 'receive')!;
  }

  private progressOf(p: { receivedBytes: number; totalBytes: number; bytesPerSecond: number; etaSeconds: number | null; resendPass?: number }): ReceiveProgress {
    return { receivedBytes: p.receivedBytes, totalBytes: p.totalBytes, bytesPerSecond: p.bytesPerSecond, etaSeconds: p.etaSeconds, ...(p.resendPass ? { resendPass: p.resendPass } : {}) };
  }

  /**
   * The receive step's button, inside the click (the browser's Bluetooth chooser): the agent's description over
   * Bluetooth, then the bundle from this browser's copy, the local network, or Bluetooth, checked before it is kept.
   */
  async receive(): Promise<void> {
    if (this.state.screen !== 'receive' || this.state.receive?.stage === 'connecting' || this.state.receive?.stage === 'transferring') return;
    const secret = this.stageSecret(), serial = this.serial;
    if (!serial) { this.set({ receive: this.receiveView('error', { error: t('image.receive.forgot') }) }); return; }
    const step = this.receiveStep();
    const rec = this.receiverOf(step.channels);
    const { signal } = this.newReceive();
    const live = () => !signal.aborted;
    this.set({ receive: this.receiveView('connecting') });
    let fellBack: string | null = null;
    let lanDenied = false;
    try {
      const got = await rec.receive({
        secret, serial, signal,
        onMeta: (_m, pageUrl) => { if (live()) { this.agentSaid = true; this.set({ receive: { ...this.state.receive!, pageUrl, pageGuessed: undefined } }); } },
        onChannel: (c) => { if (live()) this.set({ receive: { ...this.state.receive!, stage: c === 'cache' ? 'cache-hit' : 'transferring', channel: c, fallback: fellBack } }); },
        onProgress: (p) => { if (live()) this.set({ receive: { ...this.state.receive!, progress: this.progressOf(p) } }); },
        onFallback: (e) => { if (!live()) return; lanDenied = e.reason === 'lna-denied'; fellBack = fallbackWords(e); this.log('', fellBack); this.set({ receive: { ...this.state.receive!, fallback: fellBack } }); },
        onVerifying: () => { if (live()) this.set({ receive: { ...this.state.receive!, stage: 'verifying' } }); },
      });
      if (!this.endReceive(signal)) return; // cancelled, or another attempt took over: what this one brought doesn't count
      await this.received(got);
    } catch (e) {
      if (!this.endReceive(signal)) return;
      if (e instanceof UnverifiedBundle) { this.askUnverified(e); return; }
      const why = (e as Error).message;
      this.log('', `receive: ${why}`);
      this.set({ receive: this.receiveView(lanDenied ? 'lna-denied' : 'error', { error: why, channel: this.state.receive?.channel ?? null }) });
    }
  }

  /**
   * Continue on the join screen: the bundle straight from the agent on the device's own Wi-Fi. When nothing answers
   * there, the screen offers Bluetooth or another try; nothing switches over on its own.
   */
  async receiveWifi(): Promise<void> {
    if (this.state.screen !== 'receive' || this.state.receive?.stage === 'connecting' || this.state.receive?.stage === 'transferring') return;
    const secret = this.stageSecret(), serial = this.serial;
    if (!serial || !this.hotspot()) { this.set({ receive: this.receiveView('error', { error: t('image.receive.forgot') }) }); return; }
    const rec = this.receiverOf(this.receiveStep().channels);
    const { signal } = this.newReceive();
    const live = () => !signal.aborted;
    this.set({ receive: this.receiveView('connecting', { channel: 'lan', wifiFailed: undefined }) });
    try {
      const got = await rec.receiveHotspot({
        secret, serial, signal,
        onChannel: (c) => { if (live()) this.set({ receive: { ...this.state.receive!, stage: 'transferring', channel: c } }); },
        onProgress: (p) => { if (live()) this.set({ receive: { ...this.state.receive!, progress: this.progressOf(p) } }); },
        onVerifying: () => { if (live()) this.set({ receive: { ...this.state.receive!, stage: 'verifying' } }); },
      });
      if (!this.endReceive(signal)) return;
      this.set({ leftHotspot: true });
      await this.received(got);
    } catch (e) {
      if (!this.endReceive(signal)) return;
      if (e instanceof UnverifiedBundle) { this.set({ leftHotspot: true }); this.askUnverified(e); return; }
      const kind = (e as { kind?: string }).kind;
      this.log('', `receive over the device's own Wi-Fi: ${(e as Error).message}`);
      if (kind === 'lna-denied' || kind === 'timeout' || kind === 'network-error') {
        this.set({ receive: this.receiveView('wifi-unreachable', { joined: false, wifiFailed: kind === 'lna-denied' ? 'lna-denied' : 'unreachable' }) });
        this.watchHotspot();
        return;
      }
      this.set({ receive: this.receiveView('error', { error: (e as Error).message, channel: 'lan' }) });
    }
  }

  /** A new receive attempt: any earlier one is aborted first, so only this one's outcome counts. */
  private newReceive(): AbortController {
    this.receiving?.abort();
    this.receiving = new AbortController();
    return this.receiving;
  }

  /** Whether the attempt with `signal` is still the one that counts (and lets go of it): false once cancelled or replaced. */
  private endReceive(signal: AbortSignal): boolean {
    if (signal.aborted || this.receiving?.signal !== signal) return false;
    this.receiving = undefined;
    return true;
  }

  /** A bundle file the person downloaded from the agent's own page. */
  async receiveFile(file: Blob): Promise<void> {
    if (this.state.screen !== 'receive') return;
    const secret = this.stageSecret(), serial = this.serial;
    if (!serial) { this.set({ receive: this.receiveView('error', { error: t('image.receive.forgot') }) }); return; }
    const rec = this.receiverOf(this.receiveStep().channels);
    // a transfer still running over the network or Bluetooth stops: the file takes its place
    const { signal } = this.newReceive();
    const live = () => !signal.aborted;
    this.set({ receive: this.receiveView('transferring', { channel: 'file' }) });
    try {
      const got = await rec.receiveFile(file, {
        secret, serial, signal,
        onProgress: (p) => { if (live()) this.set({ receive: { ...this.state.receive!, progress: this.progressOf(p) } }); },
        onVerifying: () => { if (live()) this.set({ receive: { ...this.state.receive!, stage: 'verifying' } }); },
      });
      if (!this.endReceive(signal)) return;
      await this.received(got);
    } catch (e) {
      if (!this.endReceive(signal)) return;
      if (e instanceof UnverifiedBundle) { this.askUnverified(e); return; }
      this.set({ receive: this.receiveView('error', { error: (e as Error).message, channel: 'file' }) });
    }
  }

  /** The stage's secret: this run's, or (after a reload that lost it) the one the deps give, this browser's in the app. */
  private stageSecret(): Uint8Array {
    return this.secret ?? this.d.secret?.() ?? new Uint8Array(32);
  }

  /** A bundle that failed only its signature: the receive screen asks before Kiln goes on with it. */
  private askUnverified(u: UnverifiedBundle) {
    this.unverified = u;
    this.log('', `receive: ${u.message}; waiting for the person to decide`);
    this.set({ receive: this.receiveView('unverified', { channel: u.channel }) });
  }

  /** Continue anyway on the signature warning: every other check runs again, then the install goes on. */
  async receiveUnverified(): Promise<void> {
    const u = this.unverified, serial = this.serial;
    if (this.state.screen !== 'receive' || !u || !serial) return;
    this.unverified = undefined;
    const rec = this.receiverOf(this.receiveStep().channels);
    const { signal } = this.newReceive();
    this.set({ receive: this.receiveView('verifying', { channel: u.channel }) });
    try {
      const got = await rec.acceptUnverified(u, { secret: this.stageSecret(), serial, signal });
      if (!this.endReceive(signal)) return;
      this.log('', 'went on without the signature, as asked');
      await this.received(got, false);
    } catch (e) {
      if (!this.endReceive(signal)) return;
      this.set({ receive: this.receiveView('error', { error: (e as Error).message, channel: u.channel }) });
    }
  }

  /** The receive screen's file step, when there's no Bluetooth (or the person asks for it). */
  receiveByHand() { if (this.state.screen === 'receive') this.set({ receive: this.receiveView('file-fallback') }); }

  /** The receive screen's Try again: back to connecting. */
  receiveAgain() { if (this.state.screen === 'receive') { this.unverified = undefined; this.set({ receive: this.receiveView('ready') }); this.watchHotspot(); } }

  /** Cancel on the receive screen: stops a transfer in flight; the agent keeps running, so Connect starts it again. */
  async cancelReceive(): Promise<void> {
    // the attempt stops counting first, so nothing it finishes while the link winds down moves the install on
    this.receiving?.abort();
    this.receiving = undefined;
    this.set({ receive: this.receiveView('ready') });
    this.watchHotspot();
    await this.receiver?.cancel();
  }

  private async received(got: Received, signed = true): Promise<void> {
    // the secret has done its job: the tab lets go of it, and the mark keeps only where the bundle is
    this.secret = undefined;
    this.wrote = new Set();
    this.began = new Set();
    this.restoreAt = undefined; // this run's isn't made yet
    const sha256 = await sha256Hex(got.bytes);
    this.bundle = { bytes: got.bytes, digest: got.digest, sha256, extents: got.extents };
    this.log('Bundle received');
    this.log('', `over ${got.channel === 'cache' ? 'this browser\'s saved copy' : got.channel === 'lan' ? 'the local network' : got.channel === 'ble' ? 'Bluetooth' : 'a file'}, checked: its SHA-256, the device's serial${signed ? ' and its signature' : ''}`);
    for (const line of got.info) this.log('', line);
    this.d.progress?.set({ at: 'received', image: this.recipe.id, serial: this.serial, digest: got.digest, bundle: sha256 });
    await this.runFrom((this.cursor ?? this.indexOf(this.recipe, 'receive')) + 1);
  }

  /** Saves the restore point in this browser and reads it back: Continue opens only once every byte checks out. */
  private async saveRestorePoint(): Promise<void> {
    const rp = this.restore, serial = this.serial, digest = this.bundle?.digest;
    // the run this save is for: after Start over, whatever it finishes changes nothing (the new run saves its own)
    const run = this.run;
    const stale = () => run !== this.run;
    this.savedFor = undefined;
    const fail = (why: string, full = false) => { if (!stale()) this.set({ restorePoint: { ...this.state.restorePoint!, status: 'error', error: why, full } }); };
    if (!rp || !serial || !digest) { fail(t('image.restorePoint.nothing')); return; }
    try {
      const persisted = await this.store().persist();
      if (stale()) return;
      this.log('Saving the restore point');
      this.log('', persisted ? 'this browser keeps it until you clear this site\'s data' : 'this browser may clear it when space runs low: download a copy too');
      const at = await this.store().putRestore(serial, digest, rp.files);
      if (stale()) return;
      this.set({ restorePoint: { ...this.state.restorePoint!, status: 'verifying' } });
      const back = await this.store().getRestore(serial, at);
      for (const f of rp.files) {
        const got = back?.find((x) => x.filename === f.filename);
        // this same restore point, kept by an earlier try, stays as it was: its manifest differs only in when it was made
        if (!got || !sameRestorePoint([got], [f])) throw new Error(`${f.filename} didn't read back as it was saved`);
      }
      // one that was here already keeps its date, so when it was saved now goes beside it: the person may have to choose by that
      const made = (l: readonly NamedPart[] | undefined) => madeOf(l?.find((f) => f.filename === 'manifest.json')?.data);
      const now = made(rp.files);
      if (now && made(back) !== now) await this.store().markSaved(serial, at, now);
      const sum = await sha256Hex(rp.files[0]!.data);
      if (stale()) return;
      this.log('', `${rp.sparse}: saved and read back, SHA-256 ${sum}`);
      // a copy of this same restore point the person confirmed saved from this browser (before a reload): Continue doesn't wait again
      const copied = await this.store().copied(serial, at, sum).catch(() => false);
      const notOriginal = await this.notOriginal(rp.files, { serial, digest: at });
      if (stale()) return;
      this.restoreAt = at;
      if (notOriginal === 'partly') this.log('', 'restore point: the original system, but not all of its files: an earlier install had left one of its own');
      else if (notOriginal) this.log('', `restore point: not the original system, an earlier install had changed it already${notOriginal === 'kept' ? '; the one from before is in this browser too, and stays the one the way back uses' : '; keep the restore point (ZIP) from before that for the original'}`);
      if (copied) this.log('', 'a copy of it was saved from this browser before');
      this.savedFor = run;
      this.set({ restorePoint: { ...this.state.restorePoint!, status: 'ready', digest: sum, error: null, downloaded: copied || this.state.restorePoint!.downloaded, ...(notOriginal ? { notOriginal } : {}) } });
    } catch (e) {
      if (stale()) return;
      const full = (e as Error).name === 'QuotaExceededError';
      this.log('', full ? 'restore point: this browser has no room for it. Nothing older was deleted' : `restore point: ${(e as Error).message}`);
      fail((e as Error).message, full);
    }
  }

  /** Whether this run's restore point doesn't hold the original system, and if this browser has one that does. */
  private async notOriginal(files: readonly NamedPart[], key: { serial: string; digest: string }): Promise<RestoreView['notOriginal']> {
    const own = await this.readRestore(files, key);
    const { points } = await this.keptRestores(key.serial);
    const [best] = await restoreOptions([...points.filter((x) => x.key?.digest !== key.digest), own], { run: own, changed: this.changedByInstall() });
    if (best?.point === own) return best.as === 'original' ? undefined : best.as === 'partly' ? 'partly' : 'missing';
    return best && best.as !== 'changed' ? 'kept' : 'missing';
  }

  /** The restore point screen's Try again. */
  retryRestorePoint() { if (this.state.screen === 'restore-point') { this.set({ restorePoint: { ...this.state.restorePoint!, status: 'saving', error: null } }); void this.saveRestorePoint(); } }

  /**
   * The restore point as a zip, for the person to keep: its files and a SHA256SUMS. Only offered: a browser can't tell
   * the page whether a download landed, so the copy counts once the person says it's saved (`confirmCopy`).
   */
  async restoreZip(): Promise<{ blob: Blob; name: string }> {
    const run = this.run;
    const files = this.restore?.files ?? await this.ownRestore();
    if (!files) throw new Error(t('image.restorePoint.noDownload'));
    const zip = await restorePointZip(this.recipe.id, files);
    const rp = this.state.restorePoint;
    if (rp && run === this.run) {
      this.set({ restorePoint: { ...rp, offered: true } });
      this.log('', `a copy of the restore point offered as a download (${zip.name})`);
    }
    return zip;
  }

  /** This run's restore point as this browser keeps it. A mark from before `point` finds it only when no other one can be meant. */
  private async ownRestore(): Promise<NamedPart[] | undefined> {
    if (!this.serial) return undefined;
    const serial = this.serial;
    const own = (await this.store().restores()).filter((k) => k.serial === serial && this.isOwn(k.digest));
    return own.length === 1 ? this.store().getRestore(serial, own[0]!.digest) : undefined;
  }

  /** Whether a restore point kept under `digest` is this run's: by its exact name, or, where only the bundle's is known, one that can be. */
  private isOwn(digest: string | undefined): boolean {
    if (this.restoreAt) return digest === this.restoreAt;
    const of = this.bundle?.digest;
    return !!of && !!digest && (digest === of || digest.startsWith(`${of}.`));
  }

  /** The person says the copy is saved on this computer: Continue opens, and a reload remembers it. */
  async confirmCopy(): Promise<void> {
    const rp = this.state.restorePoint;
    if (this.state.screen !== 'restore-point' || !rp || rp.status !== 'ready' || !rp.offered || rp.downloaded) return;
    const run = this.run;
    this.set({ restorePoint: { ...rp, downloaded: true } });
    this.log('', 'you confirmed a copy of the restore point is saved on this computer');
    // kept with the restore point, so a reload that saves it again doesn't ask for the copy twice
    if (rp.digest && this.serial && this.restoreAt && run === this.run) await this.store().markCopied(this.serial, this.restoreAt, rp.digest).catch(() => undefined);
  }

  /** Continue on the restore point: the writes, once it is saved and checked for this run and a copy is on the computer. */
  async continueInstall(): Promise<void> {
    const rp = this.state.restorePoint;
    if (this.state.screen !== 'restore-point' || rp?.status !== 'ready' || !rp.downloaded || this.cursor === undefined || this.savedFor !== this.run) return;
    this.set({ screen: 'working' });
    await this.runFrom(this.cursor + 1);
  }

  // ---- the way back from an in-place install: the restore point, written over the blocks it covers ----

  /** The way back's partition: the one the restore point is before (the recipe's), `system` when there's no recipe. */
  private restorePartition(): string {
    const steps = this.writes();
    const at = steps.findIndex((x) => x.do === 'restore-point');
    const next = steps.slice(at + 1).find((x): x is Extract<PlannedStep, { do: 'flash' }> => x.do === 'flash');
    return next?.partition ?? 'system';
  }

  /** The frame's byte comparison, which takes seconds on a whole file. Its answers are kept while the page is open, by both files' SHA-256; one that failed isn't. */
  private changedByInstall(): ChangedByInstall | undefined {
    const compare = this.d.frame.imageFlow.inPlace?.changedByInstall;
    return compare && (async (path, original, got) => {
      const key = [path, await sha256Hex(original), await sha256Hex(got)].join(' ');
      let answer = this.compared.get(key);
      if (!answer) {
        this.compared.set(key, answer = compare(path, original, got));
        answer.catch(() => this.compared.delete(key));
      }
      return answer;
    });
  }

  /** What the page says of a restore point or zip that can't be used; the statistics get the error itself. */
  private cantUse(error: unknown, said = (error as Error).message) {
    this.undoError = { said, error };
    return { error: said };
  }

  /** What must not go out with an error on the way back (errorDetail). Never set this.serial from storage. */
  private undoErrorContext(serial?: string, fileName = this.state.undo?.fileName) {
    const keys = [...this.undoListed, ...(this.undoKey ? [this.undoKey] : [])];
    return {
      ...this.state.wifi, serial: this.serial,
      otherSerials: [serial, ...keys.map((k) => k.serial)],
      backupNames: [fileName, ...keys.flatMap((k) => [inPlaceId(k.serial, k.digest), k.digest])],
    };
  }

  /** A restore point's files, read for choosing among several (restore.ts readRestorePoint). */
  private async readRestore(files: readonly NamedPart[], key?: { serial: string; digest: string }): Promise<KnownRestore> {
    const code = this.d.frame.imageFlow.inPlace;
    const { manifest, ...p } = await readRestorePoint(files, { ...(code?.restored ? { restored: code.restored } : {}), ...(code?.restoreOrigin ? { origins: code.restoreOrigin } : {}) });
    const device = typeof manifest?.deviceIdHash === 'string' ? manifest.deviceIdHash.toLowerCase() : undefined;
    return { ...p, ...(key ? { key } : {}), ...(device ? { device } : {}) };
  }

  /**
   * The restore points this browser keeps for one device: `serial`'s, or by default the one with the last made. `bad`:
   * the ones that can't be read, aren't whole, or hold something Kiln can't tell, each with why.
   */
  private async keptRestores(serial?: string): Promise<{ points: KnownRestore[]; bad: BadRestore[] }> {
    const keys = this.undoListed = await this.store().restores();
    const of = serial ?? keys[0]?.serial;
    const points: KnownRestore[] = [], bad: BadRestore[] = [];
    for (const { saved, ...key } of keys.filter((k) => k.serial === of)) {
      let why: string | undefined, more: string | undefined, error: unknown;
      try {
        const files = await this.store().getRestore(key.serial, key.digest);
        if (!files) continue;
        const p = { ...await this.readRestore(files, key), ...(saved ? { saved } : {}) };
        more = p.why;
        why = p.origin === 'damaged' ? t('image.restorePoint.damaged') : p.origin === 'unknown' ? t('image.restorePoint.unknown', { the: this.d.frame.the }) : undefined;
        if (!why) points.push(p);
      } catch (e) { why = (e as Error).message; error = e; }
      if (why === undefined) continue;
      const sums = await this.store().restoreSums(key.serial, key.digest).catch(() => undefined);
      bad.push({ why, error: error ?? more ?? why, digest: key.digest, ...(sums ? { sums } : {}) });
      this.log('', `a restore point in this browser can't be used: ${more ?? why}`);
    }
    return { points, bad };
  }

  /**
   * One device's restore points, by the SHA-256 of its serial: this browser's, then the zips picked. A zip that is a bad
   * one's own copy (the same files, by their SHA-256) stands in for it.
   */
  private async restoresOf(device: string, picked = this.pickedRestores.filter((p) => p.device === device)): Promise<{ points: KnownRestore[]; bad: BadRestore[] }> {
    let kept: { points: KnownRestore[]; bad: BadRestore[] } = { points: [], bad: [] };
    for (const s of new Set((await this.store().restores()).map((k) => k.serial))) if (await sha256Hex(new TextEncoder().encode(s)) === device) kept = await this.keptRestores(s);
    const have = await Promise.all(picked.map(async (p) => new Map(await Promise.all(p.files.map(async (f) => [f.filename, await sha256Hex(f.data)] as const)))));
    const copied = (b: BadRestore) => !!b.sums && Object.keys(b.sums).length > 0 && have.some((h) => Object.entries(b.sums!).every(([name, sum]) => h.get(name) === sum));
    return { points: [...kept.points, ...picked], bad: kept.bad.filter((b) => !copied(b)) };
  }

  /** restoresOf for the zips picked before and the one picked `now`. A browser that can't list its own doesn't take the zip away: it goes on, and the page says that Kiln doesn't know of others (`unlisted`). */
  private async restoresWithPicked(device: string, ...now: KnownRestore[]): Promise<{ points: KnownRestore[]; bad: BadRestore[]; unlisted?: string }> {
    const picked = [...this.pickedRestores.filter((p) => p.device === device), ...now];
    try { return await this.restoresOf(device, picked); } catch (error) {
      const why = (error as Error).message;
      this.log('', `this browser can't list its restore points, so Kiln knows only the ZIPs picked: ${why}`);
      return { points: picked, bad: [{ why, error }], unlisted: why };
    }
  }

  /**
   * What the way back can go on with, of one device's restore points (restore.ts restoreOptions), as its page shows it:
   * the one taken, several to choose from, or none. `run`: a stopped install's own, or (`began`) the one a way back
   * had begun to write.
   */
  private async openRestore({ points, bad, unlisted }: { points: readonly KnownRestore[]; bad: readonly BadRestore[]; unlisted?: string }, o: { run?: KnownRestore; began?: boolean; picked?: KnownRestore } = {}): Promise<Partial<UndoView>> {
    const run = o.run && points.includes(o.run) ? o.run : undefined;
    const turn = this.undoTurn;
    const options = await restoreOptions(points, { ...o, run, changed: this.changedByInstall() });
    const seen = (await this.seenOf(points)).files;
    if (turn !== this.undoTurn) return {}; // another one was asked for meanwhile
    // the originals first, then by date: an order to read them in, not a choice
    const rank = { original: 0, partly: 1, changed: 2 };
    options.sort((x, y) => rank[x.as] - rank[y.as] || (this.savedLast(x) < this.savedLast(y) ? -1 : 1));
    this.undoOptions = options;
    this.undoHere = points;
    this.undoBad = bad;
    this.undoSeen = seen;
    this.undoFiles = undefined;
    this.undoPoint = undefined;
    if (!options.length) return points.length || bad.length ? { needs: 'first', ...(bad[0] ? this.cantUse(bad[0].error, bad[0].why) : {}) } : {};
    // `run` recorded where its files lay right before the write that stopped. An option that writes a file it doesn't
    // hold has that file's place from another install, so that one is as sure as without `run`
    const sure = !!run && options.every((x) => x.point.restored.every((f) => run.restored.some((g) => g.path === f.path)));
    const view = { ...(sure ? (o.began ? {} : { run: true }) : bad.length ? { blocked: true, ...(unlisted ? { unlisted } : options.every((x) => this.sameAsBad(x)) ? { onlyZip: true } : {}) } : {}) };
    if (options.length > 1) return { ...view, ...this.optionsView(options) };
    return { ...view, ...this.takeOption(options[0]!) };
  }

  /**
   * Whether one here that can't be used is, or may be, of the same first file as this one: by what was recorded of it
   * when it was saved, else by its name, which starts with that file's SHA-256 (an install's; saveRestorePoint). The
   * same file can lie in other blocks there, and those may be the right ones.
   */
  private sameAsBad(x: RestoreOption<KnownRestore>): boolean {
    const f = x.point.restored.at(0);
    return this.undoBad.some((b) => {
      const known = [f && b.sums?.[f.file], /^[0-9a-f]{64}(?=$|\.)/i.exec(b.digest ?? '')?.[0]].flatMap((s) => (s ? [s.toLowerCase()] : []));
      return !f || !known.length || known.includes(f.sha256.toLowerCase());
    });
  }

  /** When an install last saved what this one puts back, for the person to choose by: one that was here already keeps the date it was first made on. */
  private savedLast(x: RestoreOption<KnownRestore>): string {
    const same = x.system.filter((p) => p.restored.length === x.point.restored.length
      && p.restored.every((f) => x.point.restored.some((g) => g.path === f.path && g.sha256.toLowerCase() === f.sha256.toLowerCase())));
    return same.flatMap((p) => [p.made, p.saved ?? '']).reduce((a, b) => (a > b ? a : b), x.point.made);
  }

  private optionsView(options: readonly RestoreOption<KnownRestore>[]): Partial<UndoView> {
    return { options: options.map((x) => ({ made: this.savedLast(x), kind: x.as })), differ: optionsDiffer(options) };
  }

  /** The way back goes on with this one. */
  private takeOption(x: RestoreOption<KnownRestore>): Pick<UndoView, 'source' | 'kind' | 'misfit' | 'bare' | 'risk' | 'understood'> {
    this.takeRestore([...x.point.files], x.point.key);
    this.undoPoint = x;
    return { source: x.point.key ? 'browser' : 'file', kind: x.as === 'original' ? undefined : x.as, misfit: this.misfitOf(x), bare: x.as === 'original' && x.point.lacks.length ? true : undefined, risk: undefined, understood: undefined };
  }

  /** What Kiln read of the device's files over USB that speaks against this one: a file its system doesn't record. */
  private misfitOf(x: RestoreOption<KnownRestore>): UndoView['misfit'] {
    const no = this.undoSeen.filter((f) => !recorded(x, f.path, f.sha256));
    const recognized = (f: SeenFile) => x.point.restored.some((y) => y.path === f.path && f.unplaced?.includes(y.sha256.toLowerCase()));
    // what it can't explain first, and of those what was surely read on this device
    const unknown = no.filter((f) => !recognized(f));
    const worst = (unknown.length ? unknown : no).sort((a, b) => Number(!!a.elsewhere) - Number(!!b.elsewhere))[0];
    return worst && { why: recognized(worst) ? 'unplaced' : 'unknown', name: nameOf(worst.path), ...(worst.elsewhere ? { elsewhere: true } : {}) };
  }

  /** The person says which of several restore points it is. */
  chooseRestore(i: number) {
    const x = this.undoOptions[i], u = this.state.undo;
    if (!x || !u?.options || u.at !== 'start' || this.state.connecting) return;
    try { this.set({ undo: { ...u, ...this.takeOption(x), chosen: i, error: undefined } }); } catch (e) { this.set({ undo: { ...u, error: (e as Error).message } }); }
  }

  /** The person knows that this restore point isn't the original system. */
  understandRestore(yes: boolean) { if (this.state.undo?.kind === 'changed') this.set({ undo: { ...this.state.undo, understood: yes } }); }

  /** The person goes on by the buttons though another restore point here can't be used, or this one didn't fit over USB, knowing what that can do. */
  takeRisk(yes: boolean) { if (this.state.undo?.blocked || this.state.undo?.misfit?.why === 'unknown') this.set({ undo: { ...this.state.undo, risk: yes } }); }

  /** The install that needs no restore point and starts from fastboot: Glassworks' own full image, when the frame has one. */
  get fullImage(): ImageRecipe | undefined { return this.recipes.find((r) => r.mode !== 'in-place' && !r.community); }

  /** From the way back to that install's first screen. */
  toFullImage() {
    const r = this.fullImage;
    if (!r || this.busy()) return;
    this.backToChoice();
    this.pick(r.id);
  }

  /** `key`: where this browser keeps it (none for a zip the person picked, until the way back saves it). */
  private takeRestore(files: NamedPart[], key?: { serial: string; digest: string }): UndoView['source'] {
    const sparse = files.find((f) => f.filename.endsWith('.sparse'));
    if (!sparse) throw new Error(t('image.restorePoint.noSparse'));
    const m = files.find((f) => f.filename === 'manifest.json');
    let manifest: Record<string, unknown> | undefined;
    if (m) { try { manifest = JSON.parse(new TextDecoder().decode(m.data)) as Record<string, unknown>; } catch { throw new Error(t('image.restorePoint.badManifest')); } }
    parseSparseWrites(sparse.data); // a whole sparse image, before anything else
    this.undoFiles = { files, sparse, ...(manifest ? { manifest } : {}) };
    this.undoKey = key;
    this.undoPoint = undefined;
    this.undoDeviceChecked = false;
    return 'browser';
  }

  /** Whether this session is writing to the device, reaching it, or taking its bundle right now: the way back waits until it has stopped. */
  private busy(): boolean {
    return this.state.screen === 'working' || !!this.state.connecting || !!this.receiving || this.state.undo?.at === 'working';
  }

  /**
   * Opens the way back: the restore point this browser kept, if any. Nothing is written yet. Not while an install is
   * writing (an undo link opened meanwhile, say): that install keeps its screens, and Done or its error offers the way back.
   */
  async startUndo(): Promise<void> {
    if (this.busy()) return;
    const in_ = this.recipes.find((r) => r.mode === 'in-place');
    // the in-place install's own files (none), not the image picked before: an install after the way back asks for no system.img
    if (in_ && in_.id !== this.state.picked) { void this.forget(); this.set({ picked: in_.id, files: waiting(in_) }); }
    this.undoOptions = [];
    this.undoFiles = undefined;
    this.undoKey = undefined;
    this.set({ screen: 'undo', undo: { at: 'start', checking: true }, error: undefined, bundleLost: undefined, notTaken: undefined });
    await this.lookFirst(() => this.loadKeptRestore());
  }

  /** The page's own look at this browser's restore points, which a zip picked meanwhile goes before, but only one that can be used (pickRestoreZip). */
  private lookFirst(look: () => Promise<void>): Promise<void> {
    this.undoLook = look;
    this.undoWas = undefined;
    return look();
  }

  /** What this browser has for the way back's first screen. */
  private async loadKeptRestore(): Promise<void> {
    const turn = ++this.undoTurn;
    let view: Partial<UndoView>;
    try {
      const last = this.pickedRestores.at(-1)?.device;
      const kept = await this.keptRestores().catch((e: unknown) => { if (last) return { points: [], bad: [] }; throw e; });
      const all = kept.points.length || kept.bad.length || !last ? kept : await this.restoresWithPicked(last);
      if (turn !== this.undoTurn) return;
      view = await this.openRestore(all);
    } catch (e) { view = this.cantUse(e); }
    if (turn === this.undoTurn) this.set({ undo: { at: 'start', ...view } });
  }

  /** The restore point a way back had begun to write, after a reload; not here any more, its zip is picked. */
  private async loadRestore(key: { serial: string; digest: string }): Promise<void> {
    const turn = ++this.undoTurn;
    this.undoListed = [key];
    let view: Partial<UndoView>;
    try {
      const kept = await this.keptRestores(key.serial);
      const run = kept.points.find((p) => p.key?.digest === key.digest);
      if (turn !== this.undoTurn) return;
      view = run ? await this.openRestore(kept, { run, began: true }) : { ...(kept.bad[0] ? this.cantUse(kept.bad[0].error, kept.bad[0].why) : {}) };
    } catch (e) { view = this.cantUse(e); }
    if (turn === this.undoTurn) this.set({ undo: { at: 'start', ...view } });
  }

  /**
   * The way back from a stop in the second fastboot session (a write that failed, a restart that didn't happen), from
   * fastboot, where the device still is: this run's own restore point when it holds the original system, else the
   * original of the same system when this browser has it, else this run's own as what it is.
   */
  async restoreAfterError(): Promise<void> {
    if (this.state.screen !== 'error' || !this.inPlace) return;
    const rp = this.state.restorePoint?.status === 'ready' ? this.restore : undefined;
    // without it in memory (the device restarted and the app's install stopped, after a reload too, or a reload lost the
    // bundle after a write), this run's copy in this browser (its serial and bundle); gone, the person picks its zip
    const step = this.state.work?.step;
    if (!rp && this.state.restorePoint?.status !== 'ready' && this.state.bundleLost !== 'restore' && !(this.state.round === 2 && step === 'app-install')) return;
    const inFastboot = !!rp || (step !== 'app-install' && step !== 'first-boot' && step !== 'hand-back');
    this.undoFiles = undefined;
    this.undoKey = undefined;
    this.set({ screen: 'undo', undo: { at: 'start', checking: true }, error: undefined, connectError: undefined, bundleLost: undefined, notTaken: undefined });
    await this.lookFirst(() => this.loadStopped(rp, inFastboot));
  }

  /** What restoreAfterError's page shows: `rp`, this run's restore point where it is still in memory. */
  private async loadStopped(rp: typeof this.restore, inFastboot: boolean): Promise<void> {
    const turn = ++this.undoTurn;
    let view: Partial<UndoView>;
    let several = false;
    try {
      const kept = this.serial ? await this.keptRestores(this.serial) : { points: [], bad: [] };
      // a mark from before `point`: with several that can be this run's, none is taken for it. They are asked about like any others
      const mine = kept.points.filter((p) => this.isOwn(p.key?.digest));
      several = !rp && mine.length + kept.bad.filter((b) => this.isOwn(b.digest)).length > 1;
      const run = rp ? await this.readRestore(rp.files, this.serial && this.restoreAt ? { serial: this.serial, digest: this.restoreAt } : undefined)
        : several ? undefined : mine[0];
      if (turn !== this.undoTurn) return;
      view = run ? await this.openRestore({ points: [...kept.points.filter((p) => p !== run && (!run.key || p.key?.digest !== run.key.digest)), run], bad: kept.bad }, { run })
        : several ? await this.openRestore(kept) : { ...(kept.bad[0] ? this.cantUse(kept.bad[0].error, kept.bad[0].why) : {}) };
    } catch (e) { view = this.cantUse(e); }
    if (turn !== this.undoTurn) return;
    // still in fastboot (a stop before the restart): no restart over adb to ask for
    this.set({ undo: { ...(inFastboot && !several && view.source && !view.blocked ? { at: 'fastboot', restarted: false } : { at: 'start' }), ...view } });
  }

  /** A restore point zip the person picked (the copy they downloaded), checked against its SHA256SUMS. */
  async pickRestoreZip(file: File | Blob, name = (file as File).name ?? 'restore point'): Promise<void> {
    if (this.state.connecting) return; // the restore point it would replace is being compared or written
    // one picked while another is still being read: the page to go back to is the one before both
    const { checking, ...now } = this.state.undo ?? { at: 'start' as const };
    const was = checking ? this.undoWas : now;
    this.undoWas = was;
    const turn = ++this.undoTurn;
    const before = [this.undoOptions, this.undoFiles, this.undoKey, this.undoPoint, this.undoHere, this.undoSeen, this.undoBad] as const;
    this.undoStats.begin(this.frame.id, 'backup', this.d.simulated);
    this.set({ undo: { at: 'start', checking: true } });
    this.undoStats.progress('backup', 'none', { source: 'file' });
    try {
      const { files } = await readNamedBackupZip(file, this.recipe.id, BACKUP_PREFIXES);
      const picked = await this.readRestore(files);
      if (picked.origin === 'damaged') throw new Error(t('image.restorePoint.damaged'));
      if (picked.origin === 'unknown') throw new Error(t('image.restorePoint.unknown', { the: this.d.frame.the }));
      if (turn !== this.undoTurn) return;
      const all = picked.device ? await this.restoresWithPicked(picked.device, picked) : { points: [picked], bad: [] };
      if (turn !== this.undoTurn) return;
      const view = await this.openRestore(all, { picked }); // a zip is kept by the way back before its first write
      const helped = picked.origin === 'changed' && this.undoOptions.some((x) => x.as !== 'changed' && x.system.includes(picked));
      if (turn !== this.undoTurn) return;
      if (picked.device) this.pickedRestores.push(picked); // only the one the page shows: a zip read too late counts for nothing
      this.set({ undo: { at: 'start', ...view, fileName: name, ...(helped ? { helped: true } : {}) } });
    } catch (e) {
      if (turn !== this.undoTurn) return;
      [this.undoOptions, this.undoFiles, this.undoKey, this.undoPoint, this.undoHere, this.undoSeen, this.undoBad] = [...before];
      this.undoStats.fail(e, this.undoErrorContext(undefined, name), 'backupVerify');
      const error = backupError((e as Error).message);
      if (was || !this.undoLook) { this.set({ undo: { ...was, at: 'start', error } }); return; }
      // this browser's own were still being read, and that look stopped counting when this zip was picked
      await this.undoLook();
      if (turn + 1 === this.undoTurn) this.set({ undo: { ...this.state.undo!, error } });
    }
  }

  /** Inside the click: over adb, the frame's undo of the app's install (best effort), then the restart into fastboot. */
  async undoRestart(): Promise<void> {
    if (this.state.connecting) return;
    this.undoStats.begin(this.frame.id, 'remove', this.d.simulated);
    this.undoStats.progress('remove', 'backup', { source: this.state.undo?.source });
    const req = this.d.requestAdb({ authMs: this.d.frame.timings.authMs });
    this.set({ connecting: true, connectError: undefined });
    let p: PanelShell | undefined;
    let serial: string | undefined;
    try {
      p = await req;
      await checkBoard(p, this.d.frame);
      // the frame's undo over adb runs only on the device this restore point was made on: its serial, hashed, against
      // the restore point's. Another device is refused outright; where the restore point names none, nothing is changed over adb
      const read = await bounded(p, this.d.frame).run('getprop ro.serialno').catch(() => undefined);
      serial = read && !read.code ? read.out.trim() : '';
      // which device it is, nothing says then: it isn't compared, or what it has would count for the restore point's
      if (!serial) throw new Error(t('image.undo.noSerial', { the: this.d.frame.the }));
      const id = await sha256Hex(new TextEncoder().encode(serial));
      this.set({ undo: { ...this.state.undo!, checking: true } }); // comparing whole files takes a few seconds
      if (this.otherDevice(id)) { if (!await this.openDevice(serial)) throw new Error(t('image.restorePoint.otherDevice')); void p.close?.().catch(() => {}); return; }
      const same = this.undoOptions.some((x) => x.point.device === id);
      if (!await this.fitDevice(p)) { void p.close?.().catch(() => {}); return; }
      const before = this.d.frame.imageFlow.inPlace?.beforeRestore;
      if (before && same) this.undoStats.progress('remove', 'written');
      if (before && same) await before(bounded(p, this.d.frame), { onStep: this.log }).catch((e: Error) => this.log('', `undoing the app's changes: ${e.message}`));
      else if (before) this.log('', 'Kiln couldn\'t tell over adb that this is the device the restore point was made on, so it changed nothing over adb');
      await this.restart(p);
      this.set({ connecting: false, undo: { ...this.state.undo!, at: 'fastboot', restarted: true, compared: this.undoDeviceChecked, bare: undefined, misfit: undefined, switched: undefined, error: undefined, checking: undefined } });
    } catch (e) {
      void p?.close?.().catch(() => {});
      this.undoStats.fail(e, { connection: p, ...this.undoErrorContext(serial) });
      if (e instanceof RestoreRefused) { this.log('Stopped', e.message); this.set({ connecting: false, undo: { ...this.state.undo!, refused: e.message, checking: undefined } }); return; }
      this.set({ connecting: false, undo: { ...this.state.undo!, checking: undefined }, connectError: e instanceof AdbAuthTimeout ? this.d.frame.words['fastboot.notLetIn'] : this.connectWords(e) });
    }
  }

  /** Fastboot by hand on the way back (the button inside the case). */
  undoByHand() {
    const u = this.state.undo;
    if (!u?.source || ((u.blocked || u.misfit?.why === 'unknown') && !u.risk) || u.checking || this.state.connecting) return;
    this.set({ undo: { ...this.state.undo, at: 'fastboot', restarted: false, switched: undefined }, connectError: undefined });
  }

  /**
   * Inside the click: the device's fastboot, its partition and serial checked against the restore point's manifest, then
   * the restore image written over the blocks it covers, and a restart.
   */
  async undoFlash(): Promise<void> {
    const u = this.undoFiles;
    if (!u || this.state.connecting || this.state.undo?.at === 'start' || (this.state.undo?.kind === 'changed' && !this.state.undo.understood)) return;
    this.undoStats.begin(this.frame.id, 'recovery', this.d.simulated);
    this.undoStats.progress('recovery', 'backup', { source: this.state.undo?.source, skippedRemove: this.state.undo?.restarted === false || undefined });
    const req = this.d.requestFastboot();
    this.set({ connecting: true, connectError: undefined });
    let fb: FastbootLike;
    try { fb = await req; } catch (e) { this.undoStats.fail(e, this.undoErrorContext()); this.set({ connecting: false, connectError: this.connectWords(e, true) }); return; }
    this.undoStats.progress('restore', 'connected');
    const partition = this.restorePartition();
    this.set({ undo: { ...this.state.undo!, checking: true } });
    let serial = '';
    try {
      // every check Kiln can make before the first write (restore.ts): nothing of the restore can be read back after it
      const bytes = await fb.partitionSize(partition);
      serial = (await fb.getvar('serialno').catch(() => '')).trim();
      // another device than the restore point's: never written, and never gone on with unasked
      if (serial && this.otherDevice(await sha256Hex(new TextEncoder().encode(serial)))) {
        if (await this.openDevice(serial)) { this.letGo(fb); return; }
        if (this.undoBegan()) { this.undoStats.fail(t('image.restorePoint.otherDevice'), this.undoErrorContext(serial)); this.letGo(fb); this.set({ connecting: false, connectError: t('image.restorePoint.otherDevice'), undo: { ...this.state.undo!, checking: undefined } }); return; }
      }
      const restored = this.restoredFiles(u.manifest);
      this.log('Checking the restore point before writing it');
      const checked = await checkRestorePoint({ files: u.files, sparse: u.sparse.filename, ...(u.manifest ? { manifest: u.manifest } : {}), ...(restored ? { restored } : {}), partitionBytes: bytes, partition, serial, left: this.undoPoint?.point.left ?? [] });
      checked.forEach((x) => this.log('', x));
      if (!restored) this.log('', `the frame doesn't say which files the restore image puts back, so Kiln checked the restore point's own record only`);
      this.log('', this.undoDeviceChecked ? `${this.d.frame.the}'s files were compared over adb before the restart (above), but not where they lie on the partition: adb can't see that`
        : `not compared: ${this.d.frame.the}'s files as they are now, and where they lie on the partition (Kiln didn't reach it over adb before this restart)`);
      const sparse = parseSparseWrites(u.sparse.data);
      const digest = await sha256Hex(u.sparse.data);
      this.checkChosen();
      // what the install changed outside those blocks (the frame's way back: a fresh userdata, say), built before any write
      const wayBack = this.d.frame.imageFlow.inPlace?.wayBack;
      let after: { writes: Record<string, Blob>; what: string } | undefined;
      if (wayBack) {
        const partitionBytes: Record<string, number> = {};
        for (const x of wayBack.partitions) partitionBytes[x] = await fb.partitionSize(x);
        after = await wayBack.build({ partitionBytes });
        for (const x of wayBack.partitions) if (!after.writes[x]) throw new Error(`The way back made no ${x} to write. Nothing was written.`);
      }
      // a zip the person picked is kept in this browser first, so a reload goes on with this restore point, not another.
      // A browser that can't keep it (no room, say) doesn't stop the way back: the person holds the zip, and the page says so
      let notKept = false;
      if (!this.undoKey) {
        try {
          this.undoKey = { serial, digest: await this.store().putRestore(serial, `restore-${digest}`, u.files) };
        } catch (e) {
          notKept = true;
          this.log('', `not kept in this browser, so the ZIP is the only copy: ${(e as Error).message}`);
        }
      }
      // the way back's checkpoint, before its first write: a reload opens the way back again, never the install it
      // undoes. A retry writes everything again: the device may have started, or another computer installed on it, since
      await this.outdateSeen().catch(() => undefined); // the system changes now
      this.d.progress?.set({ at: 'undo', image: this.recipe.id, serial, digest, ...(this.undoKey ? { restore: this.undoKey } : {}) });
      this.undoStats.progress('restore', 'written', { choice: 'factory' });
      this.set({ connecting: false, undo: { ...this.state.undo!, at: 'working', x: 0, notKept: notKept || undefined, misfit: undefined, checking: undefined } });
      const parts = 1 + (wayBack?.partitions.length ?? 0);
      const write = async (what: string, n: number, blob: () => Blob, first: () => void) => {
        first();
        await fb.flashBlob(what, blob(), (x) => this.set({ undo: { ...this.state.undo!, x: (n + x) / parts } }));
      };
      await write(partition, 0, () => new Blob([u.sparse.data as Uint8Array<ArrayBuffer>]), () => {
        this.log(`Writing the restore point to ${partition}`);
        this.log('', `${u.sparse.filename}: ${sparse.ranges.reduce((n, x) => n + (x.end - x.start), 0)} bytes, only the blocks the install changed`);
      });
      if (wayBack && after) {
        let n = 1;
        for (const x of wayBack.partitions) await write(x, n++, () => after.writes[x]!, () => this.log(`Writing ${x}`));
        this.log('', after.what);
      }
      // said in the log, as the rule asks (AGENTS.md hard rule 1's exception): fastboot's OKAY on each write is the last
      // check there is. Fastboot can't read the partition back, and the restored system starts with fresh app data,
      // whose adb doesn't let this browser in
      this.log('', 'fastboot accepted every write');
      this.log('', `not read back: fastboot can't read a partition, and after the restore ${this.d.frame.the} no longer lets this browser in over adb. Everything was checked before the first write (above)`);
      this.log(`Restarting ${this.d.frame.the}`);
      try {
        await fb.reboot({ rejectOnFail: true });
      } catch (e) {
        // All writes were acknowledged. Keep their checkpoint for the same checked retry.
        this.letGo(fb);
        this.undoStats.restartUnconfirmed(e, { connection: fb, ...this.undoErrorContext(serial) });
        this.log('Restart unconfirmed after fastboot accepted every write');
        this.set({ undo: { ...this.state.undo!, at: 'restart-error', x: 1, error: (e as Error).message } });
        return;
      }
      this.d.progress?.set(undefined);
      this.log('', this.state.undo?.kind === 'changed' ? 'restart requested, waiting for a start screen' : 'restart requested, waiting for the original start screen');
      this.set({ undo: { ...this.state.undo!, at: 'startup', x: 1, error: undefined } });
    } catch (e) {
      this.undoStats.fail(e, { connection: fb, ...this.undoErrorContext(serial) });
      // a refusal or a failed write: nothing goes on with this connection (Try again and another restore point connect
      // again); a write that finished rebooted, which let go already
      this.letGo(fb);
      this.log('Stopped', (e as Error).message);
      if (e instanceof RestoreRefused) { this.set({ connecting: false, undo: { ...this.state.undo!, at: 'fastboot', refused: e.message, error: undefined, checking: undefined } }); return; }
      this.set({ connecting: false, undo: { ...this.state.undo!, at: this.state.undo?.at === 'working' ? 'error' : 'fastboot', error: (e as Error).message, checking: undefined } });
    }
  }

  /** The last look before the first write: what the restore point holds, and that the page said so. */
  private checkChosen(): void {
    const x = this.undoPoint, u = this.state.undo, the = this.d.frame.the;
    if (!x || !u || (u.kind ?? 'original') !== x.as || (x.as === 'changed' && !u.understood)) throw new RestoreRefused(t('image.restorePoint.unknown', { the }));
    if (((u.blocked && !this.undoDeviceChecked) || u.misfit?.why === 'unknown') && !u.risk) throw new RestoreRefused(t('image.restorePoint.unfit', { the }));
    if (u.blocked && !this.undoDeviceChecked) this.log('', 'another restore point of this device can\'t be used: the person took the risk that its system was replaced since');
    if (u.misfit?.why === 'unknown') this.log('', `${u.misfit.name}: over adb it wasn't one this restore point's system records. The person took the risk that the system was replaced since`);
    if (u.misfit?.why === 'unplaced') this.log('', `${u.misfit.name}: over adb it was a later install's, and no restore point here records where that install put it`);
    this.log('', x.as === 'original' ? 'restore point: holds the original system, from before any install changed it'
      : x.as === 'partly' ? 'restore point: holds the original system, but not all of its files' : 'restore point: not the original system. An earlier install had changed it already');
    for (const path of x.left.filter((y) => !x.point.left.includes(y))) this.log('', `not put back: ${path}. This restore point doesn't hold it, and an install changed it`);
    if (u.run) this.log('', 'restore point: its system is the one this device had right before the write that stopped');
    const others = x.system.length - 1;
    if (others) this.log('', `restore point: fits what the ${others} other${others === 1 ? '' : 's'} of this system recorded`);
  }

  /** Whether the way back's restore points are another device's than `id` (the SHA-256 of a serial). */
  private otherDevice(id: string): boolean {
    const devices = this.undoOptions.map((x) => x.point.device).filter((x) => !!x);
    return devices.length > 0 && !devices.includes(id);
  }

  /** Whether a way back is under way: it has begun to write (this page or before a reload), or undoes an install that stopped. */
  private undoBegan(): boolean {
    const u = this.state.undo;
    return !!u?.run || u?.at === 'error' || u?.at === 'restart-error' || this.d.progress?.get()?.at === 'undo';
  }

  /**
   * The connected device isn't the one the page was about: the page starts again with that one's own restore points, when
   * this browser has any, and says so. Nothing goes on by itself. False: it has none, or a way back is under way on the other.
   */
  private async openDevice(serial: string): Promise<boolean> {
    if (this.undoBegan()) return false;
    const own = await this.restoresOf(await sha256Hex(new TextEncoder().encode(serial)));
    if (!own.points.length) return false;
    this.log('Stopped', 'this is another device than the restore point\'s: the page now shows its own, and nothing was changed');
    this.undoTurn++;
    this.set({ connecting: false, connectError: undefined, undo: { at: 'start', ...await this.openRestore(own), switched: true } });
    return true;
  }

  /** The restored system no longer trusts this browser. Only the owner can see it start. */
  confirmUndoStartup() {
    const u = this.state.undo;
    if (this.state.screen !== 'undo' || this.state.connecting || (u?.at !== 'startup' && u?.at !== 'restart-error')) return;
    if (u.at === 'restart-error') {
      this.d.progress?.set(undefined);
    }
    this.undoStats.progress('done', 'written', { source: u.source, skippedRemove: u.restarted === false || undefined });
    this.undoStats.finish('accepted', 'confirmed');
    this.log('', u.kind === 'changed' ? 'owner confirmed that it started' : 'owner confirmed the original start screen');
    this.set({ undo: { ...u, at: 'done', error: undefined }, connectError: undefined });
  }

  /** The files the frame says the restore image puts back (InPlaceCode `restored`); a manifest it can't read is refused. */
  private restoredFiles(manifest: Record<string, unknown> | undefined): readonly RestoredFile[] | undefined {
    const read = this.d.frame.imageFlow.inPlace?.restored;
    if (!read) return undefined;
    if (!manifest) throw new RestoreRefused(t('image.restorePoint.noManifest'));
    try { return read(manifest); } catch (e) { throw new RestoreRefused(t('image.restorePoint.refused', { reason: (e as Error).message })); }
  }

  /**
   * What was read (`seen`) on the device of these restore points, and the entries that aren't its own (`rest`). The
   * restore points an entry was made with say which device that was. Where none of them is here, or one doesn't say,
   * the entry counts for every device that has none of its own: until USB reads the files again, or its system is written.
   * Its files are `elsewhere` then, and so are those of an entry whose restore points name no device.
   */
  private async seenOf(points: readonly KnownRestore[]): Promise<{ files: readonly SeenFile[]; own?: SeenDevice; rest: readonly SeenDevice[]; open: boolean }> {
    const all = this.seen.get();
    if (!all.length) return { files: [], rest: [], open: false };
    const device = points.find((p) => p.device)?.device;
    const known = new Map<KnownRestore, string>();
    const know = async (l: readonly KnownRestore[]) => { for (const p of l) known.set(p, await restorePointId(p)); };
    const knownOf = (x: SeenDevice) => [...known].filter(([, id]) => x.points.includes(id)).map(([p]) => p);
    await know([...points, ...this.pickedRestores]);
    // another device's in this browser: read only for an entry these don't place
    if (all.some((x) => !knownOf(x).length)) for (const k of await this.store().restores().catch(() => [])) {
      const p = await this.store().getRestore(k.serial, k.digest).then((files) => files && this.readRestore(files, k)).catch(() => undefined);
      if (p) await know([p]);
    }
    const whose = all.map((x) => {
      const by = knownOf(x);
      return !by.length ? 'open' : by.some((p) => points.includes(p) || !device || !p.device || p.device === device) ? 'own' : 'other';
    });
    // the last of its own: it took over what counted when it was made
    const own = all.filter((_, i) => whose[i] === 'own').at(-1);
    const sure = !!own && !!device && knownOf(own).some((p) => p.device === device);
    const files = own ? own.files : all.filter((_, i) => whose[i] === 'open').flatMap((x) => x.files);
    return { files: sure ? files : files.map((f) => ({ ...f, elsewhere: true as const })), ...(own ? { own } : {}),
      rest: all.filter((_, i) => whose[i] !== 'own'), open: whose.includes('open') };
  }

  /** A file of the device's system as Kiln just read it: kept, so the buttons don't write what USB has ruled out. */
  private async sawFile(path: string, sha256: string, unplaced: readonly string[] = []) {
    const { files, own, rest } = await this.seenOf(this.undoHere);
    this.undoSeen = [...files.filter((f) => f.path !== path), { path, sha256, ...(unplaced.length ? { unplaced: [...unplaced] } : {}) }];
    this.seen.set([...rest, { points: [...new Set([...own?.points ?? [], ...await Promise.all(this.undoHere.map(restorePointId))])], files: [...this.undoSeen] }]);
  }

  /** The device's system changes now: what was read on it says nothing any more. `made`: the restore point an install just made of it. */
  private async outdateSeen(made?: readonly NamedPart[]) {
    this.undoSeen = [];
    if (!this.seen.get().length) return;
    const points = made ? [await this.readRestore(made)] : this.undoHere;
    const { own, rest, open } = await this.seenOf(points);
    this.seen.set(open ? [...rest, { points: [...new Set([...own?.points ?? [], ...await Promise.all(points.map(restorePointId))])], files: [] }] : rest);
  }

  /** One of the system's files over adb. Undefined: Kiln couldn't read it, which says nothing about the device. One that's gone is a refusal. */
  private async systemFile(p: PanelShell, path: string, size: number): Promise<Uint8Array | undefined> {
    const name = path.slice(path.lastIndexOf('/') + 1) || path;
    try {
      if (!p.pull) throw new Error('this connection can\'t read files');
      return await pullWithin(p, path, size, READ_BACK_MS);
    } catch (e) {
      // the path comes from the restore point's manifest: one quoted argument, never shell syntax
      const gone = await bounded(p, this.d.frame).run(`ls ${q(path)}`).then((r) => /no such file/i.test(r.out)).catch(() => false);
      if (gone) await this.sawFile(path, '');
      if (gone) throw new RestoreRefused(t('image.restorePoint.gone', { name, the: this.d.frame.the }));
      this.log('', `not checked: ${name} (Kiln couldn't read it: ${(e as Error).message})`);
      return undefined;
    }
  }

  /**
   * Before the restart into fastboot, while the device still lets this browser in: which restore point fits it, by its
   * files read over adb's sync. What an install wrote, or still the original, is what a restore expects; anything else,
   * or a file that's gone, means something else changed the system since, and the old blocks may no longer belong to
   * that file, so nothing is written. An install no restore point here records is recognized, but not where its file
   * lies: refused too, and that install's zip is the way on. False: the page asks the person first. Whatever it reads is
   * kept (sawFile), a file that fits too: it rules the other restore points out. One it can't read now stays as it was
   * last read.
   */
  private async fitDevice(p: PanelShell): Promise<boolean> {
    const the = this.d.frame.the, u = this.state.undo!, options = this.undoOptions;
    const ask = (view: Partial<UndoView>) => { this.set({ connecting: false, undo: { ...this.state.undo!, checking: undefined, ...view } }); return false; };
    if (!options.length) return ask({});
    if (options.every((x) => x.as === 'changed')) return ask({});
    const files = options.flatMap((x) => x.point.restored);
    const first = files[0];
    if (!first) return true; // a frame that doesn't say which files: the checks in fastboot are all there are
    this.log(`Checking ${the}'s files against the restore point`);
    const most = (path: string) => Math.max(0, ...options.flatMap((x) => x.system.flatMap((y) => y.restored.filter((f) => f.path === path).flatMap((f) => [f.size, f.written?.size ?? 0]))));
    const got = await this.systemFile(p, first.path, most(first.path));
    const read = new Map<string, Uint8Array>(); // the other files, once they had to say which one fits
    let x = u.chosen !== undefined ? options[u.chosen] : options.length === 1 ? options[0] : undefined;
    if (got) {
      const { fit, unplaced } = await fittingOptions(options, first.path, got, this.changedByInstall());
      await this.sawFile(first.path, await sha256Hex(got), unplaced.flatMap((y) => y.point.restored.filter((f) => f.path === first.path).map((f) => f.sha256.toLowerCase())));
      if (!fit.length) throw new RestoreRefused(unplaced.length ? t('image.restorePoint.elsewhere', { name: nameOf(first.path), the }) : t('image.restorePoint.changed', { name: nameOf(first.path), the }));
      if (!x || !fit.includes(x)) {
        const left = fit.length > 1 ? await this.fitOthers(p, fit, first.path, most, read) : fit;
        x = left.length === 1 ? left[0] : undefined;
        if (!x) { this.undoOptions = left; return ask({ ...this.optionsView(left), source: undefined, kind: undefined, misfit: undefined, risk: undefined, chosen: undefined, fitAll: true }); }
      }
    }
    if (!x) return ask({ fitAll: true });
    if (x.as === 'changed') throw new RestoreRefused(t('image.restorePoint.later', { the }));
    const view = this.takeOption(x);
    let all = true;
    for (const f of x.point.restored) {
      const name = nameOf(f.path);
      const now = f.path === first.path ? got : read.get(f.path) ?? await this.systemFile(p, f.path, most(f.path));
      if (!now) { all = false; continue; }
      const state = await fileStateAmong(x.point, f, now, x.system, this.changedByInstall());
      await this.sawFile(f.path, await sha256Hex(now), state === 'unplaced' ? [f.sha256.toLowerCase()] : []);
      if (state === 'unplaced') throw new RestoreRefused(t('image.restorePoint.elsewhere', { name, the }));
      if (state === 'other') throw new RestoreRefused(t('image.restorePoint.changed', { name, the }));
      this.log('', state === 'written' ? `${name} on ${the} is what an install wrote over the file this restore point holds` : `${name} on ${the} is the file this restore point holds: the restore writes the same bytes back`);
    }
    // files that fit don't say which blocks they lie in, and one that can't be used may be the one that knows
    if (u.blocked && !u.unlisted && this.sameAsBad(x)) throw new RestoreRefused(t('image.restorePoint.onlyZip', { name: nameOf(first.path), the }));
    if (u.blocked && !all) throw new RestoreRefused(t('image.restorePoint.unchecked', { the }));
    // a file that didn't fit when it was last read, and that couldn't be read now, still doesn't
    if (this.misfitOf(x)) throw new RestoreRefused(t('image.restorePoint.unfit', { the }));
    // a file this restore point doesn't hold can still be an install's: read, so the page says what stays
    const origins = this.d.frame.imageFlow.inPlace?.restoreOrigin;
    const left = x.left;
    for (const path of x.point.lacks.filter((y) => !left.includes(y))) {
      const now = await this.systemFile(p, path, 64 * 1024 * 1024).catch(() => undefined);
      if (now && await origins?.of(path, now) !== 'original') { this.undoPoint = { ...this.undoPoint!, as: 'partly', left: [...this.undoPoint!.left, path] }; view.kind = 'partly'; }
    }
    this.undoDeviceChecked = all;
    this.set({ undo: { ...this.state.undo!, source: view.source, kind: view.kind, options: undefined, differ: undefined, chosen: undefined, fitAll: undefined } });
    return true;
  }

  /**
   * Of several restore points the device's first file fits, the ones its other files (`read`, by path) fit too, by the
   * check the one Kiln goes on with has to pass anyway. One that doesn't hold a file stays, and so does each when Kiln
   * can't read it. None left: refused, as each of them would be.
   */
  private async fitOthers(p: PanelShell, fit: readonly RestoreOption<KnownRestore>[], first: string, most: (path: string) => number, read: Map<string, Uint8Array>): Promise<RestoreOption<KnownRestore>[]> {
    const the = this.d.frame.the;
    let left = [...fit];
    for (const path of new Set(fit.flatMap((x) => x.point.restored.map((f) => f.path)).filter((y) => y !== first))) {
      if (left.length < 2) break;
      let gone: unknown, now: Uint8Array | undefined;
      try { now = await this.systemFile(p, path, most(path)); } catch (e) { gone = e; } // none that holds it fits then
      if (!now && !gone) continue;
      const states = await Promise.all(left.map(async (x) => {
        const f = x.point.restored.find((y) => y.path === path);
        return { x, f, state: !f ? undefined : now ? await fileStateAmong(x.point, f, now, x.system, this.changedByInstall()) : 'other' };
      }));
      if (now) {
        read.set(path, now);
        await this.sawFile(path, await sha256Hex(now), states.flatMap(({ f, state }) => (f && state === 'unplaced' ? [f.sha256.toLowerCase()] : [])));
      }
      const fits = states.filter(({ state }) => state !== 'other' && state !== 'unplaced').map(({ x }) => x);
      if (!fits.length) throw gone ?? new RestoreRefused(states.some(({ state }) => state === 'unplaced') ? t('image.restorePoint.elsewhere', { name: nameOf(path), the }) : t('image.restorePoint.changed', { name: nameOf(path), the }));
      left = fits;
    }
    return left;
  }

  private async restart(p: PanelShell) {
    if (!p.rebootToBootloader) throw new Error(`this connection can't restart ${this.d.frame.the}: put it in fastboot by hand`);
    this.log(`Restarting ${this.d.frame.the} into fastboot`);
    await p.rebootToBootloader();
  }

  /** Inside the click: the browser's device list opens first, then Kiln's checks read the device's fastboot (read-only). */
  async connectFastboot(): Promise<void> {
    const req = this.d.requestFastboot();
    const sel = this.selected;
    this.connects++; // an older restart still out must not clear this one's state
    this.set({ connecting: true, connectError: undefined });
    // the connection, kept only where a later step goes on with it: the warning after checks that passed, or an
    // in-place install's second session; every other way out lets go of it, so Connect again opens the device fresh
    let fb: FastbootLike | undefined;
    let keep = false;
    try {
      fb = await req;
      const fastboot = await this.d.frame.imageFlow.checkFastboot(fb);
      // another image was picked (or a link opened) while this ran: its checks belong to that install, not this one
      if (sel !== this.selected) return;
      this.fb = fb;
      const r = this.recipe;
      // a community image's userdata goes on as published, at its own size: the partition must hold it (Glassworks builds one to fit)
      // (with the network saved, the copy Kiln makes is the same size, so the same holds)
      const floor = this.d.frame.imageFlow.communityUserdata;
      const publishedUserdata = !!floor && r.steps.some((x) => x.do === 'flash' && x.partition === 'userdata' && sourceFile(r, x.file)?.name === floor.file);
      if (floor && r.community && publishedUserdata && fastboot.userdataBytes < floor.bytes) {
        fastboot.checks.push({ what: t('image.check.userdata', { name: r.name }), found: t('image.check.bytes', { n: String(fastboot.userdataBytes) }), ok: false, need: t('image.check.userdataNeed', { n: String(floor.bytes) }) });
        fastboot.ok = false;
      }
      for (const c of fastboot.checks) this.log('', `${c.ok ? 'ok ' : 'NO '} ${c.what}: ${c.found}`);
      fastboot.info.forEach((i) => this.log('', i));
      if (this.inPlace && fastboot.ok) {
        // the bundle and both sessions must be one device's: its serial, from its fastboot (kept in this tab, never logged)
        const serial = (await fb.getvar('serialno').catch(() => '')).trim();
        if (sel !== this.selected) return;
        if (!serial) { this.set({ connecting: false, connectError: t('image.connect.noSerialFastboot', { the: this.d.frame.the }) }); return; }
        // the second session goes on from its fastboot pause; a step that stopped with an error (in either session) runs
        // again itself, on the same device: a write that failed partway is written again, not skipped
        const stopped = this.stoppedAt;
        if (this.state.round === 2 || stopped !== undefined) {
          if (this.serial && serial !== this.serial) {
            this.set({ connecting: false, connectError: t('image.connect.otherDevice') });
            return;
          }
          this.serial = serial;
          keep = true;
          this.set({ connecting: false, fastboot, screen: 'working', error: undefined });
          void this.runFrom(stopped ?? (this.cursor ?? this.indexOf(this.recipe, 'fastboot')) + 1);
          return;
        }
        this.serial = serial;
      }
      keep = fastboot.ok;
      this.set({ connecting: false, fastboot, screen: fastboot.ok ? 'confirm' : 'fastboot' });
    } catch (e) {
      if (sel !== this.selected) return;
      this.set({ connecting: false, connectError: this.connectWords(e, true) });
    } finally {
      // a call another pick overtook leaves the device alone: a newer Connect may have it open
      if (!keep && sel === this.selected) this.letGo(fb);
    }
  }

  /** The planned steps from the first write on: what flash() runs, and what the install screen lists. */
  writes(): PlannedStep[] {
    const all = plan(this.recipe);
    return this.runningSteps(all.slice(all.findIndex((s) => s.do === 'confirm') + 1));
  }

  /**
   * Runs the picked recipe from the warning on: Kiln's backup step, then its writes in order. Only
   * after Kiln's checks passed and the person confirmed everything on the device is replaced.
   */
  async flash(): Promise<void> {
    const s = this.state;
    const fb = this.fb;
    if (!fb || !s.fastboot?.ok || !s.understood || s.screen === 'working') return;
    this.lastError = undefined;
    if (!this.recipe.community) {
      this.stats.begin(this.frame.id, this.d.simulated, 'patch', 'connected');
      if (this.stats.active) this.stats.connection = fb;
    }
    if (this.inPlace) return this.runFrom(0);
    const r = this.recipe;
    const steps = this.writes();
    const work = (step: WorkStep, x: number) => this.set({ work: { step, x } });
    const now = () => performance.now();
    const secs = (ms: number) => `${(ms / 1000).toFixed(1)} s`;
    const first = steps.find((x) => x.do !== 'backup');
    this.d.progress?.set({ at: 'written', image: r.id });
    this.set({ screen: 'working', error: undefined, flashFailed: false, communityWifi: undefined, firstBoot: undefined, work: { step: first?.do === 'patch' ? 'patch' : first?.do === 'flash' ? `flash-${first.partition}` as WorkStep : 'restart', x: 0 } });
    // what an earlier attempt made (Glassworks' images, a userdata with a network) is made again by its
    // own step, or not at all: a retry with the network cleared must write userdata as published
    this.made = Object.create(null);
    let building = false, reading = false;
    const network = s.wifi.ssid ? { ssid: s.wifi.ssid, password: s.wifi.password } : undefined;
    // what a flash step writes: with no network, a wifi step's file is what it would have started from
    const writtenName = (name: string) => (!network && wifiStep(r, name) ? wifiStep(r, name)!.file : name);
    try {
      // the device's LK can't read anything back: Kiln's backup step is the record of what it writes
      this.log(`Backup: none possible, ${this.d.frame.the}'s bootloader can't read anything back. What Kiln writes:`);
      for (const x of steps) {
        if (x.do !== 'flash') continue;
        const src = sourceFile(r, x.file);
        if (!src) continue; // built by Kiln (Glassworks' patch)
        // what Kiln changes in it on the way: one file each
        const name = writtenName(x.file);
        const changes = [...(systemKeyStep(r, name) ? ['this browser\'s adb key in place of the one it lets in without asking'] : []),
          ...(adbKeyStep(r, name) || adbKeyStep(r, wifiStep(r, name)?.file ?? '') ? ['this browser\'s adb key in place of the published one'] : []),
          ...(network && wifiStep(r, name) ? ['the Wi-Fi network saved in it'] : [])];
        this.log('', changes.length ? `${src.name}: SHA-256 ${src.sha256} as published, with ${changes.join(' and ')}` : `${src.name}: SHA-256 ${src.sha256}, as ${r.name}'s release publishes it`);
      }
      // every published file this install writes, opened and checked now, before the first write; those very Blobs go to
      // fastboot, so a file another tab changed can't leave one partition written and the other not. A userdata with the
      // network saved is made later by the wifi step, which hashes its source as it reads it.
      const verified: Record<string, Blob> = Object.create(null);
      reading = true;
      for (const x of steps) {
        if (x.do !== 'flash' || verified[x.file]) continue;
        const want = r.files.find((f) => f.name === writtenName(x.file));
        if (!want) continue; // made by Kiln: Glassworks' patch, or a copy the system-key, adb-key or wifi step hashes as it reads
        const blob = await this.d.images.file(want.name);
        this.log('', `${want.name}: checking it again before writing`);
        await this.d.images.check(blob, want, () => {});
        verified[x.file] = blob;
      }
      reading = false;
      for (const step of steps) {
        if (step.do === 'patch') {
          const adbKey = this.d.adbKey();
          if (!adbKey) throw new Error('Kiln has no adb key for this browser yet. Reload the page and try again.');
          this.log('Building the images');
          building = true;
          // each build step's time, in the log: where the minutes go on a real device
          let at = { step: '', t: now() };
          const built = (step: string) => { if (at.step && at.step !== step) this.log('', `${at.step}: built in ${secs(now() - at.t)}`); if (at.step !== step) at = { step, t: now() }; };
          this.made = Object.assign(Object.create(null) as Record<string, Blob>, await this.d.images.build({
            apk: this.d.apk()!, bootAnimation: await this.d.bootAnimation?.(), settings: await this.d.settings?.(), framework: await this.d.framework?.(),
            adbKey, userdataBytes: s.fastboot.userdataBytes, fill: !s.noFill, ...(s.fastboot.deviceMac ? { deviceMac: s.fastboot.deviceMac } : {}),
            // the flag only: the key stays in this tab until the first start
            ...(this.apiKey ? { apiKeyHandover: true } : {}),
          }, (step, x) => { built(step); work(step, x); }));
          built('');
          building = false;
          this.log('', `Kiln built: ${step.makes.join(', ')}`);
        } else if (step.do === 'system-key') {
          const adbKey = this.d.adbKey();
          if (!adbKey) throw new Error('Kiln has no adb key for this browser yet. Reload the page and try again.');
          reading = true;
          this.log('Putting this browser\'s adb key in its system image');
          work('system-key', 0);
          this.made[step.makes] = await this.d.images.systemKey({ system: r.files.find((f) => f.name === step.file)!, makes: step.makes, adbKey }, (x) => work('system-key', x));
          reading = false;
          this.log('', `${step.file} letting in this browser's key without asking, in place of the one it hardcodes, and nothing else changed`);
        } else if (step.do === 'adb-key') {
          const adbKey = this.d.adbKey();
          if (!adbKey) throw new Error('Kiln has no adb key for this browser yet. Reload the page and try again.');
          reading = true;
          this.log('Putting this browser\'s adb key in its userdata');
          work('adb-key', 0);
          this.made[step.makes] = await this.d.images.adbKey({ userdata: r.files.find((f) => f.name === step.file)!, makes: step.makes, adbKey }, (x) => work('adb-key', x));
          reading = false;
          this.log('', `${step.file} with this browser's key in /misc/adb/adb_keys in place of the published one, and nothing else changed`);
        } else if (step.do === 'wifi') {
          if (!network) continue; // not planned without one (writes()): userdata goes on as published
          const key = steps.find((x): x is Extract<PlannedStep, { do: 'wifi-on' }> => x.do === 'wifi-on');
          reading = true;
          if (key?.key) {
            // the image's published key, checked now: the restart deletes the downloads, and it is needed after it
            this.imageConnect = this.d.adbWithKey?.(await readImageKey(this.d.images, r.files.find((f) => f.name === key.key)!));
          }
          this.log('Saving the Wi-Fi network you entered'); // never its name: logs end up in failure reports (CLAUDE.md rule 2)
          work('wifi', 0);
          const file = (n: string) => r.files.find((f) => f.name === n)!;
          // on the copy the adb-key step made, when it starts from one
          const made = adbKeyStep(r, step.file) ? step.file : undefined;
          this.made[step.makes] = await this.d.images.wifi({ userdata: sourceFile(r, step.file)!, ...(made ? { made } : {}), system: file(step.template), makes: step.makes, wifi: network }, (x) => work('wifi', x));
          reading = false;
          this.set({ communityWifi: 'saved' });
          this.log('', `${step.file} with the network saved in /misc/wifi/wpa_supplicant.conf, and nothing else changed`);
        } else if (step.do === 'flash') {
          const id = `flash-${step.partition}` as WorkStep;
          const name = writtenName(step.file);
          const blob = this.made[name] ?? verified[step.file];
          if (!blob) throw new Error(`Kiln has no checked ${step.file} to write. Nothing more was written.`);
          const asIs = r.community && !this.made[name];
          this.log(`Flashing ${step.partition}${asIs ? ` with ${name} as published` : r.community ? ` with ${name}, built by Kiln from a checked download` : s.noFill ? ' (zeros as RAW, no FILL chunks)' : ''}`);
          this.set({ flashFailed: true }); // until the restart: a failure from here is the bootloader's
          work(id, 0);
          // sending is the bar; after it the bootloader writes (and may erase) with nothing to report
          const t0 = now();
          let sent: number | undefined;
          await fb.flashBlob(step.partition, blob, (x) => { if (x >= 1) sent ??= now(); work(id, x); });
          const end = now();
          this.log('', `${step.partition}: sent ${(blob.size / 2 ** 20).toFixed(1)} MiB in ${secs((sent ?? end) - t0)}, then ${this.d.frame.the} wrote it in ${secs(end - (sent ?? end))}`);
        } else if (step.do === 'restart') {
          this.set({ flashFailed: false });
          work('restart', 1);
          this.log(`Restarting ${this.d.frame.the}`);
          await fb.reboot();
          this.fb = undefined;
          this.made = Object.create(null);
          if (!r.community) this.d.flashedHere?.set(); // this browser's key is in the Glassworks it wrote: the keep step can read it next time
          // a reload from here goes to the step over adb still to come (Glassworks' first start, a community image's Wi-Fi
          // on); with none left, the install ends here and there is nothing to resume
          const after = steps.some((x) => x.do === 'first-start' || x.do === 'wifi-on');
          this.d.progress?.set(after ? { at: 'flashed', image: r.id } : undefined);
          // nothing kept any more: another install downloads again. The device is restarting into what was written, so a
          // storage error here is only logged: it mustn't turn a finished install into an error
          this.set({ files: waiting(r) });
          await this.d.images.discard().catch((e: Error) => this.log('', `deleting the downloads failed: ${e.message}`));
        }
      }
      const more = steps.some((x) => x.do === 'first-start' || x.do === 'wifi-on');
      if (!more) this.d.progress?.set(undefined); // a community image written as published: Kiln's part is over
      this.set({ screen: more ? 'adb' : 'done', ...(more ? {} : { changed: undefined }) });
    } catch (e) {
      this.log('Stopped', (e as Error).message);
      // a failed build dropped the fetched image (it may be patched halfway), and a stored file that is gone or
      // no longer checks out can't be written: either way, download again. A refused write keeps the downloads.
      this.lastError = e;
      this.set({ screen: 'error', error: (e as Error).message, ...(building || reading ? { files: waiting(r) } : {}) });
    }
  }

  /**
   * A device already flashed with Glassworks whose first start didn't finish (an error, or the page was reloaded):
   * its pick again; set-up follows it, as after any first start.
   */
  finishFirstStart() {
    if (this.recipe.community || this.state.screen === 'working') return;
    // the connection of a first start that stopped: let go, so Connect opens one fresh (not awaited: Connect's list stays in its click)
    const stale = this.panel;
    this.panel = undefined;
    void stale?.close?.().catch(() => {});
    this.set({ screen: 'adb', error: undefined, connectError: undefined, adbWaiting: false, work: undefined, flashFailed: false, firstBoot: undefined, notTaken: undefined });
  }

  /**
   * After the restart, inside the click: adb with this browser's key, then Kiln's first start (Glassworks). A device
   * still starting refuses the key: Kiln asks again every 5 s through the first start, and says so if it never lets in.
   * For a community image's wifi-on: this browser's key (or the image's own published one), then `svc wifi enable` and nothing else.
   */
  async connectAdb(): Promise<void> {
    if (this.recipe.community) return this.connectWifiOn();
    if (this.state.connecting) return;
    // every try has a deadline: the first `firstStartAuthMs`, each retry at most `authMs` (reopenAdb)
    const run = ++this.connects;
    // the screen says it waits from the pick on: the first try alone can take firstStartAuthMs (a real run, 2026-11-19)
    let pickedNow = false;
    const sleep = this.d.sleep ?? ((ms: number) => new Promise<void>((r) => setTimeout(r, ms)));
    const { reopenAdb, adbPicked } = this.d;
    const asking = askAdb({ request: (o) => this.d.requestAdb(o), ...(reopenAdb ? { reopen: (o) => reopenAdb.call(this.d, o) } : {}), ...(adbPicked ? { picked: () => adbPicked.call(this.d) } : {}) }, {
      firstAuthMs: this.d.frame.timings.firstStartAuthMs, authMs: this.d.frame.timings.authMs, sleep, tries: this.d.adbTries, windowMs: this.d.adbWindowMs,
      onPicked: () => { pickedNow = true; if (run === this.connects && this.state.connecting) this.set({ adbWaiting: true }); },
      onWait: (why) => {
        this.log('', `${cap(this.d.frame.the)} didn't let this browser in yet (${why}): it is still starting. Asking again in 5 s.`);
        this.set({ adbWaiting: true });
      },
    });
    this.set({ connecting: true, connectError: undefined, adbWaiting: pickedNow });
    const asked = await asking;
    if (!asked.panel) {
      const { last, picked, retried } = asked;
      const why = (last as Error).message;
      this.set({ connecting: false, adbWaiting: false, connectError: !picked && nothingPicked(last) ? pickedNothing(this.d.frame)
        : retried && !(last instanceof AdbBusy) ? capText(t('image.connect.refusedFirstStart', { the: this.d.frame.the, why })) : why });
      return;
    }
    let p = asked.panel;
    // an in-place install's app goes on the device whose system it wrote: another one that trusts this browser is turned
    // away before anything is installed, and the step stays here to connect the right one
    if (this.inPlace && this.serial) {
      const serial = (await bounded(p, this.d.frame).run('getprop ro.serialno').catch(() => ({ out: '' }))).out.trim();
      if (serial !== this.serial) {
        void p.close?.().catch(() => {});
        this.set({ connecting: false, adbWaiting: false, connectError: serial
          ? t('image.connect.otherDeviceWrote')
          : t('image.connect.noSerialAdb', { the: this.d.frame.the }) });
        return;
      }
    }
    this.panel = p;
    this.set({ connecting: false, adbWaiting: false, screen: 'working', work: { step: 'first-boot', x: 0 } });
    try {
      p = await this.untilStarted(p, run, sleep);
      this.panel = p;
      const k = this.state.key;
      // firstBoot hands the key back right after it starts the app (PR 575): the row turns to it there
      const onStep = (step: string, detail?: string) => {
        if (step.startsWith('Home Assistant API key')) this.set({ work: { step: 'hand-back', x: 0 } });
        this.log(step, detail);
      };
      // Home Assistant and the Wi-Fi are set-up's, next, over this same connection. An in-place recipe's app-install
      // installs the app itself (its image carries none)
      let fb: FirstStart;
      if (this.inPlace) {
        const apk = this.d.apk();
        if (!apk) throw new Error(this.d.apkBlocked?.() ?? t('image.noApk'));
        this.set({ work: { step: 'app-install', x: 0 } });
        await this.checkReadBack(p);
        this.log(`Installing ${this.d.frame.app.name}`);
        fb = await this.code().appInstall(p, { apk, onStep, sleep });
      } else fb = await this.d.frame.imageFlow.firstBoot(p, { onStep, sleep, ...(this.apiKey ? { apiKey: this.apiKey } : {}) });
      const key: KeyStep | undefined = k?.state === 'held' && fb.apiKey !== undefined
        ? { state: fb.apiKey ? 'handed' : 'refused', fingerprint: k.fingerprint } : k;
      if (fb.apiKey !== undefined) this.apiKey = undefined; // given back or refused: the tab lets go of it
      // before the screens change: the read takes seconds on a slow device, and the first screen must not show meanwhile
      if (this.stats.active) await this.stats.readBuild(p);
      this.stats.success();
      // the standard flow has the device from here. This page, if it is opened again, starts from its first screen; what
      // the first start found stays for Done (the home screen, the key, the way back)
      this.d.progress?.set(undefined); // installed: the standard flow's routes resume from here
      this.set({ screen: this.state.link ? 'download' : 'choose', firstBoot: fb, key, changed: undefined, work: { step: this.state.work?.step ?? 'first-boot', x: 1 } });
      this.d.handOver?.(p);
    } catch (e) {
      this.log('Stopped', (e as Error).message);
      this.lastError = e;
      this.set({ screen: 'error', error: (e as Error).message, ...(e instanceof NotTaken ? { notTaken: true } : {}) });
    }
  }

  /**
   * An in-place install's writes, read back where Kiln can: fastboot can't read them back on every device, so once the
   * device has started into them and lets this browser in, each file the frame's build named (`readBack`) comes back
   * over adb's sync and is hashed here. A file that isn't what Kiln wrote stops the install before the app goes on
   * (NotTaken), with the way back. A file Kiln can't read is said plainly and the install goes on: the write was checked
   * before it was sent and the device started on it, so a read that fails is no sign the write did, and the way back
   * stays there either way.
   */
  private async checkReadBack(p: PanelShell): Promise<void> {
    const the = this.d.frame.the;
    const files = this.readBack;
    if (!files) {
      this.log(`Not read back: what Kiln wrote`);
      this.log('', `this page has no record of which files the install changed, so Kiln can't read them back from ${the}. It goes on with the app.`);
      return;
    }
    if (!files.length) return;
    this.log(`Reading back what Kiln wrote, now that ${the} has started`);
    for (const f of files) {
      const name = f.path.slice(f.path.lastIndexOf('/') + 1) || f.path;
      let bytes: Uint8Array;
      try {
        if (!p.pull) throw new Error('this connection can\'t read files');
        bytes = await pullWithin(p, f.path, f.size, READ_BACK_MS);
      } catch (e) {
        this.log(`Not read back: ${name}`);
        this.log('', `Kiln couldn't read ${f.path} back from ${the} (${(e as Error).message}), so this write is unchecked. Kiln goes on with the app; if ${the} doesn't start it, the way back puts the original system back.`);
        continue;
      }
      const got = await sha256Hex(bytes);
      if (got !== f.sha256.toLowerCase()) {
        throw new NotTaken(`${name} on ${the} isn't what Kiln wrote (SHA-256 ${got.slice(0, 12)}…, expected ${f.sha256.slice(0, 12)}…). Nothing was installed.`);
      }
      this.log('', `${name} on ${the} matches what Kiln wrote`);
    }
  }

  /**
   * Waits for Android to say it has started (`sys.boot_completed`), at most 6 minutes. A device can reset its USB
   * partway through its start, after Kiln is in (an Android 6 device did, 2026-11-25: "Failed to execute
   * 'transferOut' on 'USBDevice'"): the poll's next call fails, so Kiln lets go and connects to the same device again,
   * with no list, as the first connect asks again. The 6 minutes are one deadline for the polls and the reconnects
   * together: a reconnect gets only what is left of it. In: the device as connected. Out: the device as connected now.
   */
  private async untilStarted(first: PanelShell, run: number, sleep: (ms: number) => Promise<void>): Promise<PanelShell> {
    let p = first;
    const { reopenAdb } = this.d;
    const limit = 6 * 60_000;
    // the time spent: the clock, or what was slept when sleeping takes no time (a simulated device)
    const t0 = Date.now();
    let slept = 0;
    const wait = async (ms: number) => { await sleep(ms); slept += ms; };
    const left = () => limit - Math.max(Date.now() - t0, slept);
    const late = () => new Error(`${this.d.frame.the} didn't finish starting in 6 minutes`);
    for (;;) {
      if (left() <= 0) throw late();
      let started: boolean;
      try {
        // bounded (2× readMs): first-boot dexopt can pause adbd longer than a normal read, while a true stall still aborts
        started = (await within(p, 'getprop sys.boot_completed', this.d.frame.timings.readMs * 2, this.d.frame.the)).out.trim() === '1';
      } catch (e) {
        if (!reopenAdb || run !== this.connects) throw e;
        const why = (e as Error).message;
        this.log('', `${cap(this.d.frame.the)} dropped the USB connection while it starts (${why}). Connecting again.`);
        const stale = p;
        // Wait briefly for the dropped USB handle to release before reopening; on Windows WinUSB, reopening
        // immediately while close() is still tearing down the old claim can transiently throw AdbBusy.
        if (stale.close) {
          let timer: ReturnType<typeof setTimeout> | undefined;
          await Promise.race([
            stale.close().catch(() => {}),
            new Promise<void>((r) => { timer = setTimeout(r, 2000); }),
          ]).finally(() => clearTimeout(timer));
        }
        try { p = await this.reconnect(reopenAdb, wait, e, left); } catch (e2) { if (left() <= 5000) throw late(); throw e2; }
        this.panel = p;
        continue;
      }
      if (started) return p;
      await wait(2000);
    }
  }

  /**
   * The device picked, again with no list, every 5 s until it lets in: as the first connect, at most `adbTries` times,
   * and only while `left()` (the caller's deadline) has time; each try's wait for its key is cut to what is left.
   * Allows up to 3 consecutive `AdbBusy` results in case our own stale handle is still releasing, then stops.
   */
  private async reconnect(reopen: NonNullable<ImageDeps['reopenAdb']>, sleep: (ms: number) => Promise<void>, first: unknown, left: () => number = () => Infinity): Promise<PanelShell> {
    let last = first;
    let busy = 0;
    for (let i = 0; i < (this.d.adbTries ?? 60); i++) {
      if (left() <= 5000) break;
      await sleep(5000);
      const authMs = Math.min(this.d.frame.timings.authMs, Math.max(left(), 1000));
      try { return await reopen.call(this.d, { authMs }); } catch (e) { last = e; }
      if (last instanceof AdbBusy) { if (++busy >= 3) break; } else busy = 0;
    }
    throw last;
  }

  private async connectWifiOn(): Promise<void> {
    if (this.state.connecting) return;
    const step = this.recipe.steps.find((x): x is Extract<PlannedStep, { do: 'wifi-on' }> => x.do === 'wifi-on');
    // the image's published key (step.key), or this browser's, which the adb-key step put in its userdata
    const published = !!step?.key;
    const run = ++this.connects;
    let p: PanelShell;
    if (published) {
      const req = this.imageConnect ? this.imageConnect() : Promise.reject(new Error(t('image.connect.noImageKey', { the: this.d.frame.the })));
      this.set({ connecting: true, connectError: undefined });
      try { p = await req; } catch (e) { this.set({ connecting: false, connectError: this.connectWords(e) }); return; }
    } else {
      // the device refuses this browser's key until its framework is up: ask again every 5 s, as the first start does
      const sleep = this.d.sleep ?? ((ms: number) => new Promise<void>((r) => setTimeout(r, ms)));
      const { reopenAdb, adbPicked } = this.d;
      const asking = askAdb({ request: (o) => this.d.requestAdb(o), ...(reopenAdb ? { reopen: (o) => reopenAdb.call(this.d, o) } : {}), ...(adbPicked ? { picked: () => adbPicked.call(this.d) } : {}) }, {
        firstAuthMs: this.d.frame.timings.firstStartAuthMs, authMs: this.d.frame.timings.authMs, sleep, tries: this.d.adbTries, windowMs: this.d.adbWindowMs,
        onPicked: () => { if (run === this.connects && this.state.connecting) this.set({ adbWaiting: true }); },
        onWait: (why) => {
          this.log('', `${cap(this.d.frame.the)} didn't let this browser in yet (${why}): it is still starting. Asking again in 5 s.`);
          this.set({ adbWaiting: true });
        },
      });
      this.set({ connecting: true, connectError: undefined });
      const asked = await asking;
      if (!asked.panel) {
        const { last, picked, retried } = asked;
        const why = (last as Error).message;
        this.set({ connecting: false, adbWaiting: false, connectError: !picked && nothingPicked(last) ? pickedNothing(this.d.frame)
          : retried && !(last instanceof AdbBusy) ? capText(t('image.connect.refused', { the: this.d.frame.the, why })) : why });
        return;
      }
      p = asked.panel;
    }
    this.set({ connecting: false, adbWaiting: false, screen: 'working', wifiOnFailed: false, error: undefined, work: { step: 'wifi-on', x: 0 } });
    try {
      this.log(published ? 'Switching Wi-Fi on, with the image\'s own published key: svc wifi enable' : 'Switching Wi-Fi on, with this browser\'s key: svc wifi enable');
      const on = await this.d.frame.imageFlow.wifiOn(p, this.d.sleep);
      this.imageConnect = undefined; // one connection only
      this.log('', on ? 'Android says Wi-Fi is on' : 'Android didn\'t confirm Wi-Fi is on');
      this.d.progress?.set(undefined);
      this.set({ screen: 'done', changed: undefined, communityWifi: on ? 'on' : 'unconfirmed', work: { step: 'wifi-on', x: 1 } });
    } catch (e) {
      this.log('Stopped', (e as Error).message);
      this.lastError = e;
      this.set({ screen: 'error', error: (e as Error).message, wifiOnFailed: true }); // installed already: Connect again, not a reinstall
    } finally {
      // WebUSB holds the device until the connection is released: a retry opens a fresh one
      await (p as PanelShell & { close?(): Promise<void> }).close?.().catch(() => {});
    }
  }

  /**
   * Where the error screen's Try again lands: the step that stopped, on its own screen. A first start (or its key
   * hand-back) connects over adb again (`adb`); a write or a build, on a device still in fastboot, connects fastboot
   * again (`fastboot`), unless its files went; anything else is the image's first screen (`image`), to download again.
   */
  tryAgainLands(): 'adb' | 'fastboot' | 'image' {
    const step = this.state.work?.step;
    if (step === 'first-boot' || step === 'hand-back' || step === 'app-install') return 'adb';
    // the bundle is gone from this browser: nothing can be built from it again, so the install starts over from its first screen
    if (this.inPlace && this.state.bundleLost) return 'image';
    // an in-place recipe: a stop in either fastboot session (its restart too) reconnects that session, where the step
    // that stopped runs again; its stage, bundle and finished writes stay
    if (this.inPlace && step) return 'fastboot';
    return step && step !== 'restart' && step !== 'wifi-on' && this.state.files.every((x) => x.state === 'ok') ? 'fastboot' : 'image';
  }

  /** The error screen's Try again (tryAgainLands). */
  tryAgain() {
    const at = this.tryAgainLands();
    if (at === 'adb') this.finishFirstStart();
    else if (at === 'fastboot') this.reconnectFastboot();
    else this.retry();
  }

  /** From an error: back to the image's first screen, keeping what checked out (a fetched image builds again). */
  /**
   * Whether an in-place install can start over honestly from here: nothing running, and nothing written to the system
   * yet (the stage changed only the device's app data). On the receive and second fastboot screens, the restore point,
   * and an error before the second session's first write. Not once a system write began, nor after the restart into
   * what was written: the way back from there is the restore point.
   */
  canStartOver(): boolean {
    if (!this.inPlace || this.busy() || this.state.connecting || this.began.size || this.wrote.size) return false;
    const s = this.state.screen;
    if (s === 'receive' || s === 'restore-point') return true;
    if (s === 'fastboot') return this.state.round === 2;
    if (s === 'error') return !!this.state.round && this.tryAgainLands() === 'fastboot' && this.state.work?.step !== 'restart';
    return false;
  }

  /** Continue, on the resume screen: the step the mark resumed on, as it was. */
  continueResume() { if (this.state.resumed) this.set({ resumed: undefined }); }

  /**
   * What this install has written to the device so far, for the rail's locks and the resume screen: nothing; an
   * in-place install's stage (the setup agent, in the app data: Start over can still begin again); or the system.
   */
  written(): 'none' | 'stage' | 'system' {
    const s = this.state;
    if (this.inPlace) {
      if (this.began.size || this.wrote.size || s.screen === 'adb' || s.work?.step === 'app-install') return 'system';
      // the first session's fastboot and warning come before the stage's write: nothing is on the device yet
      if (s.round === 1 && !s.resumed && (s.screen === 'fastboot' || s.screen === 'confirm')) return 'none';
      return s.round || s.resumed ? 'stage' : 'none';
    }
    if (s.screen === 'working' || s.screen === 'adb' || (s.screen === 'error' && s.work) || s.resumed === 'flashed') return 'system';
    return 'none';
  }

  /** Whether the session is busy (a write, a connection, a transfer): no way back is offered meanwhile. */
  idle(): boolean { return !this.busy(); }

  askStartOver(ask = true) { if (this.canStartOver()) this.set({ startingOver: ask }); else if (this.state.startingOver) this.set({ startingOver: false }); }

  /**
   * Start over, once asked: the run's agent secret, serial, bundle and restore point go, and so does the mark a reload
   * resumes from, and the install opens on its first screen. What the person gave stays (the Wi-Fi, the APK), and the
   * bundle this browser kept stays too: a new run that finds the same blocks takes it again.
   */
  startOver(): void {
    // only once asked (askStartOver): the screen has said what it resets
    if (!this.state.startingOver || !this.canStartOver()) return;
    this.stats.abandonCurrent('leftFlow');
    this.undoStats.leave();
    this.receiving?.abort();
    this.receiving = undefined;
    this.watching?.abort();
    this.watching = undefined;
    void this.receiver?.cancel().catch(() => {});
    this.receiver = undefined;
    this.agentSaid = false;
    this.secret = undefined;
    this.serial = undefined;
    this.bundle = undefined;
    this.restore = undefined;
    this.restoreAt = undefined;
    this.wrote = new Set();
    this.began = new Set();
    this.readBack = undefined;
    this.made = Object.create(null);
    this.cursor = undefined;
    this.fb = undefined;
    this.run++;
    this.savedFor = undefined;
    this.d.progress?.set(undefined);
    this.log('Started over', 'the setup agent stays in the app data until the next run writes it again');
    this.set({ startingOver: false, round: undefined, receive: undefined, restorePoint: undefined, leftHotspot: undefined, changed: true, connectError: undefined });
    this.retry();
  }

  retry() {
    this.stoppedAt = undefined;
    this.set({ bundleLost: undefined, notTaken: undefined, wifiOnFailed: false, screen: this.recipe.community ? 'download' : 'image', error: undefined, work: undefined, fastboot: undefined, understood: false, flashFailed: false });
  }

  /**
   * After a write the bootloader refused: build again with zeros as RAW blocks instead of FILL
   * chunks (whether the device's LK takes FILL is the open question), then fastboot again.
   */
  retryWithoutFill() { this.set({ noFill: true, screen: 'fastboot', error: undefined, work: undefined, fastboot: undefined, understood: false, flashFailed: false, restarted: true }); }

  /** Done, with another launcher still a home app: hide it again and check HOME (the device can't answer a chooser). */
  async fixHome(): Promise<void> {
    if (!this.panel || !this.state.firstBoot || this.state.fixing) return;
    this.set({ fixing: true });
    try {
      const { home } = await this.d.frame.imageFlow.makeOnlyHome(this.panel, this.log, this.d.sleep);
      this.set({ firstBoot: { ...this.state.firstBoot, home } });
    } catch (e) {
      this.log('', `fixing the home screen failed: ${(e as Error).message}`);
    } finally {
      this.set({ fixing: false });
    }
  }
}

/** A Blob's bytes: its own arrayBuffer, or through FileReader (jsdom's Blob, in the tests, has none). */
function blobBytes(b: Blob): Promise<Uint8Array> {
  if (typeof b.arrayBuffer === 'function') return b.arrayBuffer().then((x) => new Uint8Array(x));
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(new Uint8Array(r.result as ArrayBuffer));
    r.onerror = () => reject(r.error ?? new Error('Kiln couldn\'t read an image it built'));
    r.readAsArrayBuffer(b);
  });
}

/** A small Blob's text, through FileReader (in every browser, and in jsdom for the tests). */
function blobText(b: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(String(r.result));
    r.onerror = () => reject(r.error ?? new Error('Kiln couldn\'t read the image\'s key'));
    r.readAsText(b);
  });
}

/**
 * A recipe's published adb key (a community image's project key), read from storage and checked against its
 * pin as the very Blob it reads, as PKCS#8 bytes: the one key loader for every step that uses it
 * (wifi-on here; restarting a device on a community image into fastboot next). Held in memory by the caller,
 * never stored. Throws WrongImage when it isn't the pinned key.
 */
export async function readImageKey(images: Pick<ImageMaker, 'file' | 'check'>, want: ImageFile): Promise<Uint8Array> {
  const blob = await images.file(want.name);
  await images.check(blob, want, () => {});
  return pemToPkcs8(await blobText(blob));
}
