// The device run's control server (lib/control.mjs, device.mjs): the test app on the emulator posts to it through
// `adb reverse` with Android's HttpURLConnection, which keeps a connection for the next request. #2994: a POST on a kept
// connection the server had closed while the app drew (Node's 5 s keep-alive, a 36 s draw) came back empty, and the
// batch crashed. Every answer closes its connection, so the app never holds one the server can drop.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Agent, request } from 'node:http';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { controlServer } from '../lib/control.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));

/** POSTs [body] through [agent]; the answer, whether it went on a kept connection, and the socket it went on. */
async function post(port, agent, body) {
  const req = request({ host: '127.0.0.1', port, method: 'POST', path: '/png', agent, headers: { 'Content-Length': body.length } });
  req.end(body);
  const [res] = await once(req, 'response');
  const chunks = [];
  for await (const c of res) chunks.push(c);
  return { status: res.statusCode, text: Buffer.concat(chunks).toString(), connection: res.headers.connection, reused: req.reusedSocket, socket: req.socket };
}

test('control: each answer closes its connection, so a POST after a long draw goes on a new one (#2994)', async () => {
  const server = controlServer(async (req, res) => {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    res.writeHead(200, { 'Content-Type': 'text/plain' });
    res.end(`got ${Buffer.concat(chunks).length}`);
  });
  // A keep-alive longer than the test: a connection the server kept would still be open for the second POST.
  server.keepAliveTimeout = 60_000;
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  // A client that keeps its connections for the next request, as the test app's does.
  const agent = new Agent({ keepAlive: true, maxSockets: 1 });
  try {
    const first = await post(server.address().port, agent, Buffer.from('{"a":1}'));
    assert.deepEqual([first.status, first.text, first.connection], [200, 'got 7', 'close']);
    // The server ends the connection itself, now: none is left open for it to drop later.
    if (!first.socket.destroyed) await once(first.socket, 'close');
    assert.equal(Object.keys(agent.freeSockets).length, 0, 'no connection kept');
    // The next POST, after a gap: on a new connection, answered.
    await new Promise((ok) => setTimeout(ok, 50));
    const second = await post(server.address().port, agent, Buffer.from('png'));
    assert.deepEqual([second.status, second.text, second.connection, second.reused], [200, 'got 3', 'close', false]);
  } finally {
    agent.destroy();
    server.close();
  }
});

test('control: device.mjs serves its control endpoints through controlServer, not a bare createServer (#2994)', () => {
  const src = readFileSync(join(HERE, '..', 'device.mjs'), 'utf8');
  assert.match(src, /const server = controlServer\(/);
  assert.doesNotMatch(src, /\bcreateServer\(/);
});
