/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

function vitroOverflowEnd(mount, direction) {
  if (!mount || direction === 'rtl') return 0;
  const over = (Number(mount.scrollWidth) || 0) - (Number(mount.clientWidth) || 0);
  return over > 0 ? Math.ceil(over) : 0;
}
// The card is held at a fixed width (vitroPinMount) until the panel says how wide the island is (vitroOverflowGiven).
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
// The island's inside, CSS px, as the panel's last answer gave it (`card`); 0: none given. The card is that wide,
// whatever the viewport: the panel widens the page's view past the island for the card's overflow, and the viewport
// reaches the page some frames after its answer. A card that followed the viewport (calc(100% - end)) was sized
// against a stale one under load, its overflow changed with it, and the island never went still: on CI a 150 px
// mini-media-player laid out at the whole 165 px view (#1721).
let vitroMountCard = 0;
function vitroMountWidth(mount) {
  if (vitroMountCard > 0) {
    mount.style.width = Math.round(Math.max(0, vitroMountCard - vitroMountTrim) * 1000) / 1000 + 'px';
    return;
  }
  // No island width given (a full-screen island's answer, or a panel before it): the viewport, less the reach and trim.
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
