// kiln-core's FlowUi, as wizard actions. The engine calls these; the reducer turns them into screens.
import { AdbAuthTimeout, AdbBusy } from '@glassworks/adb';
import { LoaderStopped, type AskKind, type FlowUi } from '@glassworks/kiln-core';
import { nothingPicked, wentAway } from '../device/adbAsk';
import { kilnText as t } from '../i18n/kiln';
import type { Action } from './state';

/** What the sheet says when a pick failed. */
function askError(e: unknown): string {
  if (nothingPicked(e)) return t('ask.notPicked');
  if (wentAway(e)) return t('ask.dropped');
  if (e instanceof LoaderStopped && e.why === 'android') return t('ask.inAndroid');
  if (e instanceof AdbBusy) return t('explain.otherProgram.fix');
  if (e instanceof AdbAuthTimeout) return t('ask.notAllowed');
  return String((e as { message?: string } | null | undefined)?.message ?? e);
}

/**
 * The "your turn" sheet's other half. WebUSB opens a new device only from a click, so the engine
 * hands over an `action` that calls `requestDevice()`, and the sheet's button calls `click()`.
 * `click()` starts `action` before anything else, with no `await` in between, so the browser still
 * counts the call as part of the click (test/in-click.test.tsx guards this).
 */
export class AskBridge {
  /** The ask whose picker is open. Tied to that ask, so aborting it never blocks the next one. */
  private picking?: object;
  private pending?: { kind: AskKind; action: () => Promise<unknown>; resolve: (v: unknown) => void; reject: (e: unknown) => void; signal: AbortSignal };

  constructor(private readonly dispatch: (a: Action) => void) {}

  open<T>(kind: AskKind, action: () => Promise<T>, signal: AbortSignal): Promise<T> {
    return new Promise<T>((resolve, reject) => {
      const end = () => {
        if (this.pending?.signal !== signal) return;
        this.pending = undefined;
        this.dispatch({ type: 'ask-end' });
      };
      // Found by itself after all (the browser had allowed it before): the sheet just goes.
      signal.addEventListener('abort', end, { once: true });
      this.pending = { kind, action, resolve: resolve as (v: unknown) => void, reject, signal };
      this.dispatch({ type: 'ask', kind });
    });
  }

  /**
   * Not now, on the set-up's connect ask (kind `connect`) only: the ask ends with `Declined`, and set-up waits on its page
   * for later. That's no failure. The pick after a reconnect (kind `reconnect`) can be left at any time, which ends the try
   * like any other stop. An install's other asks (fastboot, adb, mid-write) can't be declined.
   */
  decline(): boolean {
    const p = this.pending;
    if (!p || !this.declinable()) return false;
    this.pending = undefined;
    this.dispatch({ type: 'ask-end' });
    p.reject(p.kind === 'reconnect' ? new LoaderStopped('notPicked', 'the panel reconnected and wasn\'t picked again') : new Declined());
    return true;
  }

  /**
   * Finish later, on the first pick after an install (kind `adb`) only: everything is written and read back by then, and
   * the panel keeps it. The ask ends with `FinishLater`. Not while the browser's list is open.
   */
  finishLater(): boolean {
    const p = this.pending;
    if (!p || p.kind !== 'adb' || this.picking === p) return false;
    this.pending = undefined;
    this.dispatch({ type: 'ask-end' });
    p.reject(new FinishLater());
    return true;
  }

  /** Whether the open ask can be declined (decline). */
  declinable(): boolean { return this.pending?.kind === 'reconnect' || (this.pending?.kind === 'connect' && this.picking !== this.pending); }

  /** Call straight from the button's onClick. */
  click(): Promise<void> {
    const p = this.pending;
    if (!p || this.picking === p) return Promise.resolve(); // a second click while its picker is open
    this.picking = p;
    let run: Promise<unknown>;
    try { run = p.action(); } catch (e) { run = Promise.reject(e); } // a synchronous throw takes the same path
    this.dispatch({ type: 'ask-busy' });
    return run.finally(() => { if (this.picking === p) this.picking = undefined; }).then(
      (v) => {
        if (this.pending === p) { this.pending = undefined; this.dispatch({ type: 'ask-end' }); }
        p.resolve(v);
      },
      (e: unknown) => {
        if (this.pending !== p) return; // a stale picker, from an ask that was called off
        if (p.kind === 'reconnect' && nothingPicked(e)) { this.decline(); return; }
        this.dispatch({ type: 'ask-error', error: askError(e), notPicked: nothingPicked(e) });
      },
    );
  }
}

/** The person said Not now to a connect ask (AskBridge.decline). */
export class Declined extends Error {
  constructor() { super('not connected: left for later'); this.name = 'Declined'; }
}

/** The person leaves the rest of an install for later (AskBridge.finishLater): not a failure. */
export class FinishLater extends Error {
  constructor() { super('set-up goes on later'); this.name = 'FinishLater'; }
}

const stamp = () => new Date().toTimeString().slice(0, 8);

/** The adapter InstallFlow talks to. */
export function flowUi(dispatch: (a: Action) => void, asks: AskBridge): FlowUi & { note(line: string): void } {
  return {
    log: (line) => dispatch({ type: 'log', line }),
    /** A line of the wizard's own, stamped like the engine's. */
    note: (line) => dispatch({ type: 'log', line: `${stamp()} ${line}` }),
    progress: (p) => dispatch({ type: 'progress', p }),
    heard: (heard) => { dispatch({ type: 'heard', heard }); },
    partition: (part, state, info) => dispatch({ type: 'partition', part, state, info }),
    ask: (kind, action, signal) => asks.open(kind, action, signal),
  };
}
