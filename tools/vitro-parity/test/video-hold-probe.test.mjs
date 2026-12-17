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

/** A `<video>` as GeckoView has one: `readyState` (2 = HAVE_CURRENT_DATA, a frame up), playing unless [paused]. */
function video(readyState, paused = false) {
  const v = new El('video', { props: { readyState, paused, plays: 0, pauses: 0 } });
  v.pause = () => { v.pauses++; v.paused = true; };
  v.play = () => { v.plays++; v.paused = false; return Promise.resolve(); };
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
