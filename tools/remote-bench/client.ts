/// <reference types="w3c-web-usb" preserve="true" />
import { MemoryKeyStorage, Panel, loadOrCreateAdbKey } from '@glassworks/adb';
import { WebUsbBulk } from '@glassworks/fel/transport';
import { adbTarget } from './adb-target';
import { readSpec, flashRange, rawScript, prohibited, canArm, armKey } from './device-policy.mjs';
import { readMmc, writeMmc, serialState, originalBlocks } from './uart';
import { backupName, chooseDestination, downloadCopy, fastbootChunks, saveTwice, memoryLimit } from './local-save';
import { connectionHelp } from './connection';
import { Fastboot } from '@glassworks/fastboot';
import { loadMaskrom } from './maskrom';
import { bootUboot, FEL_FILTER, FelDevice, hex as felHex } from '@glassworks/fel';
import { RockUsbDevice, openWebUsbRockUsb, parseGpt, rockUsbFilters } from '@glassworks/rockusb';

import { capture, selectedFile, shareFile, warning, type Prepared } from './attachment';
import { consoleFeed } from './console';
import { canAutoApprove, grantMs, hostedDiagnostic, redact } from './policy.mjs';
import {
  $,
  activity,
  admin,
  btn,
  connections,
  el,
  ids,
  input,
  names,
  notice,
  online,
  step,
  showProgress,
  type Proposal,
  type TransportId,
} from './view';

const FASTBOOT_CLASS_FILTER = { classCode: 0xff, subclassCode: 0x42, protocolCode: 0x03 };

const term = $<HTMLPreElement>('term');
// Serial state
let serialPort: any = null;
let serialReader: ReadableStreamDefaultReader<Uint8Array> | null = null;
let serialWriter: WritableStreamDefaultWriter<Uint8Array> | null = null;
let serialReadLoop: Promise<void> | null = null;
let rxBuffer = '';
let serialTail = '',
  serialBoard = 'unknown',
  generation = 0;
let trouble: ReturnType<typeof connectionHelp>['trouble'] | undefined;
let privateRx: { text: string; overrun: boolean; synced: boolean } | undefined;
let fastbootBulk: WebUsbBulk | undefined;

function board() {
  if (adbPanel) {
    // Panel currently wraps the Tango Adb instance without exposing its banner.
    const state = (adbPanel as unknown as { adb?: { banner?: { state?: string } } }).adb?.banner?.state;
    return state === 'recovery' ? 'recovery' : 'android';
  }
  if (fastbootDev) return 'fastboot';
  if (maskrom) return 'maskrom';
  if (rockDev) return 'loader';
  if (felDev) return 'fel';
  return serialPort ? serialBoard : 'unknown';
}

function observeSerial(text: string) {
  const restart = /resetting|starting kernel|restarting system|rebooting|U-Boot \d/i;
  const reset = restart.test(serialTail.slice(-24) + text) && !restart.test(serialTail.slice(-24));
  serialTail = (serialTail + text).slice(-4096);
  const step = current ?? queue.at(0);
  const next = serialState(serialTail, step?.transport === 'serial' ? step.waitPrompt : undefined);
  if (!next || (!reset && next === serialBoard)) return;
  if (reset || next === 'unknown' || next === 'autoboot' || next === 'linux') {
    generation++;
    evidence.clear();
  }
  serialBoard = next;
  telemetry();
  updateUi();
}

// WebUSB protocol sessions
let adbPanel: Panel | null = null;
let fastbootDev: Fastboot | null = null;
let felDev: FelDevice | null = null;
let rockDev: RockUsbDevice | null = null;
let maskrom: USBDevice | undefined;

// UI & relay state
let fullTranscript = '';
let rxChars = 0;
let running = false;
let abortCtrl: AbortController | null = null;

const serial = (navigator as any).serial;
const adminMode = location.pathname === '/admin';
const tab = crypto.randomUUID?.() ?? '';
interface GatherTransport {
  diagnosticsOnly: boolean;
  send(path: string, body: unknown): Promise<unknown>;
  download(id: string): Promise<Response>;
  upload(bytes: Uint8Array, sha: string, id: string, index: number): Promise<Response>;
}
let bridge: GatherTransport | undefined;
const embedded = !!document.getElementById('deviceMount')?.shadowRoot;
const evidence = new Map<
  string,
  { device: USBDevice; name: string; sha: string; target: string; size: number; serialBytes?: Uint8Array }
>();
let armed: { key: string; id: string; until: number } | undefined;
let arming = false;
let destination: Awaited<ReturnType<typeof chooseDestination>>;
let saveName = '';
const token = () => (embedded ? (bridge ? 'attached' : '') : new URLSearchParams(location.search).get('token') || '');
const endpoint = (path: string) => '/session/' + encodeURIComponent(token()) + '/' + path + '?tab=' + tab;
const localEvents: Parameters<typeof activity>[0] = [];
function logInfo(msg: string) {
  appendTerm('\n[bench] ' + msg + '\n', true);
  localEvents.push({ at: new Date().toISOString(), kind: 'local', title: sanitizeText(msg) });
  activity(localEvents);
}
function sanitizeText(raw: string) {
  for (const s of input('redactExtra')
    .value.split(',')
    .map(v => v.trim())
    .filter(Boolean))
    raw = raw.split(s).join('[redacted]');
  return redact(raw);
}

const feed = consoleFeed(
  packet => post('terminal', packet),
  sanitizeText,
  label => {
    const on = !!label;
    $('liveIndicator').textContent = label || 'Off';
    $('liveIndicator').className = 'pill signal ' + (label === 'Sharing live' ? 'ok' : on ? 'warn' : '');
    btn('shareTerm').textContent = on ? 'Stop sharing terminal' : 'Share live terminal';
    input('recent').disabled = on;
  },
);

function appendTerm(text: string, meta = false) {
  fullTranscript += text;
  feed.append(text);
  const atBottom = term.scrollHeight - term.scrollTop - term.clientHeight < 40;
  term.textContent = (term.textContent + text).slice(-64000);
  if (atBottom) term.scrollTop = term.scrollHeight;
  $<HTMLButtonElement>('btnSaveSan').disabled = fullTranscript.length === 0;
  $<HTMLButtonElement>('btnSaveRaw').disabled = fullTranscript.length === 0;
  if (!meta) {
    rxChars += text.length;
    $('rxCounter').textContent = `${rxChars.toLocaleString()} chars`;
  }
}

function connectedMap(): Record<TransportId, boolean> {
  return {
    serial: Boolean(serialPort),
    adb: Boolean(adbPanel),
    fastboot: Boolean(fastbootDev),
    fel: Boolean(felDev),
    rockusb: Boolean(rockDev || maskrom),
  };
}

const sleep = (ms: number, signal?: AbortSignal) =>
  new Promise<void>((resolve, reject) => {
    if (signal?.aborted) return reject(new DOMException('Aborted', 'AbortError'));
    const t = setTimeout(resolve, ms);
    signal?.addEventListener(
      'abort',
      () => {
        clearTimeout(t);
        reject(new DOMException('Aborted', 'AbortError'));
      },
      { once: true },
    );
  });

async function startSerialReading() {
  const decoder = new TextDecoder('utf-8');
  while (serialPort && serialPort.readable) {
    try {
      serialReader = serialPort.readable.getReader();
      while (true) {
        const { value, done } = await serialReader!.read();
        if (done) return;
        if (value) {
          const text = decoder.decode(value, { stream: true });
          if (privateRx) {
            privateRx.text = (privateRx.text + text).slice(-16384);
            continue;
          }
          if (embedded) observeSerial(text);
          if (running) rxBuffer += text;
          appendTerm(text);
          if (current?.transport === 'serial' && Date.now() - lastProgress > 250)
            progress('Receiving', undefined, rxBuffer.slice(0, rxBuffer.lastIndexOf('\n') + 1));
        }
      }
    } catch (e) {
      if (!serialPort) return;
      if (privateRx) privateRx.overrun = true;
      await sleep(100);
      if (!privateRx) logInfo(`Serial read notice: ${(e as Error).message} (recovering…)`);
    } finally {
      try {
        serialReader?.releaseLock();
      } catch {}
      serialReader = null;
    }
  }
}

async function writeSerialPaced(str: string, paceMs: number, signal?: AbortSignal) {
  const pace = Math.max(0, Number(paceMs) || 0);
  const enc = new TextEncoder().encode(str);
  for (let i = 0; i < enc.length; i++) {
    if (signal?.aborted) throw new DOMException('Aborted', 'AbortError');
    await serialWriter!.write(enc.subarray(i, i + 1));
    if (pace > 0) await sleep(pace, signal);
  }
}

async function waitForPrompt(
  promptStr: string,
  timeoutMs: number,
  signal?: AbortSignal,
  interrupt = false,
): Promise<string> {
  const deadline = Date.now() + timeoutMs;
  let lastPoke = 0;
  while (Date.now() < deadline) {
    if (signal?.aborted) throw new DOMException('Aborted', 'AbortError');
    if (!serialPort) throw Error('Serial disconnected.');
    if (promptStr && rxBuffer.includes(promptStr)) {
      const out = rxBuffer;
      rxBuffer = '';
      return out;
    }
    if (interrupt && Date.now() - lastPoke >= 150) {
      await serialWriter!.write(new Uint8Array([0x0d]));
      lastPoke = Date.now();
    }
    await sleep(25, signal);
  }
  // Preserve the partial transcript for execute() on timeout.
  if (!promptStr) {
    const partial = rxBuffer;
    rxBuffer = '';
    return partial;
  }
  throw new Error(`Timed out after ${timeoutMs} ms waiting for "${promptStr}".`);
}

function hexdump(bytes: Uint8Array, baseAddr = 0): string {
  const lines: string[] = [];
  for (let off = 0; off < bytes.length; off += 16) {
    const slice = bytes.subarray(off, Math.min(off + 16, bytes.length));
    const hex = [...slice]
      .map(b => b.toString(16).padStart(2, '0'))
      .join(' ')
      .padEnd(47, ' ');
    const asc = [...slice].map(b => (b >= 0x20 && b < 0x7f ? String.fromCharCode(b) : '.')).join('');
    lines.push(`${(baseAddr + off).toString(16).padStart(8, '0')}: ${hex}  ${asc}`);
  }
  return lines.join('\n') + '\n';
}

async function fetchVerifiedBlob(blobId: string, wantSha: string): Promise<Uint8Array> {
  if (embedded && !bridge) throw Error('Gather disconnected.');
  const resp = bridge
    ? await bridge.download(blobId)
    // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- a same-origin path with encoded segments
    : await fetch(`/session/${encodeURIComponent(token())}/blobs/${encodeURIComponent(blobId)}`, { cache: 'no-store' });
  if (!resp.ok) throw new Error(`Failed to fetch blob ${blobId}: HTTP ${resp.status}`);
  const bytes = new Uint8Array(await resp.arrayBuffer());
  const digestBuf = await crypto.subtle.digest('SHA-256', bytes);
  const gotSha = [...new Uint8Array(digestBuf)].map(b => b.toString(16).padStart(2, '0')).join('');
  if (gotSha !== wantSha.toLowerCase()) {
    throw new Error(`Blob SHA-256 mismatch! Expected ${wantSha}, got ${gotSha}`);
  }
  if (embedded && (!bridge || !current || approvedHandle !== opened.get(current.transport)))
    throw Error('Device changed during download.');
  abortCtrl?.signal.throwIfAborted();
  return bytes;
}

async function uploadVerifiedBlob(bytes: Uint8Array): Promise<{ id: string; size: number; sha256: string }> {
  const digestBuf = await crypto.subtle.digest('SHA-256', bytes as BufferSource);
  const localSha = [...new Uint8Array(digestBuf)].map(b => b.toString(16).padStart(2, '0')).join('');
  const url = endpoint('blobs') + (current ? '&proposal=' + current.id + '&index=' + index : '');
  if (embedded && (!bridge || !current)) throw Error('Gather disconnected.');
  const readId = current?.readIds?.[index] ?? current?.id;
  const resp =
    bridge && current
      ? await bridge.upload(bytes, localSha, readId ?? current.id, index)
      : await fetch(url, {
          method: 'POST',
          headers: { 'Content-Type': 'application/octet-stream' },
          body: bytes as BodyInit,
        });
  if (!resp.ok) throw new Error(`Blob upload failed: HTTP ${resp.status}`);
  const meta = (await resp.json()) as { id: string; size: number; sha256: string };
  if (meta.sha256 !== localSha || meta.size !== bytes.byteLength) {
    throw new Error(
      `Uploaded blob integrity mismatch! Expected ${localSha} (${bytes.byteLength}), got ${meta.sha256} (${meta.size})`,
    );
  }
  if (embedded && current) {
    const device = opened.get(current.transport);
    if (meta.id !== readId || !device || device !== approvedHandle || !bridge)
      throw Error('The device disconnected during backup.');
    const command = current.commands.at(index);
    if (command === undefined) throw Error('The device disconnected during backup.');
    const spec = readSpec(current.transport, command);
    if (spec) {
      if ((spec.size && spec.size !== bytes.length) || !bytes.length) throw Error('Incomplete backup.');
      const name = backupName(current.frame, spec.target, localSha);
      evidence.set(meta.id, {
        device,
        name,
        sha: localSha,
        target: spec.target,
        size: bytes.length,
        serialBytes: spec.range ? bytes : undefined,
      });
      downloadCopy(name, bytes);
      showCopy(name, localSha, meta.id);
    } else downloadCopy('gather-screenshot-' + meta.id + '.png', bytes);
  }
  if (result) result.blob = meta;
  return meta;
}

// The private receiver owns the entire UART until the last prompt. If the
// stream loses framing, close the port before normal terminal sharing resumes.
async function privateConsole<T>(
  p: Proposal,
  signal: AbortSignal,
  work: (send: (cmd: string, echo?: boolean) => Promise<string>) => Promise<T>,
) {
  const port = serialPort;
  const link = bridge;
  const epoch = generation;
  const rx = { text: '', synced: true, overrun: false };
  privateRx = rx;
  rxBuffer = '';
  let committed = false;
  const check = () => {
    if (!port || port !== serialPort || generation !== epoch) throw Error('Serial disconnected.');
    if (!committed) {
      signal.throwIfAborted();
      if (!link || link !== bridge) throw Error('Room disconnected.');
    }
  };
  const send = async (cmd: string, echo = false) => {
    check();
    const deadline = Date.now() + (p.timeoutMs ?? 20000);
    // Not three assignments: TypeScript would then assume the reader never sets overrun.
    Object.assign(rx, { text: '', synced: false, overrun: false });
    const mutate = /^mmc (write|erase) /.test(cmd);
    await writeSerialPaced(cmd, p.paceMs ?? 4);
    // Verify the exact line before Enter. Dropping even one digit could
    // change the destination, the count or the RAM address.
    if (echo || cmd.startsWith('mmc dev ')) {
      while (!rx.text.endsWith(cmd) && Date.now() < deadline) {
        check();
        await sleep(5);
      }
      // Only prompts may precede the echo. Each repeat starts at a prompt, so noise can't make it backtrack.
      // eslint-disable-next-line security/detect-unsafe-regex -- whitespace has one place to match in each repeat: linear
      const promptsOnly = /^(?:\s*(?:(?:u-boot)?=>\s*)+)?$/i.test(rx.text.slice(0, -cmd.length));
      if (rx.overrun || !promptsOnly || !rx.text.endsWith(cmd))
        throw Error('Serial echo did not match. Clear the command line on the panel before reconnecting.');
    }
    check();
    committed ||= mutate;
    const writer = serialWriter;
    if (!writer) throw Error('Serial disconnected.');
    await writer.write(new Uint8Array([13]));
    const prompt = p.waitPrompt?.trim() || '=>';
    while (Date.now() < deadline) {
      check();
      const text = rx.text.trimEnd();
      const last = text
        .split(/[\r\n]/)
        .at(-1)
        ?.trim();
      // eslint-disable-next-line security/detect-unsafe-regex -- every repeat starts at a prompt: linear
      if (last && (last === prompt || /^(?:(?:u-boot)?=>\s*)+$/i.test(last)) && text !== last) {
        rx.synced = true;
        if (rx.overrun && cmd.startsWith('md.b ')) return '';
        if (/^(?:resetting|starting kernel|U-Boot \d)/im.test(text)) {
          generation++;
          evidence.clear();
          throw Error('The panel restarted. Check the device before continuing.');
        }
        if (rx.overrun || /(?:^|\n)\s*(?:error|failed|unknown command|usage:)/i.test(text))
          throw Error('U-Boot did not confirm the command.');
        serialBoard = 'uboot';
        serialTail = '=>';
        return text;
      }
      await sleep(5);
    }
    throw Error('The U-Boot prompt timed out. Check the panel before continuing.');
  };
  try {
    return await work(send);
  } finally {
    if (!rx.synced && serialPort === port) {
      try {
        await serialWriter?.write(new Uint8Array([3]));
      } catch {}
      await release('serial');
    }
    privateRx = undefined;
    rxBuffer = '';
  }
}

async function runPrivateSerial(p: Proposal, signal: AbortSignal) {
  const [cmd = ''] = p.commands;
  if (p.binaryRead) {
    const range = readSpec('serial', cmd)?.range;
    if (!range) throw Error('Invalid MMC read.');
    const data = await privateConsole(p, signal, async send => {
      const first = await readMmc(send, range, (msg, n) => {
        progress(msg, n / 2);
      });
      const second = await readMmc(send, range, (_, n) => {
        progress('Checking MMC', (1 + n) / 2);
      });
      if (!first.every((b, i) => b === second[i])) throw Error('The two MMC reads did not match.');
      return first;
    });
    const blob = await uploadVerifiedBlob(data);
    return range.target + ' → blob:' + blob.id + ' ' + blob.size + ' sha256:' + blob.sha256 + '\n';
  }
  if (!p.backups) throw Error('The MMC backup is no longer available.');
  const originals = p.backups.map(b => {
    const bytes = evidence.get(b.id ?? '')?.serialBytes;
    const range = readSpec('serial', 'read-blob ' + b.target)?.range;
    if (!bytes || !range) throw Error('The MMC backup is no longer available.');
    return { bytes, range };
  });
  const epoch = generation;
  if (cmd.startsWith('flash-blob ')) {
    const [, , , , blobId, sha] = cmd.split(/ +/);
    if (!blobId || !sha) throw Error('Invalid MMC image.');
    const bytes = await fetchVerifiedBlob(blobId, sha);
    const range = flashRange(cmd, bytes.length);
    if (!range || p.sizes?.[0] !== bytes.length) throw Error('Invalid MMC image.');
    if (generation !== epoch) throw Error('The connection changed.');
    await privateConsole(p, signal, send => writeMmc(send, range, progress, originalBlocks(range, originals), bytes));
  } else {
    const operations = rawScript(current?.commands ?? []);
    if (!operations) throw Error('Invalid MMC script.');
    for (const range of operations) {
      if (generation !== epoch) throw Error('The connection changed.');
      await privateConsole(p, signal, send =>
        writeMmc(send, range, progress, originalBlocks(range, originals), undefined, operations),
      );
    }
  }
  return 'MMC read-back verified.\n';
}

async function runLocalSave(p: Proposal, signal: AbortSignal) {
  const spec = readSpec(p.transport, p.commands[0] ?? '');
  if (!spec) throw Error('Invalid backup request.');
  const link = bridge;
  const check = () => {
    signal.throwIfAborted();
    if (!link || link !== bridge || approvedHandle !== opened.get(p.transport)) throw Error('Device changed.');
  };
  let size = spec.size;
  if (p.transport === 'fastboot') {
    if (!fastbootDev) throw Error('Device changed.');
    size = await fastbootDev.partitionSize(spec.target);
  }
  if (!destination && size && size > memoryLimit)
    throw Error('For large backups use desktop Chrome or Edge with file saving enabled.');
  const source = async function* (offset: number) {
    const { range } = spec;
    if (range) {
      yield await privateConsole(p, signal, send => readMmc(send, range, progress));
    } else if (p.transport === 'rockusb') {
      if (!rockDev || !size) throw Error('Device changed.');
      const start = Number(spec.target.split(' ')[0]);
      for (let at = offset; at < size; at += 4 * 1048576) {
        const length = Math.min(4 * 1048576, size - at);
        const data = await rockDev.readLba(start + at / 512, length / 512);
        if (data.length !== length) throw Error('Short RockUSB read.');
        yield data;
      }
    } else if (p.transport === 'fastboot') {
      if (!fastbootDev || !fastbootBulk || !size) throw Error('Device changed.');
      yield* fastbootChunks(fastbootDev, fastbootBulk, spec.target, size, offset);
    } else {
      if (!adbPanel) throw Error('Device changed.');
      // ADB sync has no seek. On a transient failure reopen it and skip
      // the prefix already written, keeping both disk and hash positions.
      for await (const bytes of adbPanel.pullChunks(spec.target, signal)) {
        check();
        if (offset >= bytes.length) {
          offset -= bytes.length;
          continue;
        }
        yield bytes.subarray(offset);
        offset = 0;
      }
      if (offset) throw Error('Short ADB read.');
    }
  };
  const saved = await saveTwice(source, destination, saveName, check, progress, size, spec.limit);
  destination = undefined;
  if (!result) throw Error('This step already ended.');
  result.saved = { target: spec.target, ...saved };
  showCopy(saveName, saved.sha256);
  return '';
}

async function runSerialProposal(p: Proposal, sig: AbortSignal): Promise<string> {
  if (!serialPort) throw new Error('UART Serial is not connected.');
  if (embedded && (p.binaryRead || p.impact === 'write')) return runPrivateSerial(p, sig);
  let collected = '';
  for (const cmd of p.commands) {
    rxBuffer = '';
    const isCtrlC = cmd === '\x03';
    await writeSerialPaced(isCtrlC ? '\x03' : cmd + '\r', p.paceMs ?? 4, sig);
    collected += await waitForPrompt(p.waitPrompt ?? 'u-boot=>', p.timeoutMs ?? 20000, sig, false);
    if (isCtrlC) {
      await sleep(150, sig);
      if (rxBuffer) {
        collected += rxBuffer;
        rxBuffer = '';
      }
    }
  }
  return collected;
}

async function runAdbProposal(p: Proposal, sig: AbortSignal): Promise<string> {
  if (!adbPanel) throw new Error('ADB (WebUSB) is not connected.');
  const parts: string[] = [];
  for (const cmd of p.commands) {
    if (cmd === 'reboot:bootloader' && adbPanel.rebootToBootloader) {
      await adbPanel.rebootToBootloader();
      await release('adb', false);
      parts.push('$ reboot:bootloader -> OK\n');
      continue;
    }
    if (embedded && cmd === 'screencap-blob') {
      const shot = await capture(adbPanel, undefined, sig);
      await uploadVerifiedBlob(new Uint8Array(await shot.blob.arrayBuffer()));
      return 'Screenshot shared.\n';
    }
    if (cmd.startsWith('push-blob ')) {
      const [, blobId, wantSha, remotePath] = cmd.trim().split(/\s+/);
      if (!blobId || !wantSha || !remotePath) {
        throw new Error('push-blob requires: push-blob <id> <sha256> <remotePath>');
      }
      appendTerm(`[adb] downloading & verifying blob ${blobId}...\n`);
      const bytes = await fetchVerifiedBlob(blobId, wantSha);
      appendTerm(`[adb] pushing ${bytes.length} bytes to ${remotePath}...\n`);
      sig.throwIfAborted();
      if (embedded && p.impact !== 'write') {
        if (!/^\/data\/local\/tmp\/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*$/.test(remotePath))
          throw Error('Invalid temporary file path.');
        const check = await adbPanel.run('test ! -e ' + remotePath + ' && test ! -L ' + remotePath, sig);
        if (check.code !== 0) throw Error('Choose a new temporary filename.');
      }
      const node = await adbTarget(adbPanel, remotePath, sig, true);
      await adbPanel.push(node, bytes, 0o644, transfer('Sending'));
      if (embedded) {
        // The path must still lead to the same device, not to a file left in its place.
        if ((await adbTarget(adbPanel, remotePath, AbortSignal.timeout(20000), true)) !== node) throw Error('The partition path changed.');
        const back = await adbPanel.pull(node, { signal: AbortSignal.timeout(120000), maxBytes: bytes.length });
        if (back.length !== bytes.length || !back.every((v, i) => v === bytes[i])) throw Error('ADB read-back failed.');
      }
      const line = `$ push-blob ${remotePath} (${bytes.length} bytes, sha256 verified) -> OK\n`;
      appendTerm(line);
      parts.push(line);
      continue;
    }
    if (cmd.startsWith('pull-blob ')) {
      const [, remotePath, maxStr] = cmd.trim().split(/\s+/);
      if (!remotePath) throw new Error('pull-blob requires: pull-blob <remotePath> [maxBytes]');
      const maxBytes = maxStr ? Number(maxStr) : undefined;
      if (maxBytes !== undefined && (!Number.isSafeInteger(maxBytes) || maxBytes <= 0))
        throw Error('Invalid byte limit');
      appendTerm(`[adb] pulling ${remotePath}...\n`);
      const bytes = await adbPanel.pull(await adbTarget(adbPanel, remotePath, sig), {
        onProgress: done => transfer('Reading')(done, 0),
        signal: AbortSignal.any([sig, AbortSignal.timeout(p.timeoutMs ?? 120000)]),
        ...(maxBytes && Number.isFinite(maxBytes) ? { maxBytes } : {}),
      });
      if (maxBytes && bytes.length > maxBytes) throw Error('File exceeds the approved byte limit.');
      progress('Uploading to relay');
      appendTerm(`[adb] uploading ${bytes.byteLength} bytes to relay...\n`);
      const meta = await uploadVerifiedBlob(bytes);
      const line = `$ pull-blob ${remotePath} -> blob:${meta.id} ${meta.size} sha256:${meta.sha256}\n`;
      appendTerm(line);
      parts.push(line);
      continue;
    }
    const r = await adbPanel.run(cmd, AbortSignal.any([sig, AbortSignal.timeout(p.timeoutMs ?? 20000)]));
    result!.exitCode = r.code;
    const privateProperty = /\bgetprop\s+[^\s]*(?:serial|vbmeta\.digest|macaddr)/i.test(cmd);
    result!.stdout = privateProperty ? '[redacted]' : sanitizeText(r.out);
    const block = `$ ${cmd}\n${r.out}${r.out.endsWith('\n') ? '' : '\n'}[exit ${r.code}]\n`;
    appendTerm(privateProperty ? '[redacted]\n' : block);
    parts.push(privateProperty ? '[redacted]\n' : block);
  }
  return parts.join('');
}

async function runFastbootProposal(p: Proposal): Promise<string> {
  if (!fastbootDev) throw new Error('Fastboot (WebUSB) is not connected.');
  const lines: string[] = [];
  const prevLog = fastbootDev.log;
  fastbootDev.log = line => {
    lines.push(`[INFO] ${line}`);
    appendTerm(`[fastboot] ${line}\n`);
  };
  try {
    for (const raw of p.commands) {
      const cmd = raw.trim();
      if (cmd.startsWith('getvar ')) {
        const name = cmd.slice(7).trim();
        const val = await fastbootDev.getvar(name);
        result!.stdout = /serial|macaddr|vbmeta\.digest/i.test(name) ? '[redacted]' : sanitizeText(val);
        const line = `${name}: ${result!.stdout}\n`;
        lines.push(line);
        appendTerm(`[fastboot] ${line}`);
      } else if (cmd.startsWith('oem run ')) {
        await fastbootDev.oemRun(cmd.slice(8).trim());
        lines.push(`${cmd}: OKAY\n`);
      } else if (cmd === 'stage-test') {
        const sample = new TextEncoder().encode('GLASSWORKS_STAGE');
        await fastbootDev.download(sample);
        const line = `stage-test: downloaded ${sample.length} bytes to fastboot RAM buffer (OKAY)\n`;
        lines.push(line);
        appendTerm(`[fastboot] ${line}`);
      } else if (embedded && cmd.startsWith('boot-blob ') && p.impact === 'ram-only') {
        const [, id, sha] = cmd.split(' ');
        if (!id || !sha) throw Error('Invalid boot image.');
        const bytes = await fetchVerifiedBlob(id, sha);
        await fastbootDev.bootBlob(new Blob([bytes as BlobPart]), fraction => {
          progress('Booting from RAM', fraction);
        });
        await release('fastboot');
        lines.push('RAM boot requested.\n');
      } else if (cmd.startsWith('stage-blob ')) {
        const [, blobId, wantSha] = cmd.split(/\s+/);
        if (!blobId || !wantSha) throw new Error('stage-blob requires: stage-blob <id> <sha256>');
        const bytes = await fetchVerifiedBlob(blobId, wantSha);
        let lastPct = -1;
        await fastbootDev.download(bytes, (done, total) => {
          transfer('Staging')(done, total);
          const pct = Math.floor((done / total) * 100);
          if (pct >= lastPct + 20 || pct === 100) {
            lastPct = pct;
            appendTerm(`[fastboot] staging ${pct}% (${done}/${total} bytes)\n`);
          }
        });
        const line = `stage-blob: staged ${bytes.length} bytes (sha256 verified) to fastboot RAM buffer (OKAY)\n`;
        lines.push(line);
        appendTerm(`[fastboot] ${line}`);
      } else if (cmd.startsWith('read-blob ')) {
        const part = cmd.slice(10).trim();
        if (!part) throw new Error('read-blob requires: read-blob <partition>');
        appendTerm(`[fastboot] reading partition ${part}...\n`);
        const bytes = await fastbootDev.readPartition(part, transfer('Reading'));
        const meta = await uploadVerifiedBlob(bytes);
        const line = `read-blob ${part} -> blob:${meta.id} ${meta.size} sha256:${meta.sha256}\n`;
        lines.push(line);
        appendTerm(`[fastboot] ${line}`);
      } else if (cmd.startsWith('flash-blob ')) {
        const [, part, blobId, wantSha] = cmd.split(/\s+/);
        if (!part || !blobId || !wantSha) throw new Error('flash-blob requires: flash-blob <part> <id> <sha256>');
        const bytes = await fetchVerifiedBlob(blobId, wantSha);
        appendTerm(`[fastboot] flashing & verifying ${part} (${bytes.byteLength} bytes)...\n`);
        abortCtrl?.signal.throwIfAborted();
        await fastbootDev.flashVerified(part, bytes, (phase, done, total) => transfer(phase)(done, total));
        const line = `flash-blob ${part}: flashed & verified ${bytes.byteLength} bytes (OKAY)\n`;
        lines.push(line);
        appendTerm(`[fastboot] ${line}`);
      } else if (cmd === 'reboot') {
        await fastbootDev.reboot();
        await release('fastboot', false);
        lines.push('reboot: OKAY\n');
      } else {
        throw new Error(
          `Unsupported fastboot bench command "${cmd}". Supported: getvar <name>, oem run <cmd>, stage-test, stage-blob <id> <sha256>, read-blob <part>, flash-blob <part> <id> <sha256>, reboot.`,
        );
      }
    }
  } finally {
    if (fastbootDev) fastbootDev.log = prevLog;
  }
  return lines.join('');
}

async function runRamBoot(p: Proposal, signal: AbortSignal) {
  const [, first, firstSha, second, secondSha] = (p.commands[0] ?? '').split(' ');
  if (!first || !firstSha || !second || !secondSha) throw Error('A RAM boot needs two images.');
  const init = await fetchVerifiedBlob(first, firstSha);
  const loader = await fetchVerifiedBlob(second, secondSha);
  try {
    if (p.transport === 'fel' && felDev) {
      await bootUboot(felDev, init, loader, fraction => {
        progress('Loading U-Boot', fraction);
      });
    } else if (p.transport === 'rockusb' && maskrom) {
      await loadMaskrom(maskrom, init, loader, signal);
    } else throw Error('Connect a device in the requested boot ROM mode first.');
    return 'RAM boot requested.\n';
  } finally {
    await release(p.transport);
  }
}

async function runFelProposal(p: Proposal): Promise<string> {
  if (!felDev) throw new Error('Allwinner FEL (WebUSB) is not connected.');
  const out: string[] = [];
  for (const raw of p.commands) {
    const parts = raw.trim().split(/\s+/);
    if (parts[0] === 'version') {
      const v = await felDev.version();
      const s = `FEL signature=${v.signature} socId=0x${v.socId.toString(16)} protocol=0x${v.protocol.toString(16)} scratchpad=0x${felHex(v.scratchpad)}\n`;
      out.push(s);
      appendTerm(`[fel] ${s}`);
    } else if (parts[0] === 'read' && parts.length === 3) {
      const addr = Number.parseInt(parts[1]!, 16);
      const len = Number.parseInt(parts[2]!, 0);
      if (!Number.isFinite(addr) || !Number.isFinite(len) || len <= 0 || len > 65536) {
        throw new Error('FEL read requires: read <hexAddr> <len <= 65536>');
      }
      const data = await felDev.read(addr, len);
      const dump = hexdump(data, addr);
      out.push(dump);
      appendTerm(dump);
    } else {
      throw new Error(`Unsupported FEL bench command "${raw}". Supported: version, read <hexAddr> <len>.`);
    }
  }
  return out.join('');
}

async function runRockUsbProposal(p: Proposal): Promise<string> {
  if (!rockDev) throw new Error('Rockchip RockUSB (WebUSB) is not connected.');
  const out: string[] = [];
  for (const raw of p.commands) {
    const parts = raw.trim().split(/\s+/);
    if (parts[0] === 'info') {
      await rockDev.testUnitReady();
      const chip = await rockDev.readChipInfo();
      const fid = await rockDev.readFlashId();
      const finfo = await rockDev.readFlashInfo();
      const s = `RockUSB chip=${chip.chip} flashId=${[...fid].map(b => b.toString(16).padStart(2, '0')).join(' ')} sectors=${finfo.totalSectors} (${((finfo.totalSectors * 512) / 1024 ** 3).toFixed(2)} GiB)\n`;
      out.push(s);
      appendTerm(`[rockusb] ${s}`);
    } else if (parts[0] === 'gpt') {
      const buf = await rockDev.readLba(0, 34);
      const gpt = parseGpt(buf);
      const lines =
        gpt.partitions
          .map(
            (pt, i) =>
              `${String(i + 1).padStart(2)}  0x${pt.startLba.toString(16).padStart(8, '0')}..0x${pt.endLba.toString(16).padStart(8, '0')}  ${pt.name}`,
          )
          .join('\n') + '\n';
      out.push(lines);
      appendTerm(lines);
    } else if (parts[0] === 'read' && parts.length === 3) {
      const lba = Number.parseInt(parts[1]!, 0);
      const count = Number.parseInt(parts[2]!, 0);
      if (!Number.isFinite(lba) || !Number.isFinite(count) || count <= 0 || count > 128) {
        throw new Error('RockUSB read requires: read <startLba> <sectors <= 128>');
      }
      const data = await rockDev.readLba(lba, count, (n, total) => transfer('Reading')(n * 512, total * 512));
      const dump = hexdump(data.subarray(0, Math.min(data.length, 4096)), lba * 512);
      const s = `Read ${count} sectors (${data.length} bytes) from LBA ${lba}:\n${dump}`;
      out.push(s);
      appendTerm(s);
    } else if (parts[0] === 'read-blob' && parts.length === 3) {
      const lba = Number.parseInt(parts[1]!, 0);
      const count = Number.parseInt(parts[2]!, 0);
      if (!Number.isFinite(lba) || !Number.isFinite(count) || count <= 0 || count > (embedded ? 1048576 : 131072)) {
        throw new Error('RockUSB read-blob requires: read-blob <startLba> <sectors>');
      }
      const data = await rockDev.readLba(lba, count, (n, total) => transfer('Reading')(n * 512, total * 512));
      const meta = await uploadVerifiedBlob(data);
      const s = `read-blob ${lba} ${count} -> blob:${meta.id} ${meta.size} sha256:${meta.sha256}\n`;
      out.push(s);
      appendTerm(`[rockusb] ${s}`);
    } else if (parts[0] === 'reset') {
      const sub = parts[1] ? Number.parseInt(parts[1], 0) : 0;
      await rockDev.reset(sub);
      await release('rockusb');
      out.push(`reset(${sub}) sent\n`);
    } else {
      throw new Error(
        `Unsupported RockUSB bench command "${raw}". Supported: info, gpt, read <lba> <sectors>, read-blob <lba> <sectors>, reset [subcode].`,
      );
    }
  }
  return out.join('');
}

async function disconnectSerial() {
  if (!serialPort) return;
  const p = serialPort;
  serialPort = null;
  serialBoard = 'unknown';
  serialTail = '';
  try {
    if (serialReader) await serialReader.cancel();
  } catch {}
  try {
    if (serialWriter) {
      serialWriter.releaseLock();
      serialWriter = null;
    }
  } catch {}
  try {
    if (serialReadLoop) await serialReadLoop;
  } catch {}
  try {
    await p.close();
  } catch {}
  logInfo('UART Serial disconnected.');
}

$('btn-catch').addEventListener('click', async () => {
  if (running) {
    abortCtrl?.abort();
    return;
  }
  if (!serialPort) return;
  btn('btn-catch').textContent = 'Stop catch';
  running = true;
  abortCtrl = new AbortController();
  updateUi();
  try {
    notice('Power on the device now. Waiting for the U-Boot prompt…');
    logInfo('Sending Enter every 150 ms — power on your device now…');
    rxBuffer = '';
    await waitForPrompt('u-boot=>', 60000, abortCtrl.signal, true);
    notice();
    logInfo('Caught `u-boot=>` prompt!');
  } catch (e) {
    notice('Catch stopped.');
    logInfo(`Catch stopped: ${(e as Error).message}`);
  } finally {
    btn('btn-catch').textContent = 'Catch U-Boot';
    running = false;
    abortCtrl = null;
    updateUi();
  }
});

async function sendManual() {
  if (embedded && bridge?.diagnosticsOnly !== false) return;
  const cmd = $<HTMLInputElement>('manualCmd').value.trim();
  if (!cmd || !serialPort || running) return;
  if (embedded) {
    if (prohibited('serial', [cmd]) || /\b(?:mmc +(?:write|erase)|(?:read|save|flash)-blob)\b/i.test(cmd)) {
      notice('Use a reviewed storage step with a verified backup.');
      return;
    }
    evidence.clear();
    generation++;
    telemetry();
  }
  running = true;
  abortCtrl = new AbortController();
  updateUi();
  try {
    await writeSerialPaced(cmd + '\r', 4, abortCtrl.signal);
    $<HTMLInputElement>('manualCmd').value = '';
  } catch (e) {
    logInfo(`Manual send failed: ${(e as Error).message}`);
  } finally {
    running = false;
    abortCtrl = null;
    updateUi();
  }
}
$('btnSendManual').addEventListener('click', sendManual);
$('manualCmd').addEventListener('keydown', e => {
  if ((e as KeyboardEvent).key === 'Enter') sendManual();
});
function downloadText(name: string, text: string) {
  const blob = new Blob([text], { type: 'text/plain;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
$('btnSaveSan').addEventListener('click', () => {
  downloadText(
    `remote-bench-sanitized-${new Date().toISOString().replace(/[:.]/g, '-')}.log`,
    sanitizeText(fullTranscript),
  );
});
$('btnSaveRaw').addEventListener('click', () => {
  downloadText(`remote-bench-RAW-PRIVATE-${new Date().toISOString().replace(/[:.]/g, '-')}.log`, fullTranscript);
});
$('btnClear').addEventListener('click', () => {
  if (running) return;
  term.textContent = '';
  fullTranscript = '';
  rxBuffer = '';
  rxChars = 0;
  $('rxCounter').textContent = '0 chars';
  $<HTMLButtonElement>('btnSaveSan').disabled = true;
  $<HTMLButtonElement>('btnSaveRaw').disabled = true;
});

let scope: TransportId[] = [];
let queue: Proposal[] = [];
let approvedHandle: USBDevice | undefined;
let current: Proposal | undefined;
let autoUntil = 0;
let available: Partial<Record<TransportId, boolean>> = {};
const chosen = new Map<TransportId, USBDevice>();
const opened = new Map<TransportId, USBDevice>();
const keys = new MemoryKeyStorage();
let opening = false;
let relayReady = false;

class RelayRefusal extends Error {
  lost = false;
}
async function post(path: string, body: unknown) {
  if (embedded) {
    if (!bridge) throw new RelayRefusal('Gather disconnected.');
    try {
      const reply = await bridge.send(path, body);
      if (reply === false || (reply as { ok?: boolean } | undefined)?.ok === false)
        throw new RelayRefusal('Gather declined this step.');
      return reply;
    } catch (e) {
      const refusal = new RelayRefusal(
        e instanceof Error ? e.message : 'Gather could not confirm the request. Do not retry an uncertain operation.',
      );
      refusal.lost = (e as { lost?: boolean } | undefined)?.lost === true;
      throw refusal;
    }
  }
  const res = await fetch(endpoint(path), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(path === 'file' ? 60000 : 10000),
  });
  if (res.status >= 500 || res.status === 408 || res.status === 429) throw Error('Relay unavailable');
  if (!res.ok) throw new RelayRefusal((await res.json()).error || 'Relay unavailable');
  return res.json();
}
function telemetry() {
  if (!token()) return;
  void post('telemetry', {
    ...(embedded ? { board: board(), trouble, generation } : {}),
    transports: connectedMap(),
    available,
    baudRate: Number(input('baudSel').value),
  }).catch(() => {
    online(false);
  });
}

function matches(d: USBDevice, id: TransportId) {
  if (id === 'fel') return d.vendorId === FEL_FILTER.vendorId && d.productId === FEL_FILTER.productId;
  if (id === 'rockusb') return d.vendorId === rockUsbFilters()[0]!.vendorId;
  return d.configurations.some(c =>
    c.interfaces.some(i =>
      i.alternates.some(
        a => a.interfaceClass === 255 && a.interfaceSubclass === 66 && a.interfaceProtocol === (id === 'adb' ? 1 : 3),
      ),
    ),
  );
}
async function scan() {
  const [usb, ports] = await Promise.all([
    navigator.usb?.getDevices().catch(() => undefined),
    serial?.getPorts().catch(() => undefined),
  ]);
  // Disconnect events can be missed while the tab is suspended.
  for (const [id, d] of opened) {
    const devices = id === 'serial' ? ports : usb;
    if (embedded && devices && !devices.includes(d) && !opening) {
      await detached(id, d);
      return;
    }
  }
  // A reboot may replace the WebUSB wrapper. Never send device identity to the relay.
  const waiting = armed && armed.until > Date.now() && bridge ? queue[0]?.transport : undefined;
  if (waiting && !opening && !running && !opened.has(waiting) && !chosen.has(waiting)) {
    const devices =
      waiting === 'serial'
        ? ports
        : usb?.filter(d => matches(d, waiting) && (waiting !== 'rockusb' || d.usbVersionSubminor % 2 !== 0));
    if (devices?.length === 1) void toggle(waiting, devices[0]);
  }
  if ((input('reconnect').checked || waiting) && !running && !opening) {
    for (const [id, previous] of chosen) {
      if (opened.has(id) || (waiting && waiting !== id)) continue;
      const devices = id === 'serial' ? (ports ?? []) : (usb ?? []);
      const candidates = devices.filter(
        (d: USBDevice) =>
          d === previous ||
          (id !== 'serial' &&
            previous.serialNumber &&
            previous.serialNumber === d.serialNumber &&
            previous.vendorId === d.vendorId &&
            previous.productId === d.productId &&
            matches(d, id)),
      );
      if (candidates.length === 1) {
        void toggle(id, candidates[0]);
        break;
      }
    }
  }
  const next = Object.fromEntries(
    scope.map(id => [id, id === 'serial' ? !!ports?.length : !!usb?.some(d => matches(d, id))]),
  );
  if (JSON.stringify(next) !== JSON.stringify(available)) {
    available = next;
    updateUi();
    telemetry();
  }
}
async function release(id: TransportId, forget = true) {
  if (forget) chosen.delete(id);
  if (opened.has(id)) {
    generation++;
    evidence.clear();
    cancelArm();
  }
  opened.delete(id);
  if (id === 'serial') return disconnectSerial();
  if (id === 'rockusb' && maskrom) {
    const device = maskrom;
    maskrom = undefined;
    await device.close().catch(() => {});
    return;
  }
  const device = { adb: adbPanel, fastboot: fastbootDev, fel: felDev, rockusb: rockDev }[id];
  if (id === 'adb') adbPanel = null;
  if (id === 'fastboot') fastbootDev = null;
  if (id === 'fel') felDev = null;
  if (id === 'rockusb') rockDev = null;
  if (device) {
    await device.close().catch(() => {});
    logInfo(names[id] + ' released.');
  }
}

async function connect(id: TransportId, known?: USBDevice) {
  if (id === 'serial') {
    if (!serial) throw Error('Use desktop Chrome or Edge over HTTPS for Web Serial.');
    const port = known ?? (await serial.requestPort());
    const baudRate = Number(input('baudSel').value);
    await port.open({ baudRate, bufferSize: 65536, dataBits: 8, stopBits: 1, parity: 'none', flowControl: 'none' });
    serialPort = port;
    serialWriter = port.writable.getWriter();
    try {
      await port.setSignals({ dataTerminalReady: false, requestToSend: false });
    } catch {}
    serialReadLoop = startSerialReading().finally(() => {
      if (serialPort === port) void detached(id, port);
    });
    chosen.set(id, port);
    opened.set(id, port);
  } else {
    if (!navigator.usb) throw Error('Use desktop Chrome or Edge over HTTPS for WebUSB.');
    const filters = id === 'fastboot' ? [FASTBOOT_CLASS_FILTER] : id === 'fel' ? [FEL_FILTER] : rockUsbFilters();
    const d = known ?? (await (id === 'adb' ? Panel.pick() : navigator.usb.requestDevice({ filters })));
    if ([...opened.values()].includes(d)) throw Error('Release the other connection to this device first.');
    try {
      if (id === 'adb') {
        notice('Allow USB debugging on the device if prompted.');
        adbPanel = await Panel.connect(await loadOrCreateAdbKey(keys), d, { authMs: 30000 });
      }
      if (id === 'fastboot') {
        fastbootBulk = await WebUsbBulk.open(d, FASTBOOT_CLASS_FILTER, 1048576);
        fastbootDev = new Fastboot(fastbootBulk);
      }
      if (id === 'fel') {
        felDev = await FelDevice.fromDevice(d);
        await felDev.version();
      }
      if (id === 'rockusb') {
        const requested = queue[0]?.transport === id;
        const boot = requested && queue[0]?.commands[0]?.startsWith('boot-blob ');
        if (embedded && requested && !boot && d.usbVersionSubminor % 2 === 0)
          throw Error('Select a Rockchip Loader device.');
        if (embedded && (boot || d.usbVersionSubminor % 2 === 0)) {
          // Rockchip uses the low bcdUSB bit to distinguish Loader from MaskROM.
          if (d.usbVersionSubminor % 2 !== 0 || !matches(d, id)) throw Error('Select a Rockchip MaskROM device.');
          await d.open();
          if (!d.configuration) await d.selectConfiguration(1);
          maskrom = d;
        } else {
          rockDev = new RockUsbDevice(await openWebUsbRockUsb(d));
          await rockDev.readChipInfo();
        }
      }
      chosen.set(id, d);
      opened.set(id, d);
    } catch (e) {
      await d.close().catch(() => {});
      throw e;
    }
  }
  generation++;
  trouble = undefined;
  notice();
  logInfo(names[id] + ' connected.');
}

async function toggle(id: TransportId, known?: USBDevice) {
  if (running || opening || (embedded && !bridge)) return;
  const link = bridge;
  pause();
  opening = true;
  updateUi();
  notice();
  try {
    if (connectedMap()[id]) await release(id);
    else await connect(id, known);
    if (embedded && bridge !== link) await release(id);
  } catch (e) {
    await release(id);
    if (embedded) {
      const usb = id === 'serial' ? [] : await navigator.usb?.getDevices().catch(() => []);
      const visible = usb?.flatMap(d => {
        if (matches(d, 'rockusb')) return [d.usbVersionSubminor % 2 ? 'loader' : 'maskrom'];
        return ['adb', 'fastboot', 'fel'].filter(t => t !== id && matches(d, t as TransportId));
      })[0];
      const help = connectionHelp(id, e, visible);
      trouble = help.trouble;
      notice(help.text);
      return;
    }
    const hint =
      id === 'fastboot' || id === 'adb'
        ? ' Check the USB cable and device mode. On Windows, check WinUSB in Zadig for ' +
          (id === 'adb' ? 'ADB (ff/42/01).' : 'Fastboot (ff/42/03).')
        : '';
    notice(names[id] + ' connection failed. ' + sanitizeText((e as Error).message) + hint);
  } finally {
    opening = false;
    telemetry();
    updateUi();
    if (!trouble) void scan();
  }
}

async function detached(id: TransportId, device: USBDevice) {
  if (opened.get(id) !== device) return;
  pause();
  if (current?.transport === id) abortCtrl?.abort();
  await release(id, false);
  telemetry();
  updateUi();
  void scan();
}
function watchDevices() {
  for (const api of [navigator.usb, serial]) {
    api?.addEventListener('connect', () => void scan());
    api?.addEventListener('disconnect', (event: USBConnectionEvent) => {
      for (const [id, d] of opened) if (d === (event.device ?? event.target)) void detached(id, d);
      void scan();
    });
  }
}

function pause() {
  if (!autoUntil) return;
  autoUntil = 0;
  void post('auto', { enabled: false }).catch(() => {});
  grantLabel();
}
function grantLabel() {
  const seconds = Math.max(0, Math.ceil((autoUntil - Date.now()) / 1000));
  if (!seconds) autoUntil = 0;
  $('grant').textContent = seconds ? Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0') : 'Off';
  $('grant').className = seconds ? 'pill ok' : 'pill';
  btn('auto').textContent = seconds ? 'Pause automatic reads' : 'Allow basic reads';
}

type Result = {
  saved?: { target: string; size: number; sha256: string };
  stdout?: string;
  exitCode?: number;
  blob?: { id: string; size: number; sha256: string };
};
let result: Result | undefined;
let index = 0,
  seq = 0,
  started = 0,
  lastProgress = 0;
function progress(detail: string, fraction?: number, output = '') {
  if (!current) return;
  const now = Date.now();
  if (fraction !== 1 && now - lastProgress < 250) return;
  lastProgress = now;
  const data = { id: current.id, seq: ++seq, index, detail, fraction, output: sanitizeText(output).slice(-4000) };
  showProgress(data);
  void post('progress', data).catch(() => {});
}
function transfer(phase: string) {
  return (n: number, total: number) => {
    const mib = n / 1048576;
    const rate = (mib * 1000) / Math.max(1, Date.now() - started);
    const pct = total ? ' · ' + Math.round((n * 100) / total) + '%' : '';
    progress(
      phase + ' · ' + mib.toFixed(1) + ' MiB · ' + rate.toFixed(1) + ' MiB/s' + pct,
      total ? n / total : undefined,
    );
  };
}

const runners = {
  serial: runSerialProposal,
  adb: runAdbProposal,
  fastboot: runFastbootProposal,
  fel: runFelProposal,
  rockusb: runRockUsbProposal,
};
async function execute(p: Proposal, automatic = false, backupConfirmed = false, onConnect = false) {
  if (onConnect && (!armed || armed.key !== armKey(p) || armed.until <= Date.now() || !canArm(p))) return;
  if (
    embedded &&
    !(p.transport === 'serial' && p.impact === 'write' && rawScript(p.commands)) &&
    prohibited(p.transport, p.commands)
  ) {
    notice('This command can change protected storage or device settings.');
    return;
  }
  if (embedded && bridge?.diagnosticsOnly !== false && !hostedDiagnostic(p)) return;
  if (running || opening || !connectedMap()[p.transport] || p.id !== queue[0]?.id) return;
  if (!relayReady) return;
  if (automatic && (!canAutoApprove(p) || Date.now() >= autoUntil)) return;
  if (p.impact === 'write' && (!backupConfirmed || !p.backups?.length)) return;
  if (
    embedded &&
    p.impact === 'write' &&
    !p.backups?.every(b => {
      const copy = b.id && evidence.get(b.id);
      return (
        copy &&
        copy.device === opened.get(p.transport) &&
        copy.target === b.target &&
        copy.size === b.size &&
        (!b.sha256 || b.sha256 === copy.sha)
      );
    })
  ) {
    notice('Make a new backup from this connection before writing.');
    return;
  }
  const approvedDevice = opened.get(p.transport);
  const link = bridge;
  const approvedGeneration = generation;
  if (onConnect) armed = undefined;
  approvedHandle = approvedDevice;
  current = p;
  running = true;
  abortCtrl = new AbortController();
  const signal = abortCtrl.signal;
  updateUi();
  const start = Date.now();
  const results: Result[] = [];
  let output = '',
    localError = '',
    error = '';
  try {
    if (p.localSave) {
      const spec = readSpec(p.transport, p.commands[0] ?? '');
      if (!spec) throw Error('Invalid backup request.');
      saveName = backupName(p.frame, spec.target);
      try {
        destination = await chooseDestination(saveName);
      } catch {
        notice('Choose a writable file to start the backup.');
        return;
      }
      signal.throwIfAborted();
      if (!destination && (spec.size ?? 0) > memoryLimit) {
        notice('For backups over 64 MiB use desktop Chrome or Edge with file saving enabled.');
        return;
      }
    }
    if (embedded && (bridge !== link || generation !== approvedGeneration)) throw Error('The connection changed.');
    await post('decision', { id: p.id, decision: 'running', automatic, backupConfirmed, armed: onConnect });
    if (p.unknownEffect) evidence.clear();
    queue = queue.filter(q => q.id !== p.id);
    const heartbeat = setInterval(telemetry, 4000);
    try {
      logInfo((automatic ? 'Automatically approved ' : 'Approved ') + p.title);
      const commands =
        embedded && p.transport === 'serial' && p.impact === 'write' ? p.commands.slice(0, 1) : p.commands;
      for (const [i, cmd] of commands.entries()) {
        signal.throwIfAborted();
        if (
          embedded &&
          (bridge !== link ||
            opened.get(p.transport) !== approvedDevice ||
            (p.impact === 'write' && generation !== approvedGeneration))
        )
          throw Error('Device changed.');
        if (automatic && Date.now() >= autoUntil) throw Error('Automatic approval ended.');
        index = i;
        started = Date.now();
        lastProgress = 0;
        progress('Running');
        result = {};
        const raw = p.localSave
          ? await runLocalSave(p, signal)
          : embedded && p.impact === 'ram-only' && cmd.startsWith('boot-blob ') && p.transport !== 'fastboot'
            ? await runRamBoot(p, signal)
            : await runners[p.transport]({ ...p, commands: [cmd] }, signal);
        result.stdout ??= result.blob ? '' : sanitizeText(raw);
        results.push(result);
        output += sanitizeText(raw);
        lastProgress = 0;
        progress('Finished', 1, output);
        if (result.exitCode !== undefined && result.exitCode !== 0)
          throw Error('Command ' + (i + 1) + ' exited with ' + result.exitCode);
      }
      if (p.transport === 'fastboot' && p.commands.at(-1)?.startsWith('stage-blob ')) await release('fastboot');
    } catch (e) {
      error = sanitizeText((e as Error).message);
      if (p.localSave) {
        localError = error;
        error = 'Local backup stopped before verification.';
      } else if (p.transport === 'serial' && !p.binaryRead && p.impact !== 'write') output += sanitizeText(rxBuffer);
      if (p.binaryRead && p.commands.length > 1)
        error = 'Read ' + (index + 1) + ' of ' + p.commands.length + ' failed. ' + error;
      pause();
    }
    clearInterval(heartbeat);
    const final = {
      id: p.id,
      decision: error ? 'error' : 'completed',
      results: embedded ? results.map(({ blob, exitCode, saved }) => ({ blob, exitCode, saved })) : results,
      output: embedded ? output.slice(-16000) : output,
      error,
      durationMs: Date.now() - start,
    };
    // Retry only delivery of the outcome. Never replay a command after losing a reply.
    let unanswered = 0;
    for (;;) {
      try {
        if (embedded && bridge !== link) throw new RelayRefusal('The room disconnected.');
        await post('decision', final);
        break;
      } catch (e) {
        // A lost confirmation is retried. The room ignores a result it already has.
        if (e instanceof RelayRefusal && !(e.lost && ++unanswered < 10)) throw e;
        notice('Step finished. Waiting to deliver the result to the relay…');
        await sleep(3000);
      }
    }
    notice();
    logInfo(error ? 'Stopped · ' + error : 'Finished · ' + p.title);
    if (error) notice(localError || error);
  } catch (e) {
    pause();
    notice('Could not confirm this step with the relay. Check the observer before retrying. ' + String(e));
  } finally {
    if (embedded && p.impact === 'write' && !queue.some(q => q.id === p.id))
      for (const b of p.backups ?? []) if (b.id) evidence.delete(b.id);
    await destination?.abort().catch(() => {});
    destination = undefined;
    result = undefined;
    abortCtrl = null;
    approvedHandle = undefined;
    current = undefined;
    running = false;
    telemetry();
    updateUi();
  }
}

// Re-encode locally to drop photo metadata. Only the owner's explicit reply uploads it.
async function preparePhoto(file: File) {
  const bitmap = await createImageBitmap(file);
  const scale = Math.min(1, 1600 / Math.max(bitmap.width, bitmap.height));
  const canvas = el('canvas');
  canvas.width = bitmap.width * scale;
  canvas.height = bitmap.height * scale;
  canvas.getContext('2d')!.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  bitmap.close();
  return canvas.toDataURL('image/jpeg', 0.85);
}
function cancelArm() {
  if (!armed) return;
  const id = armed.id;
  armed = undefined;
  void post('arm', { id, enabled: false }).catch(() => {
    notice('Check the connection before approving again.');
  });
  updateUi();
}

async function arm(p: Proposal) {
  if (arming || armed || !canArm(p) || connectedMap()[p.transport]) return;
  const link = bridge;
  const key = armKey(p);
  const until = Date.now() + 15 * 60_000;
  arming = true;
  updateUi();
  try {
    await post('arm', { id: p.id, enabled: true });
    if (bridge !== link || !queue[0] || armKey(queue[0]) !== key) return;
    armed = { id: p.id, key, until };
    void scan();
  } catch {
    notice('Could not arm this step. Review it again.');
  } finally {
    arming = false;
    updateUi();
  }
}

const downloads = new Map<string, { name: string; sha: string; size: number }>();
function showCopy(name: string, sha: string, id?: string) {
  let list = document.getElementById('localCopies');
  if (!list) {
    list = el('div', '', 'stack');
    list.id = 'localCopies';
    $('task').append(list);
  }
  const row = el('div', '', 'handoff');
  row.append(el('strong', name), el('small', 'SHA-256 ' + sha));
  const kept = id && evidence.get(id);
  if (kept) {
    downloads.set(id, { name, sha, size: kept.size });
    const save = el('button', 'Save again');
    save.onclick = () => saveAgain(id);
    row.append(save);
  }
  list.prepend(row);
  if (list.childElementCount > 16) list.lastElementChild?.remove();
}

async function saveAgain(id: string) {
  const copy = downloads.get(id);
  if (!copy || !bridge) {
    notice('Make a new backup on this connection.');
    return;
  }
  try {
    const res = await bridge.download(id);
    if (!res.ok) throw Error();
    const bytes = new Uint8Array(await res.arrayBuffer());
    const hash = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
    if (copy.size !== bytes.length || copy.sha !== [...hash].map(b => b.toString(16).padStart(2, '0')).join(''))
      throw Error();
    downloadCopy(copy.name, bytes);
  } catch {
    notice('The room copy could not be verified. Make a new backup before writing.');
  }
}

function renderQueue() {
  const p = current ?? queue[0];
  const card = step(p, queue.length);
  if (!card || !p) return;
  if (current) {
    const stop = el('button', 'Stop after current operation', 'danger');
    stop.onclick = () => {
      abortCtrl?.abort();
      stop.disabled = true;
    };
    card.append(stop);
    return;
  }
  if (embedded && p.transport === 'serial') {
    const state = board();
    if (p.waitPrompt && !/[#$]$/.test(p.waitPrompt.trim()) && ['linux', 'android', 'recovery'].includes(state))
      card.append(
        el(
          'p',
          'The panel looks like it is running ' +
            (state === 'linux' ? 'Linux' : state === 'android' ? 'Android' : 'Android recovery') +
            ', not U-Boot. This step will probably time out.',
          'warn',
        ),
      );
    if (p.binaryRead || p.localSave) {
      // Two passes, about five characters per byte in md.b, 8N1 framing
      // and roughly 70 paced command characters per 1 KiB chunk.
      const n = p.commands.reduce((sum, cmd) => sum + (readSpec('serial', cmd)?.size ?? 0), 0);
      const seconds = 2 * n * ((5 * 10) / Number(input('baudSel').value) + ((p.paceMs ?? 4) * 70) / 1024000);
      card.append(
        el('p', 'Two serial reads take about ' + Math.max(1, Math.ceil(seconds / 60)) + ' min. Retries take longer.'),
      );
    }
    if (p.impact === 'write')
      card.append(
        el(
          'p',
          (p.commands[0]?.startsWith('flash-blob ')
            ? 'This loads the file into RAM and verifies the write by reading it back. '
            : 'Raw MMC block numbers are hexadecimal. ') + 'This can prevent the panel from starting.',
          'warn',
        ),
      );
  }
  if (armed) {
    const cancel = el('button', 'Cancel');
    cancel.onclick = cancelArm;
    card.append(
      el(
        'p',
        'Ready. This runs once, as soon as the panel connects. Expires at ' +
          new Date(armed.until).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }) +
          '.',
        'warn',
      ),
      cancel,
    );
    if (connectedMap()[p.transport] && !opening && !running && !arming)
      queueMicrotask(() => void execute(p, false, false, true));
    return;
  }
  const action = p.kind === 'action';
  const note = el('input');
  note.type = 'text';
  note.dataset.id = p.id;
  note.placeholder = action ? 'Optional reply' : 'Optional reason for declining';
  note.maxLength = 1000;
  const photo = el('img');
  let later: HTMLButtonElement | undefined;
  const yes = el(
    'button',
    action ? 'Done' : p.impact === 'write' ? 'Approve write' : p.localSave ? 'Approve & save' : 'Approve & send',
    'primary' + (p.impact === 'write' ? ' danger' : ''),
  );
  const no = el('button', action ? 'Didn’t work' : 'Decline');
  const ready = !action && connectedMap()[p.transport];
  if (embedded && p.localSave && !('showSaveFilePicker' in window))
    card.append(
      el(
        'p',
        'Only downloads up to 64 MiB are available here. For larger backups use desktop Chrome or Edge with file saving enabled.',
        'warn',
      ),
    );
  const blocked = running || opening || arming || !relayReady;
  no.disabled = yes.disabled = blocked;
  const ack = el('input');
  let attachment: Prepared | undefined;
  if (p.attachment) {
    yes.disabled = true;
    yes.textContent = p.attachment === 'screenshot' ? 'Share screenshot' : 'Share file';
    note.placeholder = 'Optional reason for declining';
    no.textContent = 'Decline';
    card.append(el('p', warning));
    if (p.attachment !== 'artifact') {
      const size = el('small');
      if (p.path) card.append(el('pre', p.path));
      card.append(size);
      const preview = el(
        'button',
        adbPanel ? (p.path ? 'Read file from device' : 'Preview screenshot') : 'Connect ADB',
      );
      preview.disabled = blocked;
      photo.hidden = true;
      photo.alt = 'Panel screenshot preview';
      preview.onclick = async () => {
        if (!adbPanel) return void toggle('adb');
        preview.disabled = yes.disabled = photo.hidden = true;
        size.textContent = '';
        attachment = undefined;
        try {
          attachment = await capture(adbPanel, p.path, AbortSignal.timeout(120000));
          if (attachment.preview) {
            photo.src = attachment.preview;
            photo.hidden = false;
            preview.textContent = 'Retake screenshot';
          }
          size.textContent = attachment.blob.size.toLocaleString() + ' bytes';
          yes.disabled = false;
        } catch {
          notice('Could not read from ADB. Check the device and file size (256 MiB maximum).');
        }
        preview.disabled = false;
      };
      card.append(preview, photo);
    } else {
      const file = el('input');
      file.type = 'file';
      file.onchange = async () => {
        yes.disabled = file.disabled = true;
        attachment = undefined;
        try {
          if (file.files?.[0]) attachment = selectedFile(file.files[0]);
        } catch {
          notice('Choose a nonempty file up to 256 MiB.');
        }
        file.disabled = false;
        yes.disabled = !attachment || blocked;
      };
      card.append(el('small', 'Select a file up to 256 MiB.'), file);
    }
  } else if (action) {
    const file = el('input');
    file.type = 'file';
    file.accept = 'image/*';
    const label = el('label', 'Optional photo · Check for private details before sending');
    label.append(file);
    photo.hidden = true;
    file.onchange = async () => {
      yes.disabled = no.disabled = true;
      photo.hidden = true;
      try {
        if (file.files?.[0]) {
          photo.src = await preparePhoto(file.files[0]);
          photo.hidden = false;
        }
      } catch {
        notice('This photo could not be opened.');
      }
      yes.disabled = no.disabled = false;
    };
    card.append(label, photo);
  } else if (!ready) {
    const target = names[p.transport];
    const info = el('div', '', 'handoff');
    info.append(
      el('strong', (Object.values(connectedMap()).some(Boolean) ? 'Switch to ' : 'Connect ') + target),
      p.transport === 'serial'
        ? 'Select the UART port at the baud rate shown in Connections.'
        : 'Choose the device in ' + target + ' mode. You’ll review the commands again before sending.',
    );
    card.append(info);
    yes.textContent = 'Connect ' + target;
    if (embedded && canArm(p)) {
      later = el('button', 'Run when it connects');
      later.disabled = blocked;
      later.onclick = () => arm(p);
      card.append(
        el(
          'small',
          'Does the panel only show up for a few seconds? Approve this read now, and it runs once as soon as you connect. Only connect the panel this is for.',
        ),
      );
    }
  } else if (p.impact === 'write') {
    if (!p.backups?.length) {
      yes.disabled = true;
      card.append(el('p', 'Missing verified backup. Decline this request and ask the engineer to back up the target.'));
    } else {
      ack.type = 'checkbox';
      const label = el('label', '', 'row');
      const copies = p.backups.map(b => (b.id ? evidence.get(b.id) : undefined));
      if (embedded && copies.some(copy => !copy)) {
        card.append(el('p', 'Make a new backup on this connection before writing.', 'warn'));
      }
      label.append(
        ack,
        embedded
          ? 'I still have the listed backup files on this computer and agree to write to this panel.'
          : 'I have a separate copy of the backup, recognize this device and agree to write to the listed target.',
      );
      if (embedded)
        copies.forEach((copy, i) => {
          if (!copy) return;
          const row = el('div', '', 'handoff');
          const save = el('button', 'Save again');
          const backup = p.backups?.[i]?.id;
          save.disabled = !backup;
          save.onclick = () => (backup ? saveAgain(backup) : undefined);
          row.append(el('strong', copy.name), el('small', 'SHA-256 ' + copy.sha), save);
          card.append(row);
        });
      yes.disabled = true;
      ack.onchange = () => {
        yes.disabled = blocked || !ack.checked || (embedded && copies.some(copy => !copy));
      };
      card.append(label);
    }
  }
  const reply = async (accepted: boolean) => {
    yes.disabled = no.disabled = true;
    const controls = card.querySelectorAll<HTMLInputElement | HTMLButtonElement>('input, button');
    controls.forEach(control => {
      control.disabled = true;
    });
    try {
      const uploaded =
        !accepted || p.attachment || photo.hidden || !action
          ? undefined
          : await uploadVerifiedBlob(Uint8Array.from(atob(photo.src.split(',')[1]!), c => c.charCodeAt(0)));
      const message = sanitizeText(note.value.trim());
      if (accepted && attachment) await shareFile(p.id, attachment, packet => post('file', packet));
      else
        await post('decision', {
          id: p.id,
          decision: accepted ? 'completed' : 'rejected',
          output: accepted ? message : '',
          reason: accepted ? '' : message,
          photo: uploaded?.id,
        });
      logInfo((accepted ? 'Done · ' : 'Declined · ') + p.title);
      queue = queue.filter(item => item.id !== p.id);
      updateUi();
    } catch (e) {
      notice(String(e));
      controls.forEach(control => {
        control.disabled = false;
      });
      yes.disabled = !!p.attachment && !attachment;
    }
  };
  yes.onclick = () => {
    if (action) void reply(true);
    else if (!ready) void toggle(p.transport);
    else void execute(p, false, ack.checked);
  };
  no.onclick = () => void reply(false);
  const buttons = el('div', '', 'row');
  buttons.append(yes, ...(later ? [later] : []), no);
  card.append(note, buttons);
  if (ready && !blocked && autoUntil > Date.now() && canAutoApprove(p)) queueMicrotask(() => void execute(p, true));
}

let lastView = '';
function updateUi() {
  const c = connectedMap();
  const busy = running || opening;
  const wanted =
    current?.transport ?? (queue[0]?.attachment && queue[0].attachment !== 'artifact' ? 'adb' : queue[0]?.transport);
  connections(scope, c, available, wanted, toggle, busy);
  $('sharing').hidden = !scope.length;
  btn('shareTerm').disabled = !relayReady && !feed.enabled();
  $('serialOptions').hidden = !scope.includes('serial') || (!c.serial && wanted !== 'serial');
  btn('btn-catch').disabled = !c.serial || (busy && btn('btn-catch').textContent !== 'Stop catch');
  input('baudSel').disabled = c.serial || busy;
  btn('btnKillAll').disabled = busy || !chosen.size;
  input('manualCmd').disabled = btn('btnSendManual').disabled = !c.serial || busy;
  btn('btnClear').disabled = busy;
  btn('auto').disabled = !autoUntil && (!relayReady || !Object.values(c).some(Boolean));
  $('readOptions').hidden = !autoUntil && !ids.some(id => id !== 'serial' && c[id]);
  const manual = input('manualCmd').parentElement;
  if (embedded && manual) manual.hidden = bridge?.diagnosticsOnly !== false;
  const key = JSON.stringify([
    current?.id,
    queue[0] && armKey(queue[0]),
    armed?.until,
    arming,
    board(),
    queue.length,
    c[wanted],
    busy,
    relayReady,
    !!autoUntil,
  ]);
  if (key !== lastView) {
    const prior = $('queue').querySelector<HTMLInputElement>('input[type="text"]');
    const same = prior && prior.dataset.id === queue[0]?.id;
    lastView = key;
    renderQueue();
    const next = $('queue').querySelector<HTMLInputElement>('input[type="text"]');
    if (same && next) next.value = prior.value;
  }
}

function ownerPage() {
  input('tokenInput').value = token();
  btn('btnReconnectRelay').onclick = () => {
    location.search = '?token=' + encodeURIComponent(input('tokenInput').value.trim());
  };
  btn('shareTerm').onclick = () => {
    if (feed.enabled()) feed.stop();
    else feed.start(fullTranscript, input('recent').checked);
  };
  btn('btnKillAll').onclick = async () => {
    feed.stop();
    pause();
    cancelArm();
    chosen.clear();
    opening = true;
    updateUi();
    await Promise.all(ids.map(id => release(id)));
    opening = false;
    telemetry();
    updateUi();
  };
  btn('sendNote').onclick = async () => {
    const note = input('note');
    if (!note.value.trim()) return;
    try {
      await post('note', { note: sanitizeText(note.value) });
      note.value = '';
      logInfo('Note sent.');
    } catch (e) {
      notice(String(e));
    }
  };
  btn('auto').onclick = async () => {
    if (autoUntil) {
      pause();
      updateUi();
      return;
    }
    btn('auto').disabled = true;
    try {
      await post('auto', { enabled: true });
      autoUntil = Date.now() + grantMs;
      grantLabel();
    } catch (e) {
      notice(String(e));
    }
    updateUi();
  };
  updateUi();
  if (!token()) {
    online(false, 'Missing token');
    $<HTMLDetailsElement>('settings').open = true;
    notice('Open the private link from your engineer or enter the session token.');
    return;
  }
  if (embedded) return;
  watchDevices();
  const es = new EventSource(endpoint('events'));
  let revision = 0;
  function receive(list: Proposal[]) {
    queue = list;
    relayReady = true;
    online(true);
    updateUi();
  }
  es.addEventListener('hello', e => {
    scope = JSON.parse(e.data).scope;
    void scan();
    telemetry();
  });
  es.addEventListener('queue', e => {
    revision++;
    receive(JSON.parse(e.data));
  });
  es.onerror = () => {
    relayReady = false;
    pause();
    online(false);
    updateUi();
  };
  async function poll() {
    const before = revision;
    try {
      const response = await fetch(endpoint('pending'), { signal: AbortSignal.timeout(4500) });
      if (!response.ok) {
        notice('Check your session link or token.');
        throw Error();
      }
      const data = await response.json();
      if (before === revision) {
        scope = data.scope;
        receive(data.proposals);
      }
    } catch {
      if (before === revision) {
        relayReady = false;
        pause();
        online(false);
        updateUi();
      }
    }
  }
  void poll();
  setInterval(() => {
    void poll();
    void scan();
  }, 4000);
  setInterval(grantLabel, 1000);
  addEventListener('pageshow', e => {
    if (e.persisted) location.reload();
  });
  addEventListener('pagehide', () => {
    feed.stop();
    es.close();
    autoUntil = 0;
    navigator.sendBeacon(endpoint('leave'));
  });
}
if (!embedded) {
  if (adminMode) admin();
  else ownerPage();
}

// Gather owns the WebSocket. It never receives a reference to a USB handle.
let initialized = false;
export function attachGather(link: GatherTransport) {
  if (!embedded) throw Error('Expected the Gather device panel.');
  bridge = link;
  scope = ids;
  if (!initialized) {
    initialized = true;
    ownerPage();
    watchDevices();
    setInterval(() => {
      if (bridge && (chosen.size || armed)) void scan();
    }, 4000);
    setInterval(() => {
      grantLabel();
      if (armed && armed.until <= Date.now()) cancelArm();
    }, 1000);
  }
  relayReady = true;
  online(true);
  telemetry();
  updateUi();
  void scan();
  return {
    receive(proposal?: Proposal) {
      if (bridge !== link) return;
      const allowed = link.diagnosticsOnly === false || hostedDiagnostic(proposal);
      queue = proposal?.status === 'pending' && allowed ? [proposal] : [];
      if (armed && (!queue[0] || armKey(queue[0]) !== armed.key || !queue[0].armedUntil)) cancelArm();
      if (queue[0]?.transport === 'serial') observeSerial('');
      if (proposal && !allowed) notice('Only supported diagnostic reads are available here.');
      updateUi();
    },
    async close() {
      if (bridge !== link) return;
      feed.stop();
      pause();
      cancelArm();
      document.getElementById('localCopies')?.remove();
      downloads.clear();
      trouble = undefined;
      bridge = undefined;
      // Let a verified write complete its local read-back even if the relay vanishes.
      if (current?.impact === 'write') {
        while (running) await sleep(100);
      } else abortCtrl?.abort();
      relayReady = false;
      queue = [];
      chosen.clear();
      await Promise.all(ids.map(id => release(id)));
      online(false, 'Disconnected');
      updateUi();
    },
  };
}
