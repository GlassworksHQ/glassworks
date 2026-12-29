// Fast DOM-stub tests for pageProbe fixes: #4206 (0-ink RTL ellipsis), #4675 (vertical cut amount),
// #4025 (mid-scroll bubble-scroll animation hold), and #4767 (Energy viewport clipping + sticky footer covering).
import test from 'node:test';
import assert from 'node:assert/strict';
import { pageProbe, panelLayoutSettle } from '../lib/devicepage.mjs';

class FakeNode {
  constructor(children = []) {
    this.childNodes = children;
    this.children = children.filter((c) => c && c.nodeType === 1);
    for (const c of children) {
      if (c && typeof c === 'object') {
        c.parentNode = this;
        c.parentElement = this instanceof FakeEl ? this : null;
      }
    }
  }
  all() { return this.children.flatMap((c) => [c, ...c.all()]); }
  querySelectorAll(sel) {
    if (sel === '*') return this.all();
    return this.all().filter((e) => e.matches(sel));
  }
  querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
}

class FakeText {
  constructor(text, charRects) {
    this.nodeType = 3;
    this.textContent = text;
    this._charRects = charRects;
  }
}

class FakeEl extends FakeNode {
  constructor(localName, { shadow = null, children = [], rect = { x: 0, y: 0, width: 100, height: 40 }, style = {}, classes = [], props = {}, animations = [] } = {}) {
    super(children);
    this.nodeType = 1;
    this.localName = localName;
    this.classes = classes;
    this.classList = { contains: (c) => this.classes.includes(c) };
    this._rect = rect;
    this._computed = {
      display: 'block', visibility: 'visible', opacity: '1', position: 'static',
      overflow: 'visible', overflowX: 'visible', overflowY: 'visible',
      borderLeftWidth: '0px', borderRightWidth: '0px', borderTopWidth: '0px', borderBottomWidth: '0px',
      paddingLeft: '0px', paddingRight: '0px', paddingTop: '0px', paddingBottom: '0px',
      marginLeft: '0px', marginRight: '0px', marginTop: '0px', marginBottom: '0px',
      fontSize: '14px', fontWeight: '400', fontFamily: 'Roboto', lineHeight: '20px',
      color: 'rgb(255, 255, 255)', textTransform: 'none', direction: 'ltr',
      textOverflow: 'clip', webkitLineClamp: '', letterSpacing: 'normal',
      maskImage: 'none', webkitMaskImage: 'none', filter: 'none', backdropFilter: 'none',
      mixBlendMode: 'normal', transform: 'none', clip: 'auto', clipPath: 'none', zIndex: 'auto',
      getPropertyValue: (k) => (k === '-webkit-line-clamp' ? (style.webkitLineClamp || '') : ''),
      ...style,
    };
    this.style = {};
    this._animations = animations;
    this.shadowRoot = shadow ? Object.assign(new FakeNode(shadow), { host: this, getAnimations: () => animations }) : null;
    if (this.shadowRoot) {
      const mark = (n) => {
        if (!n._root) n._root = this.shadowRoot;
        if (n.children) for (const c of n.children) mark(c);
      };
      for (const c of shadow) mark(c);
    }
    Object.assign(this, props);
  }
  getBoundingClientRect() {
    const { x, y, width, height } = this._rect;
    return { x, y, left: x, top: y, width, height, right: x + width, bottom: y + height };
  }
  getRootNode() { return this._root || globalThis.document; }
  matches(sel) {
    return sel.split(',').map((s) => s.trim()).some((part) => {
      if (part.includes('>')) {
        const [p, c] = part.split('>').map((s) => s.trim());
        return this.matches(c) && Boolean(this.parentElement && this.parentElement.matches(p));
      }
      return part.startsWith('.') ? this.classes.includes(part.slice(1)) : part === this.localName;
    });
  }
}

function charRects(text, { x, y, w = 8, h = 16, rtl = false, lineAt = null } = {}) {
  return [...text].map((_, i) => {
    const line = lineAt ? lineAt(i) : 0;
    const col = lineAt ? i - (line > 0 ? text.indexOf(' ') + 1 : 0) : i;
    const left = rtl ? x - (col + 1) * w : x + col * w;
    const top = y + line * h;
    return { left, top, right: left + w, bottom: top + h, width: w, height: h };
  });
}

function withFakeDom(bodyChildren, { width = 810, height = 1200, animations = [] } = {}, fn) {
  const prev = {
    document: globalThis.document,
    window: globalThis.window,
    getComputedStyle: globalThis.getComputedStyle,
    innerWidth: globalThis.innerWidth,
    innerHeight: globalThis.innerHeight,
    scrollX: globalThis.scrollX,
    scrollY: globalThis.scrollY,
    customElements: globalThis.customElements,
    NodeFilter: globalThis.NodeFilter,
  };
  const body = new FakeEl('body', { children: bodyChildren, rect: { x: 0, y: 0, width, height } });
  const doc = {
    body,
    documentElement: { scrollWidth: width, scrollHeight: height },
    fonts: { ready: Promise.resolve() },
    getAnimations: () => animations,
    querySelectorAll: (s) => body.querySelectorAll(s),
    querySelector: (s) => body.querySelector(s),
    elementFromPoint: () => null,
    createTreeWalker: () => ({ nextNode: () => null }),
    createElement: () => {
      const span = new FakeEl('span', { rect: { x: 0, y: 0, width: 10, height: 16 } });
      span.firstChild = new FakeText('…', [{ left: 0, top: 0, right: 10, bottom: 16, width: 10, height: 16 }]);
      span.remove = () => {};
      return span;
    },
    createRange: () => ({
      _node: null, _s: 0, _e: 0,
      selectNodeContents(n) { this._node = n; this._s = 0; this._e = n.textContent.length; },
      setStart(n, s) { this._node = n; this._s = s; },
      setEnd(n, e) { this._node = n; this._e = e; },
      getClientRects() {
        const rs = (this._node?._charRects || []).slice(this._s, this._e);
        return rs.length ? rs : [];
      },
      getBoundingClientRect() {
        const rs = this.getClientRects();
        if (!rs.length) return { left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 };
        const left = Math.min(...rs.map((r) => r.left));
        const top = Math.min(...rs.map((r) => r.top));
        const right = Math.max(...rs.map((r) => r.right));
        const bottom = Math.max(...rs.map((r) => r.bottom));
        return { left, top, right, bottom, width: right - left, height: bottom - top };
      },
    }),
  };
  body.appendChild = () => {};
  globalThis.document = doc;
  globalThis.window = { devicePixelRatio: 1 };
  globalThis.getComputedStyle = (el, pseudo) => (pseudo ? { content: 'none', textTransform: 'none' } : el._computed);
  globalThis.innerWidth = width;
  globalThis.innerHeight = height;
  globalThis.scrollX = 0;
  globalThis.scrollY = 0;
  globalThis.customElements = { get: () => true };
  globalThis.NodeFilter = { SHOW_TEXT: 4 };
  return Promise.resolve().then(() => fn(doc)).finally(() => {
    for (const [k, v] of Object.entries(prev)) {
      if (v === undefined) delete globalThis[k];
      else globalThis[k] = v;
    }
  });
}

test('a panel stack needs layout in the changed properties even when it already says panel (#4541)', async () => {
  const stack = (name) => new FakeEl(name, { props: {
    constructor: { elementProperties: new Map([['layout', {}]]) },
    layout: 'panel',
    hasAttribute(attr) { return attr === 'ispanel' && this.panel; },
    requestUpdate(prop) {
      this.isUpdatePending = true;
      this.finish = () => {
        // HuiStackCard.update runs its toggleAttribute only for changedProperties.has("layout").
        if (prop === 'layout') this.panel = this.layout === 'panel';
        this.isUpdatePending = false;
      };
    },
  } });
  const card = new FakeEl('hui-card', { props: { layout: 'panel' } });
  const panel = new FakeEl('hui-panel-view', { shadow: [card] });
  await withFakeDom([panel], {}, () => {
    for (const name of ['hui-horizontal-stack-card', 'hui-vertical-stack-card', 'hui-grid-card']) {
      const el = stack(name);
      card.firstElementChild = el;
      assert.equal(panelLayoutSettle(), 1, 'including a replacement under the same hui-card');
      assert.equal(panelLayoutSettle(), 1, 'still drawing');
      el.finish();
      assert.equal(el.hasAttribute('ispanel'), true, name);
      assert.equal(panelLayoutSettle(), 0, 'no further redraw');
      el.panel = false;
      assert.equal(panelLayoutSettle(), 1, 'losing the attribute invalidates the previous draw');
      el.finish();
      assert.equal(el.hasAttribute('ispanel'), true);
    }
    const sankey = stack('hui-energy-sankey-card');
    card.firstElementChild = sankey;
    assert.equal(panelLayoutSettle(), 1);
    sankey.finish();
    assert.equal(panelLayoutSettle(), 0, 'other panel cards need no ispanel attribute');
  });
});

test('the horizontal panel stack stays one slot with the actual corners of both surfaces (#4541)', async () => {
  const child = (radius) => {
    const style = Object.fromEntries(['TopLeft', 'TopRight', 'BottomRight', 'BottomLeft'].map((c) => [`border${c}Radius`, radius]));
    const inner = new FakeEl('hui-entities-card', { shadow: [new FakeEl('ha-card', { style })] });
    return new FakeEl('hui-card', { children: [inner], props: { firstElementChild: inner } });
  };
  const stack = new FakeEl('hui-horizontal-stack-card', {
    shadow: [new FakeEl('div', { children: [child('12px'), child('0px')] })],
    props: { hasAttribute: (attr) => attr === 'ispanel' },
  });
  const card = new FakeEl('hui-card', { children: [stack], props: { layout: 'panel' } });
  const view = new FakeEl('hui-panel-view', { shadow: [card] });
  await withFakeDom([view], {}, async () => {
    const read = async () => (await pageProbe({}, () => [card])).slots;
    const slots = await read();
    assert.equal(slots.length, 1);
    assert.deepEqual(slots[0].corners, [12, 12, 12, 12, 0, 0, 0, 0], 'no radius substituted for a square card');
    stack.hasAttribute = () => false;
    assert.equal((await read())[0].corners, undefined, 'an unreflected layout cannot supply a reference');
    card.layout = undefined;
    assert.equal((await read())[0].corners, undefined, 'other views keep their stack as before');
  });
});

test('0 px wide RTL clamped box reports no invisible ellipsis, while a visible narrow box still reports its ellipsis (#4206)', async () => {
  const mkSection = (boxW, charX) => {
    const txt = new FakeText('Long name', charRects('Long name', { x: charX, y: 10, rtl: true, lineAt: (i) => (i > 4 ? 1 : 0) }));
    const box = new FakeEl('div', {
      children: [txt],
      rect: { x: 50, y: 10, width: boxW, height: 32 },
      style: { direction: 'rtl', overflow: 'hidden', overflowX: 'hidden', overflowY: 'hidden', webkitLineClamp: '1', textOverflow: 'ellipsis' },
    });
    const card = new FakeEl('ha-card', { children: [box], rect: { x: 0, y: 0, width: 70, height: 50 } });
    const cell = new FakeEl('div', { classes: ['card'], children: [new FakeEl('hui-card', { children: [card], rect: { x: 0, y: 0, width: 70, height: 50 } })], rect: { x: 0, y: 0, width: 70, height: 50 } });
    return new FakeEl('hui-grid-section', { shadow: [new FakeEl('div', { classes: ['container'], children: [cell], rect: { x: 0, y: 0, width: 70, height: 50 } })], rect: { x: 0, y: 0, width: 70, height: 50 } });
  };
  await withFakeDom([mkSection(0, 50)], {}, async () => {
    const out = await pageProbe({});
    assert.deepEqual(out.texts, [], '0 px clip must emit no lone ellipsis');
  });
  await withFakeDom([mkSection(12, 62)], {}, async () => {
    const out = await pageProbe({});
    assert.equal(out.texts.length, 1);
    assert.equal(out.texts[0].visible, '…');
    assert.equal(out.texts[0].ellipsized, true);
  });
});

test('a vertically clipped one-line text reports cut and its cutTop / cutBottom in CSS px (#4675)', async () => {
  const txt = new FakeText('7', charRects('7', { x: 20, y: 14, w: 10, h: 18 })); // top=14, bottom=32
  const scroller = new FakeEl('div', {
    children: [txt],
    rect: { x: 0, y: 20, width: 100, height: 80 }, // clip.t=20 -> cutTop=6 (> 14/5=2.8)
    style: { overflow: 'hidden', overflowX: 'hidden', overflowY: 'hidden', fontSize: '14px' },
  });
  const card = new FakeEl('ha-card', { children: [scroller], rect: { x: 0, y: 0, width: 100, height: 100 } });
  const cell = new FakeEl('div', { classes: ['card'], children: [new FakeEl('hui-card', { children: [card], rect: { x: 0, y: 0, width: 100, height: 100 } })], rect: { x: 0, y: 0, width: 100, height: 100 } });
  const sec = new FakeEl('hui-grid-section', { shadow: [new FakeEl('div', { classes: ['container'], children: [cell], rect: { x: 0, y: 0, width: 100, height: 100 } })], rect: { x: 0, y: 0, width: 100, height: 100 } });
  await withFakeDom([sec], {}, async () => {
    const out = await pageProbe({});
    assert.equal(out.texts.length, 1);
    assert.equal(out.texts[0].cut, true);
    assert.equal(out.texts[0].cutTop, 6);
    assert.equal(out.texts[0].cutBottom, undefined);
  });
});

test('Energy panel clips texts at the viewport bottom and covers texts behind its sticky date footer (#4767)', async () => {
  const visibleRow = new FakeEl('span', { children: [new FakeText('Totals', charRects('Totals', { x: 40, y: 500, h: 16 }))], rect: { x: 40, y: 500, width: 60, height: 16 } });
  const straddlingRow = new FakeEl('span', { children: [new FakeText('Half', charRects('Half', { x: 200, y: 1122, h: 20 }))], rect: { x: 200, y: 1122, width: 50, height: 20 } }); // center y=1132 (< 1135), bottom=1142 (> 1135 -> cutBottom=7)
  const behindFooter = new FakeEl('span', { children: [new FakeText('Grid export', charRects('Grid export', { x: 200, y: 1145, h: 16 }))], rect: { x: 200, y: 1145, width: 90, height: 16 } });
  const belowViewport = new FakeEl('span', { children: [new FakeText('Net exported', charRects('Net exported', { x: 40, y: 1250, h: 16 }))], rect: { x: 40, y: 1250, width: 100, height: 16 } });
  const footerText = new FakeEl('span', { children: [new FakeText('Today', charRects('Today', { x: 300, y: 1150, h: 16 }))], rect: { x: 300, y: 1150, width: 50, height: 16 } });
  const dateCard = new FakeEl('hui-energy-date-selection-card', { children: [footerText], rect: { x: 105, y: 1135, width: 600, height: 55 } });
  const footerCell = new FakeEl('div', { classes: ['card'], children: [new FakeEl('hui-card', { children: [dateCard], rect: { x: 105, y: 1135, width: 600, height: 55 } })], rect: { x: 105, y: 1135, width: 600, height: 55 } });
  const footerContainer = new FakeEl('div', { classes: ['container'], children: [footerCell], rect: { x: 105, y: 1135, width: 600, height: 55 } });
  const viewFooter = new FakeEl('hui-view-footer', { shadow: [footerContainer], rect: { x: 105, y: 1135, width: 600, height: 55 } });
  const energyCard = new FakeEl('ha-card', { children: [visibleRow, straddlingRow, behindFooter, belowViewport], rect: { x: 0, y: 0, width: 810, height: 1500 } });
  const panel = new FakeEl('ha-panel-energy', { shadow: [energyCard, viewFooter], rect: { x: 0, y: 0, width: 810, height: 1200 } });
  await withFakeDom([panel], { width: 810, height: 1200 }, async () => {
    const out = await pageProbe({ panel: '/energy', panelInfo: { el: panel, pending: 0 } });
    assert.deepEqual(out.texts.map((t) => t.visible), ['Totals', 'Half', 'Today']);
    const half = out.texts.find((t) => t.visible === 'Half');
    assert.equal(half.cut, true);
    assert.equal(half.cutBottom, 7);
    assert.ok(out.regions.some((r) => r.name === 'view-footer'));
  });
});

test('freeze with marqueeMs pauses bubble-scroll at that offset while cancelling other loops (#4025)', async () => {
  const mkAnim = (name, duration = 0) => ({
    animationName: name,
    effect: { getComputedTiming: () => ({ iterations: Infinity, duration }) },
    paused: false, cancelled: false, currentTime: 0,
    pause() { this.paused = true; },
    cancel() { this.cancelled = true; },
    finish() {},
  });
  // Holds at the raw marqueeMs offset so HA and Vitro match Bubble's actual animationDuration (#4025).
  const scroll = mkAnim('bubble-scroll', 12500);
  const pulse = mkAnim('pulse');
  await withFakeDom([], { animations: [scroll, pulse] }, async () => {
    await pageProbe({ freeze: true, marqueeMs: 3500 });
    assert.equal(scroll.paused, true);
    assert.equal(scroll.cancelled, false);
    assert.equal(scroll.currentTime, 3500);
    assert.equal(pulse.cancelled, true);
  });
  const scroll0 = mkAnim('bubble-scroll');
  await withFakeDom([], { animations: [scroll0] }, async () => {
    await pageProbe({ freeze: true });
    assert.equal(scroll0.cancelled, true);
    assert.equal(scroll0.paused, false);
  });
});
