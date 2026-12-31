import test from 'node:test';
import assert from 'node:assert/strict';
import { planBatches, batchSections, batchKey, batchManifest, screenExtras } from '../lib/batches.mjs';
import { actionDialog, pageProbe } from '../lib/devicepage.mjs';

function makeBox(x, y, w, h) {
  return { x, y, left: x, top: y, width: w, height: h, right: x + w, bottom: y + h };
}

function makeEl(tag, { attrs = {}, rect = makeBox(0, 0, 100, 40), text = '', style = {}, children = [], shadow = null, onClick = null, disabled = false, selected = false } = {}) {
  const el = {
    nodeType: 1,
    localName: tag,
    tagName: tag.toUpperCase(),
    disabled,
    selected,
    _attrs: { ...attrs },
    _rect: rect,
    _style: { display: 'block', visibility: 'visible', opacity: '1', position: 'static', color: 'rgb(225, 225, 225)', fontSize: '14px', fontWeight: '400', fontFamily: 'Roboto', overflowX: 'visible', overflowY: 'visible', textOverflow: 'clip', whiteSpace: 'normal', lineClamp: 'none', webkitLineClamp: 'none', ...style },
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
    click() { if (onClick) onClick(this); },
    querySelectorAll(sel) {
      const out = [];
      const match = (n) => {
        if (sel === '*') return true;
        return sel.split(',').some((s) => {
          s = s.trim();
          if (s.startsWith('.')) return n.classList.contains(s.slice(1));
          if (s.startsWith('[') && s.endsWith(']')) {
            const inner = s.slice(1, -1);
            const [k, v] = inner.split('=');
            if (v !== undefined) return n.getAttribute(k) === v.replace(/^["']|["']$/g, '');
            return n.hasAttribute(k);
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
  globalThis.getComputedStyle = (el, pseudo) => {
    if (pseudo === '::after' && el._afterStyle) return el._afterStyle;
    return el._style || { display: 'block', visibility: 'visible', opacity: '1' };
  };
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

test('batches.mjs gives dialog cases dedicated dialog + narrow screens (#2212)', () => {
  const cases = [
    {
      id: 'dialog-confirm-dark',
      frames: [],
      dialog: 'confirm',
      device_viewports: ['narrow'],
      card: { type: 'tile', entity: 'light.hall_lamp', tap_action: { action: 'toggle', confirmation: { text: 'Sure?' } } },
      fixture: { states: { 'light.hall_lamp': { state: 'on', attributes: {} } } },
    },
  ];
  assert.equal(batchKey(cases[0]), 'dialog:dialog-confirm-dark');
  assert.equal(batchSections(cases), null);
  assert.deepEqual(screenExtras(cases[0]), { dialog: 'confirm' });
  const planned = planBatches(cases, { heightOf: () => 200 });
  assert.equal(planned.length, 2);
  assert.equal(planned[0].viewport, undefined);
  assert.equal(planned[0].dialog, 'confirm');
  assert.equal(planned[1].viewport, 'narrow');
  assert.equal(planned[1].dialog, 'confirm');
  const manifest = batchManifest({ id: 'b000', cases: ['dialog-confirm-dark'], view: 'b000', dialog: 'confirm' }, cases);
  assert.equal(manifest.dialog, 'confirm');
});

test('actionDialog clicks tile card inside ha-tile-container shadow root and detects open dialog-box for confirm (#2212)', async () => {
  let clicked = 0;
  let wrongClicks = 0;
  const bg = makeEl('div', { attrs: { class: 'background', role: 'button' }, onClick: () => { clicked++; } });
  const container = makeEl('ha-tile-container', { shadow: [bg] });
  const card = makeEl('ha-card', { children: [container], onClick: () => { wrongClicks++; } });
  const tile = makeEl('hui-tile-card', { shadow: [card] });
  await withFakeDom([tile], () => {
    assert.equal(actionDialog({ dialogKind: 'confirm' }), null);
    assert.equal(clicked, 1);
    assert.equal(wrongClicks, 0);
    // Second call within 5 s must not double-click.
    assert.equal(actionDialog({ dialogKind: 'confirm' }), null);
    assert.equal(clicked, 1);
  });

  const dlg = makeEl('dialog', { rect: makeBox(250, 260, 580, 180) });
  const wa = makeEl('wa-dialog', { shadow: [dlg] });
  const ha = makeEl('ha-dialog', { shadow: [wa] });
  const box = makeEl('dialog-box', { shadow: [ha] });
  await withFakeDom([tile, box], () => {
    const open = actionDialog({ dialogKind: 'confirm' });
    assert.ok(open);
    assert.equal(open.el, dlg);
    assert.equal(open.mode, 'dialog');
    assert.equal(open.host, 'dialog-box');
  });
});

test("actionDialog clicks an entities row's own button for confirm, not the row (#3886)", async () => {
  let clicked = 0;
  let rowClicks = 0;
  const button = makeEl('ha-button', { onClick: () => { clicked++; } });
  const generic = makeEl('hui-generic-entity-row', { children: [button], onClick: () => { rowClicks++; } });
  const row = makeEl('hui-script-entity-row', { shadow: [generic] });
  await withFakeDom([makeEl('hui-entities-card', { shadow: [row] })], () => {
    assert.equal(actionDialog({ dialogKind: 'confirm' }), null);
    assert.equal(clicked, 1);
    assert.equal(rowClicks, 0);
  });
});

test('actionDialog triggers alarm-modes and lock-commands features and detects dialog-enter-code (#2212)', async () => {
  let alarmClicks = 0;
  const optCur = makeEl('div', { attrs: { class: 'option selected' }, selected: true, onClick: () => { alarmClicks += 100; } });
  const optArm = makeEl('div', { attrs: { class: 'option' }, onClick: () => { alarmClicks++; } });
  const sel = makeEl('ha-control-select', { shadow: [optCur, optArm] });
  const alarmFeat = makeEl('hui-alarm-modes-card-feature', { shadow: [sel] });
  await withFakeDom([alarmFeat], () => {
    assert.equal(actionDialog({ dialogKind: 'code-number' }), null);
    assert.equal(alarmClicks, 1);
  });

  let lockClicks = 0;
  const lockBtnDisabled = makeEl('ha-control-button', { disabled: true, onClick: () => { lockClicks += 100; } });
  const lockBtnEnabled = makeEl('ha-control-button', { disabled: false, onClick: () => { lockClicks++; } });
  const lockFeat = makeEl('hui-lock-commands-card-feature', { shadow: [lockBtnDisabled, lockBtnEnabled] });
  await withFakeDom([lockFeat], () => {
    assert.equal(actionDialog({ dialogKind: 'code-text' }), null);
    assert.equal(lockClicks, 1);
  });

  const sheetDlg = makeEl('dialog', { rect: makeBox(0, 760, 720, 520) });
  const drawer = makeEl('wa-drawer', { shadow: [sheetDlg] });
  const adaptive = makeEl('ha-adaptive-dialog', { shadow: [drawer] });
  const enterCode = makeEl('dialog-enter-code', { shadow: [adaptive] });
  await withFakeDom([enterCode], () => {
    const open = actionDialog({ dialogKind: 'code-number' });
    assert.ok(open);
    assert.equal(open.el, sheetDlg);
    assert.equal(open.mode, 'bottom-sheet');
    assert.equal(open.host, 'dialog-enter-code');
  });
});

test("actionDialog clicks a logbook card's newest entry and detects dialog-logbook-detail (#3989)", async () => {
  const clicked = [];
  const entry = (name) => makeEl('ha-logbook-entry', { shadow: [makeEl('div', { attrs: { class: 'entry', role: 'button' }, onClick: () => clicked.push(name) })] });
  const list = makeEl('ha-logbook-renderer', { shadow: [entry('newest'), entry('older')] });
  await withFakeDom([list], () => {
    assert.equal(actionDialog({ dialogKind: 'logbook-detail' }), null);
    assert.equal(actionDialog({ dialogKind: 'logbook-detail' }), null);
    assert.deepEqual(clicked, ['newest']);
  });
  const dlg = makeEl('dialog', { rect: makeBox(0, 400, 720, 880) });
  const box = makeEl('dialog-logbook-detail', { shadow: [makeEl('ha-adaptive-dialog', { shadow: [makeEl('wa-drawer', { shadow: [dlg] })] })] });
  await withFakeDom([list, box], () => {
    const open = actionDialog({ dialogKind: 'logbook-detail' });
    assert.deepEqual([open.el, open.mode, open.host], [dlg, 'bottom-sheet', 'dialog-logbook-detail']);
  });
});

test("actionDialog clicks a calendar list's first event and detects dialog-calendar-event-detail", async () => {
  for (const name of ['ha-fc-event', 'fc-event']) {
    const clicked = [];
    const event = (title) => makeEl('div', { attrs: { class: name }, onClick: () => clicked.push(title) });
    const calendar = makeEl('ha-full-calendar', { shadow: [event('first'), event('second')] });
    await withFakeDom([calendar], () => {
      assert.equal(actionDialog({ dialogKind: 'calendar-event' }), null);
      assert.equal(actionDialog({ dialogKind: 'calendar-event' }), null);
      assert.deepEqual(clicked, ['first'], name);
    });
    const dlg = makeEl('dialog', { rect: makeBox(70, 300, 580, 260) });
    const box = makeEl('dialog-calendar-event-detail', { shadow: [makeEl('ha-dialog', { shadow: [makeEl('wa-dialog', { shadow: [dlg] })] })] });
    await withFakeDom([calendar, box], () => {
      const open = actionDialog({ dialogKind: 'calendar-event' });
      assert.deepEqual([open.el, open.mode, open.host], [dlg, 'dialog', 'dialog-calendar-event-detail']);
    });
  }
});

test("actionDialog presses a media card's speakers and detects dialog-join-media-players (#4416)", async () => {
  let presses = 0;
  const join = makeEl('ha-icon-button', { attrs: { class: 'join-media' }, onClick: () => { presses++; } });
  const card = makeEl('hui-media-control-card', { shadow: [join] });
  await withFakeDom([card], () => {
    assert.equal(actionDialog({ dialogKind: 'speakers' }), null);
    assert.equal(actionDialog({ dialogKind: 'speakers' }), null);
    assert.equal(presses, 1);
  });
  const dlg = makeEl('dialog', { rect: makeBox(310, 294, 580, 312) });
  const box = makeEl('dialog-join-media-players', { shadow: [makeEl('ha-dialog', { shadow: [makeEl('wa-dialog', { shadow: [dlg] })] })] });
  await withFakeDom([card, box], () => {
    const open = actionDialog({ dialogKind: 'speakers' });
    assert.deepEqual([open.el, open.mode, open.host], [dlg, 'dialog', 'dialog-join-media-players']);
  });
});

test('a code dialog capture hides the blinking caret without blurring the input (#2220)', async () => {
  const input = makeEl('input');
  input.blur = () => assert.fail('code field lost focus');
  const field = makeEl('ha-input', { shadow: [input] });
  const dialog = makeEl('wa-dialog', { shadow: [makeEl('dialog')], children: [field] });
  await withFakeDom([makeEl('dialog-enter-code', { shadow: [dialog] })], () => {
    actionDialog({ dialogKind: 'code-text' });
    assert.equal(input.style.caretColor, undefined);
    actionDialog({ dialogKind: 'code-text', freeze: true });
    assert.equal(input.style.caretColor, 'transparent');
  });
});

test('code captures wait for the requested input focus, including during freeze (#3449)', async () => {
  for (const dialogKind of ['code-text', 'code-number']) {
    const input = makeEl('input');
    const inner = makeEl('wa-input', { shadow: [input] });
    const field = makeEl('ha-input', { attrs: { id: 'code', autofocus: '' }, shadow: [inner] });
    const dialog = makeEl('wa-dialog', { shadow: [makeEl('dialog')], children: [field] });
    const host = makeEl('dialog-enter-code', { shadow: [dialog] });
    const other = makeEl('input');
    const outside = makeEl('ha-input', { attrs: { id: 'code', autofocus: '' }, shadow: [other] });
    outside.shadowRoot.activeElement = other;
    let requests = 0;
    input.focus = () => { requests++; };
    await withFakeDom([outside, host], async () => {
      const pending = async (freeze = false) => (await pageProbe({
        dialogKind, freeze, dialog: actionDialog({ dialogKind, freeze }),
      })).codeFocusPending;
      assert.equal(await pending(), true, 'another field has focus');
      assert.equal(requests, 1);
      inner.shadowRoot.activeElement = input;
      assert.equal(await pending(), false);
      assert.equal(await pending(true), false);
      assert.equal(input.style.caretColor, 'transparent');
      inner.shadowRoot.activeElement = null;
      assert.equal(await pending(true), true, 'focus lost during capture');
      assert.equal(requests, 1, 'a frozen probe only observes focus');
      delete field._attrs.autofocus;
      assert.equal(await pending(), false, 'HA omits autofocus on narrow screens');
      assert.equal(requests, 1);
      inner.shadowRoot = null;
      assert.equal(await pending(), true, 'the input has not rendered yet');
    });
  }
});

test('pageProbe emits action dialog slot and header/footer/handle regions (#2212)', async () => {
  const handle = makeEl('div', { attrs: { class: 'handle' }, rect: makeBox(0, 760, 720, 16) });
  handle._afterStyle = { width: '40px', height: '4px' };
  const header = makeEl('ha-dialog-header', { rect: makeBox(0, 776, 720, 48) });
  const footer = makeEl('ha-dialog-footer', { attrs: { slot: 'footer' }, rect: makeBox(0, 1212, 720, 68) });
  const dlg = makeEl('dialog', { rect: makeBox(0, 760, 720, 520) });
  const drawer = makeEl('wa-drawer', { shadow: [dlg] });
  const bottomSheet = makeEl('ha-bottom-sheet', { shadow: [handle, drawer], children: [header, footer] });
  const adaptive = makeEl('ha-adaptive-dialog', { shadow: [bottomSheet], children: [header, footer] });
  const enterCode = makeEl('dialog-enter-code', { shadow: [adaptive] });
  await withFakeDom([enterCode], async () => {
    const out = await pageProbe({ dialogKind: 'code-text', dialog: { el: dlg, mode: 'bottom-sheet', host: 'dialog-enter-code' } });
    assert.equal(out.slots.length, 1);
    assert.equal(out.slots[0].type, 'dialog-enter-code');
    assert.equal(out.slots[0].mode, 'bottom-sheet');
    const regNames = out.regions.map((r) => r.name);
    assert.ok(regNames.includes('handle'), `expected handle region, got ${regNames}`);
    assert.ok(regNames.includes('header'), `expected header region, got ${regNames}`);
    assert.ok(regNames.includes('footer'), `expected footer region, got ${regNames}`);
  });
});

test('pageProbe skips unrendered 0x0 fallback ha-dialog-header inside ha-dialog shadow root (#2212)', async () => {
  const hiddenFallbackHeader = makeEl('ha-dialog-header', { rect: makeBox(0, 0, 0, 0) });
  const slottedHeader = makeEl('ha-dialog-header', { attrs: { slot: 'header' }, rect: makeBox(250, 2610, 580, 68) });
  const footer = makeEl('ha-dialog-footer', { attrs: { slot: 'footer' }, rect: makeBox(250, 2721, 580, 68) });
  const dlg = makeEl('dialog', { rect: makeBox(250, 2610, 580, 179) });
  const wa = makeEl('wa-dialog', { shadow: [dlg], children: [hiddenFallbackHeader] });
  const ha = makeEl('ha-dialog', { shadow: [wa], children: [slottedHeader, footer] });
  const box = makeEl('dialog-box', { shadow: [ha] });
  await withFakeDom([box], async () => {
    const out = await pageProbe({ dialogKind: 'confirm', dialog: { el: dlg, mode: 'dialog', host: 'dialog-box' } });
    const hdr = out.regions.find((r) => r.name === 'header');
    assert.ok(hdr, `expected visible slotted header region, got ${JSON.stringify(out.regions)}`);
    assert.equal(hdr.box.h, 68);
  });
});

test('actionDialog retries after 5 s using unfrozen monotonic clock even when Date.now is frozen (#2212)', async () => {
  let clicked = 0;
  const bg = makeEl('div', { attrs: { class: 'background', role: 'button' }, onClick: () => { clicked++; } });
  const container = makeEl('ha-tile-container', { shadow: [bg] });
  const tile = makeEl('hui-tile-card', { shadow: [makeEl('ha-card', { children: [container] })] });
  const origDateNow = Date.now;
  const origPerf = globalThis.performance;
  let monoMs = 1000;
  try {
    Date.now = () => 1_700_000_000_000; // frozen wall clock, matching content.js holdClock
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: { now: () => monoMs } });
    await withFakeDom([tile], () => {
      assert.equal(actionDialog({ dialogKind: 'confirm' }), null);
      assert.equal(clicked, 1);
      // Within 5 s on the monotonic clock: no retry yet.
      monoMs = 5500;
      assert.equal(actionDialog({ dialogKind: 'confirm' }), null);
      assert.equal(clicked, 1);
      // Past 5 s on the monotonic clock while Date.now is still frozen: must retry.
      monoMs = 6200;
      assert.equal(actionDialog({ dialogKind: 'confirm' }), null);
      assert.equal(clicked, 2);
    });
  } finally {
    Date.now = origDateNow;
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: origPerf });
  }
});

test('pageProbe does not apply -webkit-line-clamp across a flex container such as ha-alert (#3774)', async () => {
  // Five lines of text ("line1 line2 line3 line4 line5"): one inside a flex ha-alert (must stay 5 lines, unclipped),
  // and one directly inside a block <p> under the same -webkit-line-clamp: 3 box (must still clamp to 3 lines).
  const text = 'line1 line2 line3 line4 line5';
  const alertContent = makeEl('div', { rect: makeBox(20, 20, 120, 80), text });
  const alertFlex = makeEl('div', { rect: makeBox(10, 10, 140, 100), style: { display: 'flex' }, children: [alertContent] });
  const plainP = makeEl('p', { rect: makeBox(20, 130, 120, 80), text });
  const desc = makeEl('div', {
    rect: makeBox(10, 10, 160, 220),
    style: { display: '-webkit-box', webkitLineClamp: '3', overflowX: 'hidden', overflowY: 'hidden' },
    children: [alertFlex, plainP],
  });
  const card = makeEl('ha-card', { rect: makeBox(0, 0, 200, 240), children: [desc] });
  await withFakeDom([card], async () => {
    const origCreateRange = globalThis.document.createRange;
    globalThis.document.body.appendChild = (c) => c;
    globalThis.document.createElement = () => ({ style: {}, firstChild: { nodeType: 3, data: '…', parentElement: null }, remove() {} });
    globalThis.document.createRange = () => {
      let node = null, s = 0, e = 0;
      const boxFor = (n, i) => {
        if (!n.parentElement) return makeBox(0, 0, 8, 16);
        const baseY = n.parentElement === plainP ? 130 : 20;
        const line = Math.floor(i / 6);
        const col = i % 6;
        return makeBox(20 + col * 8, baseY + line * 16, 8, 16);
      };
      return {
        selectNodeContents(n) { node = n; s = 0; e = (n.data || '').length; },
        setStart(n, i) { node = n; s = i; },
        setEnd(n, i) { node = n; e = i; },
        getBoundingClientRect() {
          if (!node) return makeBox(0, 0, 0, 0);
          return boxFor(node, s);
        },
        getClientRects() {
          if (!node || e <= s) return [];
          if (e - s === 1) return [boxFor(node, s)];
          return [0, 1, 2, 3, 4].map((line) => makeBox(20, (node.parentElement === plainP ? 130 : 20) + line * 16, 48, 16));
        },
      };
    };
    try {
      const out = await pageProbe({ dialogKind: 'confirm', dialog: { el: card, mode: 'dialog', host: 'ha-card' } });
      const alertText = out.texts.find((t) => t.box.y < 100);
      const plainText = out.texts.find((t) => t.box.y >= 100);
      assert.ok(alertText, `expected alert text in dump, got ${JSON.stringify(out.texts)}`);
      assert.ok(plainText, `expected plain text in dump, got ${JSON.stringify(out.texts)}`);
      assert.equal(alertText.lines, 5, `ha-alert inside flex must not be line-clamped: ${JSON.stringify(alertText)}`);
      assert.equal(alertText.ellipsized, false);
      assert.equal(plainText.lines, 3, `plain paragraph under -webkit-line-clamp: 3 must stay clamped: ${JSON.stringify(plainText)}`);
      assert.equal(plainText.ellipsized, true);
    } finally {
      globalThis.document.createRange = origCreateRange;
    }
  });
});
