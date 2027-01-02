// The standard flow's session (issue 621): everything after a frame's install, for every frame. It connects to the
// device over adb (or takes the connection the install left), then runs the standard steps on the same screens: App
// (the app's settings), Wi-Fi, Home Assistant, Shards, Panes, Radio, then Done. Which of them a frame has is its data
// (frame.ts `steps`). The wizard's install session (wizard/session.ts) is this plus its install and undo; a device frame's
// page hands its device to one of these once its own install is through. No React; the screens read the store.
import { AdbAuthTimeout, AdbBusy, type AdbKey, type PanelShell } from '@glassworks/adb';
import type { DetectedFrame } from '@glassworks/frames/catalog';
import { IMPROV_SOCKET, Steps, applySettings, canJudge, compileInBackground, kioskVersion, readFastStart, type FastStartJob } from '@glassworks/app-adb';
import { fmtSize, type AppPhase, type AppResult, type AppSettings, type BackupFile, type Devices, type InstallStop } from '@glassworks/kiln-core';
import { type DashboardEngine, openSignInWindow } from '@glassworks/setup-channel';
import { kilnText as t } from '../i18n/kiln';
import { usbKey } from '../device/usbKey';
import { AdbSetUp } from '../setup/adbSetUp';
import type { SetupSteps, WifiSteps } from '../setup/channelSetup';
import { explain, type FailureStop } from '../wizard/explain';
import type { BootEvidence } from '../report/bootEvidence';
import { AskBridge, Declined, flowUi } from '../wizard/flowUi';
import { NotAnswering } from '../setup/notAnswering';
import { doneHa, initial, reduce, type Action, type AppInstall, type FastStartState, type Setup, type WizardState, type SavedBackup } from '../wizard/state';
import type { StandardFrame } from './frame';
import { identifyFrame } from './detectFrame';
import { NeedsInstall } from './ownInstall';

export function describeBackup(b: SavedBackup) {
  const total = b.files.reduce((n, f) => n + f.size, 0);
  return {
    name: `${b.id}.zip`,
    info: t('done.backup.info', { count: b.files.length, size: fmtSize(total) }),
    hint: b.bootWasPatched ? t('done.backup.modified') : t('done.backup.original'),
    ...(b.bootWasPatched ? { modified: true as const } : {}),
  };
}

/** A tiny store: the session writes, React reads with useSyncExternalStore. */
export class Store {
  private listeners = new Set<() => void>();
  constructor(public state: WizardState) {}
  dispatch = (a: Action) => {
    this.state = reduce(this.state, a);
    for (const l of this.listeners) l();
  };
  subscribe = (l: () => void) => {
    this.listeners.add(l);
    return () => { this.listeners.delete(l); };
  };
  get = () => this.state;
}

/** How long one of the App step's settings commands may take before it counts as stalled (`am start` included). */
export const SETTINGS_MS = 15_000;

export interface StandardDeps {
  /** How the standard flow reads the frame (frame.ts standardOf, standardOfDevice). */
  standard: StandardFrame;
  /** The device over adb: one this browser was allowed before, or the browser's list. */
  devices: Pick<Devices, 'knownAdb' | 'requestAdb'>;
  loadKey(): Promise<AdbKey>;
  sleep?: (ms: number) => Promise<void>;
  /** Opens a tab; must run inside the click (popup blockers). */
  openTab?: (url: string) => Window | null;
  /** The simulated device needs no wait for the app's socket. */
  simulated?: boolean;
  /**
   * Done's way back: the frame's own (a device frame's page goes back to its install's start). Without it, Done offers
   * none. The wizard's install session has its Undo.
   */
  wayBack?: () => void;
}

/** What a session knows of the job that has Android prepare the app, for the next one on the same device. Kept in memory only: `serial` is never saved. */
export interface KeptFastStart { job: FastStartJob; start: FastStartState; serial?: string }

/** The device that came back is another frame's: refused, with nothing written to it. */
export class OtherFrame extends Error {
  constructor(readonly detected: DetectedFrame) { super(detected.name); }
}

/**
 * How long a device picked from the browser's list may take to let this browser in: enough to walk to it and tap Allow.
 * It starts with the pick; the list itself may stay open. After it the person can pick again, or another one.
 */
export const PICK_AUTH_MS = 60_000;

/**
 * The device's USB serial, when it reports one. For one that doesn't, the adb library makes one up from its vendor and
 * product id (`18d1x4ee7`), and Android's product id changes with its USB mode: that says nothing about which device it is.
 */
export const usbSerial = (p: PanelShell) => {
  const { serial } = p as { serial?: string };
  return serial && !/^[0-9a-f]{4}x[0-9a-f]{4}$/i.test(serial) ? serial : undefined;
};

export class StandardSession implements SetupSteps, WifiSteps {
  readonly store: Store;
  readonly asks: AskBridge;
  protected readonly ui;
  protected key?: AdbKey;
  protected keyReady: Promise<AdbKey>;
  protected panel?: PanelShell;
  /** Wi-Fi, Home Assistant, Shards, Panes and the radio over adb, once the app is on the device. */
  protected readonly setUp: AdbSetUp;
  /** what the person chose on the App step, shown again if they go back to it */
  protected chosen?: AppSettings;
  /** the app is on the device: the install put it there, or `pm path` found it */
  protected hasApp = false;
  protected readonly sleep: (ms: number) => Promise<void>;
  private running?: string;
  protected began = false;
  protected closed = false;

  constructor(private readonly sd: StandardDeps, state: WizardState = initial()) {
    this.store = new Store(state);
    this.asks = new AskBridge(this.store.dispatch);
    this.ui = flowUi(this.store.dispatch, this.asks);
    this.sleep = sd.sleep ?? ((ms) => new Promise((r) => setTimeout(r, ms)));
    // Loaded up front, so a later click can call requestDevice() without waiting on IndexedDB first.
    this.keyReady = usbKey(() => sd.loadKey()).then((k) => (this.key = k));
    this.keyReady.catch(() => {});
    const f = sd.standard;
    this.setUp = new AdbSetUp({
      the: f.the,
      panel: () => this.panel,
      phase: () => this.s.setup,
      show: (setup) => this.setupPhase(setup),
      offered: (steps) => this.dispatch({ type: 'offered', steps }),
      has: (step) => f.steps.includes(step),
      here: () => !this.closed && this.s.screen === 'setup',
      done: () => this.finish(),
      // only while set-up is on screen: the first reason stands, and a try that ends later changes no other screen
      unreachable: (e) => { if (this.s.screen === 'setup') this.fail(3, e ?? new NotAnswering(f.app, t('standard.notResponding', { app: f.app })), true); },
      // which Glassworks is on the device decides how a Thread router gets its network (read-only)
      app: async () => {
        const v = await kioskVersion(this.panel!, this.lid(), f.appId);
        return { version: v?.name, code: v?.code };
      },
      appName: f.app,
      wifiName: (p, signal) => f.wifiName(p, signal),
      click: (name, run) => this.click(name, run),
      note: (line) => this.ui.note(line),
      lid: (ms) => this.lid(ms),
      sleep: (ms) => this.sleep(ms),
      openTab: (url) => (sd.openTab ? sd.openTab(url) : openSignInWindow()),
      simulated: sd.simulated,
      touch: f.touch,
      appPackage: f.appId.package,
    });
  }

  /** The frame, as the standard flow reads it. */
  get simulated(): boolean { return !!this.sd.simulated; }
  get standard(): StandardFrame { return this.sd.standard; }

  /** `closed` read anew: it can change while something is awaited, which a check of the field alone doesn't show the type checker. */
  private ended(): boolean { return this.closed; }

  /**
   * Lets go of everything this session holds: the Home Assistant poll, the app's setup channel and
   * Improv client, and the device's adb connection. The registry calls it when a new session replaces
   * this one; nothing here may keep polling a device nobody looks at.
   */
  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.asking?.abort();
    this.answer?.();
    this.setUp.close();
    void (this.panel as { close?: () => Promise<void> } | undefined)?.close?.().catch(() => {});
    this.panel = undefined;
  }

  /** A support check can borrow the current shell without claiming USB again or closing Kiln's connection. */
  get diagnosticShell(): Pick<PanelShell, 'run' | 'pull'> | undefined {
    return process.env.NEXT_PUBLIC_KILN_BENCH === '1' && !this.closed ? this.panel : undefined;
  }

  /** Only install sessions can offer a partition saved in this run. */
  get diagnosticImages(): { part: string; size: number; read: () => Promise<Uint8Array> }[] { return []; }

  /** Private Kiln receipts can only use an install's own captured copy. */
  get reportEvidence(): BootEvidence | undefined { return undefined; }

  get isClosed(): boolean { return this.closed; }

  /** A flow has begun on this session (FEL picked, or a device connected): a new one gets a new session. */
  get started(): boolean { return this.began; }

  protected get s() { return this.store.state; }
  protected dispatch(a: Action) { this.store.dispatch(a); }
  protected setupPhase(setup: Setup) { this.dispatch({ type: 'setup', setup }); }

  // Unlike the tab record used by Done, this is set only after this install saves its files.
  protected savedThisRun?: SavedBackup;
  // In-memory raw partition reads kept when `isPatched` throws before `backups.save` (never stored for Undo).
  protected rawDump?: { id: string; files: BackupFile[] };
  // Most recent thrown error passed to `fail()`, used for install statistics.
  protected lastError?: unknown;

  retryConnection() {
    this.rawDump = undefined;
    this.lastError = undefined;
    this.dispatch({ type: 'go', screen: 'connect' });
  }

  protected fail(at: number, e: unknown, installed = false, stop?: FailureStop) {
    console.error(e);
    this.lastError = e;
    // the screen says it in Kiln's words: the log keeps the original
    if (e instanceof Error && e.cause) this.ui.note(e.cause instanceof Error ? `${e.cause.name}: ${e.cause.message}` : String(e.cause));
    // the set-up step that stopped: Try again goes back to it, never to an earlier one (Kiln's rule)
    this.stopped = this.s.screen === 'setup' ? this.s.setup.phase : undefined;
    // A link may fail inside flashVerified before its first progress event. Absence of progress is not proof of no write.
    const writing = stop?.check === 'flash' || stop?.check === 'verify' || stop?.loader === 'unconfirmed';
    if (writing && !this.s.touched) this.dispatch({ type: 'changed', by: 'written' });
    const written = this.s.wrote ? 'verified' : this.s.touched || writing ? 'maybe' : this.s.putBack ? 'putBack' : this.s.loaderKept ? 'kept' : 'none';
    const failure = explain(e, at, written, installed, this.s.changed, this.pickAt(), stop);
    if (this.s.flow === 'install' && this.savedThisRun && this.savedThisRun === this.s.backup) {
      failure.backup = describeBackup(this.savedThisRun);
    } else if (this.s.flow === 'install' && this.rawDump) {
      const total = this.rawDump.files.reduce((n, f) => n + f.data.length, 0);
      failure.backup = {
        name: `${this.rawDump.id}.zip`,
        info: t('done.backup.dumpInfo', { count: this.rawDump.files.length, size: fmtSize(total) }),
        hint: t('done.backup.dumpHint'),
        diagnostic: true,
      };
    }
    this.dispatch({ type: 'fail', failure });
  }

  /** The rail step whose device list is the recovery-mode one (explain's `pickAt`). */
  protected pickAt(): number {
    return 1;
  }

  /**
   * Every button that starts work calls through here: a second click while one action runs does
   * nothing (a double-clicked Connect used to start a second flow). `run` starts inside the click,
   * so a requestDevice() at its start still counts as part of it.
   */
  click(name: string, run: () => Promise<void> | void): Promise<void> {
    if (this.running) return Promise.resolve();
    this.running = name;
    this.dispatch({ type: 'busy', busy: name });
    let p: Promise<void>;
    try { p = Promise.resolve(run()); } catch (e) { p = Promise.reject(e); }
    return p.finally(() => {
      this.running = undefined;
      this.dispatch({ type: 'busy', busy: undefined });
    });
  }

  /**
   * A signal that cancels a read-only device command after `ms` (on this session's clock), so a wedged
   * command is stopped on the device, not only left behind. The caller falls back to the cautious answer.
   */
  protected lid(ms = 8000): AbortSignal {
    const ac = new AbortController();
    void this.sleep(ms).then(() => { ac.abort(new Error(t('standard.noAnswer', { the: this.standard.the }))); });
    return ac.signal;
  }

  // ---- the device: handed over by an install, or connected for a route --------------------------

  /**
   * A frame's own install is through and left the device connected with the app on it: the standard flow starts at its
   * first step. `changed`: the install wrote to the device, so a later failure must not say nothing was.
   * `keptNewer`: the newer version of the app the install found and left there, for Done. `fastStart`: the job it started.
   * `appInstall`: it was the app alone, and what it left undone.
   */
  handOver(panel: PanelShell, o: { keptNewer?: string; fastStart?: FastStartJob; appInstall?: AppInstall } = {}): Promise<void> {
    this.began = true;
    this.keptNewer = o.keptNewer;
    this.appInstall = o.appInstall;
    this.panel = panel;
    this.startJob(o.fastStart);
    this.hasApp = true;
    this.dispatch({ type: 'changed', by: 'written' });
    this.dispatch({ type: 'go', screen: 'setup', flow: 'install' });
    return this.first();
  }

  /** The standard flow's first step on a device with the app on it: App when the frame has it, else the next it has. */
  protected async first(): Promise<void> {
    if (this.standard.steps.includes('set-up')) { this.setupPhase({ phase: 'settings', update: this.hasApp, ...this.applyMark(), chosen: this.chosen }); return; }
    await this.setUp.click('wifi', () => this.afterApp());
  }

  /** The step after App: Wi-Fi when the frame has it, else Home Assistant's, which passes over any it leaves out. */
  protected afterApp(): Promise<void> {
    return this.standard.steps.includes('wifi') ? this.setUp.wifi() : this.setUp.homeAssistant();
  }

  /** The App step applies settings to the app already on (true), or installs the app with them (the wizard's install session). */
  protected applies(): boolean { return true; }
  /** `apply` on the App step's state only when it applies: an install session's state stays as it was. */
  private applyMark(): { apply?: true } { return this.applies() ? { apply: true } : {}; }

  /**
   * Connects to an installed, running device over adb; asks for a click if this browser hasn't been allowed. `refused`: the
   * one that just turned out to be another device. `ask`: straight to the browser's list, a device allowed before didn't answer.
   */
  async connectPanel(refused?: PanelShell, ask = false): Promise<boolean> {
    // Try again from an error: a device that went away (unplugged, restarted) is connected again, not used dead
    if (this.panel && this.s.screen === 'error' && !(await this.alive())) await this.dropPanel();
    let needs: NeedsInstall | undefined;
    if (this.panel) {
      // one whose install couldn't be looked at right after it: now, before any step. One that doesn't answer is connected again
      try { await this.mustHaveInstall(this.panel, () => !this.closed); return !this.closed; } catch (e) {
        if (e instanceof NeedsInstall) needs = e;
        await this.dropUnproven();
      }
      if (this.closed) return false;
    }
    this.began = true;
    this.dispatch({ type: 'go', screen: 'setup', flow: 'install' });
    this.setupPhase({ phase: 'waiting', note: t('standard.connecting', { the: this.standard.the }), ...(this.appNext() ? { appNext: true } : {}) });
    if (needs) { this.stopForInstall(needs); return false; }
    // the browser's list, cancelled when the session closes (the registry replaced it): nothing waits for a click then
    const asking = new AbortController();
    this.asking = asking;
    // Each await can outlive this session or a newer connection request.
    const current = () => !this.closed && this.asking === asking;
    try {
      const key = await this.keyReady;
      let skip = refused && usbSerial(refused);
      let list = ask || (!!refused && !skip);
      for (;;) {
        if (!current()) return false;
        let p = list ? undefined : await this.sd.devices.knownAdb(key).catch((e: unknown) => { this.ui.note(`adb: ${e instanceof Error ? e.message : String(e)}`); return undefined; });
        // still the one that was just refused: only the browser's list can offer another
        if (p && skip && usbSerial(p) === skip) { await p.close?.(); p = undefined; }
        p ??= current() ? await this.asks.open('connect', () => this.sd.devices.requestAdb(key, { authMs: PICK_AUTH_MS }), asking.signal) : undefined;
        if (!p) return false;
        if (!current()) { await p.close?.(); return false; }
        if (await this.ours(p, current)) { this.panel = p; return true; }
        skip = usbSerial(p);
        list = !skip;
      }
    } catch (e) {
      if (current()) {
        if (e instanceof OtherFrame) this.dispatch({ type: 'wrong-frame', detected: e.detected });
        else if (e instanceof NeedsInstall) this.stopForInstall(e);
        else if (e instanceof Declined) this.leaveForLater();
        else this.fail(3, e, true);
      }
      return false;
    } finally {
      if (this.asking === asking) this.asking = undefined;
    }
  }

  /**
   * Whether the frame's own install ran on [p], on a frame whose install backs up and writes the boot image. Read-only. On
   * any other frame there is nothing to look for.
   */
  protected installRan(_p: PanelShell, _going: () => boolean): Promise<boolean> { return Promise.resolve(true); }
  /** The connection it was seen on. */
  private seenOn?: PanelShell;
  /** Throws NeedsInstall unless it ran: every connection comes through here (`ours`), and again right before the app goes on (`ensurePanel`). */
  protected async mustHaveInstall(p: PanelShell, going: () => boolean): Promise<void> {
    if (this.seenOn === p) return;
    if (await this.installRan(p, going)) { this.seenOn = p; return; }
    if (!going()) return;
    this.ui.log('Nothing on this device shows that its install ran. Stopped before writing anything to it.');
    throw new NeedsInstall((await p.run(`pm path ${this.standard.appId.package}`, this.lid()).catch(() => ({ out: '' }))).out.includes('package:'));
  }
  protected stopForInstall(e: NeedsInstall): void { this.dispatch({ type: 'needs-install', app: e.app }); }
  /** Lets go of a device that wasn't seen to have it: set-up didn't start on that one, so what it knows of the first stays. */
  private async dropUnproven(): Promise<void> {
    const { held } = this;
    await this.dropPanel();
    this.held = held;
  }
  /** That stop's other way on: the browser's list, as a device allowed before would only be the same one again. Then set-up from its start. */
  async anotherDevice(): Promise<void> {
    this.atSetUp = true;
    if (await this.connectPanel(undefined, true)) await this.resume();
  }

  /** The person goes on another time. Nothing failed, and nothing runs. */
  protected leaveForLater(): void { this.setupPhase({ phase: 'later' }); }

  /** Dismisses the wrong-frame popup without switching frames. */
  dismissWrongFrame(): void {
    const { wrongFrame } = this.s;
    if (!wrongFrame) return;
    this.dispatch({ type: 'wrong-frame', detected: undefined });
    if (this.s.screen === 'setup' && this.s.setup.phase === 'waiting') {
      const fix = t('standard.paused.fix', { the: this.standard.the });
      // what this session did to the device it started on. `wrote` is off as in every stop of set-up (explain's `installed`)
      const happened = this.s.changed === 'written' || this.s.wrote || this.s.touched ? t('explain.said.installed')
        : this.s.changed === 'apps' ? t('explain.said.earlierApps') : this.s.changed === 'unknown' ? t('explain.said.unsure') : t('usb.undo.nothing');
      this.lastError = new OtherFrame(wrongFrame);
      this.dispatch({ type: 'fail', failure: {
        at: 3, wrote: false, title: t('standard.paused.title'), body: fix, happened,
        fix, raw: '', tips: [],
      } });
    }
  }

  /** The answer to `samePanel`: it is the same one, or Try again with another. */
  answerSamePanel(a: 'same' | 'again'): void { this.answer?.(a); }
  private answer?: (a?: 'same' | 'again') => void;

  private async askSamePanel(ask: 'other' | 'unsure'): Promise<'same' | 'again' | undefined> {
    this.dispatch({ type: 'same-panel', ask });
    const a = await new Promise<'same' | 'again' | undefined>((resolve) => { this.answer = resolve; });
    this.answer = undefined;
    this.dispatch({ type: 'same-panel' });
    return a;
  }

  /** The browser's list connectPanel opened, while it waits: close() calls it off. */
  private asking?: AbortController;

  /** The standard flow's routes: /set-up (and its old alias), /set-up/wifi, /home-assistant, /shards, /panes, /radio. */
  async route(r: string): Promise<void> {
    this.atSetUp = r === 'resume';
    if (['wifi', 'home-assistant', 'shards', 'panes', 'radio'].includes(r)) {
      if (!(await this.connectPanel())) return;
      // from Done or an error too: a step that can't start says so only on set-up's screen
      if (this.s.screen !== 'setup') this.setupPhase({ phase: 'waiting', note: t('standard.connecting', { the: this.standard.the }) });
    }
    switch (r) {
      case 'resume': if (await this.connectPanel()) await this.resume(); return;
      case 'wifi': await this.afterApp(); return;
      case 'home-assistant': await this.homeAssistant(); return;
      case 'shards': await this.steps.shards(); return;
      case 'panes': await this.panes(); return;
      case 'radio': await this.radio(); return;
    }
  }

  /** The set-up step a failure stopped at (`fail`): Try again (`/set-up`) goes back to it. */
  private stopped?: Setup['phase'];

  /** The route entered last was /set-up itself, not one of its later steps. */
  private atSetUp = false;
  /** Whether set-up goes on with installing the app, as far as is known before the device is connected. */
  private appNext(): boolean {
    return this.atSetUp && !this.applies() && !this.hasApp && (!this.stopped || this.stopped === 'settings' || this.stopped === 'waiting');
  }

  /** `/set-up` on a connected device: the step that stopped, if one did; else its App step, or the next it has. */
  protected async resume(): Promise<void> {
    const at = this.stopped;
    this.stopped = undefined;
    // back on set-up's screen first: its channel steps show only there
    if (at && at !== 'settings' && at !== 'waiting') this.setupPhase({ phase: 'waiting', note: t('standard.connecting', { the: this.standard.the }) });
    if (at === 'wifi') return this.wifi();
    if (at === 'ha') return this.homeAssistant();
    if (at === 'shards') return this.steps.shards();
    if (at === 'panes') return this.panes();
    if (at === 'radio' || at === 'radio-next') return this.radio();
    if (!this.standard.steps.includes('set-up')) { await this.afterApp(); return; }
    this.setupPhase({ phase: 'settings', update: await this.appInstalled(), ...this.applyMark(), chosen: this.chosen });
  }

  /**
   * Whether the app is on the device (an update, not a first install): known once it went in, else asked
   * (read-only). No answer counts as a first install.
   */
  protected async appInstalled(): Promise<boolean> {
    this.hasApp ||= (await this.panel!.run(`pm path ${this.standard.appId.package}`, this.lid()).catch(() => ({ out: '' }))).out.includes('package:');
    return this.hasApp;
  }

  /** The settings form's values as they change: what going back to the step shows. */
  keepSettings(opts: AppSettings): void { this.chosen = opts; }

  /**
   * The App step's work, reporting its phases. Here, on a frame whose install put the app on: the settings, applied to
   * it over adb (no reinstall). The wizard's install session installs the app with them instead.
   */
  protected async appStep(opts: AppSettings, at: (p: AppPhase) => void): Promise<AppResult> {
    at({ step: 'prefs' });
    // each command on a lid (the stall watchdog): a device that stops answering ends in an error with Try again
    const p = this.panel!;
    const bounded: PanelShell = { ...p, run: (cmd, signal) => p.run(cmd, signal ?? this.lid(SETTINGS_MS)) };
    // with this computer's time: a device that never reached a time server gets its clock from here (applySettings)
    await applySettings(new Steps(bounded, (step, detail) => this.ui.note(step || `  ${detail}`)), { ...opts, now: Date.now() }, this.standard.appId);
    at({ step: 'start' });
    // only the settings: the app is still the one the install left there
    return this.keptNewer ? { keptNewer: this.keptNewer } : {};
  }

  /** The App step's button: the settings (and, where the App step installs it, the app), then Wi-Fi. */
  async installApp(opts: AppSettings): Promise<void> {
    this.chosen = opts;
    const seen: AppPhase[] = [];
    const apply = this.applyMark();
    let update = this.s.setup.phase === 'settings' && this.s.setup.update;
    const at = (p?: AppPhase) => {
      // a copy's percentage replaces the copy's last line instead of adding one per step
      const last = seen.at(-1);
      if (p && last && p.step === 'apk' && last.step === 'apk' && p.apk === last.apk && p.stage === last.stage) seen[seen.length - 1] = p;
      else if (p) seen.push(p);
      this.setupPhase({ phase: 'settings', update, ...apply, chosen: opts, installing: [...seen] });
    };
    at(); // an APK downloads before the first phase
    try {
      // adbd can restart between connectAdb() and clicking Install (e.g. closing stock TCP ADB at boot_completed):
      // reconnect transparently before touching the panel so a stale WebUSB handle never hangs the install.
      await this.ensurePanel();
      // an update replaces a running app, which Android restarts; a first install has none running
      update = await this.appInstalled();
      at();
      const res = await this.appStep(opts, at);
      this.hasApp = true;
      this.setUp.ip = res.ip;
      this.otherLaunchers = res.otherLaunchers;
      this.keptNewer = res.keptNewer;
      if (res.fastStart || !this.applies()) this.startJob(res.fastStart); // a step that only applied settings leaves the install's own
      const sw = res.switched;
      this.setUp.wifiHint = sw?.wifi === 'lost'
        ? (sw.ssid ? t('standard.wifiForgotten', { ssid: sw.ssid }) : t('standard.wifiForgottenIts'))
        : undefined;
      // the app's start: done when it listens again (the Wi-Fi step would wait for it too)
      if (seen.at(-1)?.step !== 'start') at({ step: 'start' });
      if (!this.standard.steps.includes('wifi')) { await this.afterApp(); return; }
      if (!(await this.setUp.waitForSocket(IMPROV_SOCKET))) {
        this.setupPhase({ phase: 'wifi', networks: [], unreachable: true, status: t('standard.unreachable', { app: this.standard.app }) });
        return;
      }
      await this.setUp.wifi();
    } catch (e) {
      if (e instanceof OtherFrame) {
        this.setupPhase({ phase: 'waiting', note: t('standard.connecting', { the: this.standard.the }) });
        this.dispatch({ type: 'wrong-frame', detected: e.detected });
        return;
      }
      if (e instanceof NeedsInstall && !this.closed) {
        this.setupPhase({ phase: 'waiting', note: t('standard.connecting', { the: this.standard.the }) });
        this.stopForInstall(e);
        return;
      }
      if (this.closed || this.s.screen !== 'setup' || this.s.setup.phase === 'later' || this.s.needsInstall) return; // connecting again said why, or the person left
      if (e instanceof Error && e.cause) this.ui.note(e.cause instanceof Error ? e.cause.message : String(e.cause));
      this.onAppInstallError(e);
      this.setupPhase({ phase: 'settings', update, ...apply, chosen: opts, error: (e as Error).message });
    }
  }

  /** Subclasses may record a failed App-step attempt (including pre-step disconnects in ensurePanel). */
  protected onAppInstallError(_error: unknown): void {}

  // ---- set-up over adb (src/setup/adbSetUp.ts): Wi-Fi, then Home Assistant, Shards, Panes and the radio ----

  /** The app's setup channel (the tests reach it here). */
  protected get steps() { return this.setUp.steps; }
  /** The device has a touchscreen: the steps offer "do it on the panel" only then. */
  get touch(): boolean { return this.standard.touch; }
  /** The device as the steps name it (its frame's `the`). */
  get the(): string { return this.standard.the; }
  /** The Wi-Fi step. A device already on Wi-Fi says so first, with changing it as the other way. */
  async wifi(): Promise<void> {
    // Try again after the app couldn't be reached: a device that went off USB is connected again first, so a frame with
    // no touch (nothing to do on it) always has a way on from Kiln
    const s = this.s.setup;
    if (this.panel && s.phase === 'wifi' && (s.unreachable || s.joining?.step === 'err') && !(await this.alive())) await this.dropPanel();
    if (!this.panel && !(await this.connectPanel())) return;
    return this.setUp.wifi();
  }

  /** Whether the device still answers over adb (one bounded read). */
  private alive(): Promise<boolean> {
    return this.panel!.run('true', this.lid(5000)).then(() => true, () => false);
  }

  /**
   * Reconnects over knownAdb if the held adb handle stopped answering (e.g. adbd restarted while on Settings). The
   * browser gives any device it was allowed before, so nothing is written until it is known to be this one.
   */
  protected async ensurePanel(): Promise<void> {
    if (this.panel) {
      if (await this.alive()) {
        await this.mustHaveInstall(this.panel, () => !this.closed).catch(async (e: unknown) => { if (e instanceof NeedsInstall) await this.dropUnproven(); throw e; });
        return;
      }
      await this.dropPanel();
    }
    const key = await this.keyReady;
    let last: unknown;
    for (let i = 0; i < 5 && !this.closed; i++) {
      const p = await this.sd.devices.knownAdb(key).catch((e: unknown) => { last = e; return undefined; });
      // it had its time and stayed silent: another try only waits again, so the person picks
      if (last instanceof AdbAuthTimeout && !this.ended()) { if (await this.connectPanel(undefined, true)) return; break; }
      if (!p) { if (i < 4) await this.sleep(1000); continue; }
      if (await this.ours(p, () => !this.closed)) { this.panel = p; this.ui.note('adb reconnected'); return; }
      // another one: from here on as Try again does it, with the browser's list when it is still the same
      if (this.ended() || !(await this.connectPanel(p))) break;
      return;
    }
    // another program holds it: the cable is fine
    if (last instanceof AdbBusy) throw new Error(t('explain.otherProgram.fix'), { cause: last });
    throw new Error(t('standard.usbGone'), { cause: last });
  }

  /**
   * The device this session goes on with, once it has let go of it. `serial`: its USB serial, if it reports one. Compared
   * here only: never logged, shown, saved or sent. `from` `set-up`: the connection that was lost, the same Android as now.
   * `install`: the device before Kiln wrote to it, whose stock software may have reported another serial. `tab`: set-up was
   * under way in this tab before a reload or Back, which keeps no serial. Undefined: any device can be the first.
   */
  protected held?: { serial?: string; from: 'set-up' | 'install' | 'tab' };

  /** This session goes on with a device it may have to ask about: one just installed, or one from before. */
  get goesOn(): boolean { return !!this.held; }

  /** Set-up was under way in this tab: the first device may not be the one it was on. */
  goOnFromEarlier(): void { this.held ??= { from: 'tab' }; }

  /**
   * Whether [p] is the device this session set up: every way back to a device comes through here before anything is
   * written, and here it is only read. The same serial is the same device, and two serials of one Android are two devices.
   * Everything else only the person can tell: a frame names the model, not the panel. One that isn't ours is let go.
   * Throws when it is another frame's, when the frame's own install didn't run on it, or when it can't be read.
   */
  private async ours(p: PanelShell, current: () => boolean): Promise<boolean> {
    let mine = false;
    try {
      const frame = await identifyFrame(p).catch((e: unknown) => { throw this.held ? new Error(t('standard.cantTell'), { cause: e }) : e; });
      if (!current()) return false;
      if (frame && frame.id !== this.standard.id) {
        this.ui.log(`Detected ${frame.name}. Stopped before writing anything to it.`);
        throw new OtherFrame(frame);
      }
      const { held } = this, serial = usbSerial(p);
      const other = !!serial && !!held?.serial && serial !== held.serial && held.from === 'set-up';
      if (!other) await this.mustHaveInstall(p, current); // another one of this kind is sent back all the same
      if (!current()) return false;
      if (!held || (serial && serial === held.serial)) { this.takeEarlier(serial); return (mine = true); }
      this.ui.log(other ? 'Another device of this kind answered. Stopped before writing anything to it.' : 'Kiln can\'t tell whether this is the same device. Asking.');
      const a = await this.askSamePanel(other ? 'other' : 'unsure');
      mine = current() && !other && a === 'same';
      if (mine) this.takeEarlier(serial, true);
      return mine;
    } finally {
      if (!mine) await p.close?.(); // one that can't be let go is an error: switching to its own page would find it taken
    }
  }

  /**
   * Lets go of the device: set-up's channels and the adb connection, so the next connect opens it fresh. Also before a
   * new connect from this page: WebUSB lets a page connect again to an interface it still holds, and the held connection
   * then reads the new one's replies off the same endpoint, so the new handshake never ends.
   */
  protected dropPanel(): Promise<void> {
    const p = this.panel;
    if (p) this.held = { serial: usbSerial(p), from: 'set-up' };
    this.setUp.close();
    this.panel = undefined;
    return Promise.resolve(p?.close?.()).catch(() => {});
  }
  scanWifi(): Promise<void> { return this.setUp.scanWifi(); }
  joinWifi(ssid: string, psk: string): Promise<void> { return this.setUp.joinWifi(ssid, psk); }
  get fresh(): number { return this.setUp.fresh; }
  get panesDraft(): Record<string, boolean> | undefined { return this.setUp.panesDraft; }
  set panesDraft(v: Record<string, boolean> | undefined) { this.setUp.panesDraft = v; }
  get haAddress(): string | undefined { return this.setUp.haAddress; }
  set haAddress(v: string | undefined) { this.setUp.haAddress = v; }
  dashboardVisible(first: number) { this.setUp.dashboardVisible(first); }
  get dashboardDraft() { return this.setUp.dashboardDraft; }
  set dashboardDraft(v: { dashboard?: string; engine?: DashboardEngine } | undefined) { this.setUp.dashboardDraft = v; }
  homeAssistant(): Promise<void> { return this.setUp.homeAssistant(); }
  signIn(url: string): void { this.setUp.signIn(url); }
  saveHa(url: string, dashboard?: string, engine?: DashboardEngine): Promise<void> { return this.setUp.saveHa(url, dashboard, engine); }
  skipHa(url: string): Promise<void> { return this.setUp.skipHa(url); }
  installShards(ids: readonly string[]): Promise<void> { return this.steps.installShards(ids); }
  panes(): Promise<void> { return this.setUp.panes(); }
  applyPanes(changed: Readonly<Record<string, boolean>>): Promise<void> { return this.setUp.applyPanes(changed); }
  radio(): Promise<void> { return this.setUp.radio(); }
  applyRadio(mode: string): Promise<void> { return this.setUp.applyRadio(mode); }
  answerRadio(): Promise<void> { return this.setUp.answerRadio(); }

  /** Apps the App step found that may take the screen from ours, for Done (AppResult). */
  private otherLaunchers?: string[];
  /** The newer Glassworks the install or the App step found and kept, for Done (AppResult). The registry keeps it over a reload. */
  keptNewer?: string;
  /** The app install this set-up follows, for Done. The registry keeps it over a reload. */
  appInstall?: AppInstall;

  /** Done, with the backup to download when this tab's run saved one. */
  finish(): void {
    const run = ++this.doneRuns;
    const ip = this.steps.ip ?? this.setUp.ip;
    const last = this.steps.last;
    this.dispatch({
      type: 'done', done: {
        title: t('done.title'),
        // as the app said last: read again, and live, once the hand-off is through
        ...(last ? { ha: doneHa(last) } : !ip && !this.setUp.wifiSsid ? { ha: { left: 'wifi' as const } } : {}),
        backup: this.s.backup && describeBackup(this.s.backup),
        ...(this.otherLaunchers?.length ? { otherLaunchers: this.otherLaunchers } : {}),
        ...(this.keptNewer ? { keptNewer: this.keptNewer } : {}),
        ...(this.appInstall?.homeLeft ? { homeLeft: this.appInstall.homeLeft } : {}),
        ...(this.fastStart ? { fastStart: this.fastStart } : {}),
      },
    });
    void this.readUpdates(run);
    void this.checkFastStart();
    void this.handOff(ip, run);
  }

  /** Each Done counts up: a read or a pairing that an earlier Done started lands on that Done only. */
  private doneRuns = 0;
  private current(run: number): boolean { return run === this.doneRuns && !this.closed && this.s.screen === 'done'; }

  /** Done's Updates line (issue 422): read back from the device, whatever route led to Done. */
  private async readUpdates(run: number): Promise<void> {
    const p = this.panel;
    if (!p) return;
    const u = await this.standard.updates(p, this.lid());
    this.ui.note(u.log);
    const d = this.s.done;
    if (!d || !this.current(run)) return;
    this.dispatch({ type: 'done', done: { ...d, updates: this.standard.silent[u.state], updatesState: u.state } });
  }

  /** The job that has Android prepare the app for a fast start (issue 4769), and what Kiln knows of it so far. */
  private fastJob?: FastStartJob;
  private fastStart?: FastStartState;
  /** The serial of the device the job is on. Compared here only: never logged, shown, saved or sent. */
  private fastSerial?: string;
  private startJob(started: FastStartJob | undefined, again = false): void {
    this.earlier = undefined;
    // where Kiln can never tell, Done says nothing of it, not even while the job runs
    const job = started && canJudge(started) ? started : undefined;
    if (started && !job) this.ui.note(`fast start: not checked (no good value is known for Android API ${started.sdk}, ${started.isa ?? 'processor type unknown'})`);
    this.fastJob = job;
    this.fastSerial = job && this.panel && usbSerial(this.panel);
    this.fastStart = job && { state: 'checking', ...(again ? { again: true as const } : {}) };
  }

  /** What the session before this one knew of a job (the registry hands it on), until the device says whether it is that one. */
  private earlier?: KeptFastStart;
  get keptFastStart(): KeptFastStart | undefined {
    return this.fastJob && this.fastStart ? { job: this.fastJob, start: this.trying ?? this.fastStart, serial: this.fastSerial } : this.earlier;
  }
  set keptFastStart(k: KeptFastStart | undefined) { this.earlier = k; }
  /**
   * The job of the session before goes on here only for the device it is on: the same serial, or, where one of the two has
   * none, the person's word that it is the same (`said`). For any other device, Done says nothing of it.
   */
  private takeEarlier(serial: string | undefined, said = false): void {
    const k = this.earlier;
    this.earlier = undefined;
    if (!k || this.fastJob || (serial && k.serial ? serial !== k.serial : !said)) return;
    this.fastJob = k.job;
    this.fastStart = k.start;
    this.fastSerial = k.serial ?? serial;
  }
  private showFastStart(f: FastStartState): void {
    this.fastStart = f;
    if (this.s.screen === 'done' && this.s.done && !this.closed) this.dispatch({ type: 'done', done: { ...this.s.done, fastStart: f } });
  }

  /**
   * Done's Optimized line: waits for the job, then reads what Android really prepared. Read-only, one look per job, and
   * nothing but the block depends on it: a device unplugged meanwhile is one Kiln couldn't check. Leaving Done stops it, and
   * the next Done goes on with it.
   */
  private async checkFastStart(): Promise<void> {
    const job = this.fastJob, was = this.fastStart;
    if (!job || was?.state !== 'checking' || this.checkingStart === job || this.trying) return;
    this.checkingStart = job;
    const waiting = () => !this.closed && this.s.screen === 'done' && this.fastJob === job;
    try {
      const p = this.panel;
      const r = p ? await readFastStart(p, job, { sleep: this.sleep, going: waiting }) : { state: 'unknown' as const, log: 'fast start: couldn\'t check (the device isn\'t connected)' };
      if (!waiting()) return;
      this.ui.note(r.log);
      this.showFastStart({ ...was, state: r.state, ...('why' in r && r.why ? { why: r.why } : {}) });
    } finally {
      if (this.checkingStart === job) this.checkingStart = undefined;
    }
  }
  private checkingStart?: FastStartJob;

  /**
   * Done's one more try, after a sure `no`: the same job again, once, and only from this click. It never goes through
   * click(): a device that stalls here must not keep Undo, or any other button, from working. Every command has its time
   * limit, and none is sent once the person has left Done.
   */
  async tryFastStart(): Promise<void> {
    const { fastJob: job, fastStart: was, panel: p } = this;
    if (this.running || this.trying || !job || was?.state !== 'no' || was.again) return;
    const here = () => !this.closed && this.s.screen === 'done';
    this.trying = was;
    this.showFastStart({ state: 'checking', again: true });
    try {
      const again = p && await compileInBackground(new Steps(p, (step, detail) => this.ui.note(step || `  ${detail}`)), job.app, job,
        (starts) => {
          if (!here()) return AbortSignal.abort(new Error('the person went on first'));
          if (starts) this.trying = { state: 'unknown', again: true }; // from here on it may run, whether or not its answer comes
          return this.lid();
        });
      if (this.fastJob !== job) return; // another install, meanwhile
      if (again) this.startJob(again, true);
      // left before it could start: the try is still there
      else this.showFastStart(here() ? { state: 'unknown', again: true } : this.trying);
    } finally {
      this.trying = undefined;
    }
    if (here()) void this.checkFastStart();
  }
  /** That try is being started: what a Done after this one goes on with. What this one said before it, until it may have started. */
  private trying?: FastStartState;

  /**
   * The hand-off to the device's own setup page (#34): a page on https can't reach the device's http, so Done gives
   * its address. Only for an app that has the page, which `pairing.arm` shows: it answers, and opens pairing for 30
   * minutes, so the page pairs even once Home Assistant has the device.
   */
  private async handOff(ip: string | undefined, run: number): Promise<void> {
    // The link is the address in the device's reply, not the one Done had: it can change in between (DHCP).
    const now = ip ? (await this.steps.armPairing())?.ip : undefined;
    // only the Done still current, and still on screen, lets go of the channel: a later set-up may be using it
    if (run !== this.doneRuns || this.s.screen !== 'done') return;
    this.steps.close();
    const d = this.s.done;
    if (!d || !this.current(run)) return;
    const { last } = this.steps;
    if (now || last) this.dispatch({ type: 'done', done: { ...d, ...(now ? { managePage: `http://${now}:8099/` } : {}), ...(last ? { ha: doneHa(last) } : {}) } });
    if (last) await this.followHa(run);
  }

  /**
   * Done's Home Assistant line, live: ticks itself once Home Assistant adds the device, or the person signs in. On a channel
   * of its own, since the app restarts for a new display mode when set-up's closes. Only while something is left there.
   */
  private async followHa(run: number): Promise<void> {
    await this.steps.follow((st) => {
      const d = this.s.done;
      if (!d || !this.current(run)) return false;
      const ha = doneHa(st);
      if (JSON.stringify(ha) !== JSON.stringify(d.ha)) this.dispatch({ type: 'done', done: { ...d, ha } });
      return !!ha.left;
    });
  }

  /** Done's download: only the wizard's install session has backups. */
  async downloadBackup(): Promise<void> {}

  /** Done and the error screen offer a way back: the frame's own here, when it has one (a device frame's page). */
  get canUndo(): boolean { return !!this.sd.wayBack; }
  /** The way back, from Done or an error. */
  undo(): Promise<void> { this.sd.wayBack?.(); return Promise.resolve(); }
  /** Open Undo directly on the factory-reset depth (e.g. finishing a waiting factory reset). */
  undoFactory(): Promise<void> { return this.undo(); }
}
