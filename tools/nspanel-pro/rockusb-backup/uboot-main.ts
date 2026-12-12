// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// The U-Boot read-wall patch page: connect to the Loader, show both U-Boot copies, and patch or
// restore Copy A. All the checks live in uboot.ts.
/// <reference types="w3c-web-usb" />
import { RockUsbDevice, WebUsbRockUsb, rockUsbFilters } from '../../../kiln/packages/rockusb/src/index.ts';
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

function render(): void {
  $<HTMLButtonElement>('connect').disabled = busy;
  $<HTMLButtonElement>('patch').disabled = busy || !state || state.a !== 'stock' || state.b !== 'stock';
  $<HTMLButtonElement>('restore').disabled = busy || !state || state.a !== 'patched' || state.b !== 'stock';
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
    log(state?.a === 'stock' && state.b === 'stock' ? 'Both copies are the expected stock U-Boot. Ready to patch.'
      : state?.a === 'patched' ? 'Copy A is already patched. Restore puts it back to stock.'
      : 'Not in a state this page will change. See the problems above.');
  } catch (e) {
    log(`Connect failed: ${(e as Error).message}`);
    if (dev) { await dev.close().catch(() => {}); dev = undefined; }
  } finally {
    busy = false; render();
  }
}

async function run(what: 'patch' | 'restore'): Promise<void> {
  if (!dev) return;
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
$('patch').addEventListener('click', () => void run('patch'));
$('restore').addEventListener('click', () => void run('restore'));
render();
