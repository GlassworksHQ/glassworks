// One install or undo, from the first click to Done: kiln-core's InstallFlow with a frame's recipe (FEL, fastboot, the
// app over adb), then the standard flow every frame runs after its install (standard/session.ts), which this extends.
// All hardware work is here; screens only read the store and call these methods. Port of kiln/src/app/ui.ts without
// the DOM.
import type { AdbKey, PanelShell } from '@glassworks/adb';
import {
  APP_STORAGE, STORAGE_COPY, StorageNotErased,
  BackupIntegrityError, BackupRefused, BootMismatchError, BootUnreadableError, INTERRUPTED_BLOCK_BYTES, InstallFlow, LauncherError, LoaderNotStarted, SerialStopped, stopWhy, StaleInterruptedRecordError, WipeFailed, WipeRefused, backupContentKey, backupFile, backupZip, blockHashes, checkRestorable,
  backupId, compareBackupsNewestFirst, isBackupIdTaken, isInterruptedRestore, namedBackupZip, Refused, readAllFirmwareVersions, readBackupZip, readFirmwareVersion, readKernelLine, restoreFromBackup, sameKernelLine,
  type BackupFile, type BackupMeta, type BackupStore, type BootOverride, type Devices, type InstallerLink, type InstallStop, type InterruptedRestoreRecord, type KernelLine, type LoaderDevice, type Recipe,
} from '@glassworks/kiln-core';
import type { AppPhase, AppResult, AppSettings, CheckStage, FrameUsb, KilnFrame, UndoDepth, VersionCheck, VersionFacts } from '@glassworks/kiln-core';
import { RadioStop } from '@glassworks/app-adb';
import { loadCompressor } from '@glassworks/bootpatch';
import { BACKUP_PREFIXES } from '@glassworks/frames/catalog';
import { kilnText as t } from '../i18n/kiln';
import { standardOf } from '../standard/frame';
import { identifyFrame } from '../standard/detectFrame';
import { UndoMeasurement } from '../report/undo';
import { NeedsInstall, ownInstallRan } from '../standard/ownInstall';
import { OtherFrame, PICK_AUTH_MS, StandardSession, usbSerial } from '../standard/session';
import { evidence, originalRef, type BootEvidence } from '../report/bootEvidence';
import { nothingPicked as notPicked } from '../device/adbAsk';
import { FinishLater } from './flowUi';
import { appFailure, classifyError, connectStep, failureFacts, InstallMeasurement, type WizardBootStage } from '../report/installs';
import { tieStop } from '../report/tries';
import { backupError, backupReason } from './backupReason';
import type { FailureStop } from './explain';
import { firstStart, initial, removalNote, RADIO_HOLD_MS, undoCanFactoryReset, undoCanSkipRemove, undoDepth, undoDone, undoGivenBack, undoRadio, undoRadioHeld, type Flow, type UndoBackupOption, type WizardState } from './state';

export { Store } from '../standard/session';

export interface SessionDeps {
  recipe: Recipe<string, unknown, AppResult, LoaderDevice>;
  frame: KilnFrame;
  devices: Devices;
  /** The Connect click's device: FEL, or the frame's own loader (FrameCode `usb`). Must call navigator.usb.requestDevice() before its first await. */
  requestFel(beforeOpen?: () => Promise<void>): Promise<LoaderDevice>;
  asset(name: string, onProgress?: (done: number, total: number) => void): Promise<Uint8Array>;
  hasAsset(name: string): Promise<boolean>;
  /** The app from its release, fetched during the backup and checked before the first write (kiln-core FlowDeps). */
  fetchAhead?: () => Promise<unknown>;
  /** Checks whether the frame's release line is currently beta-only (no stable release yet, issue 4902); rejects when it can't tell. */
  checkBeta?: () => Promise<boolean>;
  backups: {
    save: BackupStore['save'];
    original: BackupStore['original'];
    files: BackupStore['files'];
    file?: BackupStore['file'];
    list?: BackupStore['list'];
    originals?: BackupStore['originals'];
    setFirmware?: BackupStore['setFirmware'];
    storageCopies?: BackupStore['storageCopies'];
    deleteStorageCopies?: BackupStore['deleteStorageCopies'];
  };
  loadKey(): Promise<AdbKey>;
  sleep?: (ms: number) => Promise<void>;
  /** Opens a tab; must run inside the click (popup blockers). */
  openTab?: (url: string) => Window | null;
  confirm?: (text: string) => boolean;
  download?: (name: string, blob: Blob) => void;
  /** The simulated panel needs no wait for the app's socket. */
  simulated?: boolean;
  /** Optional storage for pre-write interrupted-restore block hashes (defaults to window.localStorage). */
  interruptedStorage?: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;
  demoEvidence?: BootEvidence;
  /** The picked panel over a connection that can only read, for the frame's `versionCheck`. */
  requestReader?: NonNullable<FrameUsb['requestReader']>;
  /** The boot change that check tries in memory, instead of the recipe's own: for a made-up panel. */
  versionPatch?: Parameters<VersionCheck['run']>[1]['patch'];
}


const HEX64 = /^[0-9a-f]{64}$/;
const HEX32 = /^[0-9a-f]{32}$/;

function parseInterruptedRecord(raw: string | null): InterruptedRestoreRecord | undefined {
  if (!raw) return undefined;
  let parsed: unknown;
  try { parsed = JSON.parse(raw); } catch { return undefined; }
  if (!parsed || typeof parsed !== 'object') return undefined;
  const r = parsed as Record<string, unknown>;
  if (typeof r.backupBootSha256 !== 'string' || !HEX64.test(r.backupBootSha256)) return undefined;
  if (typeof r.length !== 'number' || !Number.isInteger(r.length) || r.length <= 0) return undefined;
  if (!Array.isArray(r.before) || r.before.length !== Math.ceil(r.length / INTERRUPTED_BLOCK_BYTES)) return undefined;
  const before: string[] = [];
  for (const h of r.before) {
    if (typeof h !== 'string' || !HEX32.test(h)) return undefined;
    before.push(h);
  }
  if (r.continuedFromSha256 !== undefined && (typeof r.continuedFromSha256 !== 'string' || !HEX64.test(r.continuedFromSha256))) {
    return undefined;
  }
  return {
    backupBootSha256: r.backupBootSha256,
    length: r.length,
    before,
    ...(typeof r.continuedFromSha256 === 'string' ? { continuedFromSha256: r.continuedFromSha256 } : {}),
  };
}

/** How long Kiln listens at a serial console before giving up counts as a stop. */
const LISTENED_MS = 45_000;

/** Lets go of a device. One that is gone already can't be closed, which is fine. */
const letGo = (p?: PanelShell) => Promise.resolve(p?.close?.()).catch(() => {});

/** How long Undo's connect waits for the panel to let this browser's key in, once a device is picked. */
export const UNDO_AUTH_MS = 20_000;

export class Session extends StandardSession {
  private flow?: InstallFlow<string, unknown, AppResult, LoaderDevice>;
  private loader?: LoaderDevice;
  private result?: { meta: BackupMeta; files: BackupFile[] };
  /** Confirmed backup snapshot taken when leaving Backup; restore() writes only this, never whatever undoFiles is by then. */
  private confirmedUndo?: { id?: string; firmware?: string; files: Map<string, Uint8Array> };
  /** In-memory copy of the pre-write interrupted-restore record when browser localStorage is unavailable or throws. */
  private memoryInterrupted?: InterruptedRestoreRecord;
  private memoryInterruptedOnly = false;
  /** Last verified backup on Undo (metadata-only for browser backups), kept until a newer backup passes verification. */
  private lastGoodUndo?: ReturnType<Session['snapshotActiveBackup']>;
  private undoFiles?: Map<string, Uint8Array>;
  /** The single currently selected browser backup in memory: Undo offers it as a download. */
  private undoBackup?: { meta: BackupMeta; files: BackupFile[] };
  private betaChecked = false;
  /** Active backup file picked from disk (id, firmware, and verified files travel together). */
  private undoFile?: { id?: string; firmware?: string; files: Map<string, Uint8Array> };
  /** Bound recovery-mode override confirmed for one specific panel boot SHA-256 and backup id; cleared on cancel/error/switch. */
  private bootOverride?: BootOverride;
  /** Open recovery link kept across a stop when the panel's boot may not start (no reboot, no new Loader entry). */
  private openLink?: { fb: InstallerLink; hadTemporaryLoader: boolean };
  /** In-memory SHA-256 identity of the panel that owns the current Undo flags (`appsBack`/`bootWriteStarted`). Never logged, shown, or persisted. */
  private undoPanelHash?: string;
  /** In-flight close promise from `dropOpenLink()`, awaited before any new USB link is claimed. */
  private closingLink?: Promise<void>;
  private readonly measurement = new InstallMeasurement();
  private readonly undoStats = new UndoMeasurement();
  private undoConnection?: PanelShell | LoaderDevice | InstallerLink;
  private restoringBackup = false;
  private bootStage?: WizardBootStage;
  /**
   * Metadata-only groups of candidate browser backups (newest first), grouped by `plan.restore` content key.
   * Each group stores no image bytes; older identical-restore-parts duplicates stay only as fallback if the newest copy is damaged.
   */
  private browserGroups: { primary: BackupMeta; members: BackupMeta[] }[] = [];
  private readingBackup = false;
  private waitingPick?: () => void;
  /** While the device has to be switched on: set once Kiln has listened for LISTENED_MS. */
  private listening?: { timer: ReturnType<typeof setTimeout>; long?: true };
  /** The loader whose wait the person ended (stopWaiting). */
  private leftLoader?: LoaderDevice;

  constructor(private readonly d: SessionDeps, state: WizardState = initial()) {
    super({ standard: standardOf(d.frame), devices: d.devices, loadKey: d.loadKey, sleep: d.sleep, openTab: d.openTab, simulated: d.simulated }, state);
    let previous = state.screen;
    this.store.subscribe(() => {
      const { screen, flow } = this.s;
      const entering = screen !== previous;
      previous = screen;
      if (this.closed) return;
      this.listen();
      if (flow === 'undo') {
        this.observeUndo(entering);
        return;
      }
      this.undoStats.leave();
      this.undoConnection = undefined;
      if (entering) {
        if (screen === 'firing') {
          this.bootStage = undefined;
          this.lastError = undefined;
          this.measurement.begin(this.d.frame.id, this.simulated, 'boot', 'connected');
          this.measurement.connection = this.loader;
        }
        if (screen === 'error') {
          if (this.s.failure?.pendingReset) {
            this.measurement.discard();
          } else if (!(this.lastError instanceof OtherFrame)) { // a refused device says nothing about this install, which can still go on
            // stopped in the click that picked it, before an install began to count
            if (this.s.failure?.at === 1) this.measurement.begin(this.d.frame.id, this.simulated);
            const { phase, code, last, step } = failureFacts(this.s, this.lastError, this.bootStage);
            const stopped = this.measurement.fail(phase, code, last, step, this.lastError ?? this.s.failure?.raw, {
              address: this.haAddress, ssid: this.setUp.wifiSsid, ...this.joiningNetwork,
              serial: this.held?.serial, bootloader: this.bootloaderVersion(),
            });
            if (this.s.failure) tieStop(this.s.failure, stopped);
          }
        }
        if (screen === 'done') this.measurement.success();
      }
      if (!this.measurement.active) return;
      if (screen === 'firing') {
        const last = this.s.wrote ? 'written' : this.s.backupSavedThisRun ? 'backup' : 'connected';
        this.measurement.progress(this.s.progress.phase, last, connectStep(this.s, undefined, this.bootStage));
      } else if (screen === 'setup') {
        if (this.s.setup.phase === 'waiting' || this.s.setup.phase === 'later') {
          this.measurement.progress('startup', this.s.wrote ? 'written' : 'connected');
        } else if (this.s.setup.phase === 'settings') {
          const steps = this.s.setup.installing ?? [];
          if (steps.length > 0) {
            const { phase, last } = appFailure(steps);
            this.measurement.progress(phase, last === 'connected' ? 'android' : last);
          } else {
            this.measurement.progress('app', 'android');
          }
        } else {
          this.measurement.progress('setup', 'installed');
        }
      }
    });
  }

  private observeUndo(entering: boolean) {
    const { screen, undo, progress, failure, touched, wrote } = this.s;
    const stats = this.undoStats;
    if (screen === 'done') {
      if (entering) {
        // Done remembers a pending reset even if the restore cleared it.
        if (this.d.frame.restoresControllerFirmwareOnRemoval)
          stats.progress('done', undefined, { radio: this.s.done?.radioWarning ?? 'restored' });
        stats.finish('readBack', 'unchecked');
      }
      this.undoConnection = undefined;
      return; // Done clears the backup choice.
    }
    if (screen === 'error') {
      if (entering) stats.fail(this.lastError ?? failure?.raw, this.undoContext());
      this.undoConnection = undefined;
      return;
    }
    const step = screen === 'undo' ? 'backup' : screen === 'undo-remove' ? 'remove' : 'recovery';
    if (entering) {
      this.restoringBackup = false;
      stats.begin(this.d.frame.id, step, this.simulated);
    }
    const skipped = !undo.appsBack && !!(undo.skipped || undo.resetWaiting || undo.resumingInterrupted);
    // A pending reset can clear during the restore. Remember that it bypassed Android until removal runs.
    const removal = skipped || undo.appsBack || undo.giveBackStarted || undo.tried ? {
      skippedRemove: skipped || undefined,
      radio: undoRadio(undo, this.d.frame),
    } : {};
    const afterWrite = undo.bootWriteStarted || undo.giveBackStarted || undo.appsBack ||
      (screen === 'firing' && (touched || wrote));
    const at = screen === 'firing' && progress.phase === 'verify' ? 'verify' :
      screen === 'firing' && (this.restoringBackup || progress.phase === 'flash') ? 'restore' : step;
    stats.progress(at, afterWrite ? 'written' : undo.ready ? 'backup' : undefined, {
      source: undo.source, choice: undoDepth(undo, this.d.frame),
      ...removal,
    });
  }

  /** Only a version string already printed by the loader. Never send a log line. */
  private bootloaderVersion() {
    for (const line of this.s.log) {
      const version = line.match(/\bU-Boot \d{4}\.\d+[\w.+-]*/)?.[0];
      if (version) return version;
    }
    return undefined;
  }

  private undoContext() {
    const u = this.s.undo;
    return { connection: this.undoConnection, serial: this.held?.serial, address: this.haAddress, bootloader: this.bootloaderVersion(),
      ssid: this.setUp.wifiSsid, backupNames: [u.selectedId, u.selectedDate, this.confirmedUndo?.id, this.undoFile?.id] };
  }

  /**
   * Looks up whether the frame's release line only has betas, so Connect can note it quietly before starting. One
   * answer is enough; a look-up that failed is tried again the next time Connect asks.
   */
  checkBeta(): void {
    if (this.betaChecked || !this.d.checkBeta || this.s.releaseBeta !== undefined) return;
    this.betaChecked = true;
    void this.d.checkBeta().then(
      (beta) => { if (!this.closed) this.dispatch({ type: 'release-beta', beta }); },
      () => { this.betaChecked = false; },
    );
  }

  private getFlow(key: AdbKey) {
    const { backups } = this.d;
    // bound: BackupStore's methods need their own store
    const list = backups.list?.bind(backups);
    const file = backups.file?.bind(backups);
    this.flow ??= new InstallFlow<string, unknown, AppResult, LoaderDevice>(this.d.recipe, {
      asset: (n, p) => this.d.asset(n, p),
      hasAsset: (n) => this.d.hasAsset(n),
      fetchAhead: this.d.fetchAhead,
      backups: {
        save: (meta, files) => this.d.backups.save(meta, files),
        files: (meta) => this.d.backups.files(meta),
        original: () => this.d.backups.original(),
        ...(list ? { list } : {}),
        ...(file ? { file } : {}),
      },
      onBackupVerified: (meta) => {
        if (this.closed || meta.checkpoint) return;
        // safe in this browser from here on: the tab's record, so any later Done offers it
        const { serial: _, ...backup } = meta;
        this.rawDump = undefined;
        this.savedThisRun = backup;
        if (this.s.undo.resetWaiting) this.dispatch({ type: 'undo', patch: { resetWaiting: undefined } });
        this.dispatch({ type: 'backup', backup });
      },
      onUnparsedBackup: (id, files) => {
        if (!this.closed) this.rawDump = { id, files };
      },
      key,
      devices: {
        ...this.d.devices,
        knownFastboot: async () => {
          await this.closingLink;
          return this.loaderStarted(this.d.devices.knownFastboot());
        },
        requestFastboot: () => this.loaderStarted(this.d.devices.requestFastboot()),
        knownAdb: (k) => this.knownAfterInstall(k),
        requestAdb: (k, o) => this.pickedAfterInstall(k, o),
      },
      // closing ends the wait for the first start: the flow has no signal of its own
      sleep: (ms) => this.sleep(ms).then(() => { if (this.waiting && this.closed) throw new Error('This session was closed.'); }),
    }, this.ui);
    return this.flow;
  }

  /** The panel came back and showed that it runs its own loader: that is why, should the person give up waiting. Until it answers. */
  private loaderStarted<T>(link: Promise<T>): Promise<T> {
    return link.then((answers) => {
      if (answers) this.measurement.stuck();
      return answers;
    }, (e: unknown) => {
      if (e instanceof LoaderNotStarted) this.measurement.stuck('loaderStart', e);
      throw e;
    });
  }

  private joiningNetwork?: { ssid: string; password: string };
  override async joinWifi(ssid: string, password: string) {
    const joining = this.joiningNetwork = { ssid, password };
    try { await super.joinWifi(ssid, password); }
    finally { if (this.joiningNetwork === joining) this.joiningNetwork = undefined; }
  }

  // ---- connect, install, restore --------------------------------------------------------------

  /** The Connect button. The browser's picker opens first, inside the click. */
  connectFel(): Promise<void> {
    // Even a cancelled picker belongs to a new attempt.
    const closing = this.dropOpenLink();
    this.rawDump = undefined;
    this.savedThisRun = undefined;
    if (this.s.flow === 'undo') ++this.choice;
    const picked = this.d.requestFel(() => closing);
    return this.afterFel(picked, closing);
  }

  override retryConnection(): void {
    const hadOpenLink = Boolean(this.openLink);
    void this.dropOpenLink();
    const stayInRecovery = Boolean(
      !this.undoRemovesFirst || this.s.undo.bootWriteStarted || this.s.undo.resumingInterrupted || undoGivenBack(this.s.undo, this.d.frame),
    );
    if (this.s.flow === 'undo' && !hadOpenLink && !stayInRecovery) {
      this.rawDump = undefined;
      this.lastError = undefined;
      this.dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
      return;
    }
    super.retryConnection();
  }

  private dropOpenLink(): Promise<void> {
    const link = this.openLink;
    this.openLink = undefined;
    if (link?.fb.close) {
      const closeThis = () => {
        try { return Promise.resolve(link.fb.close?.()).catch(() => {}); }
        catch { return Promise.resolve(); }
      };
      const prev = this.closingLink;
      const chained = (prev ? prev.then(closeThis) : closeThis()).finally(() => {
        if (this.closingLink === chained) this.closingLink = undefined;
      });
      this.closingLink = chained;
    }
    return this.closingLink ?? Promise.resolve();
  }

  /** Giving up after a long wait counts as what stood in its way (measurement.stuck); sooner, the person only changed their mind. */
  private listen() {
    const { heard, flow } = this.s;
    if (heard === undefined) {
      if (!this.listening) return;
      clearTimeout(this.listening.timer);
      this.listening = undefined;
      this.measurement.stuck();
      this.undoStats.stuck();
      return;
    }
    this.listening ??= { timer: setTimeout(() => { if (this.listening) { this.listening.long = true; this.listen(); } }, LISTENED_MS) };
    if (!this.listening.long) return;
    const why = new SerialStopped(stopWhy(heard));
    if (flow === 'undo') this.undoStats.stuck(why);
    else this.measurement.stuck(classifyError(why), why);
  }

  /** The person ends the wait for the device to be switched on. Nothing was read or written: back to the steps, and the port is let go of. */
  stopWaiting(): void {
    const { loader } = this;
    const { heard, flow } = this.s;
    if (!loader || heard === undefined) return;
    const long = this.listening?.long;
    this.leftLoader = loader;
    this.loader = undefined;
    const prev = this.closingLink;
    const closing = Promise.all([prev, loader.close?.().catch(() => {})]).then(() => { if (this.closingLink === closing) this.closingLink = undefined; });
    this.closingLink = closing;
    this.measurement.abandonCurrent('leftFlow');
    this.dispatch({ type: 'busy', busy: undefined });
    this.dispatch({ type: 'go', screen: 'connect' });
    // an Undo isn't over with that: leaving it there still counts as what stood in its way, until the next Connect
    if (long && flow === 'undo') this.undoStats.stuck(new SerialStopped(stopWhy(heard)));
  }

  /**
   * Optional pre-Connect helper (`RecoveryMethod.action === 'adb-loader'`): opens the browser's USB picker
   * synchronously inside the click, connects over WebUSB ADB, and sends `reboot:loader` (`Panel.rebootToLoader()`)
   * so the person doesn't have to run `adb reboot loader` in a terminal.
   */
  restartToLoader(): Promise<void> {
    const key = this.key;
    if (!key) {
      this.dispatch({ type: 'loader-restart', state: { phase: 'err', message: t('connect.adbLoader.notReady') } });
      return Promise.resolve();
    }
    this.dropPanel();
    this.restarted = undefined;
    const picked = this.d.devices.requestAdb(key, { authMs: UNDO_AUTH_MS });
    this.dispatch({ type: 'loader-restart', state: { phase: 'busy' } });
    return this.runRestartToLoader(picked);
  }

  private async runRestartToLoader(picked: Promise<PanelShell>): Promise<void> {
    let panel: PanelShell | undefined;
    const stillOpen = () => !this.closed;
    try {
      panel = await picked;
      if (!stillOpen()) return;
      this.restarted = usbSerial(panel);
      if (!panel.rebootToLoader) {
        throw new Error(t('connect.adbLoader.unsupported'));
      }
      await panel.rebootToLoader();
      if (stillOpen()) {
        this.dispatch({ type: 'loader-restart', state: { phase: 'ok' } });
      }
    } catch (e) {
      if (!stillOpen()) return;
      const message = notPicked(e) ? t('connect.adbLoader.noPanel') : (e instanceof Error ? e.message : String(e));
      this.dispatch({ type: 'loader-restart', state: { phase: 'err', message } });
    } finally {
      await (panel as { close?: () => Promise<void> } | undefined)?.close?.().catch(() => {});
    }
  }

  /** Undo's rail puts Remove Glassworks before Recovery, so its recovery-mode list is step 2. */
  protected override pickAt(): number {
    return this.s.flow === 'undo' ? 2 : 1;
  }

  override close(): void {
    this.measurement.abandonCurrent('leftFlow');
    this.undoStats.leave();
    clearTimeout(this.listening?.timer);
    this.listening = undefined;
    super.close();
    ++this.choice;
    this.waitingPick?.();
    this.waitingPick = undefined;
    this.rawDump = undefined;
    this.undoPanelHash = undefined;
    void this.dropOpenLink();
    const loader = this.loader;
    this.loader = undefined;
    void loader?.close?.().catch(() => {});
  }

  /** Re-reads `this.closed` after an `await` without TypeScript carrying over an earlier `false` narrowing. */
  private sessionClosed(): boolean {
    return this.closed;
  }

  private async afterFel(picked: Promise<LoaderDevice>, closing?: Promise<void>) {
    const flowKind: Flow = this.s.flow;
    let fel: LoaderDevice;
    try {
      fel = await picked;
    } catch (e) {
      // Cancelled USB picker or connect failure must clear any pending boot override so it can never apply to a later panel.
      this.bootOverride = undefined;
      if (this.sessionClosed()) return;
      this.fail(flowKind === 'undo' ? 2 : 1, e);
      return;
    }
    await closing;
    if (this.sessionClosed()) {
      this.bootOverride = undefined;
      await fel.close?.().catch(() => {});
      return;
    }
    this.loader = fel;
    if (flowKind === 'undo') {
      this.undoConnection = fel;
      this.undoStats.stuck();
    }
    this.began = true;
    if (flowKind === 'install') {
      this.confirmedUndo = undefined;
      this.lastGoodUndo = undefined;
      this.undoPanelHash = undefined;
    }
    this.dispatch({ type: 'start', flow: flowKind, now: Date.now() });
    let stop: InstallStop | undefined;
    let fb: InstallerLink | undefined;
    try {
      this.bootStage = 'key';
      const flow = this.getFlow(await this.keyReady);
      if (this.sessionClosed()) {
        if (this.loader === fel) this.loader = undefined;
        await fel.close?.().catch(() => {});
        return;
      }
      this.bootStage = 'boot';
      await flow.bootFromFel(fel, {
        forUndo: flowKind === 'undo',
        ...(flowKind === 'undo' && this.confirmedUndo ? { have: this.confirmedUndo.files } : {}),
      });
      const hadTemporaryLoader = Boolean(fel.hadTemporaryLoader);
      if (this.loader === fel) this.loader = undefined;
      if (this.sessionClosed()) {
        await fel.close?.().catch(() => {});
        return;
      }
      this.bootStage = 'reconnect';
      fb = await flow.connectFastboot();
      if (flowKind === 'install') this.measurement.connection = fb;
      this.bootStage = undefined;
      if (this.sessionClosed()) {
        await fb.close?.().catch(() => {});
        return;
      }
      if (flowKind === 'undo') {
        await this.runRestoreOnLink(fb, hadTemporaryLoader || Boolean(this.s.undo.bootWriteStarted));
        return;
      }
      this.systemIn = false;
      this.result = await flow.install(fb, {
        checkPendingReset: this.d.frame.wayBack?.wipe?.part,
        hadTemporaryLoader,
        shouldAbort: () => this.sessionClosed(),
        onStop: (failed) => { stop = failed; },
      });
      this.clearInterruptedRecord();
      if (this.sessionClosed()) {
        await fb.close?.().catch(() => {});
        return;
      }
      if (this.s.undo.resetWaiting) this.dispatch({ type: 'undo', patch: { resetWaiting: undefined } });
      void this.waitForPanel(flow);
    } catch (e) {
      this.bootOverride = undefined;
      if (this.leftLoader === fel) { this.leftLoader = undefined; return; }
      if (this.loader === fel) this.loader = undefined;
      await fb?.close?.().catch(() => {});
      await fel.close?.().catch(() => {});
      if (this.sessionClosed()) return;
      this.fail(flowKind === 'undo' ? 3 : 2, e, false, stop);
    }
  }

  /**
   * The first start after an install. `others`: how many devices answered over adb while this panel was still restarting.
   * `ask`: Kiln can't tell by itself, the person picks. `picked`: the one they picked, by its serial, if it has one.
   * `open`: the last connection, to let go of when the wait ends without it. `search` and `pick`: Kiln's own look at a
   * device, and the person's pick, while they last. Never both at a device: closing one connection closes the other.
   */
  private waiting?: { others: number; ask?: true; picked?: { serial?: string }; open?: PanelShell; search?: Promise<unknown>; pick?: Promise<unknown> };
  /** Kiln's last look at a device when the person left the rest for later: it ends before set-up opens one. */
  private looking?: Promise<unknown>;
  /** The USB serial of the panel Kiln restarted into its loader over adb (`held`'s rules: never shown, saved or sent). */
  private restarted?: string;

  /** This install wrote the system and read it back: what is left is the app. */
  private systemIn = false;
  /** The backup of this install whose firmware version Kiln hadn't read when the person left the rest for later. */
  private unread?: BackupMeta;

  /** The count ends here without a result: it didn't fail. Going on with the app begins another (InstallMeasurement goesOn). */
  protected override leaveForLater(): void {
    this.measurement.later();
    const later = { phase: 'later' as const, ...(this.systemIn && !this.hasApp ? { written: true as const } : {}) };
    const looking = this.looking;
    this.setupPhase({ ...later, ...(looking ? { ending: true as const } : {}) });
    void looking?.catch(() => {}).finally(() => {
      if (this.looking === looking) this.looking = undefined;
      if (!this.closed && this.s.screen === 'setup' && this.s.setup.phase === 'later') this.setupPhase(later);
    });
  }

  override async connectPanel(refused?: PanelShell, ask = false): Promise<boolean> {
    await this.looking?.catch(() => {});
    if (!(await super.connectPanel(refused, ask))) return false;
    // the same panel, by its serial or the person's word (`ours`), and the only one there (recordFirmware looks)
    const { unread } = this;
    this.unread = undefined;
    if (unread && this.panel && this.result?.meta.id === unread.id) await this.recordFirmware(this.panel, unread);
    return !this.sessionClosed();
  }

  protected override installRan(p: PanelShell, going: () => boolean): Promise<boolean> {
    return ownInstallRan(p, { id: this.d.frame.id, older: this.d.frame.olderInstallProps }, { sleep: this.sleep, going });
  }

  /** Nothing of an install that was being counted failed here. */
  protected override stopForInstall(e: NeedsInstall): void {
    this.measurement.later();
    super.stopForInstall(e);
  }

  private async waitForPanel(flow: InstallFlow<string, unknown, AppResult, LoaderDevice>) {
    if (this.sessionClosed()) return;
    // before anything shows: Try again after a first start that took too long, or a reload during it, asks. A device that
    // answers then may be any
    this.held = { from: 'install' };
    this.systemIn = true;
    const { restarted } = this;
    this.restarted = undefined;
    this.bootStage = 'waitAdb';
    this.setupPhase(firstStart(this.d.frame));
    let w: Session['waiting'];
    try {
      // This panel is still restarting, so a device that already answers over adb is another one.
      const others = await this.knownAdbCount(0);
      if (this.sessionClosed()) return;
      // the panel Kiln restarted may be that other one, back in Android, with the one just installed put into its loader by hand
      if (others === 0) this.held = { serial: restarted, from: 'install' };
      this.waiting = w = { others };
      const panel = await flow.connectAdb();
      this.bootStage = undefined;
      w.open = this.sessionClosed() ? panel : undefined; // closed meanwhile: let go of below
      if (w.open) return;
      // the person may have picked another one. One that doesn't answer now is looked at again before the app goes on
      w.open = panel;
      await this.mustHaveInstall(panel, () => !this.sessionClosed()).catch((e: unknown) => { if (e instanceof NeedsInstall) throw e; });
      if (this.sessionClosed()) return;
      w.open = undefined;
      this.panel = panel;
      this.measurement.connection = panel;
      if (this.result && !this.result.meta.checkpoint && others === 0) {
        await this.recordFirmware(panel, this.result.meta);
        if (this.sessionClosed()) return;
      }
      this.setupPhase({ phase: 'settings', update: false });
    } catch (e) {
      if (e instanceof FinishLater && !this.sessionClosed()) {
        this.bootStage = undefined;
        // the firmware is still to be read from this panel, if it is surely the one that comes back
        if (this.result && !this.result.meta.checkpoint && w?.others === 0) this.unread = this.result.meta;
        this.looking = w?.search;
        this.leaveForLater();
      } else if (e instanceof NeedsInstall && !this.sessionClosed()) this.stopForInstall(e);
      else if (!this.sessionClosed()) this.fail(3, e, true);
    } finally {
      this.waiting = undefined;
      await letGo(w?.open);
    }
  }

  /**
   * The browser gives any device it was allowed before, and the app, the settings and the Wi-Fi password go to whichever
   * this returns. So only one that is surely the panel that was just installed: none was there while the panel
   * restarted, it is the only one now or has the panel's serial, and it says it is this frame. For any other the flow
   * asks the person.
   */
  private async knownAfterInstall(key: AdbKey): Promise<PanelShell | undefined> {
    const w = this.waiting;
    if (!w || this.d.simulated) return this.d.devices.knownAdb(key);
    // the person picks from here on; their pick is found again by itself only when its serial says so
    if (w.ask && !w.picked?.serial) return new Promise(() => {});
    if (w.pick) { await w.pick.catch(() => {}); return undefined; }
    const search = this.searchAfterInstall(w, key);
    w.search = search;
    try { return await search; } finally { w.search = undefined; }
  }

  private async searchAfterInstall(w: NonNullable<Session['waiting']>, key: AdbKey): Promise<PanelShell | undefined> {
    const { picked } = w;
    const p = await this.d.devices.knownAdb(key);
    if (!p) return undefined;
    let sure = false;
    try {
      const frame = await identifyFrame(p); // a read that fails says nothing yet: the panel may still be starting
      const serial = usbSerial(p), before = picked ? picked.serial : this.held?.serial;
      sure = frame?.id === this.d.frame.id && (picked || w.others === 0) && (serial && before ? serial === before
        : !picked && (await this.knownAdbCount(1)) === 1);
      if (this.closed || w.pick || this.waiting !== w) sure = false; // the person's pick may be this very device: let go of it first
      else if (!sure) { w.ask = true; w.picked = undefined; }
      if (sure) w.open = p;
    } finally {
      if (!sure) await letGo(p);
    }
    return sure ? p : undefined;
  }

  /** The panel the person picks from the browser's list after the install. Another frame's is refused there, and they pick again. */
  private pickedAfterInstall(key: AdbKey, o?: { authMs?: number }): Promise<PanelShell> {
    const w = this.waiting;
    if (!w || this.d.simulated) return this.d.devices.requestAdb(key, o);
    // no `await` before the list opens: the browser wants it in the click
    const pick = this.pickAfterInstall(w, this.d.devices.requestAdb(key, { authMs: PICK_AUTH_MS, ...o, after: w.search }));
    w.pick = pick;
    return pick.finally(() => { w.pick = undefined; });
  }

  private async pickAfterInstall(w: NonNullable<Session['waiting']>, asked: Promise<PanelShell>): Promise<PanelShell> {
    const p = await asked;
    const frame = await identifyFrame(p).catch(() => undefined);
    if (frame && frame.id !== this.d.frame.id) {
      await letGo(p);
      throw new Error(t('wrongFrame.picked', { the: this.standard.the, name: frame.name }));
    }
    if (this.closed) { await letGo(p); throw new Error('This session was closed.'); }
    w.ask = true;
    w.picked = { serial: usbSerial(p) };
    // the person's word counts from here on, for Try again too; without a serial, or its name, that asks
    this.held = { serial: frame && w.picked.serial, from: 'install' };
    w.open = p;
    return p;
  }

  /** How many already-permitted adb devices are plugged in. `fallback`: a browser that has no way to say. One that fails to: any number, so nothing rests on it. */
  private async knownAdbCount(fallback: number): Promise<number> {
    const { devices } = this.d;
    if (!devices.knownAdbCount) return fallback;
    return devices.knownAdbCount().catch(() => Infinity);
  }

  /**
   * Reads the maker's firmware version over adb and schedules saving it to the backup record just stored.
   * Skips recording when more than one already-permitted adb device is plugged in, and `waitForPanel` doesn't call it
   * when one was there before this panel came back (never tags with another panel's version). Fires off the
   * IndexedDB write without holding up setup so another tab holding storage never stalls settings.
   */
  private async recordFirmware(panel: PanelShell, meta: BackupMeta): Promise<void> {
    if (!this.d.backups.setFirmware) return;
    try {
      if (await this.knownAdbCount(1) > 1) return;
      const fw = await readFirmwareVersion(panel, this.d.frame.firmwareProps, { perPropMs: 2_000 });
      if (this.closed) return;
      if (fw) {
        this.measurement.firmware(fw);
        void this.saveFirmwareMeta(meta, fw);
      }
      if (this.measurement.active) await this.measurement.readBuild(panel);
    } catch {
      /* never fail the install if firmware version cannot be read */
    }
  }

  private async saveFirmwareMeta(meta: BackupMeta, fw: string): Promise<void> {
    if (!this.d.backups.setFirmware) return;
    try {
      await this.d.backups.setFirmware(meta.id, fw);
      if (this.closed) return;
      const updated: BackupMeta = { ...meta, firmware: fw };
      if (this.result?.meta.id === meta.id) this.result = { ...this.result, meta: updated };
      if (this.savedThisRun?.id === meta.id) {
        const { serial: _, ...saved } = updated;
        this.savedThisRun = saved;
        this.dispatch({ type: 'backup', backup: saved });
      }
    } catch {
      /* never fail the install if firmware metadata cannot be saved */
    }
  }

  private interruptedStorageKey(): string {
    return `kiln.interruptedRestore.${this.d.frame.id}`;
  }

  private getInterruptedStorage(): Pick<Storage, 'getItem' | 'setItem' | 'removeItem'> | undefined {
    if (this.d.interruptedStorage) return this.d.interruptedStorage;
    try {
      // inside the try: a browser that blocks storage throws from the localStorage getter itself
      return typeof window !== 'undefined' ? window.localStorage : undefined;
    } catch {
      return undefined;
    }
  }

  private loadInterruptedRecord(): InterruptedRestoreRecord | undefined {
    if (this.memoryInterruptedOnly) return this.memoryInterrupted;
    try {
      const storage = this.getInterruptedStorage();
      const raw = storage ? storage.getItem(this.interruptedStorageKey()) : null;
      return parseInterruptedRecord(raw);
    } catch {
      return this.memoryInterrupted;
    }
  }

  private async saveInterruptedRecord(
    installedBoot: Uint8Array,
    backupBoot: Uint8Array,
    continuedFromSha256?: string,
  ): Promise<void> {
    if (this.sessionClosed()) return;
    const [backupBootSha256, before] = await Promise.all([
      backupFile('boot', backupBoot).then((f) => f.sha256),
      blockHashes(installedBoot),
    ]);
    if (this.sessionClosed()) return;
    const record: InterruptedRestoreRecord = {
      backupBootSha256,
      length: installedBoot.length,
      before,
      ...(continuedFromSha256 ? { continuedFromSha256 } : {}),
    };
    this.memoryInterrupted = record;
    this.memoryInterruptedOnly = false;
    try {
      const storage = this.getInterruptedStorage();
      if (storage) {
        storage.setItem(this.interruptedStorageKey(), JSON.stringify(record));
      } else {
        this.memoryInterruptedOnly = true;
      }
    } catch {
      // Never stop a restore if browser storage fails; the in-memory copy still works for this tab.
      // Never log the record or its hashes.
      this.memoryInterruptedOnly = true;
      this.ui.note('could not save pre-write restore state in browser storage; keeping it for this tab');
    }
  }

  private clearInterruptedRecord(): void {
    this.memoryInterrupted = undefined;
    this.memoryInterruptedOnly = false;
    try {
      this.getInterruptedStorage()?.removeItem(this.interruptedStorageKey());
    } catch { /* ignore storage errors when clearing */ }
    if (this.s.undo.interruptedHint && !this.closed) {
      this.dispatch({ type: 'undo', patch: { interruptedHint: false } });
    }
  }

  private async isInterruptedBoot(
    installedBoot: Uint8Array,
    backupBoot: Uint8Array,
    installedSha256?: string,
  ): Promise<boolean> {
    const record = this.loadInterruptedRecord();
    if (!record) return false;
    const backupBootSha256 = (await backupFile('boot', backupBoot)).sha256;
    if (backupBootSha256 !== record.backupBootSha256) return false;
    if (await isInterruptedRestore(installedBoot, backupBoot, record.before, record.length)) return true;
    return Boolean(installedSha256 && record.continuedFromSha256 && installedSha256 === record.continuedFromSha256);
  }

  private async recordMatchesBackupBoot(backupBoot?: Uint8Array): Promise<boolean> {
    if (!backupBoot) return false;
    const record = this.loadInterruptedRecord();
    if (!record) return false;
    const backupBootSha256 = (await backupFile('boot', backupBoot)).sha256;
    return backupBootSha256 === record.backupBootSha256;
  }

  /**
   * Computes an in-memory SHA-256 identity for the connected recovery link (fastboot `serialno` or RockUSB cached GPT)
   * so Undo flags (`appsBack`/`bootWriteStarted`) never silently apply to a different panel. Never logged, shown, or persisted.
   */
  private async readLinkPanelHash(fb: InstallerLink): Promise<string | undefined> {
    try {
      const serial = (await fb.getvar('serialno').catch(() => '')).trim();
      if (serial) {
        return (await backupFile('id', new TextEncoder().encode(`serial:${serial}`))).sha256;
      }
      if (this.d.recipe.backup.parts.includes('gpt')) {
        const gpt = await fb.readPartition('gpt').catch(() => undefined);
        if (gpt && gpt.length > 0) {
          const tagged = new Uint8Array(4 + gpt.length);
          tagged.set(new TextEncoder().encode('gpt:'), 0);
          tagged.set(gpt, 4);
          return (await backupFile('id', tagged)).sha256;
        }
      }
    } catch { /* ignore: caller treats undefined as "cannot tell panels apart" */ }
    return undefined;
  }

  private async runRestoreOnLink(fb: InstallerLink, hadTemporaryLoader: boolean): Promise<void> {
    this.undoConnection = fb;
    this.restoringBackup = true;
    this.undoStats.progress('restore', 'connected');
    const wasResumingInterrupted = Boolean(this.s.undo.resumingInterrupted);
    const chosenBackupBoot = this.confirmedUndo?.files.get(this.d.recipe.backup.restoreBoot ?? 'boot');
    let stop: FailureStop | undefined;
    try {
      await this.restore(fb, hadTemporaryLoader, () => { stop = { loader: 'unconfirmed' }; });
    } catch (e) {
      this.bootOverride = undefined;
      if (this.sessionClosed()) {
        await fb.close?.().catch(() => {});
        return;
      }
      if (e instanceof StaleInterruptedRecordError) {
        if (wasResumingInterrupted) this.clearInterruptedRecord();
        this.undoPanelHash = undefined;
        await fb.close?.().catch(() => {});
        if (this.sessionClosed()) return;
        this.dispatch({
          type: 'undo',
          patch: {
            appsBack: false,
            controllerRestored: undefined,
            radioHold: undefined,
            inRecovery: false,
            bootWriteStarted: false,
            resumingInterrupted: false,
            interruptedHint: false,
            note: {
              kind: 'ok',
              title: t('undo.staleInterrupted.title'),
              sub: t('undo.staleInterrupted.body', { app: this.d.frame.app }),
            },
          },
        });
        this.dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
        return;
      }
      if (e instanceof WipeFailed) {
        // Restore finished and rebooted into stock Android; only the factory-reset wipe failed.
        this.undoPanelHash = undefined;
        this.clearInterruptedRecord();
        await fb.close?.().catch(() => {});
        if (this.sessionClosed()) return;
        this.dispatch({ type: 'undo', patch: { inRecovery: false, bootWriteStarted: false, resumingInterrupted: false } });
        this.fail(3, e, false, stop);
        return;
      }
      const loaderKept = !stop && (this.s.loaderKept || ((e instanceof BootMismatchError || e instanceof BootUnreadableError) && e.loaderKept));
      const bootUnsafe = (e instanceof BootMismatchError && (e.interrupted || e.corrupt)) || e instanceof BootUnreadableError;
      const keepOpen = !stop && (bootUnsafe || (loaderKept && (
        e instanceof BootMismatchError
        || e instanceof BootUnreadableError
        || e instanceof BackupRefused
        || e instanceof WipeRefused
      )));
      if (keepOpen) {
        this.openLink = { fb, hadTemporaryLoader: hadTemporaryLoader || loaderKept };
      } else {
        await fb.close?.().catch(() => {});
        if (this.sessionClosed()) return;
        if (this.s.putBack) this.undoPanelHash = undefined;
        // Drop the saved interrupted record only when this "Go to recovery" run proved the panel holds a whole
        // non-interrupted boot against the same backup the record names (LOADER_PUT_BACK already cleared resumingInterrupted).
        if (
          wasResumingInterrupted
          && this.s.putBack
          && e instanceof BootMismatchError
          && !e.interrupted
          && !e.corrupt
          && await this.recordMatchesBackupBoot(chosenBackupBoot)
        ) {
          this.clearInterruptedRecord();
        }
        if (this.sessionClosed()) return;
      }
      this.fail(3, e, false, stop);
    }
  }

  private async continueOnOpenLink(): Promise<void> {
    const link = this.openLink;
    if (!link) return;
    this.openLink = undefined;
    this.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
    await this.runRestoreOnLink(link.fb, link.hadTemporaryLoader);
  }

  private async restore(fb: InstallerLink, hadTemporaryLoader = false, onLoaderUnconfirmed?: () => void) {
    const confirmed = this.confirmedUndo;
    if (!confirmed) throw new BackupRefused('missing confirmed backup');
    const files = confirmed.files;
    const bootOverride = this.bootOverride;
    this.bootOverride = undefined;
    const depth = undoDepth(this.s.undo, this.d.frame);
    const resetWaitingAtStart = Boolean(this.s.undo.resetWaiting);
    // factory: the device's own factory reset at its next start, when the frame says where to ask for it.
    // keep: check that no factory reset or recovery command is already waiting before writing or restarting.
    const wipePart = this.d.frame.wayBack?.wipe?.part;
    const wipe = depth === 'factory' ? wipePart : undefined;
    const pendingResetPart = depth === 'factory' ? undefined : wipePart;
    const parts = this.d.recipe.backup.restore.filter((p) => files.has(p));
    const bootPart = this.d.recipe.backup.restoreBoot ?? 'boot';
    const total = parts.reduce((n, p) => n + (files.get(p)?.length ?? 0), 0);
    const before = (part: string) => parts.slice(0, parts.indexOf(part)).reduce((n, p) => n + (files.get(p)?.length ?? 0), 0);
    const baseOverall = this.d.recipe.backup.compareBoot ? 0.09 : 0.05;
    const currentPanelHash = await this.readLinkPanelHash(fb);
    if (!this.s.undo.bootWriteStarted && this.s.undo.appsBack && !this.undoPanelHash && currentPanelHash) {
      this.undoPanelHash = currentPanelHash;
    }
    const differentPanel = Boolean(this.undoPanelHash && currentPanelHash && currentPanelHash !== this.undoPanelHash);
    const retryUnverifiedPanel = Boolean(
      this.s.undo.bootWriteStarted && (!this.undoPanelHash || !currentPanelHash || currentPanelHash !== this.undoPanelHash),
    );
    const requireInterrupted = !this.s.undo.skipped && (
      Boolean(this.s.undo.resumingInterrupted && !this.s.undo.appsBack)
      || differentPanel
      || retryUnverifiedPanel
    );
    await restoreFromBackup(this.d.recipe.backup, fb, files, (l) => { if (!this.sessionClosed()) this.ui.note(l); }, (part, phase, done, size) => {
      if (this.sessionClosed()) return;
      if (depth !== 'factory' && this.s.undo.resetWaiting) {
        this.dispatch({ type: 'undo', patch: { resetWaiting: undefined } });
      }
      if (part === APP_STORAGE) { // before the first part, so the bars start after it
        // its copy is only a read: nothing counts as written until the erase begins
        const keeping = phase === 'read';
        this.ui.progress({
          overall: 0.05, phase: keeping ? 'backup' : 'flash', phasePct: 0, title: t('undo.restoring.title'),
          sub: keeping ? t('undo.restoring.keeping') : t('undo.restoring.erasing'), bars: { flash: 0, verify: 0 },
        });
        return;
      }
      const at = before(part);
      const write = (at + (phase === 'write' ? done : size)) / total;
      const verify = (at + (phase === 'verify' ? done : 0)) / total;
      this.ui.progress({
        overall: baseOverall + (0.98 - baseOverall) * (write + verify) / 2, phase: phase === 'write' ? 'flash' : 'verify',
        phasePct: phase === 'write' ? write : verify, title: t('undo.restoring.title'),
        sub: phase === 'write' ? t('undo.restoring.writing', { part }) : t('undo.restoring.verifying', { part }), bars: { flash: write, verify },
      });
    }, this.d.recipe.restoreLoader, wipe, pendingResetPart, {
      keepStorage: (start) => this.keepStorage(start),
      backupId: confirmed.id,
      bootOverride,
      hadTemporaryLoader,
      requireInterrupted,
      shouldAbort: () => this.sessionClosed(),
      onCheckProgress: (done, totalBoot) => {
        if (this.sessionClosed()) return;
        const frac = totalBoot > 0 ? Math.min(1, done / totalBoot) : 0;
        this.ui.progress({
          overall: 0.05 + 0.04 * frac,
          phase: 'boot',
          phasePct: frac,
          title: t('undo.checkingBoot.title'),
          sub: '',
        });
      },
      onBeforeWrite: (installedBoot, backupBoot) => this.saveInterruptedRecord(
        installedBoot,
        backupBoot,
        bootOverride?.interrupted ? bootOverride.installedSha256 : undefined,
      ),
      onWriteStart: () => {
        if (currentPanelHash && !this.undoPanelHash) this.undoPanelHash = currentPanelHash;
        if (this.sessionClosed()) return;
        if (!this.s.undo.bootWriteStarted || this.s.undo.resumingInterrupted) {
          this.dispatch({ type: 'undo', patch: { bootWriteStarted: true, resumingInterrupted: false } });
        }
        // Mark the attempt as touched before the very first byte leaves WebUSB so a disconnect before the first
        // acknowledged chunk reports "may have started writing" rather than "nothing was written".
        this.ui.progress({
          overall: baseOverall,
          phase: 'flash',
          phasePct: 0,
          title: t('undo.restoring.title'),
          sub: t('undo.restoring.writing', { part: parts[0] ?? bootPart }),
          bars: { flash: 0, verify: 0 },
        });
      },
      isInterrupted: (installedBoot, backupBoot, installedSha256) => this.isInterruptedBoot(
        installedBoot,
        backupBoot,
        installedSha256,
      ),
      onLoaderUnconfirmed,
    }).catch((e: unknown) => {
      if (e instanceof StorageNotErased && !e.started) this.dispatch({ type: 'nothing-written' });
      throw e;
    });
    this.result = this.unread = undefined;
    this.systemIn = false;
    this.confirmedUndo = undefined;
    this.undoBackup = undefined;
    this.undoFile = undefined;
    this.undoFiles = undefined;
    this.lastGoodUndo = undefined;
    this.undoPanelHash = undefined;
    this.clearInterruptedRecord();
    if (this.sessionClosed()) {
      await fb.close?.().catch(() => {});
      return;
    }
    this.ui.progress({ overall: 0.98, phase: 'verify', phasePct: 1, title: t('wizard.log.restarting'), sub: '' });
    const doneUndo = resetWaitingAtStart && !this.s.undo.resetWaiting
      ? { ...this.s.undo, resetWaiting: true as const }
      : this.s.undo;
    this.dispatch({ type: 'done', done: { ...undoDone(doneUndo, this.d.frame), ...(this.d.recipe.backup.erasesStorage ? { showLog: true as const } : {}) } });
  }

  /**
   * Keep and read back what Undo is about to erase (BackupPlan.erasesStorage). Only the person's Delete removes a
   * copy. Another tab may still be running Undo on a different device, or its erase may have been interrupted.
   * Never offered as a backup, sent or put in a report: it can hold personal data.
   */
  private async keepStorage(start: Uint8Array): Promise<void> {
    const file = await backupFile(STORAGE_COPY, start);
    for (let at = Date.now(), tries = 0; ; at += 1000, tries++) {
      const when = new Date(at);
      const meta: BackupMeta = {
        id: backupId(`${this.d.recipe.backup.idPrefix}-before-undo`, when), created: when.toISOString(), checkpoint: true, bootWasPatched: false,
        files: [{ part: file.part, size: start.length, sha256: file.sha256 }],
      };
      try {
        await this.d.backups.save(meta, [file]);
      } catch (e) {
        if (isBackupIdTaken(e) && tries < 60) continue; // one from this same second
        throw e;
      }
      await this.d.backups.files(meta);
      return;
    }
  }

  /** What Undo kept of the app storage in this browser, newest first. */
  async storageCopies(): Promise<BackupMeta[]> { return (await this.d.backups.storageCopies?.()) ?? []; }
  async deleteStorageCopies(shown: readonly BackupMeta[]): Promise<void> { await this.d.backups.deleteStorageCopies?.(shown); }

  // ---- the app on the panel: this frame's App step installs it ------------------------------------

  /** #/resume, #/wifi, #/home-assistant, #/radio (the standard flow's), and #/undo, #/install. */
  override async route(r: string): Promise<void> {
    this.rawDump = undefined;
    switch (r) {
      case 'install': void this.dropOpenLink(); this.dispatch({ type: 'go', screen: 'connect', flow: 'install' }); return;
      case 'undo': return this.openUndo();
      default: return super.route(r);
    }
  }

  /** Whether Undo takes the app off with its own step first, or its erase takes it along (BackupPlan.erasesStorage). */
  get undoRemovesFirst(): boolean { return !this.d.recipe.backup.erasesStorage; }

  /** Undo with the backup, from Done or an error. Unlocks backup selection after a boot mismatch so another backup can be picked. */
  override get canUndo(): boolean { return true; }
  override undo(): Promise<void> {
    return this.click('undo', () => {
      this.bootOverride = undefined;
      if (this.s.failure?.bootCheckStop) {
        this.dispatch({ type: 'undo', patch: { firmwareMismatch: undefined } });
      }
      return this.openUndo();
    });
  }
  override undoFactory(): Promise<void> { return this.click('undo', () => this.openUndo('factory')); }

  /**
   * Second-step escape hatch (or "Continue this restore") after a recovery-mode boot mismatch or unreadable boot:
   * binds the override to the confirmed backup id and the exact installed boot SHA-256 read on the failed check.
   * When the recovery link stayed open because boot may not start, continues right on it with no reboot or new Loader entry.
   */
  undoRestoreAnyway(): Promise<void> {
    const stop = this.s.failure?.bootCheckStop;
    const confirmed = this.confirmedUndo;
    if (!stop || !confirmed) return Promise.resolve();
    this.bootOverride = {
      kind: stop.kind,
      backupId: confirmed.id,
      ...(stop.installedSha256 !== undefined ? { installedSha256: stop.installedSha256 } : {}),
      ...(stop.interrupted ? { interrupted: true } : {}),
    };
    this.dispatch({ type: 'undo', patch: { note: undefined } });
    if (this.openLink) return this.continueOnOpenLink();
    const next = !this.undoRemovesFirst || this.s.undo.bootWriteStarted || this.s.undo.resumingInterrupted || undoGivenBack(this.s.undo, this.d.frame) ? 'connect' : 'undo-remove';
    this.dispatch({ type: 'go', screen: next, flow: 'undo' });
    return Promise.resolve();
  }

  /** Switches to a saved browser backup that matches the panel's firmware version after an ADB mismatch. */
  async undoUseMatchingBackup(id: string): Promise<void> {
    if (this.givingBack || this.s.undo.checkingId) return;
    const prevMismatch = this.s.undo.firmwareMismatch;
    this.confirmedUndo = undefined;
    this.bootOverride = undefined;
    await this.click('undo-match', async () => {
      await this.undoSelectBrowser(id, { keepMismatch: true });
      if (this.s.undo.source === 'browser' && this.s.undo.selectedId === id && this.s.undo.ready && this.undoFiles) {
        this.confirmedUndo = this.activeUndoConfirmed();
        this.dispatch({ type: 'undo', patch: { firmwareMismatch: undefined, note: undefined } });
        return;
      }
      // Matching backup couldn't be read/used: re-confirm the earlier backup and keep the mismatch stop (without the broken match).
      if (this.s.undo.ready) {
        this.confirmedUndo = this.activeUndoConfirmed();
      }
      if (prevMismatch) {
        this.dispatch({
          type: 'undo',
          patch: { firmwareMismatch: { ...prevMismatch, matchingId: undefined } },
        });
      }
    });
  }

  /** The App step installs the app here: the install over FEL wrote the system, not the app. */
  protected override applies(): boolean { return false; }

  /** The App step's work: the app, installed (or updated) with the person's settings by the recipe's setUp. */
  protected override async appStep(opts: AppSettings, at: (p: AppPhase) => void): Promise<AppResult> {
    this.measurement.goesOn('app', 'android'); // after a stop, here or before
    const p = this.panel!;
    // Bound every shell command (3 min covers a slow 112 MB `pm install`) so a dead adb handle can never hang forever.
    // Delegate each PanelShell method explicitly because Panel's methods live on its prototype, not own properties.
    const bounded: PanelShell = {
      run: (cmd, signal) => p.run(cmd, signal ?? this.lid(180_000)),
      push: (path, data, mode, onProgress) => p.push(path, data, mode, onProgress),
      ...(p.openStream ? { openStream: (svc) => p.openStream!(svc) } : {}),
      ...(p.pull ? { pull: (path, o) => p.pull!(path, o) } : {}),
      ...(p.rebootToBootloader ? { rebootToBootloader: () => p.rebootToBootloader!() } : {}),
      ...(p.rebootToLoader ? { rebootToLoader: p.rebootToLoader.bind(p) } : {}),
      ...(p.close ? { close: () => p.close!() } : {}),
    };
    try {
      const result = await this.getFlow(await this.keyReady).setUpApp(bounded, this.d.frame.appOptions(opts, (q) => (this.d.confirm ?? window.confirm)(q), at));
      this.measurement.success();
      return result;
    } catch (e) {
      this.onAppInstallError(e);
      throw e;
    }
  }

  protected override onAppInstallError(e: unknown): void {
    const steps = this.s.setup.phase === 'settings' ? this.s.setup.installing ?? [] : [];
    const { phase, code, last } = appFailure(steps, e);
    this.measurement.fail(phase, code, last === 'connected' ? 'android' : last, undefined, e);
  }

  override get reportEvidence(): BootEvidence | undefined {
    const failure = this.s.failure;
    if (this.closed || this.s.screen !== 'error' || this.s.flow !== 'install' || !failure?.diagnosis || failure.wrote) return;
    if (this.simulated) return this.d.demoEvidence;
    const current = () => !this.closed && this.s.screen === 'error' && this.s.failure === failure;
    const frame = this.d.frame.id;
    const dump = this.rawDump;
    if (dump && failure.backup?.diagnostic && failure.diagnosis.during === 'bootInspect') {
      const boot = dump.files.find(f => f.part === 'boot');
      if (!boot) return;
      return evidence('temporary', { frame, id: dump.id, size: boot.data.length, sha256: boot.sha256 },
        async () => boot, () => current() && this.rawDump === dump);
    }
    const backup = this.savedThisRun;
    const read = this.d.backups.file?.bind(this.d.backups);
    if (!backup || !this.s.backupSavedThisRun || this.s.backup !== backup || failure.diagnosis.during !== 'bootPrepare'
      || !this.d.recipe.backup.restore.includes('boot') || !read) return;
    const ref = originalRef(frame, backup);
    return ref && evidence('verified', ref, () => read(backup, 'boot'),
      () => current() && this.savedThisRun === backup && this.s.backup === backup);
  }

  override get diagnosticImages() {
    const backup = this.savedThisRun;
    if (process.env.NEXT_PUBLIC_KILN_BENCH !== '1' || this.closed || !backup || this.s.backup !== backup) return [];
    return backup.files.map(({ part, size, sha256 }) => ({
      part, size,
      read: async () => {
        const files = this.result?.meta.id === backup.id ? this.result.files : await this.d.backups.files(backup);
        const file = files.find(f => f.part === part);
        if (this.closed || this.savedThisRun !== backup || !file || file.data.length !== size || file.sha256 !== sha256)
          throw Error('Backup unavailable');
        return file.data;
      },
    }));
  }

  /** Done, in-progress and failed installs download the files from this session's run, or from this browser's store for an earlier session's. */
  get canCheckVersion(): boolean { return !!this.d.requestReader && !!this.d.frame.versionCheck; }

  /**
   * The frame's read-only check of a version Kiln doesn't know. The browser's list opens first, inside the click. Nothing of
   * an install runs beside it: it has a connection of its own, which can't write, and ends with it.
   */
  async checkVersion(onProgress: (stage: CheckStage, fraction: number) => void, signal: AbortSignal): Promise<VersionFacts> {
    const { requestReader, versionPatch, recipe, frame } = this.d;
    const check = frame.versionCheck;
    if (!requestReader || !check) throw new Error('this panel has no check');
    const has = (line: string) => this.s.log.some((l) => l.includes(line));
    const connected = has('waiting for it to be picked again') ? 'through the boot ROM, picked again after it reconnected' : has('downloaded to RAM') ? 'through the boot ROM' : 'in its Loader already';
    const panel = await requestReader(check.looks, signal);
    // a stop waits for no download
    const stopped = new Promise<never>((_, reject) => { signal.addEventListener('abort', () => { reject(signal.reason as Error); }, { once: true }); });
    stopped.catch(() => {});
    const got = async <T>(download: Promise<T>) => { const x = await Promise.race([download, stopped]); signal.throwIfAborted(); return x; };
    try {
      signal.throwIfAborted(); // while it was being opened
      onProgress('boot', 0);
      // everything of ours that the dry run takes, before anything is read: a download that fails must not end up as its result
      if (!versionPatch) {
        const { installAssets = [], brandingAssets = [] } = recipe.fel;
        for (const n of installAssets) await got(this.d.asset(n));
        for (const n of brandingAssets) if (await got(this.d.hasAsset(n))) await got(this.d.asset(n));
      }
      await got(loadCompressor());
      return await check.run(panel, {
        connected, onProgress, signal,
        patch: versionPatch ?? ((backup, branding) => recipe.patchBoot({
          backup, branding, adbPublicKey: '', log: () => {}, asset: (n) => this.d.asset(n), hasAsset: (n) => this.d.hasAsset(n),
        })),
      });
    } finally { await panel.close().catch(() => {}); }
  }

  /** What the check read twice the same, as a backup ZIP like an install's. */
  async saveChecked({ boot, gpt }: NonNullable<VersionFacts['backup']>): Promise<void> {
    const files = await Promise.all([backupFile('gpt', gpt), backupFile('boot', boot)]);
    const id = backupId(this.d.recipe.backup.idPrefix);
    const zip = backupZip({ id, created: new Date().toISOString(), bootWasPatched: false, files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) }, files);
    if (!this.simulated) (this.d.download ?? saveBlob)(`${id}.zip`, zip);
  }

  override async downloadBackup(): Promise<void> {
    const stopped = this.s.screen === 'error' ? this.s.failure : undefined;
    if (stopped?.backup?.diagnostic) {
      const dump = this.rawDump;
      const name = stopped.backup.name;
      if (!dump || name !== `${dump.id}.zip` || this.closed) return;
      const current = () => !this.closed && this.rawDump === dump && this.s.screen === 'error' && this.s.failure === stopped;
      try {
        const zip = await namedBackupZip(
          dump.files.map((f) => ({ filename: `${f.part}.img`, data: f.data })),
          { dir: dump.id },
        );
        if (current()) (this.d.download ?? saveBlob)(name, zip);
      } catch (e) {
        if (current()) throw e;
      }
      return;
    }
    const b = this.s.backup;
    if (!b) return;
    const shown = this.s.done;
    const firing = this.s.screen === 'firing';
    if (stopped && stopped.backup?.name !== `${b.id}.zip`) return;
    try {
      const files = this.result?.meta.id === b.id ? this.result.files : await this.d.backups.files(b);
      if (this.closed || this.s.backup !== b || (stopped && this.s.failure !== stopped)) return;
      (this.d.download ?? saveBlob)(`${b.id}.zip`, backupZip(b, files));
      this.dispatch({ type: 'downloaded', id: b.id });
    } catch (e) {
      if (stopped) {
        if (this.s.screen === 'error' && this.s.failure === stopped && !this.closed) throw e;
        return;
      }
      if (firing) {
        if (this.s.screen === 'firing' && this.s.backup?.id === b.id && !this.closed) throw e;
        return;
      }
      // Only on the Done that asked, by its backup: after Undo or a new run, a late error must not bring it back.
      // Done itself can be redrawn meanwhile (the hand-off adds the setup page's link), so the error goes into it as it is now.
      const cur = this.s.done;
      if (this.closed || this.s.screen !== 'done' || !cur?.backup || cur.backup.name !== shown?.backup?.name) return;
      this.dispatch({ type: 'done', done: { ...cur, backup: { ...cur.backup, error: t('done.backup.readError', { reason: (e as Error).message }) } } });
    }
  }

  // ---- undo -----------------------------------------------------------------------------------

  private async listOriginalCandidates(): Promise<BackupMeta[]> {
    if (this.d.backups.originals) return this.d.backups.originals();
    if (this.d.backups.list) {
      return (await this.d.backups.list())
        .filter((m) => !m.checkpoint && !m.bootWasPatched)
        .sort(compareBackupsNewestFirst);
    }
    const orig = await this.d.backups.original();
    return orig ? [orig] : [];
  }

  private groupBrowserBackups(candidates: BackupMeta[]): { primary: BackupMeta; members: BackupMeta[] }[] {
    const groups: { primary: BackupMeta; members: BackupMeta[] }[] = [];
    const byKey = new Map<string, { primary: BackupMeta; members: BackupMeta[] }>();
    const restoreParts = this.d.recipe.backup.restore;
    for (const meta of candidates) {
      const key = backupContentKey(meta, restoreParts);
      const same = key ? byKey.get(key) : undefined;
      if (same) {
        same.members.push(meta);
        continue;
      }
      const g = { primary: meta, members: [meta] };
      groups.push(g);
      if (key) byKey.set(key, g);
    }
    return groups;
  }

  // A full read can be 180 MB. The picker already shows the latest choice.
  // Wake a superseded waiter so it can exit without ever loading its files.
  private async readGroup(
    group: { primary: BackupMeta; members: BackupMeta[] },
    mine: number,
    checkRestorableToo: boolean,
  ) {
    if (this.readingBackup) {
      this.waitingPick?.();
      await new Promise<void>(resolve => { this.waitingPick = resolve; });
    }
    if (mine !== this.choice || this.closed) return { kind: 'stale' } as const;
    this.readingBackup = true;
    try {
      return await this.readGroupMembers(group, mine, checkRestorableToo);
    } finally {
      this.readingBackup = false;
      this.waitingPick?.();
      this.waitingPick = undefined;
    }
  }

  private async readGroupMembers(
    group: { primary: BackupMeta; members: BackupMeta[] },
    mine: number,
    checkRestorableToo: boolean,
  ): Promise<
    | { kind: 'stale' }
    | { kind: 'ok'; meta: BackupMeta; files: BackupFile[]; fileMap: Map<string, Uint8Array> }
    | { kind: 'err'; problem: 'damaged' | 'unreadable' | 'refused'; reason: string; error: unknown }
  > {
    let lastError: unknown;
    let lastReason = '';
    for (const member of group.members) {
      if (mine !== this.choice) return { kind: 'stale' };
      let files: BackupFile[];
      try {
        files = await this.d.backups.files(member);
      } catch (e) {
        if (mine !== this.choice) return { kind: 'stale' };
        lastError = e;
        lastReason = e instanceof Error ? e.message : String(e);
        if (e instanceof BackupIntegrityError) continue; // try an older duplicate in the same group
        return { kind: 'err', problem: 'unreadable', reason: lastReason, error: e };
      }
      if (mine !== this.choice) return { kind: 'stale' };
      const fileMap = new Map(files.map((f) => [f.part, f.data]));
      if (checkRestorableToo) {
        try {
          await checkRestorable(this.d.recipe.backup, fileMap);
        } catch (e) {
          if (mine !== this.choice) return { kind: 'stale' };
          return { kind: 'err', problem: 'refused', error: e, reason: e instanceof Error ? e.message : String(e) };
        }
      }
      if (mine !== this.choice) return { kind: 'stale' };
      return { kind: 'ok', meta: member, files, fileMap };
    }
    return { kind: 'err', problem: 'damaged', reason: lastReason, error: lastError };
  }

  private failedBrowserBackup(error: unknown, group: { members: BackupMeta[] }) {
    this.undoStats.progress('backup', undefined, { source: 'browser' });
    this.undoStats.fail(error, { ...this.undoContext(), backupNames: group.members.flatMap((m) => [m.id, m.created]) }, 'backupVerify');
  }

  private panelStepStarted(): boolean {
    const u = this.s.undo;
    return Boolean(u.appsBack || u.giveBackStarted || this.s.changed === 'apps');
  }

  private activeUndoConfirmed(): { id?: string; firmware?: string; files: Map<string, Uint8Array> } | undefined {
    const u = this.s.undo;
    if (u.source === 'file') {
      const f = this.undoFile;
      return f ? { id: f.id, firmware: f.firmware, files: f.files } : undefined;
    }
    if (!this.undoFiles) return undefined;
    return {
      id: u.selectedId ?? this.undoBackup?.meta.id,
      firmware: u.selectedFirmware ?? this.undoBackup?.meta.firmware,
      files: this.undoFiles,
    };
  }

  private snapshotActiveBackup(): {
    source: 'browser' | 'file';
    selectedId?: string;
    selectedDate?: string;
    selectedFirmware?: string;
    inBrowser?: string;
    file?: string;
    undoFile?: { id?: string; firmware?: string; files: Map<string, Uint8Array> };
  } | undefined {
    const u = this.s.undo;
    if (!u.ready || !u.source || !this.undoFiles) return undefined;
    if (u.source === 'browser') {
      return {
        source: 'browser',
        selectedId: u.selectedId,
        selectedDate: u.selectedDate,
        selectedFirmware: u.selectedFirmware,
        inBrowser: u.inBrowser,
      };
    }
    const activeFile = this.undoFile ?? { files: this.undoFiles };
    return {
      source: 'file',
      file: u.file,
      inBrowser: u.inBrowser,
      undoFile: activeFile,
    };
  }

  private async restorePreviousBackup(
    prev: NonNullable<ReturnType<Session['snapshotActiveBackup']>>,
    mine: number,
    extra: Partial<WizardState['undo']>,
  ): Promise<void> {
    if (prev.source === 'file' && prev.undoFile) {
      if (mine !== this.choice) return;
      this.undoBackup = undefined;
      this.undoFile = prev.undoFile;
      this.undoFiles = prev.undoFile.files;
      this.lastGoodUndo = prev;
      this.dispatch({
        type: 'undo',
        patch: {
          source: 'file',
          file: prev.file,
          selectedId: undefined,
          selectedDate: undefined,
          selectedFirmware: undefined,
          autoPicked: false,
          ready: true,
          checking: false,
          checkingId: undefined,
          ...extra,
        },
      });
      return;
    }
    let problem: UndoBackupOption['problem'] = 'unreadable';
    if (prev.source === 'browser' && prev.selectedId) {
      const group = this.browserGroups.find((g) => g.primary.id === prev.selectedId);
      if (group) {
        const res = await this.readGroup(group, mine, false);
        if (mine !== this.choice || res.kind === 'stale') return;
        if (res.kind === 'ok') {
          this.undoFile = undefined;
          this.undoBackup = { meta: res.meta, files: res.files };
          this.undoFiles = res.fileMap;
          this.lastGoodUndo = prev;
          this.dispatch({
            type: 'undo',
            patch: {
              source: 'browser',
              selectedId: prev.selectedId,
              selectedDate: prev.selectedDate,
              selectedFirmware: prev.selectedFirmware,
              inBrowser: prev.inBrowser,
              autoPicked: false,
              ready: true,
              checking: false,
              checkingId: undefined,
              ...extra,
            },
          });
          return;
        }
        problem = res.problem;
      }
    }
    if (mine !== this.choice) return;
    // The previous backup is gone too: nothing stays selected (a selected row can't be picked again), its row says why,
    // and the note must not say it was kept.
    this.undoBackup = undefined;
    this.undoFile = undefined;
    this.undoFiles = undefined;
    this.lastGoodUndo = undefined;
    const rows = extra.browserBackups ?? this.s.undo.browserBackups;
    this.dispatch({
      type: 'undo',
      patch: {
        ...extra,
        source: undefined,
        file: undefined,
        selectedId: undefined,
        selectedDate: undefined,
        selectedFirmware: undefined,
        browserBackups: rows?.map((o) => (o.id === prev.selectedId ? { ...o, problem } : o)),
        autoPicked: false,
        fallbackNote: undefined,
        ready: false,
        checking: false,
        checkingId: undefined,
        note: { kind: 'err', title: t('undo.browserBackup.title'), sub: t('undo.browserBackup.chooseFile') },
      },
    });
  }

  async openUndo(initialDepth?: UndoDepth): Promise<void> {
    this.undoStats.begin(this.d.frame.id, 'backup', this.simulated);
    this.measurement.abandonCurrent('leftFlow');
    const mine = ++this.choice;
    this.confirmedUndo = undefined;
    const u = this.s.undo;
    const fromBootCheckStop = Boolean(this.s.screen === 'error' && this.s.failure?.bootCheckStop);
    this.bootOverride = undefined;
    const stepStarted = this.panelStepStarted();
    // Keep only what really changed on the panel: appsBack, inRecovery, and tried when give-back had really started.
    // A cancelled device list or an earlier "skip" doesn't count and is cleared, except after a boot-check stop
    // where the user already chose to skip Remove Glassworks and is only picking another backup.
    const keepSkipped = Boolean((fromBootCheckStop || this.openLink) && u.skipped);
    const keptPanel = {
      appsBack: u.appsBack,
      appOutcome: u.appOutcome,
      controllerRestored: u.controllerRestored,
      bootWriteStarted: u.bootWriteStarted,
      interruptedHint: !u.appsBack && !u.resetWaiting && Boolean(this.loadInterruptedRecord()),
      resumingInterrupted: this.openLink ? u.resumingInterrupted : false,
      inRecovery: this.openLink ? true : (u.appsBack ? u.inRecovery : undefined),
      tried: Boolean(u.appsBack || u.giveBackStarted || keepSkipped),
      giveBackStarted: u.giveBackStarted,
      skipped: keepSkipped,
      ...(u.resetWaiting ? { resetWaiting: true as const } : {}),
      ...(initialDepth ? { depth: initialDepth } : {}),
    };
    const prevSelectedId = u.selectedId;
    const prevFile = stepStarted && u.source === 'file' && u.ready && this.undoFile
      ? { file: u.file, active: this.undoFile }
      : undefined;

    this.dispatch({ type: 'go', screen: 'undo', flow: 'undo' });

    if (prevFile) {
      this.undoFile = prevFile.active;
      this.undoFiles = prevFile.active.files;
      this.undoBackup = undefined;
      this.lastGoodUndo = { source: 'file', file: prevFile.file, inBrowser: u.inBrowser, undoFile: prevFile.active };
      this.dispatch({ type: 'undo', patch: { ...keptPanel, ready: true, checking: false, checkingId: undefined, firmwareMismatch: undefined, note: undefined } });
      // Still discover browser backups in the background so "Use browser backup" stays available.
      try {
        const candidates = await this.listOriginalCandidates();
        const groups = this.groupBrowserBackups(candidates);
        const first = groups.at(0)?.primary;
        if (first) {
          this.browserGroups = groups;
          this.dispatch({ type: 'undo', patch: { hasBrowserBackups: true, inBrowser: t('undo.file.inBrowser', { id: first.id, count: first.files.length }) } });
        }
      } catch { /* no IndexedDB */ }
      return;
    }

    this.undoFiles = undefined;
    this.undoBackup = undefined;
    this.lastGoodUndo = undefined;
    this.undoFile = undefined;
    this.browserGroups = [];
    this.dispatch({
      type: 'undo',
      patch: {
        ...keptPanel,
        source: undefined, inBrowser: undefined, hasBrowserBackups: undefined, selectedId: undefined,
        selectedDate: undefined, selectedFirmware: undefined, browserBackups: undefined,
        checkingId: undefined, autoPicked: undefined, fallbackNote: undefined, firmwareMismatch: undefined, file: undefined,
        ready: false, checking: true, note: undefined,
      },
    });
    let candidates: BackupMeta[];
    try {
      candidates = await this.listOriginalCandidates();
    } catch (e) {
      if (mine === this.choice) this.undoStats.fail(e, this.undoContext(), 'backupVerify');
      if (mine === this.choice) this.dispatch({ type: 'undo', patch: { checking: false } });
      return;
    }
    const groups = this.groupBrowserBackups(candidates);
    const first = groups.at(0)?.primary;
    if (!first) {
      if (mine === this.choice) this.dispatch({ type: 'undo', patch: { checking: false, hasBrowserBackups: false } });
      return;
    }
    this.browserGroups = groups;
    const firstLabel = t('undo.file.inBrowser', { id: first.id, count: first.files.length });
    if (mine !== this.choice) {
      // A file was picked while we were listing browser backups: keep the way back to the browser's backups.
      this.dispatch({ type: 'undo', patch: { hasBrowserBackups: true, inBrowser: firstLabel } });
      return;
    }
    await this.loadBrowserBackups(groups, mine, stepStarted && !u.autoPicked ? prevSelectedId : undefined);
  }

  private readGroupPart(
    groups: { primary: BackupMeta; members: BackupMeta[] }[],
    mine?: number,
  ): (meta: BackupMeta, part: string) => Promise<Uint8Array | undefined> {
    const groupOf = new Map(groups.map((g) => [g.primary, g]));
    return async (meta, part) => {
      if (!this.d.backups.file) return undefined;
      const members = groupOf.get(meta)?.members ?? [meta];
      for (const member of members) {
        if (mine !== undefined && mine !== this.choice) return undefined;
        try {
          const f = await this.d.backups.file(member, part);
          return f?.data;
        } catch (e) {
          if (e instanceof BackupIntegrityError) continue;
          return undefined;
        }
      }
      return undefined;
    };
  }

  /**
   * Shows the deduplicated list from metadata right away, then reads and checks newest-first ONE AT A TIME,
   * stopping as soon as one backup is usable so at most one backup's bytes ever live in memory.
   */
  private async loadBrowserBackups(
    groups: { primary: BackupMeta; members: BackupMeta[] }[],
    mine: number,
    preferredId?: string,
    prev?: ReturnType<Session['snapshotActiveBackup']>,
  ) {
    const newest = groups.at(0);
    if (!newest) {
      if (mine === this.choice) this.dispatch({ type: 'undo', patch: { ready: false, checking: false, checkingId: undefined } });
      return;
    }
    const first = newest.primary;
    const firstLabel = t('undo.file.inBrowser', { id: first.id, count: first.files.length });

    // Single distinct backup: keep only its bytes; checkRestorable runs here if give-back already started or
    // the group has multiple copies to fall back between, otherwise Continue checks it as before.
    if (groups.length === 1) {
      const group = newest;
      this.dispatch({ type: 'undo', patch: { hasBrowserBackups: true, inBrowser: firstLabel, checking: true, ready: false } });
      const checkNow = Boolean(prev) || group.members.length > 1;
      const res = await this.readGroup(group, mine, checkNow);
      if (res.kind === 'stale' || mine !== this.choice) return;
      if (res.kind === 'ok') {
        const label = t('undo.file.inBrowser', { id: group.primary.id, count: group.primary.files.length });
        this.undoFile = undefined;
        this.undoBackup = { meta: res.meta, files: res.files };
        this.undoFiles = res.fileMap;
        this.lastGoodUndo = {
          source: 'browser',
          selectedId: group.primary.id,
          selectedDate: group.primary.created,
          selectedFirmware: group.primary.firmware,
          inBrowser: label,
        };
        this.dispatch({
          type: 'undo',
          patch: {
            source: 'browser',
            hasBrowserBackups: true,
            inBrowser: label,
            selectedId: group.primary.id,
            selectedDate: group.primary.created,
            selectedFirmware: group.primary.firmware,
            browserBackups: [{ id: group.primary.id, created: group.primary.created, firmware: group.primary.firmware, fileCount: group.primary.files.length }],
            autoPicked: true,
            fallbackNote: undefined,
            ready: true,
            checking: false,
            checkingId: undefined,
            note: undefined,
          },
        });
        return;
      }
      this.failedBrowserBackup(res.error, group);
      if (prev) {
        const title = res.problem === 'damaged'
          ? t('undo.backup.allDamaged.title')
          : res.problem === 'refused'
            ? t('explain.backupRefused.title')
            : t('undo.browserBackup.title');
        await this.restorePreviousBackup(prev, mine, {
          note: { kind: 'err', title, sub: t('undo.browserBackup.keepChosen'), usable: true },
        });
        return;
      }
      const problemOption: UndoBackupOption[] | undefined = res.problem === 'unreadable'
        ? undefined
        : [{ id: group.primary.id, created: group.primary.created, firmware: group.primary.firmware, fileCount: group.primary.files.length, problem: res.problem }];
      const title = res.problem === 'damaged'
        ? t('undo.backup.allDamaged.title')
        : res.problem === 'refused'
          ? t('explain.backupRefused.title')
          : t('undo.browserBackup.title');
      const sub = res.problem === 'damaged'
        ? t('undo.backup.allDamaged.body')
        : res.problem === 'refused'
          ? t('undo.backup.allRefused.body')
          : t('undo.browserBackup.chooseFile');
      this.dispatch({
        type: 'undo',
        patch: {
          ...(problemOption ? { browserBackups: problemOption } : {}),
          ...(this.s.undo.source ? {} : { file: t('undo.browserBackup.file') }),
          hasBrowserBackups: true,
          ready: false,
          checking: false,
          checkingId: undefined,
          note: { kind: 'err', title, sub },
        },
      });
      return;
    }

    // One entry per group: its place in the list (newest first) and its row, which gets the problem once one is found.
    const entries = groups.map((group, at) => {
      const { id, created, firmware, files } = group.primary;
      const row: UndoBackupOption = { id, created, firmware, fileCount: files.length };
      return { group, at, row };
    });
    const rows = () => entries.map((e) => e.row);
    const kept = preferredId ? entries.find((e) => e.row.id === preferredId) : undefined;
    const order = kept ? [kept, ...entries.filter((e) => e !== kept)] : entries;

    let firstFailure: (() => void) | undefined;
    let skippedProblem: 'damaged' | 'unreadable' | 'refused' | undefined;
    const skippedNote = (problem: 'damaged' | 'unreadable' | 'refused') => (
      problem === 'damaged'
        ? t('undo.backup.skippedDamaged')
        : problem === 'unreadable'
          ? t('undo.backup.skippedUnreadable')
          : t('undo.backup.skippedUnusable')
    );
    const selectGroup = (
      group: { primary: BackupMeta; members: BackupMeta[] },
      res: { meta: BackupMeta; files: BackupFile[]; fileMap: Map<string, Uint8Array> },
      fallbackNote: string | undefined,
    ) => {
      const label = t('undo.file.inBrowser', { id: group.primary.id, count: group.primary.files.length });
      this.undoFile = undefined;
      this.undoBackup = { meta: res.meta, files: res.files };
      this.undoFiles = res.fileMap;
      this.lastGoodUndo = {
        source: 'browser',
        selectedId: group.primary.id,
        selectedDate: group.primary.created,
        selectedFirmware: group.primary.firmware,
        inBrowser: label,
      };
      this.dispatch({
        type: 'undo',
        patch: {
          source: 'browser',
          hasBrowserBackups: true,
          inBrowser: label,
          selectedId: group.primary.id,
          selectedDate: group.primary.created,
          selectedFirmware: group.primary.firmware,
          browserBackups: rows(),
          autoPicked: true,
          fallbackNote,
          ready: true,
          checking: false,
          checkingId: undefined,
          note: undefined,
        },
      });
    };
    const readPart = this.readGroupPart(groups, mine);
    const plan = this.d.recipe.backup;

    // Show the list right away from metadata while checking the first candidate.
    this.dispatch({
      type: 'undo',
      patch: {
        hasBrowserBackups: true,
        inBrowser: firstLabel,
        browserBackups: rows(),
        checking: true,
        checkingId: (kept?.group ?? newest).primary.id,
        ready: false,
        note: undefined,
      },
    });

    for (const entry of order) {
      if (mine !== this.choice) return;
      if (entry.row.problem) continue;
      const { group } = entry;
      this.dispatch({ type: 'undo', patch: { checkingId: group.primary.id, browserBackups: rows() } });

      // Before doing a full backup read, let the frame's plan prefer a strictly older same-firmware copy
      // when this candidate shows signs of an unfinished install (reading only small parts).
      if (entry !== kept && plan.preferEarlier && this.d.backups.file) {
        const older = entries
          .filter((e) => e.at > entry.at && !e.row.problem)
          .map((e) => e.group.primary);
        if (older.length > 0) {
          const preferred = await plan.preferEarlier({ candidate: group.primary, older, readPart });
          if (mine !== this.choice) return;
          for (const prefMeta of preferred) {
            const earlier = entries.find((e) => e.at > entry.at && e.row.id === prefMeta.id);
            if (!earlier || earlier.row.problem) continue;
            const pGroup = earlier.group;
            this.dispatch({ type: 'undo', patch: { checkingId: pGroup.primary.id, browserBackups: rows() } });
            const pRes = await this.readGroup(pGroup, mine, true);
            if (pRes.kind === 'stale' || mine !== this.choice) return;
            if (pRes.kind === 'ok') {
              const fallbackNote = skippedProblem ? skippedNote(skippedProblem) : t('undo.backup.skippedIncomplete');
              selectGroup(pGroup, pRes, fallbackNote);
              return;
            }
            earlier.row = { ...earlier.row, problem: pRes.problem };
          }
          if (preferred.length > 0) {
            this.dispatch({ type: 'undo', patch: { checkingId: group.primary.id, browserBackups: rows() } });
          }
        }
      }

      const res = await this.readGroup(group, mine, true);
      if (res.kind === 'stale' || mine !== this.choice) return;
      if (res.kind === 'ok') {
        selectGroup(group, res, skippedProblem ? skippedNote(skippedProblem) : undefined);
        return;
      }
      entry.row = { ...entry.row, problem: res.problem };
      firstFailure ??= () => { this.failedBrowserBackup(res.error, group); };
      if (!skippedProblem) skippedProblem = res.problem;
    }

    if (mine !== this.choice) return;
    firstFailure?.(); // no usable fallback
    const options = rows();
    const anyUnreadable = options.some((o) => o.problem === 'unreadable');
    const allRefused = options.every((o) => o.problem === 'refused');
    const title = anyUnreadable ? t('undo.browserBackup.title') : t('undo.backup.allDamaged.title');
    const sub = anyUnreadable
      ? t('undo.browserBackup.chooseFile')
      : allRefused
        ? t('undo.backup.allRefused.body')
        : t('undo.backup.allDamaged.body');
    if (prev) {
      await this.restorePreviousBackup(prev, mine, {
        browserBackups: options,
        note: { kind: 'err', title, sub: t('undo.browserBackup.keepChosen'), usable: true },
      });
      return;
    }
    this.dispatch({
      type: 'undo',
      patch: {
        browserBackups: options,
        hasBrowserBackups: true,
        ready: false,
        checking: false,
        checkingId: undefined,
        note: { kind: 'err', title, sub },
        ...(this.s.undo.source ? {} : { file: t('undo.browserBackup.file') }),
      },
    });
  }

  /**
   * Lazily reads and checks the picked browser backup (keeping at most one backup in memory).
   * If it turns out damaged, unreadable, or refused, marks that row and keeps the previously selected backup.
   */
  async undoSelectBrowser(id: string, opts?: { keepMismatch?: boolean }): Promise<void> {
    if (this.givingBack) return;
    const group = this.browserGroups.find((g) => g.primary.id === id);
    if (!group) return;
    const curOptions: UndoBackupOption[] = this.s.undo.browserBackups ?? this.browserGroups.map((g) => ({
      id: g.primary.id, created: g.primary.created, firmware: g.primary.firmware, fileCount: g.primary.files.length,
    }));
    const targetOpt = curOptions.find((o) => o.id === id);
    // Permanently damaged or refused rows can't be picked; unreadable rows stay clickable to retry.
    if (targetOpt?.problem === 'damaged' || targetOpt?.problem === 'refused') return;
    if (this.s.undo.checkingId === id) return;
    this.undoStats.begin(this.d.frame.id, 'backup', this.simulated);
    if (this.s.undo.source === 'browser' && this.s.undo.selectedId === id && this.s.undo.ready && this.undoFiles) return;

    const prev = this.snapshotActiveBackup() ?? this.lastGoodUndo;
    const mine = ++this.choice;
    this.confirmedUndo = undefined;
    // Drop the previous browser backup's bytes before reading the new one so peak memory stays <= 1 backup.
    this.bootOverride = undefined;
    this.undoBackup = undefined;
    this.undoFile = undefined;
    this.undoFiles = undefined;
    this.dispatch({
      type: 'undo',
      patch: {
        ready: false,
        checkingId: id,
        autoPicked: false,
        ...(opts?.keepMismatch ? {} : { firmwareMismatch: undefined, note: undefined }),
      },
    });

    const res = await this.readGroup(group, mine, true);
    if (res.kind === 'stale' || mine !== this.choice) return;

    if (res.kind === 'ok') {
      const nextOptions = curOptions.map((o) => (o.id === id ? { ...o, problem: undefined } : o));
      const label = t('undo.file.inBrowser', { id: group.primary.id, count: group.primary.files.length });
      this.undoFile = undefined;
      this.undoBackup = { meta: res.meta, files: res.files };
      this.undoFiles = res.fileMap;
      this.lastGoodUndo = {
        source: 'browser',
        selectedId: group.primary.id,
        selectedDate: group.primary.created,
        selectedFirmware: group.primary.firmware,
        inBrowser: label,
      };
      this.dispatch({
        type: 'undo',
        patch: {
          source: 'browser',
          inBrowser: label,
          selectedId: group.primary.id,
          selectedDate: group.primary.created,
          selectedFirmware: group.primary.firmware,
          browserBackups: nextOptions,
          autoPicked: false,
          fallbackNote: undefined,
          ready: true,
          checking: false,
          checkingId: undefined,
          note: undefined,
        },
      });
      return;
    }

    this.failedBrowserBackup(res.error, group);
    const nextOptions = curOptions.map((o) => (o.id === id ? { ...o, problem: res.problem } : o));
    const reasonText = backupReason(res.reason);
    const sub = res.problem === 'damaged'
      ? t('undo.backup.pickDamagedKept')
      : res.problem === 'unreadable'
        ? t('undo.backup.pickUnreadableKept')
        : t('undo.backup.pickRefusedKept', { reason: reasonText }, ['reason']);
    const title = res.problem === 'damaged'
      ? t('undo.backup.keptPrevious.title')
      : res.problem === 'unreadable'
        ? t('undo.browserBackup.title')
        : t('explain.backupRefused.title');
    if (prev) {
      await this.restorePreviousBackup(prev, mine, {
        browserBackups: nextOptions,
        note: { kind: 'err', title, sub, usable: true },
      });
      return;
    }
    this.dispatch({
      type: 'undo',
      patch: {
        browserBackups: nextOptions,
        ready: false,
        checking: false,
        checkingId: undefined,
        note: {
          kind: 'err',
          title,
          sub: res.problem === 'unreadable' ? t('undo.browserBackup.chooseFile') : t('undo.backup.allDamaged.body'),
        },
      },
    });
  }

  /** "Download backup" on Undo: the browser's backup as the same zip Done offers. */
  downloadUndoBackup(): void {
    const b = this.undoBackup;
    if (!b) return;
    (this.d.download ?? saveBlob)(`${b.meta.id}.zip`, backupZip(b.meta, b.files));
  }

  /** Only the latest backup choice may land: an earlier file's check that ends later is dropped. */
  private choice = 0;
  private givingBack = false;

  async undoFromFile(f: File): Promise<void> {
    if (this.givingBack) return;
    this.undoStats.begin(this.d.frame.id, 'backup', this.simulated);
    const stepStarted = this.panelStepStarted();
    const prev = stepStarted ? (this.snapshotActiveBackup() ?? this.lastGoodUndo) : undefined;
    const mine = ++this.choice;
    this.confirmedUndo = undefined;
    this.bootOverride = undefined;
    this.undoFiles = undefined;
    this.undoBackup = undefined;
    this.undoFile = undefined;
    this.dispatch({
      type: 'undo',
      patch: {
        source: 'file',
        ready: false,
        checking: true,
        checkingId: undefined,
        autoPicked: false,
        fallbackNote: undefined,
        firmwareMismatch: undefined,
        note: undefined,
        file: t('undo.file.checking', { name: f.name }),
      },
    });
    try {
      const plan = this.d.recipe.backup;
      const b = await (plan.readUndoBackup ? plan.readUndoBackup(f, BACKUP_PREFIXES) : readBackupZip(f, plan.idPrefix, BACKUP_PREFIXES));
      if (plan.readUndoBackup || stepStarted) await checkRestorable(plan, b.files);
      if (mine !== this.choice) return;
      const verified = t('undo.file.verified', { id: b.id, count: b.files.size });
      const activeFile = { id: b.id, firmware: b.firmware, files: b.files };
      this.undoBackup = undefined;
      this.undoFile = activeFile;
      this.undoFiles = b.files;
      this.lastGoodUndo = { source: 'file', file: verified, inBrowser: this.s.undo.inBrowser, undoFile: activeFile };
      this.dispatch({
        type: 'undo',
        patch: {
          source: 'file',
          selectedId: undefined,
          selectedDate: undefined,
          selectedFirmware: undefined,
          ready: true,
          checking: false,
          checkingId: undefined,
          autoPicked: false,
          file: verified,
          note: undefined,
        },
      });
    } catch (e) {
      if (mine !== this.choice) return;
      this.undoStats.fail(e, { ...this.undoContext(), backupNames: [f.name, this.s.undo.selectedId] }, 'backupVerify');
      const msg = (e as Error).message;
      if (prev) {
        const reason = backupReason(msg);
        await this.restorePreviousBackup(prev, mine, {
          note: {
            kind: 'err',
            title: e instanceof BackupRefused ? t('explain.backupRefused.title') : t('undo.backup.badFile'),
            sub: t('undo.backup.pickRefusedKept', { reason }, ['reason']),
            usable: true,
          },
        });
        return;
      }
      this.dispatch({ type: 'undo', patch: { ready: false, checking: false, checkingId: undefined, file: backupError(msg) } });
    }
  }

  async undoFromBrowser(): Promise<void> {
    if (this.givingBack) return;
    this.undoStats.begin(this.d.frame.id, 'backup', this.simulated);
    const prev = this.snapshotActiveBackup() ?? this.lastGoodUndo;
    const mine = ++this.choice;
    this.confirmedUndo = undefined;
    this.bootOverride = undefined;
    // Immediately mark not-ready until the browser read finishes so Continue can never race a pending read.
    this.undoFiles = undefined;
    this.undoBackup = undefined;
    this.undoFile = undefined;
    this.dispatch({ type: 'undo', patch: { ready: false, checking: true, checkingId: undefined, note: undefined } });
    let candidates: BackupMeta[];
    try {
      candidates = await this.listOriginalCandidates();
    } catch (e) {
      if (mine !== this.choice) return;
      this.undoStats.fail(e, this.undoContext(), 'backupVerify');
      if (prev) {
        await this.restorePreviousBackup(prev, mine, {
          note: { kind: 'err', title: t('undo.browserBackup.title'), sub: t('undo.browserBackup.keepChosen'), usable: true },
        });
      } else {
        this.dispatch({ type: 'undo', patch: { checking: false, ready: false } });
      }
      return;
    }
    if (mine !== this.choice) return;
    if (!candidates.length) {
      if (prev) {
        await this.restorePreviousBackup(prev, mine, { hasBrowserBackups: false });
      } else {
        this.dispatch({ type: 'undo', patch: { checking: false, ready: false, hasBrowserBackups: false } });
      }
      return;
    }
    const groups = this.groupBrowserBackups(candidates);
    this.browserGroups = groups;
    await this.loadBrowserBackups(groups, mine, undefined, prev);
  }

  /**
   * Refused backup, or a broken plan in the frame's recipe: either way a backup or recipe problem, not USB, and
   * nothing on the panel has changed. Undoing by hand is the way on. Returns false when it refused.
   */
  private async checkUndoBackup(files: ReadonlyMap<string, Uint8Array>): Promise<boolean> {
    try {
      await checkRestorable(this.d.recipe.backup, files);
      return true;
    } catch (e) {
      this.undoStats.fail(e, this.undoContext(), 'backupVerify');
      const msg = String((e as Error)?.message ?? e);
      this.dispatch({ type: 'undo', patch: { note: {
        kind: 'err',
        title: e instanceof BackupRefused ? t('explain.backupRefused.title') : t('undo.check.title'),
        sub: t('undo.check.body', { reason: backupReason(msg) }, ['reason']),
        link: { href: this.d.frame.help.undo, text: t('undo.check.guide') },
      } } });
      return false;
    }
  }

  /**
   * Continue on Undo: from Backup, check the backup and move to Remove Glassworks (or straight to Recovery if that step
   * is already behind us for this depth). From Remove Glassworks, move to Recovery if done/skipped, else run give-back.
   */
  undoContinue(): Promise<void> {
    const u = this.s.undo;
    if (this.s.screen === 'undo') {
      if (!u.ready || u.checking || u.checkingId || !this.undoFiles) return Promise.resolve();
      return this.advanceFromBackup();
    }
    const confirmed = this.confirmedUndo ?? this.activeUndoConfirmed();
    if (!confirmed) return Promise.resolve();
    if (undoGivenBack(u, this.d.frame)) {
      ++this.choice;
      this.confirmedUndo ??= confirmed;
      this.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
      return Promise.resolve();
    }
    return this.undoRemove();
  }

  private async advanceFromBackup(): Promise<void> {
    const u = this.s.undo;
    const confirmed = this.activeUndoConfirmed();
    if (!confirmed || !u.ready || u.checking || u.checkingId) return;
    // Invalidate any pending background read when leaving Backup.
    const mine = ++this.choice;
    if (!(await this.checkUndoBackup(confirmed.files)) || mine !== this.choice) return;
    this.confirmedUndo = confirmed;
    const interruptedHint = !this.s.undo.appsBack && !this.s.undo.resetWaiting && Boolean(this.loadInterruptedRecord());
    this.dispatch({ type: 'undo', patch: { note: undefined, interruptedHint } });
    if (this.openLink) {
      await this.continueOnOpenLink();
      return;
    }
    this.dispatch({ type: 'go', screen: undoGivenBack(this.s.undo, this.d.frame) || !this.undoRemovesFirst ? 'connect' : 'undo-remove', flow: 'undo' });
  }

  /**
   * Remove Glassworks over adb (the Remove screen's action): the browser's device picker MUST open synchronously inside
   * the click handler, before any await.
   */
  undoRemove(opts?: { ignoreFirmwareMismatch?: boolean }): Promise<void> {
    const u = this.s.undo;
    if (u.resetWaiting || u.checking || u.checkingId) return Promise.resolve();
    const confirmed = this.confirmedUndo ?? this.activeUndoConfirmed();
    if (!confirmed) return Promise.resolve();
    const key = this.key;
    if (!key) {
      this.dispatch({ type: 'undo', patch: { note: { kind: 'err', title: t('undo.notReady.title'), sub: t('undo.notReady.body') } } });
      return Promise.resolve();
    }
    // Let go of the set-up's adb connection first (a give-back right after the install, in the same tab): the browser
    // would hand the new connect the interface this page still holds, and the old connection would read the new one's
    // handshake. Its release is quick; the person is still choosing in the list meanwhile.
    this.dropPanel();
    // the list waits on the person; after it, a handshake that doesn't end is a connect error, not a spinner forever
    this.undoStats.begin(this.d.frame.id, 'remove', this.simulated);
    this.observeUndo(false);
    const picked = this.d.devices.requestAdb(key, { authMs: UNDO_AUTH_MS });
    // Leaving/committing invalidates any pending backup read and locks in the confirmed files.
    ++this.choice;
    this.confirmedUndo ??= confirmed;
    if (this.s.undo.resumingInterrupted) this.dispatch({ type: 'undo', patch: { resumingInterrupted: false } });
    this.givingBack = true;
    return this.giveBack(picked, confirmed.files, undoDepth(u, this.d.frame), Boolean(opts?.ignoreFirmwareMismatch))
      .finally(() => { this.givingBack = false; });
  }

  /** Skip removing Glassworks over USB (e.g. panel won't start Android) and go straight to recovery. */
  async undoSkipRemove(): Promise<void> {
    if (this.s.undo.checking || this.s.undo.checkingId) return;
    const confirmed = this.confirmedUndo ?? this.activeUndoConfirmed();
    if (!confirmed || !undoCanSkipRemove(this.s.undo, this.d.frame)) return;
    const mine = ++this.choice;
    if (!(await this.checkUndoBackup(confirmed.files)) || mine !== this.choice) return;
    this.confirmedUndo ??= confirmed;
    this.dispatch({ type: 'undo', patch: { tried: true, skipped: true, resumingInterrupted: false, note: undefined, radioHold: undefined } });
    this.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
  }

  /** After a reload, lead straight to Recovery when a saved interrupted-restore record exists (Loader's check still decides). */
  async undoContinueInterrupted(): Promise<void> {
    if (this.s.undo.checking || this.s.undo.checkingId) return;
    const confirmed = this.confirmedUndo ?? this.activeUndoConfirmed();
    if (!confirmed || !this.s.undo.interruptedHint || undoRadioHeld(this.s.undo)) return;
    const mine = ++this.choice;
    if (!(await this.checkUndoBackup(confirmed.files)) || mine !== this.choice) return;
    this.confirmedUndo ??= confirmed;
    this.dispatch({ type: 'undo', patch: { resumingInterrupted: true, note: undefined } });
    this.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
  }

  /** Keep settings, when Glassworks stayed active: switch to factory reset (on frames that wipe) and move straight to recovery mode. */
  async undoSwitchToFactory(): Promise<void> {
    if (this.s.undo.checking || this.s.undo.checkingId) return;
    const confirmed = this.confirmedUndo ?? this.activeUndoConfirmed();
    if (!confirmed || !undoCanFactoryReset(this.d.frame) || undoRadioHeld(this.s.undo)) return;
    const mine = ++this.choice;
    if (!(await this.checkUndoBackup(confirmed.files)) || mine !== this.choice) return;
    this.confirmedUndo ??= confirmed;
    this.dispatch({ type: 'undo', patch: { depth: 'factory', tried: true, skipped: false, note: undefined } });
    this.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
  }

  /** Back from Recovery to Remove Glassworks (only when Remove was skipped rather than completed). */
  undoBackToRemove(): void {
    if (this.s.undo.resetWaiting) return;
    this.dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
  }

  /**
   * Whether the confirmed backup is from the software the panel runs, as far as Android can say while Glassworks is still
   * on it: the version saved with the backup, then the kernel its `boot` holds (only where the recipe has `kernelLine`).
   * False when it stopped with a question or another backup to take, and nothing changed. A kernel that can't be compared
   * is only asked about when the backup has no version either. Recovery mode compares again before the first write.
   */
  private async backupFitsPanel(panel: PanelShell, files: ReadonlyMap<string, Uint8Array>): Promise<boolean> {
    const plan = this.d.recipe.backup;
    const { kernelLine } = plan;
    const boot = plan.restoreBoot ?? 'boot';
    const backupFw = this.confirmedUndo?.firmware;
    if (!backupFw && !kernelLine) return true;
    // Read all firmwareProps + fallback; stop only when NONE of the panel's properties match backupFw.
    const versions = await readAllFirmwareVersions(panel, this.d.frame.firmwareProps, { perPropMs: 2_000 });
    const panelFw = versions.at(0);
    const otherVersion = Boolean(backupFw && panelFw && !versions.includes(backupFw));
    const running = kernelLine && await readKernelLine(panel);
    const saved = running && lineIn(kernelLine, files.get(boot));
    const otherKernel = Boolean(running && saved && !sameKernelLine(running, saved));
    if (!otherVersion && !otherKernel) {
      if (!kernelLine || backupFw || saved) return true;
      this.dispatch({ type: 'undo', patch: {
        firmwareMismatch: { unknown: true },
        note: { kind: 'err', title: t('explain.bootUnreadable.title'), sub: t('undo.fwMismatch.unknownBody') },
      } });
      return false;
    }
    // Only the title: neither kernel goes into the report.
    this.undoStats.fail(t('undo.fwMismatch.title'), { ...this.undoContext(), firmware: panelFw }, 'backupVerify');
    const matching = await this.savedBackupFor(versions, running && kernelLine ? (bytes) => {
      const line = lineIn(kernelLine, bytes);
      return line && sameKernelLine(line, running);
    } : undefined, boot);
    let sub: string;
    if (otherVersion && backupFw && panelFw) {
      const args = { backup: backupFw, panel: panelFw };
      sub = matching ? t('undo.fwMismatch.matchBody', args) : t('undo.fwMismatch.body', args);
    } else sub = matching ? t('undo.fwMismatch.kernelMatchBody', { date: matching.id }) : t('undo.fwMismatch.kernelBody');
    this.dispatch({ type: 'undo', patch: {
      firmwareMismatch: {
        ...(otherVersion ? { panel: panelFw, backup: backupFw } : { kernel: true }), ...(matching ? { matchingId: matching.id } : {}),
      },
      note: { kind: 'err', title: t('undo.fwMismatch.title'), sub, ...(matching && !otherVersion ? { fits: matching.id } : {}) },
    } });
    return false;
  }

  /**
   * The newest saved backup that fits the panel: its version is one of `versions`, and, with `sameKernel`, its boot image
   * (read one at a time) doesn't hold another kernel. Without a saved version, the kernel has to be the same.
   */
  private async savedBackupFor(versions: readonly string[], sameKernel: ((boot: Uint8Array | undefined) => boolean | undefined) | undefined, boot: string): Promise<BackupMeta | undefined> {
    const plan = this.d.recipe.backup;
    const badIds = new Set((this.s.undo.browserBackups ?? []).filter((o) => o.problem === 'damaged' || o.problem === 'refused').map((o) => o.id));
    const readPart = this.readGroupPart(this.browserGroups);
    for (const [at, { primary }] of this.browserGroups.entries()) {
      if (badIds.has(primary.id)) continue;
      const fw = primary.firmware;
      if (fw ? !versions.includes(fw) : !sameKernel) continue;
      if (sameKernel) {
        const same = sameKernel(await readPart(primary, boot));
        if (fw ? same === false : !same) continue;
      }
      const older = this.browserGroups.slice(at + 1).filter((g) => !badIds.has(g.primary.id)).map((g) => g.primary);
      if (!plan.preferEarlier || !this.d.backups.file || !older.length) return primary;
      return (await plan.preferEarlier({ candidate: primary, older, readPart })).at(0) ?? primary;
    }
    return undefined;
  }

  /**
   * Remembers what a radio stop says about the next minutes (RADIO_HOLD_MS), and forgets it once the agent is known not to
   * write. Being told to wait again doesn't start the time again: an error that repeats would never let anyone on.
   */
  private holdRadio(e: RadioStop, depth: UndoDepth): void {
    const fresh = Date.now() + RADIO_HOLD_MS;
    const { radioHold } = this.s.undo;
    const hold = e.advice === 'wait' ? { until: radioHold && undoRadioHeld(this.s.undo) ? radioHold.until : fresh, wait: true }
      : e.advice === 'booting' || (e.advice === 'restart' && depth !== 'factory') ? { until: fresh, wait: false } : undefined;
    this.dispatch({ type: 'undo', patch: { radioHold: hold } });
  }

  /**
   * Giving the panel back to its own apps removes or disables Glassworks, so it only happens for a
   * backup undo can restore (kiln-core's checkRestorable, the check the restore itself runs). A backup
   * that can't be restored stops here, with nothing on the panel changed, at either depth.
   */
  private async giveBack(picked: Promise<PanelShell>, files: ReadonlyMap<string, Uint8Array>, depth: UndoDepth, ignoreFirmwareMismatch = false) {
    const { giveBack: words } = this.d.frame.undo;
    const wipes = depth === 'factory' && !!this.d.frame.wayBack?.wipe;
    const busy = (sub: string) => this.dispatch({ type: 'undo', patch: { note: { kind: 'busy', title: words.giving, sub } } });
    busy(t('undo.giveBack.select', { pick: this.d.frame.asks.connect.pick }));
    let panel: PanelShell | undefined;
    let started = false;
    try {
      panel = await picked;
      this.undoConnection = panel;
      if (!(await this.checkUndoBackup(files))) return;
      if (!ignoreFirmwareMismatch && !(await this.backupFitsPanel(panel, files))) return;
      this.dispatch({ type: 'undo', patch: { firmwareMismatch: undefined } });
      this.dispatch({ type: 'changed', by: 'apps' }); // before it starts: a give-back that stops partway has changed the panel too
      started = true;
      this.dispatch({ type: 'undo', patch: { giveBackStarted: true, controllerRestored: undefined } });
      const r = await this.d.frame.giveBack(panel, (s, d, completed) => {
        // either way no agent writes any more
        if (completed) this.dispatch({ type: 'undo', patch: { controllerRestored: completed === 'controller-restored', radioHold: undefined } });
        busy(s || d || '');
      });
      if (this.s.undo.radioHold) this.dispatch({ type: 'undo', patch: { radioHold: undefined } }); // every give-back does the radio first
      const note = removalNote(r, this.d.frame);
      if (r.app === 'running') {
        this.undoStats.fail(r.note, this.undoContext());
        // Still on: the give-back started on this panel, but isn't done. "factory" can go on.
        if (depth === 'factory') {
          const sub = wipes ? t('undo.stillOn.wipes', { note: r.note }) : r.note;
          this.dispatch({ type: 'undo', patch: { tried: true, skipped: false, note: { kind: wipes ? 'ok' : 'err', title: words.stillOn, sub } } });
          return;
        }
        const sub = r.launcher ? note.sub : undoCanFactoryReset(this.d.frame)
          ? t('undo.stillOn.tryOrFactory', { note: r.note }) : t('undo.stillOn.tryAgain', { note: r.note });
        this.dispatch({ type: 'undo', patch: { tried: true, skipped: false, note: { ...note, sub } } });
        return;
      }
      this.undoPanelHash = undefined;
      this.dispatch({ type: 'undo', patch: { appsBack: true, appOutcome: r.app, inRecovery: !!r.inRecovery, bootWriteStarted: false, tried: true, giveBackStarted: true, skipped: false, removal: r.launcher ? note : undefined, left: r.left, note } });
      this.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
    } catch (e) {
      this.undoStats.fail(e, this.undoContext());
      if (e instanceof LauncherError && this.d.frame.undoLauncher) {
        const note = removalNote({ app: e.app, launcher: 'unconfirmed', note: e.message }, this.d.frame);
        this.dispatch({ type: 'undo', patch: { note: { ...note, sub: t('undo.result.retry', { status: note.sub }, ['status']) } } });
        return;
      }
      if (e instanceof RadioStop) this.holdRadio(e, depth);
      // While the radio may be written, neither depth goes on: recovery mode starts with the panel unplugged.
      if (e instanceof RadioStop && (depth !== 'factory' || e.mayWrite)) {
        this.dispatch({ type: 'undo', patch: { ...(e.mayWrite ? { tried: false, skipped: false } : e.advice === 'noImage' ? { tried: true } : {}), note: radioNote(e.advice) } });
        return;
      }
      // Nor does a panel that just didn't answer, or wasn't in the list: that says nothing new about its radio.
      const hold = this.s.undo.radioHold;
      if (hold && undoRadioHeld(this.s.undo) && !(e instanceof Refused)) {
        this.dispatch({ type: 'undo', patch: { tried: false, skipped: false, radioHold: { ...hold, wait: true }, note: radioNote('wait') } });
        return;
      }
      // the reason is ours when nothing was picked, else the engine's (which stays English)
      const msg = notPicked(e) ? t('undo.noPanelPicked') : e instanceof RadioStop ? e.detail : (e as Error).message;
      const sent = /[.!?]$/.test(msg.trim()) ? msg.trim() : `${msg.trim()}.`;
      if (depth === 'factory') {
        // the restore needs no Android: allow going on without the clean-up, for a backup it can restore
        if (!started && !(await this.checkUndoBackup(files))) return;
        const sub = wipes ? t('undo.unreachable.wipes', { reason: sent, app: this.d.frame.app }, ['reason']) : t('undo.unreachable.keep', { reason: sent }, ['reason']);
        this.dispatch({ type: 'undo', patch: { tried: true, skipped: false, note: { kind: 'ok', title: t('undo.unreachable.title'), sub } } });
        return;
      }
      const sub = started || this.s.undo.interruptedHint
        ? t('undo.connectFailed.started', { reason: sent }, ['reason'])
        : t('undo.connectFailed.body', { reason: sent }, ['reason']);
      this.dispatch({ type: 'undo', patch: { note: { kind: 'err', title: t('undo.connectFailed.title'), sub } } });
    } finally {
      // each give-back picks the panel again: let go of this one's USB first
      await (panel as { close?: () => Promise<void> } | undefined)?.close?.().catch(() => {});
    }
  }
}

/** What to do about a radio that isn't back on its original firmware. */
function radioNote(advice: RadioStop['advice']): NonNullable<WizardState['undo']['note']> {
  switch (advice) {
    case 'restart': return { kind: 'err', title: t('undo.radioRestart.title'), sub: t('undo.radioRestart.body') };
    case 'booting': return { kind: 'err', title: t('undo.radioBooting.title'), sub: t('undo.radioBooting.body') };
    case 'reinstall': return { kind: 'err', title: t('undo.radioReinstall.title'), sub: t('undo.radioReinstall.body') };
    case 'noImage': return { kind: 'err', title: t('undo.radioNoImage.title'), sub: t('undo.radioNoImage.body') };
    case 'flash': return { kind: 'err', title: t('undo.radioFlash.title'), sub: t('undo.radioFlash.body') };
    case 'wait': return { kind: 'err', title: t('undo.radioWait.title'), sub: t('undo.radioWait.body') };
  }
}

/** The kernel line of a saved boot image, or undefined when it has none that can be read. */
function lineIn(read: (boot: Uint8Array) => KernelLine | undefined, boot: Uint8Array | undefined): KernelLine | undefined {
  try { return boot && read(boot); } catch { return undefined; }
}

function saveBlob(name: string, blob: Blob) {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 60_000);
}
