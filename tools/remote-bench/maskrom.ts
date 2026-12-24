// Rockchip BootROM accepts two raw, board-specific RAM stages. This is a
// vendor control transfer, independent of the Loader's storage interface.
// https://bootlin.com/blog/recovery-boot-on-rockchip-socs/
export async function loadMaskrom(device: USBDevice, ddr: Uint8Array, loader: Uint8Array, signal: AbortSignal) {
  // A short packet terminates each stage. The big-endian CRC-16/CCITT-FALSE
  // trailer must fit in one packet, so pad the 4095 case before checksumming.
  async function stage(index: number, bytes: Uint8Array) {
    const length = bytes.length + Number(bytes.length % 4096 === 4095);
    const frame = new Uint8Array(length + 2 + Number(length % 4096 === 4094));
    frame.set(bytes);
    let crc = 0xffff;
    for (const value of frame.subarray(0, length)) {
      crc ^= value << 8;
      for (let bit = 0; bit < 8; bit++) crc = ((crc << 1) ^ (crc & 0x8000 ? 0x1021 : 0)) & 0xffff;
    }
    new DataView(frame.buffer).setUint16(length, crc);
    for (let pos = 0; pos < frame.length; pos += 4096) {
      signal.throwIfAborted();
      const packet = frame.subarray(pos, pos + 4096);
      const result = await device.controlTransferOut(
        { requestType: 'vendor', recipient: 'device', request: 12, value: 0, index },
        packet,
      );
      if (result.status !== 'ok' || result.bytesWritten !== packet.length) throw Error('Incomplete MaskROM load.');
    }
  }
  await stage(0x471, ddr);
  await new Promise(resolve => setTimeout(resolve, 1000));
  await stage(0x472, loader);
}
