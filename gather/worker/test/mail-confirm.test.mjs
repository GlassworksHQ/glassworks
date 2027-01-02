// The email that confirms a report came, with the real Worker and storage and a pretend Resend. Nothing here reaches the network.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { createHmac, randomBytes, randomUUID } from 'node:crypto';
import { start } from './raw.mjs';
import { look } from '../src/mail-look.mjs';
import { languages, mailWords } from '../src/mail-words.mjs';

const kiln = 'http://127.0.0.1:5174';
const minute = 60_000,
  day = 24 * 60 * minute;
const secret = randomBytes(24).toString('base64');
const workers = [];
after(() => Promise.all(workers.map((mf) => mf.dispose())));
const typed = { note: 'Words of a stranger', where: 'Somewhere typed', device: { model: 'Typed model' } };
const facts = { frame: 'generic-android', check: 'problem', copy: 'none', ...typed };
const importObject = "import { DurableObject } from 'cloudflare:workers';";

async function setup({ patch = [], answer, hear } = {}) {
  const mails = [];
  // Noon, so a day is never over in the middle of a test.
  let ahead = new Date().setUTCHours(36, 0, 0, 0) - Date.now();
  const s = await start(
    {
      'mail.mjs': patch,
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
    },
    {
      bindings: { LOCAL_DEMO: '1', RESEND_API_KEY: 'test-only', MAIL_KEY: randomBytes(32).toString('hex'), RESEND_WEBHOOK_SECRET: 'whsec_' + secret },
      ...(hear && { handleRuntimeStdio: hear }),
      outboundService: async (req) => {
        const { hostname } = new URL(req.url);
        if (hostname === 'cloudflare-dns.com') return Response.json({ Status: 0, Answer: [{ type: 15, data: '10 mx.example.' }] });
        assert.equal(req.url, 'https://api.resend.com/emails');
        mails.push({ ...(await req.json()), key: req.headers.get('Idempotency-Key') });
        return answer?.(mails.length) ?? Response.json({ id: randomUUID() });
      },
    },
  );
  workers.push(s.mf);
  const testing = async (call, ...args) => {
    const r = await s.mf.dispatchFetch(s.origin + '/test', { method: 'POST', body: JSON.stringify({ ahead, call, args }) });
    return r.json();
  };
  await testing('ring');
  const send = (path, headers, body) =>
    s.mf.dispatchFetch(s.origin + path, { method: body ? 'POST' : 'GET', headers: { ...headers, ...(body && { 'Content-Type': 'application/json' }) }, body: body && JSON.stringify(body) });
  const report = async (contact, more = {}) => {
    const headers = { origin: kiln, Authorization: 'Bearer ' + randomBytes(32).toString('hex') };
    const owner = (body) => send('/kiln-reports/mine', headers, body);
    const first = await ok(owner({ op: 'create', facts: { ...facts, contact }, keep: 'month', mail: 'en', confirm: true, ...more }));
    const see = async () => (({ mail, confirmed }) => [mail, confirmed])(await ok(owner()));
    return { ...first, owner, see };
  };
  return {
    ...s,
    mails,
    report,
    send,
    testing,
    reply: (id) => send('/kiln-reports/' + id, { origin: s.origin, 'X-Gather': 'inbox' }, { op: 'reply', text: 'Try another cable.' }).then(ok),
    /** What is due now goes out, and after that whatever the time brings. */
    async later(ms = 0) {
      ahead += ms;
      await testing('ring');
    },
    async bounce(mail) {
      const body = JSON.stringify({ type: 'email.bounced', data: { tags: { mail: mail.tags[0].value } } });
      const at = Math.floor((Date.now() + ahead) / 1000);
      const sign = createHmac('sha256', Buffer.from(secret, 'base64')).update(`x.${at}.${body}`).digest('base64');
      const r = await fetch(s.origin + '/mail/events', { method: 'POST', headers: { 'svix-id': 'x', 'svix-timestamp': String(at), 'svix-signature': 'v1,' + sign }, body });
      assert.equal(r.status, 200);
    },
  };
}
async function ok(r) {
  const response = await r;
  assert.ok(response.ok, 'Expected success, got ' + response.status);
  return response.json();
}
const to = (mails) => mails.map((mail) => mail.to[0]);
const main = await setup();

test('a report that came is confirmed at once, and the mail has no word of whoever sent it', async () => {
  const { report, mails, later } = main;
  const before = mails.length;
  const r = await report('once@example.com');
  assert.equal(r.mail, 'on');
  await later();
  assert.equal(mails.length, before + 1, 'it waits for nothing');
  const mail = mails.at(-1),
    w = mailWords('en');
  assert.deepEqual([mail.to, mail.subject], [['once@example.com'], w.got]);
  for (const part of [mail.html, mail.text]) {
    for (const words of ['Generic Android', r.reference, w.gotBody, w.idle, w.notYou, w.stop, '/reports#open=', '/mail/stop?t=']) assert.ok(part.includes(words), words);
    assert.doesNotMatch(part, /stranger|typed|once@/i);
    assert.ok(!part.includes(w.why), 'one line for somebody who sent nothing is enough');
  }
  assert.ok(mail.headers['List-Unsubscribe']);
  assert.deepEqual(await r.see(), ['on', true]);
  await later(30 * minute);
  await later(2 * day);
  assert.equal(mails.length, before + 1, 'once');
});

test('only a Kiln that says so gets one, so nobody gets a mail they weren’t told of', async () => {
  const { report, mails, later, send } = main;
  const before = mails.length;
  const r = await report('told@example.com', { confirm: undefined });
  await report('octocat on GitHub');
  await later();
  assert.equal(mails.length, before);
  assert.deepEqual(await r.see(), ['on', undefined]);
  for (const confirm of [false, 'yes', 1, null]) {
    const headers = { origin: kiln, Authorization: 'Bearer ' + randomBytes(32).toString('hex') };
    assert.equal((await send('/kiln-reports/mine', headers, { op: 'create', facts, confirm })).status, 400);
    assert.equal((await r.owner({ op: 'contact', contact: 'a@example.com', mail: 'en', confirm })).status, 400);
  }
});

test('our reply goes on in its conversation, and has all its five mails', async () => {
  const s = await setup({ patch: [['report: 5, address: 5', 'report: 1, address: 1']] });
  const r = await s.report('talk@example.com');
  await s.later();
  await s.reply(r.id);
  await s.later(5 * minute);
  const [first, second] = s.mails;
  assert.deepEqual([s.mails.length, second.subject], [2, 'Re: ' + first.subject]);
  assert.equal(first.headers['In-Reply-To'], second.headers['In-Reply-To']);
  assert.ok(second.text.includes('Try another cable.'));
  assert.deepEqual(await r.see(), ['sent', undefined]);
});

test('a reply that comes before it is told to them too, and seeing that stops only its own mail', async () => {
  let down = true;
  const s = await setup({ answer: () => down && new Response('{}', { status: 500 }) });
  const r = await s.report('both@example.com');
  await s.later();
  const { reply } = await s.reply(r.id);
  await ok(r.owner({ op: 'seen', at: reply.at }));
  down = false;
  await s.later(5 * minute);
  assert.deepEqual(s.mails.map((mail) => mail.subject), [mailWords('en').got, mailWords('en').got]);
  assert.equal(s.mails[0].key, s.mails[1].key, 'the second is the first one again');
});

test('another address gets its own, and the same one never a second', async () => {
  const s = await setup();
  const r = await s.report('a@example.com');
  await s.later();
  const change = (contact) => ok(r.owner({ op: 'contact', contact, mail: 'de', confirm: true }));
  for (const address of ['b@example.com', 'b@example.com', 'a@example.com', 'B@example.com']) {
    await change(address);
    await s.later(minute);
  }
  assert.deepEqual(to(s.mails), ['a@example.com', 'b@example.com']);
  assert.equal(s.mails[1].subject, mailWords('de').got);
  // One added later, to a report without any.
  const late = await s.report(undefined, { mail: undefined });
  await ok(late.owner({ op: 'contact', contact: 'late@example.com', mail: 'en', confirm: true }));
  await s.later();
  assert.equal(to(s.mails).at(-1), 'late@example.com');
});

test('one report confirms to two addresses at most, however often it changes, and replies go to the last', async () => {
  const s = await setup();
  const r = await s.report('1@example.com');
  await s.later();
  for (let n = 2; n < 7; n++) {
    await ok(r.owner({ op: 'contact', contact: n + '@example.com', mail: 'en', confirm: true }));
    await s.later(minute);
  }
  assert.deepEqual(to(s.mails), ['1@example.com', '2@example.com']);
  assert.deepEqual(await r.see(), ['on', undefined], 'and it says nothing of one that won’t come');
  await s.later(2 * day);
  await ok(r.owner({ op: 'contact', contact: '7@example.com', mail: 'en', confirm: true }));
  await s.reply(r.id);
  await s.later(5 * minute);
  assert.deepEqual(to(s.mails).slice(2), ['7@example.com']);
  // Others still have theirs.
  await s.report('8@example.com');
  await s.later();
  assert.equal(to(s.mails).at(-1), '8@example.com');
});

test('at most two a day for one address. The rest are dropped, not kept for tomorrow', async () => {
  const s = await setup();
  const all = [];
  for (let n = 0; n < 4; n++) {
    all.push(await s.report('flood@example.com'));
    await s.later(minute);
  }
  assert.equal(s.mails.length, 2);
  assert.deepEqual(await Promise.all(all.map((r) => r.see())), [['on', true], ['on', true], ['on', undefined], ['on', undefined]]);
  await s.later(day);
  assert.equal(s.mails.length, 2);
  // Replies don't count against it, nor it against them.
  for (const r of all) await s.reply(r.id);
  await s.later(5 * minute);
  assert.equal(s.mails.length, 6);
});

test('they stop when half of the day’s mails went out, whatever those were, and replies go on', async () => {
  const s = await setup({ patch: [['day: 50 }', 'day: 5 }'], ['address: 2, day: 25', 'address: 2, day: 3']] });
  const all = [];
  for (const n of [1, 2]) all.push(await s.report(n + '@example.com'));
  await s.later();
  await s.reply(all[0].id);
  await s.later(5 * minute);
  assert.equal(s.mails.length, 3);
  const third = await s.report('3@example.com');
  await s.later();
  assert.equal(s.mails.length, 3);
  assert.deepEqual(await third.see(), ['on', undefined]);
  await s.reply(all[1].id);
  await s.reply(third.id);
  await s.later(5 * minute);
  assert.deepEqual(to(s.mails).slice(3), ['2@example.com', '3@example.com']);
});

test('nobody who said never gets one, and its stop link ends what would follow', async () => {
  const s = await setup();
  const r = await s.report('stop@example.com');
  await s.later();
  const { pathname, search } = new URL(/<(.+)>/.exec(s.mails[0].headers['List-Unsubscribe'])[1]);
  await s.mf.dispatchFetch(s.origin + pathname + search, { method: 'POST', body: new URLSearchParams({ never: '1' }) });
  assert.deepEqual(await r.see(), ['stopped', undefined]);
  await s.reply(r.id);
  const again = await s.report('stop@example.com');
  await s.later(5 * minute);
  assert.equal(s.mails.length, 1);
  assert.equal(again.mail, 'refused');
});

test('a wrong address shows on the receipt as soon as the confirmation bounces', async () => {
  const r = await main.report('wrong@example.com');
  await main.later();
  await main.bounce(main.mails.at(-1));
  assert.deepEqual(await r.see(), ['refused', undefined]);
  const before = main.mails.length;
  await main.reply(r.id);
  await main.later(5 * minute);
  assert.equal(main.mails.length, before);
});

test('a link that may have arrived keeps working when the mail can’t be tried again', async () => {
  let say = () => undefined;
  const s = await setup({ patch: [['address: 2, day: 25', 'address: 2, day: 2']], answer: () => say() });
  const other = await s.report('other@example.com');
  await s.later();
  await s.reply(other.id);
  await s.later(4.5 * minute);
  // Resend may have sent this one, and its answer got lost. Before the next try, a reply uses up what is left for confirmations.
  say = () => new Response('{}', { status: 500 });
  const r = await s.report('down@example.com');
  await s.later();
  const token = /#open=([a-f0-9]{80})/.exec(s.mails.at(-1).text)[1];
  say = () => undefined;
  await s.later(0.5 * minute);
  await s.later(minute);
  assert.deepEqual(to(s.mails), ['other@example.com', 'down@example.com', 'other@example.com']);
  assert.equal(s.mails.filter((m) => m.to[0] === 'down@example.com').length, 1);
  await ok(s.send('/kiln-reports/link', { origin: kiln, Authorization: 'Bearer ' + randomBytes(32).toString('hex') }, { token }));
  assert.deepEqual(await r.see(), ['on', undefined]);
});

test('with Resend down it is tried for an hour, with its quota used up not at all, and never the next day', async () => {
  let log = '';
  let say = () => new Response('{}', { status: 500 });
  const s = await setup({ answer: () => say(), hear: (...streams) => streams.forEach((stream) => stream.on('data', (data) => (log += data))) });
  const r = await s.report('down@example.com');
  for (let n = 0; n < 12; n++) await s.later(10 * minute);
  const tries = s.mails.length;
  assert.ok(tries > 1 && tries <= 4, 'tried ' + tries + ' times');
  say = () => undefined;
  await s.later(day);
  assert.equal(s.mails.length, tries);
  assert.deepEqual(await r.see(), ['on', undefined]);
  say = () => Response.json({ name: 'daily_quota_exceeded' }, { status: 429 });
  await s.report('full@example.com');
  await s.later();
  say = () => undefined;
  await s.later(day);
  assert.equal(s.mails.length, tries + 1);
  assert.match(log, /Mail not sent 500/);
  assert.doesNotMatch(log, /example\.com|stranger|K-/);
});

test('its button opens the report, and a new link comes as the same mail while there is no reply', async () => {
  const s = await setup();
  const r = await s.report('link@example.com');
  await s.later();
  const phone = { origin: kiln, Authorization: 'Bearer ' + randomBytes(32).toString('hex') };
  const open = (mail) => s.send('/kiln-reports/link', phone, { token: /#open=([a-f0-9]{80})/.exec(mail.text)[1] });
  const shown = await ok(open(s.mails[0]));
  assert.deepEqual([shown.title, shown.reply, shown.asked], ['Generic Android', undefined, undefined]);
  assert.doesNotMatch(JSON.stringify(shown), /stranger|link@/);
  // Of what happened it says one fixed sentence, and nothing of what came with it.
  const placed = await s.report('place@example.com', { facts: { ...facts, contact: 'place@example.com', where: 'Generic Android · Connect, stopped' } });
  assert.match(placed.body, /^A problem, reported from Generic Android · Connect, stopped\n/);
  await s.later();
  const other = { origin: kiln, Authorization: 'Bearer ' + randomBytes(32).toString('hex') };
  assert.equal((await ok(s.send('/kiln-reports/link', other, { token: /#open=([a-f0-9]{80})/.exec(s.mails.pop().text)[1] }))).stopped, 'A problem');
  await s.later(8 * day);
  assert.equal((await open(s.mails[0])).status, 410);
  const again = () => s.send('/kiln-reports/link/again', { origin: kiln }, { id: r.id });
  for (let n = 0; n < 3; n++) assert.equal((await again()).status, 202);
  await s.later();
  assert.equal(s.mails.length, 2);
  await ok(open(s.mails[1]));
  // Somebody with only the report's id can't make more than that.
  for (let n = 0; n < 5; n++) {
    await again();
    await s.later(61 * minute);
  }
  assert.equal(s.mails.length, 3);
});

test('the mail in every language has its words, and nothing in it is markup', () => {
  const links = { open: 'https://kiln.example/o', stop: 'https://gather.example/s', privacy: 'https://www.example/p' };
  for (const language of languages) {
    const w = mailWords(language);
    const { subject, html, text } = look('report', language, links, { got: { device: 'Panel <b>', reference: 'K-7F3R9Q', idle: true } });
    assert.equal(subject, w.got);
    assert.ok(w.opens.includes(w.see), language + ': it names the button as it is');
    assert.ok(text.indexOf(w.noReply) < text.indexOf(w.opens) && text.indexOf(w.opens) < text.indexOf(w.idle), language);
    assert.ok(!text.includes(w.once), 'nothing that seems to say the opposite');
    // A reply's mail says it in the same words.
    const reply = look('report', language, links, { text: 'x' });
    assert.ok(reply.text.includes(w.opens) && reply.html.includes(w.opens) && !reply.text.includes(w.once) && !reply.text.includes(w.idle), language);
    for (const words of [w.got, w.gotBody, w.reference + ' K-7F3R9Q', w.opens, w.idle, w.notYou, w.see]) assert.ok(html.includes(words) && text.includes(words), language + ': ' + words);
    assert.ok(!html.includes('Panel <b>') && text.includes('Panel <b>\n' + w.reference));
    assert.ok(!look('report', language, links, { got: { device: 'x', reference: 'K-7F3R9Q' } }).text.includes(w.idle));
  }
});
