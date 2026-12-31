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
  const asked = [];
  const seat = (key, days) => [key.slice(0, 24), { key, name: 'Seat ' + key[0], at: at(days) }];
  w.localStorage.setItem('gather.seats', JSON.stringify(Object.fromEntries([seat(open, 20), seat(over, 9), seat(old, 90), seat(moved, 3)])));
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
  // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own page script in a test DOM
  w.eval(app());
  const el = (id) => w.document.getElementById(id);
  const mirror = { id: 'mirror', name: 'Example Mirror', status: 'alpha' };
  for (const [names, heading, crumb, sentence] of [
    [{ typed: 'Bathroom mirror' }, 'Bathroom mirror', 'Example Mirror', /“Bathroom mirror” keeps its name, people/],
    [{ typed: 'Bathroom mirror', title: 'First look' }, 'First look', 'Example Mirror', /“First look” keeps its name/],
    [{}, 'Example Mirror', 'Session', /^The session keeps its people, messages and files\./],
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
    assert.match(el('feed').textContent, new RegExp(own + ' shared log.txt'));
    assert.match(el('feed').textContent, new RegExp('Request · ' + own));
    const people = [...el('roster').children].map((row) => [
      row.querySelector('b').textContent, row.querySelector('small').textContent, !!row.querySelector('.bot'),
    ]);
    assert.deepEqual(people, [
      [me ? 'You' : 'robin', 'Maintainer', false], [own, 'Agent', true], [me ? 'Sam (agent)' : 'You', 'Panel owner', false],
    ]);
    w.document.querySelector('[data-tab=files]').click();
    assert.match(el('feed').textContent, new RegExp('From ' + own));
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
