// The Talk step of HA's camera dialog (#2880, lib/devicepage.mjs `moreInfoDialog` with `moreInfoCameraTalk`), which
// capture.mjs and the device run both take, on a stand-in of HA's page: more-info-camera's row as its render() draws it
// (frontend 20261125.1), and the events its ha-camera-player sends. No microphone: only those events and the meter's
// CSS variable.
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
  constructor(localName, { classes = [], slot = null, shadow = null, children = [] } = {}) {
    super(children);
    this.localName = localName;
    this.classes = classes;
    this.slot = slot;
    this.shadowRoot = shadow ? new Node(shadow) : null;
    const vars = {};
    this.style = { setProperty: (k, v) => { vars[k] = String(v); }, getPropertyValue: (k) => vars[k] ?? '', removeProperty: (k) => { delete vars[k]; } };
  }
  getBoundingClientRect() { return { x: 0, y: 0, width: 580, height: 480 }; }
  // `tag`, `.a`, `.a b`'s last part, `[slot=start]`.
  matches(sel) {
    const s = sel.trim().split(/\s+/).pop();
    if (s === '[slot=start]') return this.slot === 'start';
    const m = /^([a-z-]*)((?:\.[a-z-]+)*)$/.exec(s);
    if (!m) return false;
    const [, tag, cls] = m;
    if (tag && tag !== this.localName) return false;
    return !cls || cls.split('.').filter(Boolean).every((c) => this.classes.includes(c));
  }
}

/** HA's camera dialog: more-info-camera with its player, re-rendering its Talk row as HA's does. */
function page({ twoWay = true } = {}) {
  const cam = { stream: 'hls', mic: 'off', twoWay, events: [] };
  const player = new El('ha-camera-player');
  const shadow = [player];
  const camera = new El('more-info-camera', { shadow });
  let meter = null;
  const render = () => {
    shadow.length = 1;
    if (!cam.twoWay) return;
    const on = cam.mic === 'on' || cam.mic === 'connecting';
    const button = new El('ha-button', { children: [cam.mic === 'connecting' ? new El('ha-spinner', { slot: 'start' }) : new El('ha-svg-icon', { slot: 'start' })] });
    button.appearance = on ? 'accent' : 'filled';
    button.disabled = !on && cam.stream !== 'web_rtc';
    const level = meter?.style.getPropertyValue('--microphone-level');
    meter = new El('div', { classes: ['microphone-meter'], children: [...(cam.mic === 'on' ? [new El('span', { classes: ['microphone-waves'] })] : []), button] });
    // HA's updated(): a new microphone state stops the meter (removes --microphone-level); the probe sets it after.
    if (level && !cam.changed) meter.style.setProperty('--microphone-level', level);
    cam.changed = false;
    shadow.push(new El('div', { classes: ['buttons'], children: [meter] }));
  };
  player.dispatchEvent = (ev) => {
    cam.events.push([ev.type, ev.detail]);
    if (ev.type === 'stream-type-changed') cam.stream = ev.detail.type;
    if (ev.type === 'microphone-changed') { cam.mic = ev.detail.state; cam.changed = true; }
    render();
    return true;
  };
  render();
  const mi = new El('ha-more-info-dialog', { shadow: [new El('wa-dialog', { shadow: [new El('dialog')] }), new El('ha-more-info-info'), camera] });
  globalThis.document = new Node([new El('home-assistant'), mi]);
  globalThis.window = {};
  globalThis.CustomEvent = class { constructor(type, init) { this.type = type; this.detail = init?.detail; } };
  return { cam, meter: () => meter, player };
}

// The capture and the device run hold the page's Date (holdClock: Date.now() stands still); the probe's waits run on
// performance.now(), which moves.
let clock = 1_000_000;
Date.now = () => 1_797_528_842_795;
globalThis.performance = { now: () => clock };

/** Polls the probe as the run does (every 100 ms here), until it returns the dialog or [n] polls pass. */
function poll(opts, n = 20) {
  for (let i = 0; i < n; i++) {
    const r = moreInfoDialog(opts);
    if (r) return r;
    clock += 100;
  }
  return null;
}

for (const state of ['off', 'connecting', 'on']) {
  test(`${state}: the player's WebRTC stream and microphone state, then the dialog`, () => {
    const { cam, meter } = page();
    const open = poll({ moreInfo: 'camera.front_door', moreInfoCameraTalk: state });
    assert.equal(open?.mode, 'dialog');
    assert.equal(cam.stream, 'web_rtc');
    assert.equal(cam.mic, state);
    assert.equal(meter().style.getPropertyValue('--microphone-level'), state === 'on' ? '0.5' : '');
  });
}

test('the level waits out the meter\'s 150 ms fade before the dialog is the slot', () => {
  page();
  const opts = { moreInfo: 'camera.front_door', moreInfoCameraTalk: 'on' };
  const t0 = clock;
  let open = null;
  while (!(open = moreInfoDialog(opts)) && clock - t0 < 2000) clock += 50;
  assert.ok(open);
  assert.ok(performance.now() - window.__gwCameraTalkAt >= 300, 'the last change at least 300 ms before');
});

test('no Talk row yet (the player has not said two_way_audio): it waits and sends nothing', () => {
  const { cam } = page({ twoWay: false });
  assert.equal(poll({ moreInfo: 'camera.front_door', moreInfoCameraTalk: 'on' }, 5), null);
  assert.deepEqual(cam.events, []);
});

test("the player's own later event undoes it: the events go again, then the dialog", () => {
  const { cam, player } = page();
  const opts = { moreInfo: 'camera.front_door', moreInfoCameraTalk: 'off' };
  assert.ok(poll(opts));
  player.dispatchEvent(new CustomEvent('stream-type-changed', { detail: { type: 'hls' } }));
  assert.equal(moreInfoDialog(opts), null);
  assert.ok(poll(opts));
  assert.equal(cam.stream, 'web_rtc');
});

test('a dialog already in the state takes no events', () => {
  const { cam } = page();
  const opts = { moreInfo: 'camera.front_door', moreInfoCameraTalk: 'connecting' };
  assert.ok(poll(opts));
  const sent = cam.events.length;
  assert.ok(poll(opts));
  assert.equal(cam.events.length, sent);
});
