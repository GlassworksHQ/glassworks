import { validateProposal } from '../../../tools/remote-bench/proposal.mjs';
import {
  canAutoApprove,
  hostedDiagnostic,
  kilnDiagnostic,
  grantMs,
  redact,
  transports,
} from '../../../tools/remote-bench/policy.mjs';
import { readTarget } from '../../../tools/remote-bench/targets.mjs';

const flags = (value) => transports.filter((id) => value?.[id] === true);
const safe = (s, n = 500) => (typeof s === 'string' ? redact(s).slice(-n) : '');
const fileOf = (room, id) => room.files?.find((f) => f.id === id);
const verified = async (bucket, file) => {
  if (!file) return false;
  const head = await bucket.head(file.object);
  return head?.size === file.size && head.checksums.toJSON().sha256 === file.sha;
};
export function deviceView(room, connection) {
  const d = room.device;
  if (!d) return null;
  return {
    connected: d.connected,
    available: d.available,
    attached: d.connection === connection,
    proposal: d.proposal ? { ...d.proposal, epoch: undefined } : null,
    autoUntil: d.autoUntil,
    serial: d.baudRate,
    live: d.live,
  };
}
export function unplug(room, record) {
  const p = room.device?.proposal;
  if (p)
    record(room, 'result', {
      requestId: p.id,
      title: p.title,
      status: p.status === 'running' ? 'Unknown outcome' : 'Canceled',
    });
  delete room.device;
}
async function propose(room, role, b, bucket) {
  const d = room.device;
  if (!d || d.proposal || room.pending || room.request || room.connection) return;
  if (
    !Array.isArray(b.commands) ||
    !b.commands.length ||
    b.commands.length > 16 ||
    b.commands.some((s) => typeof s !== 'string' || s.length > 1024 || (/[\x00-\x1f\x7f]/.test(s) && s !== '\x03'))
  )
    return;
  const p = {
    id: crypto.randomUUID(),
    kind: 'command',
    requestedBy: role,
    status: 'pending',
    title: safe(b.title, 96),
    explanation: safe(b.explanation),
    impact: b.impact,
    transport: b.transport,
    commands: b.commands.map((s) => s.trim()),
    waitPrompt: b.waitPrompt ?? 'u-boot=>',
    paceMs: b.paceMs ?? 4,
    timeoutMs: b.timeoutMs ?? 20000,
  };
  if (
    !transports.includes(p.transport) ||
    validateProposal(p) ||
    p.waitPrompt.length > 80 ||
    !Number.isInteger(p.timeoutMs) ||
    !Number.isInteger(p.paceMs)
  )
    return;
  if (room.local !== true && !hostedDiagnostic(p)) return;
  // The Fastboot partition reader uses the S1 Plus U-Boot memory layout.
  if (
    room.local !== true &&
    p.transport === 'fastboot' &&
    p.commands[0].startsWith('read-blob ') &&
    room.frame?.id !== 'aqara-s1-plus'
  )
    return;
  if (role === 'agent') {
    const diagnostic =
      kilnDiagnostic(p.transport, p.commands) ||
      p.commands.every((c) => !!readTarget(p.transport, c)) ||
      (p.transport === 'serial' && p.commands.every((c) => /^(?:version|help|bdinfo|mmc info)$/.test(c)));
    const transition =
      p.impact === 'ram-only' &&
      p.commands.length === 1 &&
      ((p.transport === 'adb' && p.commands[0] === 'reboot:bootloader') ||
        (p.transport === 'fastboot' && p.commands[0] === 'reboot'));
    if (p.impact === 'write' || (!diagnostic && !transition)) return;
  }
  if (p.waitPrompt !== redact(p.waitPrompt)) return;
  if (p.commands.some((c) => c !== redact(c) && !/^((?:flash|push|stage)-blob) /.test(c))) return;
  // Resolve binary references on the server. Never take an owner's backup identity
  // or digest on faith from the proposing maintainer.
  for (const [i, cmd] of p.commands.entries()) {
    const [verb, ...args] = cmd.split(/\s+/);
    if (['pull-blob', 'read-blob'].includes(verb)) {
      if (!bucket || p.commands.length !== 1 || p.impact !== 'read-only' || !readTarget(p.transport, cmd)) return;
      if (verb === 'pull-blob' && (!args[0].startsWith('/') || (args[1] && Number(args[1]) > 67108864))) return;
      if (verb === 'pull-blob' && !args[1]) p.commands[i] += ' 67108864';
      if (verb === 'read-blob' && p.transport === 'rockusb' && Number(args[1]) > 131072) return;
      p.binaryRead = true;
    } else if (['push-blob', 'flash-blob', 'stage-blob'].includes(verb)) {
      if (!bucket || p.commands.length !== 1 || args.length !== (verb === 'stage-blob' ? 1 : 2)) return;
      if (p.transport !== (verb === 'push-blob' ? 'adb' : 'fastboot')) return;
      const file = fileOf(room, args[verb === 'flash-blob' ? 1 : 0]);
      if (!file?.staged || !(await verified(bucket, file))) return;
      p.image = file.id;
      p.sizes = [file.size];
      if (verb === 'stage-blob') {
        if (p.impact !== 'ram-only') return;
        p.commands[i] = 'stage-blob ' + file.id + ' ' + file.sha;
      } else {
        if (p.impact !== 'write') return;
        const target = verb === 'flash-blob' ? args[0] : args[1];
        if (!(verb === 'flash-blob' ? /^[\w.-]+$/ : /^\/[\w./-]+$/).test(target) || target.includes('..')) return;
        const backup = room.files.find(
          (f) =>
            f.backup?.connection === d.epoch &&
            f.backup.target === target &&
            f.backup.transport === p.transport &&
            f.backup.verified,
        );
        if (!backup || !(await verified(bucket, backup)) || (verb === 'flash-blob' && file.size > backup.size)) return;
        p.backups = [{ id: backup.id, size: backup.size, target }];
        p.commands[i] =
          verb === 'flash-blob'
            ? 'flash-blob ' + target + ' ' + file.id + ' ' + file.sha
            : 'push-blob ' + file.id + ' ' + file.sha + ' ' + target;
      }
    } else if (p.impact === 'write') return;
  }
  return p;
}

export async function deviceMessage(room, role, connection, b, bucket, record) {
  const d = room.device,
    body = b.body ?? {};
  const owner = role === 'owner';
  if (!room.joined || room.connection) return false;
  if (b.action === 'attach' && owner && !d) {
    room.device = { connection, epoch: crypto.randomUUID(), connected: [], available: [], autoUntil: 0, live: false };
    record(room, 'device', { title: 'Owner opened device controls' });
    if (room.request?.check === 'device') {
      record(room, 'result', {
        requestId: room.request.id,
        title: room.request.title,
        status: 'Device controls enabled',
      });
      delete room.request;
    }
    return true;
  }
  if (!d) return false;
  if (b.action === 'propose' && !owner) {
    const p = await propose(room, role, body, bucket);
    if (!p) return false;
    d.proposal = p;
    record(room, 'request', { id: p.id, title: p.title, reason: p.explanation, requestedBy: role });
    return true;
  }
  const p = d.proposal;
  if (b.action === 'cancel' && role === 'maintainer' && p?.status === 'pending' && body.id === p.id) {
    record(room, 'result', { requestId: p.id, title: p.title, status: 'Canceled' });
    delete d.proposal;
    return true;
  }
  if (!owner || d.connection !== connection) return false;
  switch (b.action) {
    case 'release':
      if (p?.status === 'running') return false;
      unplug(room, record);
      return true;
    case 'telemetry': {
      const connected = flags(body.transports),
        available = flags(body.available);
      if (connected.join() !== d.connected.join()) {
        d.autoUntil = 0;
        d.epoch = crypto.randomUUID();
        record(room, 'device', {
          title: connected.length ? 'Connected · ' + connected.join(', ') : 'Devices released',
        });
      }
      Object.assign(d, { connected, available, baudRate: Number(body.baudRate) || null });
      return true;
    }
    case 'auto':
      d.autoUntil = body.enabled === true && d.connected.length ? Date.now() + grantMs : 0;
      record(room, 'device', {
        title: d.autoUntil ? 'Basic probes enabled for ten minutes' : 'Automatic reads paused',
      });
      return true;
    case 'note':
      record(room, 'chat', { role, channel: 'all', text: safe(body.note) });
      return true;
  }
  if (!p || body.id !== p.id) return false;
  if (b.action === 'progress' && p.status === 'running') {
    p.progress = {
      index: Number.isInteger(body.index) ? body.index : 0,
      detail: safe(body.detail, 100),
      fraction: Number.isFinite(body.fraction) ? body.fraction : undefined,
    };
    return true;
  }
  if (b.action !== 'decision') return false;
  if (body.decision === 'running' && p.status === 'pending') {
    if (room.local !== true && !hostedDiagnostic(p)) return false;
    if (!d.connected.includes(p.transport) || (body.automatic && (!canAutoApprove(p) || d.autoUntil <= Date.now())))
      return false;
    if (p.image && !(await verified(bucket, fileOf(room, p.image)))) return false;
    if (p.impact === 'write') {
      const backup = fileOf(room, p.backups[0].id);
      if (
        body.automatic ||
        body.backupConfirmed !== true ||
        backup?.backup?.connection !== d.epoch ||
        !(await verified(bucket, backup))
      )
        return false;
    }
    if (p.impact === 'write') fileOf(room, p.backups[0].id).backup.verified = false;
    if (p.binaryRead) p.epoch = d.epoch;
    p.status = 'running';
    record(room, 'approved', { title: p.title, automatic: !!body.automatic });
    return true;
  }
  if (
    body.decision === 'rejected'
      ? p.status !== 'pending'
      : p.status !== 'running' || !['completed', 'error'].includes(body.decision)
  )
    return false;
  if (p.binaryRead && body.decision === 'completed') {
    const file = fileOf(room, p.id);
    if (
      !file?.backup ||
      file.backup.connection !== d.epoch ||
      p.epoch !== d.epoch ||
      body.results?.[0]?.blob?.id !== p.id
    ) {
      record(room, 'result', { requestId: p.id, title: p.title, status: 'Backup not verified' });
      delete d.proposal;
      return true;
    }
    file.backup.verified = true;
  }
  record(room, 'result', {
    requestId: p.id,
    title: p.title,
    status:
      body.decision === 'completed' ? 'Device output' : body.decision === 'rejected' ? 'Declined' : 'Device error',
    output: safe(body.error || body.reason || body.output, 4000),
  });
  delete d.proposal;
  return true;
}

export function transferScope(room, key, creator, id) {
  const d = room.device,
    p = d?.proposal;
  if (!d || room.files?.length >= 6) return null;
  if (room.local === true && key === room.keys.maintainer && room.creator === creator && id === 'stage')
    return { stage: true };
  if (
    key !== room.keys.owner ||
    !p?.binaryRead ||
    p.id !== id ||
    p.epoch !== d.epoch ||
    p.status !== 'running' ||
    fileOf(room, id)
  )
    return null;
  return {
    connection: d.epoch,
    transport: p.transport,
    target: p.commands[0]
      .split(/\s+/)
      .slice(1, p.transport === 'rockusb' ? 3 : 2)
      .join(' '),
  };
}
