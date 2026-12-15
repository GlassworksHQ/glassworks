/// <reference types="w3c-web-usb" preserve="true" />
import { MemoryKeyStorage, Panel, loadOrCreateAdbKey } from '@glassworks/adb';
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

const FASTBOOT_CLASS_FILTER: USBDeviceFilter = { classCode: 0xff, subclassCode: 0x42, protocolCode: 0x03 };

const term = $<HTMLPreElement>('term');
// Serial state
let serialPort: any = null;
let serialReader: ReadableStreamDefaultReader<Uint8Array> | null = null;
let serialWriter: WritableStreamDefaultWriter<Uint8Array> | null = null;
let serialReadLoop: Promise<void> | null = null;
let rxBuffer = '';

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
const evidence = new Map<string, USBDevice>();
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
          if (running) rxBuffer += text;
          appendTerm(text);
          if (current?.transport === 'serial' && Date.now() - lastProgress > 250)
            progress('Receiving', undefined, rxBuffer.slice(0, rxBuffer.lastIndexOf('\n') + 1));
        }
      }
    } catch (e) {
      if (!serialPort) return;
      await sleep(100);
      logInfo(`Serial read notice: ${(e as Error).message} (recovering…)`);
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
  const resp =
    bridge && current
      ? await bridge.upload(bytes, localSha, current.id, index)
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
    if (meta.id !== current.id || !device || device !== approvedHandle || !bridge)
      throw Error('The device disconnected during backup.');
    evidence.set(meta.id, device);
    const link = document.createElement('a');
    link.href = URL.createObjectURL(new Blob([bytes as BlobPart]));
    link.download = 'gather-backup-' + meta.id + '.bin';
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 30000);
  }
  if (result) result.blob = meta;
  return meta;
}

// --- Per-transport proposal executors ---

async function runSerialProposal(p: Proposal, sig: AbortSignal): Promise<string> {
  if (!serialPort) throw new Error('UART Serial is not connected.');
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
      await adbPanel.push(remotePath, bytes, 0o644, transfer('Sending'));
      if (embedded) {
        const back = await adbPanel.pull(remotePath, { signal: AbortSignal.timeout(120000), maxBytes: bytes.length });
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
      const bytes = await adbPanel.pull(remotePath, {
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
        const bytes = await fetchVerifiedBlob(id!, sha!);
        await fastbootDev.bootBlob(new Blob([bytes as BlobPart]), fraction => progress('Booting from RAM', fraction));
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
  const [, first, firstSha, second, secondSha] = p.commands[0]!.split(' ');
  const init = await fetchVerifiedBlob(first!, firstSha!);
  const loader = await fetchVerifiedBlob(second!, secondSha!);
  try {
    if (p.transport === 'fel' && felDev) {
      await bootUboot(felDev, init, loader, fraction => progress('Loading U-Boot', fraction));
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

class RelayRefusal extends Error {}
async function post(path: string, body: unknown) {
  if (embedded) {
    if (!bridge) throw new RelayRefusal('Gather disconnected.');
    try {
      return await bridge.send(path, body);
    } catch {
      throw new RelayRefusal('Gather could not confirm the request. Do not retry an uncertain operation.');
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
  void post('telemetry', { transports: connectedMap(), available, baudRate: Number(input('baudSel').value) }).catch(
    () => online(false),
  );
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
    if (embedded && devices && !devices.includes(d) && !opening && !running) {
      await detached(id, d);
      return;
    }
  }
  // A reboot may replace the WebUSB wrapper. Never send device identity to the relay.
  if (input('reconnect').checked && !running && !opening) {
    for (const [id, previous] of chosen) {
      if (opened.has(id)) continue;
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
  for (const [key, device] of evidence) if (device === opened.get(id)) evidence.delete(key);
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
      if (id === 'fastboot') fastbootDev = await Fastboot.fromDevice(d);
      if (id === 'fel') {
        felDev = await FelDevice.fromDevice(d);
        await felDev.version();
      }
      if (id === 'rockusb') {
        if (embedded && queue[0]?.transport === id && queue[0].commands[0]?.startsWith('boot-blob ')) {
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
    void scan();
  }
}

async function detached(id: TransportId, device: USBDevice) {
  if (opened.get(id) !== device) return;
  pause();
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

type Result = { stdout?: string; exitCode?: number; blob?: { id: string; size: number; sha256: string } };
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
async function execute(p: Proposal, automatic = false, backupConfirmed = false) {
  if (embedded && bridge?.diagnosticsOnly !== false && !hostedDiagnostic(p)) return;
  if (running || opening || !connectedMap()[p.transport] || p.id !== queue[0]?.id) return;
  if (!relayReady) return;
  if (automatic && (!canAutoApprove(p) || Date.now() >= autoUntil)) return;
  if (p.impact === 'write' && (!backupConfirmed || !p.backups?.length)) return;
  if (
    embedded &&
    p.impact === 'write' &&
    !p.backups?.every(b => b.id && evidence.has(b.id) && evidence.get(b.id) === opened.get(p.transport))
  ) {
    notice('Make a new backup from this connection before writing.');
    return;
  }
  const approvedDevice = opened.get(p.transport);
  approvedHandle = approvedDevice;
  current = p;
  running = true;
  abortCtrl = new AbortController();
  const signal = abortCtrl.signal;
  updateUi();
  const start = Date.now();
  const results: Result[] = [];
  let output = '',
    error = '';
  try {
    await post('decision', { id: p.id, decision: 'running', automatic, backupConfirmed });
    queue = queue.filter(q => q.id !== p.id);
    const heartbeat = setInterval(telemetry, 4000);
    try {
      logInfo((automatic ? 'Automatically approved ' : 'Approved ') + p.title);
      for (const [i, cmd] of p.commands.entries()) {
        signal.throwIfAborted();
        if (embedded && opened.get(p.transport) !== approvedDevice) throw Error('Device changed.');
        if (automatic && Date.now() >= autoUntil) throw Error('Automatic approval ended.');
        index = i;
        started = Date.now();
        lastProgress = 0;
        progress('Running');
        result = {};
        const raw =
          embedded && p.impact === 'ram-only' && cmd.startsWith('boot-blob ') && p.transport !== 'fastboot'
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
      if (p.transport === 'serial') output += sanitizeText(rxBuffer);
      pause();
    }
    clearInterval(heartbeat);
    const final = {
      id: p.id,
      decision: error ? 'error' : 'completed',
      results: embedded ? results.map(({ blob, exitCode }) => ({ blob, exitCode })) : results,
      output: embedded ? output.slice(-16000) : output,
      error,
      durationMs: Date.now() - start,
    };
    // Retry only delivery of the outcome. Never replay a command after losing a reply.
    for (;;) {
      try {
        await post('decision', final);
        break;
      } catch (e) {
        if (e instanceof RelayRefusal) throw e;
        notice('Step finished. Waiting to deliver the result to the relay…');
        await sleep(3000);
      }
    }
    notice();
    logInfo(error ? 'Stopped · ' + error : 'Finished · ' + p.title);
    if (error) notice(error);
  } catch (e) {
    pause();
    notice('Could not confirm this step with the relay. Check the observer before retrying. ' + String(e));
  } finally {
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
  const action = p.kind === 'action';
  const note = el('input');
  note.type = 'text';
  note.dataset.id = p.id;
  note.placeholder = action ? 'Optional reply' : 'Optional reason for declining';
  note.maxLength = 1000;
  const photo = el('img');
  const yes = el(
    'button',
    action ? 'Done' : p.impact === 'write' ? 'Approve write' : 'Approve & send',
    'primary' + (p.impact === 'write' ? ' danger' : ''),
  );
  const no = el('button', action ? 'Didn’t work' : 'Decline');
  const ready = !action && connectedMap()[p.transport];
  const blocked = running || opening || !relayReady;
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
  } else if (p.impact === 'write') {
    if (!p.backups?.length) {
      yes.disabled = true;
      card.append(el('p', 'Missing verified backup. Decline this request and ask the engineer to back up the target.'));
    } else {
      ack.type = 'checkbox';
      const label = el('label', '', 'row');
      label.append(
        ack,
        'I have a separate copy of the backup, recognize this device and agree to write to the listed target.',
      );
      yes.disabled = true;
      ack.onchange = () => {
        yes.disabled = blocked || !ack.checked;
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
  buttons.append(yes, no);
  card.append(note, buttons);
  if (ready && !blocked && autoUntil > Date.now() && canAutoApprove(p)) queueMicrotask(() => execute(p, true));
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
  if (embedded) input('manualCmd').parentElement!.hidden = bridge?.diagnosticsOnly !== false;
  const key = JSON.stringify([
    current?.id,
    queue[0]?.id,
    queue.length,
    wanted && c[wanted],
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
      if (bridge && chosen.size) void scan();
    }, 4000);
    setInterval(grantLabel, 1000);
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
      if (proposal && !allowed) notice('Only supported diagnostic reads are available here.');
      updateUi();
    },
    async close() {
      if (bridge !== link) return;
      feed.stop();
      pause();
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
