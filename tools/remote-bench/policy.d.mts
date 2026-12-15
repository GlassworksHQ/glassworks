export const transports: string[];
export const grantMs: number;
export function canAutoApprove(p: { kind: string; transport: string; impact: string; commands: string[] }): boolean;
export function redact(text: string): string;
export function kilnDiagnostic(transport: string, commands: string[]): boolean;
export function hostedDiagnostic(p: unknown): boolean;
