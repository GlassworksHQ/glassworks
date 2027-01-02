// The one way out for everything that is read from a panel (#5751): its owner's address, a unit's serial or a key can be in
// any name, version or line of it. What has a known shape is quoted, and the rest is taken out or only counted. The numbers and
// SHA-256 values Kiln makes itself don't go through here.
import type { KernelLine } from '@glassworks/bootpatch';

/** One line of plain characters. Alone it takes nothing out. */
const plain = (s: string) => s.replace(/[^\x20-\x7e]/g, ' ').replace(/\s+/g, ' ').trim();
const GONE = '[removed]', OTHER = 'another name';
/** More than is ever quoted. A text without an end must not keep the patterns busy. */
const LOOKED_AT = 1000;

/** Three to eight groups of up to four digits, and the last one isn't empty. */
function isIpv6(run: string): boolean {
  const groups = run.split(':');
  return groups.length >= 3 && groups.length <= 8 && groups.every((g) => g.length <= 4) && !run.endsWith(':');
}
/** A line, an error or a model as its maker wrote it, short. */
export const clean = (s: string, most = 90) => plain((s.length > LOOKED_AT ? s.slice(0, LOOKED_AT).replace(/\S+$/, '') : s)
  .replace(/((?:androidboot\.)?(?:serial(?:no|number)?|\w*mac(?:addr)?|ssid|psk|pwd|passw(?:or)?d|passphrase|token|secret|api_?key|key)["']?\s*[=: ]\s*)\S.*$/gim, `$1${GONE}`)
  .replace(/\b(?:[\da-f][\da-f][:-]){5}[\da-f][\da-f]\b/gi, GONE)
  .replace(/\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b/g, GONE)
  .replace(/(?<![\w:])[\da-f:]{3,39}(?![\w:])/gi, (run) => (isIpv6(run) ? GONE : run))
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
/** A value with several names, as `mtp,adb`: one that can't be quoted doesn't hide the others. */
export const list = (s: string) => s.slice(0, LOOKED_AT).split(',', 12).map(name).join(',');
/** A product's name, which can have words: one space between them, and no longer than any other name. */
export const label = (s: string) => (s.length <= 64 && clean(s) === s && s.split(' ').every(isName) ? s : OTHER);
/** A list of them, and how many more there are that can't be quoted. */
export function names(all: readonly string[]): string {
  const shown = all.filter(isName), others = all.length - shown.length;
  if (!others) return shown.join(' ') || 'none';
  return `${shown.length ? `${shown.join(' ')} ` : ''}other (${others})`;
}
/** A device tree's node, whose `@…` is a place in the chip. */
export function node(s: string): string {
  const [, own = '', at = ''] = /^([^@]+)(@[\da-f]{1,8}|)$/.exec(s) ?? [];
  return isName(own) ? own + at : OTHER;
}

const DATE = /^20[0-4]\d[01]\d[0-3]\d$/;
/** `V4.400.0000003.0.R.20210721`: numbers, a date, and one or two capitals. */
function isNumbers(w: string): boolean {
  const [first = '', ...rest] = w.split('.');
  return /^V?\d{1,7}$/.test(first) && rest.length > 0 && rest.length <= 8 && rest.every((x) => /^\d{1,7}$|^[A-Z][A-Z]?$/.test(x) || DATE.test(x));
}
const isVersionWord = (w: string) => isNumbers(w) || /^[A-Z]{3}\d\.\d{6}\.\d{3}$|^[A-Z]{3}\d\.\d{6}\.\d{3}\.[A-Z]\d$/.test(w) || (w.startsWith('eng.') && DATE.test(w.slice(4))) || /^20\d\d-\d\d-\d\d$|^(?:test|dev|release)-keys$/.test(w)
  || /^(?:px|rk)\d{2,4}$|^(?:px|rk)\d{2,4}_[a-z]{1,8}$/.test(w.replace(/-(?:userdebug|user|eng)$/, ''));
/** A firmware's version, word by word. */
export const version = (s: string) => s.slice(0, LOOKED_AT).split(/\s+/, 12).map((w) => (isVersionWord(w) ? w : GONE))
  .filter((w, i, all) => w !== GONE || all[i - 1] !== GONE).join(' ').slice(0, 80);
/** A Dahua indoor station's model: `DHI-VTH5341G-W`. */
export function model(s: string): string {
  const [name = '', ...options] = s.replace(/^DHI?-/, '').split('-');
  return /^VT[A-Z]\d{4}[A-Z]{0,3}$/.test(name) && options.length <= 3 && options.every((x) => /^[A-Z]\d?$/.test(x)) ? s : OTHER;
}

/** What an Android or Rockchip kernel is started with, the same for every panel of a version. Any other key is only counted. */
const START_KEYS: ReadonlySet<string> = new Set(['buildvariant', 'console', 'earlycon', 'earlyprintk', 'hw', 'init', 'initrd', 'root', 'rootwait', 'rootfstype', 'ro', 'rw', 'loglevel', 'panic', 'quiet', 'swiotlb', 'loop.max_part', 'firmware_class.path', 'snj.lcd.type',
  'androidboot.hardware', 'androidboot.console', 'androidboot.selinux', 'androidboot.veritymode', 'androidboot.verifiedbootstate', 'androidboot.mode', 'androidboot.baseband', 'androidboot.storagemedia', 'androidboot.slot_suffix', 'androidboot.dtbo_idx']);
/** A kernel's command line. */
export function startLine(s: string): string {
  const words = s.slice(0, LOOKED_AT).split(/\s+/).filter((w) => w !== ''), shown: string[] = [];
  for (const w of words) {
    const at = w.indexOf('='), key = at < 0 ? w : w.slice(0, at), value = w.slice(at + 1);
    if (START_KEYS.has(key)) shown.push(at < 0 ? key : `${key}=${/^[\w.,:/-]{0,60}$/.test(value) && clean(value) === value ? value : GONE}`);
  }
  const others = words.length - shown.length;
  return [...shown, ...(others ? [`other (${others})`] : [])].join(' ') || 'empty';
}

/** A kernel's release without what its builder added to it. */
export const release = (s: string) => { const v = (/^\d{1,2}\.\d{1,3}\.\d{1,3}/.exec(s) ?? /^\d{1,2}\.\d{1,3}/.exec(s))?.[0]; return !v ? 'no version' : v === s ? v : `${v} and a name`; };
/** Its version, build number, kind and date: not who built it where. */
export function kernel({ release: r, build }: KernelLine): string {
  const date = /(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) [A-Z][a-z]{2} +\d{1,2} \d\d:\d\d:\d\d (?:[A-Z]{3,4} |)20\d\d$/.exec(build)?.[0];
  return [release(r), /^#\d{1,5}(?= )/.exec(build)?.[0], ...['SMP', 'PREEMPT'].filter((w) => build.split(' ').includes(w)), date?.replace(/\s+/g, ' ') ?? 'no date'].filter(Boolean).join(' ');
}
