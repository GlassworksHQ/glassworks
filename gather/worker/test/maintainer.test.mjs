// Real stdio tools, a throwaway credential directory and a Worker with the local demo explicitly enabled.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { chmod, mkdtemp, readFile, stat, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { createHash, randomBytes } from 'node:crypto';
import { raw, start } from './raw.mjs';

function tools(t, s, dir) {
  const agent = spawn(process.execPath, ['../agent.mjs', '--local'], {
    stdio: ['pipe', 'pipe', 'inherit'],
    env: { ...process.env, GATHER_STATE_DIR: dir, GATHER_PORT: String(s.port), T3CODE_THREAD_ID: crypto.randomUUID() },
  });
  t.after(() => {
    agent.kill();
  });
  const pending = new Map();
  createInterface({ input: agent.stdout }).on('line', (line) => {
    const { id, result } = JSON.parse(line);
    pending.get(id)?.(result);
    pending.delete(id);
  });
  let next = 0;
  return (name, args = {}) =>
    new Promise((resolve, reject) => {
      const id = ++next;
      const timeout = setTimeout(() => reject(Error(name + ' timed out')), 12500);
      pending.set(id, (result) => {
        clearTimeout(timeout);
        if (result.isError) reject(Error(result.content[0].text));
        else resolve(JSON.parse(result.content[0].text));
      });
      agent.stdin.write(
        JSON.stringify({
          jsonrpc: '2.0',
          id,
          method: 'tools/call',
          params: { name: 'gather_' + name, arguments: args },
        }) + '\n',
      );
    });
}

async function setup(t) {
  const s = await start();
  const dir = await mkdtemp(join(tmpdir(), 'gather-access-'));
  t.after(async () => {
    await s.mf.dispose();
    await rm(dir, { recursive: true, force: true });
  });
  const call = tools(t, s, dir);
  const grant = await call('access', { action: 'authorize' });
  assert.equal(grant.authorized, false);
  const id = new URL(grant.approvalUrl).hash.slice(1);
  assert.equal(grant.fingerprint, id.slice(0, 6).toUpperCase() + ' · ' + id.slice(-6).toUpperCase());
  await assert.rejects(call('workspace', { action: 'list' }));
  const authorize = (body) =>
    fetch(s.origin + '/maintainer-access', {
      method: 'POST',
      headers: { origin: s.origin, 'Content-Type': 'application/json', 'X-Gather': 'access' },
      body: JSON.stringify(body),
    });
  assert.equal((await authorize({ op: 'authorize', id })).status, 200);
  assert.equal((await call('access', { action: 'status' })).authorized, true);
  return { s, dir, call, authorize };
}

test(
  'a shared or redirected state directory cannot reuse the maintainer grant',
  { skip: !process.getuid },
  async (t) => {
    const { s, dir, call } = await setup(t);
    const alias = join(dir, 'redirect');
    await symlink(dir, alias, 'dir');
    await assert.rejects(tools(t, s, alias)('access', { action: 'status' }), /state directory/);
    await chmod(dir, 0o770);
    await assert.rejects(call('access', { action: 'authorize' }), /state directory/);
    await chmod(dir, 0o700);
    assert.equal((await call('access', { action: 'status' })).authorized, true);
  },
);

test('an agent can ask why its access ended', async (t) => {
  const { call, authorize } = await setup(t);
  assert.equal((await authorize({ op: 'revoke' })).status, 200);
  const { at, ...said } = await call('access', { action: 'status' });
  assert.deepEqual(said, { authorized: false, ended: 'A maintainer revoked this access.' });
  assert.ok(Math.abs(Date.parse(at) - Date.now()) < 60_000);
  // A new request has no such story yet, and it can be approved as always.
  const { approvalUrl } = await call('access', { action: 'authorize' });
  assert.deepEqual(await call('access', { action: 'status' }), { authorized: false });
  assert.equal((await authorize({ op: 'authorize', id: new URL(approvalUrl).hash.slice(1) })).status, 200);
  assert.equal((await call('access', { action: 'status' })).authorized, true);
});

test(
  'authorized MCP sees the workspace and private support across threads without opening a room',
  { timeout: 30000 },
  async (t) => {
    const { s, dir, call, authorize } = await setup(t);
    const next = tools(t, s, dir);
    const workspace = await next('workspace', { action: 'list' });
    assert.ok(workspace.frames.length);
    assert.deepEqual(workspace.rooms, []);
    const key = randomBytes(32).toString('hex');
    const owner = (body) =>
      fetch(s.origin + '/kiln-reports/mine', {
        method: body ? 'POST' : 'GET',
        headers: {
          origin: 'http://127.0.0.1:5174',
          Authorization: 'Bearer ' + key,
          'Content-Type': 'application/json',
        },
        body: body && JSON.stringify(body),
      });
    const receipt = await (
      await owner({
        op: 'create',
        facts: { frame: 'aqara-s1-plus', check: 'bootTail', during: 'bootInspect', copy: 'temporary' },
      })
    ).json();
    const id = receipt.id;
    assert.equal((await call('inbox', { action: 'list' }))[0].id, id);
    const result = await next('inbox', { action: 'read', id });
    assert.equal(result.body, receipt.body);
    assert.equal(JSON.stringify(result).includes(key), false);
    await assert.rejects(next('inbox', { action: 'request', id, kind: 'boot' }));
    const sent = await next('inbox', { action: 'request', id, kind: 'blocks' });
    assert.equal(sent.request.kind, 'blocks');
    await owner({ op: 'answer', request: sent.request.id, value: 'unknown' });
    assert.equal((await call('inbox', { action: 'read', id })).items[0].value, 'unknown');
    await call('inbox', { action: 'reply', id, text: 'Thanks for checking.' });
    assert.equal((await (await owner()).json()).reply.text, 'Thanks for checking.');
    assert.deepEqual((await call('inbox', { action: 'stats' })).rows, []);
    // the same numbers as on the page, and nothing about a system for a single install
    const stop = { result: 'failure', frame: 'aqara-s1-plus', phase: 'boot', reason: 'usbLost', last: 'connected', step: 'read', system: 'linux', detail: 'Error: <usb> read failed' };
    for (const nth of [1, 2]) {
      const sent = await fetch(s.origin + '/kiln-stats', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', origin: 'http://127.0.0.1:5174' },
        body: JSON.stringify({ ...stop, try: nth }),
      });
      assert.equal(sent.status, 204);
    }
    const undoStop = { flow: 'undo', frame: stop.frame, result: 'failure', reason: 'usbLost', step: 'verify', last: 'written', detail: stop.detail };
    assert.equal((await fetch(s.origin + '/kiln-stats', {
      method: 'POST', headers: { 'Content-Type': 'application/json', origin: 'http://127.0.0.1:5174' },
      body: JSON.stringify(undoStop),
    })).status, 204);
    const { installs, rows, undo } = await call('inbox', { action: 'stats' });
    assert.deepEqual(undo[0].rows, [{ ...undoStop, count: 1 }]);
    assert.equal(rows[0].detail, stop.detail);
    assert.equal(rows[0].count, 2);
    assert.deepEqual(installs, [
      {
        frame: 'aqara-s1-plus', started: 1, finished: 0, after: [0, 0, 0, 0], stopped: 2, left: 0, untracked: 0,
        builds: [{ kiln: 'unknown', started: 1, finished: 0, stopped: 2, left: 0 }], systems: 'few', jump: 'few',
      },
    ]);
    assert.equal((await authorize({ op: 'revoke' })).status, 200);
    await assert.rejects(call('inbox', { action: 'list' }));
    await assert.rejects(next('workspace', { action: 'list' }));
  },
);

test(
  'a delegated room seat can read team notes but no private message, share files and manage requests, never approve for the owner',
  { timeout: 35000 },
  async (t) => {
    const { s, call, dir, authorize } = await setup(t);
    const { room } = await call('workspace', { action: 'create', frame: 'aqara-s1-plus', title: 'Private test' });
    const data = await call('workspace', { action: 'list' });
    assert.equal(data.rooms[0].id, room);
    assert.equal('key' in data.rooms[0], false);
    const seat = await call('workspace', { action: 'join', room });
    assert.equal(seat.role, 'maintainer');
    assert.equal('invite' in seat, false);
    assert.match(seat.you, /\(agent\)/);
    const invitation = await call('manage', { action: 'invite' });
    const link = new URL((await readFile(invitation.path, 'utf8')).trim());
    if (process.platform !== 'win32') assert.equal((await stat(invitation.path)).mode & 0o077, 0);
    await rm(dirname(invitation.path), { recursive: true, force: true });
    const owner = (
      await s.mf.dispatchFetch(s.origin + '/events', {
        headers: { origin: s.origin, Upgrade: 'websocket', 'Sec-WebSocket-Protocol': 'gather, ' + link.hash.slice(1) },
      })
    ).webSocket;
    owner.accept();
    t.after(() => {
      owner.close();
    });
    const joined = new Promise((resolve) => {
      owner.addEventListener('message', (e) => {
        if (JSON.parse(e.data).joined) resolve();
      });
    });
    owner.send(JSON.stringify({ op: 'join', name: 'Test owner' }));
    await joined;
    await assert.rejects(call('say', { channel: 'direct', text: 'Owner only' }), /never for agents/);
    // From the page, as the person.
    const { rooms } = await (await fetch(s.origin + '/workspace')).json();
    const page = await raw(s.port, rooms[0].key);
    page.send({ op: 'chat', channel: 'direct', text: 'Owner only' });
    await page.until((d) => d.events?.at(-1)?.text === 'Owner only');
    await call('say', { channel: 'notes', text: 'For maintainers' });
    const history = await call('history', { before: 0 });
    for (const seen of [history, await call('read'), await call('wait', { after: 0 }), await call('workspace', { action: 'list' })])
      assert.ok(!/Owner only|"direct"/.test(JSON.stringify(seen)));
    assert.ok(history.events.some((e) => e.channel === 'notes' && e.text === 'For maintainers'));
    const path = join(dir, 'example.txt'),
      bytes = Buffer.from('test document');
    await writeFile(path, bytes);
    const sha256 = createHash('sha256').update(bytes).digest('hex');
    await call('share', { path, sha256 });
    const snapshot = await call('read');
    const file = await call('download', { id: snapshot.files[0].id });
    assert.equal((await readFile(file.path)).equals(bytes), true);
    await rm(dirname(file.path), { recursive: true, force: true });
    await call('ask', { check: 'physical', reason: 'Check the display' });
    const question = (await call('read')).request;
    await call('manage', { action: 'cancel', id: question.id });
    assert.equal((await call('read')).request, null);
    await assert.rejects(call('manage', { action: 'end' }));
    await assert.rejects(call('manage', { action: 'approve' }));
    await authorize({ op: 'revoke' });
    await assert.rejects(call('read'));
  },
);

test('multiple authorized agents stay active across separate environments and can be revoked individually', async (t) => {
  const { s, call: first, authorize } = await setup(t);
  const dirs = [];
  const agents = [first];
  const ids = [];
  const initial = await (await fetch(s.origin + '/maintainer-access', { headers: { 'X-Gather': 'access' } })).json();
  assert.equal(initial.agents.length, 1);
  ids.push(initial.agents[0]);
  for (let i = 0; i < 2; i++) {
    const d = await mkdtemp(join(tmpdir(), 'gather-access-multi-'));
    dirs.push(d);
    const agent = tools(t, s, d);
    const grant = await agent('access', { action: 'authorize' });
    const id = new URL(grant.approvalUrl).hash.slice(1);
    const res = await authorize({ op: 'authorize', id });
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.agents.length, i + 2);
    agents.push(agent);
    ids.push(id);
  }
  t.after(async () => {
    for (const d of dirs) await rm(d, { recursive: true, force: true });
  });
  for (const agent of agents) {
    assert.equal((await agent('access', { action: 'status' })).authorized, true);
  }
  // Revoke only the second agent; first and third stay authorized
  const revokedOne = await (await authorize({ op: 'revoke', id: ids[1] })).json();
  assert.equal(revokedOne.agents.length, 2);
  assert.equal((await agents[0]('access', { action: 'status' })).authorized, true);
  assert.equal((await agents[1]('access', { action: 'status' })).authorized, false);
  assert.equal((await agents[2]('access', { action: 'status' })).authorized, true);
  // Revoke all remaining agents
  await authorize({ op: 'revoke' });
  assert.equal((await agents[0]('access', { action: 'status' })).authorized, false);
  assert.equal((await agents[2]('access', { action: 'status' })).authorized, false);
});

test('waking every room after a deploy needs the grant, counts as no activity and names no key', async (t) => {
  const { s, dir, call, authorize } = await setup(t);
  await call('workspace', { action: 'create', frame: 'aqara-s1-plus' });
  await call('workspace', { action: 'create', device: 'Example panel' });
  const list = async () => (await call('workspace', { action: 'list' })).rooms;
  const before = await list();
  const wake = () =>
    new Promise((resolve) => {
      const run = spawn(process.execPath, ['wake-rooms.mjs', '--local'], {
        env: { ...process.env, GATHER_STATE_DIR: dir, GATHER_PORT: String(s.port) },
      });
      let out = '';
      run.stdout.on('data', (d) => (out += d));
      run.stderr.on('data', (d) => (out += d));
      run.on('close', (code) => resolve({ code, out }));
    });
  assert.deepEqual(await wake(), { code: 0, out: 'Woke 2 of 2 rooms.\n' });
  assert.deepEqual(await list(), before);
  await authorize({ op: 'revoke' });
  const refused = await wake();
  assert.equal(refused.code, 1);
  assert.match(refused.out, /authorization is missing/);
});

test('an authorized agent moves a session to a frame, and hears in words why it cannot', async (t) => {
  const { call, authorize } = await setup(t);
  const { room } = await call('workspace', { action: 'create', device: 'Example mirror', title: 'First look' });
  await call('workspace', { action: 'join', room });
  const move = (frame) => call('manage', { action: 'move', frame });
  assert.deepEqual(await move('lululemon-mirror-1.1'), { ok: true });
  const [listed] = (await call('workspace', { action: 'list' })).rooms;
  assert.deepEqual([listed.id, listed.frame, listed.title], [room, 'lululemon-mirror-1.1', 'First look']);
  await assert.rejects(move('no-such-frame'), /isn’t in the catalog/);
  await assert.rejects(move(), /Give a frame id/);
  // What older installs know still works.
  assert.ok(await call('manage', { action: 'title', text: 'Renamed' }));
  await authorize({ op: 'revoke' });
  await assert.rejects(move('other'));
});
