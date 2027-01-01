import type { Diagnosis, StartupScreen } from '../../../kiln/apps/kiln/src/wizard/diagnosis';
export declare const maxBoot: number;
export declare const pieceSize: number;
export declare const lifetime: number;
export declare const week: number;
export declare const readable: number;
export declare const longest: number;
export declare const longestText: number;
export declare const maxReports: number;
export declare function renews(r: Pick<Receipt, 'created' | 'expires'>): boolean;
export declare function atTime(time: number, then: () => void): () => void;
export declare function open(report: Pick<Receipt, 'reply' | 'messages'>): boolean;
export declare function digest(value: unknown): value is string;
export declare function reportId(value: unknown): value is string;
export declare function hasAllowedReportMark(value: unknown): boolean;
export declare function normalizeContact(value: string): string;
/** The email address `value` is, all of it, or undefined. */
export declare function mailAddress(value: unknown): string | undefined;
export declare function validReportText(value: unknown, maxLength: number, multiline?: boolean): value is string;
export declare function cleanReportText(
  value: unknown,
  maxLength: number,
  multiline: boolean,
  redact: (text: string) => string,
): value is string;
export type CopyKind = 'none' | 'temporary' | 'verified';
export type RequestKind = 'blocks' | 'logo' | 'compare' | 'checksum' | 'boot';
export interface ReportFacts extends Diagnosis {
  frame: string;
  copy: CopyKind;
  /** Where it stopped, in the words of the anonymous counts. */
  stop?: {
    reason?: string;
    step?: import('./install-stats.mjs').InstallStep;
    try?: 1 | 2 | 3 | 4;
    kiln?: string;
    system?: import('./install-stats.mjs').ClientSystem;
  };
  screen?: StartupScreen;
  note?: string;
  contact?: string;
  excerpt?: import('../../../tools/remote-bench/log-excerpt.mjs').ReviewedLog;
}
export interface FollowUp {
  id: string;
  kind: RequestKind;
  reference?: string;
  at: number;
}
export interface Outcome {
  id: string;
  kind: RequestKind;
  at: number;
  value?: string;
  declined?: boolean;
  size?: number;
  /** The boot image is deleted before the report. */
  gone?: true;
}
export interface Message {
  id: string;
  from: 'owner' | 'team';
  at: number;
  /** Missing when only files came. */
  text?: string;
  /** Only the beginning was kept. */
  cut?: true;
  /** How many attachments weren't kept. */
  files?: number;
}
export interface Receipt {
  id: string;
  frame: string;
  check: string;
  copy: CopyKind;
  title: string;
  body: string;
  note?: string;
  contact?: string;
  excerpt?: string;
  created: number;
  expires: number;
  opened?: number;
  request?: FollowUp;
  items: Outcome[];
  /** Our last reply. */
  reply?: { text: string; at: number };
  /** What the owner answered by email, and our replies before the last one, oldest first. */
  messages?: Message[];
  /** Whether Gather mails about replies: `off` has no mail service, `stopped` was stopped, `refused` can't be mailed. */
  mail?: 'on' | 'sent' | 'failed' | 'refused' | 'stopped' | 'off';
  /** Our last message wasn't emailed, because the report had all its emails. */
  unmailed?: true;
  upload?: { id: string; offset: number; size: number };
}
/** What this Gather can do for a report, asked before Kiln promises any of it. */
export interface Offers {
  /** A report lives a week when Kiln asks for it. */
  week: boolean;
  /** Or until nothing happened to it for a month. */
  month?: boolean;
  /** Emails about a reply go out. */
  mail: boolean;
  /** They can be answered by email. */
  answers?: boolean;
}
/** What the link in a mail shows, on any device. */
export interface SharedReply {
  id: string;
  frame: string;
  title: string;
  stopped: string;
  created: number;
  expires: number;
  reply?: { text: string; at: number };
  asked?: { kind: RequestKind; at: number };
}
export declare function validAnswer(kind: RequestKind, value: string): boolean;
export declare function evidenceFor(
  check: Diagnosis['check'],
  during: Diagnosis['during'],
  loader: Diagnosis['loader'],
  copy: CopyKind,
): CopyKind;
export declare function validReport(facts: unknown, files: Record<string, readonly string[]>): facts is ReportFacts;
export declare function describeReport(
  facts: ReportFacts,
  words: Record<string, string>,
): { title: string; body: string };
export declare function optionsFor(report: Receipt): RequestKind[];
