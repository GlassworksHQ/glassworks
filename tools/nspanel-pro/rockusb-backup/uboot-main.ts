// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// The U-Boot read-wall patch page: connect to the Loader, show both U-Boot copies, save the stock U-Boot to this
// computer, and patch or restore Copy A. Patch stays off until the stock U-Boot is saved here and the panel still
// holds those exact bytes: Copy B on the panel isn't an independent backup. All the checks live in uboot.ts.
/// <reference types="w3c-web-usb" />
import { RockUsbDevice, WebUsbRockUsb, rockUsbFilters } from '../../../kiln/packages/rockusb/src/index.ts';
import { Sha256 } from './sha256.ts';
import { patch, readUboot, restore, type UbootState } from './uboot.ts';

const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const log = (msg: string) => {
  const el = $('log');
  el.textContent += `${new Date().toLocaleTimeString()}  ${msg}\n`;
  el.scrollTop = el.scrollHeight;
};

let dev: RockUsbDevice | undefined;
let state: UbootState | undefined;
let busy = false;
/** SHA-256 of the stock U-Boot partition (Copy A then Copy B) this page saved to the computer, this session. */
let savedHash: string | undefined;

const isStock = (st: UbootState | undefined) => !!st && st.a === 'stock' && st.b === 'stock';
/** The U-Boot partition as the panel holds it: Copy A, then Copy B (2 MiB each, 4 MiB in all). */
function partition(st: UbootState): Uint8Array<ArrayBuffer> {
  const out = new Uint8Array(st.copyA.length + st.copyB.length);
  out.set(st.copyA); out.set(st.copyB, st.copyA.length);
  return out;
}

function render(): void {
  $<HTMLButtonElement>('connect').disabled = busy;
  $<HTMLButtonElement>('save').disabled = busy || !isStock(state);
  $<HTMLButtonElement>('patch').disabled = busy || !isStock(state) || !savedHash;
  $<HTMLButtonElement>('restore').disabled = busy || !state || (state.a !== 'patched' && state.a !== 'partial') || state.b !== 'stock';
  if (!state) return;
  $('facts').textContent = [
    `Copy A (LBA 16384): ${state.a}`,
    `Copy B (LBA 20480): ${state.b}  (never written by this page)`,
    state.guard !== undefined ? `Read guard: found once, payload offset 0x${state.guard.toString(16)}` : '',
    ...state.problems.map((p) => `Problem: ${p}`),
  ].filter(Boolean).join('\n');
}

async function refresh(): Promise<void> {
  if (!dev) return;
  state = await readUboot(dev);
  render();
}

async function connect(): Promise<void> {
  busy = true; render();
  try {
    if (dev) { await dev.close().catch(() => {}); dev = undefined; }
    const usb = await navigator.usb.requestDevice({ filters: rockUsbFilters() });
    if (usb.opened) await usb.close().catch(() => {});
    dev = new RockUsbDevice(await WebUsbRockUsb.open(usb));
    log(`Connected to ${usb.productName ?? 'device'}. Reading both U-Boot copies (read-only)...`);
    await refresh();
    log(isStock(state) ? 'Both copies are the expected stock U-Boot. Save it to this computer, then patch.'
      : state?.a === 'patched' ? 'Copy A is already patched. Restore puts it back to stock.'
      : state?.a === 'partial' ? 'A patch stopped partway: Copy A does not boot, so the panel runs Copy B. Restore rebuilds Copy A.'
      : 'Not in a state this page will change. See the problems above.');
  } catch (e) {
    log(`Connect failed: ${(e as Error).message}`);
    if (dev) { await dev.close().catch(() => {}); dev = undefined; }
  } finally {
    busy = false; render();
  }
}

/** Saves the stock U-Boot partition as a download and keeps its SHA-256: the backup Patch requires first. */
function save(): void {
  if (!state || !isStock(state)) return;
  const bytes = partition(state);
  const hash = new Sha256().update(bytes).digestHex();
  const name = `nspanel-pro-120-uboot-stock-${hash.slice(0, 12)}.img`;
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([bytes], { type: 'application/octet-stream' }));
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 60_000);
  savedHash = hash;
  log(`Saved ${name} (4 MiB: Copy A then Copy B) to your Downloads folder.`);
  log(`SHA-256 ${hash}. Check the file with Get-FileHash or shasum before you patch; keep it with your backups.`);
  render();
}

async function run(what: 'patch' | 'restore'): Promise<void> {
  if (!dev) return;
  if (what === 'patch') {
    // The panel must still hold exactly the bytes saved to this computer.
    const now = await readUboot(dev).catch(() => undefined);
    if (!savedHash || !now || !isStock(now) || new Sha256().update(partition(now)).digestHex() !== savedHash) {
      log('Patch refused: the panel no longer matches the U-Boot saved to this computer. Connect and save again.');
      savedHash = undefined; render();
      return;
    }
  }
  const ask = what === 'patch'
    ? 'Write the patched U-Boot to Copy A?\n\nTwo sectors of Copy A change, each read back. Copy B is not touched. Keep the cable still until it says done.'
    : 'Write the stock U-Boot back to Copy A (from Copy B)?\n\nKeep the cable still until it says done.';
  if (!confirm(ask)) return;
  busy = true; render();
  try {
    await (what === 'patch' ? patch(dev, log) : restore(dev, log));
    await refresh();
    log(what === 'patch'
      ? 'DONE. Copy A is patched. Next: unplug USB, re-enter Loader with the UBOOT pad, open the backup page and Connect. It should say "real data, no read wall".'
      : 'DONE. Copy A is stock again, byte-identical to Copy B. Unplug USB to leave Loader.');
  } catch (e) {
    log(`${what === 'patch' ? 'Patch' : 'Restore'} STOPPED: ${(e as Error).message}`);
    log('Do not unplug yet. Click Connect to re-read both copies, and report what it shows.');
  } finally {
    busy = false; render();
  }
}

window.addEventListener('beforeunload', (e) => { if (busy) e.preventDefault(); });
if (!('usb' in navigator) || !window.isSecureContext) {
  $('facts').textContent = 'This browser has no WebUSB here. Use Chrome or Edge.';
}
$('connect').addEventListener('click', () => void connect());
$('save').addEventListener('click', () => save());
$('patch').addEventListener('click', () => void run('patch'));
$('restore').addEventListener('click', () => void run('restore'));
render();
