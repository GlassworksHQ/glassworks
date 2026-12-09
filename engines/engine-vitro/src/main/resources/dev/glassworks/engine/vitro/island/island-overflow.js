/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

function vitroOverflowEnd(mount, direction) {
  if (!mount || direction === 'rtl') return 0;
  const over = (Number(mount.scrollWidth) || 0) - (Number(mount.clientWidth) || 0);
  return over > 0 ? Math.ceil(over) : 0;
}
// The card is held at a fixed width (vitroPinMount) until the panel says how far its view reaches (vitroOverflowGiven).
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
// The viewport width (CSS px) the panel's last answer was sized for, until the page's viewport has it; 0: none awaited.
// The panel resizes the page's view and sends its answer at once, and the answer can land first: applied against the
// old viewport, it sized the card 15 px off, a card whose layout follows its width (mini-media-player's) changed its
// overflow, and the island never went still (#1721). Until then the card keeps its pinned width.
let vitroMountView = 0;
let vitroMountWait = null;
function vitroMountWidth(mount) {
  if (vitroMountView > 0) return;
  const less = Math.round((vitroMountEnd + vitroMountTrim) * 1000) / 1000;
  mount.style.width = less > 0 ? 'calc(100% - ' + less + 'px)' : '';
}
function vitroViewportWidth() {
  const r = document.documentElement && document.documentElement.getBoundingClientRect ? document.documentElement.getBoundingClientRect() : null;
  return r ? Number(r.width) || 0 : 0;
}
// The awaited view has come (within a CSS px), or [force]: the card follows the viewport, less the answer's reach.
function vitroViewCame(mount, force) {
  if (vitroMountView > 0 && !force && Math.abs(vitroViewportWidth() - vitroMountView) > 1) return;
  if (vitroMountWait) { clearTimeout(vitroMountWait); vitroMountWait = null; }
  vitroMountView = 0;
  vitroMountPinned = false;
  vitroMountWidth(mount);
}
function vitroOverflowGiven(mount, end, view) {
  const e = Number(end);
  vitroMountEnd = Number.isFinite(e) && e > 0 ? e : 0;
  const v = Number(view);
  vitroMountView = Number.isFinite(v) && v > 0 ? v : 0;
  // An answer no pin came before (the panel moved the view on its own: the dashboard's edge nearer or further) holds
  // the card at the width it has too, until its view comes.
  if (vitroMountView > 0 && !vitroMountPinned) vitroPinMount(mount);
  if (vitroMountWait) { clearTimeout(vitroMountWait); vitroMountWait = null; }
  // A view that never comes (the panel laid the island out otherwise) doesn't hold the card for good. Each answer starts
  // the second again: a page that re-asks (still pinned) hears the same answer, and waits on from it.
  if (vitroMountView > 0) vitroMountWait = setTimeout(() => { vitroMountWait = null; vitroViewCame(mount, true); }, 1000);
  vitroViewCame(mount, false);
}
if (typeof window !== 'undefined' && window.addEventListener) {
  window.addEventListener('resize', () => {
    const mount = vitroMountView > 0 && typeof document !== 'undefined' ? document.getElementById('mount') : null;
    if (mount) vitroViewCame(mount, false);
  });
}
function vitroTrimGiven(mount, trim) {
  const t = Number(trim);
  vitroMountTrim = Number.isFinite(t) && t > 0 && t < 1 ? t : 0;
  vitroMountWidth(mount);
}
function vitroOverflowBottom(mount, fixed) {
  if (!mount || !fixed) return 0;
  const over = (Number(mount.scrollHeight) || 0) - (Number(mount.clientHeight) || 0);
  return over > 0 ? Math.ceil(over) : 0;
}
