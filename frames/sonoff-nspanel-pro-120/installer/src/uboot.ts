// The NSPanel Pro 120's U-Boot over the shared legacy-loader code (rockusb loader.ts): the stock payload this
// installer pins, the temporary loader it writes to Copy A, and how a copy is recognised. Background and every
// number here: research/hardware.md (bench log, step 8).
//
// `uboot` holds two Rockchip legacy second-loader images ("LOADER  " header + U-Boot payload), Copy A at LBA 16384
// and Copy B at 20480, 2 MiB apart, byte-identical on a stock panel. The miniloader checks each copy's SHA-256 and
// Rockchip CRC-32; nothing is signed. One instruction in U-Boot's RockUSB read path fills any read past 32 MiB with
// 0xCC. The patch changes that `b.ls #40` to `b #40` in Copy A only, re-seals Copy A, and leaves Copy B as the
// stock fallback. Restore rebuilds Copy A from Copy B.
import { inspectLoaderImage, patchLoaderReadLimit } from '@glassworks/rockusb';
import type { MakeLoader } from '@glassworks/kiln-core';

/** Header SHA-256 of the stock U-Boot this patch was worked out on (NSPanel120P 3.7.0, 2024-12-09). */
export const STOCK_LOADER_SHA256 = '38b96a1b8173c1e2fe0901b690aaec9305fa69552fe40bb7e98fb1ba9245f539';

/** Why a stock copy was refused, or its seal and pin checks pass: nothing here writes. */
export async function checkStockLoader(stock: Uint8Array, pin: string | null): Promise<void> {
  const info = await inspectLoaderImage(stock);
  if (pin !== null && info.hash !== pin) {
    throw new Error(`the stock loader is not the 3.7.0 U-Boot this installer pins (header SHA-256 ${info.hash.slice(0, 16)}…, expected ${pin.slice(0, 16)}…)`);
  }
}

/**
 * The temporary loader, made from the stock Copy A (Copy B's bytes) with the read wall lifted. `pin`: the stock
 * header hash the image must be, or null in the tests' synthetic panel. No device access.
 */
export function loaderFrom(pin: string | null): MakeLoader {
  return async (stock) => {
    await checkStockLoader(stock, pin);
    return (await patchLoaderReadLimit(stock)).patched;
  };
}

/** The real install's temporary loader: only the stock 3.7.0 U-Boot may be patched. */
export const temporaryLoader: MakeLoader = loaderFrom(STOCK_LOADER_SHA256);

/**
 * Whether a loader copy is already Kiln's temporary one: its seal verifies and its read guard is gone, so the patch
 * has nothing to flip. Anything else (a signed copy, a bad seal, a copy with the guard) is false.
 */
export async function isTemporaryLoader(copy: Uint8Array): Promise<boolean> {
  try {
    await patchLoaderReadLimit(copy);
    return false;
  } catch (e) {
    return /found 0/.test((e as Error).message);
  }
}
