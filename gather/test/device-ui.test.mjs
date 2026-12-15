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
  Object.defineProperty(w.crypto, 'subtle', { value: crypto.subtle });
  w.URL.createObjectURL = () => 'blob:sample';
  w.HTMLAnchorElement.prototype.click = () => {};
  const link = {
    diagnosticsOnly: true,
    async download() {
      return new Response('test');
    },
    async upload(bytes, sha256, id) {
      return Response.json({ id, sha256, size: bytes.length });
    },
    async send(action, body) {
      messages.push({ action, body });
      if (refuse && body.decision === 'running') throw Error('Stale');
    },
  };
  const hardware = w.attachGather(link);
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
  link.diagnosticsOnly = false;
  const replies = [];
  panel.transferIn = async () => {
    const cmd = writes.at(-1);
    if (!replies.length) {
      if (cmd.startsWith('getvar:partition-size:')) replies.push('OKAY0x4');
      else if (cmd === 'upload') replies.push('DATA00000004', writes.includes('flash:boot') ? 'oops' : 'test', 'OKAY');
      else if (cmd.startsWith('download:')) replies.push('DATA00000004');
      else replies.push('OKAY');
    }
    return { status: 'ok', data: new DataView(new TextEncoder().encode(replies.shift()).buffer) };
  };
  const backup = {
    id: crypto.randomUUID(),
    kind: 'command',
    transport: 'fastboot',
    status: 'pending',
    requestedBy: 'maintainer',
    binaryRead: true,
    commands: ['read-blob boot'],
    impact: 'read-only',
    title: 'Save boot',
    explanation: 'Save the original',
  };
  hardware.receive(backup);
  root.querySelector('#queue .primary').click();
  const result = async (id) => {
    for (let i = 0; i < 100; i++) {
      const match = messages.find((m) => m.body.id === id && ['error', 'completed'].includes(m.body.decision));
      if (match) return match.body;
      await delay(10);
    }
    assert.fail('No final decision');
  };
  const saved = await result(backup.id);
  assert.equal(saved.decision, 'completed');
  const sha = saved.results[0].blob.sha256;
  assert.ok(saved.output.includes(backup.id) && saved.output.includes(sha));
  const write = {
    ...backup,
    id: crypto.randomUUID(),
    binaryRead: false,
    requestedBy: 'agent',
    impact: 'write',
    commands: ['flash-blob boot ' + crypto.randomUUID() + ' ' + sha],
    backups: [{ id: backup.id, target: 'boot', size: 4 }],
  };
  hardware.receive(write);
  const approve = root.querySelector('#queue .primary');
  assert.match(root.querySelector('#queue').textContent, /Backup verified.*boot.*SHA-256 matched/);
  assert.equal(approve.disabled, true);
  root.querySelector('#queue input[type=checkbox]').click();
  assert.equal(approve.disabled, false);
  approve.click();
  const failed = await result(write.id);
  assert.equal(failed.decision, 'error');
  assert.match(failed.error, /read.back|verify|mismatch/i);
  assert.ok(writes.indexOf('flash:boot') > 0 && writes.lastIndexOf('upload') > writes.indexOf('flash:boot'));
  const boot = {
    ...backup,
    id: crypto.randomUUID(),
    binaryRead: false,
    impact: 'ram-only',
    commands: ['boot-blob ' + crypto.randomUUID() + ' ' + sha],
  };
  hardware.receive(boot);
  assert.match(root.querySelector('#queue').textContent, /runs code from RAM/);
  w.Blob = Blob;
  root.querySelector('#queue .primary').click();
  assert.equal((await result(boot.id)).decision, 'completed');
  assert.deepEqual(writes.slice(-3), ['download:00000004', 'test', 'boot']);
  await hardware.close();
});

test('full Gather UART supports manual input, paced Ctrl+C, a repeated prompt and partial timeout output', async (t) => {
  const { window: w } = new JSDOM('<div id="deviceMount"></div>', {
    runScripts: 'outside-only',
    url: 'https://example.test/',
  });
  t.after(() => w.close());
  const root = w.document.querySelector('div').attachShadow({ mode: 'open' });
  root.innerHTML = read('owner.txt');
  const serial = new w.EventTarget(),
    decisions = [];
  let received = '',
    controller;
  const send = (text) => controller.enqueue(new TextEncoder().encode(text));
  const port = {
    open: async () => {},
    close: async () => {},
    readable: new ReadableStream({
      start(c) {
        controller = c;
      },
    }),
    writable: new WritableStream({
      write(data) {
        received += new TextDecoder().decode(data);
        if (received.endsWith('\x03')) {
          send('=>');
          setTimeout(() => send('=>'), 40);
        }
        if (received.endsWith('printenv\r')) send('partial output');
      },
    }),
  };
  serial.requestPort = async () => port;
  serial.getPorts = async () => [port];
  Object.defineProperty(w.navigator, 'serial', { value: serial });
  Object.assign(w, {
    TextEncoder,
    TextDecoder,
    ReadableStream,
    WritableStream,
    TransformStream,
    AbortController,
    AbortSignal,
  });
  w.eval(read('device.js').replace(/export\s*\{\s*(\w+) as attachGather\s*\};?/, 'window.attachGather=$1;'));
  const link = {
    diagnosticsOnly: true,
    async send(action, body) {
      if (action === 'decision') decisions.push(body);
    },
  };
  const hardware = w.attachGather(link);
  const manual = root.querySelector('#manualCmd');
  assert.ok(manual.parentElement.hidden);
  link.diagnosticsOnly = false;
  hardware.receive();
  root.querySelector('[aria-label="Connect Serial"]').click();
  await delay(20);
  assert.equal(manual.parentElement.hidden, false);
  manual.value = 'version';
  root.querySelector('#btnSendManual').click();
  await delay(120);
  assert.equal(received, 'version\r');
  hardware.receive({
    id: crypto.randomUUID(),
    kind: 'command',
    requestedBy: 'agent',
    title: 'Inspect',
    explanation: 'Inspect state',
    impact: 'ram-only',
    status: 'pending',
    transport: 'serial',
    commands: ['\x03', 'printenv'],
    paceMs: 8,
    waitPrompt: '=>',
    timeoutMs: 1000,
  });
  assert.match(root.querySelector('#queue').textContent, /Changes device state.*Ctrl\+C/s);
  root.querySelector('#queue .primary').click();
  for (let i = 0; i < 100 && decisions.length < 2; i++) await delay(25);
  assert.equal(received, 'version\r\x03printenv\r');
  assert.equal(decisions.at(-1).decision, 'error');
  assert.match(decisions.at(-1).output, /=>=>partial output/);
  await hardware.close();
});

test('Rockchip MaskROM sends two checked RAM stages with a short final packet and stops on a short write', async () => {
  const { loadMaskrom } = await import('../../tools/remote-bench/maskrom.ts');
  const packets = [];
  const device = {
    async controlTransferOut(header, data) {
      packets.push([header.index, data]);
      return { status: 'ok', bytesWritten: data.length };
    },
  };
  const signal = new AbortController().signal;
  const sample = new TextEncoder().encode('123456789');
  await loadMaskrom(device, sample, new Uint8Array(4094), signal);
  assert.deepEqual(
    packets.map(([index, bytes]) => [index, bytes.length]),
    [
      [0x471, 11],
      [0x472, 4096],
      [0x472, 1],
    ],
  );
  assert.deepEqual([...packets[0][1].slice(-2)], [0x29, 0xb1]);
  await assert.rejects(
    loadMaskrom({ controlTransferOut: async () => ({ status: 'ok', bytesWritten: 0 }) }, sample, sample, signal),
    /Incomplete/,
  );
});
