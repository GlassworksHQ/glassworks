// Emails about a reply to a private report: who gets one, its links, and the call to Resend that sends it.
// Nothing here logs an address, a link or a mail. Its words are fixed (mail-look.mjs, mail-words.mjs), but for our own reply
// or question: never anything else from a report. Without all three secrets there is no email, and everything else works as before.
import { languages } from './mail-words.mjs';
import { look } from './mail-look.mjs';

const sender = { name: 'Glassworks', address: 'hi@help.glassworks.dev' };
const minute = 60_000;
/** Sent this long after our message, so someone who is looking at their receipt gets none. */
export const wait = 5 * minute;
/** How long the link in a mail opens the report, as often as needed and in any browser. */
export const linkLife = 7 * 24 * 60 * minute;
/** `report`: mails about one report until its owner answers by email, which shows that the address is theirs. */
export const limits = { report: 5, address: 5, day: 50 };
/**
 * A confirmation that a report came is the least important mail, and anybody can type in any address. So there are at most
 * `address` a day for one, and none once `day` mails of any kind went out: replies always have the rest. It isn't kept for
 * tomorrow, and not tried for longer than `tryFor`. One report confirms to `report` addresses at most, however often it changes.
 */
export const confirmLimits = { report: 2, address: 2, day: 25, tryFor: 60 * minute };
/** Answers by email: in a report, and in all of them on a UTC day. */
export const answerLimits = { report: 20, day: 200 };
/** Resend forgets an idempotency key after a day, so no mail is tried for longer. */
export const tryFor = 23 * 60 * minute;
/** A new link can be asked for with a report's id alone, so it comes at most this often. */
export const linkPause = 60 * minute;
const pauses = [1, 5, 30, 120, 360].map((n) => n * minute);

/** Without the webhook we'd never hear of a bounce or a complaint, so then nothing is sent either. */
export const mailReady = (env) => !!env.RESEND_API_KEY && !!env.MAIL_KEY && !!env.RESEND_WEBHOOK_SECRET;
/** The domain in the addresses for answers. Resend receives its mail. */
export const replyDomain = (env) => (env.MAIL_REPLY_DOMAIN ?? '').toLowerCase();
/** Without that domain and the key to read its mail (mail-in.mjs), nobody can answer by email and no mail says so. */
export function replyReady(env) {
  const labels = replyDomain(env).split('.');
  return mailReady(env) && !!env.RESEND_READ_KEY && labels.length > 1 && labels.every((label) => /^[a-z0-9-]+$/.test(label));
}
export const mailLanguage = (value) => typeof value === 'string' && languages.includes(value);

const hex = (bytes) => Array.from(new Uint8Array(bytes), (n) => n.toString(16).padStart(2, '0')).join('');
async function keyed(env, text) {
  const key = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(env.MAIL_KEY),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign'],
  );
  return hex(await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(text)));
}
/** For addresses: only A to Z. `toLowerCase` also turns look-alikes of other scripts into our letters. */
export const lowerAscii = (text) => text.replace(/[A-Z]/g, (c) => c.toLowerCase());
/** An address in the counts of a day and on the "never again" list. Only our key could tell whose it is. */
export const who = (env, address) => keyed(env, 'who:' + lowerAscii(address));
// Both links of a mail and its address for an answer are worked out from the key and the mail's own random id, so a
// retry has the same ones, and no
// other mail ever does. Only their hashes are stored. The report's id in front lets Kiln find a receipt it has.
export async function mailTokens(env, id, report) {
  const parts = ['open:' + id, 'stop:' + id, 'answer:' + id, 'thread:' + report];
  const [open, stop, answer, thread] = await Promise.all(parts.map((part) => keyed(env, part)));
  return { open: report + open.slice(0, 48), stop: report + stop.slice(0, 48), answer: answer.slice(0, 40), thread: thread.slice(0, 40) };
}
export const answerHash = async (token) => hex(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(token)));
export async function tokenHash(token) {
  if (typeof token !== 'string' || !/^[a-f0-9]{80}$/.test(token)) return;
  return answerHash(token);
}
function same(a, b) {
  const left = new TextEncoder().encode(a),
    right = new TextEncoder().encode(b);
  return left.length === right.length && crypto.subtle.timingSafeEqual(left, right);
}

/** A domain's records of one type. Only the domain is asked for, never an address, and nothing of it is logged or stored. */
async function records(type, name, ask) {
  const url = 'https://cloudflare-dns.com/dns-query?type=' + type + '&name=' + encodeURIComponent(name);
  const r = await ask(url, { headers: { accept: 'application/dns-json' }, signal: AbortSignal.timeout(2000) });
  if (!r.ok) throw Error('DNS ' + r.status);
  const { Status: status, Answer: answers = [] } = await r.json();
  const number = { MX: 15, TXT: 16 }[type];
  return { status, data: answers.filter((a) => a.type === number).map((a) => String(a.data).trim()) };
}

/** Whether a domain says it takes no mail, or doesn't exist. Any doubt is a no: only a bounce can tell then. */
export async function noMail(address, ask = fetch) {
  try {
    const { status, data: mx } = await records('MX', address.split('@')[1], ask);
    return status === 3 || (mx.length > 0 && mx.every((data) => /^\d+ \.$/.test(data)));
  } catch {
    return false;
  }
}

/**
 * Whether an answer from this address can prove its sender (isGenuine in mail-answer.mjs). That takes a DMARC record of its
 * domain or, when there is none, of the organization's domain above it (RFC 7489, 6.6.3). Any doubt is a no: nobody should
 * be invited to write something that is dropped.
 *
 * Which domain is the organization's takes the Public Suffix List, and this has none. So it is the last two labels, such as
 * example.com for mail.example.com. Never below a country (.uk), and never when the first of the two has three letters or
 * fewer (uk.com): those may be endings that many share, and some of them have a DMARC record that counts for nobody else.
 */
export async function canProve(address, ask = fetch) {
  const labels = lowerAscii(address.split('@')[1]).split('.');
  const [name, ending] = labels.slice(-2);
  const policies = async (domain) => {
    const { status, data } = await records('TXT', '_dmarc.' + domain, ask);
    if (status !== 0 && status !== 3) throw Error('DNS status ' + status);
    // A long record comes in pieces, each in quotes.
    return data.map((text) => text.replace(/^"|"$/g, '').replace(/"\s+"/g, '')).filter((text) => /^v=DMARC1\s*(?:;|$)/.test(text));
  };
  try {
    let found = await policies(labels.join('.'));
    if (!found.length && labels.length > 2 && name.length > 3 && ending.length > 2) found = await policies(name + '.' + ending);
    // With two records none counts.
    return found.length === 1 && /;\s*p\s*=\s*(?:none|quarantine|reject)\s*(?:;|$)/i.test(found[0]);
  } catch {
    return false;
  }
}

export const nextTry = (now, tries) => now + pauses[Math.min(tries, pauses.length) - 1];
// Resend counts by UTC days, so our own limits do too, and a mail that has to wait goes out after the next one began.
const days = (now, n) => new Date(now).setUTCHours(24 * n, 0, 0, 0);
export const today = (now) => days(now, 0);
export const tomorrow = (now) => days(now, 1) + 5 * minute;

/**
 * Sends one mail: { sent: true }, or { again: 'soon' | 'tomorrow' }, or {} when trying again can't help. With `none`,
 * Resend turned this request away because of its limits. Otherwise a mail that is tried again may have gone out already.
 */
export async function sendMail(env, { address, language, key, said, ...links }) {
  const { subject, html, text, pictures } = look('report', language, links, said);
  try {
    const r = await fetch('https://api.resend.com/emails', {
      method: 'POST',
      headers: {
        Authorization: 'Bearer ' + env.RESEND_API_KEY,
        'Content-Type': 'application/json',
        'Idempotency-Key': key,
      },
      body: JSON.stringify({
        from: `${sender.name} <${sender.address}>`,
        to: [address],
        ...(said.answer && { reply_to: [said.answer] }),
        subject: said.subject ?? subject,
        html,
        text,
        headers: {
          'List-Unsubscribe': '<' + links.stop + '>',
          'List-Unsubscribe-Post': 'List-Unsubscribe=One-Click',
          'Auto-Submitted': 'auto-generated',
          // One conversation in the mail app: a first message that never existed, then what the owner sent.
          ...(said.thread && { 'In-Reply-To': said.thread.at(-1), References: said.thread.join(' ') }),
        },
        attachments: pictures,
        // Our own id of this mail. Resend's events bring it back.
        tags: [{ name: 'mail', value: key }],
      }),
      signal: AbortSignal.timeout(15_000),
    });
    const answer = await r.json().catch(() => ({}));
    if (r.ok && typeof answer.id === 'string') return { sent: true };
    console.warn('Mail not sent', r.status);
    if (/^(daily|monthly)_quota_exceeded$/.test(answer.name)) return { again: 'tomorrow', none: true };
    if (r.status === 429) return { again: 'soon', none: true };
    return r.ok || r.status >= 500 || answer.name === 'concurrent_idempotent_requests'
      ? { again: 'soon' }
      : {};
  } catch (error) {
    console.warn('Mail not sent', error?.name);
    return { again: 'soon' };
  }
}

/** A webhook's event, { type, data }, when its signature over the raw body is ours and at most five minutes old, else undefined. */
export async function signedEvent(env, headers, body, now = Date.now()) {
  const [id, at, signatures] = ['svix-id', 'svix-timestamp', 'svix-signature'].map((n) => headers.get(n) ?? '');
  const secret = /^whsec_([A-Za-z0-9+/=]+)$/.exec(env.RESEND_WEBHOOK_SECRET ?? '')?.[1];
  if (!secret || !/^[\w-]{1,80}$/.test(id) || !/^\d{10}$/.test(at) || Math.abs(now - Number(at) * 1000) > 5 * minute) return;
  const raw = Uint8Array.from(atob(secret), (c) => c.charCodeAt(0));
  const key = await crypto.subtle.importKey('raw', raw, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const mac = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(id + '.' + at + '.' + body));
  const want = 'v1,' + btoa(String.fromCharCode(...new Uint8Array(mac)));
  if (!signatures.split(' ').some((given) => same(given, want))) return;
  try {
    const { type, data } = JSON.parse(body);
    return { type, data };
  } catch {
    /* not an event */
  }
}
