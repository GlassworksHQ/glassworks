// Whether a device-parity screen is drawn once more before its result is kept (device.mjs). Pure: test/redraw.test.mjs
// runs it without an emulator. Touches nothing itself.

/**
 * Why screen [batch] is drawn once more after Vitro's result [r] (DeviceParityRun's `/result`), or null to keep the
 * result. Each screen is drawn again at most once, whatever the reason ([batch].redrawn holds the first one's):
 * - `blank`: a capture stayed one flat fill though its page held cards, on either side ([batch].blank, set by the
 *   result that said so);
 * - `islands`: an island Vitro laid out wasn't drawn at the capture (`missedIslands`: composited only down to a line,
 *   a page that never finished within the island wait, or one that drew and lost its surface, #1442). Mostly CI's busy
 *   emulator, which draws every island on the next try; a Vitro island bug looks the same and stays missed. A card still
 *   missed after the second draw is reported as couldn't be compared (DeviceParityReportTest), never judged.
 */
export function redrawReason(batch, r) {
  if (batch.redrawn) return null;
  if (batch.blank) return 'blank';
  if (r && r.ready && Array.isArray(r.missedIslands) && r.missedIslands.length) return 'islands';
  return null;
}

/** The log line for a screen drawn once more for [why] ([redrawReason]). */
export function redrawNote(id, why, r) {
  if (why === 'blank') return `${id}: drawing it once more for a capture that isn't blank`;
  const w = r?.islands;
  const count = w ? ` (${w.drawn} of ${w.total} drawn when the island wait ended: ${w.outcome})` : '';
  return `${id}: ${r.missedIslands.length} island(s) not drawn at the capture${count}: drawing it once more`;
}

/**
 * What device.mjs does with Vitro's result [r] for screen [batch], in this order (the first that applies):
 * - `blank`: draw it once more ([redrawReason]), before anything else, since a blank capture shows nothing to split by;
 * - `overflow`: its cards ran past the screen on the web side: split in halves;
 * - `unframed`: Vitro drew no frame after its layout, with more than one card, while the shard's redraws for that
 *   aren't spent ([unframedSpent]): split in halves;
 * - `frontend`: Vitro handed the screen to HA's frontend, with more than one card: split to find the card;
 * - `islands`: an island wasn't drawn at the capture: draw it once more ([redrawReason]). Last, since every split above
 *   makes new screens, each drawn afresh;
 * - `keep`: keep the result.
 */
export function vitroStep(batch, r, { unframedSpent = false } = {}) {
  const why = redrawReason(batch, r);
  if (why === 'blank') return 'blank';
  if (batch.overflow) return 'overflow';
  const many = batch.cases.length > 1;
  if (r.ready && r.framed === false && many && !unframedSpent) return 'unframed';
  if (r.dump && r.dump.native === false && many) return 'frontend';
  if (why === 'islands') return 'islands';
  return 'keep';
}
