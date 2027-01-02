// Separate from support. No report id, session key, device name, technical log or browser information.
import { INSTALLERS } from '@glassworks/frames/catalog';
import { AdbAuthTimeout, AdbBusy, type PanelShell } from '@glassworks/adb';
import {
  AssetError,
  LayoutMismatch,
  LoaderNotStarted,
  LoaderStopped,
  OwnFrameRefused,
  ProxyError,
  readFirmwareVersion,
  Refused,
  SerialStopped,
  StartupUnconfirmed,
  WrongImage,
  type LoaderStopWhy,
  type SerialStopWhy,
} from '@glassworks/kiln-core';
import {
  abandonReasons,
  firmwareFromPackage,
  firmwareFromVendorProp,
  firmwareVersion,
  osBuild,
  usbVersion,
  usbVersionProp,
  versionSources,
  errors,
  kilnBuildTime,
  stepFits,
  timeBucket,
  validOutcome,
  type AbandonReason,
  type ApkAbi,
  type ApkLine,
  type InstallPhase,
  type InstallStep,
  type Milestone,
  type Outcome,
  type UndoOutcome,
} from '../../../../../gather/worker/public/install-stats.mjs';
import { nothingPicked } from '../device/adbAsk';
import { KeyBlocked } from '../device/usbKey';
import { NoRelease } from '../release/apk';
import { usbRefusal } from '../wizard/explain';
import type { WizardState } from '../wizard/state';
import { IS_BETA_BUILD, KILN_BUILD } from '../basePath';
import { errorDetail, type ErrorContext } from './errorDetail';
import { gatherService } from './gatherService';
import { clientSystem } from './system';
import { firstClosedList, forgetTries, noteFinish, noteStop, timesForgotten, tryOf, type Stop, type TryRange } from './tries';

const preference = 'kiln:share-install-counts:v1';
// If storage becomes read-only, an opt-out still takes effect for this page.
let unsavedOptOut = false;
export function sharesInstalls() {
  if (unsavedOptOut) return false;
  try {
    const saved = localStorage.getItem(preference);
    return saved === null || saved === 'yes';
  } catch {
    return false;
  }
}
export function shareInstalls(yes: boolean) {
  const value = yes ? 'yes' : 'no';
  if (!yes) forgetTries();
  try {
    localStorage.setItem(preference, value);
    if (localStorage.getItem(preference) === value) {
      unsavedOptOut = false;
      return true;
    }
  } catch {
    /* No change can enable sharing if it could not be saved. */
  }
  unsavedOptOut = true;
  return false;
}

/** The choice was made in another tab (a `storage` event): an opt-out there forgets this page's tries as well. */
export function choiceElsewhere(event: Pick<StorageEvent, 'key'>): void {
  if ((event.key === null || event.key === preference) && !sharesInstalls()) forgetTries();
}

export function failureReason(code: string | undefined) {
  return code && Object.hasOwn(errors, code) ? code : 'other';
}

export type WizardBootStage = 'key' | 'boot' | 'reconnect' | 'waitAdb';

/** Thrown when an active USB/ADB connection disappears during a USB install step. */
export class UsbDisconnectedError extends Error {}

const LOADER_STOPS: Record<LoaderStopWhy, string> = {
  android: 'stillAndroid',
  silent: 'usbSilent',
  garbled: 'usbGarbled',
  refused: 'loaderRefused',
  lost: 'usbLost',
  warm: 'loaderRefused',
  notPicked: 'usbNotPicked',
};

/** The reasons the statistics have already; the error's own sentence tells the causes apart. */
const SERIAL_STOPS: Record<SerialStopWhy, string> = {
  nothing: 'usbSilent',
  unreadable: 'usbGarbled',
  started: 'usbSilent',
  passed: 'usbSilent',
  held: 'usbClaimed',
  gone: 'usbLost',
};

const MASKROM_STOPS: Partial<Record<LoaderStopWhy, string>> = {
  silent: 'maskromSilent',
  garbled: 'maskromGarbled',
  refused: 'maskromRefused',
  lost: 'maskromLost',
};

function errorMessage(error: unknown, raw?: string): string {
  if (error instanceof Error && error.message) return error.message;
  if (typeof raw === 'string' && raw) return raw;
  return error === undefined || error === null ? '' : String(error);
}

/** Maps a thrown error or plain error message into a closed-set install-stats error code. */
export function classifyError(error?: unknown, raw?: string): string | undefined {
  if (error instanceof OwnFrameRefused) return 'wrongFrame';
  if (error instanceof LayoutMismatch) return 'layout';
  if (error instanceof LoaderNotStarted) return 'loaderStart';
  if (error instanceof LoaderStopped) {
    return failureReason((error.maskromHint ? MASKROM_STOPS[error.why] : undefined) ?? LOADER_STOPS[error.why]);
  }
  if (error instanceof SerialStopped) return SERIAL_STOPS[error.why];
  if (error instanceof KeyBlocked) return 'browserKey';
  if (error instanceof UsbDisconnectedError) return 'usbLost';
  if (error instanceof AssetError) return failureReason(error.check);
  if (error instanceof StartupUnconfirmed) return 'startup';
  if (error instanceof AdbAuthTimeout) return 'adbAuth';
  if (error instanceof AdbBusy) return 'usbClaimed';
  if (error instanceof WrongImage) return 'assetMismatch';
  if (error instanceof ProxyError) return 'assetDownload';
  if (error instanceof NoRelease) return 'noRelease';

  const msg = errorMessage(error, raw);
  if (/^(?:The saved ADB key is damaged|Could not save the ADB key)\.$/.test(msg)) return 'browserKey';
  const refusal = error !== undefined ? usbRefusal(error) : undefined;
  if (refusal === 'denied' || /access denied/i.test(msg)) return 'usbDenied';
  if (refusal === 'claimed' || /unable to claim interface|adb kill-server|another program holds/i.test(msg)) {
    return 'usbClaimed';
  }

  // APK refusal codes come before generic Refused because package install refusals subclass Refused.
  if (
    /UPDATE_INCOMPATIBLE|INCONSISTENT_CERTIFICATES|VERSION_DOWNGRADE|signed with another key|newer version than this one/i.test(
      msg,
    )
  ) {
    return 'apkConflict';
  }
  if (/USER_RESTRICTED|refused an install over USB/i.test(msg)) return 'apkRestricted';
  if (/INSUFFICIENT_STORAGE|out of space/i.test(msg)) return 'storageFull';
  if (/NO_MATCHING_ABIS/i.test(msg)) return 'unsupportedDevice';

  if (/secure boot is enabled/i.test(msg)) return 'secureBoot';
  if (/did(?: not|n\x27t) finish starting/i.test(msg)) return 'startup';
  if (/two reads of /i.test(msg) && /differ/i.test(msg)) return 'bootMismatch';
  if (/Copy A read back differs|Copy B changed/i.test(msg)) return 'verify';
  if (
    /can\x27t take Kiln\x27s temporary change|Copy A is neither the stock loader|not the size of a loader copy/i.test(msg)
  ) {
    return 'loaderCheck';
  }
  if (/Cannot verify browser storage|Empty loader backup|Could not save the loader in browser storage/i.test(msg)) {
    return 'backupSave';
  }
  if (/saved loader does not match/i.test(msg)) return 'backupVerify';
  if (/the chip says |does not look like|ro\.board\.platform/i.test(msg)) return 'wrongPanel';
  if (/partition table|(?:not|isn\x27t) the layout Kiln expects|can\x27t hold two /i.test(msg)) return 'layout';
  if (/release to install yet/i.test(msg)) return 'noRelease';
  if (/checksum|SHA-256|not in the manifest|didn\x27t match the published release/i.test(msg)) return 'assetMismatch';
  if (
    /couldn\x27t (?:check for releases|download|verify the release)|installer files are missing|could not download|HTTP [45]\d\d/i.test(
      msg,
    )
  ) {
    return 'assetDownload';
  }
  if (/didn\x27t let this browser in|unauthorized|authentication failed|auth timed out/i.test(msg)) return 'adbAuth';
  if (/setup channel|not responding|stopped responding/i.test(msg)) return 'appUnreachable';
  if (error instanceof Refused) return 'unsupportedDevice';
  // Check USB disconnect BEFORE NotFoundError: Chromium rejects transfers on an unplugged device with
  // NotFoundError("The device was disconnected."), which is a disconnect error, never a canceled picker.
  if (
    (error instanceof DOMException && error.name.toLowerCase() === 'networkerror') ||
    /\bdisconnect|\btransfer|\bLIBUSB|\bstall\b|device was lost|stopped answering|didn\x27t answer|did not answer in time|isn\x27t on USB|USB connection|connection ended|timed out|not connected/i.test(
      msg,
    )
  ) {
    return 'usbLost';
  }
  if (nothingPicked(error, msg)) return 'usbNotPicked';
  return undefined;
}

const DOWNLOAD_CODES = new Set(['assetDownload', 'assetMismatch', 'noRelease', 'appDownload']);
const TRANSPORT_CODES = new Set(['usbDenied', 'usbClaimed', 'usbNotPicked', 'usbLost', 'adbAuth']);
const APK_ERROR_CODES = new Set(['apkConflict', 'apkRestricted', 'storageFull']);

/** Where the connect part is, by its stage and how far kiln-core's bootFromFel got. */
export function connectStep(s: WizardState, error?: unknown, stage?: WizardBootStage): InstallStep | undefined {
  if (s.failure?.at === 1) {
    const picking = (error instanceof LoaderStopped && error.why === 'android') || classifyError(error) === 'usbNotPicked';
    return picking ? 'pick' : 'open';
  }
  if (stage === 'reconnect') return 'return';
  if (stage !== 'boot') return undefined;
  const { overall } = s.progress;
  return overall < 0.008 ? 'read' : overall < 0.01 ? 'copy' : overall < 0.05 ? 'write' : 'restart';
}

export function failureFacts(s: WizardState, error?: unknown, stage?: WizardBootStage) {
  const d = s.failure?.diagnosis;
  const raw = s.failure?.raw;
  const classified = classifyError(error, raw);

  const checkCode = d?.check && Object.hasOwn(errors, d.check) ? d.check : undefined;
  const phase: InstallPhase =
    s.failure?.at === 1
      ? 'connect'
      : d?.check === 'startup' || stage === 'waitAdb' || (!checkCode && classified === 'startup')
        ? 'startup'
        : s.failure && s.failure.at >= 3
          ? 'setup'
          : (checkCode && DOWNLOAD_CODES.has(checkCode)) || (!checkCode && classified && DOWNLOAD_CODES.has(classified))
            ? 'download'
            : s.progress.phase;
  // picking the device comes before anything of this run: what the state still says is the last one's
  const last: Milestone = s.failure?.at === 1
    ? 'connected'
    : s.putBack
    ? 'restored'
    : s.failure && s.failure.at >= 3 && s.setup.phase !== 'waiting'
      ? 'android'
      : s.wrote
        ? 'written'
        : s.backupSavedThisRun
          ? 'backup'
          : d?.during === 'bootInspect' || d?.during === 'backupSave'
            ? 'matched'
            : 'connected';
  const fallback =
    stage === 'key'
      ? 'browserKey'
      : stage === 'reconnect'
      ? 'loaderReconnect'
      : stage === 'boot'
        ? 'other'
        : phase === 'setup'
          ? 'appUnreachable'
          : phase === 'connect'
            ? 'deviceCheck'
            : 'other';
  const code = d?.loader === 'unconfirmed' ? 'loaderRecovery' : failureReason(checkCode ?? classified ?? fallback);
  const step = connectStep(s, error, stage);
  return { phase, last, code, ...(step && stepFits(step, phase) && { step }) };
}

export type UsbInstallStage = 'check' | 'download' | 'plan' | 'install';

const INSTALLED_STEPS = new Set(['grant', 'updates', 'granted', 'portrait', 'home', 'prefs', 'start', 'handoff']);
const SETUP_STEPS = new Set(['home', 'prefs', 'handoff', 'portrait']);

export function appFailure(
  phases: { step: string; stage?: string }[],
  error?: unknown,
): {
  phase: InstallPhase;
  code: string;
  last: Milestone;
} {
  const current = phases.at(-1);
  const installed = phases.some((p) => INSTALLED_STEPS.has(p.step));
  const copied = installed || phases.some((p) => p.step === 'apk' && p.stage === 'install');
  const last: Milestone = installed ? 'installed' : copied ? 'copied' : 'connected';
  const classified = error !== undefined ? classifyError(error) : undefined;

  if (classified === 'wrongFrame') return { phase: 'connect', code: 'wrongFrame', last };
  if (classified && DOWNLOAD_CODES.has(classified)) return { phase: 'download', code: classified, last };
  if (classified && APK_ERROR_CODES.has(classified)) return { phase: 'app', code: classified, last };
  if (classified && TRANSPORT_CODES.has(classified)) {
    const phase: InstallPhase =
      current?.step === 'read'
        ? 'connect'
        : current && SETUP_STEPS.has(current.step)
          ? 'setup'
          : installed
            ? 'setup'
            : 'app';
    return { phase, code: classified, last };
  }

  if (current?.step === 'read') {
    return {
      phase: 'connect',
      code: classified === 'unsupportedDevice' ? 'unsupportedDevice' : 'deviceCheck',
      last: 'connected',
    };
  }
  if (current?.stage === 'copy') return { phase: 'app', code: 'apkCopy', last: 'connected' };
  if (current?.stage === 'install') {
    return {
      phase: 'app',
      code: classified === 'unsupportedDevice' ? 'unsupportedDevice' : 'apkInstall',
      last: 'copied',
    };
  }
  if (current?.step === 'grant' || current?.step === 'updates' || current?.step === 'granted') {
    return { phase: 'app', code: 'grants', last: 'installed' };
  }
  if (current?.step === 'home') return { phase: 'setup', code: 'home', last: 'installed' };
  if (current?.step === 'prefs' || current?.step === 'handoff' || current?.step === 'portrait') {
    return { phase: 'setup', code: 'prefs', last: 'installed' };
  }
  if (current?.step === 'start') return { phase: 'app', code: 'launch', last: 'installed' };
  return { phase: installed ? 'setup' : 'app', code: failureReason(classified), last };
}

export function usbFailure(
  stage: UsbInstallStage,
  phases: { step: string; stage?: string }[],
  error: unknown,
  noRelease = false,
): { phase: InstallPhase; code: string; last: Milestone } {
  if (error instanceof OwnFrameRefused) {
    return { phase: 'connect', code: 'wrongFrame', last: 'connected' };
  }
  if (stage === 'install' || phases.length > 0) return appFailure(phases, error);
  if (stage === 'download') {
    if (noRelease || error instanceof NoRelease) {
      return { phase: 'download', code: 'noRelease', last: 'connected' };
    }
    const classified = classifyError(error);
    return {
      phase: 'download',
      code: classified === 'assetMismatch' ? 'assetMismatch' : 'appDownload',
      last: 'connected',
    };
  }
  if (error instanceof Refused) {
    return { phase: 'connect', code: 'unsupportedDevice', last: 'connected' };
  }
  const classified = classifyError(error);
  return { phase: 'connect', code: classified ?? 'deviceCheck', last: 'connected' };
}

export function imageFailure(
  step: string | undefined,
  flags: { notTaken?: boolean; bundleLost?: boolean; wifiOnFailed?: boolean },
  error?: unknown,
): { phase: InstallPhase; code: string; last: Milestone } {
  const classified = error !== undefined ? classifyError(error) : undefined;
  if (flags.notTaken) return { phase: 'verify', code: 'verify', last: 'written' };
  if (flags.bundleLost) return { phase: 'patch', code: 'bundleLost', last: 'connected' };
  if (flags.wifiOnFailed || step === 'wifi-on') {
    return {
      phase: 'setup',
      code: classified && TRANSPORT_CODES.has(classified) ? classified : 'wifiSetup',
      last: 'android',
    };
  }
  if (step === 'first-boot') {
    return {
      phase: 'startup',
      code:
        classified && (TRANSPORT_CODES.has(classified) || classified === 'wrongPanel' || classified === 'startup')
          ? classified
          : 'other',
      last: 'written',
    };
  }
  if (step === 'hand-back') {
    return { phase: 'setup', code: classified === 'usbLost' ? 'usbLost' : 'prefs', last: 'android' };
  }
  if (step === 'app-install') {
    const code =
      classified && (APK_ERROR_CODES.has(classified) || TRANSPORT_CODES.has(classified) || DOWNLOAD_CODES.has(classified))
        ? classified
        : 'apkInstall';
    return { phase: 'app', code, last: 'android' };
  }
  if (step?.startsWith('flash-')) {
    return {
      phase: 'flash',
      code: classified && TRANSPORT_CODES.has(classified) ? classified : 'flash',
      last: 'connected',
    };
  }
  if (step === 'restart') return { phase: 'verify', code: 'restart', last: 'written' };
  if (step === 'wifi') return { phase: 'patch', code: 'wifiSetup', last: 'connected' };
  return { phase: 'patch', code: classified ?? 'bootPrepare', last: 'connected' };
}

export function sendOutcome(outcome: Outcome | UndoOutcome) {
  const service = gatherService();
  if (!service || !sharesInstalls() || !validOutcome(outcome, INSTALLERS)) return;
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- fixed origins and path, without credentials or redirects
  void Promise.resolve()
    .then(() => {
      if (!sharesInstalls()) return;
      return fetch(service + '/kiln-stats', {
        method: 'POST',
        credentials: 'omit',
        referrerPolicy: 'no-referrer',
        redirect: 'error',
        keepalive: true,
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(outcome),
        signal: AbortSignal.timeout(5000),
      });
    })
    .catch(() => {
      /* a counting failure must never affect the install */
    });
}

export const kilnVersion = () => (kilnBuildTime(KILN_BUILD) === undefined ? {} : { kiln: KILN_BUILD });

/** Counts an anonymous APK download click when sharing is enabled (no filename, URL, or identifier). */
export function countApkDownload(frame: string | undefined, apkLine: ApkLine, abi: ApkAbi, release?: string) {
  if (IS_BETA_BUILD || !frame || !Object.hasOwn(INSTALLERS, frame)) return;
  const service = gatherService();
  if (!service || !sharesInstalls()) return;
  if (new URLSearchParams(location.search).has('demo') && service.startsWith('https:')) return;
  // usbVersion attaches `android` only for frames that report Android major versions, omitting it for dedicated frames.
  const version = release ? usbVersion(frame, { release }) : {};
  sendOutcome({
    frame,
    result: 'download',
    apkLine,
    abi,
    ...version,
  });
}

// A single, in-memory latch per attempt. No queue, tracking identifier, retries or recording of individual
// outcomes. If the owner opted out in another tab, abandon the pending measurement.
export class InstallMeasurement {
  private start?: number;
  private frame = '';
  private simulated = false;
  /** Which try this is, and how often tries had been forgotten when it began: after an opt-out it is none. */
  private counted?: { nth: TryRange; forgotten: number };
  private step?: InstallStep;
  /** What stands in its way while it waits, should the person give up: known for sure, not guessed. */
  private known?: { code: string; error: unknown };
  connection?: unknown;
  private rawFirmware?: string;
  /** Known with sharing off too. A stopped one can go on, as another try; after `idle`, nothing is this install's any more. */
  private state: 'idle' | 'running' | 'stopped' = 'idle';
  private phase: InstallPhase = 'connect';
  private last: Milestone = 'connected';
  private version: { android?: number; firmware?: string; build?: string } = {};
  private readonly onPageHide = (event: PageTransitionEvent) => {
    if (!event.persisted) this.abandonCurrent('tabClosed');
  };

  begin(
    frame: string,
    simulated = false,
    initialPhase: InstallPhase = 'connect',
    initialLast: Milestone = 'connected',
  ) {
    // begun again before it ended: still the same try
    const same = this.active && this.frame === frame ? this.nth : undefined;
    this.detach();
    this.start = undefined;
    this.version = {};
    this.connection = this.rawFirmware = undefined;
    this.phase = initialPhase;
    this.last = initialLast;
    this.step = this.known = this.counted = undefined;
    this.state = 'idle';
    this.frame = frame;
    this.simulated = simulated;
    if (IS_BETA_BUILD) return; // nothing is counted there, and nothing noted either
    this.state = 'running';
    const service = gatherService();
    if (!service || !sharesInstalls() || !Object.hasOwn(INSTALLERS, frame)) return;
    if ((simulated || new URLSearchParams(location.search).has('demo')) && service.startsWith('https:')) return;
    const nth = same ?? tryOf(frame, 'next');
    this.counted = nth && { nth, forgotten: timesForgotten() };
    this.start = performance.now();
    if (typeof window !== 'undefined') window.addEventListener('pagehide', this.onPageHide);
  }

  private get nth(): TryRange | undefined {
    return this.counted?.forgotten === timesForgotten() ? this.counted.nth : undefined;
  }

  /** It wasn't a try after all. */
  private untried() {
    if (this.nth) tryOf(this.frame, 'none');
    this.counted = undefined;
  }

  private detach() {
    if (typeof window !== 'undefined') window.removeEventListener('pagehide', this.onPageHide);
  }

  /** Tracks the latest active step and milestone so a mid-flow tab close or exit reports where it stopped. */
  progress(phase: InstallPhase, last?: Milestone, step?: InstallStep) {
    if (this.start === undefined) return;
    this.phase = phase;
    this.step = step;
    if (phase !== 'boot') this.known = undefined;
    if (last !== undefined) this.last = last;
  }

  /** Going on after a stop is another try, and its finish counts. Nothing for an install that finished, or never began. */
  goesOn(phase: InstallPhase, last: Milestone) {
    if (this.state === 'stopped') this.begin(this.frame, this.simulated, phase, last);
  }

  /** It can't go on for this reason, which giving up now would be counted as. Without one, it can again. */
  stuck(code?: string, error?: unknown) {
    if (this.active) this.known = code ? { code, error } : undefined;
  }

  /** The person goes on another time. That's no result, and no try: going on counts as this one. */
  later() {
    if (this.state !== 'running') return;
    this.untried();
    this.detach();
    this.start = undefined;
    this.connection = this.known = this.rawFirmware = undefined;
    this.state = 'stopped';
  }

  get active() {
    return this.start !== undefined;
  }

  get hasVersion() {
    return (
      this.version.android !== undefined ||
      this.version.firmware !== undefined ||
      this.version.build !== undefined
    );
  }

  firmware(value?: string) {
    if (!this.active || !sharesInstalls()) return;
    this.rawFirmware = value;
    const fw = firmwareVersion(this.frame, value);
    if (fw) {
      this.version = { ...this.version, firmware: fw };
      return;
    }
    this.build(value);
  }

  build(value?: string) {
    if (!this.active || !sharesInstalls()) return;
    const b = osBuild(this.frame, value);
    if (!b) return;
    this.version = { ...this.version, build: b };
  }

  usbDevice(device: { release: string; fingerprint?: string }) {
    if (!this.active || !sharesInstalls()) return;
    this.version = usbVersion(this.frame, device);
  }

  /** Fallback when a USB install stops before plan() returns device metadata. Uses only the existing connection. */
  async readUsbVersion(panel: Pick<PanelShell, 'run'>) {
    const attempt = this.start;
    if (attempt === undefined || this.hasVersion || !sharesInstalls()) return;
    try {
      const prop = usbVersionProp(this.frame);
      const res = await panel.run(`getprop ${prop}`, AbortSignal.timeout(1000));
      if (this.start !== attempt || res.code !== 0) return;
      const value = res.out.trim();
      if (!value) return;
      this.usbDevice(prop === 'ro.build.version.release' ? { release: value } : { release: '', fingerprint: value });
    } catch {
      /* unknown */
    }
  }

  /**
   * Reads recognized OS build and vendor firmware over the existing authorized ADB connection. An install waits for
   * this, so it never rejects and ends after 3 s even when a command outlives its own deadline.
   */
  async readBuild(panel: Pick<PanelShell, 'run'>) {
    if (!this.active) return;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const late = new Promise<void>((resolve) => { timer = setTimeout(resolve, 3000); });
    try {
      await Promise.race([this.readVersions(panel), late]);
    } catch {
      /* the version stays unknown */
    } finally {
      clearTimeout(timer);
    }
  }

  private async readVersions(panel: Pick<PanelShell, 'run'>) {
    const attempt = this.start;
    if (attempt === undefined || !sharesInstalls()) return;
    const { buildProps, firmwareProps: fwProps, firmwarePkg, firmwareCmd } = versionSources(this.frame);
    const deadline = AbortSignal.timeout(3000);
    if (!this.version.build && buildProps.length) {
      for (const prop of buildProps) {
        if (this.start !== attempt || !sharesInstalls() || deadline.aborted) return;
        try {
          const res = await panel.run(`getprop ${prop}`, AbortSignal.timeout(1000));
          if (this.start !== attempt) return;
          if (res.code === 0) {
            const b = osBuild(this.frame, res.out.replace(/\r/g, '').split('\n')[0]?.trim());
            if (b) {
              this.build(b);
              break;
            }
          }
        } catch {
          /* try next prop */
        }
      }
    }
    if (!this.version.firmware && firmwareCmd && !deadline.aborted && sharesInstalls()) {
      try {
        const res = await panel.run(firmwareCmd, AbortSignal.timeout(1500));
        if (this.start !== attempt) return;
        if (res.code === 0) {
          const fw = firmwareFromVendorProp(this.frame, res.out);
          if (fw) this.firmware(fw);
        }
      } catch {
        /* missing or unreadable file stays unknown */
      }
    }
    if (!this.version.firmware && firmwarePkg && !deadline.aborted && sharesInstalls()) {
      try {
        const res = await panel.run(`dumpsys package ${firmwarePkg}`, AbortSignal.timeout(1500));
        if (this.start !== attempt) return;
        if (res.code === 0) {
          const fw = firmwareFromPackage(this.frame, res.out);
          if (fw) this.firmware(fw);
        }
      } catch {
        /* fall through to firmwareProps */
      }
    }
    if (!this.version.firmware && fwProps.length && !deadline.aborted && sharesInstalls()) {
      try {
        const raw = await readFirmwareVersion(panel, fwProps, { perPropMs: 1000, signal: deadline });
        if (this.start === attempt && raw) {
          const fw = firmwareVersion(this.frame, raw);
          if (fw) this.firmware(fw);
        }
      } catch {
        /* unknown */
      }
    }
  }

  success() {
    if (this.state !== 'idle') noteFinish(this.frame);
    this.state = 'idle';
    if (this.start === undefined) return;
    this.send({
      frame: this.frame,
      result: 'success',
      ...this.version,
      ...this.common(),
      duration: timeBucket(performance.now() - this.start),
    });
    tryOf(this.frame, 'over');
  }

  private common() {
    return { ...(this.nth && { try: this.nth }), system: clientSystem(), ...kilnVersion() };
  }

  /** Returns the stop, for the failure on screen (tries.ts `tieStop`); nothing when no measured install stopped here. */
  fail(phase: InstallPhase, code?: string, last: Milestone = 'none', step?: InstallStep, error?: unknown, context?: ErrorContext): Stop | undefined {
    if (this.state !== 'running') return undefined;
    if (code && Object.hasOwn(abandonReasons, code)) {
      this.abandon(phase, code as AbandonReason, last, step, error, context);
      return undefined;
    }
    const why = { reason: failureReason(code), ...(step && { step }) };
    // another panel was plugged in and refused: that is no try of this one's install, and no stop of it
    const refused = code === 'wrongFrame';
    if (refused) this.untried(); else noteStop(this.frame);
    const stop = { ...why, ...(this.nth && { try: this.nth }) };
    this.state = refused ? 'idle' : 'stopped';
    this.send({ frame: this.frame, result: 'failure', ...this.version, ...this.common(), phase, last, ...why, ...this.detail(error, context) });
    return refused ? undefined : stop;
  }

  private detail(error: unknown, context?: ErrorContext) {
    if (!this.active || !sharesInstalls()) return;
    const detail = errorDetail(error, { connection: this.connection, firmware: this.rawFirmware, ...context });
    return detail ? { detail } : undefined;
  }

  abandon(phase: InstallPhase, code: AbandonReason, last: Milestone = 'none', step?: InstallStep, error?: unknown, context?: ErrorContext) {
    if (this.state !== 'running') return;
    this.state = 'idle';
    if (code === 'usbNotPicked') {
      this.untried(); // the browser's list was closed: nothing was tried
      if (this.active && !firstClosedList(this.frame)) { this.discard(); return; }
    }
    this.send({ frame: this.frame, result: 'abandoned', ...this.version, ...this.common(), phase, reason: code, last, ...(step && { step }), ...this.detail(error, context) });
  }

  abandonCurrent(code: AbandonReason) {
    if (this.start === undefined) return;
    const step = this.step && stepFits(this.step, this.phase) ? this.step : undefined;
    if (this.known) this.fail(this.phase, this.known.code, this.last, step, this.known.error);
    else this.abandon(this.phase, code, this.last, step);
  }

  /** Stops tracking this attempt without sending a result (e.g. a waiting factory reset stops before writing). */
  discard() {
    this.detach();
    this.start = undefined;
    this.state = 'idle';
    this.connection = this.known = this.rawFirmware = undefined;
  }

  private send(outcome: Outcome) {
    this.connection = this.known = this.rawFirmware = undefined;
    if (this.start === undefined) return;
    this.detach();
    this.start = undefined;
    sendOutcome(outcome);
  }
}
