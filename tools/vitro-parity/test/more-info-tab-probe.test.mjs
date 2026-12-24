import test from 'node:test';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { batchManifest, planBatches } from '../lib/batches.mjs';
import { moreInfoDialog, pageProbe } from '../lib/devicepage.mjs';

function makeEl(tag, { attrs = {}, props = {}, rect = { x: 0, y: 0, width: 580, height: 640 }, children = [], shadow = null } = {}) {
  const el = {
    localName: tag,
    tagName: tag.toUpperCase(),
    nodeType: 1,
    childNodes: children,
    children,
    parentNode: null,
    style: {},
    classList: { contains: () => false },
    getBoundingClientRect: () => ({ left: rect.x, top: rect.y, right: rect.x + rect.width, bottom: rect.y + rect.height, ...rect }),
    getAttribute: (k) => (k in attrs ? attrs[k] : null),
    hasAttribute: (k) => k in attrs,
    matches: (sel) => sel === tag,
    querySelectorAll(sel) {
      const out = [];
      const walk = (node) => {
        for (const c of node.children || []) {
          if (sel === '*' || c.localName === sel
            || (sel === 'ha-icon-button[slot="headerActionItems"]' && c.localName === 'ha-icon-button' && c.getAttribute('slot') === 'headerActionItems')) {
            out.push(c);
          }
          walk(c);
        }
      };
      walk(this);
      return out;
    },
    querySelector(sel) { return this.querySelectorAll(sel)[0] || null; },
    ...props,
  };
  for (const c of children) c.parentNode = el;
  if (shadow) {
    shadow.host = el;
    el.shadowRoot = shadow;
  }
  return el;
}

function makeShadow(children = []) {
  const sr = {
    nodeType: 11,
    children,
    childNodes: children,
    host: null,
    querySelectorAll(sel) {
      const out = [];
      const walk = (node) => {
        for (const c of node.children || []) {
          if (sel === '*' || c.localName === sel
            || (sel === 'ha-icon-button[slot="headerActionItems"]' && c.localName === 'ha-icon-button' && c.getAttribute('slot') === 'headerActionItems')) {
            out.push(c);
          }
          walk(c);
        }
      };
      walk(this);
      return out;
    },
    querySelector(sel) { return this.querySelectorAll(sel)[0] || null; },
  };
  for (const c of children) c.parentNode = sr;
  return sr;
}

test('batches.mjs carries more_info_tab through planBatches and batchManifest (#2226)', () => {
  const c = {
    id: 'more-info-light-history-tab-dark',
    dark: true,
    more_info: 'light.kitchen_ceiling',
    more_info_tab: 'history',
    device_viewports: ['narrow'],
    card: { type: 'tile', entity: 'light.kitchen_ceiling' },
    fixture: { states: { 'light.kitchen_ceiling': { state: 'on', attributes: { friendly_name: 'Kitchen' } } } },
  };
  const batches = planBatches([c], { refs: new Map(), heightOf: () => 200 });
  assert.equal(batches.length, 2);
  assert.equal(batches[0].more_info_tab, 'history');
  assert.equal(batches[1].more_info_tab, 'history');
  assert.equal(batches[1].viewport, 'narrow');

  const manifest = batchManifest(batches[0], [c]);
  assert.equal(manifest.more_info, 'light.kitchen_ceiling');
  assert.equal(manifest.more_info_tab, 'history');
});

test('moreInfoDialog clicks History header button once and waits for ha-more-info-history-and-logbook (#2226)', () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  try {
    let historyClicks = 0;
    let settingsClicks = 0;
    let showHistory = false;
    const dialogEl = makeEl('dialog', { rect: { x: 250, y: 40, width: 580, height: 600 } });
    const waDialog = makeEl('wa-dialog', { shadow: makeShadow([dialogEl]) });
    const settingsBtn = makeEl('ha-icon-button', {
      attrs: { slot: 'headerActionItems' },
      props: { label: 'Settings', click: () => { settingsClicks++; } },
    });
    const historyBtn = makeEl('ha-icon-button', {
      attrs: { slot: 'headerActionItems' },
      props: { label: 'History', click: () => { historyClicks++; showHistory = true; } },
    });
    const infoEl = makeEl('ha-more-info-info');
    const histShadow = makeShadow([]);
    const histEl = makeEl('ha-more-info-history-and-logbook', { shadow: histShadow });
    const miShadow = makeShadow([waDialog, settingsBtn, historyBtn, infoEl]);
    const mi = makeEl('ha-more-info-dialog', {
      shadow: miShadow,
      props: {
        hass: { localize: (k) => (k === 'ui.dialogs.more_info_control.history' ? 'History' : k) },
      },
    });
    const body = makeEl('body', { children: [mi] });
    globalThis.window = { devicePixelRatio: 1.5 };
    globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });
    globalThis.document = {
      body,
      querySelector: (sel) => (sel === 'ha-more-info-dialog' ? mi : null),
      querySelectorAll: (sel) => body.querySelectorAll(sel),
    };

    // First poll: on Controls view -> clicks History button, returns null (never returns Controls as ready).
    const first = moreInfoDialog({ moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' });
    assert.equal(first, null);
    assert.equal(historyClicks, 1);
    assert.equal(settingsClicks, 0);

    // Second poll while still transitioning (ha-more-info-history-and-logbook not mounted yet): must NOT click again.
    const second = moreInfoDialog({ moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' });
    assert.equal(second, null);
    assert.equal(historyClicks, 1);

    // Mount ha-more-info-history-and-logbook while still loading (no chart/timeline canvas yet): must wait (return null).
    assert.equal(showHistory, true);
    miShadow.children = [waDialog, histEl];
    miShadow.childNodes = [waDialog, histEl];
    assert.equal(moreInfoDialog({ moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' }), null,
      'must wait until a real chart/timeline canvas is drawn inside ha-more-info-history-and-logbook');
    assert.equal(historyClicks, 1);

    // Spinner alongside canvas: still loading, must wait.
    const canvasEl = makeEl('canvas', { rect: { x: 274, y: 156, width: 532, height: 60 }, props: { width: 798, height: 90 } });
    const spinnerEl = makeEl('ha-spinner', { rect: { x: 500, y: 180, width: 32, height: 32 } });
    const chartWrap = makeEl('state-history-charts', { shadow: makeShadow([canvasEl, spinnerEl]) });
    histShadow.children = [chartWrap];
    histShadow.childNodes = [chartWrap];
    assert.equal(moreInfoDialog({ moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' }), null,
      'must wait while a spinner is still visible inside the History tab');

    // Spinner gone and canvas drawn with non-zero buffer + rect: ready.
    chartWrap.shadowRoot.children = [canvasEl];
    chartWrap.shadowRoot.childNodes = [canvasEl];
    const third = moreInfoDialog({ moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' });
    assert.ok(third, 'returns open dialog once ha-more-info-history-and-logbook has a drawn chart/timeline');
    assert.equal(third.mode, 'dialog');
    assert.equal(third.tab, 'history');
  } finally {
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
  }
});

test('moreInfoDialog retries clicking History after 5 s on unfrozen monotonic clock when Date.now is frozen (#2226)', () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const origDateNow = Date.now;
  const origPerf = globalThis.performance;
  let monoMs = 1000;
  try {
    let historyClicks = 0;
    const dialogEl = makeEl('dialog', { rect: { x: 250, y: 40, width: 580, height: 600 } });
    const waDialog = makeEl('wa-dialog', { shadow: makeShadow([dialogEl]) });
    const historyBtn = makeEl('ha-icon-button', {
      attrs: { slot: 'headerActionItems' },
      props: { label: 'History', click: () => { historyClicks++; } },
    });
    const infoEl = makeEl('ha-more-info-info');
    const mi = makeEl('ha-more-info-dialog', {
      shadow: makeShadow([waDialog, historyBtn, infoEl]),
      props: { hass: { localize: () => 'History' } },
    });
    const body = makeEl('body', { children: [mi] });
    globalThis.window = { devicePixelRatio: 1.5 };
    globalThis.document = {
      body,
      querySelector: (sel) => (sel === 'ha-more-info-dialog' ? mi : null),
      querySelectorAll: (sel) => body.querySelectorAll(sel),
    };
    Date.now = () => 1_700_000_000_000;
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: { now: () => monoMs } });

    assert.equal(moreInfoDialog({ moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' }), null);
    assert.equal(historyClicks, 1);
    monoMs = 5500;
    assert.equal(moreInfoDialog({ moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' }), null);
    assert.equal(historyClicks, 1);
    monoMs = 6200;
    assert.equal(moreInfoDialog({ moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' }), null);
    assert.equal(historyClicks, 2);
  } finally {
    Date.now = origDateNow;
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: origPerf });
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
  }
});

test('moreInfoDialog refuses to click Settings when History button is absent (#2226)', () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  try {
    let settingsClicks = 0;
    const dialogEl = makeEl('dialog', { rect: { x: 250, y: 40, width: 580, height: 600 } });
    const waDialog = makeEl('wa-dialog', { shadow: makeShadow([dialogEl]) });
    const settingsBtn = makeEl('ha-icon-button', {
      attrs: { slot: 'headerActionItems' },
      props: { label: 'Settings', click: () => { settingsClicks++; } },
    });
    const infoEl = makeEl('ha-more-info-info');
    const mi = makeEl('ha-more-info-dialog', {
      shadow: makeShadow([waDialog, settingsBtn, infoEl]),
      props: { hass: { localize: () => 'History' } },
    });
    const body = makeEl('body', { children: [mi] });
    globalThis.window = { devicePixelRatio: 1.5 };
    globalThis.document = {
      body,
      querySelector: () => null,
      querySelectorAll: (sel) => body.querySelectorAll(sel),
    };

    const res = moreInfoDialog({ moreInfo: 'sensor.temp', moreInfoTab: 'history' });
    assert.equal(res, null);
    assert.equal(settingsClicks, 0);
  } finally {
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
  }
});

async function withDialogProbe(run) {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevCS = globalThis.getComputedStyle;
  const prevShadowRoot = globalThis.ShadowRoot;
  const prevInnerW = globalThis.innerWidth;
  const prevInnerH = globalThis.innerHeight;
  const prevScrollX = globalThis.scrollX;
  const prevScrollY = globalThis.scrollY;
  const prevCE = globalThis.customElements;
  try {
    globalThis.ShadowRoot = class FakeShadowRoot {};
    const dialogEl = makeEl('dialog', { rect: { x: 250, y: 40, width: 580, height: 600 } });
    const body = makeEl('body', { children: [dialogEl] });
    globalThis.window = { devicePixelRatio: 1.5, innerWidth: 1080, innerHeight: 720 };
    globalThis.innerWidth = 1080;
    globalThis.innerHeight = 720;
    globalThis.scrollX = 0;
    globalThis.scrollY = 0;
    globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1', overflowX: 'visible', overflowY: 'visible', color: 'rgb(255, 255, 255)', fontSize: '14px', fontWeight: '400' });
    globalThis.customElements = { get: () => true };
    globalThis.document = {
      body,
      documentElement: { scrollWidth: 1080, scrollHeight: 720 },
      querySelector: () => null,
      querySelectorAll: (sel) => body.querySelectorAll(sel),
      createTreeWalker: () => ({ nextNode: () => null }),
      createRange: () => ({ selectNodeContents() {}, getClientRects: () => [] }),
    };

    await run(dialogEl, body);
  } finally {
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.getComputedStyle = prevCS;
    globalThis.ShadowRoot = prevShadowRoot;
    globalThis.innerWidth = prevInnerW;
    globalThis.innerHeight = prevInnerH;
    globalThis.scrollX = prevScrollX;
    globalThis.scrollY = prevScrollY;
    globalThis.customElements = prevCE;
  }
}

test('pageProbe propagates dialog.tab onto slot 0 (#2226)', async () => {
  await withDialogProbe(async (dialogEl) => {
    const out = await pageProbe({ moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history', dialog: { el: dialogEl, mode: 'dialog', tab: 'history' } });
    assert.equal(out.slots.length, 1);
    assert.equal(out.slots[0].tab, 'history');
  });
});

test('the generated porch camera gets a stream only in the device dialog fixture (#2365)', async () => {
  const url = new URL('../../../engines/engine-vitro/src/test/parity/corpus/x-census-picture-entity-camera.json', import.meta.url);
  const porch = { id: 'porch', ...JSON.parse(readFileSync(url, 'utf8')) };
  const entity = porch.card.entity;
  const original = structuredClone(porch.fixture);
  const plan = (c) => planBatches([c], { heightOf: () => 200 })[0].fixture.states[entity].attributes;
  const sheet = { ...porch, more_info: entity };
  const attributes = plan(sheet);
  assert.ok(attributes.access_token, 'the fake must supply the input to computeMJPEGStreamUrl');
  await withDialogProbe(async (dialog) => {
    const hass = { states: { [entity]: { attributes } }, hassUrl: (path) => 'https://homeassistant.local' + path };
    document.querySelector = (sel) => sel === 'home-assistant' ? { hass } : null;
    assert.equal((await pageProbe({ moreInfo: entity, dialog: { el: dialog } })).cameraPending, true);
  });
  assert.deepEqual(porch.fixture, original);
  assert.deepEqual(plan(porch), original.states[entity].attributes);
  porch.fixture.states[entity].attributes.supported_features = 2;
  assert.equal(plan(sheet).access_token, undefined, 'STREAM camera');
  porch.fixture.states[entity].attributes.supported_features = 0;
  porch.fixture.states[entity].attributes.access_token = 'rotated';
  assert.equal(plan(sheet).access_token, 'rotated');
});

test('camera More Info waits even before the dialog mounts (#2365)', async () => {
  await withDialogProbe(async () => {
    const entity = 'camera.porch';
    const attributes = { supported_features: 0, access_token: 'fixture' };
    const hass = { states: { [entity]: { attributes } }, hassUrl: (path) => 'https://homeassistant.local' + path };
    document.querySelector = (sel) => sel === 'home-assistant' ? { hass } : null;
    for (const passive of [false, true]) {
      const result = await pageProbe({ moreInfo: entity, passive, dialog: null });
      assert.equal(result.slots.length, 0);
      assert.equal(result.cameraPending, true, 'the dialog has not opened yet');
    }
  });
});

test('camera More Info waits for this stream image on every page, even for a reused URL (#2365)', async () => {
  const entity = 'camera.porch';
  const src = 'https://homeassistant.local/api/camera_proxy_stream/' + entity + '?token=fixture';
  for (const [passive, dark, state] of [[false, true, 'idle'], [true, false, 'unavailable'], [false, false, 'unavailable'], [true, true, 'idle']]) {
    await withDialogProbe(async (dialog, body) => {
      const attributes = { supported_features: 0, access_token: 'fixture' };
      const hass = { states: { [entity]: { state, attributes } }, themes: { darkMode: dark }, hassUrl: (path) => 'https://homeassistant.local' + path };
      document.querySelector = (sel) => sel === 'home-assistant' ? { hass } : null;
      const pending = async () => (await pageProbe({ moreInfo: entity, passive, dialog: { el: dialog } })).cameraPending;
      const player = (img) => makeEl('ha-mjpeg-player', {
        props: { src }, shadow: { ...makeShadow(), querySelector: (sel) => sel === 'img#stream' ? img : null },
      });
      const decoded = { naturalWidth: 480, naturalHeight: 270, src, currentSrc: src, complete: false, classList: { contains: () => false } };
      const background = player(decoded);
      body.children.push(background);
      background.parentNode = body;
      assert.equal(await pending(), true, 'background stream cannot stand in for a missing player');
      const img = { ...decoded, naturalWidth: 0, naturalHeight: 0 };
      const live = player(img);
      dialog.children.push(live);
      live.parentNode = dialog;
      assert.equal(await pending(), true, 'no first frame');
      Object.assign(img, decoded);
      img.currentSrc = src + '-previous';
      assert.equal(await pending(), true, 'decoded pixels belong to the previous request');
      img.src = img.currentSrc;
      assert.equal(await pending(), true, 'player changed source before the image updated');
      Object.assign(img, decoded);
      img.classList = { contains: (name) => name === 'loading' };
      assert.equal(await pending(), true, 'HA still covers the image');
      img.classList = decoded.classList;
      assert.equal(await pending(), false, 'a live MJPEG response never completes');
      live.src = src + '-new';
      assert.equal(await pending(), true, 'player requested another URL');
      live.src = src;
      attributes.access_token = 'rotated';
      assert.equal(await pending(), true, 'the whole player still uses the previous token');
      live.src = img.src = img.currentSrc = src.replace('fixture', 'rotated');
      assert.equal(await pending(), false, 'new frame after rotation');
      attributes.access_token = 'fixture';
      live.src = img.src = img.currentSrc = 'https://homeassistant.local/api/camera_proxy/' + entity;
      assert.equal(await pending(), true, 'poster is not the stream');
      live.src = img.src = img.currentSrc = src;
      img.naturalWidth = 0;
      assert.equal(await pending(), true, 'same URL restarted');
      attributes.supported_features = 2;
      assert.equal(await pending(), state !== 'unavailable', 'only an available STREAM camera needs video');
      attributes.supported_features = 0;
      delete attributes.access_token;
      assert.equal(await pending(), false, 'no MJPEG URL');
    });
  }
});

test('camera More Info waits for its HLS frame and settled player around the screenshot (#3248)', async () => {
  for (const passive of [false, true]) {
    await withDialogProbe(async (dialog) => {
      const entity = 'camera.porch';
      const state = { state: 'streaming', attributes: { supported_features: 2, frontend_stream_type: 'hls' } };
      const hass = { states: { [entity]: state } };
      document.querySelector = (sel) => sel === 'home-assistant' ? { hass } : null;
      const probe = (freeze = false) => pageProbe({ moreInfo: entity, passive, freeze, dialog: { el: dialog } });
      const frame = { paused: true, readyState: 2, videoWidth: 480, videoHeight: 270 };
      const hls = (video) => makeEl('ha-hls-player', { props: { entityid: entity }, shadow: makeShadow([video]) });
      const other = hls(makeEl('video', { props: frame }));
      document.body.children.push(other);
      other.parentNode = document.body;
      assert.equal((await probe()).cameraPending, true, 'a decoded video behind the dialog cannot settle it');
      const video = makeEl('video', { props: { ...frame, readyState: 1 }, rect: { x: 0, y: 116, width: 720, height: 405 } });
      const stream = hls(video);
      const status = { connecting: false };
      const player = makeEl('ha-camera-player', { props: { _status: status }, shadow: makeShadow([stream]) });
      dialog.children.push(player);
      player.parentNode = dialog;
      assert.equal((await probe()).cameraPending, true, 'metadata and a poster are not a decoded frame');
      video.readyState = 2;
      status.connecting = true;
      assert.equal((await probe()).cameraPending, true, 'HA still shows Connecting');
      status.connecting = false;
      const callbacks = [];
      let emptied;
      video.addEventListener = (name, handler) => { if (name === 'emptied') emptied = handler; };
      video.currentSrc = 'blob:first';
      video.requestVideoFrameCallback = (cb) => callbacks.push(cb);
      assert.equal((await probe()).cameraWait, 'waiting for a presented frame');
      assert.equal((await probe()).cameraPending, true, 'the decoded first frame is still behind the poster');
      assert.equal(callbacks.length, 1);
      video.currentSrc = 'blob:replacement';
      callbacks.shift()();
      assert.equal((await probe()).cameraPending, true, 'a late callback from the old source cannot settle it');
      callbacks.shift()();
      const ready = await probe();
      assert.equal(ready.cameraPending, false);
      assert.deepEqual(ready.cameraBox, { x: 0, y: 116, w: 720, h: 405 });
      emptied();
      assert.equal((await probe()).cameraPending, true, 'the same URL was reloaded');
      callbacks.shift()();
      assert.equal((await probe()).cameraPending, false);
      stream.entityid = 'camera.other';
      assert.equal((await probe()).cameraPending, true, 'the previous camera is still loaded');
      stream.entityid = entity;
      delete state.attributes.frontend_stream_type;
      assert.equal((await probe()).cameraPending, false, 'the mounted player is authoritative');
      stream.localName = 'ha-web-rtc-player';
      state.attributes.frontend_stream_type = 'web_rtc';
      video.srcObject = {};
      assert.equal((await probe()).cameraPending, true, 'a new MediaStream needs its own frame');
      callbacks.shift()();
      assert.equal((await probe()).cameraPending, false);
      const controls = makeEl('ha-camera-stream-badge');
      const root = player.shadowRoot;
      const query = root.querySelectorAll.bind(root);
      root.querySelectorAll = (sel) => sel.includes('ha-camera-stream-badge') ? [controls] : query(sel);
      assert.equal((await probe()).cameraPending, false, 'ordinary polls allow the controls');
      assert.equal((await probe(true)).cameraPending, true, 'Live is still fading out');
      const style = globalThis.getComputedStyle;
      globalThis.getComputedStyle = (el) => el === controls ? { ...style(el), opacity: '0' } : style(el);
      assert.equal((await probe(true)).cameraPending, false);
      const pinned = makeEl('ha-icon-button');
      pinned.classList = { contains: (name) => name === 'pinned' || name === 'control' };
      root.querySelectorAll = (sel) => sel.includes('.control') ? [pinned] : query(sel);
      assert.equal((await probe(true)).cameraPending, false, 'pinned mute buttons stay visible');
      video.readyState = 0;
      assert.equal((await probe(true)).cameraPending, true, 'the stream restarted after the screenshot');
      state.state = 'unavailable';
      assert.equal((await probe()).cameraPending, false);
    });
  }
});

test('an unavailable camera waits for fullscreen to fade but keeps its status badge (#3451)', () =>
  withDialogProbe(async (dialog) => {
    const url = new URL('../../../engines/engine-vitro/src/test/parity/corpus/more-info-camera-unavailable.json', import.meta.url);
    const fixture = { id: 'more-info-camera-unavailable', ...JSON.parse(readFileSync(url, 'utf8')) };
    const { states } = planBatches([fixture], { heightOf: () => 200 })[0].fixture;
    document.querySelector = (sel) => sel === 'home-assistant' ? { hass: { states } } : null;
    const badge = makeEl('ha-camera-stream-badge', { props: { classList: { contains: (name) => name === 'visible' } } });
    const fullscreen = makeEl('ha-icon-button', { props: { classList: { contains: (name) => name === 'control' } } });
    const shadow = makeShadow([badge, fullscreen]);
    const query = shadow.querySelectorAll.bind(shadow);
    shadow.querySelectorAll = (sel) => sel.includes('.overlay .control') ? [badge, fullscreen] : query(sel);
    const player = makeEl('ha-camera-player', { shadow, props: { _status: { unavailable: true } } });
    dialog.children.push(player);
    player.parentNode = dialog;
    const probe = (freeze) => pageProbe({ moreInfo: fixture.more_info, passive: true, freeze, dialog: { el: dialog } });
    assert.equal((await probe(false)).cameraPending, false, 'normal polls allow the overlay');
    const waiting = await probe(true);
    assert.equal(waiting.cameraWait, 'controls still visible');
    assert.equal(waiting.cameraPending, true);
    const style = globalThis.getComputedStyle;
    globalThis.getComputedStyle = (el) => el === fullscreen ? { ...style(el), opacity: '0' } : style(el);
    const ready = await probe(true);
    assert.equal(ready.cameraPending, false);
    assert.equal(ready.cameraBox, null, 'no stream to wait for');
    player._status = { connecting: true };
    assert.equal((await probe(true)).cameraPending, false, 'Connecting also stays visible');
    player._status = { disconnected: 'home_assistant' };
    assert.equal((await probe(true)).cameraPending, false, 'Disconnected also stays visible');
    player._status = { connecting: false };
    assert.equal((await probe(true)).cameraPending, true, 'a fading Live badge is still transient');
    // A case that compares the controls (#2424): both have to be up, not gone.
    window.__gwOverlayShown = true;
    assert.equal((await probe(true)).cameraWait, 'controls not up yet', 'fullscreen is still hidden');
    globalThis.getComputedStyle = style;
    assert.equal((await probe(true)).cameraPending, false);
  }));

function streamFixture(dialog, type, children) {
  const entity = 'camera.porch';
  const attributes = { supported_features: 2, access_token: 'fixture' };
  const hass = { states: { [entity]: { state: 'streaming', attributes } }, hassUrl: (path) => 'https://homeassistant.local' + path };
  document.querySelector = (sel) => sel === 'home-assistant' ? { hass } : null;
  const player = makeEl('ha-camera-player', { props: { _status: { connecting: false, type } }, shadow: makeShadow(children) });
  dialog.children.push(player);
  player.parentNode = dialog;
  return (freeze = false, passive = false) => pageProbe({ moreInfo: entity, freeze, passive, dialog: { el: dialog } });
}

test('a STREAM camera that fell back to MJPEG waits for its current image', () =>
  withDialogProbe(async (dialog) => {
    const src = 'https://homeassistant.local/api/camera_proxy_stream/camera.porch?token=fixture';
    const img = makeEl('img', { props: { naturalWidth: 480, naturalHeight: 270, src, currentSrc: '' } });
    const shadow = makeShadow([img]);
    shadow.querySelector = (sel) => sel === 'img#stream' ? img : null;
    const mjpeg = makeEl('ha-mjpeg-player', { props: { src }, shadow });
    const probe = streamFixture(dialog, 'mjpeg', [mjpeg]);
    assert.equal((await probe()).cameraPending, true);
    img.currentSrc = src;
    assert.equal((await probe(true)).cameraPending, false);
    mjpeg.src = src + '-rotated';
    assert.equal((await probe(true)).cameraPending, true);
  }));

function playingVideo() {
  const video = makeEl('video', { props: {
    videoWidth: 480, videoHeight: 270, readyState: 2, paused: false,
    pause() { this.paused = true; },
    requestVideoFrameCallback(cb) { this.present = cb; return 7; },
  } });
  const root = makeShadow([video]);
  root.addEventListener = () => {};
  const stream = makeEl('ha-hls-player', { props: { entityid: 'camera.porch' }, shadow: root });
  return { stream, video };
}

function snapshotCard(rect, cameraImage = 'camera.porch') {
  const shadow = makeShadow();
  const card = makeEl('hui-image', { rect, props: { cameraImage }, shadow });
  shadow.querySelector = (sel) => sel === '.progress-container' ? makeEl('div') : null;
  return card;
}

for (const passive of [false, true]) {
  test(`a presented camera frame waits for the exposed snapshots (passive=${passive})`, () =>
    withDialogProbe(async (dialog, body) => {
      const { stream, video } = playingVideo();
      const probe = streamFixture(dialog, 'hls', [stream]);
      const first = snapshotCard({ x: 250, y: 25, width: 300, height: 160 });
      const second = snapshotCard({ x: 550, y: 25, width: 280, height: 160 }, 'camera.garage');
      body.children.push(first, second);
      assert.equal((await probe(false, passive)).cameraWait, 'waiting for a presented frame');
      video.present();
      assert.equal((await probe(false, passive)).cameraPending, true, 'no spinner before intersection');
      first.shadowRoot = makeShadow([makeEl('img')]);
      const waiting = await probe(true, passive);
      assert.equal(video.paused, true);
      assert.equal(waiting.cameraWait, 'waiting for a dashboard camera snapshot');
      assert.equal(waiting.dialogPending, 0);
      second.shadowRoot = makeShadow([makeEl('img')]);
      assert.equal((await probe(true, passive)).cameraPending, false);
    }));
}

test('a camera snapshot waits only where its scrollport exposes it outside the dialog', () =>
  withDialogProbe(async (dialog, body) => {
    const { stream, video } = playingVideo();
    const probe = streamFixture(dialog, 'hls', [stream]);
    const card = snapshotCard({ x: 250, y: 25, width: 300, height: 160 });
    const rect = { x: 250, y: 200, width: 300, height: 300 };
    const scroller = makeEl('div', { rect, shadow: makeShadow([card]) });
    body.children.push(scroller);
    const style = globalThis.getComputedStyle;
    globalThis.getComputedStyle = (el) => el === scroller ? { ...style(el), overflowY: 'auto', borderTopWidth: '2px' } : style(el);
    await probe();
    video.present();
    assert.equal((await probe(true)).cameraPending, false, 'scrolled out of view');
    rect.y = 38;
    assert.equal((await probe(true)).cameraPending, false, 'the dialog covers the entire visible part');
    rect.y = 37;
    assert.equal((await probe(true)).cameraPending, true, 'one pixel above the dialog is visible');
  }));

test('unseen snapshots, ordinary images, live players and settled placeholders cannot hold the camera dialog', () =>
  withDialogProbe(async (dialog, body) => {
    const { stream, video } = playingVideo();
    const probe = streamFixture(dialog, 'hls', [stream]);
    const inside = snapshotCard();
    inside.parentNode = dialog;
    dialog.children.push(inside);
    const hidden = snapshotCard();
    hidden.hidden = true;
    const live = snapshotCard();
    live.cameraView = 'live';
    const unavailable = snapshotCard();
    unavailable.shadowRoot = makeShadow([makeEl('ha-camera-placeholder')]);
    body.children.push(unavailable, hidden, live, snapshotCard(undefined, null),
      snapshotCard({ x: 260, y: 60, width: 200, height: 200 }),
      snapshotCard({ x: 10, y: 720, width: 200, height: 200 }),
      snapshotCard({ x: 10, y: 10, width: 0, height: 200 }));
    await probe();
    video.present();
    assert.equal((await probe(true)).cameraPending, false);
  }));

test('a frame presented after the hold pass needs one more frozen probe to pause playback', () =>
  withDialogProbe(async (dialog) => {
    const { stream, video } = playingVideo();
    const probe = streamFixture(dialog, 'hls', [stream]);
    assert.equal((await probe()).cameraPending, true);
    document.fonts = { get ready() { video.present(); return Promise.resolve(); } };
    assert.equal((await probe(true)).cameraPending, true);
    assert.equal(video.paused, false);
    assert.equal((await probe(true)).cameraPending, false);
    assert.equal(video.paused, true);
  }));

test('the active WebRTC player wins during handoff even before HLS is hidden', () =>
  withDialogProbe(async (dialog) => {
    const hls = playingVideo();
    const rtc = playingVideo();
    rtc.stream.localName = 'ha-web-rtc-player';
    const probe = streamFixture(dialog, 'web_rtc', [hls.stream, rtc.stream]);
    assert.equal((await probe()).cameraPending, true);
    rtc.video.present();
    assert.equal((await probe()).cameraPending, false);
    hls.stream.classList.contains = (name) => name === 'hidden';
    assert.equal((await probe()).cameraPending, false);
  }));

test('a second reload also drops the pending frame callback for the old resource', () =>
  withDialogProbe(async (dialog) => {
    const { stream, video } = playingVideo();
    const events = new EventTarget();
    video.addEventListener = events.addEventListener.bind(events);
    const cancelled = [];
    video.cancelVideoFrameCallback = (id) => cancelled.push(id);
    const probe = streamFixture(dialog, 'hls', [stream]);
    for (let i = 0; i < 2; i++) {
      assert.equal((await probe()).cameraPending, true);
      const late = video.present;
      events.dispatchEvent(new Event('emptied'));
      late();
    }
    assert.deepEqual(cancelled, [7, 7]);
    assert.equal((await probe()).cameraPending, true);
    video.present();
    assert.equal((await probe()).cameraPending, false);
  }));

test("camera More Info hands the run its stream's box, for the screenshot to show it painted (#2846)", async () => {
  // CI's narrow/more-info-camera-still: GeckoView had the frame decoded (naturalWidth, no `loading`, this src) and
  // drew its box one black fill. The run checks the box's pixels on the screenshot (ScreenReadiness.streamPending).
  const entity = 'camera.porch';
  const src = 'https://homeassistant.local/api/camera_proxy_stream/' + entity + '?token=fixture';
  for (const passive of [false, true]) {
    await withDialogProbe(async (dialog) => {
      const attributes = { supported_features: 0, access_token: 'fixture' };
      const hass = { states: { [entity]: { state: 'idle', attributes } }, hassUrl: (path) => 'https://homeassistant.local' + path };
      document.querySelector = (sel) => sel === 'home-assistant' ? { hass } : null;
      const probe = () => pageProbe({ moreInfo: entity, passive, dialog: { el: dialog } });
      assert.equal((await probe()).cameraBox, null, 'no player in the dialog yet: no box');
      const img = {
        naturalWidth: 480, naturalHeight: 270, src, currentSrc: src, complete: false, classList: { contains: () => false },
        getBoundingClientRect: () => ({ x: 0, y: 116, width: 720, height: 405, left: 0, top: 116, right: 720, bottom: 521 }),
      };
      const live = makeEl('ha-mjpeg-player', {
        props: { src }, shadow: { ...makeShadow(), querySelector: (sel) => sel === 'img#stream' ? img : null },
      });
      dialog.children.push(live);
      live.parentNode = dialog;
      const out = await probe();
      assert.equal(out.cameraPending, false, 'decoded');
      assert.deepEqual(out.cameraBox, { x: 0, y: 116, w: 720, h: 405 }, 'decoded is not painted: the run looks at this box');
      img.getBoundingClientRect = () => ({ x: 0, y: 116, width: 0, height: 0, left: 0, top: 116, right: 0, bottom: 116 });
      // METIS's emulator, 10893a3 at narrow and compact: decoded, and laid out at no size (HA's player shows the image
      // only once it counts it loaded). Nothing of the frame is on the screen: the run must see that box, not none.
      assert.deepEqual((await probe()).cameraBox, { x: 0, y: 116, w: 0, h: 0 }, 'a decoded image laid out at no size is no picture');
      attributes.supported_features = 2;
      assert.equal((await probe()).cameraBox, null, 'STREAM camera: no MJPEG to check');
    });
  }
});

test('pageProbe keeps dialogPending >= 1 while More Info history tab is loading so readiness waits past 15 s (#2226)', async () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevCS = globalThis.getComputedStyle;
  const prevShadowRoot = globalThis.ShadowRoot;
  const prevInnerW = globalThis.innerWidth;
  const prevInnerH = globalThis.innerHeight;
  const prevScrollX = globalThis.scrollX;
  const prevScrollY = globalThis.scrollY;
  const prevCE = globalThis.customElements;
  try {
    globalThis.ShadowRoot = class FakeShadowRoot {};
    const dialogEl = makeEl('dialog', { rect: { x: 250, y: 40, width: 580, height: 600 } });
    const waDialog = makeEl('wa-dialog', { shadow: makeShadow([dialogEl]) });
    const historyBtn = makeEl('ha-icon-button', {
      attrs: { slot: 'headerActionItems' },
      props: { label: 'History', click: () => {} },
    });
    const infoEl = makeEl('ha-more-info-info');
    const histShadow = makeShadow([]);
    const histEl = makeEl('ha-more-info-history-and-logbook', { shadow: histShadow });
    const miShadow = makeShadow([waDialog, historyBtn, infoEl]);
    const mi = makeEl('ha-more-info-dialog', {
      shadow: miShadow,
      props: { hass: { localize: (k) => (k === 'ui.dialogs.more_info_control.history' ? 'History' : k) } },
    });
    const viewEl = makeEl('hui-sections-view', { rect: { x: 0, y: 0, width: 1080, height: 720 }, shadow: makeShadow([]) });
    const body = makeEl('body', { children: [viewEl, mi] });
    globalThis.window = { devicePixelRatio: 1.5, innerWidth: 1080, innerHeight: 720 };
    globalThis.innerWidth = 1080;
    globalThis.innerHeight = 720;
    globalThis.scrollX = 0;
    globalThis.scrollY = 0;
    globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1', overflowX: 'visible', overflowY: 'visible', color: 'rgb(255, 255, 255)', fontSize: '14px', fontWeight: '400' });
    globalThis.customElements = { get: () => true };
    globalThis.document = {
      body,
      documentElement: { scrollWidth: 1080, scrollHeight: 720 },
      querySelector: (sel) => (sel === 'ha-more-info-dialog' ? mi : null),
      querySelectorAll: (sel) => body.querySelectorAll(sel),
      createTreeWalker: () => ({ nextNode: () => null }),
      createRange: () => ({ selectNodeContents() {}, getClientRects: () => [] }),
    };

    const opts = { moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' };
    // Mirrors probeSource + DeviceParityRun.awaitReady + ScreenReadiness.ready (LATE_MS = 15_000):
    // a loaded dashboard with 0 dialog slots would settle at 15 s unless dialogPending > 0 holds it.
    const probeAndCheckReady = async (waitedMs) => {
      const dialog = moreInfoDialog(opts);
      const out = await pageProbe({ ...opts, dialog });
      const held = (out.dialogPending || 0) > 0;
      const ready = !held && (out.slots.length > 0 ? (out.slots.length >= 1 || waitedMs > 15_000) : (out.loaded && waitedMs > 15_000));
      return { out, ready };
    };

    // 0. No ha-more-info-dialog in DOM at all: must NOT raise dialogPending (fast error, not a 60 s timeout).
    body.children = [viewEl];
    body.childNodes = [viewEl];
    const noDialog = await probeAndCheckReady(10_500);
    assert.equal(noDialog.out.loaded, true, 'underlying dashboard is loaded');
    assert.equal(noDialog.out.dialogPresent, false, 'dialogPresent must be false when no ha-more-info-dialog exists');
    assert.equal(noDialog.out.slots.length, 0);
    assert.equal(noDialog.out.dialogPending, 0, 'must NOT hold dialogPending when no dialog opened');

    // 1. Dialog open on Controls with no History button: while within grace window it stays pending; once exhausted,
    // dialogPending drops to 0 and dialogSwitchExhausted flips true.
    body.children = [viewEl, mi];
    body.childNodes = [viewEl, mi];
    const stage1 = await probeAndCheckReady(10_500);
    assert.equal(stage1.out.dialogPresent, true);
    assert.equal(stage1.out.slots.length, 0);
    assert.ok(stage1.out.dialogPending >= 1, 'History switch in progress with retries left must keep dialogPending >= 1');
    assert.equal(stage1.out.dialogSwitchExhausted, false);

    // 2. History tab mounted showing "Loading history…" (no canvas yet): dialogPending >= 1 past 15 s and past 30 s.
    const loadingText = makeEl('div', { attrs: { class: 'info' }, rect: { x: 274, y: 156, width: 532, height: 60 }, props: { textContent: 'Loading history…' } });
    loadingText.parentNode = histShadow;
    histShadow.children = [loadingText];
    histShadow.childNodes = [loadingText];
    histEl.parentNode = miShadow;
    miShadow.children = [waDialog, histEl];
    miShadow.childNodes = [waDialog, histEl];
    const stage2 = await probeAndCheckReady(15_500);
    assert.equal(stage2.out.slots.length, 0);
    assert.ok(stage2.out.dialogPending >= 1, `expected dialogPending >= 1 while history chart is loading, got ${stage2.out.dialogPending}`);
    assert.equal(stage2.ready, false, 'must not settle at 15.5 s before chart draws');
    const stage2Late = await probeAndCheckReady(45_000);
    assert.equal(stage2Late.ready, false, 'a never-loading chart must never settle as ready');

    // 3. Canvas drawn while logbook still shows ha-spinner: still pending.
    const canvasEl = makeEl('canvas', { rect: { x: 274, y: 156, width: 532, height: 60 }, props: { width: 798, height: 90 } });
    const spinnerEl = makeEl('ha-spinner', { rect: { x: 500, y: 260, width: 32, height: 32 } });
    const chartWrap = makeEl('state-history-charts', { shadow: makeShadow([canvasEl, spinnerEl]) });
    histShadow.children = [chartWrap];
    histShadow.childNodes = [chartWrap];
    const stage3 = await probeAndCheckReady(18_000);
    assert.equal(stage3.out.slots.length, 0);
    assert.ok(stage3.out.dialogPending >= 1, `expected dialogPending >= 1 while logbook spinner is visible, got ${stage3.out.dialogPending}`);
    assert.equal(stage3.ready, false);

    // 4. At 20 s, spinner clears and canvas is drawn: dialogPending drops to 0 and readiness becomes true.
    chartWrap.shadowRoot.children = [canvasEl];
    chartWrap.shadowRoot.childNodes = [canvasEl];
    const stage4 = await probeAndCheckReady(20_000);
    assert.equal(stage4.out.dialogPending, 0);
    assert.equal(stage4.out.slots.length, 1);
    assert.equal(stage4.out.slots[0].tab, 'history');
    assert.equal(stage4.ready, true, 'ready once history tab canvas is drawn and spinner is gone');
  } finally {
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.getComputedStyle = prevCS;
    globalThis.ShadowRoot = prevShadowRoot;
    globalThis.innerWidth = prevInnerW;
    globalThis.innerHeight = prevInnerH;
    globalThis.scrollX = prevScrollX;
    globalThis.scrollY = prevScrollY;
    globalThis.customElements = prevCE;
  }
});

test('cold emulator: dialog opens at 7 s and History click sticks on 12 s retry (#2226)', async () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevCS = globalThis.getComputedStyle;
  const prevShadowRoot = globalThis.ShadowRoot;
  const prevInnerW = globalThis.innerWidth;
  const prevInnerH = globalThis.innerHeight;
  const prevScrollX = globalThis.scrollX;
  const prevScrollY = globalThis.scrollY;
  const prevCE = globalThis.customElements;
  const origDateNow = Date.now;
  const origPerf = globalThis.performance;
  let monoMs = 2000;
  try {
    globalThis.ShadowRoot = class FakeShadowRoot {};
    Date.now = () => 1_700_000_000_000;
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: { now: () => monoMs } });

    let historyClicks = 0;
    let dispatches = 0;
    const haEl = makeEl('home-assistant', { props: { dispatchEvent: () => { dispatches++; } } });
    const dialogEl = makeEl('dialog', { rect: { x: 250, y: 40, width: 580, height: 600 } });
    const waDialog = makeEl('wa-dialog', { shadow: makeShadow([dialogEl]) });
    const canvasEl = makeEl('canvas', { rect: { x: 274, y: 156, width: 532, height: 60 }, props: { width: 798, height: 90 } });
    const chartWrap = makeEl('state-history-charts', { shadow: makeShadow([canvasEl]) });
    const histEl = makeEl('ha-more-info-history-and-logbook', { shadow: makeShadow([chartWrap]) });
    const infoEl = makeEl('ha-more-info-info');
    let miShadow;
    const historyBtn = makeEl('ha-icon-button', {
      attrs: { slot: 'headerActionItems' },
      props: {
        label: 'History',
        click: () => {
          historyClicks++;
          // First click at 7 s doesn't stick; second click (12 s retry) mounts the History view.
          if (historyClicks >= 2) {
            histEl.parentNode = miShadow;
            miShadow.children = [waDialog, histEl];
            miShadow.childNodes = [waDialog, histEl];
          }
        },
      },
    });
    miShadow = makeShadow([waDialog, historyBtn, infoEl]);
    const mi = makeEl('ha-more-info-dialog', {
      shadow: miShadow,
      props: { hass: { localize: (k) => (k === 'ui.dialogs.more_info_control.history' ? 'History' : k) } },
    });
    const viewEl = makeEl('hui-sections-view', { rect: { x: 0, y: 0, width: 1080, height: 720 }, shadow: makeShadow([]) });
    const body = makeEl('body', { children: [haEl, viewEl] });
    globalThis.window = { devicePixelRatio: 1.5, innerWidth: 1080, innerHeight: 720 };
    globalThis.innerWidth = 1080;
    globalThis.innerHeight = 720;
    globalThis.scrollX = 0;
    globalThis.scrollY = 0;
    globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1', overflowX: 'visible', overflowY: 'visible', color: 'rgb(255, 255, 255)', fontSize: '14px', fontWeight: '400' });
    globalThis.customElements = { get: () => true };
    globalThis.document = {
      body,
      documentElement: { scrollWidth: 1080, scrollHeight: 720 },
      querySelector: (sel) => (sel === 'home-assistant' ? haEl : (sel === 'ha-more-info-dialog' && body.children.includes(mi) ? mi : null)),
      querySelectorAll: (sel) => body.querySelectorAll(sel),
      createTreeWalker: () => ({ nextNode: () => null }),
      createRange: () => ({ selectNodeContents() {}, getClientRects: () => [] }),
    };
    const opts = { moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' };

    // t = 0 s (monoMs = 2000): hass-more-info dispatched; dialog not open yet.
    let out = await pageProbe({ ...opts, dialog: moreInfoDialog(opts) });
    assert.equal(dispatches, 1);
    assert.equal(out.dialogPresent, false);
    assert.equal(out.dialogPending, 0);
    assert.equal(out.dialogOpenElapsedMs, 0);

    // t = 7 s (monoMs = 9000): dialog surface opens on Controls; first History click fires and doesn't stick.
    monoMs = 9000;
    body.children = [haEl, viewEl, mi];
    body.childNodes = [haEl, viewEl, mi];
    out = await pageProbe({ ...opts, dialog: moreInfoDialog(opts) });
    assert.equal(historyClicks, 1);
    assert.equal(out.dialogPresent, true);
    assert.equal(out.slots.length, 0);
    assert.ok(out.dialogPending >= 1, 'dialog switching with retries left must report dialogPending >= 1');
    assert.equal(out.dialogSwitchExhausted, false);

    // t = 10 s (monoMs = 12000): still before the 5 s retry (at 14000); must keep pending and NOT exhaust/abort.
    monoMs = 12000;
    out = await pageProbe({ ...opts, dialog: moreInfoDialog(opts) });
    assert.equal(historyClicks, 1);
    assert.ok(out.dialogPending >= 1, 'must stay pending at 10 s while retry at 12 s is still pending');
    assert.equal(out.dialogSwitchExhausted, false);

    // t = 12.1 s (monoMs = 14100): retry fires, sticks, mounts History view with canvas -> captured on next poll!
    monoMs = 14100;
    out = await pageProbe({ ...opts, dialog: moreInfoDialog(opts) });
    assert.equal(historyClicks, 2);
    assert.equal(out.slots.length, 0);
    assert.ok(out.dialogPending >= 1);

    monoMs = 14600;
    out = await pageProbe({ ...opts, dialog: moreInfoDialog(opts) });
    assert.equal(out.dialogPending, 0);
    assert.equal(out.slots.length, 1);
    assert.equal(out.slots[0].tab, 'history');
  } finally {
    Date.now = origDateNow;
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: origPerf });
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.getComputedStyle = prevCS;
    globalThis.ShadowRoot = prevShadowRoot;
    globalThis.innerWidth = prevInnerW;
    globalThis.innerHeight = prevInnerH;
    globalThis.scrollX = prevScrollX;
    globalThis.scrollY = prevScrollY;
    globalThis.customElements = prevCE;
  }
});

test('moreInfoDialog exhausts History retries and marks dialogSwitchExhausted only after all attempts fail (#2226)', async () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevCS = globalThis.getComputedStyle;
  const prevShadowRoot = globalThis.ShadowRoot;
  const prevInnerW = globalThis.innerWidth;
  const prevInnerH = globalThis.innerHeight;
  const prevScrollX = globalThis.scrollX;
  const prevScrollY = globalThis.scrollY;
  const prevCE = globalThis.customElements;
  const origPerf = globalThis.performance;
  let monoMs = 1000;
  try {
    globalThis.ShadowRoot = class FakeShadowRoot {};
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: { now: () => monoMs } });
    let clicks = 0;
    const dialogEl = makeEl('dialog', { rect: { x: 250, y: 40, width: 580, height: 600 } });
    const waDialog = makeEl('wa-dialog', { shadow: makeShadow([dialogEl]) });
    const historyBtn = makeEl('ha-icon-button', {
      attrs: { slot: 'headerActionItems' },
      props: { label: 'History', click: () => { clicks++; } },
    });
    const mi = makeEl('ha-more-info-dialog', {
      shadow: makeShadow([waDialog, historyBtn, makeEl('ha-more-info-info')]),
      props: { hass: { localize: () => 'History' } },
    });
    const viewEl = makeEl('hui-sections-view', { rect: { x: 0, y: 0, width: 1080, height: 720 }, shadow: makeShadow([]) });
    const body = makeEl('body', { children: [viewEl, mi] });
    globalThis.window = { devicePixelRatio: 1.5, innerWidth: 1080, innerHeight: 720 };
    globalThis.innerWidth = 1080;
    globalThis.innerHeight = 720;
    globalThis.scrollX = 0;
    globalThis.scrollY = 0;
    globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1', overflowX: 'visible', overflowY: 'visible', color: 'rgb(255, 255, 255)', fontSize: '14px', fontWeight: '400' });
    globalThis.customElements = { get: () => true };
    globalThis.document = {
      body,
      documentElement: { scrollWidth: 1080, scrollHeight: 720 },
      querySelector: (sel) => (sel === 'ha-more-info-dialog' ? mi : null),
      querySelectorAll: (sel) => body.querySelectorAll(sel),
      createTreeWalker: () => ({ nextNode: () => null }),
      createRange: () => ({ selectNodeContents() {}, getClientRects: () => [] }),
    };
    const opts = { moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' };

    // Attempt 1 (t = 1 s), Attempt 2 (t = 6.1 s), Attempt 3 (t = 11.2 s) -> all still pending.
    for (const t of [1000, 6100, 11200, 15000]) {
      monoMs = t;
      const out = await pageProbe({ ...opts, dialog: moreInfoDialog(opts) });
      assert.ok(out.dialogPending >= 1, `expected pending at t=${t}`);
      assert.equal(out.dialogSwitchExhausted, false);
    }
    assert.equal(clicks, 3);
    // Past final attempt's 5 s settle window (t = 16.3 s): retries exhausted -> dialogPending = 0, dialogSwitchExhausted = true.
    monoMs = 16300;
    const exhausted = await pageProbe({ ...opts, dialog: moreInfoDialog(opts) });
    assert.equal(clicks, 3, 'must not click past max retry attempts');
    assert.equal(exhausted.dialogPending, 0);
    assert.equal(exhausted.dialogSwitchExhausted, true);
  } finally {
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: origPerf });
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.getComputedStyle = prevCS;
    globalThis.ShadowRoot = prevShadowRoot;
    globalThis.innerWidth = prevInnerW;
    globalThis.innerHeight = prevInnerH;
    globalThis.scrollX = prevScrollX;
    globalThis.scrollY = prevScrollY;
    globalThis.customElements = prevCE;
  }
});

test('moreInfoDialog and pageProbe treat settled empty History ("No state history found." / localized) as loaded (#2226)', async () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevCS = globalThis.getComputedStyle;
  const prevShadowRoot = globalThis.ShadowRoot;
  const prevInnerW = globalThis.innerWidth;
  const prevInnerH = globalThis.innerHeight;
  const prevScrollX = globalThis.scrollX;
  const prevScrollY = globalThis.scrollY;
  const prevCE = globalThis.customElements;
  try {
    globalThis.ShadowRoot = class FakeShadowRoot {};
    const dialogEl = makeEl('dialog', { rect: { x: 250, y: 40, width: 580, height: 600 } });
    const waDialog = makeEl('wa-dialog', { shadow: makeShadow([dialogEl]) });
    const emptyInfo = makeEl('div', { rect: { x: 274, y: 156, width: 532, height: 60 }, props: { textContent: 'No state history found.' } });
    const chartWrap = makeEl('state-history-charts', { shadow: makeShadow([emptyInfo]) });
    const histEl = makeEl('ha-more-info-history-and-logbook', { shadow: makeShadow([chartWrap]) });
    const mi = makeEl('ha-more-info-dialog', {
      shadow: makeShadow([waDialog, histEl]),
      props: {
        hass: {
          localize: (k) => ({
            'ui.components.history_charts.loading_history': 'Loading state history…',
            'ui.components.history_charts.no_history_found': 'No state history found.',
            'ui.components.statistics_charts.no_statistics_found': 'No statistics found.',
          }[k] || k),
        },
      },
    });
    const viewEl = makeEl('hui-sections-view', { rect: { x: 0, y: 0, width: 1080, height: 720 }, shadow: makeShadow([]) });
    const body = makeEl('body', { children: [viewEl, mi] });
    globalThis.window = { devicePixelRatio: 1.5, innerWidth: 1080, innerHeight: 720 };
    globalThis.innerWidth = 1080;
    globalThis.innerHeight = 720;
    globalThis.scrollX = 0;
    globalThis.scrollY = 0;
    globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1', overflowX: 'visible', overflowY: 'visible', color: 'rgb(255, 255, 255)', fontSize: '14px', fontWeight: '400' });
    globalThis.customElements = { get: () => true };
    globalThis.document = {
      body,
      documentElement: { scrollWidth: 1080, scrollHeight: 720 },
      querySelector: (sel) => (sel === 'ha-more-info-dialog' ? mi : null),
      querySelectorAll: (sel) => body.querySelectorAll(sel),
      createTreeWalker: () => ({ nextNode: () => null }),
      createRange: () => ({ selectNodeContents() {}, getClientRects: () => [] }),
    };

    const opts = { moreInfo: 'light.kitchen_ceiling', moreInfoTab: 'history' };
    // While logbook spinner is still visible alongside "No history found.", remain pending.
    const spinner = makeEl('ha-spinner', { rect: { x: 500, y: 260, width: 32, height: 32 } });
    histEl.shadowRoot.children = [chartWrap, spinner];
    histEl.shadowRoot.childNodes = [chartWrap, spinner];
    const whileSpinning = await pageProbe({ ...opts, dialog: moreInfoDialog(opts) });
    assert.equal(whileSpinning.slots.length, 0);
    assert.ok(whileSpinning.dialogPending >= 1, 'spinner alongside empty history keeps dialogPending >= 1');

    // Spinner clears: settled "No state history found." is loaded and ready with historyEmpty = true.
    histEl.shadowRoot.children = [chartWrap];
    histEl.shadowRoot.childNodes = [chartWrap];
    const dialog = moreInfoDialog(opts);
    assert.ok(dialog, 'settled empty history returns open dialog');
    assert.equal(dialog.tab, 'history');
    assert.equal(dialog.historyEmpty, true);
    const settled = await pageProbe({ ...opts, dialog });
    assert.equal(settled.dialogPending, 0);
    assert.equal(settled.slots.length, 1);
    assert.equal(settled.slots[0].tab, 'history');
    assert.equal(settled.slots[0].historyEmpty, true);

    // Localized empty string (e.g. German): matched via hass.localize, never hardcoded English.
    emptyInfo.textContent = 'Keine Verlaufsdaten gefunden.';
    mi.hass = {
      localize: (k) => ({
        'ui.components.history_charts.loading_history': 'Verlauf wird geladen…',
        'ui.components.history_charts.no_history_found': 'Keine Verlaufsdaten gefunden.',
        'ui.components.statistics_charts.no_statistics_found': 'Keine Statistiken gefunden.',
      }[k] || k),
    };
    const localized = moreInfoDialog(opts);
    assert.ok(localized, 'localized empty history must also settle via hass.localize');
    assert.equal(localized.historyEmpty, true);
  } finally {
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.getComputedStyle = prevCS;
    globalThis.ShadowRoot = prevShadowRoot;
    globalThis.innerWidth = prevInnerW;
    globalThis.innerHeight = prevInnerH;
    globalThis.scrollX = prevScrollX;
    globalThis.scrollY = prevScrollY;
    globalThis.customElements = prevCE;
  }
});

test('pageProbe time-bounds dialogPending when dialog never sizes, History button disappears, or entity changes (#2226)', async () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevCS = globalThis.getComputedStyle;
  const prevShadowRoot = globalThis.ShadowRoot;
  const prevInnerW = globalThis.innerWidth;
  const prevInnerH = globalThis.innerHeight;
  const prevScrollX = globalThis.scrollX;
  const prevScrollY = globalThis.scrollY;
  const prevCE = globalThis.customElements;
  const origPerf = globalThis.performance;
  let monoMs = 1000;
  try {
    globalThis.ShadowRoot = class FakeShadowRoot {};
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: { now: () => monoMs } });
    globalThis.window = { devicePixelRatio: 1.5, innerWidth: 1080, innerHeight: 720 };
    globalThis.innerWidth = 1080;
    globalThis.innerHeight = 720;
    globalThis.scrollX = 0;
    globalThis.scrollY = 0;
    globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1', overflowX: 'visible', overflowY: 'visible', color: 'rgb(255, 255, 255)', fontSize: '14px', fontWeight: '400' });
    globalThis.customElements = { get: () => true };

    const viewEl = makeEl('hui-sections-view', { rect: { x: 0, y: 0, width: 1080, height: 720 }, shadow: makeShadow([]) });

    // (a) ha-more-info-dialog node exists with a 0x0 unsized surface (never writes __gwMoreInfoTab):
    // holds within 10 s grace, then exhausts to dialogPending = 0 and dialogSwitchExhausted = true.
    const emptyMi = makeEl('ha-more-info-dialog', { shadow: makeShadow([]) });
    const bodyA = makeEl('body', { children: [viewEl, emptyMi] });
    globalThis.document = {
      body: bodyA,
      documentElement: { scrollWidth: 1080, scrollHeight: 720 },
      querySelector: (sel) => (sel === 'ha-more-info-dialog' ? emptyMi : null),
      querySelectorAll: (sel) => bodyA.querySelectorAll(sel),
      createTreeWalker: () => ({ nextNode: () => null }),
      createRange: () => ({ selectNodeContents() {}, getClientRects: () => [] }),
    };
    const optsA = { moreInfo: 'light.unsized', moreInfoTab: 'history' };
    let out = await pageProbe({ ...optsA, dialog: moreInfoDialog(optsA) });
    assert.equal(out.dialogPending, 1, 'unsized dialogHost holds within initial grace window');
    assert.equal(out.dialogSwitchExhausted, false);
    monoMs = 11_100;
    out = await pageProbe({ ...optsA, dialog: moreInfoDialog(optsA) });
    assert.equal(out.dialogPending, 0, 'unsized dialogHost must not hold pending past 10 s grace');
    assert.equal(out.dialogSwitchExhausted, true, 'unsized dialogHost must exhaust into specific switch error');

    // (b) First History click is recorded (attempts = 1), then History button disappears without History view mounting:
    // holds for 5 s after click, then exhausts instead of waiting until the 60 s screen budget.
    let clicksB = 0;
    const dialogEl = makeEl('dialog', { rect: { x: 250, y: 40, width: 580, height: 600 } });
    const waDialog = makeEl('wa-dialog', { shadow: makeShadow([dialogEl]) });
    const infoEl = makeEl('ha-more-info-info');
    let miShadowB;
    const histBtnB = makeEl('ha-icon-button', {
      attrs: { slot: 'headerActionItems' },
      props: {
        label: 'History',
        click: () => {
          clicksB++;
          // Button disappears after the click without mounting ha-more-info-history-and-logbook.
          miShadowB.children = [waDialog, infoEl];
          miShadowB.childNodes = [waDialog, infoEl];
        },
      },
    });
    miShadowB = makeShadow([waDialog, histBtnB, infoEl]);
    const miB = makeEl('ha-more-info-dialog', {
      shadow: miShadowB,
      props: { hass: { localize: () => 'History' } },
    });
    const bodyB = makeEl('body', { children: [viewEl, miB] });
    globalThis.document = {
      body: bodyB,
      documentElement: { scrollWidth: 1080, scrollHeight: 720 },
      querySelector: (sel) => (sel === 'ha-more-info-dialog' ? miB : null),
      querySelectorAll: (sel) => bodyB.querySelectorAll(sel),
      createTreeWalker: () => ({ nextNode: () => null }),
      createRange: () => ({ selectNodeContents() {}, getClientRects: () => [] }),
    };
    const optsB = { moreInfo: 'light.vanishing_btn', moreInfoTab: 'history' };
    monoMs = 20_000;
    out = await pageProbe({ ...optsB, dialog: moreInfoDialog(optsB) });
    assert.equal(clicksB, 1);
    assert.equal(out.dialogPending, 1, 'holds during 5 s settle window after click');
    assert.equal(out.dialogSwitchExhausted, false);

    monoMs = 25_100;
    out = await pageProbe({ ...optsB, dialog: moreInfoDialog(optsB) });
    assert.equal(clicksB, 1);
    assert.equal(out.dialogPending, 0, 'must stop holding pending 5 s after click when button disappeared');
    assert.equal(out.dialogSwitchExhausted, true, 'disappeared button must exhaust into specific switch error');

    // (c) Entity-keyed __gwMoreInfoTab: a second entity in the same document starts fresh (does not inherit exhausted
    // attempts from the first entity, even when attempts reached MAX_SWITCH_ATTEMPTS).
    globalThis.window.__gwMoreInfoTab = { id: 'light.vanishing_btn', tab: 'history', firstAt: 20_000, at: 25_000, attempts: 3, buttonSeen: true };
    let clicksC = 0;
    const histBtnC = makeEl('ha-icon-button', {
      attrs: { slot: 'headerActionItems' },
      props: { label: 'History', click: () => { clicksC++; } },
    });
    miShadowB.children = [waDialog, histBtnC, infoEl];
    miShadowB.childNodes = [waDialog, histBtnC, infoEl];
    const optsC = { moreInfo: 'light.second_entity', moreInfoTab: 'history' };
    monoMs = 26_000;
    out = await pageProbe({ ...optsC, dialog: moreInfoDialog(optsC) });
    assert.equal(clicksC, 1, 'second entity must click History freshly instead of inheriting prior entity attempts');
    assert.equal(out.dialogPending, 1);
    assert.equal(out.dialogSwitchExhausted, false);
  } finally {
    Object.defineProperty(globalThis, 'performance', { configurable: true, writable: true, value: origPerf });
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.getComputedStyle = prevCS;
    globalThis.ShadowRoot = prevShadowRoot;
    globalThis.innerWidth = prevInnerW;
    globalThis.innerHeight = prevInnerH;
    globalThis.scrollX = prevScrollX;
    globalThis.scrollY = prevScrollY;
    globalThis.customElements = prevCE;
  }
});
