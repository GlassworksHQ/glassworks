// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// One RockUSB Loader session over a bulk transport. Each command is the standard USB MSC Bulk-Only
// Transport exchange: send a CBW, move the data phase, read the CSW, and check its tag and status.
// LBA reads and writes are chunked into 64 KiB (128-sector) transfers so a whole partition streams
// without one giant USB buffer, and every write can be read back and compared.
import {
  CBW_FLAG_IN,
  CBW_FLAG_OUT,
  CSW_LENGTH,
  Opcode,
  SECTOR_SIZE,
  buildCbw,
  cdbLba,
  cdbReadChipInfo,
  cdbReadFlashId,
  cdbReadFlashInfo,
  cdbResetDevice,
  cdbTestUnitReady,
  parseCsw,
} from './protocol.ts';
import { CommandRefused, RockUsbError, UnexpectedAnswer, UsbTimeoutError } from './errors.ts';
import type { RockUsbTransport } from './transport.ts';

/** 128 sectors = 64 KiB, the per-transfer chunk for LBA reads and writes. */
export const CHUNK_SECTORS = 128;

export interface FlashInfo {
  /** Total addressable sectors (LE u32). */
  totalSectors: number;
  /** Sectors per erase block (LE u16). */
  blockSizeSectors: number;
  /** Page size code. */
  pageSize: number;
  eccBits: number;
  accessTime: number;
  manufacturerCode: number;
  raw: Uint8Array;
}

export interface ChipInfo {
  /** The decoded chip id, e.g. "3568": the first four bytes are the id in reverse ASCII order. */
  chip: string;
  raw: Uint8Array;
}

/** Progress for a long read or write, in sectors. */
export type ProgressFn = (done: number, total: number) => void;

/** The reset reply could not be decoded. This differs from a reply reporting a failed reset. */
export class MalformedResetStatus extends RockUsbError {}

const RESET_STATUS_TIMEOUT_MS = 2_000;

export class RockUsbDevice {
  /** Each session starts somewhere else, so an answer left by an earlier one never has the tag this one waits for. */
  private tag = new DataView(crypto.getRandomValues(new Uint8Array(4)).buffer).getUint32(0);
  private queue: Promise<void> = Promise.resolve();

  constructor(private readonly transport: RockUsbTransport, readonly lun = 0) {}

  private nextTag(): number {
    this.tag = ((this.tag + 1) >>> 0) || 1;
    return this.tag;
  }

  /** Serializes complete BOT exchanges (CBW + data + CSW) on this device instance. */
  private enqueue<T>(fn: () => Promise<T>): Promise<T> {
    const run = this.queue.then(fn, fn);
    this.queue = run.then(() => undefined, () => undefined);
    return run;
  }

  /**
   * `readChipInfo` as a session's first command: an answer to an earlier command may still be queued, or this one's come
   * late. Reads away what is there and asks again, at most twice, and never a device that stays silent. A device that
   * answers gets nothing but the one command. A device that is gone by then is that error, not the first one.
   */
  async readChipInfoFirst(onDrained?: (bytes: number) => void): Promise<ChipInfo> {
    for (let ask = 1; ; ask++) {
      try { return await this.readChipInfo(); } catch (e) {
        const silent = e instanceof UsbTimeoutError;
        if (ask === 3 || (silent && ask > 1) || !this.transport.drain) throw e;
        let bytes = await this.drain();
        if (!bytes && silent) bytes = await this.drain(); // its answer may just be on the way
        // what was left may have been part of the answer that made no sense
        if (!bytes && !(e instanceof UnexpectedAnswer)) throw e;
        if (bytes) onDrained?.(bytes);
      }
    }
  }

  private drain(): Promise<number> {
    return this.enqueue(async () => (await this.transport.drain?.()) ?? 0);
  }

  /** Closes the underlying USB transport. */
  async close(): Promise<void> {
    await this.transport.close();
  }

  /**
   * One Bulk-Only Transport command. Sends the CBW, runs the data phase (IN returns the bytes, OUT
   * sends `dataOut`), then reads and checks the CSW. `tolerateNoStatus` lets reset skip a CSW the
   * device may never send because it re-enumerates mid-command.
   */
  private command(
    cdb: Uint8Array,
    flags: number,
    dataLength: number,
    dataOut?: Uint8Array,
    tolerateNoStatus = false,
    allowResidue = false,
  ): Promise<Uint8Array | undefined> {
    const opcode = new DataView(cdb.buffer, cdb.byteOffset, cdb.byteLength).getUint8(0);
    return this.enqueue(async () => {
      const tag = this.nextTag();
      await this.transport.bulkOut(buildCbw(tag, dataLength, flags, this.lun, cdb));
      let data: Uint8Array | undefined;
      if (dataLength > 0) {
        if (flags === CBW_FLAG_IN) data = await this.transport.bulkIn(dataLength);
        else await this.transport.bulkOut(dataOut!);
      }
      let status;
      try {
        status = await this.transport.bulkIn(CSW_LENGTH, tolerateNoStatus ? RESET_STATUS_TIMEOUT_MS : undefined);
      } catch (e) {
        if (tolerateNoStatus) return data;
        throw e;
      }
      let csw;
      try {
        csw = parseCsw(status);
      } catch (e) {
        if (opcode !== Opcode.ResetDevice || !(e instanceof Error)) throw e;
        throw new MalformedResetStatus(e.message, { cause: e });
      }
      if (csw.tag !== tag) throw new UnexpectedAnswer(`CSW tag ${csw.tag} does not match CBW tag ${tag}`);
      const name = `0x${opcode.toString(16).padStart(2, '0')}`;
      if (csw.status !== 0) {
        throw new CommandRefused(`RockUSB command ${name} failed (CSW status ${csw.status})`);
      }
      if (csw.residue !== 0 && !allowResidue) {
        throw new UnexpectedAnswer(`RockUSB command ${name} returned nonzero CSW residue (${csw.residue} bytes)`);
      }
      return data;
    });
  }

  /**
   * Is the Loader ready to take commands. It has no data phase, so a residue can't mean a short
   * transfer: some vendor Loaders (a PX30 U-Boot, 0x06000000) put a progress count there instead.
   * Only the status decides.
   */
  async testUnitReady(): Promise<void> {
    await this.command(cdbTestUnitReady(), CBW_FLAG_IN, 0, undefined, false, true);
  }

  /** The raw 5-byte flash id. */
  async readFlashId(): Promise<Uint8Array> {
    return (await this.command(cdbReadFlashId(), CBW_FLAG_IN, 5))!;
  }

  /** Flash geometry: total sectors, block/page sizes, ECC, and the manufacturer code. */
  async readFlashInfo(): Promise<FlashInfo> {
    const raw = (await this.command(cdbReadFlashInfo(), CBW_FLAG_IN, 11))!;
    const v = new DataView(raw.buffer, raw.byteOffset, raw.byteLength);
    return {
      totalSectors: v.getUint32(0, true),
      blockSizeSectors: v.getUint16(4, true),
      pageSize: raw[6]!,
      eccBits: raw[7]!,
      accessTime: raw[8]!,
      manufacturerCode: raw[9]!,
      raw,
    };
  }

  /** The chip id. The first four of 16 raw bytes are the id in reverse ASCII (38 36 35 33 -> "3568"). */
  async readChipInfo(): Promise<ChipInfo> {
    const raw = (await this.command(cdbReadChipInfo(), CBW_FLAG_IN, 16))!;
    let chip = '';
    for (let i = 3; i >= 0; i--) {
      const c = raw[i]!;
      if (c >= 0x20 && c < 0x7f) chip += String.fromCharCode(c);
    }
    return { chip, raw };
  }

  /** Reads `sectorCount` sectors from `startLba`, in 64 KiB chunks, returning the bytes as one array. */
  async readLba(startLba: number, sectorCount: number, onProgress?: ProgressFn): Promise<Uint8Array> {
    if (!Number.isInteger(startLba) || startLba < 0 || !Number.isInteger(sectorCount) || sectorCount < 0 || startLba + sectorCount > 0x1_0000_0000) {
      throw new RockUsbError(`invalid LBA read range: start=${startLba}, count=${sectorCount}`);
    }
    const out = new Uint8Array(sectorCount * SECTOR_SIZE);
    let done = 0;
    while (done < sectorCount) {
      const n = Math.min(CHUNK_SECTORS, sectorCount - done);
      const chunk = (await this.command(cdbLba(Opcode.ReadLba, startLba + done, n), CBW_FLAG_IN, n * SECTOR_SIZE))!;
      out.set(chunk, done * SECTOR_SIZE);
      done += n;
      onProgress?.(done, sectorCount);
    }
    return out;
  }

  /** Writes whole sectors to `startLba`, in 64 KiB chunks. Refuses data that is not a multiple of 512. */
  async writeLba(startLba: number, data: Uint8Array, onProgress?: ProgressFn): Promise<void> {
    if (data.length % SECTOR_SIZE !== 0) {
      throw new RockUsbError(`write must be a whole number of ${SECTOR_SIZE}-byte sectors, got ${data.length} bytes`);
    }
    const sectorCount = data.length / SECTOR_SIZE;
    if (!Number.isInteger(startLba) || startLba < 0 || startLba + sectorCount > 0x1_0000_0000) {
      throw new RockUsbError(`invalid LBA write range: start=${startLba}, count=${sectorCount}`);
    }
    let done = 0;
    while (done < sectorCount) {
      const n = Math.min(CHUNK_SECTORS, sectorCount - done);
      const slice = data.subarray(done * SECTOR_SIZE, (done + n) * SECTOR_SIZE);
      await this.command(cdbLba(Opcode.WriteLba, startLba + done, n), CBW_FLAG_OUT, n * SECTOR_SIZE, slice);
      done += n;
      onProgress?.(done, sectorCount);
    }
  }

  /**
   * Writes whole sectors, then reads the same range back and compares byte for byte, throwing on any
   * mismatch. Progress counts the write and the read-back as one pass of `2 * sectorCount` sectors.
   */
  async writeLbaAndVerify(startLba: number, data: Uint8Array, onProgress?: ProgressFn): Promise<void> {
    if (data.length % SECTOR_SIZE !== 0) {
      throw new RockUsbError(`write must be a whole number of ${SECTOR_SIZE}-byte sectors, got ${data.length} bytes`);
    }
    const total = (data.length / SECTOR_SIZE) * 2;
    await this.writeLba(startLba, data, onProgress && ((d, t) => onProgress(d, t * 2)));
    const base = data.length / SECTOR_SIZE;
    const readBack = await this.readLba(startLba, base, onProgress && ((d) => onProgress(base + d, total)));
    for (let i = 0; i < data.length; i++) {
      if (readBack[i] !== data[i]) {
        const lba = startLba + Math.floor(i / SECTOR_SIZE);
        throw new RockUsbError(`read-back mismatch at LBA ${lba} byte ${i % SECTOR_SIZE}: wrote 0x${data[i]!.toString(16)}, read 0x${readBack[i]!.toString(16)}`);
      }
    }
  }

  /** Resets the device. Subcode 0 is a normal reset; the Loader may re-enumerate before any CSW. */
  async reset(subcode = 0): Promise<void> {
    await this.command(cdbResetDevice(subcode), CBW_FLAG_OUT, 0, undefined, true);
  }
}
