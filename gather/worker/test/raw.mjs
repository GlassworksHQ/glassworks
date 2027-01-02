// Rude clients. A real server on a real port, and a WebSocket that may ignore a close.
import net from 'node:net';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { Miniflare } from 'miniflare';
import { modules } from './modules.mjs';
const config = JSON.parse(readFileSync('wrangler.json'));
export async function start(patch = {}, extra = {}) {
  const mf = new Miniflare({
    modulesRoot: '../../',
    modules: modules(config.main, patch),
    r2Buckets: ['FILES'],
    compatibilityDate: config.compatibility_date,
    bindings: { LOCAL_DEMO: '1' },
    ...extra,
    durableObjects: Object.fromEntries(
      config.durable_objects.bindings.map((b) => [b.name, { className: b.class_name, useSQLite: true }]),
    ),
  });
  const url = new URL(await mf.ready);
  const origin = 'http://127.0.0.1:' + url.port;
  return { mf, origin, port: Number(url.port) };
}
/**
 * A log without what workerd itself says when a connection of the test closes early: that one error, and its own stack below it.
 * Anything else stays, also other errors of workerd's, because those can have something of a request in them.
 */
export const ownLog = (log) =>
  log.replace(/^workerd\/server\/server\.c\+\+:\d+: error: [^\n]* = kj\/async-io-unix\.c\+\+:\d+: disconnected: ::\w+\([\w .,()]*\): (?:Broken pipe|Connection reset by peer)\n(?:stack:(?: \S*workerd@[a-f0-9]+)+ *(?:\n|$))?/gm, '');
// A WebSocket client on a plain socket, so the test decides whether to answer a close.
export function raw(port, key, { path = '/events', origin = 'http://127.0.0.1:' + port, autoClose = true } = {}) {
  return new Promise((resolve, reject) => {
    const s = net.connect(port, '127.0.0.1');
    const inbox = [];
    let buf = Buffer.alloc(0),
      up = false,
      closed = null,
      gone = false;
    s.on('error', () => (gone = true));
    s.on('close', () => (gone = true));
    s.on('connect', () =>
      s.write(
        'GET ' +
          path +
          ' HTTP/1.1\r\nHost: 127.0.0.1:' +
          port +
          '\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n' +
          (origin ? 'Origin: ' + origin + '\r\n' : '') +
          'Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: ' +
          randomBytes(16).toString('base64') +
          '\r\nSec-WebSocket-Protocol: gather, ' +
          key +
          '\r\n\r\n',
      ),
    );
    const frame = (op, data) => {
      const body = Buffer.from(data),
        mask = randomBytes(4);
      const head =
        body.length < 126
          ? Buffer.from([0x80 | op, 0x80 | body.length])
          : body.length < 65536
            ? Buffer.from([0x80 | op, 0x80 | 126, body.length >> 8, body.length & 255])
            : (() => {
                const h = Buffer.alloc(10);
                h[0] = 0x80 | op;
                h[1] = 0xff;
                h.writeBigUInt64BE(BigInt(body.length), 2);
                return h;
              })();
      for (let i = 0; i < body.length; i++) body[i] ^= mask[i % 4];
      s.write(Buffer.concat([head, mask, body]));
    };
    const api = {
      inbox,
      send: (b) => frame(1, JSON.stringify(b)),
      get closed() {
        return closed;
      },
      get gone() {
        return gone;
      },
      kill: () => s.destroy(),
      bye: () => frame(8, Buffer.from([3, 232])),
      last: () => inbox.at(-1),
      async until(test, ms = 3000) {
        const end = Date.now() + ms;
        for (;;) {
          const i = inbox.findIndex(test);
          if (i >= 0) return inbox.splice(0, i + 1).at(-1);
          if (Date.now() > end)
            throw Error('timeout; inbox ' + JSON.stringify(inbox).slice(0, 600) + ' closed ' + closed);
          await new Promise((r) => setTimeout(r, 10));
        }
      },
    };
    s.on('data', (d) => {
      buf = Buffer.concat([buf, d]);
      if (!up) {
        const at = buf.indexOf('\r\n\r\n');
        if (at < 0) return;
        const status = Number(buf.subarray(9, 12));
        buf = buf.subarray(at + 4);
        if (status !== 101) {
          s.destroy();
          return reject(Object.assign(Error('HTTP ' + status), { status }));
        }
        up = true;
        resolve(api);
      }
      for (;;) {
        if (buf.length < 2) return;
        let n = buf[1] & 127,
          at = 2;
        if (n === 126) {
          if (buf.length < 4) return;
          n = buf.readUInt16BE(2);
          at = 4;
        } else if (n === 127) {
          if (buf.length < 10) return;
          n = Number(buf.readBigUInt64BE(2));
          at = 10;
        }
        if (buf.length < at + n) return;
        const op = buf[0] & 15,
          body = buf.subarray(at, at + n);
        buf = buf.subarray(at + n);
        if (op === 1) inbox.push(JSON.parse(body.toString()));
        if (op === 8) {
          closed = body.length >= 2 ? body.readUInt16BE(0) : 1005;
          if (autoClose) frame(8, body.subarray(0, 2));
        }
      }
    });
  });
}
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
export async function room({ origin, port }, ownerOptions = {}) {
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- a test client for the local Worker on 127.0.0.1
  const res = await fetch(origin + '/rooms', {
    method: 'POST',
    headers: { Origin: origin, 'Content-Type': 'application/json' },
    body: '{}',
  });
  const { key } = await res.json();
  const m = await raw(port, key);
  const { invite } = await m.until((d) => d.invite);
  const o = await raw(port, invite, ownerOptions);
  await o.until((d) => d.role === 'owner');
  o.send({ op: 'join', name: 'Owner' });
  const { resume } = await o.until((d) => d.resume);
  await m.until((d) => d.joined);
  return { key, m, o, resume };
}
export const device = (action, body = {}) => ({ op: 'device', action, body, ack: crypto.randomUUID() });
