#!/usr/bin/env node
// Remote Bench Relay — owner-gated WebSerial bridge for remote hardware bring-up.
//
// Security model:
// - Public server (PUBLIC_PORT, default 8788, safe to tunnel via HTTPS) serves ONLY
//   the client, token-scoped owner endpoints, and write-only Kiln diagnostics. It NEVER
//   accepts command proposals.
// - Control server (CONTROL_PORT, default 8789, bound strictly to 127.0.0.1, NEVER
//   tunneled) lets the local engineer/agent propose commands with a mandatory
//   plain-English explanation and impact level (`read-only` | `ram-only` | `write`),
//   with a limited, owner-granted exception for basic device probes.
// - Defense-in-depth: commands matching storage-write patterns MUST be tagged `write`
//   or the server rejects the proposal before it ever reaches the owner.

import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { createTerminal } from './terminal.mjs';
import { transports, canAutoApprove, grantMs, redact, kilnDiagnostic } from './policy.mjs';
import { readTarget, verifyBackups } from './backups.mjs';
import { openState } from './state.mjs';

const dir = dirname(fileURLToPath(import.meta.url));
const builtClientHtmlPath = join(dir, 'build', 'client.html');

export const VALID_TRANSPORTS = new Set(transports);

export const WRITE_PATTERNS = [
  /\benv\s+(?:save|erase)\b/i,
  /\b(?:rm|mv|cp)\s+/i,
  /\bsetprop\s+persist\./i,
  /\bcmd\s+package\s+(?:install|uninstall|grant|revoke)\b/i,
  /\b(?:mke2fs|mkfs|wipefs|eraseall)\b/i,
  /(?:>|\btee\s+)[\s>"']*\/(?:dev|data|system)\//i,
  /\bpush-blob\b/i,
  /\bsaveenv\b/i,
  /\bmmc\s+write\b/i,
  /\bmmc\s+erase\b/i,
  /\bext[24]write\b/i,
  /\bfatwrite\b/i,
  /\bgzwrite\b/i,
  /\bfuse\s+prog\b/i,
  /\bfastboot\s+(flash|erase|flashing)\b/i,
  /\bflash-blob\b/i,
  /\bflash:/i,
  /\bdd\b[^;|&]*\bof=/i,
  /\bflash_erase\b/i,
  /\bnand\s+(write|erase)\b/i,
  /\bsf\s+(write|erase|update)\b/i,
  /\bwrite\s+0x/i,
  /\bpm\s+(install|uninstall|disable|hide|clear|grant|revoke)\b/i,
  /\bsettings\s+put\b/i,
  /\bdpm\s+(set|remove)\b/i,
];

export const VALID_IMPACTS = new Set(['read-only', 'ram-only', 'write']);

export function detectWriteCommand(cmd) {
  for (const pat of WRITE_PATTERNS) {
    if (pat.test(cmd)) return pat.source;
  }
  return null;
}

export function validateProposal(body) {
  if (!body || typeof body !== 'object') return 'Request body must be a JSON object.';
  const { title, explanation, impact, commands, waitPrompt, timeoutMs, paceMs } = body;
  if (body.target !== undefined && body.target !== 'kiln') return 'Unknown request destination.';
  const transport = body.transport ?? 'serial';
  if (!VALID_TRANSPORTS.has(transport)) {
    return '`transport` must be one of: serial, adb, fastboot, fel, rockusb.';
  }
  if (typeof title !== 'string' || !title.trim()) return '`title` is required.';
  if (typeof explanation !== 'string' || explanation.trim().length < 8) {
    return '`explanation` is required (plain-English description of what the command does and why).';
  }
  if (body.attachment !== undefined && (body.kind !== 'action' || !['screenshot', 'artifact', 'pull', 'image'].includes(body.attachment)))
    return 'Unknown attachment request.';
  if (
    body.attachment === 'image'
      ? body.target !== 'kiln' || typeof body.part !== 'string' || !/^[a-z0-9_.-]{1,64}$/i.test(body.part)
      : body.part !== undefined
  )
    return 'Select a saved Kiln partition.';
  if (
    body.attachment === 'pull' ? typeof body.path !== 'string' || !/^\/[^\x00-\x1f\x7f]{1,1023}$/.test(body.path) : body.path !== undefined
  )
    return 'Provide an absolute Android file path for a pull request.';
  if (body.kind === 'action') {
    return body.commands !== undefined || body.transport !== undefined || body.impact !== undefined
      ? 'Physical actions cannot carry commands, transport or impact.'
      : null;
  }
  if (body.kind !== undefined && body.kind !== 'command') return 'Unknown step kind.';
  if (!VALID_IMPACTS.has(impact)) {
    return '`impact` must be one of: read-only, ram-only, write.';
  }
  if (!Array.isArray(commands) || commands.length === 0 || !commands.every(c => typeof c === 'string' && c.trim().length > 0)) {
    return '`commands` must be a non-empty array of non-empty strings.';
  }
  if (body.target === 'kiln' && (impact !== 'read-only' || !kilnDiagnostic(transport, commands))) {
    return 'Kiln accepts only diagnostic reads, such as getprop sys.boot_completed, uptime or getvar product. Use the standalone bench for other operations.';
  }
  if (impact !== 'write') {
    for (const cmd of commands) {
      if (impact === 'read-only' && /\b(?:reboot|reset|stage-blob|stage-test|booti)\b/i.test(cmd)) {
        return 'State changes require at least ram-only impact.';
      }
      const hit = detectWriteCommand(cmd);
      if (hit) {
        return `Storage-write pattern (${hit}) requires impact="write".`;
      }
    }
  }
  if (waitPrompt !== undefined && typeof waitPrompt !== 'string') return '`waitPrompt` must be a string.';
  if (timeoutMs !== undefined && (typeof timeoutMs !== 'number' || timeoutMs < 1000 || timeoutMs > 600000)) {
    return '`timeoutMs` must be between 1000 and 600000.';
  }
  if (paceMs !== undefined && (typeof paceMs !== 'number' || paceMs < 0 || paceMs > 50)) {
    return '`paceMs` must be between 0 and 50.';
  }
  return null;
}

function readJson(req, maxBytes = 16 * 1024 * 1024) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', chunk => {
      total += chunk.length;
      if (total > maxBytes) {
        reject(new Error('Request body too large'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      try {
        const text = Buffer.concat(chunks).toString('utf8');
        resolve(text ? JSON.parse(text) : {});
      } catch {
        reject(new Error('Invalid JSON'));
      }
    });
    req.on('error', reject);
  });
}

function readRaw(req, maxBytes = 256 * 1024 * 1024) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', chunk => {
      total += chunk.length;
      if (total > maxBytes) {
        reject(new Error('Blob too large'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

function sendJson(res, status, obj) {
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
  });
  res.end(JSON.stringify(obj));
}

function stream(res, clients) {
  res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store', 'X-Accel-Buffering': 'no' });
  clients.add(res);
  const ping = setInterval(() => res.write(': ping\n\n'), 15000);
  res.on('close', () => {
    clearInterval(ping);
    clients.delete(res);
  });
}

function emit(clients, event, value) {
  const data = 'event: ' + event + '\ndata: ' + JSON.stringify(value) + '\n\n';
  for (const res of clients) res.write(data);
}

function serve(handler) {
  return createServer(async (req, res) => {
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('Referrer-Policy', 'no-referrer');
    res.setHeader('X-Frame-Options', 'DENY');
    try {
      await handler(req, res, new URL(req.url, 'http://localhost'));
    } catch (e) {
      if (!res.headersSent) sendJson(res, 400, { error: e.code ? 'Relay storage unavailable' : e.message });
      else res.end();
    }
  });
}

const iso = () => new Date().toISOString();
const missing = res => sendJson(res, 404, { error: 'Not found' });
const conflict = (res, error) => sendJson(res, 409, { error });
const text = v => (typeof v === 'string' ? redact(v) : '');
const summary = p => ({
  id: p.id,
  kind: p.kind,
  target: p.target,
  attachment: p.attachment,
  path: p.path && text(p.path),
  part: p.part,
  title: text(p.title),
  impact: p.impact,
  transport: p.transport,
  status: p.status,
  createdAt: p.createdAt,
  explanation: text(p.explanation),
  commands: p.commands.map(text),
  progress: p.progress,
  automatic: p.automatic,
  stale: p.stale,
  backups: p.backups?.map(({ target, size }) => ({ target: text(target), size })),
});

export function createBenchRelay({
  publicHost = '127.0.0.1',
  publicPort = 8788,
  controlPort = 8789,
  token = randomBytes(16).toString('hex'),
  htmlPath = builtClientHtmlPath,
  scope = transports,
  stateDir,
  presenceMs = 15000,
  kilnUrl = 'http://localhost:5174/',
} = {}) {
  if (!scope.length || scope.some(t => !VALID_TRANSPORTS.has(t))) throw new Error('Invalid transport selection');
  if (!token) throw new Error('Session token must not be empty');
  const store = openState(stateDir, token);
  const { proposals, entries } = store;
  if (
    [...proposals.values()].some(
      p =>
        p.status === 'pending' &&
        ((p.transport && !scope.includes(p.transport)) || (['pull', 'screenshot'].includes(p.attachment) && !scope.includes('adb'))),
    )
  ) {
    throw new Error('Resume with the transports required by pending steps.');
  }
  const supportKey = createHash('sha256')
    .update('kiln-support:' + token)
    .digest('hex');
  const kilnKey = createHash('sha256')
    .update('kiln:' + token)
    .digest('hex');
  let upload;
  const clients = new Set(),
    observers = new Set(),
    waiters = new Set();
  const terminal = createTerminal(data => emit(observers, 'terminal', data));
  const tabs = new Map();
  let kiln, lastSeen;
  const active = () => Array.from(proposals.values()).filter(p => ['pending', 'running'].includes(p.status));
  const pending = (target = undefined) => {
    const list = active();
    return list[0]?.status === 'running' || list[0]?.target !== target ? [] : list.filter(p => p.target === target);
  };
  const flags = obj => Object.fromEntries(scope.map(t => [t, obj?.[t] === true]));

  function owner() {
    const live = [...tabs.values()].filter(t => !t.support);
    const support = [...tabs.values()].filter(t => t.support);
    const any = field => Object.fromEntries(scope.map(t => [t, live.some(tab => tab[field]?.[t])]));
    const connected = any('transports');
    const kilnConnected = kiln && Date.now() - kiln.seen < presenceMs;
    return {
      browserConnected: !!live.length || !!kilnConnected || !!support.length,
      kilnRequests: !!support.length,
      kilnBusy: support.some(t => t.busy),
      kilnAdb: support.some(t => t.adb),
      benchConnected: !!live.length,
      terminalLive: terminal.live(),
      lastSeen,
      transports: connected,
      available: any('available'),
      serialConnected: !!connected.serial,
      baudRate: live.find(x => x.transports?.serial)?.baudRate ?? null,
      autoUntil: Math.max(0, ...live.map(x => x.autoUntil || 0)),
      kiln: kiln && { ...kiln, connected: kilnConnected },
    };
  }
  function status() {
    const artifacts = [];
    for (const tab of tabs.values()) {
      for (const image of tab.images ?? []) {
        if (!artifacts.some(a => a.name === image.part))
          artifacts.push({ type: 'image', state: 'local', title: 'Saved in Kiln', name: image.part, size: image.size });
      }
    }
    if (kiln?.phase === 'backup' && owner().kiln.connected)
      artifacts.push({
        type: 'dump',
        state: 'running',
        title: 'Kiln is backing up the device',
        fraction: kiln.percent === undefined ? undefined : kiln.percent / 100,
      });
    for (const p of proposals.values()) {
      const add = (id, type, name, index) => {
        const meta = id && store.info(id);
        const moving = upload?.id === p.id;
        const progress = p.progress?.index === index ? p.progress : undefined;
        const state = meta ? 'ready' : p.status === 'completed' ? 'removed' : moving ? 'uploading' : p.status;
        artifacts.push({
          id: meta ? id : undefined,
          type,
          title: text(p.title),
          name: text(name),
          state,
          size: meta?.size,
          at: p.finishedAt ?? p.createdAt,
          detail: progress?.detail,
          fraction: moving ? upload.offset / upload.size : progress?.fraction,
        });
      };
      if (p.attachment) add(p.file, p.attachment, p.part ?? p.path?.split('/').pop() ?? p.extension);
      if (p.photo) add(p.photo, 'photo');
      p.commands.forEach((cmd, i) => {
        const name = readTarget(p.transport, cmd);
        if (name) add(p.results?.[i]?.blob?.id, p.transport === 'adb' ? 'pull' : 'dump', name.split('/').pop(), i);
      });
    }
    return { owner: owner(), artifacts, scope, sseClients: clients.size, proposals: active().map(summary), entries: entries.slice(-60) };
  }
  function update() {
    if (observers.size) emit(observers, 'status', status());
    for (const check of waiters) check();
  }
  function record(entry) {
    entries.push({ at: iso(), ...entry });
    store.save();
    update();
  }
  function refresh(tab, patch = {}) {
    lastSeen = iso();
    const before = tabs.get(tab);
    const current = { ...before, ...patch, seen: Date.now() };
    if (patch.transports && scope.some(t => !!before?.transports?.[t] !== !!patch.transports[t])) current.autoUntil = 0;
    tabs.set(tab, current);
    if (!before) record({ kind: 'presence', title: current.support ? 'Kiln requests enabled' : 'Owner joined' });
    for (const t of scope) {
      for (const [field, yes, no] of [
        ['available', 'detected', 'removed'],
        ['transports', 'connected', 'disconnected'],
      ]) {
        if (!!before?.[field]?.[t] !== !!current[field]?.[t]) record({ kind: 'device', title: t + ' ' + (current[field][t] ? yes : no) });
      }
    }
    update();
  }
  function leave(tab) {
    if (upload?.tab === tab) upload = undefined;
    terminal.stop(tab);
    const support = tabs.get(tab)?.support;
    if (!tabs.delete(tab)) return;
    for (const p of active()) {
      if (p.status !== 'running' || p.tab !== tab) continue;
      p.stale = true;
      record({ kind: 'stale', title: text(p.title), output: 'Owner offline. Waiting for the original result. Do not retry.' });
    }
    record({ kind: 'presence', title: support ? 'Kiln requests disconnected' : 'Owner left' });
    emit(clients, 'queue', pending());
  }

  function authorized(req, key) {
    const supplied = Buffer.from(req.headers.authorization ?? '');
    const expected = Buffer.from('Bearer ' + key);
    return supplied.length === expected.length && timingSafeEqual(supplied, expected);
  }
  // Progress-only invitations can never inspect the queue or approve a request.
  async function receiveKiln(req, res) {
    if (!authorized(req, kilnKey)) return missing(res);
    const b = await readJson(req, 32768);
    if (b.stop) {
      if (kiln) kiln.seen = 0;
      record({ kind: 'kiln', title: 'Sharing stopped' });
    } else {
      const label = v =>
        typeof v === 'string'
          ? text(v)
              .replace(/[^\p{L}\p{N} .+’'()–&:,…!?/-]/gu, ' ')
              .replace(/\s+/g, ' ')
              .trim()
              .slice(0, 100)
          : '';
      const next = {
        frame: label(b.frame),
        step: label(b.step) || (typeof b.step === 'string' && b.step.trim() ? 'Kiln step' : ''),
        phase: label(b.phase),
        state: label(b.state),
        percent: Number.isInteger(b.percent) && b.percent >= 0 && b.percent <= 100 ? b.percent : undefined,
        demo: b.demo === true,
        seen: Date.now(),
        ...(Number.isInteger(b.at) && Number.isInteger(b.total) && b.at > 0 && b.at <= b.total && b.total <= 30
          ? { at: b.at, total: b.total }
          : {}),
      };
      if (!next.step) return sendJson(res, 400, { error: 'Missing Kiln step' });
      const changed = !kiln || !owner().kiln.connected || ['frame', 'step', 'phase', 'state', 'demo'].some(k => next[k] !== kiln[k]);
      kiln = next;
      lastSeen = iso();
      const lines = Array.isArray(b.lines)
        ? b.lines
            .slice(-80)
            .map(line => text(line).slice(0, 300))
            .filter(Boolean)
        : [];
      if (changed || lines.length)
        record({
          kind: 'kiln',
          title: [next.step, next.phase.toLowerCase() !== next.step.toLowerCase() && next.phase].filter(Boolean).join(' · '),
          frame: next.frame,
          state: next.state,
          demo: next.demo,
          percent: next.percent,
          output: lines.join('\n'),
        });
      else update();
    }
    sendJson(res, 200, { ok: true });
  }

  async function blob(req, res, path, local, tab, params) {
    if (req.method === 'POST' && path === '/blobs') {
      const data = await readRaw(req);
      const id = randomBytes(16).toString('hex');
      const sha256 = createHash('sha256').update(data).digest('hex');
      let source;
      if (!local && params.has('proposal')) {
        const p = proposals.get(params.get('proposal'));
        const index = Number(params.get('index'));
        if (
          !p ||
          p.status !== 'running' ||
          p.tab !== tab ||
          p.discard ||
          !params.has('index') ||
          !Number.isInteger(index) ||
          !p.commands[index] ||
          !readTarget(p.transport, p.commands[index])
        )
          return conflict(res, 'No matching active read');
        source = { proposal: p.id, index, tab };
      }
      store.put(id, data, sha256, source);
      return sendJson(res, 201, { id, size: data.length, sha256 });
    }
    const id = path.match(/^\/blobs\/([a-f0-9]{32})$/)?.[1];
    if (!id) return missing(res);
    if (local && req.method === 'DELETE') {
      if (active().some(p => p.backups?.some(b => b.id === id))) return conflict(res, 'Backup in use');
      const deleted = store.delete(id);
      update();
      return sendJson(res, 200, { deleted });
    }
    if (req.method !== 'GET' || (!local && store.info(id)?.source?.private)) return missing(res);
    const b = store.get(id);
    if (!b) return missing(res);
    res.writeHead(200, {
      'Content-Type': b.source?.screenshot ? 'image/png' : 'application/octet-stream',
      'X-Content-Type-Options': 'nosniff',
      'Content-Disposition': b.source?.screenshot ? 'inline' : 'attachment',
      'Content-Length': b.size,
      'Cache-Control': 'no-store',
      'X-Blob-Sha256': b.sha256,
    });
    res.end(b.data);
  }

  // Only the first pending attachment can receive bytes. One tab owns the partial
  // transfer. The bytes are never a verified partition backup or a public blob.
  function receiveFile(res, b, tab, target) {
    const p = active()[0];
    if (!p?.attachment || p.id !== b.id || p.target !== target || p.status !== 'pending' || !tabs.has(tab))
      return conflict(res, 'No matching attachment request');
    const { size, offset, sha256, file } = b;
    if (
      !Number.isSafeInteger(size) ||
      size <= 0 ||
      size > 256 * 1024 * 1024 ||
      typeof sha256 !== 'string' ||
      !/^[a-f0-9]{64}$/.test(sha256) ||
      typeof file !== 'string'
    )
      return conflict(res, 'Invalid file metadata');
    const data = Buffer.from(file, 'base64');
    if (!data.length || data.length > 4 * 1024 * 1024 || data.toString('base64') !== file) return conflict(res, 'Invalid chunk');
    if (offset === 0 && (!upload || upload.tab === tab)) upload = { id: p.id, tab, size, sha256, offset: 0, chunks: [] };
    if (
      !upload ||
      upload.id !== p.id ||
      upload.tab !== tab ||
      upload.offset !== offset ||
      upload.sha256 !== sha256 ||
      upload.size !== size ||
      offset + data.length > size
    )
      return conflict(res, 'Unexpected file offset');
    if (upload.chunks.length >= 64) return conflict(res, 'Too many chunks');
    upload.chunks.push(data);
    upload.offset += data.length;
    if (upload.offset < size) {
      update();
      return sendJson(res, 200, { received: upload.offset });
    }
    const bytes = Buffer.concat(upload.chunks);
    upload = undefined;
    const screenshot = p.attachment === 'screenshot';
    if (
      createHash('sha256').update(bytes).digest('hex') !== sha256 ||
      (screenshot && !bytes.subarray(0, 8).equals(Buffer.from('89504e470d0a1a0a', 'hex')))
    ) {
      update();
      return conflict(res, 'Attachment verification failed');
    }
    const id = randomBytes(16).toString('hex');
    store.put(id, bytes, sha256, { private: true, screenshot });
    if (p.attachment === 'artifact' && ['apk', 'img', 'zip', 'txt', 'log', 'json', 'bin', 'png', 'jpg'].includes(b.extension))
      p.extension = b.extension;
    p.file = id;
    return decision(res, { id: p.id, decision: 'completed' }, tab, target);
  }

  async function supportRequest(req, res) {
    if (!authorized(req, supportKey)) return missing(res);
    const b = await readJson(req, 6 * 1024 * 1024);
    if (typeof b.tab !== 'string' || !/^[a-z0-9-]{1,64}$/i.test(b.tab)) return missing(res);
    const tab = 'kiln:' + b.tab;
    if (b.op === 'leave') {
      leave(tab);
      return sendJson(res, 200, {});
    }
    if (b.op === 'poll') {
      const images = Array.isArray(b.images)
        ? b.images
            .slice(0, 64)
            .filter(i => typeof i?.part === 'string' && /^[a-z0-9_.-]{1,64}$/i.test(i.part) && Number.isSafeInteger(i.size) && i.size > 0)
            .map(({ part, size }) => ({ part, size }))
        : [];
      refresh(tab, { support: true, images, busy: b.busy === true, adb: b.adb === true });
      return sendJson(res, 200, { request: pending('kiln')[0], serial: scope.includes('serial') });
    }
    if (b.op === 'file') return receiveFile(res, b, tab, 'kiln');
    if (!['decision', 'progress', 'terminal'].includes(b.op)) return missing(res);
    if (!tabs.get(tab)?.support) {
      if (b.op === 'terminal' && b.packet?.action === 'stop') return sendJson(res, 200, { ok: true });
      return conflict(res, 'Reconnect to review requests.');
    }
    if (b.op === 'terminal' && b.packet) {
      if (!terminal.receive(tab, b.packet)) return conflict(res, 'Terminal unavailable');
      if (b.packet.action !== 'chunk') update();
      return sendJson(res, 200, { ok: true });
    }
    const p = proposals.get(b.id);
    if (p?.target !== 'kiln' || b.automatic || b.photo || b.results?.some(r => r.blob)) return missing(res);
    if (b.op === 'decision') {
      if (b.decision === 'running' && (tabs.get(tab).busy || !kilnDiagnostic(p.transport, p.commands)))
        return conflict(res, 'Kiln is busy or the command is unavailable.');
      return decision(res, b, tab, 'kiln');
    }
    if (b.op === 'progress' && p.tab === tab && p.status === 'running') {
      progress(res, p, b, tab);
      return;
    }
    return missing(res);
  }

  function decision(res, b, tab, target = undefined) {
    const p = proposals.get(b.id);
    if (!p || p.target !== target) return missing(res);
    const state = b.decision;
    if (active()[0] !== p || (p.status === 'running' ? p.tab !== tab : p.status !== 'pending'))
      return conflict(res, 'Step already claimed or finished');
    if (b.automatic && state !== 'running') return conflict(res, 'Automatic approval requires a command claim');
    if (state === 'running') {
      if (p.kind !== 'command' || p.status !== 'pending') return conflict(res, 'Another step is active');
      const t = tabs.get(tab);
      if (b.automatic && !(canAutoApprove(p) && t?.autoUntil > Date.now() && t.transports?.[p.transport])) {
        return conflict(res, 'Manual approval required');
      }
      if (p.impact === 'write') {
        if (b.backupConfirmed !== true) return conflict(res, 'Confirm the write first');
        verifyBackups(store, p, tab);
      }
      refresh(tab);
      Object.assign(p, { status: state, startedAt: iso(), automatic: !!b.automatic, tab });
      store.save();
    } else {
      if (!['completed', 'error', 'rejected'].includes(state)) return sendJson(res, 400, { error: 'Invalid decision' });
      if (state === 'rejected' ? p.status !== 'pending' : p.kind === 'command' && p.status !== 'running') {
        return conflict(res, 'Invalid step transition');
      }
      if (p.attachment && (b.photo || (state === 'completed' && !p.file))) return conflict(res, 'Attachment required');
      if (upload?.id === p.id) upload = undefined;
      if (p.kind === 'action' && b.photo) {
        const image = store.get(b.photo);
        if (!image || image.size > 5_000_000 || image.data[0] !== 255 || image.data[1] !== 216) return conflict(res, 'Invalid photo');
        p.photo = b.photo;
      }
      const results =
        p.discard || state === 'error' ? (b.results ?? []).map(({ stdout, exitCode }) => ({ stdout, exitCode })) : (b.results ?? []);
      p.results = results.map((r, i) => {
        const meta = r.blob && store.info(r.blob.id);
        if (
          r.blob &&
          (!meta || meta.source?.proposal !== p.id || meta.source.index !== i || meta.sha256 !== r.blob.sha256 || meta.size !== r.blob.size)
        )
          throw new Error('Invalid blob reference');
        return {
          cmd: p.commands[i],
          stdout: text(r.stdout),
          exitCode: r.exitCode,
          blob: meta && { id: r.blob.id, size: meta.size, sha256: meta.sha256 },
        };
      });
      Object.assign(p, {
        status: state,
        finishedAt: iso(),
        output: text(b.output),
        error: text(b.error),
        reason: text(b.reason),
        durationMs: b.durationMs,
      });
      delete p.tab;
      delete p.stale;
      store.discardReads(p.id, new Set(p.results.map(r => r.blob?.id)));
      record({
        kind: state,
        id: p.id,
        title: text(p.title),
        output: p.output.slice(-16000),
        reason: p.reason,
        error: p.error,
        photo: p.photo,
        automatic: p.automatic,
      });
    }
    emit(clients, 'queue', pending());
    update();
    sendJson(res, 200, { ok: true });
  }

  function html(res) {
    const body = readFileSync(htmlPath);
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end(body);
  }
  const publicServer = serve(async (req, res, url) => {
    const path = url.pathname;
    if (req.method === 'GET' && ['/', '/client.html'].includes(path)) return html(res);
    if (req.method === 'POST' && path === '/kiln/support') return supportRequest(req, res);
    if (req.method === 'POST' && path === '/kiln') return receiveKiln(req, res);
    const prefix = '/session/' + encodeURIComponent(token);
    if (!path.startsWith(prefix + '/')) return missing(res);
    const sub = path.slice(prefix.length);
    const tab = url.searchParams.get('tab') || 'legacy';
    if (tab.startsWith('kiln:')) return missing(res);
    if (sub.startsWith('/blobs')) return blob(req, res, sub, false, tab, url.searchParams);
    if (req.method === 'GET' && sub === '/pending') {
      refresh(tab);
      return sendJson(res, 200, { proposals: pending(), scope });
    }
    if (req.method === 'GET' && sub === '/events') {
      res.ownerTab = tab;
      stream(res, clients);
      refresh(tab);
      emit([res], 'hello', { scope });
      emit([res], 'queue', pending());
      return;
    }
    if (req.method !== 'POST') return missing(res);
    if (sub === '/leave') {
      leave(tab);
      return sendJson(res, 200, {});
    }
    if (sub === '/terminal') {
      const packet = await readJson(req, 410000);
      if (!tabs.has(tab) || !terminal.receive(tab, packet)) return conflict(res, 'Terminal stream unavailable');
      if (packet.action !== 'chunk') update();
      return sendJson(res, 200, { ok: true });
    }
    const b = await readJson(req);
    if (sub === '/file') return receiveFile(res, b, tab);
    if (sub === '/decision') return decision(res, b, tab);
    if (sub === '/telemetry') {
      refresh(tab, {
        transports: flags(b.transports ?? { serial: b.serialConnected }),
        available: flags(b.available),
        baudRate: Number(b.baudRate) || null,
      });
    } else if (sub === '/auto') {
      const autoUntil = b.enabled === true ? Date.now() + grantMs : 0;
      refresh(tab, { autoUntil });
      record({ kind: 'approval', title: autoUntil ? 'Automatic probes enabled for 10 minutes' : 'Automatic probes paused' });
      return sendJson(res, 200, { autoUntil });
    } else if (sub === '/progress') {
      const p = proposals.get(b.id);
      if (!p || p.tab !== tab || p.status !== 'running') return conflict(res, 'Step is inactive');
      return progress(res, p, b, tab);
    } else if (sub === '/note' && text(b.note).trim()) {
      record({ kind: 'note', title: 'Owner note', output: text(b.note).slice(0, 1000) });
    } else return missing(res);
    sendJson(res, 200, { ok: true });
  });

  function progress(res, p, b, tab) {
    if (!Number.isInteger(b.seq) || !Number.isInteger(b.index) || b.index < 0 || b.index >= p.commands.length)
      return conflict(res, 'Invalid progress');
    if (tabs.has(tab)) tabs.get(tab).seen = Date.now();
    else refresh(tab);
    delete p.stale;
    if (!p.progress || b.seq > p.progress.seq) {
      p.progress = { seq: b.seq, index: b.index, detail: text(b.detail), output: text(b.output).slice(-4000), fraction: b.fraction };
      update();
    }
    sendJson(res, 200, { ok: true });
  }

  function wait(res, url, ready, value) {
    const timeout = Math.min(Number(url.searchParams.get('timeoutMs')) || 300000, 600000);
    const finish = code => {
      waiters.delete(check);
      clearTimeout(timer);
      sendJson(res, code, code === 200 ? value() : { ...value(), timedOutWaiting: true });
    };
    const check = () => {
      if (ready()) finish(200);
    };
    const timer = setTimeout(() => finish(408), timeout);
    res.on('close', () => {
      clearTimeout(timer);
      waiters.delete(check);
    });
    waiters.add(check);
    check();
  }
  const controlServer = serve(async (req, res, url) => {
    const path = url.pathname;
    const host = req.headers.host;
    if (
      !/^(?:127\.0\.0\.1|localhost):\d+$/.test(host) ||
      (req.headers.origin && req.headers.origin !== 'http://' + host) ||
      req.headers['sec-fetch-site'] === 'cross-site'
    )
      return missing(res);
    if (path.startsWith('/blobs')) return blob(req, res, path, true);
    if (req.method === 'POST' && path === '/propose') {
      const b = await readJson(req);
      const err = validateProposal(b);
      if (err) return sendJson(res, 400, { error: err });
      if (['screenshot', 'pull'].includes(b.attachment) && !scope.includes('adb'))
        return sendJson(res, 400, { error: 'ADB outside session scope' });
      const action = b.kind === 'action';
      const transport = action ? undefined : (b.transport ?? 'serial');
      if (transport && !scope.includes(transport)) return sendJson(res, 400, { error: 'Transport outside session scope' });
      const commands = action ? [] : b.commands.map(c => c.trim());
      const p = {
        id: randomUUID(),
        kind: action ? 'action' : 'command',
        target: b.target,
        attachment: b.attachment,
        path: b.path,
        part: b.part,
        transport,
        title: b.title.trim(),
        explanation: b.explanation.trim(),
        impact: b.impact,
        commands,
        waitPrompt: b.waitPrompt ?? 'u-boot=>',
        timeoutMs: b.timeoutMs ?? (transport === 'adb' && commands.some(c => /^pull-blob\s/.test(c)) ? 120000 : 20000),
        paceMs: b.paceMs ?? 4,
        sizes: commands.map(c => store.info(c.split(/\s+/)[c.startsWith('flash-blob ') ? 2 : 1])?.size),
        status: 'pending',
        createdAt: iso(),
      };
      if (p.impact === 'write') p.backups = verifyBackups(store, { ...p, backups: b.backups });
      proposals.set(p.id, p);
      store.save();
      emit(clients, 'queue', pending());
      update();
      return sendJson(res, 201, p);
    }
    const cleanup = path.match(/^\/proposals\/([^/]+)\/(discard-reads|resolve)$/);
    if (cleanup && req.method === 'POST') {
      const p = proposals.get(cleanup[1]);
      if (!p) return missing(res);
      if (cleanup[2] === 'discard-reads') {
        if (p.impact !== 'read-only' || active().some(q => q.backups?.some(b => store.info(b.id)?.source?.proposal === p.id)))
          return conflict(res, 'Cannot discard this backup');
        p.discard = true;
        store.discardReads(p.id);
        if (p.status === 'pending') {
          p.status = 'rejected';
          p.finishedAt = iso();
        }
      } else {
        const confirmation = await readJson(req);
        if (!p.stale || p.status !== 'running' || confirmation.deviceChecked !== true)
          return conflict(res, 'Check the device before resolving an unknown result');
        p.status = 'unknown';
        p.finishedAt = iso();
        delete p.stale;
        delete p.tab;
        store.discardReads(p.id);
        record({ kind: 'unknown', title: text(p.title), output: 'Engineer checked the device and released the queue.' });
      }
      store.save();
      emit(clients, 'queue', pending());
      update();
      return sendJson(res, 200, { ok: true });
    }
    if (req.method !== 'GET') return missing(res);
    if (path === '/admin') return html(res);
    if (path === '/terminal') return terminal.read(res, url.searchParams.get('follow') === '1');
    if (path === '/invite') {
      const kiln = new URL(kilnUrl);
      kiln.hash = 'bench=' + kilnKey;
      return sendJson(res, 200, {
        kiln,
        kilnSupport: kiln.href + '&requests=' + supportKey,
        publicUrl: 'http://127.0.0.1:' + publicServer.address().port,
        owner: '/?token=' + encodeURIComponent(token),
      });
    }
    if (path === '/events') {
      stream(res, observers);
      emit([res], 'status', status());
      emit([res], 'terminal', terminal.snapshot());
      return;
    }
    if (path === '/status') return sendJson(res, 200, { ...status(), proposals: [...proposals.values()].map(summary) });
    if (path === '/log') return sendJson(res, 200, { entries });
    if (path === '/wait-for-transport') {
      const name = url.searchParams.get('transport');
      if (![...scope, 'browser', 'kiln', 'kiln-requests', 'terminal'].includes(name))
        return sendJson(res, 400, { error: 'Unknown transport' });
      return wait(
        res,
        url,
        () =>
          name === 'kiln-requests'
            ? owner().kilnRequests
            : name === 'terminal'
              ? terminal.live()
              : name === 'browser'
                ? owner().benchConnected
                : name === 'kiln'
                  ? owner().kiln?.connected
                  : owner().transports[name],
        owner,
      );
    }
    const match = path.match(/^\/proposals\/([^/]+)(\/wait)?$/);
    const p = match && proposals.get(match[1]);
    if (!p) return missing(res);
    if (match[2])
      return wait(
        res,
        url,
        () => !['pending', 'running'].includes(p.status),
        () => p,
      );
    sendJson(res, 200, p);
  });

  let timer;
  async function start() {
    await new Promise(r => publicServer.listen(publicPort, publicHost, r));
    await new Promise(r => controlServer.listen(controlPort, '127.0.0.1', r));
    timer = setInterval(
      () => {
        const streaming = new Set([...clients].map(res => res.ownerTab));
        for (const [id, t] of tabs) if (!streaming.has(id) && Date.now() - t.seen >= presenceMs) leave(id);
        if (kiln?.seen && !owner().kiln.connected) {
          kiln.seen = 0;
          record({ kind: 'kiln', title: 'Kiln disconnected' });
        }
      },
      Math.min(1000, presenceMs),
    );
    const pub = publicServer.address().port,
      ctl = controlServer.address().port;
    return {
      token,
      publicPort: pub,
      controlPort: ctl,
      publicUrl: 'http://' + publicHost + ':' + pub + '/?token=' + encodeURIComponent(token),
      controlUrl: 'http://127.0.0.1:' + ctl,
    };
  }
  async function stop() {
    clearInterval(timer);
    for (const res of [...clients, ...observers]) res.end();
    await Promise.all(
      [publicServer, controlServer].map(
        server =>
          new Promise(r => {
            server.close(r);
            server.closeAllConnections();
          }),
      ),
    );
  }
  return { start, stop, token, publicServer, controlServer };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { PUBLIC_HOST, PUBLIC_PORT, CONTROL_PORT, BENCH_TOKEN, BENCH_STATE_DIR, KILN_URL } = process.env;
  if (BENCH_STATE_DIR && !BENCH_TOKEN) throw new Error('Set BENCH_TOKEN to resume a saved session.');
  const i = process.argv.indexOf('--transports');
  const relay = createBenchRelay({
    publicHost: PUBLIC_HOST,
    publicPort: Number(PUBLIC_PORT || 8788),
    controlPort: Number(CONTROL_PORT || 8789),
    token: BENCH_TOKEN,
    scope: i < 0 ? transports : (process.argv[i + 1] || '').split(','),
    stateDir: BENCH_STATE_DIR,
    kilnUrl: KILN_URL,
  });
  const info = await relay.start();
  console.log('Open ' + info.controlUrl + '/admin to copy private invite links.');
  console.log('Owner port ' + info.publicPort + ' · Keep control port ' + info.controlPort + ' local.');
}
