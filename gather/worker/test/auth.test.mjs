import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { Miniflare, Response } from 'miniflare';

const origin = 'https://gather.glassworks.dev';
const config = JSON.parse(readFileSync('wrangler.json'));
let role = 'admin',
  id = 7,
  challenge;
const options = {
  modules: true,
  ratelimits: { ENTRY_LIMIT: { namespace_id: '2001', simple: { limit: 60, period: 60 } } },
  scriptPath: config.main,
  compatibilityDate: config.compatibility_date,
  modulesRoot: '../../',
  modulesRules: [{ type: 'ESModule', include: ['**/*.mjs'] }],
  durableObjects: Object.fromEntries(
    config.durable_objects.bindings.map((b) => [b.name, { className: b.class_name, useSQLite: true }]),
  ),
  bindings: { GITHUB_CLIENT_ID: randomUUID(), GITHUB_CLIENT_SECRET: randomUUID() },
  outboundService: async (req) => {
    const url = new URL(req.url);
    if (url.href === 'https://github.com/login/oauth/access_token') {
      const params = new URLSearchParams(await req.text());
      assert.equal(createHash('sha256').update(params.get('code_verifier')).digest('base64url'), challenge);
      return Response.json({ access_token: randomUUID() });
    }
    if (url.href === 'https://api.github.com/user') return Response.json({ id, login: 'demo' });
    if (url.pathname === '/repos/GlassworksHQ/glassworks/collaborators/demo/permission')
      return Response.json({ permission: 'write', role_name: role, user: { id } });
    if (url.pathname.endsWith('/git/ref/heads/main')) return Response.json({ object: { sha: 'a'.repeat(40) } });
    if (url.pathname.endsWith('/contents/frames') && url.searchParams.get('ref') === 'a'.repeat(40))
      return Response.json([{ name: 'aqara-s1-plus', type: 'dir' }]);
    if (url.hostname === 'raw.githubusercontent.com')
      return Response.json({ id: 'aqara-s1-plus', name: 'Test frame', status: 'alpha' });
    throw Error('Unexpected network request');
  },
};
let mf = new Miniflare(options);
after(() => mf.dispose());
const get = (path, cookie = '') => mf.dispatchFetch(origin + path, { headers: { cookie }, redirect: 'manual' });
const post = (path, cookie = '') =>
  mf.dispatchFetch(origin + path, {
    method: 'POST',
    headers: { cookie, origin, 'Content-Type': 'application/json' },
    body: JSON.stringify({ frame: 'aqara-s1-plus' }),
    redirect: 'manual',
  });
const connect = (key, cookie = '') =>
  mf.dispatchFetch(origin + '/events', {
    headers: { cookie, origin, Upgrade: 'websocket', 'Sec-WebSocket-Protocol': 'gather, ' + key },
  });
async function begin() {
  const start = await get('/auth/login');
  const url = new URL(start.headers.get('location'));
  assert.equal(url.hostname, 'github.com');
  assert.equal(url.searchParams.get('code_challenge_method'), 'S256');
  challenge = url.searchParams.get('code_challenge');
  return {
    cookie: start.headers.get('set-cookie').split(';')[0],
    url: '/auth/callback?code=demo&state=' + url.searchParams.get('state'),
  };
}
async function login() {
  const start = await begin();
  const callback = await get(start.url, start.cookie);
  const raw = callback.headers.get('set-cookie');
  const cookie = raw.match(/__Host-gather=[\w-]{43}/)?.[0];
  if (cookie) assert.match(raw, /HttpOnly/);
  return cookie;
}
test('hosted workspace and creation require authorization, callbacks are browser bound and single use', async () => {
  assert.equal((await get('/workspace')).status, 401);
  assert.equal((await post('/rooms')).status, 401);
  const { url, cookie } = await begin();
  assert.match((await get(url)).headers.get('location'), /denied/);
  assert.equal((await get(url, cookie)).headers.get('location'), '/');
  assert.match((await get(url, cookie)).headers.get('location'), /denied/);
});
test('only maintain or admin, never the legacy write permission', async () => {
  for (role of ['write', 'read', 'triage', 'custom']) assert.equal(await login(), undefined);
  for (role of ['maintain', 'admin']) assert.ok(await login());
});
test('room creator identity, GitHub revocation and logout guard hosted sessions', async () => {
  role = 'maintain';
  id = 7;
  const first = await login();
  const created = await post('/rooms', first);
  assert.equal(created.status, 201);
  const { key } = await created.json();
  assert.equal((await connect(key)).status, 404);
  const room = await connect(key, first);
  assert.equal(room.status, 101);
  const ws = room.webSocket;
  const response = new Promise((resolve) =>
    ws.addEventListener('message', (e) => resolve(JSON.parse(e.data)), { once: true }),
  );
  ws.accept();
  const initial = await response;
  assert.equal(initial.frame.id, 'aqara-s1-plus');
  assert.equal(initial.uploads, false);
  assert.equal((await get('/artifacts/' + randomUUID(), first)).status, 404);
  assert.equal((await connect(initial.invite)).status, 101);
  assert.equal((await (await get('/workspace', first)).json()).rooms.length, 1);
  id = 8;
  const second = await login();
  assert.equal((await connect(key, second)).status, 404);
  assert.equal((await (await get('/workspace', second)).json()).rooms.length, 0);
  id = 7;
  role = 'write';
  assert.equal((await get('/workspace', first)).status, 401);
  role = 'maintain';
  assert.equal((await connect(key, first)).status, 404);
  const fresh = await login();
  assert.equal((await post('/auth/logout', fresh)).status, 303);
  assert.equal((await get('/workspace', fresh)).status, 401);
  ws.close();
});

test('hosted uploads stay private to the owner and the authorized room creator', { timeout: 10000 }, async (t) => {
  const original = mf;
  mf = new Miniflare({ ...options, r2Buckets: ['FILES'] });
  t.after(async () => {
    await mf.dispose();
    mf = original;
  });
  role = 'maintain';
  id = 10;
  const cookie = await login();
  const { key } = await (await post('/rooms', cookie)).json();
  function participant(socket) {
    const queue = [],
      readers = [];
    socket.addEventListener('message', (e) => {
      const pkt = JSON.parse(e.data);
      if (readers.length) readers.shift()(pkt);
      else queue.push(pkt);
    });
    socket.accept();
    return {
      send: (p) => socket.send(JSON.stringify(p)),
      next: () => (queue.length ? Promise.resolve(queue.shift()) : new Promise((resolve) => readers.push(resolve))),
    };
  }
  const maintainer = participant((await connect(key, cookie)).webSocket);
  const invitation = await maintainer.next();
  assert.equal(invitation.uploads, true);
  const owner = participant((await connect(invitation.invite)).webSocket);
  await owner.next();
  owner.send({ op: 'join' });
  const { resume } = await owner.next();
  await maintainer.next();
  maintainer.send({ op: 'ask', check: 'boot', reason: 'Check the sample' });
  const file = (await owner.next()).request.id;
  const path = origin + '/artifacts/' + file;
  const sample = new TextEncoder().encode('ANDROID!sample');
  const digest = createHash('sha256').update(sample).digest('hex');
  const response = await mf.dispatchFetch(path, {
    method: 'PUT',
    headers: {
      origin,
      Authorization: 'Bearer ' + resume,
      'Content-Length': String(sample.length),
      'X-Consent': 'share',
      'X-SHA256': digest,
    },
    body: sample,
  });
  assert.equal(response.status, 204);
  const download = (auth, capability = key) =>
    mf.dispatchFetch(path, { headers: { cookie: auth, Authorization: 'Bearer ' + capability } });
  assert.equal((await download('')).status, 404);
  assert.equal((await download('', invitation.invite)).status, 404);
  const received = await download(cookie);
  assert.equal(received.headers.get('X-SHA256'), digest);
  assert.deepEqual(new Uint8Array(await received.arrayBuffer()), sample);
  id = 11;
  const other = await login();
  assert.equal((await download(other)).status, 404);
  id = 10;
  role = 'write';
  assert.equal((await download(cookie)).status, 404);
  assert.equal((await download('', resume)).status, 200);
  await owner.next();
  owner.send({ op: 'end' });
  assert.equal((await owner.next()).ended, true);
  assert.equal((await download('', resume)).status, 404);
  assert.equal((await (await mf.getR2Bucket('FILES')).list()).objects.length, 0);
});

test('a cold workspace and room creation succeed even when the GitHub catalog is rate limited', async (t) => {
  const original = mf;
  const stages = [];
  mf = new Miniflare({
    ...options,
    outboundService: async (req) => {
      const url = new URL(req.url);
      if (url.pathname.endsWith('/git/ref/heads/main')) {
        stages.push('throttled');
        return new Response(null, { status: 403 });
      }
      return options.outboundService(req);
    },
  });
  t.after(async () => {
    await mf.dispose();
    mf = original;
  });
  role = 'admin';
  id = 11;
  const cookie = await login();
  const response = await get('/workspace', cookie);
  assert.equal(response.status, 200);
  const body = await response.json();
  assert.ok(body.fallback);
  assert.ok(body.frames.some((f) => f.id === 'aqara-s1-plus'));
  assert.deepEqual(body.rooms, []);
  assert.equal((await post('/rooms', cookie)).status, 201);
  assert.ok(stages.length > 0);
  assert.equal((await get('/workspace')).status, 401);
});
test('the public health response has no room or account information and refreshes the catalog', async () => {
  let state = await (await get('/health')).json();
  for (let i = 0; i < 20 && state.fallback; i++) {
    await new Promise((resolve) => setTimeout(resolve, 20));
    state = await (await get('/health')).json();
  }
  assert.deepEqual(state, { frames: 1, source: 'github', fallback: false });
});
