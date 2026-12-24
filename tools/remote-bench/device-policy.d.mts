import type { Proposal } from './view';
export type Range = { device: string; start: number; count: number; address?: number; target: string };
export function readSpec(
  transport: string,
  command: string,
): { target: string; limit?: number; size?: number; range?: Range } | undefined;
export function flashRange(command: string, size: number): Range | undefined;
export function rawScript(commands: string[]): Range[] | undefined;
export function prohibited(transport: string, commands: string[]): boolean;
export function canArm(p: Proposal): boolean;
export function armKey(p: Proposal): string;
export function readsOnly(transport: string, commands: string[]): boolean;
export function adbPath(path: string): boolean;
