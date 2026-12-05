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
function vitroMountWidth(mount) {
  const less = Math.round((vitroMountEnd + vitroMountTrim) * 1000) / 1000;
  mount.style.width = less > 0 ? 'calc(100% - ' + less + 'px)' : '';
}
function vitroOverflowGiven(mount, end) {
  vitroMountPinned = false;
  const e = Number(end);
  vitroMountEnd = Number.isFinite(e) && e > 0 ? e : 0;
  vitroMountWidth(mount);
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
