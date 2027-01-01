/* global HTMLRewriter */
// What a report's owner answers to one of our mails: who may, and the few lines of plain text that are kept. It knows no
// mail service: mail-in.mjs reads what comes in. Whoever isn't that owner for sure is dropped without an answer. Nothing
// here logs an address, a name or a word of a mail.
import { redact } from '../../../tools/remote-bench/policy.mjs';
import { cleanReportText, longestText } from '../public/kiln-report.mjs';
import { lowerAscii, replyDomain, replyReady } from './mail.mjs';

/** More than anyone types. The rest is a long history below it. */
const maxRead = 200_000;
/** A longer line is a paragraph, never something a mail app wrote. What looks for those skips it. */
const maxLine = 1000;

/** The secret part of one of our own addresses for answers, or nothing. */
export function replyToken(env, address) {
  const [name, domain, more] = lowerAscii(String(address ?? '').trim()).split('@');
  if (more === undefined && replyReady(env) && domain === replyDomain(env)) return /^reply\+([a-f0-9]{40})$/.exec(name)?.[1];
}

const domainOf = (address) => lowerAscii(address.slice(address.lastIndexOf('@') + 1));
/**
 * Whether the sender is who From says, by what the server that took the mail found about this very domain. DMARC ties the
 * two together. For a domain without DMARC, a good DKIM signature of that domain, or of the one above it, does. SPF alone
 * is about another address, the envelope's, so it never counts.
 */
export function isGenuine(from, { dmarc, from: about, dkim = [] }) {
  const own = domainOf(from);
  if (about !== own) return false;
  return dmarc === 'pass' || (dmarc === 'none' && dkim.some((d) => d.includes('.') && (own === d || own.endsWith('.' + d))));
}

/** An automatic answer, a mailing list or a bounce: nobody wrote it. `headers`: names in lower case, and their values. */
export function isAutomatic(headers, envelopeFrom) {
  const all = (name) => headers.filter(([key]) => key === name).map(([, value]) => value.trim().toLowerCase());
  return (
    !envelopeFrom ||
    /^(?:mailer-daemon|postmaster)@/i.test(envelopeFrom) ||
    all('auto-submitted').some((value) => !/^no\b/.test(value)) ||
    all('precedence').some((value) => /^(?:bulk|junk|list|auto[_-]reply)\b/.test(value)) ||
    all('content-type').some((value) => value.startsWith('multipart/report')) ||
    ['list-id', 'list-post', 'list-unsubscribe', 'x-auto-response-suppress', 'x-autoreply', 'x-autorespond', 'x-auto-reply', 'x-failed-recipients'].some((name) => all(name).length)
  );
}

const named = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ' };
const decoded = (text) =>
  text.replace(/&(?:#(\d{1,7})|#x([\da-f]{1,6})|([a-z]{2,4}));/gi, (all, ten, hex, name) => {
    if (name) return named[name.toLowerCase()] ?? all;
    const code = ten ? Number(ten) : parseInt(hex, 16);
    return code > 0 && code <= 0x10ffff && (code < 0xd800 || code > 0xdfff) ? String.fromCodePoint(code) : '';
  });

/** The text of a mail. For one that only has HTML that is its lines, with "> " before what it quotes. */
async function textOf({ text, html }) {
  if (text?.trim()) return text;
  if (!html) return '';
  let out = '',
    hidden = 0;
  const put = (text) => {
    if (!hidden) out += text;
  };
  const around = (before, after) => ({
    element(e) {
      put(before);
      if (after) e.onEndTag(() => put(after));
    },
  });
  await new HTMLRewriter()
    .on('script, style, title, template', {
      element(e) {
        hidden++;
        e.onEndTag(() => void hidden--);
      },
    })
    .on('br', around('\n', ''))
    .on('hr', around('\n' + '_'.repeat(32) + '\n', ''))
    .on('blockquote', around('\n\u0001\n', '\n\u0002\n'))
    .on('div, li, tr, table, h1, h2, h3, h4, h5, h6, pre', around('\n', '\n'))
    .on('p, ul, ol', around('\n\n', '\n\n'))
    .onDocument({
      text(t) {
        // Our own marks can't come from the mail.
        put(t.text.replaceAll('\u0001', '').replaceAll('\u0002', '').replace(/\s+/g, ' '));
      },
    })
    .transform(new Response(html.slice(0, 20 * maxRead)))
    .text();
  let depth = 0;
  const lines = [];
  for (const line of out.split('\n')) {
    if (line === '\u0001') depth++;
    else if (line === '\u0002') depth = Math.max(0, depth - 1);
    else lines.push('>'.repeat(Math.min(depth, 3)) + (depth ? ' ' : '') + decoded(line).replace(/ +/g, ' ').trim());
  }
  return lines.join('\n');
}

const blank = (line) => !line.trim();
const isQuote = (line) => /^\s{0,3}>/.test(line);
const withoutEnd = (lines) => {
  let end = lines.length;
  while (end && blank(lines[end - 1])) end--;
  return lines.slice(0, end);
};
// What a phone or a mail app puts below everything, in the languages of our mails. It names a phone or an app.
const appLine =
  /^(?:sent (?:from|with|via)|get outlook|gesendet (?:mit|von)|von mein|envoyé|enviado|inviato|verzonden|wysłan|skickat|outlook für)/iu;
const appName = /\b(?:iphone|ipad|android|galaxy|samsung|outlook|yahoo|proton|gmail|spark|mail for|mail app)\b/i;
/** Without the signature below a line with two dashes, and without "Sent from my phone". */
function withoutSignature(all) {
  let lines = withoutEnd(all);
  const last = lines.at(-1)?.trim() ?? '';
  if (lines.length > 1 && last.length <= 80 && appLine.test(last) && appName.test(last)) lines = withoutEnd(lines.slice(0, -1));
  const dashes = lines.findLastIndex((line) => line.trimEnd() === '--');
  return dashes > 0 && lines.length - dashes <= 15 ? withoutEnd(lines.slice(0, dashes)) : lines;
}

/** The next line with something in it. */
function nextLine(lines, i) {
  while (++i < lines.length) if (!blank(lines[i])) return lines[i];
}

/** Where "On … Glassworks <…> wrote:" above our quoted mail begins, when the line at `end` is its last, else -1. */
function attribution(lines, end) {
  if (!/[:：]$/.test(lines[end] ?? '') || lines[end].length > 400) return -1;
  const quoted = nextLine(lines, end);
  let text = '';
  for (let i = end; i >= Math.max(0, end - 3) && lines[i].length <= maxLine && !blank(lines[i]) && !isQuote(lines[i]); i--) {
    text = lines[i] + ' ' + text;
    const mine = text.toLowerCase().includes('@help.glassworks.dev');
    // Our sender's name and a date. Without our address, only right above a quote: people write the name too.
    if ((mine || (quoted && isQuote(quoted))) && /glassworks/i.test(text) && text.split(/\s+/).some((word) => /\d/.test(word) && !word.includes('@'))) return i;
  }
  return -1;
}

/** Where a copy of our mail begins that has no ">" before its lines, as Outlook writes it, else -1. */
function copied(lines) {
  // Outlook's names of fields, maybe in bold.
  const label = (i) => ((lines[i]?.length ?? Infinity) <= maxLine ? lines[i].replace(/^[\s*]+/, '') : '');
  for (let i = 0; i < lines.length; i++) {
    const head = /^(?:from|von|de|da|van|od|från)[*\s]*:/i.test(label(i)) && /glassworks/i.test(lines[i]);
    if (head && [1, 2, 3, 4].filter((n) => /^[\p{L} -]{2,20}[*\s]*:/u.test(label(i + n))).length >= 2) {
      let start = i;
      while (start && (blank(lines[start - 1]) || (lines[start - 1].length <= maxLine && /^\s*(?:[_=-]{5,}|-{2,}[^-]{3,40}-{2,})\s*$/.test(lines[start - 1])))) start--;
      return start;
    }
    const start = attribution(lines, i);
    const next = start >= 0 && nextLine(lines, i);
    if (next && !isQuote(next)) return start;
  }
  return -1;
}

/**
 * Only what is new in an answer. Goes what is certain: a copy of our mail at the end or the start, with the line that
 * introduces it, and a signature. Somebody who answers between our lines keeps the last few of each quoted part.
 */
export function newText(text) {
  let lines = text.slice(0, maxRead).replace(/\r\n?/g, '\n').replace(/\u00a0/g, ' ').split('\n').map((line) => line.trimEnd());
  const cut = copied(lines);
  if (cut >= 0) lines = lines.slice(0, cut);
  lines = withoutSignature(lines);
  // Parts that are quoted and parts that aren't, each without the blank lines around it.
  const parts = [];
  for (const [i, line] of lines.entries()) {
    const quote = isQuote(line);
    if (blank(line) && parts.at(-1)?.quote !== false) continue;
    if (parts.at(-1)?.quote !== quote) {
      if (quote && parts.length) {
        const own = parts.at(-1).lines;
        const kept = withoutEnd(own);
        const start = attribution([...kept, line], kept.length - 1);
        parts.at(-1).lines = start >= 0 ? withoutEnd(kept.slice(0, start)) : kept;
        if (!parts.at(-1).lines.length) parts.pop();
      }
      parts.push({ quote, lines: [] });
    }
    parts.at(-1).lines.push(line);
    if (i === lines.length - 1) parts.at(-1).lines = withoutEnd(parts.at(-1).lines);
  }
  while (parts.at(-1)?.quote) parts.pop();
  if (parts[0]?.quote && parts.length === 2) parts.shift();
  const out = parts.map(({ quote, lines: own }) => {
    if (!quote) return own.join('\n');
    const words = own.filter((line) => line.replace(/[>\s]/g, ''));
    return (words.length > 3 ? '> …\n' : '') + words.slice(-3).join('\n');
  });
  return withoutSignature(out.join('\n\n').split('\n')).join('\n').replace(/\n{3,}/g, '\n\n').trim();
}

/** Control and direction characters that ordinary writing needs, such as what joins letters in Persian and parts of an emoji. */
const ordinary = new Set(['\t', '\n', '\u061c', '\u200c', '\u200d', '\u200e', '\u200f']);
/** The text as a report may hold it: no control or direction characters, private details and our links taken out. */
export function keptText(text) {
  let clean = redact(text.replace(/[\p{Cc}\p{Cf}]/gu, (c) => (ordinary.has(c) ? c : '')));
  // Marks and tabs that hid something from that go too. What a tab cut in two can't be told from the rest of its line.
  if (!cleanReportText(clean, Infinity, true, redact)) {
    const hides = (part) => part.includes('\t') && redact(part.replaceAll('\t', '')) !== part.replaceAll('\t', '');
    const lines = clean.replace(/[\u061c\u200c-\u200f]/g, '').split('\n').map((line) => (hides(line) ? '[redacted]' : line)).join('\n');
    clean = hides(lines) ? '[redacted]' : redact(lines.replaceAll('\t', ' '));
  }
  if (clean.length <= longestText) return { text: clean };
  const end = clean.slice(0, longestText - 1);
  const space = Math.max(end.lastIndexOf(' '), end.lastIndexOf('\n'));
  return { text: (space > longestText / 2 ? end.slice(0, space) : end.replace(/[\ud800-\udbff]$/, '')).trimEnd() + '…', cut: true };
}

/** Files somebody added. Not our own mark in the quoted mail, nor the keys and signatures a mail app adds by itself. */
export const isFile = ({ name, type, id }) =>
  !(name === 'glassworks.png' || id === 'mark' || /^application\/(?:pgp-(?:keys|signature)|(?:x-)?pkcs7-signature)$/i.test(type ?? ''));

/**
 * Puts a mail that came in into its report, or drops it. `mail`, as whoever received it read it:
 * `to` and `envelopeFrom` (the envelope's), `from` (the one address in From), `auth` ({ dmarc, from: the domain that is
 * about, dkim: the domains whose signature is good }), `headers`, `messageId`, `key`, the same when the same mail comes
 * again, and `read`, for its `text`, `html` and `files` (how many were added). Throws when it has to come again later.
 */
export async function takeMail(env, box, mail) {
  const { to, from, envelopeFrom, auth, headers, messageId, key, read } = mail;
  const token = replyToken(env, to);
  // Our own mails never come back in as an answer.
  const ours = [replyDomain(env), 'help.glassworks.dev'];
  if (!token || !from || ours.includes(domainOf(from)) || !isGenuine(from, auth) || isAutomatic(headers, envelopeFrom)) return;
  // Nothing a stranger wrote is worth the work of reading it.
  if (!(await box.expectsAnswer(token, from))) return;
  let answer;
  try {
    const { files, ...parts } = await read();
    answer = { ...keptText(newText(await textOf(parts))), files };
  } catch (error) {
    // It won't be any better next time.
    return console.warn('Mail not read', error?.name);
  }
  if (!answer.text && !answer.files) return;
  // Our next mail repeats it, so it must not hold anything but plain signs.
  if (/^<[!-;=?-~]{3,250}>$/.test(messageId ?? '')) answer.messageId = messageId;
  if ((await box.takeAnswer(token, from, key, answer)) === 'later') throw Error('Too many answers today');
}
