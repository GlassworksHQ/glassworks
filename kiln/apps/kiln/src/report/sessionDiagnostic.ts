import type { AppState } from '../device/appSession';
import type { ImageState } from '../device/imageSession';
import type { UsbState } from '../device/usbSession';
import type { WizardState } from '../wizard/state';
import type { Diagnostic } from './diagnostics';

export function imageDiagnostic(s: ImageState): Diagnostic | undefined {
  if (s.undo?.at === 'error') return 'restore';
  if (s.undo?.at === 'restart-error') return 'restoreRestart';
  if (s.undo?.at === 'startup') return undefined;
  if (s.screen === 'done') return 'done';
  if (s.screen === 'download' || s.screen === 'image') {
    if (s.files.some((f) => f.state === 'bad')) return 'mismatch';
    if (s.files.some((f) => f.state === 'error')) return 'download';
    if (s.files.some((f) => f.state === 'downloading')) return 'downloading';
  }
  if (s.connectError) return 'connection';
  if (s.screen === 'error' && s.flashFailed) return 'imageWrite';
  if (s.screen === 'error' && s.work?.step === 'first-boot') return 'firstBoot';
  if (s.files.length && s.files.every((f) => f.state === 'ok')) return 'verified';
}

export function appDiagnostic(s: AppState | UsbState): Diagnostic | undefined {
  if (s.screen === 'done') return 'done';
  if (s.connectError || ('findError' in s && s.findError)) return 'connection';
  if (s.release?.state === 'error') return 'release';
  const phase = s.phases.at(-1);
  if (phase && (s.screen === 'working' || s.screen === 'error')) {
    if ('stage' in phase && phase.stage === 'copy') return 'apkCopy';
    if ('stage' in phase && phase.stage === 'install') return 'apkInstall';
    if (phase.step === 'grant') return 'grants';
    if (phase.step === 'start') return 'launch';
  }
  if (s.release?.state === 'ready') return 'apkReady';
}

export function wizardDiagnostic(s: WizardState): Diagnostic | undefined {
  if (s.screen === 'done') return 'done';
  if (s.ask?.error) return 'connection';
  if (s.screen === 'setup') return s.setup.phase === 'wifi' && s.setup.joining?.step === 'err' ? 'wifi' : 'setup';
  if (s.screen === 'firing' || s.screen === 'error') {
    switch (s.progress.phase) {
      case 'backup': return 'backup';
      case 'patch': return 'patch';
      case 'flash': return 'flash';
      case 'verify': return 'verify';
    }
  }
}
