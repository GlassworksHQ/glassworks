// Tests for the capture tool's pure helpers: node --test tools/vitro-parity/test (touches nothing).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runInNewContext } from 'node:vm';
import { parseArgs, pick } from '../lib/args.mjs';
import { assetDestination } from '../lib/assets.mjs';
import { denyPattern, referencedEntities, scrubStates, scrubText, scrubTextAt } from '../lib/scrub.mjs';
import { installCaptureFonts, islandFontFaces } from '../lib/panel-fonts.mjs';

test('parseArgs takes known options with values', () => {
  assert.deepEqual(parseArgs(['capture', '--frames', 's1,tablet', '--root', '/tmp/x']), { cmd: 'capture', frames: 's1,tablet', root: '/tmp/x' });
  // The HA release the fake serves (frontend_pin.py), for the cases that keep an older HA's references.
  assert.deepEqual(parseArgs(['capture', '--ha', '2026.11']), { cmd: 'capture', ha: '2026.11' });
});

test('parseArgs rejects unknown options, missing operands, repeats and strays', () => {
  assert.throws(() => parseArgs(['capture', '--frame', 's1']), /unknown option --frame/);
  assert.throws(() => parseArgs(['capture', '--root']), /needs a value/);
  assert.throws(() => parseArgs(['capture', '--frames', '--cases', 'a']), /needs a value/);
  assert.throws(() => parseArgs(['capture', '--templates', '']), /needs a value/);
  assert.throws(() => parseArgs(['capture', '--cases', 'a', '--cases', 'b']), /twice/);
  assert.throws(() => parseArgs(['capture', 'stray']), /unexpected argument/);
  assert.throws(() => parseArgs(['--root', 'x']), /missing the command/);
});

test('pick keeps all, or only known ids, and rejects unknown ones', () => {
  assert.deepEqual([...pick(undefined, ['s1', 'tablet'], 'frame')], ['s1', 'tablet']);
  assert.deepEqual([...pick('tablet', ['s1', 'tablet'], 'frame')], ['tablet']);
  assert.throws(() => pick('s2', ['s1', 'tablet'], 'frame'), /no frame s2/);
  assert.throws(() => pick(',', ['s1'], 'case'), /empty list/);
  // globs for cases only (Gradle's -PvitroParityCases takes them; its frames are exact ids)
  assert.deepEqual([...pick('s-tile-*, clock', ['s-tile-a', 's-tile-b', 'clock', 'x'], 'case', { glob: true })], ['s-tile-a', 's-tile-b', 'clock']);
  assert.throws(() => pick('s*', ['s1', 'tablet'], 'frame'), /no frame s\*/);
});

test('assetDestination keeps assets inside assets/', () => {
  const dir = '/tmp/corpus/assets';
  assert.equal(assetDestination(dir, '/static/icons/favicon-192x192.png', true), join(dir, 'static/icons/favicon-192x192.png'));
  assert.equal(assetDestination(dir, '/api/image_proxy/image.plant', false), join(dir, 'api/image_proxy/image.plant'));
  for (const bad of ['/static/../../../home/user/.bashrc', '/static/%2e%2e/api/states', '/static/./x.png', 'static/x.png', '//evil/x', '/static\\..\\x', '/static//x.png']) {
    assert.throws(() => assetDestination(dir, bad, true), /asset/, bad);
  }
  assert.throws(() => assetDestination(dir, '/api/states', true), /only show HA's own \/static/);
});

test('scrub drops private attributes and media lists, keeps pictures only when asked', () => {
  const states = { 'media_player.x': { s: 'idle', a: { friendly_name: 'Speaker', source_list: ['My playlist'], ip_address: '10.1.2.3', entity_picture: '/api/x?token=abc' } } };
  assert.deepEqual(scrubStates(states, null)['media_player.x'].a, { friendly_name: 'Speaker' });
  assert.equal(scrubStates(states, null, { keepPictures: true })['media_player.x'].a.entity_picture, '/api/x?token=redacted');
  assert.equal(scrubText('host 10.1.2.3 and 192.0.2.7', null), 'host 192.0.2.1 and 192.0.2.7');
});

test('even demo media choices are scrubbed outside the fake home', () => {
  const a = { source_list: ['Demo Radio', 'Demo Line in'], sound_mode_list: ['Demo Live', 'Demo Stereo'] };
  const states = { 'media_player.lounge': { s: 'paused', a } };
  assert.deepEqual(scrubStates(states, null, { synthetic: true }), states);
  assert.deepEqual(scrubStates(states, null, { keepPictures: true })['media_player.lounge'].a, {});
});

test('scrub drops API keys at every depth', () => {
  const states = { 'sensor.x': { s: '1', a: { api_key: 'k1', nested: { api_key: 'k2', list: [{ api_key: 'k3', keep: 1 }] } } } };
  assert.deepEqual(scrubStates(states, null)['sensor.x'].a, { nested: { list: [{ keep: 1 }] } });
});

test('a wrapped text scrubbed keeps its line starts where its words went (#2589)', () => {
  // HA's "192.168.100.100 X" breaks before "X" (16); scrubbed to "192.0.2.1 X", "X" is at 10.
  assert.deepEqual(scrubTextAt('192.168.100.100 X', [16], null), { text: '192.0.2.1 X', offsets: [10] });
  // Before, between and after replacements; one inside an address goes to where its replacement starts.
  assert.deepEqual(scrubTextAt('a 10.1.2.3 b fe80::1c2b:3cff:fe4d:5e6f c', [0, 2, 11, 13, 39, 41], null),
    { text: 'a 192.0.2.1 b 2001:db8::1 c', offsets: [0, 2, 12, 14, 26, 28] });
  assert.deepEqual(scrubTextAt('ip 10.1.2.3', [5], null).offsets, [3]);
  // A version-like "address" the scrub keeps (999.999.999.999), or a token that is its own replacement, moves nothing.
  assert.deepEqual(scrubTextAt('999.999.999.999 X', [4, 16], null), { text: '999.999.999.999 X', offsets: [4, 16] });
  assert.deepEqual(scrubTextAt('a <token> b', [4, 10], { token: '<token>', origin: 'http://ha.example' }), { text: 'a <token> b', offsets: [4, 10] });
  // The HA origin and token too, and a text with nothing to scrub as it was.
  const creds = { token: 'tok123', origin: 'http://ha.example:8123' };
  assert.deepEqual(scrubTextAt('at http://ha.example:8123/x tok123 end', [28, 35], creds), { text: 'at /x <token> end', offsets: [6, 14] });
  assert.deepEqual(scrubTextAt('alpha beta', [6], creds), { text: 'alpha beta', offsets: [6] });
  // Every occurrence, each moving what comes after it.
  assert.deepEqual(scrubTextAt('tok123 x tok123', [7, 9], creds), { text: '<token> x <token>', offsets: [8, 10] });
  // scrubText is what scrubTextAt writes.
  for (const s of ['host 10.1.2.3 and 192.0.2.7', 'eyJabcdefghijk.abcdefghijkl.abcdefghijkl x?token=a&b', 'aa:bb:cc:dd:ee:ff']) {
    assert.equal(scrubTextAt(s, [], null).text, scrubText(s, null));
  }
});

test('scrub replaces IPv6 literals, but not times, CSS or the documentation prefix', () => {
  assert.equal(scrubText('gw fe80::1c2b:3cff:fe4d:5e6f and 2001:db8::7', null), 'gw 2001:db8::1 and 2001:db8::7');
  assert.equal(scrubText('2a02:1810:4d02:aa00:1111:2222:3333:4444', null), '2001:db8::1');
  for (const keep of ['10:08:00', 'a::before', 'std::map', 'aa:bb']) assert.equal(scrubText(keep, null), keep);
});

test('assetDestination checks the path fetch would request (CWE-180)', async () => {
  const { canonicalPath } = await import('../lib/assets.mjs');
  const dir = '/tmp/corpus/assets';
  for (const bad of ['/static/.\t./api/states', '/static/.\n./api/states', '/static/x\r.png', '/static/\u0000x.png', '/static/a b.png']) {
    assert.throws(() => assetDestination(dir, bad, true), /asset/, JSON.stringify(bad));
  }
  assert.equal(canonicalPath('/static/.\t./api/states'), '/api/states');
  assert.equal(canonicalPath('/api/image_proxy/image.plant?token=x'), '/api/image_proxy/image.plant');
  assert.equal(assetDestination(dir, '/static/icons/favicon-192x192.png', true), join(dir, 'static/icons/favicon-192x192.png'));
});

test('findPrivate flags what a screenshot would show, never the values', async () => {
  const { findPrivate } = await import('../lib/scrub.mjs');
  assert.deepEqual(findPrivate('20.7° 48% v1.2.3 192.0.2.4', null), []);
  assert.deepEqual(findPrivate('Router 10.0.0.1', null), ['an IPv4 address']);
  assert.deepEqual(findPrivate('aa:bb:cc:dd:ee:ff', null), ['a MAC address']);
  assert.deepEqual(findPrivate('Router fd00::1', null), ['an IPv6 address']);
  assert.deepEqual(findPrivate('Docs 2001:db8::1 at 10:08:00', null), []);
  assert.deepEqual(findPrivate('/api/x?token=secretvalue', null), ['a token']);
  const creds = { origin: 'http://ha.example.test:8123', token: 'secret-token' };
  assert.deepEqual(findPrivate('open ha.example.test:8123 now', creds), ["Home Assistant's address or token"]);
  const found = findPrivate('Router 10.0.0.1', null).join(' ');
  assert.ok(!found.includes('10.0.0.1'));
});

test('loadCredentials warns, without the origin, when HA is not https', async () => {
  const { mkdtempSync, writeFileSync } = await import('node:fs');
  const { tmpdir } = await import('node:os');
  const { spawnSync } = await import('node:child_process');
  const dir = mkdtempSync(join(tmpdir(), 'vp-'));
  const run = (origin) => {
    writeFileSync(join(dir, 'ha.json'), JSON.stringify({ origin, token: 't' }));
    return spawnSync(process.execPath, ['-e', "import('./lib/ha.mjs').then((m) => m.loadCredentials())"], {
      cwd: fileURLToPath(new URL('..', import.meta.url)), env: { ...process.env, VITRO_PARITY_HA: join(dir, 'ha.json') }, encoding: 'utf8',
    });
  };
  const plain = run('http://ha.example.test:8123');
  assert.equal(plain.status, 0);
  assert.match(plain.stderr, /not https/);
  assert.ok(!plain.stderr.includes('ha.example.test'));
  assert.equal(run('https://ha.example.test').stderr, '');
});

test('run.sh rejects an empty or missing operand instead of selecting everything', async () => {
  const { spawnSync } = await import('node:child_process');
  const script = fileURLToPath(new URL('../run.sh', import.meta.url));
  for (const args of [['--cases', ''], ['--frames'], ['--frames', '--cases', 'x'], ['--out', '']]) {
    const r = spawnSync('bash', [script, ...args], { encoding: 'utf8' });
    assert.equal(r.status, 2, JSON.stringify(args));
    assert.match(r.stderr, /needs a value/);
  }
});

test('a warm-up view loads the requested element before navigating to the unmodified case', async () => {
  const { warmup, enterCase } = await import('../lib/harness.mjs');
  const card = { type: 'shopping-list', entity: 'todo.chores' };
  assert.equal(warmup('plain'), null);
  const { view, navigation } = warmup('b001', card);
  assert.deepEqual(view.cards[0].cards, [card]);
  assert.equal(navigation.from, '/vitro-harness/' + view.path);
  const visits = [];
  const location = { pathname: navigation.from, search: '?gw_batch=b001' };
  const page = {
    location,
    customElements: new Map(),
    history: { pushState: (_, __, path) => { visits.push(path); location.pathname = path.split('?')[0]; } },
    dispatchEvent: (ev) => visits.push(ev.type),
  };
  const bounds = { width: 300, height: 120 };
  const style = { visibility: 'visible' };
  const element = {
    localName: 'hui-shopping-list-card', isConnected: true, children: [],
    getBoundingClientRect: () => bounds,
  };
  const stack = { children: [element] };
  const panel = { children: [{ children: [], shadowRoot: stack }] };
  page.document = { children: [{ children: [], shadowRoot: { children: [panel] } }] };
  page.getComputedStyle = () => style;
  const pending = (reason) => {
    assert.equal(enterCase({ ...navigation, checkOnly: true }, page), false, reason);
    assert.equal(enterCase(navigation, page), false, reason);
    assert.deepEqual(visits, [], reason);
  };
  pending('mounted before registration');
  page.customElements.set('hui-shopping-list-card', class {});
  stack.children = [];
  pending('registered but unmounted');
  stack.children = [{ ...element, localName: 'hui-error-card' }];
  pending('a different card is visible');
  stack.children = [element];
  element.isConnected = false;
  pending('detached');
  element.isConnected = true;
  bounds.height = 0;
  pending('no height');
  bounds.height = 120;
  bounds.width = 0;
  pending('no width');
  bounds.width = 300;
  style.visibility = 'hidden';
  pending('hidden');
  style.visibility = 'visible';
  assert.equal(enterCase({ ...navigation, checkOnly: true }, page), true);
  assert.deepEqual(visits, [], 'the host can reset its recorder before navigating');
  assert.equal(enterCase(navigation, page), false);
  assert.deepEqual(visits, ['/vitro-harness/b001?gw_batch=b001', 'location-changed']);
  assert.equal(enterCase(navigation, page), true);
  assert.equal(visits.length, 2, 'another probe must not navigate again');
});

test('a warm-up subscription cannot supply the measured view’s replay', async () => {
  const { enterCase, navigateFromWarmup, warmup } = await import('../lib/harness.mjs');
  const { wsRecorder } = await import('../lib/wsdata.mjs');
  const { navigation } = warmup('b001', { type: 'shopping-list' });
  const graphs = wsRecorder();
  const socket = graphs.socket();
  const page = {
    async waitForFunction(fn, options) {
      assert.equal(fn, enterCase);
      const id = options.checkOnly ? 1 : 2;
      socket.sent({ type: 'todo/item/subscribe', entity_id: 'todo.chores', id });
    },
  };
  await navigateFromWarmup(page, navigation, graphs);
  socket.received({ type: 'event', id: 1, event: 'late warm-up' });
  socket.received({ type: 'event', id: 2, event: 'target' });
  assert.deepEqual(graphs.calls.map((call) => call.events), [['target']]);
});

test('the device probe returns no slots or text while waiting on the warm-up view', async () => {
  const { runInNewContext } = await import('node:vm');
  const { warmup } = await import('../lib/harness.mjs');
  const { probeSource } = await import('../lib/devicepage.mjs');
  const { topLevelViewCards } = await import('../lib/slots.mjs');
  const { navigation } = warmup('b001', { type: 'shopping-list' });
  const window = { location: { pathname: navigation.from }, customElements: new Map() };
  const probe = runInNewContext(probeSource(topLevelViewCards), { window });
  const result = await probe({ navigation });
  assert.equal(result.loaded, false);
  assert.equal(result.slots.length, 0);
  assert.equal(result.texts.length, 0);
});

test('a vitro-harness dashboard the tool did not make is never overwritten', async () => {
  const { notOurs, HARNESS_META, MARKER_KEY, MARKER_VALUE } = await import('../lib/harness.mjs');
  const entry = { ...HARNESS_META, id: 'x' };
  assert.equal(notOurs(entry, null, ['clock']), null, 'just created, no config yet');
  assert.equal(notOurs(entry, { [MARKER_KEY]: MARKER_VALUE, views: [{ path: 'anything' }] }, ['clock']), null, 'marked');
  assert.equal(notOurs(entry, { title: 'Vitro harness', views: [{ path: 'clock' }] }, ['clock']), null, 'an earlier version of the tool');
  assert.match(notOurs(entry, { title: 'My stuff', views: [{ path: 'home' }] }, ['clock']), /isn't one this tool saved/);
  assert.match(notOurs(entry, { title: 'Vitro harness', views: [{ path: 'home' }] }, ['clock']), /isn't one this tool saved/);
  assert.match(notOurs({ ...entry, require_admin: false }, null, []), /hidden, admin-only/);
  assert.match(notOurs({ ...entry, show_in_sidebar: true }, null, []), /hidden, admin-only/);
  assert.match(notOurs({ ...entry, mode: 'yaml' }, null, []), /hidden, admin-only/);
  assert.match(notOurs({ ...entry, title: 'Harness' }, null, []), /hidden, admin-only/);
});

test('a fresh subscription replaces the recorded states; later events merge', async () => {
  const { applyEntityEvent } = await import('../lib/states.mjs');
  const states = {};
  applyEntityEvent(states, { a: { 'light.a': { s: 'on', a: { b: 1 } }, 'light.gone': { s: 'off', a: {} } } }, true);
  applyEntityEvent(states, { c: { 'light.a': { '+': { s: 'off', lc: 2, a: { c: 2 } }, '-': { a: ['b'] } } } }, false);
  assert.deepEqual(states['light.a'], { s: 'off', a: { c: 2 }, lc: 2 });
  // The next page load's snapshot no longer has light.gone.
  applyEntityEvent(states, { a: { 'light.a': { s: 'on', a: {} } } }, true);
  assert.deepEqual(Object.keys(states), ['light.a']);
  applyEntityEvent(states, { r: ['light.a'] }, false);
  assert.deepEqual(states, {});
});

test('the HA origin is canonical, so the browser origin check matches it', async () => {
  const { mkdtempSync, writeFileSync } = await import('node:fs');
  const { tmpdir } = await import('node:os');
  const { spawnSync } = await import('node:child_process');
  const dir = mkdtempSync(join(tmpdir(), 'vp-'));
  const load = (origin) => {
    writeFileSync(join(dir, 'ha.json'), JSON.stringify({ origin, token: 't' }));
    return spawnSync(process.execPath, ['-e', "import('./lib/ha.mjs').then((m) => { try { process.stdout.write(m.loadCredentials().origin) } catch (e) { process.stdout.write('ERR ' + e.message) } })"], {
      cwd: fileURLToPath(new URL('..', import.meta.url)), env: { ...process.env, VITRO_PARITY_HA: join(dir, 'ha.json') }, encoding: 'utf8',
    }).stdout;
  };
  assert.equal(load('https://homeassistant.local:443/'), 'https://homeassistant.local');
  assert.equal(load('http://homeassistant.local:8123/lovelace'), 'http://homeassistant.local:8123');
  assert.match(load('ftp://homeassistant.local'), /^ERR .*http or https/);
  assert.match(load('not a url'), /^ERR .*isn't a URL/);
});

test('scrub drops private keys at every depth', async () => {
  const states = { 'sensor.x': { s: '1', a: { friendly_name: 'X', info: { model: 'M', serial_number: 'SN123', nested: [{ mac: 'm', name: 'n' }] } } } };
  assert.deepEqual(scrubStates(states, null)['sensor.x'].a, { friendly_name: 'X', info: { model: 'M', nested: [{ name: 'n' }] } });
});

test('run.sh rejects an explicitly empty --local path', async () => {
  const { spawnSync } = await import('node:child_process');
  const r = spawnSync('bash', [fileURLToPath(new URL('../run.sh', import.meta.url)), '--refresh', '--local', ''], { encoding: 'utf8' });
  assert.equal(r.status, 2);
  assert.match(r.stderr, /--local needs a path/);
});

test('buildDisplay keeps only what Vitro reads, with synthetic device ids', async () => {
  const { buildDisplay } = await import('../lib/display.mjs');
  const realDevice = '53d0477a41d33ff0081a623f2a4e192d';
  const registry = { entities: [
    { ei: 'sensor.fridge', pl: 'localthings', tk: 'instance_temperature', dp: 1, di: realDevice, en: 'Fridge temperature', lb: ['x'], ai: 'kitchen', np: 'device' },
    { ei: 'sensor.other', pl: 'esphome', dp: 2 },
    { ei: 'light.lamp', pl: 'zha', di: realDevice },
  ] };
  const devices = [{ id: realDevice, name: 'AirDot 4c83f8', name_by_user: 'Fridge', serial_number: 'SN1', connections: [['mac', 'aa:bb:cc:dd:ee:ff']] }];
  const icons = (category, n) => ({
    entity_component: { sensor: { _: { default: 'mdi:eye' }, temperature: { default: 'mdi:thermometer' }, humidity: { default: 'mdi:water' } }, light: { _: { default: 'mdi:lightbulb' } } },
    entity: { localthings: { sensor: { instance_temperature: { default: 'mdi:fridge' }, other_key: { default: 'mdi:x' } } } },
  })[category][n];
  const translations = (category, n) => ({
    'component.sensor.entity_component._.state.on': 'On',
    'component.sensor.entity_component._.state_attributes.mode.state.eco': 'Eco',
    'component.sensor.entity_component.humidity.state.x': 'X',
    'component.sensor.entity_component._.name': 'Sensor',
    'component.sensor.entity_component.temperature.name': 'Temperature',
    'component.sensor.entity_component.humidity.name': 'Humidity',
    'component.localthings.entity.sensor.instance_temperature.state.cold': 'Cold',
    'component.localthings.entity.sensor.instance_temperature.state_attributes.mode.state.deep': 'Deep',
    'component.localthings.entity.sensor.instance_temperature.name': 'Instance',
    'component.localthings.entity.sensor.other_key.state.y': 'Y',
  });
  const d = buildDisplay(new Set(['sensor.fridge', 'light.lamp']), registry, devices, icons, translations, { 'sensor.fridge': 'temperature' });
  assert.deepEqual(d.entities, [
    { ei: 'light.lamp', pl: 'zha', di: 'device-1' },
    // `ai`: an alert card names its entity's area.
    { ei: 'sensor.fridge', pl: 'localthings', tk: 'instance_temperature', dp: 1, di: 'device-1', en: 'Fridge temperature', ai: 'kitchen', np: 'device' },
  ]);
  // The name HA shows only: the default one ("AirDot 4c83f8", a MAC fragment) stays out.
  assert.deepEqual(d.devices, [{ id: 'device-1', name: 'Fridge' }]);
  assert.deepEqual(d.requested, { domains: ['light', 'sensor'], platforms: ['localthings'] });
  assert.deepEqual(d.icons.entity_component.sensor, { _: { default: 'mdi:eye' }, temperature: { default: 'mdi:thermometer' } });
  assert.deepEqual(d.icons.entity, { localthings: { sensor: { instance_temperature: { default: 'mdi:fridge' } } } });
  // States' labels and their attributes' (a tile's state_content), and the name of a class the case's entities have
  // (a `device_class` attribute's words), nothing else.
  assert.deepEqual(Object.keys(d.translations.entity_component), [
    'component.sensor.entity_component._.state.on', 'component.sensor.entity_component._.state_attributes.mode.state.eco',
    'component.sensor.entity_component.temperature.name',
  ]);
  assert.deepEqual(Object.keys(d.translations.entity), [
    'component.localthings.entity.sensor.instance_temperature.state.cold',
    'component.localthings.entity.sensor.instance_temperature.state_attributes.mode.state.deep',
  ]);
  const text = JSON.stringify(d);
  assert.ok(!text.includes(realDevice) && !text.includes('SN1') && !text.includes('aa:bb') && !text.includes('4c83f8'));
});

test('buildDisplay keeps the areas the case names, and referencedAreas finds them in nested cards', async () => {
  const { buildDisplay, referencedAreas } = await import('../lib/display.mjs');
  const config = { type: 'vertical-stack', cards: [{ type: 'area', area: 'kitchen' }, { type: 'tile', entity: 'light.x', area: 'not_an_area_card' }] };
  assert.deepEqual(referencedAreas(config), ['kitchen']);
  const areas = [
    { area_id: 'kitchen', name: 'Kitchen', icon: 'mdi:stove', picture: null, floor_id: 'ground', aliases: ['x'], temperature_entity_id: 'sensor.kitchen_t' },
    { area_id: 'office', name: 'Office', icon: null },
  ];
  const floors = [{ floor_id: 'ground', name: 'Ground Floor' }, { floor_id: 'attic', name: 'Attic' }];
  const d = buildDisplay(new Set(), { entities: [] }, [], () => undefined, () => undefined, {}, areas, referencedAreas(config), floors);
  assert.deepEqual(d.areas, [{ area_id: 'kitchen', name: 'Kitchen', icon: 'mdi:stove', temperature_entity_id: 'sensor.kitchen_t', floor_id: 'ground' }]);
  assert.deepEqual(d.floors, [{ floor_id: 'ground', name: 'Ground Floor' }]);
  // No area card, no `areas` or `floors` key: every other reference keeps its shape.
  const empty = buildDisplay(new Set(), { entities: [] }, [], () => undefined, () => undefined, {}, areas, [], floors);
  assert.ok(!('areas' in empty) && !('floors' in empty));
});

test('buildDisplay keeps areas and floors for unnamed and parent devices', async () => {
  const { buildDisplay } = await import('../lib/display.mjs');
  const registry = { entities: [
    { ei: 'sensor.a', pl: 'demo', di: 'dev-unnamed' },
    { ei: 'sensor.b', pl: 'demo', di: 'dev-child' },
  ] };
  const devices = [
    { id: 'dev-unnamed', area_id: 'kitchen' },
    { id: 'dev-child', name: 'Probe', parent_device_id: 'dev-parent' },
    { id: 'dev-parent', name: 'Bridge', area_id: 'office' },
  ];
  const areas = [
    { area_id: 'kitchen', name: 'Kitchen', floor_id: 'ground' },
    { area_id: 'office', name: 'Office', floor_id: 'upstairs' },
  ];
  const floors = [
    { floor_id: 'ground', name: 'Ground Floor' },
    { floor_id: 'upstairs', name: 'Upstairs' },
  ];
  const d = buildDisplay(new Set(['sensor.a', 'sensor.b']), registry, devices, () => undefined, () => undefined, {}, areas, [], floors);
  assert.deepEqual(d.areas.map((a) => a.area_id), ['kitchen', 'office']);
  assert.deepEqual(d.floors, [
    { floor_id: 'ground', name: 'Ground Floor' },
    { floor_id: 'upstairs', name: 'Upstairs' },
  ]);
  assert.ok(d.devices.some((x) => x.area_id === 'kitchen'));
  assert.ok(d.devices.some((x) => x.name === 'Bridge' && x.area_id === 'office'));
});

test('a home summary, however deep, keeps every state and every area, and its entities\' hidden and category fields', async () => {
  const { buildDisplay, capturedAreaIds, readsAllAreas } = await import('../lib/display.mjs');
  const { followsAllEntities } = await import('../lib/states.mjs');
  // Nested as HA's Home dashboard has it: a sections view, a grid, a conditional.
  const home = { type: 'sections', sections: [{ type: 'grid', cards: [{ type: 'heading', heading: 'Summaries' },
    { type: 'conditional', conditions: [], card: { type: 'home-summary', summary: 'climate' } }] }] };
  const plain = { type: 'sections', sections: [{ type: 'grid', cards: [{ type: 'tile', entity: 'light.lamp' }, { type: 'area', area: 'kitchen' }] }] };
  // It counts across the home: every state the page holds, not only the ones the config names (it names none).
  assert.equal(followsAllEntities(home), true);
  assert.equal(followsAllEntities(plain), false);
  // A panel's add-target picker lists every entity: a picker case keeps them all.
  assert.equal(followsAllEntities({ panel: '/history' }, 'add_target'), true);
  assert.equal(followsAllEntities({ panel: '/history' }), false);
  assert.equal(followsAllEntities({ panel: '/todo?entity_id=todo.chores' }), true);
  assert.equal(followsAllEntities({ panel: '/calendar' }), true);
  assert.equal(followsAllEntities({ panel: '/logbook?back=1' }), true);
  // The climate summary reads each area's temperature sensor: every area, named or not.
  assert.equal(readsAllAreas(home), true);
  assert.equal(readsAllAreas(plain), false);
  const areas = [{ area_id: 'kitchen', name: 'Kitchen', temperature_entity_id: 'sensor.kitchen_t' }, { area_id: 'office', name: 'Office' }];
  assert.deepEqual(capturedAreaIds(home, areas), ['kitchen', 'office']);
  assert.deepEqual(capturedAreaIds(plain, areas), ['kitchen']);
  const d = buildDisplay(new Set(), { entities: [] }, [], () => undefined, () => undefined, {}, areas, capturedAreaIds(home, areas));
  assert.deepEqual(d.areas.map((a) => a.area_id), ['kitchen', 'office']);
  // `hb` (hidden) and `ec` (entity category): a home summary leaves those entities out, so the reference keeps them.
  const registry = { entities: [
    { ei: 'light.attic', pl: 'zha', hb: true },
    { ei: 'sensor.battery', pl: 'zha', ec: 1, lb: ['x'] },
    { ei: 'light.lamp', pl: 'zha', hb: null },
  ] };
  const e = buildDisplay(new Set(['light.attic', 'sensor.battery', 'light.lamp']), registry, [], () => undefined, () => undefined).entities;
  assert.deepEqual(e, [
    { ei: 'light.attic', pl: 'zha', hb: true },
    { ei: 'light.lamp', pl: 'zha' },
    { ei: 'sensor.battery', pl: 'zha', ec: 1 },
  ]);
});

test('frontendKeys finds the frontend and panel keys a source asks for, in one pass however long the string', async () => {
  const { frontendKeys } = await import('../lib/localekeys.mjs');
  const src = 'HaText.ui("ui.card.lock.lock"); x("state.default.unknown"); y("panel.light"); z("ui.short"); w("panel.a.b"); '
    + 'v("ui..bad"); u("not.a.key"); t("state_badge.default.on")';
  assert.deepEqual(frontendKeys(src), ['panel.light', 'state.default.unknown', 'state_badge.default.on', 'ui.card.lock.lock']);
  // A long malformed literal (no closing quote, a run of key characters): linear, not catastrophic backtracking.
  const t0 = Date.now();
  frontendKeys('"ui.' + 'a.'.repeat(200000) + '!');
  assert.ok(Date.now() - t0 < 1000, 'linear');
});

test('the to-do, logbook and forecast subscriptions are recorded and waited for, the logbook scrubbed', async () => {
  const { wsRecorder, pendingFirstEvents } = await import('../lib/wsdata.mjs');
  const { scrubGraphCalls } = await import('../lib/scrub.mjs');
  const rec = wsRecorder();
  const sock = rec.socket();
  sock.sent({ id: 1, type: 'todo/item/subscribe', entity_id: 'todo.x' });
  sock.sent({ id: 2, type: 'logbook/event_stream', start_time: 'a', end_time: 'b', entity_ids: ['light.x'] });
  sock.sent({ id: 3, type: 'weather/subscribe_forecast', entity_id: 'weather.x', forecast_type: 'daily' });
  sock.sent({ id: 4, type: 'auth/current_user' }); // not a card's data
  assert.deepEqual(pendingFirstEvents(rec.calls), ['todo/item/subscribe', 'logbook/event_stream', 'weather/subscribe_forecast']);
  sock.received({ id: 1, type: 'event', event: { items: [{ uid: '0f3c9a8e2b6d4e1f8a7c5b3d9e2f1a0b', summary: 'A' }, { uid: 'f00d', summary: 'B' }] } });
  // The logbook's history in parts: a partial one isn't enough.
  sock.received({ id: 2, type: 'event', event: { events: [{ entity_id: 'light.x', when: 1, context_user_id: 'u1', context_id: 'c1', context_domain: 'script', context_event_type: 'call_service' }], partial: true } });
  assert.deepEqual(pendingFirstEvents(rec.calls), ['logbook/event_stream', 'weather/subscribe_forecast']);
  sock.received({ id: 2, type: 'event', event: { events: [] } });
  sock.received({ id: 3, type: 'event', event: { forecast: [] } });
  assert.deepEqual(pendingFirstEvents(rec.calls), []);
  assert.equal(rec.calls.length, 3);
  const scrubbed = scrubGraphCalls(rec.calls);
  assert.deepEqual(scrubbed[0].events[0].items.map((i) => i.uid), ['item-1', 'item-2']);
  // The cause stays (what HA draws its badge from); who and which run don't.
  assert.deepEqual(scrubbed[1].events[0].events[0], { entity_id: 'light.x', when: 1, context_domain: 'script', context_event_type: 'call_service' });
});

test('scrubGraphCalls keeps of a recorded device registry only what the picker reads (#1736)', async () => {
  const { scrubGraphCalls } = await import('../lib/scrub.mjs');
  const device = { id: 'dev-1', name: 'Lamp', area_id: 'kitchen', config_entries: ['e1'], serial_number: 'SN-0000', connections: [['mac', '00:00:5e:00:53:01']], identifiers: [['hue', 'x']] };
  const [c] = scrubGraphCalls([{ request: { type: 'config/device_registry/list' }, result: [device], events: [] }]);
  assert.deepEqual(c.result, [{ id: 'dev-1', name: 'Lamp', area_id: 'kitchen', config_entries: ['e1'] }]);
  // The fake HA's calls aren't scrubbed, but its devices are cut the same.
  const { pickerDeviceKeys } = await import('../lib/scrub.mjs');
  assert.deepEqual(pickerDeviceKeys([{ request: { type: 'config/device_registry/list' }, result: [device] }])[0].result, c.result);
});

test('parseKeys reads HA’s FuseWeightedKey[] literals as data, and refuses anything else (#1736)', async () => {
  const { parseKeys } = await import('../lib/fusekeys.mjs');
  const ts = `export const fooKeys: FuseWeightedKey[] = [
  {
    name: "search_labels.name",
    weight: 10,
  },
  { name: "search_labels.id", weight: 4.5 },
];
export const barKeys: FuseWeightedKey[] = [{ name: "a", weight: 1 }, ...fooKeys];`;
  assert.deepEqual(parseKeys(ts, 'fooKeys'), [{ name: 'search_labels.name', weight: 10 }, { name: 'search_labels.id', weight: 4.5 }]);
  assert.throws(() => parseKeys(ts, 'barKeys'), /more than/);
  assert.throws(() => parseKeys(ts, 'bazKeys'), /not found/);
});

test('findPrivate flags a MAC fragment but not a colour or a model id', async () => {
  const { findPrivate } = await import('../lib/scrub.mjs');
  assert.deepEqual(findPrivate('AirDot 4c83f8', null), ['a MAC fragment']);
  assert.deepEqual(findPrivate('esp-a1b2c3d4e5f6', null), ['a MAC fragment']);
  // `_` sets a fragment off too: it's a word character, so a \w boundary missed it.
  assert.deepEqual(findPrivate('AirDot_a1b2c3d4e5f6', null), ['a MAC fragment']);
  assert.deepEqual(findPrivate('esp_4C83F8.local', null), ['a MAC fragment']);
  const { hasMacFragment } = await import('../lib/scrub.mjs');
  assert.ok(hasMacFragment('{"friendly_name": "airdot_4bb0c0 Temperature"}'));
  assert.ok(!hasMacFragment('{"color": "#a1b2c3", "lc": 1795504930.063075}'));
  for (const ok of ['#34d399', 'TS0501B', '_TZB210_gumjktrw', 'abcdef', '123456', 'Fog 8.3 °C']) assert.deepEqual(findPrivate(ok, null), [], ok);
});

test('capturableImage keeps only images HA served from /local or /static on its own origin', async () => {
  const { capturableImage } = await import('../lib/assets.mjs');
  const o = 'http://homeassistant.local:8123';
  assert.equal(capturableImage(`${o}/static/icons/favicon-192x192.png`, o, 200, 'image/png'), '/static/icons/favicon-192x192.png');
  assert.equal(capturableImage(`${o}/local/plants/fig.jpg?v=3`, o, 200, 'image/jpeg'), '/local/plants/fig.jpg');
  assert.equal(capturableImage(`${o}/static/x.svg`, o, 200, ' Image/SVG+XML; charset=utf-8'), '/static/x.svg');
  // Another origin, a failed or non-image response, /api and anything outside /local and /static: never saved.
  assert.equal(capturableImage('https://cdn.example.test/static/x.png', o, 200, 'image/png'), null);
  assert.equal(capturableImage(`${o}/static/x.png`, o, 404, 'image/png'), null);
  assert.equal(capturableImage(`${o}/static/x.png`, o, 304, 'image/png'), null);
  assert.equal(capturableImage(`${o}/static/app.js`, o, 200, 'application/javascript'), null);
  assert.equal(capturableImage(`${o}/static/x.png`, o, 200, undefined), null);
  assert.equal(capturableImage(`${o}/api/image_proxy/image.plant`, o, 200, 'image/jpeg'), null);
  assert.equal(capturableImage(`${o}/api/camera_proxy/camera.x`, o, 200, 'image/jpeg'), null);
  assert.equal(capturableImage(`${o}//static/x.png`, o, 200, 'image/png'), null);
  assert.equal(capturableImage(`${o}/hacsfiles/x.png`, o, 200, 'image/png'), null);
  assert.equal(capturableImage('not a url', o, 200, 'image/png'), null);
});

test('aliasPaths files a redirected image under the path the page asked for too', async () => {
  const { aliasPaths } = await import('../lib/assets.mjs');
  const o = 'http://homeassistant.local:8123';
  assert.deepEqual(aliasPaths([`${o}/local/actual.png`, `${o}/local/alias.png`], o, 200, 'image/png'), ['/local/actual.png', '/local/alias.png']);
  // Every alias passes the same checks: another origin or /api in the chain isn't an asset path.
  assert.deepEqual(aliasPaths([`${o}/static/x.png`, 'https://cdn.example.test/static/x.png', `${o}/api/image_proxy/x`], o, 200, 'image/png'), ['/static/x.png']);
  assert.deepEqual(aliasPaths([`${o}/static/x.png`, `${o}/static/y.png`], o, 200, 'text/html'), []);
});

test('staleAssets lists the files nothing kept', async () => {
  const { staleAssets } = await import('../lib/assets.mjs');
  assert.deepEqual(staleAssets(['/static/a.png', '/static/b.png', '/local/c.jpg'], new Set(['/static/a.png'])), ['/local/c.jpg', '/static/b.png']);
  assert.deepEqual(staleAssets(['/static/a.png'], ['/static/a.png']), []);
});

test('imageOutcomes keeps the latest outcome per path', async () => {
  const { imageOutcomes } = await import('../lib/images.mjs');
  const t = imageOutcomes();
  // A failure a retry recovers from isn't HA-missing.
  t.failure(['/local/a.png']);
  t.success(['/local/a.png'], 'body-1');
  assert.equal(t.failed.has('/local/a.png'), false);
  assert.equal(t.loaded.get('/local/a.png'), 'body-1');
  // A later response with new bytes replaces the body.
  t.success(['/local/a.png', '/local/alias.png'], 'body-2');
  assert.equal(t.loaded.get('/local/a.png'), 'body-2');
  assert.equal(t.loaded.get('/local/alias.png'), 'body-2');
  // A later failure drops the body.
  t.failure(['/local/a.png']);
  assert.equal(t.loaded.has('/local/a.png'), false);
  assert.equal(t.failed.has('/local/a.png'), true);
});

test('noteSaved reports one path saved with two different images in a run', async () => {
  const { noteSaved } = await import('../lib/images.mjs');
  const seen = new Map();
  assert.equal(noteSaved(seen, '/static/x.png', 'aaa'), null);
  assert.equal(noteSaved(seen, '/static/x.png', 'aaa'), null);
  assert.match(noteSaved(seen, '/static/x.png', 'bbb'), /changed during the run/);
  assert.equal(noteSaved(seen, '/static/y.png', 'bbb'), null);
});

test('wsRecorder keeps the graph calls of the current case with their answers, per socket', async () => {
  const { wsRecorder, snapshotCalls } = await import('../lib/wsdata.mjs');
  const r = wsRecorder();
  const a = r.socket();
  a.sent({ id: 3, type: 'history/stream', entity_ids: ['sensor.a'], start_time: 'T' });
  a.sent({ id: 4, type: 'subscribe_entities' });
  a.sent({ id: 5, type: 'recorder/statistics_during_period', statistic_ids: ['sensor.a'] });
  a.received({ id: 3, type: 'result', success: true, result: null });
  a.received({ id: 3, type: 'event', event: { states: { 'sensor.a': [{ s: '1', lu: 1 }] } } });
  a.received({ id: 4, type: 'event', event: { a: {} } });
  a.received({ id: 5, type: 'result', success: false, error: { code: 'x' } });
  // Another socket reusing id 3 for something else never answers the first socket's request.
  const b = r.socket();
  b.received({ id: 3, type: 'result', success: true, result: { other: true } });
  assert.deepEqual(r.calls, [
    { request: { type: 'history/stream', entity_ids: ['sensor.a'], start_time: 'T' }, result: null, events: [{ states: { 'sensor.a': [{ s: '1', lu: 1 }] } }] },
    { request: { type: 'recorder/statistics_during_period', statistic_ids: ['sensor.a'] }, error: { code: 'x' }, events: [] },
  ]);
  const snap = snapshotCalls(r.calls);
  // A new case drops the old ids: a late event for an earlier card isn't this case's data.
  r.reset();
  a.received({ id: 3, type: 'event', event: { states: {} } });
  assert.deepEqual(r.calls, []);
  assert.equal(snap[0].events.length, 1);
});

test('scrubGraphCalls drops private attributes from recorded history, nothing else', async () => {
  const { scrubGraphCalls } = await import('../lib/scrub.mjs');
  const calls = [
    { request: { type: 'history/stream' }, events: [{ states: { 'climate.x': [{ s: 'heat', lu: 1, a: { temperature: 21, mac_address: 'aa', serial_number: 'b' } }] } }] },
    { request: { type: 'recorder/get_statistics_metadata' }, result: [{ statistic_id: 'sensor.a' }], events: [] },
  ];
  const out = scrubGraphCalls(calls);
  assert.deepEqual(out[0].events[0].states['climate.x'][0].a, { temperature: 21 });
  assert.deepEqual(out[1], calls[1]);
});

test('a denylisted word matches whole, at any edge and with non-ASCII letters', () => {
  assert.ok(denyPattern('José').test('José is home'));
  assert.ok(denyPattern('Élodie').test('Bonjour Élodie'));
  assert.ok(denyPattern('123 Main St.').test('123 Main St. Springfield'));
  assert.ok(denyPattern('max').test('Hi MAX!'));
  assert.ok(!denyPattern('Max').test('Maxwell'));
  assert.ok(!denyPattern('José').test('Joséka'));
});

test('a card that filters every state keeps them all, in the page order', async () => {
  const { followsAllEntities, snapshotStates } = await import('../lib/states.mjs');
  const glob = { type: 'custom:auto-entities', card: { type: 'entities' }, filter: { include: [{ entity_id: 'sensor.*' }] } };
  assert.equal(followsAllEntities(glob), true);
  assert.equal(followsAllEntities({ type: 'vertical-stack', cards: [{ type: 'markdown' }, glob] }), true);
  assert.equal(followsAllEntities({ type: 'entities', entities: ['sensor.a'] }), false);
  // HA's `updates` tile counts every `update.*` entity: its reference keeps every state too.
  assert.equal(followsAllEntities({ type: 'sections', sections: [{ type: 'grid', cards: [{ type: 'updates' }] }] }), true);
  // The page's own order: the order HA added the entities, which auto-entities lists its matches in.
  const states = { 'sensor.t': { s: '1', a: {} }, 'sensor.p': { s: '2', a: {} }, 'sensor.b': { s: '3', a: {} } };
  const ids = new Set(['sensor.b', 'sensor.t', 'sensor.p', 'sensor.none']);
  assert.deepEqual(Object.keys(snapshotStates(states, ids, true)), ['sensor.t', 'sensor.p', 'sensor.b']);
  assert.deepEqual(Object.keys(snapshotStates(states, ids)), ['sensor.b', 'sensor.p', 'sensor.t']);
  // A copy: the page moving on doesn't change it.
  const snap = snapshotStates(states, ids, true);
  states['sensor.t'].s = '9';
  assert.equal(snap['sensor.t'].s, '1');
});

test('unmetExpectations names the entities not in the state a case expects', async () => {
  const { unmetExpectations } = await import('../lib/states.mjs');
  const states = { 'light.a': { s: 'on', a: {} }, 'light.b': { s: 'off', a: {} } };
  assert.deepEqual(unmetExpectations(undefined, states), []);
  assert.deepEqual(unmetExpectations({ 'light.a': 'on' }, states), []);
  assert.deepEqual(unmetExpectations({ 'light.a': 'on', 'light.b': 'on', 'light.c': 'off' }, states),
    ['light.b: expected on, got off', 'light.c: expected off, got no state']);
  // A time marker is never a served state: refused, whatever the state.
  assert.deepEqual(unmetExpectations({ 'light.a': '@+3h' }, { 'light.a': { s: '@+3h', a: {} } }),
    ['light.a: expects the time marker @+3h, not a state HA serves']);
  // A literal state that starts with "@" is served as written: it matches when it's the state, and says what it got
  // when it isn't.
  assert.deepEqual(unmetExpectations({ 'select.mode': '@standby' }, { 'select.mode': { s: '@standby', a: {} } }), []);
  assert.deepEqual(unmetExpectations({ 'select.mode': '@standby' }, { 'select.mode': { s: 'eco', a: {} } }),
    ['select.mode: expected @standby, got eco']);
  for (const marker of ['@D+1', '@D-2 14:30', '@-2h', '@+1d12h', '@90']) {
    assert.deepEqual(unmetExpectations({ 'sensor.t': marker }, { 'sensor.t': { s: marker, a: {} } }),
      [`sensor.t: expects the time marker ${marker}, not a state HA serves`], marker);
  }
});

test('pendingOneShots lists the one-shot graph calls still unanswered, never a stream', async () => {
  const { pendingOneShots } = await import('../lib/wsdata.mjs');
  const calls = [
    { request: { type: 'history/stream' }, events: [] },
    { request: { type: 'recorder/get_statistics_metadata' }, events: [] },
    { request: { type: 'recorder/statistics_during_period' }, result: {}, events: [] },
    { request: { type: 'history/history_during_period' }, error: { code: 'x' }, events: [] },
  ];
  assert.deepEqual(pendingOneShots(calls), ['recorder/get_statistics_metadata']);
});

test('parseArgs takes the HA switches, never both', () => {
  assert.deepEqual(parseArgs(['capture', '--fakeha', '--cases', 'a']), { cmd: 'capture', fakeha: true, cases: 'a' });
  assert.deepEqual(parseArgs(['capture', '--real-ha']), { cmd: 'capture', 'real-ha': true });
  assert.throws(() => parseArgs(['capture', '--fakeha', '--real-ha']), /one or the other/);
  assert.throws(() => parseArgs(['capture', '--fakeha', '--fakeha']), /twice/);
});

test('restHistoryRequest reads mini-graph-card\'s REST history URL as a recorded call', async () => {
  const { restHistoryRequest, wsRecorder, pendingOneShots } = await import('../lib/wsdata.mjs');
  const r = restHistoryRequest('http://127.0.0.1:1/api/history/period/2026-11-11T16:08:00.000Z?filter_entity_id=sensor.a,sensor.b&end_time=2026-11-12T16%3A08%3A00.000Z&minimal_response');
  assert.deepEqual(r, {
    type: 'rest/history/period', entity_ids: ['sensor.a', 'sensor.b'], start_time: '2026-11-11T16:08:00.000Z',
    end_time: '2026-11-12T16:08:00.000Z', minimal_response: true, no_attributes: false, significant_changes_only: true,
    skip_initial_state: false,
  });
  assert.equal(restHistoryRequest('http://127.0.0.1:1/api/states'), null);
  const rec = wsRecorder();
  const call = rec.push({ request: r, events: [] });
  assert.deepEqual(pendingOneShots(rec.calls), ['rest/history/period']);
  call.result = [[]];
  assert.deepEqual(pendingOneShots(rec.calls), []);
});

test('restHistoryRequest reads each shared REST history URL as the harness reads an island\'s (rest-history-urls.json)', async () => {
  const { restHistoryRequest } = await import('../lib/wsdata.mjs');
  const vectors = JSON.parse(readFileSync(join(fileURLToPath(new URL('.', import.meta.url)), 'rest-history-urls.json'), 'utf8')).cases;
  assert.ok(vectors.length > 0);
  for (const { url, request } of vectors) assert.deepEqual(restHistoryRequest('http://127.0.0.1:1' + url), request, url);
});

test('scrubStates keeps a made-up fixture\'s attributes whole', () => {
  const st = { 'media_player.a': { s: 'playing', a: { media_title: 'Evening Tide', entity_picture: '/local/x.png', user_id: 'u' } } };
  assert.deepEqual(scrubStates(st, null, { keepPictures: true, synthetic: true })['media_player.a'].a, st['media_player.a'].a);
  assert.deepEqual(scrubStates(st, null)['media_player.a'].a, {});
});

test('a masonry iframe can load a fixture on a different origin at the fake HA port', async () => {
  const { fixtureFrames } = await import('../lib/fixtures.mjs');
  const src = 'http://localhost:0/local/vitro-harness-fixtures/frame.html';
  const view = { cards: [
    { type: 'iframe', url: src, aspect_ratio: null },
    { type: 'iframe', url: 'http://localhost:0/history' },
    { type: 'iframe', url: 'http://localhost:0/local/vitro-harness-fixtures/../private' },
    { type: 'iframe', url: null },
    { type: 'picture', url: src },
  ] };
  const bound = fixtureFrames(view, 8123);
  assert.deepEqual(bound.cards[0], { ...view.cards[0], url: 'http://localhost:8123/local/vitro-harness-fixtures/frame.html' });
  assert.deepEqual(bound.cards.slice(1), view.cards.slice(1));
  assert.equal(view.cards[0].url, src);
});

test("a section's iframe can load a fixture on a different origin too", async () => {
  const { fixtureFrames } = await import('../lib/fixtures.mjs');
  const src = 'http://localhost:0/local/vitro-harness-fixtures/frame.html';
  const tile = { type: 'tile', entity: 'light.desk' };
  const view = { type: 'sections', sections: [{ type: 'grid', cards: [{ type: 'iframe', url: src }, tile] }, { type: 'grid' }] };
  const bound = fixtureFrames(view, 8123);
  assert.equal(bound.sections[0].cards[0].url, 'http://localhost:8123/local/vitro-harness-fixtures/frame.html');
  assert.equal(bound.sections[0].cards[1], tile);
  assert.equal(bound.sections[1], view.sections[1]);
  assert.equal(view.sections[0].cards[0].url, src);
  const plain = { type: 'sections', sections: [{ type: 'grid', cards: [tile] }] };
  assert.equal(fixtureFrames(plain, 8123), plain);
});

test('only the exact localhost:0 fixture prefix changes a fake dashboard view', async () => {
  const { fixtureFrames, FIXTURE_PREFIX } = await import('../lib/fixtures.mjs');
  const path = FIXTURE_PREFIX + 'frame.html';
  const untouched = [
    'https://example.com', 'http://example.com:0', 'http://127.0.0.1:0',
    'http://localhost:8123', 'http://localhost:01', 'https://localhost:0', '',
  ].map((origin) => ({ type: 'iframe', url: origin + path }));
  const view = { type: 'masonry', cards: untouched };
  assert.equal(fixtureFrames(view, 8123), view);
  const mixed = fixtureFrames({ cards: [...untouched, { type: 'iframe', url: 'http://localhost:0' + path }] }, 8123);
  for (const [i, card] of untouched.entries()) assert.equal(mixed.cards[i], card);
  assert.equal(mixed.cards.at(-1).url, 'http://localhost:8123' + path);
});

test('a fixture picture is served to the capture with its image type', async () => {
  const { fixtureFile } = await import('../lib/fixtures.mjs');
  const dir = join(fileURLToPath(new URL('.', import.meta.url)), '..', '..', '..', 'engines', 'engine-vitro', 'src', 'test', 'parity', 'fixtures');
  assert.equal(fixtureFile(dir, '/local/vitro-harness-fixtures/images/album.png')?.type, 'image/png');
});

test('keepCall keeps the energy preferences and info only from the fake HA', async () => {
  // They name a home's meters: a real Home Assistant's never go into a reference.
  const { keepCall } = await import('../lib/wsdata.mjs');
  for (const type of ['energy/get_prefs', 'energy/info', 'energy/fossil_energy_consumption']) {
    assert.equal(keepCall({ request: { type } }, true, { type: 'home-summary' }), true, type);
    assert.equal(keepCall({ request: { type } }, false, { type: 'home-summary' }), false, type);
  }
});

test('energyEntities names what the energy preferences and the CO2 signal do', async () => {
  const { energyEntities } = await import('../lib/wsdata.mjs');
  const prefs = { energy_sources: [{ type: 'battery', stat_energy_from: 'sensor.out', stat_soc: 'sensor.charge', stat_cost: null, name: 'Garage 2.0' }], device_consumption: [] };
  const calls = [{ request: { type: 'energy/get_prefs' }, result: prefs },
    { request: { type: 'energy/fossil_energy_consumption', co2_statistic_id: 'sensor.fossil', energy_statistic_ids: ['sensor.in'] }, result: {} },
    { request: { type: 'todo/item/subscribe', entity_id: 'todo.list' } }];
  assert.deepEqual([...energyEntities(calls)], ['sensor.out', 'sensor.charge', 'sensor.fossil']);
});

test("keepCall keeps the add-target picker's registry reads only from the fake HA and only on a panel's page", async () => {
  const { keepCall } = await import('../lib/wsdata.mjs');
  for (const type of ['config/device_registry/list', 'config/area_registry/list', 'config/label_registry/list', 'config_entries/get', 'frontend/get_translations', 'entity/source', 'manifest/list']) {
    const call = { request: { type } };
    assert.equal(keepCall(call, true, { panel: '/history' }), true, type);
    assert.equal(keepCall(call, false, { panel: '/history' }), false, type);
    assert.equal(keepCall(call, true, { type: 'tile' }), false, type);
  }
});

test('keepCall keeps the user list only from the fake HA and only for a logbook case', async () => {
  const { keepCall } = await import('../lib/wsdata.mjs');
  const users = { request: { type: 'config/auth/list' } };
  assert.equal(keepCall(users, true, { type: 'logbook', entities: [] }), true);
  assert.equal(keepCall(users, true, { type: 'tile' }), false);
  assert.equal(keepCall(users, false, { type: 'logbook' }), false);
  assert.equal(keepCall(users, true, { panel: '/logbook?back=1' }), true);
  assert.equal(keepCall(users, false, { panel: '/logbook' }), false);
  assert.equal(keepCall(users, true, { panel: '/history' }), false);
  // A More Info case: its dialog's Activity section is a logbook.
  assert.equal(keepCall(users, true, { type: 'tile' }, 'binary_sensor.door'), true);
  assert.equal(keepCall(users, false, { type: 'tile' }, 'binary_sensor.door'), false);
  assert.equal(keepCall({ request: { type: 'history/stream' } }, false, { type: 'tile' }), true);
  // A More Info dialog's or favorite tile feature's registry entry: the fake's only.
  const entry = { request: { type: 'config/entity_registry/get', entity_id: 'cover.shade' } };
  assert.equal(keepCall(entry, true, { type: 'tile' }, 'cover.shade'), true);
  assert.equal(keepCall(entry, true, { type: 'tile' }), false);
  assert.equal(keepCall(entry, false, { type: 'tile' }, 'cover.shade'), false);
  assert.equal(keepCall(entry, true, { type: 'tile', features: [{ type: 'cover-position-favorite' }] }), true);
  assert.equal(keepCall(entry, false, { type: 'tile', features: [{ type: 'cover-position-favorite' }] }), false);
  // A home's repairs and discovered devices name its integrations and devices: the fake HA's fixtures only.
  for (const request of [{ type: 'repairs/list_issues' }, { type: 'config_entries/flow/subscribe' },
    { type: 'subscribe_events', event_type: 'repairs_issue_registry_updated' }]) {
    assert.equal(keepCall({ request }, true, { type: 'repairs' }), true, request.type);
    assert.equal(keepCall({ request }, false, { type: 'repairs' }), false, request.type);
  }
  assert.equal(keepCall({ request: { type: 'subscribe_events', event_type: 'state_changed' } }, false, { type: 'tile' }), true);
});

function installedFonts(faces, captureEnv, island = false) {
  const installed = [];
  // Like Playwright's addInitScript, run without access to the module's bindings.
  runInNewContext(`(${installCaptureFonts})({ faces, captureEnv, island })`, {
    faces, captureEnv, island, atob,
    document: { fonts: { add: (face) => installed.push({ ...face }) } },
    FontFace: class {
      constructor(family, bytes, descriptors) {
        Object.assign(this, { family, path: Buffer.from(bytes).toString() }, descriptors);
      }

      load() { return Promise.resolve(this); }
    },
  });
  return installed;
}

test('older HA captures have no aliases and older islands keep their four original aliases', () => {
  const faces = [{ family: 'Roboto', weight: '400', data: 'YQ==' }];
  for (const revision of [undefined, 1, 2]) {
    const capture = installedFonts(faces, revision);
    const island = installedFonts(faces, revision, true);
    assert.deepEqual(capture.map((face) => face.family), ['Roboto']);
    assert.deepEqual(island.map((face) => face.family).sort(), ['Arial', 'Helvetica', 'Roboto', 'Tahoma', 'Verdana']);
    for (const face of [...capture, ...island]) assert.equal(face.lineGapOverride, undefined);
  }
});

test('the serialized page installer registers each Roboto weight under all panel names', () => {
  const read = (path) => Buffer.from(path);
  const faces = islandFontFaces('/fonts', read);
  assert.equal(faces.length, 4);
  const installed = installedFonts(faces, 3);
  assert.deepEqual(installedFonts(faces, 3, true), installed);
  assert.deepEqual(installedFonts(faces, 4), installed);
  assert.deepEqual(installedFonts(faces, 4, true), installed);
  assert.equal(installed.length, 4 * 6);
  for (const family of ['Roboto', 'Arial', 'Helvetica', 'Tahoma', 'Verdana', 'Helvetica Neue']) {
    const weights = installed.filter((f) => f.family === family);
    assert.deepEqual(weights.map((f) => [f.weight, f.path]), [
      ['300', join('/fonts', 'Roboto-Light.woff2')], ['400', join('/fonts', 'Roboto-Regular.woff2')],
      ['500', join('/fonts', 'Roboto-Medium.woff2')], ['700', join('/fonts', 'Roboto-Bold.woff2')],
    ]);
    for (const face of weights) assert.equal(face.lineGapOverride, `${100 * 301 / 2048}%`, family);
  }
  // No folder (frontend_pin.py failed): no faces, and the island draws in the host's fonts.
  assert.deepEqual(islandFontFaces(null, read), []);
});

test('revision 5 adds only Noto Sans Hebrew and Thai under every Roboto name (#3086, #3144)', () => {
  const faces = islandFontFaces('/fonts', (path) => Buffer.from(path));
  const env4 = installedFonts(faces, 4);
  assert.ok(env4.every((f) => f.unicodeRange === undefined), 'revision 4 has no script-specific faces');
  for (const island of [false, true]) {
    const expected = [...env4];
    // Chromium matches weight first. Only HA's page also has Thin and Black, and only under Roboto.
    for (const family of ['Roboto', 'Arial', 'Helvetica', 'Tahoma', 'Verdana', 'Helvetica Neue']) {
      const weights = family === 'Roboto' && !island ? ['100', '300', '400', '500', '700', '900'] : ['300', '400', '500', '700'];
      for (const weight of weights) {
        // Both fallbacks keep their own line box and draw weight 500 in Regular.
        const bold = Number(weight) > 500;
        expected.push({
          family, weight, style: 'normal', unicodeRange: 'U+0590-05FF, U+FB1D-FB4F',
          path: bold ? 'local("Noto Sans Hebrew Bold"), local("NotoSansHebrew-Bold")'
            : 'local("Noto Sans Hebrew"), local("NotoSansHebrew")',
        }, {
          family, weight, style: 'normal', unicodeRange: 'U+0E00-0E7F',
          path: bold ? 'local("Noto Sans Thai Bold"), local("NotoSansThai-Bold")'
            : 'local("Noto Sans Thai"), local("NotoSansThai")',
        });
      }
    }
    assert.deepEqual(installedFonts(faces, 5, island), expected);
  }
});

test('referencedEntities keeps the zones a person or device tracker is drawn against, and only then', () => {
  const states = {
    'person.sam': { state: 'Work' }, 'zone.work': { state: '0' }, 'zone.home': { state: '1' }, 'light.desk': { state: 'on' },
  };
  assert.deepEqual([...referencedEntities({ type: 'custom:mushroom-person-card', entity: 'person.sam' }, states)].sort(),
    ['person.sam', 'zone.home', 'zone.work']);
  assert.deepEqual([...referencedEntities({ type: 'tile', entity: 'light.desk' }, states)], ['light.desk']);
});

test("a logbook card's target of an area keeps the entities HA asked for, with the labels the target names", async () => {
  const { buildDisplay, targetEntities, targetNames } = await import('../lib/display.mjs');
  const { keepCall } = await import('../lib/wsdata.mjs');
  const calls = [{ request: { type: 'logbook/event_stream', entity_ids: ['light.a', 'light.b'] } }, { request: { type: 'history/stream', entity_ids: ['light.c'] } }];
  const card = (target) => ({ type: 'vertical-stack', cards: [{ type: 'logbook', target }] });
  assert.deepEqual(targetEntities(card({ area_id: 'hall' }), calls), ['light.a', 'light.b']);
  assert.deepEqual(targetEntities(card({ entity_id: ['light.a'], label_id: [] }), calls), [], 'a target of entities names them itself');
  const registry = { entities: [{ ei: 'light.a', lb: ['x', 'private'], di: 'lamp' }, { ei: 'light.b', lb: [], di: 'old-1', ai: 'hall' }] };
  const devices = [{ id: 'lamp', labels: ['private', 'x'] }, { id: 'old-1', name: 'Plug', labels: ['private'] }, { id: 'hub' }];
  const areas = [{ area_id: 'hall', name: 'Hall', labels: ['x', 'private'] }];
  const display = (target, answered = []) => buildDisplay(new Set(['light.a', 'light.b']), registry, devices, () => undefined, () => undefined, {}, areas, [], [],
    targetNames(card(target), answered));
  const labeled = display({ label_id: 'x' });
  assert.deepEqual(labeled.entities, [{ ei: 'light.a', di: 'device-1', lb: ['x'] }, { ei: 'light.b', di: 'device-2', ai: 'hall' }]);
  assert.deepEqual(labeled.devices, [{ id: 'device-1', labels: ['x'] }, { id: 'device-2', name: 'Plug' }], "a device's labels too, by its new id");
  assert.deepEqual(labeled.areas, [{ area_id: 'hall', name: 'Hall', labels: ['x'] }], "and an area's");
  assert.ok(!JSON.stringify(display({ area_id: 'hall' })).includes('"x"'), 'none that no target names');
  const byDevice = display({ device_id: ['lamp', 'hub'] });
  assert.deepEqual(byDevice.entities.map((e) => e.di), ['lamp', 'device-1'], "a device the config names keeps the config's id");
  assert.deepEqual(byDevice.devices.map((d) => d.id), ['lamp', 'device-1', 'hub'], 'also one without an entity shown');
  const wasSplit = [{ request: { type: 'config/device_registry/list_composite_splits' }, result: { both: { split_ids: ['lamp', 'old-1'] }, other: { split_ids: ['secret'] } } }];
  assert.deepEqual(display({ device_id: 'both' }, wasSplit).devices.map((d) => d.id), ['lamp', 'old-1'], 'and the ones it was split into');
  const splits = { request: { type: 'config/device_registry/list_composite_splits' }, result: {} };
  assert.deepEqual([keepCall(splits, true, card({})), keepCall(splits, false, card({})), keepCall(splits, true, { type: 'tile' })], [true, false, false]);
});
