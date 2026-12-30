// Separate from support. No report id, session key, device name, technical log or browser information.
import { INSTALLERS } from '@glassworks/frames/catalog';
import type { PanelShell } from '@glassworks/adb';
import { OwnFrameRefused, readFirmwareVersion, Refused } from '@glassworks/kiln-core';
import {
  firmwareFromPackage,
  firmwareFromVendorProp,
  firmwareVersion,
  osBuild,
  usbVersion,
  usbVersionProp,
  versionSources,
  errors,
  timeBucket,
  validOutcome,
  type InstallPhase,
  type Milestone,
  type Outcome,
} from '../../../../../gather/worker/public/install-stats.mjs';
import type { WizardState } from '../wizard/state';
import { IS_BETA_BUILD } from '../basePath';
import { gatherService } from './gatherService';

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

function reason(code: string | undefined) {
  return code && Object.hasOwn(errors, code) ? code : 'other';
}

export function failureFacts(s: WizardState) {
  const d = s.failure?.diagnosis;
  const phase: InstallPhase =
    s.failure?.at === 1
      ? 'connect'
      : d?.check === 'startup'
        ? 'startup'
        : s.failure && s.failure.at >= 3
          ? 'setup'
          : d?.check === 'assetDownload' ||
              d?.check === 'assetMismatch' ||
              d?.check === 'noRelease' ||
              d?.check === 'appDownload'
            ? 'download'
            : s.progress.phase;
  const last: Milestone = s.putBack
    ? 'restored'
    : s.wrote
      ? 'written'
      : s.backupSavedThisRun
        ? 'backup'
        : d?.during === 'bootInspect' || d?.during === 'backupSave'
          ? 'matched'
          : 'connected';
  return { phase, last, code: d?.loader === 'unconfirmed' ? 'loaderRecovery' : reason(d?.check) };
}

export type UsbInstallStage = 'check' | 'download' | 'plan' | 'install';

export function appFailure(phases: { step: string; stage?: string }[]): {
  phase: InstallPhase;
  code: string;
  last: Milestone;
} {
  const current = phases.at(-1);
  const installed = phases.some(
    (p) =>
      p.step === 'grant' ||
      p.step === 'updates' ||
      p.step === 'granted' ||
      p.step === 'home' ||
      p.step === 'prefs' ||
      p.step === 'start' ||
      p.step === 'handoff',
  );
  const copied = installed || phases.some((p) => p.step === 'apk' && p.stage === 'install');
  const last: Milestone = installed ? 'installed' : copied ? 'copied' : 'connected';
  if (current?.step === 'read') return { phase: 'connect', code: 'deviceCheck', last: 'connected' };
  if (current?.stage === 'copy') return { phase: 'app', code: 'apkCopy', last: 'connected' };
  if (current?.stage === 'install') return { phase: 'app', code: 'apkInstall', last: 'copied' };
  if (current?.step === 'grant' || current?.step === 'updates' || current?.step === 'granted') {
    return { phase: 'app', code: 'grants', last: 'installed' };
  }
  if (current?.step === 'home') return { phase: 'setup', code: 'home', last: 'installed' };
  if (current?.step === 'prefs' || current?.step === 'handoff') {
    return { phase: 'setup', code: 'prefs', last: 'installed' };
  }
  if (current?.step === 'start') return { phase: 'app', code: 'launch', last: 'installed' };
  return { phase: installed ? 'setup' : 'app', code: 'other', last };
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
  if (stage === 'install' || phases.length > 0) return appFailure(phases);
  if (stage === 'download') {
    return { phase: 'download', code: noRelease ? 'noRelease' : 'appDownload', last: 'connected' };
  }
  if (error instanceof Refused) {
    return { phase: 'connect', code: 'unsupportedDevice', last: 'connected' };
  }
  return { phase: 'connect', code: 'deviceCheck', last: 'connected' };
}

// A single, in-memory latch per attempt. No queue, tracking identifier, retries or recording of individual
// outcomes. If the owner opted out in another tab, abandon the pending measurement.
export class InstallMeasurement {
  private start?: number;
  private frame = '';
  private version: { android?: number; firmware?: string; build?: string } = {};

  begin(frame: string, simulated = false) {
    this.start = undefined;
    this.version = {};
    if (IS_BETA_BUILD) return;
    const service = gatherService();
    if (!service || !sharesInstalls() || !Object.hasOwn(INSTALLERS, frame)) return;
    if ((simulated || new URLSearchParams(location.search).has('demo')) && service.startsWith('https:')) return;
    this.frame = frame;
    this.start = performance.now();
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
    if (this.start === undefined) return;
    this.send({
      frame: this.frame,
      result: 'success',
      ...this.version,
      duration: timeBucket(performance.now() - this.start),
    });
  }

  fail(phase: InstallPhase, code?: string, last: Milestone = 'none') {
    this.send({ frame: this.frame, result: 'failure', ...this.version, phase, reason: reason(code), last });
  }

  private send(outcome: Outcome) {
    if (this.start === undefined) return;
    this.start = undefined;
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
}
