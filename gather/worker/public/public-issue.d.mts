import type { ReportFacts } from './kiln-report.mjs';
export declare const repository: string;
export declare const labels: readonly string[];
export interface PublicFacts {
  /** A known failure: every report of it shares one issue that Gather opens. */
  automatic: boolean;
  frame: string;
  device?: string;
  check: string;
  step?: string;
  reason?: string;
  kiln?: string;
  summary?: string;
}
export declare function publicFacts(facts: Pick<ReportFacts, 'frame' | 'check' | 'stop' | 'device' | 'summary'>): PublicFacts | undefined;
export declare function problemOf(facts: PublicFacts): string;
export declare function issueText(
  facts: PublicFacts,
  about: { names: Record<string, string>; words: Record<string, string>; count?: number; last: number; references: readonly string[]; before?: number },
): { title: string; body: string };
