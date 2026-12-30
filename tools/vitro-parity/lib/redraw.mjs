// Whether a device-parity screen is drawn once more before its result is kept (device.mjs). Pure: test/redraw.test.mjs
// runs it without an emulator. Touches nothing itself.

import { batchView, halves, splitFixture } from './batches.mjs';

/**
 * On which side [screen]'s first draw may go on once it holds a count of cards something knows, instead of waiting 15 s
 * for more (`byCount`, DeviceParityRun): Vitro's, for HA's page has just shown its own, and HA's when it's a whole view,
 * from its committed reference. Not a transition, a dialog, a panel or another screen of one slot, nor any redraw:
 * those wait as planned. [c0]: its first case.
 */
export function countKnown(screen, c0) {
  const vitro = !screen.redrawn && !screen.transition && !screen.more_info && !screen.dialog
    && !(c0.panel || c0.chrome || c0.toast || c0.popup);
  return { vitro, web: vitro && !!c0.view_config && screen.expectSlots === -1 };
}

/** Split a retry into halves, named frontend cases, or individual cards after a crash. */
export function splitBatch(b, byId, why, named = []) {
  const halved = why === 'frontend' || why === 'overflow' || why === 'unframed';
  // A card Vitro's log names as the one it hands to HA's frontend goes to a screen of its own at once, the rest stay
  // together; without a name, halves until the card is alone.
  const groups = named.length ? [b.cases.filter((id) => !named.includes(id)), ...named.map((id) => [id])].filter((ids) => ids.length)
    : halved ? halves(b.cases) : b.cases.map((id) => [id]);
  return groups.map((ids, k) => {
    const cs = ids.map((id) => byId.get(id));
    const id = halved && groups.length <= 2 ? `${b.id}${'ab'[k]}` : `${b.id}-${k}`;
    const fixture = splitFixture(b.fixture, cs);
    // A transition screen's parts push the changes of their own cases only.
    const transition = b.transition ? Object.fromEntries(cs.flatMap((c) => Object.entries(c.transition?.states || {}))) : null;
    // [root]: the original screen, whose split budget (frontendBisects) every part shares.
    return { id, root: b.root || b.id, key: b.key, cases: ids, fixture, view: batchView(id, cs),
      ...(transition ? { transition } : {}), ...(b.live_clock ? { live_clock: true } : {}),
      // The key holds the stylesheets, so every part keeps the screen's (a More Info screen has one case, never split).
      ...(b.resources ? { resources: b.resources } : {}) };
  });
}

/**
 * Why screen [batch] is drawn once more after Vitro's result [r] (DeviceParityRun's `/result`), or null to keep the
 * result. Each screen is drawn again at most once, whatever the reason ([batch].redrawn holds the first one's):
 * - `blank`: a capture stayed one flat fill though its page held cards, on either side ([batch].blank, set by the
 *   result that said so);
 * - `texts`: HA's page went on without its texts ([batch].textsLate, set by the web result: lib/confighold.mjs,
 *   textsMissing), so its cards may keep an empty or a raw one (#3777). Never compared: see [vitroStep].
 * - `count`: a whole view was taken early on either side for holding a known count of slots (`byCount`,
 *   DeviceParityRun), and the two sides then drew different counts: a reference out of date, or cards that came later.
 *   The second draw waits the full time on both.
 * - `empty`: Vitro's screen held nothing at the capture where HA's page drew something. Mostly a dialog that opened and
 *   closed again before it: System UI was killed on CI's slow emulator, and Vitro closes a dialog when its page goes out
 *   of sight (#4342). A screen that is empty twice is kept, and fails (lib/screenguard.mjs).
 * - `islands`: an island Vitro laid out wasn't drawn at the capture (`missedIslands`: composited only down to a line,
 *   a page that never finished within the island wait, or one that drew and lost its surface, #1442). Mostly CI's busy
 *   emulator, which draws every island on the next try; a Vitro island bug looks the same and stays missed. A card still
 *   missed after the second draw is reported as couldn't be compared (DeviceParityReportTest), never judged.
 * - `unsettled`: every island drew, but the island wait ended before they went still ([unsettledWait]: still changing,
 *   or out of time). Its capture may be a frame from the middle of a relayout: a busy CI runner drew w150
 *   mini-media-player islands at the 165 px of their page view while the island width loop ran (#1721). Also when the
 *   capture itself says it can't be judged ([unsettledCapture], #1612). The second draw's result is kept whatever it
 *   says; a card whose own content moves (a scrolling title) only costs a draw.
 */
export function redrawReason(batch, r) {
  if (batch.redrawn) return null;
  if (batch.blank) return 'blank';
  if (batch.textsLate) return 'texts';
  if (r?.ready && r.dump?.native !== false && (batch.webDraw?.byCount || r.byCount) && batch.webDraw?.slots !== (r?.dump?.slots?.length ?? 0)) return 'count';
  if (r?.ready && r.dump?.native !== false && batch.webDraw?.slots > 0 && !r.dump?.slots?.length) return 'empty';
  if (r && r.ready && Array.isArray(r.missedIslands) && r.missedIslands.length) return 'islands';
  if (r && r.ready && (unsettledWait(r.islands) || unsettledCapture(batch, r))) return 'unsettled';
  return null;
}

/**
 * Why Vitro's result [r] for [batch] can't be judged as it is, or null: a card still changed between the last two
 * screenshots (DeviceParityRun's `moving`), or no frame came after the layout (`framed`) on a screen of one card, which
 * can't be split any more ([vitroStep]'s `unframed`). The comparison calls such a card unsettled, and that fails a pull
 * request it belongs to (#1612). A screen drawn after an app start of its own for missing frames ([freshDraw]) isn't
 * drawn once more for one: its card stops the frames by itself, and would use up the shard's restarts.
 */
export function unsettledCapture(batch, r) {
  if (r.framed === false) return batch.cases?.length === 1 && !batch.restarted ? "Vitro's window drew no frame after its layout" : null;
  if (Array.isArray(r.moving) && r.moving.length) return `${r.moving.length} card(s) still changed between its last two screenshots`;
  return null;
}

/**
 * Whether the island wait [w] (DeviceParityRun's `islands`: IslandMiss.waitOutcome's `outcome`) ended before the
 * screen's islands went still: "in, still changing after 5000 ms", "out of time", or "deadline reached, ...".
 */
export function unsettledWait(w) {
  const outcome = w && typeof w.outcome === 'string' ? w.outcome : '';
  return /still changing|out of time|deadline reached/.test(outcome);
}

/** The log line for a screen drawn once more for [why] ([redrawReason]), with its islands' [counts] ([mountChanges]). */
export function redrawNote(id, why, r, counts) {
  const changes = counts ? `, ${mountChangesNote(counts)}` : '';
  if (why === 'blank') return `${id}: drawing it once more for a capture that isn't blank${changes}`;
  if (why === 'texts') return `${id}: HA's page went on without its texts: drawing it once more${changes}`;
  if (why === 'count') return `${id}: Vitro drew ${r?.dump?.slots?.length ?? 0} slots, HA's page another count, after one side was taken as soon as its known count was there: drawing it once more, with the full wait${changes}`;
  if (why === 'empty') return `${id}: nothing of Vitro's was left on the screen at the capture, where HA's page drew something: drawing it once more${changes}`;
  if (why === 'reuse') return `${id}: it differs from the reused picture: drawing it once more, to tell an old picture from one bad draw${changes}`;
  if (why === 'unsettled' && !unsettledWait(r?.islands)) return `${id}: ${unsettledCapture({ cases: [id] }, r)}${changes}: drawing it once more`;
  if (why === 'unsettled') {
    return `${id}: its islands hadn't gone still when the island wait ended (${r.islands.outcome})${changes}: drawing it once more`;
  }
  const w = r?.islands;
  const count = w ? ` (${w.drawn} of ${w.total} drawn when the island wait ended: ${w.outcome})` : '';
  return `${id}: ${r.missedIslands.length} island(s) not drawn at the capture${count}${changes}: drawing it once more`;
}

/**
 * What the run says about a screen drawn once more because Vitro left it empty ([redrawReason]'s `empty`): its [cases],
 * and, once it's [drawn] again, whether it stayed empty ([again]). In the job's summary, so that a dialog that closes by
 * itself now and then can't hide behind the second try.
 */
export function emptiedNote(id, { cases, again }, drawn = false) {
  const end = !drawn ? 'drawing it once more' : again ? 'and again on the second try' : 'the second try drew it';
  return `${id} (${cases.join(', ')}): nothing of Vitro's was left on the screen at the capture, where HA's page drew something (#4342); ${end}`;
}

/**
 * What device.mjs does with Vitro's result [r] for screen [batch], in this order (the first that applies):
 * - `blank`: draw it once more ([redrawReason]), before anything else, since a blank capture shows nothing to split by;
 * - `texts`: HA's page went on without its texts: draw it once more, before any split by what it shows;
 * - `count`: the two sides' counts of a view taken early differ: draw it once more with the full wait;
 * - `missing-strategy-text`: a generated panel still has an empty heading or button on the second draw. Fail the case.
 * - `untexted`: a dashboard's config hold timed out again on that second draw: its cards are reported as not judged, never compared;
 * - `overflow`: its cards ran past the screen on the web side: split in halves;
 * - `unframed`: Vitro drew no frame after its layout, with more than one card, while the shard's redraws for that
 *   aren't spent ([unframedSpent]): split in halves;
 * - `frontend`: Vitro handed the screen to HA's frontend, with more than one card: split to find the card;
 * - `empty`: Vitro's screen held nothing where HA's page did: draw it once more;
 * - `islands`, `unsettled`: an island wasn't drawn at the capture, or the screen hadn't gone still: draw it
 *   once more ([redrawReason]). Last, since every split above makes new screens, each drawn afresh;
 * - `keep`: keep the result.
 */
export function vitroStep(batch, r, { unframedSpent = false } = {}) {
  const why = redrawReason(batch, r);
  if (why === 'blank' || why === 'texts' || why === 'count') return why;
  if (batch.textsLate) return batch.webDraw?.missingStrategyText ? 'missing-strategy-text' : 'untexted';
  if (batch.overflow) return 'overflow';
  const many = batch.cases.length > 1;
  if (r.ready && r.framed === false && many && !unframedSpent) return 'unframed';
  if (r.dump && r.dump.native === false && many) return 'frontend';
  if (why === 'empty' || why === 'islands' || why === 'unsettled') return why;
  return 'keep';
}

/**
 * How many times an island's mount changed width on one draw before it counts as a width loop (#1721): the loop relays
 * the card 150, 135, 150, 165, ... px, 4 changes each cycle. A settled island counts 0, or 1 for a sections cell's trim
 * (the device runs under load in docs/research/vitro-device-parity.md), and a relayout (another column) 1 more.
 */
export const WIDTH_LOOP = 4;

/**
 * Each island's mount width changes on the current draw, most first: [states] is device.mjs's islandStates (a Map, or
 * islands.json's object) by island id, each its page's last report, whose `mount.changes` the parity extension counts
 * (content.js). An island whose page reported no count has no entry.
 */
export function mountChanges(states) {
  const entries = states instanceof Map ? [...states] : Object.entries(states || {});
  const counts = [];
  for (const [id, st] of entries) {
    const n = st && st.mount && st.mount.changes;
    if (Number.isInteger(n) && n >= 0) counts.push({ id, changes: n });
  }
  return counts.sort((a, b) => b.changes - a.changes || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
}

/** The log's account of [counts] ([mountChanges]): the five most, and how many more. */
export function mountChangesNote(counts) {
  if (!counts.length) return 'no island reported its mount width changes';
  const more = counts.length > 5 ? ` and ${counts.length - 5} more` : '';
  return `mount width changes: ${counts.slice(0, 5).map((c) => `${c.id} ${c.changes}`).join(', ')}${more}`;
}

/**
 * The cards to fail for a width loop on screen [batch], by case id, each with why (#1840). Only on a screen drawn once
 * more ([redrawReason], whatever the reason): on its first draw ([step] `blank`, `islands` or `unsettled`) and on the
 * redraw ([batch].redrawn). The redraw's result is kept whatever it shows, so a loop on the first draw alone would
 * otherwise pass, and `islands` comes before `unsettled`: one island missed while another looped is redrawn for the
 * missed one (Codacy on #1859). [counts] is [mountChanges] of the draw; [r] Vitro's result, whose dump's slots name
 * their islands (`islandIds`) and section; [sections] the screen's ({case}, by section: batches.mjs's batchSections), or
 * null for a whole view, whose one case is the screen's. A looping island no slot names fails every card on the screen.
 */
const REDRAWS = ['blank', 'texts', 'count', 'empty', 'islands', 'unsettled'];

export function widthLoopFailures({ batch, step, r, counts, sections }) {
  const draw = REDRAWS.includes(step) ? 'first' : batch.redrawn ? 'second' : null;
  if (!draw) return {};
  const slots = (r && r.dump && Array.isArray(r.dump.slots)) ? r.dump.slots : [];
  const failed = {};
  for (const { id, changes } of counts) {
    if (changes < WIDTH_LOOP) continue;
    const slot = slots.find((s) => Array.isArray(s.islandIds) && s.islandIds.includes(id));
    const own = sections ? (slot && sections[slot.section] ? sections[slot.section].case : null) : batch.cases[0];
    const why = `island ${id}'s mount width changed ${changes} times on its screen's ${draw} draw: a width loop (#1721), whatever the redraw shows`;
    for (const c of own ? [own] : batch.cases) if (!(c in failed)) failed[c] = why;
  }
  return failed;
}

/** How many times a shard starts the app again for screens with no frame after their layout ([frameStall]). */
export const FRAME_RESTARTS = 3;

/**
 * Whether Vitro's window has stopped handing frames to the screen for good in this app start (#2946), from each result
 * [r] of screen [id] in turn: two Vitro results in a row with no frame after their layout (DeviceParityRun's `framed`
 * false), a screen's own redraw included. Then `restart` is true with the `screens` to draw again after a fresh app
 * start: a window whose surface is stuck stays stuck for the whole app start (CI's job 154703925531, shard 18: 7 cards
 * blank, each drawn once more in the same start). At most [FRAME_RESTARTS] times a shard; past that, `spent`. A framed
 * Vitro result breaks the run, and so does a new app start ([frameStall.newStart]); a web result says nothing of Vitro's
 * window. [state] comes from [frameStall.start].
 */
export function frameStall(state, id, r) {
  if (!r || r.engine !== 'vitro') return { restart: false };
  if (r.framed !== false) {
    state.run = [];
    return { restart: false };
  }
  state.run.push(id);
  if (state.run.length < 2) return { restart: false };
  if (state.restarts >= FRAME_RESTARTS) return { restart: false, spent: true };
  const screens = [...new Set(state.run)];
  state.run = [];
  state.restarts++;
  return { restart: true, screens };
}

/** A shard's [frameStall] state: none of its screens unframed yet, no restart spent. */
frameStall.start = () => ({ run: [], restarts: 0 });

/** A new app start: a fresh window, so the run of unframed screens starts over. */
frameStall.newStart = (state) => { state.run = []; };

/**
 * [batch] as a screen queued again for a fresh app start ([frameStall]): its per-draw retry state cleared, so the new
 * start's draw gets the retries any screen gets (a blank capture drawn once more, [redrawReason]) rather than inheriting
 * the stalled start's. The screen's id, cases and plan stay.
 */
export function freshDraw(batch) {
  batch.redrawn = undefined;
  batch.blank = false;
  batch.textsLate = false;
  batch.restarted = true;
  return batch;
}

/** [done] (screen id -> ms) without the screens [ids]: a new object, the others' times as they were. */
export function withoutScreens(done, ids) {
  const drop = new Set(ids);
  return Object.fromEntries(Object.entries(done).filter(([id]) => !drop.has(id)));
}
