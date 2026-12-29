// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// Proves that a panel's half-written boot image came from an interrupted restore of a specific
// backup, without storing any unit identifier. Before the first write, Kiln records truncated
// SHA-256 hashes of every 64 KiB block of the installed boot. Because both fastboot raw MMC flash
// (U-Boot fb_block.c) and RockUSB WriteLba write front to back without pre-erasing, an interrupted
// restore can only leave: a prefix matching the backup, a torn spot of at most 16 blocks (1 MiB),
// and the rest matching what was on the panel before the write, with at least one block changed.

import { toHex } from './backup';

export const INTERRUPTED_BLOCK_BYTES = 65_536;
export const INTERRUPTED_HASH_BYTES = 16;
export const INTERRUPTED_MAX_TORN_BLOCKS = 16;

export interface InterruptedRestoreRecord {
  backupBootSha256: string;
  length: number;
  before: string[];
  /** SHA-256 of the already-proven half-written boot when continuing a stopped restore. */
  continuedFromSha256?: string;
}

/** SHA-256 of each 64 KiB block of `boot` (the last block may be shorter), truncated to 16 bytes (32 hex chars). */
export async function blockHashes(boot: Uint8Array): Promise<string[]> {
  const out: string[] = [];
  for (let off = 0; off < boot.length; off += INTERRUPTED_BLOCK_BYTES) {
    const end = Math.min(off + INTERRUPTED_BLOCK_BYTES, boot.length);
    const slice = boot.subarray(off, end);
    const digest = await crypto.subtle.digest('SHA-256', slice as Uint8Array<ArrayBuffer>);
    out.push(toHex(digest.slice(0, INTERRUPTED_HASH_BYTES)));
  }
  return out;
}

/**
 * Returns true iff `installed` proves a front-to-back write of `backup` over `before` stopped partway:
 * 1. `installed`, `backup`, and `before` have the same length (exact byte length when `beforeLength` is given,
 *    and matching 64 KiB block count).
 * 2. The blocks decompose in order as: a prefix equal to `backup`, at most 16 torn blocks (1 MiB),
 *    and a suffix equal to `before` through the end. Blocks equal in both count for either side.
 * 3. At least one block differs from `before` (something was actually written).
 */
export async function isInterruptedRestore(
  installed: Uint8Array,
  backup: Uint8Array,
  before: readonly string[],
  beforeLength?: number,
): Promise<boolean> {
  if (installed.length === 0 || installed.length !== backup.length) return false;
  if (beforeLength !== undefined && installed.length !== beforeLength) return false;
  const count = Math.ceil(installed.length / INTERRUPTED_BLOCK_BYTES);
  if (before.length !== count) return false;

  const [instH, backH] = await Promise.all([blockHashes(installed), blockHashes(backup)]);

  // Something must have been written: at least one block must differ from `before`.
  let changed = false;
  for (let i = 0; i < count; i++) {
    if (instH[i] !== before[i]) {
      changed = true;
      break;
    }
  }
  if (!changed) return false;

  // Largest prefix whose blocks all match `backup`.
  let prefix = 0;
  while (prefix < count && instH[prefix] === backH[prefix]) prefix++;

  // Smallest suffix start whose remaining blocks all match `before`.
  let suffixStart = count;
  while (suffixStart > 0 && instH[suffixStart - 1] === before[suffixStart - 1]) suffixStart--;

  // Because blocks equal in both may belong to either side, a valid (prefix, torn <= 16, suffix)
  // split exists iff suffixStart - prefix <= INTERRUPTED_MAX_TORN_BLOCKS.
  return suffixStart - prefix <= INTERRUPTED_MAX_TORN_BLOCKS;
}
