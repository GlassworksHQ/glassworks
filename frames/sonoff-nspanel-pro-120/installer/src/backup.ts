// Read-only bring-up. The caller owns the USB session. No Loader transitions, writes or restarts.
import {
  BackupRefused, backupFile, backupId, backupZip, checkRockUsbLayout, copyAName, readBackupZip, sha256Hex,
  type BackupFile, type BackupMeta, type RockUsbLayout,
} from '@glassworks/kiln-core';
import { parseGpt, SECTOR_SIZE, type RockUsbDevice } from '@glassworks/rockusb';
import { LAYOUT, STOCK_SHA256, TOTAL_SECTORS } from './stock';

type Reader = Pick<RockUsbDevice, 'readChipInfo' | 'readFlashInfo' | 'readLba'>;
type Part = keyof typeof STOCK_SHA256;
const prefix = 'nspanel-pro-120-backup';

async function stockFile(part: Part, data: Uint8Array): Promise<BackupFile> {
  if (data.length !== LAYOUT.parts[part].sectors * SECTOR_SIZE) throw new BackupRefused(`Short read of ${part}.`);
  const file = await backupFile(part, data);
  if (file.sha256 !== STOCK_SHA256[part]) throw new BackupRefused(`${part} does not match stock 3.7.0.`);
  return file;
}

async function readTwice(dev: Reader, part: Part): Promise<BackupFile> {
  const { startLba, sectors } = LAYOUT.parts[part];
  const file = await stockFile(part, await dev.readLba(startLba, sectors));
  const second = await dev.readLba(startLba, sectors);
  if (await sha256Hex(second) !== file.sha256) throw new BackupRefused(`The two reads of ${part} disagree.`);
  return file;
}

function checkGpt(data: Uint8Array, layout: RockUsbLayout = LAYOUT): void {
  const gpt = parseGpt(data);
  if (gpt.partitions.length !== Object.keys(layout.parts).length) throw new BackupRefused('Unexpected partition count.');
  checkRockUsbLayout(gpt, layout);
}

interface StockBackup { kind: 'backup'; meta: BackupMeta; zip: Blob }
export type StockCheck = { kind: 'boot-unreadable' } | StockBackup;

/**
 * The stock Loader can identify the board but normally masks boot. Report that state without
 * claiming an installable device or producing an incomplete backup. Only stock firmware leaves
 * the reader, never the GPT (it contains disk and partition identifiers).
 */
export async function checkStock(dev: Reader): Promise<StockCheck> {
  const { chip } = await dev.readChipInfo();
  if (chip !== LAYOUT.chips[0]) throw new BackupRefused('Expected an RK3326 panel.');
  const { totalSectors } = await dev.readFlashInfo();
  if (totalSectors !== TOTAL_SECTORS) throw new BackupRefused('Unexpected eMMC capacity.');
  checkGpt(await dev.readLba(0, LAYOUT.gptSectors));

  const uboot = await readTwice(dev, 'uboot');
  const probe = await dev.readLba(LAYOUT.parts.boot.startLba, 1);
  if (probe.length !== SECTOR_SIZE) throw new BackupRefused('Short read of the boot header.');
  if (probe.every((b) => b === LAYOUT.readWall.fill)) return { kind: 'boot-unreadable' };

  return archive(uboot, await readTwice(dev, 'boot'));
}

/**
 * Import the two raw captures described in the bench log, after their independent read checks.
 * The full capture was taken before the loader was restored, so only the earlier capture can
 * supply stock U-Boot. Use bounded File slices so the whole eMMC never enters browser memory.
 */
export async function importStockCaptures(original: Blob, full: Blob): Promise<StockBackup> {
  if (original.size !== LAYOUT.readWall.lba * SECTOR_SIZE || full.size !== TOTAL_SECTORS * SECTOR_SIZE) {
    throw new BackupRefused('Expected the original 32 MiB capture and the full raw eMMC image.');
  }
  const table = async (file: Blob) => new Uint8Array(await file.slice(0, LAYOUT.gptSectors * SECTOR_SIZE).arrayBuffer());
  const early = await table(original);
  checkGpt(early);
  const later = await table(full);
  if (early.length !== later.length || early.some((b, i) => b !== later[i])) {
    throw new BackupRefused('These captures have different partition tables.');
  }
  const read = async (file: Blob, part: Part) => {
    const { startLba, sectors } = LAYOUT.parts[part];
    const slice = file.slice(startLba * SECTOR_SIZE, (startLba + sectors) * SECTOR_SIZE);
    return stockFile(part, new Uint8Array(await slice.arrayBuffer()));
  };
  return archive(await read(original, 'uboot'), await read(full, 'boot'));
}

function archive(uboot: BackupFile, boot: BackupFile): StockBackup {
  const files = [uboot, boot];
  const now = new Date();
  const meta: BackupMeta = {
    id: backupId(prefix, now), created: now.toISOString(), bootWasPatched: false,
    files: files.map(({ part, data, sha256 }) => ({ part, size: data.length, sha256 })),
  };
  return { kind: 'backup', meta, zip: backupZip(meta, files) };
}

/** Verify both originals independently of the zip's own checksums. This does not authorize a write. */
export async function verifyStockBackup(zip: Blob): Promise<void> {
  // Kiln's reader buffers the entire zip. Reject a full eMMC capture selected by accident.
  const payload = (LAYOUT.parts.uboot.sectors + LAYOUT.parts.boot.sectors) * SECTOR_SIZE;
  if (zip.size > payload + 64 * 1024) throw new BackupRefused('Too large for a two-partition Kiln backup.');
  await verifyOriginals(await readBackupZip(zip));
}

async function verifyOriginals({ id, files }: Awaited<ReturnType<typeof readBackupZip>>) {
  if (!id.startsWith(prefix + '-') || files.size !== 2) throw new BackupRefused('Expected an NSPanel Pro 120 backup.');
  for (const [part, hash] of Object.entries(STOCK_SHA256)) {
    const data = files.get(part);
    if (!data || await sha256Hex(data) !== hash) throw new BackupRefused(`Missing or non-stock ${part} image.`);
  }
}

/** The bench archive has both original partitions but no separate Copy A. Only derive it for the
 * exact independently verified originals. Modern backups already carry Copy A and must agree. */
export async function readUndoBackup(zip: Blob, layout: RockUsbLayout = LAYOUT) {
  const name = copyAName(layout);
  const size = layout.loader.copyBytes;
  const sizes = new Map([
    ['gpt', layout.gptSectors * SECTOR_SIZE], [name, size], ['uboot', 2 * size],
    ...['boot', 'recovery', 'misc'].map(p => [p, layout.parts[p]!.sectors * SECTOR_SIZE] as const),
  ]);
  const limit = [...sizes.values()].reduce((a, b) => a + b) + 64 * 1024;
  if (zip.size > limit) throw new BackupRefused('Too large for an NSPanel Pro 120 backup.');
  const backup = await readBackupZip(zip);
  const { files, id } = backup;
  if (!id.startsWith(prefix + '-')) throw new BackupRefused('Expected an NSPanel Pro 120 backup.');
  const legacy = files.size === 2;
  if (legacy) await verifyOriginals(backup);
  else {
    if (files.size !== sizes.size || [...sizes].some(([part, n]) => files.get(part)?.length !== n))
      throw new BackupRefused('Incomplete NSPanel Pro 120 backup or incorrect partition sizes.');
    checkGpt(files.get('gpt')!, layout);
  }
  const loader = files.get('uboot')!;
  const a = legacy ? loader.slice(0, size) : files.get(name)!;
  if (loader.length !== 2 * size || !a.every((byte, i) => byte === loader[i] && byte === loader[i + size]))
    throw new BackupRefused('The saved loader copies disagree.');
  if (legacy) files.set(name, a);
  return backup;
}
