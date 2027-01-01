// How long a private report stays: until nothing happened to it for a month. Real HTTP and SQLite, with a clock that can go ahead.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { start } from './raw.mjs';
import { idleMs } from '../src/idle.mjs';
import { around, network } from '../src/handoff-network.mjs';
import { atTime, longest, maxReports, renews, week } from '../public/kiln-report.mjs';

const kiln = 'http://127.0.0.1:5174';
const hour = 60 * 60_000,
  day = 24 * hour;
const workers = [];
after(() => Promise.all(workers.map((mf) => mf.dispose())));
const facts = { frame: 'sonoff-nspanel-pro-gen2', check: 'resourceTail', during: 'bootPrepare', loader: 'restored', copy: 'verified' };
const importObject = "import { DurableObject } from 'cloudflare:workers';";

/** Locally there is one sender, and no limit for it. */
const bySender = { 'handoff.mjs': [['isLocal ? undefined : sender(req)', 'sender(req)']] };

async function setup({ patch = {} } = {}) {
  const s = await start({
    ...patch,
    'inbox.mjs': [
      [importObject, importObject + 'globalThis.realNow ??= Date.now; Date.now = () => globalThis.realNow() + (globalThis.ahead ?? 0);\n'],
      ['  async alarm() {', '  async ring() { await this.alarm(); }\n  async peek(query, ...args) { return this.sql.exec(query, ...args).toArray(); }\n  async rings() { return this.ctx.storage.getAlarm(); }\n  async alarm() {'],
    ],
    'index.mjs': [
      [
        '    const url = new URL(req.url);',
        `    const url = new URL(req.url);
    if (url.pathname === '/test') {
      const { ahead, call, args = [] } = await req.json();
      if (ahead !== undefined) globalThis.ahead = ahead;
      return Response.json((await env.KILN_INBOX.get(env.KILN_INBOX.idFromName('private-v1'))[call](...args)) ?? null);
    }`,
      ],
    ],
  });
  workers.push(s.mf);
  let ahead = 0;
  const testing = (body) => s.mf.dispatchFetch(s.origin + '/test', { method: 'POST', body: JSON.stringify(body) });
  const send = (path, headers, body) =>
    s.mf.dispatchFetch(s.origin + path, { method: body ? 'POST' : 'GET', headers: { ...headers, ...(body && { 'Content-Type': 'application/json' }) }, body: body && JSON.stringify(body) });
  const team = (path = '', body, more) => send('/kiln-reports' + path, { origin: s.origin, 'X-Gather': 'inbox', ...more }, body);
  return {
    team,
    /** Time goes on, and the alarm rings as it would have. */
    async later(ms) {
      ahead += ms;
      await (await testing({ ahead, call: 'ring' })).json();
    },
    peek: async (...args) => (await testing({ call: 'peek', args })).json(),
    rings: async () => (await testing({ call: 'rings' })).json(),
    now: () => Date.now() + ahead,
    client() {
      const headers = { origin: kiln, Authorization: 'Bearer ' + randomBytes(32).toString('hex') };
      const owner = (body, more) => send('/kiln-reports/mine', { ...headers, ...more }, body);
      return { owner, create: (keep = 'month', more, from) => owner({ op: 'create', facts: { ...facts, ...more }, keep }, from) };
    },
  };
}
async function ok(r) {
  const response = await r;
  assert.ok(response.ok, 'Expected a good answer, got ' + response.status);
  return response.status === 204 ? undefined : response.json();
}
const near = (a, b) => assert.ok(Math.abs(a - b) < 20_000, `${a} and ${b} are ${a - b} ms apart`);

test('a report ends a month after its last activity, and looking through the inbox is none', async () => {
  const s = await setup(),
    c = s.client();
  const { id, created, expires } = await ok(c.create());
  assert.equal(expires - created, idleMs);
  // Our agents look every hour. A day at a time does here.
  for (let n = 0; n < 29; n++) {
    await s.later(day);
    await ok(s.team());
    assert.equal((await ok(s.team('/' + id))).expires, expires);
  }
  await s.later(day - hour);
  assert.equal((await ok(s.team())).length, 1);
  await s.later(hour + 1000);
  assert.equal((await ok(s.team())).length, 0);
  assert.equal((await s.team('/' + id)).status, 410);
  assert.equal((await c.owner()).status, 410);
  assert.deepEqual(await s.peek('SELECT * FROM reports'), []);
});

test('whatever its owner or we do with it gives it the month again, for as long as that goes on', async () => {
  const s = await setup(),
    c = s.client();
  const { id, created } = await ok(c.create());
  const sha = createHash('sha256').update('x').digest('hex');
  let asked;
  const ask = (kind, reference) => async () => (asked = (await ok(s.team('/' + id, { op: 'ask', kind, reference }))).request);
  for (const [name, act] of Object.entries({
    'opens the receipt': () => c.owner(),
    'changes the contact': () => c.owner({ op: 'contact', contact: 'octocat on GitHub' }),
    'we ask': ask('logo'),
    'has seen it': () => c.owner({ op: 'seen', at: asked.at }),
    answers: () => c.owner({ op: 'answer', request: asked.id, value: 'absent' }),
    'we ask again': ask('compare', sha),
    declines: () => c.owner({ op: 'decline', request: asked.id }),
    'we ask for the file': ask('boot'),
    'begins to send it': () => c.owner({ op: 'begin', request: asked.id, size: 4096, sha, consent: 'share-original' }),
    // The part that was sent is long gone, and the question has a new id since.
    'takes it back': async () => c.owner({ op: 'cancel', request: (await ok(s.team('/' + id))).request.id }),
    'we reply': () => s.team('/' + id, { op: 'reply', text: 'Fixed in the next version.' }),
  })) {
    await s.later(20 * day);
    const done = await act();
    assert.ok(done.ok ?? true, name);
    near((await ok(s.team('/' + id))).expires, s.now() + idleMs);
    assert.ok((await ok(s.team())).some((r) => r.id === id), name);
  }
  assert.ok(s.now() - created > 7 * idleMs);
  await s.later(idleMs + 30_000);
  assert.equal((await c.owner()).status, 410);
});

test('an open receipt asks all the time, and writes at most once an hour', async () => {
  const s = await setup(),
    c = s.client();
  const { id, expires } = await ok(c.create());
  const stored = async () => (await s.peek('SELECT expires, rowid FROM reports WHERE id = ?', id))[0];
  const first = await stored();
  for (let n = 0; n < 5; n++) {
    await s.later(11 * 60_000);
    assert.equal((await ok(c.owner())).expires, expires);
  }
  assert.deepEqual(await stored(), first);
  await s.later(6 * 60_000);
  const moved = await ok(c.owner());
  near(moved.expires, s.now() + idleMs);
  assert.equal((await stored()).expires, moved.expires);
  // What is refused is no activity.
  await s.later(2 * hour);
  assert.equal((await c.owner({ op: 'decline', request: 'x' })).status, 409);
  assert.equal((await c.owner({ op: 'contact', contact: '\u202e' })).status, 400);
  assert.equal((await stored()).expires, moved.expires);
});

test('a timer for a month from now waits that long, where a plain one would run at once', (t) => {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'] });
  const longestTimer = 2 ** 31 - 1;
  const plain = globalThis.setTimeout;
  const waits = [];
  t.mock.method(globalThis, 'setTimeout', (then, ms) => (waits.push(ms), plain(then, ms)));
  let ran = 0;
  atTime(Date.now() + idleMs, () => ran++);
  t.mock.timers.tick(longestTimer);
  assert.equal(ran, 0);
  t.mock.timers.tick(idleMs - longestTimer - 1);
  assert.equal(ran, 0);
  t.mock.timers.tick(1);
  assert.equal(ran, 1);
  assert.deepEqual(waits, [longestTimer, idleMs - longestTimer]);
  const stop = atTime(Date.now() + 2 * idleMs, () => ran++);
  t.mock.timers.tick(longestTimer);
  stop();
  t.mock.timers.tick(longestTimer);
  assert.equal(ran, 1);
});

test('a report from before keeps what it was promised', async () => {
  const s = await setup(),
    c = s.client(),
    old = s.client();
  const first = await ok(c.create('week'));
  const one = await ok(old.owner({ op: 'create', facts }));
  assert.deepEqual([first.expires - first.created, one.expires - one.created, renews(first), renews(one)], [week, day, false, false]);
  await s.later(20 * hour);
  assert.equal((await ok(c.owner())).expires, first.expires);
  assert.equal((await ok(old.owner())).expires, one.expires);
  await s.later(5 * day);
  assert.equal((await old.owner()).status, 410);
  await ok(c.owner({ op: 'contact', contact: 'octocat on GitHub' }));
  assert.equal((await ok(c.owner())).expires, first.expires);
  const { expires, created } = await ok(s.team('/' + first.id, { op: 'reply', text: 'Try another cable.' }));
  near(expires, s.now() + week);
  assert.ok(expires < created + longest);
  await s.later(week + 30_000);
  assert.equal((await c.owner()).status, 410);
  for (const keep of ['forever', 30, true, null]) assert.equal((await s.client().create(keep)).status, 400);
});

test('a receipt that says it was seen counts once an hour too, like one that is only open', async () => {
  const s = await setup(),
    c = s.client();
  const { id, expires } = await ok(c.create());
  for (let n = 0; n < 5; n++) {
    await s.later(11 * 60_000);
    assert.equal((await ok(c.owner({ op: 'seen', at: 1 }))).expires, expires);
  }
  await s.later(6 * 60_000);
  near((await ok(c.owner({ op: 'seen', at: 1 }))).expires, s.now() + idleMs);
  assert.ok(id);
});

test('one sender gets so many reports a day that the others always have room, and nothing of the address stays', async () => {
  const s = await setup({ patch: bySender });
  const from = (address, c = s.client()) => c.create('month', undefined, { 'CF-Connecting-IP': address });
  const first = s.client();
  for (let n = 0; n < 20; n++) await ok(from('2001:db8:1:2::' + n.toString(16), n ? undefined : first));
  assert.equal((await from('2001:db8:1:2:ffff::1')).status, 429, 'the same network');
  await ok(from('2001:db8:1:2::1', first), 'the same report again is no new one');
  await ok(from('2001:db8:1:3::1'));
  await ok(from('192.0.2.1'));
  const rows = await s.peek('SELECT * FROM senders');
  assert.equal(rows.length, 4, 'three networks, and the larger one around two of them');
  // Whole addresses: a hash can have "db8" in it too.
  const kept = JSON.stringify([rows, await s.peek('SELECT * FROM salts'), await s.peek('SELECT data FROM reports')]);
  for (const address of ['2001:db8:1', '192.0.2.1']) assert.ok(!kept.includes(address), address);
  await s.later(day);
  await ok(from('2001:db8:1:2::1'));
  assert.deepEqual([(await s.peek('SELECT * FROM senders')).length, (await s.peek('SELECT * FROM salts')).length], [2, 1]);
});

test('somebody with many networks gets no more than three of them would', async () => {
  const s = await setup({ patch: bySender });
  const from = (address) => s.client().create('month', undefined, { 'CF-Connecting-IP': address });
  for (let n = 0; n < 60; n++) await ok(from(`2001:db8:1:${(n % 6) + 1}::1`));
  assert.equal((await from('2001:db8:1:ff::1')).status, 429, 'a network that sent nothing yet');
  await ok(from('2001:db8:2:1::1'));
  await ok(from('192.0.2.1'));
  await s.later(day);
  await ok(from('2001:db8:1:ff::1'));
});

test('what is kept of a sender goes when the day is over, also when nothing else is due for a month', async () => {
  const s = await setup({ patch: bySender });
  const c = s.client();
  const { expires } = await ok(c.create('month', undefined, { 'CF-Connecting-IP': '192.0.2.1' }));
  const midnight = new Date(s.now()).setUTCHours(24, 0, 0, 0);
  const rings = await s.rings();
  assert.ok(rings >= midnight && rings <= midnight + 10 * 60_000, new Date(rings).toISOString());
  assert.equal((await s.peek('SELECT * FROM senders')).length, 1);
  await s.later(rings - s.now() + 1000);
  assert.deepEqual([await s.peek('SELECT * FROM senders'), await s.peek('SELECT * FROM salts')], [[], []]);
  assert.equal((await ok(c.owner())).expires >= expires, true, 'the report stays');
});

test('an IPv6 network counts as one sender, however its address is written', () => {
  for (const [address, same] of [
    ['192.0.2.1', '192.0.2.1'], ['::ffff:192.0.2.1', '192.0.2.1'], ['2001:0DB8:0001:0002:0003:0004:0005:0006', '2001:db8:1:2::/64'],
    ['2001:db8:1:2::9', '2001:db8:1:2::/64'], ['2001:db8::9', '2001:db8:0:0::/64'], ['::1', '0:0:0:0::/64'], [null, 'unknown'], ['', 'unknown'],
  ])
    assert.equal(network(address), same, address);
  assert.deepEqual(['2001:db8:1:2::9', '2001:db8::9', '192.0.2.1', null].map((address) => around(network(address))), ['2001:db8:1::/48', '2001:db8:0::/48', undefined, undefined]);
});

test('a maintainer can delete a report for good, and nobody’s agent can', async () => {
  const s = await setup({ patch: { 'handoff.mjs': [["const user = await principal(req, env);", "const user = { ...(await principal(req, env)), delegated: req.headers.get('X-Test-Agent') ?? undefined };"]] } });
  const c = s.client();
  const { id } = await ok(c.create());
  const agent = (body) => s.team('/' + id, body, { 'X-Test-Agent': 'x' });
  assert.equal((await agent({ op: 'delete' })).status, 403);
  await ok(agent({ op: 'reply', text: 'Hi' }));
  assert.equal((await s.team('/' + id, { op: 'delete', why: 'x' })).status, 400);
  assert.equal((await s.team('/' + id, { op: 'delete' })).status, 204);
  assert.equal((await c.owner()).status, 410);
  assert.equal((await c.create()).status, 410);
  assert.equal((await s.team('/' + id, { op: 'delete' })).status, 410);
  assert.deepEqual(await ok(s.team()), []);
});

test('a full inbox takes no more, and a deleted report makes room', async () => {
  const s = await setup({ patch: { '../public/kiln-report.mjs': [['maxReports = ' + maxReports, 'maxReports = 2']] } });
  const a = s.client(),
    c = s.client();
  await ok(a.create());
  await ok(s.client().create());
  assert.equal((await c.create()).status, 429);
  await ok(a.create(), 'the same report again is no new one');
  assert.equal((await a.owner({ op: 'delete' })).status, 204);
  await ok(c.create());
  assert.equal((await s.client().create()).status, 429, 'full again');
  // Its id stays for a day, not for the month it had, so a late retry can't bring it back.
  await s.later(20 * hour);
  assert.equal((await a.create()).status, 410);
  assert.equal((await s.peek('SELECT id FROM reports')).length, 3);
  await s.later(5 * hour);
  assert.equal((await s.peek('SELECT id FROM reports')).length, 2);
});

test('a full inbox of long reports can still be listed, and its alarm still rings', async () => {
  const s = await setup();
  const { id, ...one } = await ok(s.client().create());
  const messages = Array.from({ length: 4 }, (_, i) => ({ id: String(i), from: 'owner', at: i, text: 'x'.repeat(1200) }));
  const long = { ...one, keep: 'month', note: 'x'.repeat(4000), excerpt: 'x'.repeat(1600), messages };
  await s.peek(
    "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < ?) INSERT INTO reports SELECT printf('%032x', i), ?, json_set(?, '$.id', printf('%032x', i)) FROM n",
    maxReports - 1, one.expires, JSON.stringify(long),
  );
  const began = performance.now();
  await s.later(hour);
  assert.equal((await ok(s.team())).length, maxReports);
  assert.ok(performance.now() - began < 5000, 'took ' + (performance.now() - began) + ' ms');
  assert.equal((await s.client().create()).status, 429);
  await s.later(idleMs);
  assert.equal((await ok(s.team())).length, 0);
  assert.ok(id);
});
