// A Rockchip device over its RockUSB Loader, for the wizard (installer.json `transport` `rockusb`). Frame-neutral: the
// frame names its chip, its partition layout, its two-copy loader partition and where the vendor read wall is
// (`RockUsbLayout`), and how its temporary loader is made (`unlock`). Everything here keeps the engine's rules:
//
// - Before the first write, the connect step reads the GPT and the whole loader partition and checks both copies. The
//   two copies of a stock loader are byte-identical, and Copy B is never written by anything here, so the stock loader
//   stays on the device as Copy B for the whole run: a run that stops anywhere can take it back from there, and the
//   install's backup (read through `RockUsbInstaller`) stores it with the rest before anything else is written.
// - The connect step writes only Copy A, only the sectors that differ, reads the whole of Copy A back (it must be the
//   temporary loader, byte for byte) and the whole of Copy B (it must still be stock), then restarts the device.
// - The installer link writes only the partitions the frame names, padded to the whole partition and read back whole,
//   and Copy A only with bytes equal to Copy B (the stock loader back), read back with Copy B again.
import {
  CommandRefused, ControlStalled, MalformedResetStatus, RockUsbDevice, SECTOR_SIZE, UnexpectedAnswer, UsbTimeoutError, downloadMaskromBoot, findPartition, isRockchip, openWebUsbRockUsb, parseGpt, rockUsbFilters,
  runsAndroid,
  type Gpt, type GptPartition, type RockUsbTransport,
} from '@glassworks/rockusb';
import { openingUsb, rememberUsb } from '../../usbContext';
import type { FrameUsb } from './frame';
import { openPanelReader, type PanelReader } from './reader';
import type { InstallerLink, LoaderDevice } from './recipe';

/** What a frame says about its device over RockUSB. */
export interface RockUsbLayout {
  /** The chip ids its Loader may report (readChipInfo). Any other is refused before anything is read. */
  chips: readonly string[];
  /** How many sectors from LBA 0 hold the GPT and its entries (the backup's `gpt`). */
  gptSectors: number;
  /**
   * Partitions that must be there at this start and size, or nothing is read or written.
   * Set `minSectors: true` on a trailing partition (such as `userdata`) that fills whatever eMMC size is fitted,
   * so `sectors` acts as a lower bound instead of an exact length.
   */
  parts: Readonly<Record<string, { startLba: number; sectors: number; minSectors?: boolean }>>;
  /** The loader partition: Copy A in its first `copyBytes`, Copy B in the next. */
  loader: { part: string; copyBytes: number };
  /** Where a stock loader's read wall starts, and the byte it fills reads past it with. Probed after the restart. */
  readWall: { lba: number; sectors: number; fill: number };
  /** Other partition names on these panels, which an error may show. */
  names?: readonly string[];
  /** The partitions the installer link may write, besides Copy A (only ever back to stock). */
  writable: readonly string[];
}

/** The temporary loader, made from the stock Copy A (Copy B's bytes). No device access. */
export type MakeLoader = (stockCopy: Uint8Array) => Promise<Uint8Array>;

/** Copy A as the connect step found it: stock, the temporary loader, or the temporary loader partly written. */
export type CopyAState = 'stock' | 'temporary' | 'partly';

/** What the connect step read, before anything is written. */
export interface LoaderRead {
  chip: string;
  gpt: Gpt;
  gptBytes: Uint8Array;
  /** The loader partition's start. */
  loaderLba: number;
  copyA: Uint8Array;
  /** The stock loader: Copy B, never written. */
  stock: Uint8Array;
  /** The temporary loader made from `stock`. */
  temporary: Uint8Array;
  state: CopyAState;
}

/**
 * Why the connect step couldn't read a panel, before it wrote anything. `android`: it was picked while it still runs
 * Android; `silent`: no answer in time; `garbled`: not the answer to what was asked;
 * `refused`: the Loader said no; `lost`: the connection broke; `warm`: the boot ROM doesn't take the loader for its RAM,
 * so one from an earlier try may still run there; `notPicked`: it reconnected and the person didn't pick it again.
 */
export type LoaderStopWhy = 'android' | 'silent' | 'garbled' | 'refused' | 'lost' | 'warm' | 'notPicked';

/** The connect step's reads stopped. The message is the USB error's own, which is `cause`. */
export class LoaderStopped extends Error {
  override name = 'LoaderStopped';
  /** The descriptor suggested MaskROM and we never got a successful chip reply. */
  readonly maskromHint: boolean;
  constructor(readonly why: LoaderStopWhy, message: string, options?: ErrorOptions & { maskromHint?: boolean }) {
    super(message, options);
    this.maskromHint = options?.maskromHint === true;
  }

  get possibleMaskrom(): boolean {
    return this.maskromHint && (this.why === 'silent' || this.why === 'lost');
  }
}

/** The panel came back after its restart and runs another loader than the one it should: nothing is read or written with it. */
export class LoaderNotStarted extends Error {
  override name = 'LoaderNotStarted';
}

/** Android's and Rockchip's usual partition names. With those in the frame's layout (`parts`, `names`), all that Kiln knows: any other could be a unit's own label. */
const USUAL_NAMES: ReadonlySet<string> = new Set(['uboot', 'trust', 'misc', 'resource', 'kernel', 'boot', 'recovery', 'backup', 'security', 'cache', 'system', 'metadata',
  'vendor', 'oem', 'odm', 'product', 'logo', 'frp', 'userdata', 'dtb', 'baseparameter']);

/** The table as an error, a report and the counts may show it: a name Kiln doesn't know is only `other1`, `other2`. */
function labeled(all: readonly GptPartition[], own: readonly string[]) {
  let others = 0;
  return all.slice(0, 40).map(({ name, startLba, sectors }) => ({ name: USUAL_NAMES.has(name) || own.includes(name) ? name : `other${++others}`, startLba, sectors }));
}

/** `4000 uboot+2000 trust+2000`: a start only where a partition doesn't follow the one before, so a whole table fits in an error's detail. */
export function partitionLine(partitions: readonly GptPartition[], own: readonly string[]): string {
  const all = labeled(partitions, own);
  return all.map((p, i) => {
    const before = i > 0 ? all[i - 1] : undefined;
    return `${before && before.startLba + before.sectors === p.startLba ? '' : `${p.startLba.toString(16)} `}${p.name}+${p.sectors.toString(16)}`;
  }).join(' ');
}

/**
 * The panel has another partition table than the frame's: nothing is read from its partitions or written. It may be another
 * version of the panel, or another panel with the same chip, so the message names the chip and the whole table: partition
 * names, starts and sizes.
 */
export class LayoutMismatch extends Error {
  override name = 'LayoutMismatch';
  /** One partition a line, for a report. */
  readonly table: string;
  /** `own`: the partition names the frame knows. */
  constructor(why: string, chip: string, partitions: readonly GptPartition[], own: readonly string[] = []) {
    const all = labeled(partitions, own);
    super(`${why}; nothing was changed. Chip ${chip || 'unknown'}, partitions in hex sectors: ${partitionLine(partitions, own)}`);
    this.table = [`Chip ${chip || 'unknown'}. Partitions (name, start, sectors, size):`,
      ...all.map((p) => `${p.name} 0x${p.startLba.toString(16)} ${p.sectors} (${Math.round(p.sectors / 204.8) / 10} MiB)`)].join('\n');
  }
}

function stoppedBy(e: unknown): LoaderStopWhy | undefined {
  if (e instanceof UsbTimeoutError) return 'silent';
  if (e instanceof CommandRefused) return 'refused';
  if (e instanceof UnexpectedAnswer) return 'garbled';
  if (e instanceof DOMException || (e instanceof Error && /^USB (?:read|write|control write \(0x[\da-f]+\)) (?:failed|short)/.test(e.message))) return 'lost';
  return undefined;
}

/**
 * Runs the connect step's reads and says why USB stopped them. What Kiln itself refuses (another chip, another layout)
 * stays as it is. The descriptor is a hint only for the initial chip query, never the reason for a failure.
 */
async function reading<T>(read: () => Promise<T>, maskromHint = false): Promise<T> {
  try { return await read(); } catch (e) {
    const why = stoppedBy(e);
    if (!why) throw e;
    throw new LoaderStopped(why, e instanceof Error ? e.message : String(e), { cause: e, maskromHint });
  }
}

/** The browser lists every Rockchip device, a panel in Android too. Refused before it is opened: its adb would get the reads. */
function inLoader(d: USBDevice): USBDevice {
  if (runsAndroid(d)) throw rememberUsb(new LoaderStopped('android', `the panel still runs Android (USB ID 2207:${d.productId.toString(16).padStart(4, '0')})`), d, 'pick');
  return d;
}
const pickLoader = async () => inLoader(await navigator.usb.requestDevice({ filters: rockUsbFilters() }));
/** The Loader this browser may already open, past any other panel that runs Android. */
const knownLoader = async () => (await navigator.usb.getDevices()).find((d) => isRockchip(d) && !runsAndroid(d));

/** The name the installer link gives Copy A of the loader partition: `<loader>_a`. */
export const copyAName = (l: RockUsbLayout) => `${l.loader.part}_a`;

const equal = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);
const firstDiff = (a: Uint8Array, b: Uint8Array) => a.findIndex((x, i) => x !== b[i]);
const mib = (n: number) => `${Math.round(n / 1048576)} MiB`;

function checkParts(gpt: Gpt, { parts, names = [] }: Pick<RockUsbLayout, 'parts' | 'names'>, chip: string): void {
  const own = [...Object.keys(parts), ...names];
  for (const [name, want] of Object.entries(parts)) {
    const p = findPartition(gpt.partitions, name);
    if (!p) throw new LayoutMismatch(`the partition table has no ${name}. This isn't the device Kiln expects`, chip, gpt.partitions, own);
    const badSize = want.minSectors ? p.sectors < want.sectors : p.sectors !== want.sectors;
    if (p.startLba !== want.startLba || badSize) {
      const exp = want.minSectors ? `at least ${want.sectors}` : `${want.sectors}`;
      throw new LayoutMismatch(`${name} is at LBA 0x${p.startLba.toString(16)}, ${p.sectors} sectors, not 0x${want.startLba.toString(16)}, ${exp}. This isn't the layout Kiln expects`, chip, gpt.partitions, own);
    }
  }
}

/** Throws unless the GPT has every partition the frame names, at exactly its start and size. Returns the line to log. */
export function checkRockUsbLayout(gpt: Gpt, l: RockUsbLayout, chip = ''): string {
  checkParts(gpt, l, chip);
  const loader = findPartition(gpt.partitions, l.loader.part);
  if (!loader || loader.bytes < 2 * l.loader.copyBytes) throw new Error(`the ${l.loader.part} partition can't hold two ${mib(l.loader.copyBytes)} copies; nothing was changed.`);
  return `partition layout OK (${Object.keys(l.parts).join(', ')})`;
}

/**
 * Copy A against the stock loader and the temporary one: stock, temporary, or partly the temporary one (each byte is
 * the one or the other, as a write that stopped leaves it). Anything else is refused: nobody can say what it is.
 */
export function copyAState(copyA: Uint8Array, stock: Uint8Array, temporary: Uint8Array): CopyAState {
  if (equal(copyA, stock)) return 'stock';
  if (equal(copyA, temporary)) return 'temporary';
  if (copyA.length === stock.length && copyA.every((x, i) => x === stock[i] || x === temporary[i])) return 'partly';
  throw new Error(`the loader's Copy A is neither the stock loader (its Copy B) nor Kiln's temporary one (first difference at byte 0x${firstDiff(copyA, stock).toString(16)}). Nothing was changed.`);
}

/** After read-back, a garbled reset reply calls for checking the restart, never another write. */
export async function restartAfterVerification(restart: Promise<void>, log: (line: string) => void): Promise<void> {
  try {
    await restart;
  } catch (e) {
    if (!(e instanceof MalformedResetStatus)) throw e;
    log(`The write was verified, but the restart wasn't confirmed (${e.message}). If the panel doesn't restart, turn the power off and on.`);
  }
}

/** The connect step's device: the RockUSB Loader the Connect click opened. Reads, then (`unlock`) writes Copy A. */
export class RockUsbLoader implements LoaderDevice {
  log: (line: string) => void = () => {};
  readonly dev: RockUsbDevice;
  /** What `read` found; the write uses it, so the two can't disagree. */
  found?: LoaderRead;

  /** True when Copy A already held Kiln's temporary loader (or a partial unlock) on arrival. */
  get hadTemporaryLoader(): boolean {
    return this.found !== undefined && this.found.state !== 'stock';
  }

  constructor(private readonly transport: RockUsbTransport) { this.dev = new RockUsbDevice(transport); }

  /** Read-only: the chip, the GPT and its layout, the whole loader partition, and Copy A's state. */
  async read(l: RockUsbLayout, make: MakeLoader): Promise<LoaderRead> {
    const { chip } = await reading(() => firstChipInfo(this.dev, this.log), this.transport.isMaskrom);
    this.found = await reading(() => readLoader(this.dev, l, make, chip));
    return this.found;
  }

  /**
   * Writes the temporary loader to Copy A (only the sectors that differ), reads Copy A back whole (the temporary
   * loader, byte for byte) and Copy B whole (still stock), then restarts into it. Skips the write when Copy A already
   * is the temporary loader (a run that stopped after it).
   */
  async unlock(l: RockUsbLayout, onProgress: (x: number) => void): Promise<void> {
    const f = this.found;
    if (!f) throw new Error('the loader was not read before the write. Nothing was written.');
    const name = copyAName(l);
    try {
      if (f.state === 'temporary') this.log(`${name}: already Kiln's temporary loader; not written again`);
      else {
        onProgress(0); // report flash phase before the very first write starts
        await writeChanged(this.dev, f.loaderLba, f.copyA, f.temporary, (x) => onProgress(0.8 * x));
        await this.check(l, f.temporary, 'the temporary loader');
        this.log(`${name} flashed and verified (the temporary loader); ${l.loader.part} Copy B read back: stock`);
      }
      onProgress(1);
      this.log('restarting into the temporary loader');
      await restartAfterVerification(this.dev.reset(0), this.log);
    } finally {
      await this.dev.close().catch(() => {});
    }
  }

  private async check(l: RockUsbLayout, want: Uint8Array, what: string) {
    const f = this.found!;
    const sectors = l.loader.copyBytes / SECTOR_SIZE;
    const a = await this.dev.readLba(f.loaderLba, sectors);
    if (!equal(a, want)) throw new Error(`Copy A read back differs from ${what} at byte 0x${firstDiff(a, want).toString(16)}. Copy B is still the stock loader: Try again.`);
    const b = await this.dev.readLba(f.loaderLba + sectors, sectors);
    if (!equal(b, f.stock)) throw new Error('Copy B changed, though Kiln never writes it. Stop here and keep the backup; nothing more was written.');
  }
}

/** The connect step's first command: a try that stopped before may have left its answers in the Loader. */
const firstChipInfo = (dev: RockUsbDevice, log: (line: string) => void) =>
  dev.readChipInfoFirst((bytes) => { log(`read away ${bytes} bytes of an earlier answer`); });

async function readLoader(dev: RockUsbDevice, l: RockUsbLayout, make: MakeLoader, chip: string): Promise<LoaderRead> {
  if (!l.chips.includes(chip)) throw new Error(`the chip says ${chip || 'nothing'}, not ${l.chips.join(' or ')}. This isn't the device Kiln expects; nothing was changed.`);
  const gptBytes = await dev.readLba(0, l.gptSectors);
  let gpt: Gpt;
  try { gpt = parseGpt(gptBytes); } catch (e) { throw new Error(`the partition table can't be read (${(e as Error).message}). Nothing was changed.`); }
  checkRockUsbLayout(gpt, l, chip);
  const loader = findPartition(gpt.partitions, l.loader.part)!;
  const sectors = l.loader.copyBytes / SECTOR_SIZE;
  const copyA = await dev.readLba(loader.startLba, sectors);
  const stock = await dev.readLba(loader.startLba + sectors, sectors);
  // the temporary loader comes from Copy B: a stock loader the frame's code can't patch (signed, damaged) stops here
  let temporary: Uint8Array;
  try { temporary = await make(stock); } catch (e) { throw new Error(`the stock loader (Copy B) can't take Kiln's temporary change: ${(e as Error).message}. Nothing was changed.`); }
  if (temporary.length !== stock.length) throw new Error('the temporary loader is not the size of a loader copy. Nothing was written.');
  return { chip, gpt, gptBytes, loaderLba: loader.startLba, copyA, stock, temporary, state: copyAState(copyA, stock, temporary) };
}

/** Writes the sectors of `want` that differ from `have` (runs of them, in order), each run read back. */
async function writeChanged(dev: RockUsbDevice, lba: number, have: Uint8Array, want: Uint8Array, onProgress: (x: number) => void) {
  const n = want.length / SECTOR_SIZE;
  const differs = (s: number) => !equal(have.subarray(s * SECTOR_SIZE, (s + 1) * SECTOR_SIZE), want.subarray(s * SECTOR_SIZE, (s + 1) * SECTOR_SIZE));
  const runs: [number, number][] = [];
  for (let s = 0; s < n; s++) {
    if (!differs(s)) continue;
    const last = runs.at(-1);
    if (last && last[1] === s) last[1] = s + 1; else runs.push([s, s + 1]);
  }
  const total = runs.reduce((t, [a, b]) => t + b - a, 0) || 1;
  let done = 0;
  for (const [a, b] of runs) {
    await dev.writeLbaAndVerify(lba + a, want.subarray(a * SECTOR_SIZE, b * SECTOR_SIZE));
    done += b - a;
    onProgress(done / total);
  }
}

// writeLbaAndVerify reports the final acknowledged write at exactly half of its total sectors.
// The first read may fail before reporting any bytes, so announce that transition here.
function partitionProgress(report: Parameters<InstallerLink['flashVerified']>[2]) {
  if (!report) return undefined;
  return (done: number, total: number) => {
    const sectors = total / 2;
    const bytes = sectors * SECTOR_SIZE;
    if (done <= sectors) report('write', done * SECTOR_SIZE, bytes);
    if (done >= sectors) report('verify', (done - sectors) * SECTOR_SIZE, bytes);
  };
}

/**
 * The install step's link: the device back in the temporary loader, answering fastboot's calls. Partitions by their GPT
 * name, plus `gpt` (the table, read-only), the loader partition (read-only: the stock loader, both copies, as Copy B
 * holds it) and `<loader>_a` (Copy A: reads give the stock copy, and a write must be exactly the stock copy).
 */
export class RockUsbInstaller implements InstallerLink {
  log: (line: string) => void = () => {};

  private constructor(readonly dev: RockUsbDevice, private readonly l: RockUsbLayout, private readonly found: LoaderRead) {}

  /**
   * Opens the device after the connect step's restart, read-only: the same chip and layout, Copy A the temporary loader
   * and Copy B stock, and the read wall gone (a read past it gives real bytes, not the fill). Refuses otherwise: the
   * backup it would take could hold the fill instead of the device's software.
   */
  static async open(transport: RockUsbTransport, l: RockUsbLayout, make: MakeLoader): Promise<RockUsbInstaller> {
    const dev = new RockUsbDevice(transport);
    const found = await readLoader(dev, l, make, (await dev.readChipInfo()).chip);
    if (found.state !== 'temporary') {
      throw new LoaderNotStarted(`the device didn't start Kiln's temporary loader (Copy A is ${found.state === 'stock' ? 'stock' : 'only partly written'}). Connect it again: the connect step writes it again.`);
    }
    const probe = await dev.readLba(l.readWall.lba, l.readWall.sectors);
    if (probe.every((x) => x === l.readWall.fill)) {
      throw new LoaderNotStarted(`reads past LBA ${l.readWall.lba} still come back filled (0x${l.readWall.fill.toString(16)}): the temporary loader isn't running. Nothing was read or written; connect it again.`);
    }
    return new RockUsbInstaller(dev, l, found);
  }

  private part(name: string): GptPartition {
    const p = findPartition(this.found.gpt.partitions, name);
    if (!p) throw new Error(`no partition ${name}`);
    return p;
  }

  async getvar(name: string): Promise<string> {
    if (name === 'chip') return this.found.chip;
    if (name === 'product') return `rockchip-${this.found.chip}`;
    return '';
  }

  async partitionSize(name: string): Promise<number> {
    if (name === 'gpt') return this.found.gptBytes.length;
    if (name === copyAName(this.l)) return this.l.loader.copyBytes;
    if (name === this.l.loader.part) return 2 * this.l.loader.copyBytes;
    return this.part(name).bytes;
  }

  async readPartition(name: string, onProgress?: (done: number, total: number) => void): Promise<Uint8Array> {
    const done = (d: Uint8Array) => { onProgress?.(d.length, d.length); return d.slice(); };
    if (name === 'gpt') return done(this.found.gptBytes);
    // the stock loader, as Copy B holds it: Copy A is the temporary loader while this link is open
    if (name === copyAName(this.l)) return done(this.found.stock);
    if (name === this.l.loader.part) {
      const both = new Uint8Array(2 * this.l.loader.copyBytes);
      both.set(this.found.stock, 0);
      both.set(this.found.stock, this.l.loader.copyBytes);
      return done(both);
    }
    const p = this.part(name);
    return this.dev.readLba(p.startLba, p.sectors, onProgress && ((d) => onProgress(d * SECTOR_SIZE, p.bytes)));
  }

  async flashVerified(name: string, data: Uint8Array, onProgress?: (phase: 'write' | 'verify', done: number, total: number) => void): Promise<void> {
    if (name === copyAName(this.l)) return this.restoreCopyA(data, onProgress);
    if (!this.l.writable.includes(name)) throw new Error(`Kiln doesn't write ${name} on this device. Nothing was written.`);
    const p = this.part(name);
    const loader = this.part(this.l.loader.part);
    if (p.startLba < loader.startLba + loader.sectors && loader.startLba < p.startLba + p.sectors) {
      throw new Error(`${name} overlaps the ${this.l.loader.part} partition, which holds the stock loader in Copy B. Nothing was written.`);
    }
    if (data.length > p.bytes) throw new Error(`${name} is ${data.length} bytes, more than its ${p.bytes}-byte partition. Nothing was written.`);
    // the whole partition, so the read-back covers every byte of it
    const whole = new Uint8Array(p.bytes);
    whole.set(data);
    await this.dev.writeLbaAndVerify(p.startLba, whole, partitionProgress(onProgress));
  }

  /** Copy A back to stock: only bytes equal to Copy B, the changed sectors written, Copy A and Copy B read back whole. */
  private async restoreCopyA(data: Uint8Array, onProgress?: (phase: 'write' | 'verify', done: number, total: number) => void) {
    const f = this.found;
    if (!equal(data, f.stock)) throw new Error('that loader copy is not the stock loader this device holds in Copy B. Nothing was written.');
    const sectors = this.l.loader.copyBytes / SECTOR_SIZE;
    const now = await this.dev.readLba(f.loaderLba, sectors);
    await writeChanged(this.dev, f.loaderLba, now, data, (x) => onProgress?.('write', x * data.length, data.length));
    onProgress?.('verify', 0, data.length);
    const a = await this.dev.readLba(f.loaderLba, sectors);
    if (!equal(a, data)) throw new Error(`Copy A read back differs from the stock loader at byte 0x${firstDiff(a, data).toString(16)}. Copy B is still stock: Try again.`);
    const b = await this.dev.readLba(f.loaderLba + sectors, sectors);
    if (!equal(b, f.stock)) throw new Error('Copy B changed, though Kiln never writes it. Stop here and keep the backup.');
    onProgress?.('verify', data.length, data.length);
    this.log(`${this.l.loader.part} Copy B read back: stock`);
  }

  /** A normal restart: with Copy A stock again, into the device's own software. */
  async reboot(): Promise<void> {
    try {
      await this.dev.reset(0);
    } finally {
      await this.dev.close().catch(() => {});
    }
  }

  close(): Promise<void> {
    return this.dev.close();
  }
}

/**
 * A RockUSB frame's USB for the wizard (FrameCode `usb`), over WebUSB: the Connect click's Loader, and the same device
 * after its restart into the temporary loader, found again without a click when this browser may already open it.
 */
export function webRockUsb(l: RockUsbLayout, make: MakeLoader): FrameUsb {
  const installer = (d: USBDevice) => openingUsb(d, async () => {
    const t = await openWebUsbRockUsb(d);
    try { return await RockUsbInstaller.open(t, l, make); } catch (e) { await t.close().catch(() => {}); throw e; }
  });
  return {
    async requestLoader(beforeOpen?: () => Promise<void>) {
      const d = await pickLoader();
      await beforeOpen?.();
      return openingUsb(d, async () => new RockUsbLoader(await openWebUsbRockUsb(d)));
    },
    async knownInstaller() {
      const d = await knownLoader();
      return d ? installer(d) : undefined;
    },
    requestInstaller: async () => installer(await pickLoader()),
  };
}

/**
 * Layout for Rockchip panels whose stock U-Boot RockUSB Loader has NO 32 MiB read wall:
 * MaskROM boots unmodified DDR + usbplug in RAM and hands off via ResetDevice(6) straight into stock U-Boot Loader,
 * so U-Boot is never patched or written.
 */
export interface RockUsbDirectLayout {
  /** Chip ids accepted in stock U-Boot Loader (readChipInfo). */
  chips: readonly string[];
  /** How many sectors from LBA 0 hold the GPT and its entries. */
  gptSectors: number;
  /** Partitions that must match start LBA and sector count before anything is read or written. */
  parts: Readonly<Record<string, { startLba: number; sectors: number; minSectors?: boolean }>>;
  /** Probe LBA past 32 MiB to confirm the read wall is absent before taking backups. */
  readWall: { lba: number; sectors: number; fill: number };
  /** Other partition names on these panels, which an error may show. */
  names?: readonly string[];
  /** Partitions Kiln is allowed to write (e.g. ['boot']). */
  writable: readonly string[];
}

export function checkRockUsbDirectLayout(gpt: Gpt, l: RockUsbDirectLayout, chip = ''): string {
  checkParts(gpt, l, chip);
  return `partition layout OK (${Object.keys(l.parts).join(', ')})`;
}

/** ResetDevice subcode 6: unmodified Rockchip usbplug writes 0x5242c301 (BOOT_LOADER) and reboots into stock U-Boot Loader. */
export const USBPLUG_RESET_TO_LOADER = 6;

/** What the connect step needs of the browser once usbplug runs in the panel's RAM, which brings up USB of its own. */
export interface MaskromReturn {
  /** The browser's list, in the person's click: the panel, picked again after it reconnected. Once `wanted` says no, a late one is closed and forgotten. */
  request(wanted: () => boolean): Promise<RockUsbTransport>;
  /** Right before the restart into the stock Loader: notes which other devices are there, so none of them is taken for it. */
  restarting(): Promise<void>;
}

type AskToPick = <T>(kind: 'reconnect', action: () => Promise<T>, signal: AbortSignal) => Promise<T>;

/**
 * Connect-step loader for MaskROM-entry Rockchip devices:
 * - In MaskROM (bcdUSB bit 0 == 0): uploads unmodified DDR + usbplug into RAM, waits for usbplug, and sends ResetDevice(6)
 *   to enter stock U-Boot Loader with zero flash writes. usbplug runs its own USB, so the panel may reconnect as it
 *   starts. Nothing says which device on USB it is then, so the person picks it again: Kiln never does.
 * - Already in stock U-Boot Loader (e.g. via `adb reboot loader` on Undo): verifies chip and GPT and proceeds directly.
 */
export class RockUsbMaskromLoader implements LoaderDevice {
  log: (line: string) => void = () => {};
  dev: RockUsbDevice;

  constructor(
    public transport: RockUsbTransport,
    private readonly sleep: (ms: number) => Promise<void> = (ms) => new Promise((r) => setTimeout(r, ms)),
    private readonly browser?: MaskromReturn,
  ) {
    this.dev = new RockUsbDevice(transport);
  }

  get inMaskrom(): boolean {
    return this.transport.isMaskrom === true;
  }

  /** Ends the handoff too, wherever it is: a question goes, a panel picked too late is closed, and no restart is sent. */
  close(): Promise<void> {
    this.ended.abort();
    return this.dev.close();
  }
  private readonly ended = new AbortController();

  async check(l: RockUsbDirectLayout): Promise<string> {
    if (this.inMaskrom) {
      return 'Rockchip MaskROM ready (will load unmodified RAM usbplug and restart into stock U-Boot Loader; zero flash writes)';
    }
    return reading(() => this.checkLoader(l));
  }

  private async checkLoader(l: RockUsbDirectLayout): Promise<string> {
    const { chip } = await firstChipInfo(this.dev, this.log);
    if (!l.chips.includes(chip)) {
      throw new Error(`the chip says ${chip || 'nothing'}, not ${l.chips.join(' or ')}. This isn't the device Kiln expects; nothing was changed.`);
    }
    const gptBytes = await this.dev.readLba(0, l.gptSectors);
    let gpt: Gpt;
    try { gpt = parseGpt(gptBytes); } catch (e) {
      throw new Error(`the partition table can't be read (${(e as Error).message}). Nothing was changed.`);
    }
    checkRockUsbDirectLayout(gpt, l, chip);
    return `chip ${chip}; already in stock U-Boot Loader (${gpt.partitions.length} partitions, layout OK)`;
  }

  async handoff(ddr: Uint8Array, usbplug: Uint8Array, onProgress: (x: number) => void, ask?: AskToPick): Promise<void> {
    try {
      if (!this.inMaskrom) {
        onProgress(1);
        this.log('already in stock U-Boot Loader; skipping MaskROM RAM handoff');
        return;
      }
      onProgress(0);
      const first = { sent: false };
      try {
        await reading(() => downloadMaskromBoot(this.transport, ddr, usbplug, {
          sleep: this.sleep,
          onProgress: (p) => { first.sent = true; onProgress(0.8 * p); },
        }));
      } catch (e) {
        // the boot ROM of a panel that was just switched on takes this. What runs there instead is unknown: send it nothing
        if (!first.sent && e instanceof LoaderStopped && e.cause instanceof ControlStalled) throw new LoaderStopped('warm', e.message, { cause: e.cause });
        throw e;
      }
      this.log('DDR and usbplug downloaded to RAM');
      await this.sleep(1_500);
      this.ended.signal.throwIfAborted();
      try {
        await reading(() => this.dev.testUnitReady());
      } catch (e) {
        if (!(e instanceof LoaderStopped && e.cause instanceof DOMException && this.browser && ask)) throw e;
        await this.pickAgain(this.browser, ask);
      }
      onProgress(0.95);
      await this.browser?.restarting();
      this.ended.signal.throwIfAborted();
      await this.dev.reset(USBPLUG_RESET_TO_LOADER);
      onProgress(1);
      this.log('restarting from RAM usbplug into stock U-Boot Loader');
    } finally {
      await this.dev.close().catch(() => {});
    }
  }

  /** The connection ended as usbplug started. The person picks the panel again, or the handoff ends here. */
  private async pickAgain(browser: MaskromReturn, ask: AskToPick): Promise<void> {
    const { signal } = this.ended;
    await this.dev.close().catch(() => {});
    this.log('the panel reconnected over USB; waiting for it to be picked again');
    let waiting = true;
    const pick = () => browser.request(() => waiting && !signal.aborted);
    const stopped = new Promise<never>((_, reject) => { signal.addEventListener('abort', () => { reject(signal.reason as Error); }, { once: true }); });
    try {
      signal.throwIfAborted();
      this.transport = await Promise.race([ask('reconnect', pick, signal), stopped]);
    } finally { waiting = false; }
    this.dev = new RockUsbDevice(this.transport);
    // usbplug still looks like the boot ROM. One in its own Loader is another panel, or something restarted it
    if (!this.inMaskrom) throw new LoaderStopped('notPicked', 'the device picked after the reconnect is in its own Loader already');
    await reading(() => this.dev.testUnitReady());
  }
}

/**
 * Direct RockUSB installer for stock U-Boot Loaders without a 32 MiB read wall: reads and backs up any partition and
 * writes only `writable` partitions, read-back verified whole, without ever touching U-Boot.
 */
export class RockUsbDirectInstaller implements InstallerLink {
  log: (line: string) => void = () => {};

  private constructor(
    readonly dev: RockUsbDevice,
    private readonly l: RockUsbDirectLayout,
    private readonly chip: string,
    private readonly gpt: Gpt,
    private readonly gptBytes: Uint8Array,
  ) {}

  static async open(transport: RockUsbTransport, l: RockUsbDirectLayout): Promise<RockUsbDirectInstaller> {
    if (transport.isMaskrom) {
      throw new LoaderNotStarted('the panel is still in MaskROM instead of stock U-Boot Loader. Release the recovery bridge and connect again.');
    }
    const dev = new RockUsbDevice(transport);
    const { chip } = await dev.readChipInfo();
    if (!l.chips.includes(chip)) {
      throw new Error(`the chip says ${chip || 'nothing'}, not ${l.chips.join(' or ')}. This isn't the device Kiln expects; nothing was changed.`);
    }
    const gptBytes = await dev.readLba(0, l.gptSectors);
    let gpt: Gpt;
    try { gpt = parseGpt(gptBytes); } catch (e) {
      throw new Error(`the partition table can't be read (${(e as Error).message}). Nothing was changed.`);
    }
    checkRockUsbDirectLayout(gpt, l, chip);
    const probe = await dev.readLba(l.readWall.lba, l.readWall.sectors);
    if (probe.every((x) => x === l.readWall.fill)) {
      throw new LoaderNotStarted(`reads past LBA ${l.readWall.lba} came back filled (0x${l.readWall.fill.toString(16)}): stock U-Boot Loader is not running. Nothing was read or written.`);
    }
    return new RockUsbDirectInstaller(dev, l, chip, gpt, gptBytes);
  }

  private part(name: string): GptPartition {
    const p = findPartition(this.gpt.partitions, name);
    if (!p) throw new Error(`no partition ${name}`);
    return p;
  }

  async getvar(name: string): Promise<string> {
    if (name === 'chip') return this.chip;
    if (name === 'product') return `rockchip-${this.chip}`;
    return '';
  }

  async partitionSize(name: string): Promise<number> {
    if (name === 'gpt') return this.gptBytes.length;
    return this.part(name).bytes;
  }

  async readPartition(name: string, onProgress?: (done: number, total: number) => void): Promise<Uint8Array> {
    if (name === 'gpt') {
      onProgress?.(this.gptBytes.length, this.gptBytes.length);
      return this.gptBytes.slice();
    }
    const p = this.part(name);
    return this.dev.readLba(p.startLba, p.sectors, onProgress && ((d) => onProgress(d * SECTOR_SIZE, p.bytes)));
  }

  async flashVerified(name: string, data: Uint8Array, onProgress?: (phase: 'write' | 'verify', done: number, total: number) => void): Promise<void> {
    if (!this.l.writable.includes(name)) throw new Error(`Kiln doesn't write ${name} on this device. Nothing was written.`);
    const p = this.part(name);
    if (data.length > p.bytes) throw new Error(`${name} is ${data.length} bytes, more than its ${p.bytes}-byte partition. Nothing was written.`);
    const whole = new Uint8Array(p.bytes);
    whole.set(data);
    await this.dev.writeLbaAndVerify(p.startLba, whole, partitionProgress(onProgress));
  }

  async reboot(): Promise<void> {
    try {
      await this.dev.reset(0);
    } finally {
      await this.dev.close().catch(() => {});
    }
  }

  close(): Promise<void> {
    return this.dev.close();
  }
}

/** One Connect and what follows it, until the next. Nothing of an earlier one can reach it: each has its own. */
interface Attempt {
  /** The panel the person picked, as it is on USB now. Gone once it restarts. */
  picked?: USBDevice;
  /** What else this browser saw right before that restart. `unknown`: there was none, or the browser couldn't say, so the person picks. */
  beside: readonly USBDevice[] | 'unknown';
  /** Kiln's own look and the person's pick take turns, and the first link is the only one: closing a second would end both. */
  turn: Promise<unknown>;
  /** It has its link, or it ended: whatever still comes is closed. */
  over: boolean;
}

export function webRockUsbMaskrom(l: RockUsbDirectLayout): FrameUsb {
  const begin = (picked?: USBDevice): Attempt => ({ picked, beside: 'unknown', turn: Promise.resolve(), over: false });
  let now = begin();
  /**
   * Until the last reader has closed its connection. Whatever opens the panel waits for it: both would be the same connection,
   * which the reader's end would close.
   */
  let reading: Promise<void> = Promise.resolve();
  const installer = (mine: Attempt, d: USBDevice) => {
    const wanted = () => { if (mine.over) throw new LoaderStopped('notPicked', 'this try had ended already'); };
    const run = mine.turn.then(() => reading).then(() => openingUsb(d, async () => {
      wanted();
      const t = await openWebUsbRockUsb(d);
      try {
        const link = await RockUsbDirectInstaller.open(t, l);
        wanted();
        mine.over = true;
        return link;
      } catch (e) { await t.close().catch(() => {}); throw e; }
    }));
    mine.turn = run.catch(() => {});
    return run;
  };
  return {
    async requestLoader(beforeOpen?: () => Promise<void>) {
      now.over = true;
      const d = await pickLoader();
      await beforeOpen?.();
      const mine = now = begin(d);
      await reading;
      return openingUsb(d, async () => new RockUsbMaskromLoader(await openWebUsbRockUsb(d), undefined, {
        request: async (wanted) => {
          const late = () => new LoaderStopped('notPicked', 'the panel was picked after this try had ended');
          const again = inLoader(await navigator.usb.requestDevice({ filters: [{ vendorId: d.vendorId, productId: d.productId }] }));
          if (!wanted()) throw late();
          const link = await openingUsb(again, () => openWebUsbRockUsb(again));
          if (!wanted()) { await link.close().catch(() => {}); throw late(); }
          mine.picked = again;
          return link;
        },
        restarting: async () => {
          try { mine.beside = (await navigator.usb.getDevices()).filter((x) => x !== mine.picked); } catch { mine.beside = 'unknown'; }
        },
      }));
    },
    async knownInstaller() {
      const mine = now;
      const here = (await navigator.usb.getDevices()).filter((d) => isRockchip(d) && !runsAndroid(d));
      if (mine.picked && here.includes(mine.picked)) return installer(mine, mine.picked); // it was in its Loader already
      // after the restart it is a new device: the only one there, and none that waited beside it
      const [d, ...more] = here;
      return d && !more.length && mine.beside !== 'unknown' && !mine.beside.includes(d) ? installer(mine, d) : undefined;
    },
    async requestReader(looks, signal) {
      const d = await pickLoader();
      const before = reading;
      let over = () => {};
      reading = new Promise<void>((done) => { over = done; });
      await before;
      try {
        signal?.throwIfAborted();
        return await openingUsb(d, async () => {
          const t = await openWebUsbRockUsb(d);
          try {
            const reader = await openPanelReader(t, l, looks, signal);
            // at the reader's own end: the transport is also closed and opened again on the way (drain)
            return Object.create(reader, { close: { value: () => reader.close().finally(over) } }) as PanelReader;
          } catch (e) { await t.close().catch(() => {}); throw e; }
        });
      } catch (e) { over(); throw e; }
    },
    async requestInstaller() {
      const mine = now;
      try { return await installer(mine, await pickLoader()); } catch (e) {
        if (e instanceof LayoutMismatch) mine.over = true; // the flow ends there (InstallFlow): what is still looking opens nothing
        throw e;
      }
    },
  };
}
