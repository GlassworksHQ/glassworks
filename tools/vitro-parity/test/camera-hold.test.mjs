// The host capture settles HA's camera player as the device run does (#2943): it waits for each camera stream to
// connect (an HLS stream plays 2-3 s after the dialog opens: its master playlist answers once two segments are made),
// then hides HA's controls overlay and holds it hidden, the same calls as lib/devicepage.mjs's capture probe
// (#2934/#2940). One rule on both sides: the overlay is a 3 s timer, and a shot inside it or not was a race.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { pageProbe } from '../lib/devicepage.mjs';
import { holdCameraControls, releaseCameraControls, camerasConnecting, CAMERA_CONNECT_MS, streamWaitDone, streamCodecGaps, cameraCodecGaps } from '../lib/camerahold.mjs';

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
  constructor(localName, { shadow = null, children = [], props = {} } = {}) {
    super(children);
    this.localName = localName;
    this.shadowRoot = shadow ? new Node(shadow) : null;
    if (this.shadowRoot) { this.shadowRoot.host = this; this.shadowRoot.nodeType = 11; }
    Object.assign(this, props);
  }
  getBoundingClientRect() { return { x: 0, y: 0, left: 0, top: 0, right: 324, bottom: 182, width: 324, height: 182 }; }
  matches(sel) { return sel === this.localName; }
  closest() { return null; }
  getAttribute() { return null; }
  hasAttribute() { return false; }
}

/** HA's ha-camera-player (frontend 20261125.1), as camera-overlay-probe.test.mjs has it. */
function player(visible = true) {
  const p = new El('ha-camera-player', { props: { _controlsVisible: visible, hides: 0, rendered: visible } });
  p._hideControls = () => { p.hides++; p._controlsVisible = false; };
  p._showControls = () => { p._controlsVisible = true; };
  p.statusChanged = () => { p._showControls(); };
  Object.defineProperty(p, 'updateComplete', { configurable: true, get: () => Promise.resolve().then(() => { p.rendered = p._controlsVisible; return true; }) });
  return p;
}

/** HA's ha-camera-stream with its status (`{type, connecting}`). */
const stream = (connecting, id = 'camera.porch', state = 'streaming') => new El('ha-camera-stream', {
  props: { _status: { type: connecting ? undefined : 'hls', connecting }, stateObj: { entity_id: id, state } },
});

function page(nodes) {
  const dialog = new El('ha-more-info-dialog', { shadow: [new El('ha-more-info-camera', { shadow: nodes })] });
  const view = new El('hui-sections-view', { shadow: [], children: [dialog], props: { hasUpdated: true } });
  globalThis.document = new Node([view]);
  globalThis.document.body = new Node([]);
  globalThis.document.documentElement = { scrollWidth: 1080, scrollHeight: 720 };
  globalThis.document.fonts = { ready: Promise.resolve() };
  globalThis.customElements = { get: () => true };
  globalThis.window = { innerWidth: 1080, innerHeight: 720, scrollX: 0, scrollY: 0, devicePixelRatio: 1.5 };
  Object.assign(globalThis, { innerWidth: 1080, innerHeight: 720, scrollX: 0, scrollY: 0 });
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });
}

const state = (p) => [p._controlsVisible, p.rendered, p.hides];

test("the host capture hides and holds HA's camera overlay exactly as the device run's capture probe does (#2943)", async () => {
  const run = async (hold) => {
    const shown = player(true);
    const hidden = player(false);
    const foreign = new El('ha-camera-player', { props: { _controlsVisible: true } });
    page([shown, hidden, foreign]);
    await hold();
    const after = [state(shown), state(hidden), foreign._controlsVisible];
    // A status change mid-capture (the stream connecting) doesn't bring the overlay back while held.
    shown.statusChanged();
    after.push(shown._controlsVisible);
    return after;
  };
  const device = await run(() => pageProbe({ freeze: true }, () => []));
  const host = await run(holdCameraControls);
  assert.deepEqual(host, device);
  assert.deepEqual(host, [[false, false, 1], [false, false, 0], true, false]);
});

test("a case that compares the controls has HA's overlay held up through the capture, not hidden (#2424)", async () => {
  const [shown, hidden] = [player(true), player(false)];
  page([shown, hidden]);
  globalThis.window.__gwOverlayShown = true;
  await pageProbe({ freeze: true }, () => []);
  assert.deepEqual([state(shown), state(hidden)], [[true, true, 0], [true, true, 0]]);
});

test("released after the capture, HA's player shows its overlay on the next status change again, as the device run's does (#2943)", async () => {
  const p = player(true);
  page([p]);
  await holdCameraControls();
  releaseCameraControls();
  p.statusChanged();
  assert.equal(p._controlsVisible, true);
});

test('the capture counts the camera streams still connecting, in shadow roots too, and waits at most 10 s for them (#2943)', () => {
  page([stream(true), stream(false), stream(true, 'camera.yard'), new El('ha-camera-stream')]);
  assert.deepEqual(camerasConnecting(), ['camera.porch', 'camera.yard']);
  page([stream(false)]);
  assert.deepEqual(camerasConnecting(), []);
  assert.equal(CAMERA_CONNECT_MS, 10000);
  assert.equal(streamWaitDone(2, 9999), false);
  assert.equal(streamWaitDone(0, 10), true);
});

test("an unavailable camera's stream, which never connects, isn't waited for: HA draws it so (#2943 review)", () => {
  page([stream(true, 'camera.front_porch', 'unavailable'), stream(true, 'camera.yard')]);
  assert.deepEqual(camerasConnecting(), ['camera.yard']);
  page([stream(true, 'camera.front_porch', 'unavailable')]);
  assert.deepEqual(camerasConnecting(), []);
});

test('a camera stream still connecting after 10 s fails the capture, never a ref of a stream that never played (#2943 review)', () => {
  // The hold hides HA's "Connecting" badge with the rest of the overlay, so such a ref would be a blank player.
  assert.throws(() => streamWaitDone(1, 10000), /1 camera stream\(s\) still connecting after 10 s/);
  assert.throws(() => streamWaitDone(2, 12000), /2 camera stream\(s\)/);
});

test("a camera streamed in a codec other than VP9 fails the host capture, naming it, as its browser plays none (#2943 review)", () => {
  // /clarity/cameras: each HLS stream and the CODECS its master playlist named. A corpus still with no VP9 rendition
  // falls back to H.264 there (fakehome.camera_codecs), which HeadlessChrome never plays.
  const cameras = { hls: [
    { camera: 'camera.porch', codec: 'vp09.00.21.08' },
    { camera: 'camera.garage', codec: 'avc1.4d401f' },
    { camera: 'camera.garage', codec: 'avc1.4d401f' },
    { camera: 'camera.yard' },
  ] };
  const all = ['camera.porch', 'camera.garage', 'camera.yard'];
  assert.deepEqual(streamCodecGaps(cameras, all), ['camera.garage (avc1.4d401f)', 'camera.yard (none)']);
  // Only the cameras this page is connecting: a stream an earlier case left in the fake's record isn't this case's.
  assert.deepEqual(streamCodecGaps(cameras, ['camera.porch', 'camera.yard']), ['camera.yard (none)']);
  assert.deepEqual(streamCodecGaps({ hls: [{ camera: 'camera.porch', codec: 'vp09.00.21.08' }] }, all), []);
  assert.deepEqual(streamCodecGaps({}, all), []);
});

test("the codec check asks only the fake HA, and a report it can't read is no gap: the 10 s rule still holds (#2943 review)", async () => {
  const calls = [];
  const answering = (status, body) => async (url) => { calls.push(url); return { ok: status === 200, status, json: async () => body }; };
  const h264 = { hls: [{ camera: 'camera.porch', codec: 'avc1.4d401f', idle_s: 0.2 }] };
  const now = 100000;
  const at = (fake) => ({ fake, since: now - 5000, waitStart: now - 1000, now });
  // A real HA (--real-ha) has no /clarity/cameras: never asked.
  assert.deepEqual(await cameraCodecGaps(answering(200, h264), 'http://192.0.2.10:8123', ['camera.porch'], at(false)), []);
  assert.deepEqual(calls, []);
  // The fake: asked, and its gap named.
  assert.deepEqual(await cameraCodecGaps(answering(200, h264), 'http://127.0.0.1:8124', ['camera.porch'], at(true)), ['camera.porch (avc1.4d401f)']);
  assert.deepEqual(calls, ['http://127.0.0.1:8124/clarity/cameras']);
  // A report it can't have (a non-200, a failed fetch, a body that isn't JSON): no gap, no other error.
  // (The 404's body would name a gap: only a 200's is read.)
  assert.deepEqual(await cameraCodecGaps(answering(404, h264), 'http://127.0.0.1:8124', ['camera.porch'], at(true)), []);
  assert.deepEqual(await cameraCodecGaps(async () => { throw new TypeError('fetch failed'); }, 'http://127.0.0.1:8124', ['camera.porch'], at(true)), []);
  const notJson = async () => ({ ok: true, status: 200, json: async () => { throw new SyntaxError('Unexpected token'); } });
  assert.deepEqual(await cameraCodecGaps(notJson, 'http://127.0.0.1:8124', ['camera.porch'], at(true)), []);
});

test("a stream an earlier case left in the fake's record (none fetched since this case's settle began) is no gap (#2943 review)", async () => {
  const now = 100000;
  const report = { hls: [
    { camera: 'camera.porch', codec: 'avc1.4d401f', idle_s: 30 },
    { camera: 'camera.porch', codec: 'vp09.00.21.08', idle_s: 0.3 },
  ] };
  const ok = async () => ({ ok: true, status: 200, json: async () => report });
  assert.deepEqual(await cameraCodecGaps(ok, 'http://127.0.0.1:8124', ['camera.porch'], { fake: true, since: now - 5000, waitStart: now - 1000, now }), []);
  // Fetched since it began: this case's.
  report.hls[0].idle_s = 4;
  assert.deepEqual(await cameraCodecGaps(ok, 'http://127.0.0.1:8124', ['camera.porch'], { fake: true, since: now - 5000, waitStart: now - 1000, now }), ['camera.porch (avc1.4d401f)']);
  // As the pure rule: without a limit, every record counts.
  assert.deepEqual(streamCodecGaps(report, ['camera.porch'], 3.9), []);
});

test("the report is waited for no longer than the camera wait has left, its body included (#2943 review)", async () => {
  const now = Date.now();
  let signal = null;
  // A fake that answers at once but never finishes its body, until the signal aborts it.
  const slowBody = async (url, init) => {
    signal = init?.signal;
    return { ok: true, status: 200, json: () => new Promise((_, no) => signal.addEventListener('abort', () => no(signal.reason))) };
  };
  const t = Date.now();
  // 9.9 s of the 10 s gone: 100 ms left.
  assert.deepEqual(await cameraCodecGaps(slowBody, 'http://127.0.0.1:8124', ['camera.porch'], { fake: true, since: now - 12000, waitStart: now - 9900, now }), []);
  assert.ok(signal instanceof AbortSignal, 'the fetch has a signal');
  assert.ok(Date.now() - t < 2000, `gave up within the wait's budget (${Date.now() - t} ms)`);
  // A fetch that never answers at all, likewise.
  const never = (url, init) => new Promise((_, no) => init?.signal?.addEventListener('abort', () => no(init.signal.reason)));
  const t2 = Date.now();
  assert.deepEqual(await cameraCodecGaps(never, 'http://127.0.0.1:8124', ['camera.porch'], { fake: true, since: now - 12000, waitStart: Date.now() - 9900, now: Date.now() }), []);
  assert.ok(Date.now() - t2 < 2000, `gave up within the wait's budget (${Date.now() - t2} ms)`);
  // None left: not asked at all.
  let asked = false;
  assert.deepEqual(await cameraCodecGaps(async () => { asked = true; return { ok: true, json: async () => ({}) }; }, 'http://127.0.0.1:8124', ['camera.porch'], { fake: true, since: now - 12000, waitStart: now - 10000, now }), []);
  assert.equal(asked, false);
});

test("the capture's settle waits for the streams, then holds the overlay before each screenshot (#2943)", () => {
  const capture = readFileSync(fileURLToPath(new URL('../capture.mjs', import.meta.url)), 'utf8');
  assert.match(capture, /import \{[^}]*\bcamerasConnecting\b[^}]*\} from '\.\/lib\/camerahold\.mjs'/);
  const settle = capture.slice(capture.indexOf('async function settle('), capture.indexOf('async function settle(') + 4000);
  assert.match(settle, /await awaitCameraStreams\(page, t0\);[\s\S]*for \(let i = 0; i < 8; i\+\+\) \{\s*await page\.evaluate\(FREEZE_JS\);\s*(?:\/\/[^\n]*\n\s*)*await page\.evaluate\(holdCameraControls\);/);
  assert.match(settle, /await page\.evaluate\(releaseCameraControls\);/);
  // Each turn of the wait: the cameras still connecting; while there are any, the codecs the fake HA served them in (a
  // gap fails the case, named, before the wait runs out); then the 10 s rule.
  const wait = capture.slice(capture.indexOf('async function awaitCameraStreams(page'), capture.indexOf('async function settle('));
  assert.match(wait, /for \(;;\) \{\s*const connecting = await page\.evaluate\(camerasConnecting\);/);
  assert.match(capture, /async function awaitCameraStreams\(page, since\) \{\s*const t0 = Date\.now\(\);/);
  assert.match(wait, /if \(connecting\.length\) \{\s*const gaps = await cameraCodecGaps\(fetch, creds\.origin, connecting, \{ fake: fakeMode, since, waitStart: t0 \}\);\s*if \(gaps\.length\) \{\s*throw new Error\(/);
  assert.match(wait, /\}\s*if \(streamWaitDone\(connecting\.length, Date\.now\(\) - t0\)\) return;\s*await page\.waitForTimeout\(250\);\s*\}/);
});
