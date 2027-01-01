// What a room must survive: clients that ignore being closed, lost close events,
// a new process on the same storage, and a file that vanished.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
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
    const bucket = await s.mf.getR2Bucket('FILES');
    await share(s, resume, 'lost.txt');
    const [gone] = (await bucket.list()).objects;
    const kept = await share(s, resume, 'kept.txt');
    await bucket.delete(gone.key);
    const told = await m.until((d) => d.events?.at(-1)?.type === 'removed', 6000);
    assert.equal(told.events.at(-1).title, 'lost.txt');
    // Our own upkeep is not activity: the month still counts from the last upload.
    assert.ok(told.expires - told.events.at(-1).at < 30 * 24 * 3600000 - 400);
    await sleep(1500);
    const read = await fetch(s.origin + '/artifacts/' + kept, { headers: { Authorization: 'Bearer ' + resume } });
    assert.equal(await read.text(), 'kept.txt');
    m.send({ op: 'end' });
  } finally {
    await s.mf.dispose();
  }
});

const share = async (s, resume, name) => {
  const body = Buffer.from(name);
  const sha = createHash('sha256').update(body).digest('hex');
  const headers = {
    Origin: s.origin,
    Authorization: 'Bearer ' + resume,
    'Content-Length': String(body.length),
    'X-SHA256': sha,
    'X-Name': name,
  };
  const res = await s.mf.dispatchFetch(s.origin + '/transfer/share', { method: 'PUT', headers, body });
  assert.equal(res.status, 200);
  return (await res.json()).id;
};
const read = async (s, resume, id) =>
  (await s.mf.dispatchFetch(s.origin + '/artifacts/' + id, { headers: { Authorization: 'Bearer ' + resume } })).text();
const rooms = async (s) => (await (await s.mf.dispatchFetch(s.origin + '/workspace')).json()).rooms;

test('a quiet room keeps its files for its whole month, copy after copy', limit, async () => {
  const s = await start({ 'index.mjs': [['18 * 60 * 60_000', '400']] });
  try {
    const { m, o, resume } = await room(s);
    const id = await share(s, resume, 'kept.txt');
    const { expires } = await m.until((d) => d.events?.at(-1)?.type === 'shared');
    m.kill();
    o.kill();
    const bucket = await s.mf.getR2Bucket('FILES');
    const seen = new Set();
    for (let i = 0; i < 60 && seen.size < 5; i++) {
      for (const { key } of (await bucket.list()).objects) seen.add(key);
      await sleep(100);
    }
    assert.ok(seen.size >= 5);
    assert.equal(await read(s, resume, id), 'kept.txt');
    assert.equal((await bucket.list()).objects.length, 1);
    // Copying is no activity.
    assert.equal((await rooms(s))[0].expires, expires);
  } finally {
    await s.mf.dispose();
  }
});

test('a file that cannot be copied is tried again and holds up no other', limit, async () => {
  const s = await start({
    'index.mjs': [
      ['18 * 60 * 60_000', '500'],
      ['5 * 60_000;', '400;'],
      [
        'const source = await bucket.get(file.object);',
        `if (file.name === 'stuck.txt' && (globalThis.tries = (globalThis.tries ?? 0) + 1) <= 3) {
      await new Promise((resolve) => setTimeout(resolve, 600));
      throw Error('R2 is away');
    }
    const source = await bucket.get(file.object);`,
      ],
    ],
  });
  try {
    const { m, resume } = await room(s);
    const bucket = await s.mf.getR2Bucket('FILES');
    const stuck = await share(s, resume, 'stuck.txt');
    const [first] = (await bucket.list()).objects;
    const others = [await share(s, resume, 'one.txt'), await share(s, resume, 'two.txt')];
    const waiting = (await bucket.list()).objects.map((f) => f.key).filter((key) => key !== first.key);
    // Failing takes longer than the wait for the next try. The others still go in between.
    await sleep(1500);
    let keys = (await bucket.list()).objects.map((f) => f.key);
    assert.ok(keys.includes(first.key), 'still waiting');
    assert.ok(!waiting.some((key) => keys.includes(key)), 'the others were copied');
    await sleep(3000);
    keys = (await bucket.list()).objects.map((f) => f.key);
    assert.ok(!keys.includes(first.key), 'copied in the end');
    assert.equal(await read(s, resume, stuck), 'stuck.txt');
    assert.deepEqual(await Promise.all(others.map((id) => read(s, resume, id))), ['one.txt', 'two.txt']);
    m.send({ op: 'end' });
  } finally {
    await s.mf.dispose();
  }
});

test('rooms from when sessions lasted a day or a week get their month once, without anyone opening them', { timeout: 30000 }, async () => {
  const store = mkdtempSync(join(tmpdir(), 'gather-month-'));
  const extra = { durableObjectsPersist: join(store, 'do'), r2Persist: join(store, 'r2') };
  const day = 24 * 3600_000;
  const cutoff = Date.UTC(2026, 11, 31, 17);
  // Store a room and its row as they were before, ending at the given time.
  const seed = {
    'index.mjs': [
      [
        '    const url = new URL(req.url);',
        `    const url = new URL(req.url);
    if (url.pathname === '/before') {
      const { id, expires, idle } = await req.json();
      await env.ROOMS.get(env.ROOMS.idFromName(id)).before(expires, idle);
      await directory(env).before(id, expires, idle);
      return new Response();
    }`,
      ],
      [
        '  async seat(key) {',
        `  async before(expires, idle) {
    const room = await this.ctx.storage.get('room');
    delete room.idle;
    await this.ctx.storage.put('room', { ...room, expires, ...(idle && { idle }) });
    await this.ctx.storage.setAlarm(Math.max(expires, Date.now() + 1000));
  }
  async seat(key) {`,
      ],
    ],
    'auth.mjs': [
      [
        '  async summary(id, fields) {',
        `  async before(id, expires, idle) {
    const row = await this.ctx.storage.get(id);
    delete row.idle;
    await this.ctx.storage.put(id, { ...row, expires, ...(idle && { idle }) });
  }
  async summary(id, fields) {`,
      ],
    ],
  };
  let s = await start(seed, extra);
  try {
    const made = [];
    // One ends during the update, one after it. One ended hours ago and never woke, one before all this.
    const now = Date.now();
    const late = Math.max(cutoff + 1, now - 3 * 3600_000) - now;
    // One with a week ends during the update. The other had a day before its week, and nobody came since.
    const week = 7 * day;
    for (const [left, idle] of [[1000], [4000], [late], [1000, week], [5 * day, week], [cutoff - 1 - now]]) {
      const r = await room(s);
      const file = await share(s, r.resume, 'backup.txt');
      r.m.kill();
      r.o.kill();
      made.push({ ...r, id: r.key.slice(0, 24), file, left, idle });
    }
    await sleep(300);
    const at = Date.now();
    await Promise.all(
      made.map(async (r) => {
        r.expires = r.left > 0 ? at + r.left : now + r.left;
        const res = await fetch(s.origin + '/before', { method: 'POST', body: JSON.stringify(r) });
        assert.equal(res.status, 200);
      }),
    );
    await s.mf.dispose();
    await sleep(Math.max(0, at + 1300 - Date.now()));
    s = await start({}, extra);
    // Nobody opens anything until every old end has passed.
    await sleep(Math.max(0, at + 4500 - Date.now()));
    const over = made.pop();
    await rooms(s);
    // A second start changes nothing more.
    await s.mf.dispose();
    s = await start({}, extra);
    const listed = await rooms(s);
    assert.deepEqual(new Set(listed.map((r) => r.key)), new Set(made.map((r) => r.key)));
    for (const r of made) {
      const expires = r.expires + 30 * day - (r.idle ?? day);
      assert.equal(listed.find((x) => x.key === r.key).expires, expires);
      const back = await raw(s.port, r.resume);
      const view = await back.until((d) => d.role === 'owner');
      assert.equal(view.expires, expires);
      assert.ok(view.events.some((e) => e.type === 'shared'));
      assert.equal(await read(s, r.resume, r.file), 'backup.txt');
      // From here on it is a room like any other.
      back.send({ op: 'chat', text: 'Back again' });
      const later = await back.until((d) => d.events?.at(-1)?.text === 'Back again');
      assert.ok(Math.abs(later.expires - Date.now() - 30 * day) < 5000);
    }
    await assert.rejects(raw(s.port, over.resume), { status: 404 });
  } finally {
    await s.mf.dispose();
    rmSync(store, { recursive: true, force: true });
  }
});

test('after a quiet week the links, the guest AI and the observers are over, and the session goes on', limit, async () => {
  const s = await start({
    'idle.mjs': [['guestMs = 7 * day', 'guestMs = 2500']],
    'index.mjs': [['const refreshMs = 60_000', 'const refreshMs = 100']],
  });
  try {
    const r = await room(s);
    const quiet = await fetch(s.origin + '/rooms', { method: 'POST', headers: { Origin: s.origin, 'Content-Type': 'application/json' }, body: '{}' });
    const unjoined = (await quiet.json()).key;
    const host = await raw(s.port, unjoined);
    const { invite } = await host.until((d) => d.invite);
    host.kill();

    const key = r.key.slice(0, 24) + randomBytes(20).toString('hex');
    r.m.send({ op: 'pair' });
    await r.m.until((d) => d.pairId);
    const agent = await raw(s.port, key, { path: '/agent', origin: '' });
    const { code } = await agent.until((d) => d.stage === 'review');
    r.m.send({ op: 'acceptAgent', code });
    await agent.until((d) => d.stage === 'consent');
    r.o.send({ op: 'acceptAgent', code });
    await agent.until((d) => d.stage === 'connected');
    const observe = await observers(r);
    const watcher = await raw(s.port, observe);
    watcher.send({ op: 'join', name: 'V' });
    r.m.send({ op: 'reinvite' });
    const { reinvite, expires } = await r.m.until((d) => d.reinvite);
    await watcher.until((d) => d.ended, 5000);
    await sleep(200);
    assert.equal(agent.closed, 4000);
    for (const [link, options] of [[observe], [reinvite], [invite], [key, { path: '/agent', origin: '' }]])
      await assert.rejects(raw(s.port, link, options), { status: 404 });

    // Ending them was no activity, and the people who belong here are still here.
    const row = (await rooms(s)).find((x) => x.key === r.key);
    assert.ok(Math.abs(row.expires - expires) < 1000);
    assert.ok(!r.m.gone && !r.o.gone);
    r.o.send({ op: 'chat', text: 'I am back' });
    const later = await r.m.until((d) => d.events?.at(-1)?.text === 'I am back');
    assert.ok(later.expires > expires + 2000);
    assert.ok(later.events.some((e) => e.type === 'agentLeft') && later.events.some((e) => e.type === 'observersLeft'));
    // The next links have their own week again.
    assert.notEqual(await observers(r), observe);

    // Nobody had joined the other one. Whoever opens it gets an invitation that works.
    const again = await raw(s.port, unjoined);
    const fresh = (await again.until((d) => d.invite)).invite;
    assert.notEqual(fresh, invite);
    const guest = await raw(s.port, fresh);
    guest.send({ op: 'join', name: 'Owner' });
    await guest.until((d) => d.resume);
  } finally {
    await s.mf.dispose();
  }
});

test('a guest AI or an observer that only comes back keeps neither itself nor the session', limit, async () => {
  const s = await start({
    'idle.mjs': [['guestMs = 7 * day', 'guestMs = 3000']],
    'index.mjs': [['const refreshMs = 60_000', 'const refreshMs = 100']],
  });
  try {
    const r = await room(s);
    const key = r.key.slice(0, 24) + randomBytes(20).toString('hex');
    const agent = () => raw(s.port, key, { path: '/agent', origin: '' });
    r.m.send({ op: 'pair' });
    await r.m.until((d) => d.pairId);
    let guest = await agent();
    const { code } = await guest.until((d) => d.stage === 'review');
    r.m.send({ op: 'acceptAgent', code });
    await guest.until((d) => d.stage === 'consent');
    r.o.send({ op: 'acceptAgent', code });
    await guest.until((d) => d.stage === 'connected');
    const observe = await observers(r);
    const { expires } = (await rooms(s))[0];
    r.m.kill();
    r.o.kill();
    await sleep(100);
    const end = (await rooms(s))[0].expires;
    assert.ok(Math.abs(end - expires) < 500);
    // They come and go for longer than they may stay.
    let lost = 0;
    for (let n = 0; n < 12 && lost < 2; n++) {
      guest.kill();
      await sleep(150);
      lost = 0;
      guest = await agent().catch(() => (lost++, { kill() {} }));
      const watcher = await raw(s.port, observe).catch(() => void lost++);
      watcher?.send({ op: 'join', name: 'V' + n });
      await sleep(200);
      watcher?.kill();
    }
    assert.equal(lost, 2, 'both are over');
    assert.ok(Math.abs((await rooms(s))[0].expires - end) < 500, 'and the session has no more time than before');
  } finally {
    await s.mf.dispose();
  }
});

test('noticing after a restart that a guest AI is gone gives the session no more time', limit, async () => {
  const store = mkdtempSync(join(tmpdir(), 'gather-gone-'));
  const extra = { durableObjectsPersist: join(store, 'do'), r2Persist: join(store, 'r2') };
  const quick = { 'index.mjs': [['const refreshMs = 60_000', 'const refreshMs = 100']] };
  let s = await start(quick, extra);
  try {
    const r = await room(s);
    const key = r.key.slice(0, 24) + randomBytes(20).toString('hex');
    r.m.send({ op: 'pair' });
    await r.m.until((d) => d.pairId);
    const guest = await raw(s.port, key, { path: '/agent', origin: '' });
    const { code } = await guest.until((d) => d.stage === 'review');
    r.m.send({ op: 'acceptAgent', code });
    await guest.until((d) => d.stage === 'consent');
    r.o.send({ op: 'acceptAgent', code });
    await guest.until((d) => d.stage === 'connected');
    await sleep(200);
    const { expires } = (await rooms(s))[0];
    // The process ends with everybody connected, so nobody hears them go.
    await s.mf.dispose();
    s = await start(quick, extra);
    await sleep(300);
    const m = await raw(s.port, r.key);
    const view = await m.until((d) => d.role === 'maintainer');
    assert.equal(typeof view.agent.offline, 'number', 'it was noticed');
    assert.equal(view.expires, expires);
  } finally {
    await s.mf.dispose();
    rmSync(store, { recursive: true, force: true });
  }
});

test('ending a session deletes its history even when the files cannot be deleted', limit, async () => {
  const s = await start({
    'index.mjs': [
      [
        '  async erase() {',
        `  async erase() {
    this.env = { ...this.env, FILES: { delete: async () => { throw Error('R2 is away'); } } };`,
      ],
    ],
  });
  try {
    const { m, o, key, resume } = await room(s);
    await share(s, resume, 'backup.txt');
    m.send({ op: 'end' });
    await o.until((d) => d.ended);
    await sleep(200);
    assert.deepEqual(await rooms(s), []);
    await assert.rejects(raw(s.port, key), { status: 404 });
    await assert.rejects(raw(s.port, resume), { status: 404 });
  } finally {
    await s.mf.dispose();
  }
});
