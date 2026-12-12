// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// The read-only core of the RockUSB backup page: what it learns from a Loader, and how it streams the
// whole eMMC out. It only ever sends read commands (flash info, chip info, READ_LBA); it never calls
// writeLba, writeLbaAndVerify or reset. Unplugging USB is how the panel leaves Loader.
import { RockUsbDevice, SECTOR_SIZE, parseGpt, type GptPartition } from '../../../kiln/packages/rockusb/src/index.ts';
import { Sha256 } from './sha256.ts';

/** 32 MiB, where Shelly's U-Boot starts filling reads with 0xCC. */
export const WALL_LBA = 65536;
/** Sectors per window handed to the sink: 4 MiB, read as 64 KiB RockUSB transfers. */
export const WINDOW_SECTORS = 8192;

export interface LoaderFacts {
  chip: string;
  totalSectors: number;
  manufacturerCode: number;
  /** GPT partitions, or the reason none could be read. */
  partitions: GptPartition[] | string;
  /** true: reads past 32 MiB come back as 0xCC. undefined: the flash is too small to tell. */
  readWall: boolean | undefined;
}

export async function inspect(dev: RockUsbDevice): Promise<LoaderFacts> {
  // No TEST_UNIT_READY: Sonoff's U-Boot answers it with a nonzero CSW residue (0x06000000 seen on an
  // NSPanel Pro 120, 2026-12-11), which @glassworks/rockusb rejects. The backup doesn't need it.
  const chip = (await dev.readChipInfo()).chip;
  const flash = await dev.readFlashInfo();
  let partitions: GptPartition[] | string;
  try {
    partitions = parseGpt(await dev.readLba(0, 34)).partitions;
  } catch (e) {
    partitions = (e as Error).message;
  }
  let readWall: boolean | undefined;
  if (flash.totalSectors > WALL_LBA + 16) {
    const probe = await dev.readLba(WALL_LBA, 16);
    readWall = probe.every((b) => b === 0xcc);
  }
  return { chip, totalSectors: flash.totalSectors, manufacturerCode: flash.manufacturerCode, partitions, readWall };
}

export interface StreamProgress { doneSectors: number; totalSectors: number }

/**
 * Reads sectors [0, totalSectors) in {@link WINDOW_SECTORS} windows, hands each window to `sink` in
 * order (if given), and returns the SHA-256 of everything read. `shouldStop` lets the page cancel.
 */
export async function streamAll(
  dev: RockUsbDevice,
  totalSectors: number,
  sink: ((chunk: Uint8Array) => Promise<void>) | undefined,
  onProgress?: (p: StreamProgress) => void,
  shouldStop?: () => boolean,
): Promise<string> {
  if (!Number.isInteger(totalSectors) || totalSectors <= 0) throw new Error(`bad flash size: ${totalSectors} sectors`);
  const sha = new Sha256();
  let done = 0;
  while (done < totalSectors) {
    if (shouldStop?.()) throw new Error('stopped');
    const n = Math.min(WINDOW_SECTORS, totalSectors - done);
    const chunk = await dev.readLba(done, n);
    if (chunk.length !== n * SECTOR_SIZE) throw new Error(`short read at LBA ${done}: ${chunk.length} bytes`);
    sha.update(chunk);
    if (sink) await sink(chunk);
    done += n;
    onProgress?.({ doneSectors: done, totalSectors });
  }
  return sha.digestHex();
}
