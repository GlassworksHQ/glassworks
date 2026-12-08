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
  // the box that decides the slot: the run keeps its whole range.
  const showing = (el, r) => {
    let l = r.left, t = r.top, rt = r.right, b = r.bottom;
    for (let e = el; e && e.nodeType === 1; e = up(e)) {
      const es = getComputedStyle(e);
      if (es.overflowX !== 'visible') { const er = e.getBoundingClientRect(); l = Math.max(l, er.left); rt = Math.min(rt, er.right); }
      if (es.overflowY !== 'visible') { const er = e.getBoundingClientRect(); t = Math.max(t, er.top); b = Math.min(b, er.bottom); }
      if (e.localName === 'ha-card') break;
    }
    return { left: l, top: t, right: rt, bottom: b, width: Math.max(0, rt - l), height: Math.max(0, b - t) };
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
        if (!within(showing(box, r)) || !visible(box)) continue;
        const s = getComputedStyle(box);
        // HA cuts this text itself when an ancestor that hides its overflow is narrower than the text. Ancestors in
        // the flat tree: a slotted span's own parent never clips it, the slot's container in the shadow root does.
        let clipped = false;
        for (let e = box; e && e.nodeType === 1 && !clipped; e = up(e)) {
          const es = getComputedStyle(e);
          if (es.overflowX === 'visible' && es.textOverflow !== 'ellipsis') continue;
          // Overflow clips at the padding box; an ellipsis takes the place of what runs past the content box (an
          // entity row's name has 8 px of right padding, so it is cut 8 px before its edge).
          const er = e.getBoundingClientRect();
          const px = (v) => parseFloat(v) || 0;
          const inL = px(es.borderLeftWidth) + (es.textOverflow === 'ellipsis' ? px(es.paddingLeft) : 0);
          const inR = px(es.borderRightWidth) + (es.textOverflow === 'ellipsis' ? px(es.paddingRight) : 0);
          if (r.left < er.left + inL - 0.5 || r.right > er.right - inR + 0.5) clipped = true;
          if (e.localName === 'ha-card') break;
        }
        // Both values: an explicit false outweighs the bounds the comparison would otherwise guess from.
        out.push({ clipped,
          text, x: r.x + scrollX - slot.x, y: r.y + scrollY - slot.y, w: r.width, h: r.height,
          size: parseFloat(s.fontSize), weight: +s.fontWeight || 400, color: s.color, transform: s.textTransform,
        });
      } else if (n.nodeType === 1) {
        if (n.localName === 'style' || n.localName === 'script') continue;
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
