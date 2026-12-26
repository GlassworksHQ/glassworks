// A card case's `card_tap`: one tap at a place in the card once it has drawn, on both sides, before the picture is taken.
// `x` is a share of the card's width. The height is `y`, a share of the card's, or `up`, how far over the card's bottom in
// widths of the card: a drawing whose height follows its width (a chart at the foot of a card) is then hit at the same point
// at every width. CardTapStep.kt has the same arithmetic.

/** The cards whose page says that it was tapped. */
const TAPPED = ['custom:mini-graph-card', 'history-graph', 'statistics-graph'];

/** [tap] of case [id], checked; null with none. */
export function cardTap(c) {
  const tap = c.card_tap;
  if (tap == null) return null;
  const share = (v) => typeof v === 'number' && v >= 0 && v <= 1;
  const keys = Object.keys(tap).sort().join();
  if (!((keys === 'x,y' && share(tap.y)) || (keys === 'up,x' && share(tap.up))) || !share(tap.x)) {
    throw new Error(`${c.id}: \`card_tap\` is {x, y} or {x, up}, shares from 0 to 1`);
  }
  if (!c.card || c.more_info || c.dialog || c.toast || c.popup || c.panel || c.transition || c.route === 'island') {
    throw new Error(`${c.id}: \`card_tap\` is for a card Vitro draws, with nothing else opened`);
  }
  // What a tap is aimed at, and what says that it was taken, is known for these cards' pages only (cardTapState, lib/devicepage.mjs).
  if (!TAPPED.includes(c.card.type)) throw new Error(`${c.id}: \`card_tap\` knows only ${TAPPED.join(', ')}: teach cardTapState the card first`);
  return tap;
}

/** The cards whose charts zoom by themselves. Each one's element is `hui-<type>-card`. */
const ZOOMED = [
  'history-graph', 'statistics-graph', 'energy-usage-graph', 'energy-solar-graph', 'energy-gas-graph', 'energy-water-graph',
  'energy-devices-detail-graph', 'power-sources-graph',
];

/**
 * `card_zoom: true` of case [c], checked (#3784): every chart of its card, or of its More Info's history, shows 40 to 60 % of
 * its time on both sides before the picture, with what that puts under it. Null without.
 */
export function cardZoom(c) {
  if (c.card_zoom == null) return null;
  if (c.card_zoom !== true) throw new Error(`${c.id}: \`card_zoom\` is true or nothing`);
  if (!(c.more_info ? !c.more_info_handoff : ZOOMED.includes(c.card?.type)) || c.card_tap || c.panel || c.dialog || c.toast || c.popup || c.transition || c.route === 'island') {
    throw new Error(`${c.id}: \`card_zoom\` is for ${ZOOMED.join(', ')} or a More Info Vitro draws, with nothing else opened`);
  }
  return true;
}

/** Where [tap] is on a card at [slot] (`{x, y, w, h}`), in the slot's own units. */
export function tapPoint(slot, tap) {
  return { x: slot.x + slot.w * tap.x, y: tap.up == null ? slot.y + slot.h * tap.y : slot.y + slot.h - slot.w * tap.up };
}
