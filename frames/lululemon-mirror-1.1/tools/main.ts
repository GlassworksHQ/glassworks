import { AdbAuthTimeout, AdbBusy, loadOrCreateAdbKey, MemoryKeyStorage, Panel } from '@glassworks/adb';
import { inspectAndroid, inspectBackup, saveImage, type Inspection, type Source } from './extract.ts';
import { MiB, Problem } from './images.ts';

declare function showSaveFilePicker(opts: { suggestedName: string }): Promise<FileSystemFileHandle>;

const byId = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const usb = byId<HTMLButtonElement>('usb');
const disk = byId<HTMLButtonElement>('disk');
const end = byId<HTMLButtonElement>('end');
const input = byId<HTMLInputElement>('file');
const part = byId<HTMLSelectElement>('part');
const save = byId<HTMLButtonElement>('save');
const progress = byId<HTMLProgressElement>('progress');
const stop = byId<HTMLButtonElement>('stop');
const receipt = byId('receipt');
const transfer = byId('transfer');
const report = byId('report');
const keys = new MemoryKeyStorage();
let panel: Panel | undefined;
let sources: Source[] = [];
let active: AbortController | undefined;

function status(message: string, state = '') {
  byId('status').dataset.state = state;
  byId('status').textContent = message;
}

function busy(on: boolean) {
  usb.disabled = on || !navigator.usb;
  disk.disabled = end.disabled = part.disabled = on;
  save.disabled = on || typeof showSaveFilePicker !== 'function';
}

function clearResult() {
  progress.hidden = receipt.hidden = true;
  receipt.textContent = transfer.textContent = '';
}

async function release() {
  const old = panel;
  panel = undefined;
  end.hidden = true;
  await old?.close().catch(() => {});
}

async function inspect(source: File | Promise<USBDevice>) {
  busy(true);
  clearResult();
  sources = [];
  report.hidden = byId('export').hidden = true;
  status(source instanceof File ? 'Checking the partition table…' : 'Select your Mirror in the USB chooser.');
  try {
    let result: Inspection;
    if (source instanceof File) {
      await release();
      result = await inspectBackup(source);
    } else {
      const device = await source;
      await release();
      status('Waiting for Android to authorize this browser. Check the Mirror for a prompt.');
      panel = await Panel.connect(await loadOrCreateAdbKey(keys), device, { authMs: 45000 });
      status('Checking model, Android version and read permissions…');
      result = await inspectAndroid(panel, AbortSignal.timeout(30000));
    }
    sources = result.sources;
    report.textContent = result.report;
    report.hidden = false;
    part.replaceChildren(...sources.map(s => new Option(s.part + '.img · ' + Math.round(s.size / MiB) + ' MiB', s.part)));
    if (!sources.length) {
      status('Android allowed the connection but did not offer readable firmware. You can still open an existing raw backup.', 'error');
      await release();
    } else {
      status(sources.some(s => s.part === 'super') ? 'Ready to extract. Choose a new file on your computer.'
        : 'Only the boot image is available. Android did not offer a readable super partition.');
      byId('export').hidden = false;
      if (typeof showSaveFilePicker !== 'function') transfer.textContent = 'Saving needs desktop Chrome or Edge with local file access.';
    }
  } catch (e) {
    await release();
    if (e instanceof AdbAuthTimeout) status('Android did not authorize this browser. If no prompt appeared, stop here. You can open a local backup instead.', 'error');
    else if (e instanceof AdbBusy) status('USB is busy. Close other Android debugging tools and try again.', 'error');
    else if (e instanceof Problem) status(e.message, 'error');
    else if (e instanceof DOMException && e.name === 'SecurityError') status('USB is unavailable from this page. Try the localhost option in the guide.', 'error');
    else status('Unable to read this source. Check the connection or choose a complete raw backup.', 'error');
  } finally {
    end.hidden = !panel;
    busy(false);
  }
}

async function extract(source: Source) {
  busy(true);
  clearResult();
  const controller = new AbortController();
  active = controller;
  let verifying = false;
  try {
    const target = await showSaveFilePicker({ suggestedName: source.part + '.img' });
    stop.hidden = progress.hidden = false;
    progress.value = 0;
    transfer.textContent = 'Starting transfer…';
    let lastUpdate = 0;
    const hash = await saveImage(source, target, controller.signal, (stage, bytes) => {
      verifying = stage === 'Verifying';
      if (bytes && bytes !== source.size && performance.now() - lastUpdate < 120) return;
      lastUpdate = performance.now();
      progress.value = ((verifying ? 1 : 0) + bytes / source.size) / 2;
      transfer.textContent = stage + ' · ' + Math.floor(bytes / MiB) + ' of ' + Math.round(source.size / MiB) + ' MiB';
    });
    transfer.textContent = 'Verified. The saved file matches the transfer.';
    receipt.hidden = false;
    receipt.textContent = source.part + '.img · ' + source.size + ' bytes\nSHA-256\n' + hash;
  } catch (e) {
    progress.hidden = true;
    if (controller.signal.aborted) transfer.textContent = verifying ? 'Verification canceled. Treat the file as unverified.' : 'Copy canceled. Discard any incomplete file.';
    else if (e instanceof DOMException && e.name === 'AbortError') transfer.textContent = 'Save canceled.';
    else transfer.textContent = e instanceof Problem ? e.message : 'Transfer failed. Check read permission, USB and local disk space. Discard any unverified copy.';
  } finally {
    active = undefined;
    stop.hidden = true;
    busy(false);
  }
}

usb.onclick = () => {
  // Open the chooser in the click handler while the page still has a user gesture.
  void inspect(Panel.pick());
};
disk.onclick = () => input.click();
input.onchange = () => {
  const file = input.files?.[0];
  input.value = '';
  if (file) void inspect(file);
};
end.onclick = async () => {
  busy(true);
  await release();
  sources = [];
  byId('export').hidden = report.hidden = true;
  clearResult();
  status('Disconnected.');
  busy(false);
};
part.onchange = clearResult;
save.onclick = () => { const s = sources[part.selectedIndex]; if (s) void extract(s); };
stop.onclick = () => active?.abort();
window.addEventListener('pagehide', () => { active?.abort(); void release(); });
busy(false);
if (!navigator.usb) status('WebUSB is unavailable. Open this file in desktop Chrome or Edge, or choose a local backup.');
