import { test } from 'node:test';
import assert from 'node:assert/strict';
import { JSDOM } from 'jsdom';
import { readFileSync } from 'node:fs';
import { setTimeout as delay } from 'node:timers/promises';
const read = (name) => readFileSync(new URL('../worker/public/bench/' + name, import.meta.url), 'utf8');
test('bundled Gather panel connects virtual Fastboot and requires a positive relay claim before sending bytes', async (t) => {
  const { window: w } = new JSDOM('<div id="deviceMount"></div>', {
    runScripts: 'outside-only',
    url: 'https://example.test/',
  });
  t.after(() => w.close());
  const root = w.document.querySelector('div').attachShadow({ mode: 'open' });
  root.innerHTML = read('owner.txt');
  const usb = new w.EventTarget(),
    writes = [],
    messages = [];
  const alternate = {
    interfaceClass: 255,
    interfaceSubclass: 66,
    interfaceProtocol: 3,
    endpoints: ['in', 'out'].map((direction, i) => ({ type: 'bulk', direction, endpointNumber: i + 1 })),
  };
  const configuration = { interfaces: [{ interfaceNumber: 0, alternate, alternates: [alternate] }] };
  const panel = {
    configuration,
    configurations: [configuration],
    async open() {},
    async claimInterface() {},
    async close() {},
    async transferOut(_, buf) {
      writes.push(new TextDecoder().decode(buf));
      return { status: 'ok', bytesWritten: buf.length };
    },
    async transferIn() {
      return { status: 'ok', data: new DataView(new TextEncoder().encode('OKAYtest').buffer) };
    },
  };
  usb.getDevices = async () => [panel];
  usb.requestDevice = async () => panel;
  Object.defineProperty(w.navigator, 'usb', { value: usb });
  Object.assign(w, {
    TextEncoder,
    TextDecoder,
    AbortController,
    AbortSignal,
    ReadableStream,
    WritableStream,
    TransformStream,
  });
  w.eval(read('device.js').replace(/export\s*\{\s*(\w+) as attachGather\s*\};?/, 'window.attachGather=$1;'));
  let refuse = true;
  const hardware = w.attachGather({
    async send(action, body) {
      messages.push({ action, body });
      if (refuse && body.decision === 'running') throw Error('Stale');
    },
  });
  await delay(10);
  const rows = Array.from(root.querySelectorAll('.device'));
  assert.equal(rows.length, 5);
  rows
    .find((r) => /fastboot/i.test(r.textContent))
    .querySelector('button')
    .click();
  await delay(10);
  assert.ok(messages.some((m) => m.body.transports?.fastboot));
  const ask = () =>
    hardware.receive({
      id: crypto.randomUUID(),
      status: 'pending',
      kind: 'command',
      transport: 'fastboot',
      title: 'Read model',
      explanation: 'Check panel model',
      commands: ['getvar product'],
      impact: 'read-only',
    });
  ask();
  assert.deepEqual(writes, []);
  root.querySelector('#queue .primary').click();
  await delay(15);
  assert.deepEqual(writes, []);
  refuse = false;
  ask();
  root.querySelector('#queue .primary').click();
  await delay(30);
  assert.deepEqual(writes, ['getvar:product']);
  assert.ok(messages.some((m) => m.body.decision === 'completed' && m.body.output.includes('test')));
  await hardware.close();
});
