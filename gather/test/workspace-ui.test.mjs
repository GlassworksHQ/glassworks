import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { app, includes, read } from './page.mjs';
import { JSDOM } from 'jsdom';
import { setTimeout as delay } from 'node:timers/promises';
import { request } from '../worker/public/request.mjs';

// The page sends a maintainer's requests to full addresses. The answers below go by path.
const answerPaths = (w) => {
  const answer = w.fetch;
  w.fetch = (url, init) => answer(String(url).replace(w.location.origin, ''), init);
};

test('no test builds a pattern from a value', () => {
  for (const folder of ['./', '../worker/test/'])
    for (const file of readdirSync(new URL(folder, import.meta.url)).filter((name) => name.endsWith('.mjs')))
      assert.doesNotMatch(readFileSync(new URL(folder + file, import.meta.url), 'utf8'), /\bRegExp\(/, file + ': use includes() from page.mjs');
});

test('a request that needs the sign-in only ever goes to a known route of this origin', async (t) => {
  const sent = [];
  const before = [globalThis.fetch, globalThis.location];
  t.after(() => ([globalThis.fetch, globalThis.location] = before));
  globalThis.location = new URL('https://gather.glassworks.dev/inbox');
  globalThis.fetch = async (url, init) => (sent.push([String(url), init]), Response.json({}));
  for (const [route, item] of [
    ['https://example.test/workspace'], ['//example.test/workspace'], ['/\\example.test/workspace'], ['/example'], ['workspace'], [''],
    ['/kiln-reports', '/..//example.test'], ['/kiln-reports', '/../rooms'], ['/kiln-reports', '?a=b'], ['/kiln-reports', '#a'],
  ])
    await assert.rejects(request(route, { item }), /Not a route of Gather/, route + ' ' + item);
  assert.deepEqual(sent, []);
  const id = '1'.repeat(32);
  await request('/kiln-reports', { item: '/' + id + '/boot', method: 'POST' });
  await request('/kiln-beta', { query: { frame: 'a&b', pr: 7 }, redirect: 'error' });
  await request('/workspace');
  assert.deepEqual(sent, [
    ['https://gather.glassworks.dev/kiln-reports/' + id + '/boot', { method: 'POST' }],
    ['https://gather.glassworks.dev/kiln-beta?frame=a%26b&pr=7', { redirect: 'error' }],
    ['https://gather.glassworks.dev/workspace', {}],
  ]);
});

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
  answerPaths(window);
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
        expires: new Date(2027, 1, 9, 12).getTime(),
        key: crypto.randomUUID(),
        pending: true,
        artifacts: [{ name: 'boot.img', size: 500 }],
        links: [{ kind: 'pull', number: 42, title: 'Example change' }],
      },
    ],
    local: true,
  };
  w.fetch = async (url) => Response.json(url === '/workspace' ? data : []);
  answerPaths(w);
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  await delay(0);
  const el = (id) => w.document.getElementById(id);
  assert.match(el('specs').textContent, /Android API 29/);
  assert.match(el('frameWork').textContent, /PR #42/);
  assert.match(el('frameFiles').querySelector('a').href, /files#/);
  assert.match(el('directory').textContent, /Review pending/);
  assert.match(el('directory').textContent, /Ends Feb 9 unless somebody uses it/);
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
  const asked = [];
  const seat = (key, days) => [key.slice(0, 24), { key, name: 'Seat ' + key[0], at: at(days) }];
  w.localStorage.setItem('gather.seats', JSON.stringify(Object.fromEntries([seat(open, 20), seat(over, 9), seat(old, 190), seat(moved, 3)])));
  w.fetch = async (url, init) => {
    if (url !== '/seat') return new Response(null, { status: 401 });
    const key = init.headers.Authorization.slice(7);
    asked.push(key);
    if (key === moved) {
      // Another tab takes a new seat in that room before the answer about the old one arrives.
      const seats = JSON.parse(w.localStorage.getItem('gather.seats'));
      seats[moved.slice(0, 24)].key = newer;
      w.localStorage.setItem('gather.seats', JSON.stringify(seats));
    }
    return new Response(null, { status: [over, moved].includes(key) ? 410 : 204 });
  };
  answerPaths(w);
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  await delay(20);
  const list = w.document.getElementById('seatList');
  // The newer seat has the button now, and the one it replaced is not asked about again.
  assert.deepEqual([...list.children].map((row) => row.firstChild.textContent), ['Seat d', 'Seat a']);
  assert.ok(asked.includes(newer));
  assert.equal(asked.filter((key) => key === moved).length, 1);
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
  answerPaths(w);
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
  answerPaths(w);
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
  // The second one is only for the count next to Inbox.
  assert.deepEqual(calls, ['/workspace', '/kiln-reports', '/checks/index.json']);
});

test('a session is moved from the list with the keyboard or a finger, and a refusal stays readable', async (t) => {
  const { window: w } = new JSDOM(read('index.html'), {
    url: 'https://gather.glassworks.dev/',
    runScripts: 'outside-only',
  });
  t.after(() => w.close());
  const frame = (id, name, status = 'alpha') => ({ id, name, status });
  const session = { key: 'a'.repeat(64), frame: 'other', device: 'Bathroom mirror', created: Date.now(), expires: Date.now() + 1e6 };
  const data = {
    frames: [frame('mirror', 'Example Mirror'), frame('panel', 'Example Panel', 'stable')],
    rooms: [session],
    local: true,
  };
  const sent = [];
  let answer = { status: 503, error: 'Move it there again.' };
  w.fetch = async (url, init) => {
    if (url === '/workspace') return Response.json(structuredClone(data));
    if (url !== '/rooms/frame') return Response.json([]);
    sent.push([JSON.parse(init.body), init.headers.Authorization]);
    if (answer.status === 200) session.frame = 'mirror';
    return Response.json({ error: answer.error }, { status: answer.status });
  };
  answerPaths(w);
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  await delay(0);
  const el = (id) => w.document.getElementById(id);
  el('frames').querySelector('.new').click();
  const card = el('directory').querySelector('.session');
  // No button inside a link: each has its own name and place in the tab order.
  assert.equal(card.querySelector('a button, button a'), null);
  assert.match(card.querySelector('a').href, /session#a{64}$/);
  const open = card.querySelector('button');
  assert.equal(open.getAttribute('aria-label'), 'Move Bathroom mirror to a frame');
  open.click();
  await delay(0);
  const picks = () => [...el('sheetBody').querySelectorAll('.framelist label')].filter((l) => !l.hidden);
  assert.deepEqual(picks().map((l) => l.children[1].textContent), ['No frame', 'Example Mirror', 'Example Panel']);
  assert.equal(w.document.activeElement.value, 'other');
  const submit = () => el('sheet').querySelector('form').dispatchEvent(new w.Event('submit', { cancelable: true }));
  submit();
  await delay(0);
  // The list may have missed the last move, so the same frame goes to the server too.
  assert.deepEqual(sent.splice(0), [[{ frame: 'other' }, 'Bearer ' + session.key]]);
  assert.match(el('sheetBody').textContent, /Move it there again/);
  answer = { status: 409, error: 'A device step is still open.' };
  const find = el('sheetBody').querySelector('input[type=search]');
  find.value = 'mirr';
  find.dispatchEvent(new w.Event('input'));
  // The chosen one stays, so the arrow keys still have somewhere to start.
  assert.deepEqual(picks().map((l) => l.children[1].textContent), ['No frame', 'Example Mirror']);
  const none = [...el('sheetBody').querySelectorAll('.frames > p')].at(-1);
  assert.ok(none.hidden);
  find.value = 'zzz';
  find.dispatchEvent(new w.Event('input'));
  assert.equal(none.textContent, 'No matching frames.');
  assert.ok(!none.hidden);
  find.value = 'mirr';
  find.dispatchEvent(new w.Event('input'));
  picks()[1].querySelector('input').click();
  // The one chosen before doesn't match the search, so it goes at once.
  assert.deepEqual(picks().map((l) => l.children[1].textContent), ['Example Mirror']);
  submit();
  await delay(0);
  assert.match(el('sheetBody').textContent, /device step is still open/);
  assert.ok(el('sheet').hasAttribute('open'));
  answer = { status: 200 };
  // Enter on the chosen frame is enough.
  const enter = new w.KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true });
  picks()[0].querySelector('input').dispatchEvent(enter);
  await delay(10);
  assert.deepEqual(sent, Array(2).fill([{ frame: 'mirror' }, 'Bearer ' + session.key]));
  assert.ok(!el('sheet').hasAttribute('open'));
  assert.equal(el('name').textContent, 'Example Mirror');
  assert.match(el('directory').textContent, /Bathroom mirror/);
  assert.equal(w.document.activeElement.getAttribute('aria-label'), 'Move Bathroom mirror to a frame');
});

test('a room keeps the name somebody typed for its device as its heading after a move', async (t) => {
  const key = 'a'.repeat(64);
  const { window: w } = new JSDOM(read('index.html'), {
    url: 'https://gather.glassworks.dev/?session#' + key,
    runScripts: 'outside-only',
  });
  t.after(() => w.close());
  let socket;
  w.WebSocket = class {
    constructor() {
      socket = this;
    }
    send() {}
    close() {}
  };
  w.fetch = async (url) => Response.json(url === '/workspace' ? { frames: [], rooms: [], local: true } : []);
  answerPaths(w);
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  const el = (id) => w.document.getElementById(id);
  const mirror = { id: 'mirror', name: 'Example Mirror', status: 'alpha' };
  for (const [names, heading, crumb, sentence] of [
    [{ typed: 'Bathroom mirror' }, 'Bathroom mirror', 'Example Mirror', /“Bathroom mirror” keeps its name, people/],
    [{ typed: 'Bathroom mirror', title: 'First look' }, 'First look', 'Example Mirror', /“First look” keeps its name/],
    [{}, 'Example Mirror', '', /^The session keeps its people, messages and files\./],
  ]) {
    const view = { role: 'maintainer', frame: mirror, joined: true, local: true, people: [], events: [], files: [], links: [] };
    socket.onmessage({ data: JSON.stringify({ ...view, created: Date.now(), expires: Date.now() + 1e6, ...names }) });
    assert.equal(el('roomName').textContent, heading);
    assert.equal(el('crumb').textContent, crumb);
    el('move').click();
    await delay(0);
    assert.match(el('sheetBody').textContent, sentence);
    el('sheet').close?.();
  }
});

test('a maintainer’s agent looks and reads differently from the person, and nobody can type their way into that', async (t) => {
  const { window: w } = new JSDOM(read('index.html'), {
    url: 'https://gather.glassworks.dev/?session#' + 'a'.repeat(64),
    runScripts: 'outside-only',
  });
  t.after(() => w.close());
  let socket;
  w.WebSocket = class {
    constructor() {
      socket = this;
    }
    send() {}
    close() {}
  };
  w.fetch = async () => Response.json([]);
  answerPaths(w);
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  const el = (id) => w.document.getElementById(id);
  const at = Date.now();
  const say = (role, by, extra) => ({ at, type: 'chat', channel: 'all', role, by, text: 'Hello', ...extra });
  const agent = { by: 'robin (agent)', agentOf: 'robin' };
  const events = [
    say('maintainer', 'robin'),
    say('maintainer', agent.by, agent),
    say('maintainer', agent.by, agent),
    // Written before the server recorded agents.
    say('maintainer', 'alex (agent)'),
    say('owner', 'Sam (agent)'),
    say('observer', 'robin (agent)'),
    say('agent'),
    { at, type: 'shared', role: 'maintainer', ...agent, title: 'log.txt' },
    { at, type: 'request', requestedBy: 'maintainer', ...agent, id: 'x', title: 'Look', reason: 'Why' },
  ].map((e, i) => ({ ...e, seq: i + 1 }));
  const view = {
    frame: { id: 'other', name: 'Panel' }, login: 'robin', joined: true, uploads: true, created: at, expires: at + 1e6, events, links: [],
    people: [{ role: 'maintainer', name: agent.by, agentOf: 'robin', online: true }, { role: 'maintainer', name: 'robin', online: true }, { role: 'owner', name: 'Sam (agent)', online: true }],
    files: [{ id: 'f', name: 'log.txt', size: 3, at, role: 'maintainer', ...agent }],
  };
  const says = (text) => includes(el('feed').textContent, text);
  for (const [role, you, own] of [['owner', 'Sam (agent)', 'robin’s agent'], ['maintainer', 'robin', 'Your agent']]) {
    socket.onmessage({ data: JSON.stringify({ ...view, role, you }) });
    const me = role === 'maintainer';
    const heads = [...el('feed').querySelectorAll('.msg')].map((li) => [
      li.querySelector('.who b').textContent, li.querySelector('.who span').textContent, li.classList.contains('cont'),
    ]);
    assert.deepEqual(heads, [
      [me ? 'You' : 'robin', 'Maintainer', false],
      [own, 'Agent', false],
      [own, 'Agent', true],
      ['alex’s agent', 'Agent', false],
      [me ? 'Sam (agent)' : 'You', 'Owner', false],
      ['robin (agent)', 'Observer', false],
      ['Gather AI', 'AI assistant', false],
    ]);
    const robots = [...el('feed').querySelectorAll('.msg')].map((li) => !!li.querySelector('.avatar.bot'));
    assert.deepEqual(robots, [false, true, true, true, false, false, false]);
    says(own + ' shared log.txt');
    says('Request · ' + own);
    const people = [...el('roster').children].map((row) => [
      row.querySelector('b').textContent, row.querySelector('small').textContent, !!row.querySelector('.bot'),
    ]);
    assert.deepEqual(people, [
      [me ? 'You' : 'robin', 'Maintainer', false], [own, 'Agent', true], [me ? 'Sam (agent)' : 'You', 'Panel owner', false],
    ]);
    w.document.querySelector('[data-tab=files]').click();
    says('From ' + own);
    w.document.querySelector('[data-tab=all]').click();
  }
});

test('private is a switch in the message box: off at first, unmistakable, and nothing slips over to everyone', async (t) => {
  const { window: w } = new JSDOM(read('index.html'), {
    url: 'https://gather.glassworks.dev/?session#' + 'a'.repeat(64),
    runScripts: 'outside-only',
  });
  t.after(() => w.close());
  let socket;
  const sent = [];
  w.WebSocket = class {
    static OPEN = 1;
    readyState = 1;
    constructor() {
      socket = this;
    }
    send(body) {
      sent.push(JSON.parse(body));
    }
    close() {}
  };
  const uploads = [];
  w.fetch = async (url) => (uploads.push(url), Response.json([]));
  answerPaths(w);
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  const el = (id) => w.document.getElementById(id);
  const at = Date.now();
  const say = (seq, role, by, channel) => ({ seq, at, type: 'chat', role, by, channel, text: 'Text ' + seq });
  const view = {
    frame: { id: 'other', name: 'Panel' }, login: 'robin', joined: true, uploads: true, created: at, expires: at + 1e6, links: [], files: [],
    people: [{ role: 'maintainer', name: 'robin', online: true }, { role: 'owner', name: 'Sam', online: true }],
    events: [say(1, 'owner', 'Sam', 'all'), say(2, 'owner', 'Sam', 'direct'), say(3, 'owner', 'Sam', 'direct'), say(4, 'owner', 'Sam', 'all'), say(5, 'maintainer', 'robin', 'notes')],
  };
  const show = (extra) => socket.onmessage({ data: JSON.stringify({ ...view, ...extra }) });
  const chats = () => sent.filter((b) => b.op === 'chat').map(({ channel, text }) => [channel, text]);
  const type = (text) => (el('message').value = text);
  const submit = () => el('chat').dispatchEvent(new w.Event('submit', { cancelable: true }));
  const box = () => [
    el('sayPrivately').getAttribute('aria-pressed'), el('chat').classList.contains('private'), el('send').textContent, el('readers').textContent,
  ];
  const everyone = ['false', false, 'Send', 'Everyone here'];
  const only = ['true', true, 'Send privately', 'Only the owner and the maintainers. No AI.'];

  show({ role: 'maintainer', you: 'robin' });
  assert.equal(el('channels').querySelector('[data-tab=direct]'), null);
  assert.deepEqual(box(), everyone);
  // One timeline, in order. A private message says so, and never shares a header with a public one.
  assert.deepEqual([...el('feed').querySelectorAll('.msg')].map((li) => [
    li.querySelector('p').textContent, li.classList.contains('private'), !!li.querySelector('.mark'), li.classList.contains('cont'),
  ]), [['Text 1', false, false, false], ['Text 2', true, true, false], ['Text 3', true, true, true], ['Text 4', false, false, false]]);

  type('for all');
  el('sayPrivately').click();
  assert.deepEqual(box(), only);
  // What was typed goes along to the private side, where it can do no harm, and leaves the other.
  assert.equal(el('message').value, 'for all');
  type('a secret');
  el('sayAll').click();
  assert.deepEqual([el('message').value, box()], ['', everyone]);
  type('hello');
  submit();
  el('sayPrivately').click();
  assert.equal(el('message').value, 'a secret');
  // Reading something else in between changes neither the side nor the draft.
  el('channels').querySelector('[data-tab=notes]').click();
  assert.ok(el('who').hidden && !el('chat').classList.contains('private'));
  assert.equal(el('message').value, '');
  type('a note');
  submit();
  el('channels').querySelector('[data-tab=all]').click();
  assert.deepEqual([el('message').value, box()], ['a secret', only]);
  submit();
  assert.deepEqual(chats(), [['all', 'hello'], ['notes', 'a note'], ['direct', 'a secret']]);

  // A file would go to everyone, so the private box takes none.
  assert.ok(el('attachFile').hidden);
  const paste = new w.Event('paste', { cancelable: true });
  paste.clipboardData = { files: [new w.File(['x'], 'x.png')] };
  const before = uploads.length;
  el('message').dispatchEvent(paste);
  await delay(20);
  assert.equal(uploads.length, before);
  assert.match(el('feedback').textContent, /Files are shared with everyone/);
  assert.ok(!el('sheet').hasAttribute('open'));

  show({ role: 'owner', you: 'Sam' });
  assert.equal(el('readers').textContent, 'Only you and the maintainers. No AI.');
  el('sayAll').click();
  show({ role: 'owner', you: 'Sam', agent: { stage: 'connected' } });
  assert.equal(el('readers').textContent, 'Everyone here, AI too');
  show({ role: 'observer', you: 'Alex', observers: { chat: true } });
  assert.ok(el('who').hidden && el('readers').hidden);
});

// One room in a test page, with everything it sends and asks for.
function openRoom(t, { hash = '?session#' + 'a'.repeat(64), before, answer = () => Response.json([]) } = {}) {
  const { window: w } = new JSDOM(read('index.html'), { url: 'https://gather.glassworks.dev/' + hash, runScripts: 'outside-only' });
  t.after(() => w.close());
  const page = { w, el: (id) => w.document.getElementById(id), sent: [], asked: [] };
  w.WebSocket = class {
    static OPEN = 1;
    readyState = 1;
    constructor() {
      page.socket = this;
    }
    send(body) {
      page.sent.push(JSON.parse(body));
    }
    close() {}
  };
  w.fetch = async (url, init) => (page.asked.push([url, init]), answer(url, init));
  before?.(w);
  answerPaths(w);
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  const at = Date.now();
  const people = [{ role: 'maintainer', name: 'robin', online: true }, { role: 'owner', name: 'Sam', online: true }];
  const view = {
    role: 'maintainer', you: 'robin', login: 'robin', ownerName: 'Sam', frame: { id: 'other', name: 'Panel' }, joined: true, uploads: true,
    created: at, expires: at + 1e6, links: [], files: [], events: [], people,
  };
  page.tell = (body) => page.socket.onmessage({ data: JSON.stringify(body) });
  page.show = (extra) => page.tell({ ...view, ...extra });
  page.people = people;
  return page;
}
const helper = { role: 'maintainer', name: 'robin (agent)', agentOf: 'robin', online: true };

test('the request form always says that everyone reads it, and leaves a private draft alone', (t) => {
  const { el, show, tell, people, sent, w } = openRoom(t);
  show({ people: [...people, helper] });
  el('sayPrivately').click();
  el('message').value = 'a secret';
  el('ask').click();
  assert.ok(!el('composeRequest').hidden);
  assert.equal(el('askReaders').textContent, 'Everyone here, AI too');
  assert.equal(el('readers').textContent, 'Only the owner and the maintainers. No AI.');
  assert.deepEqual([el('reason').value, el('message').value], ['', 'a secret']);
  // An agent that leaves or comes changes both texts at once, without anything else happening in the room.
  tell({ presence: people });
  assert.equal(el('askReaders').textContent, 'Everyone here');
  el('reason').value = 'Look at the screen';
  el('composeRequest').dispatchEvent(new w.Event('submit', { cancelable: true }));
  assert.deepEqual(sent.filter((b) => b.op !== 'history'), [{ op: 'ask', check: 'physical', reason: 'Look at the screen' }]);
  assert.deepEqual([el('message').value, el('sayPrivately').getAttribute('aria-pressed')], ['a secret', 'true']);
  el('sayAll').click();
  assert.equal(el('readers').textContent, 'Everyone here');
  tell({ presence: [...people, helper] });
  assert.equal(el('readers').textContent, 'Everyone here, AI too');
});

test('a screen reader hears who reads a message only where the box says it', (t) => {
  const { el, show } = openRoom(t);
  show();
  const described = () => el('message').getAttribute('aria-describedby');
  assert.equal(described(), 'readers');
  el('notes').click();
  assert.equal(described(), null);
  el('channels').querySelector('[data-tab=all]').click();
  assert.equal(described(), 'readers');
});

test('an update never throws away a draft on the other side of the message box', (t) => {
  const { el, show, tell } = openRoom(t);
  show({ build: 'one' });
  el('sayPrivately').click();
  el('message').value = 'a secret';
  el('sayAll').click();
  assert.equal(el('message').value, '');
  tell({ reload: true });
  assert.match(el('error').textContent, /Gather was updated. Reload/);
  el('sayPrivately').click();
  assert.equal(el('message').value, 'a secret');
});

test('each remembered seat is asked about once, also when the browser cannot store what is over', async (t) => {
  const keys = ['a', 'b', 'c'].map((x) => x.repeat(64));
  const page = openRoom(t, {
    hash: '',
    before(w) {
      const seats = Object.fromEntries(keys.map((key, i) => [key.slice(0, 24), { key, name: key[0], at: Date.now() - i }]));
      w.localStorage.setItem('gather.seats', JSON.stringify(seats));
      w.Storage.prototype.setItem = () => {
        throw Error('full');
      };
    },
    answer(url, init) {
      if (url !== '/seat') return new Response(null, { status: 401 });
      return new Response(null, { status: init.headers.Authorization.endsWith('c') ? 204 : 410 });
    },
  });
  await delay(50);
  const asked = page.asked.filter(([url]) => url === '/seat').map(([, init]) => init.headers.Authorization.slice(7));
  assert.deepEqual(asked, keys);
  assert.deepEqual([...page.el('seatList').children].map((row) => row.firstChild.textContent), ['c']);
});

test('a file from before the server knew agents names nobody who may not have shared it', (t) => {
  const { el, show, w } = openRoom(t);
  const at = Date.now();
  const file = (id, extra) => ({ id, name: id + '.txt', size: 3, at, ...extra });
  const shared = (seq, id, role, by) => ({ seq, at, type: 'shared', requestId: id, title: id + '.txt', role, by });
  show({
    files: [
      file('old', { by: 'robin' }), file('older', { by: 'robin' }), file('owners', { by: 'Sam' }), file('renamed', { by: 'Samuel' }),
      file('person', { by: 'robin', role: 'maintainer' }),
    ],
    events: [shared(1, 'old', 'maintainer', 'robin'), shared(2, 'renamed', 'owner', 'Samuel'), shared(3, 'person', 'maintainer', 'robin')],
  });
  const lines = [...el('feed').children].map((li) => li.textContent);
  assert.match(lines[0], /^A maintainer shared old.txt/);
  assert.match(lines[2], /^You shared person.txt/);
  w.document.querySelector('[data-tab=files]').click();
  const from = Object.fromEntries([...el('feed').querySelectorAll('.file')].map((li) => [
    li.querySelector('strong').textContent, li.querySelector('small').textContent.split(' · ')[0],
  ]));
  assert.deepEqual(from, {
    'old.txt': 'From a maintainer', 'older.txt': 'From a maintainer', 'owners.txt': 'From Sam', 'renamed.txt': 'From Samuel',
    'person.txt': 'From robin',
  });
});

test('the invitation says whether a maintainer or their agent opened the session', (t) => {
  const { el, show } = openRoom(t, { hash: '#' + 'a'.repeat(64) });
  const invite = { role: 'owner', you: undefined, joined: false, people: [] };
  show(invite);
  assert.match(el('inviteText').textContent, /^@robin from Glassworks is ready to help with your panel\. Joining/);
  show({ ...invite, agentOf: 'robin' });
  assert.match(el('inviteText').textContent, /^@robin’s agent opened this session for Glassworks to help with your panel\. Joining/);
});

// Sessions, Inbox and Agent access are tabs of one page.
const hex = (x) => x.repeat(64);
const codeOf = (id) => id.slice(0, 6).toUpperCase() + ' · ' + id.slice(-6).toUpperCase();
function server({ signedIn = true, agents = [], login = 'robin' } = {}) {
  const at = Date.now();
  const row = (n, status) => ({ id: String(n).repeat(32), frame: 'Panel ' + n, subject: 'Stopped ' + n, status, created: at, expires: at + 1e6 });
  const state = { signedIn, agents, rows: [row(1, 'new'), row(2, 'updated'), row(3, 'new'), row(4, 'replied')], rooms: [], calls: [] };
  state.answer = (url, init) => {
    const body = init?.body && JSON.parse(init.body);
    state.calls.push(body ? [url, body] : [url]);
    if (url === '/seat') return new Response(null, { status: 204 });
    if (!state.signedIn) return new Response(null, { status: 401 });
    if (url === '/workspace')
      return Response.json({ frames: [{ id: 'example', name: 'Example panel', status: 'alpha' }], rooms: state.rooms, login });
    if (url === '/kiln-reports') return Response.json(state.rows, { headers: state.unread ? { 'X-Unread-Answers': JSON.stringify(state.unread) } : {} });
    if (url === '/kiln-stats') return Response.json({ rows: [], weeks: [], from: 0, names: {} });
    if (url === '/maintainer-access') {
      if (body?.op === 'authorize') state.agents = [...state.agents, body.id];
      if (body?.op === 'revoke') state.agents = body.id ? state.agents.filter((id) => id !== body.id) : [];
      return Response.json({ login, agents: state.agents });
    }
    const report = url.startsWith('/kiln-reports/') && state.rows.find((r) => r.id === url.slice(14));
    if (!report) return url.startsWith('/kiln-reports/') ? new Response(null, { status: 410 }) : Response.json([]);
    if (report.status === 'new') report.status = 'opened';
    if (body?.op === 'reply') report.reply = { text: body.text, at };
    return Response.json({ ...report, title: report.frame, body: 'Stopped', copy: 'none', check: {}, items: [] });
  };
  return state;
}
const visit = (t, path, state, before) => {
  const page = openRoom(t, { hash: path, answer: (...ask) => state.slow ?? state.answer(...ask), before(w) {
    w.scrollTo = () => {};
    before?.(w);
  } });
  const { w, el } = page;
  page.tab = (name) => [...el('places').children].find((a) => a.firstChild.textContent === name).click();
  page.open = () => [...w.document.querySelectorAll('section')].filter((s) => !s.hidden).map((s) => s.id);
  page.path = () => w.location.pathname + w.location.search + w.location.hash;
  return page;
};
const only = (calls, url) => calls.filter(([u]) => u === url).length;

test('maintainers get three tabs and a count of the reports that wait for them, asked for once', async (t) => {
  const state = server();
  const { el, tab, open, path, w } = visit(t, '', state);
  assert.ok(el('places').hidden);
  await delay(20);
  assert.ok(!el('places').hidden);
  assert.deepEqual([open(), el('newReports').textContent], [['start'], '3']);
  assert.equal(only(state.calls, '/kiln-reports'), 1);
  tab('Inbox');
  await delay(20);
  assert.deepEqual([open(), path(), w.document.title], [['inbox'], '/inbox', 'Kiln inbox · Gather']);
  const rows = () => [...el('kilnList').querySelectorAll('.row')];
  assert.equal(rows().length, 4);
  rows()[0].click();
  await delay(20);
  // Opening one reads it. The list stays beside it and the count follows.
  assert.equal(el('kilnView').querySelector('h1').textContent, 'Panel 1');
  assert.deepEqual([rows()[0].getAttribute('aria-current'), rows()[1].getAttribute('aria-current')], ['true', 'false']);
  assert.equal(el('newReports').textContent, '2');
  tab('Agent access');
  await delay(20);
  assert.deepEqual([open(), path(), w.document.title], [['access'], '/access', 'Agent access · Gather']);
  const before = state.calls.length;
  tab('Sessions');
  await delay(20);
  assert.deepEqual([open(), path(), state.calls.length], [['start'], '/', before]);
});

test('a report that stays for a month is still on screen, and a long list can be searched by its short names', async (t) => {
  const state = server();
  const month = 30 * 86400000;
  const row = (n, more) => ({ ...state.rows[0], id: String(n).repeat(32), title: 'Panel ' + n, created: Date.now(), expires: Date.now() + month, reference: 'K-23456' + n, ...more });
  state.rows = [3, 4, 5, 6, 7, 8].map((n) => row(n, { frame: 'Panel ' + n, ...(n === 4 && { unlisted: true }) }));
  const { el } = visit(t, 'inbox', state);
  await delay(20);
  const rows = () => [...el('kilnList').querySelectorAll('.row')].filter((r) => !r.parentElement.hidden).map((r) => r.querySelector('small:last-child').textContent);
  assert.deepEqual(rows().slice(0, 2), ['K-234563', 'K-234564 · New device']);
  const asked = state.calls.length;
  el('kilnList').querySelector('.row').click();
  await delay(50);
  // A browser runs a timer that is too long at once, and then it would say that the report is gone.
  assert.equal(el('kilnView').querySelector('h1').textContent, 'Panel 3');
  assert.match(el('kilnView').textContent, /· K-234563/);
  assert.match(el('kilnView').textContent, /a month after the last activity\. Reading it here doesn’t count\./);
  assert.ok(state.calls.length - asked <= 2, 'no list after list');
  const find = el('kilnList').querySelector('input');
  find.value = ' k-234567 ';
  find.oninput();
  assert.deepEqual(rows(), ['K-234567']);
  el('kilnRefresh').click();
  await delay(20);
  assert.deepEqual(rows(), ['K-234567'], 'a refresh keeps the search');
});

test('the inbox says what becomes of a report’s public issue, and a maintainer opens one with a press', async (t) => {
  const state = server();
  const issues = [{ state: 'can' }, { state: 'waits', down: true }, { state: 'completed', number: 81 }, { state: 'open', number: 82 }];
  state.rows = state.rows.map((r, n) => ({ ...r, status: 'opened', reference: 'K-23456' + n, issue: issues[n], ...(n === 0 && { issueText: { title: 'Panel: a problem', body: 'Exactly this.' } }) }));
  const { el } = visit(t, 'inbox', state);
  await delay(20);
  const rows = () => [...el('kilnList').querySelectorAll('.row')];
  assert.deepEqual(rows().map((r) => r.querySelector('small:last-child').textContent), ['K-234560', 'K-234561 · Issue not opened yet', 'K-234562 · #81 fixed, not told yet', 'K-234563 · #82']);
  const read = async (n) => {
    rows()[n].click();
    await delay(20);
    return [...el('kilnView').querySelectorAll('.block')].find((b) => b.querySelector('h2')?.textContent === 'Public issue');
  };
  const can = await read(0);
  assert.match(can.textContent, /It would say exactly this:Panel: a problem\s+Exactly this\./);
  can.querySelector('button').click();
  await delay(20);
  assert.deepEqual(state.calls.filter(([, body]) => body), [['/kiln-reports/' + '1'.repeat(32), { op: 'issue' }]]);
  const waits = await read(1);
  assert.match(waits.textContent, /GitHub didn’t answer/);
  assert.equal(waits.querySelector('button').textContent, 'Try again now');
  const fixed = await read(2);
  assert.match(fixed.textContent, /wasn’t told yet/);
  assert.equal(fixed.querySelector('a').href, 'https://github.com/GlassworksHQ/glassworks/issues/81');
  assert.equal(fixed.querySelector('button'), null);
});

test('a maintainer deletes a report with a second press, and it leaves the page and the list', async (t) => {
  const state = server();
  const works = state.answer;
  state.answer = (url, init) => {
    if (!init?.body || JSON.parse(init.body).op !== 'delete') return works(url, init);
    state.calls.push([url, JSON.parse(init.body)]);
    state.rows = state.rows.filter((r) => r.id !== url.slice(14));
    return new Response(null, { status: 204 });
  };
  const { el } = visit(t, 'inbox', state);
  await delay(20);
  el('kilnList').querySelector('.row').click();
  await delay(20);
  const press = async (label) => {
    [...el('kilnView').querySelectorAll('button')].find((b) => b.textContent === label).click();
    await delay(20);
  };
  const sent = () => state.calls.filter(([, body]) => body?.op === 'delete');
  await press('Delete report');
  assert.match(el('kilnView').textContent, /for its owner too\?/);
  await press('Keep it');
  await press('Delete report');
  assert.deepEqual(sent(), []);
  await press('Delete now');
  assert.equal(sent().length, 1);
  assert.equal(el('kilnView').querySelector('h1').textContent, 'Kiln reports');
  assert.equal(el('kilnState').textContent, 'The report is deleted.');
  assert.equal(el('kilnList').querySelectorAll('.row').length, 3);
});

test('a report deleted while another one is opened leaves that one alone', async (t) => {
  for (const arrived of [true, false]) {
    const state = server();
    const works = state.answer;
    let deleted, opened;
    state.answer = (url, init) => {
      if (init?.body && JSON.parse(init.body).op === 'delete') return new Promise((resolve) => (deleted = () => {
        state.rows = state.rows.filter((r) => r.id !== url.slice(14));
        resolve(new Response(null, { status: 204 }));
      }));
      if (!arrived && url.endsWith('/' + state.rows.at(-1).id)) return new Promise((resolve) => (opened = () => resolve(works(url, init))));
      return works(url, init);
    };
    const { el } = visit(t, 'inbox', state);
    await delay(20);
    el('kilnList').querySelector('.row').click();
    await delay(20);
    for (const label of ['Delete report', 'Delete now']) [...el('kilnView').querySelectorAll('button')].find((b) => b.textContent === label).click();
    [...el('kilnList').querySelectorAll('.row')].at(-1).click();
    await delay(20);
    deleted();
    await delay(20);
    opened?.();
    await delay(20);
    assert.equal(el('kilnView').querySelector('h1').textContent, 'Panel 4');
    assert.equal(el('kilnState').textContent, '');
    assert.equal(el('kilnList').querySelectorAll('.row').length, 3);
  }
});

test('a report that ends while another one is on its way doesn’t take its place', async (t) => {
  for (const fails of [false, true]) {
    const state = server();
    const works = state.answer;
    const first = state.rows[0];
    let arrive;
    const asked = () => state.calls.filter(([url]) => url.endsWith('/' + first.id)).length;
    state.answer = (url, init) => {
      // It ends soon after it is there, however long a busy computer took until then.
      if (url.endsWith('/' + first.id) && !asked()) {
        first.expires = Date.now() + 150;
        first.created = first.expires - 30 * 86400000;
      }
      return url.endsWith('/' + state.rows[1].id) ? new Promise((resolve) => (arrive = () => resolve(fails ? new Response(null, { status: 503 }) : works(url, init)))) : works(url, init);
    };
    const { el } = visit(t, 'inbox', state);
    const title = () => el('kilnView').querySelector('h1')?.textContent;
    const until = async (there) => {
      for (let i = 0; i < 300 && !there(); i++) await delay(10);
    };
    const row = (n) => el('kilnList').querySelectorAll('.row')[n];
    await until(() => row(1));
    row(0).click();
    await until(() => title() === 'Panel 1');
    row(1).click();
    // Its owner used the first one meanwhile.
    first.expires = Date.now() + 1e6;
    await delay(250);
    assert.equal(asked(), 1);
    arrive();
    // If the other one doesn't come, the first is looked at again then.
    await until(() => (fails ? asked() === 2 : title() === 'Panel 2'));
    await delay(30);
    assert.equal(title(), fails ? 'Panel 1' : 'Panel 2');
    assert.equal(asked(), fails ? 2 : 1);
  }
});

test('a computer whose clock runs ahead doesn’t ask for the reports again and again', async (t) => {
  const state = server();
  const month = 30 * 86400000;
  // As this computer sees it, they all ended a minute ago.
  state.rows = state.rows.map((r, n) => ({ ...r, expires: Date.now() - 60_000, created: Date.now() - 60_000 - (n ? month : 7 * 86400000) }));
  const { el } = visit(t, 'inbox', state);
  await delay(20);
  el('kilnList').querySelectorAll('.row')[1].click();
  await delay(20);
  const asked = state.calls.length;
  await delay(400);
  assert.equal(state.calls.length, asked);
  assert.equal(el('kilnView').querySelector('h1').textContent, 'Panel 2');
});

test('sessions that were quiet for a week fold away, unless one waits for a review', async (t) => {
  const state = server();
  const day = 86400000,
    idle = 30 * day;
  const session = (title, days, more) => ({ frame: 'example', title, key: crypto.randomUUID(), idle, expires: Date.now() + idle - days * day, ...more });
  state.rooms = [session('Yesterday', 1), session('To review', 20, { pending: true }), session('Long ago', 20)];
  const { el } = visit(t, '', state);
  await delay(20);
  const list = el('directory');
  const names = (box) => [...box.children].filter((row) => row.className === 'session').map((row) => row.querySelector('strong').textContent);
  const quiet = list.querySelector('details');
  assert.deepEqual(names(list), ['Yesterday', 'To review']);
  assert.deepEqual(names(quiet), ['Long ago']);
  assert.equal(quiet.open, false);
  assert.equal(quiet.querySelector('summary').textContent, 'Quiet for more than a week · 1');
});

test('after a move the focus is on the session’s button again, also in the folded list', async (t) => {
  const state = server();
  const day = 86400000,
    idle = 30 * day;
  const session = (title, frame) => ({ frame, title, key: crypto.randomUUID(), idle, expires: Date.now() + idle - 20 * day });
  state.rooms = [session('First', 'example'), session('Second', 'other')];
  const works = state.answer;
  state.answer = (url, init) => {
    if (url !== '/rooms/frame') return works(url, init);
    state.rooms[1].frame = JSON.parse(init.body).frame;
    return Response.json({});
  };
  const { el, w } = visit(t, '', state);
  await delay(20);
  el('frames').querySelector('.new').click();
  await delay(20);
  el('directory').querySelector('.session button').click();
  await delay(0);
  [...el('sheetBody').querySelectorAll('.framelist label')].find((l) => l.textContent.includes('Example panel')).querySelector('input').click();
  el('sheet').querySelector('form').dispatchEvent(new w.Event('submit', { cancelable: true }));
  await delay(40);
  const card = w.document.activeElement.closest('.session');
  assert.equal(card?.querySelector('strong').textContent, 'Second');
  assert.ok(card.closest('details').open);
});

test('what an owner answered by email is in its report, and we can write again', async (t) => {
  const state = server();
  const row = state.rows[0];
  const { answer } = state;
  const hour = 3_600_000;
  const at = row.created;
  const said = '<img src=x onerror=alert(1)>\nSecond line, see https://example.com';
  Object.assign(row, { frame: 'Panel 1', status: 'updated', contact: 'robin@example.com', mail: 'sent', reply: { text: 'Second reply', at: at + 3 * hour },
    messages: [{ id: 'a', from: 'owner', text: said, at: at + hour, files: 2 }, { id: 'b', from: 'team', text: 'First reply', at: at }, { id: 'c', from: 'owner', text: 'Long…', cut: true, files: 1, at: at + 4 * hour }] });
  state.answer = (url, init) => answer(url, init);
  const { el, w } = visit(t, 'inbox', state);
  await delay(20);
  el('kilnList').querySelector('button').click();
  await delay(20);
  const view = el('kilnView');
  const blocks = () => [...view.querySelectorAll('.block')].map((b) => b.querySelector('h2')?.textContent);
  // In the order they were written. Ours is where it always is, and the field for a new one is back.
  const order = blocks().filter((name) => /answer by email|reply/i.test(name ?? ''));
  assert.deepEqual(order, ['Our reply before', 'Owner’s answer by email', 'Owner’s answer by email', 'Your reply', 'Reply privately']);
  const [first, last] = [...view.querySelectorAll('.block')].filter((b) => b.textContent.startsWith('Owner’s answer'));
  assert.equal(first.querySelector('.body').textContent, said);
  assert.equal(view.querySelectorAll('img, a').length, 0, 'text only');
  assert.match(first.textContent, /2 attachments weren’t kept\./);
  assert.match(last.textContent, /Only the beginning was kept\.1 attachment wasn’t kept\./);
  assert.ok(view.querySelector('textarea'));
  // What the inbox says about emails: a message that had none left comes before how the last one went.
  const says = () => view.querySelector('.block').textContent;
  assert.match(says(), /Emailed about a reply\./);
  row.unmailed = true;
  el('kilnList').querySelector('button').click();
  await delay(20);
  assert.match(says(), /Your last message wasn’t emailed\. A report gets five emails\. They can still read it in Kiln\./);
  row.answers = true;
  el('kilnList').querySelector('button').click();
  await delay(20);
  assert.match(says(), /Your last message wasn’t emailed\. A report gets five emails until its owner answers by email\. They can still/);
  assert.doesNotMatch(says(), /Emailed about a reply/);
  delete row.unmailed;
  // Once we have answered, it is their turn again.
  row.messages.push({ id: 'd', from: 'team', text: 'Second reply', at: at + 3 * hour });
  row.reply = { text: 'Third reply', at: at + 5 * hour };
  el('kilnList').querySelector('button').click();
  await delay(20);
  assert.equal(view.querySelector('textarea'), null);
  assert.ok(w);
});

test('the inbox says that owners can answer by email only where they can', async (t) => {
  for (const [answers, says] of [
    [undefined, ['A reply closes further requests. Leave out personal details.', 'If they left an email address, your reply is also emailed there.']],
    [true, ['A reply closes further requests until the owner answers. Leave out personal details.', 'If they left an email address, your reply is also emailed there. Most of them can answer that email.']],
  ]) {
    const state = server();
    if (answers) state.rows[0].answers = answers;
    const { el } = visit(t, 'inbox', state);
    await delay(20);
    const before = state.calls.length;
    el('kilnList').querySelector('button').click();
    await delay(20);
    const form = [...el('kilnView').querySelectorAll('.block')].find((b) => b.querySelector('textarea'));
    assert.deepEqual([...form.querySelectorAll('small')].map((s) => s.textContent), says);
    assert.ok(state.calls.slice(before).every(([url]) => url.startsWith('/kiln-reports')), 'nothing else is asked for');
  }
});

test('the inbox says above its list when answers by email can’t be read', async (t) => {
  const since = Date.UTC(2027, 0, 2, 12),
    last = Date.UTC(2027, 0, 5, 12);
  const now = /^Gather can’t read answers by email since .*Jan 2, 2027.*: Resend refuses its key\. Set a new RESEND_READ_KEY\./;
  const before = /(?:1 answer by email wasn’t|3 answers by email weren’t) read, the last one on .*Jan 5, 2027.*\. Resend keeps them for 30 days: replay their events there, under Webhooks\.$/;
  for (const [unread, says, not] of [
    [undefined, undefined],
    [{ since, lost: 0, last: null }, now, before],
    [{ since, lost: 3, last }, now],
    [{ since, lost: 3, last }, before],
    [{ since: null, lost: 1, last }, before, now],
    [{ above: 2, aboveLast: last }, /^2 answers by email came when Resend’s quota was used up, the last one on .*Jan 5, 2027.*doesn’t let us read them\. That may take a bigger plan/, now],
    [{ dropped: { checks: 2, sender: 1 } }, /^3 answers by email were dropped in the last 30 days: 2 didn’t pass the sender checks, 1 from an address other than the one we wrote to\.$/],
    [{ dropped: { later: 1 } }, /^1 answer by email was dropped in the last 30 days: 1 for another reason\.$/],
  ]) {
    const state = server();
    state.unread = unread;
    const { el } = visit(t, 'inbox', state);
    await delay(20);
    const notice = el('kilnList').querySelector('.unread');
    assert.equal(!!notice, !!says);
    if (!says) continue;
    assert.equal(el('kilnList').firstChild, notice);
    assert.match(notice.textContent, says);
    if (not) assert.doesNotMatch(notice.textContent, not);
    assert.equal(el('kilnList').querySelectorAll('.row').length, 4);
  }
});

test('the count beside Inbox is the same on every tab, wherever somebody comes in', async (t) => {
  // What the front page needs and what the tab needs can arrive in either order.
  const places = ['', 'inbox', 'inbox#installs', 'access', 'access#' + hex('a')];
  for (const [path, slow] of places.flatMap((p) => [[p, '/workspace'], [p, '/kiln-stats'], [p, '/maintainer-access']])) {
    const state = server();
    const { answer } = state;
    state.answer = async (url, init) => (url === slow && (await delay(8)), answer(url, init));
    state.rows = ['new', 'updated', 'waiting', 'opened', 'replied'].map((status, i) => ({ ...state.rows[0], id: String(i).repeat(32), status }));
    const { el, tab } = visit(t, path, state);
    const link = el('newReports').parentElement;
    const seen = () => [el('newReports').textContent, link.getAttribute('aria-label')];
    await delay(30);
    assert.deepEqual(seen(), ['2', 'Inbox, 2 new'], path + ' with a slow ' + slow);
    assert.equal(only(state.calls, '/kiln-reports'), 1, path + ' with a slow ' + slow);
    for (const name of ['Agent access', 'Sessions', 'Inbox', 'Agent access']) {
      tab(name);
      await delay(20);
      assert.deepEqual(seen(), ['2', 'Inbox, 2 new'], path + ' to ' + name);
    }
    // Nothing is waiting any more. Then there is no number, and nothing to read out.
    state.rows = state.rows.slice(2);
    tab('Inbox');
    await delay(20);
    assert.deepEqual(seen(), ['', null], path);
  }
});

test('a slow count never replaces a newer one, and one that failed is asked for again', async (t) => {
  const state = server();
  const answer = state.answer;
  let late;
  state.answer = (url, init) => {
    if (url !== '/kiln-reports' || late) return answer(url, init);
    const old = answer(url, init);
    return new Promise((resolve) => (late = () => resolve(old)));
  };
  const { el, tab } = visit(t, 'access', state);
  await delay(20);
  assert.equal(el('newReports').textContent, '');
  state.rows = state.rows.slice(1);
  tab('Inbox');
  await delay(20);
  assert.equal(el('newReports').textContent, '2');
  late();
  await delay(20);
  assert.equal(el('newReports').textContent, '2');

  const other = server();
  let down = true;
  const { answer: works } = other;
  other.answer = (url, init) => (down && url === '/kiln-reports' ? new Response(null, { status: 503 }) : works(url, init));
  const page = visit(t, 'access', other);
  await delay(20);
  assert.equal(page.el('newReports').textContent, '');
  down = false;
  page.tab('Sessions');
  await delay(20);
  assert.equal(page.el('newReports').textContent, '3');
});

test('without a sign-in there are no tabs, and an old address says what to sign in for', async (t) => {
  for (const [path, words] of [['', /^$/], ['inbox', /open the Kiln inbox/], ['access', /see your authorized agents/], ['access#' + hex('a'), /check the request from your coding agent/]]) {
    const { el, open } = visit(t, path, server({ signedIn: false }));
    await delay(20);
    assert.ok(el('places').hidden, path);
    assert.deepEqual(open(), ['signin'], path);
    assert.match(el('error').textContent, words);
  }
});

test('signing in comes back to the tab it was asked for', async (t) => {
  const storage = {};
  const keep = (w) => {
    for (const [name, value] of Object.entries(storage)) w.sessionStorage.setItem(name, value);
  };
  const signIn = (w, link) => {
    // jsdom can't leave the page. What counts is what the click stores before it does.
    link.addEventListener('click', (e) => e.preventDefault());
    link.click();
    for (const name of Object.keys(storage)) Reflect.deleteProperty(storage, name);
    for (let i = 0; i < w.sessionStorage.length; i++) storage[w.sessionStorage.key(i)] = w.sessionStorage.getItem(w.sessionStorage.key(i));
  };
  for (const [from, section, path] of [['inbox', 'inbox', '/inbox'], ['inbox#installs', 'inbox', '/inbox#installs'], ['access#' + hex('b'), 'access', '/access']]) {
    const out = visit(t, from, server({ signedIn: false }));
    await delay(20);
    signIn(out.w, out.el('signInLink'));
    const state = server();
    const back = visit(t, '', state, keep);
    await delay(20);
    assert.deepEqual([back.open(), back.path()], [[section], path]);
    if (section === 'access') assert.equal(back.el('approval').querySelector('pre').textContent, codeOf(hex('b')));
    // The way back is used once. Only the request stays, for a reload, and signing in approves nothing.
    assert.deepEqual(Object.keys(back.w.sessionStorage), section === 'access' ? ['gather.approval'] : []);
    assert.ok(!state.calls.some(([, body]) => body));
  }
});

test('a tab that asks for a sign-in looks again when it comes to the front, and never otherwise', async (t) => {
  const state = server({ signedIn: false });
  let reloads = 0;
  const { w, el, open } = visit(t, 'inbox', state, (w) => w._virtualConsole.removeAllListeners().on('jsdomError', () => reloads++));
  const front = async (hidden) => {
    Object.defineProperty(w.document, 'hidden', { value: hidden, configurable: true });
    w.document.dispatchEvent(new w.Event('visibilitychange'));
    await delay(20);
  };
  await delay(20);
  assert.deepEqual(open(), ['signin']);
  const asked = () => only(state.calls, '/workspace');
  const before = asked();
  await front(true);
  assert.equal(asked(), before);
  // Still signed out: nothing changes on the page.
  const words = el('error').textContent;
  await front(false);
  assert.deepEqual([asked(), reloads, open(), el('error').textContent], [before + 1, 0, ['signin'], words]);
  // Somebody signed in in another tab.
  state.signedIn = true;
  await front(false);
  assert.deepEqual([asked(), reloads], [before + 2, 1]);
  // A tab that is signed in doesn't ask.
  const other = server();
  const page = visit(t, 'inbox', other);
  await delay(20);
  const calls = other.calls.length;
  Object.defineProperty(page.w.document, 'hidden', { value: false, configurable: true });
  page.w.document.dispatchEvent(new page.w.Event('visibilitychange'));
  await delay(20);
  assert.equal(other.calls.length, calls);
});

test('an agent’s link only shows its code, and only a click on that code approves it', async (t) => {
  const state = server({ agents: [hex('1')] });
  const { w, el, path, tab } = visit(t, 'access#' + hex('a'), state);
  // The code leaves the address before anything else happens.
  assert.equal(path(), '/access');
  await delay(20);
  const shown = () => (el('approval').hidden ? null : el('approval').querySelector('pre').textContent);
  assert.equal(shown(), codeOf(hex('a')));
  assert.match(el('approval').textContent, /Compare this code.*codes match.*expires in five minutes/);
  // Looking at another tab in between asks again, and still approves nothing.
  tab('Sessions');
  tab('Agent access');
  await delay(20);
  assert.equal(shown(), codeOf(hex('a')));
  // Another link in the same tab: the old button is gone before the new code is there.
  const stale = el('approval').querySelector('button');
  let answered;
  state.slow = new Promise((done) => (answered = done));
  w.location.hash = hex('c');
  await delay(20);
  assert.deepEqual([stale.isConnected, shown()], [false, null]);
  state.slow = undefined;
  const asks = state.calls.length;
  answered(state.answer('/maintainer-access'));
  await delay(20);
  assert.equal(state.calls.length, asks + 1);
  assert.deepEqual([shown(), path()], [codeOf(hex('c')), '/access']);
  assert.ok(!state.calls.some(([, body]) => body));
  el('approval').querySelector('button').click();
  await delay(20);
  assert.deepEqual(state.calls.filter(([, body]) => body), [['/maintainer-access', { op: 'authorize', id: hex('c') }]]);
  assert.equal(shown(), null);
  // Revoked again, it doesn't come back as a request.
  [...el('agents').querySelectorAll('.agents button')].at(-1).click();
  await delay(20);
  tab('Sessions');
  tab('Agent access');
  await delay(20);
  assert.equal(shown(), null);
  assert.deepEqual([...el('agents').querySelectorAll('pre')].map((p) => p.textContent), [codeOf(hex('1'))]);
});

test('a room stays connected behind the other tabs, with what somebody was typing', async (t) => {
  const state = server();
  const page = visit(t, '?session#' + hex('a'), state);
  const { el, tab, open, path, show, tell, socket, w } = page;
  let closed = 0;
  socket.close = () => closed++;
  const said = (seq, text) => ({ seq, at: Date.now(), type: 'chat', channel: 'all', role: 'owner', by: 'Sam', text });
  show({ build: 'one', events: [said(1, 'Hello')] });
  el('message').value = 'half a sen';
  tab('Inbox');
  await delay(20);
  assert.deepEqual([open(), path()], [['inbox'], '/inbox?session']);
  el('kilnList').querySelector('.row').click();
  await delay(20);
  const reply = () => el('kilnView').querySelector('textarea');
  reply().value = 'half a rep';
  reply().dispatchEvent(new w.Event('input'));
  // The room goes on, and says so in its tab instead of taking the page over.
  show({ build: 'one', events: [said(1, 'Hello'), said(2, 'Are you there?')] });
  assert.deepEqual([open(), el('missedCount').textContent, w.document.title], [['inbox'], '1', '(1) Kiln inbox · Gather']);
  // Another report, a refresh and the other tabs all leave the reply alone.
  el('kilnList').querySelectorAll('.row')[1].click();
  await delay(20);
  assert.equal(reply().value, '');
  el('kilnList').querySelectorAll('.row')[0].click();
  await delay(20);
  el('kilnRefresh').click();
  await delay(20);
  assert.equal(reply().value, 'half a rep');
  tab('Sessions');
  assert.deepEqual([open(), path(), el('missedCount').textContent, el('message').value], [['room'], '/?session', '', 'half a sen']);
  assert.match(el('feed').textContent, /Are you there\?/);
  assert.deepEqual([page.socket, closed], [socket, 0]);
  tab('Inbox');
  await delay(20);
  assert.equal(reply().value, 'half a rep');
  // Nor does an update reload the page over it.
  el('message').value = '';
  tell({ reload: true });
  assert.match(el('error').textContent, /Gather was updated/);
  reply().value = 'Try the other cable.';
  reply().dispatchEvent(new w.Event('input'));
  [...el('kilnView').querySelectorAll('button')].find((b) => b.textContent === 'Send reply').click();
  await delay(20);
  assert.equal(reply(), null);
  assert.match(el('kilnView').textContent, /Your reply.*Try the other cable/s);
});

test('a phone goes from the list to a report and back, and an expired report leaves the page', async (t) => {
  const state = server();
  const { el, w } = visit(t, 'inbox', state);
  await delay(20);
  const reading = () => el('inbox').classList.contains('reading');
  assert.ok(!reading());
  el('kilnList').querySelector('.row').click();
  await delay(20);
  assert.ok(reading());
  assert.equal(w.document.activeElement, el('kilnView').querySelector('h1'));
  el('kilnView').querySelector('.back').click();
  assert.ok(!reading());
  assert.equal(w.document.activeElement, el('kilnList').querySelector('.row'));
  el('kilnList').querySelector('.row').click();
  await delay(20);
  state.rows.shift();
  el('kilnRefresh').click();
  await delay(20);
  assert.ok(!reading());
  assert.match(el('kilnState').textContent, /expired or was deleted/);
  assert.doesNotMatch(el('inbox').textContent, /Panel 1/);
  // A sign-in that ended takes the private reports off the page.
  state.signedIn = false;
  el('kilnRefresh').click();
  await delay(20);
  assert.match(el('error').textContent, /Sign in to open the Kiln inbox/);
  assert.doesNotMatch(el('inbox').textContent, /Panel 2/);
});

test('what a report says about emails and a deleted boot image leaves the page with the sign-in', async (t) => {
  // "Sign out" itself loads a new page. This is a sign-in that ended in another window, noticed on another tab.
  const state = server();
  const { answer } = state;
  state.answer = async (url, init) => {
    const res = answer(url, init);
    if (!res.ok || !url.startsWith('/kiln-reports/')) return res;
    const items = [{ kind: 'boot', gone: true, size: 4096, at: Date.now() }];
    return Response.json({ ...(await res.json()), contact: 'sam@example.com', mail: 'sent', items });
  };
  const { el, tab } = visit(t, 'inbox', state);
  await delay(20);
  el('kilnList').querySelector('.row').click();
  await delay(20);
  for (const said of ['sam@example.com', 'Emailed about a reply.', 'Shared, then deleted 24 hours after the upload.'])
    includes(el('kilnView').textContent, said);
  assert.ok(![...el('kilnView').querySelectorAll('button')].some((b) => b.textContent.includes('Download')));
  tab('Sessions');
  await delay(20);
  state.signedIn = false;
  el('refresh').click();
  await delay(20);
  assert.equal(el('kilnView').textContent + el('kilnList').textContent + el('kilnState').textContent, '');
});

const tabCalls = (calls) => calls.filter(([url]) => /^\/(kiln-|maintainer-access)/.test(url));
const seat = (w) => w.sessionStorage.setItem('gather.room', hex('a'));
const tabText = (el) => el('kilnList').textContent + el('kilnView').textContent + el('agents').textContent + el('approval').textContent + el('newReports').textContent;
const lists = (rows) => ({ rows, weeks: [], from: 0, names: { panel: 'Example panel' } });

test('nothing of the tabs is loaded or asked for before the room says that this is a maintainer', async (t) => {
  // A maintainer who tries the owner's link in their own browser is still signed in, so every request would be answered.
  for (const path of ['inbox?session', 'inbox?session#installs', 'access?session'])
    for (const role of ['owner', 'observer', 'maintainer'])
      for (const first of ['http', 'socket']) {
        const what = [path, role, first].join(' ');
        const state = server({ agents: [hex('1')] });
        const { el, open, path: at, show } = visit(t, path, state, seat);
        if (first === 'http') await delay(20);
        assert.deepEqual([tabCalls(state.calls), tabText(el), open(), el('places').hidden, el('kilnRefresh').onclick], [[], '', [], true, null], what);
        show({ role, you: 'Sam', observers: { chat: true } });
        await delay(20);
        if (role === 'maintainer') {
          assert.deepEqual([open(), at()], [[path.split('?')[0]], '/' + path], what);
          assert.ok(tabCalls(state.calls).length, what);
        } else
          assert.deepEqual([tabCalls(state.calls), tabText(el), open(), at(), el('places').hidden], [[], '', ['room'], '/?session', true], what);
      }
});

test('an owner’s room asks for nothing of the tabs when the browser goes to one of their addresses', async (t) => {
  for (const known of [true, false]) {
    const state = server({ agents: [hex('1')] });
    const { el, open, show, w } = visit(t, '?session#' + hex('a'), state);
    if (known) show({ role: 'owner', you: 'Sam' });
    for (const path of ['/inbox', '/inbox#installs', '/access', '/access#' + hex('b')]) {
      w.history.pushState(null, '', path);
      w.dispatchEvent(new w.Event('popstate'));
      await delay(10);
      assert.deepEqual([tabCalls(state.calls), tabText(el), open(), el('places').hidden], [[], '', known ? ['room'] : [], true], path);
      // The inbox gives this button its work as soon as its code is loaded.
      assert.equal(el('kilnRefresh').onclick, null, path);
    }
  }
});

test('without a room, nothing of the tabs is asked for before the sign-in is known', async (t) => {
  for (const [path, url] of [['inbox', '/kiln-reports'], ['access', '/maintainer-access']]) {
    const state = server();
    const { answer } = state;
    let known;
    state.answer = (asked, init) => (asked === '/workspace' ? new Promise((resolve) => (known = () => resolve(answer(asked, init)))) : answer(asked, init));
    const { el, open } = visit(t, path, state);
    await delay(20);
    assert.deepEqual([tabCalls(state.calls), open()], [[], []]);
    known();
    await delay(20);
    assert.ok(only(state.calls, url));
    assert.deepEqual([open(), el('places').hidden], [[path], false]);
  }
});

test('a seat that turns out to be an owner’s takes everything of the tabs away, also what is still on its way', async (t) => {
  const state = server({ agents: [hex('1')] });
  const { el, open, show, tab } = visit(t, 'access?session', state, seat);
  show({});
  await delay(20);
  tab('Inbox');
  await delay(20);
  assert.match(tabText(el), /Panel 1/);
  let answered;
  state.slow = new Promise((resolve) => (answered = resolve));
  el('kilnRefresh').click();
  show({ role: 'owner', you: 'Sam' });
  assert.deepEqual([tabText(el), open(), el('places').hidden], ['', ['room'], true]);
  state.slow = undefined;
  answered(state.answer('/kiln-reports'));
  await delay(20);
  assert.equal(tabText(el), '');
});

test('a room that is over doesn’t keep a maintainer from the tab they asked for', async (t) => {
  const page = visit(t, 'inbox?session', server(), seat);
  await page.socket.onclose({ code: 4000 });
  await delay(20);
  assert.deepEqual([page.open(), page.path()], [['inbox'], '/inbox']);
});

test('losing maintainer access takes everything away at once, whoever notices, and offers the sign-in', async (t) => {
  const press = (page, text) => [...page.w.document.querySelectorAll('button')].find((b) => b.textContent === text).click();
  const ways = {
    'the list': ['inbox', (page) => page.el('kilnRefresh').click()],
    'a reply': ['inbox', (page) => press(page, 'Send reply')],
    'the install counts': ['inbox', (page) => page.el('inbox').querySelector('[href="/inbox#installs"]').click()],
    'the agents': ['access', (page) => (page.tab('Sessions'), page.tab('Agent access'))],
    'a revoke': ['access', (page) => press(page, 'Revoke')],
  };
  for (const [what, [at, notice]] of Object.entries(ways))
    for (const [status, inRoom] of [[401, false], [403, true]]) {
      const state = server({ agents: [hex('1')] });
      // The list renews itself when a report expires. That stops too.
      state.rows[3].expires = Date.now() + 500;
      const page = visit(t, at + (inRoom ? '?session' : ''), state, inRoom ? seat : undefined);
      const { el, open, tab, show, w } = page;
      if (inRoom) show({});
      await delay(20);
      tab('Inbox');
      await delay(20);
      el('kilnList').querySelector('.row').click();
      await delay(20);
      const reply = el('kilnView').querySelector('textarea');
      reply.value = 'half a rep';
      reply.dispatchEvent(new w.Event('input'));
      if (at === 'access') tab('Agent access');
      await delay(20);
      assert.ok(tabText(el).includes('Panel 1'), what);
      // Refused once. From then on this browser is offline.
      let refused = 0;
      state.answer = (...ask) => {
        state.calls.push(ask);
        if (refused++) throw new TypeError('offline');
        return new Response(null, { status });
      };
      notice(page);
      await delay(20);
      const gone = () => assert.deepEqual([tabText(el), open(), el('places').hidden, !!el('kilnView').querySelector('textarea')], ['', ['signin'], true, false], what + ' ' + status);
      gone();
      assert.match(el('error').textContent, at === 'inbox' ? /Sign in to open the Kiln inbox/ : /Sign in to see your authorized agents/, what);
      assert.equal(el('notices').hidden, false);
      if (!inRoom) assert.deepEqual([el('account').textContent, el('logout').hidden], ['', true], what);
      const asked = state.calls.length;
      // What the room still says brings nothing back. Only a sign-in does.
      if (inRoom) show({});
      await delay(520);
      gone();
      assert.equal(state.calls.length, asked, what);
      if (!inRoom) continue;
      // The room was let in again, so the sign-in is back. The reply that was cleared isn't.
      state.answer = server().answer;
      await page.socket.onclose({ code: 4001 });
      show({});
      await delay(20);
      assert.deepEqual([open(), el('places').hidden], [[at], false], what);
      tab('Inbox');
      await delay(20);
      el('kilnList').querySelector('.row').click();
      await delay(20);
      assert.equal(el('kilnView').querySelector('textarea').value, '', what);
    }
});

test('a refusal counts even when a newer request is already waiting and then fails', async (t) => {
  const state = server();
  const { el, open } = visit(t, 'inbox', state);
  await delay(20);
  const waiting = [];
  state.answer = () => new Promise((resolve, reject) => waiting.push({ resolve, reject }));
  el('kilnRefresh').click();
  await delay(0);
  el('inbox').querySelector('[href="/inbox"]').click();
  await delay(0);
  assert.equal(waiting.length, 2);
  waiting[0].resolve(new Response(null, { status: 401 }));
  await delay(5);
  waiting[1].reject(new TypeError('offline'));
  await delay(20);
  assert.deepEqual([tabText(el), open()], ['', ['signin']]);
});

test('a room whose sign-in ended stays readable with its draft, without the tabs', async (t) => {
  const state = server();
  const page = visit(t, '?session#' + hex('a'), state);
  const { el, open, show, tab } = page;
  show({});
  tab('Inbox');
  await delay(20);
  tab('Sessions');
  el('message').value = 'half a sen';
  state.answer = () => new Response(null, { status: 401 });
  void page.socket.onclose({ code: 1006 });
  await delay(20);
  assert.deepEqual([open(), el('places').hidden, el('message').value, tabText(el)], [['room'], true, 'half a sen', '']);
  assert.match(el('error').textContent, /sign-in expired. The session is still open. Sign in again/);
});

test('a room that is still connected goes on after the sign-in ended, and keeps saying so', async (t) => {
  const state = server();
  const { el, open, show, tab } = visit(t, '?session#' + hex('a'), state);
  show({});
  tab('Inbox');
  await delay(20);
  state.answer = () => new Response(null, { status: 401 });
  el('kilnRefresh').click();
  await delay(20);
  assert.deepEqual(open(), ['signin']);
  show({ events: [{ seq: 1, at: Date.now(), type: 'chat', channel: 'all', role: 'owner', by: 'Sam', text: 'Still here' }] });
  assert.deepEqual([open(), el('places').hidden], [['signin'], true]);
  assert.match(el('error').textContent, /Sign in to open the Kiln inbox/);
  assert.match(el('feed').textContent, /Still here/);
});

// A sign-out can happen while something else is under way. Whatever was asked before it changes nothing afterwards.
const listed = () => ({ key: hex('d'), frame: 'example', device: 'Hallway', created: Date.now(), expires: Date.now() + 1e6 });
const isOut = ({ el, open }, what) => {
  assert.deepEqual([open(), el('places').hidden, el('account').textContent, tabText(el)], [['signin'], true, '', ''], what);
  assert.ok(!el('directory').querySelector('a, button') && !el('frameFiles').querySelector('a'), what);
};
const refuse = (state, url, status) => {
  const { answer } = state;
  state.answer = (asked, init) => (asked === url ? Response.json({ error: 'No' }, { status }) : answer(asked, init));
};

test('a front page that was still loading doesn’t come back after the sign-in ended', async (t) => {
  for (const late of ['/checks/index.json', '/workspace'])
    for (const how of ['answered', 'failed']) {
      const what = late + ' ' + how;
      const state = server();
      state.rooms = [listed()];
      const { answer } = state;
      const page = visit(t, '', state);
      await delay(20);
      assert.ok(page.el('directory').querySelector('a, button'));
      let finish;
      state.answer = (url, init) =>
        url === late
          ? new Promise((resolve, reject) => (finish = () => (how === 'answered' ? resolve(answer(url, init)) : reject(new TypeError('offline')))))
          : answer(url, init);
      page.el('refresh').click();
      await delay(10);
      refuse(state, '/kiln-reports', 401);
      page.tab('Inbox');
      await delay(20);
      isOut(page, what);
      const said = page.el('error').textContent;
      finish();
      await delay(20);
      isOut(page, what);
      assert.equal(page.el('error').textContent, said, what);
      // Nothing stays switched off for whoever signs in again.
      assert.equal(page.el('refresh').disabled, false, what);
    }
});

test('every request a sign-in pays for notices that it ended, and a refusal about something else doesn’t', async (t) => {
  const press = (page, scope, text) => [...page.el(scope).querySelectorAll('button')].find((b) => b.textContent === text).click();
  const move = async (page) => {
    press(page, 'directory', 'Move');
    await delay(10);
    page.el('sheetBody').querySelector('[role=radio], input[type=radio]').click();
    page.el('sheetActions').querySelector('.primary').click();
  };
  const ways = [
    ['/workspace', (page) => page.el('refresh').click(), [401, 403]],
    ['/rooms', (page) => page.el('create').click(), [401, 403]],
    ['/integrations', (page) => page.el('verifyGitHub').click(), [401, 403]],
    ['/rooms/frame', move, [401]],
  ];
  for (const [url, go, statuses] of ways)
    for (const status of statuses) {
      const state = server();
      state.rooms = [listed()];
      const page = visit(t, '', state);
      await delay(20);
      refuse(state, url, status);
      await go(page);
      await delay(20);
      isOut(page, url + ' ' + status);
      assert.equal(page.el('sheet').hasAttribute('open'), false, url);
      assert.match(page.el('error').textContent, /sign-in expired/, url);
    }
  // This maintainer is signed in. It's only this session that they can't move.
  const state = server();
  state.rooms = [listed()];
  const page = visit(t, '', state);
  await delay(20);
  refuse(state, '/rooms/frame', 403);
  await move(page);
  await delay(20);
  assert.deepEqual([page.open(), page.el('places').hidden], [['start'], false]);
  assert.match(page.el('sheetBody').textContent, /No/);
});

test('a GitHub action that is refused for itself leaves the sign-in alone, and one without a sign-in doesn’t', async (t) => {
  for (const status of [403, 401]) {
    const state = server();
    const { el, open, show, w } = visit(t, '?session#' + hex('a'), state);
    show({});
    await delay(20);
    el('message').value = 'half a sen';
    refuse(state, '/github', status);
    el('ref').value = '#42';
    el('linkForm').dispatchEvent(new w.Event('submit', { cancelable: true }));
    await delay(20);
    assert.deepEqual([open(), el('places').hidden, el('message').value], [['room'], status === 401, 'half a sen']);
    assert.equal(el('feedback').textContent, status === 403 ? 'No' : '');
    assert.match(el('error').textContent, status === 403 ? /^$/ : /sign-in expired. The session is still open/);
  }
});

test('a connection from before the sign-in ended doesn’t bring it back, and a new one does', async (t) => {
  const state = server();
  const { answer } = state;
  const page = visit(t, 'inbox?session', state, seat);
  page.show({});
  await delay(20);
  // The room is connecting again when the sign-in ends.
  void page.socket.onclose({ code: 4001 });
  refuse(state, '/kiln-reports', 401);
  page.el('kilnRefresh').click();
  await delay(20);
  // Every request would be answered again, so only the connection itself can keep the tabs closed.
  state.answer = answer;
  const asked = tabCalls(state.calls).length;
  for (let i = 0; i < 2; i++) {
    page.show({});
    await delay(20);
    assert.deepEqual([page.open(), page.el('places').hidden, tabText(page.el)], [['signin'], true, '']);
  }
  assert.equal(tabCalls(state.calls).length, asked);
  void page.socket.onclose({ code: 4001 });
  page.show({});
  await delay(20);
  assert.deepEqual([page.open(), page.el('places').hidden], [['inbox'], false]);
});

test('an agent’s request goes with the login that saw it, never to the next one', async (t) => {
  const kept = (w) => w.sessionStorage.getItem('gather.approval');
  const again = (value, tab) => (w) => {
    if (value) w.sessionStorage.setItem('gather.approval', value);
    if (tab) w.sessionStorage.setItem('gather.tab', tab);
  };
  const shown = ({ el }) => (el('approval').hidden ? null : el('approval').querySelector('pre').textContent);
  // Nobody was signed in. The request waits for the sign-in on the way to it.
  const before = visit(t, 'access#' + hex('a'), server({ signedIn: false }));
  await delay(20);
  assert.match(before.el('error').textContent, /check the request/);
  const first = visit(t, '', server(), again(kept(before.w), '/access'));
  await delay(20);
  assert.equal(shown(first), codeOf(hex('a')));
  const seen = kept(first.w);
  // Their login ends on this page: gone.
  const state = server();
  const page = visit(t, 'access#' + hex('a'), state);
  await delay(20);
  assert.equal(shown(page), codeOf(hex('a')));
  refuse(state, '/maintainer-access', 401);
  page.tab('Sessions');
  page.tab('Agent access');
  await delay(20);
  assert.deepEqual([page.open(), kept(page.w)], [['signin'], null]);
  assert.match(page.el('error').textContent, /see your authorized agents/);
  // Or before the tab could even show it.
  const slow = server();
  refuse(slow, '/kiln-reports', 401);
  const { answer } = slow;
  slow.answer = (url, init) => (url === '/maintainer-access' ? new Promise(() => {}) : answer(url, init));
  const early = visit(t, 'access#' + hex('a'), slow);
  await delay(20);
  assert.deepEqual([early.open(), kept(early.w)], [['signin'], null]);
  // Or while the page was reloading: gone too.
  const reload = visit(t, 'access', server({ signedIn: false }), again(seen));
  await delay(20);
  assert.equal(kept(reload.w), null);
  // Or somebody else signed in meanwhile, in another window.
  const other = visit(t, 'access', server({ login: 'sam' }), again(seen));
  await delay(20);
  assert.deepEqual([shown(other), kept(other.w), other.open()], [null, null, ['access']]);
  // A reload by the same person still shows it.
  const same = visit(t, 'access', server(), again(seen));
  await delay(20);
  assert.equal(shown(same), codeOf(hex('a')));
});

// Holds the answers that `match` picks until they are let go. Gather already did the work by then, as with a slow network.
const holdBack = (state, match) => {
  const { answer } = state;
  const held = [];
  state.answer = (url, init) => {
    if (!match(url, init)) return answer(url, init);
    const res = answer(url, init);
    return new Promise((done) => held.push((other = res) => done(other)));
  };
  return { held, stop: () => (state.answer = answer) };
};
const requested = ({ el }) => (el('approval').hidden ? null : el('approval').querySelector('pre').textContent);
const pressable = ({ el }) => [...el('approval').querySelectorAll('button'), ...el('agents').querySelectorAll('button')].map((b) => !b.disabled);
const authorizing = (url, init) => url === '/maintainer-access' && init?.method === 'POST';

test('the answer about one agent’s request never touches the next one', async (t) => {
  for (const [what, reply] of [
    ['refused', () => Response.json({}, { status: 409 })],
    ['failed', () => Response.json({}, { status: 500 })],
    ['approved', () => undefined],
  ]) {
    const state = server();
    const page = visit(t, 'access#' + hex('a'), state);
    await delay(20);
    const { held } = holdBack(state, authorizing);
    page.el('approval').querySelector('button').click();
    page.w.location.hash = hex('c');
    await delay(20);
    // Shown, but nothing can be pressed while the first one is on its way.
    assert.equal(requested(page), codeOf(hex('c')), what);
    assert.ok(!pressable(page).includes(true), what);
    held[0](reply());
    await delay(20);
    assert.equal(requested(page), codeOf(hex('c')), what);
    assert.ok(!pressable(page).includes(false), what);
    includes(page.w.sessionStorage.getItem('gather.approval'), hex('c'), what);
    assert.equal(page.el('accessState').firstChild.textContent, 'Signed in as robin', what);
    assert.deepEqual(state.calls.filter(([, body]) => body).map(([, body]) => body.id), [hex('a')]);
  }
});

test('“Don’t authorize” is only offered while it is still true', async (t) => {
  const state = server();
  const page = visit(t, 'access#' + hex('a'), state);
  await delay(20);
  const { held } = holdBack(state, authorizing);
  const [yes, no] = page.el('approval').querySelectorAll('button');
  yes.click();
  assert.deepEqual([yes.disabled, no.disabled], [true, true]);
  no.click();
  assert.equal(requested(page), codeOf(hex('a')));
  // Coming back to the tab draws the buttons again, and they still wait.
  state.agents = [];
  page.tab('Sessions');
  page.tab('Agent access');
  await delay(20);
  assert.equal(requested(page), codeOf(hex('a')));
  assert.ok(!pressable(page).includes(true));
  assert.doesNotMatch(page.el('accessState').textContent, /Not authorized/);
  held[0](Response.json({ login: 'robin', agents: [hex('a')] }));
  await delay(20);
  assert.equal(requested(page), null);
  assert.deepEqual(pressable(page), [true]);
});

test('a request that runs out while it is being authorized waits for Gather’s answer', async (t) => {
  for (const reply of [undefined, () => Promise.reject(new TypeError('offline'))]) {
    const state = server();
    const page = visit(t, 'access', state, (w) =>
      w.sessionStorage.setItem('gather.approval', JSON.stringify([hex('a'), Date.now() + 500, 'robin'])));
    await delay(40);
    const { held } = holdBack(state, authorizing);
    page.el('approval').querySelector('button').click();
    await delay(520);
    assert.doesNotMatch(page.el('accessState').textContent, /expired/);
    held[0](reply?.());
    await delay(20);
    assert.equal(requested(page), null);
    if (reply) assert.match(page.el('accessState').textContent, /Approval expired or unavailable/);
    else includes(page.el('agents').textContent, codeOf(hex('a')));
    assert.equal(page.w.sessionStorage.getItem('gather.approval'), null);
  }
});

test('the end of one agent’s request doesn’t end the one that took its place', async (t) => {
  const state = server();
  const page = visit(t, 'access', state, (w) =>
    w.sessionStorage.setItem('gather.approval', JSON.stringify([hex('a'), Date.now() + 500, 'robin'])));
  await delay(40);
  assert.equal(requested(page), codeOf(hex('a')));
  const { held } = holdBack(state, (url) => url === '/maintainer-access');
  page.w.location.hash = hex('c');
  await delay(520);
  assert.doesNotMatch(page.el('accessState').textContent, /expired/);
  held[0]();
  await delay(20);
  assert.equal(requested(page), codeOf(hex('c')));
});

test('a list of agents from before a revocation never brings the agent back', async (t) => {
  const state = server({ agents: [hex('1'), hex('2')] });
  const page = visit(t, 'access', state);
  await delay(20);
  const { held, stop } = holdBack(state, (url, init) => url === '/maintainer-access' && init?.method === 'GET');
  page.tab('Sessions');
  page.tab('Agent access');
  await delay(20);
  stop();
  const codes = () => [...page.el('agents').querySelectorAll('pre')].map((p) => p.textContent);
  page.el('agents').querySelector('.agents button').click();
  await delay(20);
  assert.deepEqual(codes(), [codeOf(hex('2'))]);
  held[0]();
  await delay(20);
  assert.deepEqual(codes(), [codeOf(hex('2'))]);
});

test('a link that arrives during a sign-in belongs to it, also before the tab could show it', async (t) => {
  const state = server();
  const page = visit(t, 'access', state);
  await delay(20);
  refuse(state, '/maintainer-access', 401);
  page.w.location.hash = hex('a');
  await delay(20);
  assert.deepEqual([page.open(), page.w.sessionStorage.getItem('gather.approval')], [['signin'], null]);
  assert.match(page.el('error').textContent, /see your authorized agents/);
});

test('a report that goes away doesn’t stop somebody on the way to something else', async (t) => {
  const panel = (el) => el('kilnView').querySelector('h1')?.textContent;
  for (const why of ['expired', 'deleted']) {
    const state = server();
    if (why === 'expired') state.rows[0].expires = Date.now() + 500;
    const { el, tab } = visit(t, 'inbox', state);
    await delay(20);
    const [first, second] = el('kilnList').querySelectorAll('.row');
    first.click();
    await delay(20);
    assert.equal(panel(el), 'Panel 1');
    const { held } = holdBack(state, (url) => url === '/kiln-reports/' + state.rows[1].id);
    second.click();
    if (why === 'deleted') {
      state.rows.shift();
      tab('Sessions');
      tab('Inbox');
    }
    await delay(why === 'expired' ? 520 : 20);
    assert.equal(panel(el), 'Kiln reports', why);
    assert.match(el('kilnState').textContent, /expired or was deleted/, why);
    held.at(-1)();
    await delay(20);
    assert.deepEqual([panel(el), el('kilnState').textContent], ['Panel 2', ''], why);
  }
  // An answer about the report that went away doesn’t bring it back, not even for a moment.
  const late = server();
  const page = visit(t, 'inbox', late);
  await delay(20);
  page.el('kilnList').querySelector('.row').click();
  await delay(20);
  const reply = holdBack(late, (url, init) => init?.method === 'POST');
  page.el('kilnView').querySelector('textarea').value = 'Try again';
  [...page.el('kilnView').querySelectorAll('button')].find((b) => b.textContent === 'Send reply').click();
  late.rows.shift();
  page.tab('Sessions');
  page.tab('Inbox');
  await delay(20);
  assert.equal(panel(page.el), 'Kiln reports');
  const seen = [];
  new page.w.MutationObserver(() => seen.push(panel(page.el))).observe(page.el('kilnView'), { childList: true });
  reply.held[0]();
  await delay(20);
  assert.deepEqual([seen, panel(page.el)], [[], 'Kiln reports']);
  // “All reports” still means that nothing opens any more.
  const state = server();
  const { el } = visit(t, 'inbox', state);
  await delay(20);
  el('kilnList').querySelector('.row').click();
  await delay(20);
  const { held } = holdBack(state, (url) => url === '/kiln-reports/' + state.rows[1].id);
  el('kilnList').querySelectorAll('.row')[1].click();
  el('kilnView').querySelector('.back').click();
  held[0]();
  await delay(20);
  assert.equal(panel(el), 'Kiln reports');
});

test('the install counts still arrive when the report that was open goes away meanwhile', async (t) => {
  const state = server();
  const { el } = visit(t, 'inbox', state);
  await delay(20);
  el('kilnList').querySelector('.row').click();
  await delay(20);
  const { held } = holdBack(state, (url) => url === '/kiln-stats');
  el('inbox').querySelector('[href="/inbox#installs"]').click();
  state.rows.shift();
  // The front page asks for the list again.
  el('refresh').click();
  await delay(20);
  held[0]();
  await delay(20);
  assert.doesNotMatch(el('kilnState').textContent, /Loading/);
  assert.ok(el('kilnView').firstChild);
});

test('a room’s update leaves the parts of the open tab alone', async (t) => {
  const state = server();
  const { answer } = state;
  const tried = { result: 'success', frame: 'panel', firmware: '4.10.0', duration: 2, count: 3 };
  state.answer = (url, init) => (url === '/kiln-stats' ? Response.json(lists([tried])) : answer(url, init));
  const { el, show } = visit(t, 'inbox?session#installs', state, seat);
  show({});
  await delay(20);
  const part = el('kilnView').querySelector('section');
  assert.match(part.textContent, /By frame/);
  show({});
  assert.deepEqual([part.isConnected, part.hidden], [true, false]);
});

test('a report the owner deleted meanwhile is gone as soon as the list says so', async (t) => {
  for (const back of ['Inbox', 'installs', 'refresh']) {
    const state = server();
    const { el, tab } = visit(t, 'inbox', state);
    await delay(20);
    el('kilnList').querySelectorAll('.row')[1].click();
    await delay(20);
    assert.match(el('kilnView').textContent, /Panel 2/);
    if (back === 'installs') el('inbox').querySelector('[href="/inbox#installs"]').click();
    else tab('Sessions');
    await delay(20);
    state.rows.splice(1, 1);
    if (back === 'refresh') {
      // The front page asks for the list again too, and the tab is still in the background.
      el('refresh').click();
      await delay(20);
      assert.doesNotMatch(tabText(el), /Panel 2/, back);
      assert.equal(el('kilnView').querySelector('textarea'), null);
    }
    if (back === 'installs') el('inbox').querySelector('[href="/inbox"]').click();
    else tab('Inbox');
    await delay(20);
    assert.doesNotMatch(tabText(el), /Panel 2/, back);
    assert.equal(el('kilnView').querySelector('textarea'), null, back);
    assert.match(el('kilnState').textContent, /expired or was deleted/, back);
  }
});

test('a reload keeps an agent’s request in this tab until it is answered or over', async (t) => {
  const kept = (w) => w.sessionStorage.getItem('gather.approval');
  const again = (from) => (w) => w.sessionStorage.setItem('gather.approval', from);
  const shown = ({ el }) => (el('approval').hidden ? null : el('approval').querySelector('pre').textContent);
  const press = (page, text) => [...page.el('approval').querySelectorAll('button')].find((b) => b.textContent === text).click();
  const first = visit(t, 'access#' + hex('a'), server());
  await delay(20);
  const value = kept(first.w);
  assert.equal(shown(first), codeOf(hex('a')));
  for (const [button, posts] of [['Authorize as maintainer', 1], ['Don’t authorize', 0]]) {
    const state = server();
    const page = visit(t, 'access', state, again(value));
    await delay(20);
    // Shown again, never in the address, and nothing is approved by it.
    assert.deepEqual([shown(page), page.path(), state.calls.filter(([, body]) => body)], [codeOf(hex('a')), '/access', []]);
    press(page, button);
    await delay(20);
    assert.deepEqual([shown(page), kept(page.w), state.calls.filter(([, body]) => body).length], [null, null, posts]);
    page.tab('Sessions');
    page.tab('Agent access');
    await delay(20);
    assert.equal(shown(page), null);
  }
  // Gather says it is over: gone. No answer at all: it may still be good.
  for (const [answer, left] of [[() => Response.json({}, { status: 409 }), null], [() => Promise.reject(new TypeError('offline')), codeOf(hex('a'))]]) {
    const state = server();
    const page = visit(t, 'access', state, again(value));
    await delay(20);
    state.answer = answer;
    press(page, 'Authorize as maintainer');
    await delay(20);
    assert.deepEqual([shown(page), !!kept(page.w)], [left, !!left]);
    assert.match(page.el('accessState').textContent, /Approval expired or unavailable/);
  }
  // A browser that stores nothing still shows it.
  const plain = visit(t, 'access#' + hex('a'), server(), (w) => Object.defineProperty(w, 'sessionStorage', { get() { throw Error('off'); } }));
  await delay(40);
  assert.equal(shown(plain), codeOf(hex('a')));
  // Coming in at the front page is not a reload of the request.
  const front = visit(t, '', server(), again(value));
  await delay(20);
  assert.deepEqual(front.open(), ['start']);
  // Five minutes after it was opened it is over, on screen or not.
  const [id, until, by] = JSON.parse(value);
  assert.ok(until > Date.now() + 290_000 && until <= Date.now() + 300_000);
  const late = visit(t, 'access', server(), again(JSON.stringify([id, Date.now() - 1, by])));
  await delay(20);
  assert.deepEqual([shown(late), kept(late.w)], [null, null]);
  const ending = visit(t, 'access', server(), again(JSON.stringify([id, Date.now() + 500, by])));
  await delay(30);
  assert.equal(shown(ending), codeOf(id));
  await delay(520);
  assert.deepEqual([shown(ending), kept(ending.w)], [null, null]);
  assert.match(ending.el('accessState').textContent, /request has expired/);
});

test('a dialog of the room closes when the browser goes back to another tab', async (t) => {
  const { el, open, show, tab, w } = visit(t, '?session#' + hex('a'), server());
  show({});
  tab('Inbox');
  await delay(20);
  tab('Sessions');
  el('rename').click();
  assert.ok(el('sheet').hasAttribute('open'));
  w.history.back();
  await delay(30);
  assert.deepEqual([open(), el('sheet').hasAttribute('open')], [['inbox'], false]);
});

test('a room behind another tab loads no pictures, and frees them with their files', async (t) => {
  const state = server();
  const bytes = new Uint8Array(4);
  const { answer } = state;
  state.answer = (url, init) => {
    if (!url.includes('/artifacts/')) return answer(url, init);
    state.calls.push([url]);
    return new Response(bytes, { status: 206, headers: { 'Content-Range': 'bytes 0-3/4', 'X-SHA256': 'f'.repeat(64) } });
  };
  const urls = new Set();
  let made = 0;
  const page = visit(t, '?session#' + hex('a'), state, (w) => {
    w.URL.createObjectURL = () => (urls.add('blob:' + ++made), 'blob:' + made);
    w.URL.revokeObjectURL = (url) => urls.delete(url);
    Object.assign(w, { Response, Blob, ReadableStream });
  });
  const { el, show, tab, tell } = page;
  const picture = (n) => ({ id: 'file' + n, name: n + '.png', size: 4, image: true, role: 'owner', by: 'Sam', at: Date.now() });
  const shared = (n) => ({ seq: n, at: Date.now(), type: 'shared', requestId: 'file' + n, title: n + '.png', role: 'owner', by: 'Sam' });
  const update = (...n) => show({ files: n.map(picture), events: [1, 2].map(shared) });
  const loads = () => state.calls.filter(([url]) => url.includes('/artifacts/')).length;
  update(1);
  await delay(20);
  assert.deepEqual([loads(), urls.size], [1, 1]);
  tab('Inbox');
  await delay(20);
  update(1, 2);
  await delay(20);
  assert.deepEqual([loads(), urls.size], [1, 1]);
  tab('Sessions');
  await delay(20);
  assert.deepEqual([loads(), urls.size], [2, 2]);
  assert.ok([...el('feed').querySelectorAll('[data-thumb]')].every((img) => urls.has(img.src)));
  update(2);
  assert.equal(urls.size, 1);
  tell({ ended: true });
  assert.equal(urls.size, 0);
});

test('an owner’s room never shows the tabs, whatever the address says', async (t) => {
  // A maintainer who tries the owner's link in their own browser is still signed in.
  for (const [role, signedIn] of [['owner', false], ['observer', false], ['owner', true]]) {
    const state = server({ signedIn });
    let answered;
    state.slow = new Promise((done) => (answered = done));
    const { el, open, path, show } = visit(t, 'inbox?session', state, (w) => w.sessionStorage.setItem('gather.room', hex('a')));
    await delay(20);
    // The room says who this is while the inbox is still being asked.
    show({ role, you: 'Sam', observers: { chat: true } });
    answered(state.answer('/kiln-reports'));
    await delay(20);
    assert.ok(el('places').hidden);
    assert.deepEqual([open(), path()], [['room'], '/?session']);
  }
});
