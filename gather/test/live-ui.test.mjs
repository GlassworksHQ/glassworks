// Opt in with a local Wrangler instance. The DOM and app code are always read
// from this checkout. Only session protocol traffic goes to the local Worker.
import assert from 'node:assert/strict';
import { app, read } from './page.mjs';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { JSDOM } from 'jsdom';
import { setTimeout as delay } from 'node:timers/promises';

const origin = 'http://127.0.0.1:' + (process.env.GATHER_PORT || 8792);
async function wait(check) {
  const deadline = Date.now() + 3500;
  while (!check()) {
    if (Date.now() > deadline) throw Error('Timed out waiting for ' + check);
    await delay(20);
  }
}
function tab(t, url = origin) {
  const { window } = new JSDOM(read('index.html'), { url, runScripts: 'outside-only' });
  t.after(() => window.close());
  window.AbortController = AbortController;
  Object.defineProperty(window.crypto, 'subtle', { value: crypto.subtle });
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- a test client pointed at the local Worker
  window.fetch = (path, opts) => fetch(new URL(path, origin), { ...opts, headers: { ...opts?.headers, origin } });
  Object.assign(window, {
    Response,
    Blob,
    TextEncoder,
    TextDecoder,
    ReadableStream,
    WritableStream,
    TransformStream,
    AbortSignal,
  });
  window.loadBench = () => {
    // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own built bundle in a test DOM
    window.eval(
      read('bench/device.js').replace(/export\s*\{\s*(\w+) as attachGather\s*\};?/, 'window.attachGather=$1;'),
    );
    return { attachGather: window.attachGather };
  };
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  window.eval(app().replace('import("/bench/device.js")', 'window.loadBench()'));
  const el = (id) => window.document.getElementById(id);
  const saved = [];
  window.URL.createObjectURL = () => 'blob:test';
  window.URL.revokeObjectURL = () => {};
  window.HTMLAnchorElement.prototype.click = function () {
    saved.push(this.download);
  };
  return {
    el,
    saved,
    // `direct` is a switch in the message box of the chat.
    select: (name) => {
      el('channels')
        .querySelector('[data-tab="' + (name === 'direct' ? 'all' : name) + '"]')
        .click();
      if (['all', 'direct'].includes(name)) el(name === 'all' ? 'sayAll' : 'sayPrivately').click();
    },
    chat: (text) => {
      el('message').value = text;
      el('chat').requestSubmit();
    },
  };
}

test(
  'live owner and maintainer keep private drafts separate and exchange a requested artifact',
  { skip: process.env.GATHER_LIVE_TEST !== '1', timeout: 20000 },
  async (t) => {
    const m = tab(t);
    await wait(() => m.el('frames').querySelector('.frame'));
    m.el('create').click();
    await wait(() => m.el('openOwner').href);
    const o = tab(t, m.el('openOwner').href);
    await wait(() => !o.el('invitation').hidden);
    o.el('join').click();
    await wait(() => !m.el('connected').hidden);
    m.select('notes');
    m.chat('Internal only');
    await wait(() => m.el('feed').textContent.includes('Internal only'));
    assert.equal(o.el('feed').textContent.includes('Internal only'), false);
    m.select('direct');
    o.select('direct');
    o.chat('Private discussion');
    await wait(() => m.el('feed').textContent.includes('Private discussion'));
    const secret = [...m.el('feed').querySelectorAll('.msg.private')];
    assert.deepEqual(secret.map((li) => li.querySelector('.mark').textContent), ['Private']);
    m.select('all');
    o.el('message').value = 'Keep this private';
    const ask = (kind) => {
      m.el('ask').click();
      m.el('kind').value = kind;
      m.el('reason').value = 'Check the sample';
      m.el('composeRequest').requestSubmit();
    };
    ask('physical');
    await wait(() => o.el('review').querySelector('input'));
    o.select('all');
    assert.equal(o.el('message').value, '');
    o.el('review').querySelector('input').value = 'Home screen';
    o.el('review').querySelector('button').click();
    await wait(() => m.el('feed').textContent.includes('Home screen'));
    o.select('direct');
    assert.equal(o.el('message').value, 'Keep this private');
    o.select('all');
    ask('boot');
    await wait(() => o.el('review').querySelector('input[type=file]'));
    const picker = o.el('review').querySelector('input[type=file]');
    Object.defineProperty(picker, 'files', { value: [new File(['ANDROID!synthetic'], 'boot.img')] });
    await picker.onchange();
    assert.equal(o.el('review').querySelector('button').disabled, false);
    assert.equal(o.el('review').querySelector('input[type=checkbox]').checked, false);
    o.el('review').querySelector('button').click();
    await wait(() => m.el('fileCount').textContent === '1');
    const attachment = () => m.el('feed').querySelector('.attachment button');
    await wait(attachment);
    attachment().click();
    await wait(() => m.saved.length || m.el('feedback').textContent);
    assert.deepEqual(m.saved, ['boot.img']);
    m.select('files');
    assert.match(m.el('feed').textContent, /Session use only/);
    m.el('feed').querySelector('button').click();
    await wait(() => o.el('review').textContent.includes('Allow private archiving'));
    await wait(() => m.el('requestCount').textContent === '1');
    o.el('review').querySelector('button').click();
    await wait(() => !m.el('requestCount').textContent);
    m.select('files');
    assert.match(m.el('feed').textContent, /Private archiving permitted/);
    const remove = m.el('feed').querySelector('.quiet');
    remove.click();
    remove.click();
    await wait(() => !o.el('fileCount').textContent);
    m.el('end').click();
    m.el('sheetActions').querySelector('.danger').click();
    await wait(() => o.el('room').hidden);
  },
);

import { createHash } from 'node:crypto';
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';

test(
  'a real MCP process pairs after both humans agree and can only participate in Everyone',
  { skip: process.env.GATHER_LIVE_TEST !== '1', timeout: 20000 },
  async (t) => {
    const bridge = spawn(process.execPath, [fileURLToPath(new URL('../agent.mjs', import.meta.url)), '--local'], {
      stdio: ['pipe', 'pipe', 'inherit'],
    });
    t.after(() => bridge.kill());
    let next = 0;
    const packets = new Map();
    createInterface({ input: bridge.stdout }).on('line', (line) => {
      const { id, result } = JSON.parse(line);
      packets.set(id, result);
    });
    async function call(name, args = {}) {
      const id = ++next;
      bridge.stdin.write(
        JSON.stringify({
          jsonrpc: '2.0',
          id,
          method: 'tools/call',
          params: { name: 'gather_' + name, arguments: args },
        }) + '\n',
      );
      await wait(() => packets.has(id));
      const result = packets.get(id);
      return result.isError ? 'denied' : JSON.parse(result.content[0].text);
    }
    const m = tab(t);
    await wait(() => m.el('frames').querySelector('.frame'));
    m.el('create').click();
    await wait(() => m.el('openOwner').href);
    const o = tab(t, m.el('openOwner').href);
    await wait(() => !o.el('invitation').hidden);
    o.el('join').click();
    await wait(() => !m.el('connected').hidden);
    m.select('notes');
    m.chat('Private notes');
    o.select('direct');
    o.chat('Private text');
    m.select('all');
    o.select('all');
    o.chat('Ready for help');
    await wait(() => m.el('feed').textContent.includes('Ready for help'));
    const panel = (user) => user.el('agentPanel');
    panel(m).querySelector('button').click();
    await wait(() => panel(m).querySelector('code'));
    const pair = await call('connect', { room: panel(m).querySelector('code').textContent });
    assert.equal(pair.stage, 'review');
    assert.equal(pair.events, undefined);
    assert.equal(panel(m).querySelector('code').textContent, pair.code);
    panel(m).querySelector('button').click();
    await wait(() => panel(o).querySelector('button'));
    assert.equal(await call('say', { text: 'Should be denied' }), 'denied');
    panel(o).querySelector('button').click();
    const shared = await call('wait', { after: 0 });
    assert.equal(shared.stage, 'connected');
    assert.ok(JSON.stringify(shared).includes('Ready for help'));
    assert.ok(!JSON.stringify(shared).includes('Private'));
    assert.ok((await call('thinking', { active: true })).accepted);
    await wait(() => !o.el('thinking').hidden);
    assert.ok((await call('say', { text: 'What does the panel show?' })).accepted);
    await wait(() => o.el('feed').textContent.includes('What does the panel show?'));
    assert.ok(o.el('thinking').hidden);
    o.select('device');
    o.el('attach').click();
    await wait(() => o.el('deviceMount').shadowRoot?.querySelector('.device'));
    o.select('all');
    const path = fileURLToPath(new URL('../README.md', import.meta.url));
    const sha256 = createHash('sha256').update(readFileSync(path)).digest('hex');
    assert.equal(await call('stage', { path, sha256: '0'.repeat(64) }), 'denied');
    const staged = await call('stage', { path, sha256 });
    assert.equal(staged.sha256, sha256);
    m.select('device');
    await wait(() => m.el('staged').querySelector('button'));
    assert.equal(m.el('staging').hidden, false);
    assert.equal(m.el('impact').disabled, false);
    m.el('transport').value = 'fastboot';
    m.el('staged').querySelector('button').click();
    assert.equal(m.el('commands').value, 'stage-blob ' + staged.id);
    assert.equal(m.el('impact').value, 'ram-only');
    m.select('all');
    const probe = {
      title: 'Inspect startup',
      explanation: 'Check the startup flag.',
      impact: 'read-only',
      transport: 'adb',
      commands: ['getprop sys.boot_completed'],
    };
    assert.equal(await call('command', { ...probe, impact: 'write' }), 'denied');
    assert.equal(
      await call('command', {
        ...probe,
        impact: 'write',
        transport: 'fastboot',
        commands: ['flash-blob boot ' + staged.id],
      }),
      'denied',
    );
    assert.ok(
      (
        await call('command', {
          ...probe,
          impact: 'ram-only',
          transport: 'serial',
          commands: ['Ctrl+C', 'printenv'],
          paceMs: 8,
          waitPrompt: '=>',
          timeoutMs: 12000,
        })
      ).accepted,
    );
    const queue = o.el('deviceMount').shadowRoot.querySelector('#queue');
    await wait(() => queue.textContent.includes('Ctrl+C'));
    assert.match(queue.textContent, /8 ms per byte/);
    Array.from(queue.querySelectorAll('button'))
      .find((b) => b.textContent === 'Decline')
      .click();
    await wait(() => !queue.textContent.includes('Ctrl+C'));
    assert.ok((await call('command', probe)).accepted);
    await wait(() => o.el('inlineDevice').firstElementChild?.shadowRoot?.querySelector('#queue .primary'));
    const card = o.el('deviceMount').shadowRoot.querySelector('#queue');
    assert.match(card.textContent, /Inspect startup/);
    assert.equal(card.querySelector('.primary').textContent, 'Connect ADB');
    Array.from(card.querySelectorAll('button'))
      .find((b) => b.textContent === 'Decline')
      .click();
    await wait(() => !card.textContent.includes('Inspect startup') && m.el('feed').textContent.includes('Declined'));
    assert.equal((await call('terminal')).text, '');
    o.select('device');
    o.el('release').click();
    await wait(() => !o.el('attach').hidden);
    o.select('all');
    assert.ok((await call('ask', { check: 'physical', reason: 'Confirm the screen' })).accepted);
    await wait(() => o.el('review').textContent.includes('Confirm the screen'));
    panel(o).querySelector('button').click();
    await wait(() => o.el('review').hidden);
    assert.equal(await call('say', { text: 'No more access' }), 'denied');
    m.el('end').click();
    m.el('sheetActions').querySelector('.danger').click();
    await wait(() => o.el('room').hidden);
  },
);

test('the old addresses of the inbox and agent access open the one page', { skip: !process.env.GATHER_LIVE_TEST }, async () => {
  const get = (path) => fetch(origin + path, { redirect: 'manual' });
  const front = await (await get('/')).text();
  for (const path of ['/inbox', '/access', '/inbox?session']) {
    const res = await get(path);
    assert.deepEqual([res.status, await res.text()], [200, front], path);
    assert.match(res.headers.get('Content-Security-Policy'), /frame-ancestors 'none'/, path);
    assert.equal(res.headers.get('Cache-Control'), 'no-store', path);
  }
  for (const [path, to] of [['/inbox.html', '/inbox'], ['/access.html', '/access'], ['/inbox/', '/inbox'], ['/access/', '/access']]) {
    const res = await get(path);
    assert.deepEqual([res.status, new URL(res.headers.get('Location'), origin).pathname], [302, to], path);
  }
});
