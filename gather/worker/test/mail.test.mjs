// Emails about a private report, with the real Worker and storage and a pretend Resend. Nothing here reaches the network.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, createHmac, randomBytes, randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { start } from './raw.mjs';
import { colors, look } from '../src/mail-look.mjs';
import { languages, mailWords } from '../src/mail-words.mjs';
import { mailAddress } from '../public/kiln-report.mjs';
import { reportQuestions } from '../src/local-catalog.mjs';

const kiln = 'http://127.0.0.1:5174';
const example = { frame: 'aqara-s1-plus', check: 'installStopped', copy: 'none' };
const secret = randomBytes(24).toString('base64');
const random = () => randomBytes(32).toString('hex');
const workers = [];
after(() => Promise.all(workers.map((mf) => mf.dispose())));

const minute = 60_000,
  hour = 60 * minute,
  day = 24 * hour;
const quick = [
  ['export const wait = 5 * minute', 'export const wait = 100'],
  ['[1, 5, 30, 120, 360].map((n) => n * minute)', '[50, 50, 50, 50, 50]'],
];
const clock = 'globalThis.realNow ??= Date.now; Date.now = () => globalThis.realNow() + (globalThis.ahead ?? 0);\n';
const importObject = "import { DurableObject } from 'cloudflare:workers';";
/** With `timed`, only the test moves the clock and rings the alarm, and it can restart the inbox at any moment. */
const timed = {
  'inbox.mjs': [
    [importObject, importObject + clock],
    [
      '  async alarm() {',
      `  async ring() { await this.alarm(); }
  quit() { this.ctx.abort('a deployment'); }
  async peek(query) { return { rows: this.sql.exec(query).toArray(), alarm: await this.ctx.storage.getAlarm() }; }
  async alarm() {`,
    ],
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
};

/** A Worker whose five minutes are `wait` ms, and the mails its Resend got. `answer` decides what Resend says. */
async function setup({ patch = [], words = [], bindings = {}, answer, dns, own = false, inbox = [], hear } = {}) {
  const mails = [],
    asked = [],
    ids = new Map();
  let ahead = 0;
  const s = await start(
    { 'mail.mjs': [...(own ? [] : quick), ...patch], 'mail-words.mjs': words, ...(own ? { ...timed, 'inbox.mjs': [...timed['inbox.mjs'], ...inbox] } : {}) },
    {
      bindings: {
        LOCAL_DEMO: '1',
        RESEND_API_KEY: 'test-only',
        MAIL_KEY: random(),
        RESEND_WEBHOOK_SECRET: 'whsec_' + secret,
        ...bindings,
      },
      ...(hear && { handleRuntimeStdio: hear }),
      outboundService: async (req) => {
        const url = new URL(req.url);
        if (url.hostname === 'cloudflare-dns.com') {
          asked.push(url.searchParams.get('name'));
          return Response.json((await dns?.(url.searchParams.get('name'))) ?? { Status: 0, Answer: [{ type: 15, data: '10 mx.example.' }] });
        }
        assert.equal(req.method + ' ' + req.url, 'POST https://api.resend.com/emails');
        assert.equal(req.headers.get('Authorization'), 'Bearer test-only');
        const key = req.headers.get('Idempotency-Key');
        // As Resend: the same key is the same mail, however often it is asked for.
        if (!ids.has(key)) ids.set(key, randomUUID());
        const mail = { ...(await req.json()), key, id: ids.get(key) };
        mails.push(mail);
        const said = await answer?.(mail, mails.length);
        return said ?? Response.json({ id: mail.id });
      },
    },
  );
  workers.push(s.mf);
  const post = (path, headers, body) =>
    s.mf.dispatchFetch(s.origin + path, {
      method: body ? 'POST' : 'GET',
      headers: body ? { ...headers, 'Content-Type': 'application/json' } : headers,
      body: body && JSON.stringify(body),
    });
  const browser = (key = random()) => {
    const headers = { origin: kiln, Authorization: 'Bearer ' + key };
    return {
      key,
      owner: (body) => post('/kiln-reports/mine', headers, body),
      create: (more, extra = {}) =>
        ok(post('/kiln-reports/mine', headers, { op: 'create', facts: { ...example, ...more }, keep: 'week', mail: 'en', ...extra })),
      open: (token) => post('/kiln-reports/link', headers, { token }),
      shared: () => post('/kiln-reports/link', headers),
    };
  };
  const team = (id = '', body) => post('/kiln-reports' + (id && '/' + id), { origin: s.origin, 'X-Gather': 'inbox' }, body);
  const reply = (id) => ok(team(id, { op: 'reply', text: 'Try the cable of your phone.' }));
  const again = (id) => post('/kiln-reports/link/again', { origin: kiln }, { id });
  /** Waits until Resend got `n` mails, then a little longer, so one too many shows up. */
  const got = async (n) => {
    for (let i = 0; i < 100 && mails.length < n; i++) await delay(40);
    await delay(250);
    assert.equal(mails.length, n);
    return mails.at(-1);
  };
  const testing = (body) => fetch(s.origin + '/test', { method: 'POST', body: JSON.stringify(body) });
  /** Moves the clock and rings the alarm, as the storage would by then. */
  const later = async (ms) => {
    ahead += ms;
    assert.equal((await testing({ ahead, call: 'ring' })).status, 200);
  };
  const quit = () => testing({ call: 'quit' }).then((r) => assert.equal(r.status, 500));
  const peek = async (query) => (await testing({ call: 'peek', args: [query] })).json();
  /** A signed event of Resend's webhook. */
  const event = async (type, { id, to, tags = [] }, { key = secret, at = Math.floor((Date.now() + ahead) / 1000), change = '', name = randomUUID() } = {}) => {
    const body = JSON.stringify({ type, data: { email_id: id, to, tags: Object.fromEntries(tags.map((t) => [t.name, t.value])) } });
    const sign = createHmac('sha256', Buffer.from(key, 'base64')).update(`${name}.${at}.${body}`).digest('base64');
    const headers = { 'svix-id': name, 'svix-timestamp': String(at), 'svix-signature': 'v1,AAAA v1,' + sign };
    return (await fetch(s.origin + '/mail/events', { method: 'POST', headers, body: body + change })).status;
  };
  const stop = (mail, body = new URLSearchParams({ 'List-Unsubscribe': 'One-Click' })) => {
    const { pathname, search } = stopOf(mail);
    return s.mf.dispatchFetch(s.origin + pathname + search, { method: 'POST', body });
  };
  /** A report with an address that a maintainer can ask about more than once. */
  const asking = async (contact) => {
    const me = browser();
    const { id } = await me.create({ ...askable, contact });
    const state = async () => (await ok(me.owner())).mail;
    const contactNow = (to, mail = 'en') => ok(me.owner({ op: 'contact', ...(to ? { contact: to } : {}), ...(to && mail ? { mail } : {}) }));
    return { ...me, id, state, contactNow, ask: (kind) => ok(team(id, { op: 'ask', kind, ...(kind === 'compare' ? { reference: 'a'.repeat(64) } : {}) })), decline: ({ request }) => ok(me.owner({ op: 'decline', request: request.id })) };
  };
  const now = () => Date.now() + ahead;
  return { ...s, mails, asked, browser, team, reply, again, got, later, quit, peek, event, stop, asking, now };
}
const askable = { check: 'resourceTail', during: 'bootPrepare', copy: 'verified', frame: 'sonoff-nspanel-pro-gen2' };
async function ok(response) {
  const r = await response;
  assert.ok(r.ok, 'Expected success, got ' + r.status);
  return r.json();
}
const tokenOf = (mail) => /reports#open=([a-f0-9]{80})\n/.exec(mail.text)[1];
const stopOf = (mail) => new URL(/<(.+)>/.exec(mail.headers['List-Unsubscribe'])[1]);

const main = await setup();

test('a mail has our reply in it, and nothing else about the report', async () => {
  const { browser, team, reply, got, mails } = main,
    me = browser(),
    before = mails.length;
  const { id, mail: state } = await me.create({ contact: 'robin@Example.com', note: 'the hallway one' });
  assert.equal(state, 'on');
  const list = JSON.stringify(await ok(team()));
  assert.equal(list.includes('robin'), false);
  // Maintainers see the address, as Kiln says.
  assert.equal((await ok(team(id))).contact, 'robin@Example.com');
  await delay(300);
  assert.equal(mails.length, before, 'no mail before a maintainer wrote');
  await reply(id);
  const mail = await got(before + 1);
  assert.deepEqual(mail.to, ['robin@example.com']);
  assert.equal(mail.from, 'Glassworks <hi@help.glassworks.dev>');
  assert.equal(mail.headers['List-Unsubscribe-Post'], 'List-Unsubscribe=One-Click');
  assert.equal(mail.headers['Auto-Submitted'], 'auto-generated');
  for (const part of [mail.subject, mail.html, mail.text])
    for (const secretWord of ['aqara', 'S1', 'hallway', 'robin', 'stopped'])
      assert.equal(part.includes(secretWord), false, secretWord);
  // The subject shows on a locked phone.
  assert.equal(mail.subject, 'There’s a reply to your Kiln report');
  assert.ok(mail.html.includes('>Try the cable of your phone.</td>') && mail.text.includes('\n> Try the cable of your phone.\n'));
  assert.doesNotMatch(mail.html, /src="(?!cid:)/, 'loads nothing');
  const now = await ok(me.owner());
  assert.equal(now.mail, 'sent');
  // What the mail holds is never shown to anyone who reads the report.
  for (const seen of [now, await ok(team(id))]) assert.equal(JSON.stringify(seen).includes(tokenOf(mail)), false);
});

test('a name, no promise of a mail, or no contact gets none', async () => {
  const { browser, reply, mails } = main,
    before = mails.length;
  const cases = [[{ contact: 'robin on Discord' }], [{ contact: 'robin@example.com' }, { mail: undefined }], [{}]];
  for (const [facts, extra] of cases) {
    const { id, mail } = await browser().create(facts, extra);
    assert.equal(mail, undefined);
    await reply(id);
  }
  await delay(400);
  assert.equal(mails.length, before);
  assert.equal((await browser().owner({ op: 'create', facts: example, mail: 'xx' })).status, 400);
});

test('someone who saw our message gets no mail, and a later one gets its own even if nobody came back', async () => {
  const { asking, reply, mails, later } = await setup({ own: true });
  const r = await asking('kim@example.com');
  const { request } = await r.ask('blocks');
  await ok(r.owner({ op: 'seen', at: request.at }));
  await later(5 * minute);
  assert.equal(mails.length, 0);
  // Only looking counts: a tab left open that asks for news isn't someone who read them.
  await r.decline({ request });
  await r.ask('logo');
  await ok(r.owner());
  await later(5 * minute);
  assert.deepEqual(mails.map(saidIn), [asks('en', 'logo')]);
  await reply(r.id);
  await later(5 * minute);
  assert.deepEqual(mails.map(saidIn), [asks('en', 'logo'), 'Try the cable of your phone.']);
  assert.equal((await ok(r.owner({ op: 'seen', at: Date.now() + day }))).mail, 'sent');
});

test('the link opens the reply as often as needed, in any browser, and shows no more than that', async () => {
  const { browser, reply, got, mails } = main,
    me = browser(),
    phone = browser(),
    other = browser();
  const { id } = await me.create({ contact: 'lee@example.com', note: 'my note', excerpt: undefined });
  await reply(id);
  const token = tokenOf(await got(mails.length + 1));
  assert.equal((await phone.shared()).status, 410);
  const seen = await ok(phone.open(token));
  assert.deepEqual(Object.keys(seen).sort(), ['created', 'expires', 'frame', 'id', 'reply', 'stopped', 'title']);
  assert.equal(seen.reply.text, 'Try the cable of your phone.');
  assert.doesNotMatch(JSON.stringify(seen), /my note|lee@/);
  for (const again of [other, phone, other]) assert.deepEqual(await ok(again.open(token)), seen);
  for (const one of [phone, other]) assert.deepEqual(await ok(one.shared()), seen);
  // It only reads: this key is no key to the report.
  assert.equal((await phone.owner()).status, 410);
  assert.equal((await phone.owner({ op: 'delete' })).status, 410);
  for (const wrong of [token.slice(0, -1) + (token.endsWith('0') ? '1' : '0'), id, '', null, 7])
    assert.equal((await other.open(wrong)).status, 410);
  await me.owner({ op: 'delete' });
  for (const one of [phone, other]) assert.equal((await one.shared()).status, 410);
  assert.equal((await other.open(token)).status, 410);
});

test('a new link goes to the saved address only, ends no older one, and there are five mails at most', async () => {
  const { browser, reply, again, mails, later } = await setup({ own: true, patch: [['address: 5, day: 50', 'address: 50, day: 50']] });
  const me = browser(),
    phone = browser();
  const { id } = await me.create({ contact: 'ash@example.com' });
  assert.equal((await again(id)).status, 202);
  await later(2 * hour);
  assert.equal(mails.length, 0, 'no link before there was a mail');
  await reply(id);
  await again(id);
  await later(5 * minute);
  assert.equal(mails.length, 1);
  const first = tokenOf(mails[0]);
  await ok(phone.open(first));
  // However often and at once it is asked for, one new link comes, an hour after the last mail.
  await Promise.all(Array.from({ length: 6 }, () => again(id)));
  await later(59 * minute);
  assert.equal(mails.length, 1);
  await later(minute);
  assert.equal(mails.length, 2);
  assert.deepEqual(mails[1].to, ['ash@example.com']);
  assert.notEqual(tokenOf(mails[1]), first);
  await ok(phone.shared());
  await ok(phone.open(first));
  const laptop = browser();
  await ok(laptop.open(tokenOf(mails[1])));
  await ok(laptop.shared());
  await ok(phone.shared());
  await ok(browser().open(first));
  for (let n = 3; n <= 7; n++) {
    await again(id);
    await later(hour);
    assert.equal(mails.length, Math.min(n, 5));
  }
  // An unknown report gives the same answer as a real one.
  assert.equal((await again('0'.repeat(32))).status, 202);
  assert.equal((await again('nonsense')).status, 400);
});

test('a link ends after its time', async () => {
  const { asking, browser, mails, later } = await setup({ own: true, patch: [['7 * 24 * 60 * minute', '60 * minute']] });
  const me = await asking('jo@example.com'),
    phone = browser();
  await me.ask('logo');
  await later(5 * minute);
  const token = tokenOf(mails[0]);
  const seen = await ok(phone.open(token));
  const report = await ok(me.owner());
  // The page says when the link ends, not when the report does.
  assert.ok(seen.expires < report.expires - 6 * day && seen.expires > Date.now());
  await later(59 * minute);
  await ok(phone.shared());
  await later(2 * minute);
  assert.equal((await phone.shared()).status, 410);
  assert.equal((await phone.open(token)).status, 410);
  assert.equal((await ok(me.owner())).expires, report.expires, 'the report is still there');
});

test('a link works until its week is over, then nobody reads with it, and the report is there until then', async () => {
  const { asking, browser, reply, mails, later } = await setup({ own: true });
  const r = await asking('week@example.com');
  // Almost at the end of the report's own week.
  await later(6.9 * day);
  await reply(r.id);
  await later(5 * minute);
  const link = tokenOf(mails[0]),
    phone = browser();
  for (let n = 0; n < 6; n++) {
    await ok(phone.open(link));
    await ok(browser().open(link));
    await later(day);
  }
  await later(day - 6 * minute);
  await ok(phone.shared());
  await ok(browser().open(link));
  await later(7 * minute);
  assert.equal((await phone.shared()).status, 410);
  assert.equal((await browser().open(link)).status, 410);
});

test('a link still ends after its week when the report goes on for a month, and a new one works', async () => {
  const { browser, reply, again, mails, later, now } = await setup({ own: true });
  const r = await browser().create({ contact: 'month@example.com' }, { keep: 'month' });
  await later(20 * day);
  await reply(r.id);
  await later(5 * minute);
  const first = tokenOf(mails[0]),
    phone = browser();
  const shown = await ok(phone.open(first));
  assert.ok(shown.expires < now() + 7 * day, 'it shows the end of the link, which is sooner');
  await later(7 * day);
  assert.equal((await phone.shared()).status, 410);
  assert.equal((await phone.open(first)).status, 410);
  // Reading through the link kept nothing longer, and the report is there for three more weeks.
  await later(14 * day);
  assert.equal((await again(r.id)).status, 202);
  await later(minute);
  assert.equal(mails.length, 2);
  await ok(phone.open(tokenOf(mails[1])));
  // The new link doesn't outlast the report, and asking for it with an id gave the report no more time.
  await later(5 * day);
  await ok(phone.shared());
  await later(5 * day);
  assert.equal((await phone.shared()).status, 410);
});

test('a link’s browsers end with it, and only the last fifty are kept', async () => {
  const { asking, browser, mails, later, peek } = await setup({ own: true, inbox: [['maxReaders = 50', 'maxReaders = 3']] });
  const r = await asking('many@example.com');
  await r.ask('logo');
  await later(5 * minute);
  const all = Array.from({ length: 5 }, () => browser());
  for (const one of all) await ok(one.open(tokenOf(mails[0])));
  assert.deepEqual(await Promise.all(all.map(async (one) => (await one.shared()).status)), [410, 410, 200, 200, 200]);
  // The one that was forgotten comes back with the link.
  await ok(all[0].open(tokenOf(mails[0])));
  await r.contactNow('other@example.com');
  for (const one of all) assert.equal((await one.shared()).status, 410);
  assert.equal((await all[0].open(tokenOf(mails[0]))).status, 410, 'a mistyped address reads nothing any more');
  assert.deepEqual((await peek('SELECT * FROM readers')).rows, []);
});

/** Our question and why we ask it, as they are in a mail's text. */
const asks = (language, kind) => reportQuestions[language][kind].text + '\n\n' + reportQuestions[language][kind].reason;
const saidIn = (mail) => mail.text.split('\n').filter((line) => line.startsWith('> ')).map((line) => line.slice(2)).join('\n');

test('every question is in the mail in its language, with a button to answer it', async () => {
  const { asking, mails, later } = await setup({ own: true, patch: [['address: 5, day: 50', 'address: 50, day: 50']] });
  for (const language of languages) {
    const r = await asking(language.toLowerCase() + '@example.com');
    await r.contactNow(language.toLowerCase() + '@example.com', language);
    await r.ask('compare');
    await later(5 * minute);
    const mail = mails.at(-1);
    assert.equal(saidIn(mail), asks(language, 'compare'));
    assert.equal(mail.subject, mailWords(language).question);
    assert.ok(mail.html.includes('>' + mailWords(language).question + '</h1>') && !mail.html.includes(mailWords(language).title));
    for (const word of ['asks', 'answer', 'where']) assert.ok(mail.text.includes(mailWords(language)[word]), language + ' ' + word);
    assert.ok(mail.html.includes('>' + reportQuestions[language].compare.reason + '</div></td>'));
    // The reference to compare with is for Kiln alone.
    assert.doesNotMatch(mail.html + mail.text, /a{64}/);
  }
  assert.equal(mails.length, languages.length);
});

test('a mail has what is true when it goes out, not when it was planned', async () => {
  const { asking, reply, mails, later } = await setup({ own: true });
  const r = await asking('now@example.com');
  await r.ask('logo');
  await later(4 * minute);
  await reply(r.id);
  // Two within the wait are one mail, five minutes after the newer one.
  await later(4 * minute);
  assert.equal(mails.length, 0);
  await later(minute);
  await later(hour);
  assert.deepEqual(mails.map(saidIn), ['Try the cable of your phone.']);
  // Gone before it went out: no mail at all.
  const gone = await asking('gone@example.com');
  await gone.ask('logo');
  await gone.owner({ op: 'delete' });
  const answered = await asking('answered@example.com');
  await answered.decline(await answered.ask('logo'));
  await later(hour);
  assert.equal(mails.length, 1);
});

test('a retry is the same mail to the letter, and its text is kept no longer than that', async () => {
  const { asking, mails, later, peek, quit } = await setup({ own: true, answer: (_, n) => (n < 3 ? new Response(null, { status: 500 }) : undefined) });
  const r = await asking('same@example.com');
  await r.ask('logo');
  const said = async () => (await peek('SELECT said FROM mails')).rows.map((row) => row.said);
  assert.deepEqual(await said(), [null], 'nothing is kept before the first attempt');
  await later(5 * minute);
  assert.match((await said())[0], /second startup logo/);
  // Whatever the report says by now: only what was written down counts.
  await peek(`UPDATE reports SET data = replace(data, '"kind":"logo"', '"kind":"boot"')`);
  await later(minute);
  await quit();
  await later(5 * minute);
  assert.equal(mails.length, 3);
  assert.equal(new Set(mails.map((m) => JSON.stringify(m))).size, 1);
  assert.deepEqual(await said(), [null], 'sent');
});

test('what was written down for a retry goes when there is none', async () => {
  for (const [name, end] of [
    ['deleted', (r) => r.owner({ op: 'delete' })],
    ['answered', async (r) => r.decline(await ok(r.owner()))],
    ['stopped', (r, s) => s.stop(s.mails[0])],
    ['another address', (r) => r.contactNow('other@example.com')],
    ['given up', async (r, s) => { for (let n = 0; n < 3; n++) await s.later(12 * hour); }],
    ['bounced', async (r, s) => assert.equal(await s.event('email.bounced', s.mails[0]), 200)],
  ]) {
    const s = await setup({ own: true, answer: () => new Response(null, { status: 500 }) });
    const r = await s.asking('kept@example.com');
    await r.ask('logo');
    await s.later(5 * minute);
    const kept = async () => (await s.peek('SELECT said FROM mails WHERE said IS NOT NULL')).rows.length;
    assert.equal(await kept(), 1, name);
    await end(r, s);
    assert.equal(await kept(), 0, name);
  }
});

test('a newer message doesn’t wait behind the retries of an older one', async () => {
  const { asking, reply, mails, later } = await setup({ own: true, answer: (_, n) => (n < 2 ? new Response(null, { status: 500 }) : undefined) });
  const r = await asking('newer@example.com');
  await r.ask('logo');
  await later(5 * minute);
  await reply(r.id);
  await later(5 * minute);
  await later(hour);
  assert.deepEqual(mails.map(saidIn), [asks('en', 'logo'), 'Try the cable of your phone.']);
  assert.notEqual(mails[0].key, mails[1].key);
});

test('a new message doesn’t wait for a link somebody asked for', async () => {
  const { asking, reply, again, mails, later } = await setup({ own: true });
  const r = await asking('soon@example.com');
  await r.ask('logo');
  await later(5 * minute);
  await again(r.id);
  await reply(r.id);
  // And asking again doesn't bring the mail forward or make a second one.
  await again(r.id);
  await later(4 * minute);
  assert.equal(mails.length, 1);
  await later(minute);
  await later(hour);
  assert.deepEqual(mails.map(saidIn), [asks('en', 'logo'), 'Try the cable of your phone.']);
});

test('a mail that Resend turned away for the day goes out with what is true then', async () => {
  const { asking, reply, mails, later, now } = await setup({ own: true, answer: (_, n) => (n < 2 ? Response.json({ name: 'daily_quota_exceeded' }, { status: 429 }) : undefined) });
  const r = await asking('full@example.com');
  await r.ask('logo');
  await later(5 * minute);
  await reply(r.id);
  await later(new Date(now()).setUTCHours(24, 6, 0, 0) - now());
  assert.equal(saidIn(mails.at(-1)), 'Try the cable of your phone.');
  assert.equal(new Set(mails.slice(1).map((m) => m.key)).size, 1);
});

test('words have every question Kiln can show, and why', () => {
  for (const language of languages) {
    assert.deepEqual(Object.keys(reportQuestions[language]).sort(), ['blocks', 'boot', 'checksum', 'compare', 'logo']);
    for (const { text, reason } of Object.values(reportQuestions[language])) assert.ok(text && reason && text !== reason, language);
  }
});

test('a text that an older Gather left behind goes', async () => {
  const { asking, mails, later, peek, quit } = await setup({ own: true, answer: () => new Response(null, { status: 500 }) });
  const r = await asking('left@example.com');
  await r.ask('logo');
  await later(5 * minute);
  const said = async () => (await peek('SELECT said FROM mails')).rows.map((row) => !!row.said);
  await quit();
  assert.deepEqual(await said(), [true], 'one that is still being tried stays');
  // It changes the state or the time of the first attempt, and doesn't know this column.
  for (const change of ["first = NULL", "first = 1, state = 'sent'", "first = 1, state = 'cancelled'"]) {
    await peek(`UPDATE mails SET said = 'old', state = 'waiting'`);
    await peek('UPDATE mails SET ' + change);
    await quit();
    assert.deepEqual(await said(), [false], change);
  }
  assert.equal(mails.length, 1);
});

test('an inbox from before mails had text in them goes on', async () => {
  const { asking, mails, later, peek, quit } = await setup({ own: true });
  const r = await asking('older@example.com');
  await r.ask('logo');
  await peek('ALTER TABLE mails DROP COLUMN said');
  await quit();
  await later(5 * minute);
  assert.deepEqual(mails.map(saidIn), [asks('en', 'logo')]);
});

test('nothing we wrote is in a log', async () => {
  let log = '';
  const hear = (...streams) => streams.forEach((stream) => stream.on('data', (data) => (log += data)));
  const { asking, reply, mails, later } = await setup({ own: true, hear, answer: () => new Response('{"name":"application_error"}', { status: 500 }) });
  const r = await asking('quiet@example.com');
  await reply(r.id);
  await later(5 * minute);
  await later(minute);
  for (let i = 0; i < 50 && !/Mail not sent/.test(log); i++) await delay(20);
  assert.match(log, /Mail not sent/, 'the test hears the log');
  assert.equal(mails.length, 2);
  assert.doesNotMatch(log, /cable|quiet@|open=|stop\?t/);
});

test('asking for a new link keeps no report, our own message does', async () => {
  const { asking, again, browser, mails, later } = await setup({ own: true });
  const r = await asking('again@example.com');
  const asked = await r.ask('logo');
  await later(5 * minute);
  const { expires } = await ok(r.owner());
  await later(5 * day);
  await again(r.id);
  await later(minute);
  assert.equal(mails.length, 2);
  assert.equal((await ok(r.owner())).expires, expires);
  // That link ends with the report.
  assert.equal((await ok(browser().open(tokenOf(mails[1])))).expires, expires);
  await r.decline(asked);
  await r.ask('blocks');
  await later(5 * minute);
  assert.ok((await ok(r.owner())).expires > expires + 4 * day);
});

test('a link that was ended by an older Gather stays ended', async () => {
  const { asking, browser, mails, later, peek } = await setup({ own: true });
  const r = await asking('back@example.com');
  await r.ask('logo');
  await later(5 * minute);
  const phone = browser();
  await ok(phone.open(tokenOf(mails[0])));
  // It knows nothing of our table of readers.
  await peek('UPDATE mails SET link = NULL');
  assert.equal((await phone.shared()).status, 410);
});

test('a browser that used a link before links worked in many still reads, and others can now', async () => {
  const { asking, browser, mails, later, peek, quit } = await setup({ own: true });
  const r = await asking('before@example.com');
  await r.ask('logo');
  await later(5 * minute);
  const old = browser();
  await ok(old.open(tokenOf(mails[0])));
  await peek('UPDATE mails SET reader = (SELECT id FROM readers)');
  await peek('DELETE FROM readers');
  assert.equal((await old.shared()).status, 410);
  await quit();
  await ok(old.shared());
  await ok(browser().open(tokenOf(mails[0])));
});

test('opening the stop link changes nothing, its button and the mail app’s own do', async () => {
  const { browser, team, reply, got, mails, origin } = main,
    me = browser();
  const { id } = await me.create({ contact: 'max@example.com' }, { mail: 'de' });
  await reply(id);
  const stop = stopOf(await got(mails.length + 1));
  const at = origin + stop.pathname + stop.search;
  const page = await fetch(at);
  const text = await page.text();
  assert.match(text, /<html lang="de">/);
  assert.match(page.headers.get('Content-Security-Policy'), /default-src 'none'/);
  assert.doesNotMatch(text, /max@|aqara|[a-f0-9]{32}/);
  assert.equal((await ok(me.owner())).mail, 'sent');
  // Nor does a POST that is neither our form's nor a mail app's.
  for (const body of [undefined, 'x', new URLSearchParams({ stop: '0' }), new URLSearchParams({ other: '1' })])
    assert.equal((await fetch(at, { method: 'POST', body })).status, 400);
  assert.equal((await ok(me.owner())).mail, 'sent');
  const app = new FormData();
  app.set('List-Unsubscribe', 'One-Click');
  const click = await fetch(at, { method: 'POST', body: app });
  assert.equal(click.status, 200);
  assert.equal((await ok(me.owner())).mail, 'stopped');
  // The contact is still there for the maintainers, only the mails stop.
  assert.equal((await ok(team(id))).contact, 'max@example.com');
  // The same address with another report still gets its mail.
  const second = await browser().create({ contact: 'max@example.com' });
  assert.equal(second.mail, 'on');
  const wrong = await fetch(at.slice(0, -1) + (at.endsWith('0') ? '1' : '0'), { headers: { 'Accept-Language': 'fr-CA' } });
  assert.equal(wrong.status, 410);
  assert.match(await wrong.text(), /<html lang="fr">/);
});

test('"never again" holds for every later report', async () => {
  const { browser, reply, got, mails, origin } = main;
  const { id } = await browser().create({ contact: 'Nat@example.com' });
  await reply(id);
  const stop = stopOf(await got(mails.length + 1)),
    before = mails.length;
  await fetch(origin + stop.pathname + stop.search, { method: 'POST', body: new URLSearchParams({ never: '1' }) });
  const later = await browser().create({ contact: 'nat@EXAMPLE.com' });
  // The same words as for a domain that takes no mail: whoever enters an address learns nothing about its owner.
  assert.equal(later.mail, 'refused');
  await reply(later.id);
  await delay(400);
  assert.equal(mails.length, before);
});

test('changing the contact moves or ends the mails, and deleting a report leaves no address behind', async () => {
  const { browser, team, reply, got, mails, mf } = main,
    before = mails.length,
    me = browser();
  const { id } = await me.create({}, {});
  assert.equal((await ok(me.owner({ op: 'contact', contact: 'old@example.com', mail: 'en' }))).mail, 'on');
  assert.equal((await ok(me.owner({ op: 'contact', contact: 'new@example.com', mail: 'sv' }))).mail, 'on');
  assert.equal((await me.owner({ op: 'contact', contact: 'a\u202eb' })).status, 400);
  assert.equal((await me.owner({ op: 'contact', contact: 'new@example.com', mail: 'xx' })).status, 400);
  await reply(id);
  const mail = await got(before + 1);
  assert.deepEqual(mail.to, ['new@example.com']);
  assert.match(mail.html, /<html lang="sv">/);
  const off = await ok(me.owner({ op: 'contact', contact: 'new@example.com' }));
  assert.deepEqual([off.contact, off.mail], ['new@example.com', undefined]);
  assert.equal((await ok(me.owner({ op: 'contact' }))).contact, undefined);
  assert.equal('contact' in (await ok(team(id))), false);
  await me.owner({ op: 'contact', contact: 'new@example.com', mail: 'en' });
  assert.equal((await me.owner({ op: 'delete' })).status, 204);
  assert.equal((await browser().open(tokenOf(mail))).status, 410);
  assert.equal((await me.owner({ op: 'contact', contact: 'x@example.com', mail: 'en' })).status, 410);
  assert.ok(mf);
});

test('a slow or full Resend never touches the report, and a retry is the same mail', async () => {
  const said = [
    { status: 500, body: '{"name":"application_error"}' },
    { status: 429, body: '{"name":"rate_limit_exceeded"}' },
    { status: 200, body: 'not json' },
  ];
  const { browser, reply, got, mails } = await setup({ answer: (_, n) => said[n - 1] && new Response(said[n - 1].body, said[n - 1]) });
  const me = browser();
  const { id } = await me.create({ contact: 'sam@example.com' });
  assert.ok((await reply(id)).reply);
  await got(4);
  assert.equal(new Set(mails.map((m) => m.key)).size, 1);
  assert.equal(new Set(mails.map((m) => JSON.stringify({ ...m, id: 0 }))).size, 1);
  assert.equal((await ok(me.owner())).mail, 'sent');
});

test('a used-up day waits for the next, and a refused mail says so on the receipt', async () => {
  const day = await setup({ answer: () => Response.json({ name: 'daily_quota_exceeded' }, { status: 429 }) });
  const me = day.browser();
  const { id } = await me.create({ contact: 'sam@example.com' });
  await day.reply(id);
  await day.got(1);
  assert.equal((await ok(me.owner())).mail, 'on');
  const refused = await setup({ answer: () => Response.json({ name: 'validation_error' }, { status: 403 }) });
  const you = refused.browser();
  const second = await you.create({ contact: 'sam@example.com' });
  await refused.reply(second.id);
  await refused.got(1);
  const r = await ok(you.owner());
  assert.deepEqual([r.mail, r.reply.text], ['failed', 'Try the cable of your phone.']);
});

test('no more than the day’s limits, for one address and for all', async () => {
  const { browser, reply, got, mails } = await setup({ patch: [['address: 5, day: 50', 'address: 2, day: 3']] });
  for (const contact of ['a@example.com', 'A@example.com', 'a@example.com', 'b@example.com', 'c@example.com']) {
    const { id } = await browser().create({ contact });
    await reply(id);
    await delay(200);
  }
  await got(3);
  assert.deepEqual(mails.map((m) => m.to[0]), ['a@example.com', 'A@example.com', 'b@example.com']);
});

test('a maintainer’s agent uses the inbox like its maintainer, and neither of them gets what is in a mail', async () => {
  const { mf, origin, mails, browser, team, got } = await setup();
  const key = random();
  const access = (headers, body) => fetch(origin + '/maintainer-access', { method: 'POST', headers, body: body && JSON.stringify(body) });
  const { id: request } = await ok(access({ 'X-Gather-Agent': key }));
  await ok(access({ Origin: origin, 'Content-Type': 'application/json', 'X-Gather': 'access' }, { op: 'authorize', id: request }));
  const agent = (path, body) => mf.dispatchFetch(origin + '/kiln-reports' + path, {
    method: body ? 'POST' : 'GET',
    headers: { 'X-Gather-Agent': key, ...(body && { 'Content-Type': 'application/json' }) },
    body: body && JSON.stringify(body),
  });
  const me = browser();
  const { id } = await me.create({ contact: 'robin@example.com' });
  await ok(agent('/' + id, { op: 'reply', text: 'Try the cable of your phone.' }));
  await got(1);
  const views = [await ok(agent('/' + id)), await ok(agent('')), await ok(team(id)), await ok(team())];
  assert.deepEqual(views.slice(0, 2), views.slice(2));
  assert.deepEqual([views[0].contact, views[0].mail], ['robin@example.com', 'sent']);
  // Whoever has the button's link reads the receipt, and whoever has the other one stops the mails.
  const secrets = [tokenOf(mails[0]), stopOf(mails[0]).searchParams.get('t'), mails[0].tags[0].value];
  for (const one of secrets) assert.ok(one && !JSON.stringify(views).includes(one));
  assert.equal(views[0].turn, undefined);
  // The links are for the owner's browser. An agent's key opens none of them.
  assert.equal((await agent('/link', { token: secrets[0] })).status, 401);
  await ok(me.open(secrets[0]));
});
test('without the secrets reports work as before, and the receipt says there is no email', async () => {
  for (const missing of ['RESEND_API_KEY', 'MAIL_KEY', 'RESEND_WEBHOOK_SECRET']) {
    const { browser, team, reply, mails, origin } = await setup({ bindings: { [missing]: '' } });
    const { id, mail } = await browser().create({ contact: 'sam@example.com' });
    assert.equal(mail, 'off');
    assert.deepEqual(await ok(fetch(origin + '/kiln-reports/offers', { headers: { origin: kiln } })), { week: true, month: true, every: true, confirms: true, mail: false });
    await reply(id);
    await delay(300);
    assert.equal(mails.length, 0);
    assert.equal((await ok(team(id))).contact, 'sam@example.com');
  }
});

test('an address whose domain takes no mail is named at once, and any doubt lets it pass', async () => {
  const dns = (name) =>
    ({ 'nowhere.example': { Status: 3 }, 'null.example': { Status: 0, Answer: [{ type: 15, data: '0 .' }] }, 'odd.example': { Status: 2 } })[name];
  const { browser, asked } = await setup({ dns });
  for (const [domain, state] of [['nowhere.example', 'refused'], ['null.example', 'refused'], ['odd.example', 'on'], ['fine.example', 'on']])
    assert.equal((await browser().create({ contact: 'someone@' + domain })).mail, state, domain);
  // Only the domain is looked up.
  assert.equal(asked.some((name) => name.includes('someone')), false);
});

test('only Resend’s own signed events count, and only in time', async () => {
  const { browser, reply, got, mails, origin, event } = main,
    me = browser();
  const { id } = await me.create({ contact: 'pat@example.com' });
  await reply(id);
  const mail = await got(mails.length + 1);
  assert.equal(await event('email.bounced', mail, { key: randomBytes(24).toString('base64') }), 401);
  assert.equal(await event('email.bounced', mail, { at: Math.floor(Date.now() / 1000) - 301 }), 401);
  assert.equal(await event('email.bounced', mail, { change: ' ' }), 401);
  assert.equal((await fetch(origin + '/mail/events', { method: 'POST', body: '{}' })).status, 401);
  assert.equal(await event('email.delivered', mail), 200);
  assert.equal((await ok(me.owner())).mail, 'sent');
  assert.equal(await event('email.bounced', mail), 200);
  assert.equal((await ok(me.owner())).mail, 'refused');
});

test('Kiln can ask what it may promise, and only Kiln', async () => {
  const at = main.origin + '/kiln-reports/offers';
  assert.deepEqual(await ok(fetch(at, { headers: { origin: kiln } })), { week: true, month: true, every: true, confirms: true, mail: true });
  assert.equal((await fetch(at)).status, 403);
  assert.equal((await fetch(at, { headers: { origin: 'https://example.com' } })).status, 403);
});

// Interrupted, late and changed deliveries. The clock only moves when the test says so.

test('stopping and adding an address again brings no link back, and five mails stay five', async () => {
  const { asking, browser, reply, mails, later } = await setup({ own: true });
  const r = await asking('one@example.com');
  const phone = browser();
  const links = [];
  let n = 1;
  for (const kind of ['blocks', 'logo', 'compare', 'checksum', 'boot', 'reply']) {
    const asked = kind === 'reply' ? undefined : await r.ask(kind);
    if (!asked) await reply(r.id);
    await later(5 * minute);
    if (n <= 5) links.push(tokenOf(mails.at(-1)));
    assert.equal(mails.length, Math.min(n, 5), kind);
    assert.equal(new Set(links).size, Math.min(n, 5));
    await r.contactNow('one@example.com', null); // "Stop emails"
    await r.contactNow(`next${n++}@example.com`);
    for (const link of links) assert.equal((await phone.open(link)).status, 410);
    if (asked) await r.decline(asked);
    else break;
  }
});

test('a mail in line is looked at again right before it goes', async () => {
  const changes = {
    deleted: (r) => r.owner({ op: 'delete' }),
    'another address': (r) => r.contactNow('new@example.com'),
    'no address': (r) => r.contactNow(),
    seen: async (r) => r.owner({ op: 'seen', at: (await ok(r.owner())).request.at }),
    declined: async (r) => r.decline(await ok(r.owner())),
    expired: (_, s) => s.expire(),
  };
  for (const [name, change] of Object.entries(changes)) {
    let hold;
    const s = await setup({ own: true, answer: async (_, n) => void (n === 1 && (await hold())) });
    const first = await s.asking('first@example.com');
    const second = await s.asking('second@example.com');
    await first.ask('logo');
    await delay(5);
    await second.ask('logo');
    // While the first waits for Resend, the second changes.
    hold = () => change(second, { expire: () => fetch(s.origin + '/test', { method: 'POST', body: JSON.stringify({ ahead: 15 * day }) }) });
    await s.later(6 * minute);
    assert.deepEqual(s.mails.map((m) => m.to[0]), ['first@example.com'], name);
  }
});

test('a late failure is only about its own mail', async () => {
  let hold;
  const { asking, mails, later } = await setup({
    own: true,
    answer: async (_, n) => {
      if (n > 1) return;
      await hold();
      return Response.json({ name: 'validation_error' }, { status: 403 });
    },
  });
  const r = await asking('old@example.com');
  const asked = await r.ask('logo');
  hold = () => r.contactNow('new@example.com');
  await later(5 * minute);
  assert.equal(await r.state(), 'on');
  await r.decline(asked);
  await r.ask('blocks');
  await later(5 * minute);
  assert.deepEqual(mails.map((m) => m.to[0]), ['old@example.com', 'new@example.com']);
  assert.equal(await r.state(), 'sent');
});

test('a day that is used up costs nobody their mail, whatever the time of the first try', async () => {
  const full = { name: 'daily_quota_exceeded' };
  for (const [time, days] of [['00:01', 1], ['00:30', 1], ['00:30', 3], ['12:00', 1], ['23:59', 1]]) {
    const name = `${time}, ${days}`;
    const { asking, browser, mails, later, now } = await setup({
      own: true,
      answer: (_, n) => (n <= days ? Response.json(full, { status: 429 }) : undefined),
    });
    const until = async (hours, minutes) => later(new Date(now()).setUTCHours(24 + hours, minutes, 0, 0) - now());
    const r = await asking('first@example.com');
    await until(...time.split(':').map(Number));
    await later(-5 * minute);
    await r.ask('logo');
    await later(5 * minute + 50);
    assert.deepEqual([mails.length, await r.state()], [1, 'on'], name);
    for (let n = 1; n <= days; n++) {
      assert.equal(mails.length, n, name);
      await until(0, 6);
    }
    assert.deepEqual([mails.length, await r.state()], [days + 1, 'sent'], name);
    assert.equal(new Set(mails.map((m) => m.key)).size, 1);
    // Its link has its full week, counted from the mail that went out.
    await later(6.9 * day);
    await ok(browser().open(tokenOf(mails.at(-1))));
    await later(day);
    assert.equal(mails.length, days + 1, name);
  }
});

test('a mail that may have arrived is never sent again after a day, and one that surely didn’t still goes out', async () => {
  const cases = [
    [() => new Response(null, { status: 502 }), 2, 'failed'],
    [() => Response.json({ name: 'rate_limit_exceeded' }, { status: 429 }), 3, 'sent'],
  ];
  for (const [first, sent, state] of cases) {
    const said = [first(), Response.json({ name: 'daily_quota_exceeded' }, { status: 429 })];
    const { asking, mails, later, now } = await setup({ own: true, answer: (_, n) => said[n - 1] });
    const r = await asking('first@example.com');
    await later(new Date(now()).setUTCHours(24, 25, 0, 0) - now());
    await r.ask('logo');
    await later(5 * minute + 50);
    await later(2 * minute);
    assert.equal(mails.length, 2);
    await later(day);
    await later(day);
    assert.deepEqual([mails.length, await r.state()], [sent, state]);
  }
});

test('seeing one message leaves the mail about a newer one in line', async () => {
  for (const [name, at] of [['an older message', (old) => old], ['a page that doesn’t say which', () => undefined], ['nonsense', () => 'x']]) {
    const { asking, reply, mails, later } = await setup({ own: true });
    const r = await asking('first@example.com');
    const { request } = await r.ask('logo');
    await later(minute);
    await reply(r.id);
    const seen = await ok(r.owner({ op: 'seen', at: at(request.at) }));
    assert.equal(seen.reply.text, 'Try the cable of your phone.');
    await later(5 * minute);
    assert.equal(mails.length, 1, name);
    // Now they see that one, and there is nothing left to say.
    await ok(r.owner({ op: 'seen', at: seen.reply.at }));
    await later(day);
    assert.equal(mails.length, 1, name);
  }
});

test('answering, declining or sending the file takes the mail out of the line', async () => {
  const { asking, mails, later, origin } = await setup({ own: true });
  const image = Buffer.alloc(4096);
  image.write('ANDROID!');
  const acts = {
    logo: (r, request) => ok(r.owner({ op: 'answer', request, value: 'present' })),
    blocks: (r, request) => ok(r.owner({ op: 'decline', request })),
    boot: async (r, request) => {
      const sha = createHash('sha256').update(image).digest('hex');
      const { upload } = await ok(r.owner({ op: 'begin', request, size: image.length, sha, consent: 'share-original' }));
      const headers = { origin: kiln, Authorization: 'Bearer ' + r.key, 'Content-Type': 'application/octet-stream', 'X-Upload': upload.id, 'X-Offset': '0' };
      const done = await ok(fetch(origin + '/kiln-reports/mine/boot', { method: 'PUT', headers, body: image }));
      assert.equal(done.items.at(-1).size, image.length);
    },
  };
  for (const [kind, act] of Object.entries(acts)) {
    const r = await asking(kind + '@example.com');
    const { request } = await r.ask(kind);
    await act(r, request.id);
    await later(6 * minute);
    assert.equal(mails.length, 0, kind);
  }
});

test('a mail whose answer got lost has used its place in the day', async () => {
  const { asking, mails, later } = await setup({
    own: true,
    patch: [['address: 5, day: 50', 'address: 5, day: 1']],
    answer: (_, n) => (n === 1 ? new Response(null, { status: 502 }) : undefined),
  });
  const first = await asking('first@example.com'),
    second = await asking('second@example.com');
  await first.ask('logo');
  await later(30_000);
  await second.ask('logo');
  await later(4.5 * minute);
  // The second is due before the first is tried again. The first may have arrived, so there is no room for it.
  await later(30_000);
  await later(2 * minute);
  assert.deepEqual(mails.map((m) => m.to[0]), ['first@example.com', 'first@example.com']);
  assert.deepEqual([await first.state(), await second.state()], ['sent', 'on']);
});

test('many replies at once get no more mails than the day has', async () => {
  const { asking, mails, later } = await setup({ own: true, patch: [['address: 5, day: 50', 'address: 2, day: 6']] });
  const all = await Promise.all(Array.from({ length: 12 }, (_, i) => asking(`p${i % 4}@example.com`)));
  await Promise.all(all.map((r) => r.ask('logo')));
  await Promise.all([later(5 * minute), ...all.map((r) => r.ask('logo').catch(() => {}))]);
  await later(minute);
  assert.equal(mails.length, 6);
  for (const count of Object.values(Object.groupBy(mails, (m) => m.to[0]))) assert.ok(count.length <= 2);
});

test('after a restart the retry has the same key and link, and one mail is counted', async () => {
  let s;
  const crash = { left: 1 };
  s = await setup({ own: true, answer: async () => void (crash.left-- > 0 && (await s.quit())) });
  const r = await s.asking('first@example.com');
  await r.ask('logo');
  await fetch(s.origin + '/test', { method: 'POST', body: JSON.stringify({ ahead: 5 * minute, call: 'ring' }) });
  assert.equal(await r.state(), 'on');
  await s.later(7 * minute);
  assert.equal(s.mails.length, 2);
  assert.equal(new Set(s.mails.map((m) => m.key + m.text)).size, 1);
  assert.equal(await r.state(), 'sent');
});

test('a mail that arrived although a restart lost the answer has a link that works, and isn’t sent again once it was used', async () => {
  let s;
  const crash = { left: 1 };
  s = await setup({ own: true, answer: async () => void (crash.left-- > 0 && (await s.quit())) });
  const r = await s.asking('first@example.com');
  await r.ask('logo');
  await fetch(s.origin + '/test', { method: 'POST', body: JSON.stringify({ ahead: 5 * minute, call: 'ring' }) });
  await ok(s.browser().open(tokenOf(s.mails[0])));
  await s.later(7 * minute);
  assert.equal(s.mails.length, 1);
});

test('an alarm that comes a day late tries nothing Resend could take for a new mail', async () => {
  const { asking, mails, later } = await setup({ own: true, answer: () => new Response(null, { status: 500 }) });
  const r = await asking('late@example.com');
  await r.ask('logo');
  await later(5 * minute);
  assert.equal(mails.length, 1);
  assert.equal(await r.state(), 'on');
  await later(24 * hour);
  assert.equal(mails.length, 1);
  assert.equal(await r.state(), 'failed');
});

test('a day’s limit ends when the next UTC day begins, and what waited goes out then', async () => {
  const { asking, mails, later, now } = await setup({ own: true, patch: [['address: 5, day: 50', 'address: 5, day: 2']] });
  const until = (h, m) => (new Date(now()).setUTCHours(24 + h, m, 0, 0) - now());
  await later(until(23, 0));
  const all = await Promise.all(['a', 'b', 'c', 'd'].map((name) => asking(name + '@example.com')));
  await Promise.all(all.map((r) => r.ask('logo')));
  await later(5 * minute);
  assert.equal(mails.length, 2);
  await later(until(0, 6));
  assert.equal(mails.length, 4);
  assert.deepEqual(await Promise.all(all.map((r) => r.state())), ['sent', 'sent', 'sent', 'sent']);
});

test('a stop link is only about the address its mail went to', async () => {
  const { asking, browser, mails, later, stop } = await setup({ own: true });
  const r = await asking('old@example.com');
  const asked = await r.ask('logo');
  await later(5 * minute);
  await r.contactNow('new@example.com');
  assert.equal((await stop(mails[0])).status, 200);
  assert.equal(await r.state(), 'on');
  assert.equal((await stop(mails[0], new URLSearchParams({ never: '1' }))).status, 200);
  assert.equal(await r.state(), 'on');
  await r.decline(asked);
  await r.ask('blocks');
  await later(5 * minute);
  assert.deepEqual(mails.map((m) => m.to[0]), ['old@example.com', 'new@example.com']);
  assert.equal((await browser().create({ contact: 'new@example.com' })).mail, 'on');
  assert.equal((await browser().create({ contact: 'old@example.com' })).mail, 'refused');
});

test('a bounce finds its mail, however old it is', async () => {
  const { asking, mails, later, event } = await setup({ own: true });
  const r = await asking('gone@example.com');
  await r.decline(await r.ask('logo').then(async (asked) => (await later(5 * minute), asked)));
  await r.ask('blocks');
  await later(5 * minute);
  assert.equal(mails.length, 2);
  assert.equal(await event('email.bounced', mails[0]), 200);
  assert.equal(await r.state(), 'refused');
  // The same again, after the address was entered once more, changes nothing. Nor does an older, milder one.
  await r.contactNow('other@example.com');
  await r.contactNow('gone@example.com');
  assert.equal(await r.state(), 'on');
  assert.equal(await event('email.bounced', mails[0]), 200);
  assert.equal(await event('email.failed', mails[0]), 200);
  assert.equal(await r.state(), 'on');
});

test('a failure of an older mail says nothing about the newer one, and a complaint is never undone', async () => {
  const { asking, mails, later, event } = await setup({ own: true });
  const r = await asking('kim@example.com');
  await r.decline(await r.ask('logo').then(async (asked) => (await later(5 * minute), asked)));
  await r.ask('blocks');
  await later(5 * minute);
  assert.equal(await event('email.failed', mails[0]), 200);
  assert.equal(await r.state(), 'sent');
  assert.equal(await event('email.complained', mails[1]), 200);
  assert.equal(await event('email.failed', mails[1]), 200);
  assert.equal(await r.state(), 'refused');
});

test('an event that is faster than the answer to us is kept', async () => {
  let s;
  s = await setup({ own: true, answer: async (mail) => void assert.equal(await s.event('email.bounced', mail), 200) });
  const r = await s.asking('fast@example.com');
  await r.ask('logo');
  await s.later(5 * minute);
  assert.equal(await r.state(), 'refused');
  // Also when a restart loses that answer, and only the retry learns which mail it was.
  const crash = { left: 1 };
  s = await setup({ own: true, answer: async () => void (crash.left-- > 0 && (await s.quit())) });
  const other = await s.asking('slow@example.com');
  await other.ask('logo');
  await fetch(s.origin + '/test', { method: 'POST', body: JSON.stringify({ ahead: 5 * minute, call: 'ring' }) });
  assert.equal(await s.event('email.bounced', s.mails[0], { at: Math.floor(Date.now() / 1000) + 300 }), 200);
  await s.later(7 * minute);
  assert.equal(await other.state(), 'refused');
  // One about a mail that isn't ours changes nothing.
  for (const tags of [[], [{ name: 'mail', value: randomUUID() }]])
    assert.equal(await s.event('email.bounced', { id: randomUUID(), to: ['slow@example.com'], tags }), 200);
});

test('a bounce counts although a restart lost Resend’s answer and the retry was cancelled', async () => {
  for (const type of ['email.bounced', 'email.complained', 'email.suppressed']) {
    let s;
    const crash = { left: 1 };
    s = await setup({ own: true, answer: async () => void (crash.left-- > 0 && (await s.quit())) });
    const r = await s.asking('gone@example.com');
    const asked = await r.ask('logo');
    await fetch(s.origin + '/test', { method: 'POST', body: JSON.stringify({ ahead: 5 * minute, call: 'ring' }) });
    await r.decline(asked);
    assert.equal(await s.event(type, s.mails[0], { at: Math.floor(Date.now() / 1000) + 300 }), 200);
    assert.equal(await r.state(), 'refused', type);
    await r.ask('blocks');
    await s.later(12 * minute);
    assert.equal(s.mails.length, 1, type);
  }
});

test('of two changes of the contact the newer one stays, however long the older one takes', async () => {
  const hold = {};
  const { asking, mails, later, stop } = await setup({ own: true, dns: (name) => (name === 'slow.example' ? new Promise((done) => (hold.free = () => done())) : undefined) });
  const slow = async (r, contact) => {
    delete hold.free;
    const answer = r.owner({ op: 'contact', contact, mail: 'en' });
    while (!hold.free) await delay(5);
    return async () => (hold.free(), (await answer).status);
  };
  const r = await asking('first@example.com');
  for (const [newer, contact, mail] of [
    [() => r.contactNow(), undefined, undefined],
    [() => r.contactNow('robin on Discord', null), 'robin on Discord', undefined],
    [() => r.contactNow('new@example.com'), 'new@example.com', 'on'],
  ]) {
    const finish = await slow(r, 'old@slow.example');
    await newer();
    assert.equal(await finish(), 409);
    const now = await ok(r.owner());
    assert.deepEqual([now.contact, now.mail], [contact, mail]);
  }
  // Nothing else happened: it is saved.
  assert.equal(await (await slow(r, 'old@slow.example'))(), 200);
  assert.equal(await r.state(), 'on');
  // The stop link in a mail is a decision too.
  await r.ask('logo');
  await later(5 * minute);
  const finish = await slow(r, 'old@slow.example');
  assert.equal((await stop(mails[0])).status, 200);
  assert.equal(await finish(), 409);
  assert.equal(await r.state(), 'stopped');
});

test('a report is there before anyone looks up its domain, and stays when that is interrupted', async () => {
  const hold = {};
  const s = await setup({ own: true, dns: () => new Promise((done) => (hold.free = done)) });
  const me = s.browser();
  const sent = me.create({ contact: 'robin@nowhere.example' }).catch((error) => error);
  while (!hold.free) await delay(5);
  const now = await ok(me.owner());
  assert.deepEqual([now.contact, now.mail], ['robin@nowhere.example', 'on']);
  await s.quit();
  await sent;
  assert.equal((await ok(me.owner())).contact, 'robin@nowhere.example');
  // The same again, after a lost answer, is still the same report.
  assert.equal((await me.create({ contact: 'robin@nowhere.example' })).created, now.created);
  const other = s.browser();
  delete hold.free;
  const late = other.create({ contact: 'kim@nowhere.example' });
  while (!hold.free) await delay(5);
  hold.free({ Status: 3 });
  assert.equal((await late).mail, 'refused');
});

test('a link that needed retries works for a week from the first attempt', async () => {
  const { asking, browser, mails, later } = await setup({ own: true, answer: (_, n) => (n < 6 ? new Response(null, { status: 500 }) : undefined) });
  const r = await asking('retry@example.com');
  await r.ask('logo');
  await later(5 * minute);
  for (const m of [1, 5, 30, 120, 360]) await later(m * minute);
  assert.equal(mails.length, 6);
  const link = tokenOf(mails[0]);
  await later(7 * day - 517 * minute);
  await ok(browser().open(link));
});

test('a link that needed retries ends a week after the first one', async () => {
  const { asking, browser, mails, later } = await setup({ own: true, answer: (_, n) => (n < 6 ? new Response(null, { status: 500 }) : undefined) });
  const r = await asking('retry@example.com');
  await r.ask('logo');
  await later(5 * minute);
  for (const m of [1, 5, 30, 120, 360]) await later(m * minute);
  await later(7 * day - 515 * minute);
  assert.equal((await browser().open(tokenOf(mails[0]))).status, 410);
});

test('deleting a report takes the mails of earlier days with it at once', async () => {
  const { asking, later, peek } = await setup({ own: true });
  const r = await asking('done@example.com');
  await r.ask('logo');
  await later(5 * minute);
  await later(day);
  assert.equal((await peek('SELECT * FROM mails')).rows.length, 1);
  assert.equal((await r.owner({ op: 'delete' })).status, 204);
  assert.deepEqual((await peek('SELECT * FROM mails')).rows, []);
});

test('"never again" ends after its year, and then nothing is left of it', async () => {
  const { asking, browser, mails, later, stop, peek } = await setup({ own: true });
  const r = await asking('nat@example.com');
  await r.ask('logo');
  await later(5 * minute);
  await stop(mails[0], new URLSearchParams({ never: '1' }));
  assert.equal((await browser().create({ contact: 'nat@example.com' })).mail, 'refused');
  await later(364 * day);
  assert.equal((await browser().create({ contact: 'nat@example.com' })).mail, 'refused');
  const { rows, alarm } = await peek('SELECT until FROM never');
  assert.equal(rows.length, 1);
  assert.ok(alarm <= rows[0].until, 'something wakes up to delete it');
  await later(2 * day);
  assert.deepEqual((await peek('SELECT * FROM never')).rows, []);
  assert.equal((await browser().create({ contact: 'nat@example.com' })).mail, 'on');
});

test('nothing about an address stays once its report and that day are over', async () => {
  const { asking, mails, later, peek } = await setup({ own: true });
  const r = await asking('done@example.com');
  await r.ask('logo');
  await later(5 * minute);
  assert.equal(mails.length, 1);
  assert.equal((await r.owner({ op: 'delete' })).status, 204);
  // Until midnight the hash counts for the limits of the day.
  assert.equal((await peek('SELECT * FROM mails')).rows.length, 1);
  await later(day);
  for (const table of ['mails', 'never']) assert.deepEqual((await peek('SELECT * FROM ' + table)).rows, [], table);
  assert.doesNotMatch(JSON.stringify(await peek('SELECT * FROM reports')), /done@/);
});

test('knows an address from a name', () => {
  for (const good of ['a@b.co', 'first.last+kiln@sub.example.museum', " o'neil@example.com "]) assert.ok(mailAddress(good), good);
  for (const bad of ['robin', '@robin', 'robin#1234', 'a@b', 'a@@b.co', 'a b@c.co', 'a@b.co, c@d.co', 'a@-b.co', 'a@b..co', 'a@1.2.3.4', '<a@b.co>', 'a@b.co\nBcc: c@d.co', undefined])
    assert.equal(mailAddress(bad), undefined, String(bad));
});

const links = { open: 'https://kiln.example/#a', stop: 'https://gather.example/?t="><script>', privacy: 'https://site.example/' };
const lum = (hex) => {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
};
const contrast = (a, b) => (Math.max(lum(a), lum(b)) + 0.05) / (Math.min(lum(a), lum(b)) + 0.05);

const hostile = '"><img src=x onerror=alert(1)>&amp;';
const harmless = '&#34;&#62;&#60;img src=x onerror=alert(1)&#62;&#38;amp;';

test('whatever is put into a mail comes out as text, in every place it has', () => {
  const links = { open: 'https://kiln.example/', stop: 'https://gather.example/stop', privacy: 'https://gather.example/privacy' };
  const words = mailWords('en');
  const answered = { answer: 'reply+x@help.glassworks.dev' };
  const session = { title: 2, body: 2, button: 1, once: 1, noReply: 1, why: 1, stop: 1, privacy: 1 };
  const reply = { title: 2, wrote: 1, see: 1, rest: 1, once: 1, noReply: 1, why: 1, stop: 1, privacy: 1 };
  const asked = { question: 2, asks: 1, answer: 1, where: 1, once: 1, noReply: 1, why: 1, stop: 1, privacy: 1 };
  const check = (name, { html }, times) => {
    assert.ok(!html.includes('<img src=x'), name);
    assert.equal(html.split(harmless).length - 1, times, name);
  };
  for (const [kind, places, said] of [['session', session], ['report', reply, { text: 'x' }], ['report', asked, { text: 'x', asked: true }], ['report', { answerMail: 1, once: 1, rest: 1 }, { text: 'x', ...answered }]])
    for (const [name, times] of Object.entries(places)) {
      const own = kind === 'session' && Object.hasOwn(words.session, name) ? words.session : words;
      const before = own[name];
      own[name] = hostile;
      try {
        check(kind + ' ' + name, look(kind, 'en', links, said), times);
      } finally {
        own[name] = before;
      }
    }
  // In the message itself, and in its first words for the list of mails.
  check('what we wrote', look('report', 'en', links, { text: hostile }), 2);
  check('why we ask', look('report', 'en', links, { text: 'x', reason: hostile, asked: true }), 1);
  for (const name of Object.keys(links)) check(name, look('report', 'en', { ...links, [name]: hostile }), 1);
  check('language', look('report', hostile, links), 1);
});

test('whatever is put into the stop page comes out as text, in every place it has', async () => {
  const names = ['stop', 'stopTitle', 'stopBody', 'never', 'neverBody', 'stopped', 'neverDone', 'ended'];
  const words = names.map((name) => ["    " + name + ": '" + mailWords('en')[name], '    ' + name + ": '" + name + hostile]);
  const { mf, origin, browser, reply, got } = await setup({ words });
  await reply((await browser().create({ contact: 'jo@example.com' })).id);
  const { pathname, search } = stopOf(await got(1));
  const page = async (path, choice) => {
    const r = await mf.dispatchFetch(origin + path, choice && { method: 'POST', body: new URLSearchParams({ [choice]: '1' }) });
    const text = await r.text();
    assert.ok(!text.includes('<img'), text);
    // The words that are there, each as text, and what else the page has.
    return [r.status, [...text.matchAll(/>(\w+)"&gt;&lt;img src=x onerror=alert\(1\)&gt;&amp;amp;</g)].map((m) => m[1]), text.split('<form').length - 1];
  };
  assert.deepEqual(await page(pathname + search), [200, ['stopTitle', 'stopTitle', 'stop', 'stopBody', 'never', 'neverBody'], 2]);
  assert.deepEqual(await page(pathname + search, 'other'), [400, ['stopTitle', 'stopTitle', 'stop', 'stopBody', 'never', 'neverBody'], 2]);
  assert.deepEqual(await page(pathname + search, 'stop'), [200, ['stop', 'stop', 'stopped'], 0]);
  assert.deepEqual(await page(pathname + search, 'never'), [200, ['stop', 'stop', 'neverDone'], 0]);
  assert.deepEqual(await page(pathname), [410, ['stop', 'stop', 'ended'], 0]);
});

test('what we wrote keeps its lines, and a link in it stays text', () => {
  const text = 'First line.\n\n  <b>Second</b> & https://example.com/?a=1&b=2\n**third** \u05e9\u05dc\u05d5\u05dd';
  const { html, text: plain } = look('report', 'en', links, { text });
  assert.ok(html.includes('>First line.<br><br>  &#60;b&#62;Second&#60;/b&#62; &#38; https://example.com/?a=1&#38;b=2<br>**third** \u05e9\u05dc\u05d5\u05dd</td>'));
  assert.equal(html.split('<a ').length, 4, 'only our own three links');
  assert.ok(plain.includes('\n\n> First line.\n> \n>   <b>Second</b> & https://example.com/?a=1&b=2\n> **third** \u05e9\u05dc\u05d5\u05dd\n\n'));
  const first = (said) => /overflow:hidden">(.*?)<\/div>/.exec(look('report', 'en', links, { text: said }).html)[1];
  assert.equal(first(text), 'First line. &#60;b&#62;Second&#60;/b&#62; &#38; https://example.com/?a=1&#38;b=2 **third** \u05e9\u05dc\u05d5\u05dd');
  assert.equal(first('word '.repeat(60)), 'word '.repeat(28).trim() + '…');
  assert.equal(first('😀'.repeat(200)), '😀'.repeat(70) + '…');
  assert.equal(first('a' + '😀'.repeat(200)), 'a' + '😀'.repeat(69) + '…');
});

test('a session’s mail never has a message in it', () => {
  for (const language of languages) {
    const { html, text } = look('session', language, links);
    assert.ok(html.includes(mailWords(language).session.body) && text.includes(mailWords(language).session.body));
    assert.doesNotMatch(html, /dir="auto"/);
  }
});

const longest = Array.from({ length: 6 }, (_, n) => `${n + 1}. ` + 'Try <another> cable & "port". '.repeat(7)).join('\n').slice(0, 1200).padEnd(1200, 'x');
test('a mail stays readable without its glow, pictures and styles, in every language', () => {
  assert.equal(longest.length, 1200);
  for (const [kind, said] of [['report', () => ({ text: longest })], ['report', (l) => ({ ...reportQuestions[l].boot, asked: true })], ['session', () => undefined]])
    for (const language of languages) {
      const { subject, html, text, pictures } = look(kind, language, links, said(language));
      // All of it: nobody has to press the button to read the end.
      if (kind === 'report') {
        const shown = /<td dir="auto"[^>]*>(.*?)(?:<div|<\/td>)/.exec(html)[1].replaceAll('<br>', '\n').replace(/&#(\d+);/g, (_, n) => String.fromCharCode(n));
        assert.equal(shown, said(language).text);
        assert.ok(html.includes(`<td dir="auto" bgcolor="${colors.quote}" style="background-color:${colors.quote};`));
        assert.ok(contrast(colors.title, colors.quote) >= 4.5);
      }
      const bare = html.replace(/<style>.*?<\/style>/gs, '').replace(/background-image:.*?(?=;border|")/g, '');
      assert.doesNotMatch(bare, /gradient/);
      // The card is dark by itself, both ways a mail app may read it, and so is what is on it.
      assert.ok(bare.includes(`<td id="card" bgcolor="${colors.card}" style="background-color:${colors.card};`));
      assert.ok(bare.includes(`border:1px solid ${colors.edge}`));
      for (const name of ['title', 'text', 'small']) {
        assert.ok(contrast(colors[name], colors.card) >= 4.5, name);
        assert.ok(bare.includes('color:' + colors[name]), name);
      }
      assert.ok(contrast(colors.foot, colors.page) >= 4.5);
      assert.ok(contrast(colors.ink, /bgcolor="(#[0-9a-f]{6})" style="[^"]*"><a /.exec(bare)[1]) >= 4.5);
      assert.match(html, /<meta name="color-scheme" content="light dark">/);
      assert.ok(html.includes('<html lang="' + language + '">'));
      assert.doesNotMatch(html, /<script|undefined|src="(?!cid:mark")|@import|url\(/);
      assert.doesNotMatch(text, /undefined|&#/);
      assert.ok(subject.length <= 60 && !/[\r\n]/.test(subject), subject);
      assert.deepEqual(pictures.map((p) => p.content_id), ['mark']);
      assert.ok(html.length < 20_000);
    }
});

// What Proton Mail does to every mail in dark mode, in short: a background lighter than 30% gets dark, gradients too, and a
// text without enough contrast on #191927 gets white. Its rules beat a style attribute and a class, but not an id.
test('the parts that must keep their colors in Proton’s dark mode do', () => {
  const light = (hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).reduce(([a, b], v) => [Math.max(a, v), Math.min(b, v)], [0, 1]).reduce((a, b) => (a + b) / 2);
  for (const kind of ['report', 'session']) {
    const { html } = look(kind, 'en', links);
    const [plain, fixed] = [...html.matchAll(/<style>(.*?)<\/style>/gs)].map((m) => m[1]);
    const [, names, rules] = /^:root\{(.*?)\}(.*)$/.exec(fixed);
    // Lit parts: only variables, each declared, and with the same color beside it for the apps that drop the declaration.
    assert.doesNotMatch(rules.replace(/var\([^()]*\)/g, ''), /#[0-9a-f]{6}/i);
    const used = [...rules.matchAll(/var\(([^()]*)\)/g)].map((m) => m[1].split(','));
    assert.ok(used.length >= 10);
    for (const [name, color] of used) assert.ok((';' + names + ';').includes(`;${name}:${color};`), name);
    for (const part of ['#go', '#lamp', '#card', '#go a']) assert.ok(rules.includes(part + '{') || rules.includes(part + ','), part);
    // Our own night, which it has no reason to change.
    const [, night] = /#all,#page\{background-color:(#\w+)!important\}/.exec(plain);
    const [, foot] = /#foot\{color:(#\w+)!important\}/.exec(plain);
    assert.ok(light(night) <= 0.3 && contrast(foot, '#191927') >= 4.5 && contrast(foot, night) >= 4.5);
    for (const name of ['edge', 'card', 'quote']) assert.ok(light(colors[name]) <= 0.3, name);
    // Where ids don't count, a page this light becomes a neutral near-black, never blue.
    assert.ok(light(colors.page) >= 0.95);
    for (const id of ['all', 'page', 'card', 'lamp', 'go', 'foot']) assert.equal(html.split(`id="${id}"`).length, 2, id);
  }
});
