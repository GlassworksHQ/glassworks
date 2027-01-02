// The one way out for everything that is read from a panel (#5751): its owner's address, a unit's serial or a key can be in
// any name, version or line of it. What has a known shape is quoted, and the rest is taken out or only counted. The numbers and
// SHA-256 values Kiln makes itself don't go through here.
import type { KernelLine } from '@glassworks/bootpatch';

/** One line of plain characters. Alone it takes nothing out. */
const plain = (s: string) => s.replace(/[^\x20-\x7e]/g, ' ').replace(/\s+/g, ' ').trim();
const GONE = '[removed]', OTHER = 'another name';
/** More than is ever quoted. A text without an end must not keep the patterns busy. */
const LOOKED_AT = 1000;

/** A line, an error or a model as its maker wrote it, short. */
export const clean = (s: string, most = 90) => plain((s.length > LOOKED_AT ? s.slice(0, LOOKED_AT).replace(/\S+$/, '') : s)
  .replace(/((?:androidboot\.)?(?:serial(?:no|number)?|\w*mac(?:addr)?|ssid|psk|pwd|passw(?:or)?d|passphrase|token|secret|api_?key|key)["']?\s*[=: ]\s*)\S.*$/gim, `$1${GONE}`)
  .replace(/\b(?:[\da-f]{2}[:-]){5}[\da-f]{2}\b/gi, GONE)
  .replace(/\b\d{1,3}(?:\.\d{1,3}){3}\b/g, GONE)
  .replace(/(?<![\w:])(?:[\da-f]{0,4}:){2,7}[\da-f]{1,4}(?![\w:])/gi, GONE)
  .replace(/\S+@\S+/g, GONE)
  // base64, also with the characters of a path: one piece without them, its padding, or capitals, small letters and digits together
  .replace(/[A-Za-z\d+/=_-]{24,}/g, (run) => (/[A-Za-z\d+=]{28,}|\+|=$/.test(run) || [/[a-z]/, /[A-Z]/, /\d/].every((x) => x.test(run)) ? GONE : run))
  .replace(/(?=[a-f]*\d)[\da-f]{8,}/gi, GONE)
  // a serial: capitals with two digits or more among them
  .replace(/(?<![A-Za-z\d])(?=[A-Z]*\d[A-Z]*\d)[A-Z\d]{8,}(?![A-Za-z\d])/g, GONE)
  .replace(/\d{6,}/g, GONE)).slice(0, most);

/** A file, folder, service or partition. Every name of the three stock versions has this shape. */
const isName = (s: string) => /^[A-Za-z\d.][\w.+/-]{0,63}$/.test(s) && clean(s) === s;
export const name = (s: string) => (isName(s) ? s : OTHER);
/** A list of them, and how many more there are that can't be quoted. */
export function names(all: readonly string[]): string {
  const shown = all.filter(isName);
  return [...shown, ...(shown.length < all.length ? [`other (${all.length - shown.length})`] : [])].join(' ') || 'none';
}
/** A device tree's node, whose `@…` is a place in the chip. */
export function node(s: string): string {
  const [, own = '', at = ''] = /^([^@]+)(@[\da-f]{1,8})?$/.exec(s) ?? [];
  return isName(own) ? own + at : OTHER;
}

const DATE = '20[0-4]\\d[01]\\d[0-3]\\d';
const VERSION_WORDS = [`V?\\d{1,7}(?:\\.(?:\\d{1,7}|${DATE}|[A-Z]{1,2})){1,8}`, '[A-Z]{3}\\d\\.\\d{6}\\.\\d{3}(?:\\.[A-Z]\\d)?', `eng\\.${DATE}`, '20\\d\\d-\\d\\d-\\d\\d', '(?:test|dev|release)-keys', '(?:px|rk)\\d{2,4}(?:_[a-z]{1,8})?(?:-(?:userdebug|user|eng))?']
  .map((x) => new RegExp(`^${x}$`));
/** A firmware's version, word by word. */
export const version = (s: string) => s.slice(0, LOOKED_AT).split(/\s+/, 12).map((w) => (VERSION_WORDS.some((x) => x.test(w)) ? w : GONE))
  .filter((w, i, all) => w !== GONE || all[i - 1] !== GONE).join(' ').slice(0, 80);
/** A Dahua indoor station's model. */
export const model = (s: string) => (/^(?:DHI?-)?VT[A-Z]\d{4}[A-Z]{0,3}(?:-[A-Z]\d?){0,3}$/.test(s) ? s : OTHER);

/** A kernel's release without what its builder added to it. */
export const release = (s: string) => { const [v] = /^\d{1,2}\.\d{1,3}(?:\.\d{1,3})?/.exec(s) ?? []; return !v ? 'no version' : v === s ? v : `${v} and a name`; };
/** Its version, build number, kind and date: not who built it where. */
export function kernel({ release: r, build }: KernelLine): string {
  const date = /(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) [A-Z][a-z]{2} +\d{1,2} \d\d:\d\d:\d\d (?:[A-Z]{3,4} )?20\d\d$/.exec(build)?.[0];
  return [release(r), /^#\d{1,5}(?= )/.exec(build)?.[0], ...['SMP', 'PREEMPT'].filter((w) => build.split(' ').includes(w)), date?.replace(/\s+/g, ' ') ?? 'no date'].filter(Boolean).join(' ');
}
