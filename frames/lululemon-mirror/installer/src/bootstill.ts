// The boot animation for Stock-in-place: stock's /system/media/bootanimation.zip can only be overwritten in its own
// blocks, at its own size (22,901 bytes on stock 1.24.0, as services.jar is), so the full animation doesn't fit. Kiln
// writes branding/lululemon-mirror/bootanimation-compact.zip (branding/boot/compact.py: upright, as stock's own is,
// built within that size) padded to the stock file's exact length with padZipToExactLength.
import { zipEntry } from '@glassworks/app-adb';
import type { FileOrigin } from '@glassworks/kiln-core';
import { crc32, padZipToExactLength, parseZipEntries } from './stock';

/** Kiln's staged asset with the compact animation (kiln/scripts/stage-assets.mjs), from branding/lululemon-mirror. */
export const BOOT_ANIMATION_ASSET = 'mirror-bootanimation-compact';
/** Where stock keeps the boot animation Android 6 plays (no /oem on the Mirror; research/stock-firmware-probe.md). */
export const STOCK_BOOT_ANIMATION_PATH = '/system/media/bootanimation.zip';
/** The restore point's copy of stock's boot animation. */
export const ORIGINAL_BOOT = 'bootanimation.zip.orig';

/** The compact animation at exactly `size` bytes, stock's: its zip comment pads it, and nothing else moves. */
export function bootInPlaceZip(compact: Uint8Array, size: number): Uint8Array {
  return padZipToExactLength(compact, size);
}

/**
 * Whose boot animation this is, by what's in it: a whole ZIP that ends without a comment is lululemon's, one padded with
 * zeros as bootInPlaceZip pads ours is an install's. One whose files don't match their checksums was cut short by a
 * stopped write, and anything else isn't known. Checked on a copy of the stock 1.24.0 file (research/second-install-undo.md).
 */
export async function bootAnimationOrigin(zip: Uint8Array): Promise<FileOrigin> {
  try {
    const { list, eocd } = parseZipEntries(zip);
    if (!list.length) return 'unknown';
    for (const e of list) {
      const data = await zipEntry(zip, e.name);
      if (!data || data.length !== e.usize || crc32(data) !== e.crc) return 'unknown';
    }
    const padding = zip.subarray(eocd + 22);
    return !padding.length ? 'original' : padding.every((x) => x === 0) ? 'changed' : 'unknown';
  } catch { return 'unknown'; }
}
