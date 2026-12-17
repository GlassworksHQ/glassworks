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
    // A shadow root as the page has one: a document fragment (nodeType 11) with its host.
    if (this.shadowRoot) { this.shadowRoot.host = this; this.shadowRoot.nodeType = 11; }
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

test("the dump says each video's state at capture: paused, frame up, controls, held by the probe, play refused (#2884)", async () => {
  const held = video(4, false, true);
  const pausedByThePage = video(4, true, true);
  const none = video(0);
  page([held, pausedByThePage, none]);
  const dump = await pageProbe({ freeze: true }, () => []);
  // No media event noted (the content script's note, #2884): no refused play, no play, and a video with controls has
  // another widget, whose button the dump doesn't model (null).
  const quiet = { blocks: 0, blockedAt: null, playAt: null };
  assert.deepEqual(dump.videos, [
    { player: 'ha-hls-player', paused: true, readyState: 4, controls: true, held: true, refused: false, ...quiet, playButton: null },
    { player: 'ha-hls-player', paused: true, readyState: 4, controls: true, held: false, refused: false, ...quiet, playButton: null },
    { player: 'ha-hls-player', paused: false, readyState: 0, controls: false, held: false, refused: false, ...quiet, playButton: false },
  ]);
});

test('a refused play shows in the dump until a play goes through (#2884)', async () => {
  const v = video(4, false, true);
  page([v]);
  await pageProbe({ freeze: true }, () => []);
  v.refuse = true;
  await pageProbe({}, () => []);
  let [state] = (await pageProbe({ freeze: true }, () => [])).videos;
  assert.deepEqual([state.paused, state.held, state.refused], [true, true, true]);
  v.refuse = false;
  await pageProbe({}, () => []);
  [state] = (await pageProbe({}, () => [])).videos;
  assert.deepEqual([state.paused, state.held, state.refused], [false, false, false]);
  // Held again by the next capture: its play went through, so nothing is refused.
  [state] = (await pageProbe({ freeze: true }, () => [])).videos;
  assert.deepEqual([state.held, state.refused], [true, false]);
});

test('a video let go off the page after a refused play is not said to be refused when it comes back (#2884)', async () => {
  const v = video(4, false, true);
  page([v]);
  await pageProbe({ freeze: true }, () => []);
  v.refuse = true;
  await pageProbe({}, () => []);
  v.isConnected = false;
  await pageProbe({}, () => []);
  v.isConnected = true;
  const [state] = (await pageProbe({}, () => [])).videos;
  assert.deepEqual([state.paused, state.held, state.refused], [true, false, false]);
});

test('a video let go off the page after a refused play, then held again, is not said to be refused (#2891 review)', async () => {
  const v = video(4, false, true);
  page([v]);
  await pageProbe({ freeze: true }, () => []);
  v.refuse = true;
  await pageProbe({}, () => []);
  v.isConnected = false;
  await pageProbe({}, () => []);
  // Back on the page and playing (HA's player started it), it's held by the next capture with no play refused since.
  v.isConnected = true;
  v.paused = false;
  const [state] = (await pageProbe({ freeze: true }, () => [])).videos;
  assert.deepEqual([state.paused, state.held, state.refused], [true, true, false]);
});

test("on a More Info capture the dump lists the dialog's videos only, not the dashboard's behind it (#2891 review)", async () => {
  globalThis.ShadowRoot ??= class {};
  const dashboard = Array.from({ length: 10 }, () => video(4));
  const inDialog = video(4, false, true);
  page(dashboard);
  const dialog = new El('ha-more-info-dialog', {
    shadow: [new El('ha-camera-stream', { shadow: [new El('ha-hls-player', { shadow: [inDialog] })] })],
  });
  document.children.push(dialog);
  dialog.parentNode = document;
  const onDialog = (await pageProbe({ moreInfo: 'camera.clarity_hls_1' }, () => [])).videos;
  assert.deepEqual(onDialog.map((v) => [v.player, v.controls]), [['ha-hls-player', true]]);
  // With no More Info asked for, the page's videos, at most 10.
  assert.equal((await pageProbe({}, () => [])).videos.length, 10);
});

test("a play the next capture's pause cuts short is no refusal: the video stays held (#2891 review)", async () => {
  const v = video(4, false, true);
  page([v]);
  await pageProbe({ freeze: true }, () => []);
  let reject;
  v.play = () => { v.plays++; v.paused = false; return new Promise((_, r) => { reject = r; }); };
  await pageProbe({}, () => []); // asks it to play: the play is on its way
  // As the spec has it, pause() rejects a play still on its way (AbortError).
  const pause = v.pause;
  v.pause = () => { pause(); reject(new Error('AbortError')); };
  await pageProbe({ freeze: true }, () => []); // the next capture holds it again first
  await new Promise((r) => setImmediate(r));
  const [state] = (await pageProbe({ freeze: true }, () => [])).videos;
  assert.deepEqual([state.paused, state.held, state.refused], [true, true, false]);
});

test("a play that resolves after the next capture held the video again leaves that capture's hold as it is (#2891 review)", async () => {
  const v = video(4, false, true);
  page([v]);
  await pageProbe({ freeze: true }, () => []);
  let resolve;
  v.play = () => { v.plays++; v.paused = false; return new Promise((r) => { resolve = r; }); };
  await pageProbe({}, () => []);
  await pageProbe({ freeze: true }, () => []);
  resolve();
  await new Promise((r) => setImmediate(r));
  let [state] = (await pageProbe({ freeze: true }, () => [])).videos;
  assert.deepEqual([state.paused, state.held], [true, true]);
  // The next probe that isn't a capture lets it go.
  v.play = () => { v.plays++; v.paused = false; return Promise.resolve(); };
  await pageProbe({}, () => []);
  [state] = (await pageProbe({}, () => [])).videos;
  assert.deepEqual([state.paused, state.held], [false, false]);
});

/** [v] with the content script's note of its media events (parity-extension/content.js `recordVideoBlocks`, #2884). */
const noted = (v, note) => Object.assign(v, { __gwMedia: { blocks: 1, blockedAt: 3901, playAt: 3800, last: 'blocked', blockedWithError: false, ...note } });

test("the dump says whether GeckoView's play button is up on a video with no controls: a refused play since its last play (#2884)", async () => {
  // b235 on #2921's run: the hand-off's camera video, paused by the capture, no controls, a play refused after it played.
  const refused = noted(video(4, false));
  const playedSince = noted(video(4, false), { playAt: 4100, last: 'play' });
  const playing = noted(video(4, false), { blocks: 0, blockedAt: null, last: 'playing' });
  const erred = noted(video(4, false), { blockedWithError: true });
  page([refused, playedSince, playing, erred]);
  const dump = await pageProbe({ freeze: true }, () => []);
  assert.deepEqual(dump.videos.map((s) => [s.playButton, s.blocks, s.blockedAt, s.playAt]), [
    [true, 1, 3901, 3800],
    [false, 1, 3901, 4100],
    [false, 0, null, 3800],
    // GeckoView's widget hides its button for a refusal that came with the video's error or no source.
    [false, 1, 3901, 3800],
  ]);
});

test("a video with controls has GeckoView's controls widget, not the no-controls one: its button isn't modelled (#2884)", async () => {
  const v = noted(video(4, false, true));
  page([v]);
  const [state] = (await pageProbe({ freeze: true }, () => [])).videos;
  assert.deepEqual([state.controls, state.playButton, state.blocks], [true, null, 1]);
});
