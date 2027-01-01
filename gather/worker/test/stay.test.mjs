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
const badGateway = () => new Response(null, { status: 502 });

const clock = `
const RealDate = globalThis.Date;
const Date = class extends RealDate { static now() { return RealDate.now() + (globalThis.ahead ?? 0); } };
`;
const importObject = "import { DurableObject } from 'cloudflare:workers';";
const importAuth = "from './auth.mjs';";
const patch = {
  'auth.mjs': [
    [importObject, importObject + clock],
    // An agent waits a second for its maintainer's browser here, not five.
    ['setTimeout(resolve, 250)', 'setTimeout(resolve, 50)'],
    // From write number `stop` on nothing is kept any more, as when everything is reset in the middle. Counts while it is set.
    [
      'export class Login extends DurableObject {',
      `const changing = ['put', 'delete', 'deleteAll', 'setAlarm'];
export class Login extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    const storage = new Proxy(ctx.storage, {
      get(target, name) {
        if (!changing.includes(name)) return typeof target[name] === 'function' ? target[name].bind(target) : target[name];
        return async (...args) => {
          const { stop, once } = globalThis;
          if (stop && (++globalThis.writes === stop || (!once && globalThis.writes > stop))) throw Error('Reset');
          const done = await target[name](...args);
          // Storage takes its time.
          if (globalThis.slow) globalThis.ahead = (globalThis.ahead ?? 0) + globalThis.slow;
          return done;
        };
      },
    });
    Object.defineProperty(this, 'ctx', {
      value: { id: ctx.id, storage, waitUntil: (p) => ctx.waitUntil(p), blockConcurrencyWhile: (f) => ctx.blockConcurrencyWhile(f) },
    });
  }`,
    ],
    // Look at and prepare what a login keeps, and ring its alarm.
    [
      '  async clear(why) {',
      `  async peek() { return Object.fromEntries(await this.ctx.storage.list()); }
  async seed(values) { await this.ctx.storage.put(values); }
  async ring() { await this.alarm(); return this.peek(); }
  async slow(ms) { globalThis.slow = ms; }
  async 'alarm in'() { return (await this.ctx.storage.getAlarm()) - Date.now(); }
  // Wait at the start of a method, or with its answer, until 'go'.
  async before(method, once) { this.hold(method, true, once); }
  async after(method, once) { this.hold(method, false, once); }
  hold(method, first, once) {
    const real = Login.prototype[method];
    globalThis.reached = globalThis.gone = false;
    const wait = async () => {
      globalThis.reached = true;
      while (!globalThis.gone) await new Promise((resolve) => setTimeout(resolve, 20));
    };
    Login.prototype[method] = async function (...args) {
      if (once) Login.prototype[method] = real;
      if (first) await wait();
      const answer = await real.apply(this, args);
      if (!first) await wait();
      return answer;
    };
  }
  async throws(method, thrown) { Login.prototype[method] = async () => { throw thrown; }; }
  // From before sign-ins took turns. Everything an object did differently then.
  async older(missing) {
    const { begin, consume, addAgent } = Login.prototype;
    for (const method of missing) delete Login.prototype[method];
    if (missing.length === 1) return;
    Login.prototype.begin = function (state, verifier) { return begin.call(this, state, verifier); };
    Login.prototype.consume = function (state) { return consume.call(this, state); };
    Login.prototype.addAgent = function (id, max = 10) { return addAgent.call(this, id, max, true); };
  }
  // The object with the turn is reset while a login is being written down, or with 'early' right before that begins.
  async resets(early) {
    const { take } = Login.prototype;
    Login.prototype.take = async function (id, cookie, keep) {
      Login.prototype.take = take;
      const going = keep.dup();
      const write = () => going().catch(() => {});
      if (early) setTimeout(() => write().then(() => (globalThis.reached = true)), 300);
      else {
        await this.ctx.storage.put('turn', { id: 'mine', cookie, expires: Date.now() + turnMs });
        write();
        while (!globalThis.reached) await new Promise((resolve) => setTimeout(resolve, 20));
      }
      throw Error('Reset');
    };
  }
  async reached() { return globalThis.reached; }
  async go() { globalThis.gone = true; }
  // Before it did anything, or with 'done' after it did everything. With 'sign out' somebody signs out right then, too.
  async fail(method, times, done) {
    const real = Login.prototype[method];
    Login.prototype[method] = async function (...args) {
      const now = times-- > 0;
      if (now && !done) throw Error('Storage failed');
      const answer = await real.apply(this, args);
      if (now && done === 'sign out') await this.signOut();
      if (now) throw Error('Answer lost');
      return answer;
    };
  }
  async clear(why) {`,
    ],
  ],
  'delegation.mjs': [[importAuth, importAuth + clock]],
  'index.mjs': [
    [importObject, importObject + clock],
    [
      '    const url = new URL(req.url);',
      `    const url = new URL(req.url);
    if (url.pathname === '/test') {
      const { ahead, stop, once, name, call, args = [] } = await req.json();
      if (ahead !== undefined) globalThis.ahead = ahead;
      const { writes } = globalThis;
      if (stop !== undefined) Object.assign(globalThis, { stop, once, writes: 0 });
      if (stop === 0) return Response.json(writes);
      if (!name) return Response.json(null);
      const id = /^[0-9a-f]{64}$/.test(name) ? env.LOGINS.idFromString(name) : env.LOGINS.idFromName(name);
      return Response.json((await env.LOGINS.get(id)[call](...args)) ?? null);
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
    const answer = { access_token: token };
    if (expiring) answer.expires_in = 28800;
    if (expiring && refreshes) Object.assign(answer, { refresh_token: refresh, refresh_token_expires_in: 15897600 });
    return answer;
  }
  async function oauth(req) {
    const params = new URLSearchParams(await req.text());
    if (params.get('grant_type') !== 'refresh_token')
      return Response.json(/^[\w-]{43}$/.test(params.get('code_verifier')) ? issue() : { error: 'bad_verification_code' });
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
        assert.equal(req.headers.get('Content-Type'), 'application/json');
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
      const token = req.headers.get('Authorization')?.slice(7);
      if (!(hub.access.get(token)?.ends > now())) return new Response(null, { status: 401 });
      if (url.pathname === '/user') return (await hub.onUser?.(token)) ?? Response.json({ id: hub.id, login: 'demo' });
      const odd = await hub.onPermission?.(token);
      if (odd) return odd;
      if (!(hub.access.get(token)?.ends > now())) return new Response(null, { status: 401 });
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
    return { status: res.status, headers: res.headers, json: () => JSON.parse(body), text: body };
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
    /** Fail every write of a login from the n-th on. 0 ends that, and tells how many were tried. */
    stop: (n) => test({ stop: n }),
    /** Fail only the n-th. */
    skip: (n) => test({ stop: n, once: true }),
    /** Call the Login object with this name: a cookie's value, or an agent's grant. Or the one with this id. */
    login: (name, call, ...args) => test({ name: name.replace('__Host-gather=', ''), call, args }),
    signIn: async (cookie) => {
      const start = await send('/auth/login');
      const handshake = start.headers.get('set-cookie').split(';')[0];
      const state = new URL(start.headers.get('location')).searchParams.get('state');
      const done = await send('/auth/callback?code=demo&state=' + state, {
        headers: { cookie: handshake + (cookie ? '; ' + cookie : '') },
      });
      const set = done.headers.getSetCookie().find((c) => c.startsWith('__Host-gather='));
      return { cookie: set?.split(';')[0], set, to: done.headers.get('location') };
    },
    get: (cookie, path = '/workspace') => send(path, { headers: { cookie } }),
    status: async (cookie) => (await me.get(cookie)).status,
    logout: (cookie) => send('/auth/logout', { method: 'POST', headers: { cookie, origin } }),
    /** The lease a maintainer's room connection gets right now. */
    lease: async (cookie, key) => {
      const { webSocket } = await send('/events', {
        headers: { cookie, origin, Upgrade: 'websocket', 'Sec-WebSocket-Protocol': 'gather, ' + key },
      });
      const first = new Promise((resolve) => webSocket.addEventListener('message', (e) => resolve(JSON.parse(e.data))));
      webSocket.accept();
      const { reauthorize } = await first;
      webSocket.close();
      return reauthorize - now();
    },
    room: async (cookie) =>
      (
        await send('/rooms', {
          method: 'POST',
          headers: { cookie, origin, 'Content-Type': 'application/json' },
          body: JSON.stringify({ frame: 'aqara-s1-plus' }),
        })
      ).json().key,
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
      // What gather_access with `status` hears.
      const asks = async () => {
        const answer = await send('/maintainer-access', { headers });
        return answer.status === 401 ? (answer.json().ended?.why ?? 'no reason') : answer.status;
      };
      return { id, grant: 'coding-agent:' + id, headers, status, asks };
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
  assert.equal(w.hub.refreshed, 1);
  await w.age(185 * day);
  assert.equal(await w.status(cookie), 401);
  assert.equal(w.hub.tried, 1);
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
  'a server error': badGateway,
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

test('an outage is ridden out for ten minutes, then access pauses until GitHub is back', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  await w.age(9 * hour);
  assert.equal(await w.status(cookie), 200);
  const key = await w.room(cookie);
  assert.ok((await w.lease(cookie, key)) > 4 * minute);
  w.hub.onUser = badGateway;
  await w.age(9 * minute);
  assert.equal(await w.status(cookie), 200);
  // No lease reaches past the ten minutes.
  const lease = await w.lease(cookie, key);
  assert.ok(lease > 0 && lease <= minute, 'leased for ' + lease);
  await w.age(2 * minute);
  assert.equal(await w.status(cookie), 401);
  await w.age(5 * day);
  assert.equal(await w.status(cookie), 401);
  w.hub.onUser = undefined;
  assert.equal(await w.status(cookie), 200);
  assert.equal(await agent.status(), 200);
});

test('a check that starts within the ten minutes and fails after them gives no access', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  await w.age(9 * minute + 55_000);
  w.hub.onUser = async () => {
    await w.age(10_000);
    return badGateway();
  };
  assert.equal(await w.status(cookie), 401);
  w.hub.onUser = undefined;
  assert.equal(await w.status(cookie), 200);
});

for (const back of [true, false]) {
  test('a token that ends between two calls is no refusal, and renewing ' + (back ? 'works' : 'still fails'), async (t) => {
    const w = await world(t);
    const { cookie } = await w.signIn();
    w.hub.broken = badGateway;
    await w.age(7 * hour + 55 * minute);
    assert.equal(await w.status(cookie), 200);
    await w.age(4 * minute + 50_000);
    w.hub.onPermission = async () => {
      w.hub.onPermission = undefined;
      if (back) w.hub.broken = undefined;
      await w.age(15_000);
    };
    assert.equal(await w.status(cookie), 200);
    assert.equal(w.hub.refreshed, back ? 1 : 0);
    w.hub.broken = undefined;
    await w.age(minute);
    assert.equal(await w.status(cookie), 200);
    assert.equal(w.hub.refreshed, 1);
  });
}

test('a refused token that should still work stops access at once, and ends the login when it is refused again', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  await w.age(2 * minute);
  w.hub.access.clear();
  assert.equal(await w.status(cookie), 401);
  assert.ok((await w.login(cookie, 'peek')).session);
  await w.age(31_000);
  assert.equal(await w.status(cookie), 401);
  assert.equal(w.hub.tried, 0);
  assert.deepEqual(await w.login(cookie, 'peek'), {});
});

const limits = {
  'a 403 with Retry-After': [403, { 'Retry-After': '60' }],
  'a 403 with nothing remaining': [403, { 'X-RateLimit-Remaining': '0' }],
  'a 403 that only says so': [403, {}, { message: 'You have exceeded a secondary rate limit.' }],
  'a 403 about abuse': [403, {}, { message: 'You have triggered an abuse detection mechanism.' }],
  'a 429': [429, {}],
};
for (const [name, [status, headers, body = {}]] of Object.entries(limits)) {
  test('a rate limit of an hour, ' + name + ', pauses access and ends nothing', async (t) => {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    let asked = 0;
    w.hub.onUser = () => {
      asked++;
      return Response.json(body, { status, headers });
    };
    await w.age(5 * minute);
    assert.equal(await w.status(cookie), 200);
    // GitHub wants a minute of quiet.
    assert.equal(await w.status(cookie), 200);
    assert.equal(asked, 1);
    for (let i = 0; i < 6; i++) {
      await w.age(10 * minute);
      assert.equal(await w.status(cookie), 401);
      assert.equal(await agent.status(), 401);
    }
    assert.equal(asked, 7);
    w.hub.onUser = undefined;
    await w.age(minute);
    assert.equal(await w.status(cookie), 200);
    assert.equal(await agent.status(), 200);
  });
}

const waits = {
  'Retry-After': [() => ({ 'Retry-After': '1800' }), 30 * minute],
  'the reset time, once nothing remains': [
    (now) => ({ 'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': String(Math.ceil(now / 1000) + 1200) }),
    20 * minute,
  ],
  'a minute, not the reset time, while requests remain': [
    (now) => ({ 'X-RateLimit-Remaining': '4000', 'X-RateLimit-Reset': String(Math.ceil(now / 1000) + 1200) }),
    minute,
  ],
  'a minute at least': [() => ({ 'Retry-After': '5' }), minute],
  'an hour at most': [() => ({ 'Retry-After': '86400' }), hour],
};
for (const [name, [headers, wait]] of Object.entries(waits)) {
  test('after a rate limit, GitHub is left alone for ' + name, async (t) => {
    const w = await world(t);
    const { cookie } = await w.signIn();
    let asked = 0;
    w.hub.onUser = () => {
      asked++;
      return Response.json({}, { status: 429, headers: headers(w.now()) });
    };
    await w.age(5 * minute);
    assert.equal(await w.status(cookie), 200);
    await w.age(wait - 5000);
    await w.status(cookie);
    assert.equal(asked, 1);
    w.hub.onUser = () => void asked++;
    await w.age(10_000);
    assert.equal(await w.status(cookie), 200);
    assert.equal(asked, 2);
  });
}

test('a 403 that GitHub explains stops access at once, and ends the login when it comes again', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  w.hub.onUser = () =>
    Response.json(
      { message: 'Resource not accessible by integration' },
      { status: 403, headers: { 'X-RateLimit-Remaining': '4999', 'X-RateLimit-Reset': '1' } },
    );
  await w.age(2 * minute);
  assert.equal(await w.status(cookie), 401);
  assert.equal(await agent.status(), 401);
  await w.age(31_000);
  assert.equal(await agent.status(), 401);
  w.hub.onUser = undefined;
  await w.age(31_000);
  assert.equal(await w.status(cookie), 401);
  assert.equal(await agent.asks(), 'refused');
  assert.deepEqual(await w.login(cookie, 'peek'), {});
});

test('a 403 page from in front of GitHub only pauses access', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  w.hub.onUser = () => new Response('<html>Forbidden</html>', { status: 403 });
  await w.age(2 * minute);
  assert.equal(await w.status(cookie), 200);
  await w.age(hour);
  assert.equal(await w.status(cookie), 401);
  w.hub.onUser = undefined;
  assert.equal(await w.status(cookie), 200);
});

test('a sign-in that is denied leaves no token behind at GitHub', async (t) => {
  const w = await world(t);
  w.hub.role = 'write';
  assert.match((await w.signIn()).to, /denied/);
  await eventually(() => w.hub.revoked.length === 1);
  w.hub.role = 'maintain';
  w.hub.onUser = badGateway;
  assert.match((await w.signIn()).to, /denied/);
  await eventually(() => w.hub.revoked.length === 2);
  assert.equal(w.hub.access.size, 0);
  // GitHub not taking it back changes nothing for the person.
  w.hub.revokeFails = true;
  assert.match((await w.signIn()).to, /denied/);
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

test('the sign-out button works the way browsers send it, and only from our own page', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  const press = async (headers) => (await w.send('/auth/logout', { method: 'POST', headers: { cookie, ...headers } })).status;
  for (const site of ['cross-site', 'same-site', 'none', undefined])
    assert.equal(await press({ origin: 'null', ...(site && { 'Sec-Fetch-Site': site }) }), 405);
  assert.equal(await press({ origin: 'https://example.invalid', 'Sec-Fetch-Site': 'same-origin' }), 405);
  assert.equal(await press({ 'Sec-Fetch-Site': 'same-origin' }), 405);
  assert.equal(await agent.status(), 200);
  // A form on a page with "no-referrer".
  assert.equal(await press({ origin: 'null', 'Sec-Fetch-Site': 'same-origin' }), 303);
  assert.deepEqual([await w.status(cookie), await agent.asks()], [401, 'signed-out']);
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
  assert.equal(await agent.asks(), 'revoked');
  assert.equal(await other.status(), 200);
  await w.logout(cookie);
  assert.equal(await other.status(), 401);
  // Only the reason is left of a grant.
  await eventually(async () => String(Object.keys(await w.login(other.grant, 'peek'))) === 'ended');
});

test('a revoked agent whose grant is still around does not keep its old login alive', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  const { delegation } = await w.login(agent.grant, 'peek');
  assert.equal((await w.access(cookie, { op: 'revoke', id: agent.id })).status, 200);
  await w.login(agent.grant, 'seed', { delegation });
  for (let i = 0; i < 19; i++) {
    await w.age(10 * day);
    assert.equal(await agent.status(), 401);
  }
  assert.equal(w.hub.tried, 0);
  assert.equal(await w.status(cookie), 401);
  // What the failed release left behind goes by itself.
  assert.ok((await w.login(agent.grant, 'ring')).delegation);
  await w.age(220 * day);
  assert.deepEqual(Object.keys(await w.login(agent.grant, 'ring')), ['ended']);
  await w.age(31 * day);
  assert.deepEqual(await w.login(agent.grant, 'ring'), {});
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
  assert.equal(await agents[0].asks(), 'limit');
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

for (const expiring of [true, false]) {
  test('a login in steady use ends with its cookie, 400 days on, ' + (expiring ? 'renewed' : 'without token expiry'), async (t) => {
    const w = await world(t, { expiring });
    const { cookie, set } = await w.signIn();
    assert.equal(set, cookie + '; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=' + cookieAge);
    const agent = await w.agent(cookie);
    for (let days = 0; days < 390; days += 10) {
      await w.age(10 * day);
      const answer = await w.get(cookie);
      assert.equal(answer.status, 200);
      // Only signing in sets the cookie. A late answer could put an old one back.
      assert.equal(answer.headers.get('set-cookie'), null);
      assert.equal(await agent.status(), 200);
    }
    await w.age(10 * day - minute);
    assert.equal(await w.status(cookie), 200);
    assert.equal(await agent.status(), 200);
    await w.age(2 * minute);
    assert.equal(await agent.status(), 401);
    assert.equal(await w.status(cookie), 401);
    assert.deepEqual(await w.login(cookie, 'ring'), {});
  });
}

test('without token expiry at GitHub, a login ends after six months without use', async (t) => {
  const w = await world(t, { expiring: false });
  const { cookie } = await w.signIn();
  for (let i = 0; i < 2; i++) {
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

const listed = async (w, cookie) => (await w.access(cookie)).json().agents;

test('the same person signing in again keeps their agents, with a new cookie and new tokens', async (t) => {
  const w = await world(t);
  let { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  const cookies = [cookie];
  for (let round = 0; round < 3; round++) {
    await w.age(2 * hour);
    const next = await w.signIn(cookie);
    assert.equal(next.to, '/');
    assert.equal(next.set, next.cookie + '; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=' + cookieAge);
    assert.ok(!cookies.includes(next.cookie));
    cookies.push((cookie = next.cookie));
    // The old cookies end right then, also before the new one is used.
    for (const old of cookies.slice(0, -1)) assert.equal(await w.status(old), 401);
    assert.equal(await w.status(cookie), 200);
    assert.equal(await agent.status(), 200);
    assert.deepEqual(await listed(w, cookie), [agent.id]);
    await eventually(() => w.hub.access.size === 1);
  }
  // It renews like any other login.
  await w.age(9 * hour);
  assert.equal(await agent.status(), 200);
  assert.equal(w.hub.refreshed, 1);
  // Revoking and signing out reach the agents as before.
  const other = await w.agent(cookie);
  assert.equal((await w.access(cookie, { op: 'revoke', id: agent.id })).status, 200);
  assert.deepEqual([await agent.asks(), await other.status()], ['revoked', 200]);
  assert.equal((await w.logout(cookie)).status, 303);
  assert.deepEqual([await other.asks(), await w.status(cookie)], ['signed-out', 401]);
  assert.equal(w.hub.access.size, 0);
});

test('another browser, another person and a login without agents share nothing', async (t) => {
  const w = await world(t);
  const first = await w.signIn();
  const agent = await w.agent(first.cookie);
  const elsewhere = await w.signIn();
  assert.deepEqual(await listed(w, elsewhere.cookie), []);
  assert.equal(await agent.status(), 200);
  // Without agents there is nothing to keep, so the old login simply ends.
  const again = await w.signIn(elsewhere.cookie);
  assert.deepEqual([await w.status(elsewhere.cookie), await w.status(again.cookie)], [401, 200]);
  assert.deepEqual(await w.login(elsewhere.cookie, 'peek'), {});
  // Somebody else at the same browser.
  const { onUser, onPermission } = w.hub;
  const [token] = w.hub.access.keys();
  const other = { id: 8, login: 'demo' };
  w.hub.onUser = (asked) => (asked === token ? undefined : Response.json(other));
  w.hub.onPermission = (asked) => (asked === token ? undefined : Response.json({ role_name: 'maintain', user: other }));
  const theirs = await w.signIn(first.cookie);
  Object.assign(w.hub, { onUser, onPermission });
  assert.deepEqual(await listed(w, theirs.cookie), []);
  assert.deepEqual([await agent.asks(), await w.status(first.cookie)], ['replaced', 401]);
});

test('agents only stay when GitHub just confirmed the old login itself', async (t) => {
  const bad = {
    refused: () => Response.json({ message: 'Bad credentials' }, { status: 401 }),
    'not answered': badGateway,
    'not answered in full': () => Response.json({}),
    'too low a role': () => Response.json({ role_name: 'write', user: { id: 7 } }),
  };
  for (const [name, answer] of Object.entries(bad)) {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    const [old] = w.hub.access.keys();
    // A clear no counts however fresh the last check is. Without an answer, that check has to be from this minute.
    if (name.startsWith('not')) await w.age(minute + 1000);
    w.hub.onPermission = (token) => (token === old ? answer() : undefined);
    const next = await w.signIn(cookie);
    assert.equal(await w.status(next.cookie), 200, name);
    assert.deepEqual(await listed(w, next.cookie), [], name);
    assert.equal(await agent.asks(), name === 'too low a role' ? 'role' : 'replaced', name);
    assert.equal(await w.status(cookie), 401, name);
  }
  const w = await world(t);
  let { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  await w.age(30_000);
  const [old] = w.hub.access.keys();
  w.hub.onPermission = (token) => (token === old ? badGateway() : undefined);
  ({ cookie } = await w.signIn(cookie));
  w.hub.onPermission = undefined;
  assert.deepEqual([await w.status(cookie), await agent.status()], [200, 200]);
  // One refusal that passes is no reason to lose them, also within the thirty seconds.
  await w.age(2 * minute);
  w.hub.onUser = bad.refused;
  assert.equal(await w.status(cookie), 401);
  w.hub.onUser = undefined;
  const next = await w.signIn(cookie);
  assert.deepEqual([await w.status(next.cookie), await agent.status()], [200, 200]);
});

test('agents wait until the browser shows its new cookie, and end when it never does', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  const lost = await w.signIn(cookie);
  // Without anybody asking, the login wakes up in time to end itself.
  const wait = await w.login(cookie, 'alarm in');
  assert.ok(wait > 9 * minute && wait <= 10 * minute, 'waits for ' + wait);
  let answered;
  const waiting = agent.status().then((status) => (answered = status));
  await delay(300);
  assert.equal(answered, undefined);
  // The page asks with the new cookie, and the agent goes on as if nothing had happened.
  assert.equal(await w.status(lost.cookie), 200);
  assert.equal(await waiting, 200);
  // This time the answer with the cookie never arrived. Trying again right away might be a second tab.
  const gone = await w.signIn(lost.cookie);
  assert.equal(await w.status(lost.cookie), 401);
  assert.equal(await agent.asks(), 500);
  assert.match((await w.signIn(lost.cookie)).to, /denied/);
  await w.age(minute + 1000);
  const back = await w.signIn(lost.cookie);
  assert.deepEqual([await w.status(back.cookie), await w.status(gone.cookie), await agent.status()], [200, 401, 200]);
  // And this time nobody comes back at all.
  const never = await w.signIn(back.cookie);
  await w.age(10 * minute + 1000);
  assert.deepEqual([await agent.status(), await w.status(never.cookie)], [401, 401]);
  assert.deepEqual(await w.login(cookie, 'ring'), {});
  assert.equal(await agent.asks(), 'replaced');
  const fresh = await w.signIn(back.cookie);
  assert.deepEqual(await listed(w, fresh.cookie), []);
});

test('two tabs that sign in at the same moment end up with one login and all agents', async (t) => {
  for (const shown of [true, false]) {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    const first = await w.signIn(cookie);
    if (shown) assert.equal(await w.status(first.cookie), 200);
    // The second tab left with the old cookie. It gets none, so the browser keeps the first one's.
    const second = await w.signIn(cookie);
    assert.deepEqual([second.to, second.set], ['/?access=denied', undefined]);
    assert.deepEqual([await w.status(first.cookie), await agent.status()], [200, 200]);
    assert.deepEqual(await listed(w, first.cookie), [agent.id]);
    await eventually(() => w.hub.access.size === 1);
  }
});

// Somebody else signs in, or GitHub doesn't confirm the login. `old` is the login's own token.
const strangers = {
  'another person': (hub, old) => {
    const other = { id: 8, login: 'demo' };
    hub.onUser = (token) => (token === old ? undefined : Response.json(other));
    hub.onPermission = (token) =>
      token === old ? undefined : Response.json({ role_name: 'maintain', user: { id: other.id } });
  },
  'a login GitHub refuses': (hub, old) => {
    hub.onUser = (token) => (token === old ? Response.json({}, { status: 401 }) : undefined);
  },
  'a login GitHub says nothing about': (hub, old) => {
    hub.onUser = (token) => (token === old ? badGateway() : undefined);
  },
};
const sole = (w) => {
  assert.equal(w.hub.access.size, 1);
  return [...w.hub.access.keys()][0];
};

test('an old cookie that comes back takes the login over with a new sign-in, and only then', async (t) => {
  for (const sinceThen of [1, 3]) {
    const w = await world(t);
    const { cookie: restored } = await w.signIn();
    const agent = await w.agent(restored);
    let cookie = restored;
    for (let i = 0; i < sinceThen; i++) {
      ({ cookie } = await w.signIn(cookie));
      assert.equal(await w.status(cookie), 200);
    }
    // Nine minutes on, it could still be a sign-in that left before the last one.
    await w.age(9 * minute);
    assert.deepEqual(await w.signIn(restored).then(({ to, set }) => [to, set]), ['/?access=denied', undefined]);
    assert.deepEqual([await w.status(cookie), await agent.status()], [200, 200]);
    await w.age(minute + 1000);
    // By itself it opens nothing.
    assert.deepEqual([await w.status(restored), (await w.access(restored)).status], [401, 401]);
    const back = await w.signIn(restored);
    assert.deepEqual([await w.status(back.cookie), await w.status(cookie), await w.status(restored)], [200, 401, 401]);
    assert.deepEqual([await listed(w, back.cookie), await agent.status()], [[agent.id], 200]);
    await eventually(() => w.hub.access.size === 1);
  }
  for (const [name, act] of Object.entries(strangers)) {
    const w = await world(t);
    const { cookie: restored } = await w.signIn();
    const agent = await w.agent(restored);
    const { cookie } = await w.signIn(restored);
    assert.equal(await w.status(cookie), 200);
    await w.age(hour);
    await eventually(() => w.hub.access.size === 1);
    act(w.hub, sole(w));
    const next = await w.signIn(restored);
    assert.deepEqual([await w.status(next.cookie), await w.status(cookie)], [200, 401], name);
    assert.deepEqual([await listed(w, next.cookie), await agent.asks()], [[], 'replaced'], name);
  }
});

test('a login that can’t go on ends in the same step, so no newer cookie can show up in between', async (t) => {
  for (const [name, act] of Object.entries(strangers))
    for (const when of ['before', 'after']) {
      const w = await world(t);
      const { cookie } = await w.signIn();
      const agent = await w.agent(cookie);
      // The browser gets a newer cookie, but doesn't show it for over a minute.
      const newer = await w.signIn(cookie);
      await w.age(minute + 1000);
      await eventually(() => w.hub.access.size === 1);
      act(w.hub, sole(w));
      await w.login('any', when, 'continueAs');
      const signing = w.signIn(cookie);
      await eventually(() => w.login('any', 'reached'));
      await w.status(newer.cookie);
      await w.login('any', 'go');
      const late = await signing;
      Object.assign(w.hub, { onUser: undefined, onPermission: undefined });
      // The browser has the cookie that arrived last. Its agents are the ones that work.
      const list = await listed(w, late.cookie ?? newer.cookie);
      assert.equal((await agent.asks()) === 200, !!list?.includes(agent.id), name + ', ' + when + ': works unseen');
      if (when === 'after') assert.equal(await agent.asks(), 'replaced', name);
      if (when === 'after') assert.equal(await w.status(newer.cookie), 401, name);
    }
});

test('wherever ending the old login stops, no agent works that the browser can’t see', async (t) => {
  for (let n = 1, writes = n; writes >= n; n++) {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    strangers['another person'](w.hub, sole(w));
    await w.stop(n);
    const next = await w.signIn(cookie).catch(() => ({}));
    writes = await w.stop(0);
    Object.assign(w.hub, { onUser: undefined, onPermission: undefined });
    const list = await listed(w, next.cookie ?? cookie);
    assert.equal((await agent.asks()) === 200, !!list?.includes(agent.id), n + ': works unseen');
    // And nobody is locked out.
    const again = await w.signIn(next.cookie ?? cookie);
    assert.equal(await w.status(again.cookie), 200, String(n));
  }
});

test('an answer that gets lost after the login changed hands doesn’t deny the sign-in', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  await w.login('any', 'fail', 'continueAs', 1, 'done');
  const next = await w.signIn(cookie);
  assert.deepEqual([next.to, await w.status(next.cookie), await w.status(cookie)], ['/', 200, 401]);
  assert.deepEqual([await listed(w, next.cookie), await agent.status()], [[agent.id], 200]);
  // The same when there is nothing to keep and the old login ended.
  assert.equal((await w.access(next.cookie, { op: 'revoke' })).status, 200);
  await w.login('any', 'fail', 'continueAs', 1, 'done');
  const last = await w.signIn(next.cookie);
  assert.deepEqual([last.to, await w.status(last.cookie), await w.status(next.cookie)], ['/', 200, 401]);
  await eventually(() => w.hub.access.size === 1);
});

test('signing out after a lost answer and before the next try is final', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  await w.login('any', 'fail', 'continueAs', 1, 'sign out');
  const denied = await w.signIn(cookie);
  assert.deepEqual([denied.to, denied.set], ['/?access=denied', undefined]);
  assert.deepEqual([await w.status(cookie), await agent.asks()], [401, 'signed-out']);
  await eventually(() => w.hub.access.size === 0);
  // Signing in again works.
  const next = await w.signIn(cookie);
  assert.deepEqual([next.to, await w.status(next.cookie), await agent.status()], ['/', 200, 401]);
});

test('the alarm after a refusal rings when GitHub may be asked again, however slow storage is', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  await w.age(2 * minute);
  w.hub.onUser = () => Response.json({}, { status: 401 });
  await w.login('any', 'slow', 1000);
  assert.equal(await w.status(cookie), 401);
  await w.login('any', 'slow', 0);
  w.hub.onUser = undefined;
  const { doubt } = (await w.login(cookie, 'peek')).session;
  assert.ok(doubt);
  // Only this test's own clock counts again, without what storage added to the Worker's.
  await w.age(0);
  const wait = await w.login(cookie, 'alarm in');
  assert.ok(wait > 25_000 && wait <= 30_000, 'waits for ' + wait);
  await w.age(wait);
  assert.equal((await w.login(cookie, 'ring')).session.doubt, undefined);
});

const meanwhile = {
  'a revoke': async (w, cookie, agent) => {
    assert.equal((await w.access(cookie, { op: 'revoke', id: agent.id })).status, 200);
    return 'revoked';
  },
  'revoking all': async (w, cookie) => {
    assert.equal((await w.access(cookie, { op: 'revoke' })).status, 200);
    return 'revoked';
  },
  'the agent’s own revoke': async (w, _, agent) => {
    assert.equal((await w.send('/maintainer-access', { method: 'DELETE', headers: agent.headers })).status, 200);
    return 'no reason';
  },
  'signing out': async (w, cookie) => {
    assert.equal((await w.logout(cookie)).status, 303);
    return 'signed-out';
  },
  'ten more agents': async (w, cookie, _, more) => {
    const approved = await Promise.all(more.map(({ id }) => w.access(cookie, { op: 'authorize', id })));
    assert.ok(approved.every((a) => a.status === 200));
    return 'limit';
  },
};
for (const [name, act] of Object.entries(meanwhile))
  test(name + ' while the same person signs in again always wins', async (t) => {
    // While GitHub looks at the old token, while it looks at the new one, and between two writes of the change.
    for (const when of ['old', 'new', 'change']) {
      const w = await world(t);
      const { cookie } = await w.signIn();
      const agent = await w.agent(cookie);
      const more = [];
      while (name.startsWith('ten') && more.length < 10) more.push(await w.agent());
      const [old] = w.hub.access.keys();
      let release,
        reached = false;
      const held = new Promise((resolve) => (release = resolve));
      const hold = async () => {
        reached = true;
        await held;
      };
      if (when === 'change') await w.login('any', 'before', 'continueAs');
      else w.hub.onPermission = (token) => ((token === old) === (when === 'old') && !reached ? hold() : undefined);
      const signing = w.signIn(cookie);
      if (when === 'change') await eventually(() => w.login('any', 'reached'));
      else await eventually(() => reached);
      const acting = act(w, cookie, agent, more);
      // Whoever asks while GitHub looks at the old token waits for the same answer.
      if (when === 'old') await delay(50).then(release);
      const why = await acting;
      if (when === 'change') await w.login('any', 'go');
      release();
      const next = await signing;
      const current = next.cookie ?? cookie;
      await w.status(current);
      assert.equal(await agent.status(), 401, when);
      assert.equal(await agent.asks(), why, when);
      assert.ok(!(await listed(w, current))?.includes(agent.id), when);
    }
  });

test('signing out with the old cookie ends the new login too, when both were on their way', async (t) => {
  for (const shown of [false, true]) {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    const next = await w.signIn(cookie);
    if (shown) assert.equal(await w.status(next.cookie), 200);
    await w.logout(cookie);
    assert.deepEqual([await w.status(next.cookie), await agent.asks()], [401, 'signed-out']);
  }
  // One from long ago does too: whoever still has it is the person who signed in with it.
  for (const steps of [1, 2]) {
    const w = await world(t);
    const cookies = [(await w.signIn()).cookie];
    const agent = await w.agent(cookies[0]);
    for (let i = 0; i < 2; i++) {
      cookies.push((await w.signIn(cookies[i])).cookie);
      assert.equal(await w.status(cookies[i + 1]), 200);
    }
    await w.age(20 * day);
    await w.logout(cookies[2 - steps]);
    assert.deepEqual([await w.status(cookies[2]), await agent.asks()], [401, 'signed-out']);
    assert.equal(w.hub.access.size, 0);
  }
});

// Start a sign-in that hangs while GitHub looks at its new token.
const hanging = async (w, cookie) => {
  const known = new Set(w.hub.access.keys());
  let release, reached;
  const held = new Promise((resolve) => (release = resolve));
  w.hub.onUser = async (token) => {
    if (reached || known.has(token)) return;
    reached = true;
    await held;
  };
  const done = w.signIn(cookie);
  await eventually(() => reached);
  return () => (release(), done);
};

test('a sign-in that finishes late never takes the place of later ones, however many there were', async (t) => {
  for (const more of [1, 2, 3, 5]) {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    const finish = await hanging(w, cookie);
    let current = cookie;
    for (let i = 0; i < more; i++) {
      current = (await w.signIn(current)).cookie;
      assert.equal(await w.status(current), 200);
    }
    // Longer than all of its questions to GitHub can take together.
    await w.age(2 * minute);
    const late = await finish();
    assert.deepEqual([late.to, late.set], ['/?access=denied', undefined], String(more));
    assert.deepEqual([await w.status(current), await agent.status()], [200, 200]);
    assert.deepEqual(await listed(w, current), [agent.id]);
    // Its token isn't left behind either.
    await eventually(() => w.hub.access.size === 1);
  }
});

test('a sign-out that arrives late ends the login, however many sign-ins there were since', async (t) => {
  const w = await world(t);
  const first = await w.signIn();
  const agent = await w.agent(first.cookie);
  let { cookie } = first;
  for (let i = 0; i < 3; i++) {
    ({ cookie } = await w.signIn(cookie));
    assert.equal(await w.status(cookie), 200);
  }
  // Its answer also takes the newest cookie from the browser.
  await w.logout(first.cookie);
  assert.deepEqual([await w.status(cookie), await agent.asks()], [401, 'signed-out']);
});

// One browser with several tabs. They share its cookies: a request carries the ones from when it left, and an answer
// changes them when it arrives.
function browser(w) {
  const jar = new Map();
  const line = () => [...jar].map((pair) => pair.join('=')).join('; ');
  const go = async (path, init = {}) => {
    const res = await w.send(path, { ...init, headers: { ...init.headers, cookie: line() } });
    await init.arrives;
    for (const set of res.headers.getSetCookie()) {
      const [, name, value, age] = /^([^=]+)=([^;]*);.*Max-Age=(\d+)/.exec(set);
      if (Number(age)) jar.set(name, value);
      else jar.delete(name);
    }
    return res;
  };
  const me = {
    jar,
    start: async () => new URL((await go('/auth/login')).headers.get('location')).searchParams.get('state'),
    finish: async (state, init) => (await go('/auth/callback?code=demo&state=' + state, init)).headers.get('location'),
    signIn: async () => me.finish(await me.start()),
    /** A sign-in that waits for GitHub until the function it returns is called. */
    hang: async () => {
      const state = await me.start();
      const known = new Set(w.hub.access.keys());
      const others = w.hub.onUser;
      let release, mine;
      const held = new Promise((resolve) => (release = resolve));
      w.hub.onUser = async (token) => {
        if (token !== mine && (mine || known.has(token))) return others?.(token);
        mine = token;
        await held;
      };
      const done = me.finish(state);
      await eventually(() => mine);
      return () => (release(), done);
    },
    logout: (init) => go('/auth/logout', { method: 'POST', ...init, headers: { origin } }),
    status: () => w.status(line()),
    agent: () => w.agent(line()),
    listed: () => listed(w, line()),
  };
  return me;
}
// What a browser can have when a sign-in begins, and the agents in it.
const beforehand = {
  'nobody signed in': async () => [],
  'a login without agents': async (b) => (await b.signIn(), []),
  'a login with an agent': async (b) => (await b.signIn(), [await b.agent()]),
};
const works = (agents) => Promise.all(agents.map((agent) => agent.status()));

test('a sign-in that finishes late leaves the browser with the login it has, in either order', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand))
    for (const order of ['the first tab is late', 'the second tab is late']) {
      const w = await world(t);
      const b = browser(w);
      const agents = await prepare(b);
      const first = await b.hang();
      const second = await b.hang();
      const [soon, late] = order.startsWith('the first') ? [second, first] : [first, second];
      assert.equal(await soon(), '/', name);
      assert.equal(await b.status(), 200);
      agents.push(await b.agent());
      await w.age(80_000);
      assert.equal(await late(), '/', name + ', ' + order);
      // Everybody who was approved still works, and the browser lists them.
      assert.equal(await b.status(), 200);
      assert.deepEqual(await b.listed(), agents.map((agent) => agent.id), name + ', ' + order);
      assert.deepEqual(await works(agents), agents.map(() => 200));
      await eventually(() => w.hub.access.size === 1);
      // Nobody is locked out, and the next sign-in keeps the agents as always.
      assert.equal(await b.signIn(), '/');
      assert.deepEqual([await b.status(), await b.listed()], [200, agents.map((agent) => agent.id)]);
      assert.deepEqual(await works(agents), agents.map(() => 200));
      await b.logout();
      assert.deepEqual([await b.status(), ...(await works(agents))], [401, ...agents.map(() => 401)]);
    }
});

test('a sign-in that finishes late doesn’t move a login whose new cookie wasn’t shown for a while', async (t) => {
  const w = await world(t);
  const b = browser(w);
  await b.signIn();
  const agent = await b.agent();
  const late = await b.hang();
  assert.equal(await b.signIn(), '/');
  await w.age(minute + 1000);
  assert.equal(await late(), '/');
  assert.deepEqual([await b.status(), await b.listed(), await agent.status()], [200, [agent.id], 200]);
});

test('a sign-in from before a sign-out doesn’t undo it', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand))
    for (const again of [false, true]) {
      const w = await world(t);
      const b = browser(w);
      const agents = await prepare(b);
      const late = await b.hang();
      // The other tab signs in and approves an agent first, or only signs out.
      if (again) {
        assert.equal(await b.signIn(), '/');
        agents.push(await b.agent());
      }
      await b.logout();
      // Nobody is sent to check their role for this.
      assert.equal(await late(), '/', name);
      assert.ok(!b.jar.has('__Host-gather-login'));
      assert.equal(await b.status(), 401, name);
      assert.deepEqual(await Promise.all(agents.map((agent) => agent.asks())), agents.map(() => 'signed-out'));
      await eventually(() => w.hub.access.size === 0);
      assert.equal(await b.signIn(), '/');
      assert.deepEqual([await b.status(), await b.listed()], [200, []]);
    }
});

test('a sign-out whose answer arrives late ends the login the browser got meanwhile', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand)) {
    const w = await world(t);
    const b = browser(w);
    const agents = await prepare(b);
    const soon = await b.hang();
    // It leaves with the old cookie and takes the new one along, because its answer comes last.
    await w.login('any', 'before', 'signOut');
    const out = b.jar.has('__Host-gather') && b.logout();
    if (out) await eventually(() => w.login('any', 'reached'));
    assert.equal(await soon(), '/', name);
    agents.push(await b.agent());
    await w.login('any', 'go');
    await (out || b.logout());
    assert.equal(await b.status(), 401);
    assert.deepEqual(await Promise.all(agents.map((agent) => agent.asks())), agents.map(() => 'signed-out'), name);
  }
});

test('a sign-in that left with the old cookie, and arrives after another one is done, is late too', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand)) {
    const w = await world(t);
    const b = browser(w);
    const agents = await prepare(b);
    const soon = await b.hang();
    const state = await b.start();
    await w.login('any', 'before', 'enter');
    const late = b.finish(state);
    await eventually(() => w.login('any', 'reached'));
    assert.equal(await soon(), '/', name);
    agents.push(await b.agent());
    await w.login('any', 'go');
    assert.equal(await late, '/', name);
    assert.deepEqual([await b.listed(), await works(agents)], [agents.map((agent) => agent.id), agents.map(() => 200)]);
  }
});

test('whoever is still at GitHub while another tab signs in or out can go on', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand)) {
    const w = await world(t);
    const b = browser(w);
    const agents = await prepare(b);
    const other = await b.hang();
    let state = await b.start();
    assert.equal(await other(), '/');
    agents.push(await b.agent());
    // That answer ended the attempt of this tab, as it always did. It comes back with the newest login the next time.
    assert.equal(await b.finish(state), '/?access=denied');
    state = await b.start();
    assert.equal(await b.finish(state), '/', name);
    assert.deepEqual([await b.listed(), await works(agents)], [agents.map((agent) => agent.id), agents.map(() => 200)]);
    state = await b.start();
    await b.logout();
    assert.equal(await b.finish(state), '/', name);
    assert.deepEqual([await b.status(), await b.listed()], [200, []]);
  }
});

test('after an answer that got lost, the browser can sign in again at once', async (t) => {
  const w = await world(t);
  const b = browser(w);
  const state = await b.start();
  const before = new Map(b.jar);
  assert.equal(await b.finish(state), '/');
  b.jar.clear();
  for (const [name, value] of before) b.jar.set(name, value);
  assert.equal(await b.status(), 401);
  assert.equal(await b.signIn(), '/');
  assert.equal(await b.status(), 200);
});

test('a tab from before sign-ins took turns can finish, and so can the ones after it', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand)) {
    const w = await world(t);
    const b = browser(w);
    const agents = await prepare(b);
    const state = await b.start();
    const key = b.jar.get('__Host-gather-login');
    const { attempt } = await w.login(key, 'peek');
    delete attempt.seen;
    await w.login(key, 'seed', { attempt });
    b.jar.delete('__Host-gather-browser');
    assert.equal(await b.finish(state), '/', name);
    assert.deepEqual([await b.listed(), await works(agents)], [agents.map((agent) => agent.id), agents.map(() => 200)]);
    await b.logout();
    assert.equal(await b.status(), 401);
    assert.equal(await b.signIn(), '/');
    assert.equal(await b.status(), 200);
  }
});

test('a sign-out while a sign-in is being written down ends that one too', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand))
    for (const [when, method, cookieless] of [
      ['after', 'take'],
      ['after', 'take', true],
      ['before', 'continueAs'],
      ['after', 'continueAs'],
    ]) {
      // Nobody has a login to go on with.
      if ((method === 'continueAs' || cookieless) && name === 'nobody signed in') continue;
      const step = [name, when, method, cookieless].join(', ');
      const w = await world(t);
      const b = browser(w);
      const agents = await prepare(b);
      const state = await b.start();
      await w.login('any', when, method);
      const finishing = b.finish(state);
      await eventually(() => w.login('any', 'reached'));
      // Even if the browser doesn't show which login it had.
      if (cookieless) b.jar.delete('__Host-gather');
      // While the login is being written down, the sign-out waits for it.
      const out = b.logout();
      if (method === 'take') await out;
      else await delay(100);
      await w.login('any', 'go');
      assert.equal(await finishing, '/', step);
      await out;
      assert.deepEqual([b.jar.has('__Host-gather'), await b.status()], [false, 401], step);
      assert.deepEqual(await Promise.all(agents.map((agent) => agent.asks())), agents.map(() => 'signed-out'), step);
      // No login is left, with or without a cookie that leads to it.
      await eventually(() => w.hub.access.size === 0);
      assert.equal(await b.signIn(), '/');
      assert.deepEqual([await b.status(), await b.listed()], [200, []]);
    }
});

test('a sign-in that stops for a while after its turn leaves the browser with the one from another tab', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand))
    for (const [when, method, pause] of [
      ['after', 'take', 0],
      ['after', 'take', 2 * minute],
      ['before', 'take', 0],
    ]) {
      const step = [name, when, method, pause].join(', ');
      const w = await world(t);
      const b = browser(w);
      const agents = await prepare(b);
      const state = await b.start();
      await w.login('any', when, method, true);
      const late = b.finish(state);
      await eventually(() => w.login('any', 'reached'));
      const before = b.jar.get('__Host-gather');
      const { turn } = await w.login('browser:' + b.jar.get('__Host-gather-browser'), 'peek');
      await w.age(pause);
      let other = await b.signIn();
      // Right after the first tab took over this login, the second one is asked to try again, and the first one goes on.
      if (other !== '/') {
        assert.deepEqual([name, pause, other], ['a login with an agent', 0, '/?access=denied']);
        await w.login('any', 'go');
        assert.equal(await late, '/', step);
      } else {
        agents.push(await b.agent());
        const mine = b.jar.get('__Host-gather');
        assert.notEqual(mine, before);
        await w.login('any', 'go');
        assert.equal(await late, '/', step);
        assert.equal(b.jar.get('__Host-gather'), mine, step);
        if (when === 'after') assert.deepEqual(await w.login(turn.cookie, 'peek'), {}, step);
      }
      assert.deepEqual([await b.status(), await b.listed()], [200, agents.map((agent) => agent.id)], step);
      assert.deepEqual(await works(agents), agents.map(() => 200), step);
      // Nothing is left of the other one, here or at GitHub.
      await eventually(() => w.hub.access.size === 1);
    }
});

test('a tab that signs in while the login of another one is being written down waits for it', async (t) => {
  for (const when of ['before', 'after']) {
    const w = await world(t);
    const b = browser(w);
    await b.signIn();
    const agent = await b.agent();
    const state = await b.start();
    await w.login('any', when, 'continueAs', true);
    const first = b.finish(state);
    await eventually(() => w.login('any', 'reached'));
    const second = b.signIn();
    await delay(300);
    await w.login('any', 'go');
    assert.equal(await first, '/', when);
    await second;
    assert.deepEqual([await b.status(), await b.listed(), await agent.status()], [200, [agent.id], 200], when);
    await eventually(() => w.hub.access.size === 1);
  }
});

test('a sign-in that couldn’t be written down gives the turn back', async (t) => {
  const w = await world(t);
  const b = browser(w);
  await b.signIn();
  const agent = await b.agent();
  const other = await b.hang();
  await w.login('any', 'fail', 'continueAs', 2);
  assert.equal(await b.signIn(), '/?access=denied');
  // So the other tab isn't late.
  const before = b.jar.get('__Host-gather');
  assert.equal(await other(), '/');
  assert.notEqual(b.jar.get('__Host-gather'), before);
  assert.deepEqual([await b.status(), await b.listed(), await agent.status()], [200, [agent.id], 200]);
});

// What happens when the object with the turn is reset while the login is being written down.
const afterReset = {
  'nothing else': async (w, b, agents, finishing) => {
    const before = b.jar.get('__Host-gather');
    await w.login('any', 'go');
    assert.equal(await finishing, '/');
    assert.notEqual(b.jar.get('__Host-gather'), before);
    return agents;
  },
  'a sign-out': async (w, b, agents, finishing) => {
    await b.logout();
    await w.login('any', 'go');
    assert.equal(await finishing, '/');
    assert.deepEqual([b.jar.has('__Host-gather'), await b.status()], [false, 401]);
    assert.deepEqual(await Promise.all(agents.map((agent) => agent.asks())), agents.map(() => 'signed-out'));
    await eventually(() => w.hub.access.size === 0);
    assert.equal(await b.signIn(), '/');
    return [];
  },
  'no answer from the earlier login': async (w, b, agents, finishing) => {
    const before = b.jar.get('__Host-gather');
    await w.login('any', 'go');
    assert.equal(await finishing, '/?access=denied');
    assert.equal(b.jar.get('__Host-gather'), before);
    return agents;
  },
};
test('a sign-in goes on when the object with its turn is reset meanwhile', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand))
    for (const when of ['before', 'after'])
      for (const [what, act] of Object.entries(afterReset)) {
        const fails = what.startsWith('no answer');
        // Nobody has a login to go on with, and one that fails doesn't get to 'after'.
        if (name === 'nobody signed in' || (fails && when === 'after')) continue;
        const step = [name, when, what].join(', ');
        const w = await world(t);
        const b = browser(w);
        const agents = await prepare(b);
        const state = await b.start();
        if (fails) await w.login('any', 'fail', 'continueAs', 2);
        await w.login('any', when, 'continueAs', true);
        await w.login('any', 'resets');
        const finishing = b.finish(state);
        await eventually(() => w.login('any', 'reached'));
        await delay(50);
        const left = await act(w, b, agents, finishing);
        // Also once GitHub is asked again.
        for (const pause of [0, 2 * minute]) {
          await w.age(pause);
          assert.deepEqual([await b.status(), await b.listed()], [200, left.map((agent) => agent.id)], step);
          assert.deepEqual(await works(left), left.map(() => 200), step);
        }
        await eventually(() => w.hub.access.size === 1);
      }
});

test('a sign-in that is late after all leaves the earlier login its new tokens', async (t) => {
  for (const [name, prepare] of Object.entries(beforehand)) {
    const w = await world(t);
    const b = browser(w);
    const agents = await prepare(b);
    const state = await b.start();
    await w.login('any', 'after', 'take', true);
    const finishing = b.finish(state);
    await eventually(() => w.login('any', 'reached'));
    // Another tab has the turn now, but didn't get any further.
    const shared = 'browser:' + b.jar.get('__Host-gather-browser');
    const { turn } = await w.login(shared, 'peek');
    await w.login(shared, 'seed', { turn: { ...turn, id: 'next', cookie: '0'.repeat(64) } });
    const before = b.jar.get('__Host-gather');
    await w.login('any', 'go');
    assert.equal(await finishing, '/', name);
    assert.equal(b.jar.get('__Host-gather'), before, name);
    assert.deepEqual(await w.login(turn.cookie, 'peek'), {}, name);
    // Only a login that goes on has a token.
    await eventually(() => w.hub.access.size === agents.length);
    await w.age(minute + 1000);
    assert.equal(await b.signIn(), '/', name);
    assert.deepEqual([await b.status(), await b.listed()], [200, agents.map((agent) => agent.id)], name);
    assert.deepEqual(await works(agents), agents.map(() => 200), name);
    await eventually(() => w.hub.access.size === 1);
  }
});

test('whichever write fails during a sign-in, the browser has a login that works', async (t) => {
  for (let n = 1, writes = n; n <= writes + 1; n++) {
    const w = await world(t);
    const b = browser(w);
    await b.signIn();
    const agent = await b.agent();
    const state = await b.start();
    await w.skip(n);
    await b.finish(state);
    writes = await w.stop(0);
    assert.deepEqual([await b.status(), await b.listed(), await agent.status()], [200, [agent.id], 200], String(n));
    await eventually(() => w.hub.access.size === 1);
  }
});

test('a sign-in that was denied writes nothing down afterwards', async (t) => {
  const w = await world(t);
  const b = browser(w);
  await b.signIn();
  const agent = await b.agent();
  const state = await b.start();
  await w.login('any', 'resets', 'early');
  assert.equal(await b.finish(state), '/?access=denied');
  await eventually(() => w.login('any', 'reached'));
  await w.age(2 * minute);
  assert.deepEqual([await b.status(), await b.listed(), await agent.status()], [200, [agent.id], 200]);
  await eventually(() => w.hub.access.size === 1);
});

test('an approval that crosses a sign-out or a revocation isn’t reported as given', async (t) => {
  for (const when of ['before', 'after'])
    for (const act of ['sign out', 'revoke']) {
      // Revoking everybody first says nothing about the one that is approved after it.
      if (when === 'before' && act === 'revoke') continue;
      const w = await world(t);
      const b = browser(w);
      await b.signIn();
      const key = b.jar.get('__Host-gather');
      const cookie = '__Host-gather=' + key;
      const agent = await w.agent();
      await w.login('any', when, 'addAgent');
      const approving = w.access(cookie, { op: 'authorize', id: agent.id });
      await eventually(() => w.login('any', 'reached'));
      await (act === 'revoke' ? w.access(cookie, { op: 'revoke' }) : b.logout());
      await w.login('any', 'go');
      assert.equal((await approving).status, 409, when + ', ' + act);
      assert.equal(await agent.status(), 401);
      assert.equal((await w.login(agent.grant, 'peek')).delegation, undefined);
      if (act === 'sign out') assert.deepEqual(await w.login(key, 'peek'), {});
    }
});

test('a failure without a message is passed on as it is', async (t) => {
  const w = await world(t);
  for (const thrown of [{ code: 7 }, 'Storage failed', null]) {
    await w.login('any', 'throws', 'turn', thrown);
    const { status, text } = await w.send('/auth/login');
    assert.equal(status, 500);
    assert.ok(!text.includes('TypeError'), JSON.stringify(thrown));
  }
});

// While a new version goes out, a Worker and an object can be from different ones for a moment.
test('a Worker can work with objects from before sign-ins took turns', async (t) => {
  for (const missing of [['turn', 'enter', 'take', 'leave'], ['take']])
    for (const [name, prepare] of Object.entries(beforehand)) {
      const step = name + ', without ' + missing;
      const w = await world(t);
      const b = browser(w);
      await w.login('any', 'older', missing);
      const agents = await prepare(b);
      assert.equal(await b.signIn(), '/', step);
      agents.push(await b.agent(), await b.agent());
      assert.deepEqual(await b.listed(), agents.map((agent) => agent.id), step);
      assert.deepEqual(await works(agents), agents.map(() => 200), step);
      assert.equal((await b.logout()).status, 303);
      assert.deepEqual([await b.status(), ...(await works(agents))], [401, ...agents.map(() => 401)], step);
      assert.equal(await b.signIn(), '/', step);
      assert.equal(await b.status(), 200);
    }
});

test('objects answer a Worker from before sign-ins took turns the way it expects', async (t) => {
  const w = await world(t);
  const b = browser(w);
  const state = await b.start();
  const key = b.jar.get('__Host-gather-login');
  const { verifier } = (await w.login(key, 'peek')).attempt;
  assert.equal(await w.login(key, 'consume', state), verifier);
  await b.signIn();
  const cookie = b.jar.get('__Host-gather');
  const ids = Array.from({ length: 11 }, () => randomBytes(32).toString('hex'));
  for (const id of ids.slice(0, 10)) assert.deepEqual((await w.login(cookie, 'addAgent', id)).evicted, []);
  assert.deepEqual(await w.login(cookie, 'addAgent', ids[10]), { agents: ids.slice(1), evicted: [ids[0]] });
  await b.logout();
  assert.deepEqual(await w.login(cookie, 'addAgent', ids[0]), { agents: [], evicted: [] });
});

test('a sign-in that can’t find out about the other tabs is denied', async (t) => {
  for (const method of ['enter', 'take']) {
    const w = await world(t);
    const b = browser(w);
    await b.signIn();
    const agent = await b.agent();
    const state = await b.start();
    await w.login('any', 'fail', method, 1);
    assert.equal(await b.finish(state), '/?access=denied', method);
    assert.deepEqual([await b.status(), await b.listed(), await agent.status()], [200, [agent.id], 200]);
    await eventually(() => w.hub.access.size === 1);
  }
});

test('wherever a sign-in or a sign-out stops, no agent works that the browser can’t see', async (t) => {
  for (const act of ['signIn', 'logout'])
    for (const [name, prepare] of Object.entries(beforehand))
      // Until one round in which nothing stopped.
      for (let n = 1, writes = n; n <= writes + 1; n++) {
        const w = await world(t);
        const b = browser(w);
        const agents = await prepare(b);
        await w.stop(n);
        await b[act]().catch(() => {});
        writes = await w.stop(0);
        const step = [act, name, n].join(', ');
        const list = (await b.listed()) ?? [];
        // One that waits for the browser is as good as one that works.
        for (const agent of agents) assert.equal((await agent.status()) === 200, list.includes(agent.id), step);
        assert.equal(await b.signIn(), '/', step);
        assert.equal(await b.status(), 200, step);
      }
});

test('what the sign-ins of a browser share says nothing about anybody, and goes after twenty minutes', async (t) => {
  const w = await world(t);
  const b = browser(w);
  await b.signIn();
  const name = 'browser:' + b.jar.get('__Host-gather-browser');
  const { turn, ...rest } = await w.login(name, 'peek');
  assert.deepEqual([Object.keys(turn).sort(), rest], [['cookie', 'expires', 'id'], {}]);
  assert.ok(!Object.values(turn).includes(b.jar.get('__Host-gather')));
  // By itself it opens nothing.
  assert.equal(await w.status('__Host-gather=' + b.jar.get('__Host-gather-browser')), 401);
  // An alarm that was already on its way when a newer turn began.
  assert.deepEqual((await w.login(name, 'ring')).turn, turn);
  await w.age(20 * minute + 1000);
  assert.deepEqual(await w.login(name, 'ring'), {});
  assert.equal(await b.status(), 200);
  assert.equal(await b.signIn(), '/');
});

test('a login in doubt is still asked about after the browser showed its new cookie', async (t) => {
  for (const answer of [() => Response.json({}, { status: 401 }), badGateway]) {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    const next = await w.signIn(cookie);
    // Another try, and GitHub refuses the login's own token.
    w.hub.onUser = () => Response.json({}, { status: 401 });
    assert.match((await w.signIn(cookie)).to, /denied/);
    assert.ok((await w.login(cookie, 'peek')).session.doubt);
    w.hub.onUser = answer;
    assert.equal(await w.status(next.cookie), 401);
    assert.equal((await w.login(cookie, 'peek')).session.unclaimed, false);
    // Nobody asks any more. The alarms do.
    let rings = 0;
    while ((await w.login(cookie, 'peek')).session) {
      const wait = await w.login(cookie, 'alarm in');
      assert.ok(wait <= 30_000, 'waits for ' + wait);
      await w.age(Math.max(wait, 0) + 1);
      await w.login(cookie, 'ring');
      assert.ok(++rings < 130);
    }
    assert.equal(await agent.asks(), 'refused');
    assert.ok(answer === badGateway ? rings > 100 : rings <= 2, String(rings));
  }
});

test('whoever was already asking when the same person signed in again waits like everybody else', async (t) => {
  for (const shown of [false, true]) {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    await w.age(2 * minute);
    let release,
      reached = false;
    const held = new Promise((resolve) => (release = resolve));
    const [old] = w.hub.access.keys();
    w.hub.onUser = async (token) => {
      if (token !== old || reached) return;
      reached = true;
      await held;
    };
    const before = [agent.status(), w.status(cookie)];
    await eventually(() => reached);
    // The login changes hands while they wait for GitHub.
    const { session } = await w.login(cookie, 'peek');
    const next = 'ghu_next';
    w.hub.access.set(next, { refresh: 'ghr_next', ends: w.now() + 8 * hour });
    const change = { token: next, refresh: 'ghr_next', checked: w.now(), access: w.now() + 8 * hour, since: w.now() };
    await w.login(cookie, 'seed', { session: { ...session, ...change, cookie: 'f'.repeat(64), unclaimed: !shown } });
    release();
    // Once the new cookie was shown, agents go on. The old cookie never does.
    assert.deepEqual(await Promise.all(before), shown ? [200, 401] : [401, 401], String(shown));
  }
});

test('wherever signing in again stops, no agent works that the browser can’t see and revoke', async (t) => {
  let stopped = 0;
  for (let n = 1; ; n++) {
    const w = await world(t);
    const { cookie: old } = await w.signIn();
    const agents = [await w.agent(old), await w.agent(old)];
    // Everything from write number n on is lost, up to the first look with the new cookie.
    await w.stop(n);
    const next = await w.signIn(old).catch(() => ({}));
    if (next.cookie) await w.status(next.cookie);
    const writes = await w.stop(0);
    // The browser has the new cookie if the answer arrived, and the old one if it didn't.
    const mine = next.cookie ?? old;
    const heard = await Promise.all(agents.map((a) => a.asks()));
    assert.equal(heard[0], heard[1], n + ': some agents only');
    if (next.cookie) assert.equal(await w.status(old), 401, n + ': the old cookie still works');
    const list = (await w.status(mine)) === 200 ? await listed(w, mine) : [];
    for (const a of agents) assert.equal((await a.asks()) === 200, list.includes(a.id), n + ': works unseen');
    // Nobody lost anything either, wherever it stopped.
    assert.equal(list.length, agents.length, String(n));
    assert.equal((await w.access(mine, { op: 'revoke', id: agents[0].id })).status, 200);
    assert.deepEqual([await agents[0].asks(), await agents[1].asks()], ['revoked', 200], String(n));
    // Nothing waits forever.
    await w.age(11 * minute);
    await w.login(old, 'ring');
    const end = (await w.status(mine)) === 200 ? await listed(w, mine) : [];
    for (const a of agents) {
      const hears = await a.asks();
      assert.notEqual(hears, 500, String(n));
      assert.equal(hears === 200, end.includes(a.id), n + ': still works unseen');
    }
    if (writes < n) break;
    stopped++;
  }
  // The pointer of the new cookie, the login itself, and the first look: each with its alarm.
  assert.ok(stopped >= 6, 'only stopped at ' + stopped);
});

test('a sign-in that can’t reach the old login is denied, and leaves the old one in charge', async (t) => {
  const w = await world(t);
  let { cookie } = await w.signIn();
  // With agents the old login goes on, without them it just ends.
  for (const agent of [await w.agent(cookie), undefined]) {
    const size = w.hub.revoked.length;
    await w.login('any', 'fail', 'continueAs', 2);
    const denied = await w.signIn(cookie);
    assert.deepEqual([denied.to, denied.set], ['/?access=denied', undefined]);
    assert.equal(await w.status(cookie), 200);
    if (agent) assert.deepEqual([await listed(w, cookie), await agent.status()], [[agent.id], 200]);
    // Nothing is left of the new login.
    await eventually(() => w.hub.revoked.length === size + 1);
    assert.equal(w.hub.access.size, 1);
    // One failure is tried again.
    await w.login('any', 'fail', 'continueAs', 1);
    const next = await w.signIn(cookie);
    assert.deepEqual([await w.status(next.cookie), await w.status(cookie)], [200, 401]);
    if (agent) {
      assert.equal(await agent.status(), 200);
      assert.equal((await w.access(next.cookie, { op: 'revoke' })).status, 200);
    }
    ({ cookie } = next);
  }
});

const odd = {
  'a lone 401': ['onUser', () => Response.json({ message: 'Bad credentials' }, { status: 401 })],
  'a lone 404 for the role': ['onPermission', () => Response.json({ message: 'Not Found' }, { status: 404 })],
  'a lone 403': ['onUser', () => Response.json({ message: 'Resource not accessible by integration' }, { status: 403 })],
};
for (const [name, [where, answer]] of Object.entries(odd))
  test(name + ' from GitHub stops access at once, and a good answer brings it back', async (t) => {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    const key = await w.room(cookie);
    await w.age(2 * minute);
    w.hub[where] = answer;
    // No use of the check from two minutes ago, unlike in an outage.
    assert.deepEqual([await agent.status(), await w.status(cookie)], [401, 401]);
    const seat = () => w.send('/seat', { headers: { cookie, Authorization: 'Bearer ' + key } });
    assert.equal((await seat()).status, 401);
    let asked = 0;
    w.hub[where] = () => void asked++;
    // The second look waits half a minute, whoever asks.
    await w.age(20_000);
    assert.deepEqual([await agent.status(), asked], [401, 0]);
    await w.age(11_000);
    assert.deepEqual([await agent.status(), await w.status(cookie), asked], [200, 200, 1]);
    assert.equal((await w.login(cookie, 'peek')).session.doubt, undefined);
  });

test('a sign-in that fails too doesn’t count as the second refusal', async (t) => {
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  await w.age(2 * minute);
  w.hub.onUser = () => Response.json({}, { status: 401 });
  assert.equal(await w.status(cookie), 401);
  assert.match((await w.signIn(cookie)).to, /denied/);
  w.hub.onUser = undefined;
  await w.age(31_000);
  assert.deepEqual([await w.status(cookie), await agent.status()], [200, 200]);
});

test('the second look happens by itself, and an unclear answer can’t put it off for more than an hour', async (t) => {
  const refused = () => Response.json({}, { status: 401 });
  const w = await world(t);
  const { cookie } = await w.signIn();
  const agent = await w.agent(cookie);
  await w.age(2 * minute);
  w.hub.onUser = refused;
  assert.equal(await agent.status(), 401);
  assert.ok((await w.login(cookie, 'alarm in')) <= 30_000);
  // Its alarm asks, with nobody there.
  await w.age(30_000);
  assert.deepEqual(await w.login(cookie, 'ring'), {});
  assert.equal(await agent.asks(), 'refused');
  // GitHub refuses once and then has nothing clear to say.
  w.hub.onUser = undefined;
  const next = await w.signIn();
  const other = await w.agent(next.cookie);
  await w.age(2 * minute);
  w.hub.onUser = refused;
  assert.equal(await other.status(), 401);
  w.hub.onUser = badGateway;
  for (let i = 0; i < 59; i++) {
    await w.age(minute);
    assert.ok((await w.login(next.cookie, 'ring')).session);
    assert.ok((await w.login(next.cookie, 'alarm in')) <= minute);
    assert.equal(await other.status(), 401);
  }
  await w.age(minute);
  assert.deepEqual(await w.login(next.cookie, 'ring'), {});
  assert.equal(await other.asks(), 'refused');
  // The same goes for a request that comes instead of the alarm.
  w.hub.onUser = undefined;
  const third = await w.signIn();
  await w.age(2 * minute);
  w.hub.onUser = refused;
  assert.equal(await w.status(third.cookie), 401);
  w.hub.onUser = badGateway;
  await w.age(hour);
  assert.equal(await w.status(third.cookie), 401);
  assert.deepEqual(await w.login(third.cookie, 'peek'), {});
});

const unclear = {
  'an empty user': ['onUser', {}],
  'a user without a name': ['onUser', { id: 7 }],
  'an empty role': ['onPermission', {}],
  'a role without its user': ['onPermission', { role_name: 'maintain' }],
  'a user without its role': ['onPermission', { user: { id: 7 } }],
  'too many failed logins': [
    'onUser',
    { message: 'Maximum number of login attempts exceeded. Please try again later.' },
    { status: 403 },
  ],
};
for (const [name, [where, body, init]] of Object.entries(unclear))
  test(name + ' from GitHub is no answer: ridden out for ten minutes, and it ends nothing', async (t) => {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    w.hub[where] = () => Response.json(body, init);
    await w.age(5 * minute);
    assert.equal(await agent.status(), 200);
    await w.age(6 * minute);
    assert.equal(await agent.status(), 401);
    w.hub[where] = undefined;
    await w.age(2 * minute);
    assert.equal(await agent.status(), 200);
    // Nobody gets in with it either.
    w.hub[where] = () => Response.json(body, init);
    assert.match((await w.signIn()).to, /denied/);
  });

test('an answer about old tokens says nothing about the login that has new ones', async (t) => {
  for (const where of ['a check', 'a renewal']) {
    const w = await world(t);
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    const { session } = await w.login(cookie, 'peek');
    let release;
    const held = new Promise((resolve) => (release = resolve));
    let asked = false;
    if (where === 'a check') {
      await w.age(2 * minute);
      w.hub.onUser = async () => {
        if (asked) return;
        asked = true;
        await held;
        return Response.json({}, { status: 401 });
      };
    } else {
      await w.age(7 * hour + 51 * minute);
      w.hub.broken = async () => {
        asked = true;
        await held;
        return Response.json({ error: 'bad_refresh_token' });
      };
    }
    const checking = agent.status();
    await eventually(() => asked);
    // Meanwhile the login got its new tokens.
    const next = { ...session, token: 'ghu_new', refresh: 'ghr_new', checked: w.now(), access: w.now() + 8 * hour };
    w.hub.access.set(next.token, { refresh: next.refresh, ends: next.access });
    await w.login(cookie, 'seed', { session: next });
    release();
    assert.equal(await checking, 200, where);
    assert.equal(await agent.status(), 200, where);
  }
});

test('an agent hears why its access ended and when, and nobody else does', async (t) => {
  const w = await world(t);
  const ends = {
    'signed-out': (cookie) => w.logout(cookie),
    revoked: (cookie, agent) => w.access(cookie, { op: 'revoke', id: agent.id }),
    role: async () => {
      w.hub.role = 'write';
      await w.age(2 * minute);
    },
    renewal: async () => {
      w.hub.broken = () => Response.json({ error: 'bad_refresh_token' });
      await w.age(8 * hour);
    },
    expired: async (cookie) => {
      w.hub.broken = badGateway;
      await w.age(185 * day);
      await w.login(cookie, 'ring');
    },
  };
  for (const [why, end] of Object.entries(ends)) {
    const { cookie } = await w.signIn();
    const agent = await w.agent(cookie);
    const other = await w.agent(cookie);
    await end(cookie, agent);
    await agent.status();
    await eventually(async () => (await agent.asks()) === why);
    const answer = await w.send('/maintainer-access', { headers: agent.headers });
    const said = answer.json();
    assert.deepEqual(Object.keys(said).sort(), ['ended', 'error']);
    assert.deepEqual(Object.keys(said.ended).sort(), ['at', 'why']);
    assert.ok(Math.abs(said.ended.at - w.now()) < minute, why);
    const text = JSON.stringify(said);
    assert.ok(!text.includes('demo') && !text.includes(other.id) && !text.includes(agent.id), why);
    // Everything the server keeps about it.
    assert.deepEqual(Object.keys(await w.login(agent.grant, 'peek')), ['ended']);
    // The public code, another secret and the page get nothing.
    const stranger = { 'X-Gather-Agent': agent.id };
    assert.equal((await w.send('/maintainer-access', { headers: stranger })).json().ended, undefined);
    assert.equal((await w.send('/workspace', { headers: agent.headers })).json().ended, undefined);
    Object.assign(w.hub, { role: 'maintain', broken: undefined });
    if (why === 'revoked') assert.ok(!('ended' in (await w.access(cookie)).json()));
    // The note goes after thirty days.
    await w.age(31 * day);
    assert.equal(await agent.asks(), 'no reason');
    assert.deepEqual(await w.login(agent.grant, 'ring'), {});
  }
  // A request nobody approved never had access.
  const pending = await w.agent();
  assert.equal(await pending.asks(), 'no reason');
  await w.age(6 * minute);
  assert.deepEqual(await w.login(pending.grant, 'ring'), {});
  assert.equal(await pending.asks(), 'no reason');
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
