import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { Miniflare } from 'miniflare';
import { readFileSync } from 'node:fs';

const origin = 'http://127.0.0.1:8792';
const kiln = 'http://127.0.0.1:5174';
const config = JSON.parse(readFileSync('wrangler.json'));
const mf = new Miniflare({
  modules: true,
  scriptPath: config.main,
  compatibilityDate: config.compatibility_date,
  bindings: { LOCAL_DEMO: '1' },
  durableObjects: Object.fromEntries(
    config.durable_objects.bindings.map((b) => [b.name, { className: b.class_name, useSQLite: true }]),
  ),
  modulesRules: [{ type: 'ESModule', include: ['**/*.mjs'] }],
  modulesRoot: '../../',
});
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
  const response = await upgrade(key, from);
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
  return { m, o, key, invite, credential };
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
