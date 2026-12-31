import type { Milestone, UndoFacts, UndoResult, UndoStep } from '../../../../../gather/worker/public/install-stats.mjs';
import { IS_BETA_BUILD } from '../basePath';
import { gatherService } from './gatherService';
import { errorDetail, type ErrorContext } from './errorDetail';
import { classifyError, failureReason, sendOutcome, sharesInstalls } from './installs';
import { timesForgotten } from './tries';

// Each attempt has one outcome. A retry after a stop starts a new attempt. Nothing is persisted or awaited.
export class UndoMeasurement {
  private run?: { frame: string; step: UndoStep; last: Milestone; forgotten: number; facts: UndoFacts };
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

  progress(step: UndoStep, last?: Milestone, facts?: UndoFacts) {
    if (!this.run) return;
    this.run.step = step;
    if (last && this.run.last !== 'written') this.run.last = last;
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

  leave(reason: 'leftFlow' | 'tabClosed' = 'leftFlow') {
    this.end(() => ({ result: 'abandoned', reason }));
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
