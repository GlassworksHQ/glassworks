import { test } from 'node:test';
import assert from 'node:assert/strict';
import { JSDOM } from 'jsdom';
import { readFileSync } from 'node:fs';
import { setTimeout as delay } from 'node:timers/promises';
const read = (name) => readFileSync(new URL('../worker/public/bench/' + name, import.meta.url), 'utf8');
// The test DOM only ever gets this checkout's own built markup and script.
const showPanel = (root) => {
  root.innerHTML = read('owner.txt'); // nosemgrep: javascript.browser.security.insecure-document-method.insecure-document-method, javascript.browser.security.insecure-innerhtml.insecure-innerhtml
};
const loadBundle = (w) => {
  // nosemgrep: javascript_eval_rule-eval-with-expression
  w.eval(read('device.js').replace(/export\s*\{\s*(\w+) as attachGather\s*\};?/, 'window.attachGather=$1;'));
};
test('bundled Gather panel connects virtual Fastboot and requires a positive relay claim before sending bytes', async (t) => {
  const { window: w } = new JSDOM('<div id="deviceMount"></div>', {
    runScripts: 'outside-only',
    url: 'https://example.test/',
  });
  t.after(() => w.close());
  const root = w.document.querySelector('div').attachShadow({ mode: 'open' });
  showPanel(root);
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
  loadBundle(w);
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
  showPanel(root);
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
  loadBundle(w);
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

async function virtualConsole(t) {
  const { window: w } = new JSDOM('<div id="deviceMount"></div>', {
    runScripts: 'outside-only',
    url: 'https://example.test/',
  });
  t.after(() => w.close());
  const root = w.document.querySelector('div').attachShadow({ mode: 'open' });
  showPanel(root);
  const serial = new w.EventTarget(),
    decisions = [],
    messages = [],
    commands = [],
    downloads = [],
    uploads = new Map();
  const ram = Buffer.alloc(8192),
    storage = Buffer.alloc(64 * 512, 0x71);
  const { crc32 } = await import('node:zlib');
  const base = 0x42000000;
  const fault = { drop: true, mismatch: false, crc: false, corrupt: false, shortEcho: false, noisyEcho: false };
  let controller,
    line = '',
    reads = 0;
  const send = (text) => controller.enqueue(new TextEncoder().encode(text));
  function run(cmd) {
    commands.push(cmd);
    const [verb, a, b, c, d] = cmd.split(' ');
    const hex = (s) => parseInt(s, 16);
    if (verb === 'printenv') return 'kernel_addr_r=0x42000000';
    if (cmd === 'mmc dev 2 1') return 'switch to partitions #1, OK\nmmc2(part 1) is current device';
    if (cmd === 'mmc info') return 'Erase Group Size: 1 KiB';
    if (verb === 'mmc') {
      if (a === 'erase') {
        storage.fill(255, hex(b) * 512, (hex(b) + hex(c)) * 512);
        return hex(c) + ' blocks erased: OK';
      }
      const at = hex(b) - base,
        start = hex(c) * 512,
        len = hex(d) * 512;
      if (a === 'read') {
        storage.copy(ram, at, start, start + len);
        if (fault.mismatch && ++reads === 2) ram[at] ^= 1;
        return hex(d) + ' blocks read: OK';
      }
      if (a === 'write') {
        ram.copy(storage, start, at, at + len);
        if (fault.corrupt) storage[start] ^= 1;
        return hex(d) + ' blocks written: OK';
      }
    }
    const at = hex(a) - base;
    if (verb === 'md.b') {
      const rows = [];
      for (let off = 0; off < hex(b); off += 16) {
        const row = ram.subarray(at + off, at + off + 16);
        rows.push(
          (hex(a) + off).toString(16) +
            ': ' +
            [...row].map((x) => x.toString(16).padStart(2, '0')).join(' ') +
            '  PRIVATE-DUMP',
        );
      }
      if (fault.drop) {
        rows.splice(4, 1);
        fault.drop = false;
      }
      return rows.join('\r\n');
    }
    if (verb === 'crc32') {
      const sum = crc32(ram.subarray(at, at + hex(b)));
      return (
        'CRC32 for ' +
        a +
        ' ... ' +
        (hex(a) + hex(b) - 1).toString(16) +
        ' ==> ' +
        (fault.crc ? '00000000' : sum.toString(16).padStart(8, '0'))
      );
    }
    if (verb === 'mw.l') {
      ram.writeUInt32LE(hex(b), at);
      return '';
    }
    if (verb === 'cmp.b') return 'Total of ' + hex(c) + ' byte(s) were the same';
    if (verb === 'version') return 'sample';
    return 'Unknown command';
  }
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
        const ch = new TextDecoder().decode(data);
        if (ch === '\r') {
          const out = run(line);
          if (fault.overrun && line.startsWith('md.b ')) {
            fault.overrun = false;
            controller.error(new Error('BufferOverrunError'));
            port.readable = new ReadableStream({
              start(c) {
                controller = c;
              },
            });
          }
          line = '';
          send('\r\n' + out + '\r\n=>=> ');
        } else {
          line += ch;
          // Leftover prompts and noise ahead of an echo must be refused at once, not hang the page.
          if (fault.noisyEcho && line === 'm') send('=>    '.repeat(14) + 'x ');
          if (!fault.shortEcho || line !== 'mmc write 4') send(ch);
        }
      },
    }),
  };
  let ports = [port];
  serial.getPorts = async () => ports;
  serial.requestPort = async () => port;
  Object.defineProperty(w.navigator, 'serial', { value: serial });
  Object.assign(w, {
    TextEncoder,
    TextDecoder,
    AbortController,
    AbortSignal,
    ReadableStream,
    WritableStream,
    TransformStream,
    Blob,
  });
  Object.defineProperty(w.crypto, 'subtle', { value: crypto.subtle });
  w.URL.createObjectURL = () => 'blob:sample';
  w.HTMLAnchorElement.prototype.click = function () {
    downloads.push(this.download);
  };
  loadBundle(w);
  const link = {
    diagnosticsOnly: false,
    async send(action, body) {
      messages.push({ action, body });
      if (action === 'decision') decisions.push(body);
    },
    async upload(bytes, sha256, id) {
      uploads.set(id, bytes);
      return Response.json({ id, sha256, size: bytes.length });
    },
    async download(id) {
      return new Response(uploads.get(id));
    },
  };
  const hardware = w.attachGather(link);
  const el = (sel) => root.querySelector(sel);
  const until = async (fn) => {
    for (let i = 0; i < 500; i++) {
      if (fn()) return;
      await delay(5);
    }
    assert.fail('Timeout: ' + el('#notice').textContent);
  };
  const connect = async () => {
    el('[aria-label="Connect Serial"]').click();
    await until(() => el('[aria-label="Release Serial"]'));
  };
  const ask = (commands, extra = {}) => {
    const p = {
      id: crypto.randomUUID(),
      requestedBy: 'agent',
      frame: 'test-frame',
      status: 'pending',
      kind: 'command',
      impact: 'read-only',
      title: 'Check',
      explanation: 'Check device',
      transport: 'serial',
      waitPrompt: '=>',
      paceMs: 0,
      timeoutMs: 1000,
      commands,
      ...extra,
    };
    hardware.receive(p);
    return p;
  };
  const result = async (p) => {
    const done = () => decisions.find((x) => x.id === p.id && ['completed', 'error'].includes(x.decision));
    await until(done);
    await delay(5);
    return done();
  };
  return {
    w,
    fault,
    el,
    send,
    connect,
    ask,
    result,
    commands,
    downloads,
    uploads,
    storage,
    messages,
    until,
    hardware,
    unplug() {
      ports = [];
      serial.dispatchEvent(Object.assign(new w.Event('disconnect'), { device: port }));
    },
  };
}

test('private UART backup retries one bad chunk, confirms local copies and verifies a write in different RAM', async (t) => {
  const b = await virtualConsole(t);
  await b.connect();
  b.el('#shareTerm').click();
  b.send('Hit any key to stop autoboot\r\n');
  await b.until(() => b.messages.some((m) => m.body.board === 'autoboot'));
  b.send('=>\r\n[    1.234] Linux started\r\n');
  await b.until(() => b.messages.some((m) => m.body.board === 'linux'));
  const ids = [crypto.randomUUID(), crypto.randomUUID()];
  const read = b.ask(['read-blob mmc 2.1 16 4', 'read-blob mmc 2.1 24 1 42000000'], {
    id: ids[0],
    readIds: ids,
    binaryRead: true,
  });
  assert.match(b.el('#queue').textContent, /running Linux.*time out/);
  assert.match(b.el('#queue').textContent, /about .* min/);
  b.el('#queue .primary').click();
  const done = await b.result(read);
  assert.equal(done.decision, 'completed', done.error);
  assert.deepEqual([...b.uploads.keys()], ids);
  assert.equal(b.commands.filter((c) => c === 'mmc read 42000000 10 2').length, 3);
  assert.equal(b.commands.filter((c) => c === 'mmc read 42000400 12 2').length, 2);
  assert.equal(b.downloads.length, 2);
  assert.match(b.downloads[0], /test-frame.*mmc-2.1-16-4.*\d{4}-\d\d-\d\d/);
  assert.ok(b.messages.some((m) => m.action === 'progress' && m.body.index === 1));
  assert.doesNotMatch(JSON.stringify(b.messages) + b.el('#term').textContent, /PRIVATE-DUMP|71 71 71|md\.b/);
  const bytes = Buffer.alloc(512, 0x34);
  const sha = Buffer.from(await crypto.subtle.digest('SHA-256', bytes)).toString('hex');
  const staged = crypto.randomUUID();
  b.uploads.set(staged, bytes);
  const p = b.ask(['flash-blob mmc 2.1 16 ' + staged + ' ' + sha], {
    impact: 'write',
    sizes: [512],
    backups: [{ id: read.id, target: 'mmc 2.1 16 4', size: 2048, sha256: done.results[0].blob.sha256 }],
  });
  assert.ok(b.el('#queue').textContent.includes(b.downloads[0]));
  assert.ok(b.el('#queue').textContent.includes(done.results[0].blob.sha256));
  b.el('#queue .handoff button').click();
  await b.until(() => b.downloads.length === 3);
  assert.equal(b.downloads[0], b.downloads[2]);
  b.el('#queue input[type=checkbox]').click();
  b.el('#queue .primary').click();
  const end = await b.result(p);
  assert.equal(end.decision, 'completed', end.error);
  assert.deepEqual(b.storage.subarray(16 * 512, 17 * 512), bytes);
  assert.ok(b.commands.includes('cmp.b 42000000 42000200 200'));
  assert.doesNotMatch(JSON.stringify(b.messages), /mw\.l|PRIVATE-DUMP/);
  await b.hardware.close();
});

test('UART refuses damaged CRCs and differing independent reads without uploading or sharing raw data', async (t) => {
  for (const field of ['crc', 'mismatch']) {
    const b = await virtualConsole(t);
    await b.connect();
    b.fault.drop = false;
    b.fault[field] = true;
    const p = b.ask(['read-blob mmc 2.1 16 1'], { binaryRead: true });
    b.el('#queue .primary').click();
    assert.equal((await b.result(p)).decision, 'error');
    assert.equal(b.uploads.size, 0);
    assert.doesNotMatch(JSON.stringify(b.messages) + b.el('#term').textContent, /PRIVATE-DUMP|71 71 71/);
    await b.hardware.close();
  }
});

test('owner can cancel or arm a specific read once on a permitted port, with no picker', async (t) => {
  const b = await virtualConsole(t);
  b.unplug();
  b.ask(['version']);
  const button = (text) => [...b.el('#queue').querySelectorAll('button')].find((x) => x.textContent === text);
  button('Run when it connects').click();
  await b.until(() => button('Cancel'));
  button('Cancel').click();
  await delay(30);
  assert.equal(b.commands.length, 0);
  assert.ok(b.messages.some((m) => m.action === 'arm' && !m.body.enabled));
  await b.hardware.close();
  const c = await virtualConsole(t);
  const next = c.ask(['version']);
  [...c.el('#queue').querySelectorAll('button')].find((x) => x.textContent === 'Run when it connects').click();
  assert.equal((await c.result(next)).decision, 'completed');
  assert.equal(c.commands.length, 1);
  assert.ok(c.messages.some((m) => m.body.armed === true));
  await c.hardware.close();
});

test('save-blob writes to the selected file only after comparison and sends no file bytes', async (t) => {
  const b = await virtualConsole(t);
  await b.connect();
  const parts = [];
  let closed = false;
  b.w.showSaveFilePicker = async () => ({
    async createWritable() {
      return {
        write: async (data) => parts.push(data),
        close: async () => {
          closed = true;
        },
        abort: async () => {},
      };
    },
  });
  const p = b.ask(['save-blob mmc 2.1 16 1'], { localSave: true });
  b.el('#queue .primary').click();
  const done = await b.result(p);
  assert.equal(done.decision, 'completed', done.error);
  assert.ok(closed);
  assert.equal(parts.length, 1);
  assert.equal(done.results[0].saved.size, 512);
  assert.equal(b.uploads.size, 0);
  assert.doesNotMatch(JSON.stringify(b.messages), /PRIVATE-DUMP|71 71 71/);
  await b.hardware.close();
});

test('UART detects changed storage, a dropped command digit and a damaged read-back without replaying a write', async (t) => {
  for (const fault of ['swapped', 'shortEcho', 'noisyEcho', 'corrupt', 'disconnect']) {
    const b = await virtualConsole(t);
    await b.connect();
    b.fault.drop = false;
    const backup = b.ask(['read-blob mmc 2.1 16 1'], { binaryRead: true });
    b.el('#queue .primary').click();
    assert.equal((await b.result(backup)).decision, 'completed');
    if (fault === 'swapped') b.storage[16 * 512] ^= 1;
    else b.fault[fault] = true;
    const p = b.ask(['mmc dev 2 1; mmc write 42000000 10 1'], {
      impact: 'write',
      timeoutMs: 100,
      backups: [{ id: backup.id, target: 'mmc 2.1 16 1', size: 512 }],
    });
    b.el('#queue input[type=checkbox]').click();
    const started = Date.now();
    b.el('#queue .primary').click();
    if (fault === 'disconnect') b.unplug();
    const result = await b.result(p);
    assert.ok(Date.now() - started < 10000, fault);
    assert.equal(result.decision, 'error', fault);
    assert.equal(b.commands.filter((c) => c.startsWith('mmc write')).length, fault === 'corrupt' ? 1 : 0, fault);
    assert.doesNotMatch(JSON.stringify(b.messages), /PRIVATE-DUMP|71 71 71/);
    await b.hardware.close();
  }
});

test('UART resumes after a Web Serial overrun and only erases complete, backed-up groups', async (t) => {
  for (const count of [1, 2]) {
    const b = await virtualConsole(t);
    await b.connect();
    b.fault.drop = false;
    b.fault.overrun = true;
    const backup = b.ask(['read-blob mmc 2.1 16 2'], { binaryRead: true });
    b.el('#queue .primary').click();
    assert.equal((await b.result(backup)).decision, 'completed');
    assert.equal(b.commands.filter((c) => c.startsWith('md.b ')).length, 3);
    const p = b.ask(['mmc dev 2 1 && mmc erase 10 ' + count], {
      impact: 'write',
      backups: [{ id: backup.id, target: 'mmc 2.1 16 2', size: 1024 }],
    });
    b.el('#queue input[type=checkbox]').click();
    b.el('#queue .primary').click();
    const done = await b.result(p);
    assert.equal(done.decision, count === 1 ? 'error' : 'completed', done.error);
    assert.equal(b.commands.filter((c) => c.startsWith('mmc erase')).length, count === 1 ? 0 : 1);
    assert.equal(b.storage[16 * 512], count === 1 ? 0x71 : 255);
    assert.equal(b.storage[18 * 512], 0x71);
    await b.hardware.close();
  }
});
