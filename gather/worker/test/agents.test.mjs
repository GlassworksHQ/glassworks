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
