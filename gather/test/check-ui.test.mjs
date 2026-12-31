import { publishFrame } from '../frame-push.mjs';
import { test } from 'node:test';
import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';
import assert from 'node:assert/strict';

function page(t, fragment, usb) {
  const read = (file) => readFileSync(new URL('../worker/public/' + file, import.meta.url), 'utf8');
  const doc = read('check.html');
  assert.ok(doc.includes("connect-src 'none'"));
  const { window } = new JSDOM(doc, {
    url: 'https://gather.glassworks.dev/check#' + fragment,
    runScripts: 'outside-only',
  });
  t.after(() => window.close());
  const el = (id) => window.document.getElementById(id);
  const network = () => assert.fail('Unexpected network access');
  Object.assign(window, {
    ReadableStream,
    WritableStream,
    TransformStream,
    TextEncoder,
    TextDecoder,
    fetch: network,
    WebSocket: network,
    XMLHttpRequest: network,
  });
  window.HTMLElement.prototype.scrollIntoView = () => {};
  if (usb) Object.defineProperty(window.navigator, 'usb', { value: usb });
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own built bundle in a test DOM
  window.eval(read('checks/client.js'));
  return { el, window };
}

for (const [fragment, input, expected] of [
  ['sonoff-layout-v1', '7981056\n6961119', 'Original size — Different'],
  ['shelly-startup-v1', '0\npackage:com.android.provision', 'Provision package — Found'],
  ['android-startup-v1', '27\n1', 'Android API — 27'],
  ['unreviewed', '1\n1', null],
]) {
  test('manual check · ' + fragment, (t) => {
    const { el } = page(t, fragment);
    if (!expected) {
      assert.ok(el('checkPage').hidden);
      assert.match(el('unavailable').textContent, /unavailable/);
      return;
    }
    assert.equal(el('checkPage').hidden, false);
    el('values').value = input + '\nprivate-detail';
    el('compare').click();
    assert.equal(el('results').hidden, false);
    assert.ok(el('reply').value.includes(expected));
    assert.ok(!el('reply').value.includes('private-detail'));
    el('clear').click();
    assert.equal(el('reply').value, '');
    assert.equal(el('values').value, '');
  });
}

test('public /check works without a room, WebUSB or an account and copies only after review', async (t) => {
  const { el, window } = page(t, '');
  assert.equal(el('checkPage').hidden, false);
  assert.equal(el('pick-usb').disabled, true);
  assert.equal(el('skip').hidden, false);
  assert.equal(el('manual').hidden, true);
  assert.equal(el('next').disabled, true);
  let copied;
  window.navigator.clipboard = {
    writeText: async (s) => {
      copied = s;
    },
  };
  el('model').value = 'Example Display 10';
  el('model').dispatchEvent(new window.Event('input'));
  el('next').click();
  for (const [id, value] of [
    ['port', 'USB-C'],
    ['computer', 'macOS'],
    ['usage', 'Part of a working appliance'],
  ]) {
    window.document.querySelector('input[name="' + id + '"][value="' + value + '"]').click();
    el('next').click();
  }
  assert.match(el('status').textContent, /without connecting/);
  el('skip').click();
  assert.equal(copied, undefined);
  const draft = el('reply').value;
  for (const detail of ['Example Display 10', 'macOS', 'working appliance', 'USB-C', 'WebUSB unavailable'])
    assert.ok(draft.includes(detail));
  el('reply').value = draft.replace('macOS', 'Linux');
  await el('copy').onclick();
  assert.equal(copied, el('reply').value);
  el('clear').click();
  for (const id of ['model', 'computer', 'port', 'usage', 'reply']) assert.equal(el(id).value, '');
});

test('a known frame uses the bundled geometry without requesting it by name', (t) => {
  const { el } = page(t, 'new-device-v1/port/SONOFF%20NSPanel%20Pro%20(Gen%202)');
  assert.equal(el('illustration').querySelector('.dev').style.aspectRatio, '1');
  assert.ok(!el('illustration').querySelector('img').src.includes('sonoff'));
});

test('the versioned link reads only selected USB descriptors by default, even with ADB present', async (t) => {
  let picks = 0;
  const alternate = { interfaceClass: 255, interfaceSubclass: 66, interfaceProtocol: 1 };
  const { el } = page(t, 'new-device-v1', {
    requestDevice: async ({ filters }) => {
      picks++;
      assert.equal(filters.length, 0);
      return {
        vendorId: 0x1234,
        productId: 0x12,
        productName: 'private-detail',
        configurations: [{ interfaces: [{ alternates: [alternate] }] }],
      };
    },
  });
  assert.equal(picks, 0);
  assert.equal(el('includeAndroid').checked, false);
  assert.match(el('commands').textContent, /adb shell wm size/);
  await el('pick-usb').onclick();
  assert.equal(picks, 1);
  el('appeared').value = 'Yes';
  el('skip').click();
  assert.match(el('reply').value, /USB entry appeared on connection — Yes/);
  assert.match(el('reply').value, /1234:0012/);
  assert.match(el('reply').value, /Interface visible, skipped/);
  assert.doesNotMatch(el('reply').value, /private-detail/);
  el('clear').click();
  el('includeAndroid').checked = true;
  alternate.interfaceProtocol = 2;
  await el('pick-usb').onclick();
  el('appeared').value = 'No';
  el('skip').click();
  assert.match(el('reply').value, /Selection unrelated/);
  assert.doesNotMatch(el('reply').value, /1234:0012/);
  el('backToChecks').click();
  el('appeared').value = 'Yes';
  el('skip').click();
  assert.match(el('reply').value, /No interface visible/);
  el('clear').click();
  assert.equal(el('includeAndroid').checked, false);
});

test('closing the chooser does not claim that the device lacks USB', async (t) => {
  const { el } = page(t, '', {
    requestDevice: async () => {
      throw new DOMException('private-detail', 'NotFoundError');
    },
  });
  await el('pick-usb').onclick();
  assert.equal(el('results').hidden, true);
  assert.ok(el('chooser'));
  assert.equal(el('chooser').value, '');
  el('chooser').value = 'My device didn’t appear';
  el('charging').value = 'Yes';
  el('cable').value = 'Yes';
  assert.doesNotMatch(el('status').textContent, /private-detail/);
  assert.equal(el('pick-usb').disabled, false);
  el('skip').click();
  assert.equal(el('results').hidden, false);
  assert.match(el('reply').value, /Chooser closed without a selection/);
  assert.match(el('reply').value, /USB list — My device didn’t appear/);
  assert.match(el('reply').value, /Known data cable — Yes/);
  assert.match(el('reply').value, /Charging — Yes/);
  assert.doesNotMatch(el('reply').value, /power.only/i);
  el('clear').click();
  el('skip').click();
  assert.match(el('reply').value, /USB — Not attempted/);
  assert.doesNotMatch(el('reply').value, /Charging/);
});

test('the real MCP generates an offline plan that opens in the built client without pairing', async (t) => {
  const { spawn } = await import('node:child_process');
  const { createInterface } = await import('node:readline');
  const { once } = await import('node:events');
  const { fileURLToPath } = await import('node:url');
  const child = spawn(process.execPath, [fileURLToPath(new URL('../agent.mjs', import.meta.url)), '--local'], {
    env: { ...process.env, GATHER_PORT: '19999', T3CODE_THREAD_ID: '' },
  });
  t.after(() => child.kill());
  const lines = createInterface({ input: child.stdout });
  async function rpc(method, args, name = 'gather_script') {
    const reply = once(lines, 'line', { signal: AbortSignal.timeout(5000) });
    child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id: 1, method, params: { name, arguments: args } }) + '\n');
    const [line] = await reply;
    return JSON.parse(line).result;
  }
  const tools = (await rpc('tools/list')).tools;
  const tool = tools.find((item) => item.name === 'gather_script');
  assert.deepEqual(tool.inputSchema.required, []);
  const defaults = JSON.parse((await rpc('tools/call', {})).content[0].text);
  assert.deepEqual(defaults.optionalRestarts, []);
  assert.ok(defaults.optionalAdb.length);
  const plan = JSON.parse(
    (
      await rpc('tools/call', {
        device: 'LinknLink iSG Display',
        steps: ['model', 'port', 'zigbee', 'adb-platform', 'fel'],
      })
    ).content[0].text,
  );
  assert.ok(plan.url.startsWith('http://127.0.0.1:19999/check#'));
  assert.ok(plan.message.includes(plan.url));
  const { el } = page(t, new URL(plan.url).hash.slice(1));
  assert.equal(el('title').textContent, 'Is this the one you have?');
  assert.match(el('questions').textContent, /LinknLink iSG Display/);
  assert.ok(el('zigbee'));
  assert.ok(el('pick-fel'));
  assert.equal(el('pick-fastboot'), null);
  assert.equal(el('computer'), null);
  assert.equal(el('commands').textContent, plan.optionalAdb.map((c) => 'adb shell ' + c).join('\n'));
  assert.doesNotMatch(el('commands').textContent, /wm size/);
  const pass = JSON.parse((await rpc('tools/call', { profile: 'backup' })).content[0].text);
  assert.deepEqual(pass.frameScript.steps, pass.script.steps);
  assert.deepEqual(pass.cli, ['node', 'gather/cli.mjs', 'plan', pass.url]);
  const evidence = {
    version: 'gather-evidence-v1',
    script: pass.script,
    source: 'CLI',
    date: '2026-12-29',
    rows: [
      ['Stock file comparison', 'Differ'],
      ['Recovery outcome', 'Not tested'],
      ['Note', 'not for the agent'],
    ],
  };
  const review = await rpc('tools/call', { report: JSON.stringify(evidence) }, 'gather_evidence');
  const result = JSON.parse(review.content[0].text);
  assert.deepEqual(result.attention, ['Stock file comparison']);
  assert.deepEqual(result.missing, ['Recovery outcome']);
  assert.doesNotMatch(review.content[0].text, /not for the agent/);
  assert.equal((await rpc('tools/call', { report: 'bad data' }, 'gather_evidence')).isError, true);
  for (const bad of [
    { steps: ['adb-version', 'adb-version'] },
    { commands: ['anything'] },
    { modeSwitch: 'fel' },
    { steps: ['__proto__'] },
  ])
    assert.equal((await rpc('tools/call', bad)).isError, true);
});

test('JSON downloads keep the reviewed rows only, and free edits disable structured export', (t) => {
  const { el, window } = page(t, 'new-device-v1/model,computer');
  let blob;
  const files = [];
  window.Blob = class {
    constructor([data]) {
      blob = data;
    }
  };
  window.URL.createObjectURL = () => 'blob:test';
  window.HTMLAnchorElement.prototype.click = function () {
    files.push([this.download, blob]);
  };
  el('model').value = 'Owner supplied name';
  el('model').dispatchEvent(new window.Event('input'));
  el('next').click();
  window.document.querySelector('input[value="Linux"]').click();
  el('next').click();
  el('summary').querySelector('button').click();
  el('saveEvidence').click();
  assert.equal(files[0][0], 'gather-evidence.json');
  assert.deepEqual(JSON.parse(files[0][1]).rows, [['Computer', 'Linux']]);
  assert.doesNotMatch(files[0][1], /Owner supplied/);
  el('saveScript').click();
  assert.deepEqual(JSON.parse(files[1][1]), { version: 'new-device-v1', steps: ['model', 'computer'] });
  el('textTab').click();
  el('reply').value = 'Edited';
  el('reply').dispatchEvent(new window.Event('input'));
  assert.equal(el('saveEvidence').disabled, true);
  el('saveEvidence').click();
  el('download').click();
  assert.deepEqual(files[2], ['new-device-v1.md', 'Edited']);
  el('clear').click();
  assert.equal(el('saveEvidence').onclick, null);
});

test('modified links cannot inject commands, prompts or extra modes', (t) => {
  for (const fragment of [
    'new-device-v1/usb,extra',
    'new-device-v1/usb~fel',
    'new-device-v1/usb~fastboot~rockusb',
    'new-device-v1/usb/%0ABad',
    'new-device-v1/usb/%FF',
    'new-device-v1/usb/Name/extra',
  ]) {
    assert.equal(page(t, fragment).el('checkPage').hidden, true);
  }
});

test('only an explicitly approved restart can interrupt Fastboot, then the owner must reselect USB', async (t) => {
  const sent = [];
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
  const device = {
    configurations: [configuration],
    configuration,
    async claimInterface() {},
    async open() {},
    async close() {},
    async transferOut(_, buf) {
      sent.push(new TextDecoder().decode(buf));
      return { status: 'ok', bytesWritten: buf.length };
    },
    async transferIn() {
      return { status: 'ok', data: new DataView(new TextEncoder().encode('OKAY0.4').buffer) };
    },
  };
  const usb = { getDevices: async () => [device], requestDevice: async () => device };
  const basic = page(t, 'new-device-v1/fastboot', usb);
  await basic.el('pick-fastboot').onclick();
  assert.equal(basic.el('restart'), null);
  const { el } = page(t, 'new-device-v1/fastboot~fastboot', usb);
  await el('pick-fastboot').onclick();
  assert.deepEqual(sent, ['getvar:version', 'getvar:slot-count', 'getvar:version', 'getvar:slot-count']);
  el('usage').value = 'Part of a working appliance';
  el('approveRestart').click();
  assert.equal(el('restart').disabled, true);
  el('usage').value = 'Standalone screen';
  el('usage').onchange();
  assert.equal(el('restart').disabled, true);
  el('approveRestart').click();
  assert.equal(el('restart').disabled, false);
  el('skip').click();
  assert.match(el('reply').value, /Fastboot protocol/);
  el('backToChecks').click();
  assert.equal(el('deviceSetup').hidden, false);
  assert.equal(el('restart').disabled, true);
  el('approveRestart').click();
  await el('restart').onclick();
  assert.equal(sent.at(-1), 'reboot');
  assert.equal(el('restart'), null);
  assert.equal(el('pick-fastboot').disabled, true);
  assert.equal(el('pick-usb').disabled, false);
  assert.match(el('status').textContent, /unconfirmed/);
  el('skip').click();
  assert.match(el('reply').value, /Restart requested/);
});

test('a Kiln beta must be a successful build of this frame and current PR head', async (t) => {
  const { kilnBeta } = await import('../beta.mjs');
  const creator = { login: 'github-actions[bot]' };
  const sha = 'a'.repeat(40);
  const target = { pr: 42, frame: 'example-panel' };
  const pull = {
    state: 'open',
    author_association: 'MEMBER',
    user: { login: 'maintainer' },
    base: { ref: 'main' },
    head: { sha, repo: { full_name: 'GlassworksHQ/glassworks' } },
  };
  let roleName = 'maintain';
  const deployment = { task: 'kiln-beta', environment: 'kiln-beta-42-example-panel', creator, id: 1, sha };
  const status = { creator, state: 'success', environment_url: 'https://kiln.glassworks.dev/beta/42/example-panel' };
  const requests = [];
  t.mock.method(globalThis, 'fetch', async (request) => {
    const url = String(request);
    assert.equal(new URL(url).origin, 'https://api.github.com');
    requests.push(url);
    if (url.includes('/collaborators/')) return Response.json({ role_name: roleName });
    return Response.json(url.includes('/pulls/') ? pull : url.includes('/statuses') ? [status] : [deployment]);
  });
  assert.equal((await kilnBeta(target)).url, status.environment_url);
  assert.match(requests[1], /sha=a{40}&environment=kiln-beta-42-example-panel/);
  // Non-maintainer PR author is refused both without and with a token
  pull.author_association = 'CONTRIBUTOR';
  const nonMaint = await kilnBeta(target);
  assert.equal(nonMaint.ready, false);
  assert.equal('workflow' in nonMaint, false);
  pull.author_association = 'MEMBER';
  roleName = 'write';
  assert.equal((await kilnBeta(target, 'tok')).ready, false);
  roleName = 'maintain';
  assert.equal((await kilnBeta(target, 'tok')).url, status.environment_url);
  // Wrong PR number on kiln.glassworks.dev is refused
  status.environment_url = 'https://kiln.glassworks.dev/beta/99/example-panel';
  assert.equal((await kilnBeta(target)).ready, false);
  // Legacy *.vercel.app preview still works during transition
  status.environment_url = 'https://example-beta.vercel.app/example-panel';
  assert.equal((await kilnBeta(target)).url, status.environment_url);
  status.environment_url = 'https://other.invalid/example-panel';
  assert.equal((await kilnBeta(target)).ready, false);
  status.environment_url = 'https://kiln.glassworks.dev/beta/42/other-panel';
  assert.equal((await kilnBeta(target)).ready, false);
  status.environment_url = 'https://kiln.glassworks.dev/beta/42/example-panel';
  deployment.payload = { route: '/android' };
  status.environment_url = 'https://kiln.glassworks.dev/beta/42/android';
  assert.equal((await kilnBeta(target)).url, status.environment_url);
  deployment.payload = { route: '//example.test' };
  assert.equal((await kilnBeta(target)).ready, false);
  deployment.payload = { route: '/android' };
  status.state = 'inactive';
  assert.equal((await kilnBeta(target)).ready, false);
  status.state = 'success';
  pull.head.sha = 'b'.repeat(40);
  assert.equal((await kilnBeta(target)).ready, false);
  pull.state = 'closed';
  assert.equal((await kilnBeta(target)).ready, false);
});

test('MCP frame review links carry only the proposed public design and owner links stay separate', async () => {
  const origin = 'https://gather.glassworks.dev';
  const data = {
    id: 'example-panel',
    name: 'Example Display',
    scripts: [{ title: 'Day 0', steps: ['model', 'port'] }],
  };
  const result = await publishFrame(origin, data, '');
  assert.equal(result.published, false);
  assert.deepEqual(JSON.parse(decodeURIComponent(new URL(result.reviewUrl).hash.slice(1))), data);
  assert.ok(result.links[0].startsWith(origin + '/check#'));
  await assert.rejects(publishFrame(origin, { ...data, extra: 'forbidden' }, ''));
});

test('only the hosted publisher receives authorization, never loopback or another origin', async (t) => {
  const calls = [];
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    calls.push([url.href, !!options.headers.Authorization, options.redirect]);
    return Response.json({ id: 'example' });
  });
  const data = { id: 'example', name: 'Example' };
  for (const bad of [
    'https://example.test',
    'https://gather.glassworks.dev.example.test',
    'http://127.0.0.1:8792@example.test',
  ]) {
    await assert.rejects(publishFrame(bad, data, 'test'), /origin/);
  }
  await publishFrame('http://127.0.0.1:8792', data, 'test');
  await publishFrame('https://gather.glassworks.dev', data, 'test');
  assert.deepEqual(calls, [
    ['http://127.0.0.1:8792/workspace/frame', false, 'error'],
    ['https://gather.glassworks.dev/workspace/frame', true, 'error'],
  ]);
});

test('owner can leave answers out, review the exact sanitized note and return without triggering USB', (t) => {
  const { el, window } = page(t, 'new-device-v1/model,port,usb/Example%20Panel', {
    requestDevice: () => assert.fail('automatic USB'),
  });
  assert.equal(el('next').disabled, true);
  assert.equal(el('paths').hidden, true);
  el('questions').querySelector('input[type=radio]').click();
  el('next').click();
  assert.equal(el('next').disabled, true);
  el('prev').click();
  assert.equal(el('next').disabled, false);
  el('next').click();
  el('skipQuestion').click();
  assert.equal(el('paths').hidden, false);
  el('skip').click();
  assert.match(el('reply').value, /Model — Example Panel/);
  el('summary').querySelector('button').click();
  el('note').value = 'Ask owner@example.test';
  el('note').dispatchEvent(new window.Event('input'));
  el('textTab').click();
  assert.equal(el('reply').hidden, false);
  assert.doesNotMatch(el('reply').value, /Model —|owner@example.test/);
  assert.match(el('reply').value, /Note — Ask \[email removed\]/);
  window.confirm = () => true;
  el('backToChecks').click();
  el('backQuestions').click();
  assert.equal(el('paths').hidden, true);
  assert.equal(el('restartBox').hidden, true);
});
