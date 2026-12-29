export interface ReviewedLog {
  reviewed: true;
  text: string;
}
export function logExcerpt(lines: readonly string[]): string[];
export function reviewedLog(value: unknown): value is ReviewedLog;
