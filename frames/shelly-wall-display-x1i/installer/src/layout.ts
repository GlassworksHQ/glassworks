// The Wall Display X1i (Cally, RK3326-S) over RockUSB, verified from real GPT on 2026-12-20.
import type { RockUsbLayout } from '@glassworks/kiln-core';

const MiB = 1024 * 1024;
const sectors = (bytes: number) => bytes / 512;

export const X1I_LAYOUT: RockUsbLayout = {
  chips: ['3326'],
  gptSectors: 64,
  modelPart: { name: 'stback', startLba: 0x1d8800, sectors: sectors(128 * MiB) },
  parts: {
    uboot: { startLba: 0x4000, sectors: sectors(4 * MiB) },
    misc: { startLba: 0x8000, sectors: sectors(4 * MiB) },
    vbmeta: { startLba: 0xc000, sectors: sectors(1 * MiB) },
    boot: { startLba: 0xc800, sectors: sectors(40 * MiB) },
    recovery: { startLba: 0x20800, sectors: sectors(96 * MiB) },
    cache: { startLba: 0x110800, sectors: sectors(384 * MiB) },
  },
  // uboot.img holds two byte-identical 2 MiB legacy LOADER copies (Copy A + Copy B).
  loader: { part: 'uboot', copyBytes: 2 * MiB },
  readWall: { lba: 65536, sectors: 16, fill: 0xcc },
  writable: ['boot'],
};

export const SIM_LAYOUT: RockUsbLayout = {
  ...X1I_LAYOUT,
  parts: {
    uboot: X1I_LAYOUT.parts.uboot!,
    misc: X1I_LAYOUT.parts.misc!,
    vbmeta: X1I_LAYOUT.parts.vbmeta!,
    boot: { startLba: 0xc800, sectors: 1024 },
    recovery: { startLba: 0xcc00, sectors: 256 },
    cache: { startLba: 0xcd00, sectors: 64 },
  },
};
