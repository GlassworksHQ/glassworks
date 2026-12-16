// What a device-parity run drew that isn't a capture at all (#2747): a screen whose canvas size the emulator refused,
// and a planned screen that captured no slots. Each fails its cards by name, and the run with it (device.mjs), so a
// run that drew nothing never reads as a pass. Pure: test/screenguard.test.mjs runs it without an emulator. Touches
// nothing itself.

export class ScreenGuard {
  /** Screens whose `wm size` never took: batch id -> { want, actual }. */
  #refused = new Map();

  /** Each screen's last result per side: `${batch} ${engine}` -> { batch, engine, slots, expect }. */
  #drawn = new Map();

  /** The screens whose result the run kept (not split or drawn again), by id: true for one drawn by HA's frontend. */
  #kept = new Map();

  /** `wm size [want]` didn't take for screen [batch]: the display stayed [actual] (or it couldn't be read). */
  refused(batch, want, actual) {
    this.#refused.set(batch, { want, actual: actual || 'unknown' });
  }

  /**
   * Screen [batch] drew [slots] slots in [engine], where [expect] were planned (DeviceParityRun's `expect`: -1 for a
   * view whose slots aren't known ahead, 0 for none). A screen drawn again keeps only its last result.
   */
  drew(batch, engine, slots, expect) {
    this.#drawn.set(`${batch} ${engine}`, { batch, engine, slots: slots ?? 0, expect });
  }

  /**
   * The run kept screen [batch]'s result. [frontend]: Vitro handed its card to HA's frontend, so it draws no slot of its
   * own there by design (`native: false`). Only kept screens are judged: one split or drawn again is judged by the
   * screens that replaced it.
   */
  kept(batch, { frontend = false } = {}) {
    this.#kept.set(batch, frontend);
  }

  /**
   * Kept planned screens a side drew empty: not a hand-off to HA's frontend, and not a refused canvas, which is their
   * cause and is said once.
   */
  #empty() {
    return [...this.#drawn.values()].filter((d) => this.#kept.get(d.batch) === false && !this.#refused.has(d.batch)
      && Number.isFinite(d.expect) && d.expect > 0 && d.slots === 0);
  }

  /** Whether the run has a refused canvas or an empty planned screen. */
  get failed() {
    return this.#refused.size > 0 || this.#empty().length > 0;
  }

  /**
   * The run summary's failures for these screens' cards ([casesOf]: batch id -> case ids), leaving out any card
   * [existing] already fails with a reason of its own.
   */
  failures(casesOf, existing = {}) {
    const out = {};
    const add = (batch, why) => {
      for (const id of casesOf[batch] || []) if (!existing[id] && !out[id]) out[id] = { why, batch, log: '' };
    };
    for (const [batch, r] of this.#refused) add(batch, `its screen ${batch} drew on a ${r.actual} display: wm size ${r.want} never took`);
    for (const d of this.#empty()) add(d.batch, `its screen ${d.batch} captured no slots in ${d.engine}, where ${d.expect} were planned`);
    return out;
  }

  /** One `::error` line per screen and cause, for CI and the console. */
  errors() {
    const lines = [];
    for (const [batch, r] of this.#refused) lines.push(`::error title=Vitro device parity::${batch}: wm size ${r.want} never took (the display stayed ${r.actual})`);
    for (const d of this.#empty()) lines.push(`::error title=Vitro device parity::${d.batch}: ${d.engine} captured no slots (${d.expect} planned)`);
    return lines;
  }
}
