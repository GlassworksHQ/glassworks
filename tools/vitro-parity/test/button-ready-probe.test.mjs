// The device run's web probe holds readiness while an `ha-button`'s default-slot label hasn't rendered (#3219,
// lib/devicepage.mjs `pageProbe`): on #3209's shard 10 (batch b674), GeckoView captured every `t-row-button-*` pill
// empty and collapsed while light DOM held "Run" and HA's `updating` count reported 0.
import test from 'node:test';
import assert from 'node:assert/strict';
import { pageProbe } from '../lib/devicepage.mjs';

class TextNode {
  constructor(text, rect = { width: 24, height: 17 }) {
    this.nodeType = 3;
    this.textContent = text;
    this._rect = rect;
  }
}

class Node {
  constructor(children = []) {
    this.children = children;
    this.childNodes = children;
    for (const c of children) c.parentNode = this;
  }
  all() { return this.children.flatMap((c) => (c.all ? [c, ...c.all()] : [])); }
  querySelectorAll(sel) { return sel === '*' ? this.all() : this.all().filter((e) => e.matches && e.matches(sel)); }
  querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
}

class El extends Node {
  constructor(localName, { shadow = null, children = [], props = {}, attrs = {}, style = null, rect = { x: 0, y: 0, left: 0, top: 0, right: 49, bottom: 32, width: 49, height: 32 } } = {}) {
    super(children);
    this.nodeType = 1;
    this.localName = localName;
    this.isConnected = true;
    this._attrs = attrs;
    this._style = style || { visibility: 'visible', display: 'inline-block', opacity: '1' };
    this._rect = rect;
    this.shadowRoot = shadow ? new Node(shadow) : null;
    if (this.shadowRoot) { this.shadowRoot.host = this; this.shadowRoot.nodeType = 11; }
    Object.assign(this, props);
  }
  get textContent() { return this.childNodes.map((c) => c.textContent || '').join(''); }
  getBoundingClientRect() { return this._rect; }
  matches(sel) {
    return sel.split(',').map((s) => s.trim()).some((part) => {
      if (part === this.localName) return true;
      if (part.startsWith('.')) return (this._attrs.class || '').split(/\s+/).includes(part.slice(1));
      const m = part.match(/^\[part~="([^"]+)"\]$/);
      if (m) return (this._attrs.part || '').split(/\s+/).includes(m[1]);
      return false;
    });
  }
  closest() { return null; }
  getAttribute(name) { return Object.hasOwn(this._attrs, name) ? this._attrs[name] : null; }
  hasAttribute(name) { return Object.hasOwn(this._attrs, name); }
}

function makeSlot(assigned, { name = null, attrs = {}, rect = { width: 24, height: 17 } } = {}) {
  const slotAttrs = { ...attrs, ...(name !== null ? { name } : {}) };
  return new El('slot', { attrs: slotAttrs, rect, props: { assignedNodes: () => assigned } });
}

/**
 * HA 20261125.5 `ha-button` extends Web Awesome's button: its shadow tree is `button.button` containing
 * `<slot name="start">`, `<slot class="label" part="label">` (inline-block), and `<slot name="end">`.
 */
function makeHaButton({
  light = [new TextNode('Run')],
  hasUpdated = true,
  slotNodes = light,
  startNodes = [],
  slotPresent = true,
  labelRect = { width: 24, height: 17 },
  loading = false,
  buttonRect = { x: 0, y: 0, left: 0, top: 0, right: 49, bottom: 32, width: 49, height: 32 },
  buttonStyle = null,
  connected = true,
} = {}) {
  const inner = [makeSlot(startNodes, { name: 'start', rect: { width: 0, height: 0 } })];
  if (slotPresent) inner.push(makeSlot(slotNodes, { attrs: { class: 'label', part: 'label' }, rect: labelRect }));
  inner.push(makeSlot([], { name: 'end', rect: { width: 0, height: 0 } }));
  const nativeBtn = new El('button', { attrs: { class: 'button', part: 'base' }, children: inner, rect: buttonRect });
  const attrs = loading ? { loading: '' } : {};
  return new El('ha-button', {
    children: light,
    shadow: [nativeBtn],
    attrs,
    style: buttonStyle,
    rect: buttonRect,
    props: { hasUpdated, loading, isConnected: connected },
  });
}

function mount(buttons) {
  const row = new El('hui-button-entity-row', { shadow: buttons });
  const view = new El('hui-sections-view', { shadow: [], children: [row], props: { hasUpdated: true } });
  globalThis.document = new Node([view]);
  globalThis.document.body = new Node([]);
  globalThis.document.documentElement = { scrollWidth: 1080, scrollHeight: 720 };
  globalThis.document.fonts = { ready: Promise.resolve() };
  globalThis.document.createRange = () => {
    let target = null;
    return {
      selectNodeContents(n) { target = n; },
      getBoundingClientRect() { return target?._rect || { width: 0, height: 0 }; },
    };
  };
  globalThis.customElements = { get: () => true };
  globalThis.window = { innerWidth: 1080, innerHeight: 720, scrollX: 0, scrollY: 0, devicePixelRatio: 1.5 };
  Object.assign(globalThis, { innerWidth: 1080, innerHeight: 720, scrollX: 0, scrollY: 0 });
  globalThis.getComputedStyle = (el) => el?._style || { visibility: 'visible', display: 'inline-block', opacity: '1' };
}

test('a rendered ha-button with slotted text is ready (#3219)', async () => {
  mount([makeHaButton()]);
  const r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [0, 0]);
});

test('an ha-button with an empty default slot holds readiness via updating (#3219)', async () => {
  mount([makeHaButton({ slotNodes: [] })]);
  const r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [1, 1]);
});

test('an ha-button whose slotted text range or label slot collapsed holds readiness (#3219)', async () => {
  mount([makeHaButton({ light: [new TextNode('Run', { width: 0, height: 17 })] })]);
  let r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [1, 1]);

  mount([makeHaButton({ labelRect: { width: 0, height: 17 } })]);
  r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [1, 1]);
});

test('an ha-button with hasUpdated === false holds readiness (#3219)', async () => {
  mount([makeHaButton({ hasUpdated: false })]);
  const r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [1, 1]);
});

test('an ha-button missing its default slot while light DOM has text holds readiness (#3219)', async () => {
  mount([makeHaButton({ slotPresent: false })]);
  const r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [1, 1]);
});

test('a visible ha-button collapsed to zero width or height with a label holds readiness (#3219)', async () => {
  mount([makeHaButton({ buttonRect: { x: 0, y: 0, left: 0, top: 0, right: 0, bottom: 32, width: 0, height: 32 } })]);
  let r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [1, 1]);

  mount([makeHaButton({ buttonRect: { x: 0, y: 0, left: 0, top: 0, right: 49, bottom: 0, width: 49, height: 0 } })]);
  r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [1, 1]);
});

test('a positive-width ha-button narrower than its label holds readiness (#3219)', async () => {
  mount([makeHaButton({
    light: [new TextNode('Run', { width: 24, height: 17 })],
    labelRect: { width: 24, height: 17 },
    buttonRect: { x: 0, y: 0, left: 0, top: 0, right: 10, bottom: 32, width: 10, height: 32 },
  })]);
  let r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [1, 1]);

  // A 49px button with a 24px label stays ready.
  mount([makeHaButton({
    light: [new TextNode('Run', { width: 24, height: 17 })],
    labelRect: { width: 24, height: 17 },
    buttonRect: { x: 0, y: 0, left: 0, top: 0, right: 49, bottom: 32, width: 49, height: 32 },
  })]);
  r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [0, 0]);
});

test('unupdated icon-only ha-buttons do not hold readiness (#3219)', async () => {
  const startIconOnly = makeHaButton({
    light: [new El('ha-icon', { attrs: { slot: 'start', icon: 'mdi:plus' } })],
    slotNodes: [],
    hasUpdated: false,
  });
  const defaultSlotIcon = new El('ha-icon', { attrs: { icon: 'mdi:plus' } });
  const defaultIconOnly = makeHaButton({
    light: [defaultSlotIcon],
    slotNodes: [defaultSlotIcon],
    labelRect: { width: 24, height: 24 },
    hasUpdated: false,
  });
  const emptySlotAttrIcon = new El('ha-svg-icon', { attrs: { slot: '' } });
  const fabIconOnly = makeHaButton({
    light: [emptySlotAttrIcon],
    slotNodes: [emptySlotAttrIcon],
    labelRect: { width: 24, height: 24 },
    hasUpdated: false,
  });
  mount([startIconOnly, defaultIconOnly, fabIconOnly]);
  let r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [0, 0]);

  mount([makeHaButton({ hasUpdated: false })]);
  r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [1, 1]);
});

test('icon-only (start, default, and slot=""), loading, hidden, detached, and hidden-ancestor ha-buttons do not hold readiness (#3219)', async () => {
  const startIconOnly = makeHaButton({
    light: [new El('ha-icon', { attrs: { slot: 'start', icon: 'mdi:plus' } })],
    slotNodes: [],
  });
  const defaultSlotIcon = new El('ha-icon', { attrs: { icon: 'mdi:plus' } });
  const defaultIconOnly = makeHaButton({
    light: [defaultSlotIcon],
    slotNodes: [defaultSlotIcon],
    labelRect: { width: 24, height: 24 },
  });
  const emptySlotAttrIcon = new El('ha-svg-icon', { attrs: { slot: '' } });
  const fabIconOnly = makeHaButton({
    light: [emptySlotAttrIcon],
    slotNodes: [emptySlotAttrIcon],
    labelRect: { width: 24, height: 24 },
  });
  const loadingBtn = makeHaButton({ slotNodes: [], loading: true });
  const hiddenBtn = makeHaButton({ slotNodes: [], buttonStyle: { visibility: 'hidden', display: 'inline-block', opacity: '1' } });
  const displayNoneBtn = makeHaButton({ slotNodes: [], buttonStyle: { visibility: 'visible', display: 'none', opacity: '1' } });
  const hiddenAttrBtn = makeHaButton({ slotNodes: [], buttonRect: { x: 0, y: 0, left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 } });
  hiddenAttrBtn._attrs.hidden = '';
  const detachedBtn = makeHaButton({ slotNodes: [], connected: false });
  const hiddenChildBtn = makeHaButton({
    light: [new El('span', { children: [new TextNode('Hidden')], style: { visibility: 'visible', display: 'none', opacity: '1' } })],
    slotNodes: [],
  });
  mount([startIconOnly, defaultIconOnly, fabIconOnly, loadingBtn, hiddenBtn, displayNoneBtn, hiddenAttrBtn, detachedBtn, hiddenChildBtn]);
  let r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [0, 0]);

  // A zero-size button inside a display:none shadow host ancestor is meant to be hidden.
  const zeroInHiddenHost = makeHaButton({
    slotNodes: [],
    buttonRect: { x: 0, y: 0, left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 },
  });
  const row = new El('hui-button-entity-row', {
    shadow: [zeroInHiddenHost],
    style: { visibility: 'visible', display: 'none', opacity: '1' },
  });
  const view = new El('hui-sections-view', { shadow: [], children: [row], props: { hasUpdated: true } });
  globalThis.document = new Node([view]);
  globalThis.document.body = new Node([]);
  globalThis.document.documentElement = { scrollWidth: 1080, scrollHeight: 720 };
  globalThis.document.fonts = { ready: Promise.resolve() };
  r = await pageProbe({}, () => []);
  assert.deepEqual([r.buttonsPending, r.updating], [0, 0]);
});
