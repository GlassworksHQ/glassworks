// Logins and agent grants over hours and months, against a GitHub that ends, rotates and refuses
// tokens the way its documentation describes. The Worker's clock is moved instead of waited for.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { setTimeout as delay } from 'node:timers/promises';
import { Miniflare, Response } from 'miniflare';
import { modules } from './modules.mjs';

const origin = 'https://gather.glassworks.dev';
const config = JSON.parse(readFileSync('wrangler.json'));
const minute = 60_000,
  hour = 60 * minute,
  day = 24 * hour;
const cookieAge = 400 * 24 * 3600;

const clock = `
const RealDate = globalThis.Date;
const Date = class extends RealDate { static now() { return RealDate.now() + (globalThis.ahead ?? 0); } };
`;
const importObject = "import { DurableObject } from 'cloudflare:workers';";
const importAuth = "from './auth.mjs';";
const patch = {
  'auth.mjs': [
    [importObject, importObject + clock],
    // Look at and prepare what a login keeps, and ring its alarm.
    [
      '  async clear() {',
      `  async peek() { return Object.fromEntries(await this.ctx.storage.list()); }
  async seed(values) { await this.ctx.storage.put(values); }
  async ring() { await this.alarm(); return this.peek(); }
  async clear() {`,
    ],
  ],
  'delegation.mjs': [[importAuth, importAuth + clock]],
  'index.mjs': [
    [importObject, importObject + clock],
    [
      '    const url = new URL(req.url);',
      `    const url = new URL(req.url);
    if (url.pathname === '/test') {
      const { ahead, name, call, args = [] } = await req.json();
      if (ahead !== undefined) globalThis.ahead = ahead;
      return Response.json(name ? ((await env.LOGINS.get(env.LOGINS.idFromName(name))[call](...args)) ?? null) : null);
    }`,
    ],
  ],
};
const source = modules(config.main, patch);

async function world(t, { expiring = true, refreshes = true } = {}) {
  let ahead = 0;
  const now = () => Date.now() + ahead;
  const hub = { role: 'maintain', id: 7, refreshed: 0, tried: 0, revoked: [], secrets: [], access: new Map() };
  const used = new Set();
  function issue() {
    const token = 'ghu_' + randomUUID(),
      refresh = 'ghr_' + randomUUID();
    hub.secrets.push(token, refresh);
    hub.access.set(token, { refresh, ends: expiring ? now() + 8 * hour : Infinity });
    return {
      access_token: token,
      ...(expiring ? { expires_in: 28800 } : {}),
      ...(expiring && refreshes ? { refresh_token: refresh, refresh_token_expires_in: 15897600 } : {}),
    };
  }
  async function oauth(req) {
    const params = new URLSearchParams(await req.text());
    if (params.get('grant_type') !== 'refresh_token') return Response.json(issue());
    hub.tried++;
    if (hub.broken) return hub.broken();
    const refresh = params.get('refresh_token');
    const old = [...hub.access].find(([, a]) => a.refresh === refresh);
    // GitHub reports this with a 200.
    if (!old || used.has(refresh)) return Response.json({ error: 'bad_refresh_token' });
    used.add(refresh);
    hub.access.delete(old[0]);
    hub.refreshed++;
    const answer = issue();
    await hub.hold;
    return Response.json(answer);
  }
  const mf = new Miniflare({
    modules: source,
    compatibilityDate: config.compatibility_date,
    ratelimits: { ENTRY_LIMIT: { namespace_id: '2001', simple: { limit: 100000, period: 60 } } },
    durableObjects: Object.fromEntries(
      config.durable_objects.bindings.map((b) => [b.name, { className: b.class_name, useSQLite: true }]),
    ),
    bindings: { GITHUB_CLIENT_ID: 'demo', GITHUB_CLIENT_SECRET: 'demo-secret' },
    outboundService: async (req) => {
      const url = new URL(req.url);
      if (url.pathname === '/login/oauth/access_token') return oauth(req);
      if (url.pathname === '/applications/demo/token' && req.method === 'DELETE') {
        assert.equal(req.headers.get('Authorization'), 'Basic ' + btoa('demo:demo-secret'));
        if (hub.revokeFails) return new Response(null, { status: 503 });
        const { access_token } = await req.json();
        hub.revoked.push(access_token);
        hub.access.delete(access_token);
        return new Response(null, { status: 204 });
      }
      if (url.pathname.endsWith('/git/ref/heads/main')) return Response.json({ object: { sha: 'a'.repeat(40) } });
      if (url.pathname.endsWith('/contents/frames')) return Response.json([{ name: 'aqara-s1-plus', type: 'dir' }]);
      if (url.hostname === 'raw.githubusercontent.com')
        return Response.json({ id: 'aqara-s1-plus', name: 'Test frame', status: 'alpha', render: 'render.webp' });
      if (hub.down) return new Response(null, { status: 502 });
      const token = req.headers.get('Authorization')?.slice(7);
      if (!(hub.access.get(token)?.ends > now())) return new Response(null, { status: 401 });
      if (url.pathname === '/user') return Response.json({ id: hub.id, login: 'demo' });
      return Response.json({ role_name: hub.role, user: { id: hub.id } });
    },
  });
  t.after(() => mf.dispose());
  // No answer to anybody may ever carry a GitHub token.
  async function send(path, init = {}) {
    const res = await mf.dispatchFetch(origin + path, { redirect: 'manual', ...init });
    if (res.status === 101) return res;
    const body = await res.text();
    const all = body + JSON.stringify([...res.headers]);
    assert.ok(!hub.secrets.some((s) => all.includes(s)), 'a GitHub token left the Worker');
    return { status: res.status, headers: res.headers, json: () => JSON.parse(body) };
  }
  const test = async (body) =>
    (await mf.dispatchFetch(origin + '/test', { method: 'POST', body: JSON.stringify(body) })).json();
  const me = {
    hub,
    send,
    now,
    age: async (ms) => {
      ahead += ms;
      await test({ ahead });
    },
    /** Call the Login object with this name: a cookie's value, or an agent's grant. */
    login: (name, call, ...args) => test({ name: name.replace('__Host-gather=', ''), call, args }),
    signIn: async (cookie) => {
      const start = await send('/auth/login');
      const handshake = start.headers.get('set-cookie').split(';')[0];
      const state = new URL(start.headers.get('location')).searchParams.get('state');
      const done = await send('/auth/callback?code=demo&state=' + state, {
        headers: { cookie: handshake + (cookie ? '; ' + cookie : '') },
      });
      const set = done.headers.getSetCookie().find((c) => c.startsWith('__Host-gather='));
      return { cookie: set.split(';')[0], set };
    },
    get: (cookie, path = '/workspace') => send(path, { headers: { cookie } }),
    status: async (cookie) => (await me.get(cookie)).status,
    logout: (cookie) => send('/auth/logout', { method: 'POST', headers: { cookie, origin } }),
    access: (cookie, body) =>
      send('/maintainer-access', {
        method: body ? 'POST' : 'GET',
        headers: { cookie, origin, 'X-Gather': 'access', ...(body ? { 'Content-Type': 'application/json' } : {}) },
        body: body && JSON.stringify(body),
      }),
    agent: async (cookie) => {
      const headers = { 'X-Gather-Agent': randomBytes(32).toString('hex') };
      const id = createHash('sha256').update(headers['X-Gather-Agent']).digest('hex');
      assert.equal((await send('/maintainer-access', { method: 'POST', headers })).status, 201);
      if (cookie) assert.equal((await me.access(cookie, { op: 'authorize', id })).status, 200);
      const status = async () => (await send('/workspace', { headers })).status;
      return { id, grant: 'coding-agent:' + id, headers, status };
    },
  };
  return me;
}
async function eventually(check) {
  for (let i = 0; i < 100; i++) {
    if (await check()) return;
    await delay(20);
  }
  assert.fail('It never happened: ' + check);
}

test('a login renews shortly before the token ends, and keeps each new pair', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  await w.age(7 * hour);
  assert.equal(await w.status(cookie), 200);
  assert.equal(w.hub.refreshed, 0);
  await w.age(55 * minute);
  assert.equal(await w.status(cookie), 200);
  assert.equal(w.hub.refreshed, 1);
  // GitHub takes a refresh token once, so this only works with the second pair.
  for (let round = 2; round < 5; round++) {
    await w.age(7 * hour + 55 * minute);
    assert.equal(await w.status(cookie), 200);
    assert.equal(w.hub.refreshed, round);
  }
  const { session } = await w.login(cookie, 'peek');
  assert.ok(w.hub.access.has(session.token));
  assert.equal(w.hub.access.get(session.token).refresh, session.refresh);
  assert.ok(session.expires > w.now() + 183 * day);
});

test('a login that sat unused for months renews on the next visit, and ends after six months', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  await w.age(150 * day);
  assert.equal(await w.status(cookie), 200);
  await w.age(150 * day);
  assert.equal(await w.status(cookie), 200);
  assert.equal(w.hub.refreshed, 2);
  await w.age(185 * day);
  assert.equal(await w.status(cookie), 401);
  assert.equal(w.hub.tried, 2);
});

test('requests that arrive together share one renewal', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  await w.age(9 * hour);
  let release;
  w.hub.hold = new Promise((resolve) => (release = resolve));
  const waiting = Promise.all([...Array.from({ length: 8 }, () => w.status(cookie)), agent.status(), agent.status()]);
  await eventually(() => w.hub.refreshed === 1);
  await delay(100);
  release();
  assert.deepEqual(new Set(await waiting), new Set([200]));
  assert.equal(w.hub.tried, 1);
});

const failures = {
  'a server error': () => new Response(null, { status: 502 }),
  'a page instead of JSON': () => new Response('<html>'),
  'a dropped connection': () => {
    throw Error('Connection reset');
  },
  'refused app credentials': () => Response.json({ error: 'incorrect_client_credentials' }),
};
for (const [name, broken] of Object.entries(failures)) {
  test(name + ' during a renewal ends nothing, and is tried again', async (t) => {
    const w = await world(t);
    const { cookie } = await w.signIn();
    w.hub.broken = broken;
    await w.age(7 * hour + 55 * minute);
    assert.equal(await w.status(cookie), 200);
    assert.equal(await w.status(cookie), 200);
    // Not on every request while the old token still works.
    assert.equal(w.hub.tried, 1);
    await w.age(minute);
    assert.equal(await w.status(cookie), 200);
    assert.equal(w.hub.tried, 2);
    // The token ended. The last role check is still recent enough to ride this out, then it isn't.
    await w.age(5 * minute);
    assert.equal(await w.status(cookie), 200);
    await w.age(11 * minute);
    assert.equal(await w.status(cookie), 401);
    w.hub.broken = undefined;
    assert.equal(await w.status(cookie), 200);
    assert.equal(w.hub.refreshed, 1);
  });
}

test('a refused refresh token ends the login and its agents for good', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  w.hub.broken = () => Response.json({ error: 'bad_refresh_token' });
  await w.age(7 * hour + 55 * minute);
  assert.equal(await w.status(cookie), 401);
  w.hub.broken = undefined;
  assert.equal(await w.status(cookie), 401);
  assert.equal(await agent.status(), 401);
  assert.deepEqual(await w.login(cookie, 'peek'), {});
});

test('a role removed after days of renewals ends access at the next check', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  for (let i = 0; i < 5; i++) {
    await w.age(day);
    assert.equal(await w.status(cookie), 200);
  }
  w.hub.role = 'write';
  await w.age(30_000);
  assert.equal(await agent.status(), 200);
  await w.age(31_000);
  assert.equal(await agent.status(), 401);
  assert.equal(await w.status(cookie), 401);
  w.hub.role = 'maintain';
  assert.equal(await w.status(cookie), 401);
});

test('the role check still rides out ten minutes of outage, no more', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  await w.age(9 * hour);
  assert.equal(await w.status(cookie), 200);
  w.hub.down = true;
  await w.age(9 * minute);
  assert.equal(await w.status(cookie), 200);
  await w.age(2 * minute);
  assert.equal(await w.status(cookie), 401);
  w.hub.down = false;
  assert.equal(await w.status(cookie), 200);
});

test('signing out during a renewal is final, and revokes the pair that arrives late', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  await w.age(9 * hour);
  let release;
  w.hub.hold = new Promise((resolve) => (release = resolve));
  const waiting = w.status(cookie);
  await eventually(() => w.hub.refreshed === 1);
  const out = await w.logout(cookie);
  assert.equal(out.status, 303);
  assert.match(out.headers.get('set-cookie'), /^__Host-gather=;.*Max-Age=0$/);
  release();
  assert.equal(await waiting, 401);
  assert.equal(await w.status(cookie), 401);
  assert.deepEqual(await w.login(cookie, 'peek'), {});
  await eventually(() => w.hub.revoked.length === 2);
  assert.equal(w.hub.access.size, 0);
});

test('signing out revokes the token at GitHub, and works when GitHub does not answer', async (t) => {
  const w = await world(t);
  const first = await w.signIn();
  await w.logout(first.cookie);
  await eventually(() => w.hub.revoked.length === 1);
  assert.equal(w.hub.access.size, 0);
  w.hub.revokeFails = true;
  const { cookie } = await w.signIn();
  assert.equal((await w.logout(cookie)).status, 303);
  assert.equal(await w.status(cookie), 401);
});

test('an agent stays authorized for months, until it is revoked or its login signs out', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie),
    other = await w.agent(cookie);
  // The five-minute alarm of the request must not take the approved grant with it.
  await w.age(6 * minute);
  assert.ok((await w.login(agent.grant, 'ring')).delegation.parent);
  assert.equal(await agent.status(), 200);
  await w.age(9 * hour);
  assert.equal(await agent.status(), 200);
  // Only the agent uses the login from here on.
  for (let i = 0; i < 30; i++) {
    await w.age(day);
    assert.equal(await agent.status(), 200);
  }
  await w.age(150 * day);
  assert.equal(await agent.status(), 200);
  await w.age(150 * day);
  assert.equal(await agent.status(), 200);
  assert.equal((await w.access(cookie)).json().agents.length, 2);
  assert.equal((await w.access(cookie, { op: 'revoke', id: agent.id })).status, 200);
  assert.equal(await agent.status(), 401);
  assert.deepEqual(await w.login(agent.grant, 'peek'), {});
  assert.equal(await other.status(), 200);
  await w.logout(cookie);
  assert.equal(await other.status(), 401);
  // Nothing of a grant is left behind.
  await eventually(async () => !Object.keys(await w.login(other.grant, 'peek')).length);
});

test('a request nobody approved still ends after five minutes', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent();
  await w.age(5 * minute + 1000);
  assert.equal((await w.access(cookie, { op: 'authorize', id: agent.id })).status, 409);
  assert.equal(await agent.status(), 401);
  assert.deepEqual(await w.login(agent.grant, 'ring'), {});
});

test('an eleventh agent replaces the oldest, however long that one has been there', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agents = [await w.agent(cookie)];
  await w.age(20 * day);
  while (agents.length < 11) agents.push(await w.agent(cookie));
  const status = await Promise.all(agents.map((a) => a.status()));
  assert.deepEqual(status, [401, ...Array(10).fill(200)]);
  assert.deepEqual(await w.login(agents[0].grant, 'peek'), {});
});

test('a login and a grant from before the update work until their old end', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  const { session } = await w.login(cookie, 'peek');
  const { parent } = (await w.login(agent.grant, 'peek')).delegation;
  const expires = w.now() + 7 * hour;
  await w.login(cookie, 'clear');
  await eventually(async () => w.hub.revoked.length && !(await w.login(agent.grant, 'peek')).delegation);
  w.hub.access.set(session.token, { ends: w.now() + 8 * hour });
  const { token, user, checked } = session;
  await w.login(cookie, 'seed', { session: { token, user, expires, checked }, agents: [agent.id] });
  await w.login(agent.grant, 'seed', { delegation: { parent, expires } });
  await w.age(6 * hour + 59 * minute);
  const answer = await w.get(cookie);
  assert.equal(answer.status, 200);
  assert.equal(answer.headers.get('set-cookie'), null);
  assert.equal(await agent.status(), 200);
  assert.equal((await w.access(cookie)).json().agents.length, 1);
  // Signing in again elsewhere in this browser leaves them alone: they end by themselves.
  const next = await w.signIn(cookie);
  assert.equal(await agent.status(), 200);
  assert.equal(await w.status(next.cookie), 200);
  await w.age(2 * minute);
  assert.equal(await w.status(cookie), 401);
  assert.equal(await agent.status(), 401);
  assert.equal(w.hub.tried, 0);
});

test('the cookie lasts as long as browsers allow and is renewed once a day while used', async (t) => {
  const w = await world(t);
  const { cookie, set } = await w.signIn();
  const full = cookie + '; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=' + cookieAge;
  assert.equal(set, full);
  const agent = await w.agent(cookie);
  assert.equal((await w.get(cookie)).headers.get('set-cookie'), null);
  await w.age(day + minute);
  // Neither an agent nor a socket can pass a cookie on, and neither uses up the page's turn.
  assert.equal((await w.send('/workspace', { headers: agent.headers })).headers.get('set-cookie'), null);
  const key = (await w.send('/rooms', {
    method: 'POST',
    headers: { ...agent.headers, 'Content-Type': 'application/json' },
    body: JSON.stringify({ frame: 'aqara-s1-plus' }),
  })).json().key;
  const { webSocket } = await w.send('/events', {
    headers: { cookie, origin, Upgrade: 'websocket', 'Sec-WebSocket-Protocol': 'gather, ' + key },
  });
  const first = new Promise((resolve) => webSocket.addEventListener('message', (e) => resolve(JSON.parse(e.data))));
  webSocket.accept();
  // A room keeps its short lease, however long the login lasts.
  const { reauthorize } = await first;
  assert.ok(reauthorize > w.now() && reauthorize <= w.now() + 5 * minute);
  webSocket.close();
  assert.equal((await w.get(cookie)).headers.get('set-cookie'), full);
  assert.equal((await w.get(cookie)).headers.get('set-cookie'), null);
  await w.age(day + minute);
  assert.equal((await w.access(cookie)).headers.get('set-cookie'), full);
  await w.logout(cookie);
  await w.age(2 * day);
  assert.equal((await w.get(cookie)).headers.get('set-cookie'), null);
});

test('without token expiry at GitHub, a login lasts six months from its last use', async (t) => {
  const w = await world(t, { expiring: false });
  const { cookie, set } = await w.signIn();
  assert.match(set, new RegExp('Max-Age=' + cookieAge + '$'));
  for (let i = 0; i < 3; i++) {
    await w.age(170 * day);
    assert.equal(await w.status(cookie), 200);
  }
  w.hub.role = 'write';
  await w.age(2 * minute);
  assert.equal(await w.status(cookie), 401);
  w.hub.role = 'maintain';
  const next = await w.signIn();
  await w.age(181 * day);
  assert.equal(await w.status(next.cookie), 401);
  assert.equal(w.hub.tried, 0);
});

test('a token that ends and cannot be renewed ends the login in time', async (t) => {
  const w = await world(t, { refreshes: false });
  const { cookie, set } = await w.signIn();
  const seconds = Number(/Max-Age=(\d+)$/.exec(set)[1]);
  assert.ok(seconds > 28400 && seconds <= 28500);
  await w.age(7 * hour + 54 * minute);
  assert.equal(await w.status(cookie), 200);
  await w.age(2 * minute);
  assert.equal(await w.status(cookie), 401);
});

test('signing in again in the same browser ends the login nobody could reach anymore', async (t) => {
  const w = await world(t);
  const old = await w.signIn();
  const agent = await w.agent(old.cookie);
  const next = await w.signIn(old.cookie);
  assert.equal(await w.status(next.cookie), 200);
  assert.equal(await w.status(old.cookie), 401);
  assert.equal(await agent.status(), 401);
  // Another browser is left alone.
  await w.signIn();
  assert.equal(await w.status(next.cookie), 200);
});

test('the alarm of a renewed login waits for its new end', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  await w.age(150 * day);
  assert.equal(await w.status(cookie), 200);
  await w.age(40 * day);
  assert.ok((await w.login(cookie, 'ring')).session);
  assert.equal(await w.status(cookie), 200);
  await w.age(190 * day);
  assert.deepEqual(await w.login(cookie, 'ring'), {});
});
