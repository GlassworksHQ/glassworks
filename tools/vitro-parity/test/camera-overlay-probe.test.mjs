// The device run's web probe settles HA's camera player overlay for a capture (#2934, lib/devicepage.mjs `pageProbe`):
// `ha-camera-player` (frontend 20261125.1) shows its overlay (the stream badge, the fullscreen and mute buttons) for 3 s
// after it starts and after every stream status change, then hides it. A capture's frozen probe hides it, so both
// sides are captured with it settled, whenever their last status change came.
import test from 'node:test';
import assert from 'node:assert/strict';
import { pageProbe } from '../lib/devicepage.mjs';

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

/**
 * HA's `ha-camera-player` as frontend 20261125.1 has it: `_controlsVisible` (the overlay up), `_hideControls()` (clears
 * the hide timer and hides it) and Lit's `updateComplete`, which resolves once the hidden overlay is drawn.
 */
function player(visible = true) {
  const p = new El('ha-camera-player', { props: { _controlsVisible: visible, hides: 0, rendered: visible, _status: { connecting: false, type: 'mjpeg' } } });
  p._hideControls = () => { p.hides++; p._controlsVisible = false; };
  // HA's own, set in its constructor (an instance arrow function): `_statusChanged` calls it on each stream status change.
  p._showControls = () => { p._controlsVisible = true; };
  p.statusChanged = (status) => { p._status = status; p._showControls(); };
  // Lit draws the change after the microtask the property set queues.
  Object.defineProperty(p, 'updateComplete', { configurable: true, get: () => Promise.resolve().then(() => { p.rendered = p._controlsVisible; return true; }) });
  return p;
}

/** A More Info dialog with [players] in HA's shadow trees (ha-more-info-dialog > ha-more-info-camera). */
function page(players) {
  const dialog = new El('ha-more-info-dialog', { shadow: [new El('ha-more-info-camera', { shadow: players })] });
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

test("a capture hides HA's camera player overlay and waits until it's drawn hidden, whenever its last status change came (#2934)", async () => {
  const shown = player(true);
  const hidden = player(false);
  page([shown, hidden]);
  await pageProbe({ freeze: true }, () => []);
  // Hidden and drawn so before the probe answers: the screenshot follows it.
  assert.deepEqual([shown._controlsVisible, shown.rendered, shown.hides], [false, false, 1]);
  // One already hidden is left as it is.
  assert.deepEqual([hidden._controlsVisible, hidden.hides], [false, 0]);
});

test("a probe that isn't a capture leaves HA's overlay alone, and a player without HA's methods is left as it is (#2934)", async () => {
  const p = player(true);
  const foreign = new El('ha-camera-player', { props: { _controlsVisible: true } });
  page([p, foreign]);
  await pageProbe({}, () => []);
  assert.deepEqual([p._controlsVisible, p.hides], [true, 0]);
  await pageProbe({ freeze: true }, () => []);
  assert.equal(foreign._controlsVisible, true);
  assert.equal(p._controlsVisible, false);
});

test("a stream status change between a capture's probes and its screenshot doesn't bring HA's overlay back; after the capture it does (#2940 review)", async () => {
  const p = player(true);
  page([p]);
  await pageProbe({ freeze: true }, () => []);
  assert.equal(p._controlsVisible, false);
  // The fake's MJPEG changes status mid-capture (#2864): HA's _statusChanged calls _showControls.
  p.statusChanged({ connecting: true, type: 'mjpeg' });
  p.statusChanged({ connecting: false, type: 'mjpeg' });
  assert.equal(p._controlsVisible, false);
  // The capture's next frozen probe keeps it so.
  await pageProbe({ freeze: true }, () => []);
  assert.equal(p._controlsVisible, false);
  // A probe that isn't a capture's gives HA its own back: the next status change shows the overlay, as on any page.
  await pageProbe({}, () => []);
  p.statusChanged({ connecting: false, type: 'hls' });
  assert.equal(p._controlsVisible, true);
});

test("a capture leaves HA's stream status alone: a connecting player keeps its connecting state, which HA's badge follows (#2940 review)", async () => {
  const p = player(true);
  const status = { connecting: true, type: undefined };
  p._status = status;
  page([p]);
  await pageProbe({ freeze: true }, () => []);
  assert.equal(p._status, status);
  assert.deepEqual({ ...p._status }, { connecting: true, type: undefined });
});

test("a capture's probe answers only once HA has drawn the hidden overlay: it waits for the player's update (#2940 review)", async () => {
  const p = player(true);
  // Lit's update, held back until the test lets it finish: the overlay is drawn hidden only then.
  let finish = null;
  Object.defineProperty(p, 'updateComplete', {
    configurable: true,
    get: () => new Promise((resolve) => { finish = () => { p.rendered = p._controlsVisible; resolve(true); }; }),
  });
  page([p]);
  let answered = false;
  const probe = pageProbe({ freeze: true }, () => []).then(() => { answered = true; });
  await new Promise((resolve) => setTimeout(resolve, 20));
  // Hidden but not drawn yet: the probe hasn't answered, so the screenshot that follows it can't come yet.
  assert.deepEqual([p._controlsVisible, p.rendered, answered], [false, true, false]);
  finish();
  await probe;
  assert.deepEqual([p.rendered, answered], [false, true]);
});

for (const timerFired of [false, true]) {
  const when = timerFired ? 'while HA is already hiding the overlay' : 'while the overlay is visible';
  test(`the first frozen Talk probe finishes both fades ${when} (#3195)`, async () => {
    const p = player();
    page([p]);
    // The timer can clear the flag before Lit has removed .visible from the rendered overlay.
    if (timerFired) p._hideControls();
    // Only after Lit renders do the badge and fullscreen button start fading out.
    const opacity = { badge: 1, fullscreen: 1 };
    p.shadowRoot = new Node([]);
    p.shadowRoot.getAnimations = () => p.rendered ? [] : Object.keys(opacity).map((key) => ({
      effect: { getComputedTiming: () => ({ iterations: 1 }) },
      finish() { opacity[key] = 0; },
    }));
    await pageProbe({ freeze: true }, () => []);
    assert.deepEqual(opacity, { badge: 0, fullscreen: 0 });
    p.statusChanged({ type: 'web_rtc', connecting: false });
    await p.updateComplete;
    assert.equal(p.rendered, false, 'the overlay stays hidden on connection until the screenshot');
    await pageProbe({}, () => []);
    p.statusChanged({ type: 'hls', connecting: false });
    await p.updateComplete;
    assert.equal(p.rendered, true, 'HA can show the overlay after capture');
  });
}

/**
 * HA's `ha-camera-player` as Lit builds it (frontend 20261125.5): `_controlsVisible` is the class's accessor on its
 * prototype, set in the constructor (the overlay up), and the template's `@focusin=${this._showControls}` keeps the
 * function it read at the player's last render until it renders again. A class each, so each test holds its own.
 */
function litPlayerClass() {
  return class LitPlayer extends El {
    constructor(visible = true) {
      super('ha-camera-player');
      this.pending = false;
      this._showControls = () => { this._controlsVisible = true; };
      this._controlsVisible = visible;
      this.render();
    }
    get _controlsVisible() { return this.__visible; }
    set _controlsVisible(v) { this.__visible = v; this.pending = true; }
    _hideControls() { this._controlsVisible = false; }
    requestUpdate() { this.pending = true; }
    render() { this.pending = false; this.focusin = this._showControls; this.rendered = this._controlsVisible; }
    get updateComplete() { return Promise.resolve().then(() => { if (this.pending) this.render(); return true; }); }
  };
}

function litPage(Player, players) {
  page(players);
  globalThis.customElements = { get: (name) => (name === 'ha-camera-player' ? Player : true) };
  globalThis.window.__gwHeldPlayers = undefined;
  globalThis.window.__gwOverlayHeld = undefined;
}

test("a focus in a player HA had already hidden doesn't bring its overlay back during a capture (#3195)", async () => {
  const Player = litPlayerClass();
  // HA's timer hid it before the probe: its last render bound HA's own _showControls to focusin.
  const p = new Player(false);
  litPage(Player, [p]);
  await pageProbe({ freeze: true }, () => []);
  p.focusin();
  await p.updateComplete;
  assert.equal(p.rendered, false);
  // After the capture HA's own is bound again: a focus shows the overlay, as on any page.
  await pageProbe({}, () => []);
  await p.updateComplete;
  p.focusin();
  await p.updateComplete;
  assert.equal(p.rendered, true);
});

test("a player HA makes during a capture comes up with its overlay hidden, and has HA's state after it (#3195)", async () => {
  const Player = litPlayerClass();
  const first = new Player(true);
  litPage(Player, [first]);
  await pageProbe({ freeze: true }, () => []);
  assert.equal(first.rendered, false);
  // HA's dialog draws a new player between the probe and the screenshot: its constructor puts the overlay up.
  const made = new Player(true);
  assert.equal(made.rendered, false);
  await pageProbe({}, () => []);
  assert.equal(made._controlsVisible, true);
});

test("a player whose class has no accessor for the flag is held as before (#3195)", async () => {
  const p = player(true);
  litPage(class extends El {}, [p]);
  await pageProbe({ freeze: true }, () => []);
  assert.deepEqual([p._controlsVisible, p.rendered], [false, false]);
});

test('a frozen probe clears an already rendered overlay even when the held getter reads false (#3248)', async () => {
  const Player = litPlayerClass();
  const p = new Player();
  const behind = new Player();
  litPage(Player, [p]);
  document.children.push(behind);
  behind.parentNode = document;
  await pageProbe({ freeze: true }, () => []);
  // The previous render still shows Live and fullscreen. Reading the held accessor won't queue a Lit update.
  behind.rendered = true;
  behind.shadowRoot = new Node([]);
  behind.shadowRoot.querySelector = () => ({});
  p.rendered = true;
  p.shadowRoot = new Node([]);
  p.shadowRoot.querySelector = (sel) => sel.includes('.overlay.visible') && p.rendered ? {} : null;
  assert.equal(p._controlsVisible, false);
  globalThis.ShadowRoot = class {};
  await pageProbe({ moreInfo: 'camera.porch', dialog: { el: p }, freeze: true }, () => []);
  assert.equal(p.rendered, false);
  assert.equal(behind.rendered, true);
});

test('a dashboard capture redraws a stale visible overlay under the held getter', async () => {
  const Player = litPlayerClass();
  const p = new Player();
  litPage(Player, [p]);
  await pageProbe({ freeze: true }, () => []);
  p.rendered = true;
  p.shadowRoot = new Node([]);
  p.shadowRoot.querySelector = (sel) => sel === '.overlay.visible' && p.rendered ? {} : null;
  await pageProbe({ freeze: true }, () => []);
  assert.equal(p.rendered, false);
});
