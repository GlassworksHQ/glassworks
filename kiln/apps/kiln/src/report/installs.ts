// Separate from support. No report id, session key, device name, technical log or browser information.
import { INSTALLERS } from '@glassworks/frames/catalog';
import type { PanelShell } from '@glassworks/adb';
import { readFirmwareVersion } from '@glassworks/kiln-core';
import {
  firmwareBuild,
  firmwareProps,
  usbVersion,
  errors,
  timeBucket,
  validOutcome,
  type InstallPhase,
  type Milestone,
  type Outcome,
} from '../../../../../gather/worker/public/install-stats.mjs';
import type { WizardState } from '../wizard/state';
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

export function appFailure(phases: { step: string; stage?: string }[]) {
  const phase = phases.at(-1);
  const code =
    phase?.stage === 'copy'
      ? 'apkCopy'
      : phase?.stage === 'install'
        ? 'apkInstall'
        : phase?.step === 'grant'
          ? 'grants'
          : phase?.step === 'start'
            ? 'launch'
            : 'other';
  const last: Milestone =
    code === 'grants' || code === 'launch' ? 'installed' : code === 'apkInstall' ? 'copied' : 'connected';
  return { code, last };
}

// A single, in-memory latch per attempt. No queue, tracking identifier, retries or recording of individual
// outcomes. If the owner opted out in another tab, abandon the pending measurement.
export class InstallMeasurement {
  private start?: number;
  private frame = '';
  private version: { android?: number; firmware?: string } = {};

  begin(frame: string, simulated = false) {
    this.start = undefined;
    this.version = {};
    const service = gatherService();
    if (!service || !sharesInstalls() || !Object.hasOwn(INSTALLERS, frame)) return;
    if ((simulated || new URLSearchParams(location.search).has('demo')) && service.startsWith('https:')) return;
    this.frame = frame;
    this.start = performance.now();
  }

  get active() {
    return this.start !== undefined;
  }

  firmware(value?: string) {
    if (!this.active || !sharesInstalls()) return;
    const firmware = firmwareBuild(this.frame, value);
    if (firmware) this.version = { firmware };
  }

  usbDevice(device: { release: string; fingerprint?: string }) {
    if (!this.active || !sharesInstalls()) return;
    this.version = usbVersion(this.frame, device);
  }

  /** Dedicated app and image flows have no backup metadata. Only use the existing authorized connection. */
  async readBuild(panel: Pick<PanelShell, 'run'>) {
    const attempt = this.start;
    if (attempt === undefined || !sharesInstalls()) return;
    try {
      const build = await readFirmwareVersion(panel, firmwareProps(this.frame), {
        perPropMs: 1000,
        signal: AbortSignal.timeout(1500),
      });
      if (this.start === attempt) this.firmware(build);
    } catch {
      /* unknown */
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
