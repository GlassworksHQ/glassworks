// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// A connection that can only read. It looks at what really goes out: a 31-byte command wrapper of one of the few commands
// below, or nothing. So whatever is built on it can't write, erase or restart a device, by mistake either.
import { CBW_FLAG_IN, CBW_LENGTH, CBW_SIGNATURE, Opcode } from './protocol.ts';
import type { RockUsbTransport } from './transport.ts';

/** Is it ready, what chip, how large, and its sectors. Nothing here changes a device. */
export const READ_COMMANDS: readonly number[] = [Opcode.TestUnitReady, Opcode.ReadChipInfo, Opcode.ReadFlashInfo, Opcode.ReadLba];

export class NotARead extends Error {
  override name = 'NotARead';
}

export class ReadOnlyRockUsb implements RockUsbTransport {
  constructor(private readonly inner: RockUsbTransport) {}

  get isMaskrom(): boolean | undefined { return this.inner.isMaskrom; }

  async bulkOut(data: Uint8Array, timeoutMs?: number): Promise<void> {
    const v = new DataView(data.buffer, data.byteOffset, data.byteLength);
    const command = data.length === CBW_LENGTH && v.getUint32(0, true) === CBW_SIGNATURE ? data[15] : undefined;
    if (command === undefined || !READ_COMMANDS.includes(command) || data[12] !== CBW_FLAG_IN) {
      throw new NotARead(`this connection only reads; ${command === undefined ? `${data.length} bytes` : `command 0x${command.toString(16)}`} not sent`);
    }
    await this.inner.bulkOut(data, timeoutMs);
  }

  bulkIn(length: number, timeoutMs?: number): Promise<Uint8Array> { return this.inner.bulkIn(length, timeoutMs); }

  /** Reads away what is left of an earlier session. It sends nothing (RockUsbTransport.drain). */
  get drain(): RockUsbTransport['drain'] {
    const { inner } = this;
    return inner.drain ? (quietMs, wholeMs) => inner.drain?.(quietMs, wholeMs) ?? Promise.resolve(0) : undefined;
  }

  /** Control transfers start code in the boot ROM. There is none that only reads. */
  controlOut(): Promise<void> { return Promise.reject(new NotARead('this connection only reads; no control transfer sent')); }

  close(): Promise<void> { return this.inner.close(); }
}
