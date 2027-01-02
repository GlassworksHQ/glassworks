// The facts that decide why a start with our boot image fails on another version (#5751): when Dahua's driver is loaded, who
// feeds a watchdog, where a crash goes, how USB comes up, and whether Magisk finds its way into this /init.
import type { Ramdisk } from '@glassworks/bootpatch';
import { parseFdt } from '@glassworks/rockusb';
import { clean, name, names, node } from './clean';

export type Texts = Map<string, string>;
export interface RcLine { file: string; on: string; line: string }

/** Every line of the init files, with the `on …` or `service …` it belongs to. */
export function rcLines(texts: Texts): RcLine[] {
  const out: RcLine[] = [];
  for (const [file, text] of texts) {
    if (!/\.rc$/.test(file)) continue;
    let on = '';
    for (const raw of text.split('\n')) {
      const line = raw.trim();
      if (!line || line.startsWith('#')) continue;
      if (/^(on|service)\s/.test(line)) on = line.startsWith('on') ? line : line.split(/\s+/).slice(0, 2).join(' ');
      out.push({ file: file.replace(/^.*\//, ''), on, line });
    }
  }
  return out;
}
/** Traces of a change to a ramdisk: ours, or anybody's who wanted root. */
export function changedBy(files: Ramdisk): string | undefined {
  const names = [...files.keys()];
  if (names.some((n) => /^overlay\.d\/.*glassworks/.test(n))) return 'Glassworks';
  if (names.some((n) => n.startsWith('.backup/') || n.startsWith('overlay.d') || /(^|\/)init\.magisk\.rc$|magisk/i.test(n))) return 'Magisk';
  if (names.some((n) => /(^|\/)(su|daemonsu|launch_daemonsu\.sh|init\.xposed\.rc|supersu.*)$/i.test(n))) return 'another root tool';
  return undefined;
}

const unique = (xs: readonly string[]) => [...new Set(xs)];
const at = ({ file, on, line }: RcLine) => `${clean(line)} @ ${clean(on, 60)} (${name(file)})`;

/** The scripts init starts, by the path it names. */
export const scripts = (rc: readonly RcLine[]) => unique(rc.flatMap(({ line }) => (/^(service|exec|exec_background|exec_start)\b/.test(line) ? line.match(/\/[\w./-]+\.sh\b/g) ?? [] : [])));
/** `loaders`: the scripts that load a module themselves. `unread`: how many nobody could look into. */
export function driverLoads(rc: readonly RcLine[], loaders: readonly string[], unread = 0): string {
  const all = rc.filter((l) => /\b(insmod|rmmod|modprobe)\b/.test(l.line)), ours = all.filter((l) => l.line.includes('lamydriver'));
  const byScript = rc.filter((l) => loaders.some((s) => l.line.includes(s))).map(at);
  const found = [...unique(ours.map(at)), ...unique(byScript).map((s) => `by script: ${s}`), ...(all.length > ours.length ? [`${all.length - ours.length} lines for other modules`] : [])].join('; ') || `no line${unread ? '' : ' and no script'} of init loads a module`;
  return unread ? `${found}; ${unread} script${unread > 1 ? 's' : ''} of init couldn't be read` : found;
}

const enc = new TextEncoder(), dec = new TextDecoder();
export function findText(d: Uint8Array, s: string): number {
  const want = enc.encode(s), first = want.at(0) ?? 0;
  for (let i = d.indexOf(first); i >= 0; i = d.indexOf(first, i + 1)) if (want.every((x, n) => d[i + n] === x)) return i;
  return -1;
}

interface Node { path: string; props: Map<string, Uint8Array> }
function nodesOf(dtb: Uint8Array): Node[] {
  const nodes = new Map<string, Node>();
  for (const p of parseFdt(dtb).props) {
    const here = nodes.get(p.path) ?? { path: p.path, props: new Map<string, Uint8Array>() };
    here.props.set(p.name, dtb.subarray(p.dataOffset, p.dataOffset + p.length));
    nodes.set(p.path, here);
  }
  return [...nodes.values()];
}
const word = (d?: Uint8Array) => d && clean(dec.decode(d.subarray(0, 1000)).replace(/\0/g, ' '));
const last = (path: string) => node(path.split('/').at(-1) ?? '');

export interface TreeFacts { watchdogs: string; reboot: string; usb: string }
/** From the device tree the panel starts with. */
export function treeFacts(dtb: Uint8Array): TreeFacts {
  const nodes = nodesOf(dtb);
  const state = (n: Node) => word(n.props.get('status')) ?? 'on';
  const dogs = nodes.filter((n) => /watchdog|wdt/i.test(last(n.path)) || /watchdog|wdt/i.test(word(n.props.get('compatible')) ?? ''));
  const modes = nodes.flatMap((n) => [...n.props].filter(([name, d]) => /^mode-(bootloader|fastboot|loader|recovery|panic|watchdog|normal)$/.test(name) && d.length === 4)
    .map(([name, d]) => `${name.slice(5)} ${new DataView(d.buffer, d.byteOffset, 4).getUint32(0, false).toString(16)}`));
  const usb = nodes.filter((n) => /^usb@/.test(last(n.path)) && (n.props.has('dr_mode') || n.props.has('status')));
  return {
    watchdogs: dogs.map((n) => `${last(n.path)} ${state(n)}`).join(', ') || 'none',
    reboot: unique(modes).join(', ') || 'none named',
    usb: usb.map((n) => `${last(n.path)} ${word(n.props.get('dr_mode')) ?? 'no dr_mode'} ${state(n)}`).join(', ') || 'none',
  };
}

export const WATCHDOG_DEV = '/dev/watchdog';
/** `programs`: each program, and what it has of a watchdog: its `device`, only the `word`, `no`, or `unread`. */
export function watchdogLine(rc: readonly RcLine[], tree: string, programs: ReadonlyMap<string, string>): string {
  const lines = unique(rc.filter((l) => /^service\s+watchdogd\b/.test(l.line) || (/^(write|chmod|chown)\b/.test(l.line) && l.line.includes(WATCHDOG_DEV))).map((l) => (l.line.startsWith('service') ? clean(l.line) : at(l))));
  const starts = unique(rc.filter((l) => /^(start|stop|enable)\s+watchdogd\b/.test(l.line)).map(at));
  const which = (what: string) => [...programs].filter(([, x]) => x === what).map(([n]) => n);
  const unread = [...programs].filter(([, x]) => !['device', 'word', 'no'].includes(x));
  return [
    `init: ${[...lines, ...starts].join('; ') || 'nothing'}`, `device tree: ${tree}`, `${WATCHDOG_DEV} in ${which('device').join(' ') || 'none'} of ${programs.size - unread.length} programs${which('word').length ? `, only the word in ${which('word').join(' ')}` : ''}`,
    ...(unread.length ? [`couldn't be read: ${unread.map(([n]) => n).join(' ')}`] : []),
  ].join('. ');
}

export function usbLines(rc: readonly RcLine[], tree: string, props: readonly string[]): { usb: string; set: string } {
  const sets = unique(rc.filter((l) => /^setprop\s+(persist\.)?sys\.usb\.(config|configfs)\b/.test(l.line) && !/^on (charger|property:(sys\.usb\.config|vold\.decrypt))/.test(l.on)).map((l) => at({ ...l, on: l.on.replace(/\bproperty:/g, '') })));
  const starts = unique(rc.filter((l) => /^start\s+adbd\b/.test(l.line)).map((l) => clean(l.on.replace(/\bproperty:/g, ''), 70)));
  const usb = [`props: ${props.join(', ') || 'none'}`, `device tree: ${tree}`, `adbd started ${starts.slice(0, 3).join('; ') || 'by no line'}${starts.length > 3 ? ` and ${starts.length - 3} more` : ''}`].join('. ');
  return { usb, set: sets.join('; ') || 'nothing' };
}

const yes = (x: boolean) => (x ? 'yes' : 'no');
/** How Magisk v31.1 tells what /init it has (native/src/init). */
export function initLine(init: Uint8Array | undefined, has: (path: string) => boolean): string {
  if (!init) return 'no /init of its own to look at';
  const knows = (s: string) => yes(findText(init, s) >= 0);
  return `split policy ${knows('/system/etc/selinux/plat_sepolicy.cil')}, selinux_version ${knows('/selinux_version')}, two-stage ${knows('selinux_setup')}, `
    + `recovery or Android 9+ folders: ${names(['sbin/recovery', 'system/bin/recovery', 'first_stage_ramdisk', 'apex'].filter(has))}`;
}

const CONFIG = ['PANIC_TIMEOUT', 'PANIC_ON_OOPS', 'WATCHDOG', 'DW_WATCHDOG', 'WATCHDOG_NOWAYOUT', 'MODULE_UNLOAD', 'MODULE_FORCE_UNLOAD', 'PSTORE', 'PSTORE_CONSOLE', 'PSTORE_RAM', 'LOCKUP_DETECTOR', 'BLK_DEV_INITRD', 'RD_GZIP'] as const;
export function configLine(config: string | undefined, rc: readonly RcLine[]): string {
  const panic = unique(rc.filter((l) => /\/proc\/sys\/kernel\/panic/.test(l.line)).map(at));
  const tail = `init: ${panic.join('; ') || 'no panic line'}`;
  if (config === undefined) return `no config found in the kernel. ${tail}`;
  const values = new Map<string, string>();
  for (const line of config.split('\n')) { const eq = line.indexOf('='); if (eq > 0 && !values.has(line.slice(0, eq))) values.set(line.slice(0, eq), line.slice(eq + 1)); }
  const set = CONFIG.map((k) => ({ k, value: values.get(`CONFIG_${k}`) }));
  const on = set.filter((x) => x.value === 'y').map((x) => x.k), off = set.filter((x) => x.value === undefined).map((x) => x.k);
  const other = set.flatMap(({ k, value }) => (value === undefined || value === 'y' ? [] : [`${k}=${clean(value, 20)}`]));
  return `${[...other, `on: ${on.map((k) => k.replace(/^PSTORE_/, '..')).join(' ') || 'none'}`, `off: ${off.map((k) => k.replace(/^PSTORE_/, '..')).join(' ') || 'none'}`].join(', ')}. ${tail}`;
}

interface Block { addr: number; size: number }
/** Whether the ramdisk, as our change makes it, still has room in memory. */
export function memoryLine(size: number, { kernel, ramdisk, second }: { kernel: Block; ramdisk: Block; second: Block }, cmdline: string): string {
  const limit = /\binitrd=(0x[\da-f]+|\d+),(0x[\da-f]+|\d+)/i.exec(cmdline);
  const overlaps = (r: number) => {
    const blocks: [string, Block][] = [['kernel', kernel], ['ramdisk', { addr: ramdisk.addr, size: r }], ['second', second]];
    return blocks.flatMap(([a, x], i) => blocks.slice(i + 1).filter(([, y]) => x.size && y.size && x.addr < y.addr + y.size && y.addr < x.addr + x.size).map(([b]) => `${a} and ${b}`));
  };
  // these panels' stock images overlap already by their headers, as U-Boot has its own places: only what is new says something
  const before = overlaps(ramdisk.size), over = overlaps(size).filter((o) => !before.includes(o));
  return `new ramdisk ${size} bytes (was ${ramdisk.size}), ${limit ? `initrd= allows ${Number(limit[2])}${size > Number(limit[2]) ? ', TOO LARGE' : ''}` : 'no initrd= limit'}, new overlaps: ${over.join(', ') || 'none'}`;
}
