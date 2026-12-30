export type InstallPhase =
  'connect' | 'boot' | 'backup' | 'patch' | 'flash' | 'verify' | 'startup' | 'app' | 'setup' | 'download';
export type Milestone =
  'none' | 'connected' | 'matched' | 'backup' | 'written' | 'restored' | 'android' | 'copied' | 'installed';
export type AbandonReason = 'usbNotPicked' | 'tabClosed' | 'leftFlow';
export type ApkLine = 'generic' | 'legacy';
export type ApkAbi = 'arm64-v8a' | 'armeabi-v7a';
export type Outcome = { frame: string; firmware?: string; build?: string; android?: number } & (
  | { result: 'success'; duration: number }
  | { result: 'failure'; phase: InstallPhase; reason: string; last: Milestone }
  | { result: 'abandoned'; phase: InstallPhase; reason: AbandonReason; last: Milestone }
  | { result: 'download'; apkLine: ApkLine; abi: ApkAbi }
);
export declare function timeBucket(ms: number): number;
export declare const examples: Record<'success' | 'failure' | 'abandoned' | 'download', Outcome>;
export declare function androidMajor(release: unknown): number;
export declare function firmwareVersion(frame: string, value: unknown): string | undefined;
export declare function osBuild(frame: string, value: unknown): string | undefined;
export declare function firmwareBuild(frame: string, value: unknown): string | undefined;
export declare function firmwareFromPackage(frame: string, dump: unknown): string | undefined;
export declare function firmwareFromVendorProp(frame: string, out: unknown): string | undefined;
export declare function usbVersion(
  frame: string,
  device: { release: string; fingerprint?: string },
): { android?: number; build?: string };
export declare function usbVersionProp(frame: string): string;
export declare function firmwareProps(frame: string): string[];
export declare function versionSources(frame: string): {
  buildProps: string[];
  firmwareProps: string[];
  firmwarePkg?: string;
  firmwareCmd?: string;
};
export declare const errors: Record<string, string>;
export declare const abandonReasons: Record<AbandonReason, string>;
export declare function validOutcome(input: unknown, frames: object): input is Outcome;
