import type { Diagnosis, StartupScreen } from '../../../kiln/apps/kiln/src/wizard/diagnosis';
import type { Diagnostic } from '../../../kiln/apps/kiln/src/report/diagnostics';
export declare const maxBoot: number;
export declare const pieceSize: number;
export declare const lifetime: number;
export declare const week: number;
export declare const readable: number;
export declare const longest: number;
export declare const longestText: number;
export declare const maxReports: number;
export declare const longestNote: number;
/** What a report without a failure of ours is about. */
export type Told = 'problem' | 'works';
export declare const told: readonly Told[];
export declare const noFrame: 'kiln';
export declare const noStop: string;
export declare const flows: Record<'usb' | 'browser' | 'sideload' | 'other', string>;
export declare const systemKinds: Record<'stock' | 'custom', string>;
export declare const stages: Record<'done' | 'stopped' | 'device' | 'get' | 'setup' | 'kiln', string>;
export declare const grades: readonly string[];
export declare const summaries: readonly string[];
export declare const shortTexts: Record<'where' | 'browser' | 'model' | 'rom' | 'android' | 'abi', [length: number, never: RegExp]>;
export declare function isStepText(id: string): boolean;
export declare function placesOf(words: Record<string, string>, devices: readonly { name: string; short?: string }[]): (where: string) => boolean;
export declare function headline(check: string, words: Record<string, string>): string;
export declare function isVersion(value: unknown): value is string;
export declare function isReference(value: unknown): value is string;
export declare function referenceOf(key: string): Promise<string>;
/** What Kiln read of a device, or its owner typed. */
export interface DeviceFacts {
  /** The id of a device we have tested, when Kiln recognized it. */
  id?: string;
  model?: string;
  android?: string;
  abi?: string;
  os?: keyof typeof systemKinds;
  /** Which custom Android. */
  rom?: string;
  /** The version of Glassworks. */
  app?: string;
  flow?: keyof typeof flows;
  stage?: keyof typeof stages;
  clarity?: string;
}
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
/** What a report is about: a failure as Kiln diagnosed it, or what somebody tells us. */
export type About = Omit<Diagnosis, 'check'> & { check: Diagnosis['check'] | Told };
export interface ReportFacts extends About {
  frame: string;
  /** Where in Kiln: the page and its step. */
  where?: string;
  browser?: string;
  /** How far Kiln got. */
  summary?: Diagnostic;
  device?: DeviceFacts;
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
  /** Its short name. Missing on reports from before they had one. */
  reference?: string;
  /** Its public issue: `waits` until GitHub opened it, or `can` be opened by a maintainer. */
  issue?: { state: 'can' | 'waits' | 'open' | 'completed' | 'ended'; number?: number; down?: true };
  /** It works on a device that isn't in our list. */
  unlisted?: true;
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
  /** An email went out that says the report came. */
  confirmed?: true;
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
  /** Reports from every step, with or without a failure, with long notes. */
  every?: boolean;
  /** Emails about a reply go out. */
  mail: boolean;
  /** Public issues are on: Kiln shows what would be in one, and says so with the report. */
  issues?: boolean;
  /** One goes out when a report comes, too, if Kiln asks for it. */
  confirms?: boolean;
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
  check: ReportFacts['check'],
  during: Diagnosis['during'],
  loader: Diagnosis['loader'],
  copy: CopyKind,
): CopyKind;
export declare function validReport(facts: unknown, files: Record<string, readonly string[]>, devices?: readonly string[]): facts is ReportFacts;
export declare function describeReport(
  facts: ReportFacts,
  words: Record<string, string>,
  name: string,
): { title: string; body: string };
export declare function optionsFor(report: Receipt): RequestKind[];
