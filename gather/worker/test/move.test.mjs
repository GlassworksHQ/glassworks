// Filing an open session under a frame, or under none again.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { device, raw, room, sleep, start } from './raw.mjs';

const limit = { timeout: 20000 };
const mirror = 'lululemon-mirror-1.1';
let w;
before(async () => (w = await start()));
after(() => w.mf.dispose());

const move = async (key, body, headers = {}, s = w) => {
  const res = await s.mf.dispatchFetch(s.origin + '/rooms/frame', {
    method: 'POST',
    headers: { Origin: s.origin, 'Content-Type': 'application/json', Authorization: 'Bearer ' + key, ...headers },
    body: JSON.stringify(typeof body === 'string' ? { frame: body } : body),
  });
  return { status: res.status, error: (await res.json().catch(() => null))?.error };
};
const workspace = async (s = w) => (await s.mf.dispatchFetch(s.origin + '/workspace')).json();
const row = async (key, s = w) => (await workspace(s)).rooms.find((r) => r.key === key);
async function other(device, title) {
  const res = await fetch(w.origin + '/rooms', {
    method: 'POST',
    headers: { Origin: w.origin, 'Content-Type': 'application/json' },
    body: JSON.stringify({ device, title }),
  });
  const { key } = await res.json();
  const m = await raw(w.port, key);
  const { invite } = await m.until((d) => d.invite);
  const o = await raw(w.port, invite);
  o.send({ op: 'join', name: 'Owner' });
  const { resume } = await o.until((d) => d.resume);
  await m.until((d) => d.joined);
  return { key, m, o, resume };
}
const moved = (d) => d.events?.at(-1)?.type === 'moved';
const end = ({ m, o }) => {
  m.send({ op: 'end' });
  m.kill();
  o.kill();
};

test('a session moves to a frame and back, and keeps everything people put in it', limit, async () => {
  const r = await other('Bathroom mirror', 'First look');
  const body = Buffer.from('notes');
  const shared = await fetch(w.origin + '/transfer/share', {
    method: 'PUT',
    headers: {
      Origin: w.origin,
      Authorization: 'Bearer ' + r.resume,
      'X-SHA256': createHash('sha256').update(body).digest('hex'),
      'X-Name': 'notes.txt',
    },
    body,
  });
  assert.equal(shared.status, 200);
  const file = (await shared.json()).id;
  r.o.send({ op: 'chat', text: 'It says 1.1 on the back' });
  await r.m.until((d) => d.events?.at(-1)?.text === 'It says 1.1 on the back');
  assert.deepEqual([(await row(r.key)).frame, (await row(r.key)).device], ['other', 'Bathroom mirror']);

  // Whatever else a request claims, the frame comes from the catalog.
  assert.equal((await move(r.key, { frame: mirror, name: 'Fake', kiln: '/fake', title: 'Fake' })).status, 200);
  const known = (await workspace()).frames.find((f) => f.id === mirror);
  for (const peer of [r.m, r.o]) {
    const now = await peer.until(moved);
    assert.deepEqual([now.frame.id, now.frame.name, now.frame.kiln], [mirror, known.name, known.kiln]);
    assert.ok(!now.frame.model && !now.frame.scripts);
    assert.deepEqual([now.title, now.typed], ['First look', 'Bathroom mirror']);
    assert.equal(now.events.at(-1).title, 'Moved to ' + known.name);
    assert.ok(now.events.some((e) => e.text === 'It says 1.1 on the back'));
    assert.deepEqual(now.files.map((f) => f.id), [file]);
  }
  const listed = await row(r.key);
  assert.deepEqual([listed.frame, listed.device, listed.title], [mirror, 'Bathroom mirror', 'First look']);
  assert.equal((await fetch(w.origin + '/seat', { headers: { Authorization: 'Bearer ' + r.resume } })).status, 204);

  // Moving it to where it is says nothing.
  assert.equal((await move(r.key, mirror)).status, 200);
  r.o.send({ op: 'chat', text: 'Still here' });
  const next = await r.m.until((d) => d.events?.at(-1)?.text === 'Still here');
  assert.equal(next.events.filter((e) => e.type === 'moved').length, 1);

  assert.equal((await move(r.key, 'other')).status, 200);
  assert.equal((await r.o.until(moved)).frame.name, 'Bathroom mirror');
  assert.equal((await row(r.key)).device, 'Bathroom mirror');
  end(r);
});

test('only a name somebody typed stays through moves, not the name of an earlier frame', limit, async () => {
  const names = async (r) => {
    const now = await r.o.until(moved);
    assert.equal((await row(r.key)).device, now.typed);
    return [now.frame.name, now.typed];
  };
  const catalog = (await workspace()).frames;
  const [s1, known] = ['aqara-s1-plus', mirror].map((id) => catalog.find((f) => f.id === id).name);
  const typed = await other('Bathroom mirror');
  const opened = await room(w);
  for (const [to, a, b] of [
    [mirror, [known, 'Bathroom mirror'], [known, undefined]],
    ['other', ['Bathroom mirror', 'Bathroom mirror'], [known, undefined]],
    ['aqara-s1-plus', [s1, 'Bathroom mirror'], [s1, undefined]],
  ]) {
    assert.equal((await move(typed.key, to)).status, 200);
    assert.deepEqual(await names(typed), a);
    assert.equal((await move(opened.key, to)).status, 200);
    assert.deepEqual(await names(opened), b);
  }
  end(typed);
  end(opened);
});

test('moving a session does not give it or its files more time', limit, async () => {
  const s = await start({ 'index.mjs': [['const refreshMs = 60_000', 'const refreshMs = 100']] });
  try {
    const r = await room(s);
    r.o.send({ op: 'chat', text: 'hello' });
    const said = (d) => d.events?.at(-1)?.text === 'hello';
    const { expires } = await r.m.until(said);
    await r.o.until(said);
    await sleep(400);
    const before = (await row(r.key, s)).expires;
    assert.ok(Math.abs(before - expires) < 200);
    assert.equal((await move(r.key, mirror, {}, s)).status, 200);
    for (const peer of [r.m, r.o]) assert.equal((await peer.until(moved)).expires, before);
    // Nothing later either: no timer is left to extend it.
    await sleep(400);
    assert.equal((await row(r.key, s)).expires, before);
    r.o.send({ op: 'chat', text: 'and now it counts' });
    assert.ok((await r.m.until((d) => d.events?.at(-1)?.text === 'and now it counts')).expires > before + 400);
  } finally {
    await s.mf.dispose();
  }
});

test('when the list cannot be reached, the same move again or the next change puts it right', limit, async () => {
  const s = await start({
    'auth.mjs': [
      [
        'async summary(id, fields) {',
        `async summary(id, fields) {
    globalThis.down ??= {};
    if (fields.frame === '${mirror}' && (down[id] = (down[id] ?? 0) + 1) <= 2) throw Error('The list is away');`,
      ],
    ],
  });
  try {
    for (const again of [true, false]) {
      const r = await room(s);
      const failed = await move(r.key, mirror, {}, s);
      assert.equal(failed.status, 503);
      assert.match(failed.error, /list doesn’t show it yet/);
      // The room did move, and nobody lost their connection over it.
      assert.equal((await r.o.until(moved)).frame.id, mirror);
      assert.equal((await row(r.key, s)).frame, 'aqara-s1-plus');
      if (again) {
        assert.equal((await move(r.key, mirror, {}, s)).status, 200);
        assert.equal((await row(r.key, s)).frame, mirror);
      }
      r.o.send({ op: 'chat', text: 'Still here' });
      const { events } = await r.m.until((d) => d.events?.at(-1)?.text === 'Still here');
      assert.equal(events.filter((e) => e.type === 'moved').length, 1);
      await sleep(100);
      assert.equal((await row(r.key, s)).frame, mirror);
      assert.ok(!r.m.gone && !r.o.gone);
    }
  } finally {
    await s.mf.dispose();
  }
});

test('after a restart, a device or Kiln that is gone holds no move up', limit, async () => {
  const store = mkdtempSync(join(tmpdir(), 'gather-move-'));
  const extra = { durableObjectsPersist: join(store, 'do'), r2Persist: join(store, 'r2') };
  let s = await start({}, extra);
  try {
    const withStep = await room(s);
    const say = async (peer, action, body) => {
      const message = device(action, body);
      peer.send(message);
      return (await peer.until((d) => d.ack === message.ack)).ok;
    };
    assert.ok(await say(withStep.o, 'attach'));
    assert.ok(await say(withStep.o, 'telemetry', { transports: { adb: true }, generation: 1 }));
    const step = { title: 'Look', explanation: 'Read the user id.', transport: 'adb', impact: 'read-only' };
    assert.ok(await say(withStep.m, 'propose', { ...step, commands: ['id'] }));
    const withKiln = await room(s);
    withKiln.o.send({ op: 'chat', text: 'kiln next' });
    const { kiln } = await withKiln.o.until((d) => d.kiln);
    const k = await raw(s.port, new URL(kiln).hash.slice(8), { origin: 'http://127.0.0.1:5174' });
    k.send({ op: 'progress', demo: true, frame: 'aqara-s1-plus', step: 'Install', state: 'Your turn', support: true });
    await withKiln.m.until((d) => d.progress);
    for (const { key } of [withStep, withKiln]) assert.equal((await move(key, mirror, {}, s)).status, 409);
    await s.mf.dispose();
    s = await start({}, extra);
    // Straight from the list, before anybody opens either room.
    for (const { key } of [withStep, withKiln]) {
      assert.deepEqual(await move(key, mirror, {}, s), { status: 200, error: undefined });
      assert.equal((await row(key, s)).frame, mirror);
    }
  } finally {
    await s.mf.dispose();
    rmSync(store, { recursive: true, force: true });
  }
});

test('a team frame can be chosen too, and never brings an installer', limit, async () => {
  const saved = await fetch(w.origin + '/workspace/frame', {
    method: 'POST',
    headers: { Origin: w.origin, 'Content-Type': 'application/json' },
    body: JSON.stringify({ id: 'example-panel', name: 'Example Panel' }),
  });
  assert.equal(saved.status, 200);
  const r = await other('Some panel');
  assert.equal((await move(r.key, 'example-panel')).status, 200);
  const { frame } = await r.o.until(moved);
  assert.deepEqual([frame.name, frame.kiln], ['Example Panel', null]);
  end(r);
});

test('only a maintainer of the room can move it, and only to a frame that exists', limit, async () => {
  const r = await other('Some panel');
  assert.equal((await move(r.resume, mirror)).status, 403);
  assert.equal((await move('0'.repeat(64), mirror)).status, 403);
  assert.equal((await move(r.key, mirror, { Origin: 'https://example.test' })).status, 404);
  assert.equal((await move(r.key, mirror, { 'Content-Type': 'text/plain' })).status, 404);
  for (const frame of ['nothing-here', '', null, { id: mirror }])
    assert.equal((await move(r.key, { frame })).status, 400);
  assert.equal((await row(r.key)).frame, 'other');
  end(r);
});

test('an open device step holds the session where it is until it is done or canceled', limit, async () => {
  const r = await other('Some panel');
  const say = async (peer, action, body) => {
    const message = device(action, body);
    peer.send(message);
    return (await peer.until((d) => d.ack === message.ack)).ok;
  };
  assert.ok(await say(r.o, 'attach'));
  assert.ok(await say(r.o, 'telemetry', { transports: { adb: true }, generation: 1 }));
  const step = { title: 'Look', explanation: 'Read the user id.', transport: 'adb', impact: 'read-only' };
  const propose = async () => {
    assert.ok(await say(r.m, 'propose', { ...step, commands: ['id'] }));
    return (await r.o.until((d) => d.device?.proposal?.status === 'pending')).device.proposal;
  };
  const refused = async () => {
    const { status, error } = await move(r.key, mirror);
    assert.equal(status, 409);
    assert.match(error, /device step is still open/);
  };
  const { id, frame } = await propose();
  assert.equal(frame, 'other');
  await refused();
  assert.ok(await say(r.o, 'decision', { id, decision: 'running' }));
  await refused();
  assert.ok(await say(r.o, 'decision', { id, decision: 'completed', results: [{}], output: 'uid=0' }));
  const { id: canceled } = await propose();
  await refused();
  assert.ok(await say(r.m, 'cancel', { id: canceled }));
  assert.equal((await move(r.key, mirror)).status, 200);
  // The device stays connected and the next step belongs to the new frame.
  const now = await r.o.until(moved);
  assert.deepEqual(now.device.connected, ['adb']);
  assert.equal((await propose()).frame, mirror);
  end(r);
});

test('a live install from Kiln is not cut off, and the next Kiln link is the new frame’s', limit, async () => {
  const r = await room(w);
  r.o.send({ op: 'chat', text: 'hello' });
  const { kiln } = await r.o.until((d) => d.kiln);
  const link = (url) => new URL(url).hash.slice(8);
  const options = { origin: 'http://127.0.0.1:5174' };
  const k = await raw(w.port, link(kiln), options);
  k.send({ op: 'progress', demo: true, frame: 'aqara-s1-plus', step: 'Install', state: 'Your turn', support: true });
  await r.m.until((d) => d.progress);
  const busy = await move(r.key, mirror);
  assert.equal(busy.status, 409);
  assert.match(busy.error, /sharing an install from Kiln/);
  k.kill();
  const free = (await r.o.until((d) => d.kiln && !d.progress)).kiln;
  assert.equal((await move(r.key, mirror)).status, 200);
  // The local demo only installs the S1 Plus, so there is no link now, and the old one is dead.
  assert.equal((await r.o.until(moved)).kiln, undefined);
  await assert.rejects(raw(w.port, link(free), options), { status: 404 });
  assert.equal((await move(r.key, 'aqara-s1-plus')).status, 200);
  const back = (await r.o.until(moved)).kiln;
  assert.ok(back && back !== free);
  end(r);
});

test('without a sign-in nothing moves', limit, async () => {
  const hosted = await start(
    {},
    {
      bindings: { GITHUB_CLIENT_ID: 'demo', GITHUB_CLIENT_SECRET: 'demo' },
      ratelimits: { ENTRY_LIMIT: { namespace_id: '2001', simple: { limit: 60, period: 60 } } },
    },
  );
  try {
    const origin = 'https://gather.glassworks.dev';
    const res = await hosted.mf.dispatchFetch(origin + '/rooms/frame', {
      method: 'POST',
      headers: { origin, 'Content-Type': 'application/json', Authorization: 'Bearer ' + '0'.repeat(64) },
      body: JSON.stringify({ frame: mirror }),
    });
    assert.equal(res.status, 401);
  } finally {
    await hosted.mf.dispose();
  }
});
