// A Rockchip panel on a simulated USB port that leaves it like a real one: each stage (boot ROM, usbplug in RAM, the
// panel's own Loader) is a new USBDevice, and the one before it only says that it was disconnected.
import { CBW_FLAG_IN, CBW_FLAG_OUT, CBW_LENGTH, CBW_SIGNATURE, MASKROM_REQ_DDR, MASKROM_REQ_USBPLUG, Opcode } from '@glassworks/rockusb';
import type { FakeRockUsbDevice } from '@glassworks/rockusb/fakes';

export type Stage = 'rom' | 'usbplug' | 'loader';
const gone = (call: string) => new DOMException(`Failed to execute '${call}' on 'USBDevice': The device was disconnected.`, 'NotFoundError');

export class MaskromPort {
  device: USBDevice;
  /** Every command that reached the panel, by stage: control requests, then RockUSB opcodes. */
  readonly seen: string[] = [];
  /** Other devices this browser may open, beside this panel. */
  others: USBDevice[] = [];
  /** `remembers`: this browser may open the panel again without a click. `stays`: usbplug keeps the boot ROM's connection. */
  constructor(private readonly loader: FakeRockUsbDevice, public stage: Stage = 'rom', readonly options: { remembers?: boolean; stays?: boolean } = {}) {
    this.device = this.plug(stage);
  }

  /** What `navigator.usb` is while this panel is plugged in. */
  get usb() {
    return {
      requestDevice: async () => {
        if (this.away) throw new DOMException('No device selected.', 'NotFoundError');
        return this.device;
      },
      getDevices: async () => [...this.others, ...(this.options.remembers && !this.away ? [this.device] : [])],
      addEventListener() {}, removeEventListener() {},
    };
  }

  /** Where it was read: from which sector, and how many. */
  readonly reads: [lba: number, sectors: number][] = [];
  /** How often a connection to it ended. */
  closed = 0;

  /** The cable is out: what was there answers no more, and the browser's list doesn't have it until it is back (`replug`). */
  away = false;
  unplug() { this.away = true; this.device = this.plug(this.stage); }
  replug(stage = this.stage) { this.away = false; this.device = this.plug(stage); }

  private plug(stage: Stage): USBDevice {
    this.stage = stage;
    const alternate = {
      alternateSetting: 0, interfaceClass: 0xff,
      endpoints: [{ type: 'bulk', direction: 'in', endpointNumber: 1 }, { type: 'bulk', direction: 'out', endpointNumber: 2 }],
    };
    const here = (call: string) => { if (this.device !== usb) throw gone(call); };
    // one connection, whoever opened it: closing it ends it for all
    let opened = false;
    const open = (call: string) => { here(call); if (!opened) throw new DOMException(`Failed to execute '${call}' on 'USBDevice': The device must be opened first.`, 'InvalidStateError'); };
    const usb = {
      vendorId: 0x2207, productId: 0x330d, usbVersionMajor: 2, usbVersionMinor: 0, usbVersionSubminor: stage === 'loader' ? 1 : 0, get opened() { return opened; },
      configuration: { interfaces: [{ interfaceNumber: 0, claimed: false, alternate, alternates: [alternate] }] },
      open: async () => { here('open'); opened = true; }, close: async () => { if (opened) this.closed++; opened = false; }, claimInterface: async () => {}, releaseInterface: async () => {},
      controlTransferOut: async ({ index }: USBControlTransferParameters, data: Uint8Array) => {
        open('controlTransferOut');
        this.seen.push(`${this.stage} 0x${index.toString(16)}`);
        if (this.stage !== 'rom') return { status: 'stall', bytesWritten: 0 };
        // a stage ends with a short piece; usbplug starts then
        if (index === MASKROM_REQ_USBPLUG && data.length < 4096) {
          if (this.options.stays) this.stage = 'usbplug'; else this.device = this.plug('usbplug');
        }
        return { status: 'ok', bytesWritten: data.length };
      },
      transferOut: async (_endpoint: number, data: Uint8Array) => {
        open('transferOut');
        // what the panel itself goes by: a wrapper's length, signature and direction. Anything else is the data of a write
        const v = new DataView(data.buffer, data.byteOffset, data.byteLength), isCommand = data.length === CBW_LENGTH && v.getUint32(0, true) === CBW_SIGNATURE;
        if (!isCommand) { this.seen.push(`${this.stage} WriteData`); await this.loader.bulkOut(data.slice()); return { status: 'ok', bytesWritten: data.length }; }
        const opcode = data[15]!, reads = v.getUint32(8, true) > 0 && opcode !== Opcode.WriteLba;
        if (opcode === Opcode.ReadLba) this.reads.push([v.getUint32(17), v.getUint16(22)]);
        if (data[12] !== CBW_FLAG_IN && (data[12] !== CBW_FLAG_OUT || reads)) throw new Error(`command 0x${opcode.toString(16)} in the wrong direction`);
        this.seen.push(`${this.stage} ${Object.keys(Opcode).find((k) => Opcode[k as keyof typeof Opcode] === opcode)}`);
        await this.loader.bulkOut(data.slice());
        if (opcode === Opcode.ResetDevice && data[16] === 6) {
          await this.loader.bulkIn(13); // its status is lost with the connection
          this.device = this.plug('loader');
        }
        return { status: 'ok', bytesWritten: data.length };
      },
      transferIn: async (_endpoint: number, length: number) => {
        open('transferIn');
        return { status: 'ok', data: new DataView((await this.loader.bulkIn(length)).slice().buffer) };
      },
    } as unknown as USBDevice;
    return usb;
  }

  /** The DDR stage reached the boot ROM this often. */
  get uploads() { return this.seen.filter((s) => s === `rom 0x${MASKROM_REQ_DDR.toString(16)}`).length; }
}
