// The Wall Display XL over RockUSB, as research/hardware.md reads it (rkdeveloptool ppt, 2026-11-30): the GPT layout
// Kiln insists on before it reads past the table, the two-copy loader partition, and the vendor read wall.
import type { RockUsbLayout } from '@glassworks/kiln-core';

const MiB = 1024 * 1024;
const sectors = (bytes: number) => bytes / 512;

export const XL_LAYOUT: RockUsbLayout = {
  // RK3566. Its Loader's chip info is read but untested on this panel; the RK356x family answers 3566 or 3568, and the
  // partition layout below is the real check of which device this is
  chips: ['3566', '3568'],
  gptSectors: 64, // 32 KiB: the protective MBR, the header and 128 entries
  parts: {
    uboot: { startLba: 0x4000, sectors: sectors(4 * MiB) },
    // misc: Android's bootloader message (read-only; wiping /data via misc breaks Shelly's cloud provisioning, research/hardware.md)
    misc: { startLba: 0x8000, sectors: sectors(4 * MiB) },
    vbmeta: { startLba: 0xc000, sectors: sectors(1 * MiB) },
    boot: { startLba: 0xc800, sectors: sectors(40 * MiB) },
    recovery: { startLba: 0x20800, sectors: sectors(128 * MiB) },
    cache: { startLba: 0x120800, sectors: sectors(384 * MiB) },
  },
  // uboot.img is two 2 MiB FIT copies, byte-identical on a stock panel; the SPL falls back to Copy B when Copy A is bad
  loader: { part: 'uboot', copyBytes: 2 * MiB },
  // reads at or past 32 MiB come back as 0xCC on the stock loader
  readWall: { lba: 65536, sectors: 16, fill: 0xcc },
  // only boot is writable via the installer link (Copy A goes through the loader path); misc is never written
  writable: ['boot'],
};

/**
 * The same layout with boot, recovery and cache scaled down, for the simulated device (sim.ts) and the tests: the loader
 * partition, misc, the GPT and the read wall stay where the real panel has them. Never the real install's.
 */
export const SIM_LAYOUT: RockUsbLayout = {
  ...XL_LAYOUT,
  parts: {
    uboot: XL_LAYOUT.parts.uboot!,
    misc: XL_LAYOUT.parts.misc!,
    vbmeta: XL_LAYOUT.parts.vbmeta!,
    boot: { startLba: 0xc800, sectors: 1024 },
    recovery: { startLba: 0xcc00, sectors: 256 },
    cache: { startLba: 0xcd00, sectors: 64 },
  },
};
