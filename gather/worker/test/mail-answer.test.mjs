// Answers by email, with the real Worker and storage, and a pretend Resend that received them. Nothing reaches the network.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { createHmac, randomBytes, randomUUID } from 'node:crypto';
import { ownLog, start } from './raw.mjs';
import { look } from '../src/mail-look.mjs';
import { languages, mailWords } from '../src/mail-words.mjs';
import { isAutomatic, isGenuine, keptText, newText, wholeText } from '../src/mail-answer.mjs';
import { senderOf } from '../src/mail-in.mjs';
import { canProve, replyReady, who } from '../src/mail.mjs';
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
// Every clock here starts at noon of the next UTC day: the limits count by those days, and a test shouldn't depend on when it runs.
const noon = new Date().setUTCHours(36, 0, 0, 0) - Date.now();
const clock = `globalThis.realNow ??= Date.now; Date.now = () => globalThis.realNow() + (globalThis.ahead ?? ${noon});\n`;
const key = 'read-' + random();
const passed = { spf: 'pass', dkim: 'pass', dmarc: 'pass' };
/** `answer` is what Resend says to a mail of ours, and `read` what it says when one it received is asked for. */
async function setup({ patch = [], inbox = [], bindings = {}, hear, answer, read, dns } = {}) {
  const mails = [],
    stored = new Map(),
    /** Every time a received mail was asked for. */
    gets = [],
    /** Whatever else was asked for, and never should be. */
    strange = [],
    /** The names whose TXT records were asked for. */
    lookups = [],
    secret = randomBytes(24).toString('base64');
  let ahead = noon;
  const s = await start(
    {
      // The same person has many reports here.
      'mail.mjs': [['address: 5, day: 50', 'address: 500, day: 500'], ...patch],
      'inbox.mjs': [
        ...inbox,
        [importObject, importObject + clock],
        ['  async alarm() {', '  async ring() { await this.alarm(); }\n  async peek(query) { return this.sql.exec(query).toArray(); }\n  async alarm() {'],
      ],
      'index.mjs': [
        [
          '    const url = new URL(req.url);',
          `    const url = new URL(req.url);
    if (url.pathname === '/test') {
      const { ahead, call, args = [] } = await req.json();
      if (ahead !== undefined) globalThis.ahead = ahead;
      return Response.json(call ? ((await env.KILN_INBOX.get(env.KILN_INBOX.idFromName('private-v1'))[call](...args)) ?? null) : null);
    }`,
        ],
      ],
    },
    {
      bindings: { LOCAL_DEMO: '1', RESEND_API_KEY: 'test-only', MAIL_KEY: random(), RESEND_WEBHOOK_SECRET: 'whsec_' + secret, RESEND_READ_KEY: key, MAIL_REPLY_DOMAIN: domain, ...bindings },
      ...(hear && { handleRuntimeStdio: hear }),
      outboundService: async (req) => {
        const url = new URL(req.url);
        if (url.hostname === 'cloudflare-dns.com') {
          const [name, type] = ['name', 'type'].map((key) => url.searchParams.get(key));
          if (type === 'TXT') lookups.push(name);
          if (type === 'TXT' && dns) return dns(name);
          return Response.json({ Status: 0, Answer: [type === 'TXT' ? { type: 16, data: '"v=DMARC1; p=none"' } : { type: 15, data: '10 mx.example.' }] });
        }
        const [, id] = /^https:\/\/api\.resend\.com\/emails\/receiving\/([^/?]+)\?html_format=cid$/.exec(req.url) ?? [];
        if (id) {
          gets.push({ id, method: req.method, authorization: req.headers.get('authorization') });
          return (await read?.(id, gets.length, stored)) ?? (stored.has(id) ? Response.json(stored.get(id)) : Response.json({ name: 'not_found' }, { status: 404 }));
        }
        if (req.url !== 'https://api.resend.com/emails') strange.push(req.url);
        assert.equal(req.headers.get('authorization'), 'Bearer test-only', 'mails go out with the key that can only send');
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
  /** A signed event of Resend's webhook. */
  const event = async (type, data, { change = '', at = Math.floor((Date.now() + ahead) / 1000) } = {}) => {
    const name = randomUUID(),
      body = JSON.stringify({ type, created_at: new Date().toISOString(), data });
    const sign = createHmac('sha256', Buffer.from(secret, 'base64')).update(`${name}.${at}.${body}`).digest('base64');
    const r = await fetch(s.origin + '/mail/events', { method: 'POST', headers: { 'svix-id': name, 'svix-timestamp': String(at), 'svix-signature': 'v1,' + sign }, body: body + change });
    await r.body?.cancel();
    return { status: r.status };
  };
  /**
   * Resend received a mail and says so. `mail` is what it has that isn't usual, `told` what its event says differently, and
   * `email` its own id of the mail.
   */
  const send = async (to, { from = 'robin@example.com', field = `Robin <${from}>`, auth = passed, headers = {}, text = 'It works now.', html = null, id = `<${randomUUID()}@example.com>`, files = [], email = randomUUID(), mail = {}, told = {}, ...signed } = {}) => {
    const about = { from, to: [to], cc: [], bcc: [], received_for: [], subject: 'Re: A question', message_id: id || null, attachments: files };
    stored.set(email, { object: 'email', id: email, ...about, text, html, html_format: 'cid', headers: { ...(field !== undefined && { from: field }), 'return-path': from, ...headers }, authentication: auth, raw: { download_url: 'https://raw.example/never', expires_at: '2027-01-01T00:00:00Z' }, ...mail });
    return event('email.received', { email_id: email, ...about, ...told }, signed);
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
  return { ...s, mails, stored, gets, strange, lookups, testing, later, peek, team, report, send, event, asked, post };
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
  assert.equal((await send(r.to, { text: 'There is one logo.\r\n\r\nRobin' })).status, 200);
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
  assert.equal(senderOf('\u212aim@example.com', ['\u212aim@example.com']), undefined);
  assert.equal(senderOf('kim@example.com', ['\u212aim@example.com']), undefined);
  const { asked, send } = main;
  const r = await asked('kim@example.com');
  await send(r.to, { from: '\u212aim@example.com' });
  assert.deepEqual(answers(await r.see()), []);
});

test('a mail that can’t be read is over', async () => {
  const { asked, send } = main;
  const r = await asked();
  const bad = ['<svg><title/></svg>x', '<div>'.repeat(20_000) + 'x' + '</div>'.repeat(20_000)];
  // Resend hears no "send it again" about a mail that will never be any better.
  for (const html of bad) assert.equal((await send(r.to, { text: null, html })).status, 200, html.slice(0, 20));
  assert.ok((await r.see()).messages?.every((m) => m.text === 'x') ?? true);
});

test('mail that is none of our business ends with its event: nothing is asked for, stored or logged', async () => {
  let log = '';
  const hear = (...streams) => streams.forEach((stream) => stream.on('data', (data) => (log += data)));
  const s = await setup({ hear });
  const r = await s.asked();
  const before = JSON.stringify(await s.peek('SELECT * FROM reports'));
  const wrong = r.to.replace(/.@/, (c) => (c[0] === '0' ? '1@' : '0@'));
  for (const [name, mail] of Object.entries({
    'another domain of the account': { to: 'someone@other.example' },
    'another domain, with an address like ours': { to: r.to.replace(domain, 'other.example') },
    'a domain below ours': { to: r.to.replace('@', '@x.') },
    'another address of our domain': { to: 'hi@' + domain },
    'an address without its secret': { to: 'reply@' + domain },
    'without the plus': { to: r.to.replace('reply+', '') },
    'a guessed address': { to: wrong },
    'a longer address': { to: r.to.replace('@', '0@') },
    'two in one': { to: r.to + '@other.example' },
    'a stranger who knows the address': { to: r.to, from: 'eve@example.com' },
  })) {
    assert.equal((await s.send(mail.to, mail)).status, 200, name);
    assert.deepEqual(s.gets, [], name);
  }
  // Nor an event that isn't one.
  for (const data of [undefined, null, 'x', [], {}, { to: r.to }, { to: [null, 7, {}], from: 'robin@example.com', email_id: randomUUID() }, { to: [r.to] }, { to: [r.to], from: 'robin@example.com' }, { to: [r.to], from: ['robin@example.com'], email_id: randomUUID() }])
    assert.equal((await s.event('email.received', data)).status, 200, JSON.stringify(data));
  // An id that could lead to another part of Resend's API.
  for (const email of ['../domains', '%2e%2e/api-keys', randomUUID() + '/attachments', randomUUID() + '?x=', randomUUID().toUpperCase(), randomUUID() + '\n', '']) assert.equal((await s.send(r.to, { email })).status, 200, email);
  assert.deepEqual(s.gets, []);
  assert.equal(JSON.stringify(await s.peek('SELECT * FROM reports')), before);
  assert.deepEqual(await s.peek('SELECT * FROM answers'), []);
  await new Promise((resolve) => setTimeout(resolve, 200));
  assert.equal(ownLog(log), '');
});

test('nothing in an event counts before its signature does', async () => {
  const { asked, send, gets } = main;
  const r = await asked();
  const before = gets.length;
  assert.equal((await send(r.to, { change: ' ' })).status, 401);
  assert.equal((await send(r.to, { at: Math.floor(Date.now() / 1000) - 400 * 86_400 })).status, 401);
  assert.equal(gets.length, before);
  assert.deepEqual(answers(await r.see()), []);
});

test('the key that can read is used for one request only', async () => {
  const { asked, send, gets } = main;
  const r = await asked();
  const before = gets.length;
  const email = randomUUID();
  await send(r.to, { email });
  assert.deepEqual(gets.slice(before), [{ id: email, method: 'GET', authorization: 'Bearer ' + key }]);
});

test('only the owner gets in: the address, the sender and the sender’s proof', async () => {
  const { asked, send } = main;
  const r = await asked();
  const forged = 'mx.resend.com; spf=pass; dkim=pass header.d=example.com; dmarc=pass header.from=example.com';
  const no = {
    'their name only': { from: 'eve@evil.example', headers: { 'reply-to': 'robin@example.com' } },
    // The event names the owner, and the mail is from somebody else.
    'another sender than the event says': { from: 'eve@evil.example', told: { from: 'robin@example.com' } },
    'SPF alone': { auth: { spf: 'pass', dkim: 'fail', dmarc: 'fail' } },
    'SPF and DMARC, without a signature': { auth: { spf: 'pass', dkim: 'gray', dmarc: 'pass' } },
    'a signature, but no DMARC': { auth: { spf: 'pass', dkim: 'pass', dmarc: 'gray' } },
    // Resend keeps one value for each header, so a second From can only show as a DMARC check that wasn't made.
    'maybe two From fields, of which one is left': { auth: { spf: 'pass', dkim: 'pass', dmarc: 'gray' }, field: 'Robin <robin@example.com>' },
    'a DMARC check that didn’t work': { auth: { ...passed, dmarc: 'processing_failed' } },
    'a signature check that didn’t work': { auth: { ...passed, dkim: 'processing_failed' } },
    'an unknown result': { auth: { ...passed, dmarc: 'unknown' } },
    'a word from the future': { auth: { ...passed, dmarc: 'pass_with_warnings' } },
    'another spelling': { auth: { ...passed, dkim: 'PASS' } },
    'a list': { auth: { ...passed, dmarc: ['pass'] } },
    'only one result': { auth: { dmarc: 'pass' } },
    'no results': { auth: null },
    'results that are missing': { mail: { authentication: undefined } },
    // What a mail says about itself counts for nothing.
    'a forged result in the mail': { auth: { spf: 'fail', dkim: 'fail', dmarc: 'fail' }, headers: { 'authentication-results': forged, 'arc-authentication-results': 'i=1; ' + forged, 'received-spf': 'pass' } },
    'a forged result, and none of Resend’s': { auth: null, headers: { 'authentication-results': forged } },
    'a header with the name of Resend’s results': { auth: null, headers: { authentication: JSON.stringify(passed) } },
    'two addresses in From': { field: 'robin@example.com, eve@evil.example' },
    'two with names': { field: '"Robin" <robin@example.com>, Eve <eve@evil.example>' },
    'two From fields': { field: ['robin@example.com', 'eve@evil.example'] },
    'the same From twice': { field: ['robin@example.com', 'robin@example.com'] },
    'no From field': { mail: { headers: {} } },
    'no headers': { mail: { headers: null } },
    'a From without an address': { field: 'Robin' },
    'another address in the field': { field: 'Robin <eve@example.com>' },
    'another one in the name': { field: 'eve@evil.example <robin@example.com>' },
    'another one in single quotes': { field: "'eve@evil.example' <robin@example.com>" },
    'one that only looks the same': { field: 'rob\u0131n@example.com <robin@example.com>' },
    'an endless From': { field: 'x'.repeat(200_000) + ' <robin@example.com>' },
    'a sender that is no address': { mail: { from: 'Robin <robin@example.com>' } },
    'two senders': { mail: { from: ['robin@example.com'] } },
  };
  for (const [name, mail] of Object.entries(no)) {
    // Whoever sent it learns the same as with a mail that was taken, and so does Resend.
    assert.equal((await send(r.to, mail)).status, 200, name);
    assert.deepEqual(answers(await r.see()), [], name);
  }
  // A phone may write the address another way, and some apps write it as the name too, or a name with a comma.
  await send(r.to.toUpperCase(), { from: 'Robin@Example.com' });
  await send(`Glassworks <${r.to}>`, { field: 'robin@example.com', text: 'Plain' });
  await send(r.to, { field: 'Robin@example.com <robin@example.com>', text: 'Twice' });
  await send(r.to, { field: "'robin@example.com' <robin@example.com>", text: 'In quotes' });
  await send(r.to, { field: 'Example, Robin (at home) <robin@example.com>', text: 'Comma' });
  await send(r.to, { auth: { ...passed, spf: 'gray' }, text: 'Forwarded' });
  // Our address can be among others, or come from a mailbox that forwards to it.
  await send('a@example.com', { told: { to: ['a@example.com'], cc: [r.to] }, text: 'Copy' });
  await send('a@example.com', { told: { received_for: [r.to] }, text: 'For us' });
  assert.deepEqual(answers(await r.see()), ['It works now.', 'Plain', 'Twice', 'In quotes', 'Comma', 'Forwarded', 'Copy', 'For us']);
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
  for (const headers of [{ 'auto-submitted': 'auto-replied' }, { 'AUTO-SUBMITTED': 'auto-generated (vacation)' }, { 'auto-submitted': ['no', 'auto-replied'] }, { precedence: 'bulk' }, { precedence: 'auto_reply' }, { 'list-id': '<x.example>' }, { 'x-auto-response-suppress': 'All' }, { 'x-autoreply': 'yes' }, { 'return-path': '<>' }, { 'return-path': '' }, { 'return-path': '<MAILER-DAEMON@example.com>' }, { 'content-type': 'multipart/report; boundary=x' }])
    await send(r.to, { headers });
  assert.deepEqual(answers(await r.see()), []);
  await send(r.to, { headers: { 'auto-submitted': 'no', precedence: 'normal' } });
  assert.equal(answers(await r.see()).length, 1);
  const own = await asked('hi@' + domain);
  await send(own.to, { from: 'hi@' + domain });
  assert.deepEqual(answers(await own.see()), []);
});

test('only who can prove an answer is asked for one, and only the domain is looked up', async () => {
  const record = (...data) => Response.json({ Status: 0, Answer: data.map((text) => ({ type: 16, data: text })) });
  const none = () => Response.json({ Status: 3 });
  const names = { '_dmarc.example.com': () => record('"v=DMARC1; p=reject"'), '_dmarc.broken.example': () => new Response(null, { status: 500 }) };
  let log = '';
  const hear = (...streams) => streams.forEach((stream) => stream.on('data', (data) => (log += data)));
  const s = await setup({ hear, dns: (name) => (names[name] ?? none)() });
  const w = mailWords('en');
  for (const [address, invited, asked] of [
    ['robin@example.com', true, ['_dmarc.example.com']],
    ['robin@mail.example.com', true, ['_dmarc.mail.example.com', '_dmarc.example.com']],
    ['robin@none.example', false, ['_dmarc.none.example']],
    ['robin@broken.example', false, ['_dmarc.broken.example']],
  ]) {
    s.lookups.length = 0;
    const r = await s.report(address);
    assert.deepEqual(s.lookups, [], 'not before there is a mail');
    await r.ask('logo');
    await s.later(5 * minute);
    const mail = s.mails.at(-1);
    assert.deepEqual(mail.to, [address]);
    assert.deepEqual([!!mail.reply_to, mail.text.includes(w.answerMail), mail.text.includes(w.noReply)], [invited, invited, !invited], address);
    assert.ok(mail.text.includes('#open='), 'the way to answer in Kiln is always there');
    assert.deepEqual(s.lookups, asked);
    const rows = await s.peek('SELECT report, answer FROM mails');
    const row = rows.find((mail) => mail.report === r.id);
    assert.equal(!!row.answer, invited, 'without an invitation no address leads here');
  }
  assert.equal(log, '');
});

test('a retry isn’t looked up again, and stays the mail it was', async () => {
  let record = true;
  const s = await setup({ answer: (n) => (n < 2 ? new Response(null, { status: 500 }) : undefined), dns: () => Response.json({ Status: 0, Answer: record ? [{ type: 16, data: '"v=DMARC1; p=none"' }] : [] }) });
  const r = await s.report();
  await r.ask('logo');
  await s.later(5 * minute);
  record = false;
  await s.later(60 * minute);
  assert.equal(s.mails.length, 2);
  assert.deepEqual(s.mails[0], s.mails[1]);
  assert.equal(s.lookups.length, 1);
});

test('which domains can prove an answer', async () => {
  const good = '"v=DMARC1; p=none; rua=mailto:x@example.com"';
  const can = async (domain, zone, asked) => {
    const seen = [];
    const result = await canProve('Robin@' + domain, async (url, { headers }) => {
      const query = new URL(url).searchParams;
      assert.deepEqual([query.get('type'), headers.accept, url.toLowerCase().includes('robin')], ['TXT', 'application/dns-json', false]);
      seen.push(query.get('name').replace('_dmarc.', ''));
      const found = zone[seen.at(-1)];
      if (found instanceof Error) throw found;
      return Response.json(typeof found === 'number' ? { Status: found } : { Status: found ? 0 : 3, Answer: [found ?? []].flat().map((data) => ({ type: 16, data })) });
    });
    if (asked) assert.deepEqual(seen, asked, domain);
    return result;
  };
  for (const [domain, zone, asked] of [
    ['example.com', { 'example.com': good }, ['example.com']],
    ['Example.COM', { 'example.com': good }],
    ['a.b.example.com', { 'example.com': good }, ['a.b.example.com', 'example.com']],
    ['example.co.uk', { 'example.co.uk': good }, ['example.co.uk']],
    ['example.com', { 'example.com': ['"v=spf1 -all"', '"v=DMARC1;p=quarantine"'] }],
    ['example.com', { 'example.com': '"v=DMARC1; sp=none; " "p=reject"' }],
  ]) assert.equal(await can(domain, zone, asked), true, domain);
  for (const [domain, zone, asked] of [
    ['example.com', {}, ['example.com']],
    ['example.com', { com: good }, ['example.com']],
    // Endings that many share, and that do have such a record.
    ['school.gov.uk', { 'gov.uk': good }, ['school.gov.uk']],
    ['firm.uk.com', { 'uk.com': good }, ['firm.uk.com']],
    ['mail.example.de', { 'example.de': good }, ['mail.example.de']],
    // The one in between isn't the organization's.
    ['a.b.example.com', { 'b.example.com': good }, ['a.b.example.com', 'example.com']],
    // Its own record counts, also when it is no good.
    ['mail.example.com', { 'mail.example.com': '"v=DMARC1"', 'example.com': good }, ['mail.example.com']],
    ['example.com', { 'example.com': [good, good] }],
    ['example.com', { 'example.com': '"v=DMARC1; p=later"' }],
    ['example.com', { 'example.com': '"v=DMARC10; p=none"' }],
    ['example.com', { 'example.com': '"x v=DMARC1; p=none"' }],
    ['example.com', { 'example.com': 2 }],
    ['example.com', { 'example.com': new Error('offline') }],
    ['mail.example.com', { 'example.com': 2 }],
    ['mail.example.com', { 'mail.example.com': 2, 'example.com': good }, ['mail.example.com']],
  ]) assert.equal(await can(domain, zone, asked), false, `${domain} ${JSON.stringify(zone)}`);
  assert.equal(await canProve('a@example.com', async () => new Response('no', { status: 503 })), false);
  assert.equal(await canProve('a@example.com', async () => new Response('<html>')), false);
});

test('of many addresses that look like ours, only the first five are looked up', async () => {
  const s = await setup({ inbox: [['  async expectsAnswer(token, from) {', '  async looked() { return this.count ?? 0; }\n  async expectsAnswer(token, from) {\n    this.count = (this.count ?? 0) + 1;']] });
  const looked = async () => (await s.testing({ call: 'looked' })).json();
  const r = await s.asked();
  const made = (n) => Array.from({ length: n }, () => `reply+${randomBytes(20).toString('hex')}@${domain}`);
  assert.equal((await s.send(r.to, { told: { to: made(3400) } })).status, 200);
  assert.equal(await looked(), 5);
  assert.deepEqual(s.gets, []);
  // It stops at the first that leads somewhere, and the same one again counts once.
  const before = await looked();
  await s.send(r.to, { told: { to: [...Array(50).fill(made(1)[0]), r.to, ...made(3)] } });
  assert.equal((await looked()) - before, 2);
  assert.deepEqual(answers(await r.see()), ['It works now.']);
  // Two reports in one mail: the first gets it.
  const other = await s.asked();
  await s.send(r.to, { told: { to: [r.to, other.to] }, text: 'To both' });
  assert.deepEqual([answers(await r.see()).at(-1), answers(await other.see())], ['To both', []]);
});

test('with a key that Resend refuses, answers come again for a day, and after that they are counted and maintainers hear of it', async () => {
  let status = 403;
  const s = await setup({ read: () => status && Response.json({ name: 'invalid_api_key' }, { status }) });
  const notice = async () => JSON.parse((await s.team()).headers.get('X-Unread-Answers'));
  const r = await s.asked();
  assert.equal(await notice(), null);
  const mail = { id: '<one@phone.example>', email: randomUUID() };
  assert.equal((await s.send(r.to, mail)).status, 503);
  const { since, lost } = await notice();
  assert.deepEqual([typeof since, lost], ['number', 0]);
  status = 401;
  await s.later(day - 10 * minute);
  assert.equal((await s.send(r.to, mail)).status, 503);
  assert.deepEqual(await notice(), { since, lost: 0, last: null });
  // Other trouble says nothing about the key, and always comes again.
  await s.later(20 * minute);
  status = 500;
  assert.equal((await s.send(r.to, mail)).status, 503);
  status = 403;
  assert.equal((await s.send(r.to, mail)).status, 200);
  assert.equal((await s.send(r.to, { id: '<two@phone.example>' })).status, 200);
  const now = await notice();
  assert.deepEqual([now.since, now.lost, now.last > since], [since, 2, true]);
  // The list itself is as before, and its owner hears nothing of it.
  assert.ok(Array.isArray(await ok(s.team())));
  assert.equal((await s.post('/kiln-reports/offers', { origin: kiln })).headers.get('X-Unread-Answers'), null);
  // What was given up is sent again by hand, and the count stays as long as Resend has the mails.
  status = undefined;
  assert.equal((await s.send(r.to, mail)).status, 200);
  assert.deepEqual(answers(await r.see()), ['It works now.']);
  assert.deepEqual(await notice(), { ...now, since: null });
  await s.later(31 * day);
  assert.equal(await notice(), null);
});

test('a mail above Resend’s quota comes again and says nothing about the key, but any other 403 does', async () => {
  let log = '',
    say;
  const s = await setup({ hear: (...streams) => streams.forEach((stream) => stream.on('data', (data) => (log += data))), read: () => say?.() });
  const notice = async () => JSON.parse((await s.team()).headers.get('X-Unread-Answers'));
  const r = await s.asked();
  const mail = { id: '<one@phone.example>', email: randomUUID() };
  const quota = { statusCode: 403, name: 'email_above_quota', message: 'quiet words' };
  say = () => Response.json(quota, { status: 403 });
  // Also after more than the day that a refused key gets. It is counted once, in words of its own.
  for (const wait of [0, 2 * day]) {
    await s.later(wait);
    assert.equal((await s.send(r.to, mail)).status, 503);
    const { above, aboveLast, ...key } = await notice();
    assert.deepEqual([above, typeof aboveLast, key], [1, 'number', {}]);
  }
  assert.ok(!JSON.stringify(await s.peek('SELECT * FROM above')).includes(mail.email));
  say = undefined;
  assert.equal((await s.send(r.to, mail)).status, 200);
  assert.equal(await notice(), null, 'it could be read after all');
  assert.deepEqual(answers(await r.see()), ['It works now.']);
  assert.match(log, /Resend answers 403/);
  assert.doesNotMatch(log, /quota|quiet words/);
  // It takes that name in a short answer. Everything else is a refused key, as before.
  for (const [name, answer] of Object.entries({
    'another name': () => Response.json({ name: 'suspended_api_key' }, { status: 403 }),
    'no JSON': () => new Response('email_above_quota', { status: 403 }),
    'no answer': () => new Response(null, { status: 403 }),
    'far too long': () => Response.json({ ...quota, message: 'x'.repeat(5000) }, { status: 403 }),
    'the name with a 401': () => Response.json(quota, { status: 401 }),
    'a deleted key': () => Response.json({ name: 'validation_error', message: 'API key is invalid' }, { status: 400 }),
  })) {
    say = answer;
    assert.equal((await s.send(r.to, { id: '<two@phone.example>' })).status, 503, name);
    assert.equal(typeof (await notice())?.since, 'number', name);
    say = undefined;
    await s.send(r.to, { id: '<' + randomUUID() + '@phone.example>' });
    assert.equal(await notice(), null, name);
  }
});

test('a key that works again in time leaves nothing behind', async () => {
  let refuse = true;
  const s = await setup({ read: () => (refuse ? new Response(null, { status: 401 }) : undefined) });
  const r = await s.asked();
  const mail = { id: '<one@phone.example>' };
  assert.equal((await s.send(r.to, mail)).status, 503);
  assert.equal(typeof JSON.parse((await s.team()).headers.get('X-Unread-Answers')).since, 'number');
  refuse = false;
  assert.equal((await s.send(r.to, mail)).status, 200);
  assert.deepEqual(answers(await r.see()), ['It works now.']);
  assert.equal((await s.team()).headers.get('X-Unread-Answers'), null);
  // The next trouble has a day of its own.
  await s.later(2 * day);
  refuse = true;
  assert.equal((await s.send(r.to, { id: '<two@phone.example>' })).status, 503);
});

test('the mail that says a report came can be answered too, before we wrote anything', async () => {
  const { post, later, mails, send, team } = main;
  const headers = { origin: kiln, Authorization: 'Bearer ' + random() };
  const { id, title, reference } = await ok(post('/kiln-reports/mine', headers, { op: 'create', facts: { ...facts, contact: 'robin@example.com' }, keep: 'month', mail: 'en', confirm: true }));
  await later(0);
  const mail = mails.at(-1);
  assert.ok(mail.subject === mailWords('en').got && mail.text.includes(title) && mail.text.includes(mailWords('en').answerMail));
  // Our own lines aren't theirs, its device and reference too.
  assert.ok((await send(mail.reply_to[0], { text: 'I found the cause.\n\nOn Fri, 1 Jan 2027 at 10:00, Glassworks wrote:\n' + mail.text.replace(/^/gm, '> ') })).status === 200);
  const seen = await ok(team(id));
  assert.deepEqual(answers(seen), ['I found the cause.']);
  assert.ok(reference && !seen.messages[0].text.includes(reference));
  await ok(team(id, { op: 'reply', text: 'Great!' }));
  await later(5 * minute);
  assert.equal(mails.at(-1).subject, 'Re: ' + mail.subject);
});

test('an answer that is only our own mail is kept whole, unless a file is the answer', async () => {
  const { asked, send } = main;
  const r = await asked();
  const mail = r.mail.text.replace(/^/gm, '> ');
  await send(r.to, { text: mail });
  await send(r.to, { text: mail, files: [{ filename: 'a.jpg', content_type: 'image/jpeg' }] });
  const [whole, file] = (await r.see()).messages;
  assert.match(whole.text, /^> A question about your Kiln report/);
  assert.ok(whole.text.length <= longestText);
  assert.doesNotMatch(whole.text, /[a-f0-9]{32}/, 'without the secrets in its links');
  assert.deepEqual([file.text, file.files], [undefined, 1]);
  // What we wrote is known as ours without any line above it. What they quote is theirs.
  await ok(r.reply('Please send me a picture of the back of the panel.'));
  await main.later(5 * minute);
  await send(main.mails.at(-1).reply_to[0], { text: 'Here:\n\n> Error 5 in the log\n\nFine?\n\n> Please send me a picture of\n> the back of the panel.' });
  assert.equal(answers(await r.see()).at(-1), 'Here:\n\n> Error 5 in the log\n\nFine?');
});

test('the same mail twice is one answer, also when both come at once', async () => {
  const { asked, send, event, stored } = main;
  const r = await asked();
  // Resend's event comes twice, also at once or much later. And the sender's server sent the mail twice, so Resend has two.
  const email = randomUUID(),
    id = '<same@phone.example>';
  await Promise.all([send(r.to, { id, email }), send(r.to, { id, email }), send(r.to, { id }), send(r.to, { id })]);
  await send(r.to, { id, email });
  // The same without a Message-ID.
  const date = { date: 'Fri, 01 Jan 2027 10:00:00 +0000' };
  const again = { id: '', headers: date, text: 'Without an id' };
  await send(r.to, { ...again, email: randomUUID() });
  const last = [...stored.keys()].at(-1);
  await event('email.received', { email_id: last, from: 'robin@example.com', to: [r.to] });
  await send(r.to, { ...again, headers: { ...date, received: 'from another way' } });
  assert.deepEqual(answers(await r.see()), ['It works now.', 'Without an id']);
  // Another one is another one: in its text, or written at another time.
  await send(r.to, { ...again, text: 'Without an id 2' });
  await send(r.to, { ...again, headers: { date: 'Fri, 01 Jan 2027 10:05:00 +0000' } });
  assert.deepEqual(answers(await r.see()).slice(2), ['Without an id 2', 'Without an id']);
});

test('when Resend or the inbox can’t be reached, the event comes again, and counts once', async () => {
  let log = '',
    now;
  const hear = (...streams) => streams.forEach((stream) => stream.on('data', (data) => (log += data)));
  const s = await setup({ hear, read: (...args) => now?.(...args) });
  const r = await s.asked();
  const email = randomUUID();
  const mail = { email, id: '<one@phone.example>', text: 'quiet words' };
  for (const [name, answer] of Object.entries({
    'too many requests': () => Response.json({ name: 'rate_limit_exceeded', message: 'quiet words' }, { status: 429 }),
    'a server error': () => new Response('quiet words', { status: 500 }),
    'a key that isn’t right yet': () => Response.json({ name: 'restricted_api_key' }, { status: 401 }),
    'another bad request': () => Response.json({ name: 'invalid_idempotency_key' }, { status: 400 }),
    'not there yet': () => Response.json({ name: 'not_found' }, { status: 404 }),
    'a way to somewhere else': () => new Response(null, { status: 302, headers: { Location: 'https://evil.example/' } }),
    'an answer that stops in the middle': (id, n, stored) => new Response(JSON.stringify(stored.get(id)).slice(0, -20)),
    'a page in place of an answer': () => new Response('<html>quiet words'),
  })) {
    now = answer;
    assert.equal((await s.send(r.to, mail)).status, 503, name);
    assert.deepEqual(answers(await r.see()), [], name);
  }
  now = undefined;
  assert.equal((await s.send(r.to, mail)).status, 200);
  assert.equal((await s.send(r.to, mail)).status, 200);
  assert.deepEqual(answers(await r.see()), ['quiet words']);
  assert.deepEqual(s.strange, [], 'the key goes nowhere else');
  for (let i = 0; i < 50 && !log.includes('SyntaxError'); i++) await new Promise((resolve) => setTimeout(resolve, 20));
  assert.match(log, /Answer not read yet Resend answers 429/, 'the test hears the log');
  assert.doesNotMatch(log, /quiet words|robin|reply\+|read-/i);
  assert.ok(!log.includes(email));

  // The inbox itself fails, once.
  const t = await setup({ inbox: [['  async takeAnswer(token, from, key, {', "  async takeAnswer(...args) {\n    if (!globalThis.failed) { globalThis.failed = true; throw Error('no storage'); }\n    return this.takeAnswerNow(...args);\n  }\n  async takeAnswerNow(token, from, key, {"]] });
  const q = await t.asked();
  const one = { email: randomUUID(), id: '<one@phone.example>' };
  assert.deepEqual([(await t.send(q.to, one)).status, (await t.send(q.to, one)).status], [503, 200]);
  assert.deepEqual(answers(await q.see()), ['It works now.']);
});

test('an endless mail is over, and an endless event ends without a no', async () => {
  const { asked, send, event, gets } = main;
  const r = await asked();
  assert.equal((await send(r.to, { html: 'x'.repeat(9 * 1024 * 1024) })).status, 200);
  assert.deepEqual(answers(await r.see()), []);
  // Resend turns a webhook off that keeps saying no, and then no bounce would be heard of.
  const before = gets.length;
  assert.equal((await event('email.received', { email_id: randomUUID(), from: 'eve@example.com', to: [r.to], subject: 'x'.repeat(300_000) })).status, 200);
  assert.equal(gets.length, before);
  // A long list of recipients and files is still read.
  const many = Array.from({ length: 4000 }, (_, n) => `someone-with-a-long-name-${n}@example.com`);
  await send(r.to, { told: { to: [...many, r.to] }, text: 'To many' });
  assert.deepEqual(answers(await r.see()), ['To many']);
});

test('no more than the limits, and a full day comes again later', async () => {
  const { asked, send, later } = await setup({ patch: [['{ report: 20, day: 200 }', '{ report: 3, day: 5 }']] });
  const one = await asked(),
    two = await asked();
  for (let n = 1; n <= 5; n++) assert.equal((await send(one.to, { text: 'One ' + n })).status, 200);
  assert.deepEqual(answers(await one.see()), ['One 1', 'One 2', 'One 3']);
  const tries = [];
  for (let n = 1; n <= 3; n++) tries.push((await send(two.to, { text: 'Two ' + n, id: `<${n}@two.example>` })).status);
  // Resend sends the third again. Its last try is more than a day after the first.
  assert.deepEqual(tries, [200, 200, 503]);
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
  await send(r.to, { auth: { ...passed, dmarc: 'fail' } });
  await send(r.to, { headers: { 'auto-submitted': 'auto-replied' } });
  await send(r.to, { text: ' ' });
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
  const file = (filename, content_type, more = {}) => ({ id: randomUUID(), filename, content_type, content_disposition: 'attachment', content_id: null, size: 5_000_000, ...more });
  const own = [file('glassworks.png', 'image/png'), file(null, 'image/png', { content_id: '<mark>', content_disposition: 'inline' }), file('publickey.asc', 'application/pgp-keys')];
  const photo = file('secret-name.jpg', 'image/jpeg');
  const text = 'See the picture';
  await send(r.to, { text, files: own });
  await send(r.to, { text, files: [...own, photo] });
  await send(r.to, { text, files: [photo, photo, photo] });
  await send(r.to, { text: null, files: [photo] });
  // One without a name or a type is a file too.
  await send(r.to, { text, files: [{}, null, { content_id: 7 }] });
  const seen = (await r.see()).messages;
  assert.deepEqual(seen.map((m) => [m.text, m.files]), [[text, undefined], [text, 1], [text, 3], [undefined, 1], [text, 3]]);
  assert.doesNotMatch(JSON.stringify(await peek('SELECT * FROM reports')), /secret-name/);
});

test('a mail that only has HTML becomes its text, without what it quotes', async () => {
  const { asked, send } = main;
  const r = await asked();
  const html = `<html><head><title>no</title><style>p{color:red}</style></head><body><div>Hello &amp; thanks,<br>it&#8217;s &lt;b&gt;fine&lt;/b&gt;&nbsp;now.</div><p>Second<script>alert(1)</script></p>
<div class="gmail_quote"><div class="gmail_attr">On Fri, 1 Jan 2027 at 10:00, Glassworks &lt;<a href="x">hi@help.glassworks.dev</a>&gt; wrote:<br></div><blockquote><h1>A question</h1><div>Is there a second logo?</div></blockquote></div></body></html>`;
  await send(r.to, { text: null, html });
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
  await send(r.to, { text: ' ', html: '<p>Before</p><p>\u0001</p><p>After</p><p>\u0002</p>' });
  const [plain, html] = answers(await r.see());
  assert.equal(plain, text);
  assert.ok(html.includes('Before') && html.includes('After') && !html.includes('>'), html);
});

const settings = { RESEND_API_KEY: 'x', MAIL_KEY: 'x', RESEND_WEBHOOK_SECRET: 'x', RESEND_READ_KEY: 'x', MAIL_REPLY_DOMAIN: 'help.example.com' };
test('only a whole domain turns answers on', () => {
  const ready = (MAIL_REPLY_DOMAIN) => replyReady({ ...settings, MAIL_REPLY_DOMAIN });
  for (const good of ['help.example.com', 'Help.Example.com', 'a-1.example']) assert.equal(ready(good), true, good);
  for (const bad of [undefined, '', 'example', '.', 'example.', '.example.com', 'help..example.com', 'help.example.com/x', 'a@example.com', 'help.example.com ', 'help.exämple.com']) assert.equal(ready(bad), false, bad);
  for (const name of Object.keys(settings)) for (const none of [undefined, '']) assert.equal(replyReady({ ...settings, [name]: none }), false, name);
});

test('with only a part of the settings, mails say nobody reads replies, and nothing comes in', async () => {
  for (const name of ['MAIL_REPLY_DOMAIN', 'RESEND_READ_KEY']) {
    const s = await setup({ bindings: { [name]: '' } });
    const r = await s.report();
    await r.ask('logo');
    await s.later(5 * minute);
    const mail = s.mails[0];
    assert.equal(mail.reply_to, undefined, name);
    assert.ok(mail.text.includes(mailWords('en').noReply) && !mail.text.includes(mailWords('en').answerMail), name);
    assert.equal((await s.send('reply+' + 'a'.repeat(40) + '@' + domain)).status, 200, name);
    assert.deepEqual(s.gets, [], name);
    const offers = (w) => ok(w.post('/kiln-reports/offers', { origin: kiln }));
    assert.deepEqual([await offers(s), await offers(main)], [{ week: true, month: true, every: true, confirms: true, mail: true }, { week: true, month: true, every: true, confirms: true, mail: true, answers: true }]);
    // The inbox hears it with the report, also in the answer to a reply. The owner's own view doesn't need it.
    const other = await main.report();
    assert.deepEqual([(await r.see()).answers, (await ok(r.reply())).answers], [undefined, undefined]);
    assert.deepEqual([(await other.see()).answers, (await ok(other.reply())).answers], [true, true]);
    assert.equal((await ok(other.owner())).answers, undefined);
  }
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
  // One that can't be read, and not the sender's fault alone.
  await send(r.to, { text: null, html: '<svg><title/></svg>quiet words' });
  await send(r.to, { from: 'eve@example.com' });
  for (let i = 0; i < 50 && !log; i++) await new Promise((resolve) => setTimeout(resolve, 20));
  assert.match(log, /Mail not read/, 'the test hears the log');
  assert.doesNotMatch(log, /quiet words|robin|eve@|reply\+|Message-ID/i);
});

test('a broken mail is dropped, and what was kept goes with its report', async () => {
  const { asked, send, later, peek } = await setup();
  const r = await asked();
  for (const mail of [{ text: '' }, { text: '   ' }, { text: null }, { text: 7 }, { text: null, html: '<p> </p>' }]) assert.equal((await send(r.to, { mail })).status, 200, JSON.stringify(mail));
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
  // Danish and Japanese Outlook, and Proton on a phone.
  for (const head of ['Fra: Glassworks <hi@help.glassworks.dev>\nSendt: 1. januar 2027 10:00\nTil: robin@example.com\nEmne: A question', '差出人: Glassworks <hi@help.glassworks.dev>\n送信日時: 2027年1月1日 10:00\n宛先: robin@example.com\n件名: A question'])
    assert.equal(newText(`${mine}\n\n________________________________\n${head}\n\n${ours('en')}`), mine, head);
  for (const signature of ['Sent from Proton Mail for iOS', 'Sent from [Proton Mail](https://proton.me/mail/home) for iOS.'])
    assert.equal(newText(`${mine}\n\n${signature}\n\n-------- Original Message --------\nOn 01/01/2027 10:00, Glassworks <hi@help.glassworks.dev> wrote:\n\n${quoted(ours('en'))}`), mine);
  const outlook = `${mine}\n\n________________________________\nVon: Glassworks <hi@help.glassworks.dev>\nGesendet: Freitag, 1. Januar 2027 10:00\nAn: robin@example.com\nBetreff: Eine Frage\n\n${ours('de')}`;
  assert.equal(newText(outlook), mine);
  assert.equal(newText(outlook.replace(/_{5,}/, '-----Ursprüngliche Nachricht-----')), mine);
  for (const line of ['Sent from my iPhone', 'Von meinem iPhone gesendet', 'Envoyé de mon iPhone', 'Enviado desde mi iPhone', 'Inviato da iPhone', 'Verzonden vanaf mijn iPhone', 'Wysłane z iPhone’a', 'Skickat från min iPhone', 'Get Outlook for Android', 'Sent with Proton Mail secure email.'])
    assert.equal(newText(`${mine}\n\n${line}\n\n${intro.en}\n${quoted(ours('en'))}`), mine, line);
});

test('what somebody quotes themselves stays, wherever it is', () => {
  const error = '> java.lang.Error: Glassworks\n> at line 5\n> at line 6\n> at line 7\n> at line 8';
  const line = 'On Fri, Jan 1, 2027 at 10:00 AM Glassworks <hi@help.glassworks.dev> wrote:';
  const mail = quoted(ours('en'));
  for (const text of [
    `I tried Glassworks 1.2.0 and this happened:\n\n${error}\n\nWhat now?`,
    `I tried Glassworks 1.2.0 at 10:30 on 2027-01-01 and this happened:\n\n${error}`,
    `At 10:30 on 1/1/2027 Glassworks showed:\n\n${error}`,
    `${error}\n\nWhat now?`,
    `See:\n\n${error}`,
    error,
    '> Error 5',
    `Bob has it too:\n\nOn 1/1/2027 10:00, Bob wrote:\n\n${error}`,
    // Our name, and a few words that are ours too, prove nothing.
    '> Glassworks\n> Error 5',
    'This:\n\n> Privacy\n> Error 5',
    'This:\n\n> Kiln: Is there a second startup logo?\n> You can also just reply to this email, from the address that received it.\n> Error 5\n> Error 6',
  ]) {
    assert.equal(newText(text), text);
    // Our own mail below it still goes, and above it too.
    assert.equal(newText(`${text}\n\n${line}\n${mail}`), text, 'above our mail');
    if (!text.startsWith('>')) assert.equal(newText(`${line}\n${mail}\n\n${text}`), text, 'below our mail');
  }
  // Our mail is known by its words, also without a line above it.
  assert.equal(newText(`Yes, two.\n\n${mail}`), 'Yes, two.');
  assert.equal(newText('Yes, two.\n\n> Please send me a picture of the back of it.', ['Hello,\nplease send me a picture\nof the back of it.']), 'Yes, two.');
  assert.equal(newText('Yes, two.\n\n> Please send me a picture of the back of it.'), 'Yes, two.\n\n> Please send me a picture of the back of it.');
  // Apps that leave our address out.
  for (const intro of ['On 1/1/27 10:00, Glassworks wrote:', 'Am 01.01.2027 um 10:00 schrieb Glassworks:', 'Le 01/01/2027 à 10:00, Glassworks a écrit :', 'El 1/1/27 a las 10:00, Glassworks escribió:', 'Il 01/01/27 10:00, Glassworks ha scritto:', 'Op 01-01-2027 om 10:00 schreef Glassworks:', 'W dniu 1.01.2027 o 10:00, Glassworks pisze:', 'Em 01/01/2027 10:00, Glassworks escreveu:', 'Den 2027-01-01 kl. 10:00, skrev Glassworks:'])
    assert.equal(newText(`Yes.\n\n${intro}\n> short\n`), 'Yes.', intro);
});

test('an answer with nothing new in it stays as it is, and only what is empty is nothing', () => {
  const mail = quoted(ours('en'));
  assert.equal(newText(mail), '');
  assert.equal(wholeText(mail), mail.replace(/ +$/gm, '').trim());
  for (const text of ['', '  \n\n', '>\n> \n>>', '\u00a0']) assert.equal(wholeText(text), '');
});

test('when in doubt, more is kept', () => {
  // Answers between our lines keep what they are about.
  const ours = ['One and two are fine.\nThree is not: look at it again.\n\nIs the light on the left side blue?', 'And is the panel round or square?'];
  const between = '> One and two are fine.\n> Three is not: look at it again.\n>\n> And is the panel\n> round or square?\n> Is the light on the left side blue?\nYes.\n\n> And is the panel round or square?\nNo.\n';
  assert.equal(newText(between, ours), '> …\n> And is the panel\n> round or square?\n> Is the light on the left side blue?\n\nYes.\n\n> And is the panel round or square?\n\nNo.');
  for (const text of [
    'Glassworks 1.3 shows this:\nError 5',
    'I wrote at 10:00:\nhello',
    'From: my own notes\nIt is blue.',
    'Sent with the other cable it works.',
    'First\n--\nmore\n' + 'line\n'.repeat(20).trim(),
    'a > b\n\nc',
  ])
    assert.equal(newText(text), text);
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

test('a sender counts with both proofs, and nothing else', () => {
  // Every pair of Resend's words, whatever SPF says.
  const words = ['pass', 'fail', 'gray', 'processing_failed', 'unknown', null, undefined, 'new'];
  for (const spf of ['pass', 'fail'])
    for (const dmarc of words) for (const dkim of words) assert.equal(isGenuine({ spf, dmarc, dkim }), dmarc === 'pass' && dkim === 'pass', `${spf} ${dmarc} ${dkim}`);
  for (const bad of [undefined, null, {}, 'pass', { dmarc: 'pass' }, { dkim: 'pass' }, { dmarc: 'gray', dkim: 'pass', spf: 'pass' }]) assert.equal(isGenuine(bad), false, JSON.stringify(bad));
  assert.equal(isAutomatic([['return-path', 'a@example.com']]), false);
  assert.equal(isAutomatic([]), false);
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

test('nothing in all of this asked anybody but Resend for anything', () => {
  assert.deepEqual(main.strange, []);
  assert.ok(main.gets.length > 50);
  assert.ok(main.gets.every(({ method, authorization }) => method === 'GET' && authorization === 'Bearer ' + key));
});
