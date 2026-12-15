import { DurableObject } from 'cloudflare:workers';
import { kilnDiagnostic, redact } from '../../../tools/remote-bench/policy.mjs';

const demo = 'http://127.0.0.1:5174';
const origins = new Set(['http://127.0.0.1:8792', 'http://localhost:8792']);
const random = (bytes) =>
  Array.from(crypto.getRandomValues(new Uint8Array(bytes)), (b) => b.toString(16).padStart(2, '0')).join('');
const deny = () => new Response(null, { status: 404 });
const clean = (value, limit) => (typeof value === 'string' ? redact(value).trim().slice(0, limit) : '');

// No public bootstrap. A local dev flag and matching browser origins are both required.
export default {
  async fetch(req, env) {
    const url = new URL(req.url),
      origin = req.headers.get('Origin');
    if (env.LOCAL_DEMO !== '1' || !origins.has(url.origin)) return deny();
    const create = url.pathname === '/rooms' && req.method === 'POST';
    if (create) {
      if (origin !== url.origin || req.headers.get('Content-Type') !== 'application/json') return deny();
    } else if (
      req.method !== 'GET' ||
      url.pathname !== '/events' ||
      req.headers.get('Upgrade') !== 'websocket' ||
      (origin !== url.origin && origin !== demo)
    )
      return deny();
    // Never put a capability in a request URL. The first 24 hex digits route to a room.
    const match = /^gather,\s*([a-f0-9]{64})$/.exec(req.headers.get('Sec-WebSocket-Protocol') || '');
    if (!create && !match) return deny();
    const id = create ? random(12) : match[1].slice(0, 24);
    const headers = create ? new Headers() : new Headers(req.headers);
    headers.set('X-Room', id);
    headers.set('X-Key', create ? '' : match[1]);
    return env.ROOMS.get(env.ROOMS.idFromName(id)).fetch(req.url, { method: req.method, headers });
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
        const id = req.headers.get('X-Room');
        const keys = { maintainer: id + random(20), owner: id + random(20) };
        const expires = Date.now() + 3600000;
        await store.setAlarm(expires);
        await store.put('room', { keys, expires, events: [], seq: 0, joined: false, id });
        return Response.json({ key: keys.maintainer }, { status: 201, headers: { 'Cache-Control': 'no-store' } });
      }
      if (!room || room.expires <= Date.now()) return deny();
      const role = Object.keys(room.keys).find((k) => room.keys[k] === req.headers.get('X-Key'));
      if (!role || (role === 'kiln') !== (req.headers.get('Origin') === demo)) return deny();
      const pair = new WebSocketPair();
      const connection = crypto.randomUUID();
      if (role === 'kiln') {
        if (room.connection) return deny();
        room.connection = connection;
        delete room.keys.kiln; // single use, also on disconnect
      }
      this.ctx.acceptWebSocket(pair[1], [role]);
      pair[1].serializeAttachment({ role, connection });
      if (role === 'kiln') await this.commit(room);
      else this.send(pair[1], room, role);
      return new Response(null, { status: 101, webSocket: pair[0], headers: { 'Sec-WebSocket-Protocol': 'gather' } });
    });
  }

  webSocketMessage(ws, message) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const { role, connection } = ws.deserializeAttachment();
      const room = await this.ctx.storage.get('room');
      if (!room || room.expires <= Date.now()) {
        ws.close(4000, 'Session ended');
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
        room.keys.kiln = room.id + random(20);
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
    // Kiln never receives the room transcript, invite or other participants' credentials.
    if (role === 'kiln') {
      ws.send(JSON.stringify({ pending: room.pending ?? null }));
      return;
    }
    const data = {
      role,
      joined: room.joined,
      expires: room.expires,
      events: room.events,
      progress: room.progress,
      pending: !!room.pending,
    };
    if (role === 'maintainer') data.invite = room.keys.owner;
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
    await this.ctx.storage.deleteAll();
    await this.ctx.storage.deleteAlarm();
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
