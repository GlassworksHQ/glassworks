// An Android device over USB debugging, outside React (issue 621): the engine's flow for a UsbFrame (kiln-core usb.ts).
// The person plugs it in with debugging still off, so Kiln names it from WebUSB (the frame's identifyUsb) or asks for
// the brand; shows that brand's steps to turn on USB debugging; connects over adb (Allow on the device, asked again
// while it refuses: adbAsk.ts); reads it (the frame's plan, nothing written); then installs and grants, reading each
// grant back, and hands the device to the standard flow. Undo removes the app.
//
// The APK: with ?apk=release, the newest release of the frame's line (its installer.json `device.apk`), checked against
// its .sha256 (release/apk.ts, as the device flows do); with ?apk=local, a file picked on this computer. Without either
// the page stays locked until the frame's frame.json makes it installable (usbOpen). The first screen downloads the
// line's default ABI (`device.apk.abi`) before Kiln can read the device; once it can, a device that runs another of the
// frame's ABIs (frame.json `abis`) gets that build from the same release, before anything is written (issue 700).
import { UndoMeasurement } from '../report/undo';
import type { PanelShell } from '@glassworks/adb';
import { AdminKept, apkPackage, limitReads } from '@glassworks/app-adb';
import { OwnFrameRefused, Refused, cap, type OwnFrame, type Said, type UsbApp, type UsbFrame, type UsbHand, type UsbIdentified, type UsbInstalled, type UsbPhase, type UsbGrant, type UsbPlan, type UsbSilentUpdates, type UsbUndoLeft } from '@glassworks/kiln-core';
import { FRAMES } from '../frames/catalog';
import { askAdb, nothingPicked } from './adbAsk';
import { kilnText as t } from '../i18n/kiln';
import { appFailure, InstallMeasurement, UsbDisconnectedError, usbFailure, type UsbInstallStage } from '../report/installs';
import type { Stop } from '../report/tries';
import { detectWrongFrame } from '../standard/detectFrame';
import type { DeviceProgress } from './imageSession';
import { NoRelease, apkAbi, apkMode, installable, releaseApk, type ApkFrom, type ListedRelease, type ReleaseApk, type ReleaseLine } from '../release/apk';
import { within } from './imageSession';

/** How long one read over adb may stay silent before Kiln stops it with Try again (the engine's stall watchdog). */
export const USB_READ_MS = 30_000;

/** The page is everyone's once the frame's frame.json makes it installable (release/apk.ts `installable`). */
export const usbOpen = (f: Pick<UsbFrame, 'id'>) => { const d = FRAMES.find((x) => x.id === f.id); return !!d && installable(d); };

/** Device (find, named, brand), Connect (debug, allow), Install (working), Done; `off` without ?apk=…. */
export type UsbScreen = 'off' | 'find' | 'named' | 'brand' | 'debug' | 'allow' | 'working' | 'done' | 'error';

export type Flow = 'install' | 'undo';

/** The APK the tester picked: what the screen shows of it. The bytes stay in the session. */
export interface PickedApk { name: string; size: number; sha256: string; package?: string; error?: string }

/** What WebUSB says about a device that has no adb yet. */
export interface UsbFacts { vendorId: number; productName?: string }

export type UsbResult = { flow: 'install'; installed: UsbInstalled } | { flow: 'undo'; removed: UsbApp[]; restored?: string[]; left?: UsbUndoLeft[] };

export interface UsbState {
  screen: UsbScreen;
  /** An earlier page load wrote to the device (its `progress` says): an install or undo there didn't finish. */
  changed?: boolean;
  flow: Flow;
  apk?: PickedApk;
  /** With the APK from the release: where its download is. */
  release?: ReleaseApk;
  /** what Kiln can say about the device: from USB, the person's pick, then adb's read */
  identified?: UsbIdentified;
  /** the USB product name, when it said something */
  usbName?: string;
  /** the brand screen's choice before Continue; `other`: Android's general steps */
  brand?: string | 'other';
  /** where the brand screen's Back goes */
  brandFrom?: UsbScreen;
  /** where the debugging steps' Back goes: the brand list when a brand was picked there, else the named device */
  stepsFrom?: 'brand' | 'named';
  /** the browser's device list is open (the unclaimed device, or its adb interface and Allow) */
  finding?: boolean;
  findError?: string;
  connecting?: boolean;
  connectError?: string;
  /** read-only: what the device is, before anything is written */
  plan?: UsbPlan;
  /** the recipe's phases so far, the last one now */
  phases: UsbPhase[];
  /** each grant, read back from the device, once the recipe has them */
  granted?: { grants: UsbGrant[]; silentUpdates: UsbSilentUpdates };
  result?: UsbResult;
  /** a command that changes the device has had no answer for a while: it may ask something, or the cable may be out */
  slow?: boolean;
  /** Undo waits for someone to do this on the device */
  hand?: UsbHand;
  error?: string;
  /** the error as it was thrown, when `error` says it in Kiln's own words: for the details */
  raw?: string;
  /** false: another APK file wouldn't help */
  otherApk?: false;
  /** Undo stopped because nobody turned the app's device admin off */
  adminKept?: boolean;
  /** what the error was a stop of, for its private report */
  stopped?: Stop;
  /** the device runs an Android that takes the release's build for older ones (UsbFrame `apk.older`) */
  older?: boolean;
  /** the device has a frame of its own: the error screen sends the person to its page */
  own?: OwnFrame;
  log: string[];
}

/** The device over adb; `close` lets go of its USB link (Panel has it). */
export type Device = PanelShell & { close?(): Promise<void> };

export interface UsbDeps {
  frame: UsbFrame;
  /** WebUSB's device list with no filter. Called inside the click, before any await. */
  findUsb(): Promise<UsbFacts>;
  /** The adb interface: the browser's list, then Allow on the device. Called inside the click. */
  connect(): Promise<Device>;
  /**
   * The device `connect` picked, again with no list, after it refused this browser's key (Allow not tapped yet, or
   * adbd not ready): Kiln asks again every 5 s (adbAsk.ts). Without it, a refusal ends the connect.
   */
  reopen?(o?: { authMs?: number }): Promise<Device>;
  /** Whether the last `connect` picked a device, so its refusal came from the device. */
  picked?(): boolean;
  sleep?: (ms: number) => Promise<void>;
  homeTimeoutMs?: number;
  setupTries?: number;
  /** The APK from the newest release of the frame's line, through Refract; without it, a file the tester picks. */
  release?: typeof fetch;
  /**
   * The install is through: the standard flow takes the device from here (its App step first, issue 621), so the install
   * doesn't hand over to the app's setup page. The session lets go of the device and keeps the result for Done's lines.
   */
  handOver?(device: Device, installed: UsbInstalled): void;
  /** Where an install or undo got to, kept across page loads (device/imageSession.ts `DeviceProgress`). */
  progress?: DeviceProgress;
  /** How long one read over adb may stay silent (USB_READ_MS) */
  readMs?: number;
  /** How long a command that changes the device goes without an answer before the page says so (app-adb SLOW_MS) */
  slowMs?: number;
}

/** Whether the page is on and where its APK comes from (release/apk.ts `apkMode`). */
export const usbMode = (search: string, demosOn: boolean, demos: readonly string[], open: boolean) => apkMode(search, demosOn, demos, open);

const hex = (b: ArrayBuffer) => [...new Uint8Array(b)].map((x) => x.toString(16).padStart(2, '0')).join('');
const cancelled = (e: unknown) => (e as { name?: string } | undefined)?.name === 'NotFoundError';

export class UsbSession {
  readonly undoStats = new UndoMeasurement();
  state: UsbState;
  private listeners = new Set<() => void>();
  private apk?: Uint8Array;
  /**
   * The adb connection, kept only while it is known to work: from Allow through a run, and after a refusal (the
   * device answered). Done and any other failure let it go, since the cable may be out by then and Panel can't
   * reconnect: the next run asks the browser for the device again, inside its click.
   */
  private device?: Device;
  private picks = 0;
  private activeStats?: InstallMeasurement;
  /**
   * With the APK from the release: the line and ABI of the one `apk` holds, its download, and each line's release as
   * first listed. Only one whose APK the checks took stays listed, so Try again looks up the others anew.
   */
  private releaseAbi?: string;
  private releaseLine?: string;
  private releaseReady?: ReleaseApk;
  private readonly listed = new Map<string, ListedRelease>();

  constructor(private readonly d: UsbDeps, on: boolean) {
    this.state = { screen: on ? 'find' : 'off', flow: 'install', phases: [], log: [], ...(d.release ? { release: { state: 'waiting' } } : {}), ...(on && d.progress?.get() ? { changed: true } : {}) };
  }

  get from(): ApkFrom { return this.d.release ? 'release' : 'local'; }

  /** The frame this session installs. */
  get frame(): UsbFrame { return this.d.frame; }

  subscribe = (l: () => void) => { this.listeners.add(l); return () => { this.listeners.delete(l); }; };
  get = () => this.state;
  private set(patch: Partial<UsbState>) {
    this.state = { ...this.state, ...patch };
    for (const l of this.listeners) l();
  }
  private log = (step: string, detail?: string) => this.set({ log: [...this.state.log, step || `  ${detail}`].slice(-400) });

  /** The APK file, hashed so the tester can match it to the build they meant. Only the latest pick counts. */
  async pickApk(name: string, data: Uint8Array | Promise<Uint8Array>): Promise<void> {
    const pick = ++this.picks;
    this.apk = undefined;
    this.set({ apk: undefined });
    let bytes: Uint8Array;
    try { bytes = await data; } catch (e) {
      if (pick === this.picks) this.set({ apk: { name, size: 0, sha256: '', error: t('app.apk.unreadable', { reason: (e as Error).message }) } });
      return;
    }
    const apk = await this.checkApk(name, bytes);
    if (pick !== this.picks) return;
    this.apk = apk.error ? undefined : bytes;
    this.set({ apk });
  }

  /** What an APK file is, and `error` when it isn't one of the frame's apps. Keeps nothing of it. */
  private async checkApk(name: string, bytes: Uint8Array): Promise<PickedApk> {
    const sha256 = hex(await crypto.subtle.digest('SHA-256', bytes as Uint8Array<ArrayBuffer>));
    let pkg: string | undefined, error: string | undefined;
    try { pkg = await apkPackage(bytes); } catch (e) { error = (e as Error).message; }
    if (pkg && !this.d.frame.apps.some((a) => a.package === pkg)) error = t('usb.apk.notApp', { pkg, app: this.d.frame.app });
    return { name, size: bytes.length, sha256, package: pkg, ...(error ? { error } : {}) };
  }

  /**
   * The newest release's APK of the frame's line, checked against its .sha256, then as a picked file is. Starts once, when
   * the first screen shows; again only after no release or an error (Try again).
   */
  async loadRelease(): Promise<void> {
    const r = this.state.release;
    if (!this.d.release || !r || !['waiting', 'none', 'error'].includes(r.state)) return;
    try {
      // only GitHub's own SHA-256 of the APK, never the .sha256 Refract serves beside it, as the wizard's (wizard/assets.ts)
      const { bytes, ready, release } = await releaseApk(this.d.frame.apk as ReleaseLine, this.d.release, (release) => this.set({ release }), { requireDigest: true });
      this.log(`${ready.name} from ${ready.tag}: SHA-256 ${ready.sha256}, as the release publishes it`);
      await this.pickApk(ready.name, bytes);
      const { line, abi } = this.d.frame.apk;
      this.releaseAbi = this.apk ? abi : undefined;
      this.releaseLine = this.apk ? line : undefined;
      this.releaseReady = this.apk ? ready : undefined;
      if (this.apk) this.listed.set(line, release); else this.listed.delete(line);
      // an APK the checks refuse is an error of the release, so Try again can fetch a fixed one
      const refused = this.state.apk?.error;
      this.set({ release: refused ? { state: 'error', why: t('app.release.refused', { reason: refused }, ['reason']) } : ready });
    } catch (e) {
      const why = (e as Error).message;
      if (!(e instanceof NoRelease)) this.log(`The release's APK: ${why}`);
      this.set({ release: e instanceof NoRelease ? { state: 'none' } : { state: 'error', why } });
    }
  }

  /** Why the person can't go on from the device screen yet, or undefined. */
  blocked(): string | undefined {
    if (this.state.flow === 'undo') return undefined;
    const r = this.state.release;
    if (this.state.apk?.error) return r ? t('app.release.apkRefused', { the: this.d.frame.the, reason: this.state.apk.error }, ['reason']) : t('app.blocked.otherFile', { reason: this.state.apk.error }, ['reason']);
    if (this.apk) return undefined;
    if (!r) return t('app.blocked.apk');
    if (r.state === 'none') return t('usb.release.none');
    if (r.state === 'error') return t('app.release.error');
    return t('app.release.downloading');
  }

  /** Must run inside the click: the browser's list opens before the first await. */
  async find(): Promise<void> {
    if (this.state.finding) return;
    const req = this.d.findUsb();
    this.set({ finding: true, findError: undefined });
    try {
      const usb = await req;
      const identified = this.d.frame.identifyUsb(usb);
      const name = usb.productName?.trim();
      this.set({ finding: false, identified, ...(name ? { usbName: name } : {}), screen: identified.pick ? 'brand' : 'named', brand: identified.brand?.id, brandFrom: 'find' });
    } catch (e) {
      this.set({ finding: false, findError: cancelled(e) ? t('usb.find.nothingPicked', { the: this.d.frame.the }) : (e as Error).message });
    }
  }

  /** The brand screen, from "Not right?", "Different on yours?" or a device Kiln can't name. */
  brands() { this.set({ screen: 'brand', brand: this.state.identified?.brand?.id, brandFrom: this.state.screen }); }
  /** Back from the brand screen, to where it was opened (the first screen when Kiln couldn't name the device). */
  back() { this.set({ screen: this.state.brandFrom ?? 'find' }); }
  pickBrand(brand: string | 'other') { this.set({ brand }); }
  /** Continue on the brand screen: that brand's steps. */
  chooseBrand() {
    const b = this.state.brand;
    if (!b) return;
    this.set({ identified: this.d.frame.identifyPicked(b === 'other' ? undefined : b), screen: 'debug', stepsFrom: 'brand' });
  }

  /** Continue on the named screen. */
  toSteps() { if (!this.blocked()) this.set({ screen: 'debug', stepsFrom: 'named' }); }

  /** Back from the named screen to the first one: the device picked goes, and Find asks the browser's list again. */
  restart() { if (this.state.finding) return; this.release(); this.set({ ...this.heldRelease(), screen: 'find', identified: undefined, usbName: undefined, brand: undefined, stepsFrom: undefined, findError: undefined }); }

  /** Back from the steps, to the screen that led there: the brand list, or the device Kiln named. */
  backFromSteps() { this.set({ screen: this.state.stepsFrom ?? (this.state.identified?.pick ? 'brand' : 'named') }); }

  /** Back from Tap Allow to the steps, once the ask has stopped (a refusal, nothing picked): not while it still waits for the tap. */
  backToSteps() { if (!this.state.connecting && this.state.screen === 'allow') this.set({ screen: 'debug', connectError: undefined }); }

  /** From the first screen: undo an install (or back to installing). Undo needs USB debugging too, so the same steps follow. */
  setFlow(flow: Flow) {
    if (flow === 'install') this.undoStats.leave();
    this.set({ flow });
  }

  /** Lets go of the device's USB link (a new session replaces this one, or the run ended). */
  close() {
    this.activeStats?.abandonCurrent('leftFlow');
    this.undoStats.leave();
    this.release();
  }

  private release() {
    const d = this.device;
    this.device = undefined;
    void d?.close?.().catch(() => {});
  }

  /** The download of the APK Kiln holds, in place of what became of one for an earlier device (none, or refused). */
  private heldRelease(): Pick<UsbState, 'release'> { return this.releaseReady ? { release: this.releaseReady } : {}; }

  /** Undo from Done: Kiln let go of the device there, so this asks for it again. Must run inside the click. */
  async undoFromDone(): Promise<void> {
    this.set({ flow: 'undo' });
    await this.connect();
  }

  /**
   * "It's on", or Try again: the adb interface and Allow, then read the device, then install or undo.
   * Must run inside the click. A device kept after a refusal is used again, without the list. One that refuses this
   * browser's key is asked again, with no list and no click (adbAsk.ts).
   */
  async connect(): Promise<void> {
    if (this.state.connecting || this.state.screen === 'working') return;
    if (this.state.flow === 'undo') this.undoStats.begin(this.frame.id, 'remove');
    const kept = this.device;
    const { reopen, picked } = this.d;
    const asking = kept ? Promise.resolve({ panel: kept }) : askAdb({
      request: () => this.d.connect(), ...(reopen ? { reopen: (o) => reopen.call(this.d, o) } : {}), ...(picked ? { picked: () => picked.call(this.d) } : {}),
    }, {
      // each try waits for Allow as long as the window has left, as the first one does: a deadline would close the
      // device and redraw its dialog under the person's finger
      authMs: this.frame.prepared ? 15_000 : Number.POSITIVE_INFINITY, sleep: this.d.sleep ?? ((ms) => new Promise<void>((r) => setTimeout(r, ms))),
      onWait: (why) => this.log('', `${cap(this.d.frame.the)} didn't let this browser in yet (${why}). Asking again in 5 s.`),
    });
    this.set({ ...this.heldRelease(), screen: 'allow', connecting: true, connectError: undefined, error: undefined });
    const asked = await asking;
    if (!asked.panel) {
      const e = asked.last;
      this.undoStats.fail(e);
      this.set({ connecting: false, connectError: nothingPicked(e) && !asked.picked ? (this.frame.prepared ? t('usb.allow.nothingPickedPaired', { the: this.frame.the }) : t('usb.allow.nothingPicked', { the: this.frame.the })) : (e as Error).message });
      return;
    }
    this.device = asked.panel as Device;
    this.set({ connecting: false });
    await (this.state.flow === 'undo' ? this.undo() : this.install());
  }

  private async checkedDevice(): Promise<Device> {
    const device = this.device;
    if (!device) throw new UsbDisconnectedError(t('usb.error.noPanel'));
    const wrong = await detectWrongFrame(device, this.d.frame.id, AbortSignal.timeout(this.d.readMs ?? USB_READ_MS));
    if (device !== this.device) throw new UsbDisconnectedError(t('usb.error.disconnected'));
    if (wrong) {
      const route = wrong.hasGlassworks ? `${wrong.route}/set-up` : wrong.route;
      throw new OwnFrameRefused(
        { frame: wrong.id, name: wrong.name, route, hardware: '' },
        /^[aeiou]/i.test(wrong.name) ? t('usb.error.ownFrameAn', { name: wrong.name, route }) : t('usb.error.ownFrame', { name: wrong.name, route }),
      );
    }
    return device;
  }

  private async install(): Promise<void> {
    await this.work(async (stats, setStage) => {
      setStage('check');
      const device = await this.checkedDevice();
      if (stats.active && !stats.hasVersion) await stats.readUsbVersion(device);
      if (this.d.release) await this.releaseFor(device, this.d.release, () => { setStage('download'); });
      const apk = this.apk;
      if (!apk || device !== this.device) throw new UsbDisconnectedError(t('usb.error.interrupted'));
      setStage('plan');
      const shell = this.limited(device);
      const plan = await this.d.frame.plan(shell, apk);
      if (device !== this.device) throw new UsbDisconnectedError(t('usb.error.disconnected'));
      stats.usbDevice(plan.device);
      this.set({ plan, identified: plan.identified });
      setStage('install');
      this.d.progress?.set({ at: 'written' }); // from here on: the checks before it wrote nothing
      const installed = await this.d.frame.install(shell, {
        apk, onStep: this.log, sleep: this.d.sleep, homeTimeoutMs: this.d.homeTimeoutMs, setupTries: this.d.setupTries,
        // the standard flow sets it up next, over this USB: no hand-over to its setup page
        ...(this.d.handOver ? { handoff: false } : {}),
        onPhase: (p) => {
          const next = [...this.state.phases, p];
          const at = appFailure(next);
          stats.progress(at.phase, at.last);
          this.set({ phases: next, ...(p.step === 'granted' ? { granted: { grants: p.grants, silentUpdates: p.silentUpdates } } : {}) });
        },
      });
      return { flow: 'install', installed };
    });
  }

  /**
   * With the APK from the release: the build for this device's Android and for the ABIs it runs
   * (`ro.product.cpu.abilist`, preferred first), when the first screen's download isn't that. Another ABI comes from the
   * release that download came from, an older Android's build from its own line. Reads only, each read bounded.
   */
  private async releaseFor(p: Device, fetching: typeof fetch, onDownload?: () => void): Promise<void> {
    const read = async (prop: string) => (await within(p, `getprop ${prop}`, this.d.readMs ?? USB_READ_MS, cap(this.d.frame.the))).out;
    const { apk, app, short, the } = this.d.frame;
    const sdk = apk.older ? Number.parseInt((await read('ro.build.version.sdk')).trim(), 10) : NaN;
    const older = apk.older && sdk >= apk.older.apis.min && sdk <= apk.older.apis.max ? apk.older.line : undefined;
    const line = older ?? apk.line;
    this.set({ older: !!older });
    const abis = (await read('ro.product.cpu.abilist')).split(',').map((a) => a.trim()).filter(Boolean);
    const ships = FRAMES.find((x) => x.id === this.d.frame.id)?.abis ?? [];
    const abi = apkAbi(abis, ships);
    if (!abi) {
      if (abis.length && ships.length) throw new Refused(t('usb.refused.abi', { short: this.d.frame.short, abis: abis.join(', '), app: this.d.frame.app, ships: ships.join(' and ') }));
      return; // the recipe reads the device itself, and says what it can't take
    }
    if (abi === this.releaseAbi && line === this.releaseLine && this.apk) return;
    onDownload?.();
    this.log(`${cap(this.d.frame.the)} runs ${older ? `Android ${this.d.frame.androidName(sdk)} on ` : ''}${abis.join(', ')}: the ${older ? 'legacy' : 'release\'s'} ${abi} build`);
    const listed = this.listed.get(line);
    const got = await releaseApk({ line: line as ReleaseLine['line'], abi, ...(listed ? { from: listed } : {}) }, fetching, (release) => { this.set({ release }); }, { requireDigest: true }).catch((e: unknown) => {
      this.listed.delete(line);
      if (!(e instanceof NoRelease)) throw e;
      this.set({ release: { state: 'none' } });
      if (older) throw new Refused(t('usb.refused.older', { app, version: this.d.frame.androidName(sdk) }));
      throw new Refused(`${app} ${listed?.version ?? ''} has no ${abi} build, which this ${short} needs.`.replace('  ', ' '));
    });
    const { bytes, ready, release } = got;
    this.log(`${ready.name} from ${ready.tag}: SHA-256 ${ready.sha256}, as the release publishes it`);
    const picked = await this.checkApk(ready.name, bytes);
    if (picked.error || !picked.package) {
      // the APK from before stays, so Try again is open, and looks this line's release up anew
      this.listed.delete(line);
      const why = picked.error ? t('usb.refused.release', { abi, the, reason: picked.error }, ['reason']) : t('usb.refused.unreadable', { abi, the });
      this.set({ release: { state: 'error', why } });
      throw new Refused(why);
    }
    this.picks++;
    this.apk = bytes;
    this.listed.set(line, release);
    this.releaseAbi = abi;
    this.releaseLine = line;
    this.releaseReady = ready;
    this.set({ apk: picked, release: ready });
  }

  /** The device for one run: its reads can't wait for ever, and a write that takes long says so on screen. */
  private limited(p: Device): PanelShell {
    return limitReads(p, { readMs: this.d.readMs ?? USB_READ_MS, slowMs: this.d.slowMs, onSlow: (slow) => { if (this.device === p) this.set({ slow }); } });
  }

  private async undo(): Promise<void> {
    await this.work(async () => {
      const device = await this.checkedDevice();
      this.d.progress?.set({ at: 'written' });
      this.undoStats.progress('remove', 'connected');
      const { removed, restored, left } = await this.d.frame.undo(this.limited(device), {
        onStep: (step, detail) => {
          if (/^(Removing|Restoring) /.test(step)) this.undoStats.progress('remove', 'written');
          this.log(step, detail);
        }, sleep: this.d.sleep, onHand: (hand) => { this.set({ hand }); },
      });
      return { flow: 'undo', removed, ...(restored && restored.length > 0 ? { restored } : {}), ...(left && left.length > 0 ? { left } : {}) };
    });
  }

  private async work(
    run: (stats: InstallMeasurement, setStage: (stage: UsbInstallStage) => void) => Promise<UsbResult>,
  ): Promise<void> {
    if (this.state.screen === 'working') return;
    const stats = new InstallMeasurement();
    let stage: UsbInstallStage = 'check';
    if (this.state.flow === 'install') {
      stats.begin(this.frame.id, false, 'connect', 'connected');
      this.activeStats = stats;
    }
    this.set({ screen: 'working', older: undefined, slow: undefined, phases: [], granted: undefined, result: undefined, error: undefined, raw: undefined, otherApk: undefined, adminKept: undefined, own: undefined });
    try {
      const result = await run(stats, (next) => {
        stage = next;
        stats.progress(next === 'download' ? 'download' : next === 'install' ? 'app' : 'connect', 'connected');
      });
      if (result.flow === 'install') stats.success();
      else if (result.left?.length) this.undoStats.fail(undefined, {}, 'verify');
      else this.undoStats.finish('removed');
      this.d.progress?.set(undefined);
      if (result.flow === 'install' && this.d.handOver && this.device) {
        // the standard flow has the device from here; this page, opened again, starts from its first screen
        const device = this.device;
        this.device = undefined;
        this.set({ screen: 'find', changed: undefined, result, phases: [] });
        this.d.handOver(device, result.installed);
        return;
      }
      this.release();
      this.set({ screen: 'done', changed: undefined, result });
    } catch (e) {
      if (stats.active && !stats.hasVersion && this.device && !(e instanceof OwnFrameRefused)) {
        await stats.readUsbVersion(this.device);
      }
      if (this.state.flow === 'undo') this.undoStats.fail(e, { connection: this.device });
      const { phase, code, last } = usbFailure(stage, this.state.phases, e, this.state.release?.state === 'none');
      const stopped = stats.fail(phase, code, last, undefined, e, { connection: this.device });
      if (e instanceof OwnFrameRefused) {
        const device = this.device;
        this.device = undefined;
        try {
          await device?.close?.();
        } catch {
          this.set({ screen: 'error', stopped, error: t('usb.error.release') });
          return;
        }
        this.d.progress?.set(undefined);
      } else if (!(e instanceof Refused)) this.release();
      this.log('Stopped');
      this.log('', (e as Error).message);
      const { said } = e as { said?: Said };
      const why = e instanceof Refused ? (said ? t(`usb.refused.why.${said.code}`, said.args) : e.why) : undefined;
      this.set({ screen: 'error', stopped, error: why === undefined ? (e as Error).message : t('usb.refused.nothing', { why }, ['why']),
        ...(said && { raw: (e as Error).message }), ...(said && !/^other(?!Page)/.test(said.code) && { otherApk: false }),
         adminKept: e instanceof AdminKept, ...(e instanceof OwnFrameRefused ? { own: e.own } : {}) });
    } finally {
      if (this.activeStats === stats) this.activeStats = undefined;
    }
  }
}
