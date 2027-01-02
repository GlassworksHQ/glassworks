/* global HTMLRewriter */
// What a report's owner answers to one of our mails: who may, and the few lines of plain text that are kept. It knows no
// mail service: mail-in.mjs reads what comes in. Whoever isn't that owner for sure is dropped without an answer. Nothing
// here logs an address, a name or a word of a mail.
import { redact } from '../../../tools/remote-bench/policy.mjs';
import { cleanReportText, longestText } from '../public/kiln-report.mjs';
import { lowerAscii, replyDomain, replyReady } from './mail.mjs';
import { languages, mailWords } from './mail-words.mjs';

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
/** Resend's words for a DMARC check that found nothing wrong: `gray` is also what a domain without DMARC gets. */
const noObjection = ['pass', 'gray', 'none', undefined, null];
/**
 * Whether a mail passes the sender checks, by what the server that took it found out itself: DMARC didn't fail, and DKIM or SPF
 * passed. That is on top of our mail's own secret address and the one sender it went to. A word that isn't known here is no pass.
 */
export const isGenuine = (auth) => noObjection.includes(auth?.dmarc) && (auth?.dkim === 'pass' || auth?.spf === 'pass');

/** An automatic answer, a mailing list or a bounce: nobody wrote it. `headers`: names in lower case, and their values. */
export function isAutomatic(headers) {
  const all = (name) => headers.filter(([key]) => key === name).map(([, value]) => value.trim().toLowerCase());
  return (
    // Where a bounce of this mail would go. Nowhere, or to a server: it is one itself.
    all('return-path').some((value) => /^<?\s*(?:>?$|(?:mailer-daemon|postmaster)@)/.test(value)) ||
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

/** A line that a mail app draws above a copy, maybe with "Original Message" in it. */
const isRule = (line) => line.length <= maxLine && /^\s*(?:[_=-]{5,}|-{2,}[^-]{3,40}-{2,})\s*$/.test(line);
/** "Glassworks wrote:", as mail apps say it in the languages of our mails. */
const wroteLine = (text) => {
  const line = text.replace(/<[^<>]*>/g, '').replace(/["\s]+/g, ' ').trim();
  return /glassworks (?:wrote|a écrit|escribió|ha scritto|escreveu|pisze|napisał\S{0,5}) ?[:：]$/i.test(line) || /(?:schrieb|schreef|skrev) glassworks ?[:：]$/i.test(line);
};
const hasTime = (text) => /\b\d{1,2}[:.h]\d{2}\b/.test(text);
const hasDate = (text) => /\b(?:\d{4}|\d{1,2}[./-]\d{1,2}[./-]\d{2})\b/.test(text);

/** Where "On … Glassworks <…> wrote:" above our quoted mail begins, when the line at `end` is its last, else -1. */
function attribution(lines, end) {
  if (!/[:：]$/.test(lines[end] ?? '') || lines[end].length > 400) return -1;
  const quoted = nextLine(lines, end);
  let text = '';
  for (let i = end; i >= Math.max(0, end - 3) && lines[i].length <= maxLine && !blank(lines[i]) && !isQuote(lines[i]); i--) {
    text = lines[i] + ' ' + text;
    const mine = text.toLowerCase().includes('@help.glassworks.dev') && /glassworks/i.test(text) && text.split(/\s+/).some((word) => /\d/.test(word) && !word.includes('@'));
    // Without our address, it has to look just like a mail app's own line, and be right above a quote: people write our name too.
    if (mine || (quoted && isQuote(quoted) && hasTime(text) && hasDate(text) && wroteLine(text))) return i;
  }
  return -1;
}

/** Where a copy of our mail begins that has no ">" before its lines, as Outlook writes it, else -1. */
function copied(lines) {
  // Outlook's names of fields, in the languages of our mails, Danish and Japanese, maybe in bold.
  const label = (i) => ((lines[i]?.length ?? Infinity) <= maxLine ? lines[i].replace(/^[\s*]+/, '') : '');
  for (let i = 0; i < lines.length; i++) {
    const head = /^(?:from|von|de|da|van|od|från|fra|差出人)[*\s]*:/i.test(label(i)) && /glassworks/i.test(lines[i]);
    if (head && [1, 2, 3, 4].filter((n) => /^[\p{L} -]{2,20}[*\s]*:/u.test(label(i + n))).length >= 2) {
      let start = i;
      while (start && (blank(lines[start - 1]) || isRule(lines[start - 1]))) start--;
      return start;
    }
    const start = attribution(lines, i);
    const next = start >= 0 && nextLine(lines, i);
    if (next && !isQuote(next)) return start;
  }
  return -1;
}

/** A line without what a mail app changes in it: spaces, line breaks, marks of a quote and of bold text. */
const bare = (line) => line.toLowerCase().replace(/[\s>*_|]+/g, '');
/** The fixed words of our mails. Some of them share a line. */
const fixedWords = languages
  .map((language) => mailWords(language))
  .flatMap((w) => [...Object.values(w), w.where + w.once, w.opens + w.idle])
  .filter((words) => typeof words === 'string')
  .map(bare)
  .join('\n');
const ownLink = /\.glassworks\.dev\/(?:reports#open=|mail\/stop\?t=|privacy)/i;

/** Whether a quote is from our mail: at least half of its lines are in what we wrote. A few words of it prove nothing. */
function isOurs(lines, known) {
  let ours = 0,
    others = 0;
  for (const line of lines) {
    const words = bare(line);
    if (!words) continue;
    if (ownLink.test(line)) ours++;
    else if (!known.includes(words)) others++;
    else if (words.length >= 20) ours++;
  }
  return ours > 0 && ours >= others;
}

const linesOf = (text) => text.slice(0, maxRead).replace(/\r\n?/g, '\n').replace(/\u00a0/g, ' ').split('\n').map((line) => line.trimEnd());

/** All of an answer, when nothing in it is new: better our own words again than none of theirs. */
export function wholeText(text) {
  const lines = linesOf(text);
  return lines.some((line) => bare(line)) ? lines.join('\n').replace(/\n{3,}/g, '\n\n').trim() : '';
}

/**
 * Only what is new in an answer. Goes what is certain: a signature, and our own mail, with the line that introduces it. That
 * is a quote below such a line, or one that says what we `wrote`. Any other quote is theirs, such as an error they copied,
 * and stays whole. Somebody who answers between our lines keeps the last few of each part of ours.
 */
export function newText(text, wrote = []) {
  const known = [fixedWords, ...wrote.map(bare)].join('\n');
  let lines = linesOf(text);
  const cut = copied(lines);
  if (cut >= 0) lines = lines.slice(0, cut);
  lines = withoutSignature(lines);
  // Parts that are quoted and parts that aren't, each without the blank lines around it.
  const parts = [];
  for (const [i, line] of lines.entries()) {
    const quote = isQuote(line);
    if (blank(line) && parts.at(-1)?.quote !== false) continue;
    if (parts.at(-1)?.quote !== quote) {
      let introduced = false;
      if (quote && parts.length) {
        let kept = withoutEnd(parts.at(-1).lines);
        const start = attribution([...kept, line], kept.length - 1);
        introduced = start >= 0;
        if (introduced) {
          kept = withoutEnd(kept.slice(0, start));
          if (kept.length && isRule(kept.at(-1))) kept = withoutEnd(kept.slice(0, -1));
        }
        parts.at(-1).lines = kept;
        if (!kept.length) parts.pop();
      }
      parts.push({ quote, ours: introduced, lines: [] });
    }
    parts.at(-1).lines.push(line);
    if (i === lines.length - 1) parts.at(-1).lines = withoutEnd(parts.at(-1).lines);
  }
  for (const part of parts) part.ours ||= part.quote && isOurs(part.lines, known);
  while (parts.at(-1)?.ours) parts.pop();
  if (parts[0]?.ours && !parts.slice(1).some((part) => part.ours)) parts.shift();
  const out = parts.map(({ ours, lines: own }) => {
    if (!ours) return own.join('\n');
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
 * Puts a mail that came in for the address with this `token` into its report, or drops it. `mail`, as whoever received it
 * read it: `from` (the one address in From), `auth` ({ dmarc, dkim, spf }, what the receiving server found out), `headers`,
 * `messageId`, `key`, the same when the same mail comes again, `text`, `html`, `files` (how many were added) and `wrote`, what
 * we may have written in the mail it answers. Resolves to 'later' when it has to come again because the day is full.
 */
export async function takeMail(env, box, token, { from, auth, headers, messageId, key, text, html, files, wrote }) {
  // Our own mails never come back in as an answer.
  const ours = [replyDomain(env), 'help.glassworks.dev'];
  const why = !from ? 'from' : ours.includes(domainOf(from)) ? 'own' : !isGenuine(auth) ? 'checks' : isAutomatic(headers) ? 'automatic' : undefined;
  if (why) return box.dropped(why);
  let answer;
  try {
    const all = await textOf({ text, html });
    // With only our mail and a file, the file is the answer.
    answer = { ...keptText(newText(all, wrote) || (files ? '' : wholeText(all))), files };
  } catch (error) {
    // It won't be any better next time.
    return console.warn('Mail not read', error?.name);
  }
  if (!answer.text && !answer.files) return;
  // Our next mail repeats it, so it must not hold anything but plain signs.
  if (/^<[!-;=?-~]{3,250}>$/.test(messageId ?? '')) answer.messageId = messageId;
  return box.takeAnswer(token, from, key, answer);
}
