import { hostedDiagnostic } from './policy.mjs';

export const boards = [
  'uboot',
  'autoboot',
  'linux',
  'android',
  'recovery',
  'fastboot',
  'loader',
  'maskrom',
  'fel',
  'unknown',
];
export const problems = [
  'unsupported',
  'picker',
  'claimed',
  'driver',
  'udev',
  'busy',
  'denied',
  'failed',
  'visible-adb',
  'visible-fastboot',
  'visible-loader',
  'visible-maskrom',
  'visible-fel',
];

const number = s => (/^(?:0x[\da-f]+|\d+)$/i.test(s) ? Number(s) : NaN);
const hex = s => (/^(?:0x)?[\da-f]+$/i.test(s) ? parseInt(s, 16) : NaN);
function mmc(dev, start, count, address) {
  const match = /^([0-9])(?:\.([0124567]))?$/.exec(dev);
  if (!match || !(start >= 0 && count > 0 && start + count <= 2 ** 32)) return;
  if (address !== undefined && !(address > 0 && address % 4 === 0 && address + count * 512 <= 2 ** 32)) return;
  const device = match[1] + '.' + (match[2] ?? '0');
  return { device, start, count, address, target: 'mmc ' + device + ' ' + start + ' ' + count };
}

// One spelling per path. `//dev/x`, `/./dev/x` and `/proc/self/root/dev/x` all
// reach a partition without looking like it, so none of them is accepted.
export const adbPath = path =>
  typeof path === 'string' &&
  // eslint-disable-next-line security/detect-unsafe-regex -- every segment starts with a slash, which no segment contains: linear
  /^(?:\/[\w.-]+)+$/.test(path) &&
  !path.split('/').some(part => part === '.' || part === '..') &&
  !/^\/(?:proc|sys)\//.test(path);

// Typed block numbers are decimal or explicitly 0x-prefixed. The raw U-Boot CLI
// interprets even digit-only block numbers as hex. Never send a typed number verbatim.
export function readSpec(transport, command) {
  const [verb, a, b, c, d, e, extra] = command.split(/ +/);
  const local = verb === 'save-blob';
  if (!local && verb !== (transport === 'adb' ? 'pull-blob' : 'read-blob')) return;
  if (transport === 'serial' && a === 'mmc' && !extra && number(d) <= 2048) {
    const range = mmc(b, number(c), number(d), e === undefined ? undefined : hex(e));
    if (range) return { target: range.target, size: range.count * 512, range };
  }
  if (transport === 'fastboot' && /^[a-z0-9_]+$/.test(a ?? '') && !b) return { target: a };
  if (
    transport === 'adb' &&
    adbPath(a) &&
    !c &&
    (!b || (/^\d+$/.test(b) && Number.isSafeInteger(+b) && +b > 0))
  )
    return { target: a, limit: b ? +b : undefined };
  if (transport === 'rockusb' && !c && number(b) > 0 && number(a) + number(b) <= 2 ** 32)
    return { target: a + ' ' + b, size: number(b) * 512 };
}

export function flashRange(command, size) {
  const [verb, kind, device, start, id, digest, extra] = command.split(/ +/);
  if (
    verb !== 'flash-blob' ||
    kind !== 'mmc' ||
    !id ||
    extra ||
    (digest && !/^[a-f0-9]{64}$/.test(digest)) ||
    !size ||
    size > 65536 ||
    size % 512
  )
    return;
  return mmc(device, number(start), size / 512);
}

export function rawScript(commands) {
  let dev;
  const operations = [];
  for (const line of commands.flatMap(c => c.split(/;|&&/))) {
    const [cmd, verb, a, b, c, extra] = line.trim().split(/ +/);
    if (cmd !== 'mmc' || extra) return;
    if (verb === 'dev' && !c && mmc(a + '.' + (b ?? '0'), 0, 1)) {
      dev = a + '.' + (b ?? '0');
      continue;
    }
    const range =
      verb === 'write'
        ? mmc(dev, hex(b), hex(c), hex(a))
        : verb === 'erase' && !c
          ? mmc(dev, hex(a), hex(b))
          : undefined;
    if (!range || range.count > 2048 || operations.length >= 16) return;
    if (operations.some(op => overlaps(op, range))) return;
    operations.push(range);
  }
  return operations.length ? operations : undefined;
}

export function overlaps(a, b) {
  return a.device === b.device && a.start < b.start + b.count && b.start < a.start + a.count;
}

// eslint-disable-next-line security/detect-unsafe-regex -- every flag starts with a space and a dash: no two ways to match
const setter = /^(?:env +set|setenv)(?: +-\w+)* +(\S+) *(.*)$/;
const parts = command => command.split(/;|&&/).map(p => p.trim().replace(/^oem run /, ''));
// Only complete command names. U-Boot also accepts abbreviations of commands and
// subcommands, so anything not listed here is refused rather than guessed at.
const known =
  /^(?:version|help|bdinfo|printenv|echo|print|md(?:\.[bwlq])?|mw(?:\.[bwlq])?|crc32|cmp(?:\.[bwlq])?|fdt|boot[aimz]?|bootcmd|bootefi|go|run|reset|reboot|fastboot|usb|fatload|ext[24]load|load|ls|fatls|ext[24]ls|part|iminfo|coninfo|dm|cpu|clocks|sleep|test|setexpr|uname|cat|dmesg|id|getprop|uptime|pwd)(?: |$)/;
// Kernel flags and console names that are data, never a command.
const words =
  /^(?:rootwait|ro|rw|quiet|splash|debug|nosmp|noinitrd|earlycon|earlyprintk|ignore_loglevel|skip_initramfs|serial|vidconsole|usbkbd|lcd|nulldev|yes|no|on|off|true|false|[yn])$/;
function refused(cmd) {
  // eslint-disable-next-line security/detect-unsafe-regex -- optional suffixes only, nothing repeated: linear
  if (/^mmc +(?:(?:list|info|part|rescan|read|reg)\b|dev(?: +\d(?: +[0124567])?)?$)/.test(cmd)) return false;
  if (/^env +(?:print|info)\b/.test(cmd)) return false;
  const set = setter.exec(cmd);
  if (!set) return !known.test(cmd);
  // A variable can be run later. Its value must be plain data, or a command that
  // would be accepted by itself. hush runs what follows leading assignments.
  const value = set[2].split(/ +/).filter(Boolean);
  while (value.length && /^[\w.-]+=/.test(value[0])) value.shift();
  if (!value.length || words.test(value[0]) || /^(?:\d|0x|\/|[a-z]+\d+$)/i.test(value[0])) return false;
  return refused(value.join(' '));
}
export function prohibited(transport, commands) {
  // Setting a variable and running it in one approval hides what will run.
  const all = commands.flatMap(c => parts(c.replace(/['"\\]/g, '')));
  const assigned = new Set(all.map(c => setter.exec(c)?.[1]).filter(Boolean));
  for (const c of all) {
    if (/^run /.test(c) && c.split(/ +/).some(name => assigned.has(name))) return true;
    if (/^boot(?:d|cmd)?(?: |$)/.test(c) && assigned.has('bootcmd')) return true;
  }
  return commands.some(command => {
    const s = command.replace(/['"\\]/g, '');
    if (
      /rpmb|(?:^|[^a-z])(?:e?fuses?|otp)(?:[^a-z]|$)|\b(?:partconf|bootbus|rst-function|hwpartition|saveenv|ext[24]write|fatwrite|fatmkdir|fatrm|gzwrite)\b|\benv\s+(?:sav|era)|\bmmc\s+(?:boot|partc|rst|hwp|wp|setdsr|bkops)/i.test(
        s,
      )
    )
      return true;
    if (transport === 'serial' && /^(?:read|save|flash)-blob /.test(command))
      return !readSpec(transport, command) && !flashRange(command, 512);
    if (transport !== 'serial' && !(transport === 'fastboot' && /^oem run /.test(s))) return false;
    // Do not pass quoting, substitutions, shell conditionals or abbreviated
    // storage subcommands to hush. A raw write has its own closed grammar.
    if (/[^ -~]|['"\x60\\$|<>]|&(?!&)(?<!&&)/.test(command) && command !== '\x03') return true;
    if (command === '\x03') return false;
    return parts(s).some(refused);
  });
}

// Commands that can only read, whatever their arguments. A closed grammar on
// purpose: no pipes, redirects, quoting, substitutions or second command, and no
// tool that also has a form that changes something. Anything else is shown to the
// owner as a step whose effects can't be known in advance.
const name = '[A-Za-z0-9_][A-Za-z0-9_.-]*';
const path = '/(?!\\S*\\.\\.)[A-Za-z0-9_./-]*';
// eslint-disable-next-line security/detect-non-literal-regexp, security-node/non-literal-reg-expr -- joins only the constant forms written below
const only = (...forms) => new RegExp('^(?:' + forms.join('|') + ')$'); // nosemgrep: javascript_dos_rule-non-literal-regexp
const reads = {
  adb: only(
    'getprop(?: ' + name + ')?',
    'id|getenforce|uname -a|uptime|lsmod|mount|dmesg|ps(?: -A)?|df(?: -h)?',
    'cat /proc/(?:partitions|cpuinfo|meminfo|version|mounts|modules|uptime)',
    'ls(?: -[adlhR1]+)?(?: ' + path + ')?',
    'settings get (?:system|secure|global) ' + name,
    'pm list (?:packages|features|libraries|users)(?: -[a-z3])*(?: ' + name + ')?',
    'pm path ' + name,
    'dpm list-owners',
    'dumpsys ' + name,
    'wm (?:size|density)',
    'logcat -d(?: -b [a-z]+)?(?: -t [0-9]+)?',
    'cmd package resolve-activity --brief -c android\\.intent\\.category\\.HOME -a android\\.intent\\.action\\.MAIN',
  ),
  serial: only(
    'version|help|bdinfo|coninfo|printenv(?: ' + name + ')?',
    'mmc (?:info|list|part)|part list mmc [0-9]',
    'md(?:\\.[bwlq])? (?:0x)?[0-9a-fA-F]+(?: (?:0x)?[0-9a-fA-F]+)?',
  ),
  fastboot: only('getvar [a-zA-Z0-9_:.-]+'),
  rockusb: only('info|gpt|read (?:0x)?[0-9a-fA-F]+ (?:0x)?[0-9a-fA-F]+'),
  fel: only('version|read (?:0x)?[0-9a-fA-F]+ (?:0x)?[0-9a-fA-F]+'),
};
export const readsOnly = (transport, commands) =>
  Object.hasOwn(reads, transport) && commands.length > 0 && commands.every(c => reads[transport].test(c));

export function canArm(p) {
  return (
    p?.kind === 'command' &&
    p.impact === 'read-only' &&
    !p.localSave &&
    (hostedDiagnostic(p) ||
      readsOnly(p.transport, p.commands) ||
      (p.binaryRead === true &&
        p.commands.length > 0 &&
        p.commands.length <= 8 &&
        p.commands.every(c => !c.startsWith('save-blob ') && readSpec(p.transport, c))))
  );
}

export function armKey(p) {
  return JSON.stringify([
    p.id,
    p.frame,
    p.kind,
    p.title,
    p.explanation,
    p.requestedBy,
    p.transport,
    p.impact,
    p.commands,
    p.waitPrompt,
    p.paceMs,
    p.timeoutMs,
    p.binaryRead,
    p.readIds,
    p.localSave,
  ]);
}
