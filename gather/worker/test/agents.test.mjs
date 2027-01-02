// A maintainer's coding agent has the maintainer's access, but the room always knows which of the two it was.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join as path } from 'node:path';
import { device, raw, room, sleep, start } from './raw.mjs';

const limit = { timeout: 20000 };
let w, secret;
before(async () => {
  w = await start();
  secret = await grant(w);
});
after(() => w.mf.dispose());

// What gather_access does, and the maintainer's click in the browser.
async function grant(s) {
  const key = randomBytes(32).toString('hex');
  const access = (headers, body) =>
    s.mf.dispatchFetch(s.origin + '/maintainer-access', { method: 'POST', headers, body: body && JSON.stringify(body) });
  const { id } = await (await access({ 'X-Gather-Agent': key })).json();
  const headers = { Origin: s.origin, 'Content-Type': 'application/json', 'X-Gather': 'access' };
  assert.equal((await access(headers, { op: 'authorize', id })).status, 200);
  return key;
}
const join = (seat) => raw(w.port, seat + ', delegate.' + secret, { path: '/maintainer-events', origin: '' });
const said = (text) => (d) => d.events?.at(-1)?.text === text;
const boss = 'Local maintainer';
const agent = { by: boss + ' (agent)', agentOf: boss };
const who = ({ by, agentOf }) => ({ by, agentOf });
const person = { by: boss, agentOf: undefined };

test('the server says who is an agent from its grant, whatever a message claims', limit, async () => {
  const r = await room(w);
  const a = await join(r.key);
  const { people } = await a.until((d) => d.role === 'maintainer');
  const seated = Object.fromEntries(people.map((p) => [p.name, p.agentOf]));
  assert.deepEqual([seated[boss], seated[agent.by]], [undefined, boss]);
  const last = async (text) => who((await r.o.until(said(text))).events.at(-1));
  // Neither side can pass itself off as the other.
  r.m.send({ op: 'chat', text: 'from the person', agentOf: 'somebody', by: agent.by });
  assert.deepEqual(await last('from the person'), person);
  a.send({ op: 'chat', text: 'from the agent', agentOf: null, by: boss });
  assert.deepEqual(await last('from the agent'), agent);
  r.o.send({ op: 'chat', text: 'from the owner', agentOf: boss, by: agent.by });
  assert.equal((await last('from the owner')).agentOf, undefined);

  a.send({ op: 'ask', check: 'physical', reason: 'Look at the screen' });
  const { request, events } = await r.o.until((d) => d.request);
  assert.deepEqual([who(request), who(events.at(-1))], [agent, agent]);
  r.m.send({ op: 'resolve', id: request.id, action: 'cancel' });
  await r.o.until((d) => d.request === null);

  const say = async (peer, action, body) => {
    const message = device(action, body);
    peer.send(message);
    return (await peer.until((d) => d.ack === message.ack)).ok;
  };
  assert.ok(await say(r.o, 'attach'));
  assert.ok(await say(r.o, 'telemetry', { transports: { adb: true }, generation: 1 }));
  const step = { title: 'Look', explanation: 'Read the user id.', transport: 'adb', impact: 'read-only', commands: ['id'] };
  assert.ok(await say(a, 'propose', { ...step, agentOf: 'somebody' }));
  const asked = await r.o.until((d) => d.device?.proposal);
  assert.deepEqual([asked.device.proposal.agentOf, asked.events.at(-1).agentOf], [boss, boss]);
  assert.ok(await say(r.m, 'cancel', { id: asked.device.proposal.id }));
  assert.ok(await say(r.m, 'propose', { ...step, agentOf: 'somebody' }));
  assert.equal((await r.o.until((d) => d.device?.proposal)).device.proposal.agentOf, undefined);

  for (const [headers, sender] of [[{ 'X-Gather-Agent': secret }, agent], [{ Origin: w.origin }, person]]) {
    const body = Buffer.from('log ' + sender.by);
    const res = await w.mf.dispatchFetch(w.origin + '/transfer/share', {
      method: 'PUT',
      headers: {
        ...headers,
        Authorization: 'Bearer ' + r.key,
        'Content-Length': String(body.length),
        'X-SHA256': createHash('sha256').update(body).digest('hex'),
        'X-Name': 'log.txt',
      },
      body,
    });
    const { id } = await res.json();
    const view = await r.o.until((d) => d.files?.some((f) => f.id === id));
    assert.deepEqual([who(view.files.at(-1)), who(view.events.at(-1))], [sender, sender]);
  }
  r.m.send({ op: 'end' });
});

test('a session an agent opened says so in the list', limit, async () => {
  const headers = { 'X-Gather-Agent': secret, 'Content-Type': 'application/json' };
  const body = JSON.stringify({ device: 'Example panel' });
  const { key } = await (await w.mf.dispatchFetch(w.origin + '/rooms', { method: 'POST', headers, body })).json();
  const mine = await room(w);
  const { rooms } = await (await w.mf.dispatchFetch(w.origin + '/workspace')).json();
  assert.deepEqual([key, mine.key].map((k) => rooms.find((r) => r.key === k).agentOf), [boss, undefined]);
});

const guest = async (r, s = w) => {
  const key = r.key.slice(0, 24) + randomBytes(20).toString('hex');
  r.m.send({ op: 'pair' });
  await r.m.until((d) => d.pairId);
  const g = await raw(s.port, key, { path: '/agent', origin: '' });
  const { code } = await g.until((d) => d.stage === 'review');
  r.m.send({ op: 'acceptAgent', code });
  await g.until((d) => d.stage === 'consent');
  r.o.send({ op: 'acceptAgent', code });
  await g.until((d) => d.stage === 'connected');
  return g;
};
const watcher = async (r) => {
  r.m.send({ op: 'ask', check: 'observers', reason: 'A friend' });
  const { request } = await r.o.until((d) => d.request?.check === 'observers');
  r.o.send({ op: 'resolve', id: request.id, action: 'allow' });
  const v = await raw(w.port, (await r.m.until((d) => d.observe)).observe);
  v.send({ op: 'join', name: 'Alex' });
  await v.until((d) => d.joined);
  return v;
};
const history = async (peer) => {
  const ack = crypto.randomUUID();
  peer.send({ op: 'history', ack });
  return (await peer.until((d) => d.history)).history.events;
};

test('private messages reach the owner and maintainers, and no agent hears that there are any', limit, async () => {
  const r = await room(w);
  // One was there before any agent came, and stays closed to them too.
  r.o.send({ op: 'chat', channel: 'direct', text: 'secret, stored earlier' });
  await r.m.until(said('secret, stored earlier'));
  const peers = { agent: await join(r.key), guest: await guest(r), observer: await watcher(r) };
  await peers.agent.until((d) => d.events);
  await sleep(300);
  for (const p of Object.values(peers)) p.inbox.length = 0;
  r.m.send({ op: 'chat', channel: 'direct', text: 'secret from the maintainer' });
  await r.o.until(said('secret from the maintainer'));
  r.o.send({ op: 'chat', channel: 'direct', text: 'secret from the owner' });
  await r.m.until(said('secret from the owner'));
  await sleep(300);
  // Not even an update without the message.
  for (const [name, p] of Object.entries(peers)) assert.deepEqual(p.inbox, [], name);

  r.m.send({ op: 'chat', text: 'for everyone' });
  for (const [name, p] of Object.entries(peers)) {
    const view = await p.until(said('for everyone'));
    assert.ok(!/secret|"direct"/.test(JSON.stringify([view, await history(p)])), name);
  }
  // A new connection gets no more than an old one.
  const again = await (await join(r.key)).until((d) => d.events);
  assert.ok(!/secret|"direct"/.test(JSON.stringify(again)));
  const list = await w.mf.dispatchFetch(w.origin + '/workspace', { headers: { 'X-Gather-Agent': secret } });
  assert.ok(!/secret|"direct"/.test(await list.text()));

  // The person who authorized the agent shares its login, and keeps full access. So does the owner.
  for (const p of [r.m, r.o, await raw(w.port, r.key), await raw(w.port, r.resume)]) {
    const mine = (await history(p)).filter((e) => e.channel === 'direct').map((e) => e.text);
    assert.deepEqual(mine, ['secret, stored earlier', 'secret from the maintainer', 'secret from the owner']);
  }
  r.m.send({ op: 'end' });
});

test('no agent can write a private message, and it is told so', limit, async () => {
  const r = await room(w);
  const count = async () => (await history(r.o)).length;
  const peers = [await join(r.key), await guest(r)];
  const before = await count();
  for (const p of peers) {
    const ack = crypto.randomUUID();
    p.send({ op: 'chat', channel: 'direct', text: 'oops', ack });
    const answer = await p.until((d) => d.ack === ack);
    assert.equal(answer.ok, false);
    assert.match(answer.reason, /only for the owner and the maintainers.*Nothing was sent/);
  }
  assert.equal(await count(), before);
  // Team notes stay open to a maintainer's agent, and closed to a guest.
  const ack = crypto.randomUUID();
  peers[0].send({ op: 'chat', channel: 'notes', text: 'a note', ack });
  assert.ok((await peers[0].until((d) => d.ack === ack)).ok);
  assert.equal((await r.m.until(said('a note'))).events.at(-1).channel, 'notes');
  assert.ok((await history(peers[0])).some((e) => e.text === 'a note'));
  assert.ok(!(await history(peers[1])).some((e) => e.text === 'a note'));
  r.m.send({ op: 'end' });
});

test('an agent cannot make itself the owner of a running session to read them', limit, async () => {
  const r = await room(w);
  const a = await join(r.key);
  const ask = async (body) => {
    const ack = crypto.randomUUID();
    a.send({ op: 'reinvite', ...body, ack });
    return a.until((d) => d.ack === ack);
  };
  const refused = await ask({});
  assert.equal(refused.ok, false);
  assert.match(refused.reason, /Only a person can create a new owner link/);
  // A person's link never reaches the agent, but the agent may still withdraw it.
  r.m.send({ op: 'reinvite' });
  const { reinvite } = await r.m.until((d) => d.reinvite);
  const view = await a.until((d) => d.events?.at(-1)?.type === 'reinvite');
  assert.ok(!JSON.stringify(view).includes(reinvite));
  assert.equal((await ask({ cancel: true })).ok, true);
  await assert.rejects(raw(w.port, reinvite), { status: 404 });
  r.m.send({ op: 'end' });
});

test('an owner link from when agents could make one stops working, and nothing else does', limit, async () => {
  const store = mkdtempSync(path(tmpdir(), 'gather-links-'));
  const extra = { durableObjectsPersist: path(store, 'do'), r2Persist: path(store, 'r2') };
  // The room as it was stored before: no word about who made the link.
  const before = {
    'index.mjs': [
      ['      room.personal = room.keys.invite;\n', ''],
      ['room.keys.invite !== room.personal', 'false'],
    ],
  };
  let s = await start(before, extra);
  try {
    const r = await room(s);
    r.o.send({ op: 'chat', channel: 'direct', text: 'secret' });
    r.m.send({ op: 'reinvite' });
    const { reinvite } = await r.m.until((d) => d.reinvite);
    r.o.send({ op: 'phone' });
    const { phone } = await r.o.until((d) => d.phone);
    const headers = { Origin: s.origin, 'Content-Type': 'application/json' };
    const { key } = await (await fetch(s.origin + '/rooms', { method: 'POST', headers, body: '{}' })).json();
    const { invite } = await (await raw(s.port, key)).until((d) => d.invite);
    await s.mf.dispose();

    s = await start({}, extra);
    await assert.rejects(raw(s.port, reinvite), { status: 404 });
    const m = await raw(s.port, r.key);
    assert.equal((await m.until((d) => d.role === 'maintainer')).reinvite, undefined);
    // The owner keeps their seat, their phone link works, and so does the invitation nobody used yet.
    assert.ok((await (await raw(s.port, r.resume)).until((d) => d.joined)).events.some((e) => e.text === 'secret'));
    assert.equal((await (await raw(s.port, phone)).until((d) => d.via)).via, 'phone');
    assert.equal((await (await raw(s.port, invite)).until((d) => d.role)).role, 'owner');
    // A person's new link outlasts the next update.
    m.send({ op: 'reinvite' });
    const fresh = (await m.until((d) => d.reinvite)).reinvite;
    await s.mf.dispose();
    s = await start({}, extra);
    assert.equal((await (await raw(s.port, fresh)).until((d) => d.via)).via, 'invite');
  } finally {
    await s.mf.dispose();
    rmSync(store, { recursive: true, force: true });
  }
});

test('an agent that looks at an unused session keeps it no longer, and gets no new invitation', limit, async () => {
  const s = await start({ 'idle.mjs': [['guestMs = 7 * day', 'guestMs = 800']] });
  try {
    const key = await grant(s);
    const headers = { Origin: s.origin, 'Content-Type': 'application/json' };
    const { key: unused } = await (await fetch(s.origin + '/rooms', { method: 'POST', headers, body: '{}' })).json();
    const end = async () => (await (await s.mf.dispatchFetch(s.origin + '/workspace')).json()).rooms.find((r) => r.key === unused).expires;
    const before = await end();
    await new Promise((resolve) => setTimeout(resolve, 1200));
    const a = await raw(s.port, unused + ', delegate.' + key, { path: '/maintainer-events', origin: '' });
    assert.equal((await a.until((d) => d.role === 'maintainer')).invite, undefined);
    assert.equal(await end(), before);
    // A person gets one, and with it the session its time.
    const person = await raw(s.port, unused);
    assert.equal(typeof (await person.until((d) => d.role === 'maintainer')).invite, 'string');
    assert.ok((await end()) > before);
  } finally {
    await s.mf.dispose();
  }
});

test('the owner is told that it was an agent who wants to keep their image', limit, async () => {
  const s = await start({
    // Stands in for an image the owner shared.
    'index.mjs': [
      [
        "const file = room.files?.find((f) => f.id === b.id && f.name === 'boot.img');",
        "const file = { id: b.id, at: 0 };",
      ],
    ],
  });
  try {
    const key = await grant(s);
    const r = await room(s);
    const a = await raw(s.port, r.key + ', delegate.' + key, { path: '/maintainer-events', origin: '' });
    for (const [peer, sender, words] of [[a, agent, /^A maintainer’s agent wants/], [r.m, person, /^The maintainer wants/]]) {
      peer.send({ op: 'archive', id: 'x' });
      const { request, events } = await r.o.until((d) => d.request);
      assert.deepEqual([who(request), who(events.at(-1)), request.requestedBy], [sender, sender, 'maintainer']);
      assert.match(request.reason, words);
      r.m.send({ op: 'resolve', id: request.id, action: 'cancel' });
      await r.o.until((d) => d.request === null);
    }
  } finally {
    await s.mf.dispose();
  }
});

test('an invitation says when an agent opened the session', limit, async () => {
  const headers = { 'X-Gather-Agent': secret, 'Content-Type': 'application/json' };
  const body = JSON.stringify({ device: 'Example panel' });
  const { key } = await (await w.mf.dispatchFetch(w.origin + '/rooms', { method: 'POST', headers, body })).json();
  const mine = await room(w);
  const seen = [];
  for (const k of [key, mine.key]) {
    const m = await raw(w.port, k);
    const { invite } = await m.until((d) => d.role === 'maintainer');
    const o = await raw(w.port, invite ?? mine.resume);
    seen.push((await o.until((d) => d.role === 'owner')).agentOf);
  }
  assert.deepEqual(seen, [boss, undefined]);
});

test('private messages push nothing out of what an agent sees', limit, async () => {
  const r = await room(w);
  r.m.send({ op: 'chat', text: 'the last public word' });
  // Enough to fill the recent window by size.
  const long = (i) => 'secret ' + i + ' ' + 'word '.repeat(760).trim();
  for (let i = 0; i < 9; i++) r.o.send({ op: 'chat', channel: 'direct', text: long(i) });
  const { events: window } = await r.m.until(said(long(8)));
  assert.ok(!window.some((e) => e.text === 'the last public word'));
  const peers = [await join(r.key), await guest(r)];
  r.m.send({ op: 'chat', text: 'one more' });
  for (const p of peers) {
    const { events } = await p.until(said('one more'));
    assert.ok(events.some((e) => e.text === 'the last public word'));
    assert.ok(!/secret/.test(JSON.stringify(events)));
  }
  // Public ones push the last private message out of the room's memory. What it had pushed out is still missing there.
  for (let i = 0; i < 6; i++) r.m.send({ op: 'chat', text: long(i).replace('secret', 'public') });
  const latest = said(long(5).replace('secret', 'public'));
  const { events: left } = await r.m.until(latest);
  assert.ok(!left.some((e) => e.channel === 'direct' || e.text === 'the last public word'));
  for (const p of peers) assert.ok((await p.until(latest)).events.some((e) => e.text === 'the last public word'));
  r.m.send({ op: 'end' });
});

test('the progress of a running step reads nobody’s messages again, and a new message still reaches everyone', limit, async () => {
  const s = await start({
    'history.mjs': [['const allowed =', 'globalThis.reads = (globalThis.reads ?? 0) + 1;\n  const allowed =']],
    'index.mjs': [['build: this.env.BUILD?.id,', 'build: this.env.BUILD?.id, reads: globalThis.reads ?? 0,']],
  });
  try {
    const key = await grant(s);
    const r = await room(s);
    const delegate = () => raw(s.port, r.key + ', delegate.' + key, { path: '/maintainer-events', origin: '' });
    const readers = [r.o, await guest(r, s), await delegate(), await delegate()];
    const say = async (peer, action, body) => {
      const message = device(action, body);
      peer.send(message);
      assert.ok((await peer.until((d) => d.ack === message.ack)).ok, action);
    };
    // Until the first event has left the room's memory, nothing has to be read at all.
    for (let i = 0; i < 9; i++) r.m.send({ op: 'chat', text: i + ' word'.repeat(750) });
    await say(r.o, 'attach');
    await say(r.o, 'telemetry', { transports: { adb: true }, generation: 1 });
    const step = { title: 'Look', explanation: 'Read the user id.', transport: 'adb', impact: 'read-only', commands: ['id'] };
    await say(r.m, 'propose', step);
    const { id } = (await r.o.until((d) => d.device?.proposal)).device.proposal;
    await say(r.o, 'decision', { id, decision: 'running' });
    const tick = async (n) => {
      await say(r.o, 'progress', { id, index: 0, detail: 'part ' + n });
      return r.m.until((d) => d.device?.proposal?.progress?.detail === 'part ' + n);
    };
    const { reads: first } = await tick(0);
    assert.ok(first > 0);
    for (let n = 1; n < 6; n++) assert.equal((await tick(n)).reads, first);
    // The owner, the guest agent and the maintainer's agents: three kinds, though four are listening.
    r.m.send({ op: 'chat', text: 'something new' });
    for (const p of readers) await p.until(said('something new'));
    assert.equal((await tick(6)).reads, first + 3);
    // And nobody gets another kind's window.
    r.o.send({ op: 'chat', channel: 'direct', text: 'secret' });
    await r.o.until(said('secret'));
    await tick(7);
    for (const p of readers.slice(1)) {
      const { events } = await p.until((d) => d.device?.proposal?.progress?.detail === 'part 7');
      assert.equal(events.at(-1).text, 'something new');
    }
  } finally {
    await s.mf.dispose();
  }
});
