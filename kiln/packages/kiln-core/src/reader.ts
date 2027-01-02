// A panel that Kiln only looks at: its chip, its partition table, and its sectors. For a version Kiln doesn't know yet. It
// goes through rockusb's ReadOnlyRockUsb, so nothing built on it can write, erase or restart the panel, and a frame says
// beforehand which partitions may be looked into, and how far (`Looks`): the others can hold keys, serials or personal data.
import { ReadOnlyRockUsb, RockUsbDevice, SECTOR_SIZE, findPartition, parseGpt, type GptPartition, type RockUsbTransport } from '@glassworks/rockusb';
import { LoaderStopped, partitionLine, type RockUsbDirectLayout } from './rockusb';

/** How many bytes from its start may be read of each partition. One that isn't named is never read. */
export type Looks = Readonly<Record<string, number>>;

export interface PanelReader {
  readonly chip: string;
  /** The flash's size in sectors, as the Loader says it. */
  readonly sectors: number;
  /** The first sectors, which hold the partition table. They stay on this computer: a table has identifiers of its own. */
  readonly gpt: Uint8Array;
  /** The partition table as a report may show it. */
  readonly table: string;
  /** How much was read so far. */
  readonly bytesRead: number;
  /** The partition's size in bytes; undefined when there is none. */
  size(part: string): number | undefined;
  /** Throws for a partition, or a place in it, that `looks` doesn't name. */
  read(part: string, offset: number, length: number, onProgress?: (bytes: number) => void): Promise<Uint8Array>;
  close(): Promise<void>;
}

/** 64 KiB, so a stop doesn't wait for a whole partition. */
const PIECE = 128;

export async function openPanelReader(transport: RockUsbTransport, l: Pick<RockUsbDirectLayout, 'chips' | 'gptSectors' | 'names' | 'parts'>, looks: Looks, signal?: AbortSignal): Promise<PanelReader> {
  if (transport.isMaskrom) throw new LoaderStopped('warm', 'this panel waits in its boot ROM, not in its Loader: nothing was sent to it');
  const dev = new RockUsbDevice(new ReadOnlyRockUsb(transport));
  const { chip } = await dev.readChipInfoFirst(); // a try that stopped before may have left its answers in the Loader
  if (!l.chips.includes(chip)) throw new Error(`the chip says ${chip || 'nothing'}, not ${l.chips.join(' or ')}`);
  const sectors = await dev.readFlashInfo().then((f) => f.totalSectors, () => 0);
  const gpt = await dev.readLba(0, l.gptSectors);
  const { partitions }: { partitions: GptPartition[] } = parseGpt(gpt);
  const own = [...Object.keys(l.parts), ...l.names ?? []];
  let bytesRead = gpt.length;
  return {
    chip, sectors, gpt, table: partitionLine(partitions, own),
    get bytesRead() { return bytesRead; },
    size: (part) => findPartition(partitions, part)?.bytes,
    async read(part, offset, length, onProgress) {
      const p = findPartition(partitions, part);
      const most = Object.hasOwn(looks, part) ? looks[part] ?? 0 : 0;
      if (!p) throw new Error(`there is no ${part} partition`);
      if (!Number.isSafeInteger(offset) || !Number.isSafeInteger(length) || offset < 0 || length < 0 || offset + length > Math.min(p.bytes, most)) throw new Error(`${part} isn't read there`);
      const first = Math.floor(offset / SECTOR_SIZE), end = Math.ceil((offset + length) / SECTOR_SIZE);
      const out = new Uint8Array((end - first) * SECTOR_SIZE);
      for (let at = first; at < end; at += PIECE) {
        signal?.throwIfAborted();
        const piece = await dev.readLba(p.startLba + at, Math.min(PIECE, end - at));
        out.set(piece, (at - first) * SECTOR_SIZE);
        bytesRead += piece.length;
        onProgress?.(Math.min(length, (at - first) * SECTOR_SIZE + piece.length));
      }
      const skip = offset - first * SECTOR_SIZE;
      return out.subarray(skip, skip + length);
    },
    close: () => dev.close(),
  };
}

/** What a check of an unknown version found. */
export interface VersionFacts {
  /** The report's text. */
  text: string;
  /** The stock boot image and the partition table, when both reads of it were the same. They only go to the person's own computer. */
  backup?: { boot: Uint8Array; gpt: Uint8Array };
  /** The panel's startup software was changed before, so it isn't the version's own: nothing to keep as a way back. */
  changed?: boolean;
}
export type CheckStage = 'boot' | 'again' | 'try' | 'system';
/** A frame's read-only check of a version it doesn't know (FrameCode `versionCheck`). */
export interface VersionCheck {
  looks: Looks;
  /** Only rejects when it was stopped. Whatever can't be read is said in the text. `patch`: the recipe's own boot change, in memory. */
  run(panel: PanelReader, o: {
    patch: (backup: ReadonlyMap<string, Uint8Array>, branding: boolean) => Promise<Uint8Array>;
    /** How this connection was made, for the report. */
    connected?: string;
    onProgress?: (stage: CheckStage, fraction: number) => void;
    signal?: AbortSignal;
  }): Promise<VersionFacts>;
}
