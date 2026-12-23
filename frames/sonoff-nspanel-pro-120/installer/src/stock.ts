// Stock 3.7.0 on the V1.2 board (research/hardware.md). All positions and lengths are 512-byte sectors.
// The GPT names are checked even for partitions we never read. In particular, never copy device keys or userdata.
import type { RockUsbLayout } from '@glassworks/kiln-core';

export const TOTAL_SECTORS = 15_269_888;
export const LAYOUT = {
  chips: ['3326'],
  gptSectors: 64,
  parts: {
    uboot:    { startLba:   16384, sectors:    8192 },
    trust:    { startLba:   24576, sectors:    8192 },
    misc:     { startLba:   32768, sectors:    8192 },
    resource: { startLba:   40960, sectors:   32768 },
    kernel:   { startLba:   73728, sectors:   65536 },
    boot:     { startLba:  139264, sectors:   65536 },
    recovery: { startLba:  204800, sectors:  131072 },
    backup:   { startLba:  335872, sectors:  229376 },
    security: { startLba:  565248, sectors:    8192 },
    cache:    { startLba:  573440, sectors:  786432 },
    system:   { startLba: 1359872, sectors: 3145728 },
    metadata: { startLba: 4505600, sectors:   32768 },
    vendor:   { startLba: 4538368, sectors:  786432 },
    oem:      { startLba: 5324800, sectors:  524288 },
    frp:      { startLba: 5849088, sectors:    1024 },
    smatek:   { startLba: 5850112, sectors:   32768 },
    keypart:  { startLba: 5882880, sectors:     512 },
    STSN:     { startLba: 5883392, sectors:     512 },
    stback:   { startLba: 5883904, sectors: 2097152 },
    // Tail partition: expands to fill the fitted 8 GB eMMC die (7,288,768 sectors on 7456 MB vs 6,961,119 on 7296 MB, #2410).
    // Kiln never reads or writes userdata; require its exact start LBA and a sane lower bound (~2 GiB).
    userdata: { startLba: 7981056, sectors: 4_000_000, minSectors: true },
  },
  loader: { part: 'uboot', copyBytes: 2 * 1024 * 1024 },
  readWall: { lba: 65536, sectors: 16, fill: 0xcc },
  // only boot is written by the installer; Copy A goes through the loader path, and nothing else is ever written
  writable: ['boot'],
} as const satisfies RockUsbLayout;

/**
 * The same layout with boot and recovery scaled down, for the simulated device (sim.ts) and the tests: the loader
 * partition, misc, the read wall and every start LBA stay where the real panel has them. Never the real install's.
 */
export const SIM_LAYOUT = {
  ...LAYOUT,
  parts: {
    ...LAYOUT.parts,
    boot: { startLba: LAYOUT.parts.boot.startLba, sectors: 1024 },
    recovery: { startLba: LAYOUT.parts.recovery.startLba, sectors: 256 },
  },
} as const satisfies RockUsbLayout;

// Whole, uncompressed stock partitions. U-Boot comes from the original read before Copy A changed.
export const STOCK_SHA256 = {
  uboot: '50d257e258b872a5c9df3b69e02bf718c53aedaa9716b4f815f1190297674686',
  boot: '15e40ac06857f9110dbbe724c40a38827d374e5706a470b90080d9484fe27d40',
};
