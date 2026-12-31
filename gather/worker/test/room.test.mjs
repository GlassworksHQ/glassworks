import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { Miniflare } from 'miniflare';
import { readFileSync } from 'node:fs';

const origin = 'http://127.0.0.1:8792';
const kiln = 'http://127.0.0.1:5174';
const config = JSON.parse(readFileSync('wrangler.json'));
const options = {
  modules: true,
  r2Buckets: ['FILES'],
  scriptPath: config.main,
  compatibilityDate: config.compatibility_date,
  bindings: { LOCAL_DEMO: '1' },
  durableObjects: Object.fromEntries(
    config.durable_objects.bindings.map((b) => [b.name, { className: b.class_name, useSQLite: true }]),
  ),
  modulesRules: [{ type: 'ESModule', include: ['**/*.mjs'] }],
  modulesRoot: '../../',
};
let mf = new Miniflare(options);
after(() => mf.dispose());

const create = () =>
  mf.dispatchFetch(origin + '/rooms', {
    method: 'POST',
    headers: { Origin: origin, 'Content-Type': 'application/json' },
    body: '{}',
  });
const upgrade = (key, from = origin) =>
  mf.dispatchFetch(origin + '/events', {
    headers: { Origin: from, Upgrade: 'websocket', 'Sec-WebSocket-Protocol': 'gather, ' + key },
  });
async function open(key, from) {
  const response = from === 'agent' ? await agentUpgrade(key) : await upgrade(key, from);
  assert.equal(response.status, 101);
  const ws = response.webSocket;
  const queue = [],
    waiters = [];
  ws.addEventListener('message', (e) => {
    const data = JSON.parse(e.data);
    if (waiters.length) waiters.shift()(data);
    else queue.push(data);
  });
  ws.accept();
  return {
    send: (b) => ws.send(JSON.stringify(b)),
    close: () => ws.close(1000, 'Done'),
    next: () => (queue.length ? Promise.resolve(queue.shift()) : new Promise((resolve) => waiters.push(resolve))),
    async until(test) {
      for (;;) {
        const data = await this.next();
        if (test(data)) return data;
      }
    },
  };
}
async function room() {
  const { key } = await (await create()).json();
  const m = await open(key);
  const { invite } = await m.next();
  const o = await open(invite);
  assert.equal((await o.next()).joined, false);
  o.send({ op: 'join' });
  const link = await o.next();
  assert.equal(link.invite, undefined);
  const joined = await m.next();
  assert.equal(joined.kiln, undefined);
  const credential = new URL(link.kiln).hash.slice(8);
  return { m, o, key, invite, credential, owner: link.resume };
}
const progress = {
  op: 'progress',
  demo: true,
  frame: 'aqara-s1-plus',
  step: 'Install',
  state: 'Your turn',
  adb: true,
  busy: false,
  support: true,
};
const timeout = { timeout: 8000 };
test('blocks foreign origins and cross-role capabilities, ends both views', timeout, async () => {
  const { m, o, invite, credential } = await room();
  assert.equal((await upgrade(invite, 'https://example.com')).status, 404);
  assert.equal((await upgrade(credential)).status, 404);
  assert.equal((await upgrade(invite, kiln)).status, 404);
  o.send({ op: 'request', check: 'startup' });
  assert.ok((await o.next()).error);
  o.send({ op: 'chat', text: 'hello', role: 'maintainer' });
  assert.equal((await m.next()).events.at(-1).role, 'owner');

  o.send({ op: 'end' });
  assert.equal((await m.next()).ended, true);
  assert.equal((await upgrade(invite)).status, 404);
});
test(
  'progress cannot receive checks, credentials are single use and snapshots omit extra fields',
  timeout,
  async () => {
    const { m, o, credential } = await room();
    const k = await open(credential, kiln);
    assert.deepEqual(await k.next(), { pending: null });
    assert.equal((await upgrade(credential, kiln)).status, 404);
    k.send({ ...progress, support: false, details: 'not exported', lines: ['not exported'] });
    const update = await m.until((d) => d.progress);
    assert.ok(!JSON.stringify(update).includes('not exported'));
    m.send({ op: 'request', check: 'screen' });
    assert.ok((await m.next()).error);
    k.close();
    const link = await o.until((d) => d.kiln);
    assert.notEqual(new URL(link.kiln).hash.slice(8), credential);
    m.send({ op: 'end' });
  },
);
test('ownership, busy gate, single claim, scoped device output and reconnect', timeout, async () => {
  const { m, o, key, credential } = await room();
  const k = await open(credential, kiln);
  k.send({ ...progress, busy: true });
  await m.until((d) => d.progress);
  m.send({ op: 'request', check: 'startup' });
  assert.ok((await m.next()).error);
  k.send(progress);
  await m.until((d) => d.progress && !d.progress.busy);
  m.send({ op: 'request', check: 'startup', commands: ['ignored'] });
  const { pending } = await k.until((d) => d.pending);
  assert.equal(pending.commands, undefined);
  const id = pending.id;
  k.send({ op: 'result', id, started: true });
  assert.ok((await k.next()).error);
  k.send({ op: 'approve', id });
  assert.equal((await k.until((d) => d.run)).run, id);
  k.send({ op: 'approve', id });
  assert.ok((await k.next()).error);
  k.send({ op: 'result', id, started: true });
  const done = await o.until((d) => d.events.at(-1)?.status === 'Device output');
  assert.equal(done.events.at(-1).output, 'Android started');
  const resumed = await open(key);
  assert.deepEqual((await resumed.next()).events, done.events);
  m.send({ op: 'end' });
});
test('leaving the installer step cancels a stale request, never replays it', timeout, async () => {
  const { m, credential } = await room();
  const k = await open(credential, kiln);
  k.send(progress);
  await m.until((d) => d.progress);
  m.send({ op: 'request', check: 'screen' });
  const { pending } = await k.until((d) => d.pending);
  k.send({ ...progress, step: 'Setup' });
  assert.equal((await k.next()).pending, null);
  k.send({ op: 'reply', id: pending.id, text: 'late' });
  assert.ok((await k.next()).error);
  m.send({ op: 'end' });
});
test('a disconnected, claimed read becomes unknown and is never replayed', timeout, async () => {
  const { m, o, credential } = await room();
  const k = await open(credential, kiln);
  k.send(progress);
  await m.until((d) => d.progress);
  m.send({ op: 'request', check: 'startup' });
  const { pending } = await k.until((d) => d.pending);
  k.send({ op: 'approve', id: pending.id });
  await k.until((d) => d.run);
  k.close();
  const resumed = await o.until((d) => d.kiln);
  assert.ok(resumed.events.some((e) => e.status === 'Unknown outcome'));
  const fresh = await open(new URL(resumed.kiln).hash.slice(8), kiln);
  assert.deepEqual(await fresh.next(), { pending: null });
  fresh.send(progress);
  assert.deepEqual(await fresh.next(), { pending: null });
  fresh.send({ op: 'result', id: pending.id, started: true });
  assert.ok((await fresh.next()).error);
  m.send({ op: 'end' });
});

test('separate rooms, decline and filtered physical replies', timeout, async () => {
  const { m, credential } = await room();
  const other = await room();
  const k = await open(credential, kiln);
  k.send(progress);
  await m.until((d) => d.progress);
  m.send({ op: 'request', check: 'screen' });
  const first = await k.until((d) => d.pending);
  k.send({ op: 'decline', id: first.pending.id });
  await m.until((d) => d.events.at(-1).status === 'Declined');
  m.send({ op: 'request', check: 'screen' });
  const second = await k.until((d) => d.pending);
  k.send({ op: 'reply', id: second.pending.id, text: 'Setup ready, token=example' });
  const done = await m.until((d) => d.events.at(-1).status === 'Owner reply');
  assert.equal(done.events.at(-1).output, 'Setup ready, token=[redacted]');
  const isolated = await open(other.key);
  assert.deepEqual(
    (await isolated.next()).events.map((e) => e.type),
    ['joined'],
  );
  m.send({ op: 'end' });
  other.m.send({ op: 'end' });
});

test('accepting an invitation rotates the key and only the accepting socket can resume', timeout, async () => {
  const { key } = await (await create()).json();
  const m = await open(key);
  const { invite } = await m.next();
  const o = await open(invite);
  const duplicate = await open(invite);
  assert.equal((await duplicate.next()).joined, false);
  await o.next();
  o.send({ op: 'join' });
  const admitted = await o.next();
  assert.ok(admitted.resume && admitted.resume !== invite);
  assert.equal((await m.next()).invite, undefined);
  assert.equal((await upgrade(invite)).status, 404);
  const reconnect = await open(admitted.resume);
  assert.equal((await reconnect.next()).joined, true);
  m.send({ op: 'end' });
});

test(
  'notes never reach owners and a guest cannot post as a maintainer or inject a file into a DM',
  timeout,
  async () => {
    const { m, o, owner } = await room();
    m.send({ op: 'chat', channel: 'notes', text: 'internal only' });
    assert.equal((await m.next()).events.at(-1).channel, 'notes');
    o.send({ op: 'chat', channel: 'notes', text: 'hidden' });
    await o.until((d) => d.error);
    o.send({ op: 'chat', channel: 'direct', role: 'maintainer', file: 'anything', text: 'human text' });
    const data = await o.until((d) => d.events?.at(-1).channel === 'direct');
    assert.equal(data.events.at(-1).role, 'owner');
    assert.equal(data.events.at(-1).file, undefined);
    const again = await open(owner);
    assert.ok(!(await again.next()).events.some((e) => e.channel === 'notes'));
    o.send({ op: 'end' });
  },
);

test('inline physical step accepts one owner decision with redacted text', timeout, async () => {
  const { m, o } = await room();
  m.send({ op: 'ask', check: 'physical', reason: 'What do you see?' });
  const { id } = (await o.next()).request;
  m.send({ op: 'resolve', id, action: 'answer' });
  await m.until((d) => d.error);
  o.send({ op: 'resolve', id, action: 'answer', text: 'Waiting, token=example' });
  const result = await m.until((d) => d.events.at(-1).requestId === id);
  assert.equal(result.events.at(-1).output, 'Waiting, token=[redacted]');
  o.send({ op: 'resolve', id, action: 'decline' });
  await o.until((d) => d.error);
  m.send({ op: 'end' });
});

async function transfer(key, id, method = 'GET', body, opts = {}) {
  const headers = { Authorization: 'Bearer ' + key, Origin: origin };
  if (body) {
    const digest = await crypto.subtle.digest('SHA-256', body);
    headers['X-SHA256'] = Buffer.from(digest).toString('hex');
    headers['X-Consent'] = 'share';
    headers['Content-Length'] = String(body.byteLength);
  }
  return mf.dispatchFetch(origin + '/artifacts/' + id, { method, headers: { ...headers, ...opts }, body });
}
test(
  'a requested file requires owner consent, validates bytes, scopes downloads and erases storage on end',
  timeout,
  async () => {
    const { m, o, key, owner, credential } = await room();
    const other = await room();
    m.send({ op: 'ask', check: 'boot', reason: 'Compare the demo image' });
    const { id } = (await o.next()).request;
    const bytes = new TextEncoder().encode('ANDROID!fake test image');
    assert.equal((await transfer(key, id, 'PUT', bytes)).status, 404);
    assert.equal((await transfer(other.owner, id, 'PUT', bytes)).status, 404);
    assert.equal((await transfer(owner, id, 'PUT', bytes, { 'X-Consent': 'no' })).status, 400);
    assert.equal((await transfer(owner, id, 'PUT', bytes, { 'X-SHA256': '0'.repeat(64) })).status, 422);
    assert.equal((await transfer(owner, id, 'PUT', bytes, { 'X-Archive': 'yes' })).status, 204);
    const ready = await m.until((d) => d.files.length);
    assert.equal(ready.files[0].archive, true);
    assert.equal(ready.files[0].object, undefined);
    assert.equal(ready.files[0].sha, createHash('sha256').update(bytes).digest('hex'));
    assert.equal((await transfer(owner, id, 'PUT', bytes)).status, 404);
    for (const who of [credential, other.key, other.owner]) assert.equal((await transfer(who, id)).status, 404);
    const received = await transfer(key, id);
    assert.equal(received.status, 200);
    assert.deepEqual(new Uint8Array(await received.arrayBuffer()), bytes);
    const bucket = await mf.getR2Bucket('FILES');
    assert.equal((await bucket.list()).objects.length, 1);
    m.send({ op: 'end' });
    await o.until((d) => d.ended);
    assert.equal((await bucket.list()).objects.length, 0);
    assert.equal((await transfer(key, id)).status, 404);
    other.m.send({ op: 'end' });
  },
);

test('only an owner can approve later archival for a specific shared image', timeout, async () => {
  const { m, o, key, owner } = await room();
  m.send({ op: 'ask', check: 'boot', reason: 'Verify the synthetic image' });
  const { id } = (await o.next()).request;
  const bytes = new TextEncoder().encode('ANDROID!sample');
  const invalid = new TextEncoder().encode('other data');
  assert.equal((await transfer(owner, id, 'PUT', invalid)).status, 422);
  assert.equal((await transfer(owner, id, 'PUT', bytes)).status, 204);
  const shared = await m.until((d) => d.files.length);
  assert.equal(shared.files[0].archive, false);
  m.send({ op: 'archive', id });
  const request = (await o.until((d) => d.request?.check === 'archive')).request;
  assert.equal(request.fileId, id);
  m.send({ op: 'resolve', id: request.id, action: 'archive' });
  await m.until((d) => d.error);
  o.send({ op: 'resolve', id: request.id, action: 'archive' });
  await m.until((d) => d.files?.[0]?.archive);
  assert.equal((await transfer(key, id, 'DELETE')).status, 204);
  assert.equal((await transfer(owner, id)).status, 404);
  assert.equal((await (await mf.getR2Bucket('FILES')).list()).objects.length, 0);
  m.send({ op: 'end' });
});

test('photo and screenshot requests cannot be archived or reused after decline', timeout, async () => {
  const { m, o, owner, key } = await room();
  for (const [check, header] of [
    ['photo', [255, 216, 255, 224]],
    ['screenshot', [137, 80, 78, 71, 13, 10, 26, 10]],
  ]) {
    m.send({ op: 'ask', check, reason: 'Review a test image' });
    const { id } = (await o.until((d) => d.request?.check === check)).request;
    const body = new Uint8Array(header);
    assert.equal((await transfer(owner, id, 'PUT', body, { 'X-Archive': 'yes' })).status, 400);
    assert.equal((await transfer(owner, id, 'PUT', body)).status, 204);
    const entry = await m.until((d) => d.files?.some((f) => f.id === id));
    assert.equal(entry.files.find((f) => f.id === id).archive, false);
    m.send({ op: 'archive', id });
    await m.until((d) => d.error);
    assert.equal((await transfer(key, id, 'DELETE')).status, 204);
    m.send({ op: 'ask', check, reason: 'Another image' });
    const req = (await o.until((d) => d.request?.check === check && d.request.id !== id)).request;
    o.send({ op: 'resolve', id: req.id, action: 'decline' });
    await m.until((d) => d.events?.at(-1).status === 'Declined');
    assert.equal((await transfer(owner, req.id, 'PUT', body)).status, 404);
  }
  m.send({ op: 'end' });
});

const agentUpgrade = (key) =>
  mf.dispatchFetch(origin + '/agent', {
    headers: { Upgrade: 'websocket', 'Sec-WebSocket-Protocol': 'gather, ' + key },
  });
test('no role escalation or private data in the agent channel, including after disconnect', timeout, async () => {
  const { m, o, key, owner } = await room();
  const agentKey = key.slice(0, 24) + crypto.randomUUID().replaceAll('-', '') + '12345678';
  assert.equal((await agentUpgrade(agentKey)).status, 404);
  m.send({ op: 'chat', channel: 'notes', text: 'secret note' });
  o.send({ op: 'chat', channel: 'direct', text: 'secret direct' });
  m.send({ op: 'pair' });
  await m.until((d) => d.pairId);
  const a = await open(agentKey, 'agent');
  const { code, stage, events } = await a.next();
  assert.equal(stage, 'review');
  assert.equal(events, undefined);
  o.send({ op: 'acceptAgent', code });
  await o.until((d) => d.error);
  m.send({ op: 'acceptAgent', code });
  assert.equal((await a.next()).stage, 'consent');
  a.send({ op: 'chat', text: 'too early' });
  await a.until((d) => d.error);
  o.send({ op: 'acceptAgent', code });
  const admitted = await a.until((d) => d.stage === 'connected');
  assert.ok(!JSON.stringify(admitted).includes('secret'));
  assert.equal(admitted.resume, undefined);
  assert.equal(admitted.kiln, undefined);
  for (const op of [
    { op: 'end' },
    { op: 'chat', channel: 'direct', text: 'oops' },
    { op: 'pair' },
    { op: 'archive' },
    { op: 'resolve' },
  ]) {
    a.send(op);
    await a.until((d) => d.error);
  }
  a.send({ op: 'ask', check: 'boot', reason: 'Check image' });
  const request = (await o.until((d) => d.request?.check === 'boot')).request;
  const bytes = new TextEncoder().encode('ANDROID!sample');
  assert.equal((await transfer(owner, request.id, 'PUT', bytes)).status, 204);
  assert.equal((await transfer(agentKey, request.id)).status, 200);
  assert.equal((await transfer(agentKey, request.id, 'DELETE')).status, 404);
  o.send({ op: 'detach' });
  await m.until((d) => d.events.at(-1)?.type === 'agentLeft');
  assert.equal((await transfer(agentKey, request.id)).status, 404);
  assert.equal((await agentUpgrade(agentKey)).status, 404);
  m.send({ op: 'end' });
});

async function device(peer, action, body = {}) {
  const ack = crypto.randomUUID();
  peer.send({ op: 'device', action, body, ack });
  return (await peer.until((msg) => msg.ack === ack)).ok;
}
const probe = {
  transport: 'fastboot',
  impact: 'read-only',
  title: 'Identify panel',
  explanation: 'Check which model is connected.',
  commands: ['getvar product'],
};
test(
  'a device-controls request resolves when the owner opens controls and is refused once they are open',
  timeout,
  async () => {
    const { m, o } = await room();
    m.send({ op: 'ask', check: 'device', reason: 'Turn on device controls for a read-only check.' });
    const { request } = await o.until((d) => d.request);
    assert.equal(request.title, 'Enable device controls');
    assert.equal(await device(o, 'attach'), true);
    const done = await m.until((d) => !d.request && d.events.at(-1)?.requestId === request.id);
    assert.equal(done.events.at(-1).status, 'Device controls enabled');
    m.send({ op: 'ask', check: 'device', reason: 'Turn on device controls again.' });
    await m.until((d) => d.error);
    m.send({ op: 'end' });
  },
);
test('standalone control belongs to one owner tab and never replays a claim', timeout, async () => {
  const { m, o, owner, credential } = await room(),
    other = await open(owner);
  assert.equal(await device(m, 'attach'), false);
  assert.equal(await device(o, 'attach'), true);
  assert.equal(await device(other, 'attach'), false);
  assert.equal((await upgrade(credential, kiln)).status, 404);
  assert.equal(await device(m, 'propose', probe), true);
  const id = (await other.until((d) => d.device?.proposal)).device.proposal.id;
  const claim = { id, decision: 'running' };
  assert.equal(await device(o, 'decision', claim), false);
  assert.equal(await device(o, 'telemetry', { transports: { fastboot: true } }), true);
  assert.equal(await device(other, 'decision', claim), false);
  assert.equal(await device(o, 'decision', { ...claim, automatic: true }), false);
  assert.equal(await device(o, 'decision', claim), true);
  assert.equal(await device(o, 'decision', claim), false);
  assert.equal(await device(o, 'release'), false);
  o.close();
  const ended = await m.until((d) => d.events?.at(-1)?.status === 'Unknown outcome');
  assert.equal(ended.device, null);
  assert.equal(await device(other, 'attach'), true);
  assert.equal(await device(other, 'decision', claim), false);
  m.close();
  other.close();
});
test('terminal chunks are ordered, redacted and never enter room history', timeout, async () => {
  const { m, o } = await room();
  await device(o, 'attach');
  const packet = (action, seq) => device(o, 'terminal', { stream: 'console', action, seq, text: 'ip 192.0.2.1\n' });
  assert.equal(await packet('start'), true);
  assert.equal(await packet('chunk', 3), false);
  for (let i = 1; i <= 44; i++) assert.equal(await packet('chunk', i), true);
  assert.equal((await m.until((d) => d.terminal?.text)).terminal.text, 'ip [address]\n');
  assert.equal(await packet('stop'), true);
  assert.ok(
    !(await m.until((d) => d.device?.live === false && d.device?.connected)).events.some((e) =>
      JSON.stringify(e).includes('[address]'),
    ),
  );
  m.close();
  o.close();
});
test(
  'staged writes require a verified backup for this connection and explicit owner confirmation',
  timeout,
  async () => {
    const { m, o, key, owner } = await room();
    const bytes = new TextEncoder().encode('test');
    const sha = Buffer.from(await crypto.subtle.digest('SHA-256', bytes)).toString('hex');
    const put = (k, id) =>
      mf.dispatchFetch(origin + '/transfer/' + id, {
        method: 'PUT',
        headers: {
          Origin: origin,
          Authorization: 'Bearer ' + k,
          'Content-Length': String(bytes.length),
          'X-SHA256': sha,
        },
        body: bytes,
      });
    await device(o, 'attach');
    await device(o, 'telemetry', { transports: { fastboot: true } });
    assert.equal((await put(owner, 'stage')).status, 404);
    const staged = await (await put(key, 'stage')).json();
    const write = { ...probe, impact: 'write', commands: ['flash-blob boot ' + staged.id] };
    assert.equal(await device(m, 'propose', write), false);
    assert.equal(await device(m, 'propose', { ...probe, commands: ['read-blob boot'] }), true);
    const id = (await o.until((d) => d.device?.proposal)).device.proposal.id;
    assert.equal((await put(owner, id)).status, 404);
    assert.equal(await device(o, 'decision', { id, decision: 'running' }), true);
    const blob = await (await put(owner, id)).json();
    assert.equal(await device(o, 'decision', { id, decision: 'completed', results: [{ blob }] }), true);
    assert.equal(await device(m, 'propose', write), true);
    const request = (await o.until((d) => d.device?.proposal?.impact === 'write')).device.proposal;
    assert.equal(request.backups[0].id, id);
    assert.equal(await device(o, 'decision', { id: request.id, decision: 'running' }), false);
    assert.equal(await device(o, 'decision', { id: request.id, decision: 'rejected' }), true);
    await device(o, 'release');
    await device(o, 'attach');
    assert.equal(await device(m, 'propose', write), false);
    m.close();
    o.close();
  },
);

test(
  'paired agent stages a chunked file, verified on upload and range download, and loses access on detach',
  { timeout: 120000 },
  async (t) => {
    const { m, o, key, owner } = await room();
    await device(o, 'attach');
    const agentKey = key.slice(0, 24) + crypto.randomUUID().replaceAll('-', '') + '12345678';
    const { upload, download, chunkSize } = await import('../public/transfers.mjs');
    t.mock.method(globalThis, 'fetch', (url, init) => {
      if (init.body) init.headers['Content-Length'] = String(init.body.length);
      return mf.dispatchFetch(url, init);
    });
    const bytes = new Uint8Array(process.env.GATHER_LARGE_TEST === '1' ? 400 * 1024 * 1024 : chunkSize + 123);
    bytes[chunkSize - 1] = 7;
    bytes[chunkSize] = 9;
    const sha = Buffer.from(await crypto.subtle.digest('SHA-256', bytes)).toString('hex');
    const stage = (digest) => upload(origin, agentKey, 'stage', bytes, digest);
    m.send({ op: 'pair' });
    await m.until((d) => d.pairId);
    const agent = await open(agentKey, 'agent');
    const { code } = await agent.next();
    m.send({ op: 'acceptAgent', code });
    await agent.until((d) => d.stage === 'consent');
    await assert.rejects(upload(origin, agentKey, 'stage', bytes.subarray(0, 10), sha));
    o.send({ op: 'acceptAgent', code });
    assert.equal((await agent.until((d) => d.stage === 'connected')).benchMode, 'full');
    await assert.rejects(stage('0'.repeat(64)));
    const staged = await (await stage(sha)).json();
    assert.equal(staged.size, bytes.length);
    const res = await download(origin, owner, staged);
    assert.equal(res.headers.get('X-SHA256'), sha);
    assert.deepEqual(new Uint8Array(await res.arrayBuffer()), bytes);
    const bucket = await mf.getR2Bucket('FILES');
    const objects = async () => (await bucket.list({ prefix: key.slice(0, 24) + '/' })).objects;
    assert.equal((await objects()).length, 1);
    assert.equal(
      await device(agent, 'propose', { ...probe, impact: 'ram-only', commands: ['stage-blob ' + staged.id] }),
      true,
    );
    const p = (await o.until((d) => d.device?.proposal)).device.proposal;
    assert.equal(await device(agent, 'decision', { id: p.id, decision: 'running' }), false);
    o.send({ op: 'detach' });
    await o.until((d) => !d.agent && !d.device?.proposal);
    await assert.rejects(upload(origin, agentKey, 'stage', bytes.subarray(0, 10), sha));
    m.send({ op: 'end' });
    await o.until((d) => d.ended);
    assert.equal((await objects()).length, 0);
  },
);

test(
  'room activity extends the idle window, synchronizes the workspace and the alarm removes files',
  { timeout: 10000 },
  async (t) => {
    const original = mf;
    const source = readFileSync(config.main, 'utf8');
    // Accelerate the real Durable Object timers without adding test controls to the Worker.
    mf = new Miniflare({
      ...options,
      script: source
        .replace("import { idleMs, lengthen } from './idle.mjs';", 'const idleMs = 1800, lengthen = () => false;')
        .replace('const refreshMs = 60_000', 'const refreshMs = 100')
        .replace('18 * 60 * 60_000', '1100'),
    });
    t.after(async () => {
      await mf.dispose();
      mf = original;
    });
    const { m, o, key, owner } = await room();
    const directory = async () => (await (await mf.dispatchFetch(origin + '/workspace')).json()).rooms;
    const before = (await directory())[0];
    assert.ok(before.expires - before.created >= 1800 && before.expires - before.created < 3000);
    m.send({ op: 'ask', check: 'boot', reason: 'Verify the sample' });
    const id = (await o.until((d) => d.request)).request.id;
    const bytes = new TextEncoder().encode('ANDROID!sample');
    assert.equal((await transfer(owner, id, 'PUT', bytes)).status, 204);
    const bucket = await mf.getR2Bucket('FILES');
    const initial = (await bucket.list()).objects[0];
    const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
    await delay(700);
    o.send({ op: 'chat', text: 'Still here' });
    const later = await m.until((d) => d.events?.at(-1)?.text === 'Still here');
    assert.ok(later.expires > before.expires);
    assert.equal(later.created, before.created);
    await delay(100);
    assert.equal((await directory())[0].expires, later.expires);
    await delay(Math.max(1, before.expires - Date.now() + 50));
    assert.notEqual((await bucket.list()).objects[0].key, initial.key);
    const downloaded = await transfer(owner, id);
    assert.equal(downloaded.status, 200);
    assert.deepEqual(new Uint8Array(await downloaded.arrayBuffer()), bytes);
    await m.until((d) => d.ended);
    assert.equal((await upgrade(key)).status, 404);
    assert.deepEqual(await directory(), []);
    assert.equal((await (await mf.getR2Bucket('FILES')).list()).objects.length, 0);
  },
);
