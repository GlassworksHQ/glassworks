// The NSPanel Pro 120's U-Boot over the shared legacy-loader code (rockusb loader.ts): the temporary loader
// written to Copy A, and how a copy is recognised. Background and every number here: research/hardware.md
// (bench log, step 8; stock 4.5.3, #2410).
//
// `uboot` holds two Rockchip legacy second-loader images ("LOADER  " header + U-Boot payload), Copy A at LBA 16384
// and Copy B at 20480, 2 MiB apart, byte-identical on a stock panel. The miniloader checks each copy's SHA-256 and
// Rockchip CRC-32; nothing is signed. One instruction in U-Boot's RockUSB read path fills any read past 32 MiB with
// 0xCC. The patch changes that `b.ls #40` to `b #40` in Copy A only, and, as on the Wall Display XL, nops the
// `b.ne` after the boot-mode read's BOOT_LOADER (0x5242c301) compare, so every reset comes back to Loader with no
// pad (research/hardware.md, "Loader again after a reset"). It re-seals Copy A and leaves Copy B as the stock
// fallback. Restore rebuilds Copy A from Copy B, and the reset after it starts Android.
//
// As on the Wall Display XL, the live installer verifies the loader structurally (unsigned `signTag === 0`, intact
// CRC-32 + SHA-256 seal, exactly one read-guard pattern, exactly one BOOT_LOADER compare, byte-diff restricted to
// those two words and the seal) instead of pinning a single firmware's U-Boot timestamp hash: SONOFF rebuilds
// U-Boot on each release (3.7.0 and 4.5.3 both share identical patch offsets 0xf1b4 / 0x3188, #2410).
import { inspectLoaderImage, patchLoaderReadLimit } from '@glassworks/rockusb';
import type { MakeLoader } from '@glassworks/kiln-core';

/** Header SHA-256 of the stock 3.7.0 U-Boot this patch was first worked out on (NSPanel120P 3.7.0, 2024-12-09). */
export const STOCK_LOADER_SHA256 = '38b96a1b8173c1e2fe0901b690aaec9305fa69552fe40bb7e98fb1ba9245f539';

/** Why a stock copy was refused, or its seal (and optional pin) checks pass: nothing here writes. */
export async function checkStockLoader(stock: Uint8Array, pin: string | readonly string[] | null = null): Promise<void> {
  const info = await inspectLoaderImage(stock);
  const pins = pin === null ? null : typeof pin === 'string' ? [pin] : pin;
  if (pins !== null && !pins.includes(info.hash)) {
    throw new Error(`the stock loader is not a pinned stock U-Boot (header SHA-256 ${info.hash.slice(0, 16)}…)`);
  }
}

/**
 * The temporary loader, made from the stock Copy A (Copy B's bytes) with the read wall lifted and Loader on every
 * reset. `pin`: optional header SHA-256 (or list) to require in addition to structural verification; `null` (default)
 * relies on `inspectLoaderImage` and `patchLoaderReadLimit`, matching the Wall Display XL. No device access.
 */
export function loaderFrom(pin: string | readonly string[] | null = null): MakeLoader {
  return async (stock) => {
    await checkStockLoader(stock, pin);
    return (await patchLoaderReadLimit(stock, { autoLoader: true })).patched;
  };
}

/** The real install's temporary loader: verified structurally by `patchLoaderReadLimit` (unsigned, intact seal, exact guard patterns). */
export const temporaryLoader: MakeLoader = loaderFrom(null);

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
