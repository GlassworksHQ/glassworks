// The read-only check of a VTH5341G-W version that Kiln doesn't know (#5751): everything needed to add it, or to know why
// not, as one text for a private report. It only reads (kiln-core reader.ts), and the boot change is tried in memory.
//
// The text has to fit one report, so it says what differs from the version every step was verified on ("2021",
// research/hardware.md) or from a usual Android 8.1 ramdisk, and never sends a whole file. Whatever can't be read or
// taken apart is said where its answer would be, and the rest goes on.
import {
  bootKernelLine, compareBootImages, inspectBoot, isMagiskPatched, kernelConfig, leftoverOf, isRsce, parseRsce, readBootHeader, rsceHashMismatches, unpackRamdisk, type BootLook, type Ramdisk, type RsceEntry,
} from '@glassworks/bootpatch';
import { Disk, Ext4 } from '@glassworks/ext4';
import { BCB_BYTES, readBootMessage, toHex, type Looks, type PanelReader, type VersionCheck } from '@glassworks/kiln-core';
import { parseFdt } from '@glassworks/rockusb';
import { clean, kernel, label, list, model as modelName, name, names, startLine, version } from './clean';
import { LOGS, inRoot, readLog } from './magisk-log';
import { moduleLine } from './module';
import { WATCHDOG_DEV, changedBy, configLine, driverLoads, findText, initLine, memoryLine, rcLines, scripts, treeFacts, usbLines, watchdogLine, type Texts } from './start';

const MiB = 1024 * 1024;
const TYPE_BYTES = 4096;
/** Rockchip's U-Boot looks for a waiting request here too, on Android before 10. */
const BCB_LATE = 0x4000;
/**
 * What may be read, in bytes from a partition's start. Left out on purpose, as they can hold keys, serials or personal data:
 * security, dhstorage, logo, frp and backup, and of userdata, oem and metadata all but what says their type. Of cache it opens
 * Magisk's own two logs and no other file (`magisk-log.ts`).
 */
export const LOOKS: Looks = {
  uboot: 4 * MiB, boot: 32 * MiB, recovery: TYPE_BYTES, misc: BCB_LATE + BCB_BYTES, system: Infinity, vendor: Infinity,
  cache: Infinity, metadata: TYPE_BYTES, oem: TYPE_BYTES, userdata: TYPE_BYTES,
};

/** What our boot files rely on, as tools/root/glassworks_frame.sh and glassworks.rc name it (check.test.ts compares them). */
export const APP_FOLDERS = {
  app: ['DHPalBridge', 'LamyDvrServer', 'LamyExNetwork', 'LamyProxyServer'],
  'priv-app': ['Alarm', 'AndroidMonitor', 'DHFactoryTest', 'DHRpcServer', 'HomeLauncher', 'Infomation', 'LamyAlarmServer', 'LamyAudioServer', 'LamyConfigManager', 'LamyCoreServer',
    'LamyEncoderProxy', 'LamyEthernet', 'LamyLogServer', 'LamyTalkServer', 'LamyUserManagerService', 'ProjectSettings', 'VTHProvisionN', 'VideoIntercom'],
} as const;
export const SERVICES = ['lamysonia', 'lamy_base', 'dvrchannel', 'dumplog', 'lamykeystore', 'lamypropserver', 'lrcserver', 'lamykillprocess'] as const;
export const PINS = [13, 17, 99, 101, 103, 104, 105, 108, 110, 111] as const;
export const ADB_SWITCH = 'lamy.debug.adbshell.enable';

/** A Rockchip Android 8.1 ramdisk's usual files, as far as we know them. Only what is missing or more is reported. */
const USUAL_FILES = ['acct', 'bugreports', 'cache', 'charger', 'config', 'd', 'data', 'default.prop', 'dev', 'etc', 'init', 'init.environ.rc', 'init.rc', 'init.usb.configfs.rc', 'init.usb.rc',
  'init.zygote64_32.rc', 'mnt', 'nonplat_file_contexts', 'nonplat_hwservice_contexts', 'nonplat_property_contexts', 'nonplat_seapp_contexts', 'nonplat_service_contexts', 'oem',
  'plat_file_contexts', 'plat_hwservice_contexts', 'plat_property_contexts', 'plat_seapp_contexts', 'plat_service_contexts', 'proc', 'prop.default', 'res', 'root', 'sbin', 'sbin/charger',
  'sbin/ueventd', 'sbin/watchdogd', 'sdcard', 'init.rk30board.rc', 'init.rk30board.usb.rc', 'init.connectivity.rc', 'init.rockchip.rc', 'init.rk30board.bootmode.emmc.rc', 'init.rk30board.bootmode.nvme.rc',
  'init.rk30board.bootmode.unknown.rc', 'ueventd.rk30board.rc', 'fstab.rk30board', 'fstab.rk30board.bootmode.emmc', 'fstab.rk30board.bootmode.nvme', 'fstab.rk30board.bootmode.unknown', 'sepolicy', 'storage', 'sys', 'system', 'ueventd.rc', 'vendor', 'vndservice_contexts'];
/** Android's and Rockchip's own app folders, left out of the list of others. */
const USUAL_APPS = new Set(['BackupRestoreConfirmation', 'BasicDreams', 'Bluetooth', 'BluetoothMidiService', 'BookmarkProvider', 'BuiltInPrintService', 'Calendar', 'CalendarProvider',
  'CallLogBackup', 'Camera2', 'CaptivePortalLogin', 'CarrierConfig', 'CarrierDefaultApp', 'CellBroadcastReceiver', 'CertInstaller', 'CompanionDeviceManager', 'Contacts', 'ContactsProvider',
  'CtsShimPrebuilt', 'CtsShimPrivPrebuilt', 'CustomerSettings', 'DefaultContainerService', 'DeskClock', 'DocumentsUI', 'DownloadProvider', 'DownloadProviderUi', 'EasterEgg', 'Email', 'ExactCalculator',
  'ExtServices', 'ExtShared', 'ExternalStorageProvider', 'FusedLocation', 'Gallery2', 'HTMLViewer', 'InputDevices', 'KeyChain', 'LatinIME', 'Launcher3', 'LiveWallpapersPicker', 'ManagedProvisioning',
  'MediaProvider', 'MmsService', 'MtpDocumentsProvider', 'Music', 'NfcNci', 'PacProcessor', 'PackageInstaller', 'PicoTts', 'PrintRecommendationService', 'PrintSpooler', 'ProxyHandler', 'QuickSearchBox',
  'Settings', 'SettingsProvider', 'SharedStorageBackup', 'Shell', 'SimAppDialog', 'StatementService', 'StorageManager', 'Stk', 'SystemUI', 'Tag', 'TelephonyProvider', 'Telecom', 'TeleService', 'Traceur',
  'UserDictionaryProvider', 'VpnDialogs', 'WallpaperBackup', 'WallpaperCropper', 'WallpaperPicker', 'webview', 'WAPPushManager']);
/** The same for every panel of a version: nothing here is a unit's own. */
const PROPS = ['ro.build.display.id', 'ro.build.version.incremental', 'ro.product.lamy.version', 'ro.build.version.security_patch', 'ro.lamy.version', 'ro.product.model', 'ro.product.dahua.model', 'ro.board.platform'] as const;
/** The model this frame is for, as its firmware names it. */
export const MODEL = 'DHI-VTH5341G-W';
const BOOT_PROPS = ['ro.adb.secure', 'ro.secure', 'ro.debuggable'] as const;
const USB_PROPS = ['persist.sys.usb.config', 'sys.usb.config', 'sys.usb.configfs'] as const;
/** What is the same in the version we know isn't said again. */
const AS_2021: Readonly<Record<string, string>> = { 'ro.product.model': 'px30_evb', 'ro.product.dahua.model': 'Snj', 'ro.board.platform': 'rk3326' };
const TABLE_2021 = '4000 uboot+2000 trust+2000 misc+2000 resource+8000 kernel+10000 boot+10000 recovery+20000 backup+38000 security+2000 ';
const DRIVER = 'lamydriver.ko';

/** One report takes 4,000 characters. This leaves some for the person's own words, and for a beta to say that it is one. */
export const TEXT_MAX = 3600;

const dec = new TextDecoder();
const said = (e: unknown) => clean(e instanceof Error ? e.message || e.name : String(e), 160).replace(/\.+$/, '');
/** Where two differ first, or -1. A plain loop: it compares whole boot images. */
function differsAt(a: Uint8Array, b: Uint8Array): number {
  const n = Math.min(a.length, b.length);
  for (let i = 0; i < n; i++) if (a[i] !== b[i]) return i;
  return a.length === b.length ? -1 : n;
}
const same = (a: Uint8Array, b: Uint8Array) => differsAt(a, b) < 0;
const yes = (x: boolean) => (x ? 'yes' : 'no');
const hex = (n: number) => n.toString(16);
const kib = (n: number) => `${Math.round(n / 1024)} KiB`;

/** A line of the report. `keep`: what stays of it at least. `rank`: 0 decides, and is cut last; a list (2) is cut first, or left out. */
interface Part { text: string; keep: number; rank?: 0 | 1 | 2 }
/** A cut line ends at a word, when there is one near. */
const shorter = (text: string, room: number) => `${text.replace(/ \(cut\)$/, '').slice(0, Math.max(0, room - 6)).replace(/\s\S{0,20}$/, '')} (cut)`;
/**
 * Cuts until all fit, and says at the end of what. The lists go first, the longest of them before the others; then every line
 * but the deciding ones down to what has to stay of it, then those, and only if that is still too much further, in that order.
 */
export function fit(parts: readonly Part[], max = TEXT_MAX): string {
  const out = parts.map((p) => ({ rank: 1, ...p }));
  const cut = new Set<string>();
  const all = () => [...out.map((p) => p.text), ...(cut.size ? [`Cut for room: ${[...cut].join(', ')}.`] : [])].join('\n');
  type Line = (typeof out)[number];
  const steps: [lines: (p: Line) => boolean, floor: (p: Line) => number][] = [
    [(p) => p.rank === 2, () => 0], [(p) => p.rank === 1, (p) => p.keep], [() => true, (p) => p.keep], [(p) => p.rank === 1, () => 40], [() => true, () => 40], [() => true, () => 0],
  ];
  for (const [lines, floor] of steps) {
    // each turn takes a line out, or down to its floor, or ends it all
    for (;;) {
      if (all().length <= max) return all();
      const spare = (p: Line) => p.text.length - floor(p);
      const longest = out.filter((p) => lines(p) && (floor(p) === 0 || spare(p) >= 16)).sort((a, b) => spare(b) - spare(a)).at(0);
      if (!longest) break;
      cut.add(/^[^:]{1,20}(?=:)/.exec(longest.text)?.[0] ?? 'a line');
      const room = Math.max(floor(longest), longest.text.length - (all().length - max));
      // the first few words of a list say nothing
      if (floor(longest) === 0 && room < 90) out.splice(out.indexOf(longest), 1); else longest.text = shorter(longest.text, room);
    }
  }
  return all().slice(0, max);
}

const bmp = (d: Uint8Array) => {
  if (d.length < 54 || d[0] !== 0x42 || d[1] !== 0x4d) return 'no BMP';
  const v = new DataView(d.buffer, d.byteOffset, d.byteLength);
  return `${v.getInt32(18, true)}x${Math.abs(v.getInt32(22, true))}x${v.getUint16(28, true)}${v.getUint32(30, true) ? ` packed ${v.getUint32(30, true)}` : ''}`;
};

/** The stock ones have 9. */
const MOST_FILES = 64;
async function resources(second: Uint8Array): Promise<{ text: string; entries: RsceEntry[]; looked: boolean }> {
  if (!second.length) return { text: 'none', entries: [], looked: true };
  if (!isRsce(second)) return { text: `${second.length} bytes, not a resource image (starts ${toHex(second.slice(0, 4).buffer)})`, entries: [], looked: true };
  const r = parseRsce(second);
  if (r.entries.length > MOST_FILES) return { text: `${r.entries.length} files, too many to look into`, entries: [], looked: false };
  const wrong = await rsceHashMismatches(r);
  const others = r.entries.filter((e) => !isTree(e)).map((e) => `${name(e.path)} ${/\.bmp$/i.test(e.path) ? bmp(e.data) : e.size}`);
  return { text: `${r.entries.length} files, checksums ${wrong.length ? `wrong for ${names(wrong)}` : 'ok'}; ${others.join(', ') || 'no logos'}`, entries: r.entries, looked: true };
}

const isTree = (e: RsceEntry) => /\.dtb$/i.test(e.path);
/** U-Boot picks one by the board's pins. The 2021 panel takes px30-snj2. */
const mainTree = (entries: readonly RsceEntry[]) => entries.find((e) => /(^|\/)px30-snj2\.dtb$/.test(e.path)) ?? entries.find(isTree);
/** The pins Dahua's driver gives to user space, as Linux numbers them: rows of bank, pin and three numbers more. */
function alarmPins({ data }: RsceEntry): string {
  const table = parseFdt(data).props.find((p) => p.path === '/dhgpio' && p.name === 'gpio-status-export');
  if (!table || !table.length || table.length % 20 || table.length > 20 * 64) return 'no table found';
  const v = new DataView(data.buffer, data.byteOffset + table.dataOffset, table.length);
  const found = Array.from({ length: table.length / 20 }, (_, i) => v.getUint32(20 * i, false) * 32 + v.getUint32(20 * i + 4, false));
  const missing = PINS.filter((n) => !found.includes(n)), more = found.filter((n) => !(PINS as readonly number[]).includes(n));
  return missing.length || more.length ? `missing ${missing.join(' ') || 'none'}, also ${more.join(' ') || 'none'}` : 'the same 10 as 2021';
}
/** Each device tree's model. */
function trees(entries: readonly RsceEntry[]): string {
  const alike = new Map<string, string[]>();
  for (const e of entries.filter(isTree)) {
    let what: string;
    try {
      const at = parseFdt(e.data).props.find((x) => x.name === 'model' && x.path === '');
      what = at ? `"${clean(dec.decode(e.data.subarray(at.dataOffset, at.dataOffset + Math.min(at.length, 200))).replace(/\0/g, ' '))}"` : 'no model';
    } catch (why) { what = said(why); }
    alike.set(what, [...alike.get(what) ?? [], name(e.path.split('/').at(-1) ?? '')]);
  }
  return [...alike].map(([what, files]) => `${files.join(' ')}: ${what}`).join('; ') || 'none';
}

const isCc = (d: Uint8Array) => d.length > 0 && d.every((x) => x === 0xcc);
const CC = 'every byte is cc: this Loader doesn\'t let it be read';
const isText = (d: Uint8Array) => d.length < MiB && !d.includes(0);

function fstab(texts: Texts): string {
  const rows: string[] = [];
  for (const [file, text] of texts) {
    if (!/(^|\/)fstab\./.test(file)) continue;
    for (const line of text.split('\n')) {
      const [src = '', mount = '', fs = '', , flags = ''] = line.trim().split(/\s+/);
      const part = src.split('/').at(-1) ?? '';
      if (src.startsWith('/dev/block/') && mount.startsWith('/')) rows.push(clean(`${part}${mount === `/${part}` ? '' : `>${mount}`} ${fs} ${flags}`, 200));
    }
  }
  return rows.join('; ') || 'no lines for partitions';
}

/** The init lines our boot files rely on. `texts`: every init file that could be read. */
function initLines(texts: Texts): string {
  const services = new Map<string, string>();
  const switches: string[] = [];
  const triggers = new Set<string>();
  let adbd = '';
  for (const [file, text] of texts) {
    if (!/\.rc$/.test(file)) continue;
    const lines = text.split('\n').map((l) => l.trim());
    for (const [i, line] of lines.entries()) {
      const service = /^service\s+(\S+)/.exec(line)?.[1];
      if (service) services.set(service, file);
      const on = /^on\s+(post-fs-data|load_persist_props_action)$/.exec(line)?.[1];
      if (on) triggers.add(on);
      if (/lamy\.(debug|root)/.test(line)) switches.push(`${clean(line)} (${name(file)})`);
      if (service === 'adbd') {
        const end = lines.findIndex((l, n) => n > i && (!l || /^(on|service|import)\s/.test(l)));
        adbd = lines.slice(i + 1, end < 0 ? i + 8 : Math.min(end, i + 8)).filter((l) => !l.startsWith('socket')).join(', ');
      }
    }
  }
  const missing = SERVICES.filter((s) => !services.has(s)), untold = ['post-fs-data', 'load_persist_props_action'].filter((t) => !triggers.has(t));
  const others = [...services.keys()].filter((s) => /lamy|dahua|dvr|^dh/i.test(s) && !(SERVICES as readonly string[]).includes(s));
  return [
    `switches: ${switches.join(', ') || 'no lamy.debug or lamy.root line'}`,
    `adbd: ${clean(adbd, 70) || 'no service'}`,
    `triggers we need: ${untold.length ? `MISSING ${untold.join(' ')}` : 'both there'}`,
    `services we stop: ${missing.length ? `missing ${missing.join(' ')}` : 'all 8 there'}; others: ${names(others)}`,
  ].join('. ');
}

/** A property as it stands in its file: not for a report. */
const valueOf = (texts: Iterable<string>, prop: string) => {
  for (const text of texts) for (const line of text.split('\n')) if (line.startsWith(`${prop}=`)) return line.slice(prop.length + 1).trim();
  return undefined;
};
const isVersion = (prop: string) => /version|display/.test(prop);
const props = (texts: Iterable<string>, wanted: readonly string[]) => {
  const all = [...texts], before = new Map<string, string>();
  // a value said already isn't said again, and every name without what all of them start with
  return wanted.flatMap((n) => {
    const value = valueOf(all, n) ?? '', short = n.replace(/^ro\.(?:build\.version\.|build\.|)/, ''), same = value.length > 8 ? before.get(value) : undefined;
    before.set(value, short);
    return !value || same || AS_2021[n] === value ? [] : [`${short}=${isVersion(n) ? version(value) : label(value)}`];
  }).join(', ');
};
/** The model its firmware names, and whether that is the one this frame is for. Never a guess. */
function modelOf(texts: readonly string[], read: boolean, init?: Uint8Array): string {
  const [hwid, subtype] = ['ro.lamy.hwid', 'ro.lamy.product.subtype'].map((n) => valueOf(texts, n)).map((x) => x && modelName(x));
  if (!hwid && !subtype) {
    // One firmware is for several models. The name is in dhstorage, which isn't read, as it can hold serials and keys.
    const known = [...new Set(new TextDecoder('latin1').decode(init ?? new Uint8Array(0)).match(/\bDHI-VT[A-Z\d-]{4,20}/g) ?? [])].filter((x) => modelName(x) === x).slice(0, 12);
    return `can't be read here${read ? ', no file names it' : ', and no build.prop either'}${known.length ? `. Its /init knows ${known.join(' ')}` : ''}`;
  }
  const both = hwid === subtype ? `${hwid} (hwid and subtype)` : [hwid && `hwid ${hwid}`, subtype && `subtype ${subtype}`].filter(Boolean).join(', ');
  return [hwid, subtype].every((x) => !x || x === MODEL) ? `${both}, as picked` : `${both}. ATTENTION: NOT the ${MODEL} that was picked`;
}
/** The image with nothing after [end], in the size it had. */
function upTo(img: Uint8Array, end: number): Uint8Array {
  const out = new Uint8Array(img.length);
  out.set(img.subarray(0, end));
  return out;
}

/** What a partition's first 4 KiB say it is. */
function kindOf(d: Uint8Array): string {
  const v = new DataView(d.buffer, d.byteOffset, d.byteLength);
  if (d.every((x) => x === 0)) return 'zeros';
  const first = d.at(0) ?? 0;
  if (d.every((x) => x === first)) return `all ${hex(first)}`;
  if (v.getUint16(1024 + 56, true) === 0xef53) return 'ext4';
  if (v.getUint32(1024, true) === 0xf2f52010) return 'f2fs';
  return 'other data';
}

const MOST_RC = 150;
/** An ext4 on the panel, read in pieces that are kept, and only so much of it and for so long. */
async function openFs(panel: PanelReader, part: string, onRead: () => void, PIECE = 32 * 1024): Promise<Ext4> {
  const MOST = 96 * MiB, UNTIL = Date.now() + 120_000;
  const size = panel.size(part) ?? 0;
  const kept = new Map<number, Uint8Array>();
  let read = 0;
  const piece = async (n: number) => {
    // before the pieces that are here already: a damaged one can be asked for again and again
    if (Date.now() > UNTIL) throw new Error('stopped after 120 s');
    const have = kept.get(n);
    if (have) return have;
    if (read >= MOST) throw new Error(`stopped after ${MOST / MiB} MiB`);
    const d = await panel.read(part, n * PIECE, Math.min(PIECE, size - n * PIECE));
    read += d.length;
    onRead();
    kept.set(n, d);
    return d;
  };
  const store = {
    async read(offset: number, length: number) {
      if (offset < 0 || length > 32 * MiB || offset + length > size) throw new Error('a place outside the partition');
      const out = new Uint8Array(length);
      for (let at = 0; at < length;) {
        const n = Math.floor((offset + at) / PIECE), from = (offset + at) % PIECE;
        const d = (await piece(n)).subarray(from, from + length - at);
        out.set(d, at);
        at += d.length;
      }
      // The power went while it was in use, so its journal waits. Nothing here may write, so it's read as it is.
      const waits = 1024 + 96 - offset;
      if (waits >= 0 && waits < length) out.set([(out.at(waits) ?? 0) & ~4], waits);
      return out;
    },
    write: () => Promise.reject(new Error('this only reads')),
  };
  const sb = await store.read(1024, 1024);
  const v = new DataView(sb.buffer);
  if (v.getUint16(56, true) !== 0xef53) throw new Error(`no ext4: ${kindOf(await panel.read(part, 0, TYPE_BYTES))}`);
  const shift = v.getUint32(24, true);
  if (shift > 6) throw new Error('a damaged ext4 superblock');
  const block = 1024 << shift;
  return Ext4.open(new Disk(store, block, Math.floor(size / block)), { dirBlocks: 1024 });
}
const small = async (fs: Ext4, path: string, most = 8 * MiB) => {
  const { size, isFile } = await fs.stat(path);
  if (!isFile || size > most) throw new Error(`${path} is ${isFile ? `${size} bytes` : 'no file'}`);
  return fs.readFile(path);
};
/** Throws when that can't be told: `exists` would say that it isn't there. */
const isThere = (fs: Ext4, path: string) => fs.resolve(path).then(() => true, (e: unknown) => {
  if (e instanceof Error && e.message === `${path} doesn't exist`) return false;
  throw e;
});
/** Nothing when there is no such folder. Throws when it can't be read. */
const filesIn = async (fs: Ext4, path: string) => (await isThere(fs, path) ? await fs.readdir(path) : []).map((e) => e.name).filter((n) => n !== '.' && n !== '..').sort();
/** The init files of a partition, by partition and path. Returns how many files and folders couldn't be read. */
async function rcFiles(fs: Ext4, dir: string, label: string, into: Texts): Promise<number> {
  let unread = 0;
  for (const folder of ['', 'hw/']) {
    const found = (await filesIn(fs, `${dir}/${folder}`.replace(/\/$/, '')).catch(() => { unread++; return []; })).filter((n) => n.endsWith('.rc'));
    unread += Math.max(0, found.length - MOST_RC);
    for (const file of found.slice(0, MOST_RC)) {
      try { into.set(`${label}/${folder}${file}`, dec.decode(await small(fs, `${dir}/${folder}${file}`, 256 * 1024))); } catch { unread++; }
    }
  }
  return unread;
}

export const versionCheck: VersionCheck = {
  looks: LOOKS,
  async run(whole, { patch, connected, onProgress = () => {}, signal }) {
    const began = Date.now();
    const parts: Part[] = [];
    /** What is known of the connection, and of the two reads of `boot`. */
    const seen: { lost: boolean; equal: boolean; boot?: Uint8Array } = { lost: false, equal: false };
    // every read goes through here, so that no file that is passed over hides that the cable is out
    const panel: PanelReader = Object.create(whole, { read: { value: async (...where: Parameters<PanelReader['read']>) => {
      if (seen.lost) throw new Error('the connection was lost');
      try { return await whole.read(...where); } catch (e) {
        signal?.throwIfAborted();
        seen.lost ||= e instanceof DOMException || (e instanceof Error && /^USB |timed out|no progress/.test(e.message));
        throw e;
      }
    } } }) as PanelReader;
    /** What couldn't be read of the files that several lines are made of. */
    const unread = { init: 0, props: 0 };
    const texts: Texts = new Map(), opened = new Map<string, Ext4>();
    let files: Ramdisk | undefined;
    /** An answer out of files of the panel. It says first when some of them are missing: what it doesn't name can be in those. */
    const all = (text: string, from: readonly ('init' | 'props' | 'build')[] = []) => {
      signal?.throwIfAborted();
      const missing = seen.lost ? ['the connection was lost'] : !from.length ? [] : [
        !files && from.some((x) => x !== 'build') && 'the ramdisk', ...['system', 'vendor'].map((part) => !opened.has(part) && part),
        unread.init > 0 && from.includes('init') && `${unread.init} init file${unread.init > 1 ? 's or folders' : ' or folder'}`,
        unread.props > 0 && from.some((x) => x !== 'init') && `${unread.props} file${unread.props > 1 ? 's' : ''} with properties`,
      ].filter((x) => x !== false);
      return missing.length ? `(not all read: ${missing.join(', ')}) ${text}` : text;
    };
    /** Adds a line. Its place is where it is asked for, its answer what `read` gives or why there is none. */
    const say = async (label: string, keep: number, read: () => Promise<string> | string, { rank = 1, usesPanel = false, from }: { rank?: Part['rank']; usesPanel?: boolean; from?: Parameters<typeof all>[1] } = {}) => {
      const part: Part = { text: `${label}: not read, the connection was lost`, keep, rank };
      parts.push(part);
      if (seen.lost && usesPanel) return;
      try { const text = await read(); part.text = `${label}: ${from ? all(text, from) : text}`; } catch (e) {
        signal?.throwIfAborted();
        part.text = `${label}: couldn't tell (${said(e)})`;
      }
    };
    const PANEL = { usesPanel: true, from: [] };
    parts.push({ text: 'Read-only check of a version Kiln doesn\'t know. Nothing was written.', keep: 90, rank: 0 });
    parts.push({ text: `Chip ${name(panel.chip)}, flash ${panel.sectors || '?'} sectors.${connected ? ` Connected ${connected}.` : ''}`, keep: 130, rank: 0 });
    const model: Part = { text: 'Model: not read', keep: 150, rank: 0 }, changed: Part = { text: '', keep: 150, rank: 0 };
    parts.push(model, changed);
    parts.push({ text: `Partitions, hex sectors: ${panel.table.startsWith(TABLE_2021) ? `as 2021 up to security, then ${panel.table.slice(TABLE_2021.length)}` : panel.table}`, keep: 450, rank: 0 });

    let look: BootLook | undefined, by: string | undefined;
    let newRamdisk: number | undefined;
    await say('Boot', 220, async () => {
      const size = panel.size('boot') ?? 0;
      const first = await panel.read('boot', 0, size, (n) => { onProgress('boot', n / size); });
      if (isCc(first)) return CC;
      seen.boot = first;
      const sha = `sha256:${toHex(await crypto.subtle.digest('SHA-256', first as Uint8Array<ArrayBuffer>))}`;
      let again: Uint8Array;
      try { again = await panel.read('boot', 0, size, (n) => { onProgress('again', n / size); }); } catch (e) {
        signal?.throwIfAborted();
        return `read once only, ${sha} (${said(e)})`;
      }
      seen.equal = same(first, again);
      return seen.equal ? `2 reads equal, ${sha}` : `2 reads differ from byte 0x${hex(differsAt(first, again))}, first ${sha}`;
    }, { rank: 0, usesPanel: true });
    const image = seen.boot;
    const needBoot = <T>(f: (img: Uint8Array) => T) => () => { if (!image) throw new Error('no boot image'); return f(image); };
    const needLook = <T>(f: (b: BootLook) => T) => () => { if (!look) throw new Error('the boot image couldn\'t be taken apart'); return f(look); };
    const needFiles = <T>(f: (r: Ramdisk) => T) => () => { if (!files) throw new Error('the ramdisk couldn\'t be unpacked'); return f(files); };
    onProgress('try', 0);

    await say('Header', 300, needBoot(async (img) => {
      const h = readBootHeader(img);
      const fields = h && `v${h.version}, page ${h.pageSize}, kernel ${h.kernel.size}@${hex(h.kernel.addr)}, ramdisk ${h.ramdisk.size}@${hex(h.ramdisk.addr)}, second ${h.second.size}@${hex(h.second.addr)}, ${h.os ?? 'no Android version'}`;
      try { look = await inspectBoot(img); } catch (e) { return `${fields ?? `starts ${toHex(img.slice(0, 8).buffer)}`}; ${said(e)}`; }
      return `${fields}, checksum ${look.id === 'wrong' ? 'not ours, as in 2021' : look.id}, ends at 0x${hex(look.end)}, after it ${look.after}, signed: ${look.signed.join(' ') || 'no'}`;
    }), { rank: 0 });
    const leftover = look?.after === 'data' && image ? leftoverOf(image, look.end) : undefined;
    if (leftover && image) {
      await say('Leftover', 190, async () => `${leftover.length} bytes at 0x${hex(leftover.from)} after the last block, ${leftover.kind}, sha256:${toHex(await crypto.subtle.digest('SHA-256', image.slice(leftover.from, leftover.from + leftover.length)))}`, { rank: 0 });
    }
    let packing = '', entries: RsceEntry[] = [], noTrees = 'the boot image couldn\'t be taken apart', fstabs = true;
    /** Its startup software was looked into, and nobody had changed it. */
    let original = false;
    if (look && image) {
      const unpacked = await unpackRamdisk(look.ramdiskData).catch((e: unknown) => { packing = said(e); return undefined; });
      files = unpacked?.files;
      packing ||= unpacked?.compression ?? '';
      for (const [file, e] of files ?? []) {
        if (!/\.(rc|sh|prop)$|^fstab\.|^prop\.default$/.test(file)) continue;
        if (isText(e.data)) texts.set(file, dec.decode(e.data));
        else if (file.endsWith('.rc')) unread.init++;
        else if (file.startsWith('fstab.')) fstabs = false;
        else if (!file.endsWith('.sh')) unread.props++;
      }
      noTrees = await resources(look.secondData).then((r) => { entries = r.entries; return r.looked ? 'no device tree' : 'the second stage has too many files'; }, () => 'the second stage couldn\'t be taken apart');
      // the patcher unpacks without a limit, and looks at what is after the last block: only what was unpacked with one goes to it
      by = files && changedBy(files);
      const magisk = !by && files ? await isMagiskPatched(upTo(image, look.end), 0).catch(() => undefined) : undefined;
      if (magisk) by = 'Magisk';
      original = magisk === false;
    }
    if (by) changed.text = `ATTENTION: its startup software was already changed by ${by}. It isn't the version's own, and what follows about it is about the changed one.`;
    else if (image && !original) changed.text = 'Whether its startup software was changed before isn\'t known.';
    else parts.splice(parts.indexOf(changed), 1);
    await say('Command line', 120, needLook((b) => startLine(b.cmdline)));
    await say('Kernel', 90, needLook((b) => {
      const k = image && bootKernelLine(image);
      return `${k ? kernel(k) : 'no version line found'}, arm64 ${yes(dec.decode(b.kernelData.subarray(0x38, 0x3c)) === 'ARM\x64')}`;
    }));

    // the boot change, in memory. First with everything, then without our splash, to tell the two apart
    await say('Dry run', 420, needBoot(async (img) => {
      if (!seen.equal) return 'not tried, as there is only one reliable read at best';
      if (!look) return 'not tried, as the image couldn\'t be taken apart';
      if (!files) return `not tried, as its ramdisk wasn't unpacked (${packing})`;
      if (look.after === 'unclear') return 'not tried, as it would take too long to tell what is after its last block';
      const before = [...files];
      const odd = (now: BootLook, ours: boolean) => `${now.id === 'ok' ? '' : `, checksum ${now.id}`}${ours ? '' : ', NOT counted as patched'}`;
      const undo = async (x: Uint8Array) => { const cmp = await compareBootImages(x, img); return `Undo's comparison ${cmp.status}${cmp.status === 'mismatch' ? ` (${cmp.diffs.join(' ')})` : ''}`; };
      const tell = async (patched: Uint8Array) => {
        const now = await inspectBoot(patched), after = (await unpackRamdisk(now.ramdiskData)).files;
        newRamdisk ??= now.ramdisk.size;
        const other = before.filter(([n, e]) => { const there = after.get(n); return n !== 'init' && !(there && same(there.data, e.data)); }).map(([n]) => n);
        return `fits, ${kib(img.length - now.end)} free of ${kib(img.length)}${odd(now, await isMagiskPatched(patched, 0))}, ${other.length === 0 ? 'nothing else in the ramdisk changed' : `also changed: ${names(other)}`}, ${await undo(patched)}`;
      };
      const saved = new Map([['boot', img], ['gpt', panel.gpt]]);
      try { return await tell(await patch(saved, true)); } catch (e) {
        signal?.throwIfAborted();
        if (leftover) {
          // an install stops here. What would become of it, with the extra bytes dropped, and moved along behind the new end
          const { end } = look;
          const without = await patch(new Map([...saved, ['boot', upTo(img, end)]]), true).catch((why: unknown) => `stops: ${said(why)}`);
          if (typeof without === 'string') return `an install stops at the leftover. Dropped: ${without}. Kept behind the new end: not tried`;
          const dropped = await tell(without).catch((why: unknown) => `stops: ${said(why)}`);
          const kept = await (async (x: Uint8Array) => {
            const at = (await inspectBoot(x)).end, tail = img.subarray(end, leftover.from + leftover.length);
            if (at + tail.length > x.length) return `no room, ${at + tail.length - x.length} bytes too many`;
            const both = x.slice();
            both.set(tail, at);
            return `fits, ${kib(x.length - at - tail.length)} free${odd(await inspectBoot(both), true)}, ${await undo(both)}`;
          })(without).catch((why: unknown) => `stops: ${said(why)}`);
          return `an install stops at the leftover. Dropped: ${dropped}. Kept behind the new end: ${kept}`;
        }
        const without = await patch(saved, false).then(tell).catch((why: unknown) => (said(why) === said(e) ? 'the same' : `stops: ${said(why)}`));
        return `stops: ${said(e)}. Without our splash: ${without}`;
      }
    }), { rank: 0 });
    onProgress('try', 0.6);

    // these need system and vendor, and decide more than the rest: they get their place here, and their answer below
    const later = (label: string, keep: number, rank: Part['rank'] = 0) => { const part: Part = { text: `${label}: not read`, keep, rank }; parts.push(part); return part; };
    const fill = async (part: Part, f: () => Promise<string> | string, from?: Parameters<typeof all>[1]) => {
      const label = part.text.split(':')[0];
      try { part.text = `${label}: ${all(await f(), from)}`; } catch (e) { signal?.throwIfAborted(); part.text = `${label}: couldn't tell (${said(e)})`; }
    };
    const loads = later('Driver load', 150), driver = later('Driver', 250), dogs = later('Watchdog', 220);
    const config = later('Kernel config', 260);
    let tree: ReturnType<typeof treeFacts> | undefined;
    await say('Restart codes', 120, needLook(() => {
      const all = entries.filter(isTree), main = mainTree(entries);
      if (!main) throw new Error(noTrees);
      const facts = treeFacts(main.data), same = all.every((e) => JSON.stringify(treeFacts(e.data)) === JSON.stringify(facts));
      tree = facts;
      return `${facts.reboot} (${same ? `all ${all.length} device trees agree` : `of ${name(main.path.split('/').at(-1) ?? '')}, another one differs`})`;
    }), { rank: 0 });
    const usb = later('USB', 190), usbSet = later('USB set by init', 60, 1);
    await say('Init and Magisk', 120, needFiles((r) => initLine(by ? r.get('.backup/init')?.data : r.get('init')?.data, (n) => r.has(n))), { rank: 0 });
    await say('Memory', 120, needLook((b) => { if (newRamdisk === undefined) throw new Error('the dry run made no ramdisk'); return memoryLine(newRamdisk, b, b.cmdline); }), { rank: 0 });
    const logs = later('Magisk logs', 480);

    await say('Second stage', 0, needLook(async (b) => (await resources(b.secondData)).text), { rank: 2 });
    await say('Alarm pins', 100, () => { const main = mainTree(entries); if (!main) throw new Error(noTrees); return alarmPins(main); });
    await say('Device trees', 0, () => { if (!mainTree(entries)) throw new Error(noTrees); return trees(entries); }, { rank: 2 });
    await say('Ramdisk', 0, needLook(() => {
      if (!files) throw new Error(packing);
      const r = files, init = r.get('init')?.data;
      // only what matters for a start, as the list is long
      const missing = USUAL_FILES.filter((n) => /^(init|sbin\/|fstab|sepolicy)/.test(n) && !r.has(n)), more = [...r.keys()].filter((n) => !USUAL_FILES.includes(n)).sort();
      return `${packing}, ${r.size} files, init ${init?.[18] === 0xb7 ? 'arm64' : init?.[18] === 0x28 ? 'arm32' : 'other'}, missing of the usual: ${names(missing)}, also: ${names(more)}`;
    }), { rank: 2 });
    await say('fstab', 0, needFiles(() => `${fstabs ? '' : '(not all read) '}${fstab(texts)}`), { rank: 2 });
    const bootProps = later('Boot props', 60, 1);

    const from = panel.bytesRead;
    const progress = () => { onProgress('system', Math.min(0.95, (panel.bytesRead - from) / (40 * MiB))); };
    onProgress('system', 0);
    /** The files with properties that could be read. */
    const builds: string[] = [];
    const readProps = async (fs: Ext4, paths: readonly string[]) => {
      for (const path of paths) { try { if (await isThere(fs, path)) builds.push(dec.decode(await small(fs, path, MiB))); } catch { unread.props++; } }
    };
    let root = '';
    /** A file by the path init uses. */
    const open = async (path: string, most?: number) => {
      const [, top = '', rest = ''] = /^\/(system|vendor)(\/.*)$/.exec(path) ?? [];
      const fs = opened.get(top);
      if (!fs) throw new Error(`${path} isn't in system or vendor, or that couldn't be opened`);
      return small(fs, top === 'system' ? root + rest : rest, most);
    };
    await say('System', 190, async () => {
      const fs = await openFs(panel, 'system', progress);
      // the root of the whole system, from Android 9 on
      root = await isThere(fs, '/system/bin') ? '/system' : '';
      opened.set('system', fs);
      await readProps(fs, [`${root}/build.prop`, `${root}/etc/prop.default`]);
      unread.init += await rcFiles(fs, `${root}/etc/init`, 'system', texts);
      const adbd = await small(fs, `${root}/bin/adbd`).then((d) => {
        const has = (s: string) => yes(findText(d, s) >= 0);
        return `adbd ${d.length} bytes, has ${ADB_SWITCH}: ${has(ADB_SWITCH)}, ro.adb.secure: ${has('ro.adb.secure')}`;
      }, (e: unknown) => `adbd couldn't be read (${said(e)})`);
      const missing: string[] = [], more: string[] = [], closed: string[] = [];
      for (const [dir, ours] of Object.entries(APP_FOLDERS) as [string, readonly string[]][]) {
        const there = await filesIn(fs, `${root}/${dir}`).catch(() => undefined);
        if (!there) { closed.push(dir); continue; }
        missing.push(...ours.filter((n) => !there.includes(n)));
        more.push(...there.filter((n) => !ours.includes(n) && !USUAL_APPS.has(n)));
      }
      const animation = await isThere(fs, `${root}/media/bootanimation.zip`).then((x) => (x ? '' : ' No boot animation.'), () => ' Boot animation not known.');
      const ours = closed.length === 2 ? '' : missing.length ? `missing ${names(missing)}` : closed.length ? 'all others there' : 'all 22 there';
      return `${adbd}.${animation} App folders we mask: ${[closed.length ? `${closed.join(' and ')} couldn't be read` : '', ours].filter(Boolean).join(', ')}${closed.length === 2 ? '' : `; others: ${names(more)}`}`;
    }, { rank: 0, ...PANEL });
    await say('Vendor', 50, async () => {
      const fs = await openFs(panel, 'vendor', progress);
      opened.set('vendor', fs);
      await readProps(fs, ['/build.prop', '/default.prop']);
      unread.init += await rcFiles(fs, '/etc/init', 'vendor', texts);
      const inside = (path: string) => filesIn(fs, path).then(names, () => 'couldn\'t be read');
      return `modules: ${await inside('/lib/modules')}, overlays: ${await inside('/overlay')}`;
    }, PANEL);
    const NO_PROPS = 'no file with properties could be read';
    await say('Version', 110, () => {
      if (!builds.length) throw new Error(NO_PROPS);
      return props(builds, PROPS) || (PROPS.some((n) => valueOf(builds, n)) ? 'as 2021' : 'none named');
    }, { from: ['build'] });
    await say('Init', 200, () => { if (!texts.size) throw new Error('no init files'); return initLines(texts); }, { from: ['init'] });
    model.text = `Model: ${all(modelOf([...builds, ...texts.values()], builds.length > 0, files?.get('init')?.data), ['init', 'props'])}`;
    await fill(bootProps, () => { if (!builds.length && !files) throw new Error(NO_PROPS); return props([...texts.values(), ...builds], BOOT_PROPS) || 'none named'; }, ['props']);

    // what the last starts can have died of (coordtmp BOOT-FAIL part 3; research/hardware.md has why)
    const rc = rcLines(texts);
    await fill(loads, async () => {
      const loaders: string[] = [], started = scripts(rc);
      let closed = Math.max(0, started.length - 30);
      for (const path of started.slice(0, 30)) {
        const text = texts.get(path.slice(1)) ?? await open(path, 256 * 1024).then((d) => dec.decode(d), () => undefined);
        if (text === undefined) closed++; else if (/\b(insmod|modprobe)\b/.test(text)) loaders.push(path);
      }
      return rc.length ? driverLoads(rc, loaders, closed) : 'no init files could be read';
    }, ['init']);
    await fill(config, needLook(async (b) => configLine(await kernelConfig(b.kernelData), rc)), ['init']);
    const programs = new Map<string, string>();
    const dogIn = (d: Uint8Array) => (findText(d, WATCHDOG_DEV) >= 0 ? 'device' : findText(d, 'watchdog') >= 0 ? 'word' : 'no');
    await fill(driver, async () => {
      const d = await open(`/vendor/lib/modules/${DRIVER}`);
      programs.set(DRIVER, dogIn(d));
      const facts = `${DRIVER} ${d.length} bytes, sha256:${toHex(await crypto.subtle.digest('SHA-256', d as Uint8Array<ArrayBuffer>))}`;
      try { return `${facts}, ${moduleLine(d, image && bootKernelLine(image)?.release)}`; } catch (e) { return `${facts}; its symbols couldn't be read (${said(e)})`; }
    });
    for (const service of SERVICES) {
      const path = rc.find((l) => l.on === `service ${service}` && l.line.startsWith('service'))?.line.split(/\s+/)[2];
      // one without a service line is named under Init
      if (path) programs.set(service, await open(path, 24 * MiB).then(dogIn, () => 'unread'));
    }
    await fill(dogs, () => watchdogLine(rc, tree?.watchdogs ?? 'not read', programs), ['init']);
    let set = 'not known';
    await fill(usb, () => {
      const lines = usbLines(rc, tree?.usb ?? 'not read', USB_PROPS.flatMap((n) => { const all = [...new Set([...texts.values(), ...builds].flatMap((t) => valueOf([t], n) ?? []))].filter((x) => x !== ''); return all.length ? [`${n}=${all.map(list).join(', then ')}`] : []; }));
      set = lines.set;
      return lines.usb;
    }, ['init', 'props']);
    await fill(usbSet, () => set, ['init']);
    if (!seen.lost) {
      await fill(logs, async () => {
        // in its own small pieces, so nothing of a file beside them is read
        const fs = await openFs(panel, 'cache', () => {}, TYPE_BYTES);
        const told: string[] = [];
        for (const log of LOGS) told.push(`${log} ${await readLog(fs, log).catch((e: unknown) => `couldn't be read (${said(e)})`)}`);
        return `${told.join(' | ')} | folder /magisk ${await inRoot(fs, 'magisk').then(yes, () => 'not known')}`;
      });
    }

    await say('U-Boot', 50, async () => {
      const d = await panel.read('uboot', 0, panel.size('uboot') ?? 0);
      if (isCc(d)) return CC;
      const copy = (n: number) => d.subarray(n * MiB, (n + 1) * MiB);
      const line = /U-Boot \d{4}\.\d\d(?:-\d{1,5}-g[\da-f]{7,12}|)(?:-dirty|)(?: \([A-Z][a-z]{2} \d\d 20\d\d - \d\d:\d\d:\d\d(?: [+-]\d{4}|)\)|)/.exec(dec.decode(d.subarray(0, MiB)).replace(/[^\x20-\x7e]/g, ' '))?.[0];
      const signTag = new DataView(d.buffer, d.byteOffset, d.byteLength).getUint32(1024, true), start = dec.decode(d.subarray(0, 6));
      return `${line ?? 'no version text'}, starts ${start === 'LOADER' ? '"LOADER"' : toHex(d.slice(0, 6).buffer)}, signed ${yes(signTag !== 0)}, its 4 copies ${[1, 2, 3].every((n) => same(copy(0), copy(n))) ? 'equal' : 'differ'}`;
    }, PANEL);
    await say('Others', 90, async () => {
      const kinds: string[] = [];
      for (const part of ['cache', 'metadata', 'oem', 'userdata']) kinds.push(`${part} ${panel.size(part) === undefined ? 'missing' : kindOf(await panel.read(part, 0, TYPE_BYTES))}`);
      const waiting: string[] = [];
      let closed = false;
      for (const at of [0, BCB_LATE]) { const d = await panel.read('misc', at, BCB_BYTES); if (isCc(d)) { closed = true; continue; } const m = readBootMessage(d); if (m) waiting.push(`${/^(boot|update)-/.test(m.command) ? name(m.command) : 'something unknown'} at 0x${hex(at)}`); }
      const first = await panel.read('recovery', 0, TYPE_BYTES), r = readBootHeader(first);
      return `${kinds.join(', ')}; misc ${closed ? 'can\'t be read (all cc)' : `asks for ${waiting.join(', ') || 'nothing at 0x0 and 0x4000'}`}; recovery ${r ? `v${r.version}, kernel ${r.kernel.size}` : isCc(first) ? 'can\'t be read (all cc)' : 'no boot image'}`;
    }, PANEL);
    onProgress('system', 1);
    parts.push({ text: `Read ${Math.round(panel.bytesRead / MiB)} MiB in ${Math.round((Date.now() - began) / 1000)} s.`, keep: 40, rank: 0 });
    return {
      text: fit(parts),
      ...(by ? { changed: true } : image && original && seen.equal ? { backup: { boot: image, gpt: panel.gpt } } : {}),
    };
  },
};
