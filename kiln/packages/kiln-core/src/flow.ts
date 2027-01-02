// A frame's FEL install script (fel-install.sh) in the browser, without the DOM: the UI drives it and renders its
// events, and a Recipe supplies what is particular to the device. WebUSB only opens a new device from
// a click, so where the panel re-enumerates (U-Boot's fastboot, then Android's adb) the flow asks the
// UI for a click unless permission was given before.
import type { AdbKey, PanelShell } from '@glassworks/adb';
import type { FelDevice } from '@glassworks/fel';
import { backupFile, backupId, isBackupIdTaken, verifyStoredFile, type BackupFile, type BackupMeta, type BackupStore } from './backup';
import type { BackupPlan, FlashStep, InstallerLink, LoaderDevice, PatchContext, Recipe } from './recipe';
import { LayoutMismatch, restartAfterVerification } from './rockusb';
import type { Heard } from './serial';
import { PendingReset, StorageNotErased, WipeFailed, assertNoPendingReset, checkNoPendingReset, checkWipe, queueWipe, readBootMessage, type BootMessage } from './wipe';

/** How long one adb check may take before the connection counts as gone (adbd restarted under it). */
const ADB_CHECK_MS = 10_000;
/** Longer than this without a look at a panel's first start, it isn't just restarting: picked late, moved, or the computer slept. */
const AWAY_MS = 60_000;
/** What the panel gets at least, to finish starting, from the moment Kiln looks again. */
const BACK_MS = 3 * 60_000;
/** How often it gets that: a panel that keeps restarting, and is slow to come back, must not wait forever. */
const AWAY_TIMES = 3;

/** A timeout proves only that Kiln never saw Android report a completed startup. */
export class StartupUnconfirmed extends Error {
  constructor() { super('the panel did not finish starting up'); }
}

export type Phase = 'boot' | 'backup' | 'patch' | 'flash' | 'verify';
/** The operation that stopped, independent of the progress bar (an app download can fail during "patch").
 * Only fixed values leave the flow here. The original error still reaches the caller unchanged. */
export interface InstallStop {
  check: 'layout' | 'backupRead' | 'bootMismatch' | 'bootInspect' | 'backupSave' | 'backupVerify'
    | 'bootPrepare' | 'appDownload' | 'writePlan' | 'flash' | 'verify' | 'restart';
  loader?: 'restored' | 'kept' | 'unconfirmed';
}
export type Bar = 'backup' | 'patch' | 'flash' | 'verify';
/**
 * `bars`: how full each of the four phase bars is (0..1), cumulative over the whole run, so a bar
 * never empties again when writing and checking alternate between partitions.
 */
export interface Progress { overall: number; phase: Phase; phasePct: number; title: string; sub: string; bars?: Partial<Record<Bar, number>> }
export type PartState = 'pend' | 'cur' | 'done';

/** Where the flow needs a click: WebUSB only opens a newly seen device from one. */
/** `connect`: an installed panel reached from a route (#/wifi…), not the first boot after flashing. */
export type AskKind = 'fastboot' | 'adb' | 'connect' | 'reconnect';

export interface FlowUi {
  log(line: string): void;
  progress(p: Progress): void;
  /** The device has to be switched on now, and this is what Kiln hears of it; `undefined` once it was caught (LoaderDevice `heard`). */
  heard?(h: Heard | undefined): void;
  partition(part: string, state: PartState, info: { size?: number; sha256?: string; pct?: number }): void;
  /**
   * Hands over to the user: shows the action panel; its button runs `action` inside the click (so
   * WebUSB may show its picker) and resolves with the result. `signal` aborts when the device turned
   * up by itself after all: the UI then just removes the panel.
   */
  ask<T>(kind: AskKind, action: () => Promise<T>, signal: AbortSignal): Promise<T>;
}

/** Where USB devices come from: WebUSB in the browser, simulations in the tests. */
export interface Devices {
  /** Already-permitted fastboot device (or the frame's own installer link), or undefined (no prompt). */
  knownFastboot(): Promise<InstallerLink | undefined>;
  requestFastboot(): Promise<InstallerLink>;
  knownAdb(key: AdbKey): Promise<PanelShell | undefined>;
  /** How many already-permitted adb devices are connected right now; omitted means one. */
  knownAdbCount?(): Promise<number>;
  /** The browser's list, then this browser's key. With `authMs`, it gives up when the device hasn't let the key in by then. */
  requestAdb(key: AdbKey, o?: { authMs?: number; after?: Promise<unknown> }): Promise<PanelShell>;
}

export interface FlowDeps<A extends string> {
  asset(name: A, onProgress?: (done: number, total: number) => void): Promise<Uint8Array>;
  hasAsset(name: A): Promise<boolean>;
  backups: Pick<BackupStore, 'save' | 'original'> & Partial<Pick<BackupStore, 'files' | 'file' | 'list'>>;
  key: AdbKey;
  devices: Devices;
  sleep?: (ms: number) => Promise<void>;
  /** The frame's branded splash and boot animation; default true. BRANDING=none in the CLI. */
  branding?: boolean;
  /**
   * A download the device needs only after the writes (the app, from its newest release), started with the install
   * so it runs during the backup, and awaited before the first write: a release that can't be had, or that fails its
   * check, stops the install with nothing written instead of leaving new software without its app. Kept by the caller,
   * so a later use (the set-up) doesn't download it again.
   */
  fetchAhead?: () => Promise<unknown>;
  /**
   * Called in memory when all backup partitions were read and verified (`boot` read twice),
   * but `backup.isPatched(boot)` threw on an unfamiliar boot layout before `backups.save`.
   * Never stored as a restorable Undo backup; lets the UI offer a raw diagnostic download (#2442).
   */
  onUnparsedBackup?: (id: string, files: BackupFile[]) => void;
  /**
   * Called once the backup has been stored in browser storage AND verified by reading back
   * (before any main write begins). Never called when save or read-back fails.
   */
  onBackupVerified?: (meta: BackupMeta, files: BackupFile[]) => void;
}

const MiB = 1024 * 1024;

export function fmtSize(n: number): string {
  return n >= MiB ? `${Math.round(n / MiB)} MiB` : `${Math.round(n / 1024)} KiB`;
}
const short = (sha: string) => `${sha.slice(0, 4)}…${sha.slice(-4)}`;
const stamp = () => new Date().toTimeString().slice(0, 8);

function sameBytes(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

/**
 * Logged once a recipe's `restoreLoader` has put back, verified, what its connect step wrote, after `install()` stopped
 * before any main partition: the panel is as it was before this install. The wizard matches it (state.ts).
 */
export const LOADER_PUT_BACK = 'original loader back and verified: this install left the panel as it was';
/** Logged when Install or Undo keeps recovery mode open instead of restoring the original loader, because boot may not start. */
export const LOADER_KEPT = 'stopped before writing boot; keeping recovery mode open so the panel stays reachable';
/** Fixed BackupRefused message raised by bootFromFel when browser storage fails to save or read back a loader checkpoint. */
export const LOADER_STORAGE_ERROR = 'Could not save the loader in browser storage. Nothing was written.';

type LoaderRecoveryOutcome = 'none' | 'restored' | 'kept';

/**
 * Shared loader-recovery rule for both Install and Undo stops before writing `boot`:
 * - PendingReset never restores the loader or restarts.
 * - Arrived with the original loader: put the original loader back, except `forceKeep` (interrupted / unreadable / corrupt).
 * - Arrived with Kiln's temporary (or partly written) loader: put the original loader back ONLY when the installed boot
 *   is positively whole via `isWholeBoot` (full standard header `id` hash from `@glassworks/bootpatch`). If `isWholeBoot`
 *   is omitted, there is no proof so the temporary loader is kept. If boot wasn't read yet, read it once; read error or
 *   no proof keeps the temporary loader and logs `LOADER_KEPT`.
 *
 * Known limit: some stock boots do not carry a full standard header `id` (noted on those frames' recipes). If a first
 * Install there stops after the temporary loader went in and a later try stops early, the screen stays dark until an
 * install or restore finishes. That is the safe side. Never use "matches a saved backup" as extra proof, because a
 * backup can be taken from a half-written boot.
 */
async function recoverLoaderOnStop(args: {
  err: unknown;
  kind: 'install' | 'undo';
  fb: InstallerLink;
  bootPart: string;
  restoreLoader?: (fb: InstallerLink, log: (s: string) => void) => Promise<void>;
  hadTemporaryLoader?: boolean;
  installedBoot?: Uint8Array;
  isWholeBoot?: (boot: Uint8Array) => Promise<boolean> | boolean;
  forceKeep?: boolean;
  log: (s: string) => void;
  onUnconfirmed?: () => void;
}): Promise<LoaderRecoveryOutcome> {
  const { err, kind, fb, bootPart, restoreLoader, hadTemporaryLoader, forceKeep, log } = args;
  if (!restoreLoader) {
    if (err instanceof StaleInterruptedRecordError) {
      log('restarting panel into Android so apps can be removed first');
      await fb.reboot().catch(() => {});
    }
    return 'none';
  }
  if (err instanceof PendingReset) return 'none';

  let keep = Boolean(forceKeep);
  if (!keep && hadTemporaryLoader) {
    let whole = false;
    if (args.isWholeBoot) {
      let bootBytes = args.installedBoot;
      if (!bootBytes) {
        try {
          bootBytes = await fb.readPartition(bootPart);
        } catch {
          bootBytes = undefined;
        }
      }
      if (bootBytes) {
        try {
          whole = Boolean(await args.isWholeBoot(bootBytes));
        } catch {
          whole = false;
        }
      }
    }
    keep = !whole;
  }

  if (keep) {
    log(LOADER_KEPT);
    return 'kept';
  }

  log(kind === 'install'
    ? 'install stopped before writing boot; restoring the original loader'
    : 'undo refused before writing boot; restoring the original loader');
  try {
    await restartAfterVerification(restoreLoader(fb, log), log);
    log(LOADER_PUT_BACK);
    return 'restored';
  } catch (restoreErr) {
    args.onUnconfirmed?.();
    const why = restoreErr instanceof Error ? restoreErr.message : String(restoreErr);
    log(`could not restore the original loader automatically: ${why}`);
    const base = (err instanceof Error ? err.message : String(err))
      .replace(/\s*Nothing was (?:changed|written)[.;]?/gi, '');
    if (kind === 'install') {
      throw new Error(`${base} Automatic loader recovery did not finish (${why}); check the panel and try again.`);
    }
    throw new Error(`${base} Kiln couldn't automatically restore the original loader (${why}). Put the panel back in recovery mode and try again.`);
  }
}

export class InstallFlow<A extends string, O, R, D extends LoaderDevice = FelDevice> {
  private readonly sleep: (ms: number) => Promise<void>;

  constructor(private readonly recipe: Recipe<A, O, R, D>, private readonly d: FlowDeps<A>, private readonly ui: FlowUi) {
    this.sleep = d.sleep ?? ((ms) => new Promise((r) => setTimeout(r, ms)));
  }

  private log(s: string) { this.ui.log(`${stamp()} ${s}`); }

  /**
   * Steps 1-2: FEL (already opened by the Connect click) to our U-Boot in RAM; nothing is written. Or the frame's own
   * loader device, whose boot may write (`fel.writes`): then its progress counts as a write, and says what it writes.
   * When `opts.forUndo` is true, install-only assets (`fel.installAssets`, `fel.brandingAssets`) are skipped so undo
   * never fails on downloads it does not use.
   */
  async bootFromFel(fel: D, opts?: { forUndo?: boolean; have?: ReadonlyMap<string, Uint8Array> }): Promise<void> {
    fel.log = (l) => this.log(l);
    fel.heard = (h) => this.ui.heard?.(h);
    const writes = this.recipe.fel.writes;
    const p = (overall: number, title: string, sub: string, phasePct = 0, phase: Phase = 'boot') =>
      this.ui.progress({ overall, phase, phasePct, title, sub });
    p(0.005, 'Checking the panel', 'Reading its chip over USB');
    this.log(await this.recipe.fel.checkChip(fel));
    const loader = await Promise.all(this.recipe.fel.loader.map((n) => this.d.asset(n)));
    if (!opts?.forUndo) {
      if (this.recipe.fel.installAssets?.length) {
        await Promise.all(this.recipe.fel.installAssets.map((n) => this.d.asset(n)));
      }
      if (this.recipe.fel.optionalInstallAssets?.length) {
        for (const n of this.recipe.fel.optionalInstallAssets) {
          if (await this.d.hasAsset(n)) await this.d.asset(n);
        }
      }
      if ((this.d.branding ?? true) && this.recipe.fel.brandingAssets?.length) {
        for (const n of this.recipe.fel.brandingAssets) {
          if (await this.d.hasAsset(n)) await this.d.asset(n);
        }
      }
    }
    if (this.recipe.fel.checkpoint) {
      const store = this.d.backups;
      p(0.008, 'Backing up the loader', 'Checking the saved copy before writing');
      const { part, data } = await this.recipe.fel.checkpoint(fel);
      if (!data.length) throw new BackupRefused('Empty loader backup. Nothing was written.');
      const file = await backupFile(part, data);
      let reused = false;

      // (a) On Undo, reuse the confirmed backup's own loader copy if its bytes match (re-hashed, never trusting recorded hash).
      const haveBytes = opts?.have?.get(part);
      if (haveBytes && sameBytes(haveBytes, data) && (await backupFile(part, haveBytes)).sha256 === file.sha256) {
        this.log('Loader copy already verified in the chosen backup');
        reused = true;
      }

      // (b) Reuse an existing saved checkpoint or full backup whose read-back bytes match byte for byte.
      if (!reused && store.list && (store.file || store.files)) {
        let records: BackupMeta[] = [];
        try {
          records = await store.list();
        } catch {
          /* storage listing failed; fall through to save */
        }
        for (const rec of records) {
          const entry = rec.files.find((f) => f.part === part && f.size === data.length && f.sha256 === file.sha256);
          if (!entry) continue;
          try {
            const cand = store.file
              ? await store.file(rec, part)
              : (await store.files?.(rec))?.find((f) => f.part === part);
            if (cand && cand.part === part && sameBytes(cand.data, data) && (await backupFile(part, cand.data)).sha256 === file.sha256) {
              this.log(`Loader copy already saved in this browser (${rec.id}) and verified`);
              reused = true;
              break;
            }
          } catch {
            /* damaged or unreadable stored copy: try the next candidate */
          }
        }
      }

      if (!reused) {
        if (!store.files) throw new BackupRefused('Cannot verify browser storage. Nothing was written.');
        const meta: BackupMeta = {
          id: backupId(this.recipe.backup.idPrefix + '-loader') + '-' + crypto.randomUUID(),
          created: new Date().toISOString(), checkpoint: true, bootWasPatched: false,
          files: [{ part, size: data.length, sha256: file.sha256 }],
        };
        let saved: BackupFile | undefined;
        try {
          await store.save(meta, [file]);
          saved = (await store.files(meta)).at(0);
        } catch (e) {
          const why = e instanceof Error ? e.message : String(e);
          this.log(`Could not save loader copy in browser storage: ${why}`);
          throw new BackupRefused('Could not save the loader in browser storage. Nothing was written.', { cause: e });
        }
        if (!saved || saved.part !== part || !sameBytes(saved.data, data) || (await backupFile(part, saved.data)).sha256 !== file.sha256) {
          throw new BackupRefused('The saved loader does not match the panel. Nothing was written.');
        }
        this.log('Loader saved in this browser and verified');
      }
    }
    const title = writes?.title ?? 'Starting the installer on the panel';
    const sub = writes?.sub ?? 'Loading it into memory · nothing is written';
    p(0.01, title, sub);
    // a writing boot reports its progress as a write (`flash`): from its first byte, a failure may have changed the panel
    await this.recipe.fel.boot(
      fel,
      loader,
      (x) => p(0.01 + 0.04 * x, title, sub, x, writes ? 'flash' : 'boot'),
      (kind, action, signal) => this.ui.ask(kind, action, signal),
    );
    this.log(writes ? 'installer started; waiting for it to reconnect' : 'U-Boot started from RAM; waiting for its fastboot');
  }

  /**
   * Polls for an already-permitted device while, after `askAfterMs`, also asking the user to pick it.
   * Whichever comes first wins; the other is called off. Another partition table on the panel the person picked ends both, as
   * picking it again can't change that. Not on one that Kiln only looked at by itself, which may be another panel, and not
   * after a connect step that wrote: then the right panel can still be picked.
   */
  private async findOrAsk<T>(kind: AskKind, find: () => Promise<T | undefined>, request: () => Promise<T>, askAfterMs: number): Promise<T> {
    const stop = new AbortController();
    const over = { refused: false };
    const poll = (async (): Promise<T> => {
      while (!stop.signal.aborted) {
        const x = await find().catch(() => undefined);
        // it came after a refusal had ended this: nobody else has a link, so this one is let go of
        if (x && over.refused) await (x as { close?: () => Promise<void> }).close?.().catch(() => {});
        else if (x) return x;
        await this.sleep(1000);
      }
      return new Promise<T>(() => {}); // called off: never settles
    })();
    const early = await Promise.race([poll, this.sleep(askAfterMs).then(() => undefined)]);
    if (early) { stop.abort(); return early; }
    let refuse: (e: LayoutMismatch) => void = () => {};
    const refused = new Promise<never>((_, reject) => { refuse = reject; });
    const pick = () => request().catch((e: unknown) => {
      if (e instanceof LayoutMismatch && !this.recipe.fel.writes) { over.refused = true; refuse(e); }
      throw e;
    });
    try {
      return await Promise.race([poll, refused, this.ui.ask(kind, pick, stop.signal)]);
    } finally {
      stop.abort();
    }
  }

  /** Waits for our U-Boot's fastboot; asks for a click if this browser has not been allowed yet. */
  async connectFastboot(): Promise<InstallerLink> {
    this.ui.progress({ overall: 0.05, phase: 'boot', phasePct: 1, title: 'Waiting for the panel to reconnect',
      sub: 'It restarts in installer mode · about 10 seconds' });
    const askAfterMs = this.recipe.fel.reconnectAskAfterMs ?? 4000;
    return this.findOrAsk('fastboot', () => this.d.devices.knownFastboot(), () => this.d.devices.requestFastboot(), askAfterMs);
  }

  /** Steps 3-8. Returns once the panel is rebooting into the patched Android. */
  async install(fb: InstallerLink, opts?: { checkPendingReset?: string; hadTemporaryLoader?: boolean; shouldAbort?: () => boolean; onStop?: (stop: InstallStop) => void }): Promise<{ meta: BackupMeta; files: BackupFile[]; bootSha256: string }> {
    checkBackupPlan(this.recipe.backup);
    fb.log = (l) => { this.log(l); };
    let wroteMain = false;
    let check: InstallStop['check'] = 'appDownload';
    let verifiedBoot: Uint8Array | undefined;
    const stopIfAborted = () => {
      if (opts?.shouldAbort?.()) {
        this.log('session closed before writing; stopping');
        throw new SessionClosedError();
      }
    };
    try {
      // started now, so it downloads while the backup reads; awaited before the first write
      const ahead = this.d.fetchAhead?.();
      ahead?.catch(() => {});
      // 3: layout
      check = 'layout';
      this.log(await this.recipe.checkLayout(fb));
      stopIfAborted();
      const pendingResetPart = opts?.checkPendingReset;
      const parts = this.recipe.backup.parts;
      if (pendingResetPart && !parts.includes(pendingResetPart)) {
        await checkNoPendingReset(fb, pendingResetPart);
      }

      // 4: back up (boot read twice and compared)
      const sizes = new Map<string, number>();
      for (const part of parts) {
        sizes.set(part, await fb.partitionSize(part));
        this.ui.partition(part, 'pend', { size: sizes.get(part) });
      }
      const bootSize = sizes.get('boot') ?? 0;
      const total = [...sizes.values()].reduce((a, b) => a + b, 0) + bootSize;
      let doneBytes = 0;
      const backupProgress = (sub: string, n: number) => {
        const x = (doneBytes + n) / total;
        this.ui.progress({ overall: 0.05 + 0.5 * x, phase: 'backup', phasePct: x, title: `Backing up your panel`, sub, bars: { backup: x } });
      };
      check = 'backupRead';
      const files: BackupFile[] = [];
      for (const [i, part] of parts.entries()) {
        const size = sizes.get(part) ?? 0;
        const label = `Saving ${part} · ${i + 1} of ${parts.length}`;
        this.ui.partition(part, 'cur', { size, pct: 0 });
        const data = await fb.readPartition(part, (n, t) => { backupProgress(label, n); this.ui.partition(part, 'cur', { size, pct: n / t }); });
        if (pendingResetPart === part) assertNoPendingReset(data, part);
        doneBytes += size;
        const f = await backupFile(part, data);
        files.push(f);
        this.ui.partition(part, 'done', { size, sha256: short(f.sha256) });
        this.log(`${part} saved, ${fmtSize(size)}`);
      }
      const boot = files.find((f) => f.part === 'boot')!;
      const again = await fb.readPartition('boot', (n) => backupProgress('Reading boot a second time to be sure', n));
      doneBytes += bootSize;
      if ((await backupFile('boot', again)).sha256 !== boot.sha256) {
        check = 'bootMismatch';
        throw new Error('two reads of boot differ: USB is unreliable here. Nothing was changed; try another cable or port.');
      }
      verifiedBoot = boot.data;
      this.log('boot read twice, hashes match');
      check = 'bootInspect';
      let bootWasPatched: boolean;
      try {
        bootWasPatched = await this.recipe.backup.isPatched(boot.data);
      } catch (err) {
        this.d.onUnparsedBackup?.(backupId(`${this.recipe.backup.idPrefix}-diagnostic`), files);
        throw err;
      }
      check = 'backupSave';
      let at = Date.now();
      let meta!: BackupMeta;
      const fileEntries = files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 }));
      for (let attempt = 0; ; attempt++) {
        const when = new Date(at);
        meta = {
          id: backupId(this.recipe.backup.idPrefix, when), created: when.toISOString(), bootWasPatched,
          files: fileEntries,
        };
        try {
          await this.d.backups.save(meta, files);
          break;
        } catch (err) {
          if (isBackupIdTaken(err) && attempt < 60) { at += 1000; continue; }
          throw err;
        }
      }
      if (this.d.backups.files) {
        check = 'backupVerify';
        const readBack = await this.d.backups.files(meta);
        if (readBack.length !== files.length) {
          throw new Error('the backup saved in this browser did not read back completely. Nothing was written.');
        }
        const byPart = new Map(readBack.map((f) => [f.part, f]));
        for (const want of meta.files) {
          await verifyStoredFile(want, byPart.get(want.part), meta.id);
        }
        this.log(`backup ${meta.id} stored and verified in this browser`);
      } else {
        this.log(`backup ${meta.id} stored in this browser`);
      }
      this.d.onBackupVerified?.(meta, files);
      if (bootWasPatched) {
        const orig = await this.d.backups.original();
        this.log(orig
          ? `NOTE: boot was already patched; your latest stock backup is ${orig.id}`
          : 'NOTE: boot was already patched, so this backup is not stock software. Keep the backup from before Glassworks was installed.');
      }

      // 5: patch
      stopIfAborted();
      check = 'bootPrepare';
      const ph = (phase: Phase, overall: number, phasePct: number, title: string, sub: string) =>
        this.ui.progress({ overall, phase, phasePct, title, sub, bars: { backup: 1, patch: phase === 'patch' ? phasePct : 1 } });
      ph('patch', 0.56, 0, 'Preparing the new software', this.recipe.patching);
      const ctx: PatchContext<A> = {
        backup: new Map(files.map((f) => [f.part, f.data])),
        asset: (n) => this.d.asset(n),
        hasAsset: (n) => this.d.hasAsset(n),
        adbPublicKey: this.d.key.publicKey,
        branding: this.d.branding ?? true,
        log: (l) => this.log(l),
      };
      const image = await this.recipe.patchBoot(ctx);
      stopIfAborted();
      const patchedSha = (await backupFile('boot', image)).sha256;
      // The same boot back is fine on a re-run (already patched), never on a stock boot.
      if (patchedSha === boot.sha256 && !bootWasPatched) throw new Error('the patch left boot unchanged, so there is nothing to install. Nothing was written.');
      this.log(`patched boot ${short(patchedSha)} (from ${short(boot.sha256)})`);
      ph('patch', 0.6, 1, 'Preparing the new software', 'Done');

      if (ahead) {
        check = 'appDownload';
        ph('patch', 0.6, 1, 'Preparing the new software', 'Downloading the app');
        await ahead;
        this.log('app downloaded and checked');
        stopIfAborted();
      }

      // 6-7: the frame's other writes; 8: boot, so a failure before it leaves the panel booting; then what a writing
      // connect step changed, put back (writesAfterBoot). All checked before the first write.
      check = 'writePlan';
      const before = await this.recipe.writesBeforeBoot(ctx);
      const after: FlashStep[] = (await this.recipe.writesAfterBoot?.(ctx)) ?? [];
      if (before.some((s) => s.part === 'boot')) throw new Error('this recipe writes boot before the last step; boot is written once, last. Nothing was written.');
      if (after.some((s) => s.part === 'boot')) throw new Error('this recipe writes boot again after boot; boot is written once. Nothing was written.');
      const unbacked = [...before, ...after].find((s) => !this.recipe.backup.parts.includes(s.part) || !this.recipe.backup.restore.includes(s.part));
      if (unbacked) throw new Error(`this recipe writes ${unbacked.part} without backing it up and restoring it on undo. Nothing was written.`);
      const steps = [...before, { part: 'boot', data: image, what: 'Writing the new software' }, ...after];

      stopIfAborted();
      if (fb.checkWrites) this.log(await fb.checkWrites());
      stopIfAborted();
      const flashTotal = steps.reduce((n, s) => n + s.data.length, 0);
      let flashed = 0;
      wroteMain = true;
      for (const s of steps) {
        check = 'flash';
        await fb.flashVerified(s.part, s.data, (phase, d, t) => {
          check = phase === 'write' ? 'flash' : 'verify';
          const frac = t > 0 ? Math.min(1, d / t) : 1;
          const write = (flashed + (phase === 'write' ? frac * s.data.length : s.data.length)) / flashTotal;
          const verify = (flashed + (phase === 'verify' ? frac * s.data.length : 0)) / flashTotal;
          this.ui.progress({
            overall: 0.6 + 0.37 * (write + verify) / 2,
            phase: phase === 'write' ? 'flash' : 'verify',
            phasePct: phase === 'write' ? write : verify,
            title: s.what,
            sub: phase === 'write' ? `Writing ${s.part}` : `Reading ${s.part} back to check it`,
            bars: { backup: 1, patch: 1, flash: write, verify },
          });
        });
        await fb.flushWrites?.(); // on the device for good before the next step counts on it
        flashed += s.data.length;
        this.log(`${s.part} flashed and verified`);
      }
      check = 'restart';
      ph('verify', 0.98, 1, 'Restarting the panel', 'First start takes a minute or two');
      this.log('rebooting into Android');
      await restartAfterVerification(fb.reboot(), (s) => { this.log(s); });
      return { meta, files, bootSha256: patchedSha };
    } catch (err) {
      const stop: InstallStop = { check };
      if (!wroteMain) {
        const outcome = await recoverLoaderOnStop({
          err,
          kind: 'install',
          fb,
          bootPart: this.recipe.backup.restoreBoot ?? 'boot',
          restoreLoader: this.recipe.restoreLoader,
          hadTemporaryLoader: opts?.hadTemporaryLoader,
          installedBoot: verifiedBoot,
          isWholeBoot: this.recipe.backup.isWholeBoot,
          log: (s) => { this.log(s); },
          onUnconfirmed: () => { opts?.onStop?.({ check, loader: 'unconfirmed' }); },
        });
        if (outcome === 'restored') stop.loader = 'restored';
        else if (outcome === 'kept') stop.loader = 'kept';
      }
      opts?.onStop?.(stop);
      throw err;
    }
  }

  /**
   * Step 9: the patched Android authorizes this browser's key on first boot. `timeoutMs` is the panel's time to start. A
   * panel that is soon back is still starting, or keeps restarting, so that time counts. Over a minute without a look at it is
   * no starting time, however long: it was picked late or moved to another socket, or the computer slept or set its clock. Then
   * the panel gets three minutes at least from there, three times at most.
   */
  async connectAdb(timeoutMs = 6 * 60_000): Promise<PanelShell> {
    let last = Date.now(), until = last + timeoutMs, times = 0;
    const timeLeft = () => {
      const now = Date.now(), away = now - last;
      last = now;
      if (away < 0) until += away; // the clock was set back
      else if (away > AWAY_MS && times++ < AWAY_TIMES) until = Math.max(until + away, now + BACK_MS);
      return now < until;
    };
    await this.sleep(15_000);
    while (timeLeft()) {
      // Allowed before (a re-run, or the same browser): found without a click.
      const p = await this.findOrAsk('adb', () => this.d.devices.knownAdb(this.d.key), () => this.d.devices.requestAdb(this.d.key), 10_000);
      this.log('adb connected; waiting for Android to finish starting');
      let answers = true;
      do { // a connected panel is asked once at least, however late it is
        // adbd can restart while Android starts (a frame's rc closing network adb restarts it): the
        // connection then answers nothing, so each check has its own deadline and a dead one means connecting again.
        const r = await p.run('getprop sys.boot_completed', AbortSignal.timeout(ADB_CHECK_MS)).catch(() => undefined);
        if (!r) { answers = false; break; }
        if (r.out.trim() === '1') return p;
        await this.sleep(2000);
      } while (timeLeft());
      this.log(answers ? 'Android isn\'t ready yet' : 'adb stopped answering (adbd restarted?); connecting again');
      await Promise.race([p.close?.().catch(() => {}), this.sleep(1000)]);
      if (!answers) await this.sleep(2000);
    }
    throw new StartupUnconfirmed();
  }

  setUpApp(panel: PanelShell, opts: O): Promise<R> {
    return this.recipe.setUp(panel, opts, {
      asset: (n) => this.d.asset(n),
      hasAsset: (n) => this.d.hasAsset(n),
      step: (step, detail) => this.log(step || `  ${detail}`),
    });
  }
}

/** A backup undo won't put back. Thrown before anything is written. */
export class BackupRefused extends Error {}

/** Raised before the first write on Undo when the panel's installed boot image doesn't match the backup's invariant parts. */
export class BootMismatchError extends Error {
  constructor(
    readonly diffs: readonly string[],
    readonly summary: string,
    readonly installedSha256: string,
    readonly interrupted = false,
    readonly corrupt = false,
    readonly loaderKept = false,
  ) {
    super(`This backup does not match the software on the panel (${summary}). The boot image was not written.`);
    this.name = 'BootMismatchError';
  }
}

/** Raised before the first write on Undo when the panel's installed boot image cannot be parsed to verify a match. */
export class BootUnreadableError extends Error {
  constructor(
    readonly reason: string,
    readonly installedSha256?: string,
    readonly interrupted = false,
    readonly loaderKept = false,
  ) {
    super(`Could not verify whether this backup matches the panel (${reason}). The boot image was not written.`);
    this.name = 'BootUnreadableError';
  }
}

/** Raised when Undo skipped Remove Glassworks using an old interrupted-restore record, but Loader finds a whole boot. */
export class StaleInterruptedRecordError extends Error {
  constructor() {
    super('No interrupted restore was found on the panel: its boot image is whole. The boot image was not written.');
    this.name = 'StaleInterruptedRecordError';
  }
}

/** Raised before the first write when the caller's session closed during pre-write checks (loader recovery still runs). */
export class SessionClosedError extends Error {
  constructor() {
    super('Session closed before writing started.');
    this.name = 'SessionClosedError';
  }
}

/** Options object passed as the 9th argument to `restoreFromBackup` (kept as a single extensible object for all callers). */
export interface RestoreOptions {
  /** Keeps what `erasesStorage` is about to erase. Without it, such a plan is refused. */
  keepStorage?: (start: Uint8Array) => Promise<void>;
  backupId?: string;
  bootOverride?: BootOverride;
  /** True when the panel already arrived with Kiln's temporary (or partly written) loader. */
  hadTemporaryLoader?: boolean;
  /** True when Connect was reached via a saved interrupted-restore hint (or unverified panel retry): refuse if boot is whole and non-stock. */
  requireInterrupted?: boolean;
  /** Returns true when the owning UI session has closed; checked inside the pre-write block so loader recovery still runs before any write. */
  shouldAbort?: () => boolean;
  onCheckProgress?: (done: number, total: number) => void;
  /** Called after every pre-write check has passed and before the first write, with the installed boot just read. */
  onBeforeWrite?: (installedBoot: Uint8Array, backupBoot: Uint8Array) => Promise<void>;
  /** Called unconditionally right before the first byte of the restore write loop, even on frames without compareBoot. After `erasesStorage`'s copy and erase. */
  onWriteStart?: () => void;
  /** Returns true when a mismatched or unreadable installed boot proves an interrupted restore of this backup. */
  isInterrupted?: (installedBoot: Uint8Array, backupBoot: Uint8Array, installedSha256?: string) => Promise<boolean>;
  /** Called when restoring the original loader after a pre-write stop fails (Copy A may be half-written). */
  onLoaderUnconfirmed?: () => void;
}

/** Explicit confirmation bound to one panel's installed boot SHA-256 and one backup id. */
export interface BootOverride {
  kind: 'mismatch' | 'unreadable';
  backupId?: string;
  /** SHA-256 of the installed boot bytes read when confirmed; omitted only when no bytes were available to hash. */
  installedSha256?: string;
  /** True when the user confirmed "Continue this restore" on an already-proven interrupted boot. */
  interrupted?: boolean;
}

/**
 * Throws BackupRefused unless undo can put this backup back: it has every restore part (boot among
 * them), its boot isn't already patched, and no part the plan can tell is already ours. Call it
 * before anything on the panel changes.
 */
export async function checkRestorable(plan: BackupPlan, files: ReadonlyMap<string, Uint8Array>): Promise<void> {
  checkBackupPlan(plan);
  const missing = plan.restore.filter((p) => !files.get(p));
  if (missing.length) throw new BackupRefused(`this backup is missing ${missing.join(' and ')}`);
  // The last check before a write: a part that isn't there refuses the backup, it is never skipped.
  const need = (part: string): Uint8Array => {
    const data = files.get(part);
    if (!data) throw new BackupRefused(`this backup is missing ${part}`);
    return data;
  };
  const bootPart = plan.restoreBoot ?? 'boot';
  if (await plan.isPatched(need(bootPart))) throw new BackupRefused("this backup was taken after an earlier install, so please choose the backup made before Glassworks was installed on your panel's current firmware");
  const boot = files.get('boot');
  if (bootPart !== 'boot' && boot && await plan.isPatched(boot)) {
    throw new BackupRefused("this backup was taken after an earlier install, so please choose the backup made before Glassworks was installed on your panel's current firmware");
  }
  for (const [part, { what, is }] of Object.entries(plan.ours ?? {})) {
    if (await is(need(part))) throw new BackupRefused(`this backup's ${what} is already modified, so please choose the backup made before Glassworks was installed on your panel's current firmware`);
  }
}

/**
 * fel-install.sh --undo: the plan's restore partitions back from a backup, each verified. `wipe`: the partition that
 * takes Android's bootloader message (wipe.ts), for undo's factory reset. It is read and checked with the backup, before
 * anything is written, and written last, after every restore part, so a refusal or a failed write leaves the original
 * software back without the reset rather than a reset without the original software.
 *
 * A plan that `erasesStorage` has the app storage erased first, after every check: the original system can't open what
 * ours saved there, so a stop between the two must never leave the original system with ours. What is erased goes to
 * `opts.keepStorage` before that, and undo stops if it can't be kept. `onProgress` hears of it as the part APP_STORAGE: `read`
 * for the copy, which writes nothing, and `write` once the erase begins. A
 * request waiting in the plan's `bootMessage` would send the original system to recovery, so it stops undo as well.
 */
export async function restoreFromBackup(plan: BackupPlan, fb: InstallerLink, files: Map<string, Uint8Array>, log: (s: string) => void,
  onProgress?: (part: string, phase: 'read' | 'write' | 'verify', done: number, total: number) => void,
  restoreLoader?: (fb: InstallerLink, log: (s: string) => void) => Promise<void>, wipe?: string,
  pendingResetPart?: string, opts?: RestoreOptions): Promise<void> {
  let wipeRead: Uint8Array | undefined;
  let storage: { read: () => Promise<Uint8Array>; erase: () => Promise<void>; keep: (start: Uint8Array) => Promise<void> } | undefined;
  let checkedInstalledBoot: Uint8Array | undefined;
  let checkedBackupBoot: Uint8Array | undefined;
  const bootPart = plan.restoreBoot ?? 'boot';
  const stopIfAborted = () => {
    if (opts?.shouldAbort?.()) {
      log('session closed before writing; stopping');
      throw new SessionClosedError();
    }
  };
  fb.log = log; // what the connection itself has to say, as on an install
  try {
    await checkRestorable(plan, files);
    if (wipe) wipeRead = await checkWipe(fb, wipe);
    else if (pendingResetPart) await checkNoPendingReset(fb, pendingResetPart);
    await plan.checkUndo?.(fb, files);
    if (plan.erasesStorage) {
      if (!(fb.readStorage && fb.eraseStorage && opts?.keepStorage)) throw new StorageNotErased('this connection can\'t keep and erase the app storage. Nothing was written.', false);
      storage = { read: fb.readStorage.bind(fb), erase: fb.eraseStorage.bind(fb), keep: opts.keepStorage };
    }
    if (plan.bootMessage) await nothingWaiting(fb, plan.bootMessage, log, plan);
    stopIfAborted();
    if (plan.compareBoot) {
      const backupBoot = files.get(bootPart);
      if (backupBoot) {
        // Always read installed boot even when an override was confirmed so an override for one panel
        // can never skip comparison on another panel. On USB read error, try once more, then fail cleanly.
        const readOnce = () => fb.readPartition(bootPart, (done, total) => { opts?.onCheckProgress?.(done, total); });
        let installedBoot: Uint8Array;
        try {
          installedBoot = await readOnce();
        } catch (firstErr) {
          log(`could not read ${bootPart} to check against this backup (${firstErr instanceof Error ? firstErr.message : String(firstErr)}); trying once more`);
          installedBoot = await readOnce();
        }
        checkedInstalledBoot = installedBoot;
        checkedBackupBoot = backupBoot;
        stopIfAborted();
        const liveSha = installedBoot.length > 0 ? (await backupFile(bootPart, installedBoot)).sha256 : undefined;
        const cmp = await plan.compareBoot(installedBoot, backupBoot);
        if (cmp.status === 'match') {
          if (opts?.requireInterrupted && !cmp.stockAlready) {
            // Throw stale only when the panel still runs a whole Glassworks-patched boot (e.g. Glassworks
            // reinstalled elsewhere or another panel). A finished stock boot with trailing leftover bytes from
            // an earlier larger patched image has `stockAlready: false` yet `isPatched: false`, so carry on.
            let whole = true;
            if (plan.isWholeBoot) {
              try { whole = Boolean(await plan.isWholeBoot(installedBoot)); }
              catch { whole = false; }
            }
            let patched = false;
            if (whole) {
              try { patched = Boolean(await plan.isPatched(installedBoot)); }
              catch { patched = false; }
            }
            if (whole && patched) {
              log(`${bootPart} is whole and still patched (no interrupted restore); stopping before writing so apps can be removed first`);
              throw new StaleInterruptedRecordError();
            }
          }
          log(cmp.stockAlready
            ? `${bootPart} already matches this backup`
            : `${bootPart} matches this backup`);
        } else if (cmp.status === 'mismatch') {
          const ov = opts?.bootOverride;
          const confirmed = Boolean(
            ov?.kind === 'mismatch'
            && ov.backupId === opts?.backupId
            && liveSha !== undefined
            && ov.installedSha256 === liveSha,
          );
          if (confirmed) {
            log('continuing restore despite boot mismatch (confirmed for this panel and backup)');
          } else {
            const interrupted = await opts?.isInterrupted?.(installedBoot, backupBoot, liveSha).catch(() => false) ?? false;
            const corrupt = Boolean(cmp.corrupt);
            throw new BootMismatchError(cmp.diffs ?? [], cmp.summary ?? 'the panel software differs from this backup', liveSha ?? '', interrupted, corrupt, false);
          }
        } else {
          if (cmp.which === 'backup' || /^backup boot:/i.test(cmp.reason ?? '')) {
            throw new BackupRefused(`this backup's boot image can't be read (${cmp.reason ?? 'unknown format'})`);
          }
          const ov = opts?.bootOverride;
          const confirmed = Boolean(
            ov?.kind === 'unreadable'
            && ov.backupId === opts?.backupId
            && (liveSha === undefined ? ov.installedSha256 === undefined : ov.installedSha256 === liveSha),
          );
          if (confirmed) {
            log(`continuing restore after unreadable ${bootPart} (${cmp.reason ?? 'unknown format'}; confirmed)`);
          } else {
            const interrupted = await opts?.isInterrupted?.(installedBoot, backupBoot, liveSha).catch(() => false) ?? false;
            throw new BootUnreadableError(cmp.reason ?? 'unknown format', liveSha, interrupted, false);
          }
        }
      }
    }
    stopIfAborted();
    if (checkedInstalledBoot && checkedBackupBoot && opts?.onBeforeWrite) {
      try {
        await opts.onBeforeWrite(checkedInstalledBoot, checkedBackupBoot);
      } catch (e) {
        log(`could not save pre-write restore fingerprint (${e instanceof Error ? e.message : String(e)}); continuing`);
      }
    }
    stopIfAborted();
  } catch (err) {
    const forceKeep = (err instanceof BootMismatchError && (err.interrupted || err.corrupt))
      || err instanceof BootUnreadableError;
    const outcome = await recoverLoaderOnStop({
      err,
      kind: 'undo',
      fb,
      bootPart,
      restoreLoader,
      hadTemporaryLoader: opts?.hadTemporaryLoader,
      installedBoot: checkedInstalledBoot,
      isWholeBoot: plan.isWholeBoot,
      forceKeep,
      log,
      onUnconfirmed: opts?.onLoaderUnconfirmed,
    });
    if (outcome === 'kept') {
      if (err instanceof BootMismatchError) {
        throw new BootMismatchError(err.diffs, err.summary, err.installedSha256, err.interrupted, err.corrupt, true);
      }
      if (err instanceof BootUnreadableError) {
        throw new BootUnreadableError(err.reason, err.installedSha256, err.interrupted, true);
      }
    }
    throw err;
  }
  if (storage) {
    onProgress?.(APP_STORAGE, 'read', 0, 1);
    const refused = (what: string, why?: 'copy') => (e: unknown): never => {
      throw e instanceof StorageNotErased ? e : new StorageNotErased(`${what}: ${e instanceof Error ? e.message || e.name : String(e)}`, false, why);
    };
    const start = await storage.read().catch(refused('couldn\'t read the app storage to keep a copy first'));
    if (start.some((b) => b !== 0)) {
      await storage.keep(start).catch(refused('this browser couldn\'t keep a copy of the app storage first', 'copy'));
      log(`app storage: the ${fmtSize(start.length)} to erase are kept in this browser`);
    } else log('app storage: already empty');
    stopIfAborted();
    onProgress?.(APP_STORAGE, 'write', 0, 1);
    await storage.erase();
    onProgress?.(APP_STORAGE, 'verify', 1, 1);
    log('app storage erased and read back');
  }
  opts?.onWriteStart?.();
  for (const part of plan.restore) {
    await fb.flashVerified(part, files.get(part)!, (phase, d, t) => onProgress?.(part, phase, d, t));
    await fb.flushWrites?.();
    log(`${part} restored and verified`);
  }
  if (wipe && wipeRead) {
    try {
      await queueWipe(fb, wipe, wipeRead, log);
    } catch (e) {
      await fb.reboot().catch(() => {});
      throw new WipeFailed(`Your original software was restored, but Kiln couldn't schedule the factory reset (${(e as Error).message}). Try again to finish resetting the panel.`);
    }
  }
  await restartAfterVerification(fb.reboot(), log);
}

/** `onProgress`'s name for the app storage while undo erases it (BackupPlan.erasesStorage). */
export const APP_STORAGE = 'app storage';

/** Throws unless the bootloader message in `part` could be read and no request waits there. Nothing has been written yet. */
async function nothingWaiting(fb: InstallerLink, part: string, log: (s: string) => void, plan: BackupPlan): Promise<void> {
  let m: BootMessage | undefined;
  try {
    const data = await fb.readPartition(part);
    m = readBootMessage(data);
    const note = plan.bootMessageNote?.(data);
    if (note) log(`${part}: ${note}`);
  } catch (e) {
    throw new StorageNotErased(`couldn't read whether a request is waiting in ${part}: ${e instanceof Error ? e.message : String(e)}`, false);
  }
  if (!m) { log(`${part}: no request is waiting`); return; }
  const request = [m.command, ...m.args].join(' ');
  log(`${part}: a request is waiting for the next start: ${request}`);
  throw new PendingReset(m.command === 'boot-recovery' ? 'clear-first' : 'ask-first', request, `A request is waiting in ${part}: ${request}. Nothing was written.`);
}

/** Throws unless the plan reads and restores boot, reads every part undo writes, can tell a patched boot, and checks only parts undo writes. */
function checkBackupPlan(plan: BackupPlan): void {
  const broken = (why: string) => new Error(`this recipe's backup plan is broken: ${why}. Nothing was read.`);
  const bootPart = plan.restoreBoot ?? 'boot';
  const missing = ['boot', ...plan.restore].find((p) => !plan.parts.includes(p));
  if (missing) throw broken(`it doesn't read ${missing}`);
  if (!plan.restore.includes(bootPart)) throw broken(`it doesn't restore ${bootPart}`);
  if (typeof plan.isPatched !== 'function') throw broken('it has no isPatched');
  const stray = Object.keys(plan.ours ?? {}).find((p) => !plan.restore.includes(p));
  if (stray) throw broken(`it tells whether ${stray} is ours, but undo doesn't restore ${stray}`);
}
