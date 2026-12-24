// What a card slot shows as text in HA's page, read by capture.mjs for each reference: every visible text run in the
// slot, with its box and font, relative to the slot (CSS px). `slotTexts` runs in the page (Playwright's
// page.evaluate), so it uses nothing from outside its own body.
//
// Touches: nothing; it reads the page it runs in.

/** Runs in the page: the text a slot shows, with its box and font, relative to the slot (CSS px). */
export const slotTexts = (slot) => {
  const out = [];
  // The element that lays [e] out: the <slot> it is assigned to (its box sits in the shadow root's flat tree, where
  // Mushroom's `.primary` cuts the line with an ellipsis), else its parent, else its shadow root's host.
  const up = (e) => e.assignedSlot || e.parentElement || (e.getRootNode && e.getRootNode().host);
  // More than a pixel inside the slot: a run that only touches it is the next card's (an ellipsized name whose box ends
  // a fraction of a pixel past the next card's edge), and ParityReference.texts drops such a run from older references.
  const within = (r) => r.width > 0 && r.height > 0 && r.right > slot.x - scrollX + 1 && r.left < slot.x - scrollX + slot.w - 1 && r.bottom > slot.y - scrollY + 1 && r.top < slot.y - scrollY + slot.h - 1;
  // The part of [r] its card lets show: the range of a text HA cuts measures the whole text, past the ancestors that
  // clip it (a tile's ellipsized name runs into the next tile's slot), so a slot is judged by what shows of it. Only
  // the box that decides the slot: the run keeps its whole range. Down, an ancestor clips at its padding edge, inside its
  // border (#2987: a line in a box's bottom border doesn't show), as devicepage.mjs cuts it.
  // An element in the top layer (an open popover, a modal dialog: HA's pickers, its bottom sheet) is drawn over the
  // page, past every ancestor's overflow: no ancestor above it clips what it holds.
  const topLayer = (e) => { try { return e.matches(':popover-open') || e.matches(':modal'); } catch { return false; } };
  // client* is in layout px, but the origin is in viewport px. Only take a rendered/layout
  // ratio on scaled axes: offsetWidth rounds even when the box has a fractional CSS width.
  // null means the nearest scroller cannot be represented, so don't claim an outer one.
  const renderedScale = (el, rect) => {
    if (!el.offsetWidth || !el.offsetHeight) return null;
    // Compose the two edge directions, from the scroller out. Translation and transform
    // origins only move the box (already in rect). Perspective leaves the z=0 plane alone.
    const edges = new DOMMatrix();
    for (let e = el; e && e.nodeType === 1; e = up(e)) {
      const style = getComputedStyle(e);
      if (style.transform !== 'none') {
        const transform = new DOMMatrixReadOnly(style.transform);
        if (!transform.is2D) return null;
        edges.preMultiplySelf(transform);
      }
      if (style.scale !== 'none') {
        const [x, y = x] = style.scale.split(' ').map(Number);
        edges.preMultiplySelf(new DOMMatrix().scaleSelf(x, y));
      }
      if (style.rotate !== 'none') {
        // Computed planar rotations are in degrees. A nonzero x/y axis tilts out of the plane.
        const fields = style.rotate.split(' ');
        const degrees = parseFloat(fields.pop()) % 360;
        if (degrees && fields.length) return null;
        if (degrees) edges.preMultiplySelf(new DOMMatrix().rotateSelf(degrees));
      }
      // A third translate component moves the plane in depth. Spaces in calc() belong to one component.
      if (style.translate !== 'none' && style.translate.replace(/\([^)]*\)/g, '').split(' ').length > 2) return null;
      if (topLayer(e)) break;
    }
    // Computed matrices round their coefficients, even for rotations that cancel.
    const nearZero = (v) => Math.abs(v) < 1e-6;
    if (!nearZero(edges.b) || !nearZero(edges.c) || edges.a <= 0 || edges.d <= 0) return null;
    const sx = nearZero(edges.a - 1) ? 1 : rect.width / el.offsetWidth;
    const sy = nearZero(edges.d - 1) ? 1 : rect.height / el.offsetHeight;
    return { sx, sy };
  };
  const scales = new WeakMap();
  const scaleOf = (el, rect) => {
    if (!scales.has(el)) scales.set(el, renderedScale(el, rect));
    return scales.get(el);
  };
  const showing = (el, r) => {
    let l = r.left, t = r.top, rt = r.right, b = r.bottom, scroll;
    let pinned = false;
    for (let e = el; e && e.nodeType === 1; e = up(e)) {
      const es = getComputedStyle(e);
      if (es.position === 'sticky' || es.position === 'fixed') pinned = true;
      if (es.overflowX !== 'visible') { const er = e.getBoundingClientRect(); l = Math.max(l, er.left); rt = Math.min(rt, er.right); }
      if (es.overflowY !== 'visible') {
        const er = e.getBoundingClientRect();
        // A sticky footer can cover part of HA's scroller. Keep the nearest scrollport in slot
        // coordinates so a sibling at the same height cannot claim content behind the footer.
        if (scroll === undefined && !pinned && ['auto', 'scroll'].includes(es.overflowY) && e.scrollHeight > e.clientHeight) {
          const scale = scaleOf(e, er);
          scroll = scale && { x: er.left + e.clientLeft * scale.sx + scrollX - slot.x,
            y: er.top + e.clientTop * scale.sy + scrollY - slot.y, w: e.clientWidth * scale.sx, h: e.clientHeight * scale.sy };
        }
        const top = parseFloat(es.borderTopWidth) || 0, bottom = parseFloat(es.borderBottomWidth) || 0;
        const sy = top || bottom ? scaleOf(e, er)?.sy ?? 1 : 1;
        t = Math.max(t, er.top + top * sy);
        b = Math.min(b, er.bottom - bottom * sy);
      }
      if (e.localName === 'ha-card' || topLayer(e)) break;
    }
    return { scroll, left: l, top: t, right: rt, bottom: b, width: Math.max(0, rt - l), height: Math.max(0, b - t) };
  };
  const visible = (el) => {
    for (let e = el; e && e.nodeType === 1; e = up(e)) {
      const s = getComputedStyle(e);
      if (s.display === 'none' || s.visibility === 'hidden' || +s.opacity === 0) return false;
      // Visually hidden, for screen readers only (HA's select keeps its "Option" label this way): a 1x1 or
      // fully clipped box. Its text range still measures full size, so the element itself is what tells.
      if (e.classList.contains('visually-hidden') || e.classList.contains('sr-only')) return false;
      if (/^rect\(0(px)?,? 0(px)?,? 0(px)?,? 0(px)?\)$/.test(s.clip) || /^inset\((50|100)%\)$/.test(s.clipPath)) return false;
      const r = e.getBoundingClientRect();
      if (r.width <= 1 && r.height <= 1 && s.overflow !== 'visible') return false;
    }
    return true;
  };
  // What an <input> box shows (#1814): its value is no text node, yet HA's number boxes (a number row's box, the
  // input_number More Info) and a timer's hh/mm/ss fields show it as text, and Vitro draws it as text. The value alone:
  // HA's text field draws a unit as its own suffix element after the box (`°C`), which the walk reads as its own run,
  // right after this one. Only boxes that show their value as typed: not a checkbox, slider or password, and not a
  // placeholder (an empty box shows no value), and not a value drawn in a transparent color. Measured with the box's
  // own font, placed by its alignment within the box's text area, and vertically centered as Chromium centers an
  // input's line. A <textarea> isn't read: no corpus case shows one.
  const TEXT_INPUTS = new Set(['text', 'number', 'search', 'tel', 'url', 'email']);
  const clear = (c) => !c || c === 'transparent' || /^rgba\(.*,\s*0\)$/.test(c);
  let measure;
  const widthOf = (text, s) => measure.measureText(text).width + (parseFloat(s.letterSpacing) || 0) * text.length;
  // The width of the box's text area: its content box less what Chromium draws beside the text inside the box, at its
  // end (a number box's spin button, 15 px with Chromium's own; a search box's clear button). That lives in the box's
  // user-agent shadow root, out of the page's reach, so it's read off how far the box scrolls with a value wider than
  // itself; then the value and scroll go back as they were (a value set from script fires no event).
  const textArea = (n, s, contentW) => {
    const value = n.value, scroll = n.scrollLeft;
    const wide = '9'.repeat(Math.ceil(contentW / Math.max(1, widthOf('9', s))) + 8);
    n.value = wide;
    n.scrollLeft = 1e7;
    const max = n.scrollLeft;
    n.value = value;
    n.scrollLeft = scroll;
    // scrollLeft is whole pixels, and so is the button: round what it takes.
    return Math.max(0, contentW - Math.max(0, Math.round(contentW - (widthOf(wide, s) - max))));
  };
  const inputRun = (n) => {
    if (!TEXT_INPUTS.has(n.type)) return null;
    const value = String(n.value ?? '');
    const text = value.replace(/\s+/g, ' ').trim();
    if (!text || !visible(n)) return null;
    const s = getComputedStyle(n);
    if (clear(s.color) || clear(s.webkitTextFillColor || s.color)) return null;
    const px = (v) => parseFloat(v) || 0;
    const b = n.getBoundingClientRect();
    const rtl = s.direction === 'rtl';
    let left = b.left + px(s.borderLeftWidth) + px(s.paddingLeft), right = b.right - px(s.borderRightWidth) - px(s.paddingRight);
    const top = b.top + px(s.borderTopWidth) + px(s.paddingTop), bottom = b.bottom - px(s.borderBottomWidth) - px(s.paddingBottom);
    measure = measure || document.createElement('canvas').getContext('2d');
    measure.font = s.font || `${s.fontStyle} ${s.fontWeight} ${s.fontSize} ${s.fontFamily}`;
    const area = textArea(n, s, right - left);
    if (rtl) left = right - area; else right = left + area;
    // Measured as it draws: a text-transform changes the glyphs (the run keeps the value and records the transform).
    const drawn = s.textTransform === 'uppercase' ? value.toUpperCase() : s.textTransform === 'lowercase' ? value.toLowerCase()
      : s.textTransform === 'capitalize' ? value.replace(/(^|\s)(\p{L})/gu, (_, a, c) => a + c.toUpperCase()) : value;
    const m = measure.measureText(drawn);
    // Match the normalized words, but place them using all the spaces the editor draws. Android's
    // matched range includes internal spaces and excludes the spaces before and after the words.
    const full = widthOf(drawn, s);
    const w = widthOf(drawn.trim(), s);
    const inset = full - widthOf(rtl ? drawn.trimEnd() : drawn.trimStart(), s);
    const h = (m.fontBoundingBoxAscent + m.fontBoundingBoxDescent) || px(s.fontSize);
    const align = s.textAlign === 'end' ? (rtl ? 'left' : 'right') : s.textAlign === 'start' ? (rtl ? 'right' : 'left') : s.textAlign;
    const x = inset + (align === 'right' ? right - full : align === 'center' ? (left + right - full) / 2 : left - n.scrollLeft);
    const y = (top + bottom - h) / 2;
    const r = { left: x, top: y, right: x + w, bottom: y + h, width: w, height: h };
    const shows = showing(n, r);
    if (!within(shows)) return null;
    // Cut by its own text area, or by an ancestor that hides its overflow (what shows of it is narrower than it).
    return { clipped: x < left - 0.5 || x + w > right + 0.5 || shows.left > r.left + 0.5 || shows.right < r.right - 0.5,
      ...(shows.scroll ? { scroll: shows.scroll } : {}), text, x: x + scrollX - slot.x, y: y + scrollY - slot.y, w, h,
      size: px(s.fontSize), weight: +s.fontWeight || 400, color: s.color, transform: s.textTransform,
    };
  };
  // #2589: where each later line of a wrapped run starts, as offsets into its whitespace-collapsed text (the run's
  // `text`), so the host can tell a different break or line count from a match, and the least distance between two of
  // its lines (`pitch`): a line an inline icon, a larger span or a fallback font's glyph makes taller only moves its
  // neighbours further away, so the least is the run's own spacing. Only a range that takes more than one line box is
  // read character by character; a one-line run returns no breaks. Where white-space keeps newlines (pre, pre-wrap,
  // pre-line, break-spaces), each one in a run starts a line, a blank one too: the glyph after n of them is n lines
  // down, its offset recorded n times (as Vitro's layout starts a line at each), and the gap to it n lines'.
  // #2987: and how many of its lines show (`shown`) where its ancestors cut it vertically (a line clamp, a max-height
  // that hides its overflow): [vis] is what `showing` leaves of its range, and a line shows when more than half a pixel
  // of one of its glyphs does, measured across what of the glyph [vis] leaves (the host's rule for Vitro's lines).
  // A wrapped run none of whose glyphs shows is `hidden`: its range can pass the slot from between two rows of glyphs. The count runs from the first line, hidden ones above too, to the last that shows, and is
  // only taken when a line after that is hidden: a text whose last line shows records none, cut from above or not.
  // #2997: and where a line clamp's ellipsis cuts the last line that shows (`cut`, an offset into the collapsed text,
  // in UTF-16 units as the host's): after the last glyph the ellipsis leaves showing. Chromium lays a clamped line out
  // whole and again cut where the ellipsis takes over, so a glyph left showing has a box in both, two, and one under the
  // ellipsis only the whole line's (texts.e2e.test.mjs pins it). A line that fits whole before its ellipsis has no glyph
  // with two: its cut is after its last glyph, where the text's block clamps its lines (-webkit-line-clamp) and that
  // line is the clamp's last, the next one starting at or past the block's content bottom. A line an ancestor hides the
  // clamp's ellipsis line under isn't one (Codacy r4979386606). A max-height that hides its overflow draws no ellipsis:
  // no cut.
  // The bottom of the clamping block's content box, in the page's px, or null where the text's block doesn't clamp.
  const clampBottom = (e) => {
    for (; e && e.nodeType === 1; e = up(e)) {
      const es = getComputedStyle(e);
      if (/^(inline|contents)/.test(es.display)) continue;
      if (!es.webkitLineClamp || es.webkitLineClamp === 'none') return null;
      return e.getBoundingClientRect().bottom - (parseFloat(es.paddingBottom) || 0) - (parseFloat(es.borderBottomWidth) || 0);
    }
    return null;
  };
  const lineBreaks = (n, raw, range, s, vis, box) => {
    if ([...range.getClientRects()].filter((b) => b.width > 0 && b.height > 0).length < 2) return { breaks: [] };
    const out = [];
    let pitch = null;
    const one = document.createRange();
    const keepsNewlines = /^(pre|pre-wrap|pre-line|break-spaces)$/.test(s.whiteSpace) ||
      /^(preserve|preserve-breaks|break-spaces)$/.test(s.whiteSpaceCollapse || '');
    let k = -1, space = true, top = null, newlines = 0;
    // The last line one of whose glyphs shows; on each line, its first glyph's top, its last glyph and the last one with
    // two boxes.
    let last = -1;
    const tops = [], ends = [], kept = [];
    const shows = (b) => Math.min(b.bottom, vis.bottom) - Math.max(b.top, vis.top) > 0.5;
    for (let i = raw.length - raw.trimStart().length, end = raw.trimEnd().length; i < end; i++) {
      // A run of whitespace is one space in the collapsed text.
      if (/\s/.test(raw[i])) {
        if (!space) { k++; space = true; }
        if (keepsNewlines && raw[i] === '\n') newlines++;
        continue;
      }
      k++; space = false;
      const lines = Math.max(1, newlines);
      newlines = 0;
      one.setStart(n, i); one.setEnd(n, i + 1);
      const boxes = [...one.getClientRects()].filter((x) => x.height > 0);
      const b = boxes[0];
      if (!b) continue;
      // A new line is any move down: a text node's characters on one line share its line box's top, and lines closer
      // than their glyphs are tall (a 4 px line-height under 16 px glyphs) still move it, by less than half a glyph.
      if (top !== null && b.top > top + 0.5) {
        const gap = (b.top - top) / lines;
        pitch = pitch === null ? gap : Math.min(pitch, gap);
        for (let j = 0; j < lines; j++) out.push(k);
      }
      top = b.top;
      // The line this glyph is on: as many as the line starts before it.
      if (shows(b)) last = out.length;
      tops[out.length] ??= b.top;
      ends[out.length] = k;
      if (boxes.length > 1) kept[out.length] = k;
    }
    const shown = last >= 0 && last < out.length ? last + 1 : null;
    const clampLine = () => { const bottom = clampBottom(box); return bottom !== null && tops[last + 1] >= bottom - 0.5; };
    const end = shown === null ? undefined : (kept[last] ?? (clampLine() ? ends[last] : undefined));
    return { breaks: out, pitch, shown, cut: end === undefined ? null : end + 1, hidden: out.length > 0 && last < 0 };
  };
  // The displays whose box lays its own inline content out in lines, where `text-overflow` applies.
  const BLOCK_CONTAINER = /^(block|inline-block|flow-root|list-item|table-cell|table-caption)$/;
  // #3013: where an ellipsis cuts a one-line run (`cut`, as #2997's for a clamp's last line): after the last glyph it
  // leaves showing, an offset into the collapsed text. Chromium lays an ellipsized line out whole and again cut, as it
  // does a clamped one, so a glyph left showing has a box in both (texts.e2e.test.mjs pins it); none: only the "…" shows.
  const oneLineCut = (n, raw) => {
    const one = document.createRange();
    let k = -1, space = true, last = -1;
    for (let i = raw.length - raw.trimStart().length, end = raw.trimEnd().length; i < end; i++) {
      if (/\s/.test(raw[i])) {
        if (!space) { k++; space = true; }
        continue;
      }
      k++; space = false;
      one.setStart(n, i); one.setEnd(n, i + 1);
      if ([...one.getClientRects()].filter((x) => x.height > 0).length > 1) last = k;
    }
    return last + 1;
  };
  // HA's own line height for a wrapped run (#2589), so the host counts its lines without Vitro's: the computed
  // `line-height` in CSS px, which a taller line next to it doesn't change, or for `normal` (a font's own spacing, which
  // getComputedStyle doesn't resolve) the least distance between two of its lines.
  const lineHeight = (s, pitch) => (s.lineHeight.endsWith('px') ? parseFloat(s.lineHeight) : pitch);
  const walk = (root) => {
    for (const n of root.childNodes) {
      if (n.nodeType === 3) {
        const text = n.textContent.replace(/\s+/g, ' ').trim();
        // A text node can be slotted itself, or sit directly under a ShadowRoot (<ha-attribute-value>, <hui-timestamp-display>).
        const box = n.assignedSlot || n.parentElement || (n.getRootNode && n.getRootNode().host);
        if (!text || !box) continue;
        // The run's box from its first to its last non-space character: a leading space (" text." after a <b>) would
        // start HA's box a space before Vitro's, which measures from the text.
        const raw = n.textContent;
        const range = document.createRange();
        range.setStart(n, raw.length - raw.trimStart().length);
        range.setEnd(n, raw.trimEnd().length);
        const r = range.getBoundingClientRect();
        const vis = showing(box, r);
        if (!within(vis) || !visible(box)) continue;
        const s = getComputedStyle(box);
        // HA cuts this text itself when an ancestor that hides its overflow is narrower than the text. Ancestors in
        // the flat tree: a slotted span's own parent never clips it, the slot's container in the shadow root does.
        // Across only: a text cut vertically keeps its position and says how many lines show (`shown`, #2987).
        let clipped = false;
        // Whether what cuts it across is an ellipsis (#3013). Chromium draws one only where the run's own block container
        // clips it (overflow not visible), on a line that may wrap too: a word wider than the line has nowhere to break
        // (a state badge's "Temperat…"). `text-overflow` isn't inherited, so neither an
        // element that overflows visibly, nor a flex or grid container (its text sits in an anonymous item), nor a block
        // around the run's own block draws one.
        let ellipsis = false;
        // Whether `e` holds the run's line boxes: only inline elements (or `display: contents`, as a slot) between them.
        let own = true;
        for (let e = box; e && e.nodeType === 1 && !clipped; e = up(e)) {
          const es = getComputedStyle(e);
          const holds = own;
          own = own && /^(inline|contents)$/.test(es.display);
          // An element that overflows visibly clips nothing, whatever its `text-overflow` asks for (#3173).
          if (es.overflowX === 'visible') {
            // A top-layer element that doesn't clip still ends the walk: nothing under it cuts what it holds.
            if (topLayer(e)) break;
            continue;
          }
          // Overflow clips at the padding box; an ellipsis takes the place of what runs past the content box (an
          // entity row's name has 8 px of right padding, so it is cut 8 px before its edge).
          const er = e.getBoundingClientRect();
          const px = (v) => parseFloat(v) || 0;
          const inL = px(es.borderLeftWidth) + (es.textOverflow === 'ellipsis' ? px(es.paddingLeft) : 0);
          const inR = px(es.borderRightWidth) + (es.textOverflow === 'ellipsis' ? px(es.paddingRight) : 0);
          if (r.left < er.left + inL - 0.5 || r.right > er.right - inR + 0.5) {
            clipped = true;
            ellipsis = holds && BLOCK_CONTAINER.test(es.display) && es.textOverflow === 'ellipsis' && es.overflowX !== 'visible';
          }
          if (e.localName === 'ha-card' || topLayer(e)) break;
        }
        const { breaks, pitch, shown, cut, hidden } = lineBreaks(n, raw, range, s, vis, box);
        if (hidden) continue;
        // Both values: an explicit false outweighs the bounds the comparison would otherwise guess from.
        out.push({ clipped, ...(vis.scroll ? { scroll: vis.scroll } : {}),
          text, x: r.x + scrollX - slot.x, y: r.y + scrollY - slot.y, w: r.width, h: r.height,
          size: parseFloat(s.fontSize), weight: +s.fontWeight || 400, color: s.color, transform: s.textTransform,
          ...(breaks.length ? { breaks, lh: lineHeight(s, pitch), ...(shown ? { shown, ...(cut !== null ? { cut } : {}) } : {}) } : {}),
          ...(!breaks.length && clipped && ellipsis ? { cut: oneLineCut(n, raw) } : {}),
        });
      } else if (n.nodeType === 1) {
        if (n.localName === 'style' || n.localName === 'script') continue;
        if (n.localName === 'input') { const run = inputRun(n); if (run) out.push(run); continue; }
        if (n.shadowRoot) walk(n.shadowRoot);
        walk(n);
      }
    }
  };
  // A More Info case (#885) reads the dialog's own text only: the card under its scrim isn't in the reference.
  if (slot.scope === 'more-info') {
    const find = (root) => { for (const e of root.querySelectorAll('*')) { if (e.localName === 'ha-more-info-dialog') return e; if (e.shadowRoot) { const f = find(e.shadowRoot); if (f) return f; } } return null; };
    const dialog = find(document);
    if (dialog && dialog.shadowRoot) walk(dialog.shadowRoot);
  } else {
    walk(document.body);
  }
  return out.slice(0, 300);
};
