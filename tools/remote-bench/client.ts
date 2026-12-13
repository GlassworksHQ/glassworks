/// <reference types="w3c-web-usb" preserve="true" />
import { MemoryKeyStorage, Panel, loadOrCreateAdbKey } from '@glassworks/adb';
import { Fastboot } from '@glassworks/fastboot';
import { FelDevice, hex as felHex } from '@glassworks/fel';
import { RockUsbDevice, openWebUsbRockUsb, parseGpt, rockUsbFilters } from '@glassworks/rockusb';

type TransportId = 'serial' | 'adb' | 'fastboot' | 'fel' | 'rockusb';
type Impact = 'read-only' | 'ram-only' | 'write';

interface Proposal {
  id: string;
  transport: TransportId;
  title: string;
  explanation: string;
  impact: Impact;
  commands: string[];
  waitPrompt?: string;
  timeoutMs?: number;
  paceMs?: number;
}

const FASTBOOT_CLASS_FILTER: USBDeviceFilter = { classCode: 0xff, subclassCode: 0x42, protocolCode: 0x03 };

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const term = $<HTMLPreElement>('term');
const queueEl = $<HTMLDivElement>('queue');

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

// UI & relay state
let fullTranscript = '';
let rxChars = 0;
let running = false;
let abortCtrl: AbortController | null = null;
let eventSource: EventSource | null = null;
let pollTimer: ReturnType<typeof setInterval> | null = null;
const pending = new Map<string, Proposal>();
const handledIds = new Set<string>();

const urlToken = new URLSearchParams(location.search).get('token') || '';
$<HTMLInputElement>('tokenInput').value = urlToken;

const hasSerial = 'serial' in navigator;
const hasUsb = 'usb' in navigator;
if (!hasSerial && !hasUsb) {
  const n = $('supportNotice');
  n.hidden = false;
  n.textContent = 'Neither WebSerial nor WebUSB is available here. Open this page over HTTPS (or localhost) in desktop Chrome or Edge.';
}

const token = () => $<HTMLInputElement>('tokenInput').value.trim();

function appendTerm(text: string, meta = false) {
  fullTranscript += text;
  const atBottom = term.scrollHeight - term.scrollTop - term.clientHeight < 40;
  term.textContent += text;
  if (atBottom) term.scrollTop = term.scrollHeight;
  $<HTMLButtonElement>('btnSaveSan').disabled = fullTranscript.length === 0;
  $<HTMLButtonElement>('btnSaveRaw').disabled = fullTranscript.length === 0;
  if (!meta) {
    rxChars += text.length;
    $('rxCounter').textContent = `${rxChars.toLocaleString()} chars`;
  }
}

const logInfo = (msg: string) => appendTerm(`\n[bench] ${msg}\n`, true);

function sanitizeText(raw: string): string {
  if (!$<HTMLInputElement>('redactToggle').checked) return raw;
  let out = raw;
  const extras = $<HTMLInputElement>('redactExtra').value
    .split(',').map(s => s.trim()).filter(s => s.length >= 3);
  for (const s of extras) out = out.split(s).join('[redacted]');
  out = out.replace(/(androidboot\.serialno=)[^\s'"]+/g, '$1[redacted]');
  out = out.replace(/(androidboot\.btmacaddr=)[^\s'"]+/g, '$1[redacted]');
  out = out.replace(/(androidboot\.vbmeta\.device=)[^\s'"]+/g, '$1[redacted]');
  out = out.replace(/(androidboot\.vbmeta\.digest=)[^\s'"]+/g, '$1[redacted]');
  out = out.replace(/(serial#=)[^\r\n]+/g, '$1[redacted]');
  out = out.replace(/\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b/g, '[GUID-redacted]');
  out = out.replace(/\b(?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}\b/g, '[MAC-redacted]');
  return out;
}

function connectedMap(): Record<TransportId, boolean> {
  return {
    serial: Boolean(serialPort),
    adb: Boolean(adbPanel),
    fastboot: Boolean(fastbootDev),
    fel: Boolean(felDev),
    rockusb: Boolean(rockDev),
  };
}

function updateUi() {
  const c = connectedMap();
  const anyConnected = Object.values(c).some(Boolean);
  for (const id of ['serial', 'adb', 'fastboot', 'fel', 'rockusb'] as TransportId[]) {
    $(`card-${id}`).dataset.connected = String(c[id]);
    const pill = $(`pill-${id}`);
    pill.textContent = c[id] ? 'Connected' : 'Off';
    pill.className = c[id] ? 'pill ok' : 'pill';
    const btn = $<HTMLButtonElement>(`btn-${id}`);
    btn.textContent = c[id] ? 'Disconnect' : id === 'serial' ? 'Connect' : `Connect ${id.toUpperCase()}`;
    btn.className = c[id] ? 'danger' : 'primary';
    const supported = id === 'serial' ? hasSerial : hasUsb;
    btn.disabled = running || !supported;
  }
  $<HTMLButtonElement>('btn-catch').disabled = !c.serial || running;
  $<HTMLButtonElement>('btnKillAll').disabled = !anyConnected;
  $<HTMLInputElement>('manualCmd').disabled = !c.serial || running;
  $<HTMLButtonElement>('btnSendManual').disabled = !c.serial || running;
  renderQueue();
}

async function postTelemetry() {
  const tok = token();
  if (!tok) return;
  const c = connectedMap();
  try {
    await fetch(`/session/${encodeURIComponent(tok)}/telemetry`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        browserConnected: true,
        serialConnected: c.serial,
        transports: c,
        baudRate: Number($<HTMLSelectElement>('baudSel').value),
      }),
    });
  } catch {}
}

async function postDecision(payload: Record<string, unknown>) {
  const tok = token();
  if (!tok) return;
  await fetch(`/session/${encodeURIComponent(tok)}/decision`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
  });
}

function ingestProposal(p: Proposal) {
  if (handledIds.has(p.id) || pending.has(p.id)) return;
  pending.set(p.id, p);
  logInfo(`New ${p.transport.toUpperCase()} proposal [${p.impact}]: ${p.title}`);
  renderQueue();
}

async function pollPending() {
  const tok = token();
  if (!tok) return;
  try {
    const res = await fetch(`/session/${encodeURIComponent(tok)}/pending`, { cache: 'no-store' });
    if (!res.ok) return;
    $('relayPill').textContent = 'Relay: connected';
    $('relayPill').className = 'pill ok';
    const data = await res.json();
    if (Array.isArray(data.proposals)) {
      for (const p of data.proposals) ingestProposal(p as Proposal);
    }
  } catch {}
}

function connectRelay() {
  if (eventSource) { eventSource.close(); eventSource = null; }
  if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
  const tok = token();
  if (!tok) {
    $('relayPill').textContent = 'Relay: missing token';
    $('relayPill').className = 'pill warn';
    return;
  }
  const es = new EventSource(`/session/${encodeURIComponent(tok)}/events`);
  eventSource = es;
  es.addEventListener('hello', () => {
    $('relayPill').textContent = 'Relay: connected';
    $('relayPill').className = 'pill ok';
    postTelemetry();
    pollPending();
  });
  es.addEventListener('proposal', (ev: MessageEvent) => {
    try { ingestProposal(JSON.parse(ev.data) as Proposal); } catch {}
  });
  es.onerror = () => {
    $('relayPill').textContent = 'Relay: polling fallback';
    $('relayPill').className = 'pill ok';
  };
  pollPending();
  pollTimer = setInterval(pollPending, 1500);
}

const sleep = (ms: number, signal?: AbortSignal) => new Promise<void>((resolve, reject) => {
  if (signal?.aborted) return reject(new DOMException('Aborted', 'AbortError'));
  const t = setTimeout(resolve, ms);
  signal?.addEventListener('abort', () => { clearTimeout(t); reject(new DOMException('Aborted', 'AbortError')); }, { once: true });
});

async function startSerialReading() {
  const decoder = new TextDecoder('utf-8');
  while (serialPort && serialPort.readable) {
    serialReader = serialPort.readable.getReader();
    try {
      while (true) {
        const { value, done } = await serialReader!.read();
        if (done) return;
        if (value) {
          const text = decoder.decode(value, { stream: true });
          rxBuffer += text;
          appendTerm(text);
        }
      }
    } catch (e) {
      if (!serialPort) return;
      logInfo(`Serial read notice: ${(e as Error).message} (recovering…)`);
    } finally {
      try { serialReader?.releaseLock(); } catch {}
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

async function waitForPrompt(promptStr: string, timeoutMs: number, signal?: AbortSignal, interrupt = false): Promise<string> {
  const deadline = Date.now() + timeoutMs;
  let lastPoke = 0;
  while (Date.now() < deadline) {
    if (signal?.aborted) throw new DOMException('Aborted', 'AbortError');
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
  const partial = rxBuffer;
  rxBuffer = '';
  if (!promptStr) return partial;
  throw new Error(`Timed out after ${timeoutMs} ms waiting for "${promptStr}".`);
}

function hexdump(bytes: Uint8Array, baseAddr = 0): string {
  const lines: string[] = [];
  for (let off = 0; off < bytes.length; off += 16) {
    const slice = bytes.subarray(off, Math.min(off + 16, bytes.length));
    const hex = [...slice].map(b => b.toString(16).padStart(2, '0')).join(' ').padEnd(47, ' ');
    const asc = [...slice].map(b => (b >= 0x20 && b < 0x7f ? String.fromCharCode(b) : '.')).join('');
    lines.push(`${(baseAddr + off).toString(16).padStart(8, '0')}: ${hex}  ${asc}`);
  }
  return lines.join('\n') + '\n';
}

async function fetchVerifiedBlob(blobId: string, wantSha: string): Promise<Uint8Array> {
  const resp = await fetch(`/session/${encodeURIComponent(token())}/blobs/${encodeURIComponent(blobId)}`, { cache: 'no-store' });
  if (!resp.ok) throw new Error(`Failed to fetch blob ${blobId}: HTTP ${resp.status}`);
  const bytes = new Uint8Array(await resp.arrayBuffer());
  const digestBuf = await crypto.subtle.digest('SHA-256', bytes);
  const gotSha = [...new Uint8Array(digestBuf)].map(b => b.toString(16).padStart(2, '0')).join('');
  if (gotSha !== wantSha.toLowerCase()) {
    throw new Error(`Blob SHA-256 mismatch! Expected ${wantSha}, got ${gotSha}`);
  }
  return bytes;
}

async function uploadVerifiedBlob(bytes: Uint8Array): Promise<{ id: string; size: number; sha256: string }> {
  const digestBuf = await crypto.subtle.digest('SHA-256', bytes as BufferSource);
  const localSha = [...new Uint8Array(digestBuf)].map(b => b.toString(16).padStart(2, '0')).join('');
  const resp = await fetch(`/session/${encodeURIComponent(token())}/blobs`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/octet-stream' },
    body: bytes as BodyInit,
  });
  if (!resp.ok) throw new Error(`Blob upload failed: HTTP ${resp.status}`);
  const meta = await resp.json() as { id: string; size: number; sha256: string };
  if (meta.sha256 !== localSha || meta.size !== bytes.byteLength) {
    throw new Error(`Uploaded blob integrity mismatch! Expected ${localSha} (${bytes.byteLength}), got ${meta.sha256} (${meta.size})`);
  }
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
      parts.push('$ reboot:bootloader -> OK\n');
      continue;
    }
    if (cmd.startsWith('push-blob ')) {
      const [, blobId, wantSha, remotePath] = cmd.trim().split(/\s+/);
      if (!blobId || !wantSha || !remotePath) {
        throw new Error('push-blob requires: push-blob <id> <sha256> <remotePath>');
      }
      appendTerm(`[adb] downloading & verifying blob ${blobId}...\n`);
      const bytes = await fetchVerifiedBlob(blobId, wantSha);
      appendTerm(`[adb] pushing ${bytes.length} bytes to ${remotePath}...\n`);
      await adbPanel.push(remotePath, bytes, 0o644);
      const line = `$ push-blob ${remotePath} (${bytes.length} bytes, sha256 verified) -> OK\n`;
      appendTerm(line);
      parts.push(line);
      continue;
    }
    if (cmd.startsWith('pull-blob ')) {
      const [, remotePath, maxStr] = cmd.trim().split(/\s+/);
      if (!remotePath) throw new Error('pull-blob requires: pull-blob <remotePath> [maxBytes]');
      const maxBytes = maxStr ? Number.parseInt(maxStr, 10) : undefined;
      appendTerm(`[adb] pulling ${remotePath}...\n`);
      const bytes = await adbPanel.pull(remotePath, {
        signal: AbortSignal.any([sig, AbortSignal.timeout(p.timeoutMs ?? 120000)]),
        ...(maxBytes && Number.isFinite(maxBytes) ? { maxBytes } : {}),
      });
      appendTerm(`[adb] uploading ${bytes.byteLength} bytes to relay...\n`);
      const meta = await uploadVerifiedBlob(bytes);
      const line = `$ pull-blob ${remotePath} -> blob:${meta.id} ${meta.size} ${meta.sha256}\n`;
      appendTerm(line);
      parts.push(line);
      continue;
    }
    const r = await adbPanel.run(cmd, AbortSignal.any([sig, AbortSignal.timeout(p.timeoutMs ?? 20000)]));
    const block = `$ ${cmd}\n${r.out}${r.out.endsWith('\n') ? '' : '\n'}[exit ${r.code}]\n`;
    appendTerm(block);
    parts.push(block);
  }
  return parts.join('');
}

async function runFastbootProposal(p: Proposal): Promise<string> {
  if (!fastbootDev) throw new Error('Fastboot (WebUSB) is not connected.');
  const lines: string[] = [];
  const prevLog = fastbootDev.log;
  fastbootDev.log = line => { lines.push(`[INFO] ${line}`); appendTerm(`[fastboot] ${line}\n`); };
  try {
    for (const raw of p.commands) {
      const cmd = raw.trim();
      if (cmd.startsWith('getvar ')) {
        const name = cmd.slice(7).trim();
        const val = await fastbootDev.getvar(name);
        const line = `${name}: ${val}\n`;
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
      } else if (cmd.startsWith('stage-blob ')) {
        const [, blobId, wantSha] = cmd.split(/\s+/);
        if (!blobId || !wantSha) throw new Error('stage-blob requires: stage-blob <id> <sha256>');
        const bytes = await fetchVerifiedBlob(blobId, wantSha);
        let lastPct = -1;
        await fastbootDev.download(bytes, (done, total) => {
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
        const bytes = await fastbootDev.readPartition(part);
        const meta = await uploadVerifiedBlob(bytes);
        const line = `read-blob ${part} -> blob:${meta.id} ${meta.size} ${meta.sha256}\n`;
        lines.push(line);
        appendTerm(`[fastboot] ${line}`);
      } else if (cmd.startsWith('flash-blob ')) {
        const [, part, blobId, wantSha] = cmd.split(/\s+/);
        if (!part || !blobId || !wantSha) throw new Error('flash-blob requires: flash-blob <part> <id> <sha256>');
        const bytes = await fetchVerifiedBlob(blobId, wantSha);
        appendTerm(`[fastboot] flashing & verifying ${part} (${bytes.byteLength} bytes)...\n`);
        await fastbootDev.flashVerified(part, bytes);
        const line = `flash-blob ${part}: flashed & verified ${bytes.byteLength} bytes (OKAY)\n`;
        lines.push(line);
        appendTerm(`[fastboot] ${line}`);
      } else if (cmd === 'reboot') {
        await fastbootDev.reboot();
        fastbootDev = null;
        lines.push('reboot: OKAY\n');
      } else {
        throw new Error(`Unsupported fastboot bench command "${cmd}". Supported: getvar <name>, oem run <cmd>, stage-test, stage-blob <id> <sha256>, read-blob <part>, flash-blob <part> <id> <sha256>, reboot.`);
      }
    }
  } finally {
    if (fastbootDev) fastbootDev.log = prevLog;
  }
  return lines.join('');
}

async function runFelProposal(p: Proposal): Promise<string> {
  if (!felDev) throw new Error('Allwinner FEL (WebUSB) is not connected.');
  const out: string[] = [];
  for (const raw of p.commands) {
    const parts = raw.trim().split(/\s+/);
    if (parts[0] === 'version') {
      const v = await felDev.version();
      const s = `FEL signature=${v.signature} socId=0x${v.socId.toString(16)} protocol=0x${v.protocol.toString(16)} scratchpad=0x${felHex(v.scratchpad)}\n`;
      out.push(s); appendTerm(`[fel] ${s}`);
    } else if (parts[0] === 'read' && parts.length === 3) {
      const addr = Number.parseInt(parts[1]!, 16);
      const len = Number.parseInt(parts[2]!, 0);
      if (!Number.isFinite(addr) || !Number.isFinite(len) || len <= 0 || len > 65536) {
        throw new Error('FEL read requires: read <hexAddr> <len <= 65536>');
      }
      const data = await felDev.read(addr, len);
      const dump = hexdump(data, addr);
      out.push(dump); appendTerm(dump);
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
      const s = `RockUSB chip=${chip.chip} flashId=${[...fid].map(b => b.toString(16).padStart(2, '0')).join(' ')} sectors=${finfo.totalSectors} (${((finfo.totalSectors * 512) / (1024 ** 3)).toFixed(2)} GiB)\n`;
      out.push(s); appendTerm(`[rockusb] ${s}`);
    } else if (parts[0] === 'gpt') {
      const buf = await rockDev.readLba(0, 34);
      const gpt = parseGpt(buf);
      const lines = gpt.partitions.map((pt, i) =>
        `${String(i + 1).padStart(2)}  0x${pt.firstLba.toString(16).padStart(8, '0')}..0x${pt.lastLba.toString(16).padStart(8, '0')}  ${pt.name}`
      ).join('\n') + '\n';
      out.push(lines); appendTerm(lines);
    } else if (parts[0] === 'read' && parts.length === 3) {
      const lba = Number.parseInt(parts[1]!, 0);
      const count = Number.parseInt(parts[2]!, 0);
      if (!Number.isFinite(lba) || !Number.isFinite(count) || count <= 0 || count > 128) {
        throw new Error('RockUSB read requires: read <startLba> <sectors <= 128>');
      }
      const data = await rockDev.readLba(lba, count);
      const dump = hexdump(data.subarray(0, Math.min(data.length, 4096)), lba * 512);
      const s = `Read ${count} sectors (${data.length} bytes) from LBA ${lba}:\n${dump}`;
      out.push(s); appendTerm(s);
    } else if (parts[0] === 'read-blob' && parts.length === 3) {
      const lba = Number.parseInt(parts[1]!, 0);
      const count = Number.parseInt(parts[2]!, 0);
      if (!Number.isFinite(lba) || !Number.isFinite(count) || count <= 0 || count > 131072) {
        throw new Error('RockUSB read-blob requires: read-blob <startLba> <sectors <= 131072>');
      }
      const data = await rockDev.readLba(lba, count);
      const meta = await uploadVerifiedBlob(data);
      const s = `read-blob ${lba} ${count} -> blob:${meta.id} ${meta.size} ${meta.sha256}\n`;
      out.push(s); appendTerm(`[rockusb] ${s}`);
    } else if (parts[0] === 'reset') {
      const sub = parts[1] ? Number.parseInt(parts[1], 0) : 0;
      await rockDev.reset(sub);
      out.push(`reset(${sub}) sent\n`);
    } else {
      throw new Error(`Unsupported RockUSB bench command "${raw}". Supported: info, gpt, read <lba> <sectors>, read-blob <lba> <sectors>, reset [subcode].`);
    }
  }
  return out.join('');
}

async function executeProposal(p: Proposal) {
  const c = connectedMap();
  if (!c[p.transport]) { logInfo(`Connect ${p.transport.toUpperCase()} before approving.`); return; }
  running = true;
  abortCtrl = new AbortController();
  updateUi();
  const t0 = Date.now();
  try {
    await postDecision({ id: p.id, decision: 'running' });
    logInfo(`Approved ${p.transport.toUpperCase()} [${p.impact}]: ${p.title}`);
    let rawOut = '';
    if (p.transport === 'serial') rawOut = await runSerialProposal(p, abortCtrl.signal);
    else if (p.transport === 'adb') rawOut = await runAdbProposal(p, abortCtrl.signal);
    else if (p.transport === 'fastboot') rawOut = await runFastbootProposal(p);
    else if (p.transport === 'fel') rawOut = await runFelProposal(p);
    else if (p.transport === 'rockusb') rawOut = await runRockUsbProposal(p);
    else throw new Error(`Unknown transport ${p.transport}`);

    await postDecision({ id: p.id, decision: 'completed', output: sanitizeText(rawOut), durationMs: Date.now() - t0 });
    logInfo(`Completed "${p.title}" (${Date.now() - t0} ms). Sanitized output returned.`);
  } catch (e) {
    await postDecision({
      id: p.id,
      decision: 'error',
      output: sanitizeText(rxBuffer),
      error: (e as Error).message,
      durationMs: Date.now() - t0,
    });
    logInfo(`Failed "${p.title}": ${(e as Error).message}`);
  } finally {
    handledIds.add(p.id);
    pending.delete(p.id);
    running = false;
    abortCtrl = null;
    updateUi();
  }
}

async function rejectProposal(p: Proposal, reason: string) {
  handledIds.add(p.id);
  pending.delete(p.id);
  await postDecision({ id: p.id, decision: 'rejected', reason: reason || 'Rejected by hardware owner' });
  logInfo(`Rejected "${p.title}"${reason ? ` (${reason})` : ''}.`);
  renderQueue();
}

function renderQueue() {
  const items = [...pending.values()];
  $('queueCount').textContent = items.length ? `${items.length} waiting for your approval` : 'Waiting for proposals…';
  if (!items.length) {
    queueEl.innerHTML = '<div class="muted">No commands waiting. Proposed commands appear here with exact text, explanation, and impact badge.</div>';
    return;
  }
  const c = connectedMap();
  queueEl.innerHTML = '';
  for (const p of items) {
    const [badgeText, badgeClass] =
      p.impact === 'read-only' ? ['READ-ONLY', 'ok'] :
      p.impact === 'ram-only' ? ['RAM-ONLY', 'warn'] :
      ['WRITES STORAGE', 'err'];

    const card = document.createElement('div');
    card.className = `proposal impact-${p.impact}`;

    const head = document.createElement('div');
    head.className = 'row';
    head.style.justifyContent = 'space-between';
    const left = document.createElement('div');
    left.className = 'row';
    const tPill = document.createElement('span');
    tPill.className = 'pill';
    tPill.textContent = p.transport.toUpperCase();
    const titleEl = document.createElement('strong');
    titleEl.textContent = p.title;
    left.append(tPill, titleEl);

    const badge = document.createElement('span');
    badge.className = `pill ${badgeClass}`;
    badge.textContent = badgeText;
    head.append(left, badge);

    const exp = document.createElement('div');
    exp.textContent = p.explanation;

    const cmds = document.createElement('pre');
    cmds.className = 'cmdbox';
    cmds.textContent = p.commands.join('\n');

    const meta = document.createElement('div');
    meta.className = 'muted';
    meta.textContent = c[p.transport]
      ? `Transport ${p.transport.toUpperCase()} ready · Timeout ${p.timeoutMs ?? 20000} ms`
      : `Connect ${p.transport.toUpperCase()} above to enable approval`;

    const actions = document.createElement('div');
    actions.className = 'row';

    const btnApprove = document.createElement('button');
    btnApprove.className = 'approve';
    btnApprove.textContent = 'Approve & Send';
    btnApprove.disabled = !c[p.transport] || running;

    if (p.impact === 'write') {
      const ackLabel = document.createElement('label');
      ackLabel.className = 'inline';
      const ackBox = document.createElement('input');
      ackBox.type = 'checkbox';
      ackLabel.append(ackBox, document.createTextNode('I have verified backups and understand this writes to storage'));
      btnApprove.disabled = true;
      ackBox.addEventListener('change', () => { btnApprove.disabled = !ackBox.checked || !c[p.transport] || running; });
      card.append(head, exp, cmds, meta, ackLabel);
    } else {
      card.append(head, exp, cmds, meta);
    }

    const reasonInput = document.createElement('input');
    reasonInput.type = 'text';
    reasonInput.placeholder = 'Optional reject reason';
    reasonInput.style.flex = '1';

    const btnReject = document.createElement('button');
    btnReject.className = 'danger';
    btnReject.textContent = 'Reject';
    btnReject.disabled = running;

    btnApprove.addEventListener('click', () => executeProposal(p));
    btnReject.addEventListener('click', () => rejectProposal(p, reasonInput.value.trim()));
    actions.append(btnApprove, btnReject, reasonInput);
    card.append(actions);
    queueEl.append(card);
  }
}

// --- Connect / disconnect handlers ---

async function disconnectSerial() {
  if (!serialPort) return;
  const p = serialPort; serialPort = null;
  try { if (serialReader) await serialReader.cancel(); } catch {}
  try { if (serialWriter) { serialWriter.releaseLock(); serialWriter = null; } } catch {}
  try { if (serialReadLoop) await serialReadLoop; } catch {}
  try { await p.close(); } catch {}
  logInfo('UART Serial disconnected.');
}

$('btn-serial').addEventListener('click', async () => {
  if (serialPort) { await disconnectSerial(); postTelemetry(); updateUi(); return; }
  try {
    const baudRate = Number($<HTMLSelectElement>('baudSel').value) || 115200;
    serialPort = await (navigator as any).serial.requestPort();
    await serialPort.open({ baudRate, bufferSize: 65536, dataBits: 8, stopBits: 1, parity: 'none', flowControl: 'none' });
    try { await serialPort.setSignals({ dataTerminalReady: false, requestToSend: false }); } catch {}
    serialWriter = serialPort.writable.getWriter();
    serialReadLoop = startSerialReading();
    logInfo(`UART Serial connected (${baudRate} 8N1).`);
    postTelemetry();
  } catch (e) {
    serialPort = null;
    logInfo(`Serial connect failed: ${(e as Error).message}`);
  }
  updateUi();
});

$('btn-adb').addEventListener('click', async () => {
  if (adbPanel) { try { await adbPanel.close?.(); } catch {} adbPanel = null; logInfo('ADB disconnected.'); postTelemetry(); updateUi(); return; }
  try {
    const key = await loadOrCreateAdbKey(new MemoryKeyStorage());
    adbPanel = await Panel.connect(key, undefined, { authMs: 30000 });
    logInfo('ADB (WebUSB) connected and authenticated.');
    postTelemetry();
  } catch (e) {
    adbPanel = null;
    logInfo(`ADB connect failed: ${(e as Error).message}`);
  }
  updateUi();
});

$('btn-fastboot').addEventListener('click', async () => {
  if (fastbootDev) { try { await fastbootDev.close(); } catch {} fastbootDev = null; logInfo('Fastboot disconnected.'); postTelemetry(); updateUi(); return; }
  try {
    fastbootDev = await Fastboot.request([FASTBOOT_CLASS_FILTER]);
    logInfo('Fastboot (WebUSB) connected.');
    postTelemetry();
  } catch (e) {
    fastbootDev = null;
    logInfo(`Fastboot connect failed: ${(e as Error).message}`);
  }
  updateUi();
});

$('btn-fel').addEventListener('click', async () => {
  if (felDev) { felDev = null; logInfo('FEL disconnected.'); postTelemetry(); updateUi(); return; }
  try {
    felDev = await FelDevice.request();
    const v = await felDev.version();
    logInfo(`Allwinner FEL connected (SoC 0x${v.socId.toString(16)}).`);
    postTelemetry();
  } catch (e) {
    felDev = null;
    logInfo(`FEL connect failed: ${(e as Error).message}`);
  }
  updateUi();
});

$('btn-rockusb').addEventListener('click', async () => {
  if (rockDev) { try { await rockDev.close(); } catch {} rockDev = null; logInfo('RockUSB disconnected.'); postTelemetry(); updateUi(); return; }
  try {
    const d = await navigator.usb.requestDevice({ filters: rockUsbFilters() });
    rockDev = new RockUsbDevice(await openWebUsbRockUsb(d));
    const chip = await rockDev.readChipInfo();
    logInfo(`RockUSB connected (chip ${chip.chip}).`);
    postTelemetry();
  } catch (e) {
    rockDev = null;
    logInfo(`RockUSB connect failed: ${(e as Error).message}`);
  }
  updateUi();
});

$('btnKillAll').addEventListener('click', async () => {
  abortCtrl?.abort();
  await disconnectSerial();
  if (adbPanel) { try { await adbPanel.close?.(); } catch {} adbPanel = null; }
  if (fastbootDev) { try { await fastbootDev.close(); } catch {} fastbootDev = null; }
  felDev = null;
  if (rockDev) { try { await rockDev.close(); } catch {} rockDev = null; }
  logInfo('All transports disconnected.');
  postTelemetry();
  updateUi();
});

$('btn-catch').addEventListener('click', async () => {
  if (!serialPort) return;
  running = true; abortCtrl = new AbortController(); updateUi();
  try {
    logInfo('Sending Enter every 150 ms — power on your device now…');
    rxBuffer = '';
    await waitForPrompt('u-boot=>', 60000, abortCtrl.signal, true);
    logInfo('Caught `u-boot=>` prompt!');
  } catch (e) {
    logInfo(`Catch stopped: ${(e as Error).message}`);
  } finally {
    running = false; abortCtrl = null; updateUi();
  }
});

async function sendManual() {
  const cmd = $<HTMLInputElement>('manualCmd').value.trim();
  if (!cmd || !serialPort || running) return;
  running = true; abortCtrl = new AbortController(); updateUi();
  try {
    await writeSerialPaced(cmd + '\r', 4, abortCtrl.signal);
    $<HTMLInputElement>('manualCmd').value = '';
  } catch (e) {
    logInfo(`Manual send failed: ${(e as Error).message}`);
  } finally {
    running = false; abortCtrl = null; updateUi();
  }
}
$('btnSendManual').addEventListener('click', sendManual);
$('manualCmd').addEventListener('keydown', e => { if ((e as KeyboardEvent).key === 'Enter') sendManual(); });
$('btnReconnectRelay').addEventListener('click', connectRelay);

function downloadText(name: string, text: string) {
  const blob = new Blob([text], { type: 'text/plain;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url; a.download = name;
  document.body.appendChild(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
$('btnSaveSan').addEventListener('click', () => {
  downloadText(`remote-bench-sanitized-${new Date().toISOString().replace(/[:.]/g, '-')}.log`, sanitizeText(fullTranscript));
});
$('btnSaveRaw').addEventListener('click', () => {
  downloadText(`remote-bench-RAW-PRIVATE-${new Date().toISOString().replace(/[:.]/g, '-')}.log`, fullTranscript);
});
$('btnClear').addEventListener('click', () => {
  term.textContent = ''; fullTranscript = ''; rxBuffer = ''; rxChars = 0;
  $('rxCounter').textContent = '0 chars';
  $<HTMLButtonElement>('btnSaveSan').disabled = true;
  $<HTMLButtonElement>('btnSaveRaw').disabled = true;
});

if (hasUsb) {
  navigator.usb.addEventListener('disconnect', () => {
    let changed = false;
    if (fastbootDev) { fastbootDev = null; changed = true; logInfo('Fastboot USB device disconnected.'); }
    if (adbPanel) { adbPanel = null; changed = true; logInfo('ADB USB device disconnected.'); }
    if (felDev) { felDev = null; changed = true; logInfo('FEL USB device disconnected.'); }
    if (rockDev) { rockDev = null; changed = true; logInfo('RockUSB device disconnected.'); }
    if (changed) { postTelemetry(); updateUi(); }
  });
}

connectRelay();
updateUi();
