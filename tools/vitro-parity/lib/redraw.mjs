// Whether a device-parity screen is drawn once more before its result is kept (device.mjs). Pure: test/redraw.test.mjs
// runs it without an emulator. Touches nothing itself.

/**
 * Why screen [batch] is drawn once more after Vitro's result [r] (DeviceParityRun's `/result`), or null to keep the
 * result. Each screen is drawn again at most once, whatever the reason ([batch].redrawn holds the first one's):
 * - `blank`: a capture stayed one flat fill though its page held cards, on either side ([batch].blank, set by the
 *   result that said so);
 * - `islands`: an island Vitro laid out never reached the emulator's screen (`missedIslands`: GeckoView composited it
 *   only down to a line, or its page never finished within the island wait, #1442). CI's busy emulator does that on a
 *   few screens a run, and the same screen draws every island on the next try. A card still missed after the second
 *   draw is reported as couldn't be compared (DeviceParityReportTest), never judged.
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
  return `${id}: ${r.missedIslands.length} island(s) never drew${count}: drawing it once more`;
}
