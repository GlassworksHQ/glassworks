import { DurableObject } from 'cloudflare:workers';
import { kilnDiagnostic, redact } from '../../../tools/remote-bench/policy.mjs';

import { auth, hosted, local, principal } from './auth.mjs';
import { catalog } from './catalog.mjs';
export { Login, Workspace } from './auth.mjs';

const demo = 'http://127.0.0.1:5174';

const random = (bytes) =>
  Array.from(crypto.getRandomValues(new Uint8Array(bytes)), (b) => b.toString(16).padStart(2, '0')).join('');
const deny = () => new Response(null, { status: 404 });
const clean = (value, limit) => (typeof value === 'string' ? redact(value).trim().slice(0, limit) : '');

const directory = (env, creator) => env.WORKSPACES.get(env.WORKSPACES.idFromName(creator));
const json = (value, status = 200) => Response.json(value, { status, headers: { 'Cache-Control': 'no-store' } });
export default {
  async fetch(req, env) {
    const url = new URL(req.url),
      origin = req.headers.get('Origin');
    const isLocal = local(url, env);
    if (!isLocal && !hosted(url, env)) return deny();
    if (!isLocal && url.pathname !== '/auth/logout') {
      const key = req.headers.get('CF-Connecting-IP') || 'unknown';
      if (!(await env.ENTRY_LIMIT.limit({ key })).success) return json({ error: 'Please retry later' }, 429);
    }
    if (url.pathname.startsWith('/auth/')) return auth(req, env);
    const create = url.pathname === '/rooms' && req.method === 'POST';
    const workspace = url.pathname === '/workspace' && req.method === 'GET';
    if (create || workspace) {
      if (create && (origin !== url.origin || req.headers.get('Content-Type') !== 'application/json')) return deny();
      const user = await principal(req, env);
      if (!user) return json({ error: 'Sign in required' }, 401);
      let data;
      try {
        data = await catalog(isLocal);
      } catch {
        return json({ error: 'Catalog unavailable' }, 503);
      }
      if (workspace)
        return json({ ...data, login: user.login, local: isLocal, rooms: await directory(env, user.id).list() });
      if (Number(req.headers.get('Content-Length')) > 1024) return deny();
      const input = await req.json().catch(() => null);
      const frame = data.frames.find((f) => f.id === (input?.frame ?? (isLocal ? 'aqara-s1-plus' : null)));
      if (!input || !frame) return json({ error: 'Unknown frame' }, 400);
      const id = random(12);
      return env.ROOMS.get(env.ROOMS.idFromName(id)).fetch(req.url, {
        method: 'POST',
        body: JSON.stringify({ id, frame, login: user.login, creator: user.id, local: isLocal }),
      });
    }
    if (
      req.method !== 'GET' ||
      url.pathname !== '/events' ||
      req.headers.get('Upgrade') !== 'websocket' ||
      (origin !== url.origin && !(isLocal && origin === demo))
    )
      return deny();
    const match = /^gather,\s*([0-9a-f]{64})$/.exec(req.headers.get('Sec-WebSocket-Protocol') || '');
    if (!match) return deny();
    const id = match[1].slice(0, 24);
    const headers = new Headers({ Upgrade: 'websocket', 'X-Key': match[1], Origin: origin });
    if (origin !== demo) {
      const user = await principal(req, env);
      if (user) {
        headers.set('X-Creator', user.id);
        headers.set('X-Until', String(user.until));
      }
    }
    return env.ROOMS.get(env.ROOMS.idFromName(id)).fetch(req.url, { method: 'GET', headers });
  },
};
const checks = { screen: 'Check the display', startup: 'Check Android startup' };
function record(room, type, fields = {}) {
  room.events.push({ seq: ++room.seq, at: Date.now(), type, ...fields });
  if (room.events.length > 40) room.events.shift();
}
function cancel(room) {
  if (!room.pending) return;
  record(room, 'result', { title: room.pending.title, status: room.pending.running ? 'Unknown outcome' : 'Canceled' });
  delete room.pending;
}

export class Room extends DurableObject {
  fetch(req) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const store = this.ctx.storage;
      const room = await store.get('room');
      if (req.method === 'POST') {
        if (room) return deny();
        const { id, frame, creator, login, local } = await req.json();
        const keys = { maintainer: id + random(20), owner: id + random(20) };
        const expires = Date.now() + 3600000;
        await store.setAlarm(expires);
        await store.put('room', { keys, expires, events: [], seq: 0, joined: false, id, frame, creator, login, local });
        await directory(this.env, creator).add({ key: keys.maintainer, frame: frame.id, expires });
        return Response.json({ key: keys.maintainer }, { status: 201, headers: { 'Cache-Control': 'no-store' } });
      }
      if (!room || room.expires <= Date.now()) return deny();
      const role = Object.keys(room.keys).find((k) => room.keys[k] === req.headers.get('X-Key'));
      if (!role || (role === 'kiln') !== (req.headers.get('Origin') === demo)) return deny();
      const until = Number(req.headers.get('X-Until'));
      if (role === 'maintainer' && (room.creator !== req.headers.get('X-Creator') || !(until > Date.now())))
        return deny();
      if (this.ctx.getWebSockets(role).length >= 4) return deny();
      const pair = new WebSocketPair();
      const connection = crypto.randomUUID();
      if (role === 'kiln') {
        if (room.connection) return deny();
        room.connection = connection;
        delete room.keys.kiln; // single use, also on disconnect
      }
      this.ctx.acceptWebSocket(pair[1], [role]);
      pair[1].serializeAttachment({ role, connection, until, admitted: room.joined });
      if (role === 'kiln') await this.commit(room);
      else this.send(pair[1], room, role);
      return new Response(null, { status: 101, webSocket: pair[0], headers: { 'Sec-WebSocket-Protocol': 'gather' } });
    });
  }

  webSocketMessage(ws, message) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const attachment = ws.deserializeAttachment();
      const { role, connection, until } = attachment;
      if (Date.now() - (attachment.since ?? 0) >= 10000) {
        attachment.since = Date.now();
        attachment.count = 0;
      }
      attachment.count = (attachment.count ?? 0) + 1;
      if (role !== 'kiln' && attachment.count > 30) {
        ws.close(4008, 'Slow down');
        return;
      }
      ws.serializeAttachment(attachment);
      if (role === 'maintainer' && until <= Date.now()) {
        ws.close(4001, 'Reauthenticate');
        return;
      }
      const room = await this.ctx.storage.get('room');
      if (!room || room.expires <= Date.now()) {
        ws.close(4000, 'Session ended');
        return;
      }
      if (role === 'owner' && room.joined && !ws.deserializeAttachment().admitted) {
        ws.close(4000, 'Invitation already used');
        return;
      }
      if (typeof message !== 'string' || message.length > 4096) return this.reject(ws);
      let b;
      try {
        b = JSON.parse(message);
      } catch {
        return this.reject(ws);
      }
      if (!b || typeof b !== 'object') return this.reject(ws);
      if (role === 'kiln') {
        if (room.connection !== connection) return this.reject(ws);
        const change = this.kiln(room, b);
        if (change === 'ignore') return;
        if (!change) return this.reject(ws);
        await this.commit(room);
        // A single-use go-ahead, never part of a reconnect snapshot.
        if (change === 'claim') ws.send(JSON.stringify({ run: room.pending.id }));
        return;
      }
      if (b.op === 'end') return this.erase();
      if (role === 'owner' && b.op === 'join' && !room.joined) {
        room.joined = true;
        // An invitation grants one join. Only the accepting socket gets the replacement key.
        room.keys.owner = room.id + random(20);
        ws.serializeAttachment({ ...ws.deserializeAttachment(), admitted: true });
        if (room.local && room.frame.id === 'aqara-s1-plus') room.keys.kiln = room.id + random(20);
        record(room, 'joined');
      } else if (!room.joined) return this.reject(ws);
      else if (b.op === 'chat' && clean(b.text, 500)) {
        record(room, 'chat', { role, text: clean(b.text, 500) });
      } else if (b.op === 'request' && role === 'maintainer' && Object.hasOwn(checks, b.check)) {
        if (room.pending || !room.progress?.support || !room.connection) return this.reject(ws);
        if (b.check === 'startup' && (!room.progress.adb || room.progress.busy)) return this.reject(ws);
        room.pending = { id: crypto.randomUUID(), check: b.check, title: checks[b.check], running: false };
        record(room, 'request', { title: room.pending.title });
      } else return this.reject(ws);
      await this.commit(room);
    });
  }

  kiln(room, b) {
    if (b.op === 'progress') {
      if (room.progress && room.progress.support !== (b.support === true)) return false;
      if (b.demo !== true || b.frame !== 'aqara-s1-plus' || !clean(b.step, 90)) return false;
      const progress = {
        step: clean(b.step, 90),
        state: clean(b.state, 50),
        support: b.support === true,
        busy: b.busy !== false,
        adb: b.adb === true,
      };
      if (Number.isInteger(b.percent) && b.percent >= 0 && b.percent <= 100) progress.percent = b.percent;
      if (JSON.stringify(room.progress) === JSON.stringify(progress)) return 'ignore';
      if (
        room.progress?.step !== progress.step ||
        !progress.support ||
        ((!progress.adb || progress.busy) && room.pending?.check === 'startup')
      )
        cancel(room);
      room.progress = progress;
      record(room, 'progress', progress);
      return true;
    }
    const p = room.pending;
    if (!p || b.id !== p.id || !room.progress?.support) return false;
    if (b.op === 'approve' && p.check === 'startup' && !p.running) {
      if (room.progress.busy || !room.progress.adb || !kilnDiagnostic('adb', ['getprop sys.boot_completed']))
        return false;
      p.running = true;
      record(room, 'approved', { title: p.title });
      return 'claim';
    }
    let status,
      output = '';
    if (b.op === 'decline' && !p.running) status = 'Declined';
    else if (b.op === 'reply' && p.check === 'screen') {
      status = 'Owner reply';
      output = clean(b.text, 500);
    } else if (b.op === 'result' && p.running) {
      status = 'Device output';
      output = b.started === true ? 'Android started' : 'Startup not confirmed';
    } else return false;
    record(room, 'result', { title: p.title, status, output });
    delete room.pending;
    return true;
  }

  reject(ws) {
    ws.send(JSON.stringify({ error: 'Unavailable or stale request' }));
  }
  send(ws, room, role) {
    if (ws.readyState !== 1) return;
    if (role === 'maintainer' && ws.deserializeAttachment().until <= Date.now()) {
      ws.close(4001, 'Reauthenticate');
      return;
    }
    // Kiln never receives the room transcript, invite or other participants' credentials.
    if (role === 'kiln') {
      ws.send(JSON.stringify({ pending: room.pending ?? null }));
      return;
    }
    const data = {
      role,
      frame: room.frame,
      login: room.login,
      local: room.local,
      joined: room.joined,
      expires: room.expires,
      events: room.events,
      progress: room.progress,
      pending: !!room.pending,
    };
    if (role === 'maintainer') {
      data.reauthorize = ws.deserializeAttachment().until;
      if (!room.joined) data.invite = room.keys.owner;
    }
    if (role === 'owner' && room.joined) {
      if (!ws.deserializeAttachment().admitted) {
        ws.close(4000, 'Invitation already used');
        return;
      }
      data.resume = room.keys.owner;
    }
    if (role === 'owner' && room.keys.kiln) data.kiln = demo + '/aqara-s1-plus?demo=app#gather=' + room.keys.kiln;
    ws.send(JSON.stringify(data));
  }
  async commit(room) {
    await this.ctx.storage.put('room', room);
    for (const ws of this.ctx.getWebSockets()) {
      const { role, connection } = ws.deserializeAttachment();
      if (role === 'kiln' && room.connection !== connection) continue;
      try {
        this.send(ws, room, role);
      } catch {
        ws.close(1011, 'Disconnected');
      }
    }
  }
  webSocketClose(ws) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const { role, connection } = ws.deserializeAttachment();
      ws.close(1000);
      if (role !== 'kiln') return;
      const room = await this.ctx.storage.get('room');
      if (!room || room.connection !== connection) return;
      cancel(room);
      delete room.connection;
      delete room.progress;
      room.keys.kiln = room.id + random(20);
      record(room, 'paused');
      await this.commit(room);
    });
  }
  webSocketError(ws) {
    return this.webSocketClose(ws);
  }
  async erase() {
    const room = await this.ctx.storage.get('room');
    await this.ctx.storage.deleteAll();
    await this.ctx.storage.deleteAlarm();
    if (room) this.ctx.waitUntil(directory(this.env, room.creator).remove(room.id));
    for (const ws of this.ctx.getWebSockets()) {
      if (ws.readyState === 1) {
        ws.send(JSON.stringify({ ended: true }));
        ws.close(4000, 'Session ended');
      }
    }
  }
  alarm() {
    return this.erase();
  }
}
