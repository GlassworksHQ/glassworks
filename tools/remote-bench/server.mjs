#!/usr/bin/env node
// Remote Bench Relay — owner-gated WebSerial bridge for remote hardware bring-up.
//
// Security model:
// - Public server (PUBLIC_PORT, default 8788, safe to tunnel via HTTPS) serves ONLY
//   `client.html` and token-scoped owner endpoints (`/session/<token>/*`). It NEVER
//   accepts command proposals.
// - Control server (CONTROL_PORT, default 8789, bound strictly to 127.0.0.1, NEVER
//   tunneled) lets the local engineer/agent propose commands with a mandatory
//   plain-English explanation and impact level (`read-only` | `ram-only` | `write`),
//   and wait for the hardware owner to click Approve or Reject in their browser.
// - Defense-in-depth: commands matching storage-write patterns MUST be tagged `write`
//   or the server rejects the proposal before it ever reaches the owner.

import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = dirname(fileURLToPath(import.meta.url));
const builtClientHtmlPath = join(dir, 'build', 'client.html');

export const VALID_TRANSPORTS = new Set(['serial', 'adb', 'fastboot', 'fel', 'rockusb']);

export const WRITE_PATTERNS = [
  /\bsaveenv\b/i,
  /\bmmc\s+write\b/i,
  /\bmmc\s+erase\b/i,
  /\bext[24]write\b/i,
  /\bfatwrite\b/i,
  /\bgzwrite\b/i,
  /\bfuse\s+prog\b/i,
  /\bfastboot\s+(flash|erase|flashing)\b/i,
  /\bflash-blob\b/i,
  /\bpush-blob\b.*\s\/dev\/block\//i,
  /\bflash:/i,
  /\bdd\b[^;|&]*\bof=/i,
  /\bflash_erase\b/i,
  /\bnand\s+(write|erase)\b/i,
  /\bsf\s+(write|erase|update)\b/i,
  /\bwrite\s+0x/i,
  /\bpm\s+(install|uninstall|disable|hide|clear)\b/i,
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
  const transport = body.transport ?? 'serial';
  if (!VALID_TRANSPORTS.has(transport)) {
    return '`transport` must be one of: serial, adb, fastboot, fel, rockusb.';
  }
  if (typeof title !== 'string' || !title.trim()) return '`title` is required.';
  if (typeof explanation !== 'string' || explanation.trim().length < 8) {
    return '`explanation` is required (plain-English description of what the command does and why).';
  }
  if (!VALID_IMPACTS.has(impact)) {
    return '`impact` must be one of: read-only, ram-only, write.';
  }
  if (!Array.isArray(commands) || commands.length === 0 || !commands.every(c => typeof c === 'string' && c.trim().length > 0)) {
    return '`commands` must be a non-empty array of non-empty strings.';
  }
  if (impact !== 'write') {
    for (const cmd of commands) {
      const hit = detectWriteCommand(cmd);
      if (hit) {
        return `Command "${cmd}" matches storage-write pattern (${hit}) and must declare impact="write".`;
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

export function createBenchRelay({
  publicHost = '127.0.0.1',
  publicPort = 8788,
  controlHost = '127.0.0.1',
  controlPort = 8789,
  token = randomBytes(16).toString('hex'),
  htmlPath = builtClientHtmlPath,
} = {}) {
  const proposals = new Map(); // id -> proposal state
  const blobs = new Map(); // id -> { data: Buffer, sha256: string, size: number }
  const waiters = new Map(); // id -> Set<fn(proposal)>
  const sseClients = new Set(); // Set<ServerResponse>
  const logEntries = [];
  let ownerState = {
    browserConnected: false,
    serialConnected: false,
    baudRate: null,
    lastSeen: null,
  };

  function broadcastSse(event, data) {
    const payload = `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
    for (const res of sseClients) {
      try { res.write(payload); } catch { sseClients.delete(res); }
    }
  }

  function resolveWaiters(proposal) {
    const set = waiters.get(proposal.id);
    if (!set) return;
    waiters.delete(proposal.id);
    for (const fn of set) fn(proposal);
  }

  // --- Public server (tunnel-safe: owner browser ONLY, cannot propose commands) ---
  const publicServer = createServer(async (req, res) => {
    const urlObj = new URL(req.url || '/', 'http://localhost');
    const path = urlObj.pathname;

    if (req.method === 'GET' && (path === '/' || path === '/client.html')) {
      const html = readFileSync(htmlPath, 'utf8');
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff',
      });
      res.end(html);
      return;
    }

    const prefix = `/session/${token}`;
    if (!path.startsWith(prefix + '/')) {
      sendJson(res, 404, { error: 'Not found' });
      return;
    }
    const sub = path.slice(prefix.length);

    const matchBlob = sub.match(/^\/blobs\/([^/]+)$/);
    if (req.method === 'GET' && matchBlob) {
      const b = blobs.get(matchBlob[1]);
      if (!b) { sendJson(res, 404, { error: 'Unknown blob id' }); return; }
      res.writeHead(200, {
        'Content-Type': 'application/octet-stream',
        'Content-Length': String(b.size),
        'Cache-Control': 'no-store',
        'X-Blob-Sha256': b.sha256,
      });
      res.end(b.data);
      return;
    }

    if (req.method === 'POST' && sub === '/blobs') {
      try {
        const data = await readRaw(req);
        const id = randomBytes(16).toString('hex');
        const sha256 = createHash('sha256').update(data).digest('hex');
        blobs.set(id, { data, sha256, size: data.length });
        sendJson(res, 201, { id, size: data.length, sha256 });
      } catch (e) {
        sendJson(res, 400, { error: e.message });
      }
      return;
    }

    if (req.method === 'GET' && sub === '/pending') {
      ownerState.browserConnected = true;
      ownerState.lastSeen = new Date().toISOString();
      const list = [...proposals.values()].filter(p => p.status === 'pending');
      sendJson(res, 200, { proposals: list });
      return;
    }

    if (req.method === 'GET' && sub === '/events') {
      res.writeHead(200, {
        'Content-Type': 'text/event-stream',
        'Cache-Control': 'no-store',
        'X-Accel-Buffering': 'no',
        Connection: 'keep-alive',
      });
      res.flushHeaders?.();
      res.write(`event: hello\ndata: ${JSON.stringify({ ok: true })}\n\n`);
      sseClients.add(res);
      ownerState.browserConnected = true;
      ownerState.lastSeen = new Date().toISOString();

      // Replay any pending proposals to a newly connected browser
      for (const p of proposals.values()) {
        if (p.status === 'pending') {
          res.write(`event: proposal\ndata: ${JSON.stringify(p)}\n\n`);
        }
      }

      const keepalive = setInterval(() => {
        try { res.write(': ping\n\n'); } catch {}
      }, 15000);

      req.on('close', () => {
        clearInterval(keepalive);
        sseClients.delete(res);
        ownerState.browserConnected = sseClients.size > 0;
      });
      return;
    }

    if (req.method === 'POST' && sub === '/telemetry') {
      try {
        const body = await readJson(req);
        ownerState = {
          browserConnected: sseClients.size > 0 || Boolean(body.browserConnected),
          serialConnected: Boolean(body.serialConnected),
          transports: body.transports && typeof body.transports === 'object' ? body.transports : ownerState.transports,
          baudRate: typeof body.baudRate === 'number' ? body.baudRate : ownerState.baudRate,
          lastSeen: new Date().toISOString(),
        };
        if (typeof body.logChunk === 'string' && body.logChunk.length > 0) {
          logEntries.push({ at: ownerState.lastSeen, kind: 'console', text: body.logChunk });
        }
        sendJson(res, 200, { ok: true });
      } catch (e) {
        sendJson(res, 400, { error: e.message });
      }
      return;
    }

    if (req.method === 'POST' && sub === '/decision') {
      try {
        const body = await readJson(req);
        const p = proposals.get(body.id);
        if (!p) { sendJson(res, 404, { error: 'Unknown proposal id' }); return; }
        if (p.status !== 'pending' && p.status !== 'running') {
          sendJson(res, 409, { error: `Proposal already ${p.status}` });
          return;
        }
        if (body.decision === 'running') {
          p.status = 'running';
          p.startedAt = new Date().toISOString();
          sendJson(res, 200, { ok: true });
          return;
        }
        if (body.decision === 'rejected') {
          p.status = 'rejected';
          p.reason = typeof body.reason === 'string' ? body.reason : 'Rejected by hardware owner';
          p.finishedAt = new Date().toISOString();
          logEntries.push({ at: p.finishedAt, kind: 'rejected', id: p.id, title: p.title, reason: p.reason });
          resolveWaiters(p);
          sendJson(res, 200, { ok: true });
          return;
        }
        if (body.decision === 'completed' || body.decision === 'error') {
          p.status = body.decision;
          p.output = typeof body.output === 'string' ? body.output : '';
          p.error = typeof body.error === 'string' ? body.error : undefined;
          p.durationMs = typeof body.durationMs === 'number' ? body.durationMs : undefined;
          p.finishedAt = new Date().toISOString();
          logEntries.push({
            at: p.finishedAt,
            kind: p.status,
            id: p.id,
            title: p.title,
            impact: p.impact,
            output: p.output,
            error: p.error,
          });
          resolveWaiters(p);
          sendJson(res, 200, { ok: true });
          return;
        }
        sendJson(res, 400, { error: 'Invalid decision' });
      } catch (e) {
        sendJson(res, 400, { error: e.message });
      }
      return;
    }

    sendJson(res, 404, { error: 'Not found' });
  });

  // --- Control server (strictly localhost — operator/agent ONLY) ---
  const controlServer = createServer(async (req, res) => {
    const urlObj = new URL(req.url || '/', 'http://localhost');
    const path = urlObj.pathname;

    if (req.method === 'GET' && path === '/status') {
      sendJson(res, 200, {
        owner: ownerState,
        sseClients: sseClients.size,
        proposals: [...proposals.values()].map(p => ({
          id: p.id, title: p.title, impact: p.impact, status: p.status, createdAt: p.createdAt,
        })),
      });
      return;
    }

    if (req.method === 'GET' && path === '/log') {
      sendJson(res, 200, { entries: logEntries });
      return;
    }

    if (req.method === 'POST' && path === '/blobs') {
      try {
        const data = await readRaw(req);
        const id = randomBytes(16).toString('hex');
        const sha256 = createHash('sha256').update(data).digest('hex');
        blobs.set(id, { data, sha256, size: data.length });
        sendJson(res, 201, { id, size: data.length, sha256 });
      } catch (e) {
        sendJson(res, 400, { error: e.message });
      }
      return;
    }

    const matchCtlBlob = path.match(/^\/blobs\/([^/]+)$/);
    if (req.method === 'GET' && matchCtlBlob) {
      const b = blobs.get(matchCtlBlob[1]);
      if (!b) { sendJson(res, 404, { error: 'Unknown blob id' }); return; }
      res.writeHead(200, {
        'Content-Type': 'application/octet-stream',
        'Content-Length': String(b.size),
        'Cache-Control': 'no-store',
        'X-Blob-Sha256': b.sha256,
      });
      res.end(b.data);
      return;
    }
    if (req.method === 'DELETE' && matchCtlBlob) {
      sendJson(res, 200, { ok: true, deleted: blobs.delete(matchCtlBlob[1]) });
      return;
    }

    if (req.method === 'POST' && path === '/propose') {
      try {
        const body = await readJson(req);
        const err = validateProposal(body);
        if (err) { sendJson(res, 400, { error: err }); return; }
        const proposal = {
          id: randomUUID(),
          transport: body.transport ?? 'serial',
          title: body.title.trim(),
          explanation: body.explanation.trim(),
          impact: body.impact,
          commands: body.commands.map(c => c.trim()),
          waitPrompt: body.waitPrompt ?? 'u-boot=>',
          timeoutMs: body.timeoutMs ?? 20000,
          paceMs: body.paceMs ?? 4,
          status: 'pending',
          createdAt: new Date().toISOString(),
        };
        proposals.set(proposal.id, proposal);
        broadcastSse('proposal', proposal);
        sendJson(res, 201, proposal);
      } catch (e) {
        sendJson(res, 400, { error: e.message });
      }
      return;
    }

    const matchWait = path.match(/^\/proposals\/([^/]+)\/wait$/);
    if (req.method === 'GET' && matchWait) {
      const p = proposals.get(matchWait[1]);
      if (!p) { sendJson(res, 404, { error: 'Unknown proposal id' }); return; }
      if (p.status !== 'pending' && p.status !== 'running') {
        sendJson(res, 200, p);
        return;
      }
      const maxWait = Math.min(Number(urlObj.searchParams.get('timeoutMs')) || 300000, 600000);
      let done = false;
      const onFinish = finalProposal => {
        if (done) return;
        done = true;
        clearTimeout(timer);
        sendJson(res, 200, finalProposal);
      };
      const set = waiters.get(p.id) || new Set();
      set.add(onFinish);
      waiters.set(p.id, set);
      const timer = setTimeout(() => {
        if (done) return;
        done = true;
        set.delete(onFinish);
        sendJson(res, 408, { ...p, timedOutWaiting: true });
      }, maxWait);
      req.on('close', () => {
        clearTimeout(timer);
        set.delete(onFinish);
      });
      return;
    }

    const matchGet = path.match(/^\/proposals\/([^/]+)$/);
    if (req.method === 'GET' && matchGet) {
      const p = proposals.get(matchGet[1]);
      if (!p) { sendJson(res, 404, { error: 'Unknown proposal id' }); return; }
      sendJson(res, 200, p);
      return;
    }

    sendJson(res, 404, { error: 'Not found' });
  });

  async function start() {
    await new Promise(r => publicServer.listen(publicPort, publicHost, r));
    await new Promise(r => controlServer.listen(controlPort, controlHost, r));
    const pubAddr = publicServer.address();
    const ctlAddr = controlServer.address();
    return {
      token,
      publicUrl: `http://${publicHost}:${pubAddr.port}/?token=${token}`,
      publicPort: pubAddr.port,
      controlUrl: `http://${controlHost}:${ctlAddr.port}`,
      controlPort: ctlAddr.port,
    };
  }

  async function stop() {
    for (const res of sseClients) {
      try { res.end(); } catch {}
    }
    sseClients.clear();
    await Promise.all([
      new Promise(r => publicServer.close(r)),
      new Promise(r => controlServer.close(r)),
    ]);
  }

  return { start, stop, token, publicServer, controlServer };
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  const relay = createBenchRelay({
    publicHost: process.env.PUBLIC_HOST || '127.0.0.1',
    publicPort: Number(process.env.PUBLIC_PORT || 8788),
    controlHost: '127.0.0.1', // strictly localhost
    controlPort: Number(process.env.CONTROL_PORT || 8789),
    token: process.env.BENCH_TOKEN || randomBytes(16).toString('hex'),
  });
  const info = await relay.start();
  console.log('=== Remote Bench Relay started ===');
  console.log(`Owner UI (tunnel this port):  http://127.0.0.1:${info.publicPort}/?token=${info.token}`);
  console.log(`  Tunnel path to share:       /?token=${info.token}`);
  console.log(`Local control API (private):  ${info.controlUrl}`);
  console.log('');
  console.log('Example tunnel:');
  console.log(`  cloudflared tunnel --url http://127.0.0.1:${info.publicPort}`);
  console.log('  # or: ssh -R 80:127.0.0.1:' + info.publicPort + ' nokey@localhost.run');
  console.log('Then share: <https-tunnel-url>/?token=' + info.token);
}
