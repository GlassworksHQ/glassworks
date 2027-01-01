// Answers by email as Cloudflare Email Routing hands them to the Worker. The mail isn't stored anywhere on the way: it is
// read, a few lines of it may go into a report (mail-answer.mjs), and that was it.
import PostalMime from 'postal-mime';
import { lowerAscii } from './mail.mjs';
import { isFile, replyToken, takeMail } from './mail-answer.mjs';

/** What is read of a mail: its text comes first, and files after it only get counted. */
const maxParsed = 1024 * 1024;
const maxHeader = 64 * 1024;

/** A field without its comments and quoted parts, which hold whatever the sender chose. Undefined when one never ends. */
function plain(value) {
  let out = '',
    depth = 0,
    quoted = false;
  for (let i = 0; i < value.length; i++) {
    const c = value[i];
    if (c === '\\' && (quoted || depth)) i++;
    else if (quoted) quoted = c !== '"';
    else if (c === '"' && !depth) quoted = true;
    else if (c === '(') depth++;
    else if (c === ')' && depth) depth--;
    else if (!depth) out += c;
  }
  return depth || quoted ? undefined : out;
}

const unknown = { dmarc: undefined, from: undefined, dkim: [] };
/**
 * One field of results: what DMARC says, about which domain, and the domains whose signature is good. Only if it is from
 * Cloudflare's own server.
 */
export function authResults(value) {
  const [server, ...results] = lowerAscii(plain(value) ?? '').split(';').map((part) => part.trim());
  if (server.split(/\s+/)[0] !== 'mx.cloudflare.net') return unknown;
  const found = (method) => results.map((r) => r.split(/\s+/)).filter(([first]) => first.startsWith(method + '='));
  const all = (words, name) => words.filter((w) => w.startsWith(name + '=')).map((w) => w.slice(name.length + 1));
  const [dmarc, ...more] = found('dmarc');
  // Two answers to the same question are none.
  const from = dmarc && !more.length ? all(dmarc, 'header.from') : [];
  return {
    dmarc: from.length === 1 ? dmarc[0].slice(6) : undefined,
    from: from.length === 1 ? from[0] : undefined,
    dkim: found('dkim').filter(([first]) => first === 'dkim=pass').flatMap((words) => all(words, 'header.d')),
  };
}

// What Cloudflare puts above a mail, each once: its Received, the three ARC fields, Received-SPF, its results, X-CF-….
const ownField = /^(?:received|arc-seal|arc-message-signature|arc-authentication-results|received-spf|x-cf-[a-z-]+)$/;
/**
 * What Cloudflare found out about the sender, in the first Authentication-Results. A mail can bring a forged one that looks
 * just the same. So nothing but Cloudflare's own fields may be above it, and the copy in its ARC field has to agree: should
 * Cloudflare's result ever be missing, the first one is the sender's.
 */
export function cloudflareResult(headers) {
  const at = headers.findIndex(([name]) => name === 'authentication-results');
  const above = headers.slice(0, Math.max(at, 0)).map(([name]) => name);
  if (at < 0 || !above.every((name) => ownField.test(name)) || new Set(above).size < above.length) return unknown;
  const result = authResults(headers[at][1]);
  const copy = headers[above.indexOf('arc-authentication-results')]?.[1];
  if (copy === undefined) return result;
  // It begins with the number of the copy, "i=1;".
  const same = authResults(copy.replace(/^i=\d+\s*;/, ''));
  if (same.dmarc !== result.dmarc || same.from !== result.from) return unknown;
  return { ...result, dkim: result.dkim.filter((d) => same.dkim.includes(d)) };
}

/** A control character that no field has: any but a tab and the line ends. */
const isControl = (c) => (c < ' ' && !'\t\r\n'.includes(c)) || c === '\u007f';
/**
 * The mail's fields in their order, names in lower case, each as one line. None at all when something in them could be
 * read in two ways: another server may see a From or an Auto-Submitted where we don't.
 */
export function fieldsOf(bytes) {
  const text = new TextDecoder('latin1').decode(bytes.subarray(0, maxHeader));
  const end = /\r?\n(\r?)\n/.exec(text);
  // Without an end, what is there may be cut in the middle of a field.
  if (!end) return [];
  const head = text.slice(0, end.index);
  if (/\r(?!\n)/.test(head) || Array.from(head).some(isControl) || (!end[1] && head.includes('\r'))) return [];
  const fields = head
    .replace(/\r?\n[ \t]+/g, ' ')
    .split(/\r?\n/)
    .map((line) => /^([!-9;-~]+)[ \t]*:(.*)$/.exec(line));
  return fields.every(Boolean) ? fields.map(([, name, value]) => [name.toLowerCase(), value.trim()]) : [];
}

/**
 * The address in From, if there is one From with one plain address. With more, nobody can say whom the results are about.
 * Some apps write the address as the name too. That is fine when it's the same one.
 */
export function senderOf(headers) {
  const all = headers.filter(([name]) => name === 'from');
  const text = all.length === 1 ? plain(all[0][1])?.trim() : undefined;
  const [, name = '', address = text] = (/^([^<>]*)<([^<>]*)>$/.exec(text ?? '') ?? []).map((part) => part.trim());
  if (/[@,:;]/.test(name) && lowerAscii(name.replace(/^'(.*)'$/, '$1')) !== lowerAscii(address)) return;
  return address && /^[\w.!#$%&'*+/=?^`{|}~-]+@[a-z0-9.-]+$/i.test(address) ? address : undefined;
}

/** The beginning of the mail, and how many files begin after it. */
async function beginning(stream) {
  const start = new Uint8Array(maxParsed);
  let size = 0,
    more = 0,
    tail = '';
  const latin = new TextDecoder('latin1');
  for await (const chunk of stream) {
    const room = Math.min(chunk.length, maxParsed - size);
    start.set(chunk.subarray(0, room), size);
    size += room;
    if (room === chunk.length) continue;
    const text = tail + latin.decode(chunk.subarray(room));
    const last = text.lastIndexOf('\n');
    more += (text.slice(0, last + 1).match(/^content-disposition:[ \t]*attachment/gim) ?? []).length;
    tail = text.slice(last + 1).slice(-1000);
  }
  return { bytes: start.subarray(0, size), more };
}

const sha = async (bytes) =>
  Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), (n) => n.toString(16).padStart(2, '0')).join('');

/**
 * The same when the same mail comes again: its Message-ID, or else who wrote it when, and what is in it. Servers on the way
 * add fields of their own, each time other ones, and that also moves where a long mail is cut.
 */
async function keyOf(headers, bytes) {
  const own = (name) => headers.find(([key]) => key === name)?.[1] ?? '';
  const text = (value) => new TextEncoder().encode(value);
  if (own('message-id')) return sha(text(own('message-id')));
  const body = new TextDecoder('latin1').decode(bytes.subarray(0, maxHeader)).search(/\n\r?\n/);
  const start = text(['from', 'date', 'subject'].map(own).join('\n'));
  return sha(await new Blob([start, bytes.subarray(body, body + maxParsed - maxHeader)]).arrayBuffer());
}

/**
 * The Worker's `email` handler. A mail it just finishes is gone, and its sender hears nothing. Only when the inbox can't be
 * reached, or the day is full, does it fail: Cloudflare then tells the sender's server to try again later.
 */
export async function mailIn(message, env, box) {
  // An address that isn't one of ours, or no longer leads to a report, is over before anything of the mail is read.
  const token = replyToken(env, message.to);
  if (!token || !(await box.expectsAnswer(token))) return;
  const start = await beginning(message.raw).catch((error) => console.warn('Mail not read', error?.name));
  if (!start) return;
  const { bytes, more } = start;
  const headers = fieldsOf(bytes);
  const messageId = headers.find(([name]) => name === 'message-id')?.[1];
  await takeMail(env, box, {
    to: message.to,
    envelopeFrom: message.from,
    from: senderOf(headers),
    auth: cloudflareResult(headers),
    headers,
    messageId,
    key: await keyOf(headers, bytes),
    read: async () => {
      const { text, html, attachments } = await new PostalMime({ maxNestingDepth: 20 }).parse(bytes);
      const files = attachments.filter((a) => isFile({ name: a.filename, type: a.mimeType, id: a.contentId?.replace(/[<>]/g, '') }));
      return { text, html, files: files.length + more };
    },
  });
}
