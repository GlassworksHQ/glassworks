// Where Kiln is, for whoever the owner agreed to share it with (Remote Bench on a support build, a Gather room)
// and for local beta test reports. Kiln only notes its step here: nothing is worked out, kept or sent until
// something watches, and nothing watches without the owner's consent. Remote WebSocket sharing (gatherLink.ts)
// reads only `snapshot` and `log` (the closed milestone set) — never `rawLog` or `failure`.
import { useEffect } from 'react';
import { frameSegment } from '../basePath';
import type { Diagnostic } from './diagnostics';
import { isMilestone } from './progress-rules.mjs';

/** Local-only error details for the in-browser beta test report. Never sent over Gather's live WebSocket. */
export interface LocalFailure {
  title?: string;
  detail?: string;
  raw?: string;
  wrote?: boolean;
  check?: string;
  during?: string;
  loader?: string;
  status?: number;
  asset?: string;
}

export interface BenchDetails {
  phase?: string;
  fraction?: number;
  log: string[];
  failure?: LocalFailure;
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
export interface Progress {
  snapshot: Snapshot;
  diagnostic?: Diagnostic;
  log: string[];
  rawLog: readonly string[];
  failure?: LocalFailure;
}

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

export function useBench(step: string, state: string, diagnostic?: Diagnostic, details?: BenchDetails, at?: number, total?: number, enabled = true) {
  useEffect(() => {
    if (!enabled) {
      if (latest !== undefined) {
        latest = undefined;
        for (const changed of watchers) try { changed(); } catch { /* the sharing's own problem */ }
      }
      return;
    }
    const { pathname, search } = location;
    const rawLog = details?.log ?? [];
    latest = () => ({
      snapshot: {
        frame: frameSegment(pathname) || 'Kiln',
        step,
        phase: details?.phase ?? diagnostic,
        state,
        percent: details?.fraction === undefined ? undefined : Math.round(details.fraction * 100),
        at,
        total,
        demo: new URLSearchParams(search).has('demo'),
      },
      diagnostic,
      log: safeLines(rawLog),
      rawLog,
      failure: details?.failure,
    });
    // sharing never reaches back into the wizard
    for (const changed of watchers) try { changed(); } catch { /* the sharing's own problem */ }
  }, [step, state, diagnostic, details, at, total, enabled]);
}
