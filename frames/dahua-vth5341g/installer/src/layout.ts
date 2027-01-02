// The Dahua VTH5341G-W (Rockchip PX30, 8 GB eMMC) over RockUSB, verified from real GPT on 2026-12-26.
import type { RockUsbDirectLayout } from '@glassworks/kiln-core';

const MiB = 1024 * 1024;
const sectors = (bytes: number) => bytes / 512;

const UBOOT = { startLba: 0x4000, sectors: sectors(4 * MiB) };
const TRUST = { startLba: 0x6000, sectors: sectors(4 * MiB) };
const MISC = { startLba: 0x8000, sectors: sectors(4 * MiB) };
const RESOURCE = { startLba: 0xa000, sectors: sectors(16 * MiB) };

export const VTH_LAYOUT: RockUsbDirectLayout = {
  chips: ['PX30', '3326'],
  gptSectors: 64,
  parts: {
    uboot: UBOOT,
    trust: TRUST,
    misc: MISC,
    resource: RESOURCE,
    kernel: { startLba: 0x12000, sectors: sectors(32 * MiB) },
    boot: { startLba: 0x22000, sectors: sectors(32 * MiB) },
    recovery: { startLba: 0x32000, sectors: sectors(64 * MiB) },
    cache: { startLba: 0x8c000, sectors: sectors(64 * MiB) },
  },
  // Stock U-Boot Loader has no 32 MiB read wall; probing boot's start confirms we aren't still in stock usbplug.
  readWall: { lba: 0x22000, sectors: 16, fill: 0xcc },
  names: ['dhstorage'],
  writable: ['boot'],
};

export const SIM_LAYOUT: RockUsbDirectLayout = {
  ...VTH_LAYOUT,
  parts: {
    uboot: UBOOT,
    trust: TRUST,
    misc: MISC,
    resource: { startLba: 0xa000, sectors: 256 },
    kernel: { startLba: 0x12000, sectors: 256 },
    boot: { startLba: 0x22000, sectors: 1024 },
    recovery: { startLba: 0x22400, sectors: 256 },
    cache: { startLba: 0x22500, sectors: 64 },
  },
};
