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
          issues.set(n, { number: n, state: 'open', user: { type: 'Bot' }, ...data });
          return issues.get(n);
        });
        if (said) return said;
        if (req.method === 'POST') {
          const n = 100 + issues.size;
          issues.set(n, { number: n, state: 'open', user: { type: 'Bot' }, ...data });
          return Response.json(issues.get(n), { status: 201 });
        }
        if (!number) {
          assert.equal(searchParams.get('labels'), 'kiln report');
          return Response.json([...issues.values()]);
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
