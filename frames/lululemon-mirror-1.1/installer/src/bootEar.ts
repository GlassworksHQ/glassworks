// What the Mirror's serial console sounds like while Kiln waits for it to be switched on: nothing, bytes that aren't text,
// its start, or a start that went past U-Boot. It keeps counts and a few last letters to recognize U-Boot and Linux by,
// and gives out only the kind: start text holds serial numbers and addresses.
import type { Heard } from '@glassworks/kiln-core';

/** A pause this long ends a burst: the next one is judged by itself, so old noise never hides a start that reads well. */
const PAUSE_MS = 1000;
/** U-Boot waits 2 s for a key. Text for this long without its prompt: it went past, whatever it printed. */
const PAST_MS = 15_000;
const TAIL = 160;
/** U-Boot, or else (`system`) what comes after it. */
const STAGE = /U-Boot SPL|U-Boot 20\d\d|to stop autoboot|(?<system>Starting kernel|Booting Linux|Linux version \d|\[ *\d+\.\d{6}\]|verify OK, boot|(?:console|mirror_v1_1):\/ ?[$#])/;

export class BootEar {
  heard: Heard = 'nothing';
  bytes = 0;
  /** Starts heard from U-Boot on. */
  starts = 0;
  private good = 0;
  private bad = 0;
  private at = -Infinity;
  private tail = '';
  /** U-Boot was heard, and nothing after it yet. */
  private inUboot = false;
  private past = 0;
  private talkingSince = 0;

  add(chunk: Uint8Array, now: number): void {
    this.burst(now);
    this.bytes += chunk.length;
    for (const b of chunk) {
      if (b > 0x20 && b < 0x7f) this.good++;
      // spaces, line ends and Kiln's own Enter coming back say nothing, nor does the 0 of a line without power
      else if (b >= 0x7f || (b > 0 && b < 0x20 && ![8, 9, 10, 13, 27].includes(b))) this.bad++;
      this.tail += b >= 0x20 && b < 0x7f ? String.fromCharCode(b) : '\n';
    }
    this.judge(now);
  }

  /** The browser reported bytes it couldn't even take as bytes. A line without power (BreakError) and a full buffer are no sign of noise. */
  error(name: string | undefined, now: number): void {
    if (name !== 'FramingError' && name !== 'ParityError') return;
    this.burst(now);
    this.bad += 8;
    this.judge(now);
  }

  /** For when nothing more comes: the stock system prints nothing once it runs. */
  tick(now: number): void {
    if (this.heard === 'talking' && now - this.talkingSince >= PAST_MS) this.wentPast();
  }

  private burst(now: number) {
    if (now - this.at > PAUSE_MS) { this.good = this.bad = 0; this.tail = ''; }
    this.at = now;
  }

  private judge(now: number) {
    let known = false;
    // one by one, in their order: a slow tab gets U-Boot and Linux in one piece
    for (let m = STAGE.exec(this.tail); m; m = STAGE.exec(this.tail)) {
      known = true;
      this.tail = this.tail.slice(m.index + m[0].length);
      if (m.groups?.system) {
        if (this.inUboot || (this.heard !== 'started' && this.heard !== 'passed')) this.wentPast();
        continue;
      }
      if (!this.inUboot) { this.inUboot = true; this.starts++; }
      if (this.heard !== 'talking') this.talkingSince = now;
      this.heard = 'talking';
    }
    if (known) { /* it said what it is */ } else if (this.bad >= 24 && this.bad * 2 > this.good) this.heard = 'unreadable';
    else if (this.good >= 12 && this.bad * 4 < this.good && (this.heard === 'nothing' || this.heard === 'unreadable')) {
      this.heard = 'talking';
      this.talkingSince = now;
    }
    this.tail = this.tail.slice(-TAIL);
    if (this.good + this.bad > 256) { this.good >>= 1; this.bad >>= 1; }
  }

  private wentPast() {
    if (this.inUboot) this.past++;
    this.inUboot = false;
    this.heard = this.past > 1 ? 'passed' : 'started';
  }
}
