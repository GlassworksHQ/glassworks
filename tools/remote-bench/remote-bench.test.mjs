import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { BenchClient, BenchFastbootLink, runKilnRecipe } from './kiln-adapter.mjs';
import { createBenchRelay, detectWriteCommand, validateProposal } from './server.mjs';

const dir = dirname(fileURLToPath(import.meta.url));
const builtHtmlPath = join(dir, 'build', 'client.html');

test('built branded client.html contains Glassworks mark, CSP hash, and valid bundled JS', () => {
  const html = readFileSync(builtHtmlPath, 'utf8');
  assert.match(html, /<svg\b/, 'embedded Glassworks SVG mark');
  assert.doesNotMatch(html, /SCRIPT_HASH/, 'CSP hash substituted');
  assert.doesNotMatch(html, /\/\* BUNDLE \*\//, 'bundle substituted');
  assert.match(html, /Remote hardware bench/);
  const m = html.match(/<script>([\s\S]*?)<\/script>/);
  assert.ok(m, 'built client.html has script block');
  new Function(m[1]);
});

test('validateProposal checks transports, explanations, and enforces impact escalation on writes', () => {
  assert.match(validateProposal({ transport: 'bogus', title: 'x', explanation: 'Reads info safely', impact: 'read-only', commands: ['info'] }) || '', /transport/);
  assert.match(validateProposal({ title: 'x', explanation: 'short', impact: 'read-only', commands: ['printenv'] }) || '', /explanation/);
  assert.match(validateProposal({ title: 'x', explanation: 'Reads environment variables', impact: 'bogus', commands: ['printenv'] }) || '', /impact/);

  for (const transport of ['serial', 'adb', 'fastboot', 'fel', 'rockusb']) {
    assert.equal(
      validateProposal({ transport, title: 'Probe', explanation: 'Read-only hardware probe', impact: 'read-only', commands: ['version'] }),
      null,
    );
  }

  for (const writeCmd of [
    'saveenv',
    'mmc write 0x43000000 0x48000 2',
    'dd if=a of=/dev/mmcblk2',
    'fastboot flash boot boot.img',
    'pm disable-user --user 0 com.mirror.launcher',
    'settings put global adb_enabled 1',
  ]) {
    assert.ok(detectWriteCommand(writeCmd), `expected write detection for: ${writeCmd}`);
    assert.match(
      validateProposal({ title: 'x', explanation: 'Attempts write mislabeled', impact: 'read-only', commands: [writeCmd] }) || '',
      /impact="write"/,
    );
    assert.equal(
      validateProposal({ title: 'x', explanation: 'Explicit write with backup', impact: 'write', commands: [writeCmd] }),
      null,
    );
  }
});

test('end-to-end relay isolates public port, enforces token, and routes multi-transport approve + reject', async () => {
  const relay = createBenchRelay({ publicPort: 0, controlPort: 0, htmlPath: builtHtmlPath });
  const info = await relay.start();
  try {
    const pubBase = `http://127.0.0.1:${info.publicPort}`;

    const homeRes = await fetch(`${pubBase}/`);
    assert.equal(homeRes.status, 200);
    assert.match(await homeRes.text(), /Glassworks/);

    const forgedPropose = await fetch(`${pubBase}/propose`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title: 't', explanation: 'should fail on public port', impact: 'read-only', commands: ['version'] }),
    });
    assert.equal(forgedPropose.status, 404);

    const badTok = await fetch(`${pubBase}/session/wrongtoken/telemetry`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ serialConnected: true }),
    });
    assert.equal(badTok.status, 404);

    // ADB read-only proposal -> owner approval
    const propRes = await fetch(`${info.controlUrl}/propose`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        transport: 'adb',
        title: 'Inspect device properties',
        explanation: 'Reads Android device model and API level over USB ADB without writing anything.',
        impact: 'read-only',
        commands: ['getprop ro.product.device', 'getprop ro.build.version.sdk'],
      }),
    });
    assert.equal(propRes.status, 201);
    const prop = await propRes.json();
    assert.equal(prop.transport, 'adb');

    const waitPromise = fetch(`${info.controlUrl}/proposals/${prop.id}/wait?timeoutMs=5000`).then(r => r.json());
    await fetch(`${pubBase}/session/${info.token}/decision`, { method: 'POST', body: JSON.stringify({ id: prop.id, decision: 'running' }) });
    const decRes = await fetch(`${pubBase}/session/${info.token}/decision`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: prop.id, decision: 'completed', output: 'mirror_v1_1\n29\n', durationMs: 31 }),
    });
    assert.equal(decRes.status, 200);

    const done = await waitPromise;
    assert.equal(done.status, 'completed');
    assert.equal(done.output, 'mirror_v1_1\n29\n');

    // Storage write rejection flow
    const prop2 = await (await fetch(`${info.controlUrl}/propose`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        transport: 'serial',
        title: 'Clear misc BCB',
        explanation: 'Clears boot-recovery flag in misc sector 0.',
        impact: 'write',
        commands: ['mmc write 0x43000000 0x48000 2'],
      }),
    })).json();
    const wait2 = fetch(`${info.controlUrl}/proposals/${prop2.id}/wait?timeoutMs=5000`).then(r => r.json());
    await fetch(`${pubBase}/session/${info.token}/decision`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: prop2.id, decision: 'rejected', reason: 'Want to inspect first' }),
    });
    const res2 = await wait2;
    assert.equal(res2.status, 'rejected');
    assert.equal(res2.reason, 'Want to inspect first');
  } finally {
    await relay.stop();
  }
});

test('kiln-adapter drives a Kiln Recipe through --until patch with verified boot double-read and zero flash writes', async () => {
  const relay = createBenchRelay({ publicPort: 0, controlPort: 0, htmlPath: builtHtmlPath });
  const info = await relay.start();
  const pubBase = `http://127.0.0.1:${info.publicPort}/session/${info.token}`;
  const outDir = mkdtempSync(join(tmpdir(), 'bench-recipe-'));
  const stockBoot = new Uint8Array([0x41, 0x4e, 0x44, 0x52, 0x4f, 0x49, 0x44, 0x21, 1, 2, 3, 4]);
  const stockVbmeta = new Uint8Array([0x41, 0x56, 0x42, 0x30, 9, 8, 7, 6]);
  const parts = { boot: stockBoot, vbmeta: stockVbmeta };
  const seenProposals = [];

  // Simulated hardware owner auto-approving read-only fastboot proposals via SSE-less poll
  let stopOwner = false;
  const ownerLoop = (async () => {
    while (!stopOwner) {
      const { proposals } = await (await fetch(`${pubBase}/pending`)).json();
      for (const p of proposals) {
        seenProposals.push(p);
        assert.equal(p.impact, 'read-only', `unexpected non-read-only proposal under --until patch: ${p.title}`);
        const cmd = p.commands[0];
        let output = '', blob;
        if (cmd.startsWith('getvar partition-size:')) {
          const name = cmd.slice('getvar partition-size:'.length);
          output = `partition-size:${name}: 0x${parts[name].byteLength.toString(16)}\n`;
        } else if (cmd.startsWith('read-blob ')) {
          const name = cmd.slice('read-blob '.length);
          const up = await (await fetch(`${pubBase}/blobs`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/octet-stream' },
            body: parts[name],
          })).json();
          blob = up;
          output = `read-blob ${name} -> blob:${up.id} ${up.size} ${up.sha256}\n`;
        }
        await fetch(`${pubBase}/decision`, { method: 'POST', body: JSON.stringify({ id: p.id, decision: 'running' }) });
        await fetch(`${pubBase}/decision`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ id: p.id, decision: 'completed', output, results: blob ? [{ blob }] : [], durationMs: 5 }),
        });
      }
      await new Promise(r => setTimeout(r, 15));
    }
  })();

  const mockRecipe = {
    async checkLayout(fb) {
      assert.equal(await fb.partitionSize('boot'), stockBoot.byteLength);
      assert.equal(await fb.partitionSize('vbmeta'), stockVbmeta.byteLength);
      return 'mock layout OK';
    },
    backup: {
      parts: ['boot', 'vbmeta'],
      restore: ['boot'],
      idPrefix: 'mock',
      db: 'mock',
      isPatched: async (b) => b[b.length - 1] === 0xff,
    },
    patching: 'mock patching',
    async patchBoot({ backup }) {
      const next = new Uint8Array(backup.get('boot'));
      next[next.length - 1] = 0xff;
      return next;
    },
    writesBeforeBoot: async () => { throw new Error('must never be called under --until patch'); },
  };

  try {
    const client = new BenchClient(info.controlUrl, { waitTimeoutMs: 5000, log: () => {} });
    const link = new BenchFastbootLink(client);
    const report = await runKilnRecipe({
      recipe: mockRecipe,
      link,
      getAsset: async () => new Uint8Array(),
      until: 'patch',
      outDir,
      log: () => {},
    });

    assert.equal(report.layout, 'mock layout OK');
    assert.equal(report.backup.boot.size, stockBoot.byteLength);
    assert.equal(report.backup.boot.sha256, createHash('sha256').update(stockBoot).digest('hex'));
    assert.equal(report.bootPatched.recognizedPatched, true);
    assert.deepEqual(report.writes, []);
    // 2 partitionSize + 2 reads of boot (double-read!) + 1 read of vbmeta = 5 read-only proposals
    assert.equal(seenProposals.length, 5);
    assert.equal(readFileSync(join(outDir, 'boot.img')).byteLength, stockBoot.byteLength);
    assert.equal(readFileSync(join(outDir, 'boot-patched.img')).at(-1), 0xff);

    // Defense-in-depth: refuse flash-blob unless impact="write"
    assert.ok(detectWriteCommand('flash-blob boot id sha'));
    assert.match(
      validateProposal({ transport: 'fastboot', title: 'Flash', explanation: 'Attempt mislabeled flash', impact: 'ram-only', commands: ['flash-blob boot id sha'] }) || '',
      /impact="write"/,
    );
  } finally {
    stopOwner = true;
    await ownerLoop;
    rmSync(outDir, { recursive: true, force: true });
    await relay.stop();
  }
});

async function fixture(t, options = {}) {
  const relay = createBenchRelay({ publicPort: 0, controlPort: 0, ...options });
  t.after(() => relay.stop());
  const info = await relay.start();
  const origin = new URL(info.publicUrl).origin;
  const owner = origin + '/session/' + info.token;
  const post = (url, body, headers = {}) => fetch(url, { method: 'POST', headers, body: JSON.stringify(body) });
  const send = (path, body, tab = 'one') => post(owner + '/' + path + '?tab=' + tab, body);
  const propose = body => post(info.controlUrl + '/propose', body);
  const read = path => fetch(info.controlUrl + path).then(r => r.json());
  return { relay, info, origin, owner, send, propose, read, post };
}

const probe = { transport: 'adb', title: 'Read version', explanation: 'Check the Android API level.', impact: 'read-only', commands: ['getprop ro.build.version.sdk'] };

test('scoped presence separates a permitted device from a connected one and expires stale tabs', async t => {
  const { info, read, send, propose } = await fixture(t, { scope: ['adb'], presenceMs: 100 });
  assert.equal((await propose({ ...probe, transport: 'fastboot' })).status, 400);
  await send('telemetry', { available: { adb: true } });
  const { owner } = await read('/status');
  assert.equal(owner.browserConnected, true);
  assert.equal(owner.available.adb, true);
  assert.equal(owner.transports.adb, false);
  assert.equal((await fetch(info.controlUrl + '/wait-for-transport?transport=adb&timeoutMs=5')).status, 408);
  const waiting = read('/wait-for-transport?transport=adb&timeoutMs=1500');
  await send('telemetry', { transports: { adb: true } });
  assert.equal((await waiting).transports.adb, true);
  await new Promise(resolve => setTimeout(resolve, 240));
  assert.equal((await read('/status')).owner.browserConnected, false);
});

test('only the owner can grant timed automatic probes and a second tab cannot claim them twice', async t => {
  const { send, propose, read } = await fixture(t);
  await send('telemetry', { transports: { adb: true } });
  const { id } = await (await propose(probe)).json();
  const claim = { id, decision: 'running', automatic: true };
  assert.equal((await send('decision', claim)).status, 409);
  const grant = await (await send('auto', { enabled: true })).json();
  assert.ok(grant.autoUntil > Date.now() && grant.autoUntil <= Date.now() + 600000);
  assert.equal((await send('decision', claim, 'two')).status, 409);
  assert.equal((await send('decision', claim)).status, 200);
  assert.equal((await send('decision', claim)).status, 409);
  assert.equal((await send('decision', { id, decision: 'completed' }, 'two')).status, 409);
  await send('progress', { id, index: 0, seq: 2, detail: 'Running' });
  await send('progress', { id, index: 0, seq: 1, detail: 'Stale' });
  assert.equal((await read('/status')).proposals[0].progress.detail, 'Running');
  await send('decision', { id, decision: 'completed', results: [{ exitCode: 0, stdout: '29' }] });
  assert.equal((await read('/proposals/' + id)).results[0].stdout, '29');
  for (const cmd of ['getprop ro.product.device && echo extra', 'pull-blob /private', 'getprop ro.serialno', 'getprop ro.product.model\necho more']) {
    const step = await (await propose({ ...probe, commands: [...probe.commands,cmd] })).json();
    assert.equal((await send('decision', { ...claim, id: step.id })).status, 409);
    await send('decision', { id: step.id, decision: 'rejected' });
  }
  await send('auto', { enabled: false });
  const next = await (await propose(probe)).json();
  assert.equal((await send('decision', { ...claim, id: next.id })).status, 409);
});

test('physical replies resolve the wait without transport and cannot smuggle commands', async t => {
  const { send, propose, read } = await fixture(t);
  const action = { kind: 'action', title: 'Check the display', explanation: 'What is on the screen?' };
  assert.equal((await propose({ ...action, commands: ['reboot'] })).status, 400);
  const { id } = await (await propose(action)).json();
  const wait = read('/proposals/' + id + '/wait?timeoutMs=1500');
  assert.equal((await send('decision', { id, decision: 'running' })).status, 409);
  await send('decision', { id, decision: 'completed', output: 'Startup logo' });
  assert.equal((await wait).output, 'Startup logo');
  assert.equal((await send('decision', { id, decision: 'completed' })).status, 409);
});

test('writes require confirmation even with a grant and reboots are never reads', async t => {
  const { send, propose } = await fixture(t);
  for (const command of ['mke2fs device', 'echo test > /data/local/test', 'echo test >> /dev/example', 'reboot:bootloader']) {
    assert.equal((await propose({ ...probe, commands: [command] })).status, 400);
  }
  await send('auto', { enabled: true });
  const { id } = await (await propose({ ...probe, impact:'write', commands:['saveenv'] })).json();
  assert.equal((await send('decision', { id, decision: 'completed' })).status, 409);
  assert.equal((await send('decision', { id, decision: 'running' })).status, 409);
  assert.equal((await send('decision', { id, decision: 'running', automatic:true, backupConfirmed:true })).status, 409);
  assert.equal((await send('decision', { id, decision: 'running', backupConfirmed:true })).status, 200);
});

test('Kiln has a write-only invite and reports safe progress to the local observer', async t => {
  const { origin, info, read, post } = await fixture(t);
  for (const path of ['/admin','/status','/events','/invite','/log']) assert.equal((await fetch(origin+path)).status,404);
  assert.equal((await fetch(info.controlUrl + '/admin')).status,200);
  assert.equal((await post(info.controlUrl + '/propose', probe, { Origin: origin })).status,404);
  const { kiln } = await read('/invite');
  const key = new URL(kiln).hash.slice('#bench='.length);
  assert.notEqual(key,info.token);
  assert.equal((await fetch(origin + '/session/' + key + '/pending')).status,404);
  const endpoint = origin + '/kiln';
  const headers = { authorization: 'Bearer ' + key };
  const snapshot = { frame: 'example', step: 'Install', percent: 47, lines: ['boot read twice, hashes match'], extra: 'private' };
  assert.equal((await post(endpoint, snapshot)).status,404);
  assert.equal((await post(endpoint, snapshot, headers)).status,200);
  const status = await read('/status');
  assert.equal(status.owner.kiln.percent,47);
  assert.equal(status.owner.benchConnected,false);
  assert.equal(status.entries[0].output,snapshot.lines[0]);
  assert.doesNotMatch(JSON.stringify(status),/private/);
  await post(endpoint,{ stop:true },headers);
  assert.equal((await read('/status')).owner.kiln.connected,false);
});

test('resume preserves blobs and pending steps but never repeats an interrupted operation or a read grant', async t => {
  const stateDir = mkdtempSync(join(tmpdir(), 'relay-'));
  t.after(() => rmSync(stateDir, { recursive:true, force:true }));
  const a = await fixture(t, { stateDir });
  const blob = await (await fetch(a.owner+'/blobs', { method:'POST',body:'backup' })).json();
  await a.send('auto', { enabled:true });
  const { id } = await (await a.propose(probe)).json();
  await a.send('decision', { id, decision:'running' });
  const waiting = await (await a.propose(probe)).json();
  await a.relay.stop();
  const b = await fixture(t, { stateDir, token:a.info.token });
  assert.equal((await b.read('/proposals/'+id)).status,'error');
  assert.equal((await b.read('/status')).owner.autoUntil,0);
  assert.equal((await (await fetch(b.owner+'/pending')).json()).proposals[0].id, waiting.id);
  assert.equal(await (await fetch(b.owner+'/blobs/'+blob.id)).text(),'backup');
});

test('one Fastboot backup card preserves both boot reads and refuses mismatches before patching', async () => {
  for (const mismatch of [true,false]) {
    const deleted = [];
    const link = new BenchFastbootLink({
      async proposeAndWait(spec) {
        assert.equal(spec.impact,'read-only');
        assert.deepEqual(spec.commands,['read-blob boot','read-blob boot','read-blob misc']);
        return { results: spec.commands.map((cmd,id) => ({cmd,blob:{ id, size:1 }})) };
      },
      async downloadBlob(id) { return new Uint8Array([mismatch && id === 1 ? 0 : 1]); },
      async deleteBlob(id) { deleted.push(id); },
    });
    const recipe = { checkLayout: async () => 'ok', backup: { parts:['boot','misc'], isPatched: () => false } };
    const run = runKilnRecipe({ recipe, link, batchReads:true, until:'backup', log:()=>{} });
    if (mismatch) await assert.rejects(run,/did not match/);
    else assert.equal((await run).backup.misc.size,1);
    assert.deepEqual(deleted,[0,1,2]);
  }
});
