/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

function vitroOverflowEnd(mount, direction) {
  if (!mount || direction === 'rtl') return 0;
  const over = (Number(mount.scrollWidth) || 0) - (Number(mount.clientWidth) || 0);
  return over > 0 ? Math.ceil(over) : 0;
}
// The card is held at a fixed width (vitroPinMount) while the panel resizes its view, until the panel's answer
// (vitroOverflowGiven).
let vitroMountPinned = false;
function vitroPinMount(mount) {
  const w = mount.getBoundingClientRect().width || 0;
  if (w > 0) {
    mount.style.width = w + 'px';
    vitroMountPinned = true;
  }
}
let vitroMountEnd = 0;
let vitroMountTrim = 0;
// The island's inside width, CSS px, as the panel's last answer gave it (`card`; 0: none given). The card takes it in
// px, whatever the page's viewport (#1721). It followed the viewport (`calc(100% - end)`) once, and the viewport reaches
// the page some frames after the panel resizes the page's view, seconds later on a loaded panel: a 150 px card laid
// out at 135 or 165 px, a card whose layout follows its width (mini-media-player's) changed its overflow, the panel
// resized the view again, and the island never went still.
let vitroMountCard = 0;
function vitroMountWidth(mount) {
  if (vitroMountCard > 0) {
    mount.style.width = Math.round((vitroMountCard - vitroMountTrim) * 1000) / 1000 + 'px';
    return;
  }
  // No width given (a full-screen island's answer, which fills its view): the viewport, less the answer's reach.
  const less = Math.round((vitroMountEnd + vitroMountTrim) * 1000) / 1000;
  mount.style.width = less > 0 ? 'calc(100% - ' + less + 'px)' : '';
}
function vitroOverflowGiven(mount, end, card) {
  const e = Number(end);
  vitroMountEnd = Number.isFinite(e) && e > 0 ? e : 0;
  const c = Number(card);
  vitroMountCard = Number.isFinite(c) && c > 0 ? c : 0;
  vitroMountPinned = false;
  vitroMountWidth(mount);
}
// A trim that comes while the card is held for an answer waits for it: the answer applies it.
function vitroTrimGiven(mount, trim) {
  const t = Number(trim);
  vitroMountTrim = Number.isFinite(t) && t > 0 && t < 1 ? t : 0;
  if (!vitroMountPinned) vitroMountWidth(mount);
}
function vitroOverflowBottom(mount, fixed) {
  if (!mount || !fixed) return 0;
  const over = (Number(mount.scrollHeight) || 0) - (Number(mount.clientHeight) || 0);
  return over > 0 ? Math.ceil(over) : 0;
}
