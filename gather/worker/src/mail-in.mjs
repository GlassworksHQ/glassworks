// Answers by email as Resend receives them. Its signed webhook only says that a mail came and for whom. What is in it, and
// what Resend's own server found out about the sender, comes from one request. The mail isn't stored on the way: a few lines
// of it may go into a report (mail-answer.mjs), and that was it.
import { lowerAscii } from './mail.mjs';
import { isFile, replyToken, takeMail } from './mail-answer.mjs';

/** Far more than anyone writes. Pictures and files aren't in it, only their names. */
const maxMail = 8 * 1024 * 1024;
/** Of a mail's recipients that look like addresses for answers. An honest answer has one. */
const maxTokens = 5;
const list = (value) => (Array.isArray(value) ? value : []).filter((item) => typeof item === 'string');

/** Resend's ids are UUIDs. Anything else could lead to another part of its API. */
const isId = (id) => typeof id === 'string' && /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(id);

/** A body as text, or nothing when it is longer than `max`. */
async function textOf(body, max) {
  const parts = [];
  let size = 0;
  for await (const part of body ?? []) {
    size += part.length;
    if (size > max) return;
    parts.push(part);
  }
  return new Blob(parts).text();
}

/**
 * Why Resend doesn't give us a mail: 'key' when it refuses the key, and 'quota' when the account was over its quota as the mail
 * came. Both can be a 403, and a deleted key is a 400 as well. Only the name of the error is looked at, and nothing of the
 * answer is kept or logged. Anything else may be over soon.
 */
async function refusal(r) {
  let name;
  if (r.status === 400 || r.status === 403)
    try {
      ({ name } = JSON.parse(await textOf(r.body, 4096)));
    } catch {
      // No name is no name we know.
    }
  if (r.status === 403 && name === 'email_above_quota') return 'quota';
  return r.status === 401 || r.status === 403 || (r.status === 400 && name === 'validation_error') ? 'key' : undefined;
}

const resendOrigins = new Set(['https://api.resend.com']);

function requestMail(env, id) {
  // `cid`: without the pictures in the HTML.
  const url = new URL('https://api.resend.com/emails/receiving/?html_format=cid');
  url.pathname += id;
  if (url.pathname !== '/emails/receiving/' + id) throw Error('Invalid Resend path');
  if (resendOrigins.has(url.origin)) {
    return fetch(url, {
      headers: { Authorization: 'Bearer ' + env.RESEND_READ_KEY },
      redirect: 'manual',
      signal: AbortSignal.timeout(10_000),
    });
  }
  throw Error('Invalid Resend origin');
}

/**
 * One received mail, or nothing when it will never be readable. `id` has passed `isId`. Throws when it may be there later. This request is the only
 * use of RESEND_READ_KEY: Resend has no smaller right for it than full access to the account.
 */
async function received(env, id) {
  const r = await requestMail(env, id);
  if (!r.ok) {
    const why = await refusal(r);
    if (!r.bodyUsed) await r.body?.cancel();
    throw Object.assign(Error('Resend answers ' + r.status), { why });
  }
  const text = await textOf(r.body, maxMail);
  return text === undefined ? undefined : JSON.parse(text);
}

/**
 * The sender's address, if there is exactly one. `from` is the plain address as Resend read it. The field itself may have a
 * name too, but no other address: then nobody could say whom Resend's results are about.
 */
export function senderOf(from, fields) {
  if (typeof from !== 'string' || !/^[\w.!#$%&'*+/=?^`{|}~-]+@[a-z0-9.-]+$/i.test(from) || fields.length !== 1 || fields[0].length > 1000) return;
  const all = fields[0].match(/[^\s<>()[\]"',;:]+@[^\s<>()[\]"',;:]+/g) ?? [];
  return all.length && all.every((address) => lowerAscii(address) === lowerAscii(from)) ? from : undefined;
}

/** The same when the same mail comes again, also under another id of Resend's: its Message-ID, or else all that is in it. */
async function keyOf(mail, date) {
  const all = ['from', 'subject', 'text', 'html'].map((field) => mail[field]);
  const bytes = new TextEncoder().encode(mail.message_id || JSON.stringify([date, ...all]));
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), (n) => n.toString(16).padStart(2, '0')).join('');
}

/** A mail as mail-answer.mjs wants it. */
async function readable(mail) {
  const headers = Object.entries(mail.headers ?? {}).flatMap(([name, value]) => list([value].flat()).map((one) => [name.toLowerCase(), one]));
  const all = (name) => headers.filter(([key]) => key === name).map(([, value]) => value);
  return {
    from: senderOf(mail.from, all('from')),
    auth: mail.authentication,
    headers,
    messageId: mail.message_id,
    key: await keyOf(mail, all('date')),
    text: mail.text,
    html: mail.html,
    files: (Array.isArray(mail.attachments) ? mail.attachments : []).filter((a) => isFile({ name: a?.filename, type: a?.content_type, id: String(a?.content_id ?? '').replace(/[<>]/g, '') })).length,
  };
}

/**
 * Resend's `email.received`, with its signature checked. Resolves to 'again' when Resend has to send it once more: when it
 * or the inbox can't be reached, the day or Resend's quota is full, or the key was refused just now. Everything else is over, and nobody hears about it.
 */
export async function mailIn(event, env, box) {
  // The account may have other domains, and other addresses of this one. Their mail is none of our business: nothing of it
  // is asked for, counted or logged.
  const addresses = ['to', 'cc', 'bcc', 'received_for'].flatMap((field) => list(event?.[field]));
  const bare = (address) => address.split('<').at(-1).split('>')[0];
  const tokens = [...new Set(addresses.map((address) => replyToken(env, bare(address))).filter(Boolean))];
  if (!tokens.length || typeof event.from !== 'string' || !isId(event.email_id)) return;
  try {
    let stranger = false;
    for (const token of tokens.slice(0, maxTokens)) {
      const wrote = await box.expectsAnswer(token, event.from);
      stranger ||= wrote === false;
      if (!wrote) continue;
      const mail = await received(env, event.email_id);
      await box.keyWorks(event.email_id);
      return mail && (await takeMail(env, box, token, { ...(await readable(mail)), wrote })) === 'later' ? 'again' : undefined;
    }
    if (stranger) await box.dropped('sender');
  } catch (error) {
    // Never the message of an error we didn't write: it could hold a piece of the mail.
    console.warn('Answer not read yet', /^Resend answers \d+$/.test(error?.message) ? error.message : error?.name);
    if (error?.why === 'quota') await box.aboveQuota(event.email_id).catch(() => {});
    return error?.why === 'key' ? box.keyRefused().catch(() => 'again') : 'again';
  }
}
