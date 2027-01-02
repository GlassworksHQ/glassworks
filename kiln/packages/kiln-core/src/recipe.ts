// What one frame tells InstallFlow: how to recognise the device, what to back up, what to write,
// and how to set the app up. InstallFlow owns the order, the progress, the backup before any write,
// the read-back of every write, and that boot is written last.
import type { PanelShell } from '@glassworks/adb';
import type { Fastboot } from '@glassworks/fastboot';
import type { FelDevice } from '@glassworks/fel';
import type { BackupMeta, KernelLine } from './backup';
import type { Heard } from './serial';

/**
 * The device the connect step opens: FEL by default, or the frame's own (`FrameCode.usb.requestLoader`, e.g. a RockUSB
 * Loader). The engine only gives it a log.
 */
export interface LoaderDevice {
  log: (line: string) => void;
  /**
   * Told what the loader hears while it waits for the person to switch the device on, each time that changes, and
   * `undefined` once the wait is over. Only a loader on a serial console waits like that (serial.ts).
   */
  heard?: (h: Heard | undefined) => void;
  close?(): Promise<void>;
  /** True when the panel already held Kiln's temporary loader on arrival (an earlier run stopped before restoring stock). */
  readonly hadTemporaryLoader?: boolean;
}

/**
 * What the install step reads and writes the device through: U-Boot's fastboot by default, or the frame's own link that
 * answers the same calls (`FrameCode.usb`, kiln-core rockusb.ts). Every write is read back before it returns.
 */
export type InstallerLink = Pick<Fastboot, 'log' | 'getvar' | 'partitionSize' | 'readPartition' | 'flashVerified' | 'reboot'> & {
  /** The part of the app storage `eraseStorage` erases, as it is now (BackupPlan.erasesStorage). Only reads. */
  readStorage?(): Promise<Uint8Array>;
  /** Erases the app storage so Android sets it up fresh, and reads it back (BackupPlan.erasesStorage). Throws `StorageNotErased`. */
  eraseStorage?(): Promise<void>;
  /** Before an install's first write: throws `WritesRefused` when the device couldn't take or keep what comes. Writes nothing. Returns a line for the log. */
  checkWrites?(): Promise<string>;
  /** Has the device's flash keep what was written so far before anything else is written, where a write's read-back doesn't already mean that. */
  flushWrites?(): Promise<void>;
  close?(): Promise<void>;
};

/**
 * A connect step that writes before the backup (a loader that has to be on flash to start, unlike FEL's RAM boot). Its
 * words replace "nothing is written" on the screen, and its progress counts as a write: a failure from then on says the
 * device may have changed. The frame must put the write back itself before the restart (`writesAfterBoot`), and its
 * `boot` must take nothing it can't recover from what stays on the device.
 */
export interface BootWrites {
  /** The screen's title while it writes. */
  title: string;
  /** The line under it: what is written, and what stays as it was. */
  sub: string;
}

/** `A`: the frame's asset names. `O`, `R`: what its app setup takes and returns. `D`: the device its connect step opens. */
export interface Recipe<A extends string, O, R, D extends LoaderDevice = FelDevice> {
  fel: {
    /** Throws unless the chip is this frame's (nothing written yet). Returns the line to log. */
    checkChip(fel: D): Promise<string>;
    /** Fetched, in this order, before `boot` runs (for both install and undo). */
    loader: readonly A[];
    /**
     * Fetched before `boot` runs on install only (never on undo), so a missing install asset stops a writing connect
     * step before touching flash without ever blocking backup-based undo.
     */
    installAssets?: readonly A[];
    /**
     * Optional non-branding assets prefetched before `boot` runs on install whenever `hasAsset` says the asset is
     * staged (regardless of the branding toggle), avoiding a late failure after a writing connect step.
     */
    optionalInstallAssets?: readonly A[];
    /**
     * Optional branding assets prefetched before `boot` runs on install when branding is enabled and `hasAsset` says
     * the asset is staged, avoiding a late failure after a writing connect step.
     */
    brandingAssets?: readonly A[];
    /** Starts the loader; it then brings up the installer link (fastboot) by itself. Writes nothing unless `writes` says so. */
    boot(
      fel: D,
      loader: Uint8Array[],
      onProgress: (x: number) => void,
      ask?: <T>(kind: 'fastboot' | 'adb' | 'connect' | 'reconnect', action: () => Promise<T>, signal: AbortSignal) => Promise<T>,
    ): Promise<void>;
    /** Set when `boot` writes to the device's flash: its words. Without it, `boot` writes nothing (FEL's RAM boot). */
    writes?: BootWrites;
    /** Original bytes to persist and verify before a writing connect step, including during Undo. */
    checkpoint?(fel: D): Promise<{ part: string; data: Uint8Array }>;
    /**
     * How long (ms) to poll already-permitted USB devices before asking for a click after the loader restarts.
     * Defaults to 4000 ms; frames whose second stage keeps the same USB VID:PID can wait longer so auto-reconnect
     * finishes without flashing the picker.
     */
    reconnectAskAfterMs?: number;
  };
  /** Throws unless the installer link shows this frame's partition layout. Returns the line to log. */
  checkLayout(fb: InstallerLink): Promise<string>;
  backup: BackupPlan;
  /** The patch step's subtitle while it works. */
  patching: string;
  /** The new boot image, made from the backed-up one. Unchanged is refused unless `backup.isPatched` said it was patched already. */
  patchBoot(ctx: PatchContext<A>): Promise<Uint8Array>;
  /** Other partitions to write, in order. Never boot: InstallFlow writes it after them, once. Each must be in `backup.parts` and `backup.restore`. */
  writesBeforeBoot(ctx: PatchContext<A>): Promise<FlashStep[]>;
  /**
   * Partitions written after boot, before the restart: what a writing connect step (`fel.writes`) changed, put back from
   * the backup. Never boot. Each must be in `backup.parts` and `backup.restore`, and undo writes it after boot too.
   */
  writesAfterBoot?(ctx: PatchContext<A>): Promise<FlashStep[]>;
  /**
   * Puts back what a writing connect step (`fel.writes`) changed when `install()` stops before touching any main
   * partition (layout check, backup read, patch, or pre-flash checks): restores from the stock copy still on the
   * device, verified, and restarts into the device's own software. Never called once flashing has started, so
   * recovery access stays available after an incomplete write.
   */
  restoreLoader?: (fb: InstallerLink, log: (line: string) => void) => Promise<void>;
  /** Installs and sets up the app over adb once the patched Android is up. */
  setUp(panel: PanelShell, opts: O, ctx: SetUpContext<A>): Promise<R>;
}

/** Outcome of comparing an installed boot image against a backup boot image before restoring. */
export interface BootCompareResult {
  status: 'match' | 'mismatch' | 'unreadable';
  /** True when the installed boot already matches the backup byte for byte. */
  stockAlready?: boolean;
  diffs?: readonly string[];
  summary?: string;
  reason?: string;
  /** For `unreadable`: whether the panel's installed boot or the chosen backup's boot failed to parse. */
  which?: 'installed' | 'backup';
  /** True when the installed boot image fails its own header `id` digest check (half-written or damaged). */
  corrupt?: boolean;
}

export interface BackupPlan {
  /** Read in this order and kept. Must include `boot` (read twice and patched) and every `restore` part. */
  parts: readonly string[];
  /** What undo writes back, in this order: boot (or `restoreBoot`) and everything `writesBeforeBoot` writes. Undo refuses a backup that lacks any of these. */
  restore: readonly string[];
  /** Partition name undo writes back for the boot image when install patches an alternate slot (defaults to `'boot'`). */
  restoreBoot?: string;
  /** Optional reader for earlier backup formats. Validate the archive before deriving any missing restore parts. */
  readUndoBackup?(zip: Blob, knownPrefixes?: Readonly<Record<string, string>>): Promise<{ id: string; files: Map<string, Uint8Array>; firmware?: string }>;
  /** Backup ids, and the zip's name, are `<idPrefix>-YYYYMMDD-HHMMSS`. */
  idPrefix: string;
  /** The IndexedDB database that keeps backups. It holds people's only copy of their original software: never rename it. */
  db: string;
  /**
   * Whether a boot image is already patched by this frame's installer (a re-run). Its backup isn't the
   * original software: undo refuses it, and a patch may give the same boot back.
   */
  isPatched(boot: Uint8Array): Promise<boolean>;
  /**
   * Compares the panel's current boot image against the backup's boot image before the first write on Undo.
   * Only checks parts that patching never modifies (kernel, DTB, os_version, non-logo RSCE entries).
   */
  compareBoot?: (installed: Uint8Array, backup: Uint8Array) => BootCompareResult | Promise<BootCompareResult>;
  /**
   * Reads the kernel's own line out of a boot image (`bootKernelLine` from `@glassworks/bootpatch`), so Undo can compare
   * the backup with the kernel the panel runs before it removes Glassworks. Leave it out until `uname -r` and `uname -v`
   * on a real panel were seen to match a backup's `boot`: some panels have a `kernel` partition too, and if that is the
   * one that runs, a right backup would look wrong. Without it, only recovery mode compares the software (`compareBoot`).
   */
  kernelLine?: (boot: Uint8Array) => KernelLine | undefined;
  /**
   * Whole-boot verifier (`isWholeBootImage` from `@glassworks/bootpatch`) used when a panel arrived with Kiln's
   * temporary loader: returns true only when the installed boot parses and matches its full standard header `id`
   * digest. If omitted, Kiln has no proof and keeps the temporary loader.
   */
  isWholeBoot?: (boot: Uint8Array) => boolean | Promise<boolean>;
  /**
   * Restore parts besides boot that an install rewrites, each with a test for this installer's own
   * copy (`what` names the part for people, e.g. "splash"). Undo refuses a backup where one is ours:
   * that part isn't the original, and undo would put ours back as if it were.
   */
  ours?: Readonly<Record<string, { what: string; is(data: Uint8Array): Promise<boolean> }>>;
  /**
   * Optional device-side check run during undo before any partition is written (e.g. verifying a saved loader copy
   * matches the connected device's untouched backup copy). Throw to refuse the backup before writing boot.
   */
  checkUndo?(fb: InstallerLink, files: ReadonlyMap<string, Uint8Array>): Promise<void>;
  /**
   * Undo erases the app storage (InstallerLink.eraseStorage) after every check and before its first write, because the
   * original system can't open what ours saved there. Every run erases it, and the frame's `undo` words say so. What is
   * erased is read and kept first. The app goes with it, so Undo has no Remove Glassworks step on such a frame: until
   * every check has passed, nothing on the device has changed.
   */
  erasesStorage?: true;
  /** The partition with Android's bootloader message. Undo reads it and stops before its first write when a request waits there or it can't be read; never written. */
  bootMessage?: string;
  /** What else the frame reads out of the bytes of `bootMessage`, as a line for Undo's log. It decides nothing. */
  bootMessageNote?: (data: Uint8Array) => string;
  /**
   * Optional default-pick tie-breaker when a newer candidate shows signs of an unfinished install (e.g. a partition
   * written by `writesBeforeBoot` before `boot` was touched). Given `candidate` and strictly `older` saved candidates
   * (newest first), returns the older ones (newest first) that match the same firmware without those signs.
   * Read only small parts through `readPart` (which checks the stored hash) so at most one full backup stays in
   * memory, and return `[]` whenever metadata hashes are absent or a part can't be read.
   */
  preferEarlier?(args: {
    candidate: BackupMeta;
    older: readonly BackupMeta[];
    readPart(meta: BackupMeta, part: string): Promise<Uint8Array | undefined>;
  }): Promise<readonly BackupMeta[]>;
}

export interface PatchContext<A extends string> {
  /** The backup just made, by partition. */
  backup: ReadonlyMap<string, Uint8Array>;
  asset(name: A): Promise<Uint8Array>;
  /** Whether an optional asset is staged (a file the frame adds only when it is there). */
  hasAsset?(name: A): Promise<boolean>;
  /** This browser's adb key, as the line adb_keys takes (without the newline). */
  adbPublicKey: string;
  /** Branded splash and boot animation; false is BRANDING=none in the CLI. */
  branding: boolean;
  log(line: string): void;
}

/** `what`: the title the UI shows while it writes. */
export interface FlashStep { part: string; data: Uint8Array; what: string }

export interface SetUpContext<A extends string> {
  asset(name: A): Promise<Uint8Array>;
  hasAsset(name: A): Promise<boolean>;
  /** A step heading, or with an empty step, a detail line under it. */
  step(step: string, detail?: string): void;
}

/**
 * The outside work each step of a frame's install relies on: step name to credit ids from the
 * frame's `frame.json` `credits` (frames/README.md#credits). Every frame installer exports one as
 * `credits`; Kiln shows those credits on the steps and the done screen, and its tests fail on an id
 * the frame doesn't credit, or on someone else's code-host link a step uses without a credit.
 */
export type StepCredits<S extends string = string> = Readonly<Partial<Record<S, readonly string[]>>>;
