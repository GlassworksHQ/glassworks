import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { existsSync, readdirSync, writeFileSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { BenchAdbPanel, BenchClient, BenchFastbootLink, runKilnRecipe } from './kiln-adapter.mjs';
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

    const backup = await backupRead(info.controlUrl, pubBase + '/session/' + info.token, 'env');
    // Storage write rejection flow
    const prop2 = await (await fetch(`${info.controlUrl}/propose`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        transport: 'serial',
        title: 'Save environment',
        explanation: 'Saves the boot environment.',
        backups:[backup],
        impact: 'write',
        commands: ['saveenv'],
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
        await fetch(`${pubBase}/decision`, { method: 'POST', body: JSON.stringify({ id: p.id, decision: 'running' }) });
        const cmd = p.commands[0];
        let output = '', blob;
        if (cmd.startsWith('getvar partition-size:')) {
          const name = cmd.slice('getvar partition-size:'.length);
          output = `partition-size:${name}: 0x${parts[name].byteLength.toString(16)}\n`;
        } else if (cmd.startsWith('read-blob ')) {
          const name = cmd.slice('read-blob '.length);
          const up = await (await fetch(`${pubBase}/blobs?proposal=${p.id}&index=0`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/octet-stream' },
            body: parts[name],
          })).json();
          blob = up;
          output = `read-blob ${name} -> blob:${up.id} ${up.size} ${up.sha256}\n`;
        }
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
  const { send, propose, owner, info } = await fixture(t);
  for (const command of ['mke2fs device', 'echo test > /data/local/test', 'echo test >> /dev/example', 'reboot:bootloader']) {
    assert.equal((await propose({ ...probe, commands: [command] })).status, 400);
  }
  await send('auto', { enabled: true });
  const backup = await backupRead(info.controlUrl,owner,'env');
  const { id } = await (await propose({ ...probe, transport:'serial', impact:'write', commands:['saveenv'],backups:[backup] })).json();
  assert.ok(id);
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
  assert.equal((await b.read('/proposals/'+id)).stale,true);
  assert.equal((await b.read('/status')).owner.autoUntil,0);
  assert.deepEqual((await (await fetch(b.owner+'/pending')).json()).proposals,[]);
  assert.equal((await b.send('decision',{id,decision:'completed'})).status,200);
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

const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
async function backupRead(control, owner, name, tab = 'one') {
  const post = (url, body) => fetch(url, {method:'POST',body:JSON.stringify(body)});
  const {id} = await (await post(control+'/propose',{...probe, transport:'fastboot',commands:['read-blob '+name]})).json();
  const url = owner + '/decision?tab=' + tab;
  assert.equal((await post(url,{id,decision:'running'})).status,200);
  const blob = await (await post(owner+'/blobs?tab='+tab+'&index=0&proposal='+id, 'stock image')).json();
  assert.equal((await post(url,{id,decision:'completed',results:[{blob}]})).status,200);
  return blob;
}

test('an open event stream keeps its own tab present, stale work blocks the queue and accepts its original result', async t => {
  const {owner,send,propose,read} = await fixture(t,{presenceMs:50});
  const stream = await fetch(owner+'/events?tab=one');
  const {id} = await (await propose(probe)).json();
  await send('decision',{id,decision:'running'});
  const next = await (await propose(probe)).json();
  await delay(160);
  assert.equal((await read('/status')).owner.benchConnected,true);
  await stream.body.cancel();
  await delay(160);
  const status = await read('/status');
  assert.equal(status.owner.benchConnected,false);
  assert.equal(status.proposals[0].stale,true);
  assert.equal((await send('decision',{id:next.id,decision:'running'},'two')).status,409);
  assert.equal((await send('decision',{id,decision:'completed'},'two')).status,409);
  const done = read('/proposals/'+id+'/wait?timeoutMs=1000');
  assert.equal((await send('decision',{id,decision:'completed',output:'late result'})).status,200);
  assert.equal((await done).output,'late result');
  assert.equal((await read('/status')).proposals.at(-1).id,next.id);
});

test('only a checked, stale operation can be resolved as unknown', async t => {
  const {info,send,propose,post,read} = await fixture(t);
  const {id} = await (await propose(probe)).json();
  await send('decision',{id,decision:'running'});
  const url = info.controlUrl+'/proposals/'+id+'/resolve';
  assert.equal((await post(url,{deviceChecked:true})).status,409);
  await send('leave',{});
  assert.equal((await post(url,{})).status,409);
  assert.equal((await post(url,{deviceChecked:true})).status,200);
  assert.equal((await read('/proposals/'+id)).status,'unknown');
});

test('a write needs a live, matching, unmodified owner backup at proposal and claim', async t => {
  const stateDir = mkdtempSync(join(tmpdir(), 'bench-'));
  t.after(() => rmSync(stateDir,{recursive:true,force:true}));
  const {owner,info,propose,send} = await fixture(t,{stateDir});
  const write = { ...probe, transport:'fastboot',impact:'write',commands:['flash-blob boot image digest'] };
  const backup = await backupRead(info.controlUrl,owner,'boot');
  const other = await backupRead(info.controlUrl,owner,'misc');
  const fake = await (await fetch(info.controlUrl+'/blobs',{method:'POST',body:'stock image'})).json();
  for (const backups of [[],[other],[fake],[{...backup,sha256:'incorrect'}]]) {
    assert.equal((await propose({...write,backups})).status,400);
  }
  const p = await (await propose({...write,backups:[backup]})).json();
  assert.equal(p.backups[0].target,'boot');
  const claim = {id:p.id,decision:'running',backupConfirmed:true};
  assert.equal((await send('decision',claim,'two')).status,400);
  assert.equal((await fetch(info.controlUrl+'/blobs/'+backup.id,{method:'DELETE'})).status,409);
  writeFileSync(join(stateDir,readdirSync(stateDir)[0],backup.id),'changed');
  assert.equal((await send('decision',claim)).status,400);
});

test('failed Fastboot batches purge partial reads from memory and disk, including unreported blobs', async t => {
  const stateDir = mkdtempSync(join(tmpdir(),'bench-'));
  t.after(()=>rmSync(stateDir,{recursive:true,force:true}));
  const {info,owner,read,send} = await fixture(t,{stateDir});
  const client = new BenchClient(info.controlUrl,{waitTimeoutMs:3000,log:()=>{}});
  const result = assert.rejects(new BenchFastbootLink(client).readPartitions(['boot','misc']),/disconnected/);
  const id = await nextId(read);
  await send('decision',{id,decision:'running'});
  const upload = async index => (await fetch(owner+'/blobs?tab=one&proposal='+id+'&index='+index,{method:'POST',body:'copy'})).json();
  const first = await upload(0), second = await upload(1);
  assert.ok(first.id && second.id);
  await send('decision',{id,decision:'error',error:'disconnected',results:[{blob:first}]});
  await result;
  for (const b of [first,second]) {
    assert.equal((await fetch(info.controlUrl+'/blobs/'+b.id)).status,404);
    assert.equal(existsSync(join(stateDir,readdirSync(stateDir)[0],b.id)),false);
  }
});

async function nextId(read) {
  for (let n=0;n<100;n++) {
    const p = (await read('/status')).proposals.find(p=>p.status==='pending');
    if (p) return p.id;
    await delay(5);
  }
  assert.fail('No pending proposal');
}

test('storage mutations escalate, arbitrary ADB is manual, and a nonzero shell exit is preserved', async t => {
  const {info,propose,read,send} = await fixture(t);
  for (const cmd of ['env save','env erase','rm -f /data/item','mv /tmp/item /system/item','cp a /data/b','setprop persist.a 1','cmd package install test','pm grant app permission']) {
    for (const impact of ['read-only','ram-only']) assert.equal((await propose({...probe,commands:[cmd],impact})).status,400);
  }
  const panel = new BenchAdbPanel(new BenchClient(info.controlUrl,{log:()=>{}}));
  const result = panel.run('custom-tool --inspect');
  const id = await nextId(read);
  assert.equal((await read('/proposals/'+id)).impact,'ram-only');
  await send('decision',{id,decision:'running'});
  await send('decision',{id,decision:'error',results:[{exitCode:7,stdout:'unavailable'}]});
  assert.deepEqual(await result,{out:'unavailable',code:7});
});

test('Kiln labels tolerate punctuation, presence expires and never satisfies a bench wait', async t => {
  const {origin,info,post,read} = await fixture(t,{presenceMs:60});
  const key = new URL((await read('/invite')).kiln).hash.slice(7);
  const endpoint = origin + '/kiln';
  const body = {step:'Check & install: Android…',phase:'Sélection'};
  assert.equal((await post(endpoint,body,{authorization:'Bearer '+key})).status,200);
  assert.equal((await read('/status')).owner.kiln.step,body.step);
  assert.equal((await fetch(info.controlUrl+'/wait-for-transport?transport=browser&timeoutMs=10')).status,408);
  await delay(165);
  assert.equal((await read('/status')).owner.kiln.connected,false);
  assert.equal((await read('/log')).entries.at(-1).title,'Kiln disconnected');
});

test('pull-blob gets a long timeout by default and respects an explicit override', async t => {
  const {propose} = await fixture(t);
  for (const timeoutMs of [undefined,5500]) {
    const p = await (await propose({...probe,commands:['pull-blob /example'],timeoutMs})).json();
    assert.equal(p.timeoutMs,timeoutMs ?? 120000);
  }
});

test('terminal is private, ordered, bounded and independent of the command queue and persisted log', async t => {
  const stateDir = mkdtempSync(join(tmpdir(),'bench-'));
  t.after(()=>rmSync(stateDir,{recursive:true,force:true}));
  const {origin,owner,info,send,read} = await fixture(t,{stateDir});
  const endpoint = info.controlUrl+'/terminal';
  const stream = crypto.randomUUID();
  const packet = {action:'chunk',stream,seq:1,text:'[ 23.200] started\n'};
  assert.equal((await fetch(origin+'/terminal')).status,404);
  assert.equal((await fetch(owner+'/terminal')).status,404);
  await send('telemetry',{});
  assert.equal((await send('terminal',packet)).status,409);
  const waiting = read('/wait-for-transport?transport=terminal&timeoutMs=1000');
  await send('terminal',{action:'start',stream});
  assert.equal((await waiting).terminalLive,true);
  assert.equal((await send('terminal',packet,'two')).status,409);
  assert.equal((await send('terminal',packet)).status,200);
  const follow = await fetch(endpoint+'?follow=1');
  await send('terminal',packet);
  const next = {...packet,seq:2,text:'[ 26.01] reboot\npassword=private\n'};
  await send('terminal',next);
  const expected = '[ 23.200] started\n[ 26.01] reboot\npassword=[redacted]\n';
  assert.equal(await (await fetch(endpoint)).text(),expected);
  await send('terminal',{action:'stop',stream});
  assert.equal(await follow.text(),expected);
  assert.equal((await send('terminal',{...packet,seq:3})).status,409);
  assert.equal(await (await fetch(endpoint)).text(),expected);
  assert.doesNotMatch(JSON.stringify(await read('/log')),/23.200|26.01/);
  assert.doesNotMatch(readFileSync(join(stateDir,readdirSync(stateDir)[0],'session.json'),'utf8'),/23.200|26.01/);
  await send('terminal',{action:'start',stream:'new'});
  for(let i=1;i<=22;i++) await send('terminal',{...packet,stream:'new',seq:i,text:('line '+i+'\n').repeat(7000)});
  const tail = await (await fetch(endpoint)).text();
  assert.ok(tail.length<=1048576);
  assert.ok(tail.endsWith('line 22\n'));
  assert.doesNotMatch(tail,/line 1\n/);
});

test('a full recipe passes matched backup evidence through both reads, flash approval and cleanup',async t=>{
  const {info,read,send,owner} = await fixture(t);
  const outDir = mkdtempSync(join(tmpdir(),'bench-'));
  t.after(()=>rmSync(outDir,{recursive:true,force:true}));
  const client = new BenchClient(info.controlUrl,{waitTimeoutMs:5000,log:()=>{}});
  const recipe = {
    checkLayout: async ()=>'ok',
    backup:{parts:['boot'],restore:['boot'],isPatched:bytes=>bytes[0]===2},
    patchBoot:async()=>new Uint8Array([2]),
    writesBeforeBoot:async()=>[],
  };
  const run = runKilnRecipe({recipe,link:new BenchFastbootLink(client),until:'full',batchReads:true,outDir,log:()=>{}});
  const id = await nextId(read);
  await send('decision',{id,decision:'running'});
  const results = [];
  for (let index=0;index<2;index++){
    const blob = await (await fetch(owner+'/blobs?tab=one&proposal='+id+'&index='+index,{method:'POST',body:new Uint8Array([1])})).json();
    results.push({blob});
  }
  await send('decision',{id,decision:'completed',results});
  const writeId = await nextId(read);
  const step = await read('/proposals/'+writeId);
  assert.equal(step.backups[0].id,results[0].blob.id);
  assert.equal(readFileSync(join(outDir,'boot.img'))[0],1);
  assert.equal((await send('decision',{id:writeId,decision:'running',backupConfirmed:true})).status,200);
  await send('decision',{id:writeId,decision:'completed'});
  const reboot = await nextId(read);
  await send('decision',{id:reboot,decision:'running'});
  await send('decision',{id:reboot,decision:'completed'});
  assert.equal((await run).writes.length,1);
  for (const {blob} of results) assert.equal((await fetch(info.controlUrl+'/blobs/'+blob.id)).status,404);
});

test('interactive Kiln has a separate scope, explicit claims, busy gate and owner-only results', async t => {
  const {origin,owner,info,propose,post,send,read}=await fixture(t);
  const {kiln,kilnSupport}=await read('/invite');
  const credential = new URLSearchParams(new URL(kilnSupport).hash.slice(1)).get('requests');
  const url = origin+'/kiln/support';
  const headers = {authorization:'Bearer '+credential};
  const request = (body,tab='one')=>post(url,{tab,...body},headers);
  const other = {authorization:'Bearer '+new URL(kiln).hash.slice(7)};
  assert.equal((await post(url,{op:'poll',tab:'one'},other)).status,404);
  assert.equal((await post(url,{op:'poll',tab:'one'},{authorization:'Bearer '+info.token})).status,404);
  assert.equal((await post(origin+'/kiln',{step:'test'},headers)).status,404);
  assert.equal((await request({op:'propose',...probe})).status,404);
  const {id} = await (await propose({...probe,target:'kiln'})).json();
  assert.ok(id);
  assert.equal((await read('/wait-for-transport?transport=kiln-requests&timeoutMs=10')).timedOutWaiting,true);
  const poll = await (await request({op:'poll',busy:true})).json();
  assert.equal(poll.request.id,id);
  assert.equal((await read('/status')).owner.benchConnected,false);
  assert.equal((await read('/status')).owner.kilnBusy,true);
  assert.deepEqual((await (await fetch(owner+'/pending')).json()).proposals,[]);
  const claim = {op:'decision',id,decision:'running'};
  assert.equal((await send('decision',claim)).status,404);
  assert.equal((await request(claim)).status,409);
  await request({op:'poll',busy:false});
  assert.equal((await request({...claim,automatic:true})).status,404);
  assert.equal((await request(claim)).status,200);
  assert.equal((await request(claim)).status,409);
  await request({op:'poll'},'two');
  assert.equal((await request({...claim,decision:'completed'},'two')).status,409);
  const wait=read('/proposals/'+id+'/wait?timeoutMs=1000');
  const result={op:'decision',id,decision:'completed',results:[{stdout:'1',exitCode:0}],output:'1'};
  assert.equal((await request({...result,photo:'any'})).status,404);
  assert.equal((await request(result)).status,200);
  assert.equal((await wait).results[0].stdout,'1');
  const normal = await (await propose(probe)).json();
  assert.equal((await (await request({op:'poll'})).json()).request,undefined);
  assert.equal((await request({...claim,id:normal.id})).status,404);
  await request({op:'leave'});
  await request({op:'leave'},'two');
  assert.equal((await read('/status')).owner.kilnRequests,false);
});

test('Kiln only receives bounded diagnostic batches or physical steps, never writes or file transfer',async t=>{
  const {origin,post,propose,read}=await fixture(t);
  const target='kiln';
  for (const extra of [
    {impact:'write'}, {impact:'ram-only'}, {transport:'serial'}, {commands:Array(17).fill('uptime')},
    {commands:['uptime','reboot']}, {commands:['pull-blob /example']}, {commands:['getprop ro.serialno']},
    {commands:['getprop sys.boot_completed; echo extra']}, {commands:['logcat -c']},
    {transport:'fastboot',commands:['oem run version']},
  ]) assert.equal((await propose({...probe,target,...extra})).status,400);
  const {kilnSupport}=await read('/invite');
  const credential=new URLSearchParams(new URL(kilnSupport).hash.slice(1)).get('requests');
  const call=body=>post(origin+'/kiln/support',{tab:'test',...body},{authorization:'Bearer '+credential});
  await call({op:'poll'});
  const step=await (await propose({kind:'action',target,title:'Check display',explanation:'What is on the screen?'})).json();
  assert.equal((await call({op:'decision',id:step.id,decision:'completed',output:'Logo'})).status,200);
  assert.equal((await read('/proposals/'+step.id)).output,'Logo');
  for(const extra of [{commands:['logcat -d -t 50','getprop sys.boot_completed']},{transport:'fastboot',commands:['getvar product']}]){
    const p=await (await propose({...probe,target,...extra})).json();
    assert.ok(p.id);
    assert.equal((await call({op:'decision',id:p.id,decision:'rejected'})).status,200);
  }
});

const attachment = { kind: 'action', title: 'Review file', explanation: 'Review before sharing a copy.' };
const packet = (id, bytes) => ({
  id, size: bytes.length, offset: 0, file: bytes.toString('base64'), sha256: createHash('sha256').update(bytes).digest('hex'),
});

test('Kiln shares a saved image only after a complete, verified transfer from the same support tab', async t => {
  const { info, origin, owner, post, propose, read, send } = await fixture(t);
  const { kilnSupport, kiln } = await read('/invite');
  const credential = new URLSearchParams(new URL(kilnSupport).hash.slice(1)).get('requests');
  const call = (body, tab = 'a', key = credential) => post(origin + '/kiln/support', { tab, ...body }, { authorization: 'Bearer ' + key });
  const bytes = Buffer.from('sample partition data');
  const image = { part: 'boot', size: bytes.length };
  await call({ op: 'poll', images: [image] });
  const local = (await read('/status')).artifacts[0];
  assert.equal(local.state, 'local');
  assert.equal(local.name, 'boot');
  assert.equal(local.id, undefined);
  const { id } = await (await propose({ ...attachment, target: 'kiln', attachment: 'image', part: 'boot' })).json();
  const upload = { op: 'file', ...packet(id, bytes) };
  assert.equal((await send('file', upload)).status, 409);
  assert.equal((await call(upload, 'a', new URL(kiln).hash.slice(7))).status, 404);
  assert.equal((await call({ op: 'decision', id, decision: 'completed' })).status, 409);
  assert.equal((await call({ ...upload, sha256: '0'.repeat(64) })).status, 409);
  assert.equal((await call({ ...upload, file: bytes.subarray(0, 5).toString('base64') })).status, 200);
  const partial = (await read('/status')).artifacts.at(-1);
  assert.equal(partial.state, 'uploading');
  assert.equal(partial.id, undefined);
  await call({ op: 'poll' }, 'b');
  const rest = { ...upload, offset: 5, file: bytes.subarray(5).toString('base64') };
  assert.equal((await call(rest, 'b')).status, 409);
  assert.equal((await call(rest)).status, 200);
  assert.equal((await call(rest)).status, 409);
  const ready = (await read('/status')).artifacts.at(-1);
  assert.equal(ready.state, 'ready');
  assert.equal((await fetch(owner + '/blobs/' + ready.id)).status, 404);
  assert.deepEqual(Buffer.from(await (await fetch(info.controlUrl + '/blobs/' + ready.id)).arrayBuffer()), bytes);
  assert.ok(!JSON.stringify(await read('/log')).includes(upload.file));
});

test('standalone screenshot and ADB file requests respect scope and reject mixed commands or invalid data', async t => {
  const { send, read, propose, info } = await fixture(t);
  const screenshot = { ...attachment, attachment: 'screenshot' };
  const limited = await fixture(t, { scope: ['fel'] });
  assert.equal((await limited.propose(screenshot)).status, 400);
  assert.equal((await propose({ ...screenshot, commands: ['uptime'] })).status, 400);
  assert.equal((await propose({ ...attachment, attachment: 'pull', path: 'relative' })).status, 400);
  await send('telemetry', {});
  const { id } = await (await propose(screenshot)).json();
  assert.equal((await send('file', packet(id, Buffer.from('wrong type')))).status, 409);
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64');
  assert.equal((await send('file', packet(id, png))).status, 200);
  const file = (await read('/status')).artifacts[0];
  assert.equal((await fetch(info.controlUrl + '/blobs/' + file.id)).headers.get('content-type'), 'image/png');
  const pull = await (await propose({ ...attachment, attachment: 'pull', path: '/data/local/tmp/example.apk' })).json();
  assert.equal((await send('file', packet(pull.id, Buffer.from('sample')))).status, 200);
  assert.equal((await read('/status')).artifacts.at(-1).name, 'example.apk');
});

test('partition reads appear as downloadable dumps, then show removal without leaking an expired link', async t => {
  const { info, owner, read } = await fixture(t);
  const meta = await backupRead(info.controlUrl, owner, 'boot');
  const [dump] = (await read('/status')).artifacts;
  assert.equal(dump.type, 'dump');
  assert.equal(dump.name, 'boot');
  assert.equal(dump.id, meta.id);
  await fetch(info.controlUrl + '/blobs/' + meta.id, { method: 'DELETE' });
  const [removed] = (await read('/status')).artifacts;
  assert.equal(removed.state, 'removed');
  assert.equal(removed.id, undefined);
});

test('Kiln permits FEL and RockUSB probes without opening up arbitrary reads', () => {
  for (const [transport, cmd] of [['rockusb', 'info'], ['rockusb', 'gpt'], ['fel', 'version']]) {
    const check = { ...probe, target: 'kiln', transport, commands: [cmd] };
    assert.equal(validateProposal(check), null);
    assert.ok(validateProposal({ ...check, commands: ['read 0 1'] }));
  }
});
