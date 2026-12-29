export type InstallPhase =
  'connect' | 'boot' | 'backup' | 'patch' | 'flash' | 'verify' | 'startup' | 'app' | 'setup' | 'download';
export type Milestone =
  'none' | 'connected' | 'matched' | 'backup' | 'written' | 'restored' | 'android' | 'copied' | 'installed';
export type Outcome =
  | { frame: string; result: 'success'; android: number; duration: number }
  | { frame: string; result: 'failure'; phase: InstallPhase; reason: string; last: Milestone };
export declare function timeBucket(ms: number): number;
export declare function androidMajor(release: unknown): number;
export declare const errors: Record<string, string>;
export declare function validOutcome(input: unknown, frames: object): input is Outcome;
