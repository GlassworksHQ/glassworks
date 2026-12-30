// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// The RockUSB Loader wire format, built from first principles on two public standards:
//
//   * USB Mass Storage Class, Bulk-Only Transport (USB-IF): every command is a 31-byte Command
//     Block Wrapper (CBW, signature "USBC"), an optional data phase, then a 13-byte Command Status
//     Wrapper (CSW, signature "USBS"). The CBW carries a host-chosen tag that the CSW echoes back.
//   * Rockchip's RockUSB Loader command set: the SCSI-like opcodes a running Loader/U-Boot answers,
//     carried in the CBW's command block (CDB). Only the handful Kiln needs are here. Every CDB
//     byte layout below is cross-checked against a real Loader's read/write handlers.
//
// Nothing here touches the DOM or a USB API; it only builds and parses byte buffers, so it runs the
// same in the browser and in Node tests.

import { UnexpectedAnswer } from './errors.ts';

/** CBW signature, "USBC" as a little-endian u32 (bytes 55 53 42 43). */
export const CBW_SIGNATURE = 0x43425355;
/** CSW signature, "USBS" as a little-endian u32 (bytes 55 53 42 53). */
export const CSW_SIGNATURE = 0x53425355;

export const CBW_LENGTH = 31;
export const CSW_LENGTH = 13;

/** CBW `bmCBWFlags`: data moves device-to-host (IN) or host-to-device (OUT). */
export const CBW_FLAG_IN = 0x80;
export const CBW_FLAG_OUT = 0x00;

/** One logical sector. RockUSB LBA reads and writes are always whole 512-byte sectors. */
export const SECTOR_SIZE = 512;

/** The RockUSB Loader bulk opcodes Kiln uses (CDB byte 0). */
export const Opcode = {
  /** cbLen 6, no data: is the Loader ready. */
  TestUnitReady: 0x00,
  /** cbLen 6, 5 bytes IN: the raw flash id. */
  ReadFlashId: 0x01,
  /** cbLen 10, sectorCount*512 bytes IN: read eMMC by LBA. */
  ReadLba: 0x14,
  /** cbLen 10, sectorCount*512 bytes OUT: write eMMC by LBA. */
  WriteLba: 0x15,
  /** cbLen 6, 11 bytes IN: flash geometry. */
  ReadFlashInfo: 0x1a,
  /** cbLen 6, 16 bytes IN: chip id. */
  ReadChipInfo: 0x1b,
  /** cbLen 6, no data: reset the device (CDB[1] = subcode). */
  ResetDevice: 0xff,
} as const;

/**
 * A 31-byte CBW.
 *
 * Offsets (USB MSC BOT): 0..3 signature, 4..7 tag (LE), 8..11 dataTransferLength (LE), 12 flags,
 * 13 lun (low 4 bits), 14 cbLength (low 5 bits), 15.. CDB (padded to 16).
 */
export function buildCbw(tag: number, dataTransferLength: number, flags: number, lun: number, cdb: Uint8Array): Uint8Array {
  if (cdb.length === 0 || cdb.length > 16) throw new Error(`CDB must be 1..16 bytes, got ${cdb.length}`);
  const b = new Uint8Array(CBW_LENGTH);
  const v = new DataView(b.buffer);
  v.setUint32(0, CBW_SIGNATURE, true);
  v.setUint32(4, tag >>> 0, true);
  v.setUint32(8, dataTransferLength >>> 0, true);
  b[12] = flags & 0xff;
  b[13] = lun & 0x0f;
  b[14] = cdb.length & 0x1f;
  b.set(cdb, 15);
  return b;
}

export interface Csw {
  tag: number;
  /** dCSWDataResidue: bytes of the promised transfer that did not happen. */
  residue: number;
  /** bCSWStatus: 0 = passed, 1 = failed, 2 = phase error. */
  status: number;
}

/** Parses and validates a 13-byte CSW: 0..3 signature, 4..7 tag (LE), 8..11 residue (LE), 12 status. */
export function parseCsw(data: Uint8Array): Csw {
  if (data.length !== CSW_LENGTH) throw new UnexpectedAnswer(`CSW must be ${CSW_LENGTH} bytes, got ${data.length}`);
  const v = new DataView(data.buffer, data.byteOffset, data.byteLength);
  if (v.getUint32(0, true) !== CSW_SIGNATURE) throw new UnexpectedAnswer('CSW has a bad signature (not "USBS")');
  return { tag: v.getUint32(4, true), residue: v.getUint32(8, true), status: data[12]! };
}

// ---- CDBs ---------------------------------------------------------------
// RockUSB reuses SCSI command-block conventions: opcode in byte 0, and for the LBA commands the
// address and length are big-endian, exactly as SCSI READ(10)/WRITE(10) carry them.

/** A 6-byte CDB: opcode, then up to 5 more bytes the caller fills in. */
function cdb6(opcode: number, b1 = 0, b2 = 0, b3 = 0, b4 = 0, b5 = 0): Uint8Array {
  return Uint8Array.of(opcode, b1, b2, b3, b4, b5);
}

export const cdbTestUnitReady = (): Uint8Array => cdb6(Opcode.TestUnitReady);
export const cdbReadFlashId = (): Uint8Array => cdb6(Opcode.ReadFlashId);
export const cdbReadFlashInfo = (): Uint8Array => cdb6(Opcode.ReadFlashInfo);
export const cdbReadChipInfo = (): Uint8Array => cdb6(Opcode.ReadChipInfo);
export const cdbResetDevice = (subcode = 0): Uint8Array => cdb6(Opcode.ResetDevice, subcode & 0xff);

/**
 * A 10-byte LBA CDB for {@link Opcode.ReadLba}/{@link Opcode.WriteLba}:
 * byte 0 opcode, byte 1 reserved, bytes 2..5 start LBA (big-endian u32), byte 6 reserved,
 * bytes 7..8 sector count (big-endian u16), byte 9 reserved.
 */
export function cdbLba(opcode: number, startLba: number, sectorCount: number): Uint8Array {
  if (!Number.isInteger(startLba) || startLba < 0 || startLba > 0xffffffff) throw new Error(`start LBA out of range: ${startLba}`);
  if (!Number.isInteger(sectorCount) || sectorCount < 0 || sectorCount > 0xffff) throw new Error(`sector count out of range: ${sectorCount}`);
  const b = new Uint8Array(10);
  const v = new DataView(b.buffer);
  b[0] = opcode;
  v.setUint32(2, startLba >>> 0, false); // big-endian
  v.setUint16(7, sectorCount & 0xffff, false); // big-endian
  return b;
}
