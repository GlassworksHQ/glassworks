// The SONOFF NSPanel Pro (Gen 2) (PX30-S) over RockUSB, verified from real GPT on 2026-12-21.
import type { RockUsbLayout } from '@glassworks/kiln-core';

const MiB = 1024 * 1024;
const sectors = (bytes: number) => bytes / 512;

const GEN2_PARTS = {
  uboot: { startLba: 0x4000, sectors: sectors(4 * MiB) },
  misc: { startLba: 0x8000, sectors: sectors(4 * MiB) },
  dtbo: { startLba: 0xa000, sectors: sectors(4 * MiB) },
  vbmeta: { startLba: 0xc000, sectors: sectors(1 * MiB) },
  boot: { startLba: 0xc800, sectors: sectors(40 * MiB) },
  recovery: { startLba: 0x20800, sectors: sectors(96 * MiB) },
  cache: { startLba: 0x110800, sectors: sectors(384 * MiB) },
} as const;

export const GEN2_LAYOUT: RockUsbLayout = {
  chips: ['3326'],
  gptSectors: 64,
  modelPart: { name: 'stback', startLba: 0x1d8800, sectors: sectors(1500 * MiB) },
  parts: { ...GEN2_PARTS },
  // uboot.img holds two byte-identical 2 MiB legacy LOADER copies (Copy A + Copy B).
  loader: { part: 'uboot', copyBytes: 2 * MiB },
  readWall: { lba: 65536, sectors: 16, fill: 0xcc },
  writable: ['boot'],
};

export const SIM_LAYOUT: RockUsbLayout = {
  ...GEN2_LAYOUT,
  parts: {
    uboot: GEN2_PARTS.uboot,
    misc: GEN2_PARTS.misc,
    dtbo: GEN2_PARTS.dtbo,
    vbmeta: GEN2_PARTS.vbmeta,
    boot: { startLba: 0xc800, sectors: 1024 },
    recovery: { startLba: 0xcc00, sectors: 256 },
    cache: { startLba: 0xcd00, sectors: 64 },
  },
};
