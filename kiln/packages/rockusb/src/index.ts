// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
export { CommandRefused, ControlStalled, RockUsbError, UnexpectedAnswer, UsbTimeoutError } from './errors.ts';
export { NotARead, READ_COMMANDS, ReadOnlyRockUsb } from './readonly.ts';
export {
  ROCKCHIP_VID,
  ROCKUSB_PIDS,
  WebUsbRockUsb,
  isMaskromDevice,
  isRockchip,
  openWebUsbRockUsb,
  rockUsbFilters,
  runsAndroid,
  type RockUsbTransport,
} from './transport.ts';
export {
  CBW_FLAG_IN,
  CBW_FLAG_OUT,
  CBW_LENGTH,
  CBW_SIGNATURE,
  CSW_LENGTH,
  CSW_SIGNATURE,
  Opcode,
  SECTOR_SIZE,
  buildCbw,
  cdbLba,
  cdbReadChipInfo,
  cdbReadFlashId,
  cdbReadFlashInfo,
  cdbResetDevice,
  cdbTestUnitReady,
  parseCsw,
  type Csw,
} from './protocol.ts';
export {
  CHUNK_SECTORS,
  MalformedResetStatus,
  RockUsbDevice,
  type ChipInfo,
  type FlashInfo,
  type ProgressFn,
} from './rockusbDevice.ts';
export {
  DEFAULT_SECTOR_SIZE,
  GPT_SIGNATURE,
  findPartition,
  parseGpt,
  type Gpt,
  type GptHeader,
  type GptPartition,
} from './gpt.ts';
export {
  LOADER_HEADER_SIZE,
  LOADER_MAGIC,
  inspectLoaderImage,
  loaderSeal,
  parseLoaderImage,
  patchLoaderReadLimit,
  rkCrc32,
  type LoaderImageInfo,
  type LoaderPatchResult,
} from './loader.ts';
export {
  findReadGuards,
  findAutoLoaderBranches,
  inspectUbootFit,
  parseFdt,
  patchUbootReadLimit,
  type Fdt,
  type FdtProp,
  type PatchResult,
  type UbootFitInfo,
} from './fit.ts';
export {
  MASKROM_ALIGN,
  MASKROM_CHUNK_BYTES,
  MASKROM_REQ_DDR,
  MASKROM_REQ_USBPLUG,
  MASKROM_VENDOR_REQUEST,
  alignMaskromPayload,
  downloadMaskromBoot,
  encodeMaskromStage,
  rkCrcCcitt,
  rkRc4,
  type DownloadMaskromOptions,
} from './maskrom.ts';
