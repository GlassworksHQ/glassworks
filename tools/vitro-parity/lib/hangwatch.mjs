// The device run's watchdog over the whole run: a shard once sat for an hour, until CI's limit ended it, with nothing in
// its log. device.mjs's own per-screen limit only counts while a screen is being drawn; this one counts always.
//
// Touches: nothing itself; device.mjs says what it saw and what to do about a hang.

/** Past the per-screen limits (device.mjs, a transition screen's included) and a fake's start (lib/fake.mjs, 5 minutes). */
export const HANG_MS = 6 * 60_000;
/** While the emulator is being set up or started again: each step has its own limit, and they add up. */
export const RECOVERY_MS = 15 * 60_000;

/** Calls [onHang] with the last thing seen, how long ago (ms), and how many hangs that makes, once nothing was seen for too long. */
export class HangWatch {
  constructor({ onHang, now = Date.now, hangMs = HANG_MS, recoveryMs = RECOVERY_MS }) {
    Object.assign(this, { onHang, now, hangMs, recoveryMs });
    this.hangs = 0;
    this.recovering = 0;
    this.saw('the start');
  }

  /** The run got somewhere: [what], for the log if nothing follows. */
  saw(what) {
    this.last = what;
    this.at = this.now();
  }

  /** Runs [work], a recovery named [what], under the longer limit. */
  async during(what, work) {
    this.saw(what);
    this.recovering++;
    try {
      return await work();
    } finally {
      this.recovering--;
      this.saw(`${what}, done`);
    }
  }

  tick() {
    const quiet = this.now() - this.at;
    if (quiet < (this.recovering ? this.recoveryMs : this.hangMs)) return;
    this.hangs++;
    const last = this.last;
    this.at = this.now();
    this.onHang({ last, quiet, hangs: this.hangs });
  }

  start(everyMs = 10_000) {
    this.timer = setInterval(() => this.tick(), everyMs);
    this.timer.unref();
  }

  stop() {
    clearInterval(this.timer);
  }
}
