// Exercise the bundled owner page with a virtual USB interface, no device or open port.
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import test from 'node:test';
import { JSDOM } from 'jsdom';

const html = readFileSync(new URL('build/client.html', import.meta.url), 'utf8');
async function until(condition) {
  for (let i = 0; i < 100; i++) {
    if (condition()) return;
    await new Promise(resolve => setTimeout(resolve, 5));
  }
  assert.fail('Owner page did not reach the expected state');
}

async function bench(t) {
  const dom = new JSDOM(html, { url: 'https://example.test/?token=example', runScripts: 'outside-only' });
  const w = dom.window;
  t.after(() => w.close());
  const usb = new w.EventTarget();
  const writes = [],
    decisions = [],
    terminal = [];
  let stream,
    devices = [],
    refuse = false;
  let now = Date.now();
  w.Date.now = () => now;
  const alternate = {
    interfaceClass: 255,
    interfaceSubclass: 66,
    interfaceProtocol: 3,
    endpoints: [
      { type: 'bulk', direction: 'in', endpointNumber: 1 },
      { type: 'bulk', direction: 'out', endpointNumber: 2 },
    ],
  };
  const configuration = { interfaces: [{ interfaceNumber: 0, alternate, alternates: [alternate] }] };
  const d = {
    configurations: [configuration],
    configuration,
    vendorId: 1,
    productId: 2,
    serialNumber: crypto.randomUUID(),
    async claimInterface() {},
    async open() {},
    async close() {},
    async transferOut(_, buf) {
      writes.push(new TextDecoder().decode(buf));
      return { status: 'ok', bytesWritten: buf.length };
    },
    async transferIn() {
      now += 601000;
      return { status: 'ok', data: new DataView(new TextEncoder().encode('OKAYtest').buffer) };
    },
  };
  devices = [d];
  usb.getDevices = async () => devices;
  usb.requestDevice = async () => d;
  Object.defineProperty(w.navigator, 'usb', { value: usb });
  Object.assign(w, {
    TextEncoder,
    TextDecoder,
    ReadableStream,
    WritableStream,
    TransformStream,
    AbortController,
    AbortSignal,
    EventSource: class extends w.EventTarget {
      constructor() {
        super();
        stream = this;
      }
      close() {}
    },
    fetch: async (url, init = {}) => {
      if (url.includes('/pending')) return Response.json({ scope: ['fastboot'], proposals: [] });
      if (url.includes('/terminal')) terminal.push(JSON.parse(init.body));
      if (url.includes('/decision')) {
        const body = JSON.parse(init.body);
        decisions.push(body);
        if (refuse) return Response.json({ error: 'Already claimed' }, { status: 409 });
      }
      return Response.json({});
    },
  });
  w.eval(w.document.querySelector('script').textContent);
  const get = selector => w.document.querySelector(selector);
  const connected = () => !!get('.device[data-connected=true]');
  await until(() => get('.device button'));
  get('.device button').click();
  await until(connected);
  return {
    get,
    writes,
    decisions,
    connected,
    terminal,
    propose(impact, commands, backups) {
      const data = JSON.stringify([
        {
          id: crypto.randomUUID(),
          kind: 'command',
          title: 'Test',
          explanation: 'Test this step',
          impact,
          commands,
          transport: 'fastboot',
          backups,
        },
      ]);
      stream.dispatchEvent(new w.MessageEvent('queue', { data }));
    },
    refuse() {
      refuse = true;
    },
    detach() {
      devices = [];
      usb.dispatchEvent(Object.assign(new w.Event('disconnect'), { device: d }));
    },
    attach(...overrides) {
      devices = overrides.map(o => ({ ...d, ...o }));
      usb.dispatchEvent(Object.assign(new w.Event('connect'), { device: devices[0] }));
    },
  };
}

test('owner page stops an automatic batch when consent expires after the first probe', async t => {
  const b = await bench(t);
  b.get('#auto').click();
  await until(() => b.get('#grant.ok'));
  b.propose('read-only', ['getvar product', 'getvar version']);
  await until(() => b.decisions.length === 2);
  assert.equal(b.decisions[0].automatic, true);
  assert.equal(b.decisions[1].decision, 'error');
  assert.deepEqual(b.writes, ['getvar:product']);
});

test('missing backup or unchecked consent blocks writes and a refused claim executes nothing', async t => {
  const b = await bench(t);
  b.propose('write', ['getvar product']);
  assert.equal(b.get('#queue .primary').disabled, true);
  b.propose('write', ['getvar product'], [{ target: 'boot', size: 64 }]);
  const approve = b.get('#queue .primary');
  assert.equal(approve.disabled, true);
  approve.click();
  assert.equal(b.decisions.length, 0);
  b.get('#queue input[type=checkbox]').click();
  b.refuse();
  approve.click();
  await until(() => !b.get('#notice').hidden);
  assert.equal(b.decisions.length, 1);
  assert.deepEqual(b.writes, []);
});

test('reconnection needs one matching USB device and leaves automatic reads paused', async t => {
  const b = await bench(t);
  b.get('#reconnect').checked = true;
  b.get('#auto').click();
  await until(() => b.get('#grant.ok'));
  b.detach();
  await until(() => !b.connected());
  for (const devices of [
    [{ serialNumber: '' }],
    [{ vendorId: 3 }],
    [{ productId: 4 }],
    [{ serialNumber: crypto.randomUUID() }],
    [{}, {}],
  ]) {
    b.attach(...devices);
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(b.connected(), false);
  }
  b.attach({});
  await until(b.connected);
  assert.equal(b.get('#grant').textContent, 'Off');
  b.propose('read-only', ['getvar product']);
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(b.writes, []);
});

test('live console includes recent output on request and continues between proposals until stopped', async t => {
  const b = await bench(t);
  assert.equal(b.terminal.length, 0);
  b.get('#redactExtra').value = 'Fastboot';
  b.get('#shareTerm').click();
  await until(() => b.terminal.some(e => e.action === 'chunk'));
  const output = () => b.terminal.map(e => e.text).join('');
  assert.match(output(), /\[redacted\] connected/);
  b.detach();
  await until(() => output().includes('released'));
  assert.doesNotMatch(output(), /Fastboot/);
  b.get('#shareTerm').click();
  assert.equal(b.terminal.at(-1).action, 'stop');
  b.get('#recent').checked = false;
  b.get('#shareTerm').click();
  await until(() => b.get('#liveIndicator.ok'));
  assert.equal(b.terminal.at(-1).action, 'start');
});

test('observer shows scoped transports, requests screenshots and lists active and downloadable dumps', async t => {
  const dom = new JSDOM(html, { url: 'http://localhost:8789/admin', runScripts: 'outside-only' });
  const w = dom.window;
  t.after(() => w.close());
  let stream, sent;
  Object.assign(w, {
    TextEncoder, TextDecoder, ReadableStream, WritableStream, TransformStream, AbortController, AbortSignal,
    EventSource: class extends w.EventTarget { constructor() { super(); stream = this; } },
    fetch: async (url, init) => {
      if (url === '/propose') sent = JSON.parse(init.body);
      return Response.json({ kiln: 'http://localhost:5174/', publicUrl: 'http://localhost:8788/' });
    },
  });
  w.eval(w.document.querySelector('script').textContent);
  const get = id => w.document.getElementById(id);
  const show = artifacts => stream.dispatchEvent(new w.MessageEvent('status', { data: JSON.stringify({
    scope: ['adb', 'rockusb', 'fel'], owner: { kilnRequests: true, browserConnected: true, transports: {}, available: { rockusb: true } },
    entries: [], proposals: [], artifacts,
  }) }));
  show([{ type: 'dump', name: 'boot', state: 'running', fraction: 0.5, title: 'Read image' }]);
  assert.match(get('connections').textContent, /RockUSB/);
  assert.doesNotMatch(get('connections').textContent, /FEL|ADB/);
  assert.equal(get('requestKind').querySelector('[value=fel]').disabled, false);
  assert.match(get('scopeHint').textContent, /Fastboot/);
  assert.equal(get('files').querySelector('progress').value, 0.5);
  get('requestKind').value = 'screenshot';
  get('requestKind').dispatchEvent(new w.Event('change'));
  get('requestTitle').value = 'Screen';
  get('requestWhy').value = 'Review screen';
  get('requestSend').click();
  await until(() => sent);
  assert.equal(sent.target, 'kiln');
  assert.equal(sent.attachment, 'screenshot');
  assert.equal(sent.commands, undefined);
  show([{ type: 'dump', name: 'boot', state: 'ready', id: 'example', size: 50, title: 'Read image' }]);
  assert.equal(get('files').querySelector('a').download, 'boot.img');
});
