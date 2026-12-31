// Emails about a private report, with the real Worker and storage and a pretend Resend. Nothing here reaches the network.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { createHmac, randomBytes, randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { start } from './raw.mjs';
import { colors, look } from '../src/mail-look.mjs';
import { languages } from '../src/mail-words.mjs';
import { mailAddress } from '../public/kiln-report.mjs';

const kiln = 'http://127.0.0.1:5174';
const example = { frame: 'aqara-s1-plus', check: 'installStopped', copy: 'none' };
const secret = randomBytes(24).toString('base64');
const random = () => randomBytes(32).toString('hex');
const workers = [];
after(() => Promise.all(workers.map((mf) => mf.dispose())));

/** A Worker whose five minutes are `wait` ms, and the mails its Resend got. `answer` decides what Resend says. */
async function setup({ patch = [], bindings = {}, answer, dns } = {}) {
  const mails = [],
    asked = [];
  const quick = [
    ['export const wait = 5 * minute', 'export const wait = 100'],
    ['[1, 5, 30, 120, 360].map((n) => n * minute)', '[50, 50, 50, 50, 50]'],
    ...patch,
  ];
  const s = await start(
    { 'mail.mjs': quick },
    {
      bindings: {
        LOCAL_DEMO: '1',
        RESEND_API_KEY: 'test-only',
        MAIL_KEY: random(),
        RESEND_WEBHOOK_SECRET: 'whsec_' + secret,
        ...bindings,
      },
      outboundService: async (req) => {
        const url = new URL(req.url);
        if (url.hostname === 'cloudflare-dns.com') {
          asked.push(url.searchParams.get('name'));
          return Response.json(dns?.(url.searchParams.get('name')) ?? { Status: 0, Answer: [{ type: 15, data: '10 mx.example.' }] });
        }
        assert.equal(req.method + ' ' + req.url, 'POST https://api.resend.com/emails');
        assert.equal(req.headers.get('Authorization'), 'Bearer test-only');
        const mail = { ...(await req.json()), key: req.headers.get('Idempotency-Key'), id: randomUUID() };
        mails.push(mail);
        const said = answer?.(mail, mails.length);
        return said ?? Response.json({ id: mail.id });
      },
    },
  );
  workers.push(s.mf);
  const post = (path, headers, body) =>
    fetch(s.origin + path, {
      method: body ? 'POST' : 'GET',
      headers: body ? { ...headers, 'Content-Type': 'application/json' } : headers,
      body: body && JSON.stringify(body),
    });
  const browser = (key = random()) => {
    const headers = { origin: kiln, Authorization: 'Bearer ' + key };
    return {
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
  return { ...s, mails, asked, browser, team, reply, again, got };
}
async function ok(response) {
  const r = await response;
  assert.ok(r.ok, 'Expected success, got ' + r.status);
  return r.json();
}
const tokenOf = (mail) => /reports#open=([a-f0-9]{80})\n/.exec(mail.text)[1];
const stopOf = (mail) => new URL(/<(.+)>/.exec(mail.headers['List-Unsubscribe'])[1]);

const main = await setup();

test('one fixed mail tells that there is a reply, and nothing else about the report', async () => {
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
    for (const secretWord of ['aqara', 'S1', 'cable', 'hallway', 'robin', 'stopped'])
      assert.equal(part.includes(secretWord), false, secretWord);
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

test('someone who saw the reply gets no mail, and after one mail there is none until they are back', async () => {
  const { browser, team, reply, got, mails } = main,
    before = mails.length,
    me = browser();
  const facts = { ...example, check: 'resourceTail', during: 'bootPrepare', copy: 'verified', frame: 'sonoff-nspanel-pro-gen2' };
  const { id } = await me.create({ ...facts, contact: 'kim@example.com' });
  const ask = (kind) => ok(team(id, { op: 'ask', kind }));
  await ask('blocks');
  let r = await ok(me.owner({ op: 'seen' }));
  await delay(400);
  assert.equal(mails.length, before);
  // Only looking counts: a tab left open that asks for news isn't someone who read them.
  await me.owner({ op: 'decline', request: r.request.id });
  r = await ask('logo');
  await ok(me.owner());
  await got(before + 1);
  await me.owner({ op: 'decline', request: r.request.id });
  await reply(id);
  await got(before + 1);
  assert.equal((await ok(me.owner({ op: 'seen' }))).mail, 'sent');
});

test('the link opens the reply once, in one browser, and shows no more than that', async () => {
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
  assert.equal((await other.open(token)).status, 410, 'used up');
  assert.deepEqual(await ok(phone.open(token)), seen, 'a lost answer can be asked for again');
  assert.deepEqual(await ok(phone.shared()), seen);
  // It only reads: this key is no key to the report.
  assert.equal((await phone.owner()).status, 410);
  assert.equal((await phone.owner({ op: 'delete' })).status, 410);
  for (const wrong of [token.slice(0, -1) + (token.endsWith('0') ? '1' : '0'), id, '', null, 7])
    assert.equal((await other.open(wrong)).status, 410);
  await me.owner({ op: 'delete' });
  assert.equal((await phone.shared()).status, 410);
});

test('a new link goes to the saved address only, ends the old one, and there are five mails at most', async () => {
  const { browser, reply, again, got, mails } = await setup({ patch: [["address: 5, day: 50", "address: 50, day: 50"]] });
  const me = browser(),
    phone = browser();
  const { id } = await me.create({ contact: 'ash@example.com' });
  assert.equal((await again(id)).status, 202);
  await delay(300);
  assert.equal(mails.length, 0, 'no link before there was a mail');
  await reply(id);
  const first = tokenOf(await got(1));
  await ok(phone.open(first));
  await again(id);
  const second = await got(2);
  assert.deepEqual(second.to, ['ash@example.com']);
  assert.notEqual(tokenOf(second), first);
  assert.equal((await phone.shared()).status, 410);
  assert.equal((await phone.open(first)).status, 410);
  await ok(phone.open(tokenOf(second)));
  for (let n = 3; n <= 7; n++) {
    await again(id);
    await got(Math.min(n, 5));
  }
  // An unknown report gives the same answer as a real one.
  assert.equal((await again('0'.repeat(32))).status, 202);
  assert.equal((await again('nonsense')).status, 400);
});

test('a link ends after its time', async () => {
  const { browser, reply, got } = await setup({ patch: [['3 * 24 * 60 * minute', '600']] });
  const { id } = await browser().create({ contact: 'jo@example.com' });
  await reply(id);
  const token = tokenOf(await got(1));
  await delay(500);
  assert.equal((await browser().open(token)).status, 410);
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
  const click = await fetch(at, { method: 'POST', body: new URLSearchParams({ 'List-Unsubscribe': 'One-Click' }) });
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
  assert.equal(later.mail, 'stopped');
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
    () => Response.json({ name: 'application_error' }, { status: 500 }),
    () => Response.json({ name: 'rate_limit_exceeded' }, { status: 429 }),
    () => new Response('not json', { status: 200 }),
  ];
  const { browser, reply, got, mails } = await setup({ answer: (_, n) => said[n - 1]?.() });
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

test('without the secrets reports work as before, and the receipt says there is no email', async () => {
  for (const missing of ['RESEND_API_KEY', 'MAIL_KEY']) {
    const { browser, team, reply, mails } = await setup({ bindings: { [missing]: '' } });
    const { id, mail } = await browser().create({ contact: 'sam@example.com' });
    assert.equal(mail, 'off');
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
  for (const [domain, state] of [['nowhere.example', 'bounced'], ['null.example', 'bounced'], ['odd.example', 'on'], ['fine.example', 'on']])
    assert.equal((await browser().create({ contact: 'someone@' + domain })).mail, state, domain);
  // Only the domain is looked up.
  assert.equal(asked.some((name) => name.includes('someone')), false);
});

test('only Resend’s own signed events count, once and in time', async () => {
  const { browser, reply, got, mails, origin } = main,
    me = browser();
  const { id } = await me.create({ contact: 'pat@example.com' });
  await reply(id);
  const mail = await got(mails.length + 1);
  const event = async (type, { key = secret, at = Math.floor(Date.now() / 1000), change = '' } = {}) => {
    const body = JSON.stringify({ type, data: { email_id: mail.id, to: ['pat@example.com'] } });
    const sign = createHmac('sha256', Buffer.from(key, 'base64')).update(`msg_1.${at}.${body}`).digest('base64');
    const headers = { 'svix-id': 'msg_1', 'svix-timestamp': String(at), 'svix-signature': 'v1,AAAA v1,' + sign };
    return (await fetch(origin + '/mail/events', { method: 'POST', headers, body: body + change })).status;
  };
  assert.equal(await event('email.bounced', { key: randomBytes(24).toString('base64') }), 401);
  assert.equal(await event('email.bounced', { at: Math.floor(Date.now() / 1000) - 301 }), 401);
  assert.equal(await event('email.bounced', { change: ' ' }), 401);
  assert.equal((await fetch(origin + '/mail/events', { method: 'POST', body: '{}' })).status, 401);
  assert.equal(await event('email.delivered'), 200);
  assert.equal((await ok(me.owner())).mail, 'sent');
  assert.equal(await event('email.bounced'), 200);
  assert.equal((await ok(me.owner())).mail, 'bounced');
  assert.equal(await event('email.complained'), 200);
  assert.equal((await ok(me.owner())).mail, 'stopped');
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

test('a mail stays readable without its glow, pictures and styles, in every language', () => {
  for (const kind of ['report', 'session'])
    for (const language of languages) {
      const { subject, html, text, pictures } = look(kind, language, links);
      const bare = html.replace(/<style>.*?<\/style>/, '').replace(/background-image:.*?(?=;border|")/g, '');
      assert.doesNotMatch(bare, /gradient/);
      // The card is dark by itself, both ways a mail app may read it, and so is what is on it.
      assert.ok(bare.includes(`<td bgcolor="${colors.card}" style="background-color:${colors.card};`));
      assert.ok(bare.includes(`border:1px solid ${colors.edge}`));
      for (const name of ['title', 'text', 'small']) {
        assert.ok(contrast(colors[name], colors.card) >= 4.5, name);
        assert.ok(bare.includes('color:' + colors[name]), name);
      }
      assert.ok(contrast(colors.foot, colors.page) >= 4.5);
      assert.ok(contrast(colors.ink, /bgcolor="(#[0-9a-f]{6})" style="[^"]*"><a /.exec(bare)[1]) >= 4.5);
      assert.match(html, /<meta name="color-scheme" content="light dark">/);
      assert.match(html, new RegExp('<html lang="' + language + '">'));
      assert.doesNotMatch(html, /<script|undefined|src="(?!cid:mark")|@import|url\(/);
      assert.doesNotMatch(text, /undefined|&#/);
      assert.ok(subject.length <= 60 && !/[\r\n]/.test(subject), subject);
      assert.deepEqual(pictures.map((p) => p.content_id), ['mark']);
      assert.ok(html.length < 12_000);
    }
});
