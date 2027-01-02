import type { UndoFacts, UndoResult, UndoStep } from '../../../../../gather/worker/public/install-stats.mjs';
import { IS_BETA_BUILD } from '../basePath';
import { gatherService } from './gatherService';
import { errorDetail, type ErrorContext } from './errorDetail';
import { classifyError, failureReason, sendOutcome, sharesInstalls } from './installs';
import { timesForgotten } from './tries';

const milestones = { none: 0, connected: 1, backup: 2, written: 3 };
type UndoMilestone = keyof typeof milestones;

// Each attempt has one outcome. A retry after a stop starts a new attempt. Nothing is persisted or awaited.
export class UndoMeasurement {
  private run?: { frame: string; step: UndoStep; last: UndoMilestone; forgotten: number; facts: UndoFacts; restartError?: UndoResult; stuck?: UndoResult };
  private readonly hidden = (e: PageTransitionEvent) => { if (!e.persisted) this.leave('tabClosed'); };

  begin(frame: string, step: UndoStep, simulated = false) {
    if (this.run || IS_BETA_BUILD) return;
    try {
      const service = gatherService();
      if (!service || !sharesInstalls() || (service.startsWith('https:') &&
          (simulated || new URLSearchParams(location.search).has('demo')))) return;
      this.run = { frame, step, last: 'none', forgotten: timesForgotten(), facts: {} };
      window.addEventListener('pagehide', this.hidden);
    } catch { this.run = undefined; }
  }

  progress(step: UndoStep, last?: UndoMilestone, facts?: UndoFacts) {
    if (!this.run) return;
    this.run.step = step;
    if (step === 'recovery') this.run.restartError = undefined; // Trying the restart again.
    else this.run.stuck = undefined;
    if (last && milestones[last] > milestones[this.run.last]) this.run.last = last;
    if (facts) Object.assign(this.run.facts, facts);
  }

  finish(check: 'readBack' | 'accepted' | 'removed', startup?: 'unchecked' | 'confirmed') {
    this.end(() => ({ result: 'success', last: 'restored', step: 'done', check, startup }));
  }

  fail(error: unknown, context: ErrorContext = {}, reason?: string) {
    const pickingBackup = this.run?.step === 'backup';
    this.end(() => {
      const code = reason ?? classifyError(error) ?? 'other';
      const canceled = code === 'usbNotPicked';
      return { result: canceled ? 'abandoned' : 'failure', reason: canceled ? code : failureReason(code),
        detail: errorDetail(error, { ...context, backupCheck: code === 'backupVerify' || pickingBackup }) };
    });
  }

  /** Fastboot accepted the writes. The person can still confirm startup, retry, or leave here. */
  restartUnconfirmed(error: unknown, context: ErrorContext) {
    if (!this.run) return;
    try {
      this.run.restartError = { result: 'failure', reason: failureReason(classifyError(error)), detail: errorDetail(error, context) };
    } catch { /* Don't let a broken error getter interrupt Undo. */ }
  }

  /** What stands in its way while it waits for the device, which leaving now counts as (installs.ts `stuck`). Without one, it can go on. */
  stuck(error?: unknown) {
    if (!this.run) return;
    this.run.stuck = error === undefined ? undefined
      : { result: 'failure', reason: failureReason(classifyError(error)), detail: errorDetail(error) };
  }

  leave(reason: 'leftFlow' | 'tabClosed' = 'leftFlow') {
    const pending = this.run?.restartError ?? this.run?.stuck;
    this.end(() => pending ?? { result: 'abandoned', reason });
  }

  private end(outcome: () => UndoResult) {
    const run = this.run;
    if (!run) return;
    this.run = undefined;
    try {
      window.removeEventListener('pagehide', this.hidden);
      const { frame, step, last, facts, forgotten } = run;
      if (!sharesInstalls() || forgotten !== timesForgotten()) return;
      sendOutcome({ frame, flow: 'undo', step, last, ...facts, ...outcome() });
    } catch { /* Statistics never change a restore or its error. */ }
  }
}
