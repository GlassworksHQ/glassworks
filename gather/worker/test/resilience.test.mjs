// What a room must survive: clients that ignore being closed, lost close events,
// a new process on the same storage, and a file that vanished.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { device, raw, room, sleep, start } from './raw.mjs';

const limit = { timeout: 20000 };
let w;
before(async () => (w = await start({ 'index.mjs': [['>= 10000', '>= 700']] })));
after(() => w.mf.dispose());
const attach = async (peer, body) => {
  const message = device('attach', body);
  peer.send(message);
  return peer.until((d) => d.ack === message.ack);
};
const observers = async ({ m, o }) => {
  m.send({ op: 'ask', check: 'observers', reason: 'friends' });
  const { request } = await o.until((d) => d.request);
  o.send({ op: 'resolve', id: request.id, action: 'allow' });
  return (await m.until((d) => d.observe)).observe;
};

test('a replaced owner who ignores the close can no longer speak, attach or end the room', limit, async () => {
  const { m, o } = await room(w, { autoClose: false });
  m.send({ op: 'reinvite' });
  const n = await raw(w.port, (await m.until((d) => d.reinvite)).reinvite);
  await n.until((d) => d.via);
  n.send({ op: 'join' });
  await n.until((d) => d.resume);
  await sleep(50);
  assert.equal(o.closed, 4000);
  m.inbox.length = 0;
  o.send({ op: 'chat', text: 'still the owner', channel: 'direct' });
  o.send(device('attach'));
  o.send({ op: 'end' });
  await sleep(200);
  assert.ok(!m.gone && !n.gone);
  assert.ok(!JSON.stringify(m.inbox).includes('still the owner'));
  assert.ok(!m.inbox.some((d) => d.ended));
  assert.equal((await attach(n)).ok, true);
  o.kill();
  m.send({ op: 'end' });
});

test('an observer closed for flooding cannot take the room down', limit, async () => {
  const r = await room(w);
  const v = await raw(w.port, await observers(r), { autoClose: false });
  v.send({ op: 'join', name: 'V' });
  await v.until((d) => d.joined);
  assert.equal((await attach(r.o)).ok, true);
  for (let i = 0; i < 14; i++) v.send({ op: 'history' });
  await sleep(900);
  assert.equal(v.closed, 4008);
  for (let i = 0; i < 3; i++) v.send({ op: 'history' });
  await sleep(200);
  assert.ok(!r.m.gone && !r.o.gone);
  r.o.send({ op: 'chat', text: 'still here' });
  const after = await r.m.until((d) => d.events?.at(-1).text === 'still here');
  assert.ok(after.device);
  // Only the owner may let them write.
  r.m.send({ op: 'observers', chat: true });
  await r.m.until((d) => d.error);
  v.kill();
  r.m.send({ op: 'end' });
});

test('the owner can move device controls out of a tab that went quiet', limit, async () => {
  const { m, o, resume } = await room(w, { autoClose: false });
  assert.equal((await attach(o)).ok, true);
  const second = await raw(w.port, resume);
  await second.until((d) => d.resume);
  assert.equal((await attach(second)).ok, false);
  assert.equal((await attach(second, { take: true })).ok, true);
  const old = device('telemetry', { transports: { adb: true } });
  o.send(old);
  assert.equal((await o.until((d) => d.ack === old.ack)).ok, false);
  o.kill();
  m.send({ op: 'end' });
});

test('a tab in the middle of a step keeps the controls, and closed sockets hold no seat', limit, async () => {
  const { m, o, resume } = await room(w);
  assert.equal((await attach(o)).ok, true);
  const say = async (peer, action, body) => {
    const message = device(action, body);
    peer.send(message);
    return peer.until((d) => d.ack === message.ack);
  };
  await say(o, 'telemetry', { transports: { adb: true }, generation: 1 });
  const step = { title: 'Look', explanation: 'Read the user id.', transport: 'adb', impact: 'read-only' };
  assert.equal((await say(m, 'propose', { ...step, commands: ['id'] })).ok, true);
  const { id } = (await o.until((d) => d.device?.proposal)).device.proposal;
  assert.equal((await say(o, 'decision', { id, decision: 'running' })).ok, true);
  const second = await raw(w.port, resume);
  const refused = await attach(second, { take: true });
  assert.equal(refused.ok, false);
  assert.match(refused.reason, /running a step/);
  assert.equal((await say(o, 'decision', { id, decision: 'completed', results: [{}], output: 'uid=0' })).ok, true);
  assert.equal((await attach(second, { take: true })).ok, true);
  // Each replaced browser ignores its close. The newest owner still has room for more tabs.
  let owner = o;
  for (let i = 0; i < 5; i++) {
    m.send({ op: 'reinvite' });
    const next = await raw(w.port, (await m.until((d) => d.reinvite)).reinvite, { autoClose: false });
    await next.until((d) => d.via);
    next.send({ op: 'join' });
    const { resume: seat } = await next.until((d) => d.resume);
    owner = await raw(w.port, seat, { autoClose: false });
  }
  assert.ok(owner);
  m.send({ op: 'end' });
});

test('after a new process, a device or Kiln tab that is gone does not lock anyone out', limit, async () => {
  const store = mkdtempSync(join(tmpdir(), 'gather-restart-'));
  const extra = { durableObjectsPersist: join(store, 'do'), r2Persist: join(store, 'r2') };
  let s = await start({}, extra);
  try {
    const { key, o, resume } = await room(s);
    assert.equal((await attach(o)).ok, true);
    const second = await room(s);
    second.o.send({ op: 'chat', text: 'kiln next' });
    const { kiln } = await second.o.until((d) => d.kiln);
    const k = await raw(s.port, new URL(kiln).hash.slice(8), { origin: 'http://127.0.0.1:5174' });
    k.send({ op: 'progress', demo: true, frame: 'aqara-s1-plus', step: 'Install', state: 'Your turn', support: true });
    await second.m.until((d) => d.progress);
    await s.mf.dispose();
    s = await start({}, extra);
    const back = await raw(s.port, resume);
    assert.equal((await back.until((d) => d.role === 'owner')).device, null);
    assert.equal((await attach(back)).ok, true);
    const other = await raw(s.port, second.resume);
    const view = await other.until((d) => d.role === 'owner');
    assert.ok(!view.progress && view.kiln);
    assert.equal((await attach(other)).ok, true);
    assert.ok(await raw(s.port, key));
  } finally {
    await s.mf.dispose();
    rmSync(store, { recursive: true, force: true });
  }
});

test('one lost file is reported and does not stop the others from being kept', limit, async () => {
  const s = await start({
    'index.mjs': [
      ['18 * 60 * 60_000', '900'],
      ['const refreshMs = 60_000', 'const refreshMs = 100'],
    ],
  });
  try {
    const { m, resume } = await room(s);
    const share = async (name) => {
      const body = Buffer.from(name);
      const sha = createHash('sha256').update(body).digest('hex');
      const headers = { Origin: s.origin, Authorization: 'Bearer ' + resume, 'X-SHA256': sha, 'X-Name': name };
      const res = await fetch(s.origin + '/transfer/share', { method: 'PUT', headers, body });
      assert.equal(res.status, 200);
      return (await res.json()).id;
    };
    const bucket = await s.mf.getR2Bucket('FILES');
    await share('lost.txt');
    const [gone] = (await bucket.list()).objects;
    const kept = await share('kept.txt');
    await bucket.delete(gone.key);
    const told = await m.until((d) => d.events?.at(-1)?.type === 'removed', 6000);
    assert.equal(told.events.at(-1).title, 'lost.txt');
    // Our own upkeep is not activity: the day still counts from the last upload.
    assert.ok(told.expires - told.events.at(-1).at < 24 * 3600000 - 400);
    await sleep(1500);
    const read = await fetch(s.origin + '/artifacts/' + kept, { headers: { Authorization: 'Bearer ' + resume } });
    assert.equal(await read.text(), 'kept.txt');
    m.send({ op: 'end' });
  } finally {
    await s.mf.dispose();
  }
});
