import { test } from 'node:test';
import assert from 'node:assert/strict';
import { app, read } from './page.mjs';
import { JSDOM } from 'jsdom';
import { setTimeout as delay } from 'node:timers/promises';

test('a directory error can be retried without signing out or requiring a live catalog', async (t) => {
  const { window } = new JSDOM(read('index.html'), {
    url: 'https://gather.glassworks.dev/',
    runScripts: 'outside-only',
  });
  t.after(() => window.close());
  let attempts = 0;
  window.fetch = async (path) => {
    if (path === '/checks/index.json') return Response.json({ error: 'Unavailable' }, { status: 503 });
    assert.equal(path, '/workspace');
    if (++attempts === 1) return Response.json({ error: 'Session directory unavailable' }, { status: 503 });
    return Response.json({
      frames: [{ id: 'example', name: 'Example panel', status: 'alpha' }],
      rooms: [],
      login: 'demo',
      sha: null,
      fallback: true,
    });
  };
  const el = (id) => window.document.getElementById(id);
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  window.eval(app());
  await delay(0);
  assert.match(el('error').textContent, /session directory/);
  el('error').querySelector('button').click();
  await delay(0);
  assert.equal(attempts, 2);
  assert.equal(el('error').textContent, '');
  assert.equal(el('start').hidden, false);
  assert.equal(el('name').textContent, 'Example panel');
  assert.match(el('source').textContent, /Saved catalog/);
  assert.equal(el('checks').textContent, 'No checks available.');

  // The phone picker opens over the page, then folds away on a choice.
  assert.equal(el('picked').textContent, 'Example panel');
  window.scrollTo = () => {};
  el('pickFrame').click();
  assert.equal(el('pickFrame').getAttribute('aria-expanded'), 'true');
  assert.ok(el('start').classList.contains('picking'));
  el('frames').querySelector('.frame.new').click();
  assert.equal(el('picked').textContent, 'A new device');
  assert.equal(el('pickFrame').getAttribute('aria-expanded'), 'false');
  assert.ok(!el('start').classList.contains('picking'));
});

test('dashboard uses frame metadata and scopes linked work and files to the selected frame', async (t) => {
  const { window: w } = new JSDOM(read('index.html'), { url: 'https://example.test/', runScripts: 'outside-only' });
  t.after(() => w.close());
  const data = {
    frames: [
      {
        id: 'aqara-s1-plus',
        name: 'Example panel',
        image: true,
        api: 29,
        display: { width: 1440, height: 720 },
        status: 'stable',
      },
      { id: 'other', name: 'Other panel', status: 'alpha' },
    ],
    rooms: [
      {
        frame: 'aqara-s1-plus',
        created: Date.now(),
        expires: Date.now() + 7 * 24 * 60 * 60_000,
        key: crypto.randomUUID(),
        pending: true,
        artifacts: [{ name: 'boot.img', size: 500 }],
        links: [{ kind: 'pull', number: 42, title: 'Example change' }],
      },
    ],
    local: true,
  };
  w.fetch = async (url) => Response.json(url === '/workspace' ? data : []);
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  await delay(0);
  const el = (id) => w.document.getElementById(id);
  assert.match(el('specs').textContent, /Android API 29/);
  assert.match(el('frameWork').textContent, /PR #42/);
  assert.match(el('frameFiles').querySelector('a').href, /files#/);
  assert.match(el('directory').textContent, /Review pending/);
  assert.match(el('directory').textContent, /Ends after a week idle/);
  el('metrics').querySelector('[data-view=files]').click();
  assert.ok(el('sessionsView').hidden);
  assert.equal(el('filesView').hidden, false);
  el('overview').click();
  assert.equal(el('sessionsView').hidden, false);
  el('frames').querySelector('button').click();
  assert.doesNotMatch(el('frameWork').textContent, /PR #42/);
  assert.doesNotMatch(el('frameFiles').textContent, /boot.img/);
  assert.ok(el('panelArt').hidden);
});

test('a remembered owner seat answers an invitation, never a maintainer’s own link', async (t) => {
  const room = 'a'.repeat(24),
    seat = room + '1'.repeat(40),
    link = room + '2'.repeat(40);
  for (const [path, used] of [
    ['/#' + link, seat],
    ['/?session#' + link, link],
    ['/?files#' + link, link],
  ]) {
    const { window } = new JSDOM(read('index.html'), {
      url: 'https://gather.glassworks.dev' + path,
      runScripts: 'outside-only',
    });
    t.after(() => window.close());
    window.localStorage.setItem('gather.seats', JSON.stringify({ [room]: { key: seat, at: Date.now() } }));
    const opened = [];
    window.WebSocket = class {
      constructor(url, protocols) {
        opened.push(protocols[1]);
      }
      close() {}
    };
    // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own built bundle in a test DOM
    window.eval(app());
    assert.deepEqual(opened, [used], path);
  }
});

test('a remembered seat outlasts the room, and one the server calls over is forgotten', async (t) => {
  const { window: w } = new JSDOM(read('index.html'), {
    url: 'https://gather.glassworks.dev/',
    runScripts: 'outside-only',
  });
  t.after(() => w.close());
  const [open, over, old, moved] = ['a', 'b', 'c', 'd'].map((x) => x.repeat(64));
  const newer = moved.slice(0, 24) + 'e'.repeat(40);
  const at = (days) => Date.now() - days * 86400000;
  const seat = (key, days) => [key.slice(0, 24), { key, name: 'Seat ' + key[0], at: at(days) }];
  w.localStorage.setItem('gather.seats', JSON.stringify(Object.fromEntries([seat(open, 20), seat(over, 9), seat(old, 90), seat(moved, 3)])));
  w.fetch = async (url, init) => {
    if (url !== '/seat') return new Response(null, { status: 401 });
    const key = init.headers.Authorization.slice(7);
    if (key === moved) {
      // Another tab takes a new seat in that room before the answer about the old one arrives.
      const seats = JSON.parse(w.localStorage.getItem('gather.seats'));
      seats[moved.slice(0, 24)].key = newer;
      w.localStorage.setItem('gather.seats', JSON.stringify(seats));
    }
    return new Response(null, { status: [over, moved].includes(key) ? 410 : 204 });
  };
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  await delay(20);
  const list = w.document.getElementById('seatList');
  assert.equal(list.children.length, 1);
  assert.match(list.textContent, /Seat a/);
  const kept = JSON.parse(w.localStorage.getItem('gather.seats'));
  assert.ok(kept[open.slice(0, 24)] && !kept[over.slice(0, 24)]);
  assert.equal(kept[moved.slice(0, 24)].key, newer);
});

test('a frame review link opens the workspace, never joins a room, and saves only when confirmed', async (t) => {
  const request = {
    id: 'example-panel',
    name: 'Example Panel',
    pr: 17,
    scripts: [{ title: 'Day 0', steps: ['model', 'port'] }],
  };
  const { window: w } = new JSDOM(read('index.html'), {
    url: 'https://gather.glassworks.dev/?frame#' + encodeURIComponent(JSON.stringify(request)),
    runScripts: 'outside-only',
  });
  t.after(() => w.close());
  const frames = [{ id: 'other-panel', name: 'Other panel', status: 'stable', image: true }];
  let saved = 0;
  w.fetch = async (url, options) => {
    if (url === '/workspace/frame') {
      assert.deepEqual(JSON.parse(options.body), request);
      saved++;
      frames.push({
        id: request.id,
        name: request.name,
        pr: 17,
        draft: true,
        status: 'bring-up',
        scripts: [{ id: 'new-device-v1/model,port', frame: request.id, title: 'Day 0', usb: 'Questions only' }],
      });
      return Response.json({ id: request.id });
    }
    if (url === '/workspace') return Response.json({ frames, rooms: [], local: true });
    assert.equal(url, '/checks/index.json');
    return Response.json([]);
  };
  // nosemgrep: javascript_eval_rule-eval-with-expression -- this checkout's own built page
  w.eval(app());
  await delay(0);
  const el = (id) => w.document.getElementById(id);
  assert.equal(saved, 0);
  assert.equal(w.location.hash, '');
  assert.match(el('sheetTitle').textContent, /Save frame/);
  el('sheetActions').querySelector('.primary').click();
  await delay(0);
  assert.equal(saved, 1);
  assert.equal(el('name').textContent, request.name);
  assert.match(el('source').href, /pull\/17$/);
  assert.match(el('checks').textContent, /Day 0/);
  assert.ok(el('panelArt').querySelector('[data-pose=layers]'));
});

test('reviewed reports and customized checks are scoped to one frame and never posted', async (t) => {
  const { window: w } = new JSDOM(read('index.html'), { url: 'https://example.test/', runScripts: 'outside-only' });
  t.after(() => w.close());
  const frames = [
    { id: 'one', name: 'Example One', status: 'bring-up', draft: true },
    { id: 'two', name: 'Example Two', status: 'stable' },
  ];
  const calls = [];
  w.fetch = async (url) => {
    calls.push(url);
    return Response.json(url === '/workspace' ? { frames, rooms: [], local: true } : []);
  };
  // nosemgrep: javascript_eval_rule-eval-with-expression -- this checkout's own built page
  w.eval(app());
  await delay(0);
  const el = (id) => w.document.getElementById(id);
  el('addReport').click();
  el('pasteReport').value =
    '### Gather · Example One\nCheck `new-device-v1` · Browser\n- USB list — My device didn’t appear\n- Note — <img src=bad>';
  el('importButton').click();
  assert.match(el('nextAction').textContent, /didn’t appear/);
  assert.equal(el('reports').querySelector('img'), null);
  assert.equal(el('panelArt').querySelector('[data-pose=layers]').getAttribute('aria-pressed'), 'true');
  el('editScript').click();
  el('editor').querySelector('[value=adb-sensors]').click();
  el('editor').querySelector('button').click();
  assert.match(el('quickCheck').querySelector('a').href, /adb-sensors/);
  el('editScript').click();
  el('profile').value = 'backup';
  el('profile').dispatchEvent(new w.Event('change'));
  el('editor').querySelector('button').click();
  assert.match(el('quickCheck').querySelector('a').href, /copy-proof,restore-proof/);
  const backup = {
    version: 'gather-evidence-v1',
    date: '2026-12-29',
    source: 'CLI',
    script: {
      version: 'new-device-v1',
      device: 'Example One',
      steps: ['copy-proof', 'restore-proof', 'observed-state'],
    },
    rows: [
      ['Stock file comparison', 'Differ'],
      ['Recovery outcome', 'Not tested'],
      ['Final device state', 'Stock home screen'],
    ],
  };
  el('addReport').click();
  el('pasteReport').value = JSON.stringify({ ...backup, commands: ['unexpected'] });
  el('importButton').click();
  assert.ok(el('importStatus').textContent);
  el('pasteReport').value = JSON.stringify(backup);
  el('importButton').click();
  assert.match(el('nextAction').textContent, /unresolved/);
  assert.match(el('reports').textContent, /Stock file comparison · Differ/);
  w.document.querySelector('[aria-label="Example Two"]').click();
  assert.doesNotMatch(el('quickCheck').querySelector('a').href, /adb-sensors|copy-proof/);
  assert.equal(el('reports').querySelector('details'), null);
  assert.deepEqual(calls, ['/workspace', '/checks/index.json']);
});
