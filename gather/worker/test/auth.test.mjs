import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { Miniflare, Response } from 'miniflare';
import { emptied, modules } from './modules.mjs';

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
    if (url.hostname === 'raw.githubusercontent.com') {
      if (url.pathname.endsWith('/render.webp')) {
        assert.equal(req.headers.has('Authorization'), false);
        return new Response('screen', { headers: { 'Content-Type': 'image/webp' } });
      }
      return Response.json({ id: 'aqara-s1-plus', name: 'Test frame', status: 'alpha', render: 'render.webp' });
    }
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
test('signing out during a role check is final', async (t) => {
  const original = mf;
  const { scriptPath, modulesRules, outboundService, ...rest } = options;
  let hold;
  mf = new Miniflare({
    ...rest,
    modules: modules(scriptPath, { 'auth.mjs': [['const recheckMs = 60000', 'const recheckMs = 0']] }),
    outboundService: async (req) => {
      if (hold && new URL(req.url).pathname.endsWith('/permission')) await hold;
      return outboundService(req);
    },
  });
  t.after(async () => {
    await mf.dispose();
    mf = original;
  });
  role = 'maintain';
  id = 7;
  const cookie = await login();
  let release;
  hold = new Promise((resolve) => (release = resolve));
  const checking = get('/workspace', cookie);
  await new Promise((resolve) => setTimeout(resolve, 100));
  assert.equal((await post('/auth/logout', cookie)).status, 303);
  release();
  assert.equal((await checking).status, 401);
  hold = undefined;
  assert.equal((await get('/workspace', cookie)).status, 401);
});
test('any maintainer can join a session, and GitHub revocation and logout end access', async (t) => {
  const original = mf;
  const { scriptPath, modulesRules, ...rest } = options;
  mf = new Miniflare({
    ...rest,
    modules: modules(scriptPath, { 'auth.mjs': [['const recheckMs = 60000', 'const recheckMs = 0']] }),
  });
  t.after(async () => {
    await mf.dispose();
    mf = original;
  });
  role = 'maintain';
  id = 7;
  const first = await login();
  const created = await post('/rooms', first);
  assert.equal(created.status, 201);
  const { key } = await created.json();
  assert.equal((await connect(key)).status, 404);
  const seat = async (cookie = '') =>
    (await mf.dispatchFetch(origin + '/seat', { headers: { cookie, Authorization: 'Bearer ' + key } })).status;
  assert.deepEqual([await seat(), await seat(first)], [401, 204]);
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
  const colleague = await connect(key, second);
  assert.equal(colleague.status, 101);
  const peer = participant(colleague.webSocket);
  assert.equal((await peer.next()).you, 'demo');
  const listed = (await (await get('/workspace', second)).json()).rooms;
  assert.equal(listed.length, 1);
  assert.equal(listed[0].login, 'demo');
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

for (const mode of ['full', 'diagnostics']) {
  test(
    'hosted GitHub maintainer and owner see and enforce ' + mode + ' at proposal, claim and staging',
    { timeout: 10000 },
    async (t) => {
      const original = mf;
      mf = new Miniflare({
        ...options,
        bindings: { ...options.bindings, BENCH_MODE: mode, BUILD: { id: 'current' } },
        r2Buckets: ['FILES'],
      });
      t.after(async () => {
        await mf.dispose();
        mf = original;
      });
      role = 'maintain';
      const cookie = await login();
      const { key } = await (await post('/rooms', cookie)).json();
      const m = participant((await connect(key, cookie)).webSocket);
      const initial = await m.next();
      assert.equal(initial.local, false);
      assert.equal(initial.benchMode, mode);
      assert.equal(initial.expires - initial.created, 7 * 24 * 60 * 60_000);
      const o = participant((await connect(initial.invite)).webSocket);
      assert.equal((await o.next()).benchMode, mode);
      o.send({ op: 'join' });
      await o.next();
      await m.next();
      o.send({ op: 'device', action: 'attach', ack: randomUUID(), build: 'stale' });
      assert.ok((await o.next()).reload);
      async function rpc(peer, action, body = {}) {
        const ack = randomUUID();
        peer.send({ op: 'device', ack, action, body, build: 'current' });
        for (;;) {
          const msg = await peer.next();
          if (msg.ack === ack) return msg.ok;
        }
      }
      assert.ok(await rpc(o, 'attach'));
      assert.ok(await rpc(o, 'telemetry', { transports: { serial: true } }));
      const sample = new TextEncoder().encode('synthetic');
      const stage = (login) =>
        mf.dispatchFetch(origin + '/transfer/stage', {
          method: 'PUT',
          headers: {
            origin,
            cookie: login,
            Authorization: 'Bearer ' + key,
            'Content-Length': String(sample.length),
            'X-SHA256': createHash('sha256').update(sample).digest('hex'),
          },
          body: sample,
        });
      assert.equal((await stage('')).status, 404);
      assert.equal((await stage(cookie)).status, mode === 'full' ? 200 : 404);
      assert.equal(
        await rpc(m, 'propose', {
          title: 'Check console',
          explanation: 'Interrupt and inspect',
          transport: 'serial',
          impact: 'ram-only',
          commands: ['\x03', 'printenv', 'run bootcmd'],
          paceMs: 8,
        }),
        mode === 'full',
      );
      if (mode === 'full') {
        let packet;
        do packet = await o.next();
        while (!packet.device?.proposal);
        const id = packet.device.proposal.id;
        assert.ok(await rpc(o, 'decision', { id, decision: 'running' }));
        assert.ok(await rpc(o, 'decision', { id, decision: 'completed', output: 'Done' }));
      }
      o.send({ op: 'end' });
      assert.ok((await o.next()).ended);
    },
  );
}
test('hosted uploads stay private to the owner and signed-in maintainers', { timeout: 10000 }, async (t) => {
  const original = mf;
  const archive = 'GlassworksHQ/glassworks-private-bins';
  const assets = [];
  let draft,
    during,
    corrupt = false;
  mf = new Miniflare({
    ...options,
    r2Buckets: ['FILES'],
    outboundService: async (req) => {
      const u = new URL(req.url);
      if (u.pathname.endsWith('/commits'))
        return Response.json([
          { sha: 'a'.repeat(40), commit: { message: 'Test frame change\nHidden body' }, unrelated: 'omitted' },
        ]);
      if (u.pathname.endsWith('/issues')) return Response.json([]);
      if (u.pathname.endsWith('/issues/42'))
        return Response.json({
          title: 'Example change',
          number: 42,
          html_url: 'https://github.com/GlassworksHQ/glassworks/pull/42',
          pull_request: {},
          state: 'open',
        });
      if (!u.pathname.startsWith('/repos/' + archive)) return options.outboundService(req);
      assert.ok(req.headers.has('Authorization'));
      if (u.pathname.endsWith('/' + archive)) await during?.();
      if (u.pathname.endsWith('/' + archive))
        return Response.json({ full_name: archive, visibility: 'private', permissions: { push: true } });
      if (u.pathname.endsWith('/releases')) {
        draft = { ...(await req.json()), id: 125 };
        assert.equal(draft.draft, true);
        return Response.json(draft);
      }
      if (u.pathname.endsWith('/assets')) {
        assert.equal(u.hostname, 'uploads.github.com');
        const body = Buffer.from(await req.arrayBuffer());
        assets.push({
          name: u.searchParams.get('name'),
          digest: 'sha256:' + createHash('sha256').update(body).digest('hex'),
          size: body.length,
        });
        return Response.json({});
      }
      assert.ok(u.pathname.endsWith('/releases/125'));
      if (req.method === 'PATCH') draft.draft = (await req.json()).draft;
      return Response.json({ ...draft, assets: corrupt ? [] : assets });
    },
  });
  t.after(async () => {
    await mf.dispose();
    mf = original;
  });
  role = 'maintain';
  id = 10;
  const cookie = await login();
  const { key } = await (await post('/rooms', cookie)).json();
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
  await owner.next();
  const action = async (data, k = key, auth = cookie) =>
    mf.dispatchFetch(origin + '/github', {
      method: 'POST',
      headers: { cookie: auth, origin, Authorization: 'Bearer ' + k, 'Content-Type': 'application/json' },
      body: JSON.stringify(data),
    });
  assert.equal((await get('/revisions?frame=aqara-s1-plus')).status, 404);
  assert.deepEqual(await (await get('/revisions?frame=aqara-s1-plus', cookie)).json(), [
    { sha: 'a'.repeat(40), title: 'Test frame change' },
  ]);
  assert.equal((await get('/integrations')).status, 404);
  assert.deepEqual(await (await get('/integrations', cookie)).json(), { issues: true, archivePush: true });
  const link = { op: 'link', ref: '#42' };
  assert.equal((await action(link, resume)).status, 403);
  assert.equal((await action(link, key, '')).status, 401);
  assert.equal((await action({ ...link, ref: 'https://example.test/issues/42' })).status, 400);
  assert.equal((await action(link)).status, 200);
  assert.equal((await owner.next()).links[0].kind, 'pull');
  assert.equal((await action({ ...link, op: 'unlink' })).status, 200);
  assert.equal((await owner.next()).links.length, 0);
  const request = { op: 'draft', id: file, version: '1.2.3', confirm: true, frame: invitation.frame.id };
  const move = async (frame) => {
    const res = await mf.dispatchFetch(origin + '/rooms/frame', {
      method: 'POST',
      headers: { cookie, origin, Authorization: 'Bearer ' + key, 'Content-Type': 'application/json' },
      body: JSON.stringify({ frame }),
    });
    assert.equal(res.status, 200);
    return owner.next();
  };
  assert.equal((await action(request)).status, 409);
  maintainer.send({ op: 'archive', id: file });
  owner.send({ op: 'resolve', action: 'archive', id: (await owner.next()).request.id });
  assert.ok((await owner.next()).files[0].archive);
  // Somebody moves the session while GitHub is asked about access. The image was reviewed for the other frame.
  during = () => ((during = undefined), move('other'));
  const late = await action(request);
  assert.equal(late.status, 409);
  assert.match((await late.json()).error, /under another frame now/);
  assert.equal((await action({ ...request, frame: undefined })).status, 409);
  assert.equal(draft, undefined);
  await move(request.frame);
  assert.equal((await action(request)).status, 200);
  assert.deepEqual(
    assets.map((a) => a.name),
    ['boot.img', 'SHA256SUMS'],
  );
  assert.equal(assets[0].digest, 'sha256:' + digest);
  assert.equal((await action(request)).status, 409);
  corrupt = true;
  assert.equal((await action({ ...request, op: 'publish' })).status, 502);
  assert.equal(draft.draft, true);
  corrupt = false;
  // A draft keeps its name when the session moves to another frame before it is published.
  await move('other');
  assert.equal((await action({ ...request, op: 'publish' })).status, 200);
  assert.equal(draft.draft, false);
  for (let n = 0; n < 6; n++) assert.equal((await owner.next()).files[0].release, undefined);
  id = 11;
  const other = await login();
  assert.equal((await download(other)).status, 200);
  assert.equal((await download(other, invitation.invite)).status, 404);
  assert.equal((await download('', resume)).status, 200);
  owner.send({ op: 'end' });
  assert.equal((await owner.next()).ended, true);
  assert.equal((await download('', resume)).status, 404);
  assert.ok(await emptied(mf));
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
  assert.equal(await (await get('/frame-screen/' + 'a'.repeat(40) + '/aqara-s1-plus')).text(), 'screen');
  assert.equal((await get('/frame-screen/' + 'b'.repeat(40) + '/aqara-s1-plus')).status, 404);
  assert.equal((await get('/frame-screen/' + 'a'.repeat(40) + '/unknown')).status, 404);
});

test('signed-in refresh recovers after an anonymous 403 without passing credentials to raw content', async (t) => {
  const original = mf;
  let denied = false,
    raw = false;
  mf = new Miniflare({
    ...options,
    outboundService: async (req) => {
      const u = new URL(req.url);
      if (u.pathname.endsWith('/git/ref/heads/main') && !req.headers.has('Authorization')) {
        denied = true;
        return new Response(null, { status: 403 });
      }
      if (u.hostname === 'raw.githubusercontent.com') {
        assert.equal(req.headers.has('Authorization'), false);
        raw = true;
      }
      return options.outboundService(req);
    },
  });
  t.after(async () => {
    await mf.dispose();
    mf = original;
  });
  role = 'maintain';
  await get('/health');
  const cookie = await login();
  assert.ok(denied);
  let state;
  for (let i = 0; i < 12; i++) {
    state = await (await get('/workspace', cookie)).json();
    assert.equal(state.token, undefined);
    if (!state.fallback) break;
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
  assert.equal(state.sha, 'a'.repeat(40));
  assert.ok(raw);
});

test('a publisher can add PR scripts but cannot sign in, and research-only PRs need no design', async (t) => {
  const publisher = randomUUID();
  const worker = new Miniflare({
    ...options,
    bindings: { ...options.bindings, GATHER_FRAME_TOKEN: publisher },
    outboundService: async (req) => {
      const url = new URL(req.url);
      if (url.pathname.endsWith('/pulls/17')) return Response.json({ number: 17, head: { sha: 'b'.repeat(40) } });
      if (url.pathname.endsWith('/design/frame.json')) {
        assert.equal(req.headers.has('Authorization'), false);
        if (url.pathname.includes('/research-panel/')) return new Response(null, { status: 404 });
        return Response.json({
          id: 'example-panel',
          display: { width: 1280, height: 800 },
          gather: [{ title: 'Day 0', steps: ['port'] }],
        });
      }
      return options.outboundService(req);
    },
  });
  t.after(() => worker.dispose());
  const save = (id, token, originHeader = {}) =>
    worker.dispatchFetch(origin + '/workspace/frame', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token, ...originHeader },
      body: JSON.stringify({ name: 'Example Display', id, pr: 17 }),
    });
  assert.equal((await save('example-panel', randomUUID())).status, 403);
  assert.equal((await save('example-panel', publisher, { Origin: 'https://example.test' })).status, 403);
  const saved = await save('example-panel', publisher);
  assert.equal(saved.status, 200);
  assert.deepEqual((await saved.json()).scripts, [{ title: 'Day 0', steps: ['port'] }]);
  assert.equal((await save('research-panel', publisher)).status, 200);
  assert.equal(
    (await worker.dispatchFetch(origin + '/workspace', { headers: { Authorization: 'Bearer ' + publisher } })).status,
    401,
  );
  const previous = mf;
  mf = worker;
  t.after(() => {
    mf = previous;
  });
  role = 'maintain';
  const cookie = await login();
  const catalog = await (await get('/workspace', cookie)).json();
  assert.equal(catalog.frames.find((f) => f.id === 'example-panel').scripts[0].title, 'Day 0');
  assert.equal(catalog.frames.find((f) => f.id === 'research-panel').pr, 17);
});

test('the private Kiln inbox requires maintainer access independently of room and owner credentials', async t => {
  const prior = mf;
  mf = new Miniflare({
    ...options,
    r2Buckets: ['FILES'],
    ratelimits: { ...options.ratelimits, REPORT_LIMIT: { namespace_id: '2002', simple: { limit: 5, period: 60 } } },
  });
  t.after(async () => { await mf.dispose(); mf = prior; });
  role = 'maintain';
  const cookie = await login();
  const api = origin + '/kiln-reports';
  const request = (path, method, headers, body) => mf.dispatchFetch(api + path, {
    method, headers: body ? { ...headers, 'Content-Type': 'application/json' } : headers,
    ...(body ? { body: JSON.stringify(body) } : {}),
  });
  const auth = { 'X-Gather':'inbox', cookie, origin };
  const kiln = { origin: 'https://kiln.glassworks.dev', Authorization: 'Bearer '+createHash('sha256').update(randomUUID()).digest('hex') };
  const data = { op: 'create', facts: { frame: 'aqara-s1-plus', check: 'startup', screen: 'logo', copy:'none' } };
  const receipt = await request('/mine','POST',kiln,data);
  assert.equal(receipt.status,201);
  const {id} = await receipt.json();
  assert.equal((await request('', 'GET', { 'X-Gather':'inbox' })).status,401);
  assert.equal((await request('/'+id, 'GET', { ...kiln, 'X-Gather':'inbox' })).status,403);
  assert.equal((await request('/'+id, 'GET', { ...auth, cookie:'' })).status,401);
  assert.equal((await request('/'+id+'/boot', 'GET', { ...auth, cookie:'' })).status,401);
  assert.equal((await request('/'+id, 'POST', { ...auth, origin:'https://example.invalid' },{op:'reply',text:'Hi'})).status,403);
  assert.equal((await request('/mine','GET',auth)).status,403);
  assert.equal((await request('/mine','GET',{...kiln,origin:'http://127.0.0.1:5174'})).status,403);
  const found = await request('/'+id,'GET',auth);
  assert.equal(found.status,200);
  assert.equal(found.headers.has('Access-Control-Allow-Origin'),false);
  assert.match((await found.json()).body,/owner saw the startup logo/);
  assert.equal((await request('/'+id,'POST',auth,{op:'reply',text:'Thank you.'})).status,200);
  assert.equal((await (await request('/mine','GET',kiln)).json()).reply.text,'Thank you.');
  await post('/auth/logout',cookie);
  assert.equal((await request('', 'GET', auth)).status,401);
});

test('a maintainer grant is single-use, browser-approved and bound to the authorizing GitHub login', async t => {
  const prior = mf;
  mf = new Miniflare({ ...options, r2Buckets:['FILES'] });
  t.after(async () => { await mf.dispose(); mf=prior; });
  role='maintain';
  const cookie = await login();
  const secret = createHash('sha256').update(randomUUID()).digest('hex');
  const headers = { 'X-Gather-Agent':secret };
  const path = origin + '/maintainer-access';
  const start = () => mf.dispatchFetch(path,{method:'POST',headers});
  const asAgent = (p, h = {}) => mf.dispatchFetch(origin+p,{headers:{...headers,...h}});
  const grant = (body, extra = {}) => mf.dispatchFetch(path,{
    method:'POST', headers:{cookie,origin,'X-Gather':'access','Content-Type':'application/json',...extra},body:JSON.stringify(body),
  });
  const challenge = await start();
  assert.equal(challenge.status,201);
  const {id} = await challenge.json();
  assert.ok(id !== secret);
  const approve={op:'authorize',id};
  assert.equal((await asAgent('/workspace')).status,401);
  assert.equal((await grant(approve,{cookie:''})).status,401);
  assert.equal((await grant(approve,{origin:'https://example.invalid'})).status,401);
  assert.equal((await grant(approve)).status,200);
  assert.equal((await grant(approve)).status,409);
  assert.equal((await asAgent('/workspace',{'X-Gather-Agent':id})).status,401);
  assert.equal((await asAgent('/workspace',{origin})).status,401);
  assert.equal((await asAgent('/workspace',{cookie})).status,401);
  assert.equal((await asAgent('/kiln-reports/mine')).status,401);
  for (const endpoint of ['/workspace','/kiln-reports','/kiln-stats']) {
    const response=await asAgent(endpoint);
    assert.equal(response.status,200);
    const content=await response.text();
    assert.equal(content.includes(secret),false);
    assert.equal(content.includes(cookie),false);
  }
  assert.equal((await grant({op:'revoke'})).status,200);
  assert.equal((await asAgent('/workspace')).status,401);
  assert.equal((await start()).status,201);
  assert.equal((await grant(approve)).status,200);
  await post('/auth/logout',cookie);
  assert.equal((await asAgent('/workspace')).status,401);
});
