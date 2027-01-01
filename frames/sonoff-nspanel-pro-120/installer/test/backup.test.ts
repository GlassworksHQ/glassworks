import { createHash } from 'node:crypto';
import { backupFile, backupZip, readBackupZip } from '@glassworks/kiln-core';
import { RockUsbDevice, SECTOR_SIZE } from '@glassworks/rockusb';
import { buildGpt, FakeRockUsbDevice } from '@glassworks/rockusb/fakes';
import { describe, expect, it, vi } from 'vitest';
import { checkStock, importStockCaptures, verifyStockBackup } from '../src';
import { readUndoBackup } from '../src/backup';
import { LAYOUT, TOTAL_SECTORS } from '../src/stock';

// Synthetic firmware only. Keep the real reader, GPT checks, partition lengths and zip format.
vi.mock('../src/stock', async (load) => {
  const stock = await load<typeof import('../src/stock')>();
  const sha = (size: number, fill: number) => createHash('sha256').update(Buffer.alloc(size, fill)).digest('hex');
  return { ...stock, STOCK_SHA256: { uboot: sha(4 << 20, 0x11), boot: sha(32 << 20, 0x22) } };
});

const parts = Object.entries(LAYOUT.parts).map(([name, p]) => ({ name, ...p }));
const gpt = buildGpt(parts);
const loader = new Uint8Array(4 << 20).fill(0x11);
const boot = new Uint8Array(32 << 20).fill(0x22);
const chip = new Uint8Array(16);
chip.set(new TextEncoder().encode('6233'));

function reader(table = gpt) {
  const dev = new RockUsbDevice(new FakeRockUsbDevice({ chipInfo: chip, totalSectors: TOTAL_SECTORS, gpt: table }));
  // Simulate only the allowed data reads. Unexpected access, including a read of userdata, fails.
  const read = dev.readLba.bind(dev);
  const readLba = vi.fn(async (lba: number, count: number) => {
    if (lba === 0 && count === 64) return read(lba, count);
    if (lba === 16384 && count === 8192) return loader;
    if (lba === 139264 && count === 1) return boot.subarray(0, SECTOR_SIZE);
    if (lba === 139264 && count === 65536) return boot;
    throw new Error('Unexpected read');
  });
  return { readLba, readChipInfo: () => dev.readChipInfo(), readFlashInfo: () => dev.readFlashInfo() };
}

describe('read-only Kiln preflight', () => {
  it('reads both partitions twice and archives only stock firmware', async () => {
    const dev = reader();
    const result = await checkStock(dev);
    if (result.kind !== 'backup') throw new Error('Expected a stock backup');
    expect(dev.readLba.mock.calls).toEqual([[0, 64], [16384, 8192], [16384, 8192], [139264, 1], [139264, 65536], [139264, 65536]]);
    expect(result.meta.files.map(f => f.part)).toEqual(['uboot', 'boot']);
    expect(result.meta.serial).toBeUndefined();
    await verifyStockBackup(result.zip);
    const undo = await readUndoBackup(result.zip);
    expect([...undo.files.keys()]).toEqual(['uboot', 'boot', 'uboot_a']);
    const copy = undo.files.get('uboot_a')!;
    expect(copy.length).toBe(LAYOUT.loader.copyBytes);
    expect(copy.every(byte => byte === 0x11)).toBe(true);
    const { files } = await readBackupZip(result.zip);
    expect([...files.keys()]).toEqual(['uboot', 'boot']);
  });

  it('reports the stock read limit without exporting a backup or issuing a reset', async () => {
    const fake = new FakeRockUsbDevice({ chipInfo: chip, totalSectors: TOTAL_SECTORS, gpt, ubootStockA: loader.slice(0, 2 << 20) });
    const dev = new RockUsbDevice(fake);
    const write = vi.spyOn(dev, 'writeLba');
    expect(await checkStock(dev)).toEqual({ kind: 'boot-unreadable' });
    expect(write).not.toHaveBeenCalled();
    expect(fake.resetLog).toEqual([]);
  });

  it('rejects a wrong chip or capacity before reading the table', async () => {
    const dev = reader();
    await expect(checkStock({ ...dev, readChipInfo: async () => ({ chip: '3566', raw: chip }) })).rejects.toThrow(/3326/);
    await expect(checkStock({ ...dev, readFlashInfo: async () => ({ ...await dev.readFlashInfo(), totalSectors: 70000 }) })).rejects.toThrow(/capacity/);
    expect(dev.readLba).not.toHaveBeenCalled();
  });

  it.each([
    buildGpt(parts.filter(p => p.name !== 'STSN')),
    buildGpt([...parts, parts[0]!]),
    buildGpt(parts.map(p => p.name === 'boot' ? { ...p, startLba: p.startLba + 1 } : p)),
    buildGpt(parts.map(p => p.name === 'stback' ? { ...p, sectors: p.sectors - 1 } : p)),
    gpt.slice().fill(0, 1024, 1040),
  ].map((table, i) => ({ table, i })))('rejects an unexpected partition table ($i) before any partition read', async ({ table }) => {
    const dev = reader(table);
    await expect(checkStock(dev)).rejects.toThrow();
    expect(dev.readLba.mock.calls).toEqual([[0, 64]]);
  });

  it('rejects a changed loader copy, even when the other is stock', async () => {
    const dev = reader();
    dev.readLba.mockResolvedValueOnce(gpt).mockResolvedValueOnce(loader.slice().fill(0, 0, 1));
    await expect(checkStock(dev)).rejects.toThrow(/uboot.*stock/);
    expect(dev.readLba).toHaveBeenCalledTimes(2);
  });

  it('accepts userdata lengths from both 7456 MB and 7296 MB Samsung eMMC variants (#2410)', async () => {
    const { checkRockUsbLayout } = await import('@glassworks/kiln-core');
    const { parseGpt } = await import('@glassworks/rockusb');
    for (const sectors of [7_288_768, 6_961_119]) {
      const table = parseGpt(buildGpt(parts.map(p => p.name === 'userdata' ? { ...p, sectors } : p)));
      expect(checkRockUsbLayout(table, LAYOUT)).toContain('partition layout OK');
    }
    const tooSmall = parseGpt(buildGpt(parts.map(p => p.name === 'userdata' ? { ...p, sectors: 1000 } : p)));
    expect(() => checkRockUsbLayout(tooSmall, LAYOUT)).toThrow(/userdata.*at least 4000000/);
    const shifted = parseGpt(buildGpt(parts.map(p => p.name === 'userdata' ? { ...p, startLba: p.startLba + 1, sectors: 6_961_119 } : p)));
    expect(() => checkRockUsbLayout(shifted, LAYOUT)).toThrow(/userdata is at LBA/);
  });

  it('verifies any structurally valid unsigned stock U-Boot without pinning a single firmware hash (#2410)', async () => {
    const { buildLoaderImage } = await import('@glassworks/rockusb/fakes');
    const { inspectLoaderImage } = await import('@glassworks/rockusb');
    const { checkStockLoader, isTemporaryLoader, STOCK_LOADER_SHA256, temporaryLoader } = await import('../src/uboot');
    const { copy } = await buildLoaderImage({ autoLoader: true });
    const { hash } = await inspectLoaderImage(copy);
    expect(hash).not.toBe(STOCK_LOADER_SHA256);
    // Default live loader accepts any valid unsigned LOADER image with 1 read-guard + 1 BOOT_LOADER branch
    const patched = await temporaryLoader(copy);
    expect(await isTemporaryLoader(patched)).toBe(true);
    // Refuses signed loaders, missing read-guard, and missing BOOT_LOADER branch
    const signed = (await buildLoaderImage({ autoLoader: true, signTag: 0x4e474953 })).copy;
    await expect(temporaryLoader(signed)).rejects.toThrow(/signed/i);
    const noAuto = (await buildLoaderImage({ autoLoader: false })).copy;
    await expect(temporaryLoader(noAuto)).rejects.toThrow(/BOOT_LOADER/);
    const noGuard = (await buildLoaderImage({ autoLoader: true, guards: 0 })).copy;
    await expect(temporaryLoader(noGuard)).rejects.toThrow(/read-guard/);
    // Optional explicit pin still works if passed
    await expect(checkStockLoader(copy, hash)).resolves.toBeUndefined();
    await expect(checkStockLoader(copy, STOCK_LOADER_SHA256)).rejects.toThrow(/not a pinned stock U-Boot/);
  });

  it('rejects disagreement on the second boot read', async () => {
    const dev = reader();
    dev.readLba.mockResolvedValueOnce(gpt).mockResolvedValueOnce(loader).mockResolvedValueOnce(loader)
      .mockResolvedValueOnce(boot.subarray(0, SECTOR_SIZE)).mockResolvedValueOnce(boot).mockResolvedValueOnce(boot.subarray(1));
    await expect(checkStock(dev)).rejects.toThrow(/disagree/);
  });

  it('propagates a USB disconnect without a partial backup', async () => {
    const dev = reader();
    dev.readLba.mockResolvedValueOnce(gpt).mockResolvedValueOnce(loader).mockRejectedValueOnce(new Error('Disconnected'));
    await expect(checkStock(dev)).rejects.toThrow('Disconnected');
  });

  it('refuses an eMMC image in the zip picker without allocating it', async () => {
    const full = capture(false);
    const load = vi.spyOn(full, 'arrayBuffer');
    await expect(verifyStockBackup(full)).rejects.toThrow(/Too large/);
    await expect(readUndoBackup(full)).rejects.toThrow(/Too large/);
    expect(load).not.toHaveBeenCalled();
  });

  it('refuses a self-consistent archive with non-stock bytes', async () => {
    const files = [await backupFile('uboot', loader), await backupFile('boot', new Uint8Array(10))];
    const zip = backupZip({ id: 'nspanel-pro-120-backup-20261211-000000', created: '', bootWasPatched: false, files: [] }, files);
    await expect(verifyStockBackup(zip)).rejects.toThrow(/non-stock boot/);
    await expect(readUndoBackup(zip)).rejects.toThrow(/non-stock boot/);
  });

  it('rejects unrelated, duplicate and incomplete archives before deriving a loader copy', async () => {
    const meta = { id: 'nspanel-pro-120-backup-20261211-000000', created: '', bootWasPatched: false, files: [] };
    const part = await backupFile('uboot', new Uint8Array(4));
    const known = { 's1-backup': 'Aqara S1 Plus', 'nspanel-pro-120-backup': 'SONOFF NSPanel Pro 120' };
    await expect(readUndoBackup(backupZip({ ...meta, id: 'other' }, [part])))
      .rejects.toThrow('Choose the ZIP Kiln saved for this device. Its name starts with nspanel-pro-120-backup, unless you renamed it.');
    await expect(readUndoBackup(backupZip({ ...meta, id: 's1-backup-20261211-000000' }, [part]), undefined, known))
      .rejects.toThrow('This backup is for Aqara S1 Plus. Choose the one Kiln saved for this device. Its name starts with nspanel-pro-120-backup, unless you renamed it.');
    await expect(readUndoBackup(backupZip({ ...meta, id: 'other-folder' }, [part]), undefined, known))
      .rejects.toThrow("This ZIP isn't a Kiln backup. Choose the one Kiln saved for this device. Its name starts with nspanel-pro-120-backup, unless you renamed it.");
    await expect(readUndoBackup(backupZip(meta, [part, part]))).rejects.toThrow(/Duplicate/);
    await expect(readUndoBackup(backupZip(meta, [part]))).rejects.toThrow(/Incomplete/);
  });
});

// Sparse Blob stand-in with only the readable ranges, never a 7.3 GiB allocation.
function capture(original: boolean, table = gpt): Blob {
  const blob = new Blob();
  Object.defineProperty(blob, 'size', { value: original ? 32 << 20 : 7_818_182_656 });
  vi.spyOn(blob, 'slice').mockImplementation((start, end) => {
    if (start === 0 && end === 32768) return new Blob([Uint8Array.from(table)]);
    if (original && start === 8 << 20 && end === 12 << 20) return new Blob([loader]);
    if (!original && start === 68 << 20 && end === 100 << 20) return new Blob([boot]);
    throw new Error('Unexpected slice');
  });
  return blob;
}

it('imports only the original U-Boot and full capture boot', async () => {
  const result = await importStockCaptures(capture(true), capture(false));
  await verifyStockBackup(result.zip);
});

it('refuses mismatched or reversed captures', async () => {
  await expect(importStockCaptures(capture(true), capture(false, buildGpt(parts.slice().reverse())))).rejects.toThrow(/different partition/);
  await expect(importStockCaptures(capture(false), capture(true))).rejects.toThrow(/original 32/);
});
