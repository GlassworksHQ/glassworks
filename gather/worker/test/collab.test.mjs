// Everything that makes a room last: complete history, more people, a way back in.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { Miniflare } from 'miniflare';
import { modules } from './modules.mjs';
import { fileName } from '../src/history.mjs';

const origin = 'http://127.0.0.1:8792';
const config = JSON.parse(readFileSync('wrangler.json'));
const mf = new Miniflare({
  modules: modules(config.main, {
    'index.mjs': [
      ["role === 'observer' ? 12 : 30", "role === 'observer' ? 12 : 3000"],
      ['room.phoneUntil = Date.now() + 600000', 'room.phoneUntil = Date.now() + 400'],
    ],
  }),
  r2Buckets: ['FILES'],
  compatibilityDate: config.compatibility_date,
  bindings: { LOCAL_DEMO: '1' },
  durableObjects: Object.fromEntries(
    config.durable_objects.bindings.map((b) => [b.name, { className: b.class_name, useSQLite: true }]),
  ),
  modulesRoot: '../../',
});
after(() => mf.dispose());
const limit = { timeout: 15000 };
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const create = async (body = {}) =>
  (
    await mf.dispatchFetch(origin + '/rooms', {
      method: 'POST',
      headers: { Origin: origin, 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })
  ).json();
const upgrade = (key, path = '/events') =>
  mf.dispatchFetch(origin + path, {
    headers: {
      ...(path === '/agent' ? {} : { Origin: origin }),
      Upgrade: 'websocket',
      'Sec-WebSocket-Protocol': 'gather, ' + key,
    },
  });
async function open(key, path) {
  const response = await upgrade(key, path);
  assert.equal(response.status, 101);
  const ws = response.webSocket;
  const seen = [];
  let cursor = 0,
    closed,
    wake = () => {};
  ws.addEventListener('message', (e) => {
    seen.push(JSON.parse(e.data));
    wake();
  });
  ws.addEventListener('close', (e) => {
    closed = e.code;
    wake();
  });
  ws.accept();
  return {
    seen,
    send: (b) => ws.send(JSON.stringify(b)),
    close: () => ws.close(1000, 'Done'),
    async until(check) {
      for (;;) {
        while (cursor < seen.length) {
          const data = seen[cursor++];
          if (check(data)) return data;
        }
        if (closed) throw Error('Closed ' + closed);
        await new Promise((resolve) => (wake = resolve));
      }
    },
    async ended() {
      while (!closed) await new Promise((resolve) => (wake = resolve));
      return closed;
    },
  };
}
async function room(body, name) {
  const { key } = await create(body);
  const m = await open(key);
  const { invite } = await m.until((d) => d.invite);
  const o = await open(invite);
  await o.until((d) => d.joined === false);
  o.send({ op: 'join', name });
  const { resume } = await o.until((d) => d.resume);
  await m.until((d) => d.joined);
  return { m, o, key, invite, owner: resume };
}
const said = (text) => (d) => d.events?.at(-1)?.text === text;
async function pages(peer) {
  const all = [];
  for (let before; ; ) {
    peer.send({ op: 'history', before });
    const { history } = await peer.until((d) => d.history);
    all.unshift(...history.events);
    if (!history.more) return all;
    before = history.events[0].seq;
  }
}

test('a long session keeps every message, and each role pages only its own audience', limit, async () => {
  const { m, o } = await room({}, 'Sam');
  for (let i = 0; i < 230; i++) m.send({ op: 'chat', text: 'step ' + i });
  m.send({ op: 'chat', channel: 'notes', text: 'team only' });
  m.send({ op: 'chat', channel: 'direct', text: 'between us' });
  await m.until(said('between us'));
  const snapshot = await o.until(said('between us'));
  assert.ok(snapshot.events.length <= 40);
  const own = await pages(o);
  assert.equal(own.filter((e) => /^step /.test(e.text)).length, 230);
  assert.deepEqual(
    own.map((e) => e.seq),
    [...new Set(own.map((e) => e.seq))].sort((a, b) => a - b),
  );
  assert.ok(own.some((e) => e.text === 'between us'));
  assert.ok(!own.some((e) => e.channel === 'notes'));
  assert.ok((await pages(m)).some((e) => e.text === 'team only'));
  m.send({ op: 'end' });
  await o.until((d) => d.ended);
});

test('a session for an unlisted device keeps its name and appears for the whole team', limit, async () => {
  const { key } = await create({ device: '  Smatek S8E <b>  ', title: 'First look' });
  const m = await open(key);
  const first = await m.until((d) => d.frame);
  assert.deepEqual([first.frame.id, first.frame.name, first.title], ['other', 'Smatek S8E <b>', 'First look']);
  const { rooms } = await (await mf.dispatchFetch(origin + '/workspace')).json();
  const row = rooms.find((r) => r.key === key);
  assert.deepEqual([row.device, row.title, row.login], ['Smatek S8E <b>', 'First look', 'Local maintainer']);
  m.send({ op: 'title', text: 'UART bring-up' });
  assert.equal((await m.until((d) => d.title === 'UART bring-up')).title, 'UART bring-up');
  m.send({ op: 'end' });
});

test('messages carry names, presence follows connections and a decline can explain itself', limit, async () => {
  const { m, o, key } = await room({}, 'Sam');
  o.send({ op: 'chat', text: 'Hello' });
  const hello = (await m.until(said('Hello'))).events.at(-1);
  assert.deepEqual([hello.role, hello.by], ['owner', 'Sam']);
  const second = await open(key);
  await o.until((d) => d.presence);
  m.send({ op: 'ask', check: 'physical', reason: 'Hold the reset button' });
  const { request } = await o.until((d) => d.request);
  o.send({ op: 'resolve', id: request.id, action: 'decline', text: 'No button on mine' });
  const declined = (await m.until((d) => d.events?.at(-1).status === 'Declined')).events.at(-1);
  assert.equal(declined.reason, 'No button on mine');
  o.close();
  const away = await m.until((d) => d.presence?.some((p) => p.role === 'owner' && !p.online));
  assert.equal(away.presence.find((p) => p.role === 'owner').name, 'Sam');
  second.close();
  m.send({ op: 'end' });
});

test('observers need the owner, see only the shared conversation and can be shown out', limit, async () => {
  const { m, o, key } = await room({}, 'Sam');
  m.send({ op: 'chat', channel: 'notes', text: 'secret note' });
  m.send({ op: 'chat', channel: 'direct', text: 'secret direct' });
  m.send({ op: 'ask', check: 'observers', reason: 'A frame author wants to follow along', chat: false });
  const { request } = await o.until((d) => d.request?.check === 'observers');
  m.send({ op: 'resolve', id: request.id, action: 'allow' });
  await m.until((d) => d.error);
  o.send({ op: 'resolve', id: request.id, action: 'allow' });
  const { observe } = await m.until((d) => d.observe);
  const w = await open(observe);
  const hello = await w.until((d) => d.role === 'observer');
  assert.equal(hello.joined, false);
  assert.equal(hello.events, undefined);
  w.send({ op: 'history' });
  await w.until((d) => d.error);
  w.send({ op: 'join', name: 'Alex' });
  const view = await w.until((d) => d.joined);
  assert.ok(!JSON.stringify(view).includes('secret'));
  assert.ok(!JSON.stringify(view).includes(key));
  assert.ok(!JSON.stringify(await pages(w)).includes('secret'));
  await o.until((d) => d.presence?.some((p) => p.role === 'observer' && p.name === 'Alex'));
  for (const op of [
    { op: 'chat', text: 'not allowed yet' },
    { op: 'end' },
    { op: 'ask', check: 'physical', reason: 'Try it' },
    { op: 'resolve', id: request.id, action: 'allow' },
    { op: 'device', action: 'attach', ack: randomUUID() },
    { op: 'reinvite' },
    { op: 'pair' },
  ]) {
    w.send(op);
    await w.until((d) => d.error);
  }
  o.send({ op: 'observers', chat: true });
  await w.until((d) => d.observers?.chat);
  w.send({ op: 'chat', text: 'Try the other cable' });
  const note = (await o.until(said('Try the other cable'))).events.at(-1);
  assert.deepEqual([note.role, note.by], ['observer', 'Alex']);
  w.send({ op: 'chat', channel: 'direct', text: 'psst' });
  await w.until((d) => d.error);
  o.send({ op: 'observers', off: true });
  await w.until((d) => d.ended);
  assert.equal((await upgrade(observe)).status, 404);
  m.send({ op: 'end' });
});

test('a phone shares the owner seat with a short, single-use link', limit, async () => {
  const { m, o } = await room({}, 'Sam');
  o.send({ op: 'phone' });
  const { phone } = await o.until((d) => d.phone);
  assert.ok(!m.seen.some((d) => JSON.stringify(d).includes(phone)));
  const p = await open(phone);
  assert.equal((await p.until((d) => d.via)).events, undefined);
  p.send({ op: 'chat', text: 'too early' });
  await p.until((d) => d.error);
  p.send({ op: 'join' });
  await p.until((d) => d.resume);
  p.send({ op: 'chat', text: 'From my phone' });
  await o.until(said('From my phone'));
  assert.equal((await upgrade(phone)).status, 404);
  o.send({ op: 'phone' });
  const late = (await o.until((d) => d.phone && d.phone !== phone)).phone;
  await delay(450);
  assert.equal((await upgrade(late)).status, 404);
  m.send({ op: 'end' });
});

test('a replacement invitation moves the owner seat and revokes the old browser', limit, async () => {
  const { m, o, owner } = await room({}, 'Sam');
  o.send({ op: 'reinvite' });
  await o.until((d) => d.error);
  o.send({ op: 'device', action: 'attach', ack: randomUUID() });
  await m.until((d) => d.device);
  m.send({ op: 'reinvite' });
  const { reinvite } = await m.until((d) => d.reinvite);
  // Issuing a link is visible, and changes nothing until it is used.
  assert.ok((await o.until((d) => d.events?.at(-1)?.type === 'reinvite')).device);
  const n = await open(reinvite);
  await n.until((d) => d.via === 'invite');
  n.send({ op: 'join' });
  const fresh = await n.until((d) => d.resume);
  assert.notEqual(fresh.resume, owner);
  assert.equal(fresh.device, null);
  assert.equal(await o.ended(), 4000);
  assert.equal((await upgrade(owner)).status, 404);
  assert.equal((await upgrade(reinvite)).status, 404);
  const seat = async (k) =>
    (await mf.dispatchFetch(origin + '/seat', { headers: { Authorization: 'Bearer ' + k } })).status;
  assert.deepEqual([await seat(owner), await seat(fresh.resume), await seat('0'.repeat(64))], [410, 204, 410]);
  assert.equal(fresh.ownerName, 'Sam');
  m.send({ op: 'end' });
});

test('a tab opened with a cancelled or expired owner link cannot join through a newer one', limit, async () => {
  const { m, o } = await room();
  m.send({ op: 'reinvite' });
  const old = await open((await m.until((d) => d.reinvite)).reinvite);
  await old.until((d) => d.via);
  m.send({ op: 'reinvite', cancel: true });
  await m.until((d) => d.joined && !d.reinvite);
  m.send({ op: 'reinvite' });
  const { reinvite } = await m.until((d) => d.reinvite);
  old.send({ op: 'join' });
  assert.equal(await old.ended(), 4000);
  assert.ok(!old.seen.some((d) => d.resume));
  const next = await open(reinvite);
  next.send({ op: 'join' });
  await next.until((d) => d.resume);
  next.send({ op: 'phone' });
  const slow = await open((await next.until((d) => d.phone)).phone);
  await slow.until((d) => d.via);
  await delay(450);
  slow.send({ op: 'join' });
  assert.equal(await slow.ended(), 4000);
  assert.ok(!slow.seen.some((d) => d.resume));
  assert.equal(await o.ended(), 4000);
  m.send({ op: 'end' });
});

test('a paired thread returns after a drop with its own key, never after a disconnect', limit, async () => {
  const { m, o, key } = await room();
  const secret = () => key.slice(0, 24) + randomUUID().replaceAll('-', '') + '12345678';
  const mine = secret();
  m.send({ op: 'pair' });
  await m.until((d) => d.pairId);
  let a = await open(mine, '/agent');
  const { code } = await a.until((d) => d.code);
  a.close();
  await m.until((d) => d.joined && !d.agent);
  assert.equal((await upgrade(mine, '/agent')).status, 404);
  m.send({ op: 'pair' });
  await m.until((d) => d.pairId);
  a = await open(mine, '/agent');
  const next = (await a.until((d) => d.code && d.code !== code)).code;
  m.send({ op: 'acceptAgent', code: next });
  await o.until((d) => d.agent?.stage === 'consent');
  o.send({ op: 'acceptAgent', code: next });
  await a.until((d) => d.stage === 'connected');
  a.close();
  await m.until((d) => d.agent?.offline);
  assert.equal((await upgrade(secret(), '/agent')).status, 404);
  o.send({ op: 'chat', text: 'Are you there?' });
  await m.until(said('Are you there?'));
  a = await open(mine, '/agent');
  assert.ok((await a.until((d) => d.stage === 'connected')).events.some((e) => e.text === 'Are you there?'));
  await m.until((d) => d.agent && !d.agent.offline);
  o.send({ op: 'detach' });
  await a.until((d) => d.ended);
  assert.equal((await upgrade(mine, '/agent')).status, 404);
  m.send({ op: 'end' });
});

test('anyone working on the session can share a file, observers and strangers cannot', limit, async () => {
  const { m, o, key, owner } = await room({}, 'Sam');
  const put = (who, bytes, name) =>
    mf.dispatchFetch(origin + '/transfer/share', {
      method: 'PUT',
      headers: {
        Origin: origin,
        Authorization: 'Bearer ' + who,
        'Content-Length': String(bytes.length),
        'X-SHA256': createHash('sha256').update(bytes).digest('hex'),
        'X-Name': encodeURIComponent(name),
      },
      body: bytes,
    });
  const log = new TextEncoder().encode('[    0.000000] Booting Linux');
  assert.equal((await put(owner, log, 'C:\\Users\\sam\\boot log.txt')).status, 200);
  const shared = await m.until((d) => d.files?.length);
  assert.deepEqual([shared.files[0].name, shared.files[0].by], ['boot log.txt', 'Sam']);
  assert.equal(shared.events.at(-1).requestId, shared.files[0].id);
  const png = new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10, 0, 0]);
  assert.equal((await put(key, png, 'pinout.png')).status, 200);
  const image = await o.until((d) => d.files?.length === 2);
  assert.deepEqual([image.files[1].image, image.files[1].by], [true, 'Local maintainer']);
  o.send({ op: 'ask' });
  m.send({ op: 'ask', check: 'observers', reason: 'Watching', chat: true });
  const { request } = await o.until((d) => d.request?.check === 'observers');
  o.send({ op: 'resolve', id: request.id, action: 'allow' });
  const { observe } = await o.until((d) => d.observe);
  assert.equal((await put(observe, log, 'x')).status, 404);
  const file = shared.files[0].id;
  const read = (who) =>
    mf.dispatchFetch(origin + '/artifacts/' + file, { headers: { Authorization: 'Bearer ' + who } });
  assert.equal((await read(observe)).status, 404);
  assert.equal((await read(owner)).status, 200);
  m.send({ op: 'end' });
});

test('file names cannot escape a folder, spoof a header or carry an address', () => {
  assert.equal(fileName('../../etc/passwd'), 'passwd');
  assert.equal(fileName('a"\r\nX-Evil: 1.txt'), 'a___X-Evil_ 1.txt');
  assert.equal(fileName('.bashrc'), 'bashrc');
  assert.equal(fileName('  '), 'file');
  assert.ok(!fileName('dump 192.0.2.10.log').includes('192.0.2.10'));
});

test('team frames persist without a room, gain PRs, and keep scripts when the id is on main', async () => {
  const save = (body) =>
    mf.dispatchFetch(origin + '/workspace/frame', {
      method: 'POST',
      headers: { Origin: origin, 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
  const list = async () => (await (await mf.dispatchFetch(origin + '/workspace')).json()).frames;
  const frame = {
    id: 'example-panel',
    name: 'Example Panel',
    body: { width: 230, height: 154, depth: 10, bezel: 7, radius: 6 },
    display: { width: 1280, height: 800 },
  };
  const entry = { title: 'Day 0', steps: ['model', 'port', 'usb'] };
  assert.equal((await save({ ...frame, scripts: [entry] })).status, 200);
  const draft = (await list()).find((f) => f.id === frame.id);
  assert.equal(draft.draft, true);
  assert.equal(draft.kiln, null);
  assert.equal(draft.pr, undefined);
  assert.equal(draft.scripts.length, 1);
  assert.equal((await save({ id: frame.id, name: frame.name, pr: 17 })).status, 200);
  const linked = (await list()).filter((f) => f.id === frame.id);
  assert.equal(linked.length, 1);
  assert.equal(linked[0].pr, 17);
  assert.equal(linked[0].body.depth, 10);
  assert.deepEqual(linked[0].display, frame.display);
  assert.deepEqual(linked[0].scripts, draft.scripts);
  const room = await create({ frame: frame.id });
  assert.ok(room.key);
  const known = (await list()).find((f) => f.id === 'generic-android');
  assert.ok(known.model.body.width);
  assert.equal(
    (await save({ id: known.id, name: 'Wrong name', scripts: [entry, { ...entry, title: known.scripts[0].title }] }))
      .status,
    200,
  );
  const merged = (await list()).find((f) => f.id === known.id);
  assert.equal(merged.name, known.name);
  assert.equal(merged.kiln, known.kiln);
  assert.equal(merged.scripts.length, 2);
  assert.ok(merged.scripts.some((s) => s.id === known.scripts[0].id));
  for (const bad of [{ id: '../bad' }, { kiln: '/other' }, { scripts: [{ ...entry, steps: ['unknown'] }] }, { pr: -1 }])
    assert.equal((await save({ ...frame, ...bad })).status, 400);
});
