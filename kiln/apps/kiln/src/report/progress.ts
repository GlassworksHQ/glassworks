// Where Kiln is, for whoever the owner agreed to share it with (Remote Bench on a support build, a Gather room). Kiln
// only notes its step here: nothing is worked out, kept or sent until something watches, and nothing watches without
// the owner's consent. Never serialize a session, form, error message or USB object.
import { useEffect } from 'react';
import type { Diagnostic } from './diagnostics';
import { isMilestone } from './progress-rules.mjs';

export interface BenchDetails {
  phase?: string;
  fraction?: number;
  log: string[];
}
export interface Snapshot {
  frame: string;
  step: string;
  phase?: string;
  state: string;
  percent?: number;
  demo: boolean;
  at?: number;
  total?: number;
}
export interface Progress { snapshot: Snapshot; diagnostic?: Diagnostic; log: string[] }

/** The log lines that are a complete, known installer message. */
export function safeLines(log: string[]) {
  return log.filter(isMilestone).slice(-60);
}

let latest: (() => Progress) | undefined;
const watchers = new Set<() => void>();

/** Where Kiln is now, worked out when asked. */
export const progress = (): Progress | undefined => latest?.();

/** Calls [changed] when Kiln moves on. Read it with [progress]. */
export function watchProgress(changed: () => void) {
  watchers.add(changed);
  return () => { watchers.delete(changed); };
}

export function useBench(step: string, state: string, diagnostic?: Diagnostic, details?: BenchDetails, at?: number, total?: number) {
  useEffect(() => {
    const { pathname, search } = location;
    latest = () => ({
      snapshot: {
        frame: pathname.split('/')[1] || 'Kiln',
        step,
        phase: details?.phase ?? diagnostic,
        state,
        percent: details?.fraction === undefined ? undefined : Math.round(details.fraction * 100),
        at,
        total,
        demo: new URLSearchParams(search).has('demo'),
      },
      diagnostic,
      log: safeLines(details?.log ?? []),
    });
    // sharing never reaches back into the wizard
    for (const changed of watchers) try { changed(); } catch { /* the sharing's own problem */ }
  }, [step, state, diagnostic, details, at, total]);
}
