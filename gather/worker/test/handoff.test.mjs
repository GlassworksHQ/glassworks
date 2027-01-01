// Real HTTP, SQLite Durable Objects and R2. Only generated credentials and synthetic Android headers.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { start } from './raw.mjs';
import { lifetime, longest, maxBoot, pieceSize, readable, validReport, week } from '../public/kiln-report.mjs';

const worker = await start();
after(() => worker.mf.dispose());
const kiln = 'http://127.0.0.1:5174';
const random = () => randomBytes(32).toString('hex');
const sha = (data) => createHash('sha256').update(data).digest('hex');
const example = {
  frame: 'sonoff-nspanel-pro-gen2',
  check: 'bootTail',
  during: 'bootInspect',
  loader: 'restored',
  header: { version: 2, pageSize: 2048, region: 'afterBlocks' },
  copy: 'temporary',
};
const verified = { ...example, check: 'resourceTail', during: 'bootPrepare', copy: 'verified' };

function client(s = worker) {
  const credential = random();
  const base = s.origin + '/kiln-reports';
  const headers = { origin: kiln, Authorization: 'Bearer ' + credential };
  const send = (url, h, body) => {
    assert.equal(new URL(url).origin, s.origin);
    // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- only the test's own loopback Miniflare instance
    return fetch(url, {
      headers: body ? { ...h, 'Content-Type': 'application/json' } : h,
      method: body ? 'POST' : 'GET',
      body: body && JSON.stringify(body),
    });
  };
  const owner = (body) => send(base + '/mine', headers, body);
  const team = (id = '', body) => send(base + (id ? '/' + id : ''), { origin: s.origin, 'X-Gather': 'inbox' }, body);
  const create = (facts, keep) => owner({ op: 'create', facts, keep });
  const piece = (upload, offset, data) =>
    s.mf.dispatchFetch(base + '/mine/boot', {
      method: 'PUT',
      body: data,
      headers: {
        ...headers,
        'Content-Length': String(data.length),
        'Content-Type': 'application/octet-stream',
        'X-Upload': upload,
        'X-Offset': String(offset),
      },
    });
  return { owner, team, create, piece, headers, base };
}
async function ok(r) {
  const response = await r;
  assert.ok(response.ok, 'Expected successful response, got ' + response.status);
  assert.match(response.headers.get('Cache-Control'), /no-store/);
  return response.json();
}
const image = (size = 4096) => {
  const data = Buffer.alloc(size);
  data.write('ANDROID!');
  data.writeUInt32LE(2048, 36);
  return data;
};
async function approve(c, data) {
  const { id } = await ok(c.create(verified));
  const { request } = await ok(c.team(id, { op: 'ask', kind: 'boot' }));
  const start = { op: 'begin', request: request.id, sha: sha(data), size: data.length, consent: 'share-original' };
  const { upload } = await ok(c.owner(start));
  return { id, request, upload, start };
}

test('the first handoff is scoped to the owner, idempotent and invisible to rooms', async () => {
  const c = client();
  const first = await ok(c.create(example));
  assert.equal(first.expires - first.created, lifetime);
  assert.match(first.body, /Two reads/);
  assert.doesNotMatch(first.body, /4\.10|SHA|firmware/);
  assert.equal((await ok(c.create(example))).created, first.created);
  assert.equal((await c.create(verified)).status, 409);
  assert.equal((await client().owner()).status, 410);
  assert.equal(
    (await fetch(c.base + '/mine', { headers: { ...c.headers, Authorization: 'Bearer ' + first.id } })).status,
    401,
  );
  assert.match(first.id, /^[0-9a-f]{32}$/);
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- fixed loopback test server and validated id
  assert.equal((await fetch(c.base + '/' + first.id, { headers: c.headers })).status, 403);
  const preflight = await fetch(c.base + '/mine', { method: 'OPTIONS', headers: { origin: kiln } });
  assert.equal(preflight.headers.get('Access-Control-Allow-Origin'), kiln);
  assert.equal(preflight.headers.get('Access-Control-Allow-Credentials'), null);
  const bad = await fetch(c.base + '/mine', { headers: { ...c.headers, origin: 'https://example.invalid' } });
  assert.equal(bad.status, 403);
  assert.equal(bad.headers.get('Access-Control-Allow-Origin'), null);
  const rows = await ok(c.team());
  assert.equal(rows.find((r) => r.id === first.id).status, 'new');
  const workspace = await (await fetch(worker.origin + '/workspace')).json();
  assert.equal(workspace.rooms.length, 0);
  assert.equal(JSON.stringify(workspace).includes(first.id), false);
  assert.equal((await ok(c.team(first.id))).body, first.body);
  assert.ok((await ok(c.owner())).opened);
  assert.equal((await c.owner({ op: 'delete' })).status, 204);
  assert.equal((await c.team(first.id)).status, 410);
  assert.equal((await c.create(example)).status, 410);
});

test('takes every answer to what the panel shows after its first start, in words, and no other', async () => {
  for (const [screen, words] of [
    ['home', 'The owner saw the home screen.'],
    ['starting', 'The owner saw a message that the panel is starting.'],
    ['logo', 'The owner saw the startup logo.'],
    ['blank', 'The owner saw a blank screen.'],
  ]) {
    const c = client();
    const made = await ok(c.create({ frame: example.frame, check: 'startup', screen, copy: 'none' }));
    assert.ok(made.body.split('\n').includes(words), screen);
  }
  assert.equal((await client().create({ frame: example.frame, check: 'startup', screen: 'other', copy: 'none' })).status, 400);
});

test('rejects invalid fields, raw logs, secrets and files unrelated to the selected frame', async () => {
  for (const extra of [
    { log: 'raw' },
    { error: 'raw' },
    { serial: 'example' },
    { note: 'password=fictional' },
    { asset: 'private' },
    { frame: 'not-a-frame' },
    { check: 'noSuchCheck' },
    { copy: 'verified' },
    { screen: 'logo' },
    { header: { ...example.header, extra: 'raw' } },
    { header: { ...example.header, version: 17 } },
    { check: 'assetDownload', asset: 'unknown', copy: 'none', header: undefined },
  ])
    assert.equal((await client().create({ ...example, ...extra })).status, 400);
  const c = client();
  const d = await ok(
    c.create({ frame: example.frame, check: 'assetDownload', asset: 'magisk', status: 503, copy: 'none' }),
  );
  assert.match(d.body, /magisk\nHTTP 503/);
  assert.equal((await c.team(d.id, { op: 'ask', kind: 'boot' })).status, 409);
  assert.equal((await c.team(d.id, { op: 'reply', text: 'Try later.' })).status, 200);
  assert.equal((await ok(c.owner())).reply.text, 'Try later.');
});

test('only a reviewed, bounded excerpt can reach the private detail view and receipt', async () => {
  const c = client();
  const text = 'Checking the boot image layout\nRead interrupted';
  const data = { ...example, excerpt: { text, reviewed: true } };
  for (const excerpt of [
    text,
    { text },
    { text, reviewed: false },
    { text, reviewed: true, raw: 'unreviewed' },
    ...[
      '',
      'password=fictional',
      'serial: example',
      '192.0.2.4',
      'user@example.invalid',
      'https://example.invalid',
      'Read\rerror',
      '/Users/example/file',
      'trace\u202edetails',
      'x'.repeat(201),
      Array(13).fill('read').join('\n'),
      Array(12)
        .fill('a '.repeat(85) + 'b')
        .join('\n'),
    ].map((value) => ({ reviewed: true, text: value })),
  ])
    assert.equal((await c.create({ ...example, excerpt })).status, 400);
  const receipt = await ok(c.create(data));
  assert.equal(receipt.excerpt, text);
  assert.equal((await ok(c.create(data))).created, receipt.created);
  assert.equal((await c.create(example)).status, 409);
  assert.equal((await ok(c.team(receipt.id))).excerpt, text);
  assert.equal((await ok(c.owner())).excerpt, text);
  assert.ok(!(await ok(c.team())).some((row) => 'excerpt' in row || row.subject.includes('Read interrupted')));
  assert.equal((await c.owner({ op: 'delete' })).status, 204);
  assert.equal((await c.team(receipt.id)).status, 410);
});

test('contact is optional, private to the detail view and independent of a log excerpt', async () => {
  for (const contact of ['owner@example.invalid', 'Example on Discord', '@example-owner']) {
    const c = client();
    const first = await ok(c.create({ ...example, contact }));
    assert.equal(first.contact, contact);
    assert.equal(first.excerpt, undefined);
    assert.equal((await ok(c.team(first.id))).contact, contact);
    assert.ok(!(await ok(c.team())).some((row) => 'contact' in row || row.subject.includes(contact)));
    assert.equal((await c.owner({ op: 'delete' })).status, 204);
    assert.equal((await c.team(first.id)).status, 410);
  }
});

test('temporary evidence only allows a local question and a reviewed, bounded answer', async () => {
  const c = client();
  const { id, expires } = await ok(c.create(example));
  for (const kind of ['boot', 'checksum', 'compare', 'other']) {
    assert.equal((await c.team(id, { op: 'ask', kind })).status, 409);
  }
  const { request } = await ok(c.team(id, { op: 'ask', kind: 'blocks' }));
  assert.equal((await c.team(id, { op: 'ask', kind: 'logo' })).status, 409);
  assert.equal((await c.owner({ op: 'answer', request: request.id, value: 'arbitrary' })).status, 400);
  assert.equal((await c.owner({ op: 'answer', request: randomUUID(), value: 'unknown' })).status, 409);
  const accepted = await ok(c.owner({ op: 'answer', request: request.id, value: 'unknown' }));
  assert.equal(accepted.items[0].value, 'unknown');
  assert.equal(accepted.expires, expires);
  assert.equal((await c.owner({ op: 'answer', request: request.id, value: 'present' })).status, 409);
  const next = await ok(c.team(id, { op: 'ask', kind: 'logo' }));
  await ok(c.owner({ op: 'decline', request: next.request.id }));
  assert.equal((await c.team(id, { op: 'ask', kind: 'logo' })).status, 409);
  assert.equal((await c.team(id, { op: 'reply', text: 'Thank you.' })).status, 200);
  assert.equal((await ok(c.owner())).expires, expires);
});

test('a local comparison need not disclose the owner checksum', async () => {
  const c = client();
  const { id } = await ok(c.create(verified));
  assert.equal((await c.team(id, { op: 'ask', kind: 'compare', reference: 'unrecognized' })).status, 400);
  const reference = random();
  const { request } = await ok(c.team(id, { op: 'ask', kind: 'compare', reference }));
  assert.equal(request.reference, reference);
  await ok(c.owner({ op: 'answer', request: request.id, value: 'different' }));
  const { request: sum } = await ok(c.team(id, { op: 'ask', kind: 'checksum' }));
  assert.equal((await c.owner({ op: 'answer', request: sum.id, value: 'invalid' })).status, 400);
  const approved = random();
  const result = await ok(c.owner({ op: 'answer', request: sum.id, value: approved }));
  assert.deepEqual(
    result.items.map((x) => x.value),
    ['different', approved],
  );
});

test('an original needs separate approval, a complete upload, the expected hash and Android magic', async () => {
  const c = client();
  const data = image();
  const { id } = await ok(c.create(verified));
  const { request } = await ok(c.team(id, { op: 'ask', kind: 'boot' }));
  const start = { op: 'begin', request: request.id, size: data.length, sha: sha(data) };
  assert.equal((await c.owner(start)).status, 400);
  assert.equal((await c.owner({ ...start, consent: 'share-original', size: maxBoot + 1 })).status, 400);
  const { upload } = await ok(c.owner({ ...start, consent: 'share-original' }));
  assert.equal((await c.piece(upload.id, 0, Buffer.alloc(data.length))).status, 422);
  const damaged = Buffer.from(data);
  damaged[800] ^= 1;
  assert.equal((await c.piece(upload.id, 0, damaged)).status, 422);
  assert.equal((await c.team(id + '/boot')).status, 404);
  const result = await ok(c.piece(upload.id, 0, data));
  assert.equal(result.items.at(-1).size, data.length);
  assert.equal((await c.piece(upload.id, 0, data)).status, 409);
  assert.equal((await c.owner({ op: 'delete' })).status, 204);
  assert.equal((await c.team(id + '/boot')).status, 404);
});

test('resuming a large transfer preserves the deadline and does not publish partial bytes', async () => {
  const c = client();
  const data = image(pieceSize + 4096);
  const { id, upload, start } = await approve(c, data);
  const partial = await ok(c.piece(upload.id, 0, data.subarray(0, pieceSize)));
  assert.equal(partial.upload.offset, pieceSize);
  assert.equal((await ok(c.team(id))).upload, undefined);
  assert.equal((await c.team(id + '/boot')).status, 404);
  assert.equal((await ok(c.owner(start))).upload.offset, pieceSize);
  assert.equal((await c.piece(upload.id, 0, data.subarray(0, pieceSize))).status, 409);
  const done = await ok(c.piece(upload.id, pieceSize, data.subarray(pieceSize)));
  assert.equal(done.expires, partial.expires);
  assert.equal(done.upload, undefined);
  const file = await c.team(id + '/boot');
  assert.equal(file.headers.get('X-SHA256'), sha(data));
  assert.equal(sha(Buffer.from(await file.arrayBuffer())), sha(data));
  const bucket = await worker.mf.getR2Bucket('FILES');
  assert.equal((await bucket.list()).objects.length, 1);
  assert.equal((await c.owner({ op: 'delete' })).status, 204);
  assert.equal((await bucket.list()).objects.length, 0);
});

test('cancellation discards uploaded parts and invalidates outstanding grants', async () => {
  const c = client();
  const data = image(pieceSize + 512);
  const { id, request, upload, start } = await approve(c, data);
  await ok(c.piece(upload.id, 0, data.subarray(0, pieceSize)));
  const cancelled = await ok(c.owner({ op: 'cancel', request: request.id }));
  assert.notEqual(cancelled.request.id, request.id);
  assert.equal((await c.owner(start)).status, 409);
  assert.equal((await c.piece(upload.id, pieceSize, data.subarray(pieceSize))).status, 409);
  assert.equal((await c.team(id + '/boot')).status, 404);
  assert.equal((await (await worker.mf.getR2Bucket('FILES')).list()).objects.length, 0);
});

test('ordinary writing characters are accepted in notes, contacts and replies while unsafe controls stay refused', async () => {
  // #5412: joined emojis (ZWJ), ZWNJ, weak direction marks (LRM, RLM, ALM) and tabs.
  for (const [label, text] of [
    ['zwj-emoji', 'Stuck here 🤷‍♂️ 👩‍💻'],
    ['zwnj', 'می‌خواهم نصب کنم'],
    ['lrm', 'Model A\u200e (v2)'],
    ['rlm', 'שלום\u200f 123'],
    ['alm', 'مرحبا\u061c 123'],
    ['tab', 'step\tresult'],
  ]) {
    const c = client();
    const res = await c.create({ ...example, note: text, contact: text });
    assert.equal(res.status, 201, label);
    const created = await res.json();
    assert.equal(created.note, text, label);
    assert.equal(created.contact, text.replaceAll('\t', ' '), label);
    const replyRes = await c.team(created.id, { op: 'reply', text });
    assert.equal(replyRes.status, 200, label);
    assert.equal((await replyRes.json()).reply.text, text, label);
    assert.equal((await c.owner({ op: 'delete' })).status, 204);
  }

  // Bidi overrides/embeddings/isolates and other control/format chars stay refused and name the field.
  for (const bad of [
    'a\u202ab',
    'a\u202bb',
    'a\u202cb',
    'a\u202db',
    'a\u202eb',
    'a\u2066b',
    'a\u2067b',
    'a\u2068b',
    'a\u2069b',
    'a\u0000b',
    'a\u001bb',
    'a\rb',
    'a\u200bb',
    'a\ufeffb',
    'a\u{e0061}b',
  ]) {
    const nRes = await client().create({ ...example, note: bad });
    assert.equal(nRes.status, 400, JSON.stringify(bad));
    assert.deepEqual(await nRes.json(), { field: 'note' }, JSON.stringify(bad));
    const cRes = await client().create({ ...example, contact: bad });
    assert.equal(cRes.status, 400, JSON.stringify(bad));
    assert.deepEqual(await cRes.json(), { field: 'contact' }, JSON.stringify(bad));
  }

  const newlineContact = await client().create({ ...example, contact: 'line1\nline2' });
  assert.equal(newlineContact.status, 400);
  assert.deepEqual(await newlineContact.json(), { field: 'contact' });

  // Allowed marks or tabs that hide something redact() would catch must still be refused.
  for (const [label, masked] of [
    ['addr-zwj', 'panel at 192.\u200d0.2.10'],
    ['addr-zwnj', 'panel at 192.\u200c0.2.10'],
    ['addr-lrm', 'panel at 192.\u200e0.2.10'],
    ['addr-rlm', 'panel at 192.\u200f0.2.10'],
    ['addr-alm', 'panel at 192.\u061c0.2.10'],
    ['addr-tab', 'panel at 192.\t0.2.10'],
    ['mac-zwj', 'aa\u200d:bb:cc:dd:ee:ff'],
    ['token-zwj', 'eyJ\u200dabcdef1234.abcdef1234.sig'],
    ['kv-zwj', 'tok\u200den=fictional'],
  ]) {
    const nRes = await client().create({ ...example, note: masked });
    assert.equal(nRes.status, 400, label);
    assert.deepEqual(await nRes.json(), { field: 'note' }, label);
    const cRes = await client().create({ ...example, contact: masked });
    assert.equal(cRes.status, 400, label);
    assert.deepEqual(await cRes.json(), { field: 'contact' }, label);
  }

  // Real emoji and Persian next to an already-redacted address pass; an unredacted address still fails.
  const emojiPersianRedacted = 'Stuck 🤷‍♂️ می‌خواهم [address]';
  const okRedacted = client();
  const okRes = await okRedacted.create({ ...example, note: emojiPersianRedacted });
  assert.equal(okRes.status, 201);
  assert.equal((await okRes.json()).note, emojiPersianRedacted);
  assert.equal((await okRedacted.owner({ op: 'delete' })).status, 204);
  const rawAddrRes = await client().create({ ...example, note: 'Stuck 🤷‍♂️ می‌خواهم 192.0.2.10' });
  assert.equal(rawAddrRes.status, 400);
  assert.deepEqual(await rawAddrRes.json(), { field: 'note' });

  const c = client();
  const { id } = await ok(c.create(example));
  assert.equal((await c.team(id, { op: 'reply', text: 'bad\u202ereply' })).status, 400);
  assert.equal((await c.team(id, { op: 'reply', text: 'bad\u001breply' })).status, 400);
  assert.equal((await c.team(id, { op: 'reply', text: '192.\u200d0.2.10' })).status, 400);
  assert.equal((await c.owner({ op: 'delete' })).status, 204);
});

test('expiry removes the receipt and file, even if nobody is watching', async (t) => {
  const s = await start({ '../public/kiln-report.mjs': [['const day = 24 * 60 * 60 * 1000', 'const day = 1000']] });
  t.after(() => s.mf.dispose());
  const c = client(s);
  const data = image();
  const { id, upload } = await approve(c, data);
  const receipt = await ok(c.piece(upload.id, 0, data));
  await delay(Math.max(100, receipt.expires - Date.now() + 250));
  assert.equal((await c.owner()).status, 410);
  assert.equal((await c.team(id + '/boot')).status, 404);
  assert.deepEqual(await ok(c.team()), []);
  assert.equal((await (await s.mf.getR2Bucket('FILES')).list()).objects.length, 0);
});

test('a stop that left the panel in recovery mode can be reported', async () => {
  const c = client();
  const { id } = await ok(c.create({ frame: 'shelly-wall-display-xl', check: 'backupRead', during: 'backupRead', loader: 'kept', copy: 'none' }));
  const { body } = await ok(c.team(id));
  assert.match(body, /kept the panel in recovery mode/);
});

test('a report says where it stopped, on which Kiln and system, from fixed lists only', async () => {
  const stop = { reason: 'usbSilent', step: 'read', try: 2, kiln: '202612301942-c52a8e6', system: 'windows' };
  const facts = { frame: 'shelly-wall-display-xl', check: 'connectStopped', copy: 'none' };
  const c = client();
  const { id } = await ok(c.create({ ...facts, stop }));
  assert.match((await ok(c.team(id))).body, /First read · No answer over USB\nTry · 2 tries\nComputer · Windows\nKiln · 202612301942-c52a8e6$/);
  const files = { [facts.frame]: [] };
  assert.ok(validReport(facts, files));
  assert.ok(validReport({ ...facts, stop: {} }, files));
  for (const extra of [
    { reason: 'USB read timed out' }, { reason: 'constructor' }, { step: 'reading' }, { try: 0 }, { try: 5 },
    { kiln: 'c52a8e6' }, { system: 'Windows 11' }, { serial: 'example' }, { userAgent: 'Mozilla/5.0' },
  ])
    assert.equal(validReport({ ...facts, stop: { ...stop, ...extra } }, files), false, JSON.stringify(extra));
  assert.equal(validReport({ ...facts, stop: 'usbSilent' }, files), false);
});

test('only a Kiln that says a week gets a week, and a receipt never says how it was asked', async () => {
  const old = client(),
    c = client();
  const before = await ok(old.create(example));
  assert.equal(before.expires - before.created, lifetime);
  await ok(old.team(before.id, { op: 'reply', text: 'Try another cable.' }));
  assert.equal((await ok(old.owner())).expires, before.expires);
  const first = await ok(c.create(example, 'week'));
  assert.equal(first.expires - first.created, week);
  assert.equal('keep' in first, false);
  assert.equal('keep' in (await ok(c.team(first.id))), false);
  // From our message on, there is a week again.
  const replied = await ok(c.team(first.id, { op: 'reply', text: 'Try another cable.' }));
  assert.ok(replied.expires >= replied.reply.at + week && replied.expires > first.expires);
  for (const keep of ['forever', 7, true, null]) assert.equal((await client().create(example, keep)).status, 400);
});

test('our last message stays readable for a week, within two weeks', async (t) => {
  // A day is 400 ms here, so a week is 2.8 seconds.
  const s = await start({ '../public/kiln-report.mjs': [['const day = 24 * 60 * 60 * 1000', 'const day = 400']] });
  t.after(() => s.mf.dispose());
  const scale = 400 / lifetime,
    c = client(s);
  const { id, created, expires } = await ok(c.create(verified, 'week'));
  assert.equal(expires - created, week * scale);
  await delay(expires - Date.now() - 500);
  const asked = await ok(c.team(id, { op: 'ask', kind: 'logo' }));
  assert.ok(asked.expires > expires);
  assert.ok(asked.expires - asked.request.at >= readable * scale - 50);
  await delay(expires + 100 - Date.now());
  // The alarm for the first end has passed, and the report is still there.
  let last = await ok(c.owner({ op: 'answer', request: asked.request.id, value: 'absent' }));
  while (last.expires < created + longest * scale) {
    await delay(Math.max(0, last.expires - Date.now() - 400));
    const kind = last.items.length === 1 ? 'compare' : last.items.length === 2 ? 'checksum' : 'boot';
    const { request } = await ok(c.team(id, { op: 'ask', kind, reference: kind === 'compare' ? sha('x') : undefined }));
    last = await ok(c.owner({ op: 'decline', request: request.id }));
  }
  assert.equal(last.expires, created + longest * scale);
  await delay(last.expires - Date.now() + 200);
  assert.equal((await c.owner()).status, 410);
});

test('a boot image goes a day after its upload, and the report stays', async (t) => {
  const s = await start({ '../public/kiln-report.mjs': [['const day = 24 * 60 * 60 * 1000', 'const day = 1500']] });
  t.after(() => s.mf.dispose());
  const c = client(s),
    data = image();
  const { id } = await ok(c.create(verified, 'week'));
  const { request } = await ok(c.team(id, { op: 'ask', kind: 'boot' }));
  const { upload } = await ok(
    c.owner({ op: 'begin', request: request.id, sha: sha(data), size: data.length, consent: 'share-original' }),
  );
  const sent = await ok(c.piece(upload.id, 0, data));
  assert.equal(sent.items[0].gone, undefined);
  assert.equal((await c.team(id + '/boot')).status, 200);
  await delay(1800);
  assert.equal((await c.team(id + '/boot')).status, 404);
  const later = await ok(c.owner());
  assert.deepEqual([later.items[0].kind, later.items[0].size, later.items[0].gone], ['boot', data.length, true]);
  assert.equal((await (await s.mf.getR2Bucket('FILES')).list()).objects.length, 0);
});
