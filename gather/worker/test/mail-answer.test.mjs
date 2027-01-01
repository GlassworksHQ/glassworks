// Answers by email, with the real Worker and storage, and mails as Cloudflare hands them over. Nothing reaches the network.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { start } from './raw.mjs';
import { look } from '../src/mail-look.mjs';
import { languages, mailWords } from '../src/mail-words.mjs';
import { isAutomatic, isGenuine, keptText, newText } from '../src/mail-answer.mjs';
import { authResults, cloudflareResult, fieldsOf, senderOf } from '../src/mail-in.mjs';
import { replyReady, who } from '../src/mail.mjs';
import { longestText, open, optionsFor } from '../public/kiln-report.mjs';

const kiln = 'http://127.0.0.1:5174';
const domain = 'help.glassworks.dev';
const facts = { frame: 'sonoff-nspanel-pro-gen2', check: 'resourceTail', during: 'bootPrepare', copy: 'verified' };
const random = () => randomBytes(32).toString('hex');
const minute = 60_000,
  day = 24 * 60 * minute;
const workers = [];
after(() => Promise.all(workers.map((mf) => mf.dispose())));
const ok = async (response) => {
  const r = await response;
  assert.ok(r.ok, 'Expected success, got ' + r.status);
  return r.json();
};

const importObject = "import { DurableObject } from 'cloudflare:workers';";
const clock = 'globalThis.realNow ??= Date.now; Date.now = () => globalThis.realNow() + (globalThis.ahead ?? 0);\n';
async function setup({ patch = [], bindings = {}, hear, answer } = {}) {
  const mails = [];
  let ahead = 0;
  const s = await start(
    {
      // The same person has many reports here.
      'mail.mjs': [['address: 5, day: 50', 'address: 500, day: 500'], ...patch],
      'inbox.mjs': [
        [importObject, importObject + clock],
        ['  async alarm() {', '  async ring() { await this.alarm(); }\n  async peek(query) { return this.sql.exec(query).toArray(); }\n  async alarm() {'],
      ],
      'index.mjs': [
        [
          '    const url = new URL(req.url);',
          `    const url = new URL(req.url);
    // Miniflare's own way in takes no mail over 1 MB and none without a Message-ID.
    if (url.pathname === '/test-mail')
      return Promise.resolve(mailReceived({ from: url.searchParams.get('from'), to: url.searchParams.get('to'), raw: req.body }, env)).then(() => new Response('taken'), () => new Response('later', { status: 500 }));
    if (url.pathname === '/test') {
      const { ahead, call, args = [] } = await req.json();
      if (ahead !== undefined) globalThis.ahead = ahead;
      return Response.json(call ? ((await env.KILN_INBOX.get(env.KILN_INBOX.idFromName('private-v1'))[call](...args)) ?? null) : null);
    }`,
        ],
      ],
    },
    {
      unsafeTriggerHandlers: true,
      bindings: { LOCAL_DEMO: '1', RESEND_API_KEY: 'test-only', MAIL_KEY: random(), RESEND_WEBHOOK_SECRET: 'whsec_' + randomBytes(24).toString('base64'), MAIL_REPLY_DOMAIN: domain, ...bindings },
      ...(hear && { handleRuntimeStdio: hear }),
      outboundService: async (req) => {
        if (new URL(req.url).hostname === 'cloudflare-dns.com') return Response.json({ Status: 0, Answer: [{ type: 15, data: '10 mx.example.' }] });
        assert.equal(req.url, 'https://api.resend.com/emails', 'nothing else is asked for');
        mails.push(await req.json());
        return answer?.(mails.length) ?? Response.json({ id: randomUUID() });
      },
    },
  );
  workers.push(s.mf);
  const testing = (body) => fetch(s.origin + '/test', { method: 'POST', body: JSON.stringify(body) });
  const later = async (ms) => {
    ahead += ms;
    assert.equal((await testing({ ahead, call: 'ring' })).status, 200);
  };
  const peek = async (query) => (await testing({ call: 'peek', args: [query] })).json();
  const post = (path, headers, body) =>
    s.mf.dispatchFetch(s.origin + path, { method: body ? 'POST' : 'GET', headers: { ...headers, ...(body && { 'Content-Type': 'application/json' }) }, body: body && JSON.stringify(body) });
  const team = (id = '', body) => post('/kiln-reports' + (id && '/' + id), { origin: s.origin, 'X-Gather': 'inbox' }, body);
  const report = async (contact = 'robin@example.com', mail = 'en') => {
    const headers = { origin: kiln, Authorization: 'Bearer ' + random() };
    const owner = (body) => post('/kiln-reports/mine', headers, body);
    const { id } = await ok(owner({ op: 'create', facts: { ...facts, contact }, keep: 'week', mail }));
    return {
      id,
      owner,
      see: () => ok(team(id)),
      row: async () => (await ok(team())).find((r) => r.id === id),
      reply: (text = 'Try another cable.') => team(id, { op: 'reply', text }),
      ask: (kind) => ok(team(id, { op: 'ask', kind, ...(kind === 'compare' ? { reference: 'a'.repeat(64) } : {}) })),
    };
  };
  /** A raw mail, with Cloudflare's own result on top. */
  const send = async (to, { from = 'robin@example.com', envelope = from, auth = 'dmarc=pass header.from=example.com', top, sender = [`From: Robin <${from}>`], headers = [], text = 'It works now.', body, id = `<${randomUUID()}@example.com>`, real = false, type = 'text/plain; charset=utf-8' } = {}) => {
    const lines = [
      ...(top ?? [`Authentication-Results: mx.cloudflare.net; ${auth}`]),
      ...sender,
      `To: <${to}>`,
      ...(id ? ['Message-ID: ' + id] : []),
      ...headers,
      ...(body === undefined ? ['Content-Type: ' + type, '', text] : body),
    ];
    const r = await s.mf.dispatchFetch(`${s.origin}${real ? '/cdn-cgi/handler/email' : '/test-mail'}?${new URLSearchParams({ from: envelope, to })}`, { method: 'POST', body: lines.join('\r\n') });
    await r.body?.cancel();
    return { status: r.status };
  };
  /** A report with a mail about a question, and the address that leads back to it. */
  const asked = async (...args) => {
    const r = await report(...args);
    await r.ask('logo');
    const before = mails.length;
    await later(5 * minute);
    assert.equal(mails.length, before + 1);
    return { ...r, to: mails.at(-1).reply_to[0], mail: mails.at(-1) };
  };
  return { ...s, mails, later, peek, team, report, send, asked, post };
}
const answers = (r) => (r.messages ?? []).filter((m) => m.from === 'owner').map((m) => m.text);

const main = await setup();

test('an answer by email is in its report like one from Kiln, and we can write again', async () => {
  const { asked, send, mails, later } = main;
  const r = await asked();
  assert.match(r.to, /^reply\+[a-f0-9]{40}@help\.glassworks\.dev$/);
  assert.equal(r.to.includes(r.id.slice(0, 8)), false);
  assert.ok(r.mail.text.includes(mailWords('en').answerMail) && !r.mail.text.includes(mailWords('en').noReply));
  assert.equal((await r.row()).status, 'waiting');
  const before = (await r.row()).expires;
  assert.equal((await send(r.to, { real: true, text: 'There is one logo.\r\n\r\nRobin' })).status, 200);
  const seen = await r.see();
  assert.deepEqual(answers(seen), ['There is one logo.\n\nRobin']);
  assert.deepEqual(Object.keys(seen.messages[0]).sort(), ['at', 'from', 'id', 'text']);
  // The count beside Inbox and the order are those of an answer in Kiln.
  assert.deepEqual([(await r.row()).status, (await r.row()).expires], ['updated', before]);
  // Their question stays open: Kiln can still check it.
  assert.equal(seen.request.kind, 'logo');
  // The owner sees their own answer in the receipt, and nobody sees what the conversation is held together with.
  assert.deepEqual(answers(await ok(r.owner())), answers(seen));
  assert.doesNotMatch(JSON.stringify([seen, await ok(r.owner())]), /thread|begun|@example\.com>/);

  // Our reply, their answer to it, and our next one.
  assert.equal((await r.reply('Then use the first recipe.')).status, 200);
  assert.equal((await r.row()).status, 'replied');
  assert.equal((await r.reply('And another thing.')).status, 409, 'not before they answered');
  await later(5 * minute);
  await send(mails.at(-1).reply_to[0], { text: 'Done, thank you!' });
  assert.equal((await r.row()).status, 'updated');
  const last = await ok(r.reply('Great.'));
  assert.equal(last.reply.text, 'Great.');
  assert.deepEqual(last.messages.map((m) => [m.from, m.text]), [['owner', 'There is one logo.\n\nRobin'], ['team', 'Then use the first recipe.'], ['owner', 'Done, thank you!']]);
  assert.equal((await r.row()).status, 'replied');
  await later(5 * minute);
});

test('all mails of a report are one conversation in a mail app', async () => {
  const { asked, send, mails, later } = main;
  const r = await asked();
  const root = r.mail.headers.References;
  assert.match(root, /^<[a-f0-9]{40}@help\.glassworks\.dev>$/);
  assert.equal(r.mail.headers['In-Reply-To'], root);
  assert.equal(r.mail.subject, mailWords('en').question);
  await send(r.to, { id: '<one@phone.example>' });
  await r.reply();
  await later(5 * minute);
  assert.deepEqual([mails.at(-1).headers['In-Reply-To'], mails.at(-1).headers.References], ['<one@phone.example>', root + ' <one@phone.example>']);
  // The subject goes on too, and says nothing of what we wrote.
  assert.equal(mails.at(-1).subject, 'Re: ' + mailWords('en').question);
  // Each mail has an address of its own, and the older one still leads here.
  assert.notEqual(mails.at(-1).reply_to[0], r.to);
  await send(r.to, { id: '<two@phone.example>', text: 'To the first mail.' });
  assert.deepEqual(answers(await r.see()), ['It works now.', 'To the first mail.']);
  // A Message-ID that could bring a header of its own isn't used.
  await send(r.to, { id: '<three@phone example>', text: 'Third' });
  await r.reply('Again');
  await later(5 * minute);
  assert.equal(mails.at(-1).headers['In-Reply-To'], '<two@phone.example>');
});

test('a Message-ID with anything but plain signs isn’t repeated in our next mail', async () => {
  const { asked, send, mails, later } = main;
  const r = await asked();
  const { References: root } = r.mail.headers;
  for (const id of ['<a\u0085b@phone.example>', '<å@phone.example>', '<a<b@phone.example>', '<a\u00a0b@phone.example>']) await send(r.to, { id });
  assert.equal(answers(await r.see()).length, 4);
  await r.reply();
  await later(5 * minute);
  assert.equal(mails.at(-1).headers.References, root);
});

test('a letter that only looks like ours is another address', async () => {
  const env = { MAIL_KEY: 'test-only' };
  assert.equal(await who(env, 'Kim@Example.com'), await who(env, 'kim@example.com'));
  assert.notEqual(await who(env, '\u212aim@example.com'), await who(env, 'kim@example.com'));
  assert.equal(senderOf([['from', '\u212aim@example.com']]), undefined);
  const { asked, send } = main;
  const r = await asked('kim@example.com');
  await send(r.to, { from: '\u212aim@example.com' });
  assert.deepEqual(answers(await r.see()), []);
});

test('a stranger’s mail isn’t read, and one that can’t be read is over', async () => {
  let log = '';
  const hear = (...streams) => streams.forEach((stream) => stream.on('data', (data) => (log += data)));
  const { asked, send } = await setup({ hear });
  const r = await asked();
  const html = { type: 'text/html; charset=utf-8' };
  const bad = ['<svg><title/></svg>x', '<div>'.repeat(20_000) + 'x' + '</div>'.repeat(20_000)];
  const deep = Array.from({ length: 30 }, (_, n) => [`Content-Type: multipart/mixed; boundary=b${n}`, '', `--b${n}`]).flat();
  for (const text of bad) assert.equal((await send(r.to, { ...html, from: 'eve@example.com', text })).status, 200);
  await send(r.to, { from: 'eve@example.com', body: [...deep, '', 'x'] });
  await new Promise((resolve) => setTimeout(resolve, 200));
  assert.doesNotMatch(log, /Mail not read/);
  // The sender's server hears no "try again later" about a mail that will never be any better.
  for (const text of bad) assert.equal((await send(r.to, { ...html, text })).status, 200, text.slice(0, 20));
  assert.ok((await r.see()).messages?.every((m) => m.text === 'x') ?? true);
});

test('only the owner gets in: the address, the sender and the sender’s proof', async () => {
  const { asked, send } = main;
  const r = await asked();
  const good = 'dmarc=pass header.from=example.com';
  const no = {
    'somebody else': { from: 'eve@example.com' },
    'their name only': { from: 'eve@evil.example', headers: ['Reply-To: robin@example.com'] },
    'no DMARC pass': { auth: 'dmarc=fail header.from=example.com; spf=pass smtp.mailfrom=example.com' },
    'SPF alone': { auth: 'dmarc=none header.from=example.com; spf=pass smtp.mailfrom=robin@example.com' },
    'another domain’s signature': { auth: 'dmarc=none header.from=example.com; dkim=pass header.d=evil.example' },
    'a domain that only ends alike': { auth: 'dmarc=none header.from=example.com; dkim=pass header.d=ample.com' },
    'a bad signature': { auth: 'dmarc=none header.from=example.com; dkim=fail header.d=example.com' },
    'a result about another domain': { auth: 'dmarc=pass header.from=evil.example' },
    'a result about a domain above it': { auth: 'dmarc=pass header.from=com' },
    'a result that doesn’t say about whom': { auth: 'dmarc=pass' },
    'a signature, and nothing about From': { auth: 'dmarc=none; dkim=pass header.d=example.com' },
    'two addresses in From': { sender: ['From: robin@example.com, eve@evil.example'] },
    'two with names': { sender: ['From: "Robin" <robin@example.com>, Eve <eve@evil.example>'] },
    'a group': { sender: ['From: x: robin@example.com;'] },
    'an address in the name': { sender: ['From: robin@example.com <eve@example.com>'] },
    'another one in the name': { sender: ['From: eve@evil.example <robin@example.com>'] },
    'another one in single quotes': { sender: ["From: 'eve@evil.example' <robin@example.com>"] },
    'the same one and another': { sender: ['From: robin@example.com, eve@evil.example <robin@example.com>'] },
    'one that only looks the same': { sender: ['From: rob\u0131n@example.com <robin@example.com>'] },
    'a second From after a bare CR': { headers: ['From\r: eve@evil.example'] },
    'a From in the middle of a line': { headers: ['X: a\rFrom: eve@evil.example'] },
    'an automatic answer after a bare CR': { headers: ['X: a\rAuto-Submitted: auto-replied'] },
    'a zero byte': { headers: ['Auto-Submitted\0: auto-replied'] },
    'a line that is no field': { headers: ['Auto Submitted: auto-replied'] },
    'a From below a line end of another kind': { headers: ['X: a\n\nFrom: eve@evil.example'] },
    'no result': { top: [] },
    'a forged result below the real one': { top: ['Authentication-Results: mx.cloudflare.net; dmarc=fail', 'Authentication-Results: mx.cloudflare.net; ' + good] },
    'a result of another server': { top: ['Authentication-Results: mx.evil.example; ' + good] },
    'another server, then a forged one': { top: ['Authentication-Results: mx.evil.example; dmarc=fail', 'Authentication-Results: mx.cloudflare.net; ' + good] },
    'a result in what the sender chose': { auth: 'spf=pass (domain of "x; dmarc=pass; "@evil.example) smtp.mailfrom="a; dmarc=pass"@evil.example; dmarc=fail' },
    'two results': { auth: 'dmarc=fail header.from=example.com; dmarc=pass header.from=example.com' },
    // Cloudflare's own result is missing, so the first one is the sender's.
    'a forged result below another server': { top: ['Received: from a by cloudflare-email.net; x', 'Received: from b by mail.evil.example; x', 'Authentication-Results: mx.cloudflare.net; ' + good] },
    'a forged result below the sender’s own fields': { top: ['Received: from a by cloudflare-email.net; x', 'DKIM-Signature: v=1', 'Authentication-Results: mx.cloudflare.net; ' + good] },
    'a forged result, and Cloudflare’s ARC field says no': { top: ['Received: from a by cloudflare-email.net; x', 'ARC-Authentication-Results: i=1; mx.cloudflare.net; dmarc=fail header.from=example.com', 'Authentication-Results: mx.cloudflare.net; ' + good] },
    'a forged result, and its ARC field too': { top: ['ARC-Authentication-Results: i=1; mx.cloudflare.net; dmarc=fail header.from=example.com', 'ARC-Authentication-Results: i=1; mx.cloudflare.net; ' + good, 'Authentication-Results: mx.cloudflare.net; ' + good] },
    'a forged signature, and Cloudflare’s ARC field has none': { top: ['ARC-Authentication-Results: i=1; mx.cloudflare.net; dmarc=none header.from=example.com', 'Authentication-Results: mx.cloudflare.net; dmarc=none header.from=example.com; dkim=pass header.d=example.com'] },
    'an ARC field of another server': { top: ['ARC-Authentication-Results: i=1; mx.evil.example; ' + good, 'Authentication-Results: mx.cloudflare.net; ' + good] },
    'two senders': { headers: ['From: robin@example.com'], from: 'eve@evil.example' },
  };
  for (const [name, mail] of Object.entries(no)) {
    // Whoever sent it learns the same as with a mail that was taken.
    assert.equal((await send(r.to, mail)).status, 200, name);
    assert.deepEqual(answers(await r.see()), [], name);
  }
  for (const wrong of [r.to.replace(/.@/, (c) => (c[0] === '0' ? '1@' : '0@')), 'reply@' + domain, 'hi@' + domain, r.to.replace('reply+', ''), r.to.replace(domain, 'evil.example')]) await send(wrong);
  assert.deepEqual(answers(await r.see()), []);
  // A phone may write the address another way, and a domain without DMARC has its own signature.
  await send(r.to.toUpperCase(), { from: 'Robin@Example.com' });
  await send(r.to, { auth: 'dkim=pass (good) header.d=example.com header.s=a; spf=none; dmarc=none header.from=example.com', text: 'Signed' });
  // What Cloudflare puts above a mail, as seen on real ones.
  const block = ['Received: from mail.example.com (192.0.2.1)\r\n        by cloudflare-email.net (cloudflare) id x for <y>; Fri, 01 Jan 2027 10:00:00 +0000', 'ARC-Seal: i=1; a=rsa-sha256; s=cf2024-1; d=cloudflare-email.net; cv=none; b=x', 'ARC-Message-Signature: i=1; a=rsa-sha256; b=x', `ARC-Authentication-Results: i=1; mx.cloudflare.net; ${good}`, 'Received-SPF: pass (mx.cloudflare.net: x)', `Authentication-Results: mx.cloudflare.net; ${good}`, 'X-CF-SpamH-Score: 0', 'Received: from phone by mail.example.com; x', 'Authentication-Results: mail.example.com; dmarc=fail'];
  await send(r.to, { top: block, sender: ['From: "Example, Robin" (at home)\r\n <robin@example.com>'], text: 'Real' });
  await send(r.to, { sender: ['From: robin@example.com'], text: 'Plain' });
  // Some apps write the address as the name too.
  await send(r.to, { sender: ['From: Robin@example.com <robin@example.com>'], text: 'Twice' });
  await send(r.to, { sender: ["From: 'robin@example.com' <robin@example.com>"], text: 'In quotes' });
  assert.deepEqual(answers(await r.see()), ['It works now.', 'Signed', 'Real', 'Plain', 'Twice', 'In quotes']);
});

test('the address ends with the report, the contact and nothing sooner', async () => {
  const { asked, send, later, report, mails } = main;
  const gone = await asked();
  await gone.owner({ op: 'delete' });
  assert.equal((await send(gone.to)).status, 200);
  const moved = await asked();
  await ok(moved.owner({ op: 'contact', contact: 'new@example.com', mail: 'en' }));
  await send(moved.to);
  await send(moved.to, { from: 'new@example.com' });
  assert.deepEqual(answers(await moved.see()), []);
  const none = await asked();
  await ok(none.owner({ op: 'contact' }));
  await send(none.to);
  assert.deepEqual(answers(await none.see()), []);
  // Longer than the button: somebody who answers the first of two mails late is still heard.
  const r = await asked();
  await later(5 * day);
  await r.reply();
  await later(3 * day);
  await send(r.to, { text: 'A week later' });
  assert.deepEqual(answers(await r.see()), ['A week later']);
  await later(5 * day);
  assert.equal((await send(r.to)).status, 200);
  assert.ok(report && mails.length);
});

test('an answer signs nobody up again, and stopping still works after one', async () => {
  const { asked, send, mails, later, mf, origin } = main;
  for (const never of [false, true]) {
    const address = never ? 'never@example.com' : 'stop@example.com';
    const r = await asked(address);
    const stop = new URL(/<(.+)>/.exec(r.mail.headers['List-Unsubscribe'])[1]);
    await mf.dispatchFetch(origin + stop.pathname + stop.search, { method: 'POST', body: new URLSearchParams(never ? { never: '1' } : { stop: '1' }) });
    await send(r.to, { from: address, text: 'Still here' });
    assert.deepEqual(answers(await r.see()), ['Still here']);
    const before = mails.length;
    assert.equal((await r.reply()).status, 200);
    await later(10 * minute);
    assert.equal(mails.length, before, address);
    assert.equal((await ok(r.owner())).mail, 'stopped');
  }
});

test('nobody wrote an automatic answer, and our own mails are none', async () => {
  const { asked, send } = main;
  const r = await asked();
  for (const headers of [['Auto-Submitted: auto-replied'], ['AUTO-SUBMITTED: auto-generated (vacation)'], ['Precedence: bulk'], ['Precedence: auto_reply'], ['List-Id: <x.example>'], ['X-Auto-Response-Suppress: All'], ['X-Autoreply: yes']])
    await send(r.to, { headers });
  await send(r.to, { envelope: '' });
  await send(r.to, { envelope: 'MAILER-DAEMON@example.com' });
  await send(r.to, { type: 'multipart/report; boundary=x' });
  assert.deepEqual(answers(await r.see()), []);
  await send(r.to, { headers: ['Auto-Submitted: no', 'Precedence: normal'] });
  assert.equal(answers(await r.see()).length, 1);
  const own = await asked('hi@' + domain);
  await send(own.to, { from: 'hi@' + domain });
  assert.deepEqual(answers(await own.see()), []);
});

test('the same mail twice is one answer, also when both come at once', async () => {
  const { asked, send } = main;
  const r = await asked();
  const mail = { id: '<same@phone.example>' };
  await Promise.all([send(r.to, mail), send(r.to, mail), send(r.to, mail)]);
  await send(r.to, mail);
  // Without a Message-ID too, when it takes another way, and also when it is so long that only its beginning is read.
  const date = ['Date: Fri, 01 Jan 2027 10:00:00 +0000'];
  const good = 'dmarc=pass header.from=example.com';
  const way = (n) => [`Received: from server${'x'.repeat(n)} by cloudflare-email.net; x`, `Authentication-Results: mx.cloudflare.net; ${good}`, `Received: from ${n} by mail.example.com; x`];
  const long = ['Content-Type: multipart/mixed; boundary=x', '', '--x', 'Content-Type: text/plain', '', 'A long one', '--x', 'Content-Type: image/jpeg', 'Content-Disposition: attachment; filename=a.jpg', '', ('y'.repeat(76) + '\r\n').repeat(20_000), '--x--'];
  for (const n of [1, 50, 900]) await send(r.to, { id: '', headers: date, top: way(n), text: 'Without an id' });
  for (const n of [1, 50, 900]) await send(r.to, { id: '', headers: date, top: way(n), body: long });
  assert.deepEqual(answers(await r.see()), ['It works now.', 'Without an id', 'A long one']);
  // Another one is another one: in its text, or written at another time.
  await send(r.to, { id: '', headers: date, top: way(1), text: 'Without an id 2' });
  await send(r.to, { id: '', headers: ['Date: Fri, 01 Jan 2027 10:05:00 +0000'], top: way(1), text: 'Without an id' });
  assert.deepEqual(answers(await r.see()).slice(3), ['Without an id 2', 'Without an id']);
});

test('no more than the limits, and a full day comes again later', async () => {
  const { asked, send, later } = await setup({ patch: [['{ report: 20, day: 200 }', '{ report: 3, day: 5 }']] });
  const one = await asked(),
    two = await asked();
  for (let n = 1; n <= 5; n++) assert.equal((await send(one.to, { text: 'One ' + n })).status, 200);
  assert.deepEqual(answers(await one.see()), ['One 1', 'One 2', 'One 3']);
  const tries = [];
  for (let n = 1; n <= 3; n++) tries.push((await send(two.to, { text: 'Two ' + n, id: `<${n}@two.example>` })).status);
  // Cloudflare answers the third with "try again later", and the sender's own server does.
  assert.deepEqual([tries[0], tries[1], tries[2] >= 500], [200, 200, true]);
  await later(day);
  assert.equal((await send(two.to, { text: 'Two 3', id: '<3@two.example>' })).status, 200);
  assert.deepEqual(answers(await two.see()), ['Two 1', 'Two 2', 'Two 3']);
});

const kinds = ['logo', 'blocks', 'compare', 'checksum', 'boot'];
/** Uses up a report's five mails: each question is declined in Kiln, which says nothing about the address. */
async function five({ report, mails, later }) {
  const r = await report();
  const before = mails.length;
  for (const kind of kinds) {
    const { request } = await r.ask(kind);
    await later(5 * minute);
    await ok(r.owner({ op: 'decline', request: request.id }));
  }
  assert.equal(mails.length, before + 5);
  return { ...r, to: mails.at(-1).reply_to[0] };
}

test('the sixth message isn’t mailed and says so, and an answer by email starts the count again', async () => {
  const { send, mails, later } = main;
  const r = await five(main);
  assert.equal((await r.see()).unmailed, undefined);
  const before = mails.length;
  // What was sent back says it at once, and so does every later look at it.
  assert.equal((await ok(r.reply('The sixth.'))).unmailed, true);
  await later(60 * minute);
  assert.deepEqual([mails.length, (await r.see()).unmailed], [before, true]);

  // They answer the fifth. So the address is theirs, and the sixth, which they never saw, goes out.
  await send(r.to, { text: 'I am here' });
  assert.equal((await r.see()).unmailed, undefined);
  await later(4 * minute);
  assert.equal(mails.length, before);
  await later(minute);
  await later(60 * minute);
  assert.equal(mails.length, before + 1);
  assert.match(mails.at(-1).text, /> The sixth\./);

  // From then on it goes back and forth, and there is always a mail left.
  for (let n = 2; n <= 5; n++) {
    await send(mails.at(-1).reply_to[0], { text: 'Answer ' + n });
    assert.equal((await ok(r.reply('Reply ' + n))).unmailed, undefined);
    await later(5 * minute);
    assert.equal(mails.length, before + n);
  }
});

test('only an answer that is taken starts the count again', async () => {
  const { send, mails, later } = main;
  const r = await five(main);
  await r.reply('The sixth.');
  const before = mails.length;
  await send(r.to, { from: 'eve@example.com' });
  await send(r.to, { auth: 'dmarc=fail' });
  await send(r.to, { headers: ['Auto-Submitted: auto-replied'] });
  await send(r.to, { text: '> only what we wrote' });
  await later(60 * minute);
  assert.deepEqual([mails.length, (await r.see()).unmailed], [before, true]);
});

test('a message somebody saw in Kiln isn’t mailed after all, and stopped mails stay stopped', async () => {
  const { send, mails, later, mf, origin } = main;
  const seen = await five(main);
  const { reply } = await ok(seen.reply('The sixth.'));
  await ok(seen.owner({ op: 'seen', at: reply.at }));
  assert.equal((await seen.see()).unmailed, undefined);
  const before = mails.length;
  await send(seen.to, { text: 'Saw it' });
  await later(60 * minute);
  assert.equal(mails.length, before);

  const stopped = await five(main);
  const all = mails.length;
  assert.equal((await ok(stopped.reply('The sixth.'))).unmailed, true);
  const stop = new URL(/<(.+)>/.exec(mails.at(-1).headers['List-Unsubscribe'])[1]);
  await mf.dispatchFetch(origin + stop.pathname + stop.search, { method: 'POST', body: new URLSearchParams({ stop: '1' }) });
  // That is what counts now.
  assert.deepEqual([(await stopped.see()).unmailed, (await stopped.see()).mail], [undefined, 'stopped']);
  await send(stopped.to, { text: 'No more mails please' });
  await ok(stopped.reply('Understood.'));
  await later(60 * minute);
  // Nobody has to be told that there was no mail left for somebody who wants none.
  assert.deepEqual([mails.length, (await stopped.see()).unmailed], [all, undefined]);
});

/** Four mails are out, and the fifth gets `answer` from Resend. `old`: the address in the fourth. */
async function fifth(answer) {
  let now;
  const s = await setup({ answer: () => now?.() });
  const r = await s.report();
  for (const kind of kinds.slice(0, 4)) {
    const { request } = await r.ask(kind);
    await s.later(5 * minute);
    await ok(r.owner({ op: 'decline', request: request.id }));
  }
  const old = s.mails.at(-1).reply_to[0];
  await r.ask(kinds[4]);
  now = () => answer(r);
  await s.later(5 * minute);
  now = undefined;
  assert.equal(s.mails.length, 5);
  const sixth = () => s.mails.filter((mail) => mail.text.includes('> The sixth.'));
  return { ...s, r, old, sixth };
}
const full = () => Response.json({ name: 'daily_quota_exceeded' }, { status: 429 });

test('a message that the fifth mail still takes along is mailed once', async () => {
  for (const during of [false, true]) {
    // It is written after Resend refused the fifth, or just while it does.
    const s = await fifth(async (r) => {
      if (during) assert.equal((await ok(r.reply('The sixth.'))).unmailed, true);
      return full();
    });
    if (!during) assert.equal((await ok(s.r.reply('The sixth.'))).unmailed, undefined, 'it is in line');
    await s.later(day);
    assert.deepEqual([s.sixth().length, (await s.r.see()).unmailed], [1, undefined]);
    await s.send(s.sixth()[0].reply_to[0], { text: 'Got it' });
    for (let n = 0; n < 3; n++) await s.later(60 * minute);
    assert.equal(s.sixth().length, 1);
  }
});

test('an answer to an older mail lets the sixth message go out, also while the fifth is tried again', async () => {
  const s = await fifth(() => new Response(null, { status: 500 }));
  assert.equal((await ok(s.r.reply('The sixth.'))).unmailed, true);
  await s.send(s.old, { text: 'About the fourth' });
  for (let n = 0; n < 3; n++) await s.later(60 * minute);
  assert.deepEqual([s.sixth().length, (await s.r.see()).unmailed], [1, undefined]);
});

test('an answer never lifts the limits of a day', async () => {
  const s = await setup({ patch: [['address: 500, day: 500', 'address: 5, day: 500']] });
  const r = await five(s);
  await s.send(r.to);
  await ok(r.reply('The sixth.'));
  await s.later(5 * minute);
  await s.later(60 * minute);
  assert.equal(s.mails.length, 5, 'it waits for the next day');
  await s.later(day);
  assert.equal(s.mails.length, 6);
  assert.match(s.mails[5].text, /> The sixth\./);
});

test('files are counted and not kept, whatever else the mail app adds', async () => {
  const { asked, send, peek } = main;
  const r = await asked();
  const part = (type, more = [], data = 'AAAA') => ['--b', 'Content-Type: ' + type, 'Content-Transfer-Encoding: base64', ...more, '', data];
  const mail = (...parts) => ({ body: ['Content-Type: multipart/mixed; boundary=b', '', '--b', 'Content-Type: text/plain', '', 'See the picture', ...parts.flat(), '--b--'] });
  const own = part('image/png; name=glassworks.png', ['Content-Disposition: inline; filename=glassworks.png', 'Content-ID: <mark>']);
  const key = part('application/pgp-keys', ['Content-Disposition: attachment; filename=publickey.asc']);
  await send(r.to, mail(own, key));
  await send(r.to, mail(own, key, part('image/jpeg', ['Content-Disposition: attachment; filename=secret-name.jpg'])));
  // A photo is larger than what is read. The one after it still counts.
  const photo = part('image/jpeg', ['Content-Disposition: attachment; filename=a.jpg'], ('A'.repeat(76) + '\r\n').repeat(20_000));
  await send(r.to, mail(photo, photo, photo));
  await send(r.to, { body: ['Content-Type: multipart/mixed; boundary=b', '', ...photo, '--b--'] });
  const seen = (await r.see()).messages;
  assert.deepEqual(seen.map((m) => [m.text, m.files]), [['See the picture', undefined], ['See the picture', 1], ['See the picture', 3], [undefined, 1]]);
  assert.doesNotMatch(JSON.stringify(await peek('SELECT * FROM reports')), /secret-name/);
});

test('a mail that only has HTML becomes its text, without what it quotes', async () => {
  const { asked, send } = main;
  const r = await asked();
  const html = `<html><head><title>no</title><style>p{color:red}</style></head><body><div>Hello &amp; thanks,<br>it&#8217;s &lt;b&gt;fine&lt;/b&gt;&nbsp;now.</div><p>Second<script>alert(1)</script></p>
<div class="gmail_quote"><div class="gmail_attr">On Fri, 1 Jan 2027 at 10:00, Glassworks &lt;<a href="x">hi@help.glassworks.dev</a>&gt; wrote:<br></div><blockquote><h1>A question</h1><div>Is there a second logo?</div></blockquote></div></body></html>`;
  await send(r.to, { type: 'text/html; charset=utf-8', text: html });
  assert.deepEqual(answers(await r.see()), ['Hello & thanks,\nit’s <b>fine</b> now.\n\nSecond']);
});

test('what is private or hidden in an answer isn’t kept', async () => {
  const { asked, send } = main;
  const r = await asked();
  await send(r.to, { text: 'ssid: "My Home"\r\nserial=ABC123\r\nIt is at 192.168.1.20\u202e and ok\u0007' });
  const [text] = answers(await r.see());
  assert.doesNotMatch(text, /My Home|ABC123|192\.168|[\u202e\u0007]/);
  assert.match(text, /and ok$/);
  await send(r.to, { text: 'word '.repeat(600) });
  const long = (await r.see()).messages[1];
  assert.ok(long.cut && long.text.length <= longestText && long.text.endsWith('word…'));
});

test('a tab hides nothing private', () => {
  for (const [text, kept] of [
    ['It stopped.\npass\tword=hunter2\nThen it was blue.', 'It stopped.\n[redacted]\nThen it was blue.'],
    ['SSID\tHomeNet and pass\tword=hunter2', 'SSID [redacted]'],
    ['pass\tword\n=hunter2', '[redacted]'],
    ['SSID\tHomeNet', 'SSID [redacted]'],
    // Nothing private in it: the tab stays.
    ['Step\t80%', 'Step\t80%'],
  ]) {
    assert.equal(keptText(text).text, kept);
    assert.doesNotMatch(keptText(text).text, /hunter2|HomeNet/);
  }
});

test('signs that ordinary writing needs stay, and a mail’s own control characters do nothing', async () => {
  const { asked, send } = main;
  const r = await asked();
  // Persian and an emoji of three, which both need a joiner.
  const text = 'نمی\u200cشود 👩\u200d🔧 it stopped';
  await send(r.to, { text });
  // Inside, these two mark where a quote begins and ends.
  await send(r.to, { type: 'text/html; charset=utf-8', text: '<p>Before</p><p>\u0001</p><p>After</p><p>\u0002</p>' });
  const [plain, html] = answers(await r.see());
  assert.equal(plain, text);
  assert.ok(html.includes('Before') && html.includes('After') && !html.includes('>'), html);
});

test('only a whole domain turns answers on', () => {
  const ready = (MAIL_REPLY_DOMAIN) => replyReady({ RESEND_API_KEY: 'x', MAIL_KEY: 'x', RESEND_WEBHOOK_SECRET: 'x', MAIL_REPLY_DOMAIN });
  for (const good of ['help.example.com', 'Help.Example.com', 'a-1.example']) assert.equal(ready(good), true, good);
  for (const bad of [undefined, '', 'example', '.', 'example.', '.example.com', 'help..example.com', 'help.example.com/x', 'a@example.com', 'help.example.com ', 'help.exämple.com']) assert.equal(ready(bad), false, bad);
  assert.equal(replyReady({ MAIL_REPLY_DOMAIN: 'help.example.com' }), false, 'without a mail service');
});

test('without a domain for them, mails say nobody reads replies, and nothing comes in', async () => {
  const s = await setup({ bindings: { MAIL_REPLY_DOMAIN: '' } });
  const r = await s.report();
  await r.ask('logo');
  await s.later(5 * minute);
  const mail = s.mails[0];
  assert.equal(mail.reply_to, undefined);
  assert.ok(mail.text.includes(mailWords('en').noReply) && !mail.text.includes(mailWords('en').answerMail));
  assert.equal((await s.send('reply+' + 'a'.repeat(40) + '@' + domain)).status, 200);
  const offers = (w) => ok(w.post('/kiln-reports/offers', { origin: kiln }));
  assert.deepEqual([await offers(s), await offers(main)], [{ week: true, mail: true }, { week: true, mail: true, answers: true }]);
  // The inbox hears it with the report, also in the answer to a reply. The owner's own view doesn't need it.
  const other = await main.report();
  assert.deepEqual([(await r.see()).answers, (await ok(r.reply())).answers], [undefined, undefined]);
  assert.deepEqual([(await other.see()).answers, (await ok(other.reply())).answers], [true, true]);
  assert.equal((await ok(other.owner())).answers, undefined);
});

test('a retry has the same address, subject and conversation, whatever is set up by then', async () => {
  const { report, mails, later, send } = await setup({ answer: (n) => (n < 3 ? new Response(null, { status: 500 }) : undefined) });
  const r = await report();
  await r.ask('logo');
  await later(5 * minute);
  // They have it, although we never heard so. Their answer ends the retries.
  await send(mails[0].reply_to[0], { id: '<early@phone.example>' });
  await later(60 * minute);
  assert.equal(mails.length, 1);
  await r.reply();
  await later(5 * minute);
  await later(60 * minute);
  assert.equal(mails.length, 3);
  assert.deepEqual(mails[1], mails[2]);
});

test('nothing of a mail is in a log', async () => {
  let log = '';
  const hear = (...streams) => streams.forEach((stream) => stream.on('data', (data) => (log += data)));
  const { asked, send } = await setup({ hear });
  const r = await asked();
  await send(r.to, { text: 'quiet words' });
  // Too deep to be read, and not the sender's fault alone.
  const deep = Array.from({ length: 30 }, (_, n) => [`Content-Type: multipart/mixed; boundary=b${n}`, '', `--b${n}`]).flat();
  await send(r.to, { body: [...deep, 'Content-Type: text/plain', '', 'quiet words'] });
  await send(r.to, { from: 'eve@example.com' });
  for (let i = 0; i < 50 && !log; i++) await new Promise((resolve) => setTimeout(resolve, 20));
  assert.match(log, /Mail not read/, 'the test hears the log');
  assert.doesNotMatch(log, /quiet words|robin|eve@|reply\+|Message-ID/i);
});

test('a broken mail is dropped, and what was kept goes with its report', async () => {
  const { asked, send, later, peek } = await setup();
  const r = await asked();
  for (const body of [[''], ['Content-Type: multipart/mixed; boundary=b', '', '--b'], ['X: ' + 'y'.repeat(70_000), '', 'text'], ['Content-Type: text/plain', '', '   ']]) assert.equal((await send(r.to, { body })).status, 200);
  assert.deepEqual(answers(await r.see()), []);
  await send(r.to);
  assert.equal((await peek('SELECT * FROM answers')).length, 1);
  await r.owner({ op: 'delete' });
  await later(day);
  for (const table of ['answers', 'mails']) assert.deepEqual(await peek('SELECT * FROM ' + table), [], table);
  assert.doesNotMatch(JSON.stringify(await peek('SELECT * FROM reports')), /robin|works now/);
});

// How mail apps answer. What they add below or around our mail goes, what somebody typed stays.
const ours = (language) => look('report', language, { open: 'https://kiln.example/#open=' + 'a'.repeat(80), stop: 'https://s.example', privacy: 'https://p.example' }, { text: 'Is there a second logo?\n\nPlease look.', answer: 'x' }).text;
const quoted = (text) => text.replace(/^/gm, '> ');
test('only what is new is kept, from every mail app and in every language', () => {
  const intro = {
    en: 'On Fri, Jan 1, 2027 at 10:00 AM Glassworks <hi@help.glassworks.dev> wrote:',
    de: 'Am Fr., 1. Jan. 2027 um 10:00 Uhr schrieb Glassworks <hi@help.glassworks.dev>:',
    fr: 'Le ven. 1 janv. 2027 à 10:00, Glassworks <hi@help.glassworks.dev> a écrit :',
    es: 'El vie, 1 ene 2027 a las 10:00, Glassworks (<hi@help.glassworks.dev>) escribió:',
    it: 'Il giorno ven 1 gen 2027 alle ore 10:00 Glassworks <hi@help.glassworks.dev> ha scritto:',
    nl: 'Op vr 1 jan 2027 om 10:00 schreef Glassworks <hi@help.glassworks.dev>:',
    pl: 'pt., 1 sty 2027 o 10:00 Glassworks <hi@help.glassworks.dev> napisał(a):',
    'pt-BR': 'Em sex., 1 de jan. de 2027 às 10:00, Glassworks <hi@help.glassworks.dev> escreveu:',
    sv: 'Den fre 1 jan. 2027 kl 10:00 skrev Glassworks <hi@help.glassworks.dev>:',
  };
  assert.deepEqual(Object.keys(intro).sort(), [...languages].sort());
  const mine = 'Yes, there are two.\n\nThe second one is blue: see below.';
  for (const language of languages) {
    const line = intro[language];
    const wrapped = line.replace(' <hi@', '\n<hi@');
    const all = quoted(ours(language));
    for (const [name, mail] of Object.entries({
      'above the quote': `${mine}\n\n${line}\n\n${all}\n`,
      'a wrapped line': `${mine}\n\n${wrapped}\n${all}`,
      'below the quote': `${line}\n${all}\n\n${mine}\n`,
      'no marks before the quote': `${mine}\n\n${line}\n\n${ours(language)}`,
      'a signature': `${mine}\n\n-- \nRobin\n+49 30 1234\n\n${line}\n${all}`,
      'a signature at the end': `${line}\n${all}\n\n${mine}\n\n-- \nRobin`,
      'an old mail app': `${mine}\r\n\r\n${line}\r\n${all.replaceAll('\n', '\r\n')}`,
    }))
      assert.equal(newText(mail), mine, language + ', ' + name);
  }
  const outlook = `${mine}\n\n________________________________\nVon: Glassworks <hi@help.glassworks.dev>\nGesendet: Freitag, 1. Januar 2027 10:00\nAn: robin@example.com\nBetreff: Eine Frage\n\n${ours('de')}`;
  assert.equal(newText(outlook), mine);
  assert.equal(newText(outlook.replace(/_{5,}/, '-----Ursprüngliche Nachricht-----')), mine);
  for (const line of ['Sent from my iPhone', 'Von meinem iPhone gesendet', 'Envoyé de mon iPhone', 'Enviado desde mi iPhone', 'Inviato da iPhone', 'Verzonden vanaf mijn iPhone', 'Wysłane z iPhone’a', 'Skickat från min iPhone', 'Get Outlook for Android', 'Sent with Proton Mail secure email.'])
    assert.equal(newText(`${mine}\n\n${line}\n\n${intro.en}\n${quoted(ours('en'))}`), mine, line);
});

test('when in doubt, more is kept', () => {
  // Answers between our lines keep what they are about.
  assert.equal(newText('> One\n> Two\n> Three\n> Is it blue?\nYes.\n\n> And round?\nNo.\n'), '> …\n> Two\n> Three\n> Is it blue?\n\nYes.\n\n> And round?\n\nNo.');
  for (const text of [
    'Glassworks 1.3 shows this:\nError 5',
    'I wrote at 10:00:\nhello',
    'From: my own notes\nIt is blue.',
    'Sent with the other cable it works.',
    'First\n--\nmore\n' + 'line\n'.repeat(20).trim(),
    'a > b\n\nc',
  ])
    assert.equal(newText(text), text);
  assert.equal(newText(quoted('only our mail')), '');
  // A hostile text costs no more than a long one.
  for (const text of ['>\n'.repeat(90_000), 'Glassworks 1:\n'.repeat(14_000), ':'.repeat(190_000), '-- \n'.repeat(45_000), '<(" '.repeat(45_000),
    // Lines of blanks or letters where a mail app's own line might be.
    `from: glassworks\n${' '.repeat(60_000)}x\nAb: 1\nCd: 2`, `from${' '.repeat(60_000)}glassworks\nAb: 1\nCd: 2`, `from: glassworks\n${('a '.repeat(450) + '\n').repeat(200)}`, `from: glassworks\n${(' *'.repeat(450) + '\n').repeat(200)}`, `${'a'.repeat(150_000)}\nGlassworks:\n> x`, `${('a'.repeat(900) + '\nGlassworks:\n> x\n').repeat(200)}`, `${'-'.repeat(60_000)}a\nfrom: glassworks\nAb: 1\nCd: 2`]) {
    const at = performance.now();
    newText(text);
    keptText(text);
    assert.ok(performance.now() - at < 1500, text.slice(0, 12));
  }
});

test('Cloudflare’s result is read as written, and nothing in it can pretend', () => {
  const real =
    'mx.cloudflare.net; dkim=pass header.d=example.com header.s=s1 header.b=AbC/1; dmarc=pass header.from=example.com policy.dmarc=reject; spf=none (mx.cloudflare.net: no SPF records found for postmaster@mail.example.com) smtp.helo=mail.example.com; spf=pass (mx.cloudflare.net: domain of a@example.com designates 192.0.2.1 as permitted sender) smtp.mailfrom=a@example.com; arc=none smtp.remote-ip=192.0.2.1';
  assert.deepEqual(authResults(real), { dmarc: 'pass', from: 'example.com', dkim: ['example.com'] });
  assert.equal(authResults(real.replace('header.from=example.com', 'header.from=example.com header.from=evil.example')).dmarc, undefined);
  assert.equal(cloudflareResult([['x-cf-spamh-score', '0'], ['authentication-results', real]]).dmarc, 'pass');
  assert.equal(cloudflareResult([['subject', 'x'], ['authentication-results', real]]).dmarc, undefined);
  for (const bad of ['', 'dmarc=pass', 'mx.cloudflare.net.evil.example; dmarc=pass', '(mx.cloudflare.net;) evil; dmarc=pass', 'mx.cloudflare.net; (dmarc=pass', 'mx.cloudflare.net; "dmarc=pass', 'mx.cloudflare.net; dmarc=pass; dmarc=pass', 'mx.cloudflare.net; spf=pass (a (b) ; dmarc=pass ) x'])
    assert.equal(authResults(bad).dmarc, undefined, bad);
  assert.equal(isGenuine('a@mail.example.com', { dmarc: 'none', from: 'mail.example.com', dkim: ['example.com'] }), true);
  for (const dkim of [['com'], ['le.com'], ['sub.example.com'], ['']]) assert.equal(isGenuine('a@example.com', { dmarc: 'none', from: 'example.com', dkim }), false, String(dkim));
  for (const dmarc of ['fail', 'temperror', undefined]) assert.equal(isGenuine('a@example.com', { dmarc, from: 'example.com', dkim: ['example.com'] }), false, dmarc);
  const bytes = (text) => new TextEncoder().encode(text);
  assert.deepEqual(fieldsOf(bytes('A: 1\r\n 2\r\nb:\tx\r\nA: 3\r\n\r\nC: body')), [['a', '1 2'], ['b', 'x'], ['a', '3']]);
  assert.deepEqual(fieldsOf(bytes('A: 1\nB: 2\n\nC: 3')), [['a', '1'], ['b', '2']]);
  for (const bad of ['A: 1\r\nB: 2', 'A: 1\r\nnot a field\r\n\r\n', 'A: 1\rB: 2\r\n\r\n', 'A: 1\0\r\n\r\n', 'A: 1\r\nB: 2\n\nC: 3\r\n\r\n']) assert.deepEqual(fieldsOf(bytes(bad)), [], JSON.stringify(bad));
  assert.equal(isAutomatic([], 'a@example.com'), false);
});

test('a reply closes a report only until the owner answers it', () => {
  const base = { check: 'resourceTail', copy: 'verified', items: [] };
  const reply = { text: 'x', at: 10 };
  assert.equal(open(base), true);
  assert.equal(open({ ...base, reply }), false);
  assert.equal(open({ ...base, reply, messages: [{ from: 'owner', at: 9 }, { from: 'team', at: 11 }] }), false);
  assert.equal(open({ ...base, reply, messages: [{ from: 'owner', at: 11 }] }), true);
  assert.deepEqual(optionsFor({ ...base, reply }), []);
  assert.ok(optionsFor({ ...base, reply, messages: [{ from: 'owner', at: 11 }] }).length);
});
