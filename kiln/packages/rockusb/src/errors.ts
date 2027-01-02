// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// What can go wrong with a RockUSB command, by what it says about the device.

export class RockUsbError extends Error {
  override name = 'RockUsbError';
}

/** The device answered something else than what was asked, or only part of it. */
export class UnexpectedAnswer extends RockUsbError {}

/** The device understood the command and said no. */
export class CommandRefused extends RockUsbError {}

/** The device refused a vendor control transfer (a stall). A RAM loader that already runs does that to the boot ROM's requests. */
export class ControlStalled extends Error {
  constructor(readonly index: number) { super(`USB control write (0x${index.toString(16)}) failed (stall)`); }
}

/** The device didn't answer in time, or an earlier transfer already hadn't. */
export class UsbTimeoutError extends Error {
  override name = 'UsbTimeoutError';
}
