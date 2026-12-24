// The mark the device run looks for on its screenshots, to know the screen has caught up with HA's page (#3504,
// lib/devicepage.mjs `frameMark`, FrameMark.kt).
import test from 'node:test';
import assert from 'node:assert/strict';
import { frameMark } from '../lib/devicepage.mjs';

function page() {
  const body = [];
  globalThis.window = {};
  globalThis.document = {
    body: { append: (e) => { body.push(e); e.isConnected = true; } },
    createElement: () => {
      const e = { attributes: {}, style: {}, open: false };
      e.setAttribute = (k, v) => { e.attributes[k] = v; };
      e.showPopover = () => { e.open = true; };
      e.remove = () => { body.splice(body.indexOf(e), 1); e.isConnected = false; };
      return e;
    },
  };
  return body;
}

test('a probe that asks for the mark puts one over the middle of the dialog, above a modal one', () => {
  const body = page();
  const slot = { x: 27, y: 40, w: 1026, h: 717 };
  assert.equal(frameMark({ freeze: true, frameMark: true }, slot), true);
  assert.equal(frameMark({ freeze: true, frameMark: true }, slot), true);
  assert.equal(body.length, 1);
  assert.equal(body[0].attributes.popover, 'manual');
  assert.equal(body[0].open, true);
  assert.match(body[0].style.cssText, /position: fixed;.*background: #f0f; width: 40px; height: 40px; left: 520px; top: 378\.5px$/);
});

test('any other probe takes it away, and none comes without a dialog', () => {
  const body = page();
  frameMark({ freeze: true, frameMark: true }, { x: 0, y: 0, w: 100, h: 100 });
  assert.equal(frameMark({ freeze: true }, { x: 0, y: 0, w: 100, h: 100 }), false);
  assert.deepEqual(body, []);
  assert.equal(frameMark({ freeze: true, frameMark: true }, undefined), false);
  assert.equal(frameMark(undefined, undefined), false);
  assert.deepEqual(body, []);
});
