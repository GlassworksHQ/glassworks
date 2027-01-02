// SPDX-License-Identifier: MIT
/// <reference types="w3c-web-usb" preserve="true" />
// Copyright (c) 2026 Glassworks contributors
//
// A bulk IN/OUT pair for the Rockchip RockUSB Loader protocol. WebUSB in the browser; simulated
// devices in the tests. RockUSB rides on the standard USB Mass Storage Bulk-Only Transport, so the
// transport only needs to move opaque byte buffers in and out of one bulk endpoint pair; the CBW,
// data and CSW framing lives in protocol.ts.

import { rememberUsb } from '../../usbContext.ts';
import { ControlStalled, UnexpectedAnswer, UsbTimeoutError } from './errors.ts';

/** The one thing the protocol needs of a device: move bytes over a bulk IN/OUT endpoint pair. */
export interface RockUsbTransport {
  /** Sends all of `data` on the bulk OUT endpoint (may be split across several USB transfers). */
  bulkOut(data: Uint8Array, timeoutMs?: number): Promise<void>;
  /** Receives exactly `length` bytes from the bulk IN endpoint. */
  bulkIn(length: number, timeoutMs?: number): Promise<Uint8Array>;
  /** Sends a vendor control OUT transfer on EP0 (used for MaskROM 0x0471/0x0472 RAM downloads). */
  controlOut?(request: number, index: number, data: Uint8Array, timeoutMs?: number): Promise<void>;
  /**
   * Reads away what the device still has queued for an earlier command, until it is quiet for `quietMs`, for `wholeMs` at
   * most, and frees a session that timed out. Sends nothing. Returns how many bytes there were. Throws when the device
   * can't be opened again; it is closed then.
   */
  drain?(quietMs?: number, wholeMs?: number): Promise<number>;
  /** True when the USB device descriptor indicates MaskROM (bcdUSB bit 0 == 0) rather than U-Boot Loader. */
  readonly isMaskrom?: boolean;
  close(): Promise<void>;
}

/** Rockchip's USB vendor id; every Loader and MaskROM device enumerates under it. */
export const ROCKCHIP_VID = 0x2207;

/**
 * Product ids seen for the Loader/MaskROM stages across the common SoC families. The low 32 MiB of
 * a RockUSB session looks the same on all of them, so Kiln only needs the vendor id to find a
 * device; these are here so a WebUSB request filter can be as narrow or as wide as the caller likes.
 */
export const ROCKUSB_PIDS = [0x110a, 0x281a, 0x290a, 0x300a, 0x310a, 0x320a, 0x330a, 0x350a] as const;

/**
 * Rockchip product ids of a panel that runs Android, all seen on the RockUSB frames (their research notes): file
 * transfer (0x0001, 0x0007), adb (0x0006), and both (0x0011). Their Loaders are 0x330d and 0x350a.
 */
const ANDROID_PIDS: readonly number[] = [0x0001, 0x0006, 0x0007, 0x0011];

/** Whether a Rockchip device runs Android, where nothing answers the RockUSB protocol. Any id not seen in Android is no. */
export function runsAndroid(device: USBDevice): boolean {
  return isRockchip(device) && ANDROID_PIDS.includes(device.productId);
}

/** A `USBDeviceFilter` (or an array of them) for `navigator.usb.requestDevice`. */
export function rockUsbFilters(): USBDeviceFilter[] {
  return [{ vendorId: ROCKCHIP_VID }];
}

/** Whether a device is on Rockchip's vendor id (a Loader or MaskROM stage). */
export function isRockchip(device: USBDevice): boolean {
  return device.vendorId === ROCKCHIP_VID;
}

/** Rockchip's bcdUSB bit 0 hint (rkdeveloptool RKScan.cpp). USBPlug builds can also report 0x0200. */
export function isMaskromDevice(device: USBDevice): boolean {
  return isRockchip(device) && (device.usbVersionSubminor & 1) === 0;
}

/** Same spirit as the FEL transport's 10 s: one 64 KiB LBA transfer at the slowest seen speed is ~1 s. */
export const DEFAULT_TIMEOUT_MS = 10_000;

/** Leftovers are read in small pieces: one takes about 60 ms at that speed, so the wait below never cuts one off. */
const DRAIN_BYTES = 4 * 1024;
/** How long nothing may come before the queue counts as empty. */
const QUIET_MS = 500;
/** All of a drain: several times what one 64 KiB answer needs at that speed. More pieces than MAX_PIECES are no leftovers. */
const DRAIN_MS = 4_000;
const MAX_PIECES = 2_048;

function withTimeout<T>(p: Promise<T>, what: string, ms: number): Promise<T> {
  if (ms <= 0) return Promise.reject(new UsbTimeoutError(`USB ${what} timed out`));
  let t: ReturnType<typeof setTimeout>;
  const timer = new Promise<never>((_, reject) => {
    t = setTimeout(() => reject(new UsbTimeoutError(`USB ${what} timed out after ${ms / 1000} s`)), ms);
  });
  return Promise.race([p, timer]).finally(() => clearTimeout(t));
}

/**
 * Opens a WebUSB device and claims the one vendor-specific interface that has a bulk IN + bulk OUT
 * endpoint pair (the RockUSB storage interface; interface class 0xff). Wraps `transferOut` and
 * `transferIn` as a {@link RockUsbTransport}.
 */
export class WebUsbRockUsb implements RockUsbTransport {
  /**
   * Once a transfer times out, the underlying WebUSB request may still be pending on the endpoint.
   * Reject further commands on this session so a caller never sends a new CBW before the previous
   * BOT exchange has settled; the caller must close and reopen the device.
   */
  private poisoned = false;

  private constructor(
    readonly device: USBDevice,
    private readonly ifaceNumber: number,
    private readonly epIn: number,
    private readonly epOut: number,
    private readonly maxOut: number,
  ) {}

  private checkUsable(): void {
    if (this.poisoned) {
      throw new UsbTimeoutError('USB session timed out on an earlier transfer; close and reopen the device before sending another command');
    }
  }

  private async timed<T>(p: Promise<T>, what: string, ms: number): Promise<T> {
    try {
      return await withTimeout(p, what, ms);
    } catch (e) {
      if (e instanceof UsbTimeoutError) this.poisoned = true;
      throw rememberUsb(e, this.device, what === 'read' ? 'transferIn' : what === 'write' ? 'transferOut' : what);
    }
  }

  static async open(device: USBDevice, maxOut = 64 * 1024): Promise<WebUsbRockUsb> {
    if (!Number.isSafeInteger(maxOut) || maxOut <= 0) throw new Error('maxOut must be a positive integer');
    const openedHere = !device.opened;
    if (openedHere) await device.open();
    let claimedHere: number | undefined;
    try {
      if (device.configuration === null) await device.selectConfiguration(1);
      for (const iface of device.configuration?.interfaces ?? []) {
        for (const alt of iface.alternates) {
          if (alt.interfaceClass !== 0xff) continue;
          const bulk = alt.endpoints.filter((e) => e.type === 'bulk');
          const epIn = bulk.find((e) => e.direction === 'in')?.endpointNumber;
          const epOut = bulk.find((e) => e.direction === 'out')?.endpointNumber;
          if (epIn === undefined || epOut === undefined) continue;
          if (!iface.claimed) {
            await device.claimInterface(iface.interfaceNumber);
            claimedHere = iface.interfaceNumber;
          }
          if (alt.alternateSetting !== iface.alternate.alternateSetting) {
            await device.selectAlternateInterface(iface.interfaceNumber, alt.alternateSetting);
          }
          return new WebUsbRockUsb(device, iface.interfaceNumber, epIn, epOut, maxOut);
        }
      }
      throw new Error('this USB device has no vendor-specific bulk IN/OUT interface (not in RockUSB mode?)');
    } catch (error) {
      // Only undo this attempt. The caller may already be using the device.
      if (claimedHere !== undefined) await device.releaseInterface(claimedHere).catch(() => {});
      if (openedHere) await device.close().catch(() => {});
      throw error;
    }
  }

  async bulkOut(data: Uint8Array, timeoutMs = DEFAULT_TIMEOUT_MS): Promise<void> {
    this.checkUsable();
    let off = 0;
    do {
      const chunk = data.subarray(off, Math.min(off + this.maxOut, data.length));
      const r = await this.timed(this.device.transferOut(this.epOut, chunk as Uint8Array<ArrayBuffer>), 'write', timeoutMs);
      if (r.status !== 'ok') throw new Error(`USB write failed (${r.status})`);
      if (r.bytesWritten === 0 && chunk.length > 0) throw new UnexpectedAnswer('USB write sent nothing');
      off += r.bytesWritten;
    } while (off < data.length);
  }

  async bulkIn(length: number, timeoutMs = DEFAULT_TIMEOUT_MS): Promise<Uint8Array> {
    this.checkUsable();
    const buf = new Uint8Array(length);
    let got = 0;
    let deadline = Date.now() + timeoutMs;
    while (got < length) {
      const remaining = deadline - Date.now();
      if (remaining <= 0) {
        this.poisoned = true;
        throw new UsbTimeoutError(`USB read made no progress for ${timeoutMs / 1000} s`);
      }
      const r = await this.timed(this.device.transferIn(this.epIn, length - got), 'read', remaining);
      if (r.status === 'babble') throw new UnexpectedAnswer('USB read failed (babble)');
      if (r.status !== 'ok' || !r.data) throw new Error(`USB read failed (${r.status})`);
      const part = new Uint8Array(r.data.buffer, r.data.byteOffset, r.data.byteLength);
      if (part.length === 0) continue; // zero-length packet: keep the progress deadline running
      buf.set(part.subarray(0, length - got), got);
      got += part.length;
      deadline = Date.now() + timeoutMs;
    }
    return buf;
  }

  async drain(quietMs = QUIET_MS, wholeMs = DRAIN_MS): Promise<number> {
    // a read that timed out still waits on the endpoint, and only closing the device ends it: before, so it doesn't
    // take what is counted here, and after, so the read that found nothing doesn't take the next answer
    await this.reopen();
    const end = Date.now() + wholeMs;
    let bytes = 0;
    for (let i = 0; i < MAX_PIECES && Date.now() < end; i++) {
      let timer: ReturnType<typeof setTimeout> | undefined;
      const quiet = new Promise<undefined>((resolve) => { timer = setTimeout(() => { resolve(undefined); }, quietMs); });
      const r = await Promise.race([this.device.transferIn(this.epIn, DRAIN_BYTES).catch(() => undefined), quiet]);
      clearTimeout(timer);
      if (r?.status !== 'ok') break;
      bytes += r.data?.byteLength ?? 0;
    }
    await this.reopen();
    return bytes;
  }

  private async reopen(): Promise<void> {
    const alternate = this.device.configuration?.interfaces.find((i) => i.interfaceNumber === this.ifaceNumber)?.alternate.alternateSetting ?? 0;
    this.poisoned = true;
    await this.close();
    try {
      await this.device.open();
      if (this.device.configuration === null) await this.device.selectConfiguration(1);
      await this.device.claimInterface(this.ifaceNumber);
      if (alternate !== 0) await this.device.selectAlternateInterface(this.ifaceNumber, alternate);
    } catch (e) {
      await this.close(); // never half open: nothing after this may use it
      throw e;
    }
    this.poisoned = false;
  }

  get isMaskrom(): boolean {
    return isMaskromDevice(this.device);
  }

  async controlOut(request: number, index: number, data: Uint8Array, timeoutMs = DEFAULT_TIMEOUT_MS): Promise<void> {
    this.checkUsable();
    const r = await this.timed(
      this.device.controlTransferOut(
        { requestType: 'vendor', recipient: 'device', request, value: 0, index },
        data as Uint8Array<ArrayBuffer>,
      ),
      'control write',
      timeoutMs,
    );
    if (r.status === 'stall') throw new ControlStalled(index);
    if (r.status !== 'ok') throw new Error(`USB control write (0x${index.toString(16)}) failed (${r.status})`);
    if (r.bytesWritten !== data.length) {
      throw new Error(`USB control write (0x${index.toString(16)}) short (${r.bytesWritten}/${data.length})`);
    }
  }

  async close(): Promise<void> {
    try { await this.device.releaseInterface(this.ifaceNumber); } catch { /* may already be gone */ }
    try { await this.device.close(); } catch { /* re-enumerates on reset */ }
  }
}

/** Opens a RockUSB WebUSB device. Kept as a plain function to match the FEL module's shape. */
export async function openWebUsbRockUsb(device: USBDevice, maxOut = 64 * 1024): Promise<RockUsbTransport> {
  return WebUsbRockUsb.open(device, maxOut);
}
