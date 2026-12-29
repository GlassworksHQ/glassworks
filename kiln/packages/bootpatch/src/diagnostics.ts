// Only facts checked by the parser. Never keep a reference to the boot image or its resource table in an error.
export type BootRefusal =
  | { kind: 'bootTail' | 'resourceTail'; version: number; pageSize: number; region: 'afterBlocks' | 'beforeFooter' }
  | { kind: 'missingLogo' | 'missingKernelLogo' };

export class BootImageRefused extends Error {
  readonly reason: BootRefusal;
  constructor(message: string, reason: BootRefusal) {
    super(message);
    this.reason = reason;
  }
}
