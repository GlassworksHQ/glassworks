// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// Rockchip MaskROM RAM loader protocol (0x0471 DDR init + 0x0472 usbplug), matching Rockchip's
// boot_merger (2048-byte alignment + P_RC4) and rkdeveloptool (4096-byte control OUT chunks +
// big-endian CRC-16/CCITT-FALSE). Uploads purely into SoC SRAM/DRAM without touching flash.
import type { RockUsbTransport } from './transport.ts';

export const MASKROM_VENDOR_REQUEST = 0x0c;
export const MASKROM_REQ_DDR = 0x0471;
export const MASKROM_REQ_USBPLUG = 0x0472;
export const MASKROM_ALIGN = 2048;
export const MASKROM_CHUNK_BYTES = 4096;

/** Fixed 16-byte key used by Rockchip BootROM for 0x0471/0x0472 MaskROM transfers (P_RC4). */
const RK_RC4_KEY = [124, 78, 3, 4, 85, 5, 9, 7, 45, 44, 123, 56, 23, 13, 23, 17] as const;

/** Rockchip's P_RC4 stream cipher (symmetric: encrypting twice recovers the input). */
export function rkRc4(input: Uint8Array): Uint8Array {
  const s = new Uint8Array(256);
  for (let i = 0; i < 256; i++) s[i] = i;
  let j = 0;
  for (let i = 0; i < 256; i++) {
    const si = s[i] ?? 0;
    const ki = RK_RC4_KEY[i & 15] ?? 0;
    j = (j + si + ki) & 0xff;
    s[i] = s[j] ?? 0;
    s[j] = si;
  }
  const out = new Uint8Array(input.length);
  let i = 0;
  j = 0;
  for (let x = 0; x < input.length; x++) {
    i = (i + 1) & 0xff;
    const si = s[i] ?? 0;
    j = (j + si) & 0xff;
    const sj = s[j] ?? 0;
    s[i] = sj;
    s[j] = si;
    out[x] = (input[x] ?? 0) ^ (s[(si + sj) & 0xff] ?? 0);
  }
  return out;
}

/** CRC-16/CCITT-FALSE (poly 0x1021, init 0xffff) appended big-endian to each MaskROM blob. */
export function rkCrcCcitt(data: Uint8Array): number {
  let crc = 0xffff;
  for (let i = 0; i < data.length; i++) {
    crc ^= (data[i] ?? 0) << 8;
    for (let bit = 0; bit < 8; bit++) {
      crc = (crc & 0x8000) !== 0 ? ((crc << 1) ^ 0x1021) & 0xffff : (crc << 1) & 0xffff;
    }
  }
  return crc;
}

/** Zero-pads a MaskROM stage binary to a multiple of `align` (2048 bytes per boot_merger ENTRY_ALIGN). */
export function alignMaskromPayload(data: Uint8Array, align = MASKROM_ALIGN): Uint8Array {
  const rem = data.length % align;
  if (rem === 0) return data.slice();
  const out = new Uint8Array(data.length + (align - rem));
  out.set(data);
  return out;
}

/** Prepares a raw DDR or usbplug stage for MaskROM transfer: 2048-byte pad, P_RC4, and CRC-16/CCITT. */
export function encodeMaskromStage(raw: Uint8Array): Uint8Array {
  const encrypted = rkRc4(alignMaskromPayload(raw));
  const needsZeroPad = encrypted.length % MASKROM_CHUNK_BYTES === MASKROM_CHUNK_BYTES - 1;
  const bodyLen = encrypted.length + (needsZeroPad ? 1 : 0);
  const out = new Uint8Array(bodyLen + 2);
  out.set(encrypted, 0);
  const crc = rkCrcCcitt(out.subarray(0, bodyLen));
  out[bodyLen] = (crc >> 8) & 0xff;
  out[bodyLen + 1] = crc & 0xff;
  return out;
}

async function sendStage(
  transport: RockUsbTransport,
  index: number,
  raw: Uint8Array,
  onChunk?: (done: number, total: number) => void,
): Promise<void> {
  if (!transport.controlOut) {
    throw new Error('this RockUSB transport does not support MaskROM vendor control transfers');
  }
  const framed = encodeMaskromStage(raw);
  let sent = 0;
  while (sent < framed.length) {
    const end = Math.min(sent + MASKROM_CHUNK_BYTES, framed.length);
    await transport.controlOut(MASKROM_VENDOR_REQUEST, index, framed.subarray(sent, end));
    sent = end;
    onChunk?.(sent, framed.length);
  }
  // rkdeveloptool sends a trailing 0-byte packet only when pre-CRC length % 4096 == 4094 (making framed % 4096 == 0).
  if (framed.length % MASKROM_CHUNK_BYTES === 0) {
    await transport.controlOut(MASKROM_VENDOR_REQUEST, index, new Uint8Array(0));
  }
}

export interface DownloadMaskromOptions {
  /** Delay between 0x0471 (DDR init) and 0x0472 (usbplug). Default 50 ms. */
  ddrDelayMs?: number;
  sleep?: (ms: number) => Promise<void>;
  onProgress?: (fraction: number) => void;
}

/**
 * Downloads unmodified DDR init (0x0471) and usbplug (0x0472) stages into MaskROM RAM.
 * After this completes, wait ~1–2 s for usbplug to initialize, then speak normal RockUSB BOT commands.
 */
export async function downloadMaskromBoot(
  transport: RockUsbTransport,
  ddr: Uint8Array,
  usbplug: Uint8Array,
  options: DownloadMaskromOptions = {},
): Promise<void> {
  if (ddr.length === 0) throw new Error('DDR MaskROM binary is empty');
  if (usbplug.length === 0) throw new Error('usbplug MaskROM binary is empty');
  const sleep = options.sleep ?? ((ms: number) => new Promise((r) => setTimeout(r, ms)));
  const ddrDelayMs = options.ddrDelayMs ?? 50;
  const totalBytes = ddr.length + usbplug.length;
  await sendStage(transport, MASKROM_REQ_DDR, ddr, (done, total) => {
    options.onProgress?.((done / total) * (ddr.length / totalBytes));
  });
  if (ddrDelayMs > 0) await sleep(ddrDelayMs);
  await sendStage(transport, MASKROM_REQ_USBPLUG, usbplug, (done, total) => {
    options.onProgress?.((ddr.length + (done / total) * usbplug.length) / totalBytes);
  });
}
