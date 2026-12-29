export type InstallPhase =
  'connect' | 'boot' | 'backup' | 'patch' | 'flash' | 'verify' | 'startup' | 'app' | 'setup' | 'download';
export type Milestone =
  'none' | 'connected' | 'matched' | 'backup' | 'written' | 'restored' | 'android' | 'copied' | 'installed';
export type Outcome = { frame: string; firmware?: string; android?: number } & (
  { result: 'success'; duration: number } | { result: 'failure'; phase: InstallPhase; reason: string; last: Milestone }
);
export declare function timeBucket(ms: number): number;
export declare const examples: Record<'success' | 'failure' | 'tablet', Outcome>;
export declare function androidMajor(release: unknown): number;
export declare function firmwareBuild(frame: string, value: unknown): string | undefined;
export declare function usbVersion(
  frame: string,
  device: { release: string; fingerprint?: string },
): { android?: number; firmware?: string };
export declare function usbVersionProp(frame: string): string;
export declare function firmwareProps(frame: string): string[];
export declare const errors: Record<string, string>;
export declare function validOutcome(input: unknown, frames: object): input is Outcome;
