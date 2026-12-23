// A card case's `card_tap`: one tap at a place in the card once it has drawn, on both sides, before the picture is taken.
// `x` is a share of the card's width. The height is `y`, a share of the card's, or `up`, how far over the card's bottom in
// widths of the card: a drawing whose height follows its width (a chart at the foot of a card) is then hit at the same point
// at every width. CardTapStep.kt has the same arithmetic.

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
  // What a tap is aimed at, and what says that it was taken, is known for this card's page only (cardTapState, lib/devicepage.mjs).
  if (c.card.type !== 'custom:mini-graph-card') throw new Error(`${c.id}: \`card_tap\` knows only mini-graph-card's page: teach cardTapState the card first`);
  return tap;
}

/** Where [tap] is on a card at [slot] (`{x, y, w, h}`), in the slot's own units. */
export function tapPoint(slot, tap) {
  return { x: slot.x + slot.w * tap.x, y: tap.up == null ? slot.y + slot.h * tap.y : slot.y + slot.h - slot.w * tap.up };
}
