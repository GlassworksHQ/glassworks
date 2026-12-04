/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

function vitroHoldClock(win, at) {
  if (!(typeof at === 'number' && at > 0 && isFinite(at))) return;
  const RealDate = win.Date;
  let reads = 0;
  // A timer's tick reads the end of the instant's second and counts no read.
  let ticking = 0;
  const read = () => (ticking ? at + 999 : at + (reads < 999 ? reads++ : 999));
  const RealSetInterval = win.setInterval;
  if (typeof RealSetInterval === 'function') {
    win.setInterval = function setInterval(fn, ...rest) {
      if (typeof fn !== 'function') return RealSetInterval.call(this, fn, ...rest);
      return RealSetInterval.call(this, function (...a) {
        ticking++;
        try { return fn.apply(this, a); } finally { ticking--; }
      }, ...rest);
    };
  }
  // Date() without new returns a string of the time now, as the real one does.
  function HeldDate(...args) {
    if (!new.target) return new RealDate(read()).toString();
    return Reflect.construct(RealDate, args.length ? args : [read()], new.target);
  }
  HeldDate.prototype = RealDate.prototype;
  HeldDate.now = read;
  HeldDate.parse = RealDate.parse;
  HeldDate.UTC = RealDate.UTC;
  Object.defineProperty(HeldDate, 'name', { value: 'Date' });
  win.Date = HeldDate;
}
