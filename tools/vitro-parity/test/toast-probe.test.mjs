import test from 'node:test';
import assert from 'node:assert/strict';
import { planBatches, batchSections, batchKey, batchManifest, screenExtras } from '../lib/batches.mjs';
import { toastState, pageProbe } from '../lib/devicepage.mjs';

function makeBox(x, y, w, h) {
  return { x, y, left: x, top: y, width: w, height: h, right: x + w, bottom: y + h };
}

function makeEl(tag, { attrs = {}, rect = makeBox(0, 0, 100, 40), text = '', style = {}, children = [], shadow = null } = {}) {
  const listeners = new Map();
  const el = {
    nodeType: 1,
    localName: tag,
    tagName: tag.toUpperCase(),
    _attrs: { ...attrs },
    _rect: rect,
    _style: {
      display: 'flex', visibility: 'visible', opacity: '1', position: 'static',
      color: 'rgb(255, 255, 255)', fontSize: '14px', fontWeight: '400', fontFamily: 'Roboto',
      overflowX: 'visible', overflowY: 'visible', textOverflow: 'clip', whiteSpace: 'normal',
      lineClamp: 'none', webkitLineClamp: 'none', ...style,
    },
    style: {},
    children: [],
    childNodes: [],
    shadowRoot: null,
    parentElement: null,
    parentNode: null,
    classList: { contains: (c) => (attrs.class || '').split(/\s+/).includes(c) },
    getAttribute(k) { return k in this._attrs ? this._attrs[k] : null; },
    hasAttribute(k) { return k in this._attrs; },
    getBoundingClientRect() { return this._rect; },
    getRootNode() {
      let cur = this;
      while (cur.parentNode) cur = cur.parentNode;
      return cur;
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    dispatchEvent(ev) {
      for (const fn of listeners.get(ev.type) || []) fn(ev);
      return true;
    },
    querySelectorAll(sel) {
      const out = [];
      const match = (n) => {
        if (sel === '*') return true;
        return sel.split(',').some((s) => {
          s = s.trim();
          if (s.startsWith('.')) {
            return s.split('.').filter(Boolean).every((c) => n.classList.contains(c));
          }
          return n.localName === s;
        });
      };
      const walk = (node) => {
        for (const c of node.children || []) {
          if (match(c)) out.push(c);
          walk(c);
        }
      };
      walk(this);
      return out;
    },
    querySelector(sel) { return this.querySelectorAll(sel)[0] || null; },
  };
  for (const c of children) {
    c.parentElement = el;
    c.parentNode = el;
    el.children.push(c);
    el.childNodes.push(c);
  }
  if (text) {
    el.childNodes.push({ nodeType: 3, data: text, nodeValue: text, textContent: text, parentElement: el, parentNode: el });
  }
  if (shadow) {
    const sr = {
      nodeType: 11,
      host: el,
      children: shadow,
      childNodes: shadow,
      querySelectorAll: el.querySelectorAll,
      querySelector: el.querySelector,
    };
    for (const c of shadow) { c.parentElement = null; c.parentNode = sr; }
    el.shadowRoot = sr;
  }
  return el;
}

async function withFakeDom(rootChildren, fn) {
  const prev = {
    document: globalThis.document,
    window: globalThis.window,
    getComputedStyle: globalThis.getComputedStyle,
    ShadowRoot: globalThis.ShadowRoot,
    NodeFilter: globalThis.NodeFilter,
    customElements: globalThis.customElements,
  };
  const body = makeEl('body', { children: rootChildren, rect: makeBox(0, 0, 1080, 720) });
  const docEl = makeEl('html', { children: [body], rect: makeBox(0, 0, 1080, 720) });
  docEl.scrollWidth = 1080;
  docEl.scrollHeight = 720;
  const doc = {
    nodeType: 9,
    documentElement: docEl,
    body,
    fonts: { ready: Promise.resolve() },
    querySelector: (s) => docEl.querySelector(s),
    querySelectorAll: (s) => docEl.querySelectorAll(s),
    // No layout here, so nothing lies over a text.
    elementFromPoint: () => null,
    createRange() {
      return {
        selectNodeContents() {},
        getBoundingClientRect() { return makeBox(0, 0, 0, 0); },
        getClientRects() { return []; },
      };
    },
    createTreeWalker(root) {
      const nodes = [];
      const walk = (n) => {
        for (const c of n.childNodes || []) {
          if (c.nodeType === 3) nodes.push(c);
          else if (c.nodeType === 1) walk(c);
        }
      };
      walk(root);
      let idx = -1;
      return { nextNode: () => (++idx < nodes.length ? nodes[idx] : null) };
    },
  };
  globalThis.document = doc;
  globalThis.window = { devicePixelRatio: 1.5, innerWidth: 1080, innerHeight: 720, scrollX: 0, scrollY: 0 };
  globalThis.innerWidth = 1080;
  globalThis.innerHeight = 720;
  globalThis.scrollX = 0;
  globalThis.scrollY = 0;
  globalThis.getComputedStyle = (el) => el._style || { display: 'block', visibility: 'visible', opacity: '1' };
  globalThis.ShadowRoot = class FakeShadowRoot {};
  globalThis.NodeFilter = { SHOW_TEXT: 4 };
  globalThis.customElements = { get: () => true };
  try {
    return await fn();
  } finally {
    globalThis.document = prev.document;
    globalThis.window = prev.window;
    globalThis.getComputedStyle = prev.getComputedStyle;
    globalThis.ShadowRoot = prev.ShadowRoot;
    globalThis.NodeFilter = prev.NodeFilter;
    globalThis.customElements = prev.customElements;
  }
}

test('batches.mjs expands toast cases across device_viewports without canvas screen and preserves toast in manifest (#2213)', () => {
  const cases = [
    {
      id: 'toast-action-dark',
      frames: [],
      toast: { message: 'Hall lamp turned off', action: 'Undo', dismissable: true },
      device_viewports: ['wide', 'narrow'],
      card: { type: 'tile', entity: 'light.hall_lamp' },
      fixture: { states: { 'light.hall_lamp': { state: 'off', attributes: {} } } },
    },
  ];
  assert.equal(batchKey(cases[0]), 'toast:toast-action-dark');
  assert.equal(batchSections(cases), null);
  assert.deepEqual(screenExtras(cases[0]), { toast: cases[0].toast });
  const planned = planBatches(cases, { heightOf: () => 200 });
  assert.equal(planned.length, 2);
  assert.deepEqual(planned.map((b) => b.viewport), ['wide', 'narrow']);
  assert.deepEqual(planned[0].toast, cases[0].toast);
  const manifest = batchManifest({ id: 'b000', cases: ['toast-action-dark'], view: 'b000', viewport: 'wide', toast: cases[0].toast }, cases);
  assert.deepEqual(manifest.toast, cases[0].toast);
});

test('toastState dispatches hass-notification with duration -1 once and waits for visible opacity 1 (#2213)', async () => {
  const events = [];
  const ha = makeEl('home-assistant');
  ha.addEventListener('hass-notification', (ev) => events.push(ev.detail));
  const toastCfg = { message: 'Saved dashboard configuration', action: 'Undo', dismissable: true };
  await withFakeDom([ha], () => {
    assert.equal(toastState({ toast: toastCfg }), null);
    assert.equal(events.length, 1);
    assert.equal(events[0].message, toastCfg.message);
    assert.equal(events[0].duration, -1);
    assert.equal(events[0].dismissable, true);
    assert.equal(events[0].action.text, 'Undo');
    assert.equal(typeof events[0].action.action, 'function');
    // Second poll within 5 s must not re-dispatch.
    assert.equal(toastState({ toast: toastCfg }), null);
    assert.equal(events.length, 1);
  });

  // Still animating in (opacity < 1): must wait even after our notification is dispatched.
  const fadingDiv = makeEl('div', { attrs: { class: 'toast active visible' }, rect: makeBox(365, 656, 350, 48), style: { opacity: '0.5' } });
  const fadingToast = makeEl('ha-toast', { shadow: [fadingDiv] });
  fadingToast.labelText = toastCfg.message;
  const mgrFading = makeEl('notification-manager', { shadow: [fadingToast] });
  await withFakeDom([ha, mgrFading], () => {
    assert.equal(toastState({ toast: toastCfg }), null);
    assert.equal(toastState({ toast: toastCfg }), null);
  });

  // Settled (opacity 1): returns the toast element once it matches the dispatched message.
  const msgSpan = makeEl('span', { attrs: { class: 'message' }, text: toastCfg.message });
  const visibleDiv = makeEl('div', { attrs: { class: 'toast active visible' }, rect: makeBox(365, 656, 350, 48), style: { opacity: '1' }, children: [msgSpan] });
  const settledToast = makeEl('ha-toast', { shadow: [visibleDiv] });
  settledToast.labelText = toastCfg.message;
  const mgr = makeEl('notification-manager', { shadow: [settledToast] });
  await withFakeDom([ha, mgr], () => {
    const before = events.length;
    assert.equal(toastState({ toast: toastCfg }), null);
    assert.equal(events.length, before + 1);
    const open = toastState({ toast: toastCfg });
    assert.ok(open);
    assert.equal(open.el, visibleDiv);
    assert.equal(open.host, 'ha-toast');
  });
});

test('toastState ignores unrelated pre-existing toasts and waits for the dispatched notification (#2213)', async () => {
  const events = [];
  const ha = makeEl('home-assistant');
  ha.addEventListener('hass-notification', (ev) => events.push(ev.detail));
  const toastCfg = { message: 'Automation reloaded', dismissable: false };

  const staleMsg = makeEl('span', { attrs: { class: 'message' }, text: 'Connection lost. Reconnecting…' });
  const staleDiv = makeEl('div', { attrs: { class: 'toast active visible' }, rect: makeBox(365, 656, 350, 48), style: { opacity: '1' }, children: [staleMsg] });
  const staleToast = makeEl('ha-toast', { shadow: [staleDiv] });
  staleToast.labelText = 'Connection lost. Reconnecting…';

  const ourMsg = makeEl('span', { attrs: { class: 'message' }, text: toastCfg.message });
  const ourDiv = makeEl('div', { attrs: { class: 'toast active visible' }, rect: makeBox(365, 600, 350, 48), style: { opacity: '1' }, children: [ourMsg] });
  const ourToast = makeEl('ha-toast', { shadow: [ourDiv] });
  ourToast.labelText = toastCfg.message;

  const mgr = makeEl('notification-manager', { shadow: [staleToast] });
  await withFakeDom([ha, mgr], () => {
    // Pre-existing unrelated toast must NOT be returned; our toast must be dispatched.
    assert.equal(toastState({ toast: toastCfg }), null);
    assert.equal(events.length, 1);
    assert.equal(events[0].message, toastCfg.message);
    // Still only the unrelated toast visible: still null.
    assert.equal(toastState({ toast: toastCfg }), null);
    // Once our matching toast appears alongside the stale one, only ours is returned.
    mgr.shadowRoot.children.push(ourToast);
    mgr.shadowRoot.childNodes.push(ourToast);
    const open = toastState({ toast: toastCfg });
    assert.ok(open);
    assert.equal(open.el, ourDiv);
    assert.equal(open.host, 'ha-toast');
  });
});

test('toastState retries after 5 s using unfrozen monotonic clock even when Date.now is frozen (#2213)', async () => {
  const events = [];
  const ha = makeEl('home-assistant');
  ha.addEventListener('hass-notification', (ev) => events.push(ev.detail));
  const toastCfg = { message: 'Retry under frozen Date', dismissable: false };
  const origDateNow = Date.now;
  const origPerf = globalThis.performance;
  let monoMs = 1000;
  try {
    Date.now = () => 1_700_000_000_000; // frozen wall clock, matching content.js holdClock
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: { now: () => monoMs } });
    await withFakeDom([ha], () => {
      assert.equal(toastState({ toast: toastCfg }), null);
      assert.equal(events.length, 1);
      // Within 5 s on the monotonic clock: no retry yet.
      monoMs = 5500;
      assert.equal(toastState({ toast: toastCfg }), null);
      assert.equal(events.length, 1);
      // Past 5 s on the monotonic clock while Date.now is still frozen: must retry.
      monoMs = 6200;
      assert.equal(toastState({ toast: toastCfg }), null);
      assert.equal(events.length, 2);
    });
  } finally {
    Date.now = origDateNow;
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: origPerf });
  }
});

test('pageProbe emits open ha-toast as slot 0 with toast color region and omits sibling assistive-message (#2213)', async () => {
  const msg = makeEl('span', { attrs: { class: 'message' }, text: 'Saved dashboard configuration', rect: makeBox(381, 668, 220, 20) });
  const toastDiv = makeEl('div', { attrs: { class: 'toast active visible' }, rect: makeBox(365, 656, 350, 48), children: [msg] });
  const assistive = makeEl('span', { attrs: { class: 'assistive-message' }, text: 'Saved dashboard configuration', rect: makeBox(0, 0, 1, 1) });
  const haToast = makeEl('ha-toast', { shadow: [toastDiv, assistive] });
  const mgr = makeEl('notification-manager', { shadow: [haToast] });
  await withFakeDom([mgr], async () => {
    const out = await pageProbe({ toast: { message: 'Saved dashboard configuration' }, toastInfo: { el: toastDiv, host: 'ha-toast' } });
    assert.equal(out.slots.length, 1);
    assert.equal(out.slots[0].type, 'ha-toast');
    assert.equal(out.slots[0].section, -1);
    assert.equal(out.slots[0].w, 350);
    assert.equal(out.slots[0].h, 48);
    const reg = out.regions.find((r) => r.name === 'toast');
    assert.ok(reg, `expected toast chrome region, got ${JSON.stringify(out.regions)}`);
    assert.equal(reg.color, true);
    assert.equal(reg.box.x, 365);
    assert.equal(reg.box.y, 656);
  });
});

test('pageProbe omits unowned background card text under the toast rect while keeping owned toast texts (#2213)', async () => {
  const bgSpan = makeEl('span', { text: 'Background card label', rect: makeBox(375, 666, 180, 20) });
  const bgCard = makeEl('ha-card', { rect: makeBox(350, 620, 400, 100), children: [bgSpan] });
  const msg = makeEl('span', { attrs: { class: 'message' }, text: 'Saved dashboard configuration', rect: makeBox(381, 668, 200, 20) });
  const action = makeEl('ha-button', { text: 'Undo', rect: makeBox(600, 664, 60, 28) });
  const toastDiv = makeEl('div', { attrs: { class: 'toast active visible' }, rect: makeBox(365, 656, 350, 48), children: [msg, action] });
  const haToast = makeEl('ha-toast', { shadow: [toastDiv] });
  const mgr = makeEl('notification-manager', { shadow: [haToast] });
  await withFakeDom([bgCard, mgr], async () => {
    globalThis.document.createRange = () => {
      let target = null;
      return {
        selectNodeContents(n) { target = n; },
        setStart(n) { target = n; },
        setEnd(n) { target = n; },
        getBoundingClientRect() {
          const el = target && (target.parentElement || target.parentNode);
          return el && typeof el.getBoundingClientRect === 'function' ? el.getBoundingClientRect() : makeBox(0, 0, 0, 0);
        },
        getClientRects() { return [this.getBoundingClientRect()]; },
      };
    };
    const origCS = globalThis.getComputedStyle;
    globalThis.getComputedStyle = (el) => ({ getPropertyValue: () => '', ...origCS(el) });
    const out = await pageProbe({ toast: { message: 'Saved dashboard configuration', action: 'Undo' }, toastInfo: { el: toastDiv, host: 'ha-toast' } });
    const texts = out.texts.map((t) => t.text);
    assert.ok(texts.includes('Saved dashboard configuration'), `expected toast message in ${JSON.stringify(texts)}`);
    assert.ok(texts.includes('Undo'), `expected toast action in ${JSON.stringify(texts)}`);
    assert.ok(!texts.includes('Background card label'), `background text under toast rect must be excluded, got ${JSON.stringify(texts)}`);
  });
});
