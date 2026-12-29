// One install or undo, from the first click to Done: kiln-core's InstallFlow with a frame's recipe (FEL, fastboot, the
// app over adb), then the standard flow every frame runs after its install (standard/session.ts), which this extends.
// All hardware work is here; screens only read the store and call these methods. Port of kiln/src/app/ui.ts without
// the DOM.
import type { AdbKey, PanelShell } from '@glassworks/adb';
import {
  BackupIntegrityError, BackupRefused, InstallFlow, backupContentKey, backupZip, checkRestorable,
  compareBackupsNewestFirst, namedBackupZip, readBackupZip, readFirmwareVersion, restoreFromBackup,
  type BackupFile, type BackupMeta, type BackupStore, type Devices, type InstallerLink, type LoaderDevice, type Recipe,
} from '@glassworks/kiln-core';
import type { AppPhase, AppResult, AppSettings, KilnFrame, UndoDepth } from '@glassworks/kiln-core';
import { kilnText as t } from '../i18n/kiln';
import { standardOf } from '../standard/frame';
import { StandardSession } from '../standard/session';
import { firstStart, initial, undoCanFactoryReset, undoCanSkipRemove, undoDepth, undoGivenBack, type Flow, type UndoBackupOption, type WizardState } from './state';

export { Store } from '../standard/session';

export interface SessionDeps {
  recipe: Recipe<string, unknown, AppResult, LoaderDevice>;
  frame: KilnFrame;
  devices: Devices;
  /** The Connect click's device: FEL, or the frame's own loader (FrameCode `usb`). Must call navigator.usb.requestDevice() before its first await. */
  requestFel(): Promise<LoaderDevice>;
  asset(name: string, onProgress?: (done: number, total: number) => void): Promise<Uint8Array>;
  hasAsset(name: string): Promise<boolean>;
  /** The app from its release, fetched during the backup and checked before the first write (kiln-core FlowDeps). */
  fetchAhead?: () => Promise<unknown>;
  backups: {
    save: BackupStore['save'];
    original: BackupStore['original'];
    files: BackupStore['files'];
    list?: BackupStore['list'];
    originals?: BackupStore['originals'];
    setFirmware?: BackupStore['setFirmware'];
  };
  loadKey(): Promise<AdbKey>;
  sleep?: (ms: number) => Promise<void>;
  /** Opens a tab; must run inside the click (popup blockers). */
  openTab?: (url: string) => Window | null;
  confirm?: (text: string) => boolean;
  download?: (name: string, blob: Blob) => void;
  /** The simulated panel needs no wait for the app's socket. */
  simulated?: boolean;
}


const notPicked = (e: unknown) => e instanceof DOMException && e.name === 'NotFoundError';

/** How long Undo's connect waits for the panel to let this browser's key in, once a device is picked. */
export const UNDO_AUTH_MS = 20_000;

export class Session extends StandardSession {
  private flow?: InstallFlow<string, unknown, AppResult, LoaderDevice>;
  private loader?: LoaderDevice;
  private result?: { meta: BackupMeta; files: BackupFile[] };
  private undoFiles?: Map<string, Uint8Array>;
  /** The backup in this browser, when Undo uses it: Undo offers it as a download. */
  private undoBackup?: { meta: BackupMeta; files: BackupFile[] };
  /** Loaded valid browser backups keyed by id, for instant switching in Undo without re-reading IndexedDB. */
  private undoBrowserMap = new Map<string, { meta: BackupMeta; files: BackupFile[] }>();

  constructor(private readonly d: SessionDeps, state: WizardState = initial()) {
    super({ standard: standardOf(d.frame), devices: d.devices, loadKey: d.loadKey, sleep: d.sleep, openTab: d.openTab, simulated: d.simulated }, state);
  }

  private getFlow(key: AdbKey) {
    this.flow ??= new InstallFlow<string, unknown, AppResult, LoaderDevice>(this.d.recipe, {
      asset: (n, p) => this.d.asset(n, p),
      hasAsset: (n) => this.d.hasAsset(n),
      fetchAhead: this.d.fetchAhead,
      backups: {
        // safe in this browser from here on: the tab's record, so any later Done offers it
        save: async (meta, files) => {
          await this.d.backups.save(meta, files);
          if (meta.checkpoint) return;
          const { serial: _, ...backup } = meta;
          this.rawDump = undefined;
          this.savedThisRun = backup;
          this.dispatch({ type: 'backup', backup });
        },
        files: (meta) => this.d.backups.files(meta),
        original: () => this.d.backups.original(),
      },
      onUnparsedBackup: (id, files) => {
        if (!this.closed) this.rawDump = { id, files };
      },
      key,
      devices: this.d.devices,
      sleep: this.d.sleep,
    }, this.ui);
    return this.flow;
  }

  // ---- connect, install, restore --------------------------------------------------------------

  /** The Connect button. The browser's picker opens first, inside the click. */
  connectFel(): Promise<void> {
    // Even a cancelled picker belongs to a new attempt.
    this.rawDump = undefined;
    const picked = this.d.requestFel();
    return this.afterFel(picked);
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
    super.close();
    this.rawDump = undefined;
    const loader = this.loader;
    this.loader = undefined;
    void loader?.close?.().catch(() => {});
  }

  private async afterFel(picked: Promise<LoaderDevice>) {
    const flowKind: Flow = this.s.flow;
    let fel: LoaderDevice;
    try {
      fel = await picked;
    } catch (e) {
      this.fail(flowKind === 'undo' ? 2 : 1, e);
      return;
    }
    if (this.closed) {
      await fel.close?.().catch(() => {});
      return;
    }
    this.loader = fel;
    this.began = true;
    this.savedThisRun = undefined;
    this.dispatch({ type: 'start', flow: flowKind, now: Date.now() });
    try {
      const flow = this.getFlow(await this.keyReady);
      await flow.bootFromFel(fel, { forUndo: flowKind === 'undo' });
      if (this.loader === fel) this.loader = undefined;
      const fb = await flow.connectFastboot();
      if (flowKind === 'undo') return await this.restore(fb);
      this.result = await flow.install(fb);
      void this.waitForPanel();
    } catch (e) {
      if (this.loader === fel) this.loader = undefined;
      await fel.close?.().catch(() => {});
      this.fail(flowKind === 'undo' ? 3 : 2, e);
    }
  }

  private async waitForPanel() {
    this.setupPhase(firstStart(this.d.frame));
    try {
      this.panel = await this.flow!.connectAdb();
      if (this.result && !this.result.meta.checkpoint) {
        await this.recordFirmware(this.panel, this.result.meta);
      }
      this.setupPhase({ phase: 'settings', update: false });
    } catch (e) {
      this.fail(3, e, true);
    }
  }

  /**
   * Reads the maker's firmware version over adb and attaches it to the backup record just saved.
   * Best effort: a failure here never fails the install or alters backup image bytes.
   */
  private async recordFirmware(panel: PanelShell, meta: BackupMeta): Promise<void> {
    if (!this.d.backups.setFirmware) return;
    try {
      const fw = await readFirmwareVersion(panel, this.d.frame.firmwareProps, AbortSignal.timeout(5_000));
      if (!fw || this.closed) return;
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
      /* never fail the install if firmware version cannot be read or saved */
    }
  }

  private async restore(fb: InstallerLink) {
    const files = this.undoFiles!;
    const depth = undoDepth(this.s.undo, this.d.frame);
    // factory: the device's own factory reset at its next start, when the frame says where to ask for it
    const wipe = depth === 'factory' ? this.d.frame.wayBack?.wipe?.part : undefined;
    const parts = this.d.recipe.backup.restore.filter((p) => files.has(p));
    const total = parts.reduce((n, p) => n + files.get(p)!.length, 0);
    const before = (part: string) => parts.slice(0, parts.indexOf(part)).reduce((n, p) => n + files.get(p)!.length, 0);
    await restoreFromBackup(this.d.recipe.backup, fb, files, (l) => this.ui.note(l), (part, phase, done, size) => {
      const at = before(part);
      const write = (at + (phase === 'write' ? done : size)) / total;
      const verify = (at + (phase === 'verify' ? done : 0)) / total;
      this.ui.progress({
        overall: 0.05 + 0.93 * (write + verify) / 2, phase: phase === 'write' ? 'flash' : 'verify',
        phasePct: phase === 'write' ? write : verify, title: t('undo.restoring.title'),
        sub: phase === 'write' ? t('undo.restoring.writing', { part }) : t('undo.restoring.verifying', { part }), bars: { flash: write, verify },
      });
    }, this.d.recipe.restoreLoader, wipe);
    this.ui.progress({ overall: 0.98, phase: 'verify', phasePct: 1, title: t('wizard.log.restarting'), sub: '' });
    this.result = undefined;
    const doneKind = this.s.undo.skipped && !this.s.undo.appsBack ? 'factory' : depth;
    this.dispatch({
      type: 'done', done: {
        title: t('undo.restored.title'),
        body: this.d.frame.undo[doneKind].restored,
      },
    });
  }

  // ---- the app on the panel: this frame's App step installs it ------------------------------------

  /** #/resume, #/wifi, #/home-assistant, #/radio (the standard flow's), and #/undo, #/install. */
  override async route(r: string): Promise<void> {
    this.rawDump = undefined;
    switch (r) {
      case 'install': this.dispatch({ type: 'go', screen: 'connect', flow: 'install' }); return;
      case 'undo': return this.openUndo();
      default: return super.route(r);
    }
  }

  /** Undo with the backup, from Done or an error. */
  override get canUndo(): boolean { return true; }
  override undo(): Promise<void> { return this.click('undo', () => this.openUndo()); }

  /** The App step installs the app here: the install over FEL wrote the system, not the app. */
  protected override applies(): boolean { return false; }

  /** The App step's work: the app, installed (or updated) with the person's settings by the recipe's setUp. */
  protected override async appStep(opts: AppSettings, at: (p: AppPhase) => void): Promise<AppResult> {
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
    return this.getFlow(await this.keyReady).setUpApp(bounded, this.d.frame.appOptions(opts, (q) => (this.d.confirm ?? window.confirm)(q), at));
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

  async openUndo(): Promise<void> {
    if (this.s.undo.locked) {
      // the apps were given back against the backup in use: keep it, and keep its label
      this.dispatch({ type: 'go', screen: 'undo', flow: 'undo' });
      this.dispatch({ type: 'undo', patch: { checking: false, note: undefined } });
      return;
    }
    const mine = ++this.choice;
    this.undoFiles = undefined;
    this.undoBackup = undefined;
    this.undoBrowserMap.clear();
    this.dispatch({ type: 'go', screen: 'undo', flow: 'undo' });
    this.dispatch({
      type: 'undo',
      patch: {
        source: undefined, inBrowser: undefined, selectedId: undefined, selectedDate: undefined,
        selectedFirmware: undefined, browserBackups: undefined, fallbackNote: undefined,
        file: undefined, ready: false, checking: false, appsBack: false, inRecovery: false,
        tried: false, skipped: false, note: undefined,
      },
    });
    let candidates: BackupMeta[];
    try { candidates = await this.listOriginalCandidates(); } catch { return; /* no IndexedDB */ }
    if (!candidates.length || mine !== this.choice) return;
    await this.loadBrowserBackups(candidates, mine);
  }

  /**
   * Loads and verifies candidate browser backups newest-first, deduplicating records with identical images
   * (keeping the newest date), selecting the newest valid one, and recording a one-sentence note if a newer
   * saved backup was damaged or unusable.
   */
  private async loadBrowserBackups(candidates: BackupMeta[], mine: number, preferredId?: string) {
    // Single candidate: preserve fast path and exact legacy behavior for storage-unreadable errors and single-backup checks.
    if (candidates.length === 1) {
      const orig = candidates[0]!;
      this.dispatch({ type: 'undo', patch: { inBrowser: t('undo.file.inBrowser', { id: orig.id, count: orig.files.length }) } });
      await this.useSingleBrowserBackup(orig, mine);
      return;
    }

    const validMap = new Map<string, { meta: BackupMeta; files: BackupFile[] }>();
    const options: UndoBackupOption[] = [];
    const seenValidKeys = new Set<string>();
    const seenProblemKeys = new Set<string>();
    let skippedProblem: 'damaged' | 'refused' | undefined;
    let firstValid: { meta: BackupMeta; files: BackupFile[] } | undefined;
    let storageFailed = false;

    for (const meta of candidates) {
      if (mine !== this.choice) return;
      const key = backupContentKey(meta);
      if (key && seenValidKeys.has(key)) continue;

      let files: BackupFile[];
      try {
        files = await this.d.backups.files(meta);
      } catch (e) {
        if (mine !== this.choice) return;
        if (!(e instanceof BackupIntegrityError)) {
          storageFailed = true;
        }
        if (!firstValid && !skippedProblem) skippedProblem = 'damaged';
        if (!key || !seenProblemKeys.has(key)) {
          if (key) seenProblemKeys.add(key);
          options.push({ id: meta.id, created: meta.created, firmware: meta.firmware, fileCount: meta.files.length, problem: 'damaged' });
        }
        continue;
      }

      const fileMap = new Map(files.map((f) => [f.part, f.data]));
      try {
        await checkRestorable(this.d.recipe.backup, fileMap);
      } catch {
        if (mine !== this.choice) return;
        if (!firstValid && !skippedProblem) skippedProblem = 'refused';
        if (!key || !seenProblemKeys.has(key)) {
          if (key) seenProblemKeys.add(key);
          options.push({ id: meta.id, created: meta.created, firmware: meta.firmware, fileCount: meta.files.length, problem: 'refused' });
        }
        continue;
      }

      if (mine !== this.choice) return;
      if (key) seenValidKeys.add(key);
      validMap.set(meta.id, { meta, files });
      if (!firstValid) firstValid = { meta, files };
      options.push({ id: meta.id, created: meta.created, firmware: meta.firmware, fileCount: meta.files.length });
    }

    if (mine !== this.choice) return;

    // If an older duplicate of a damaged record turned out valid, drop the shadowed damaged duplicate with the same content key.
    const cleaned = options.filter((o) => {
      if (!o.problem) return true;
      const meta = candidates.find((c) => c.id === o.id);
      const key = meta ? backupContentKey(meta) : undefined;
      return !key || !seenValidKeys.has(key);
    });

    this.undoBrowserMap = validMap;
    const chosen = (preferredId ? validMap.get(preferredId) : undefined) ?? firstValid;
    if (!chosen) {
      const u = this.s.undo;
      const title = storageFailed ? t('undo.browserBackup.title') : t('undo.backup.allDamaged.title');
      const allRefused = cleaned.length > 0 && cleaned.every((o) => o.problem === 'refused');
      const sub = storageFailed
        ? t('undo.browserBackup.chooseFile')
        : allRefused ? t('undo.backup.allRefused.body') : t('undo.backup.allDamaged.body');
      const pick = { kind: 'err' as const, title, sub };
      if (u.source && u.ready && this.undoFiles) {
        this.dispatch({ type: 'undo', patch: { note: { kind: 'err', title, sub: t('undo.browserBackup.keepChosen'), usable: true } } });
      } else {
        this.dispatch({
          type: 'undo',
          patch: u.source
            ? { browserBackups: cleaned, note: pick }
            : { browserBackups: cleaned, note: pick, file: t('undo.browserBackup.file') },
        });
      }
      return;
    }

    const fallbackNote = skippedProblem === 'damaged'
      ? t('undo.backup.skippedDamaged')
      : skippedProblem === 'refused'
        ? t('undo.backup.skippedUnusable')
        : undefined;
    this.undoBackup = chosen;
    this.undoFiles = new Map(chosen.files.map((f) => [f.part, f.data]));
    this.dispatch({
      type: 'undo',
      patch: {
        source: 'browser',
        inBrowser: t('undo.file.inBrowser', { id: chosen.meta.id, count: chosen.meta.files.length }),
        selectedId: chosen.meta.id,
        selectedDate: chosen.meta.created,
        selectedFirmware: chosen.meta.firmware,
        browserBackups: cleaned,
        fallbackNote,
        ready: true,
        appsBack: false,
        inRecovery: false,
        tried: false,
        skipped: false,
        note: undefined,
      },
    });
  }

  /** `mine`: the choice this load is for. A file picked while it reads is newer, so this load then lands nowhere. */
  private async useSingleBrowserBackup(meta: BackupMeta, mine: number) {
    let files: BackupFile[];
    try {
      files = await this.d.backups.files(meta);
    } catch (e) {
      if (mine !== this.choice) return;
      const damaged = e instanceof BackupIntegrityError;
      const title = damaged ? t('undo.backup.allDamaged.title') : t('undo.browserBackup.title');
      const sub = damaged ? t('undo.backup.allDamaged.body') : t('undo.browserBackup.chooseFile');
      const pick = { kind: 'err' as const, title, sub };
      const damagedOption: UndoBackupOption[] | undefined = damaged
        ? [{ id: meta.id, created: meta.created, firmware: meta.firmware, fileCount: meta.files.length, problem: 'damaged' }]
        : undefined;
      // a file loaded and ready stays usable; a file that failed keeps its own label; with none, the label must not
      // say this browser has no backup
      const u = this.s.undo;
      this.dispatch({
        type: 'undo',
        patch: u.source && u.ready && this.undoFiles
          ? { note: { kind: 'err', title, sub: t('undo.browserBackup.keepChosen'), usable: true } }
          : u.source
            ? { ...(damagedOption ? { browserBackups: damagedOption } : {}), note: pick }
            : { ...(damagedOption ? { browserBackups: damagedOption } : {}), note: pick, file: t('undo.browserBackup.file') },
      });
      return;
    }
    if (mine !== this.choice) return;
    this.undoBrowserMap = new Map([[meta.id, { meta, files }]]);
    this.undoBackup = { meta, files };
    this.undoFiles = new Map(files.map((f) => [f.part, f.data]));
    // another backup: a give-back tried against the one before doesn't count for this one (unlocked, nothing changed)
    this.dispatch({
      type: 'undo',
      patch: {
        source: 'browser',
        inBrowser: t('undo.file.inBrowser', { id: meta.id, count: meta.files.length }),
        selectedId: meta.id,
        selectedDate: meta.created,
        selectedFirmware: meta.firmware,
        browserBackups: [{ id: meta.id, created: meta.created, firmware: meta.firmware, fileCount: meta.files.length }],
        fallbackNote: undefined,
        ready: true,
        appsBack: false,
        inRecovery: false,
        tried: false,
        skipped: false,
        note: undefined,
      },
    });
  }

  /** Selects one of the verified browser backups by id (no-op if locked, busy giving back, or damaged/unknown). */
  async undoSelectBrowser(id: string): Promise<void> {
    if (this.s.undo.locked || this.givingBack) return;
    const entry = this.undoBrowserMap.get(id);
    if (!entry) return;
    ++this.choice;
    this.undoBackup = entry;
    this.undoFiles = new Map(entry.files.map((f) => [f.part, f.data]));
    this.dispatch({
      type: 'undo',
      patch: {
        source: 'browser',
        inBrowser: t('undo.file.inBrowser', { id: entry.meta.id, count: entry.meta.files.length }),
        selectedId: entry.meta.id,
        selectedDate: entry.meta.created,
        selectedFirmware: entry.meta.firmware,
        ready: true,
        appsBack: false,
        inRecovery: false,
        tried: false,
        skipped: false,
        note: undefined,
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
    // locked: the apps were given back against the backup in use; givingBack: they are being, against it
    if (this.s.undo.locked || this.givingBack) return;
    const mine = ++this.choice;
    this.undoFiles = undefined;
    this.dispatch({ type: 'undo', patch: { source: 'file', ready: false, checking: true, appsBack: false, inRecovery: false, tried: false, skipped: false, note: undefined, file: t('undo.file.checking', { name: f.name }) } });
    try {
      const plan = this.d.recipe.backup;
      const b = await (plan.readUndoBackup ? plan.readUndoBackup(f) : readBackupZip(f, plan.idPrefix));
      if (plan.readUndoBackup) await checkRestorable(plan, b.files);
      if (mine !== this.choice) return;
      this.undoBackup = undefined;
      this.undoFiles = b.files;
      this.dispatch({ type: 'undo', patch: { ready: true, checking: false, file: t('undo.file.verified', { id: b.id, count: b.files.size }) } });
    } catch (e) {
      if (mine !== this.choice) return;
      this.dispatch({ type: 'undo', patch: { ready: false, checking: false, file: (e as Error).message } });
    }
  }

  async undoFromBrowser(): Promise<void> {
    if (this.s.undo.locked || this.givingBack) return;
    const mine = ++this.choice;
    const prevId = this.s.undo.selectedId;
    const candidates = await this.listOriginalCandidates().catch(() => []);
    if (candidates.length && mine === this.choice) await this.loadBrowserBackups(candidates, mine, prevId);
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
      const msg = String((e as Error)?.message ?? e);
      this.dispatch({ type: 'undo', patch: { note: {
        kind: 'err',
        title: e instanceof BackupRefused ? t('explain.backupRefused.title') : t('undo.check.title'),
        sub: t('undo.check.body', { reason: `${msg.charAt(0).toUpperCase()}${msg.slice(1).replace(/\.$/, '')}` }),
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
    if (!this.undoFiles) return Promise.resolve();
    if (this.s.screen === 'undo') return this.advanceFromBackup();
    if (undoGivenBack(u, this.d.frame)) {
      this.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
      return Promise.resolve();
    }
    return this.undoRemove();
  }

  private async advanceFromBackup(): Promise<void> {
    const files = this.undoFiles;
    if (!files) return;
    const mine = this.choice;
    if (!(await this.checkUndoBackup(files)) || mine !== this.choice) return;
    this.dispatch({ type: 'undo', patch: { note: undefined } });
    this.dispatch({ type: 'go', screen: undoGivenBack(this.s.undo, this.d.frame) ? 'connect' : 'undo-remove', flow: 'undo' });
  }

  /**
   * Remove Glassworks over adb (the Remove screen's action): the browser's device picker MUST open synchronously inside
   * the click handler, before any await.
   */
  undoRemove(): Promise<void> {
    const u = this.s.undo;
    if (!this.undoFiles) return Promise.resolve();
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
    const picked = this.d.devices.requestAdb(key, { authMs: UNDO_AUTH_MS });
    // the give-back takes the choice: a backup read still pending can no longer land
    ++this.choice;
    this.givingBack = true;
    return this.giveBack(picked, this.undoFiles, undoDepth(u, this.d.frame)).finally(() => { this.givingBack = false; });
  }

  /** Skip removing Glassworks over USB (e.g. panel won't start Android) and go straight to recovery. */
  async undoSkipRemove(): Promise<void> {
    if (!this.undoFiles || !undoCanSkipRemove(this.s.undo, this.d.frame)) return;
    if (!(await this.checkUndoBackup(this.undoFiles))) return;
    this.dispatch({ type: 'undo', patch: { tried: true, skipped: true, note: undefined } });
    this.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
  }

  /** Keep settings, when Glassworks stayed active: switch to factory reset (on frames that wipe) and move straight to recovery mode. */
  async undoSwitchToFactory(): Promise<void> {
    if (!this.undoFiles || !undoCanFactoryReset(this.d.frame)) return;
    if (!(await this.checkUndoBackup(this.undoFiles))) return;
    this.dispatch({ type: 'undo', patch: { depth: 'factory', tried: true, skipped: false, note: undefined } });
    this.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
  }

  /** Back from Recovery to Remove Glassworks (only when Remove was skipped rather than completed). */
  undoBackToRemove(): void {
    this.dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
  }

  /**
   * Giving the panel back to its own apps removes or disables Glassworks, so it only happens for a
   * backup undo can restore (kiln-core's checkRestorable, the check the restore itself runs). A backup
   * that can't be restored stops here, with nothing on the panel changed, at either depth.
   */
  private async giveBack(picked: Promise<PanelShell>, files: ReadonlyMap<string, Uint8Array>, depth: UndoDepth) {
    const { giveBack: words } = this.d.frame.undo;
    const wipes = depth === 'factory' && !!this.d.frame.wayBack?.wipe;
    const busy = (sub: string) => this.dispatch({ type: 'undo', patch: { note: { kind: 'busy', title: words.giving, sub } } });
    busy(t('undo.giveBack.select', { pick: this.d.frame.asks.connect.pick }));
    let panel: PanelShell | undefined;
    let started = false;
    try {
      panel = await picked;
      if (!(await this.checkUndoBackup(files))) return;
      this.dispatch({ type: 'changed', by: 'apps' }); // before it starts: a give-back that stops partway has changed the panel too
      started = true;
      const r = await this.d.frame.giveBack(panel, (s, d) => busy(s || d || ''));
      // Still on: the apps are back against this backup (locked), but the give-back isn't done. "factory" can go on.
      if (r.app === 'running') {
        if (depth === 'factory') {
          const sub = wipes ? t('undo.stillOn.wipes', { note: r.note }) : r.note;
          this.dispatch({ type: 'undo', patch: { tried: true, skipped: false, locked: true, note: { kind: wipes ? 'ok' : 'err', title: words.stillOn, sub } } });
          return;
        }
        const sub = undoCanFactoryReset(this.d.frame) ? t('undo.stillOn.tryOrFactory', { note: r.note }) : t('undo.stillOn.tryAgain', { note: r.note });
        this.dispatch({ type: 'undo', patch: { tried: true, skipped: false, locked: true, note: { kind: 'err', title: words.stillOn, sub } } });
        return;
      }
      this.dispatch({ type: 'undo', patch: { appsBack: true, inRecovery: !!r.inRecovery, tried: true, skipped: false, locked: true, note: { kind: 'ok', title: words.back, sub: r.note } } });
      this.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
    } catch (e) {
      const msg = notPicked(e) ? t('undo.noPanelPicked') : (e as Error).message;
      const sent = /[.!?]$/.test(msg.trim()) ? msg.trim() : `${msg.trim()}.`;
      if (depth === 'factory') {
        // the restore needs no Android: allow going on without the clean-up, for a backup it can restore
        if (!started && !(await this.checkUndoBackup(files))) return;
        // the reason is ours when nothing was picked, else the engine's (which stays English)
        const sub = wipes ? t('undo.unreachable.wipes', { reason: sent, app: this.d.frame.app }, ['reason']) : t('undo.unreachable.keep', { reason: sent }, ['reason']);
        this.dispatch({ type: 'undo', patch: { tried: true, skipped: false, ...(started ? { locked: true } : {}), note: { kind: 'ok', title: t('undo.unreachable.title'), sub } } });
        return;
      }
      this.dispatch({ type: 'undo', patch: { note: { kind: 'err', title: t('undo.connectFailed.title'), sub: started ? t('undo.connectFailed.started', { reason: sent }, ['reason']) : t('undo.connectFailed.body', { reason: sent }, ['reason']) } } });
    } finally {
      // each give-back picks the panel again: let go of this one's USB first
      await (panel as { close?: () => Promise<void> } | undefined)?.close?.().catch(() => {});
    }
  }
}

function saveBlob(name: string, blob: Blob) {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 60_000);
}
