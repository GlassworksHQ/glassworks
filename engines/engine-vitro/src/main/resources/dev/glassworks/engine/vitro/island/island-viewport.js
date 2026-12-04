/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

function vitroHostViewport(win, width, height) {
  const YES = '(min-width: 0px)';
  const NO = '(min-width: 100000000px)';
  // A viewport length's base in CSS px: vw and vi on the window's width, vh and vb on its height, and their small,
  // large and dynamic forms alike (a panel's window has no browser bars to come and go).
  const vpBase = (unit) => {
    const u = unit.toLowerCase().replace(/^[sld](?=v)/, '');
    return u === 'vw' || u === 'vi' ? width : u === 'vh' || u === 'vb' ? height
      : u === 'vmin' ? Math.min(width, height) : u === 'vmax' ? Math.max(width, height) : null;
  };
  const px = (n, unit) => {
    const v = parseFloat(n);
    if (!isFinite(v)) return null;
    const u = (unit || '').toLowerCase();
    if (u === 'px' || (u === '' && v === 0)) return v;
    if (u === 'em' || u === 'rem') return v * 16;
    const base = u ? vpBase(u) : null;
    if (base !== null) return v * base / 100;
    return null;
  };
  const size = (dim) => (dim.toLowerCase() === 'width' ? width : height);
  const cmp = (a, op, b) => op === '<' ? a < b : op === '<=' ? a <= b : op === '>' ? a > b : op === '>=' ? a >= b : a === b;
  const flip = { '<': '>', '<=': '>=', '>': '<', '>=': '<=', '=': '=' };
  const LEN = '(-?[0-9.]+)(px|em|rem|[sld]?v(?:w|h|i|b|min|max))?';
  // A declaration's viewport lengths (`clamp(30px, 6vw, 44px)`, `calc(100dvh - 56px)`, `--gap: 2vmin`) in CSS px of
  // the dashboard's window, as HA's page resolves them: the island's own viewport is only its card. Text in quotes
  // and in url() is left as it is, and so is a name that only ends in one (`--x6vw`).
  const HAS_VP = /\d[sld]?v(?:w|h|i|b|min|max)/i;
  const VP = /("(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|url\([^)]*\))|(?<![\w.#-])([+-]?(?:\d+\.?\d*|\.\d+)(?:e[+-]?\d+)?)([sld]?v(?:w|h|i|b|min|max))(?![\w-])/gi;
  const lengths = (text) => {
    if (typeof text !== 'string' || !HAS_VP.test(text)) return text;
    return text.replace(VP, (m, kept, n, unit) => {
      if (kept) return kept;
      const v = px(n, unit);
      return v === null ? m : String(Math.round(v * 10000) / 10000) + 'px';
    });
  };
  const fix = (text) => {
    if (typeof text !== 'string' || !/(width|height)/i.test(text)) return text;
    return text
      // (min-width: 600px), (max-height: 30em), (width: 0)
      .replace(new RegExp('\\(\\s*(min-|max-)?(width|height)\\s*:\\s*' + LEN + '\\s*\\)', 'gi'), (m, mm, dim, n, unit) => {
        const v = px(n, unit);
        if (v === null) return m;
        const at = size(dim);
        const ok = !mm ? at === v : mm.toLowerCase() === 'min-' ? at >= v : at <= v;
        return ok ? YES : NO;
      })
      // (width <= 250px), (width > 30em)
      .replace(new RegExp('\\(\\s*(width|height)\\s*(<=|>=|<|>|=)\\s*' + LEN + '\\s*\\)', 'gi'), (m, dim, op, n, unit) => {
        const v = px(n, unit);
        return v === null ? m : cmp(size(dim), op, v) ? YES : NO;
      })
      // (250px >= width)
      .replace(new RegExp('\\(\\s*' + LEN + '\\s*(<=|>=|<|>|=)\\s*(width|height)\\s*\\)', 'gi'), (m, n, unit, op, dim) => {
        const v = px(n, unit);
        return v === null ? m : cmp(size(dim), flip[op], v) ? YES : NO;
      })
      // (100px < width <= 250px)
      .replace(new RegExp('\\(\\s*' + LEN + '\\s*(<=|<|>=|>)\\s*(width|height)\\s*(<=|<|>=|>)\\s*' + LEN + '\\s*\\)', 'gi'), (m, n1, u1, op1, dim, op2, n2, u2) => {
        const a = px(n1, u1), b = px(n2, u2);
        if (a === null || b === null) return m;
        const at = size(dim);
        return cmp(at, flip[op1], a) && cmp(at, op2, b) ? YES : NO;
      });
  };
  // Each media list (a rule's, a sheet's) is rewritten from the text it first had, so a new window size rewrites it
  // again from the page's own words. The sheets known to be done at this size ([gen]) are skipped by a scan.
  const original = new WeakMap();
  const sheetGen = new WeakMap();
  let gen = 0;
  const retext = (owner) => {
    const list = owner.media;
    if (!list) return;
    let o = original.get(owner);
    if (o === undefined) { o = list.mediaText; original.set(owner, o); }
    const f = fix(o);
    if (f !== list.mediaText) list.mediaText = f;
  };
  // Each rule's declarations, rewritten from the text they first had; a rule with no viewport length is noted once
  // and never read again.
  const declared = new WeakMap();
  const relength = (r) => {
    const st = r.style;
    if (!st) return;
    let o = declared.get(r);
    if (o === null) return;
    if (o === undefined) {
      o = st.cssText;
      if (!HAS_VP.test(o || '')) { declared.set(r, null); return; }
      declared.set(r, o);
    }
    const f = lengths(o);
    if (f !== st.cssText) st.cssText = f;
  };
  const fixRule = (r) => {
    try { retext(r); } catch (e) {}
    try { relength(r); } catch (e) {}
    const kids = r.cssRules;
    if (kids) for (let i = 0; i < kids.length; i++) fixRule(kids[i]);
    const imported = r.styleSheet;
    if (imported) fixSheet(imported);
  };
  const fixSheet = (sheet) => {
    if (!sheet) return;
    sheetGen.set(sheet, gen);
    try { retext(sheet); } catch (e) {}
    try {
      const rules = sheet.cssRules;
      if (rules) for (let i = 0; i < rules.length; i++) fixRule(rules[i]);
    } catch (e) { /* another origin's sheet */ }
  };
  const seenLinks = new WeakSet();
  // Only the sheets this size hasn't done: a `<style>` whose text changed is a new sheet, a link's comes on its load.
  const scan = (root) => {
    try {
      for (const s of root.styleSheets || []) if (sheetGen.get(s) !== gen) fixSheet(s);
      for (const s of root.adoptedStyleSheets || []) if (sheetGen.get(s) !== gen) fixSheet(s);
      for (const l of root.querySelectorAll ? root.querySelectorAll('link[rel~="stylesheet"]') : []) {
        if (!seenLinks.has(l)) { seenLinks.add(l); l.addEventListener('load', () => fixSheet(l.sheet)); }
      }
    } catch (e) {}
  };
  const P = win.CSSStyleSheet && win.CSSStyleSheet.prototype;
  if (P) {
    const replaceSync = P.replaceSync;
    if (replaceSync) P.replaceSync = function (t) { const r = replaceSync.call(this, t); fixSheet(this); return r; };
    const replace = P.replace;
    if (replace) P.replace = function (t) { return replace.call(this, t).then((s) => { fixSheet(this); return s; }); };
    // Only the rule that went in: CSS-in-JS inserts thousands, one at a time.
    const insertRule = P.insertRule;
    if (insertRule) P.insertRule = function (rule, i) {
      const at = insertRule.apply(this, arguments);
      try { const r = this.cssRules[at]; if (r) fixRule(r); } catch (e) {}
      return at;
    };
  }
  const G = win.CSSGroupingRule && win.CSSGroupingRule.prototype;
  if (G && G.insertRule) {
    const insertRule = G.insertRule;
    G.insertRule = function (rule, i) {
      const at = insertRule.apply(this, arguments);
      try { const r = this.cssRules[at]; if (r) fixRule(r); } catch (e) {}
      return at;
    };
  }
  // The roots the page has (the document and every shadow root), to scan again when the window changes size.
  const Ref = win.WeakRef || (typeof WeakRef !== 'undefined' ? WeakRef : null);
  const roots = [];
  const holdsSheet = (n) => n && n.nodeType === 1 && (n.nodeName === 'STYLE' || n.nodeName === 'LINK' || (n.querySelector ? !!n.querySelector('style, link') : false));
  const raf = win.requestAnimationFrame ? (f) => win.requestAnimationFrame(f) : (f) => setTimeout(f, 16);
  const dirty = new Set();
  let queued = false;
  const flush = () => { queued = false; const todo = Array.from(dirty); dirty.clear(); for (const root of todo) scan(root); };
  const later = (root) => { dirty.add(root); if (!queued) { queued = true; raf(flush); } };
  // A mutation only matters when a style or link came in, a `<style>`'s text changed, or its media attribute did: a
  // page that draws text 100 times scans nothing.
  const changed = (records) => {
    let hit = false;
    for (const rec of records) {
      if (rec.type === 'childList') {
        const t = rec.target;
        if (t && t.nodeName === 'STYLE') hit = true;
        else for (const n of rec.addedNodes) if (holdsSheet(n)) { hit = true; break; }
      } else if (rec.type === 'characterData') {
        const p = rec.target && rec.target.parentNode;
        if (p && p.nodeName === 'STYLE') hit = true;
      } else if (rec.type === 'attributes') {
        const t = rec.target;
        if (t && (t.nodeName === 'STYLE' || t.nodeName === 'LINK')) {
          // The media attribute changed: the sheet's list is the page's words again.
          const s = t.sheet;
          if (s) { original.delete(s); sheetGen.delete(s); }
          hit = true;
        }
      }
      if (hit) return true;
    }
    return hit;
  };
  const watch = (root) => {
    roots.push(Ref ? new Ref(root) : { deref: () => root });
    scan(root);
    try {
      new win.MutationObserver((records) => { if (changed(records)) later(root); })
        .observe(root, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ['media'] });
    } catch (e) {}
  };
  const E = win.Element && win.Element.prototype;
  if (E && E.attachShadow) {
    const attach = E.attachShadow;
    E.attachShadow = function () { const root = attach.apply(this, arguments); watch(root); return root; };
  }
  if (win.document) watch(win.document);
  // matchMedia answers for the dashboard's window too, and says the text it was asked. A list a size change flips
  // fires `change`, as a resized window's would.
  const lists = [];
  const entries = new WeakMap();
  const mm = win.matchMedia;
  if (mm) win.matchMedia = function (q) {
    const f = fix(q);
    const list = mm.call(win, f);
    if (typeof q === 'string' && f !== q) {
      try {
        Object.defineProperty(list, 'media', { configurable: true, get: () => q });
        entries.set(list, { q, f, matches: list.matches, live: list });
        lists.push(Ref ? new Ref(list) : { deref: () => list });
      } catch (e) {}
    }
    return list;
  };
  const announce = (list, matches, q) => {
    try {
      const Ev = win.MediaQueryListEvent;
      const ev = typeof Ev === 'function' ? new Ev('change', { media: q, matches }) : Object.assign(new win.Event('change'), { media: q, matches });
      list.dispatchEvent(ev);
    } catch (e) {}
  };
  // The window is now w x h: every rule's list again from its own words, and the lists the answer flipped for.
  const resize = (w, h) => {
    if (!(w > 0) || !(h > 0) || (w === width && h === height)) return;
    width = w; height = h; gen++;
    for (let i = roots.length - 1; i >= 0; i--) {
      const root = roots[i].deref();
      if (root) scan(root); else roots.splice(i, 1);
    }
    let kept = 0;
    for (let i = 0; i < lists.length; i++) {
      const ref = lists[i];
      const list = ref.deref();
      const entry = list && entries.get(list);
      if (!entry) continue;
      lists[kept++] = ref;
      const f = fix(entry.q);
      if (f === entry.f) continue;
      entry.f = f;
      const now = mm.call(win, f);
      const was = entry.matches;
      entry.live = now;
      entry.matches = now.matches;
      try { Object.defineProperty(list, 'matches', { configurable: true, get: () => entry.live.matches }); } catch (e) {}
      if (now.matches !== was) announce(list, now.matches, entry.q);
    }
    lists.length = kept;
  };
  win.__vitroViewportResize = resize;
  fix.resize = resize;
  fix.lengths = lengths;
  return fix;
}
