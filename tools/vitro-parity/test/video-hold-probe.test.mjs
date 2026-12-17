// The device run's web probe holds HA's camera videos still for a capture (#2863, lib/devicepage.mjs `pageProbe`):
// a capture's frozen probe pauses each playing `<video>` with a frame up, leaves one with no frame up as it is, and any
// later probe that isn't a capture's plays the held ones again. Only the parity harness reads the probe.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { pageProbe } from '../lib/devicepage.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = join(HERE, '..', '..', '..');

class Node {
  constructor(children = []) {
    this.children = children;
    this.childNodes = children;
    for (const c of children) c.parentNode = this;
  }
  all() { return this.children.flatMap((c) => [c, ...c.all()]); }
  querySelectorAll(sel) { return sel === '*' ? this.all() : this.all().filter((e) => e.localName === sel); }
  querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
}

class El extends Node {
  constructor(localName, { shadow = null, children = [], props = {}, rect = { x: 0, y: 0, width: 324, height: 182 } } = {}) {
    super(children);
    this.localName = localName;
    this.shadowRoot = shadow ? new Node(shadow) : null;
    if (this.shadowRoot) this.shadowRoot.host = this;
    this._rect = rect;
    Object.assign(this, props);
  }
  getBoundingClientRect() {
    const r = this._rect;
    return { x: r.x, y: r.y, left: r.x, top: r.y, right: r.x + r.width, bottom: r.y + r.height, width: r.width, height: r.height };
  }
  matches(sel) { return sel === this.localName; }
  closest() { return null; }
  getAttribute() { return null; }
  hasAttribute() { return false; }
}

/**
 * A `<video>` as GeckoView has one: `readyState` (2 = HAVE_CURRENT_DATA, a frame up), playing unless [paused], with the
 * browser's own [controls] (HA's More Info camera player has them).
 */
function video(readyState, paused = false, controls = false) {
  const v = new El('video', { props: { readyState, paused, controls, plays: 0, pauses: 0, isConnected: true, refuse: false } });
  v.pause = () => { v.pauses++; v.paused = true; };
  // [refuse]: the page refuses to play (a rejected promise), as an autoplay rule or a reloading source can.
  v.play = () => { v.plays++; if (v.refuse) return Promise.reject(new Error('NotAllowedError')); v.paused = false; return Promise.resolve(); };
  return v;
}

/** A sections view with a picture-glance card per video, each in HA's own shadow trees (ha-camera-stream > ha-hls-player). */
function page(videos) {
  const cards = videos.map((v) => new El('hui-picture-glance-card', {
    shadow: [new El('ha-card', { children: [new El('ha-camera-stream', { shadow: [new El('ha-hls-player', { shadow: [v] })] })] })],
  }));
  const view = new El('hui-sections-view', { shadow: [], children: cards, props: { hasUpdated: true } });
  globalThis.document = new Node([view]);
  globalThis.document.body = new Node([]);
  globalThis.document.documentElement = { scrollWidth: 1080, scrollHeight: 720 };
  globalThis.document.fonts = { ready: Promise.resolve() };
  globalThis.customElements = { get: () => true };
  globalThis.window = { innerWidth: 1080, innerHeight: 720, scrollX: 0, scrollY: 0, devicePixelRatio: 1.5 };
  Object.assign(globalThis, { innerWidth: 1080, innerHeight: 720, scrollX: 0, scrollY: 0 });
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });
}

test('a capture holds each playing camera video with a frame up, and leaves one with none as it is (#2863)', async () => {
  const up = video(4);
  const current = video(2);
  const none = video(0);
  const metadata = video(1);
  page([up, current, none, metadata]);
  await pageProbe({ freeze: true }, () => []);
  assert.deepEqual([up, current].map((v) => [v.pauses, v.paused]), [[1, true], [1, true]]);
  // No frame up: a black or missing video stays as it is, for the run to see.
  assert.deepEqual([none, metadata].map((v) => [v.pauses, v.paused]), [[0, false], [0, false]]);
  // The capture's next frozen probe holds nothing twice.
  await pageProbe({ freeze: true }, () => []);
  assert.equal(up.pauses, 1);
});

test('a probe that is not a capture plays the held videos again, and only those (#2863)', async () => {
  const held = video(4);
  const pausedByThePage = video(4, true);
  page([held, pausedByThePage]);
  await pageProbe({ freeze: true }, () => []);
  assert.equal(held.paused, true);
  await pageProbe({}, () => []);
  assert.deepEqual([held.plays, held.paused], [1, false]);
  // A video the page had paused itself isn't the hold's to play.
  assert.deepEqual([pausedByThePage.pauses, pausedByThePage.plays, pausedByThePage.paused], [0, 0, true]);
  // Played once: a second probe has nothing left to play.
  await pageProbe({}, () => []);
  assert.equal(held.plays, 1);
});

test('only the parity harness reads the probe: Clarity and the perf tooling never hold a video (#2863)', () => {
  const importers = [];
  const walk = (dir) => {
    for (const name of readdirSync(dir)) {
      if (name === 'node_modules' || name.startsWith('.')) continue;
      const path = join(dir, name);
      if (statSync(path).isDirectory()) walk(path);
      else if (/\.(m?js|ts|py|kt|html)$/.test(name) && /devicepage\.mjs['"]/.test(readFileSync(path, 'utf8'))) importers.push(relative(ROOT, path).split('\\').join('/'));
    }
  };
  walk(join(ROOT, 'tools'));
  assert.ok(importers.length > 0, 'the walk found no reader of lib/devicepage.mjs: read the import again');
  assert.deepEqual(importers.filter((p) => !p.startsWith('tools/vitro-parity/')), []);
});

test('a refused play keeps the hold, and the next probe tries again until it plays (#2868 review)', async () => {
  const v = video(4);
  page([v]);
  await pageProbe({ freeze: true }, () => []);
  v.refuse = true;
  await pageProbe({}, () => []);
  assert.deepEqual([v.plays, v.paused], [1, true]);
  v.refuse = false;
  await pageProbe({}, () => []);
  assert.deepEqual([v.plays, v.paused], [2, false]);
  await pageProbe({}, () => []);
  assert.equal(v.plays, 2);
});

test('a held video taken off the page is never played again (#2868 review)', async () => {
  const v = video(4);
  page([v]);
  await pageProbe({ freeze: true }, () => []);
  v.isConnected = false;
  await pageProbe({}, () => []);
  assert.deepEqual([v.plays, v.paused], [0, true]);
  // And it's let go: back on a page later, it isn't the hold's to play.
  v.isConnected = true;
  await pageProbe({}, () => []);
  assert.equal(v.plays, 0);
});

test('a held video that plays again during its capture is paused again, and played once after (#2868 review)', async () => {
  const v = video(4);
  page([v]);
  await pageProbe({ freeze: true }, () => []);
  v.paused = false;                         // HA's player started it again between the capture's rounds
  await pageProbe({ freeze: true }, () => []);
  assert.deepEqual([v.pauses, v.paused], [2, true]);
  await pageProbe({}, () => []);
  assert.deepEqual([v.plays, v.paused], [1, false]);
});

test("a capture's frozen probes keep its hold; the probe after it ends it, and the next capture holds afresh (#2868 review)", async () => {
  const v = video(4);
  page([v]);
  // One capture: its settle rounds and its re-pinned capture are all frozen probes, and the hold spans them.
  for (let i = 0; i < 4; i++) await pageProbe({ freeze: true }, () => []);
  assert.deepEqual([v.pauses, v.plays, v.paused], [1, 0, true]);
  // A capture only ever starts after probes that aren't (the screen's readiness wait), which end the last one's hold.
  await pageProbe({}, () => []);
  assert.deepEqual([v.plays, v.paused], [1, false]);
  await pageProbe({ freeze: true }, () => []);
  assert.deepEqual([v.pauses, v.paused], [2, true]);
});

test("a held video with controls hides them for its hold: GeckoView draws a paused one's play button (#2884)", async () => {
  const withControls = video(4, false, true);
  const without = video(4);
  const notHeld = video(0, false, true);
  page([withControls, without, notHeld]);
  await pageProbe({ freeze: true }, () => []);
  assert.deepEqual([withControls.paused, withControls.controls], [true, false]);
  // One with none gets none, and one the hold leaves alone keeps its own.
  assert.equal(without.controls, false);
  assert.equal(notHeld.controls, true);
  // Paused again within the capture, it still gets its controls back after.
  withControls.paused = false;
  await pageProbe({ freeze: true }, () => []);
  assert.deepEqual([withControls.paused, withControls.controls], [true, false]);
  await pageProbe({}, () => []);
  assert.deepEqual([withControls.paused, withControls.controls, without.controls], [false, true, false]);
  // Given back once: if the page takes them away later, the next hold doesn't put them back.
  withControls.controls = false;
  await pageProbe({ freeze: true }, () => []);
  await pageProbe({}, () => []);
  assert.deepEqual([withControls.paused, withControls.controls], [false, false]);
});

test('a held video gets its controls back only once it is let go: not while a refused play keeps the hold (#2884)', async () => {
  const refused = video(4, false, true);
  const removed = video(4, false, true);
  page([refused, removed]);
  await pageProbe({ freeze: true }, () => []);
  refused.refuse = true;
  removed.isConnected = false;
  await pageProbe({}, () => []);
  // Still paused, still held: the next capture draws it without the play button.
  assert.deepEqual([refused.paused, refused.controls], [true, false]);
  // Let go off the page: it has its controls again if it comes back.
  assert.equal(removed.controls, true);
  refused.refuse = false;
  await pageProbe({}, () => []);
  assert.deepEqual([refused.paused, refused.controls], [false, true]);
});

test("a play that resolves after the next capture held the video again leaves that capture's hold as it is (#2886 review)", async () => {
  const v = video(4, false, true);
  page([v]);
  await pageProbe({ freeze: true }, () => []);
  let resolve;
  v.play = () => { v.plays++; v.paused = false; return new Promise((r) => { resolve = r; }); };
  await pageProbe({}, () => []);            // asks it to play: the play is on its way
  await pageProbe({ freeze: true }, () => []); // the next capture holds it again first
  resolve();
  await new Promise((r) => setImmediate(r));
  // The old play's answer belongs to the hold before: this capture's video stays paused, without its controls.
  assert.deepEqual([v.paused, v.controls], [true, false]);
  v.play = () => { v.plays++; v.paused = false; return Promise.resolve(); };
  await pageProbe({}, () => []);
  assert.deepEqual([v.paused, v.controls, v.plays], [false, true, 2]);
});
