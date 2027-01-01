// A Mirror 1.1's serial console for tests, as the browser's Web Serial gives it: U-Boot with its 2 seconds, then Linux.
// The boot text is made up in the shape research/hardware.md describes, with a serial number that must never get out.
const enc = new TextEncoder();
export const SECRET = 'MIRROR-SERIAL-0000';
export const UBOOT = `\r\nU-Boot SPL 2020.04-00004-gfbe316d-dirty (Apr 15 2021)\r\n\r\nU-Boot 2020.04-00004-gfbe316d-dirty (Apr 15 2021)\r\nserial#=${SECRET}\r\n*** Warning - bad CRC, using default environment\r\n`;
export const COUNTDOWN = 'Hit any key to stop autoboot:  2 ';
export const KERNEL = `\r\nStarting kernel ...\r\n\r\n[    0.000000] Booting Linux on physical CPU 0x0000000000\r\n[    0.000000] androidboot.serialno=${SECRET}\r\n`;

export class FakePort extends EventTarget {
  readable: ReadableStream<Uint8Array> | null = null;
  writable: WritableStream<Uint8Array> | null = null;
  /** Everything Kiln sent, as text. */
  sent = '';
  /** The wire from the adapter's TX to the Mirror. */
  hearsKiln = true;
  atPrompt = false;
  /** Enters that came in since U-Boot started: it takes one from before its countdown too. */
  keys = 0;
  /**
   * At the prompt an Enter runs the last command again. Here that's a long `md`, for so many ms each time: what comes in
   * while it prints is lost (U-Boot's ctrlc() takes it), but for one Enter at its end, which starts the next of these.
   */
  repeats: number[] = [];
  private printing = false;
  busy = false;
  private out?: ReadableStreamDefaultController<Uint8Array>;
  private starting = 0;

  async open() {
    if (this.busy) throw new DOMException('Failed to open serial port.', 'NetworkError');
    this.busy = true;
    this.stream();
    this.writable = new WritableStream({ write: (b) => { this.take(new TextDecoder().decode(b)); } });
  }
  async setSignals() {}
  async close() { this.readable = this.writable = null; this.busy = false; }

  private stream() { this.readable = new ReadableStream({ start: (c) => { this.out = c; } }); }
  private take(text: string) {
    this.sent += text;
    if (!this.hearsKiln) return;
    if (this.printing) return;
    if (this.atPrompt && text === '\r' && this.repeats.length) { void this.dump(); return; }
    if (this.atPrompt) { for (const c of text) if (c === '\r') this.say('\r\nu-boot=> '); } else this.keys += text.length;
  }

  private async dump() {
    this.printing = true;
    for (const ms of this.repeats.splice(0)) {
      for (let t = 0; t < ms; t += 16) { this.say('45002000: 00 00 00 00\r\n'); await new Promise((r) => setTimeout(r, 16)); }
      this.say('u-boot=> ');
    }
    this.printing = false;
  }

  say(what: string | Uint8Array) { this.out?.enqueue(typeof what === 'string' ? enc.encode(what) : what); }
  /** A glitch on the line: the browser ends this stream and gives a new one. */
  glitch(name = 'FramingError') {
    const was = this.out;
    this.stream();
    was?.error(new DOMException(name, name));
  }
  unplug() {
    const was = this.out;
    this.readable = null;
    was?.error(new DOMException('The device has been lost.', 'NetworkError'));
    this.dispatchEvent(new Event('disconnect'));
  }

  /** Switched on: U-Boot, its 2 seconds, and the prompt or else Linux. `text`: whether Linux says anything, as the stock system may not. */
  async switchOn(o: { text?: boolean; pieces?: number } = {}) {
    const run = ++this.starting;
    const wait = async (ms: number) => { await new Promise((r) => setTimeout(r, ms)); return run === this.starting; };
    this.atPrompt = false;
    this.keys = 0;
    const size = o.pieces ?? 24;
    for (let i = 0; i < UBOOT.length; i += size) { this.say(UBOOT.slice(i, i + size)); if (!await wait(5)) return; }
    this.say(COUNTDOWN);
    for (let left = 200; left > 0 && !this.keys; left--) {
      if (!await wait(10)) return;
      if (left === 100) this.say('\b\b\b 1 ');
    }
    if (this.keys) {
      const more = this.keys - 1;
      this.atPrompt = true;
      for (const part of ['\b\b\b 0 \r\nu-', 'boot', '=> ']) { this.say(part); await wait(1); } // the prompt in pieces
      for (let i = 0; i < more; i++) this.say('\r\nu-boot=> ');
      return;
    }
    this.say('\b\b\b 0 \r\n');
    if (o.text !== false) this.say(KERNEL);
  }
  switchOff() { this.starting++; this.atPrompt = false; }
}
