// The device run's web probe on a Sections view with a header card (#2259, lib/devicepage.mjs `pageProbe`):
// verifies that `hui-view-header`'s `.heading` card is emitted both as slot 0 (section -1, ahead of section
// cards in document order) and as a named `view-header` chrome region with color checking, while hidden headers
// and badges-only headers emit neither.
import test from 'node:test';
import assert from 'node:assert/strict';
import { pageProbe } from '../lib/devicepage.mjs';

class FakeNode {
  constructor(children = []) {
    this.childNodes = children;
    this.children = children;
    for (const c of children) {
      if (c && typeof c === 'object') c.parentElement = this instanceof FakeEl ? this : null;
    }
  }
  all() { return this.children.flatMap((c) => (c instanceof FakeEl ? [c, ...c.all()] : [])); }
  querySelectorAll(sel) {
    if (sel === '*') return this.all();
    return this.all().filter((e) => e.matches(sel));
  }
  querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
}

class FakeEl extends FakeNode {
  constructor(localName, { shadow = null, children = [], rect = { x: 0, y: 0, width: 100, height: 40 }, classes = [], props = {} } = {}) {
    super(children);
    this.nodeType = 1;
    this.localName = localName;
    this.classes = classes;
    this.classList = { contains: (c) => this.classes.includes(c) };
    this._rect = rect;
    this.style = {};
    this.shadowRoot = shadow ? Object.assign(new FakeNode(shadow), { host: this }) : null;
    Object.assign(this, props);
  }
  getBoundingClientRect() {
    const dx = parseFloat(this.style.left) || 0;
    const dy = parseFloat(this.style.top) || 0;
    const x = this._rect.x + dx;
    const y = this._rect.y + dy;
    return { x, y, left: x, top: y, width: this._rect.width, height: this._rect.height, right: x + this._rect.width, bottom: y + this._rect.height };
  }
  getRootNode() { return this._root || globalThis.document; }
  matches(sel) {
    return sel.split(',').map((s) => s.trim()).some((part) => {
      if (part.includes('>')) {
        const [p, c] = part.split('>').map((s) => s.trim());
        return this.matches(c) && Boolean(this.parentElement && this.parentElement.matches(p));
      }
      if (part.includes(' ')) {
        const [outer, inner] = part.split(' ');
        if (!this.matches(inner)) return false;
        for (let e = this.parentElement; e; e = e.parentElement) if (e.matches(outer)) return true;
        return false;
      }
      return part.startsWith('.') ? this.classes.includes(part.slice(1)) : part === this.localName;
    });
  }
}

function setupSectionsView({ headerRect = { x: 32, y: 24, width: 700, height: 36 }, headerHidden = false, withHeading = true } = {}) {
  const mdCard = new FakeEl('hui-markdown-card', { rect: headerRect });
  const headerHuiCard = new FakeEl('hui-card', { children: [mdCard], rect: headerRect, props: { hidden: headerHidden } });
  const headingDiv = new FakeEl('div', {
    classes: ['heading'],
    children: [headerHuiCard],
    rect: headerHidden ? { x: 0, y: 0, width: 0, height: 0 } : headerRect,
  });
  const headerShadow = withHeading ? [headingDiv] : [new FakeEl('div', { classes: ['badges'], rect: { x: 32, y: 24, width: 200, height: 36 } })];
  const viewHeader = new FakeEl('hui-view-header', { shadow: headerShadow, rect: { x: 32, y: 24, width: 700, height: 36 } });

  const tileCard = new FakeEl('hui-tile-card', { rect: { x: 32, y: 84, width: 246, height: 56 } });
  const sectionHuiCard = new FakeEl('hui-card', { children: [tileCard], rect: { x: 32, y: 84, width: 246, height: 56 } });
  const cardCell = new FakeEl('div', { classes: ['card'], children: [sectionHuiCard], rect: { x: 32, y: 84, width: 246, height: 56 } });
  const container = new FakeEl('div', { classes: ['container'], children: [cardCell], rect: { x: 32, y: 84, width: 500, height: 56 } });
  const section = new FakeEl('hui-grid-section', { shadow: [container], rect: { x: 32, y: 84, width: 500, height: 56 } });
  const sectionsView = new FakeEl('hui-sections-view', { shadow: [viewHeader, section], rect: { x: 0, y: 0, width: 1080, height: 800 } });
  const ha = new FakeEl('home-assistant', { props: { hass: { themes: { darkMode: true } } } });

  const body = new FakeEl('body', { children: [ha, sectionsView] });
  const docEl = new FakeEl('html', { children: [body], props: { scrollWidth: 1080, scrollHeight: 800 } });
  globalThis.document = Object.assign(new FakeNode([docEl]), {
    body,
    documentElement: docEl,
    createTreeWalker: () => ({ nextNode: () => null }),
  });
  globalThis.window = { devicePixelRatio: 1.5, innerWidth: 1080, innerHeight: 800, scrollX: 0, scrollY: 0 };
  globalThis.innerWidth = 1080;
  globalThis.innerHeight = 800;
  globalThis.scrollX = 0;
  globalThis.scrollY = 0;
  globalThis.ShadowRoot = class {};
  globalThis.customElements = { get: () => class {} };
  globalThis.getComputedStyle = () => ({
    display: 'block', visibility: 'visible', opacity: '1', position: 'relative',
    clip: 'auto', clipPath: 'none', overflow: 'visible',
  });
  return { headingDiv, cardCell };
}

test('pageProbe emits hui-view-header heading card as slot 0 and view-header chrome region (#2259)', async () => {
  setupSectionsView();
  const res = await pageProbe({}, null);
  assert.equal(res.slots.length, 2, 'must emit header card slot plus section card slot');
  assert.deepEqual(res.slots[0], { x: 32, y: 24, w: 700, h: 36, type: 'hui-markdown-card', section: -1 });
  assert.deepEqual(res.slots[1], { x: 32, y: 84, w: 246, h: 56, type: 'hui-tile-card', section: 0 });
  const vhReg = res.regions.find((r) => r.name === 'view-header');
  assert.ok(vhReg, 'must emit view-header chrome region');
  assert.deepEqual(vhReg, { name: 'view-header', box: { x: 32, y: 24, w: 700, h: 36 }, color: true });
});

test('pageProbe skips hidden header cards and badges-only hui-view-header (#2259)', async () => {
  setupSectionsView({ headerHidden: true });
  const hiddenRes = await pageProbe({}, null);
  assert.equal(hiddenRes.slots.length, 1);
  assert.equal(hiddenRes.slots[0].type, 'hui-tile-card');
  assert.equal(hiddenRes.regions.find((r) => r.name === 'view-header'), undefined);

  setupSectionsView({ withHeading: false });
  const badgesRes = await pageProbe({}, null);
  assert.equal(badgesRes.slots.length, 1);
  assert.equal(badgesRes.slots[0].type, 'hui-tile-card');
  assert.equal(badgesRes.regions.find((r) => r.name === 'view-header'), undefined);
});

test('pageProbe aligns hui-view-header heading to whole device pixels under opts.align (#2259)', async () => {
  // At dpr 1.5, y = 24.4 CSS px = 36.6 device px -> snaps to 37 device px (24.6667 CSS px).
  const { headingDiv } = setupSectionsView({ headerRect: { x: 32, y: 24.4, width: 700, height: 36 } });
  const res = await pageProbe({ align: true }, null);
  assert.equal(res.slots[0].type, 'hui-markdown-card');
  assert.ok(Math.abs(res.slots[0].y * 1.5 - Math.round(res.slots[0].y * 1.5)) < 0.02, `header y should snap to whole device px, got ${res.slots[0].y}`);
  assert.ok(typeof headingDiv.style.top === 'string' && headingDiv.style.top.length > 0, 'heading div should receive relative alignment offset');
});

function setupSectionsViewWithFooter({ footerRect = { x: 300, y: 712, width: 480, height: 56 }, footerHidden = false, cardHidden = false, cardTag = 'hui-tile-card' } = {}) {
  const tileCard = new FakeEl('hui-tile-card', { rect: { x: 32, y: 24, width: 246, height: 56 } });
  const sectionHuiCard = new FakeEl('hui-card', { children: [tileCard], rect: { x: 32, y: 24, width: 246, height: 56 } });
  const cardCell = new FakeEl('div', { classes: ['card'], children: [sectionHuiCard], rect: { x: 32, y: 24, width: 246, height: 56 } });
  const container = new FakeEl('div', { classes: ['container'], children: [cardCell], rect: { x: 32, y: 24, width: 500, height: 56 } });
  const section = new FakeEl('hui-grid-section', { shadow: [container], rect: { x: 32, y: 24, width: 500, height: 56 } });

  const footerInner = new FakeEl(cardTag, { rect: footerRect });
  const footerHuiCard = new FakeEl('hui-card', { children: [footerInner], rect: footerRect, props: { hidden: cardHidden } });
  const footerCell = new FakeEl('div', {
    classes: ['card'],
    children: [footerHuiCard],
    rect: footerHidden || cardHidden ? { x: 0, y: 0, width: 0, height: 0 } : footerRect,
  });
  const footerContainer = new FakeEl('div', { classes: ['container'], children: [footerCell], rect: footerRect });
  const footerWrapper = new FakeEl('div', { classes: ['wrapper'], children: [footerContainer], rect: footerRect });
  const viewFooter = new FakeEl('hui-view-footer', { shadow: [footerWrapper], rect: footerRect, props: { hidden: footerHidden } });

  const sectionsView = new FakeEl('hui-sections-view', { shadow: [section, viewFooter], rect: { x: 0, y: 0, width: 1080, height: 800 } });
  const ha = new FakeEl('home-assistant', { props: { hass: { themes: { darkMode: true } } } });
  const body = new FakeEl('body', { children: [ha, sectionsView] });
  const docEl = new FakeEl('html', { children: [body], props: { scrollWidth: 1080, scrollHeight: 800 } });
  globalThis.document = Object.assign(new FakeNode([docEl]), {
    body,
    documentElement: docEl,
    createTreeWalker: () => ({ nextNode: () => null }),
  });
  globalThis.window = { devicePixelRatio: 1.5, innerWidth: 1080, innerHeight: 800, scrollX: 0, scrollY: 0 };
  globalThis.innerWidth = 1080;
  globalThis.innerHeight = 800;
  globalThis.scrollX = 0;
  globalThis.scrollY = 0;
  globalThis.ShadowRoot = class {};
  globalThis.customElements = { get: () => class {} };
  globalThis.getComputedStyle = () => ({
    display: 'block', visibility: 'visible', opacity: '1', position: 'relative',
    clip: 'auto', clipPath: 'none', overflow: 'visible',
  });
  return { footerCell };
}

test('pageProbe emits hui-view-footer card as last slot and view-footer chrome region (#3341)', async () => {
  setupSectionsViewWithFooter();
  const res = await pageProbe({}, null);
  assert.equal(res.slots.length, 2, 'must emit section card slot plus footer slot');
  assert.deepEqual(res.slots[0], { x: 32, y: 24, w: 246, h: 56, type: 'hui-tile-card', section: 0 });
  assert.deepEqual(res.slots[1], { x: 300, y: 712, w: 480, h: 56, type: 'hui-tile-card', section: -1 });
  const vfReg = res.regions.find((r) => r.name === 'view-footer');
  assert.deepEqual(vfReg, { name: 'view-footer', box: { x: 300, y: 712, w: 480, h: 56 }, color: true });
});

test('pageProbe skips hidden hui-view-footer and hidden footer card (#3341)', async () => {
  setupSectionsViewWithFooter({ footerHidden: true });
  const hiddenHost = await pageProbe({}, null);
  assert.equal(hiddenHost.slots.length, 1);
  assert.equal(hiddenHost.regions.find((r) => r.name === 'view-footer'), undefined);

  setupSectionsViewWithFooter({ cardHidden: true });
  const hiddenCard = await pageProbe({}, null);
  assert.equal(hiddenCard.slots.length, 1);
  assert.equal(hiddenCard.regions.find((r) => r.name === 'view-footer'), undefined);
});

test('pageProbe aligns hui-view-footer cell to whole device pixels under opts.align (#3341)', async () => {
  const { footerCell } = setupSectionsViewWithFooter({ footerRect: { x: 300, y: 712.4, width: 480, height: 56 }, cardTag: 'hui-markdown-card' });
  const res = await pageProbe({ align: true }, null);
  assert.equal(res.slots.length, 2);
  assert.ok(Math.abs(res.slots[1].y * 1.5 - Math.round(res.slots[1].y * 1.5)) < 0.02, `footer y should snap to whole device px, got ${res.slots[1].y}`);
  assert.ok(typeof footerCell.style.top === 'string' && footerCell.style.top.length > 0);
});

test('pageProbe does not attribute .sidebar-tabs text behind hui-view-footer to the footer slot (#3341)', async () => {
  setupSectionsViewWithFooter({ footerRect: { x: 8, y: 712, width: 464, height: 56 } });
  const labelSpan = new FakeEl('span', { rect: { x: 140, y: 740, width: 50, height: 18 } });
  const tabsDiv = new FakeEl('div', { classes: ['sidebar-tabs'], children: [labelSpan], rect: { x: 100, y: 732, width: 280, height: 56 } });
  const textNode = { textContent: 'Devices', parentElement: labelSpan };
  let yielded = false;
  globalThis.document.createTreeWalker = () => ({ nextNode: () => (yielded ? null : ((yielded = true), textNode)) });
  globalThis.document.createRange = () => ({
    selectNodeContents() {},
    getBoundingClientRect: () => ({ left: 140, top: 740, right: 190, bottom: 758, width: 50, height: 18 }),
    getClientRects: () => [{ left: 140, top: 740, right: 190, bottom: 758, width: 50, height: 18 }],
  });
  const res = await pageProbe({}, null);
  assert.equal(res.texts.length, 0, `sidebar-tabs text must not be assigned to overlapping footer slot: ${JSON.stringify(res.texts)}`);
});

// A sections view's badges (#2225): `hui-view-header` > `hui-view-badges` > `.badges` > `hui-badge` > the badge.
function setupBadges(rects, { rowHidden = false } = {}) {
  const { cardCell } = setupSectionsView({ withHeading: false });
  const badges = rects.map(({ corner, ...rect }) => {
    const pill = new FakeEl('div', { classes: ['badge'], rect, props: { corner } });
    return new FakeEl('hui-badge', { children: [new FakeEl('hui-entity-badge', { shadow: [new FakeEl('ha-badge', { shadow: [pill], rect })], rect })], rect });
  });
  const style = globalThis.getComputedStyle;
  globalThis.getComputedStyle = (e) => {
    const [tl, tr = tl, br = tl, bl = tr] = [e.corner || '18px'].flat();
    return { ...style(e), borderTopLeftRadius: tl, borderTopRightRadius: tr, borderBottomRightRadius: br, borderBottomLeftRadius: bl };
  };
  const row = new FakeEl('hui-view-badges', { shadow: [new FakeEl('div', { classes: ['badges'], children: badges })], props: { hidden: rowHidden } });
  const header = globalThis.document.all().find((e) => e.localName === 'hui-sections-view').shadowRoot.children[0];
  Object.assign(header.shadowRoot, new FakeNode([row]));
  return { cardCell, badges };
}

test("pageProbe lists a view's badges after its cards, which keep their numbers (#2225)", async () => {
  setupSectionsView();
  const without = (await pageProbe({}, null)).slots.filter((s) => s.section === 0);
  setupBadges([{ x: 32, y: 24, width: 120, height: 36 }, { x: 160, y: 24, width: 36, height: 36 }]);
  const res = await pageProbe({}, null);
  assert.deepEqual(res.slots.slice(0, 1), without);
  assert.deepEqual(res.slots.slice(1), [
    { x: 32, y: 24, w: 120, h: 36, type: 'hui-entity-badge', section: -1, badge: true, corners: [18, 18, 18, 18] },
    { x: 160, y: 24, w: 36, h: 36, type: 'hui-entity-badge', section: -1, badge: true, corners: [18, 18, 18, 18] },
  ]);
});

test('pageProbe leaves out a badge its conditions hide, and a hidden row of them (#2225)', async () => {
  setupBadges([{ x: 32, y: 24, width: 0, height: 0 }, { x: 32, y: 24, width: 36, height: 36 }]);
  assert.deepEqual((await pageProbe({}, null)).slots.map((s) => [s.type, s.w]), [['hui-tile-card', 246], ['hui-entity-badge', 36]]);
  setupBadges([{ x: 32, y: 24, width: 36, height: 36 }], { rowHidden: true });
  assert.deepEqual((await pageProbe({}, null)).slots.map((s) => s.type), ['hui-tile-card']);
});

test("pageProbe lists the badges in an entity-filter badge, not the filter around them (#4438)", async () => {
  const { badges } = setupBadges([{ x: 32, y: 24, width: 120, height: 36 }, { x: 160, y: 24, width: 200, height: 36 }]);
  const inner = [160, 280].map((x) => {
    const rect = { x, y: 24, width: 80, height: 36 };
    const pill = new FakeEl('div', { classes: ['badge'], rect });
    return new FakeEl('hui-badge', { children: [new FakeEl('hui-entity-badge', { shadow: [new FakeEl('ha-badge', { shadow: [pill], rect })], rect })], rect });
  });
  const row = badges[0].parentElement;
  const filter = new FakeEl('hui-badge', { children: [new FakeEl('hui-entity-filter-badge', { children: inner, rect: { x: 160, y: 24, width: 200, height: 36 } })], rect: { x: 160, y: 24, width: 200, height: 36 } });
  row.children.splice(1, 1, filter);
  filter.parentElement = row;
  const res = await pageProbe({}, null);
  assert.deepEqual(res.slots.slice(1).map((s) => [s.x, s.w, s.type]), [[32, 120, 'hui-entity-badge'], [160, 80, 'hui-entity-badge'], [280, 80, 'hui-entity-badge']]);
});

test('pageProbe aligns badges to whole device pixels under opts.align (#2225)', async () => {
  const { badges } = setupBadges([{ x: 32.4, y: 24, width: 120, height: 36 }]);
  const res = await pageProbe({ align: true }, null);
  const x = res.slots[1].x * 1.5;
  assert.ok(Math.abs(x - Math.round(x)) < 0.02, `badge x should snap to whole device px, got ${res.slots[1].x}`);
  assert.equal(res.slots[1].wholeTop, true);
  assert.ok(badges[0].style.left.length > 0);
});

test("pageProbe says all four of a badge's corners, as they're drawn (#2225)", async () => {
  const of = async (corner) => {
    setupBadges([{ x: 32, y: 24, width: 120, height: 36, corner }]);
    return (await pageProbe({}, null)).slots[1].corners;
  };
  assert.deepEqual(await of('6px'), [6, 6, 6, 6]);
  assert.deepEqual(await of('0px'), [0, 0, 0, 0]);
  assert.deepEqual(await of('999px'), [18, 18, 18, 18], 'a pill: half its 36 px');
  assert.deepEqual(await of(['4px', '8px', '12px', '16px']), [4, 8, 12, 16]);
  assert.deepEqual(await of(['24px', '0px', '0px', '48px']), [12, 0, 0, 24], 'two that don\'t fit make all of them smaller');
  assert.deepEqual(await of('50%'), [60, 60, 60, 60], 'an ellipse: across');
  assert.deepEqual(await of('6px 8px'), [6, 6, 6, 6]);
});
