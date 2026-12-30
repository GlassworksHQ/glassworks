// A Rockchip panel on a simulated USB port, for the tests that need Kiln's own WebUSB code in the way: a USBDevice in
// front of rockusb's simulated Loader. What a transfer leaves behind stays queued until it is read or the panel is
// plugged in again; that a real Loader keeps it over a close and an open is assumed, not measured.
import { Opcode } from '@glassworks/rockusb';
import type { FakeRockUsbDevice } from '@glassworks/rockusb/fakes';

export type PluggedAs = 'loader' | 'android' | 'maskrom';
export interface LoaderFaults {
  /** The read (counted from plugging in) whose answer comes after Kiln stopped waiting. */
  late?: number;
  /** The read that breaks with a transfer error; its answer stays queued. */
  breaks?: number;
  /** From this read on the Loader says nothing. */
  silentFrom?: number;
  /** The chip info command is refused. */
  refuses?: boolean;
  /** With `breaks`: the status of that answer only comes with this command after it. */
  statusLater?: number;
  /** The first chip info answer comes after this many ms. */
  firstAfter?: number;
  /** The slowest speed seen: 64 KiB take a second. */
  slow?: boolean;
  /** What happens when Kiln opens the panel again: it's gone, or something else holds it. */
  reopen?: 'gone' | 'claimed';
}

const error = (message: string, name: string) => new DOMException(message, name);

export class UsbPanel {
  readonly vendorId = 0x2207;
  readonly productId: number;
  readonly usbVersionSubminor: number;
  opened = false;
  opens = 0;
  /** Every transfer the page started, by direction. */
  readonly transfers: ('in' | 'out')[] = [];
  readonly configuration: { interfaces: { interfaceNumber: number; claimed: boolean; alternate: object; alternates: object[] }[] };
  private readonly queue: Uint8Array[] = [];
  private waiting: { length: number; done(r: USBInTransferResult): void; fail(e: unknown): void }[] = [];
  private readonly moving: { fail(e: unknown): void }[] = [];
  private data = false;
  private reads = 0;
  private asked = 0;
  private readonly later: Uint8Array[] = [];
  private wait = 0;

  constructor(private readonly loader: FakeRockUsbDevice, private readonly as: PluggedAs = 'loader', private readonly faults: LoaderFaults = {}, productId?: number) {
    this.productId = productId ?? (as === 'android' ? 0x0006 : 0x350a);
    this.usbVersionSubminor = as === 'maskrom' ? 0 : 1;
    const alternate = {
      alternateSetting: 0, interfaceClass: 0xff,
      endpoints: [{ type: 'bulk', direction: 'in', endpointNumber: 1 }, { type: 'bulk', direction: 'out', endpointNumber: 2 }],
    };
    this.configuration = { interfaces: [{ interfaceNumber: 0, claimed: false, alternate, alternates: [alternate] }] };
  }

  get usb(): USBDevice { return this as unknown as USBDevice; }
  async open() {
    this.opens++;
    if (this.opens > 1 && this.faults.reopen === 'gone') throw error('The device was disconnected.', 'NotFoundError');
    this.opened = true;
  }
  async claimInterface() {
    if (this.opens > 1 && this.faults.reopen === 'claimed') throw error('Unable to claim interface.', 'NetworkError');
    this.configuration.interfaces[0]!.claimed = true;
  }
  async releaseInterface() { this.configuration.interfaces[0]!.claimed = false; }
  async close() {
    this.opened = false;
    for (const w of [...this.waiting.splice(0), ...this.moving.splice(0)]) w.fail(error('The transfer was cancelled.', 'AbortError'));
  }

  private take(length: number): USBInTransferResult {
    const next = this.queue[0]!;
    // the device sends whole packets: more than was asked for is lost
    if (length < Math.min(512, next.length)) {
      if (next.length > 512) this.queue[0] = next.subarray(512); else this.queue.shift();
      return { status: 'babble' } as USBInTransferResult;
    }
    const part = next.slice(0, length);
    if (part.length === next.length) this.queue.shift(); else this.queue[0] = next.subarray(length);
    return { status: 'ok', data: new DataView(part.buffer) } as USBInTransferResult;
  }

  private send(...answers: Uint8Array[]) {
    this.queue.push(...answers);
    while (this.waiting.length && this.queue.length) { const w = this.waiting.shift()!; w.done(this.take(w.length)); }
  }

  transferIn(_endpoint: number, length: number): Promise<USBInTransferResult> {
    this.transfers.push('in');
    if (!this.queue.length) return new Promise((done, fail) => { this.waiting.push({ length, done, fail }); });
    const ms = this.faults.slow ? Math.min(length, this.queue[0]!.length) / 65.536 : 0;
    if (!ms) return Promise.resolve(this.take(length));
    return new Promise((done, fail) => {
      const entry = { length, done, fail };
      this.moving.push(entry);
      // closed before it was through: what the panel had begun to send is lost to it, the rest stays queued
      setTimeout(() => { const i = this.moving.indexOf(entry); if (i >= 0) { this.moving.splice(i, 1); done(this.take(length)); } }, ms);
    });
  }

  async transferOut(_endpoint: number, bytes: Uint8Array): Promise<USBOutTransferResult> {
    this.transfers.push('out');
    const ok = { status: 'ok', bytesWritten: bytes.length } as USBOutTransferResult;
    if (this.as !== 'loader') return ok; // Android's adb and the boot ROM don't speak this protocol
    const out = bytes.slice();
    if (this.data) { this.data = false; await this.loader.bulkOut(out); this.send(await this.loader.bulkIn(13)); return ok; }
    const opcode = out[15]!, length = new DataView(out.buffer).getUint32(8, true);
    if (opcode === Opcode.WriteLba) { this.data = true; await this.loader.bulkOut(out); return ok; }
    const read = opcode === Opcode.ReadLba ? ++this.reads : 0;
    if (this.later.length && --this.wait === 0) this.queue.push(...this.later.splice(0));
    if (read && this.faults.silentFrom !== undefined && read >= this.faults.silentFrom) return ok;
    this.loader.faults = opcode === Opcode.ReadChipInfo && this.faults.refuses ? { cswStatus: 1 } : {};
    await this.loader.bulkOut(out);
    const answers = [...(length ? [await this.loader.bulkIn(length)] : []), await this.loader.bulkIn(13)];
    if (read && read === this.faults.late) { setTimeout(() => { this.send(...answers); }, 12_000); return ok; }
    if (opcode === Opcode.ReadChipInfo && ++this.asked === 1 && this.faults.firstAfter) {
      setTimeout(() => { this.send(...answers); }, this.faults.firstAfter);
      return ok;
    }
    if (read && read === this.faults.breaks && this.faults.statusLater) { this.later.push(answers.pop()!); this.wait = this.faults.statusLater; }
    this.send(...answers);
    if (read && read === this.faults.breaks) throw error('A transfer error has occurred.', 'NetworkError');
    return ok;
  }
}
