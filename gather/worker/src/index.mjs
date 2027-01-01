/* global WebSocketPair */
import { benchMode, deviceMessage, deviceView, transferScope, unplug } from './device.mjs';
import { createTerminal } from '../../../tools/remote-bench/terminal.mjs';
import { githubAction, integrationCheck, revisions } from './github.mjs';
import { transfer as uploadTransfer } from './transfer.mjs';
import { artifact, types, limit } from './artifacts.mjs';
import { handoff, mailRoutes } from './handoff.mjs';
import { installStats } from './install-stats.mjs';
export { InstallCounts } from './install-stats.mjs';
import { audience, visible, page, append, fileName } from './history.mjs';
import { guestsEnd, idleMs, lengthen } from './idle.mjs';
import { DurableObject } from 'cloudflare:workers';
import { kilnDiagnostic, redact } from '../../../tools/remote-bench/policy.mjs';

import { auth, hosted, local, principal } from './auth.mjs';
import { access as agentAccess, activeAgent, asMaintainer } from './delegation.mjs';
import { signature } from '../public/names.mjs';
import { kilnBeta } from '../../beta.mjs';
import { teamCatalog, saveFrame } from './team-frames.mjs';
import { catalog, frameScreen } from './catalog.mjs';
import {
  admitKiln,
  closeKiln,
  isKilnKey,
  kilnLink,
  kilnMessage,
  kilnOrigin,
  kilnView,
  moveKiln,
  offerKiln,
  tooMany,
} from './kiln.mjs';
export { Login, Workspace } from './auth.mjs';
export { KilnInbox } from './inbox.mjs';

const refreshMs = 60_000;
// The bucket's one-day orphan rule applies to every object, even a backup in
// a room that lasts a month. Rotate live files ahead of it, with six hours to
// try again, without extending room activity.
const renewMs = 18 * 60 * 60_000;
const retryMs = 5 * 60_000;
const renewAt = (file) => Math.max((file.renewed ?? file.at) + renewMs, (file.tried ?? 0) + retryMs);

const random = (bytes) =>
  Array.from(crypto.getRandomValues(new Uint8Array(bytes)), (b) => b.toString(16).padStart(2, '0')).join('');
// A closing socket can still deliver messages, and sending to one throws. Every
// send goes through `tell`, and every deliberate close revokes the socket first.
const live = (ws) => ws.readyState === 1;
function tell(ws, data) {
  if (!live(ws)) return;
  try {
    ws.send(typeof data === 'string' ? data : JSON.stringify(data));
  } catch {
    /* It closed in between. Its close handler cleans up. */
  }
}
function shut(ws, code, reason) {
  if (!live(ws)) return;
  ws.serializeAttachment({ ...ws.deserializeAttachment(), revoked: true });
  ws.close(code, reason);
}
const deny = () => new Response(null, { status: 404 });
const clean = (value, limit) =>
  typeof value === 'string'
    ? redact(value.slice(0, limit * 4))
        .trim()
        .slice(0, limit)
    : '';

// One list for the whole team. Every signed-in maintainer can see and join any session.
const directory = (env) => env.WORKSPACES.get(env.WORKSPACES.idFromName('team'));
const seats = { maintainer: 12, owner: 4, observer: 20, agent: 3, kiln: 4 };
const roomBytes = 8 * 1024 ** 3;
const json = (value, status = 200) => Response.json(value, { status, headers: { 'Cache-Control': 'no-store' } });
// A device Glassworks doesn't know yet has only the name somebody gave it.
const unlisted = (name) => ({
  id: 'other',
  name,
  status: 'bring-up',
  summary: '',
  display: null,
  api: null,
  image: false,
});
// The design and team scripts belong to the directory, not every room snapshot.
function roomFrame(listed) {
  const frame = { ...listed };
  delete frame.model;
  delete frame.scripts;
  delete frame.pr;
  return frame;
}
export default {
  async fetch(req, env, ctx) {
    const url = new URL(req.url);
    let origin = req.headers.get('Origin');
    const isLocal = local(url, env);
    if (!isLocal && !hosted(url, env)) return deny();
    if (!isLocal && url.pathname !== '/auth/logout') {
      // Anonymous contributions share an edge-wide budget. No address is forwarded to the counter.
      const key = url.pathname === '/kiln-stats' && req.method !== 'GET'
        ? 'install-counts' : req.headers.get('CF-Connecting-IP') || 'unknown';
      if (!(await env.ENTRY_LIMIT.limit({ key })).success) return json({ error: 'Please retry later' }, 429);
    }
    if (url.pathname === '/maintainer-access') return agentAccess(req, env, url, isLocal);
    if (url.pathname === '/maintainer-events' || req.headers.has('X-Gather-Agent')) {
      const delegated = await asMaintainer(req, env, url, isLocal).catch(() => undefined);
      if (!delegated) return json({error:'Authorize this Gather agent first.'},401);
      req = delegated;
      origin = url.origin;
    }
    if (url.pathname === '/kiln-stats') return installStats(req, env, url, isLocal);
    if (url.pathname === '/kiln-reports' || url.pathname.startsWith('/kiln-reports/')) {
      return handoff(req, env, url, isLocal);
    }
    if (url.pathname.startsWith('/mail/')) return mailRoutes(req, env, url);
    const screen = /^\/frame-screen\/([a-f0-9]{40})\/([a-z0-9][a-z0-9.-]{0,80})$/.exec(url.pathname);
    if (screen && req.method === 'GET' && !isLocal) return frameScreen(screen[1], screen[2], ctx);
    if (url.pathname.startsWith('/auth/')) return auth(req, env);
    if (url.pathname === '/kiln-beta' && req.method === 'GET') {
      const user = await principal(req, env, true);
      if (!user?.token) return deny();
      try {
        return json(
          await kilnBeta({ pr: Number(url.searchParams.get('pr')), frame: url.searchParams.get('frame') }, user.token),
        );
      } catch {
        return json({ error: 'Could not check the beta installer.' }, 503);
      }
    }
    if (url.pathname === '/integrations' && req.method === 'GET') {
      const user = await principal(req, env, true);
      return user?.token ? integrationCheck(user.token) : deny();
    }
    if (url.pathname === '/revisions' && req.method === 'GET') {
      const user = await principal(req, env, true);
      if (!user?.token) return deny();
      const id = url.searchParams.get('frame');
      if (!(await catalog(false, ctx, user.token)).frames.some((f) => f.id === id)) return deny();
      return revisions(id, user.token);
    }
    if (url.pathname === '/github' && origin === url.origin && req.method === 'POST') {
      const key = /^Bearer ([0-9a-f]{64})$/.exec(req.headers.get('Authorization') || '')?.[1];
      if (
        !key ||
        req.headers.get('Content-Type') !== 'application/json' ||
        Number(req.headers.get('Content-Length')) > 2048
      )
        return deny();
      const stub = env.ROOMS.get(env.ROOMS.idFromName(key.slice(0, 24)));
      return githubAction(stub, key, await principal(req, env, true), await req.json().catch(() => null), env);
    }
    // The request only names a frame. What the room gets comes from the catalog.
    if (url.pathname === '/rooms/frame' && origin === url.origin && req.method === 'POST') {
      const key = /^Bearer ([0-9a-f]{64})$/.exec(req.headers.get('Authorization') || '')?.[1];
      if (
        !key ||
        req.headers.get('Content-Type') !== 'application/json' ||
        Number(req.headers.get('Content-Length')) > 512
      )
        return deny();
      const user = await principal(req, env, true);
      if (!user) return json({ error: 'Sign in required' }, 401);
      const { frame: id } = (await req.json().catch(() => null)) ?? {};
      const { frames } = await teamCatalog(await catalog(isLocal, ctx, user.token), env);
      const listed = frames.find((f) => f.id === id);
      if (!listed && id !== 'other') return json({ error: 'This frame isn’t in the catalog.' }, 400);
      const stub = env.ROOMS.get(env.ROOMS.idFromName(key.slice(0, 24)));
      const refused = await stub.move(key, user.id, listed ? roomFrame(listed) : null);
      return refused ? json({ error: refused.error }, refused.status) : json({ ok: true });
    }
    const transfer = /^\/transfer\/(stage|share|[0-9a-f-]{36})$/.exec(url.pathname);
    if (transfer && req.method === 'PUT' && env.FILES && origin === url.origin) {
      return uploadTransfer(req, env, await principal(req, env), transfer[1]);
    }
    const file = /^\/artifacts\/([a-f0-9-]{36})$/.exec(url.pathname);
    if (file) {
      if (!env.FILES) return deny();
      const key = /^Bearer ([0-9a-f]{64})$/.exec(req.headers.get('Authorization') || '')?.[1];
      if (!key || !['GET', 'PUT', 'DELETE'].includes(req.method) || (req.method !== 'GET' && origin !== url.origin))
        return deny();
      return artifact(req, env, await principal(req, env), key, file[1]);
    }
    // A WebSocket can't say why it was refused. This tells a returning tab or
    // thread whether its seat is really gone (410), so it never gives up during
    // a deploy or an outage, and whether a maintainer needs to sign in (401).
    if (req.method === 'GET' && url.pathname === '/seat') {
      const key = /^Bearer ([0-9a-f]{64})$/.exec(req.headers.get('Authorization') || '')?.[1];
      if (!key) return deny();
      const role = await env.ROOMS.get(env.ROOMS.idFromName(key.slice(0, 24))).seat(key);
      const status = !role ? 410 : role === 'maintainer' && !(await principal(req, env)) ? 401 : 204;
      return new Response(null, { status, headers: { 'Cache-Control': 'no-store' } });
    }
    if (req.method === 'GET' && url.pathname === '/health') {
      const data = await catalog(isLocal, ctx);
      return json({ frames: data.frames.length, source: data.sha ? 'github' : 'bundled', fallback: !!data.fallback });
    }
    if (url.pathname === '/workspace/frame' && req.method === 'POST') return saveFrame(req, env, isLocal);
    const create = url.pathname === '/rooms' && req.method === 'POST';
    const workspace = url.pathname === '/workspace' && req.method === 'GET';
    if (create || workspace) {
      if (create && (origin !== url.origin || req.headers.get('Content-Type') !== 'application/json')) return deny();
      const user = await principal(req, env, true);
      if (!user) return json({ error: 'Sign in required' }, 401);
      const data = await teamCatalog(await catalog(isLocal, ctx, user.token), env);
      if (workspace) {
        try {
          const rooms = await directory(env).list();
          return json({ ...data, login: user.login, local: isLocal, rooms });
        } catch {
          console.warn('Workspace directory unavailable');
          return json({ error: 'Session directory unavailable' }, 503);
        }
      }
      if (Number(req.headers.get('Content-Length')) > 1024) return deny();
      const input = await req.json().catch(() => null);
      // Most bring-ups start before a frame exists. Those rooms carry a plain device name.
      const device = clean(input?.device, 80);
      const selectedFrame = device
        ? unlisted(device)
        : data.frames.find((f) => f.id === (input?.frame ?? (isLocal ? 'aqara-s1-plus' : null)));
      if (!input || !selectedFrame) return json({ error: 'Unknown frame' }, 400);
      const frame = roomFrame(selectedFrame);
      const id = random(12);
      return env.ROOMS.get(env.ROOMS.idFromName(id)).fetch(req.url, {
        method: 'POST',
        body: JSON.stringify({
          id,
          frame,
          title: clean(input.title, 90),
          login: user.login,
          agentOf: signature(user).agentOf,
          creator: user.id,
          local: isLocal,
        }),
      });
    }
    // A thread may knock using a public room ID. Only a non-browser connector
    // can do so. No session data is sent until both humans accept it.
    const agent = url.pathname === '/agent' && !origin;
    if (
      req.method !== 'GET' ||
      (!agent && url.pathname !== '/events') ||
      req.headers.get('Upgrade') !== 'websocket' ||
      (!agent && origin !== url.origin && origin !== kilnOrigin(isLocal))
    )
      return deny();
    const match = /^gather,\s*([0-9a-f]{64})$/.exec(req.headers.get('Sec-WebSocket-Protocol') || '');
    if (!match) return deny();
    const id = match[1].slice(0, 24);
    const headers = new Headers({
      Upgrade: 'websocket',
      'X-Key': match[1],
      Origin: origin || '',
      'X-Agent': agent ? '1' : '0',
    });
    if (!agent && origin === url.origin) {
      const user = await principal(req, env);
      if (user) {
        headers.set('X-Creator', user.id);
        headers.set('X-Login', user.login);
        if (user.delegated) headers.set('X-Delegate', user.delegated);
        headers.set('X-Until', String(user.until));
      }
    }
    return env.ROOMS.get(env.ROOMS.idFromName(id)).fetch(req.url, { method: 'GET', headers });
  },
};
const textLimit = 4000;
const peopleOnly =
  'Private messages are only for the owner and the maintainers. Agents can’t read or write them. Nothing was sent.';
// The name somebody typed for a device without a frame. It stays through every move. A move writes it down, or null
// when the room was opened under a frame and nobody typed one.
const typedName = ({ frame, typed }) =>
  typed === undefined && frame.id === 'other' ? frame.name : (typed ?? undefined);
// Where the team's list shows a room.
const filed = (room) => ({ frame: room.frame.id, device: typedName(room) });
const checks = { screen: 'Check the display', startup: 'Check Android startup' };
const signed = ({ by, agentOf }) => ({ by, agentOf });
function record(room, type, fields = {}) {
  room.events.push({ seq: ++room.seq, at: Date.now(), type, ...fields });
  // Snapshots carry a recent window. The complete log lives in SQLite, so an
  // event may only leave the window once it has been written there.
  while (
    room.events[0].seq <= (room.logged ?? 0) &&
    (room.events.length > 40 || (room.events.length > 1 && JSON.stringify(room.events).length > 26000))
  )
    room.events.shift();
}
function cancel(room) {
  if (!room.pending) return;
  record(room, 'result', {
    requestId: room.pending.id,
    title: room.pending.title,
    status: room.pending.running ? 'Unknown outcome' : 'Canceled',
  });
  delete room.pending;
}

export class Room extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    // Before anything else, even the alarm that would have ended the room.
    ctx.blockConcurrencyWhile(async () => {
      const room = await ctx.storage.get('room');
      if (!room) return;
      // Agents could make and read a replacement owner link once. Whoever opens one reads the private messages, so
      // only a link that a person is known to have made still works.
      const stray = !!room.keys.invite && room.keys.invite !== room.personal;
      if (stray) delete room.keys.invite;
      const longer = lengthen(room);
      if (!stray && !longer) return;
      await ctx.storage.put('room', room);
      if (!longer) return;
      await this.schedule(room);
      this.listed(room);
    });
  }
  // Keep the end in the team's list the same as the room's.
  listed({ id, expires, idle }) {
    this.ctx.waitUntil(directory(this.env).summary(id, { expires, idle }));
  }
  fetch(req) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const store = this.ctx.storage;
      const room = await store.get('room');
      if (req.method === 'POST') {
        if (room) return deny();
        const { id, frame, title, creator, login, agentOf, local } = await req.json();
        const keys = { maintainer: id + random(20), owner: id + random(20) };
        const created = Date.now(),
          expires = created + idleMs;
        await this.schedule({ expires });
        await store.put('room', {
          keys,
          created,
          expires,
          idle: idleMs,
          events: [],
          seq: 0,
          joined: false,
          id,
          frame,
          title,
          creator,
          login,
          agentOf,
          local,
        });
        await directory(this.env).add({
          key: keys.maintainer,
          ...filed({ frame }),
          title,
          login,
          agentOf,
          created,
          expires,
          idle: idleMs,
        });
        return Response.json({ key: keys.maintainer }, { status: 201, headers: { 'Cache-Control': 'no-store' } });
      }
      if (!room || room.expires <= Date.now()) return deny();
      if (this.dismissGuests(room)) await this.commit(room, true);
      // Noticing that somebody is gone is no activity, and neither is a guest coming back.
      if (this.reconcile(room)) await this.commit(room, true);
      const key = req.headers.get('X-Key');
      const slot =
        req.headers.get('X-Agent') === '1'
          ? 'agent'
          : isKilnKey(room, key)
            ? 'kiln'
            : Object.keys(room.keys).find((k) => room.keys[k] === key);
      // A phone link and a replacement invitation both admit the owner, once.
      const via = ['phone', 'invite'].includes(slot) ? slot : undefined;
      const role = via ? 'owner' : slot;
      const delegation = req.headers.get('X-Delegate');
      if (delegation && role !== 'maintainer') return deny();
      // Pairing belongs to the thread, not to one socket. The same key may
      // return after a network drop or a deploy until somebody disconnects it.
      const returning = role === 'agent' && room.agent?.stage === 'connected' && room.agent.key === key;
      if (
        role === 'agent' &&
        !returning &&
        (!room.joined ||
          !room.pairUntil ||
          room.pairUntil <= Date.now() ||
          room.agent ||
          Object.values(room.keys).includes(key))
      )
        return deny();
      if (via === 'phone' && !(room.phoneUntil > Date.now())) return deny();
      if (!role || (role === 'kiln') !== (req.headers.get('Origin') === kilnOrigin(room.local))) return deny();
      const until = Number(req.headers.get('X-Until'));
      if (role === 'maintainer' && (!req.headers.get('X-Creator') || !(until > Date.now()))) return deny();
      // A socket we closed may linger until its computer wakes up. It holds no seat.
      const seated = this.ctx.getWebSockets(role).filter((ws) => live(ws) && !ws.deserializeAttachment()?.revoked);
      if (seated.length >= seats[role]) return deny();
      const pair = new WebSocketPair();
      const connection = crypto.randomUUID();
      if (role === 'kiln' && !admitKiln(room, key, connection, this.ctx.getWebSockets('kiln'))) return deny();
      if (returning) {
        room.agent.connection = connection;
        delete room.agent.offline;
        for (const ws of this.ctx.getWebSockets('agent')) if (ws.readyState === 1) shut(ws, 4009, 'Reconnected');
      } else if (role === 'agent') {
        room.agent = { connection, key, code: random(5), stage: 'review', thinking: false };
        delete room.pairUntil;
      }
      this.ctx.acceptWebSocket(pair[1], [role]);
      pair[1].serializeAttachment({
        role,
        delegation,
        connection,
        until,
        via,
        // The exact link that opened this tab. A later link of the same kind must not admit it.
        link: via ? key : undefined,
        // From the grant, never from anything a client says about itself.
        ...(role === 'maintainer' && signature({ login: req.headers.get('X-Login'), delegated: delegation })),
        admitted: role === 'owner' ? room.joined && !via : role !== 'observer',
      });
      // They get a new invitation to send, and that has its week again. An agent that only looks gets none (send).
      if (role === 'maintainer' && !delegation && !room.joined && room.quiet) await this.extend(room, Date.now());
      if (role === 'kiln' || role === 'agent') await this.commit(room, role === 'agent');
      else this.send(pair[1], room, role);
      if (role === 'maintainer' || (role === 'owner' && room.joined && !via)) this.presence(room, pair[1]);
      if (role === 'maintainer' && room.device?.live && this.terminal?.live())
        tell(pair[1], { terminal: this.terminal.snapshot() });
      return new Response(null, { status: 101, webSocket: pair[0], headers: { 'Sec-WebSocket-Protocol': 'gather' } });
    });
  }

  // A reset or a new process can lose a close event. Whoever held the device or
  // shared Kiln without a live socket is gone, and must not lock out the owner.
  reconcile(room) {
    const here = new Set();
    for (const ws of this.ctx.getWebSockets()) {
      const { connection, revoked } = ws.deserializeAttachment() ?? {};
      if (live(ws) && !revoked) here.add(connection);
    }
    let changed = false;
    if (room.device && !here.has(room.device.connection)) {
      this.terminal?.stop(room.device.connection);
      unplug(room, record);
      changed = true;
    }
    if (room.connection && !here.has(room.connection)) {
      cancel(room);
      closeKiln(room, room.id + random(20));
      changed = true;
    }
    if (room.agent && !room.agent.offline && !here.has(room.agent.connection)) {
      if (room.agent.stage === 'connected') Object.assign(room.agent, { offline: Date.now(), thinking: false });
      else this.detach(room);
      changed = true;
    }
    return changed;
  }
  // A laptop that slept can leave a socket that looks alive for minutes. The
  // owner may take the controls over in this tab, unless the other is mid-step.
  takeOver(room, ws) {
    const { connection } = ws.deserializeAttachment();
    const holder = this.ctx
      .getWebSockets('owner')
      .find((peer) => peer.deserializeAttachment().connection === room.device.connection);
    if (!holder || room.device.connection === connection) return false;
    // Browsers slow a hidden tab's timers to about one a minute. Give a running
    // step several missed beats before believing the tab is gone.
    const quiet = Date.now() - (holder.deserializeAttachment().heard ?? 0) > 5 * 60000;
    if (room.device.proposal?.status === 'running' && !quiet) return false;
    this.terminal?.stop(room.device.connection);
    unplug(room, record);
    return true;
  }
  async seat(key) {
    const room = await this.ctx.storage.get('room');
    if (!room || room.expires <= Date.now()) return null;
    if (room.agent?.key === key) return 'agent';
    return Object.keys(room.keys).find((k) => room.keys[k] === key) ?? null;
  }
  async authorizeTransfer(key, creator, id) {
    const room = await this.ctx.storage.get('room');
    if (!room || room.expires <= Date.now()) return null;
    if ((room.files ?? []).reduce((sum, f) => sum + f.size, 0) >= roomBytes) return null;
    if (id === 'share') {
      const from = this.sender(room, key, creator);
      return room.joined && from && (room.files?.length ?? 0) < limit ? { share: from, connection: from.role } : null;
    }
    // Any signed-in maintainer acts for the team that opened the room.
    return transferScope(room, key, creator && room.creator, id, benchMode(this.env));
  }
  // Identify a file sender by capability. Observers and Kiln never qualify.
  sender(room, key, creator) {
    if (key === room.keys.owner) return { role: 'owner', by: room.ownerName };
    if (key === room.keys.maintainer && creator) return { role: 'maintainer' };
    if (room.agent?.stage === 'connected' && room.agent.key === key) return { role: 'agent' };
    return null;
  }
  addPart(key, creator, id, scope, part) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const fresh = await this.authorizeTransfer(key, creator, id);
      if (!fresh || fresh.connection !== scope.connection) return null;
      const room = await this.ctx.storage.get('room');
      const slot = fresh.stage ? 'stage' : fresh.share ? 'share-' + fresh.connection : 'backup';
      const uploads = (room.uploads ??= {});
      if (!part.offset) {
        if (uploads[slot]) await this.env.FILES.delete(uploads[slot].parts);
        uploads[slot] = {
          id,
          key,
          connection: fresh.connection,
          upload: crypto.randomUUID(),
          offset: 0,
          sha: part.sha,
          size: part.size,
          parts: [],
        };
      }
      const u = uploads[slot];
      if (
        !u ||
        u.id !== id ||
        u.key !== key ||
        u.connection !== fresh.connection ||
        u.sha !== part.sha ||
        u.size !== part.size ||
        u.offset !== part.offset ||
        (part.offset && u.upload !== part.upload)
      )
        return null;
      u.parts.push(part.object);
      u.offset += part.length;
      const done = u.offset === u.size;
      if (done) Reflect.deleteProperty(uploads, slot);
      await this.activity(room, true);
      await this.ctx.storage.put('room', room);
      return done ? { parts: u.parts } : { upload: u.upload, offset: u.offset };
    });
  }
  completeTransfer(key, creator, id, scope, file) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const fresh = await this.authorizeTransfer(key, creator, id);
      if (!fresh || fresh.connection !== scope.connection) return false;
      const room = await this.ctx.storage.get('room');
      const { name, from, ...stored } = file;
      const entry = fresh.share
        ? { ...stored, id: crypto.randomUUID(), shared: true, name: fileName(name) }
        : scope.stage
          ? { ...stored, id: crypto.randomUUID(), staged: true, name: name ? fileName(name) : 'staged.bin' }
          : { ...stored, id, backup: fresh, name: fresh.screenshot ? 'screenshot.png' : 'device-read.bin' };
      entry.at = Date.now();
      // A maintainer testing an owner tab carries both credentials. The capability decides.
      Object.assign(entry, { role: fresh.share?.role }, key === room.keys.maintainer ? from : { by: fresh.share?.by });
      (room.files ??= []).push(entry);
      // Don't leave the first copy to the activity timer. A deploy in that minute would lose it, and the file.
      await this.schedule(room);
      if (fresh.share)
        record(room, 'shared', {
          requestId: entry.id,
          title: entry.name,
          status: 'File shared',
          role: fresh.share.role,
          by: entry.by,
          agentOf: entry.agentOf,
          image: entry.image,
        });
      await this.commit(room);
      return { id: entry.id, size: entry.size, sha256: entry.sha };
    });
  }

  terminalPacket(ws, room, connection, packet) {
    if (room.device?.connection !== connection || !packet) return false;
    this.currentAgent = room.agent;
    if (!this.terminal)
      this.terminal = createTerminal((data) => {
        for (const peer of this.ctx.getWebSockets()) {
          const info = peer.deserializeAttachment();
          if (
            (info.role === 'maintainer' && info.until > Date.now()) ||
            (info.role === 'observer' && info.admitted) ||
            (info.role === 'agent' &&
              this.currentAgent?.stage === 'connected' &&
              this.currentAgent.connection === info.connection)
          ) {
            if (peer.readyState === 1) tell(peer, { terminal: data });
          }
        }
      });
    return this.terminal.receive(connection, packet);
  }
  async manages(key, creator) {
    const room = await this.ctx.storage.get('room');
    return !!room && room.expires > Date.now() && !!creator && room.keys.maintainer === key;
  }
  link(key, creator, ref, remove) {
    return this.ctx.blockConcurrencyWhile(async () => {
      if (!(await this.manages(key, creator))) return false;
      const room = await this.ctx.storage.get('room');
      const links = (room.links || []).filter((l) => l.number !== ref.number);
      if (!remove && links.length >= 12) return false;
      room.links = remove ? links : [...links, ref];
      await this.commit(room);
      return true;
    });
  }
  // File the room under a frame, or under none again. People, messages, files, names and the end date stay.
  move(key, creator, listed) {
    return this.ctx.blockConcurrencyWhile(async () => {
      if (!(await this.manages(key, creator))) return { status: 403, error: 'Only a maintainer can move this session.' };
      const room = await this.ctx.storage.get('room');
      // After a restart nobody may have come back yet. A device or Kiln that is gone holds nothing up.
      if (this.reconcile(room)) await this.commit(room, true);
      const from = room.frame;
      const typed = typedName(room);
      const frame = listed ?? unlisted(typed ?? from.name);
      if (frame.id === from.id) return this.file(room);
      // The owner's consent and the name of their backup are bound to the step's frame.
      if (room.device?.proposal)
        return { status: 409, error: 'A device step is still open. Finish or cancel it, then move the session.' };
      if (!moveKiln(room, frame, room.id + random(20)))
        return {
          status: 409,
          error: 'The owner is sharing an install from Kiln. Wait until it stops, then move the session.',
        };
      room.typed = typed ?? null;
      record(room, 'moved', {
        title: listed ? 'Moved to ' + frame.name : 'No longer filed under a frame',
        from: from.name,
      });
      // Filing is upkeep. Only people and panels using the session give it another month.
      await this.commit(room, true);
      return this.file(room);
    });
  }
  // Whoever moved the room looks at the list next, so wait for its row. If that fails, the next commit or the same move
  // again writes it.
  async file(room) {
    try {
      await directory(this.env).summary(room.id, filed(room));
      return null;
    } catch {
      delete room.summary;
      await this.ctx.storage.put('room', room);
      return { status: 503, error: 'The session moved, but the list doesn’t show it yet. Move it there again.' };
    }
  }
  claimArchive(key, creator, { id, version, op, frame }) {
    return this.ctx.blockConcurrencyWhile(async () => {
      if (!(await this.manages(key, creator))) return null;
      const room = await this.ctx.storage.get('room');
      const file = room.files?.find((f) => f.id === id && f.name === 'boot.img' && f.archive);
      if (!file || room.local || file.lock || file.release?.published || room.expires - Date.now() < 120000)
        return null;
      if (op === 'draft' ? file.release : !file.release || file.release.version !== version) return null;
      // A new release is named after the frame. It has to be the one the maintainer confirmed.
      if (op === 'draft' && frame !== room.frame.id) return { moved: true };
      file.lock = crypto.randomUUID();
      await this.commit(room);
      return { frame: room.frame.id, file, lock: file.lock };
    });
  }
  finishArchive(lock, release) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const room = await this.ctx.storage.get('room');
      const file = room?.files?.find((f) => f.lock === lock && lock);
      if (!file || room.expires <= Date.now()) return;
      delete file.lock;
      if (release) {
        file.release = release;
        record(room, 'archived', {
          title: 'boot.img',
          status: release.published ? 'Published privately' : 'Private draft verified',
        });
      }
      await this.commit(room);
    });
  }

  access(key, creator, id, method) {
    return this.ctx.blockConcurrencyWhile(() => this.fileAccess(key, creator, id, method));
  }
  async fileAccess(key, creator, id, method) {
    const room = await this.ctx.storage.get('room');
    if (!room?.joined || room.expires <= Date.now()) return null;
    const owner = room.keys.owner === key;
    const maintainer = room.keys.maintainer === key && !!creator;
    const reader = room.agent?.stage === 'connected' && room.agent.key === key && method === 'GET';
    if (!owner && !maintainer && !reader) return null;
    if (method === 'PUT') {
      const p = room.request;
      if (!owner || p?.id !== id || !Object.hasOwn(types, p.check) || (room.files?.length ?? 0) >= limit) return null;
      return { check: p.check };
    }
    const file = room.files?.find((f) => f.id === id);
    if (file && method === 'GET') await this.activity(room);
    return file ?? null;
  }

  completeFile(key, file) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const allowed = await this.fileAccess(key, null, file.id, 'PUT');
      if (!allowed) return false;
      const room = await this.ctx.storage.get('room');
      const { name } = types[allowed.check];
      (room.files ??= []).push({ ...file, name, at: Date.now(), image: allowed.check !== 'boot' });
      await this.schedule(room);
      record(room, 'shared', {
        requestId: file.id,
        title: name,
        status: 'File shared',
        role: 'owner',
        by: room.ownerName,
        image: allowed.check !== 'boot',
      });
      delete room.request;
      await this.commit(room);
      return true;
    });
  }
  removeFile(key, creator, id) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const file = await this.fileAccess(key, creator, id, 'DELETE');
      if (!file || file.lock) return false;
      const room = await this.ctx.storage.get('room');
      await this.env.FILES.delete(file.object);
      room.files = room.files.filter((item) => item.id !== id);
      if (room.request?.fileId === id) delete room.request;
      record(room, 'removed', { title: file.name, status: 'File removed' });
      await this.commit(room);
      return true;
    });
  }

  webSocketMessage(ws, message) {
    return this.ctx.blockConcurrencyWhile(async () => {
      try {
        await this.receive(ws, message);
      } catch (error) {
        // An error escaping here resets the whole room. Nothing was saved, so
        // tell the sender and carry on. Log the kind, never the content.
        console.warn('Message failed', error?.name);
        tell(ws, { error: 'That didn’t go through. Check the session before trying again.' });
      }
    });
  }
  async receive(ws, message) {
    const attachment = ws.deserializeAttachment();
    if (!live(ws) || attachment.revoked) return;
    const { role, connection, until } = attachment;
    if (Date.now() - (attachment.since ?? 0) >= 10000) {
      attachment.since = Date.now();
      attachment.count = 0;
      attachment.controlCount = 0;
    }
    attachment.count = (attachment.count ?? 0) + 1;
    if (role !== 'kiln' && attachment.count > (role === 'owner' ? 240 : role === 'observer' ? 12 : 30)) {
      shut(ws, 4008, 'Slow down');
      return;
    }
    attachment.heard = Date.now();
    ws.serializeAttachment(attachment);
    if (role === 'maintainer' && until <= Date.now()) {
      shut(ws, 4001, 'Reauthenticate');
      return;
    }
    if (attachment.delegation && !await activeAgent(this.env, attachment.delegation, this.env.LOCAL_DEMO === '1')) {
      shut(ws, 4001, 'Reauthenticate');
      return;
    }
    const room = await this.ctx.storage.get('room');
    if (!room || room.expires <= Date.now()) {
      shut(ws, 4000, 'Session ended');
      return;
    }
    if (role === 'owner' && room.joined && !attachment.admitted && !attachment.via) {
      shut(ws, 4000, 'Invitation already used');
      return;
    }
    if (typeof message !== 'string' || message.length > (role === 'owner' ? 410000 : 16384)) return this.reject(ws);
    let b;
    try {
      b = JSON.parse(message);
    } catch {
      return this.reject(ws);
    }
    if (!b || typeof b !== 'object') return this.reject(ws);
    if (b.op === 'history') return this.history(ws, room, b);
    if (role === 'observer') return this.observe(ws, room, b);
    if (attachment.via && !attachment.admitted) {
      if (b.op !== 'join') return this.reject(ws);
      return this.rejoin(ws, room, b);
    }
    if (
      role === 'owner' &&
      !(
        room.device?.connection === connection &&
        b.op === 'device' &&
        ['progress', 'terminal', 'telemetry', 'decision'].includes(b.action)
      )
    ) {
      attachment.controlCount = (attachment.controlCount || 0) + 1;
      ws.serializeAttachment(attachment);
      if (attachment.controlCount > 30) return this.reject(ws);
    }
    if (b.op === 'device' && room.joined && role !== 'kiln') {
      if (role === 'agent' && (room.agent?.connection !== connection || room.agent.stage !== 'connected'))
        return this.reject(ws);
      if (
        role === 'owner' &&
        this.env.BUILD?.id &&
        b.build !== this.env.BUILD.id &&
        (b.action === 'attach' || (b.action === 'decision' && b.body?.decision === 'running'))
      ) {
        tell(ws, { reload: true });
        return;
      }
      const ack = typeof b.ack === 'string' && /^[a-f0-9-]{36}$/.test(b.ack) ? b.ack : null;
      if (!ack) return this.reject(ws);
      let ok = false,
        commit = true,
        reason;
      if (b.action === 'terminal' && role === 'owner') {
        ok = this.terminalPacket(ws, room, connection, b.body);
        commit = ok && b.body.action !== 'chunk';
        if (commit) room.device.live = b.body.action === 'start';
      } else {
        if (b.action === 'attach' && role === 'owner' && room.device) {
          this.reconcile(room);
          if (room.device && b.body?.take === true && !this.takeOver(room, ws))
            reason = 'The other tab is running a step. Wait for it to finish.';
        }
        ok =
          !reason &&
          (await deviceMessage(room, role, connection, b, this.env.FILES, record, benchMode(this.env), (why) => {
            reason = why;
          }, attachment.agentOf));
        if (ok && role === 'agent' && b.action === 'propose') room.agent.thinking = false;
        if (ok && b.action === 'release') this.terminal?.stop(connection);
      }
      if (ok && commit) await this.commit(room);
      else if (ok) await this.activity(room);
      tell(ws, { ack, ok, reason: ok ? undefined : reason });
      return;
    }
    if (role === 'kiln') {
      if (room.connection !== connection) return this.reject(ws);
      if (tooMany(room, b, attachment.count)) return shut(ws, 4008, 'Slow down');
      const change = this.kiln(room, b, connection);
      if (change === 'ignore') return this.activity(room);
      if (change === 'refuse') return shut(ws, 4003, 'Wrong panel');
      if (!change) return this.reject(ws);
      await this.commit(room);
      if (change === 'stop') return shut(ws, 1000, 'Stopped');
      if (change === 'resume') tell(ws, { resume: room.kiln.resume });
      // A single-use go-ahead, never part of a reconnect snapshot.
      if (change === 'claim') tell(ws, { run: room.pending.id });
      return;
    }
    if (role === 'agent') {
      const ack = typeof b.ack === 'string' && /^[0-9a-f-]{36}$/.test(b.ack) ? b.ack : null;
      ws.serializeAttachment({ ...attachment, ack });
      if (room.agent?.connection !== connection || room.agent.stage !== 'connected') return this.reject(ws);
      if (b.op === 'thinking' && typeof b.active === 'boolean') {
        room.agent.thinking = b.active;
        await this.commit(room);
        this.ack(ws, true);
        return;
      }
      if (b.op === 'chat' && (b.channel ?? 'all') === 'all') room.agent.thinking = false;
      else if (b.op === 'chat' && b.channel === 'direct') return this.reject(ws, peopleOnly);
      else if (b.op !== 'ask' && b.op !== 'request') return this.reject(ws);
    }
    if (attachment.delegation) {
      const ack = typeof b.ack === 'string' && /^[a-f0-9-]{36}$/.test(b.ack) ? b.ack : null;
      ws.serializeAttachment({ ...attachment, ack });
    }
    if (b.op === 'end') {
      this.ack(ws, true);
      return this.erase();
    }
    if (role === 'maintainer' && b.op === 'title') {
      room.title = clean(b.text, 90);
      await this.commit(room);
      this.ack(ws, true);
      return;
    }
    if (role === 'owner' && b.op === 'join' && !room.joined) {
      room.joined = true;
      room.ownerName = clean(b.name, 40) || undefined;
      // An invitation grants one join. Only the accepting socket gets the replacement key.
      room.keys.owner = room.id + random(20);
      ws.serializeAttachment({ ...ws.deserializeAttachment(), admitted: true });
      offerKiln(room, room.id + random(20));
      record(room, 'joined');
    } else if (!room.joined) return this.reject(ws);
    else if (b.op === 'pair' && role === 'maintainer' && !room.agent) {
      room.pairUntil = Date.now() + 120000;
    } else if (b.op === 'acceptAgent' && room.agent && b.code === room.agent.code) {
      if (role === 'maintainer' && room.agent.stage === 'review') room.agent.stage = 'consent';
      else if (role === 'owner' && room.agent.stage === 'consent') {
        room.agent.stage = 'connected';
        record(room, 'agentJoined');
      } else return this.reject(ws);
    } else if (b.op === 'detach' && role !== 'agent') {
      this.detach(room);
    } else if (b.op === 'reinvite' && attachment.delegation && b.cancel !== true) {
      return this.reject(ws, 'Only a person can create a new owner link, because it opens the private messages.');
    } else if (b.op === 'reinvite' && role === 'maintainer') {
      // The current owner keeps their seat until the new link is used.
      room.keys.invite = b.cancel === true ? undefined : room.id + random(20);
      room.personal = room.keys.invite;
      if (!room.keys.invite) delete room.keys.invite;
      else record(room, 'reinvite', signed(attachment));
    } else if (b.op === 'phone' && role === 'owner') {
      room.keys.phone = room.id + random(20);
      room.phoneUntil = Date.now() + 600000;
    } else if (b.op === 'observers' && ['owner', 'maintainer'].includes(role) && room.observers) {
      // The owner agreed to a certain kind of audience. Only they may widen it.
      if (typeof b.chat === 'boolean') {
        if (b.chat && role !== 'owner') return this.reject(ws, 'Only the owner can let observers write.');
        room.observers.chat = b.chat;
      } else this.dismissObservers(room);
    } else if (b.op === 'chat' && clean(b.text, textLimit)) {
      const channel = b.channel ?? 'all';
      if (channel === 'direct' && attachment.delegation) return this.reject(ws, peopleOnly);
      if (!['all', 'direct', 'notes'].includes(channel) || (channel === 'notes' && role !== 'maintainer'))
        return this.reject(ws);
      record(room, 'chat', {
        role,
        channel,
        ...(role === 'owner' ? { by: room.ownerName } : signed(attachment)),
        text: clean(b.text, textLimit),
      });
    } else if (b.op === 'archive' && role === 'maintainer') {
      const file = room.files?.find((f) => f.id === b.id && f.name === 'boot.img');
      if (
        !file ||
        file.archive ||
        room.device?.proposal ||
        room.request ||
        room.pending ||
        room.progress?.support === false
      )
        return this.reject(ws);
      room.request = {
        id: crypto.randomUUID(),
        check: 'archive',
        fileId: file.id,
        requestedBy: role,
        ...signed(attachment),
        title: 'Keep boot.img in the private archive?',
        reason:
          (attachment.agentOf ? 'A maintainer’s agent' : 'The maintainer') +
          ' wants to keep the image shared at ' +
          new Date(file.at).toISOString() +
          ' after this session. Members of the private GitHub repository could download it. You can decline and continue support.',
      };
      record(room, 'request', { ...room.request });
    } else if (b.op === 'ask' && ['maintainer', 'agent'].includes(role)) {
      if (
        room.device?.proposal ||
        room.request ||
        room.pending ||
        room.progress?.support === false ||
        !clean(b.reason, 1000)
      )
        return this.reject(
          ws,
          !clean(b.reason, 1000)
            ? 'Explain what you need and why.'
            : room.progress?.support === false
              ? 'The owner is sharing progress only.'
              : 'Another request is waiting for the owner.',
        );
      if (typeof b.check !== 'string' || (b.channel !== undefined && b.channel !== 'all')) return this.reject(ws);
      const file = Object.hasOwn(types, b.check);
      if (file && !this.env.FILES) return this.reject(ws);
      const device = b.check === 'device';
      if (device && (room.device || room.progress)) return this.reject(ws);
      // Only a maintainer may invite spectators, and only the owner can let them in.
      const observers = b.check === 'observers' && role === 'maintainer';
      if (observers && room.observers) return this.reject(ws, 'Observers are already allowed.');
      if ((!file && !device && !observers && b.check !== 'physical') || (file && (room.files?.length ?? 0) >= limit))
        return this.reject(ws);
      if (role === 'agent') room.agent.thinking = false;
      room.request = {
        id: crypto.randomUUID(),
        check: b.check,
        requestedBy: role,
        ...signed(attachment),
        chat: observers ? b.chat === true : undefined,
        title: file
          ? types[b.check].title
          : device
            ? 'Enable device controls'
            : observers
              ? 'Allow observers'
              : 'Physical step',
        reason: clean(b.reason, 1000),
      };
      record(room, 'request', { ...room.request });
    } else if (b.op === 'resolve' && room.request && b.id === room.request.id) {
      const p = room.request;
      const decline = b.action === 'decline' && role === 'owner';
      const cancel = b.action === 'cancel' && role === 'maintainer';
      const answer = b.action === 'answer' && role === 'owner' && p.check === 'physical';
      const archive =
        b.action === 'archive' &&
        role === 'owner' &&
        p.check === 'archive' &&
        room.files?.find((f) => f.id === p.fileId);
      const allow = b.action === 'allow' && role === 'owner' && p.check === 'observers';
      if (!decline && !cancel && !answer && !archive && !allow)
        return this.reject(ws, 'That request was already answered.');
      if (allow) {
        room.keys.observer = room.id + random(20);
        room.observers = { chat: p.chat === true };
      }
      if (archive) archive.archive = true;
      record(room, 'result', {
        requestId: p.id,
        title: p.title,
        status: cancel
          ? 'Canceled'
          : decline
            ? 'Declined'
            : archive
              ? 'Private archiving approved'
              : allow
                ? 'Observers allowed'
                : 'Owner reply',
        reason: decline ? clean(b.text, 500) || undefined : undefined,
        output: answer ? clean(b.text, textLimit) || 'Done' : '',
      });
      delete room.request;
    } else if (
      b.op === 'request' &&
      ['maintainer', 'agent'].includes(role) &&
      typeof b.check === 'string' &&
      Object.hasOwn(checks, b.check)
    ) {
      if (room.request || room.pending || !room.progress?.support || !room.connection) return this.reject(ws);
      if (b.check === 'startup' && (!room.progress.adb || room.progress.busy)) return this.reject(ws);
      if (role === 'agent') room.agent.thinking = false;
      room.pending = {
        id: crypto.randomUUID(),
        requestedBy: role,
        ...signed(attachment),
        check: b.check,
        title: checks[b.check],
        reason: clean(b.reason, 300),
        running: false,
      };
      const { id, title, requestedBy } = room.pending;
      record(room, 'request', { title, id, check: b.check, requestedBy, ...signed(attachment) });
    } else return this.reject(ws);
    await this.commit(room);
    if (role === 'agent' || attachment.delegation) this.ack(ws, true);
  }

  ack(ws, ok, reason) {
    const state = ws.deserializeAttachment();
    if ((state?.role !== 'agent' && !state?.delegation) || !state?.ack) return false;
    tell(ws, { ack: state.ack, ok, reason });
    delete state.ack;
    ws.serializeAttachment(state);
    return true;
  }

  kiln(room, b, connection) {
    if (!room.local || b.op === 'share' || b.op === 'stop')
      return kilnMessage(room, b, connection, room.id + random(20), record);
    // The local demo's simulated checks, from here on.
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
      if (!progress.support && room.request) {
        record(room, 'result', { title: room.request.title, requestId: room.request.id, status: 'Canceled' });
        delete room.request;
      }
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
    record(room, 'result', { title: p.title, status, output, requestId: p.id });
    delete room.pending;
    return true;
  }

  detach(room) {
    delete room.pairUntil;
    if (!room.agent) return;
    if (room.agent.stage === 'connected') record(room, 'agentLeft');
    if (room.request?.requestedBy === 'agent') {
      record(room, 'result', { requestId: room.request.id, status: 'Canceled', title: room.request.title });
      delete room.request;
    }
    if (room.pending?.requestedBy === 'agent') cancel(room);
    if (room.device?.proposal?.requestedBy === 'agent' && room.device.proposal.status === 'pending')
      delete room.device.proposal;
    delete room.agent;
    // Say it is final, so the thread's bridge drops its key instead of reconnecting.
    for (const ws of this.ctx.getWebSockets('agent'))
      if (ws.readyState === 1) {
        tell(ws, { ended: true, reason: 'Someone in the room disconnected Gather AI.' });
        shut(ws, 4000, 'Disconnected');
      }
  }
  reject(ws, reason = 'That is no longer available. Check the session and try again.') {
    if (this.ack(ws, false, reason)) return;
    tell(ws, { error: reason });
  }
  // Older messages, newest page first. Each role only ever pages its own audience.
  history(ws, room, b) {
    const { role, admitted, connection } = ws.deserializeAttachment();
    if (role === 'kiln' || !room.joined || !admitted) return this.reject(ws);
    if (role === 'agent' && (room.agent?.connection !== connection || room.agent.stage !== 'connected'))
      return this.reject(ws);
    const before = Number.isSafeInteger(b.before) && b.before > 0 ? b.before : Number.MAX_SAFE_INTEGER;
    const ack = typeof b.ack === 'string' && /^[0-9a-f-]{36}$/.test(b.ack) ? b.ack : undefined;
    tell(ws, { history: page(this.ctx.storage.sql, audience(ws.deserializeAttachment()), before), ack, ok: ack ? true : undefined });
  }
  async observe(ws, room, b) {
    const state = ws.deserializeAttachment();
    if (!room.observers) return shut(ws, 4000, 'Observers are off');
    if (b.op === 'join' && !state.admitted) {
      state.name = clean(b.name, 40) || 'Observer';
      state.admitted = true;
      ws.serializeAttachment(state);
      const seen = (room.observers.seen ??= {});
      // A flaky connection should not fill the room with arrivals.
      if (!(seen[state.name] > Date.now() - 600000)) record(room, 'observerJoined', { by: state.name });
      seen[state.name] = Date.now();
      const names = Object.keys(seen);
      if (names.length > 60) Reflect.deleteProperty(seen, names[0]);
      await this.commit(room, true);
      this.presence(room);
      if (room.device?.live && this.terminal?.live()) tell(ws, { terminal: this.terminal.snapshot() });
      return;
    }
    if (!state.admitted || b.op !== 'chat' || (b.channel ?? 'all') !== 'all') return this.reject(ws);
    if (!room.observers.chat) return this.reject(ws, 'Observers can watch, but not write, in this session.');
    const text = clean(b.text, 1000);
    if (!text) return this.reject(ws);
    record(room, 'chat', { role: 'observer', channel: 'all', by: state.name, text });
    await this.commit(room);
  }
  dismissObservers(room) {
    delete room.observers;
    delete room.keys.observer;
    record(room, 'observersLeft');
    for (const ws of this.ctx.getWebSockets('observer'))
      if (ws.readyState === 1) {
        tell(ws, { ended: true, reason: 'The session is no longer open to observers.' });
        shut(ws, 4000, 'Observers are off');
      }
  }
  // Links nobody used, a guest AI and observers don't stay as long as the session does: after a quiet week they're over.
  // The owner's and the maintainers' own seats stay.
  dismissGuests(room) {
    if (room.quiet || guestsEnd(room) > Date.now()) return false;
    room.quiet = true;
    delete room.keys.invite;
    if (room.observers) this.dismissObservers(room);
    this.detach(room);
    if (!room.joined) {
      room.keys.owner = room.id + random(20);
      for (const ws of this.ctx.getWebSockets('owner')) if (ws.readyState === 1) shut(ws, 4000, 'Invitation ended');
    } else if (!room.connection) {
      delete room.kiln;
      offerKiln(room, room.id + random(20));
    }
    return true;
  }
  // An additional or replacement owner. A phone shares the seat. A replacement
  // link takes it, so a lost browser can never keep approving steps.
  async rejoin(ws, room, b) {
    const state = ws.deserializeAttachment();
    const current = room.keys[state.via] === state.link && (state.via !== 'phone' || room.phoneUntil > Date.now());
    if (!room.joined || !state.link || !current) return shut(ws, 4000, 'Invitation already used');
    Reflect.deleteProperty(room.keys, state.via);
    if (state.via === 'invite') {
      const holder = room.device?.connection;
      for (const peer of this.ctx.getWebSockets('owner')) {
        if (peer === ws || peer.readyState !== 1) continue;
        tell(peer, { ended: true, reason: 'This session moved to another browser.' });
        shut(peer, 4000, 'Replaced');
      }
      if (holder) {
        this.terminal?.stop(holder);
        unplug(room, record);
      }
      // The old browser's Kiln tab goes with it.
      for (const peer of this.ctx.getWebSockets('kiln')) shut(peer, 4000, 'Replaced');
      cancel(room);
      closeKiln(room, room.id + random(20));
      delete room.kiln;
      delete room.keys.phone;
      room.keys.owner = room.id + random(20);
      room.ownerName = clean(b.name, 40) || room.ownerName;
      record(room, 'rejoined');
    } else record(room, 'phoneJoined');
    ws.serializeAttachment({ ...state, via: undefined, link: undefined, admitted: true, phone: state.via === 'phone' });
    await this.commit(room);
    this.presence(room);
  }
  people(room, except) {
    const rows = new Map();
    const add = (role, name, extra) => rows.set(role + ':' + name, { role, name, online: true, ...extra });
    for (const ws of this.ctx.getWebSockets()) {
      if (ws === except || ws.readyState !== 1) continue;
      const { role, name, by, agentOf, admitted, until } = ws.deserializeAttachment();
      if (role === 'maintainer' && until > Date.now()) add(role, by, { agentOf });
      if (role === 'observer' && admitted) add(role, name);
      if (role === 'owner' && admitted) add(role, room.ownerName || '');
    }
    if (!rows.has('owner:' + (room.ownerName || ''))) add('owner', room.ownerName || '', { online: false });
    return [...rows.values()];
  }
  // Who is here is live state, never history. Kiln and unpaired agents do not see it.
  presence(room, except, gone) {
    const packet = JSON.stringify({ presence: this.people(room, gone) });
    for (const ws of this.ctx.getWebSockets()) {
      const { role, admitted } = ws.deserializeAttachment();
      if (ws === except || ws === gone || ws.readyState !== 1 || !admitted) continue;
      if (role === 'maintainer' || role === 'owner' || role === 'observer') tell(ws, packet);
    }
  }
  send(ws, room, role) {
    if (ws.readyState !== 1) return;
    if (role === 'maintainer' && ws.deserializeAttachment().until <= Date.now()) {
      shut(ws, 4001, 'Reauthenticate');
      return;
    }
    // Kiln never receives the room transcript, invite or other participants' credentials.
    if (role === 'kiln') {
      if (room.local && !room.kiln) tell(ws, { pending: room.pending ?? null });
      return;
    }
    if (role === 'agent') {
      if (room.agent?.connection !== ws.deserializeAttachment().connection) return;
      const { code, stage } = room.agent;
      if (stage !== 'connected') {
        tell(ws, { code, stage });
        return;
      }
      tell(ws, {
        stage,
        title: room.title,
        people: this.people(room),
        request: room.request ? { title: room.request.title, reason: room.request.reason } : null,
        device: deviceView(room),
        benchMode: benchMode(this.env),
        uploads: !!this.env.FILES,
        links: room.links || [],
        frame: room.frame,
        events: this.recent(room, 'agent'),
        progress: room.progress,
        files: (room.files || []).map(({ id, name, size, role, by, agentOf, at, backup }) => ({
          id,
          name,
          size,
          role,
          by,
          agentOf,
          at,
          target: backup?.target,
        })),
      });
      return;
    }
    const state = ws.deserializeAttachment();
    if (role === 'observer') {
      const base = { role, frame: room.frame, title: room.title, login: room.login, joined: state.admitted };
      if (!room.observers) return shut(ws, 4000, 'Observers are off');
      if (!state.admitted) return tell(ws, { ...base, chat: room.observers.chat });
      tell(ws, {
        ...base,
        typed: typedName(room),
        you: state.name,
        ownerName: room.ownerName,
        observers: { chat: room.observers.chat },
        agent: room.agent?.stage === 'connected' ? { stage: 'connected', thinking: room.agent.thinking } : null,
        people: this.people(room),
        created: room.created,
        expires: room.expires,
        events: this.recent(room, audience(state)),
        request: room.request ?? null,
        device: deviceView(room),
        links: room.links || [],
        files: [],
        progress: room.progress,
        pending: !!(room.pending || room.request || room.device?.proposal),
      });
      return;
    }
    // A second owner link shows its purpose before it can see the room.
    if (state.via && !state.admitted) {
      tell(ws, { role, via: state.via, joined: false, frame: room.frame, login: room.login });
      return;
    }
    const data = {
      agent:
        room.agent && (role === 'maintainer' || room.agent.stage !== 'review')
          ? {
              code: room.agent.code,
              stage: room.agent.stage,
              thinking: room.agent.thinking,
              offline: room.agent.offline,
            }
          : null,
      role,
      frame: room.frame,
      title: room.title,
      typed: typedName(room),
      login: room.login,
      agentOf: room.agentOf,
      you: role === 'owner' ? room.ownerName : state.by,
      ownerName: room.ownerName,
      people: this.people(room),
      observers: room.observers ? { chat: room.observers.chat } : null,
      device: deviceView(room, ws.deserializeAttachment().connection),
      uploads: !!this.env.FILES,
      benchMode: benchMode(this.env),
      build: this.env.BUILD?.id,
      local: room.local,
      joined: room.joined,
      created: room.created,
      expires: room.expires,
      events: this.recent(room, audience(state)),
      request: room.request ?? null,
      links: room.links || [],
      files: (room.files || []).map(({ object, lock, release, backup, renewed, ...publicFile }) => ({
        ...publicFile,
        target: backup?.target,
        publishing: !!lock,
        ...(role === 'maintainer' && release ? { release } : {}),
      })),
      diagnostic: room.pending ?? null,
      progress: room.progress,
      pending: !!(room.pending || room.request || room.device?.proposal),
    };
    if (role === 'maintainer') {
      if (room.pairUntil > Date.now()) data.pairId = room.id;
      data.reauthorize = ws.deserializeAttachment().until;
      // After a quiet week only a person gets a new one.
      if (!room.joined && !(room.quiet && state.delegation)) data.invite = room.keys.owner;
      // This link makes whoever opens it the owner, private messages included. An agent never gets one.
      else if (room.keys.invite && !state.delegation) data.reinvite = room.keys.invite;
      if (room.keys.observer) data.observe = room.keys.observer;
    }
    if (role === 'owner' && room.joined) {
      if (!ws.deserializeAttachment().admitted) {
        shut(ws, 4000, 'Invitation already used');
        return;
      }
      data.resume = room.keys.owner;
      if (room.keys.phone && room.phoneUntil > Date.now()) data.phone = room.keys.phone;
      if (room.keys.observer) data.observe = room.keys.observer;
    }
    if (role === 'owner' && room.keys.kiln && !room.device) data.kiln = kilnLink(room);
    data.kilnSharing = kilnView(room);
    tell(ws, data);
  }
  // Everyone gets a full window of what they may read, however much came in that they may not.
  recent(room, reader) {
    // Memory is enough for whoever reads everything, and while nothing has left it. After that, something this reader
    // may not see can have pushed out what they may, even when it's gone itself.
    if (reader === 'maintainer' || room.events[0]?.seq === 1) return room.events.filter((e) => visible(reader, e));
    // A running step reports its progress several times a second, and none of that is an event. So each kind of reader's
    // window is read once, and again only when there is a new one.
    if (this.windows?.seq !== room.seq) this.windows = { seq: room.seq };
    return (this.windows[reader] ??= page(this.ctx.storage.sql, reader, room.seq + 1, 40, 26000).events);
  }
  // Deduplicate heartbeats and terminal bursts. Flush the last packet too, so
  // a quiet room gets a full month from its last activity. Never retain a stale
  // room object across the timer (it might have been ended in the meantime).
  async activity(room, saving = false, now = Date.now()) {
    // nosemgrep: rules_lgpl_javascript_eval_rule-eval-nodejs -- subtracts two numbers and evaluates nothing
    const last = room.expires - idleMs;
    if (last !== room.created && now < last + refreshMs) {
      this.lastActivity = now;
      this.flush ??= setTimeout(
        () => {
          this.flush = undefined;
          return this.ctx.blockConcurrencyWhile(async () => {
            const fresh = await this.ctx.storage.get('room');
            if (fresh && this.lastActivity > fresh.expires - idleMs) await this.extend(fresh, this.lastActivity, false);
          });
        },
        last + refreshMs - now,
      );
      return;
    }
    await this.extend(room, now, saving);
  }
  schedule(room) {
    const guests = room.quiet ? Infinity : guestsEnd(room);
    return this.ctx.storage.setAlarm(Math.min(room.expires, guests, ...(room.files ?? []).map(renewAt)));
  }
  async extend(room, now, saving) {
    room.expires = now + idleMs;
    delete room.quiet;
    await this.schedule(room);
    if (!saving) await this.ctx.storage.put('room', room);
    this.listed(room);
  }
  async commit(room, housekeeping = false) {
    // Only people and panels keep a room open, not our own upkeep.
    if (!housekeeping) await this.activity(room, true);
    const fresh = room.events.filter((e) => e.seq > (room.logged ?? 0));
    // A message changes nothing else. Whoever can't read it isn't told that there was one.
    const secret = fresh.length === 1 && fresh[0].type === 'chat' ? fresh[0] : null;
    append(this.ctx.storage.sql, room);
    const summary = {
      ...filed(room),
      joined: room.joined,
      title: room.title,
      links: room.links || [],
      files: room.files?.length || 0,
      artifacts: (room.files || []).map((f) => ({ name: f.name, size: f.size, published: !!f.release?.published })),
      agent: room.agent?.stage === 'connected',
      step: room.progress?.step,
      percent: room.progress?.percent,
      pending: !!(room.pending || room.request || room.device?.proposal),
      transports: room.device?.connected || [],
    };
    const changed = JSON.stringify(summary) !== room.summary;
    room.summary = JSON.stringify(summary);
    await this.ctx.storage.put('room', room);
    if (changed) this.ctx.waitUntil(directory(this.env).summary(room.id, summary));
    for (const ws of this.ctx.getWebSockets()) {
      const { role, connection, delegation } = ws.deserializeAttachment();
      if (role === 'kiln' && room.connection !== connection) continue;
      if (secret && role !== 'kiln' && !visible(audience({ role, delegation }), secret)) continue;
      try {
        this.send(ws, room, role);
      } catch {
        shut(ws, 1011, 'Disconnected');
      }
    }
  }
  webSocketClose(ws) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const { role, connection } = ws.deserializeAttachment();
      ws.close(1000);
      const room = await this.ctx.storage.get('room');
      if (!room || room.expires <= Date.now()) return;
      if (role !== 'kiln' && role !== 'agent') this.presence(room, ws, ws);
      if (!['owner', 'kiln', 'agent'].includes(role)) return;
      if (role === 'owner') {
        if (room?.device?.connection === connection) {
          this.terminal?.stop(connection);
          unplug(room, record);
          await this.commit(room);
        }
        return;
      }
      if (role === 'agent') {
        if (room?.agent?.connection === connection) {
          // Before consent a drop ends the attempt. Afterwards the thread may return.
          if (room.agent.stage === 'connected') Object.assign(room.agent, { offline: Date.now(), thinking: false });
          else this.detach(room);
          await this.commit(room, true);
        }
        return;
      }
      if (!room || room.connection !== connection) return;
      cancel(room);
      closeKiln(room, room.id + random(20));
      if (room.local && !room.kiln) record(room, 'paused');
      await this.commit(room);
    });
  }
  webSocketError(ws) {
    return this.webSocketClose(ws);
  }
  async erase() {
    clearTimeout(this.flush);
    this.flush = undefined;
    this.terminal = this.currentAgent = this.windows = undefined;
    const room = await this.ctx.storage.get('room');
    // The history goes first, whatever happens to the files.
    await this.ctx.storage.deleteAll();
    await this.ctx.storage.deleteAlarm();
    if (room) this.ctx.waitUntil(directory(this.env).remove(room.id));
    for (const ws of this.ctx.getWebSockets()) {
      if (ws.readyState === 1) {
        tell(ws, { ended: true });
        shut(ws, 4000, 'Session ended');
      }
    }
    const keys = [
      ...(room?.files ?? []).map((f) => f.object),
      ...Object.values(room?.uploads ?? {}).flatMap((u) => u.parts),
    ];
    if (!keys.length) return;
    try {
      await this.env.FILES.delete(keys);
    } catch (error) {
      // Nobody can reach them anymore, and the bucket deletes them within a day or two.
      console.warn('File cleanup failed', error?.name);
    }
  }
  async alarm() {
    const due = await this.ctx.blockConcurrencyWhile(async () => {
      const room = await this.ctx.storage.get('room');
      if (!room || room.expires <= Date.now()) {
        await this.erase();
        return;
      }
      if (this.dismissGuests(room)) await this.commit(room, true);
      const [file] = (room.files ?? []).filter((f) => renewAt(f) <= Date.now()).sort((a, b) => renewAt(a) - renewAt(b));
      if (file) {
        // Covers a process that stops during the copy. A copy that fails counts from its end.
        file.tried = Date.now();
        await this.ctx.storage.put('room', room);
      }
      await this.schedule(room);
      return file && { file, id: room.id };
    });
    if (!due) return;
    try {
      await this.renew(due);
    } catch (error) {
      // Cloudflare's own retries stop after six. Try again in a few minutes and let the others go first.
      console.warn('File renewal failed', error?.name);
      await this.ctx.blockConcurrencyWhile(async () => {
        const room = await this.ctx.storage.get('room');
        const failed = room?.files?.find((f) => f.object === due.file.object);
        if (!failed) return;
        failed.tried = Date.now();
        await this.ctx.storage.put('room', room);
        await this.schedule(room);
      });
    }
  }
  async renew({ file, id }) {
    // Never block chat or End session on a large R2 copy. Only swap in the
    // verified object if the original is still part of this live room.
    const object = id + '/' + crypto.randomUUID();
    const bucket = this.env.FILES;
    const source = await bucket.get(file.object);
    if (!source || source.size !== file.size || source.checksums.toJSON().sha256 !== file.sha) {
      // One lost file must not stop the others from being kept alive.
      await this.ctx.blockConcurrencyWhile(async () => {
        const room = await this.ctx.storage.get('room');
        if (!room) return;
        room.files = room.files.filter((f) => f.object !== file.object);
        record(room, 'removed', { title: file.name, status: 'File lost from storage. Share or back it up again' });
        await this.commit(room, true);
        await this.ctx.storage.setAlarm(Math.min(room.expires, Date.now() + 1000));
      });
      return;
    }
    await bucket.put(object, source.body, { sha256: source.checksums.sha256 });
    const used = await this.ctx.blockConcurrencyWhile(async () => {
      const room = await this.ctx.storage.get('room');
      if (!room) return false;
      const live = room.files?.find((f) => f.object === file.object);
      if (live) {
        live.object = object;
        live.renewed = Date.now();
        delete live.tried;
        await this.ctx.storage.put('room', room);
      }
      await this.schedule(room);
      return !!live;
    });
    await bucket.delete(used ? file.object : object);
  }
}
