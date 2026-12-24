export declare const milestone: RegExp;
export declare function isMilestone(line: unknown): line is string;
export declare const states: readonly string[];
export declare const maxLines: number;
export declare const stepName: RegExp;
export declare const phaseName: RegExp;
export declare const frameName: RegExp;
export interface KilnProgress {
  frame: string;
  step: string;
  state: string;
  phase?: string;
  percent?: number;
  at?: number;
  total?: number;
  usb?: 'attached' | 'detached';
  lines?: string[];
}
export declare function readProgress(value: unknown): KilnProgress | undefined;
