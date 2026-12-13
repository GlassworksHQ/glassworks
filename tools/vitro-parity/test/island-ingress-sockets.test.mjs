// A card's WebSocket to Home Assistant's ingress from an island page (#1923, part 3): ingress is served from an origin
// of its own (IslandIngressServer), and a WebSocket doesn't follow the island origin's redirect there, so the page
// opens it there itself (island/island-ingress.js). Run in Node against a fake WebSocket and location. Touches nothing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const SOURCE = readFileSync(join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island', 'island-ingress.js'), 'utf8');

const ISLAND = 'http://127.0.0.1:20001';
const INGRESS = 'http://127.0.0.1:41234';
const CAP = '/0123456789abcdef0123456789abcdef';

/** A page at the island's address with a fake WebSocket that records what it was asked for. */
function page(ingress = INGRESS) {
  const opened = [];
  function NativeSocket(url, protocols) {
    opened.push({ url, protocols, args: arguments.length });
    this.url = url;
  }
  NativeSocket.CONNECTING = 0;
  NativeSocket.OPEN = 1;
  NativeSocket.CLOSING = 2;
  NativeSocket.CLOSED = 3;
  const win = { WebSocket: NativeSocket, location: new URL(`${ISLAND}${CAP}/__vitro/island/s1`), URL };
  win.window = win;
  vm.runInNewContext(SOURCE + '\nvitroIngressSockets(window, ingress, base);', { window: win, URL, ingress, base: CAP });
  return { win, opened, NativeSocket };
}

test('a socket to ingress on the island origin opens on the ingress origin, its path, query and protocols kept', () => {
  const { win, opened } = page();
  new win.WebSocket(`ws://127.0.0.1:20001/api/hassio_ingress/abc/endpoint/@scrypted/core/engine.io/api/?EIO=4&transport=websocket&sid=x`, ['chat']);
  assert.equal(opened[0].url, 'ws://127.0.0.1:41234/api/hassio_ingress/abc/endpoint/@scrypted/core/engine.io/api/?EIO=4&transport=websocket&sid=x');
  assert.deepEqual(opened[0].protocols, ['chat']);
  // Relative, and under the capability (a card that builds its address from the page's): the same.
  new win.WebSocket('/api/hassio_ingress/abc/ws');
  assert.equal(opened[1].url, 'ws://127.0.0.1:41234/api/hassio_ingress/abc/ws');
  assert.equal(opened[1].args, 1, 'no protocols argument when the card gave none');
  new win.WebSocket(`ws://127.0.0.1:20001${CAP}/api/hassio_ingress/abc/ws`);
  assert.equal(opened[2].url, 'ws://127.0.0.1:41234/api/hassio_ingress/abc/ws');
});

test('every other socket opens where the card said: the bridge, HA\'s API, another host, an ingress path written otherwise', () => {
  const { win, opened } = page();
  const asIs = [
    `ws://127.0.0.1:20001${CAP}/__vitro/ws/s1`,
    'ws://127.0.0.1:20001/api/websocket',
    'ws://cams.example:1984/api/ws',
    'ws://127.0.0.1:1/api/hassio_ingress/abc/ws',
    'ws://127.0.0.1:20001/api/%68assio_ingress/abc/ws',
    'ws://127.0.0.1:20001/api/hassio_ingressx/abc',
    'not a url at all ::',
  ];
  for (const url of asIs) new win.WebSocket(url);
  assert.deepEqual(opened.map((o) => o.url), asIs);
});

test('it is still the WebSocket a card checks against', () => {
  const { win, NativeSocket } = page();
  const ws = new win.WebSocket('ws://127.0.0.1:20001/api/hassio_ingress/abc/ws');
  assert.ok(ws instanceof win.WebSocket);
  assert.ok(ws instanceof NativeSocket);
  assert.equal(win.WebSocket.OPEN, 1);
  assert.equal(win.WebSocket.CLOSED, 3);
});

test('without an ingress origin the page keeps its own WebSocket', () => {
  const { win, NativeSocket } = page(null);
  assert.equal(win.WebSocket, NativeSocket);
});
