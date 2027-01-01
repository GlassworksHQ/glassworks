// The script that points a subdomain's mail at the Worker, against a pretend Cloudflare. Nothing reaches the network.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs, { mkdirSync, mkdtempSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { syncBuiltinESMExports } from 'node:module';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { client, keep, route, savedBefore } from '../route-answers.mjs';

const zone = 'example.com',
  domain = 'help.example.com';
const start = [
  ['MX', zone, 'mail.provider.example', 10],
  ['TXT', zone, '"v=spf1 include:_spf.provider.example ~all"'],
  ['TXT', '_dmarc.' + zone, '"v=DMARC1; p=reject"'],
  ['A', 'www.' + zone, '192.0.2.1'],
  ['MX', domain, 'receive.sender.example', 10],
  ['CNAME', 'send.' + domain, 'send.sender.example'],
  ['TXT', 'sender._domainkey.' + domain, '"p=abc"'],
];
/**
 * `quirk` is what goes wrong: it gets the pretend account after each change. `lost` answers, or throws, in place of
 * Cloudflare, and `tick` is what happens while the script waits.
 */
function cloudflare({ records = start, quirk = () => {}, preview, rules = [], fail, lost, tick } = {}) {
  let next = 1;
  const a = { calls: [], rules: [...rules], subaddress: false, locked: new Set(), waited: 0 };
  const add = ([type, name, content, priority], locked) => {
    const r = { id: 'r' + next++, type, name, content, priority, ttl: 1, proxied: false };
    a.records.push(r);
    if (locked) a.locked.add(r.id);
    return r;
  };
  a.records = [];
  for (const r of records) add(r);
  a.add = add;
  const wanted = [['MX', domain, 'route1.mx.cloudflare.net', 11], ['MX', domain, 'route2.mx.cloudflare.net', 22], ['TXT', domain, '"v=spf1 include:_spf.mx.cloudflare.net ~all"']];
  const handle = (method, path, body) => {
    if (fail?.(method, path, body, a)) return;
    if (path.startsWith('/zones?')) return [{ id: 'z', name: zone }];
    if (path.includes('/dns_records')) {
      const id = path.split('/dns_records/')[1];
      if (method === 'GET') return a.records.map((r) => ({ ...r }));
      if (method === 'POST') return add([body.type, body.name, body.content, body.priority]);
      if (a.locked.has(id)) return;
      a.records = a.records.filter((r) => r.id !== id);
      return {};
    }
    if (path.includes('/routing/dns')) {
      if (method === 'GET') return preview ?? wanted.map(([type, name, content, priority]) => ({ type, name, content, priority }));
      if (method === 'PATCH') return void a.locked.clear() ?? {};
      if (method === 'DELETE') return (a.records = a.records.filter((r) => !a.locked.has(r.id) || r.name !== body.name)), {};
      for (const r of wanted) add(r, true);
      add(['TXT', 'cf2024-1._domainkey.' + zone, '"v=DKIM1; p=xyz"'], true);
      return {};
    }
    if (path.includes('/rules')) {
      if (method === 'GET') return a.rules;
      if (method === 'DELETE') return (a.rules = a.rules.filter((r) => r.id !== path.split('/rules/')[1])), {};
      a.rules.push({ id: 'rule' + next++, ...body });
      return {};
    }
    if (method === 'PATCH') a.subaddress = body.support_subaddress;
    return { support_subaddress: a.subaddress };
  };
  const ask = async (url, { method, body, headers }) => {
    assert.equal(headers.Authorization, 'Bearer a-token');
    const path = url.replace('https://api.cloudflare.com/client/v4', '');
    a.calls.push(method + ' ' + path);
    const instead = lost?.(method, path, a);
    if (instead) return instead;
    const result = handle(method, path, body && JSON.parse(body));
    if (method !== 'GET') quirk(a, method, path);
    return Response.json(result ? { success: true, result } : { success: false, errors: [a.error ?? { code: 1, message: 'no' }] }, { status: result ? 200 : 400 });
  };
  /** The same account, through a connection that can hang. */
  a.calling = (hang) => (method, path, body) => hang(method, path) || client('a-token', ask)(method, path, body);
  /** Cloudflare does now what it was asked before. */
  a.turnOn = () => handle('POST', '/zones/z/email/routing/dns', { name: domain });
  const said = [],
    saved = {};
  a.said = said;
  a.saved = saved;
  a.run = (more = {}) => route({ call: client('a-token', ask), zone, domain, worker: 'gather', go: false, save: (name, text) => ((saved[name] = JSON.parse(text)), '/private/' + name), say: (line) => void said.push(line), pause: async (ms) => ((a.waited += ms), tick?.(a)), ...more });
  a.state = () => a.records.map((r) => [r.type, r.name, r.content, r.priority].join(' ')).sort();
  return a;
}
const changes = (a) => a.calls.filter((c) => !c.startsWith('GET'));

test('without --go it only reads, and says what it would do', async () => {
  const a = cloudflare();
  assert.equal(await a.run(), true);
  assert.deepEqual(changes(a), []);
  assert.deepEqual(a.saved, {});
  const text = a.said.join('\n');
  for (const line of ['- MX help.example.com 10 receive.sender.example', '+ MX help.example.com 11 route1.mx.cloudflare.net', '+ rule: reply@help.example.com → Worker gather', '+ rule: hi@help.example.com → Worker gather', 'Nothing was changed.']) assert.ok(text.includes(line), line);
});

test('with --go only the subdomain’s incoming mail changes, and everything was saved before', async () => {
  const a = cloudflare();
  const before = a.state();
  assert.equal(await a.run({ go: true }), true, a.said.join('\n'));
  const after = a.state();
  assert.deepEqual(before.filter((r) => !after.includes(r)), ['MX help.example.com receive.sender.example 10']);
  assert.deepEqual(after.filter((r) => !before.includes(r)).map((r) => r.split(' ').slice(0, 2).join(' ')), ['MX help.example.com', 'MX help.example.com', 'TXT cf2024-1._domainkey.example.com', 'TXT help.example.com']);
  assert.equal(a.subaddress, true);
  assert.deepEqual(a.rules.map((r) => [r.matchers[0].value, r.actions[0]]), [['reply@help.example.com', { type: 'worker', value: ['gather'] }], ['hi@help.example.com', { type: 'worker', value: ['gather'] }]]);
  assert.equal(a.saved.before.records.length, start.length);
  assert.equal(changes(a).filter((c) => c === 'POST /zones/z/email/routing/dns').length, 1);
  // Nothing more to do the second time.
  a.calls.length = 0;
  assert.equal(await a.run({ go: true }), true);
  assert.ok(a.said.at(-1).startsWith('This is all set up already'));
  assert.deepEqual(changes(a), []);
  // And back again, from the file.
  const undo = a.saved.before;
  assert.equal(await a.run({ undo }), true);
  assert.deepEqual(changes(a), []);
  // Somebody's later change somewhere else is none of its business.
  a.add(['A', 'new.' + zone, '192.0.2.9']);
  assert.equal(await a.run({ undo, go: true }), true, a.said.join('\n'));
  assert.deepEqual(a.state().filter((r) => !r.startsWith('TXT cf2024-1.')), [...before, 'A new.example.com 192.0.2.9 '].sort());
  assert.deepEqual([a.rules, a.subaddress], [[], false]);
});

const enabling = (method, path) => method === 'POST' && path.endsWith('/routing/dns');
const drop = (test) => (a) => (a.records = a.records.filter((r) => !test(r)));
const top = (a) => a.state().filter((r) => / example\.com /.test(r));
const moveTop = (a) => {
  drop((r) => r.name === zone && r.type === 'MX')(a);
  a.add(['MX', zone, 'route1.mx.cloudflare.net', 1], true);
};

test('--undo never writes to the zone’s own mail, and says what is different there', async () => {
  const a = cloudflare();
  assert.equal(await a.run({ go: true }), true);
  // Later the maintainer moves their own mail to another server.
  drop((r) => r.name === zone)(a);
  a.add(['MX', zone, 'mail.new-provider.example', 5]);
  a.add(['TXT', zone, '"v=spf1 include:_spf.new-provider.example ~all"']);
  const now = top(a);
  a.calls.length = a.said.length = 0;
  // It can't know that this was on purpose, so it says what to compare and that isn't the same.
  assert.equal(await a.run({ undo: a.saved.before, go: true }), false);
  assert.deepEqual(top(a), now);
  assert.ok(a.said.includes('The incoming mail of help.example.com is as in that file, but the mail of example.com itself isn\'t as it should be.'), a.said.join('\n'));
  assert.match(a.said.at(-2), /^! Compare DNS > Records with the FIRST saved file/);
  assert.match(a.said.at(-1), /on purpose since, they can stay/);
  for (const line of ['! example.com had this then, and it isn\'t put back: MX example.com 10 mail.provider.example', '! example.com has this now, and it stays: MX example.com 5 mail.new-provider.example']) assert.ok(a.said.includes(line), line);
  assert.ok(a.state().includes('MX help.example.com receive.sender.example 10'));
  // Turning Email Routing off as a whole could reach further than this subdomain.
  assert.ok(!a.calls.some((c) => c === 'DELETE /zones/z/email/routing/dns'));
});

test('--undo looks at the zone’s own mail once more at the end', async () => {
  for (const change of [moveTop, (a) => a.add(['TXT', zone, '"v=spf1 include:_spf.mx.cloudflare.net ~all"']), drop((r) => r.name === zone && r.type === 'TXT')]) {
    let back = false;
    // It changes while the subdomain is put back.
    const a = cloudflare({ quirk: (a, method, path) => back && method === 'PATCH' && path.endsWith('/routing') && change(a) });
    assert.equal(await a.run({ go: true }), true);
    back = true;
    a.said.length = 0;
    assert.equal(await a.run({ undo: a.saved.before, go: true }), false);
    assert.ok(!a.said.includes('The incoming mail of help.example.com is as in that file.'), a.said.join('\n'));
    assert.ok(a.said.some((line) => line.startsWith('! Compare DNS > Records with the FIRST saved file')));
  }
  const fine = cloudflare();
  await fine.run({ go: true });
  assert.equal(await fine.run({ undo: fine.saved.before, go: true }), true);
  assert.ok(fine.said.includes('The incoming mail of help.example.com is as in that file.'));
});

test('--undo leaves what somebody made of the subdomain since', async () => {
  const a = cloudflare();
  await a.run({ go: true });
  drop((r) => r.name === domain && r.type === 'MX')(a);
  a.add(['MX', domain, 'mail.other.example', 5]);
  a.rules[0].actions = [{ type: 'forward', value: ['a@b.example'] }];
  assert.equal(await a.run({ undo: a.saved.before, go: true }), false);
  assert.deepEqual(a.state().filter((r) => r.startsWith('MX help')), ['MX help.example.com mail.other.example 5']);
  assert.deepEqual(a.rules.map((rule) => rule.matchers[0].value), ['reply@' + domain]);
});

test('when turning it on changes what it mustn’t, that is put back', async () => {
  const onEnable = (change) => (a, method, path) => enabling(method, path) && change(a);
  for (const [name, options] of Object.entries({
    'the zone’s MX is replaced': { quirk: onEnable(moveTop) },
    'an MX is added beside it': { quirk: onEnable((a) => a.add(['MX', zone, 'route1.mx.cloudflare.net', 1], true)) },
    'a second SPF record': { quirk: onEnable((a) => a.add(['TXT', zone, '"v=spf1 include:_spf.mx.cloudflare.net ~all"'], true)) },
    'the SPF record changes': { quirk: onEnable((a) => { a.records.find((r) => r.name === zone && r.type === 'TXT').content = '"v=spf1 include:_spf.mx.cloudflare.net include:_spf.provider.example ~all"'; }) },
    'a record of the sending side goes': { quirk: onEnable(drop((r) => r.type === 'CNAME')) },
    'it can’t be turned on': { fail: enabling },
    'there is no such Worker': { fail: (method, path) => method === 'POST' && path.endsWith('/rules') },
  })) {
    const a = cloudflare(options);
    const before = a.state();
    assert.equal(await a.run({ go: true }), false, name);
    assert.deepEqual(a.state(), before, name + '\n' + a.said.join('\n'));
    assert.deepEqual([a.rules, a.subaddress], [[], false], name);
    // Once Cloudflare said yes, it may still be at it, whatever failed then.
    const refused = name === 'it can’t be turned on';
    assert.ok(a.said.some((line) => line.startsWith(refused ? 'Everything is as it was.' : 'Right now everything is as it was.')), name);
    assert.equal(a.waited >= 60_000, !refused, name);
  }
});

test('the zone’s own mail comes back first, whatever else fails on the way', async () => {
  const quirk = (a, method, path) => enabling(method, path) && moveTop(a);
  const often = (n, test) => (...args) => test(...args) && n-- > 0;
  const apexMx = (method, path, body) => method === 'POST' && path.endsWith('/dns_records') && body.name === zone;
  for (const [name, fail] of Object.entries({
    'the rules can’t be read any more': (method, path, body, a) => method === 'GET' && path.includes('/rules') && a.calls.some((c) => c.startsWith('POST')),
    'writing fails twice': often(2, apexMx),
    'nothing else can be deleted': (method, path, body, a) => method === 'DELETE' && path.includes('/dns_records/') && a.records.find((r) => path.endsWith('/' + r.id))?.name === domain && a.calls.some((c) => c.startsWith('POST')),
    'records can’t be read once': often(1, (method, path, body, a) => method === 'GET' && path.includes('/dns_records') && a.calls.some((c) => c.startsWith('POST')) && a.calls.filter((c) => c.startsWith('GET') && c.includes('/dns_records')).length === 4),
  })) {
    const a = cloudflare({ quirk, fail });
    const before = top(a);
    assert.equal(await a.run({ go: true }), false, name);
    assert.deepEqual(top(a), before, name + '\n' + a.said.join('\n'));
    const turnedOn = a.calls.indexOf('POST /zones/z/email/routing/dns');
    assert.equal(a.calls.slice(turnedOn + 1).find((c) => !c.startsWith('GET')), 'POST /zones/z/dns_records', name);
    assert.ok(a.said.includes('Put back: MX example.com 10 mail.provider.example'), name);
  }
});

test('the zone’s own mail is never taken for its own when Cloudflare’s is there', async () => {
  const spf = ['TXT', zone, '"v=spf1 include:_spf.mx.cloudflare.net ~all"'];
  const both = '"v=spf1 include:_spf.provider.example ?include:_spf.mx.cloudflare.net ~all"';
  for (const [name, change] of Object.entries({
    'another MX': moveTop,
    'an MX beside it': (a) => a.add(['MX', zone, 'route3.mx.cloudflare.net.', 90]),
    'a second SPF record': (a) => a.add(spf),
    'the SPF record is Cloudflare’s': (a) => (drop((r) => r.name === zone && r.type === 'TXT')(a), a.add(spf)),
    'the SPF record has both': (a) => (a.records.find((r) => r.name === zone && r.type === 'TXT').content = both),
    'two SPF records of others': (a) => a.add(['TXT', zone, '"v=spf1 include:_spf.other.example ~all"']),
  })) {
    // The run is cut off right after Cloudflare did it.
    const a = cloudflare({ quirk: (a, method, path) => enabling(method, path) && change(a) });
    await new Promise((resolve) => {
      let off = false;
      const call = a.calling(() => off && new Promise(() => {}));
      void a.run({ go: true, call: async (...args) => { const answer = await call(...args); if (!enabling(...args)) return answer; off = true; resolve(); return new Promise(() => {}); } });
    });
    const now = a.state();
    for (const go of [false, true]) {
      a.calls.length = a.said.length = 0;
      assert.equal(await a.run({ go }), false, name);
      assert.deepEqual(changes(a), [], name);
      const text = a.said.join('\n');
      assert.match(text, /FIRST saved file, and put the MX and SPF records of example\.com back by hand/, name);
      assert.ok(!text.includes('Done.') && !text.includes('stays as it is'), name);
    }
    assert.deepEqual(a.state(), now);
    // The way back of the subdomain is open, and isn't the end of it.
    a.said.length = 0;
    assert.equal(await a.run({ undo: a.saved.before, go: true }), false, name);
    assert.deepEqual(top(a), now.filter((r) => / example\.com /.test(r)), name);
    assert.ok(a.state().includes('MX help.example.com receive.sender.example 10'), name);
    assert.match(a.said.at(-2), /FIRST saved file/, name);
  }
});

test('a run that didn’t get to its end is named, and the zone’s own mail has to be as it was then', async () => {
  const folder = mkdtempSync(join(tmpdir(), 'route-'));
  const at = (time, name) => join(folder, `${domain}-2027-01-0${time}-${name}.json`);
  const before = (records) => JSON.stringify({ zone, domain, rules: [], subaddress: false, records });
  const a = cloudflare();
  const old = a.records.map((r) => (r.name === zone && r.type === 'MX' ? { ...r, content: 'mail.old.example' } : r));
  assert.deepEqual(savedBefore(join(folder, 'none'), domain), []);
  writeFileSync(at(1, 'before'), before(old));
  writeFileSync(at(1, 'after'), '{}');
  writeFileSync(join(folder, 'other.example.com-2027-01-01-before.json'), before(old));
  writeFileSync(at(2, 'before'), before(old));
  writeFileSync(at(2, 'after'), '{}');
  // The first one counts, whether it got to its end or not.
  assert.deepEqual(savedBefore(folder, domain).map((e) => [e.file, e.open]), [[at(1, 'before'), false]]);
  for (const day of [1, 2]) fs.rmSync(at(day, 'before'));
  writeFileSync(at(3, 'before'), before(a.records));
  assert.deepEqual(savedBefore(folder, domain).map((e) => e.file), [at(3, 'before')]);
  assert.equal(await a.run({ earlier: savedBefore(folder, domain) }), true, a.said.join('\n'));
  assert.ok(a.said.some((line) => line.includes(at(3, 'before'))));
  writeFileSync(at(2, 'before'), before(old));
  a.said.length = 0;
  assert.equal(await a.run({ go: true, earlier: savedBefore(folder, domain) }), false);
  assert.deepEqual(changes(a), []);
  for (const line of ['! example.com had this in that file: MX example.com 10 mail.old.example', '! example.com didn\'t have this in that file: MX example.com 10 mail.provider.example']) assert.ok(a.said.includes(line), line);
  assert.ok(a.said.some((line) => line.includes('FIRST saved file, ' + at(2, 'before'))), a.said.join('\n'));
  // One that was cut off while it was written says nothing, and that is no reason to go on.
  writeFileSync(at(4, 'before'), '{"zone":');
  assert.throws(() => savedBefore(folder, domain), /2027-01-04-before\.json can't be read/);
});

/** Something that happens once, after the script has waited this many seconds. */
const after = (seconds, act) => {
  const tick = (a) => !tick.done && a.waited >= seconds * 1000 && ((tick.done = true), act(a));
  return tick;
};

test('after “Done” too, a new run compares the zone’s own mail with the first file', async () => {
  const folder = mkdtempSync(join(tmpdir(), 'route-'));
  let day = 0;
  const a = cloudflare();
  const run = (more) => ((a.said.length = 0), day++, a.run({ earlier: savedBefore(folder, domain), save: (name, text) => keep(folder, `${domain}-2027-01-0${day}-${name}.json`, text), ...more }));
  assert.equal(await run({ go: true }), true, a.said.join('\n'));
  assert.equal(await run({ go: true }), true, a.said.join('\n'));
  assert.ok(a.said.at(-1).startsWith('This is all set up already'));
  // Later the SPF record is another one, and nothing about it says Cloudflare.
  a.records.find((r) => r.name === zone && r.type === 'TXT').content = '"v=spf1 ~all"';
  for (const go of [false, true]) {
    a.calls.length = 0;
    assert.equal(await run({ go }), false);
    assert.deepEqual(changes(a), []);
    const text = a.said.join('\n');
    assert.ok(!text.includes('stays as it is') && !text.includes('set up already'), text);
    assert.ok(text.includes('FIRST saved file, ' + join(folder, domain + '-2027-01-01-before.json')), text);
    assert.match(text, /on purpose since, move the files saved before that to another folder/);
  }
});

test('a change that comes after a yes is put back too, before “Done” and after a rule was refused', async () => {
  for (const [name, fail] of Object.entries({ 'all went well': undefined, 'a rule is refused': (method, path) => method === 'POST' && path.endsWith('/rules') }))
    for (const when of [5, 40, 55]) {
      const tick = after(when, moveTop);
      const a = cloudflare({ tick, fail });
      const before = a.state();
      assert.equal(await a.run({ go: true }), false, `${name}, ${when}`);
      assert.ok(tick.done);
      assert.deepEqual([a.state(), a.rules, a.subaddress], [before, [], false], `${name}, ${when}\n` + a.said.join('\n'));
      assert.ok(!a.said.some((line) => line.startsWith('Done.') || line === 'Everything is as it was.'));
      assert.match(a.said.at(-1), /^Wait five minutes, then compare/);
      assert.equal(a.saved.after, undefined, 'the run is unfinished');
    }
  // Once more after it was put back.
  const twice = [after(40, moveTop), after(80, moveTop)];
  const a = cloudflare({ tick: (a) => twice.forEach((t) => t(a)) });
  const before = a.state();
  assert.equal(await a.run({ go: true }), false);
  assert.ok(twice.every((t) => t.done));
  assert.deepEqual(a.state(), before, a.said.join('\n'));
  // One look that fails in that minute undoes nothing.
  let blind = false;
  const fine = cloudflare({ tick: (a) => (blind = a.waited === 30_000), lost: (method, path) => blind && path.includes('/dns_records') && ((blind = false), new Response('', { status: 502 })) });
  assert.equal(await fine.run({ go: true }), true, fine.said.join('\n'));
  assert.ok(fine.said.some((line) => line.includes(': 502')));
  assert.ok(fine.waited >= 60_000);
  assert.match(fine.said.at(-1), /^Wait five minutes, then compare/);
});

test('a saved file is private, and on the disk before anything is changed', () => {
  const folder = join(mkdtempSync(join(tmpdir(), 'route-')), 'dns');
  const write = fs.writeFileSync;
  const options = [];
  fs.writeFileSync = (...args) => (options.push(args[2]), write(...args));
  syncBuiltinESMExports();
  try {
    const file = keep(folder, 'a.json', 'x');
    assert.equal(readFileSync(file, 'utf8'), 'x');
    assert.deepEqual([statSync(file).mode & 0o777, statSync(folder).mode & 0o777], [0o600, 0o700]);
    assert.throws(() => keep(folder, 'a.json', 'y'), /EEXIST/);
  } finally {
    fs.writeFileSync = write;
    syncBuiltinESMExports();
  }
  assert.ok(options.length === 2 && options.every((o) => o.flush === true));
});

test('without a clear answer it keeps watching, and never says that all is well', async () => {
  const answers = {
    'the connection is lost': () => { throw new TypeError('fetch failed'); },
    'it takes too long': () => { throw new DOMException('The operation timed out', 'TimeoutError'); },
    'Cloudflare has an error': () => Response.json({ success: false, errors: [{ code: 10000, message: 'Internal' }] }, { status: 500 }),
    'a page in place of an answer': () => new Response('<html>', { status: 524 }),
    'an answer that stops in the middle': () => new Response('{"succ', { status: 200 }),
  };
  for (const [name, lost] of Object.entries(answers))
    for (const when of [5, 30, 55, Infinity]) {
      const tick = after(when, (a) => {
        a.turnOn();
        moveTop(a);
        a.add(['TXT', zone, '"v=spf1 include:_spf.mx.cloudflare.net ~all"'], true);
      });
      const a = cloudflare({ lost: (method, path) => enabling(method, path) && lost(), tick });
      const before = a.state();
      assert.equal(await a.run({ go: true }), false, name);
      const text = a.said.join('\n');
      assert.equal(!!tick.done, when < 60, name);
      assert.deepEqual(a.state(), before, `${name}, ${when}\n${text}`);
      assert.ok(a.waited >= 60_000, name);
      assert.ok(!text.includes('Everything is as it was.') && !text.includes('Nothing has to be repaired'), text);
      assert.match(a.said.at(-1), /^Wait five minutes, then compare DNS > Records with \/private\/before again/);
      if (tick.done) assert.ok(a.said.includes('Put back: MX example.com 10 mail.provider.example'), text);
    }
  // A clear no needs none of this.
  const a = cloudflare({ fail: enabling });
  assert.equal(await a.run({ go: true }), false);
  assert.ok(a.waited < 60_000);
  // Cloudflare says yes, and the records come later.
  const late = after(20, moveTop);
  const slow = cloudflare({ lost: (method, path) => enabling(method, path) && Response.json({ success: true, result: {} }), tick: late });
  const before = slow.state();
  assert.equal(await slow.run({ go: true }), false);
  assert.ok(late.done);
  assert.deepEqual(slow.state(), before, slow.said.join('\n'));
  assert.ok(!slow.said.includes('Everything is as it was.'));
});

test('a rule that Cloudflare makes after all is taken away too', async () => {
  const rule = (a) => a.rules.push({ id: 'late', matchers: [{ value: 'reply@' + domain }], actions: [{ type: 'worker', value: ['gather'] }] });
  const a = cloudflare({ lost: (method, path) => method === 'POST' && path.endsWith('/rules') && new Response('', { status: 502 }), tick: after(30, rule) });
  const before = a.state();
  assert.equal(await a.run({ go: true }), false);
  assert.deepEqual([a.state(), a.rules, a.subaddress], [before, [], false], a.said.join('\n'));
  assert.ok(a.said.includes('Took away: the rule for reply@help.example.com'));
});

test('--undo takes only a file that says how everything was before', async () => {
  const a = cloudflare();
  await a.run({ go: true });
  const now = [a.state(), a.rules, a.subaddress];
  a.calls.length = 0;
  const { rules, subaddress, records, ...rest } = a.saved.before;
  for (const undo of [a.saved.after, { ...rest, records, rules }, { ...rest, records, subaddress }, { ...rest, rules, subaddress }])
    for (const go of [false, true]) await assert.rejects(a.run({ undo, go }), /before\.json/);
  assert.deepEqual(changes(a), []);
  assert.deepEqual([a.state(), a.rules, a.subaddress], now);
});

test('what is new and not its own it leaves, and says so', async () => {
  const other = (a) => a.add(['TXT', '_acme-challenge.www.' + zone, '"somebody"']) && a.add(['TXT', 'check.' + domain, '"else"']);
  const fine = cloudflare({ quirk: (a, method, path) => enabling(method, path) && other(a) });
  assert.equal(await fine.run({ go: true }), true, fine.said.join('\n'));
  const bad = cloudflare({ quirk: (a, method, path) => enabling(method, path) && (other(a), moveTop(a)) });
  const before = bad.state();
  assert.equal(await bad.run({ go: true }), false);
  assert.deepEqual(bad.state().filter((r) => !before.includes(r)), ['TXT _acme-challenge.www.example.com "somebody" ', 'TXT check.help.example.com "else" ']);
  for (const a of [fine, bad]) assert.ok(a.said.some((line) => line.startsWith('!') && line.includes('_acme-challenge.www')), a.said.join('\n'));
  // An MX of the zone that nobody knows stays too, beside the one that has to be there.
  const odd = cloudflare({ quirk: (a, method, path) => enabling(method, path) && (moveTop(a), a.add(['MX', zone, 'mail.third.example', 50])) });
  assert.equal(await odd.run({ go: true }), false);
  assert.deepEqual(top(odd).filter((r) => r.startsWith('MX')), ['MX example.com mail.provider.example 10', 'MX example.com mail.third.example 50']);
  assert.ok(!odd.said.includes('Everything is as it was.'));
});

test('what it can’t put back it says, and never that all is well', async () => {
  const a = cloudflare({ quirk: (a, method, path) => enabling(method, path) && a.add(['MX', zone, 'route1.mx.cloudflare.net', 1]), fail: (method, path) => method === 'DELETE' && path.includes('/dns_records/') && !path.endsWith('/r5') });
  assert.equal(await a.run({ go: true }), false);
  assert.ok(!a.said.includes('Everything is as it was.'));
  assert.ok(a.said.some((line) => line.startsWith('NOT everything')));
  assert.ok(a.said.includes('! still different, new: MX example.com 1 route1.mx.cloudflare.net'));
  assert.ok(a.waited > 0, 'it waits before it tries again');
});

test('if Cloudflare refuses because of the zone’s own mail, nothing has changed', async () => {
  const a = cloudflare({ fail: (method, path, body, a) => enabling(method, path) && (a.error = { code: 2008, message: 'Non-Cloudflare MX records exist' }) });
  const before = a.state();
  assert.equal(await a.run({ go: true }), false);
  assert.deepEqual(a.state(), before);
  assert.ok(a.said.some((line) => line.includes('2008 Non-Cloudflare MX')));
  assert.match(a.said.at(-1), /Nothing has to be repaired/);
});

test('a run that was cut off can be done again', async () => {
  for (const cut of [enabling, (m, p) => m === 'POST' && p.endsWith('/rules'), (m, p) => m === 'PATCH' && p.endsWith('/routing'), (m, p) => m === 'DELETE' && p.includes('/dns_records/')]) {
    const a = cloudflare();
    // As if the computer went off: nothing after this reaches Cloudflare or the screen.
    const gone = new Promise(() => {});
    await new Promise((resolve) => {
      const quirk = (method, path) => cut(method, path) && (resolve(), true);
      void a.run({ go: true, call: a.calling((method, path) => quirk(method, path) && gone) });
    });
    const first = a.saved.before;
    assert.equal(await a.run({ go: true }), true, a.said.join('\n'));
    assert.deepEqual([a.rules.length, a.subaddress, a.state().filter((r) => r.startsWith('MX help')).length], [2, true, 2]);
    assert.equal(await a.run({ undo: first, go: true }), true, a.said.join('\n'));
    assert.deepEqual(a.state().filter((r) => r.startsWith('MX help')), ['MX help.example.com receive.sender.example 10']);
  }
});

const fine = [{ type: 'MX', name: domain, content: 'route1.mx.cloudflare.net', priority: 11 }];
const key = { type: 'TXT', name: 'cf2024-1._domainkey.' + zone, content: '"v=DKIM1; p=xyz"' };

test('Cloudflare’s key for forwarding is the one thing the preview may add outside', async () => {
  const a = cloudflare({ preview: [...fine, key] });
  assert.equal(await a.run(), true, a.said.join('\n'));
  assert.ok(a.said.some((line) => line.startsWith('+ TXT cf2024-1._domainkey.example.com') && line.endsWith('(harmless, for forwarding)')), a.said.join('\n'));
  assert.equal(await a.run({ go: true }), true, a.said.join('\n'));
});

test('it stops before the first change when something isn’t as expected', async () => {
  for (const [name, options] of Object.entries({
    'the preview is about the zone itself': { preview: [{ type: 'MX', name: zone, content: 'route1.mx.cloudflare.net', priority: 1 }] },
    'the preview says @': { preview: [{ type: 'MX', name: '@', content: 'route1.mx.cloudflare.net', priority: 1 }] },
    'the preview is empty': { preview: [] },
    'the preview has no MX': { preview: [{ type: 'TXT', name: domain, content: '"v=spf1 include:_spf.mx.cloudflare.net ~all"' }] },
    'the preview names nothing': { preview: [{ type: 'MX', content: 'route1.mx.cloudflare.net', priority: 1 }] },
    'the preview also changes the top': { preview: [...fine, { type: 'TXT', name: zone, content: '"v=spf1 include:_spf.mx.cloudflare.net ~all"' }] },
    'the preview has the key of another name': { preview: [...fine, { ...key, name: 'cf2024-1._domainkey.www.' + zone }] },
    'the preview has another key': { preview: [...fine, { ...key, name: 'mail._domainkey.' + zone }] },
    'the preview has a name that only ends like the key': { preview: [...fine, { ...key, name: 'x.cf2024-1._domainkey.' + zone }] },
    'the preview has the key without the zone': { preview: [...fine, { ...key, name: 'cf2024-1._domainkey' }] },
    'the preview has the key’s name for something else': { preview: [...fine, { ...key, type: 'CNAME' }] },
    'no mail of its own is seen': { records: start.filter(([type, name]) => name !== zone || type !== 'MX') },
    'the subdomain sends by itself': { records: [...start, ['TXT', domain, '"v=spf1 -all"']] },
    'hi@ goes somewhere else': { rules: [{ id: 'x', matchers: [{ value: 'hi@' + domain }], actions: [{ type: 'forward', value: ['a@b.example'] }] }] },
    'the address goes somewhere else': { rules: [{ id: 'x', matchers: [{ value: 'reply@' + domain }], actions: [{ type: 'forward', value: ['a@b.example'] }] }] },
  })) {
    const a = cloudflare(options);
    assert.equal(await a.run({ go: true }), false, name);
    assert.deepEqual(changes(a), [], name);
  }
  // Somebody changes the zone's own mail between the copy and the first write.
  const a = cloudflare();
  const save = (name) => (a.add(['MX', zone, 'mail2.provider.example', 20]), '/private/' + name);
  assert.equal(await a.run({ go: true, save }), false);
  assert.deepEqual(changes(a), []);
  for (const wrong of [zone, 'help.other.example', 'helpexample.com']) await assert.rejects(cloudflare().run({ domain: wrong, go: true }), /only for a subdomain/);
});

test('the token is never an argument, and never printed', () => {
  const run = (args, input) => spawnSync(process.execPath, ['route-answers.mjs', '--zone', zone, '--domain', domain, ...args], { input, encoding: 'utf8', timeout: 20_000, env: { ...process.env, NODE_OPTIONS: '--import=data:text/javascript,globalThis.fetch=async()=>{throw%20Error("offline")}' } });
  const secret = 'abcdefghijklmnopqrstuvwxyz0123456789ABCD';
  const file = join(mkdtempSync(join(tmpdir(), 'route-')), 'token');
  writeFileSync(file, secret + '\n', { mode: 0o600 });
  for (const r of [run([], secret), run(['--token-file', file]), run(['--token', secret]), run(['--go'], secret), run([], 'short')]) {
    assert.equal(r.status, 1);
    assert.ok(!(r.stdout + r.stderr).includes(secret) || r.stderr.includes("Unknown option '--token'"), r.stderr);
  }
  assert.match(run([], secret).stderr, /offline/);
  assert.match(run(['--go'], secret).stderr, /--save/);
  // The folder is looked at before anything is asked of Cloudflare.
  const folder = join(mkdtempSync(join(tmpdir(), 'route-')), 'dns');
  mkdirSync(folder);
  writeFileSync(join(folder, domain + '-2027-01-01-before.json'), 'x');
  assert.match(run(['--save', folder], secret).stderr, /can't be read/);
});

test('people can answer where our mails come from, and the script knows that address', () => {
  const [, sender] = /address: '([^']+)'/.exec(readFileSync(new URL('../src/mail.mjs', import.meta.url), 'utf8'));
  const a = cloudflare();
  return a.run().then(() => assert.ok(a.said.some((line) => line.startsWith('+ rule: ' + sender.split('@')[0] + '@'))));
});
