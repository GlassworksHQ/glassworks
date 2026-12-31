// A maintainer's coding agent has the maintainer's access, but the room always knows which of the two it was.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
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

const guest = async (r) => {
  const key = r.key.slice(0, 24) + randomBytes(20).toString('hex');
  r.m.send({ op: 'pair' });
  await r.m.until((d) => d.pairId);
  const g = await raw(w.port, key, { path: '/agent', origin: '' });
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
