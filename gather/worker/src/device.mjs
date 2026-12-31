import { binaryLimit, fileLimit } from '../public/transfers.mjs';
import { validateProposal } from '../../../tools/remote-bench/proposal.mjs';
import { canAutoApprove, hostedDiagnostic, grantMs, redact, transports } from '../../../tools/remote-bench/policy.mjs';
import {
  readSpec,
  flashRange,
  rawScript,
  overlaps,
  prohibited,
  readsOnly,
  adbPath,
  canArm,
  armKey,
  boards,
  problems,
} from '../../../tools/remote-bench/device-policy.mjs';

// Only layouts supported by Fastboot.readPartition and its flashVerified read-back.
const fastbootLayouts = new Map([['aqara-s1-plus', 'a133-uboot-mmc1']]);

export const benchMode = (env) => ((env.BENCH_MODE ?? 'full') === 'full' ? 'full' : 'diagnostics');
function allowed(room, p, mode) {
  if (mode !== 'full' && !hostedDiagnostic(p)) return false;
  if (p.transport === 'fastboot' && p.commands.some((c) => /^(?:read|flash|save)-blob\b/.test(c)))
    return fastbootLayouts.has(room.frame?.id);
  return true;
}

const flags = (value) => transports.filter((id) => value?.[id] === true);
const safe = (s, n = 500) => (typeof s === 'string' ? redact(s.slice(-4 * n)).slice(-n) : '');
const fileOf = (room, id) => room.files?.find((f) => f.id === id);
const verified = async (bucket, file) => {
  if (!bucket || !file) return false;
  const head = await bucket.head(file.object);
  return head?.size === file.size && head.checksums.toJSON().sha256 === file.sha;
};
export function deviceView(room, connection) {
  const d = room.device;
  if (!d) return null;
  return {
    board: d.board ?? { state: 'unknown', at: 0 },
    trouble: d.trouble ?? null,
    connected: d.connected,
    available: d.available,
    attached: d.connection === connection,
    proposal: d.proposal
      ? {
          ...d.proposal,
          epoch: undefined,
          armKey: undefined,
          armedUntil: activeArm(d.proposal) ? d.proposal.armedUntil : undefined,
        }
      : null,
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
function activeArm(p) {
  return p.armedUntil > Date.now() && p.armKey === armKey(p) && canArm(p);
}

function backupRange(f) {
  if (!f.backup?.target) return;
  const r = readSpec('serial', 'read-blob ' + f.backup.target);
  if (r?.size === f.size) return r.range;
}

// Select a covering set, including adjacent reads, without counting the same
// sector twice. A write consumes all overlapping evidence, even duplicate reads.
function covering(files, ranges) {
  const selected = new Set();
  for (const range of ranges) {
    let at = range.start;
    while (at < range.start + range.count) {
      let best,
        end = at;
      for (const file of files) {
        const r = backupRange(file);
        if (r?.device === range.device && r.start <= at && r.start + r.count > end) {
          best = file;
          end = r.start + r.count;
        }
      }
      if (!best) return;
      selected.add(best);
      at = end;
    }
  }
  return [...selected];
}

async function propose(room, role, b, bucket, mode, refuse) {
  const d = room.device;
  if (!d || d.proposal || room.pending || room.request || room.connection) return refuse('Another step is waiting.');
  if (
    !Array.isArray(b.commands) ||
    !b.commands.length ||
    b.commands.length > 16 ||
    // eslint-disable-next-line no-control-regex -- refuses control characters in a command except a lone Ctrl+C
    b.commands.some((s) => typeof s !== 'string' || s.length > 1024 || (/[\x00-\x1f\x7f]/.test(s) && s !== '\x03'))
  )
    return;
  const p = {
    id: crypto.randomUUID(),
    kind: 'command',
    frame: room.frame?.id,
    requestedBy: role,
    status: 'pending',
    title: safe(b.title, 96),
    explanation: safe(b.explanation),
    impact: b.impact,
    transport: b.transport,
    commands: b.commands.map((s) => s.trim()),
    waitPrompt: b.waitPrompt ?? 'u-boot=>',
    paceMs: b.paceMs ?? 4,
    timeoutMs: b.timeoutMs ?? (b.commands[0].trim().startsWith('pull-blob ') ? 120000 : 20000),
  };
  // These two narrowly parsed operations change Android state, but never
  // accept a partition, shell syntax, redirection or an arbitrary destination.
  const adb = p.transport === 'adb' && p.commands.length === 1;
  const temporary =
    adb && /^push-blob [a-f0-9-]{36} \/data\/local\/tmp\/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*$/.test(p.commands[0]);
  const install =
    adb && /^pm install (?:-r )?\/data\/local\/tmp\/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*\.apk$/.test(p.commands[0]);
  const screenshot = adb && p.commands[0] === 'screencap-blob';
  if ((temporary || install) && p.impact !== 'ram-only') return;
  const invalid = validateProposal(temporary || install ? { ...p, impact: 'write' } : p);
  if (invalid) return refuse(invalid.includes('Storage-write') ? 'Storage changes require a verified write.' : invalid);
  if (
    !transports.includes(p.transport) ||
    p.waitPrompt.length > 80 ||
    !Number.isInteger(p.timeoutMs) ||
    !Number.isInteger(p.paceMs) ||
    p.waitPrompt !== redact(p.waitPrompt)
  )
    return;
  if (!allowed(room, p, mode))
    return refuse(
      mode !== 'full' ? 'Only supported diagnostics are available.' : 'This frame has no verified Fastboot layout.',
    );
  if (p.transport !== 'serial' && p.commands.includes('\x03')) return;
  const [cmd] = p.commands;
  const [verb, ...args] = cmd.split(/ +/);
  const serial = p.transport === 'serial';
  const single = p.commands.length === 1;
  const raw = serial && p.impact === 'write' && verb !== 'flash-blob';
  if (!raw && prohibited(p.transport, p.commands))
    return refuse('This command can change protected storage or device settings.');
  if (p.commands.some((c) => c.startsWith('screencap-blob')) && !screenshot) return;
  if (screenshot) {
    if (p.impact !== 'read-only' || !bucket) return;
    p.binaryRead = true;
    return p;
  }
  if (p.commands.some((c) => /^(?:read|pull|save)-blob\b/i.test(c))) {
    const local = verb === 'save-blob';
    if (p.impact !== 'read-only' || p.commands.length > (local ? 1 : 8) || (!local && !bucket))
      return refuse('Request up to eight reads or one local save at a time.');
    if (!local && (room.files?.length ?? 0) + p.commands.length > fileLimit)
      return refuse('Make room for all the backup files first.');
    for (const [i, c] of p.commands.entries()) {
      const spec = readSpec(p.transport, c);
      if (
        !spec ||
        c !== redact(c) ||
        local !== c.startsWith('save-blob ') ||
        (!local && (spec.size > binaryLimit || spec.limit > binaryLimit))
      )
        return refuse(serial ? 'Use a valid MMC range of up to 1 MiB.' : 'Check the backup target and size.');
      p.commands[i] = c.replace(/ +/g, ' ');
      if (!local && p.transport === 'adb' && !spec.limit)
        p.commands[i] += ' ' + (mode === 'full' ? binaryLimit : 67108864);
    }
    if (local) p.localSave = true;
    else {
      p.binaryRead = true;
      p.readIds = p.commands.map((_, i) => (i ? crypto.randomUUID() : p.id));
    }
    return p;
  }

  const staged = async (id) => {
    const f = fileOf(room, id);
    return f?.staged && (await verified(bucket, f)) ? f : null;
  };
  if (['stage-blob', 'boot-blob'].includes(verb)) {
    const pair = verb === 'boot-blob' && ['fel', 'rockusb'].includes(p.transport);
    if (
      !single ||
      p.impact !== 'ram-only' ||
      (!pair && p.transport !== 'fastboot') ||
      args.length !== (pair ? 2 : 1) ||
      new Set(args).size !== args.length
    )
      return;
    if (p.transport === 'fel' && room.frame?.id !== 'aqara-s1-plus') return;
    const files = await Promise.all(args.map(staged));
    if (files.some((f) => !f)) return refuse('Staged file not found.');
    p.images = args;
    p.sizes = [files.reduce((sum, f) => sum + f.size, 0)];
    p.commands = [[verb, ...files.flatMap((f) => [f.id, f.sha])].join(' ')];
    p.unknownEffect = verb === 'boot-blob';
    return p;
  }
  if (p.impact === 'write' || temporary) {
    let target, ranges;
    if (raw) {
      ranges = rawScript(p.commands);
      if (!ranges) return refuse('Use mmc dev first, then only literal, nonoverlapping mmc write or erase commands.');
    } else {
      const push = verb === 'push-blob' && adb;
      if (
        !single ||
        !(push || (verb === 'flash-blob' && (serial || p.transport === 'fastboot'))) ||
        args.length !== (serial ? 4 : 2)
      )
        return;
      const file = await staged(push ? args[0] : args.at(-1));
      if (!file) return refuse('Staged file not found.');
      p.images = [file.id];
      p.sizes = [file.size];
      if (serial) {
        const range = flashRange(cmd, file.size);
        if (!range) return refuse('Use whole 512-byte blocks, up to 64 KiB, and a valid MMC target.');
        ranges = [range];
        p.commands = [cmd + ' ' + file.sha];
      } else {
        target = push ? args[1] : args[0];
        if (!(push ? adbPath(target) : /^[a-z0-9_]+$/.test(target)) || target !== redact(target)) return;
        p.commands = [
          push
            ? 'push-blob ' + file.id + ' ' + file.sha + ' ' + target
            : 'flash-blob ' + target + ' ' + file.id + ' ' + file.sha,
        ];
        if (temporary) return p;
      }
    }
    const files = (room.files ?? []).filter(
      ({ backup: b }) => b?.verified && b.connection === d.epoch && b.transport === p.transport,
    );
    const backups = ranges ? covering(files, ranges) : files.filter((f) => f.backup.target === target).slice(-1);
    if (!backups?.length) return refuse('Back up the entire target on this connection before writing to it.');
    if ((p.transport === 'fastboot' || target?.startsWith('/dev/')) && p.sizes[0] > backups[0].size)
      return refuse('The file is larger than the partition.');
    for (const f of backups)
      if (!(await verified(bucket, f))) return refuse('Back up the target again. The room copy could not be verified.');
    p.backups = backups.map((f) => ({ id: f.id, size: f.size, target: f.backup.target, sha256: f.sha }));
    if (ranges) p.ranges = ranges;
    return p;
  }
  if (p.commands.some((c) => c !== redact(c) || /\b(?:flash|push|stage|boot)-blob\b/i.test(c))) return;
  if (!hostedDiagnostic(p) && !readsOnly(p.transport, p.commands)) {
    p.impact = 'ram-only';
    p.unknownEffect = !install;
  }
  return p;
}

export async function deviceMessage(room, role, connection, b, bucket, record, mode = 'full', why = () => {}, agentOf) {
  const refuse = (message) => {
    why(message);
    return false;
  };
  const d = room.device,
    body = b.body ?? {};
  const owner = role === 'owner';
  if (!room.joined || room.connection) return refuse('Standalone device controls are unavailable.');
  if (b.action === 'attach' && owner && !d) {
    room.device = {
      connection,
      epoch: crypto.randomUUID(),
      board: { state: 'unknown', at: Date.now() },
      connected: [],
      available: [],
      autoUntil: 0,
      live: false,
    };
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
  if (!d) return refuse('Ask the owner to enable device controls first.');
  if (b.action === 'propose' && ['maintainer', 'agent'].includes(role)) {
    const p = await propose(room, role, body, bucket, mode, refuse);
    if (p === false) return false;
    if (!p) return refuse('Check the commands, impact and timing settings.');
    if (room.device !== d || d.proposal) return refuse('Another step is waiting.');
    // The owner sees who asks before they approve.
    p.agentOf = agentOf;
    d.proposal = p;
    record(room, 'request', {
      id: p.id,
      title: p.title,
      reason: p.explanation,
      requestedBy: role,
      agentOf,
      transport: p.transport,
      impact: p.impact,
      // Enough to say later exactly what ran, without crowding out the conversation.
      commands: p.commands.map((c) => c.slice(0, 400)),
    });
    return true;
  }
  const p = d.proposal;
  if (b.action === 'cancel' && role === 'maintainer' && p?.status === 'pending' && body.id === p.id) {
    record(room, 'result', { requestId: p.id, title: p.title, status: 'Canceled' });
    delete d.proposal;
    return true;
  }
  if (!owner || d.connection !== connection) return refuse('Only the connected owner can approve this step.');
  switch (b.action) {
    case 'release':
      if (p?.status === 'running') return false;
      unplug(room, record);
      return true;
    case 'telemetry': {
      const connected = flags(body.transports),
        available = flags(body.available);
      const { board, trouble, generation } = body;
      if (board !== undefined && !boards.includes(board)) return false;
      if (generation !== undefined && !Number.isSafeInteger(generation)) return false;
      if (
        trouble &&
        (!transports.includes(trouble.transport) ||
          !problems.includes(trouble.code) ||
          !['win', 'linux', 'other'].includes(trouble.os))
      )
        return false;
      d.trouble = trouble ? { transport: trouble.transport, code: trouble.code, os: trouble.os } : null;
      const changed = connected.join() !== d.connected.join() || (generation ?? 0) !== (d.generation ?? 0);
      d.generation = generation;
      const state = connected.length ? (board ?? 'unknown') : 'unknown';
      if (changed || d.board?.state !== state) d.board = { state, at: Date.now() };
      if (changed) {
        if (p && d.connected.some((t) => !connected.includes(t))) disarm(p);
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
  // The owner's browser repeats a result whose confirmation got lost. It counts once.
  if (b.action === 'decision' && body.id && body.id === d.settled && ['completed', 'error'].includes(body.decision))
    return true;
  if (!p || body.id !== p.id) return refuse('This step is no longer waiting.');
  if (p.armedUntil && !activeArm(p)) disarm(p);
  if (b.action === 'arm' && p.status === 'pending') {
    if (body.enabled === false) {
      disarm(p);
      return true;
    }
    if (
      body.enabled !== true ||
      p.armedUntil ||
      !allowed(room, p, mode) ||
      !canArm(p) ||
      d.connected.includes(p.transport)
    )
      return refuse('Only a disconnected diagnostic or backup read can wait for a connection.');
    p.armKey = armKey(p);
    p.armedUntil = Date.now() + 15 * 60_000;
    return true;
  }
  if (b.action === 'progress' && p.status === 'running') {
    const index = Number.isInteger(body.index) && body.index >= 0 && body.index < p.commands.length ? body.index : 0;
    const prefix = p.binaryRead && p.commands.length > 1 ? index + 1 + ' of ' + p.commands.length + ' · ' : '';
    p.progress = {
      index,
      detail: prefix + safe(body.detail, 100),
      fraction: Number.isFinite(body.fraction) ? body.fraction : undefined,
    };
    return true;
  }
  if (b.action !== 'decision') return false;
  if (body.decision === 'running' && p.status === 'pending') {
    if (!allowed(room, p, mode)) return refuse('This step is no longer allowed.');
    if ((p.armedUntil || body.armed) && (body.armed !== true || !activeArm(p) || body.automatic))
      return refuse('This approval expired or the step changed. Review it again.');
    const epoch = d.epoch;
    if (!d.connected.includes(p.transport) || (body.automatic && (!canAutoApprove(p) || d.autoUntil <= Date.now())))
      return refuse('Connect the requested device and review the step.');
    for (const id of p.images ?? (p.image ? [p.image] : [])) {
      const file = fileOf(room, id);
      if (!file?.staged || !p.commands[0].includes(id + ' ' + file.sha) || !(await verified(bucket, file)))
        return refuse('Staged file not found.');
    }
    if (p.impact === 'write') {
      if (p.transport === 'serial') {
        const ranges = p.commands[0].startsWith('flash-blob ')
          ? [flashRange(p.commands[0], p.sizes?.[0])]
          : rawScript(p.commands);
        if (!ranges?.length || !ranges.every(Boolean) || JSON.stringify(ranges) !== JSON.stringify(p.ranges))
          return refuse('The requested MMC blocks changed. Review a new step.');
      }
      if (body.automatic || body.backupConfirmed !== true || !p.backups?.length)
        return refuse('Confirm that you still have the local backup.');
      for (const ref of p.backups) {
        const f = fileOf(room, ref.id);
        if (
          !f?.backup?.verified ||
          f.backup.connection !== epoch ||
          f.backup.transport !== p.transport ||
          f.backup.target !== ref.target ||
          f.sha !== ref.sha256 ||
          f.size !== ref.size ||
          !(await verified(bucket, f))
        )
          return refuse('Back up the target again on this connection.');
      }
    }
    if (d.epoch !== epoch || room.device !== d || d.proposal !== p || p.status !== 'pending')
      return refuse('The connection or step changed.');
    if (p.impact === 'write' || p.unknownEffect) {
      for (const file of room.files ?? []) {
        const b = file.backup;
        if (b?.connection !== epoch || !b.verified) continue;
        // Two ADB paths can name one partition, so a write to either spends both.
        const aliased =
          p.transport === 'adb' && b.target?.startsWith('/dev/') && p.backups?.[0]?.target.startsWith('/dev/');
        if (p.unknownEffect || b.transport !== p.transport || aliased) {
          // A partition on a different interface may alias these sectors.
          b.verified = false;
          continue;
        }
        const prior = p.ranges && backupRange(file);
        if (prior ? p.ranges.some((r) => overlaps(prior, r)) : b.target === p.backups[0].target) b.verified = false;
      }
    }
    disarm(p);
    p.epoch = epoch;
    p.status = 'running';
    record(room, 'approved', { title: p.title, automatic: !!body.automatic });
    return true;
  }
  if (
    body.decision === 'rejected'
      ? p.status !== 'pending'
      : p.status !== 'running' || !['completed', 'error'].includes(body.decision)
  )
    return refuse('This step has already been claimed or finished.');
  let status, saved;
  if (p.binaryRead && body.decision !== 'rejected') {
    let count = 0;
    for (const [i, cmd] of p.commands.entries()) {
      const id = p.readIds?.[i] ?? p.id;
      const file = fileOf(room, id);
      const blob = body.results?.[i]?.blob;
      const spec = readSpec(p.transport, cmd);
      if (
        !file?.backup ||
        file.backup.connection !== p.epoch ||
        file.backup.transport !== p.transport ||
        file.backup.target !== (spec?.target ?? '') ||
        (spec?.size && file.size !== spec.size) ||
        file.size > spec?.limit ||
        blob?.id !== id ||
        blob.sha256 !== file.sha ||
        blob.size !== file.size ||
        !(await verified(bucket, file))
      )
        break;
      file.backup.verified = !file.backup.screenshot;
      count++;
    }
    if (count < p.commands.length)
      status =
        p.commands.length === 1
          ? 'Backup not verified'
          : 'Read ' + (count + 1) + ' of ' + p.commands.length + ' failed. ' + count + ' verified.';
  }
  if (p.localSave && body.decision === 'completed') {
    const spec = readSpec(p.transport, p.commands[0]);
    const f = body.results?.[0]?.saved;
    if (
      f?.target === spec.target &&
      typeof f.sha256 === 'string' &&
      /^[a-f0-9]{64}$/.test(f.sha256) &&
      Number.isSafeInteger(f.size) &&
      f.size > 0 &&
      (!spec.size || spec.size === f.size) &&
      !(f.size > spec.limit) &&
      p.epoch === d.epoch
    ) {
      saved = { target: spec.target, size: f.size, sha256: f.sha256 };
      status = 'Saved on the owner’s computer. Two reads matched.';
    } else status = 'Local backup not verified';
  }
  if (p.impact === 'write' && p.status === 'running' && p.epoch !== d.epoch) status = 'Unknown outcome';
  record(room, 'result', {
    requestId: p.id,
    title: p.title,
    status:
      status ??
      (body.decision === 'completed' ? 'Device output' : body.decision === 'rejected' ? 'Declined' : 'Device error'),
    saved,
    output: p.localSave
      ? saved
        ? saved.target + ' · ' + saved.size + ' bytes · SHA-256 ' + saved.sha256
        : ''
      : safe([body.error || body.reason, body.output].filter((v) => typeof v === 'string').join('\n'), 8000),
  });
  if (body.decision !== 'rejected') d.settled = p.id;
  delete d.proposal;
  return true;
}

function disarm(p) {
  delete p.armedUntil;
  delete p.armKey;
}

export function transferScope(room, key, creator, id, mode = 'full') {
  const d = room.device,
    p = d?.proposal;
  if (!d || room.files?.length >= fileLimit) return null;
  if (id === 'stage') {
    const maintainer = key === room.keys.maintainer && room.creator === creator;
    const agent = room.agent?.stage === 'connected' && room.agent.key === key;
    return mode === 'full' && (maintainer || agent) ? { stage: true, connection: d.connection } : null;
  }
  const index = (p?.readIds ?? [p?.id]).indexOf(id);
  if (
    key !== room.keys.owner ||
    !p?.binaryRead ||
    index < 0 ||
    !allowed(room, p, mode) ||
    (index > 0 && !fileOf(room, p.readIds[index - 1])) ||
    p.epoch !== d.epoch ||
    p.status !== 'running' ||
    fileOf(room, id)
  )
    return null;
  return {
    connection: d.epoch,
    transport: p.transport,
    screenshot: p.commands[0] === 'screencap-blob',
    target: readSpec(p.transport, p.commands[index])?.target ?? '',
  };
}
