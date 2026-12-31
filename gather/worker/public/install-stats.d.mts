export type InstallPhase =
  'connect' | 'boot' | 'backup' | 'patch' | 'flash' | 'verify' | 'startup' | 'app' | 'setup' | 'download';
export type Milestone =
  'none' | 'connected' | 'matched' | 'backup' | 'written' | 'restored' | 'android' | 'copied' | 'installed';
export type AbandonReason = 'usbNotPicked' | 'tabClosed' | 'leftFlow';
export type ApkLine = 'generic' | 'legacy';
export type ApkAbi = 'arm64-v8a' | 'armeabi-v7a';
export type InstallStep = 'pick' | 'open' | 'read' | 'copy' | 'write' | 'restart' | 'return';
export type ClientSystem = 'windows' | 'macos' | 'linux' | 'chromeos' | 'android' | 'other';
/** `kiln`: this version of Kiln. `try`: 1st, 2nd, 3rd to 5th, later. Both, `system` and `step` are missing from older Kilns. */
export type Outcome = {
  frame: string;
  firmware?: string;
  build?: string;
  android?: number;
  kiln?: string;
  system?: ClientSystem;
  try?: 1 | 2 | 3 | 4;
} & (
  | { result: 'success'; duration: number }
  | { result: 'failure'; phase: InstallPhase; reason: string; last: Milestone; step?: InstallStep; detail?: string }
  | { result: 'abandoned'; phase: InstallPhase; reason: AbandonReason; last: Milestone; step?: InstallStep; detail?: string }
  | { result: 'download'; apkLine: ApkLine; abi: ApkAbi }
);
export type UndoStep = 'backup' | 'remove' | 'recovery' | 'restore' | 'verify' | 'done';
export interface UndoFacts {
  choice?: 'factory' | 'keep';
  source?: 'browser' | 'file';
  skippedRemove?: boolean;
  radio?: 'restored' | 'skipped' | 'unconfirmed';
}
export type UndoOutcome = UndoFacts & {
  frame: string;
  flow: 'undo';
  step: UndoStep;
  last: Milestone;
} & UndoResult;
export type UndoResult = (
  | { result: 'success'; step: 'done'; last: 'restored'; check: 'readBack' | 'accepted' | 'removed'; startup?: 'unchecked' | 'confirmed' }
  | { result: 'failure' | 'abandoned'; reason: string; detail?: string }
);
export declare const detailLimit: number;
export declare function timeBucket(ms: number): number;
export declare const examples: Record<'success' | 'failure' | 'abandoned' | 'download', Outcome> & { undo: UndoOutcome };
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
export declare const steps: Record<InstallStep, string>;
export declare const systems: Record<ClientSystem, string>;
/** Whether this part of an install can stop at this step; Gather refuses any other pair. */
export declare function stepFits(step: InstallStep, phase: InstallPhase): boolean;
export declare function kilnBuildTime(value: unknown): number | undefined;
export declare const errors: Record<string, string>;
export declare const abandonReasons: Record<AbandonReason, string>;
export declare function validOutcome(input: unknown, frames: object): input is Outcome | UndoOutcome;
