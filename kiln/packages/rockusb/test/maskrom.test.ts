// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
import { describe, expect, it } from 'vitest';
import {
  MASKROM_ALIGN,
  MASKROM_REQ_DDR,
  MASKROM_REQ_USBPLUG,
  MASKROM_VENDOR_REQUEST,
  alignMaskromPayload,
  downloadMaskromBoot,
  encodeMaskromStage,
  isMaskromDevice,
  rkCrcCcitt,
  rkRc4,
  type RockUsbTransport,
} from '../src/index.ts';

describe('Rockchip MaskROM loader protocol', () => {
  it.each([[0, true], [1, false], [2, true], [3, false]] as const)('uses bcdUSB bit zero on PX30 (subminor %i)', (usbVersionSubminor, hint) => {
    const usb = { vendorId: 0x2207, productId: 0x330d, usbVersionSubminor } as USBDevice;
    expect(isMaskromDevice(usb)).toBe(hint);
  });

  it('rkRc4 is symmetric and matches Rockchip boot_merger vector for RK33 header', () => {
    const plain = new Uint8Array([0x52, 0x4b, 0x33, 0x33, 0x03, 0x00, 0x00, 0x14]);
    const enc = rkRc4(plain);
    expect(Array.from(enc.subarray(0, 4))).toEqual([0x3c, 0x6d, 0x1f, 0xc0]);
    expect(rkRc4(enc)).toEqual(plain);
  });

  it('aligns payloads to 2048 bytes and appends big-endian CRC-16/CCITT-FALSE', () => {
    const raw = new Uint8Array(100);
    raw[0] = 0x52;
    const aligned = alignMaskromPayload(raw);
    expect(aligned.length).toBe(MASKROM_ALIGN);
    expect(aligned[100]).toBe(0);

    const framed = encodeMaskromStage(raw);
    expect(framed.length).toBe(MASKROM_ALIGN + 2);
    const body = framed.subarray(0, MASKROM_ALIGN);
    const crc = rkCrcCcitt(body);
    expect(framed[MASKROM_ALIGN]).toBe((crc >> 8) & 0xff);
    expect(framed[MASKROM_ALIGN + 1]).toBe(crc & 0xff);
  });

  it('sends 0x0471 DDR then 0x0472 usbplug in 4096-byte control OUT chunks', async () => {
    const calls: { req: number; index: number; len: number }[] = [];
    const transport: RockUsbTransport = {
      isMaskrom: true,
      bulkOut: async () => {},
      bulkIn: async () => new Uint8Array(0),
      controlOut: async (req, index, data) => { calls.push({ req, index, len: data.length }); },
      close: async () => {},
    };
    const progress: number[] = [];
    await downloadMaskromBoot(transport, new Uint8Array(5000), new Uint8Array(9000), {
      ddrDelayMs: 0,
      onProgress: (p) => progress.push(p),
    });

    // 5000 -> aligned 6144 + 2 CRC = 6146 -> 4096 + 2050
    // 9000 -> aligned 10240 + 2 CRC = 10242 -> 4096 + 4096 + 2050
    expect(calls).toEqual([
      { req: MASKROM_VENDOR_REQUEST, index: MASKROM_REQ_DDR, len: 4096 },
      { req: MASKROM_VENDOR_REQUEST, index: MASKROM_REQ_DDR, len: 2050 },
      { req: MASKROM_VENDOR_REQUEST, index: MASKROM_REQ_USBPLUG, len: 4096 },
      { req: MASKROM_VENDOR_REQUEST, index: MASKROM_REQ_USBPLUG, len: 4096 },
      { req: MASKROM_VENDOR_REQUEST, index: MASKROM_REQ_USBPLUG, len: 2050 },
    ]);
    expect(progress.at(-1)).toBeCloseTo(1, 5);
  });
});
