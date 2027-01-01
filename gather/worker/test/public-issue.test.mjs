// Public issues about reports, with the real Worker and storage and a pretend GitHub. Nothing here reaches the network.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { createVerify, generateKeyPairSync, randomBytes } from 'node:crypto';
import { start } from './raw.mjs';
import { issueText, labels, problemOf, publicFacts } from '../public/public-issue.mjs';
import { errors } from '../public/install-stats.mjs';
import { frames, reportWords } from '../src/local-catalog.mjs';

const kiln = 'http://127.0.0.1:5174';
const minute = 60_000,
  hour = 60 * minute,
  day = 24 * hour;
const workers = [];
after(() => Promise.all(workers.map((mf) => mf.dispose())));
const pair = generateKeyPairSync('rsa', { modulusLength: 2048 });
const pem = { old: pair.privateKey.export({ type: 'pkcs1', format: 'pem' }), now: pair.privateKey.export({ type: 'pkcs8', format: 'pem' }) };
const names = Object.fromEntries(frames.map((f) => [f.id, f.name]));
const importObject = "import { DurableObject } from 'cloudflare:workers';";
const stopped = { frame: 'shelly-wall-display-xl', check: 'connectStopped', copy: 'none', stop: { reason: 'usbSilent', step: 'read', try: 4, system: 'windows', kiln: '202612301942-c52a8e6' } };
/** All that a person can put in a report. None of it may ever be seen by GitHub. */
const typed = { note: 'STRANGER note', contact: 'stranger@example.com', where: 'STRANGER where', browser: 'STRANGER browser', excerpt: { reviewed: true, text: 'STRANGER log' }, device: { model: 'STRANGER model', rom: 'STRANGER rom', os: 'custom', android: '13' } };
/** Far ahead, so only the test rings the alarm: the storage's own one would wait for years. */
const base = Date.UTC(2035, 0, 1, 12);

async function setup({ bindings = {}, hear, github } = {}) {
  const issues = new Map(),
    calls = [];
  let ahead = base - Date.now();
  const now = () => Date.now() + ahead;
  const s = await start(
    {
      'inbox.mjs': [
        [importObject, importObject + 'globalThis.realNow ??= Date.now; Date.now = () => globalThis.realNow() + (globalThis.ahead ?? 0);\n'],
        ['  async alarm() {', '  async ring() { await this.alarm(); }\n  async peek(query) { return this.sql.exec(query).toArray(); }\n  async alarm() {'],
      ],
      'index.mjs': [
        [
          '    const url = new URL(req.url);',
          `    const url = new URL(req.url);
    if (url.pathname === '/test') {
      const { ahead, call, args = [] } = await req.json();
      globalThis.ahead = ahead;
      return Response.json((await env.KILN_INBOX.get(env.KILN_INBOX.idFromName('private-v1'))[call](...args)) ?? null);
    }`,
        ],
      ],
      'handoff.mjs': [["const user = await principal(req, env);", "const user = { ...(await principal(req, env)), delegated: req.headers.get('X-Test-Agent') ?? undefined };"]],
    },
    {
      bindings: { LOCAL_DEMO: '1', PUBLIC_ISSUES: 'on', REPORTS_APP_ID: '12', REPORTS_APP_INSTALLATION_ID: '34', REPORTS_APP_PRIVATE_KEY: pem.old, ...bindings },
      ...(hear && { handleRuntimeStdio: hear }),
      outboundService: async (req) => {
        const { origin, pathname, searchParams } = new URL(req.url);
        assert.equal(origin, 'https://api.github.com');
        const data = req.method === 'GET' ? undefined : await req.json();
        const auth = req.headers.get('Authorization').slice(7);
        if (pathname === '/app/installations/34/access_tokens') {
          const [head, claims, sign] = auth.split('.');
          assert.ok(createVerify('RSA-SHA256').update(head + '.' + claims).verify(pair.publicKey, sign, 'base64url'));
          const { iss, iat, exp } = JSON.parse(Buffer.from(claims, 'base64url'));
          assert.ok(iss === '12' && exp - iat <= 600);
          assert.deepEqual(data, { repositories: ['glassworks'], permissions: { issues: 'write' } });
          return Response.json({ token: 'short-lived', expires_at: new Date(now() + hour).toISOString() }, { status: 201 });
        }
        assert.equal(auth, 'short-lived');
        const [start, number, ...rest] = pathname.split('/issues').flatMap((part, n) => (n ? part.split('/').filter(Boolean) : part));
        assert.ok(start === '/repos/GlassworksHQ/glassworks' && !rest.length && /^\d*$/.test(number ?? ''));
        const call = { method: req.method, number: Number(number) || undefined, data };
        calls.push(call);
        const said = await github?.(call, () => {
          const n = 100 + issues.size;
          issues.set(n, { number: n, state: 'open', user: { type: 'Bot' }, created_at: new Date(now()).toISOString(), ...data });
          return issues.get(n);
        });
        if (said) return said;
        if (req.method === 'POST') {
          const n = 100 + issues.size;
          issues.set(n, { number: n, state: 'open', user: { type: 'Bot' }, created_at: new Date(now()).toISOString(), ...data });
          return Response.json(issues.get(n), { status: 201 });
        }
        if (!number) {
          assert.equal(searchParams.get('labels'), 'kiln report');
          // As GitHub: page by page, the newest first.
          assert.deepEqual([searchParams.get('sort'), searchParams.get('direction'), searchParams.get('state')], ['created', 'desc', 'all']);
          const [page, size] = [Number(searchParams.get('page')), Number(searchParams.get('per_page'))];
          return Response.json([...issues.values()].reverse().slice((page - 1) * size, page * size));
        }
        const issue = issues.get(Number(number));
        if (req.method === 'PATCH') Object.assign(issue, data);
        return issue ? Response.json(issue) : new Response('{}', { status: 404 });
      },
    },
  );
  workers.push(s.mf);
  const testing = async (call, ...args) => (await s.mf.dispatchFetch(s.origin + '/test', { method: 'POST', body: JSON.stringify({ ahead, call, args }) })).json();
  await testing('ring');
  const send = (path, headers, body) =>
    s.mf.dispatchFetch(s.origin + path, { method: body ? 'POST' : 'GET', headers: { ...headers, ...(body && { 'Content-Type': 'application/json' }) }, body: body && JSON.stringify(body) });
  return {
    issues,
    calls,
    send,
    now,
    peek: (query) => testing('peek', query),
    team: (path = '', body, more) => send('/kiln-reports' + path, { origin: s.origin, 'X-Gather': 'inbox', ...more }, body),
    offers: async () => (await send('/kiln-reports/offers', { origin: kiln })).json(),
    /** Without a time, as long as a new issue waits for its report to be deleted again. */
    async later(ms = minute) {
      ahead += ms;
      await testing('ring');
    },
    async report(facts = stopped, more = { public: true }) {
      const headers = { origin: kiln, Authorization: 'Bearer ' + randomBytes(32).toString('hex') };
      const owner = (body) => send('/kiln-reports/mine', headers, body);
      const first = await ok(owner({ op: 'create', facts, keep: 'month', ...more }));
      return { ...first, owner, issue: async () => (await ok(owner())).issue };
    },
  };
}
async function ok(r) {
  const response = await r;
  assert.ok(response.ok, 'Expected success, got ' + response.status);
  return response.json();
}
const of = (calls, method) => calls.filter((c) => c.method === method);
const kilnOf = (build) => ({ ...stopped, stop: { ...stopped.stop, kiln: build } });

test('a known failure opens one short issue, with fixed facts and none of the person’s words', async () => {
  const s = await setup();
  const r = await s.report({ ...stopped, ...typed });
  assert.deepEqual(await r.issue(), { state: 'waits' });
  await s.later();
  assert.equal(s.issues.size, 1);
  const { title, body, labels: given } = s.issues.get(100);
  assert.equal(title, 'Shelly Wall Display XL: No answer over USB');
  assert.deepEqual(given, labels);
  assert.equal(
    body,
    [
      '### What happened', reportWords['diagnosis.check.connectStopped'], 'First read: No answer over USB (`usbSilent`)', '',
      '### Facts', 'Device: Shelly Wall Display XL', 'Kiln: 202612301942-c52a8e6', '',
      '### Reports', '1 so far, the last on January 1, 2035', 'Private details: Gather report `' + r.reference + '`', '',
      'Opened automatically, with fixed facts only. Glassworks maintainers and coding agents they authorize can open the private details.',
    ].join('\n'),
  );
  assert.doesNotMatch(JSON.stringify(s.calls), /stranger|windows|tries|custom|"13"/i);
  assert.ok(!JSON.stringify(s.calls).includes(r.id));
  assert.deepEqual(await r.issue(), { state: 'open', number: 100 });
  // What Kiln showed is the same text.
  const facts = publicFacts({ ...stopped, ...typed });
  assert.deepEqual(issueText(facts, { names, words: reportWords, last: s.now(), references: [r.reference] }), { title, body });
});

test('off, or without the person having seen it, nothing is public, and the report arrives all the same', async () => {
  const off = await setup({ bindings: { PUBLIC_ISSUES: 'off' } });
  assert.equal((await off.offers()).issues, undefined);
  const r = await off.report();
  const on = await setup();
  assert.equal((await on.offers()).issues, true);
  const old = await on.report(stopped, {});
  for (const s of [off, on]) {
    await s.later();
    await s.later(day);
    assert.deepEqual(s.calls, []);
    assert.equal((await ok(s.team()))[0].issue, undefined);
  }
  for (const [s, one] of [[off, r], [on, old]]) {
    assert.equal(await one.issue(), undefined);
    assert.equal((await s.team('/' + one.id, { op: 'issue' })).status, 409);
  }
  for (const say of [false, 'yes', 1]) await assert.rejects(on.report(stopped, { public: say }), /got 400/);
  for (const missing of ['REPORTS_APP_ID', 'REPORTS_APP_INSTALLATION_ID', 'REPORTS_APP_PRIVATE_KEY']) assert.equal((await (await setup({ bindings: { [missing]: '' } })).offers()).issues, undefined, missing);
});

test('reports of the same problem share it. Its count is written once an hour, without a comment', async () => {
  const s = await setup();
  const all = await Promise.all([s.report(), s.report(), s.report()]);
  await s.later();
  assert.deepEqual([of(s.calls, 'POST').length, s.issues.get(100).body.match(/\d so far/)[0]], [1, '3 so far']);
  for (let n = 0; n < 4; n++) {
    all.push(await s.report());
    await s.later(10 * minute);
  }
  assert.equal(of(s.calls, 'PATCH').length, 0);
  await s.later(30 * minute);
  assert.equal(of(s.calls, 'PATCH').length, 1);
  const { body } = s.issues.get(100);
  assert.ok(body.includes('7 so far') && all.every((r) => body.includes('`' + r.reference + '`')));
  assert.ok(s.calls.every((c) => c.method !== 'POST' || c.data.title));
  // Another step, device or code is another problem.
  await s.report({ ...stopped, stop: { ...stopped.stop, reason: 'usbGarbled' } });
  await s.report({ ...stopped, frame: 'shelly-wall-display-x1i' });
  await s.later();
  assert.equal(s.issues.size, 3);
});

test('what has no known cause, or is mostly somebody’s own setup, waits for a maintainer, and never for an agent', async () => {
  const s = await setup();
  const list = [
    await s.report({ ...stopped, stop: { ...stopped.stop, reason: 'usbClaimed' } }),
    await s.report({ ...stopped, stop: { reason: 'other' } }),
    await s.report({ frame: 'generic-android', check: 'problem', copy: 'none', summary: 'connection', ...typed }),
    await s.report({ frame: 'kiln', check: 'problem', copy: 'none', ...typed, device: undefined }),
  ];
  await s.later();
  await s.later(day);
  assert.deepEqual(s.calls, []);
  assert.equal(await list[2].issue(), undefined, 'nothing to tell its owner yet');
  const seen = await ok(s.team('/' + list[2].id));
  assert.deepEqual([seen.issue.state, seen.issueText.title], ['can', 'Generic Android: a reported problem']);
  assert.equal((await s.team('/' + list[2].id, { op: 'issue' }, { 'X-Test-Agent': 'x' })).status, 403);
  await ok(s.team('/' + list[2].id, { op: 'issue' }));
  await ok(s.team('/' + list[3].id, { op: 'issue' }));
  await s.later();
  assert.deepEqual([...s.issues.values()].map((i) => i.title), ['Generic Android: a reported problem', 'Kiln: a reported problem']);
  assert.ok(s.issues.get(100).body.includes('Device: Generic Android, model not in our list') && s.issues.get(100).body.includes('Kiln couldn’t connect to the device.') && s.issues.get(100).body.includes('Opened by a maintainer'));
  assert.doesNotMatch(JSON.stringify(s.calls), /stranger/i);
  assert.equal((await s.team('/' + list[2].id, { op: 'issue' })).status, 409, 'it has one');
  // A good result has nothing to fix.
  const good = await s.report({ frame: 'generic-android', check: 'works', copy: 'none', device: typed.device });
  assert.equal((await ok(s.team('/' + good.id))).issue, undefined);
});

test('at most three new ones an hour and ten a day. The others wait their turn, and a maintainer doesn’t', async () => {
  const s = await setup();
  const reasons = Object.keys(errors).filter((reason) => publicFacts({ ...stopped, stop: { reason } }).automatic).slice(0, 14);
  const all = [];
  for (const reason of reasons) all.push(await s.report({ ...stopped, stop: { reason } }));
  await s.later();
  await s.later();
  await s.later();
  assert.equal(s.issues.size, 3);
  await s.later(30 * minute);
  assert.equal(s.issues.size, 3);
  const last = all.at(-1);
  assert.deepEqual(await last.issue(), { state: 'waits' });
  await ok(s.team('/' + last.id, { op: 'issue' }));
  await s.later();
  assert.equal(s.issues.size, 4);
  for (let n = 0; n < 12; n++) await s.later(hour);
  assert.equal(s.issues.size, 10);
  for (let n = 0; n < 20; n++) await s.later(hour);
  assert.equal(s.issues.size, 14);
});

test('when GitHub is down the report is there, and the issue comes later, once', async () => {
  let log = '',
    down = true;
  const s = await setup({ github: () => down && new Response('{"message":"STRANGER"}', { status: 502 }), hear: (...streams) => streams.forEach((stream) => stream.on('data', (data) => (log += data))) });
  const r = await s.report({ ...stopped, ...typed });
  await s.later();
  assert.deepEqual(await r.issue(), { state: 'waits', down: true });
  for (const wait of [minute, 5 * minute, 30 * minute]) await s.later(wait);
  const tries = s.calls.length;
  await s.later(hour);
  assert.equal(s.calls.length, tries, 'then only every six hours');
  down = false;
  await s.later(6 * hour);
  assert.equal(s.issues.size, 1);
  assert.match(log, /Public issue GitHub answers 502/);
  assert.doesNotMatch(log, /stranger|K-|short-lived|PRIVATE/i);
});

test('an issue whose answer got lost is found again, not opened twice', async () => {
  let lose = true;
  const s = await setup({
    github: ({ method }, open) => {
      if (method !== 'POST' || !lose) return;
      lose = false;
      open();
      return new Response('', { status: 504 });
    },
  });
  const r = await s.report();
  await s.later();
  assert.equal(s.issues.size, 1);
  await s.later(2 * minute);
  assert.equal(of(s.calls, 'POST').length, 1);
  assert.deepEqual(await r.issue(), { state: 'open', number: 100 });
  // And it goes on with it.
  await s.report();
  await s.later(hour);
  await s.later(hour);
  assert.match(s.issues.get(100).body, /2 so far/);
});

test('a report that is deleted before it opens has none, and afterward the issue says it’s gone', async () => {
  const s = await setup();
  const early = await s.report();
  assert.equal((await early.owner({ op: 'delete' })).status, 204);
  await s.later();
  await s.later(day);
  assert.deepEqual(s.calls, []);
  const r = await s.report();
  await s.later();
  const at = s.now();
  await s.later(2 * hour);
  await r.owner({ op: 'delete' });
  await s.later();
  const { body } = s.issues.get(100);
  assert.ok(body.includes('The private details are gone. They\'re deleted after a month without activity.') && !body.includes(r.reference));
  const gone = await s.team('/' + r.reference);
  const said = await gone.json();
  assert.deepEqual([gone.status, said.issue, said.gone >= at], [410, 100, true]);
  // Once it's closed nothing of the report is left.
  Object.assign(s.issues.get(100), { state: 'closed', state_reason: 'completed', closed_at: new Date(s.now()).toISOString() });
  await s.later(8 * day);
  assert.equal((await s.team('/' + r.reference)).status, 404);
  assert.deepEqual([await s.peek('SELECT * FROM listed'), await s.peek('SELECT * FROM issues')], [[], []]);
});

test('closed as fixed: only a Kiln from after that opens a new one, which names the old', async () => {
  const s = await setup();
  const r = await s.report();
  await s.later();
  Object.assign(s.issues.get(100), { state: 'closed', state_reason: 'completed', closed_at: new Date(s.now() + hour).toISOString() });
  await s.later(7 * hour);
  assert.deepEqual(await r.issue(), { state: 'completed', number: 100 });
  assert.equal((await ok(s.team()))[0].issue.state, 'completed');
  await s.report(kilnOf('203501010900-c52a8e6'));
  await s.later(2 * hour);
  assert.equal(s.issues.size, 1);
  const late = await s.report(kilnOf('203501011800-aaaaaaa'));
  await s.later(2 * hour);
  await s.later();
  assert.equal(s.issues.size, 2);
  const { body } = s.issues.get(101);
  assert.ok(body.includes('Reported again after #100 was closed as fixed.') && body.includes('Kiln: 203501011800-aaaaaaa') && body.includes(late.reference));
});

test('a made-up Kiln from the future reopens nothing, and isn’t named', async () => {
  const s = await setup();
  await s.report();
  await s.later();
  Object.assign(s.issues.get(100), { state: 'closed', state_reason: 'completed', closed_at: new Date(s.now() + hour).toISOString() });
  await s.later(7 * hour);
  const made = { ...kilnOf('209901010900-c52a8e6') };
  for (let n = 0; n < 2; n++) {
    await s.report(made);
    await s.later(7 * hour);
    await s.later();
  }
  assert.equal(s.issues.size, 1);
  await s.report({ ...made, frame: 'shelly-wall-display-x1i' });
  await s.later();
  assert.equal(s.issues.size, 2);
  assert.doesNotMatch(s.issues.get(101).body, /2099|Kiln: /);
});

test('closed as not planned: no new one, whatever comes', async () => {
  const s = await setup();
  await s.report();
  await s.later();
  Object.assign(s.issues.get(100), { state: 'closed', state_reason: 'not_planned', closed_at: new Date(s.now()).toISOString() });
  await s.later(7 * hour);
  const r = await s.report(kilnOf('203501012300-aaaaaaa'));
  await s.later(7 * hour);
  assert.equal(s.issues.size, 1);
  assert.deepEqual(await r.issue(), { state: 'ended', number: 100 });
});

test('a text that didn’t arrive, or whose answer got lost, stays ours, and the next try puts it right', async () => {
  for (const [arrives, changed] of [[false, true], [true, true], [false, false], [true, false]]) {
    let lose = true;
    const s = await setup({
      github: ({ method, number, data }) => {
        if (method !== 'PATCH' || !lose) return;
        lose = false;
        if (arrives) Object.assign(s.issues.get(number), data);
        return new Response('', { status: 502 });
      },
    });
    const r = await s.report(),
      other = await s.report();
    await s.later();
    await s.later(2 * hour);
    await s.report();
    await s.later();
    assert.deepEqual([lose, s.issues.get(100).body.includes('3 so far')], [false, arrives]);
    // Deleted after the try that failed: its short name goes with the next one, at once. Without any change the same text
    // is written again, if it isn't there.
    if (changed) await r.owner({ op: 'delete' });
    await s.later(changed ? minute : 7 * hour);
    const { body } = s.issues.get(100);
    assert.deepEqual([body.includes('3 so far'), body.includes(r.reference), body.includes(other.reference)], [true, !changed, true]);
    assert.equal(of(s.calls, 'PATCH').length, arrives && !changed ? 1 : 2);
    // And from then on a person's edit is one.
    s.issues.get(100).body += '\n\nMine.';
    await s.report();
    await s.later(2 * hour);
    await s.later(7 * hour);
    assert.match(s.issues.get(100).body, /3 so far[\s\S]*Mine\.$/);
  }
});

test('a report that is deleted while its issue is written goes from it an hour later', async () => {
  let during;
  const s = await setup({ github: async ({ method }) => { if (method === 'PATCH') await during?.(); } });
  const r = await s.report();
  await s.later();
  await s.later(2 * hour);
  await s.report();
  during = async () => {
    during = undefined;
    assert.equal((await r.owner({ op: 'delete' })).status, 204);
  };
  await s.later();
  assert.deepEqual([during, s.issues.get(100).body.includes(r.reference)], [undefined, true]);
  await s.later(hour);
  assert.ok(!s.issues.get(100).body.includes(r.reference));
});

const closed = (s, n, more = {}) => Object.assign(s.issues.get(n), { state: 'closed', state_reason: 'completed', closed_at: new Date(s.now()).toISOString(), ...more });
const newer = kilnOf('203501011800-aaaaaaa');
/** The issue was closed as fixed, and a report with a Kiln from after that opened the next one. */
async function again(s, ...first) {
  for (const facts of first) await s.report(facts);
  await s.later();
  closed(s, 100);
  await s.later(7 * hour);
  const fresh = await s.report(newer);
  await s.later(2 * hour);
  await s.later();
  return fresh;
}

test('a deleted report leaves its issue, also when somebody edited or closed it, and nothing else in it changes', async () => {
  for (const [name, change] of Object.entries({
    edited: (issue, body) => (issue.body = body),
    'closed as fixed': (issue, body, s) => closed(s, 100) && (issue.body = body),
    'closed without a fix': (issue, body, s) => closed(s, 100, { state_reason: 'not_planned' }) && (issue.body = body),
  })) {
    const s = await setup();
    const [r, other] = [await s.report(), await s.report()];
    await s.later();
    const issue = s.issues.get(100);
    const mine = `\r\n\r\n  I think ${r.reference} is like #7.  \r\n${r.reference}X and x${r.reference} are something else, (${r.reference}).\t\r\n`;
    const body = issue.body.replaceAll('\n', '\r\n') + mine;
    change(issue, body, s);
    await s.later(7 * hour);
    assert.equal(issue.body, body, name);
    await r.owner({ op: 'delete' });
    await s.later();
    const want = body.replace('`' + r.reference + '`', '`deleted`').replace(`think ${r.reference} `, 'think deleted ').replace(`(${r.reference})`, '(deleted)');
    assert.equal(issue.body, want, name);
    assert.ok(issue.body.includes('`' + other.reference + '`'));
    const writes = of(s.calls, 'PATCH').length;
    // Once is enough, and the last one goes too.
    await s.later(7 * hour);
    assert.equal(of(s.calls, 'PATCH').length, writes, name);
    await other.owner({ op: 'delete' });
    await s.later();
    assert.ok(!issue.body.includes(other.reference), name);
    assert.deepEqual(await s.peek('SELECT * FROM mentions'), [], name);
  }
});

test('an issue that is only closed stays ours when it opens again', async () => {
  const s = await setup();
  const [r] = [await s.report(), await s.report()];
  await s.later();
  closed(s, 100);
  await s.later(7 * hour);
  await r.owner({ op: 'delete' });
  await s.later();
  Object.assign(s.issues.get(100), { state: 'open', state_reason: 'reopened' });
  await s.report();
  await s.later(7 * hour);
  assert.match(s.issues.get(100).body, /3 so far/);
});

test('when GitHub refuses it, the reference stays, and when GitHub is busy or down it is tried again', async () => {
  for (const [status, headers, stays] of [[403, {}, true], [404, {}, true], [410, {}, true], [422, {}, true], [403, { 'Retry-After': '60' }, false], [403, { 'X-RateLimit-Remaining': '0' }, false], [429, {}, false], [500, {}, false]]) {
    let no = false;
    const s = await setup({ github: ({ method }) => no && method === 'PATCH' && new Response('{}', { status, headers }) });
    const r = await s.report();
    await s.later();
    s.issues.get(100).body += '\n\nMine.';
    no = true;
    await r.owner({ op: 'delete' });
    await s.later();
    assert.ok(s.issues.get(100).body.includes(r.reference));
    no = false;
    await s.later(8 * day);
    assert.equal(s.issues.get(100).body.includes(r.reference), stays, status + JSON.stringify(headers));
    assert.deepEqual(await s.peek('SELECT * FROM mentions'), []);
  }
});

test('a deleted report leaves the older issue too, after a newer one took its place', async () => {
  let down = false;
  const s = await setup({ github: ({ number }) => down && number === 100 && new Response('{}', { status: 502 }) });
  const r = await s.report();
  const fresh = await again(s, stopped);
  assert.ok(s.issues.get(100).body.includes(r.reference));
  down = true;
  await r.owner({ op: 'delete' });
  await s.later();
  assert.ok(s.issues.get(100).body.includes(r.reference));
  down = false;
  await s.later();
  assert.ok(!s.issues.get(100).body.includes(r.reference) && s.issues.get(100).body.includes('`deleted`'));
  assert.ok(s.issues.get(101).body.includes(fresh.reference));
  assert.equal((await s.team('/' + r.reference)).status, 404, 'its issue is closed, so nothing of it is left');
});

test('a new issue counts and names only reports from after the fix, and the others stay with the old one', async () => {
  const s = await setup();
  const old = await s.report();
  await s.report(kilnOf(undefined));
  const fresh = await again(s, stopped, stopped);
  const text = () => s.issues.get(101).body;
  assert.ok(text().includes('1 so far') && text().includes(fresh.reference) && !text().includes(old.reference));
  assert.deepEqual([await old.issue(), await fresh.issue()], [{ state: 'completed', number: 100 }, { state: 'open', number: 101 }]);
  // One from an older Kiln that comes only now changes nothing about it, not even the day.
  const day1 = text().match(/last on (.*)/)[1];
  await s.later(3 * day);
  const late = await s.report();
  await s.later(7 * hour);
  assert.deepEqual([text().includes('1 so far'), text().match(/last on (.*)/)[1]], [true, day1]);
  assert.deepEqual(await late.issue(), { state: 'completed', number: 100 });
  await s.report(newer);
  await s.later(7 * hour);
  assert.match(text(), /2 so far/);
});

test('the only report from after a fix can be deleted again before its issue opens, and the next one opens it', async () => {
  const s = await setup();
  const old = await s.report();
  await s.later();
  closed(s, 100);
  await s.later(7 * hour);
  const gone = await s.report(newer);
  await gone.owner({ op: 'delete' });
  await s.later(2 * hour);
  await s.later();
  assert.equal(s.issues.size, 1);
  assert.deepEqual(await old.issue(), { state: 'completed', number: 100 });
  await s.report();
  await s.later(7 * hour);
  assert.equal(s.issues.size, 1, 'the fix isn’t forgotten');
  const next = await s.report(newer);
  await s.later();
  assert.equal(s.issues.size, 2);
  const { body } = s.issues.get(101);
  assert.ok(body.includes('1 so far') && body.includes(next.reference) && body.includes('after #100 was closed as fixed') && !body.includes(gone.reference));
});

/** GitHub opens the first issue, and its answer gets lost. `ready`: whether it answers the lookup. */
const lost = (state) => ({ method, number }, open) => {
  if (method === 'POST' && !state.lost) {
    state.lost = true;
    open();
    return new Response('', { status: 504 });
  }
  if (method === 'GET' && !number && state.down) return new Response('', { status: 502 });
};

test('an issue whose answer got lost is found by what was in it, however many reports are gone', async () => {
  const state = {};
  const s = await setup({ github: lost(state) });
  for (let n = 0; n < 3; n++) await (await s.report()).owner({ op: 'delete' });
  const r = await s.report();
  await s.later();
  assert.ok(state.lost);
  await s.later(2 * minute);
  assert.deepEqual([of(s.calls, 'POST').length, await r.issue()], [1, { state: 'open', number: 100 }]);
  // Also when the one that was in it is gone by then.
  const other = {};
  const t = await setup({ github: lost(other) });
  const first = await t.report();
  await t.later();
  await first.owner({ op: 'delete' });
  await t.report();
  await t.later(2 * minute);
  await t.later(2 * hour);
  assert.equal(of(t.calls, 'POST').length, 1);
  assert.ok(!t.issues.get(100).body.includes(first.reference));
});

test('what somebody wrote before we found a lost issue again stays', async () => {
  const s = await setup({ github: lost({}) });
  await s.report();
  await s.later();
  s.issues.get(100).body += '\n\nI can reproduce this.';
  await s.later(2 * minute);
  await s.report();
  await s.later(7 * hour);
  await s.later(7 * hour);
  assert.equal(of(s.calls, 'POST').length, 1);
  assert.match(s.issues.get(100).body, /1 so far[\s\S]*I can reproduce this\.$/);
});

test('a lost issue is looked for on every page, and without an end there is no second one', async () => {
  for (const [more, found] of [[250, true], [1100, false]]) {
    const state = { down: true };
    const s = await setup({ github: lost(state) });
    const r = await s.report();
    await s.later();
    for (let n = 0; n < more; n++) s.issues.set(1000 + n, { number: 1000 + n, state: 'open', user: { type: 'Bot' }, body: 'x', created_at: new Date(s.now()).toISOString() });
    await s.later(2 * minute);
    state.down = false;
    const before = s.calls.length;
    await s.later(7 * hour);
    assert.equal(s.calls.slice(before).filter((c) => c.method === 'GET' && !c.number).length, found ? 3 : 10);
    assert.equal(of(s.calls, 'POST').length, 1);
    assert.deepEqual(await r.issue(), found ? { state: 'open', number: 100 } : { state: 'waits', down: true });
  }
  // Older ones than the first try end the search.
  const s = await setup({ github: ({ method }) => method === 'POST' && s.calls.filter((c) => c.method === 'POST').length < 2 && new Response('', { status: 502 }) });
  for (let n = 0; n < 300; n++) s.issues.set(1000 + n, { number: 1000 + n, state: 'open', user: { type: 'Bot' }, body: 'x', created_at: new Date(s.now() - day).toISOString() });
  await s.report();
  await s.later();
  await s.later(2 * minute);
  assert.deepEqual([of(s.calls, 'POST').length, of(s.calls, 'GET').length], [2, 1]);
});

test('an issue somebody edited is theirs from then on', async () => {
  const s = await setup();
  await s.report();
  await s.later();
  s.issues.get(100).body += '\n\nI can reproduce this.';
  await s.report();
  await s.later(2 * hour);
  await s.report();
  await s.later(2 * hour);
  assert.equal(of(s.calls, 'PATCH').length, 0);
  assert.match(s.issues.get(100).body, /1 so far[\s\S]*I can reproduce this\.$/);
});

test('either form of the key works, also on one line', async () => {
  for (const key of [pem.now, pem.old.replaceAll('\n', '\\n')]) {
    const s = await setup({ bindings: { REPORTS_APP_PRIVATE_KEY: key } });
    await s.report();
    await s.later();
    assert.equal(s.issues.size, 1);
  }
});

test('no device, code or step can bring anything else into the text', () => {
  const clean = /^[\w ·’'“”(),.:;#`\n/–+-]*$/;
  for (const reason of [undefined, ...Object.keys(errors), 'constructor', '<b>x</b>'])
    for (const check of ['connectStopped', 'installStopped', 'undoStopped', 'bootTail', 'problem'])
      for (const step of [undefined, 'pick', 'read', 'toString']) {
        const facts = publicFacts({ ...stopped, ...typed, check, device: { ...typed.device, id: undefined }, stop: { reason, step, kiln: 'STRANGER build', system: 'windows', try: 3 } });
        const { title, body } = issueText(facts, { names, words: reportWords, last: base, references: ['K-7F3R9Q'] });
        assert.doesNotMatch(title + body, /stranger|undefined|constructor|toString|<|@/i);
        assert.match(title + body, clean);
        assert.ok(title.length < 120 && !(facts.automatic && (!reason || step === 'pick') && check !== 'connectStopped'));
      }
  assert.equal(problemOf(publicFacts(stopped)), problemOf(publicFacts({ ...stopped, ...typed, device: undefined })));
});
