// The device run's web probe in a vacuum's clean-areas view (#1907, lib/devicepage.mjs `moreInfoDialog` with
// `moreInfoCleanAreas`), on a stand-in of HA's page: just the elements and the few DOM calls the probe makes.
import test from 'node:test';
import assert from 'node:assert/strict';
import { moreInfoDialog } from '../lib/devicepage.mjs';

class Node {
  constructor(children = []) { this.children = children; }
  all() { return this.children.flatMap((c) => [c, ...c.all()]); }
  querySelectorAll(sel) { return sel === '*' ? this.all() : this.all().filter((e) => e.matches(sel)); }
  querySelector(sel) { return this.all().find((e) => e.matches(sel)) || null; }
}

class El extends Node {
  constructor(localName, { classes = [], area = null, shadow = null, children = [] } = {}) {
    super(children);
    this.localName = localName;
    this.classes = [...classes];
    this.area = area;
    this.shadowRoot = shadow ? new Node(shadow) : null;
    this.clicks = 0;
  }
  get classList() { return { contains: (c) => this.classes.includes(c) }; }
  click() { this.clicks++; }
  getBoundingClientRect() { return { x: 0, y: 0, width: 580, height: 480 }; }
  // `tag`, `.a.b`, `[data-area-id="x"]`, and lists of them.
  matches(sel) {
    return sel.split(',').map((s) => s.trim()).some((s) => {
      const m = /^([a-z-]*)((?:\.[a-z-]+)*)(?:\[data-area-id="([^"]*)"\])?$/.exec(s);
      if (!m) return false;
      const [, tag, cls, area] = m;
      if (tag && tag !== this.localName) return false;
      if (cls && !cls.split('.').filter(Boolean).every((c) => this.classes.includes(c))) return false;
      return area === undefined || area === this.area;
    });
  }
}

/** HA's page with the vacuum's dialog on its clean-areas view: [cards] (area ids, the picked ones `{id, selected}`). */
function page(cards) {
  const areaCards = cards.map((c) => (typeof c === 'string' ? { id: c } : c))
    .map((c) => new El('div', { classes: ['area-card', ...(c.selected ? ['selected'] : [])], area: c.id }));
  const dialog = new El('ha-more-info-dialog', { shadow: [
    new El('wa-dialog', { shadow: [new El('dialog')] }),
    new El('more-info-vacuum', { shadow: [new El('button', { classes: ['clean-areas-button'] })] }),
    new El('ha-more-info-view-vacuum-clean-areas', { shadow: areaCards }),
  ] });
  globalThis.document = new Node([new El('home-assistant'), dialog]);
  globalThis.window = {};
  globalThis.CSS = { escape: (s) => s };
  return Object.fromEntries(areaCards.map((c) => [c.area, c]));
}

test('a click on "Clean areas" that got lost is made again after 5 s, though the page\'s Date stands still', (t) => {
  t.mock.method(Date, 'now', () => 1794499680000);
  let now = 1000;
  t.mock.method(performance, 'now', () => now);
  const button = new El('button', { classes: ['clean-areas-button'] });
  globalThis.document = new Node([new El('home-assistant'), new El('ha-more-info-dialog', { shadow: [
    new El('wa-dialog', { shadow: [new El('dialog')] }), new El('ha-more-info-info', { shadow: [new El('more-info-vacuum', { shadow: [button] })] })] })]);
  globalThis.window = {};
  const clicks = [0, 4000, 5500, 9000, 11000].map((ms) => {
    now = 1000 + ms;
    assert.equal(moreInfoDialog({ moreInfo: 'vacuum.robot', moreInfoCleanAreas: ['office'] }), null);
    return button.clicks;
  });
  assert.deepEqual(clicks, [1, 1, 2, 2, 3]);
});

test("a requested area with no card keeps the dialog waiting: nothing tapped, nothing marked picked", () => {
  const cards = page(['kitchen', 'office']);
  const opts = { moreInfo: 'vacuum.robot', moreInfoCleanAreas: ['office', 'garage'] };
  for (let i = 0; i < 3; i++) assert.equal(moreInfoDialog(opts), null);
  assert.equal(cards.office.clicks, 0);
  assert.equal(cards.kitchen.clicks, 0);
  assert.equal(globalThis.window.__gwCleanAreasPicked, undefined);
});

test('every requested card there: each tapped once, in order, then the dialog is the slot', () => {
  const cards = page(['kitchen', 'office']);
  const opts = { moreInfo: 'vacuum.robot', moreInfoCleanAreas: ['office', 'kitchen'] };
  assert.equal(moreInfoDialog(opts), null, 'the taps land first');
  assert.equal(cards.office.clicks, 1);
  assert.equal(cards.kitchen.clicks, 1);
  const open = moreInfoDialog(opts);
  assert.equal(open?.mode, 'dialog');
  assert.equal(cards.office.clicks, 1, 'never tapped again');
});

test('a card already picked (a probe that ran before) is not tapped again, which would drop it', () => {
  const cards = page([{ id: 'office', selected: true }, 'kitchen']);
  moreInfoDialog({ moreInfo: 'vacuum.robot', moreInfoCleanAreas: ['office', 'kitchen'] });
  assert.equal(cards.office.clicks, 0);
  assert.equal(cards.kitchen.clicks, 1);
});

test('an empty selection still waits for the cards, then takes the dialog', () => {
  page(['kitchen']);
  const opts = { moreInfo: 'vacuum.robot', moreInfoCleanAreas: [] };
  assert.equal(moreInfoDialog(opts), null);
  assert.equal(moreInfoDialog(opts)?.mode, 'dialog');
});

test('light color mode waits for the toggle and its member feature without repeated clicks', () => {
  const brightness = new El('ha-icon-button-toggle');
  const color = new El('ha-icon-button-toggle');
  color.control = 'color';
  const light = new El('more-info-light', { shadow: [brightness] });
  light.stateObj = { attributes: { entity_id: ['light.desk'] } };
  const mi = new El('ha-more-info-dialog', { shadow: [
    new El('wa-dialog', { shadow: [new El('dialog')] }),
    new El('ha-more-info-info'), light,
  ] });
  globalThis.document = new Node([mi]);
  globalThis.window = {};
  const probe = () => moreInfoDialog({ moreInfoLightColor: true });
  assert.equal(probe(), null);
  light.shadowRoot.children.push(color);
  assert.equal(probe(), null);
  assert.equal(probe(), null);
  assert.equal(color.clicks, 1);
  color.selected = true;
  assert.equal(probe(), null);
  const scrubber = new El('ha-control-scrubber');
  let scrolled = false;
  scrubber.scrollIntoView = ({ block }) => { scrolled = block === 'center'; };
  mi.shadowRoot.children.push(new El('hui-light-color-card-feature', { shadow: [scrubber] }));
  assert.equal(probe(), null);
  assert.equal(scrolled, true);
  assert.ok(probe());
  assert.ok(probe());
  assert.equal(color.clicks, 1);
  assert.equal(brightness.clicks, 0);
});

test('a single light (no entity_id list) takes the dialog once its color toggle is selected, with no member', () => {
  const color = new El('ha-icon-button-toggle');
  color.control = 'color';
  const light = new El('more-info-light', { shadow: [color] });
  light.stateObj = { attributes: { friendly_name: 'Ceiling' } };
  const mi = new El('ha-more-info-dialog', { shadow: [
    new El('wa-dialog', { shadow: [new El('dialog')] }),
    new El('ha-more-info-info'), light,
  ] });
  globalThis.document = new Node([mi]);
  globalThis.window = {};
  const probe = () => moreInfoDialog({ moreInfoLightColor: true });
  assert.equal(probe(), null, 'the toggle is tapped first');
  assert.equal(color.clicks, 1);
  color.selected = true;
  assert.equal(probe(), null, 'the mode changed, the wheel not drawn yet');
  light.shadowRoot.children.push(new El('light-color-rgb-picker'));
  assert.equal(probe()?.mode, 'dialog');
  assert.equal(color.clicks, 1);
});
