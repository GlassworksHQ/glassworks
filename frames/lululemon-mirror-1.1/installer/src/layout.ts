// The lululemon Studio Mirror 1.1 eMMC layout and U-Boot environment format (research/hardware.md, verified
// on real silicon 2026-12-12).
//
// Stock boot0 (HAB-signed SPL + U-Boot) and boot_a / dtbo_a / vbmeta_a / super stay byte-exact untouched.
// Persistent Glassworks boot writes ONLY:
//   1. Patched boot image into boot_b (64 MiB), verified by read-back before touching U-Boot env.
//   2. A 4 KiB CRC32-checked U-Boot environment block at user-area offset 0x400000 (LBA 0x2000, 8 sectors),
//      keeping bootdelay=2 so A53_UART can always interrupt back to stock `boota mmc2`.

const MiB = 1024 * 1024;

/** Stock U-Boot's saved environment slot in eMMC user area (`mmc dev 2`): 4 KiB at byte offset 0x400000. */
export const UBOOT_ENV_OFFSET = 0x400000;
export const UBOOT_ENV_LBA = UBOOT_ENV_OFFSET / 512; // 0x2000
export const UBOOT_ENV_SIZE = 4096;
export const UBOOT_ENV_SECTORS = UBOOT_ENV_SIZE / 512; // 8

/** Verified live EFI GPT partition start LBAs on mmc 2 (2026-12-12 `mmc part`; stock U-Boot omits `part` cmd). */
export const DTBO_A_LBA = 0x4000;
export const BOOT_A_LBA = 0x8000;
export const BOOT_B_LBA = 0x28000;
/** Android BCB misc partition LBA (bytes 0x000..0x3FF hold BCB command; +0x800 holds A/B slot metadata). */
export const MISC_BCB_LBA = 0x48000;
export const VBMETA_A_LBA = 0x19fd000;

/** Stock Mirror 1.1 RAM load addresses verified live via U-Boot `booti` (2026-12-12). */
export const LOAD_ADDRS = {
  kernel: 0x40480000,
  dtbo: 0x43000000,
  fdt: 0x43000040, // DT table v0 header is 64 bytes before the embedded FDT
  ramdisk: 0x44800000, // Also U-Boot's fastboot download buffer
} as const;

/** Expected sizes (bytes) of the Mirror 1.1 partitions Kiln checks and backs up. */
export const MIRROR11_PARTS = {
  uboot_env: UBOOT_ENV_SIZE,
  dtbo_a: 4 * MiB,
  vbmeta_a: 1 * MiB,
  misc: 4 * MiB,
  boot_b: 64 * MiB,
  boot: 64 * MiB, // Logical name for boot_a (read) / boot_b (write)
} as const;

/** Exact 12 GPT partition names on mmc 2 user area, verified via live `mmc part` (2026-12-12). */
export const MIRROR11_GPT_NAMES = [
  'dtbo_a', 'dtbo_b', 'boot_a', 'boot_b', 'misc', 'metadata',
  'presistdata', 'super', 'userdata', 'fbmisc', 'vbmeta_a', 'vbmeta_b',
] as const;

/**
 * Verified stock Android 10 kernel command line base for booting untouched system_a/vendor_a/product_a
 * over dm-verity with Magisk + stock software Keymaster (`vendor.keymaster-3-0-software`).
 * U-Boot interpolates `$serial#` and `$vb_uuid` (`part uuid mmc 2 11 vb_uuid`) on-device at boot time,
 * while `vbmetaSize` + `vbmetaDigest` come dynamically from the device's own `vbmeta_a` image.
 */
export const MIRROR11_BOOTARGS = [
  'console=ttymxc1,115200',
  'earlycon=ec_imx6q,0x30890000,115200',
  'init=/init',
  'androidboot.console=ttymxc1',
  'androidboot.hardware=freescale',
  'firmware_class.path=/vendor/firmware',
  'loop.max_part=7',
  'transparent_hugepage=never',
  'androidboot.lcd_density=240',
  'androidboot.primary_display=imx-drm',
  'androidboot.wificountrycode=US',
  'cma=800M@0x400M-0xb80M',
  'buildvariant=user',
  'androidboot.soc_type=imx8mm',
  'androidboot.boot_device_root=mmcblk2',
  'androidboot.bootreason=cold,powerkey',
  'androidboot.slot_suffix=_a',
  'androidboot.verifiedbootstate=orange',
  'androidboot.flash.locked=0',
  'androidboot.vbmeta.device_state=unlocked',
  'androidboot.force_normal_boot=1',
  'androidboot.keystore=software',
].join(' ');

export interface VbmetaInfo {
  size: number;
  digest: string;
}

/** Parses an `AVB0` vbmeta image and computes its exact size and SHA-256 digest (for `androidboot.vbmeta.*`). */
export async function parseVbmetaInfo(vbmeta: Uint8Array): Promise<VbmetaInfo> {
  if (vbmeta.byteLength < 256) throw new Error('vbmeta_a image too small for AVB0 header');
  const magic = new TextDecoder().decode(vbmeta.subarray(0, 4));
  if (magic !== 'AVB0') throw new Error(`unexpected vbmeta_a magic "${magic}"`);
  const view = new DataView(vbmeta.buffer, vbmeta.byteOffset, vbmeta.byteLength);
  const authSize = Number(view.getBigUint64(12, false));
  const auxSize = Number(view.getBigUint64(20, false));
  const size = 256 + authSize + auxSize;
  if (!Number.isSafeInteger(size) || size <= 256 || size > vbmeta.byteLength) {
    throw new Error(`unexpected vbmeta_a struct size ${size} (image ${vbmeta.byteLength} bytes)`);
  }
  const hashBuf = await crypto.subtle.digest('SHA-256', vbmeta.subarray(0, size) as BufferSource);
  const digest = [...new Uint8Array(hashBuf)].map((b) => b.toString(16).padStart(2, '0')).join('');
  return { size, digest };
}

/** Parses U-Boot `md.b <addr> <len>` output lines (`45002000: 41 56 42 30 ...`) into raw bytes. */
export function parseMdHexDump(output: string, startAddrHex: string): Uint8Array {
  const prefix = startAddrHex.toLowerCase().replace(/^0x/, '');
  const startVal = Number.parseInt(prefix, 16);
  const bytes: number[] = [];
  let started = false;
  for (const line of output.split(/\r?\n/)) {
    const m = line.match(/^([0-9a-f]{8}):\s+((?:[0-9a-f]{2}\s+){1,16})/i);
    if (!m) continue;
    const addr = Number.parseInt(m[1]!, 16);
    if (!started) {
      if (addr !== startVal) continue;
      started = true;
    }
    const hexes = m[2]!.trim().split(/\s+/);
    for (const h of hexes) bytes.push(Number.parseInt(h, 16));
  }
  return new Uint8Array(bytes);
}

/** Splits the full Mirror 1.1 kernel cmdline into short U-Boot-safe chunks (`a1`..`a4`) to stay under CBSIZE. */
export function buildBootargsChunks(o: { vbmeta: VbmetaInfo; cma?: string; extra?: string }): [string, string][] {
  const cma = o.cma ?? 'cma=800M@0x400M-0xb80M';
  const a1 = 'console=ttymxc1,115200 earlycon=ec_imx6q,0x30890000,115200 init=/init androidboot.console=ttymxc1 androidboot.hardware=freescale firmware_class.path=/vendor/firmware loop.max_part=7 transparent_hugepage=never';
  const a2 = `androidboot.lcd_density=240 androidboot.primary_display=imx-drm androidboot.wificountrycode=US ${cma} buildvariant=user androidboot.soc_type=imx8mm androidboot.boot_device_root=mmcblk2 androidboot.bootreason=cold,powerkey`;
  const a3 = `androidboot.serialno=$serial# androidboot.verifiedbootstate=orange androidboot.flash.locked=0 androidboot.slot_suffix=_a androidboot.force_normal_boot=1 androidboot.keystore=software${o.extra ? ` ${o.extra}` : ''}`;
  const a4 = `androidboot.vbmeta.avb_version=1.1 androidboot.vbmeta.device_state=unlocked androidboot.vbmeta.hash_alg=sha256 androidboot.vbmeta.size=${o.vbmeta.size} androidboot.vbmeta.digest=${o.vbmeta.digest}`;
  return [['a1', a1], ['a2', a2], ['a3', a3], ['a4', a4]];
}

export const GLASSWORKS_ENV_MARKER = 'glassworks_frame=lululemon-mirror-1.1';

/** Standard IEEE 802.3 CRC32 (matches U-Boot's `crc32()` for MMC env blocks). */
export function crc32(data: Uint8Array): number {
  let crc = 0xffffffff;
  for (let i = 0; i < data.length; i++) {
    crc ^= data[i]!;
    for (let bit = 0; bit < 8; bit++) {
      crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
    }
  }
  return (crc ^ 0xffffffff) >>> 0;
}

export interface PersistentBootParams {
  /** Number of 512-byte sectors to read from `boot_b` for the kernel Image (starting at boot_b + 4 sectors = 2048 B header). */
  kernelSectors: number;
  /** Offset in 512-byte sectors from start of `boot_b` to the gzipped Magisk ramdisk. */
  ramdiskStartOffsetSectors: number;
  /** Number of 512-byte sectors to read for the ramdisk. */
  ramdiskSectors: number;
  /** Exact byte length of the gzipped Magisk ramdisk (passed to `booti` as `<addr>:<hexlen>`). */
  ramdiskBytes: number;
  /** Optional extra kernel arguments. */
  extraBootargs?: string;
}

/**
 * Builds U-Boot's `bootcmd` to cold-boot the patched Magisk image stored in `boot_b` alongside
 * untouched stock `dtbo_a`, keeping `bootdelay=2` so UART always retains an escape hatch back to `boota mmc2`.
 * Uses verified static LBAs (stock U-Boot omits the `part` command, verified live 2026-12-12) and `a1`..`a4`.
 */
export function buildPersistentBootcmd(p: PersistentBootParams): string {
  const kHex = p.kernelSectors.toString(16);
  const kernLbaHex = (BOOT_B_LBA + 4).toString(16);
  const ramLbaHex = (BOOT_B_LBA + p.ramdiskStartOffsetSectors).toString(16);
  const rSecHex = p.ramdiskSectors.toString(16);
  const rLenHex = p.ramdiskBytes.toString(16);
  return [
    'mmc dev 2',
    `mmc read 0x${LOAD_ADDRS.dtbo.toString(16)} 0x${DTBO_A_LBA.toString(16)} 0x80`,
    `fdt addr 0x${LOAD_ADDRS.fdt.toString(16)}`,
    'fdt resize 0x4000',
    'fdt set /chosen bootargs "$a1 $a2 $a3 $a4"',
    `mmc read 0x${LOAD_ADDRS.kernel.toString(16)} 0x${kernLbaHex} 0x${kHex}`,
    `mmc read 0x${LOAD_ADDRS.ramdisk.toString(16)} 0x${ramLbaHex} 0x${rSecHex}`,
    `booti 0x${LOAD_ADDRS.kernel.toString(16)} 0x${LOAD_ADDRS.ramdisk.toString(16)}:0x${rLenHex} 0x${LOAD_ADDRS.fdt.toString(16)}`,
  ].join('; ');
}

/** Encodes a 4 KiB U-Boot MMC environment block (`<uint32_le crc32><k=v\0...\0\0>`). */
export function buildUbootEnvImage(vars: Record<string, string>, size = UBOOT_ENV_SIZE): Uint8Array {
  const buf = new Uint8Array(size);
  const encoder = new TextEncoder();
  let at = 4;
  for (const [k, v] of Object.entries(vars)) {
    if (!k || k.includes('=') || k.includes('\0') || v.includes('\0')) {
      throw new Error(`Invalid U-Boot env variable "${k}"`);
    }
    const entry = encoder.encode(`${k}=${v}\0`);
    if (at + entry.length + 1 > size) {
      throw new Error(`U-Boot environment exceeds ${size} bytes`);
    }
    buf.set(entry, at);
    at += entry.length;
  }
  // Terminating double-NUL is already zero-filled in `buf`
  const sum = crc32(buf.subarray(4));
  const view = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  view.setUint32(0, sum, true);
  return buf;
}

/** Parses a 4 KiB U-Boot MMC environment block; returns null if CRC32 fails (e.g. blank stock slot). */
export function parseUbootEnvImage(buf: Uint8Array): Record<string, string> | null {
  if (buf.byteLength < 8) return null;
  const view = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  const stored = view.getUint32(0, true);
  const computed = crc32(buf.subarray(4));
  if (stored !== computed) return null;
  const out: Record<string, string> = {};
  const decoder = new TextDecoder();
  let pos = 4;
  while (pos < buf.byteLength && buf[pos] !== 0) {
    let end = pos;
    while (end < buf.byteLength && buf[end] !== 0) end++;
    const line = decoder.decode(buf.subarray(pos, end));
    const eq = line.indexOf('=');
    if (eq > 0) out[line.slice(0, eq)] = line.slice(eq + 1);
    pos = end + 1;
  }
  return out;
}

/** Returns true if `buf` is a valid CRC32 U-Boot env created by Glassworks' Mirror 1.1 installer. */
export async function isGlassworksUbootEnv(buf: Uint8Array): Promise<boolean> {
  const vars = parseUbootEnvImage(buf);
  return vars?.glassworks_frame === 'lululemon-mirror-1.1';
}

/** Blank 4 KiB block: writing this to 0x400000 restores U-Boot's stock "bad CRC, using default environment" -> `boota mmc2`. */
export function blankUbootEnv(size = UBOOT_ENV_SIZE): Uint8Array {
  return new Uint8Array(size);
}

/** Reads kernel/ramdisk sizes and page size from an Android boot image header (v0/v1/v2). */
export function parseBootHeader(boot: Uint8Array): { kernelSize: number; ramdiskSize: number; pageSize: number; headerVersion: number } {
  if (boot.byteLength < 64) throw new Error('boot image too small for Android boot header');
  const magic = new TextDecoder().decode(boot.subarray(0, 8));
  if (magic !== 'ANDROID!') throw new Error(`unexpected boot image magic "${magic}"`);
  const view = new DataView(boot.buffer, boot.byteOffset, boot.byteLength);
  const kernelSize = view.getUint32(8, true);
  const ramdiskSize = view.getUint32(16, true);
  const pageSize = view.getUint32(36, true);
  const headerVersion = view.getUint32(40, true);
  if (!pageSize || pageSize % 512 !== 0) throw new Error(`unexpected boot page size ${pageSize}`);
  return { kernelSize, ramdiskSize, pageSize, headerVersion };
}
