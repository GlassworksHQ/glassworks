// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// The page: connect to a Rockchip Loader over WebUSB, show what it is, and save the whole eMMC to a
// file, or read it again and only hash it, to check a saved copy. Read-only; see backup.ts.
/// <reference types="w3c-web-usb" />
import { RockUsbDevice, WebUsbRockUsb, rockUsbFilters, SECTOR_SIZE } from '../../../kiln/packages/rockusb/src/index.ts';
import { inspect, streamAll, WALL_LBA, type LoaderFacts, type StreamProgress } from './backup.ts';

const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const log = (msg: string) => {
  const el = $('log');
  el.textContent += `${new Date().toLocaleTimeString()}  ${msg}\n`;
  el.scrollTop = el.scrollHeight;
};
const mib = (sectors: number) => ((sectors * SECTOR_SIZE) / 1048576).toFixed(1);

let dev: RockUsbDevice | undefined;
let facts: LoaderFacts | undefined;
let busy = false;
let stopRequested = false;
let lastBackupHash: string | undefined;

function setBusy(b: boolean): void {
  busy = b;
  stopRequested = false;
  $<HTMLButtonElement>('connect').disabled = b;
  $<HTMLButtonElement>('backup').disabled = b || !facts || facts.readWall === true;
  $<HTMLButtonElement>('verify').disabled = b || !facts || facts.readWall === true;
  $<HTMLButtonElement>('low').disabled = b || !facts;
  $<HTMLButtonElement>('stop').disabled = !b;
}

function progress(label: string): (p: StreamProgress) => void {
  const started = performance.now();
  return ({ doneSectors, totalSectors }) => {
    const secs = (performance.now() - started) / 1000;
    const rate = (doneSectors * SECTOR_SIZE) / 1048576 / Math.max(secs, 0.001);
    const left = rate > 0 ? ((totalSectors - doneSectors) * SECTOR_SIZE) / 1048576 / rate : 0;
    $<HTMLProgressElement>('bar').value = doneSectors / totalSectors;
    $('status').textContent = `${label}: ${mib(doneSectors)} / ${mib(totalSectors)} MiB, ${rate.toFixed(1)} MiB/s, about ${Math.ceil(left / 60)} min left`;
  };
}

async function connect(): Promise<void> {
  setBusy(true);
  try {
    if (dev) { await dev.close().catch(() => {}); dev = undefined; }
    const usb = await navigator.usb.requestDevice({ filters: rockUsbFilters() });
    log(`Picked ${usb.productName ?? 'device'} (${usb.vendorId.toString(16).padStart(4, '0')}:${usb.productId.toString(16).padStart(4, '0')})`);
    // A session this page left open (an earlier failed Connect) keeps the interface claimed: drop it.
    if (usb.opened) await usb.close().catch(() => {});
    dev = new RockUsbDevice(await WebUsbRockUsb.open(usb));
    facts = await inspect(dev);
    const f = facts;
    $('facts').textContent = [
      `Chip: ${f.chip || '(blank)'}`,
      `Flash: ${f.totalSectors} sectors = ${mib(f.totalSectors)} MiB (manufacturer code ${f.manufacturerCode})`,
      `Reads past 32 MiB: ${f.readWall === undefined ? 'n/a' : f.readWall ? 'ALL 0xCC: read wall present, full backup disabled' : 'real data, no read wall'}`,
      '',
      'Partitions (GPT):',
      ...(typeof f.partitions === 'string'
        ? [`  could not read: ${f.partitions}`]
        : f.partitions.map((p) => `  ${p.name.padEnd(10)} LBA ${p.startLba.toString().padStart(9)}  ${mib(p.sectors).padStart(8)} MiB`)),
    ].join('\n');
    log(f.readWall ? 'Read wall present: stop here and report it.' : 'Ready. Nothing has been written to the panel.');
  } catch (e) {
    const msg = (e as Error).message;
    log(`Connect failed: ${msg}`);
    if (/claim/i.test(msg)) log('Something else holds the device: close RKDevTool and any other tab with this page, unplug, re-enter Loader, reload this page.');
    facts = undefined;
    if (dev) { await dev.close().catch(() => {}); dev = undefined; } // release the interface for the next try
  } finally {
    setBusy(false);
  }
}

async function backup(sectors?: number, name = 'nspanel120-emmc.img'): Promise<void> {
  if (!dev || !facts) return;
  const total = sectors ?? facts.totalSectors;
  let handle: FileSystemFileHandle;
  try {
    handle = await (window as unknown as { showSaveFilePicker: (o: object) => Promise<FileSystemFileHandle> })
      .showSaveFilePicker({ suggestedName: name, types: [{ description: 'Raw eMMC image', accept: { 'application/octet-stream': ['.img'] } }] });
  } catch (e) {
    if ((e as Error).name === 'AbortError') return; // cancelled in the dialog
    // A page opened from disk has an opaque origin, where Chrome refuses the save dialog. Small
    // reads fit in memory and save as an ordinary download instead.
    if (total * SECTOR_SIZE <= 512 * 1048576) return backupToDownload(total, name);
    log(`Can't open a save dialog here (${(e as Error).message}). Serve this page from http://localhost for the full backup.`);
    return;
  }
  const out = await handle.createWritable();
  setBusy(true);
  log(`Backing up ${mib(total)} MiB to ${handle.name}. Keep this tab open and the cable still.`);
  try {
    const hash = await streamAll(dev, total, (c) => out.write(c), progress('Backup'), () => stopRequested);
    await out.close();
    lastBackupHash = hash;
    log(`Backup done: ${handle.name}`);
    log(`SHA-256 ${hash}`);
    // A whole-eMMC read needs the temporary loader, so this image holds it: it isn't a stock rollback image as is.
    log('This image has the temporary loader in U-Boot Copy A (LBA 16384); Copy B (LBA 20480) is stock. To roll back, use the stock U-Boot the patch page saved, or its Restore (Copy A from Copy B).');
    log('Next: "Read again and compare" (hash only), and Get-FileHash on the file. All three must match.');
  } catch (e) {
    await out.abort().catch(() => {});
    log(`Backup FAILED, file discarded: ${(e as Error).message}`);
  } finally {
    setBusy(false);
  }
}

async function backupToDownload(total: number, name: string): Promise<void> {
  if (!dev) return;
  setBusy(true);
  log(`Reading ${mib(total)} MiB into memory, then saving ${name} as a download.`);
  try {
    const parts: Uint8Array[] = [];
    const hash = await streamAll(dev, total, async (c) => { parts.push(c.slice()); }, progress('Backup'), () => stopRequested);
    const url = URL.createObjectURL(new Blob(parts as BlobPart[], { type: 'application/octet-stream' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = name;
    document.body.append(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 60_000);
    log(`Saved ${name} to your Downloads folder.`);
    log(`SHA-256 ${hash}`);
  } catch (e) {
    log(`Backup FAILED: ${(e as Error).message}`);
  } finally {
    setBusy(false);
  }
}

async function verify(): Promise<void> {
  if (!dev || !facts) return;
  setBusy(true);
  log('Reading the whole eMMC again, hash only (nothing is saved)...');
  try {
    const hash = await streamAll(dev, facts.totalSectors, undefined, progress('Verify'), () => stopRequested);
    log(`Second read SHA-256 ${hash}`);
    if (lastBackupHash) log(hash === lastBackupHash ? 'MATCH: both reads are identical.' : 'MISMATCH: the two reads differ. Do not trust either; report this.');
  } catch (e) {
    log(`Verify FAILED: ${(e as Error).message}`);
  } finally {
    setBusy(false);
  }
}

window.addEventListener('beforeunload', (e) => { if (busy) e.preventDefault(); });

if (!('usb' in navigator) || !window.isSecureContext) {
  $('facts').textContent = 'This browser has no WebUSB here. Use Chrome or Edge on Windows/macOS/Linux, opened from a local file or http://localhost.';
  $<HTMLButtonElement>('connect').disabled = true;
} else if (!('showSaveFilePicker' in window)) {
  $('facts').textContent = 'This browser can\'t save large files directly. Use a current Chrome or Edge.';
}
$('connect').addEventListener('click', () => void connect());
$('backup').addEventListener('click', () => void backup());
// Everything below the 32 MiB read wall: GPT, idbloader area, uboot, trust, misc, most of resource.
$('low').addEventListener('click', () => void backup(Math.min(WALL_LBA, facts?.totalSectors ?? 0), 'nspanel120-first32m.img'));
$('verify').addEventListener('click', () => void verify());
$('stop').addEventListener('click', () => { stopRequested = true; log('Stopping after the current 4 MiB...'); });
setBusy(false);
