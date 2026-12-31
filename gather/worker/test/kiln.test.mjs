// Kiln's connection to a room, on the hosted origins and on the local demo's.
import { test, after, before } from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { Miniflare, Response } from 'miniflare';
import { kilnRoutes } from '../src/kiln.mjs';

const gather = 'https://gather.glassworks.dev';
const kiln = 'https://kiln.glassworks.dev';
const localGather = 'http://127.0.0.1:8792';
const localKiln = 'http://127.0.0.1:5174';
const config = JSON.parse(readFileSync('wrangler.json'));
const base = {
  modules: true,
  scriptPath: config.main,
  compatibilityDate: config.compatibility_date,
  modulesRoot: '../../',
  modulesRules: [{ type: 'ESModule', include: ['**/*.mjs'] }],
  durableObjects: Object.fromEntries(
    config.durable_objects.bindings.map((b) => [b.name, { className: b.class_name, useSQLite: true }]),
  ),
};
const frames = {
  'aqara-s1-plus': { kiln: '/aqara-s1-plus' },
  'generic-android': { kiln: '/android' },
  'google-pixel-tablet': { kind: 'tested', base: 'generic-android' },
  'planned-panel': {},
};
const hosted = new Miniflare({
  ...base,
  ratelimits: { ENTRY_LIMIT: { namespace_id: '2001', simple: { limit: 1000, period: 60 } } },
  bindings: { GITHUB_CLIENT_ID: randomUUID(), GITHUB_CLIENT_SECRET: randomUUID() },
  outboundService: async (req) => {
    const url = new URL(req.url);
    if (url.pathname === '/login/oauth/access_token') return Response.json({ access_token: randomUUID() });
    if (url.pathname === '/user') return Response.json({ id: 7, login: 'demo' });
    if (url.pathname.endsWith('/permission')) return Response.json({ role_name: 'maintain', user: { id: 7 } });
    if (url.pathname.endsWith('/git/ref/heads/main')) return Response.json({ object: { sha: 'a'.repeat(40) } });
    if (url.pathname.endsWith('/contents/frames'))
      return Response.json(Object.keys(frames).map((name) => ({ name, type: 'dir' })));
    const id = /\/frames\/([^/]+)\/design\/frame\.json$/.exec(url.pathname)?.[1];
    if (frames[id]) return Response.json({ id, name: 'Test ' + id, status: 'alpha', ...frames[id] });
    throw Error('Unexpected network request');
  },
});
const demo = new Miniflare({ ...base, r2Buckets: ['FILES'], bindings: { LOCAL_DEMO: '1' } });
after(() => Promise.all([hosted.dispose(), demo.dispose()]));

const upgrade = (key, from, mf = hosted, cookie = '') =>
  mf.dispatchFetch((mf === hosted ? gather : localGather) + '/events', {
    headers: { Origin: from, cookie, Upgrade: 'websocket', 'Sec-WebSocket-Protocol': 'gather, ' + key },
  });
async function open(key, from, mf, cookie) {
  const response = await upgrade(key, from, mf, cookie);
  assert.equal(response.status, 101);
  const ws = response.webSocket;
  const all = [];
  const waiting = new Set();
  const settle = () => {
    for (const w of waiting) w();
  };
  let code;
  ws.addEventListener('message', (e) => {
    all.push(JSON.parse(e.data));
    settle();
  });
  ws.addEventListener('close', (e) => {
    code = e.code;
    settle();
  });
  ws.accept();
  const wait = (read) =>
    new Promise((resolve) => {
      const look = () => {
        const found = read();
        if (found !== undefined) {
          waiting.delete(look);
          resolve(found);
        }
      };
      waiting.add(look);
      look();
    });
  let read = 0;
  return {
    all,
    send: (b) => ws.send(typeof b === 'string' ? b : JSON.stringify(b)),
    close: () => ws.close(1000, 'Done'),
    /** The next packet that passes, after any already returned. */
    until: (test) =>
      wait(() => {
        while (read < all.length) if (test(all[read++])) return all[read - 1];
        return undefined;
      }),
    closed: () => wait(() => code),
  };
}

let cookie;
before(async () => {
  const start = await hosted.dispatchFetch(gather + '/auth/login', { redirect: 'manual' });
  const state = new URL(start.headers.get('location')).searchParams.get('state');
  const done = await hosted.dispatchFetch(gather + '/auth/callback?code=demo&state=' + state, {
    redirect: 'manual',
    headers: { cookie: start.headers.get('set-cookie').split(';')[0] },
  });
  cookie = /__Host-gather=[\w-]{43}/.exec(done.headers.get('set-cookie'))[0];
  // the first answer is the bundled catalog, the test's own follows
  for (;;) {
    const health = await (await hosted.dispatchFetch(gather + '/health')).json();
    if (health.source === 'github') break;
  }
});

/** A joined room: the maintainer (m), the owner (o), and the owner's Kiln link, if there is one. */
async function room(frame = 'aqara-s1-plus', mf = hosted) {
  const at = mf === hosted ? gather : localGather;
  const res = await mf.dispatchFetch(at + '/rooms', {
    method: 'POST',
    headers: { Origin: at, cookie, 'Content-Type': 'application/json' },
    body: JSON.stringify({ frame }),
  });
  const { key } = await res.json();
  const m = await open(key, at, mf, cookie);
  const { invite } = await m.until((d) => d.invite);
  const o = await open(invite, at, mf);
  o.send({ op: 'join' });
  const { kiln: link } = await o.until((d) => d.joined);
  await m.until((d) => d.joined);
  return { m, o, key, link, credential: link && new URL(link).hash.slice(8) };
}
const said = { op: 'share', frame: 'aqara-s1-plus', step: 'Install', state: 'In progress' };
const timeout = { timeout: 15000 };
const progressEvents = (d) => d.events.filter((e) => e.type === 'progress');

test('the link opens the frame where Kiln installs it, and tested devices stay out of the Gather catalog', timeout, async () => {
  for (const [frame, path] of [
    ['aqara-s1-plus', '/aqara-s1-plus'],
    ['generic-android', '/android'],
  ]) {
    const { m, link } = await room(frame);
    const url = new URL(link);
    assert.equal(url.origin + url.pathname + url.search, kiln + path);
    assert.match(url.hash, /^#gather=[0-9a-f]{64}$/);
    assert.equal(
      m.all.some((d) => d.kiln),
      false,
    );
    m.send({ op: 'end' });
  }
  const workspace = await (await hosted.dispatchFetch(gather + '/workspace', { headers: { cookie } })).json();
  assert.equal(
    workspace.frames.some((f) => f.id === 'google-pixel-tablet'),
    false,
  );
  const { m, link } = await room('planned-panel');
  assert.equal(link, undefined);
  m.send({ op: 'end' });
});

test("the routes are the repository's own: every frame Kiln installs, and no path from bad data", () => {
  const route = kilnRoutes([
    { id: 'a', kiln: '/a' },
    { id: 'b', kiln: '//example.com' },
    { id: 'c', kiln: '/x#gather=1' },
    { id: 'd', kind: 'tested', base: 'a' },
    { id: 'e', base: 'a' },
  ]);
  assert.deepEqual(
    ['a', 'b', 'c', 'd', 'e', 'custom'].map((id) => route({ id, kind: id === 'd' ? 'tested' : 'frame', base: 'a' })),
    ['/a', null, null, '/a', null, null],
  );
});

test('hosted rooms take the hosted Kiln only, and a Kiln key opens nothing else', timeout, async () => {
  const { m, key, credential } = await room();
  for (const from of [
    localKiln,
    gather,
    'https://example.com',
    'https://kiln.glassworks.dev.example.com',
    'http://kiln.glassworks.dev',
    'null',
  ])
    assert.equal((await upgrade(credential, from)).status, 404, from);
  assert.equal((await upgrade(credential.slice(0, 24) + 'f'.repeat(40), kiln)).status, 404);
  assert.equal((await upgrade('f'.repeat(64), kiln)).status, 404);
  assert.equal((await upgrade(key, kiln, hosted, cookie)).status, 404);
  const k = await open(credential, kiln);
  k.send(said);
  await m.until((d) => d.progress);
  m.send({ op: 'end' });
  assert.equal(await k.closed(), 4000);
});

test('local rooms take the local Kiln only', timeout, async () => {
  const { m, link, credential } = await room('aqara-s1-plus', demo);
  assert.match(link, /^http:\/\/127\.0\.0\.1:5174\/aqara-s1-plus\?demo=app#gather=/);
  assert.equal((await upgrade(credential, kiln, demo)).status, 404);
  const k = await open(credential, localKiln, demo);
  k.send(said);
  assert.equal((await m.until((d) => d.progress)).progress.step, 'Install');
  m.send({ op: 'end' });
  const other = await room('generic-android', demo);
  assert.equal(other.link, undefined);
  other.m.send({ op: 'end' });
});

test('a used link is refused, the tab that used it comes back with its own key', timeout, async () => {
  const { m, o, credential } = await room();
  const k = await open(credential, kiln);
  assert.equal((await upgrade(credential, kiln)).status, 404);
  k.send(said);
  const { resume } = await k.until((d) => d.resume);
  assert.match(resume, /^[0-9a-f]{64}$/);
  assert.notEqual(resume, credential);
  assert.equal((await upgrade(resume, gather)).status, 404);
  const shared = await m.until((d) => d.progress);
  assert.deepEqual([shared.kilnSharing.sharing, progressEvents(shared).length], [true, 1]);
  assert.ok(!JSON.stringify([m.all, o.all]).includes(resume));

  // a reload: the socket goes, the room keeps the last step and says it isn't live
  k.close();
  const away = await m.until((d) => d.kilnSharing && !d.kilnSharing.sharing);
  assert.equal(away.progress, undefined);
  assert.equal(away.kilnSharing.step, 'Install');
  assert.equal((await upgrade(credential, kiln)).status, 404);
  const again = await open(resume, kiln);
  again.send(said);
  assert.equal((await again.until((d) => d.resume)).resume, resume);
  const back = await m.until((d) => d.progress);
  assert.equal(back.kilnSharing.sharing, true);
  // neither the reload nor the same step is news
  assert.equal(back.events.length, shared.events.length);

  // it takes over from its own socket that the network left hanging
  const taken = await open(resume, kiln);
  assert.equal(await again.closed(), 4001);
  taken.send({ ...said, step: 'Set up' });
  assert.equal((await m.until((d) => d.progress?.step === 'Set up')).kilnSharing.sharing, true);
  m.send({ op: 'end' });
});

test('Stop sharing ends the key, says so once, and leaves a new link', timeout, async () => {
  const { m, o, credential } = await room();
  const k = await open(credential, kiln);
  k.send(said);
  const { resume } = await k.until((d) => d.resume);
  await o.until((d) => d.progress);
  k.send({ op: 'stop' });
  const stopped = await o.until((d) => d.events.at(-1).type === 'paused');
  assert.equal(stopped.progress, undefined);
  assert.equal(stopped.kilnSharing, null);
  assert.equal(await k.closed(), 1000);
  assert.equal((await upgrade(resume, kiln)).status, 404);
  const fresh = new URL(stopped.kiln).hash.slice(8);
  assert.notEqual(fresh, credential);
  const next = await open(fresh, kiln);
  next.send(said);
  assert.notEqual((await next.until((d) => d.resume)).resume, resume);
  m.send({ op: 'end' });
});

test('a new link replaces an old tab that never came back', timeout, async () => {
  const { m, o, credential } = await room();
  const old = await open(credential, kiln);
  old.send(said);
  const { resume } = await old.until((d) => d.resume);
  old.close();
  const away = await o.until((d) => d.kilnSharing && !d.kilnSharing.sharing);
  const k = await open(new URL(away.kiln).hash.slice(8), kiln);
  assert.equal((await upgrade(resume, kiln)).status, 404);
  k.send(said);
  await k.until((d) => d.resume);
  m.send({ op: 'end' });
});

test('another frame is refused, and closes the connection', timeout, async () => {
  const { m, o, credential } = await room();
  const k = await open(credential, kiln);
  k.send({ ...said, frame: 'shelly-wall-display-xl' });
  assert.equal(await k.closed(), 4003);
  const after = await o.until((d) => d.kiln && new URL(d.kiln).hash.slice(8) !== credential);
  assert.equal(after.progress, undefined);
  assert.equal(
    after.events.some((e) => e.type === 'progress'),
    false,
  );
  m.send({ op: 'end' });
});

test('every field is checked, and an unknown one never reaches the room', timeout, async () => {
  const { m, credential } = await room();
  const k = await open(credential, kiln);
  const bad = [
    { step: '' },
    { step: 'x'.repeat(61) },
    { step: '192.0.2.4' },
    { step: 'homeassistant.local' },
    { step: 'aa:bb:cc:dd:ee:ff' },
    { step: { a: 1 } },
    { state: 'Broken: raw error' },
    { state: undefined },
    { phase: 'http://192.0.2.4' },
    { phase: 7 },
    { percent: -1 },
    { percent: 101 },
    { percent: 1.5 },
    { percent: '50' },
    { at: 1 },
    { at: 0, total: 5 },
    { at: 6, total: 5 },
    { at: 1, total: 41 },
    { usb: 'serial 1234' },
    { lines: 'boot saved, 32 MiB' },
    { lines: ['token=private'] },
    { lines: ['boot saved, 32 MiB', 'boot saved, 32 MiB\nwifi: Example'] },
    { lines: Array(21).fill('boot saved, 32 MiB') },
  ];
  // under the thirty in ten seconds that would close it
  assert.ok(bad.length < 28);
  for (const fields of bad) {
    k.send({ ...said, ...fields });
    await k.until((d) => d.error);
  }
  k.send({
    ...said,
    percent: 40,
    phase: 'backup',
    at: 3,
    total: 5,
    usb: 'attached',
    lines: ['12:00:00 boot saved, 32 MiB'],
    serial: 'not exported',
    error: 'not exported',
    support: true,
    adb: true,
  });
  const { progress } = await m.until((d) => d.progress);
  assert.deepEqual(progress, {
    step: 'Install',
    state: 'In progress',
    phase: 'backup',
    percent: 40,
    at: 3,
    total: 5,
    usb: 'attached',
    lines: ['12:00:00 boot saved, 32 MiB'],
  });
  assert.ok(!JSON.stringify(m.all).includes('not exported'));
  m.send({ op: 'end' });
});

test('percent, USB and lines update the room, only a step or a state is history', timeout, async () => {
  const { m, credential } = await room();
  const k = await open(credential, kiln);
  for (const percent of [1, 2, 3, 4]) k.send({ ...said, percent, usb: percent % 2 ? 'attached' : 'detached' });
  assert.equal(progressEvents(await m.until((d) => d.progress?.percent === 4)).length, 1);
  k.send({ ...said, state: 'Your turn', percent: 4 });
  assert.equal(progressEvents(await m.until((d) => d.progress?.state === 'Your turn')).length, 2);
  k.send({ ...said, step: 'Done', state: 'Complete' });
  const done = progressEvents(await m.until((d) => d.progress?.step === 'Done'));
  assert.deepEqual(
    done.map(({ step, state }) => [step, state]),
    [
      ['Install', 'In progress'],
      ['Install', 'Your turn'],
      ['Done', 'Complete'],
    ],
  );
  m.send({ op: 'end' });
});

test('too many messages closes the connection, and the tab can come back', timeout, async () => {
  const { m, credential } = await room();
  const k = await open(credential, kiln);
  for (let i = 0; i < 40; i++) k.send({ ...said, percent: i });
  assert.equal(await k.closed(), 4008);
  const { resume } = await k.until((d) => d.resume);
  const again = await open(resume, kiln);
  again.send({ ...said, percent: 50 });
  await m.until((d) => d.progress?.percent === 50);
  m.send({ op: 'end' });
});

test('a hosted room never asks Kiln for anything, whoever tries', timeout, async () => {
  const { m, o, credential } = await room();
  const k = await open(credential, kiln);
  // the local demo's way in is refused here
  k.send({
    op: 'progress',
    demo: true,
    frame: 'aqara-s1-plus',
    step: 'Install',
    state: 'Your turn',
    support: true,
    adb: true,
    busy: false,
  });
  await k.until((d) => d.error);
  k.send(said);
  await m.until((d) => d.progress);
  for (const check of ['startup', 'screen']) {
    m.send({ op: 'request', check });
    await m.until((d) => d.error);
  }
  // people can still ask each other: that's between the room's own tabs
  m.send({ op: 'ask', check: 'physical', reason: 'Is the light on?' });
  const { request } = await o.until((d) => d.request);
  o.send({ op: 'resolve', id: request.id, action: 'answer', text: 'Yes' });
  o.send({ op: 'chat', text: 'hello' });
  await m.until((d) => d.events.at(-1).text === 'hello');
  k.send({ op: 'approve', id: randomUUID() });
  await k.until((d) => d.error);
  assert.deepEqual(
    k.all.filter((d) => !d.error).map((d) => Object.keys(d)),
    [['resume']],
  );
  m.send({ op: 'end' });
});
