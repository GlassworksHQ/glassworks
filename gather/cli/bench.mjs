import { createHash, randomBytes } from 'node:crypto';
import { constants } from 'node:fs';
import { chmod, mkdir, open, rename, rm, stat, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { prohibited, readsOnly } from '../../tools/remote-bench/device-policy.mjs';
import { label } from '../checks/new-device.mjs';
import { frameIdPattern } from '../checks/frames.mjs';
import { steps as catalogSteps } from '../worker/public/steps.mjs';
import { clean } from './research.mjs';
import { execStep, installApk, parseBenchTarget, ramBoot, readTarget, runTool, writeTarget } from './bench-transports.mjs';

export class BenchError extends Error {
  safe = true;
}
function fail(message) {
  throw new BenchError(message);
}

export const benchVersion = 'gather-bench-v1';
const safeId = /^[a-z0-9][a-z0-9._-]{0,63}$/;
const componentPattern = /^[A-Za-z0-9._]+\/[A-Za-z0-9._$]+$/;
const packagePattern = /^[A-Za-z0-9._]+$/;

export function listSteps(transport) {
  return transport ? catalogSteps.filter((s) => s.transport === transport) : catalogSteps;
}

export function isBenchSession(data) {
  return Boolean(
    data &&
      typeof data === 'object' &&
      !Array.isArray(data) &&
      data.version === benchVersion &&
      typeof data.device === 'string' &&
      label.test(data.device) &&
      Array.isArray(data.backups) &&
      Array.isArray(data.entries),
  );
}

async function inspectLocalFile(filePath) {
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- operator-selected local file, no symlinks
  const fh = await open(filePath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = await fh.stat();
    if (!st.isFile() || st.size === 0) fail('Expected a non-empty regular file.');
    const hash = createHash('sha256');
    let allZero = true;
    let allFF = true;
    for await (const chunk of fh.createReadStream({ autoClose: false })) {
      hash.update(chunk);
      if (allZero && chunk.some((b) => b !== 0x00)) allZero = false;
      if (allFF && chunk.some((b) => b !== 0xff)) allFF = false;
    }
    return { size: st.size, sha256: hash.digest('hex'), filler: allZero || allFF };
  } finally {
    await fh.close();
  }
}

async function readSessionFile(sessionDir) {
  const path = join(sessionDir, 'session.json');
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- validated session directory
  const fh = await open(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = await fh.stat();
    if (!st.isFile() || st.size > 4 * 1024 * 1024) fail('Invalid bench session file.');
    const data = JSON.parse(await fh.readFile('utf8'));
    if (!isBenchSession(data)) fail('Expected a gather-bench-v1 session.json file.');
    return data;
  } finally {
    await fh.close();
  }
}

async function writeSessionFile(sessionDir, session) {
  session.updated = new Date().toISOString();
  const path = join(sessionDir, 'session.json');
  const tmp = join(sessionDir, '.session-' + randomBytes(6).toString('hex') + '.tmp');
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- atomic session write in operator directory
  await writeFile(tmp, JSON.stringify(session, null, 2) + '\n', { encoding: 'utf8', mode: 0o600, flag: 'wx' });
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- atomic replace inside session directory
  await rename(tmp, path);
}

export async function initSession(sessionDir, { device, frame }) {
  if (!device || !label.test(device) || clean(device) !== device) {
    fail('Use --device with a public product name (no serials or private text).');
  }
  if (frame !== undefined && !frameIdPattern.test(frame)) {
    fail('Invalid --frame ID.');
  }
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- operator-chosen session directory
  await mkdir(sessionDir, { recursive: true, mode: 0o700 });
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- subdirectories of session directory
  await mkdir(join(sessionDir, 'backups'), { recursive: true, mode: 0o700 });
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- subdirectories of session directory
  await mkdir(join(sessionDir, 'artifacts'), { recursive: true, mode: 0o700 });
  const now = new Date().toISOString();
  const session = {
    version: benchVersion,
    device,
    ...(frame ? { frame } : {}),
    created: now,
    updated: now,
    backups: [],
    entries: [],
  };
  const path = join(sessionDir, 'session.json');
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- refuse to overwrite an existing session
  await writeFile(path, JSON.stringify(session, null, 2) + '\n', { encoding: 'utf8', mode: 0o600, flag: 'wx' });
  return session;
}

export async function loadSession(sessionDir) {
  return readSessionFile(sessionDir);
}

export async function recordCheckInSession(sessionDir, evidence) {
  const session = await readSessionFile(sessionDir);
  session.entries.push({
    id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
    at: new Date().toISOString(),
    kind: 'check',
    impact: 'read-only',
    title: evidence.script?.version ?? 'gather-check',
    status: 'ok',
    confidence: evidence.source === 'CLI' ? 'verified' : 'read',
    evidence,
  });
  await writeSessionFile(sessionDir, session);
  return session;
}

function redactLines(text, maxChars = 8192) {
  const safe = clean(String(text ?? '')).trim();
  return safe.length > maxChars ? safe.slice(0, maxChars) + '\n[truncated]' : safe;
}

export async function runBenchStep(
  sessionDir,
  { stepId, transport, commands, title, confirm = false, wait = 0, transportId },
  run = runTool,
) {
  const session = await readSessionFile(sessionDir);
  let resolvedTransport = transport;
  let resolvedCommands = commands ?? [];
  let resolvedTitle = title;
  let stepName = stepId;

  if (stepId) {
    const found = catalogSteps.find((s) => s.id === stepId);
    if (!found) fail('Unknown Gather step ID. Run `steps` to list available IDs.');
    resolvedTransport = found.transport;
    resolvedCommands = found.commands;
    resolvedTitle = title ?? found.title;
  }
  if (!resolvedTransport || !resolvedCommands.length) {
    fail('Specify a Gather step ID or --transport with one or more --cmd values.');
  }
  if (prohibited(resolvedTransport, resolvedCommands)) {
    fail('Refused by Gather device policy: prohibited command.');
  }

  const allScreencapOrRead =
    readsOnly(resolvedTransport, resolvedCommands) ||
    (resolvedTransport === 'adb' && resolvedCommands.every((c) => c === 'screencap-blob' || readsOnly('adb', [c])));
  const allReboot =
    (resolvedTransport === 'adb' && resolvedCommands.every((c) => /^reboot(?::(?:bootloader|loader|recovery))?$/.test(c))) ||
    (resolvedTransport === 'fastboot' && resolvedCommands.every((c) => c === 'reboot')) ||
    (resolvedTransport === 'rockusb' && resolvedCommands.every((c) => c === 'reset'));
  const impact = allScreencapOrRead ? 'read-only' : allReboot ? 'ram-only' : 'write';

  if (impact !== 'read-only' && !confirm) {
    fail('This step is not read-only (' + impact + '). Review the commands and pass --confirm to run it.');
  }

  const results = await execStep(resolvedTransport, resolvedCommands, { wait, transportId }, run);
  const artifacts = [];
  const formatted = [];
  for (const r of results) {
    if (r.png) {
      const filename = 'screencap-' + String(session.entries.length + 1).padStart(3, '0') + '.png';
      const outPath = join(sessionDir, 'artifacts', filename);
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- generated filename inside session artifacts dir
      await writeFile(outPath, r.png, { mode: 0o600, flag: 'wx' });
      artifacts.push({ kind: 'screencap', file: 'artifacts/' + filename, size: r.png.length });
    }
    formatted.push({ command: r.command, ok: r.ok, output: redactLines(r.output) });
  }
  const ok = formatted.length === resolvedCommands.length && formatted.every((r) => r.ok);
  const partial = formatted.some((r) => r.ok) && !ok;
  const entry = {
    id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
    at: new Date().toISOString(),
    kind: allReboot ? 'mode-switch' : artifacts.length ? 'screencap' : 'step',
    ...(stepName ? { stepId: stepName } : {}),
    transport: resolvedTransport,
    impact,
    title: resolvedTitle ?? resolvedCommands.join('; '),
    commands: resolvedCommands,
    status: ok ? 'ok' : partial ? 'partial' : 'failed',
    confidence: ok || partial ? 'verified' : 'untested',
    results: formatted,
    ...(artifacts.length ? { artifacts } : {}),
  };
  session.entries.push(entry);
  await writeSessionFile(sessionDir, session);
  return { session, entry, ok };
}

export async function runBenchPull(sessionDir, { path: remotePath, out, wait = 0, transportId }, run = runTool) {
  const session = await readSessionFile(sessionDir);
  const parsed = parseBenchTarget('adb', remotePath);
  if (!out) fail('Specify --out FILE for bench pull.');
  // Refuse to overwrite an existing file.
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- check operator-provided destination
  const exists = await stat(out).then(() => true, () => false);
  if (exists) fail('Output already exists. Choose a new file.');

  let ok = false;
  let meta;
  let note = '';
  try {
    await readTarget(parsed, out, { wait, transportId }, run);
    meta = await inspectLocalFile(out);
    ok = true;
  } catch (err) {
    note = clean(err.message);
    await rm(out, { force: true }).catch(() => {});
  }

  const entry = {
    id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
    at: new Date().toISOString(),
    kind: 'pull',
    transport: 'adb',
    impact: 'read-only',
    title: 'Pull ' + parsed.target,
    target: parsed.target,
    status: ok ? 'ok' : 'failed',
    confidence: ok ? 'verified' : 'untested',
    ...(meta ? { size: meta.size, sha256Prefix: meta.sha256.slice(0, 12) } : { error: note }),
  };
  session.entries.push(entry);
  await writeSessionFile(sessionDir, session);
  return { session, entry, ok };
}

export async function runBenchBackup(
  sessionDir,
  { transport, target, name, wait = 0, transportId },
  run = runTool,
) {
  const session = await readSessionFile(sessionDir);
  const parsed = parseBenchTarget(transport, target);
  if (parsed.transport === 'fastboot') {
    fail('Standard fastboot CLI cannot read partitions back. Use RockUSB, FEL, ADB, or Kiln/Gather room.');
  }
  const slug = name
    ? name.toLowerCase()
    : parsed.transport + '-' + parsed.target.replace(/[^a-zA-Z0-9]+/g, '-').replace(/^-|-$/g, '').toLowerCase();
  const id = slug.slice(0, 48) + '-' + String(session.backups.length + 1).padStart(2, '0');
  if (!safeId.test(id)) fail('Use a plain alphanumeric --name for the backup.');

  const backupsDir = join(sessionDir, 'backups');
  const tmp1 = join(backupsDir, '.read1-' + randomBytes(6).toString('hex') + '.tmp');
  const tmp2 = join(backupsDir, '.read2-' + randomBytes(6).toString('hex') + '.tmp');
  let ok = false;
  let backup;
  let failureReason = '';

  try {
    await readTarget(parsed, tmp1, { wait, transportId }, run);
    const first = await inspectLocalFile(tmp1);
    if (parsed.size !== undefined && first.size !== parsed.size) {
      throw Error('First read length did not match requested target size.');
    }
    if (first.filler) {
      throw Error('First read returned repeated 0x00 or 0xFF filler bytes; refusing to treat as a valid backup.');
    }

    await readTarget(parsed, tmp2, { wait, transportId }, run);
    const second = await inspectLocalFile(tmp2);
    if (second.size !== first.size || second.sha256 !== first.sha256) {
      throw Error('Independent stock reads disagreed (SHA-256 mismatch); backup rejected.');
    }

    const finalPath = join(backupsDir, id + '.bin');
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- verified backup inside session backups dir
    await rename(tmp1, finalPath);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- lock verified backup read-only
    await chmod(finalPath, 0o400);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- sha256 sidecar next to backup
    await writeFile(join(backupsDir, id + '.sha256'), first.sha256 + '  ' + id + '.bin\n', {
      encoding: 'utf8',
      mode: 0o400,
      flag: 'wx',
    });

    backup = {
      id,
      transport: parsed.transport,
      target: parsed.target,
      file: 'backups/' + id + '.bin',
      size: first.size,
      sha256: first.sha256,
      readTwice: true,
      verifiedAt: new Date().toISOString(),
    };
    session.backups.push(backup);
    ok = true;
  } catch (err) {
    failureReason = clean(err.message);
  } finally {
    await rm(tmp1, { force: true }).catch(() => {});
    await rm(tmp2, { force: true }).catch(() => {});
  }

  const entry = {
    id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
    at: new Date().toISOString(),
    kind: 'backup',
    transport: parsed.transport,
    impact: 'read-only',
    title: 'Backup ' + parsed.transport + ' ' + parsed.target,
    target: parsed.target,
    status: ok ? 'ok' : 'failed',
    confidence: ok ? 'verified' : 'untested',
    readTwice: ok,
    ...(backup
      ? { backupId: backup.id, size: backup.size, sha256Prefix: backup.sha256.slice(0, 12) }
      : { error: failureReason }),
  };
  session.entries.push(entry);
  await writeSessionFile(sessionDir, session);
  return { session, entry, backup, ok };
}

export async function runBenchRamBoot(sessionDir, { transport, image, spl = false, confirm = false }, run = runTool) {
  if (!confirm) fail('RAM boot changes running memory on the panel. Pass --confirm to proceed.');
  if (!image) fail('Specify --image FILE for bench ram-boot.');
  const session = await readSessionFile(sessionDir);
  const meta = await inspectLocalFile(image);

  let ok = false;
  let output = '';
  try {
    output = redactLines(await ramBoot(transport, { image, spl }, {}, run));
    ok = true;
  } catch (err) {
    output = redactLines(err.message);
  }

  const entry = {
    id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
    at: new Date().toISOString(),
    kind: 'ram-boot',
    transport,
    impact: 'ram-only',
    title: 'RAM boot via ' + transport + (spl ? ' (SPL)' : ''),
    status: ok ? 'ok' : 'failed',
    confidence: ok ? 'verified' : 'untested',
    size: meta.size,
    sha256Prefix: meta.sha256.slice(0, 12),
    output,
  };
  session.entries.push(entry);
  await writeSessionFile(sessionDir, session);
  return { session, entry, ok };
}

async function verifyBackupOnDisk(sessionDir, backup) {
  const fullPath = join(sessionDir, backup.file);
  const current = await inspectLocalFile(fullPath);
  if (current.size !== backup.size || current.sha256 !== backup.sha256) {
    fail('Recorded backup no longer matches its saved SHA-256 on disk. Refusing write.');
  }
  return fullPath;
}

async function writeAndVerify(sessionDir, session, { parsed, backup, imagePath, kind, title, wait, transportId }, run) {
  const imageMeta = await inspectLocalFile(imagePath);
  if (parsed.transport === 'rockusb') {
    if (imageMeta.size % 512 !== 0) fail('RockUSB write image size must be a multiple of 512 bytes.');
    if (imageMeta.size > backup.size) {
      fail('Image is larger than the verified backup range (' + backup.size + ' bytes). Refusing write.');
    }
  }

  let writeOk = false;
  let readBackMatched = false;
  let failurePhase = '';
  let failureReason = '';
  const verifyTmp = join(sessionDir, 'backups', '.verify-' + randomBytes(6).toString('hex') + '.tmp');

  try {
    await writeTarget(parsed, imagePath, { wait, transportId }, run);
    writeOk = true;
    const readSpecTarget =
      parsed.transport === 'rockusb'
        ? { ...parsed, sectors: imageMeta.size / 512, size: imageMeta.size }
        : parsed;
    await readTarget(readSpecTarget, verifyTmp, { wait, transportId }, run);
    const readBack = await inspectLocalFile(verifyTmp);
    if (readBack.size !== imageMeta.size || readBack.sha256 !== imageMeta.sha256) {
      failurePhase = 'verify';
      failureReason = 'Read-back SHA-256 did not match written image. Restore verified backup ' + backup.id + '.';
    } else {
      readBackMatched = true;
    }
  } catch (err) {
    failurePhase = writeOk ? 'verify' : 'write';
    failureReason = clean(err.message);
  } finally {
    await rm(verifyTmp, { force: true }).catch(() => {});
  }

  const ok = writeOk && readBackMatched;
  const entry = {
    id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
    at: new Date().toISOString(),
    kind,
    transport: parsed.transport,
    impact: 'write',
    title,
    target: parsed.target,
    backupId: backup.id,
    size: imageMeta.size,
    sha256Prefix: imageMeta.sha256.slice(0, 12),
    writeOk,
    readBackMatched,
    status: ok ? 'ok' : 'failed',
    confidence: ok ? 'verified' : 'untested',
    ...(failurePhase ? { failurePhase, error: failureReason } : {}),
  };
  session.entries.push(entry);
  await writeSessionFile(sessionDir, session);
  return { session, entry, ok };
}

export async function runBenchFlash(
  sessionDir,
  { transport, target, image, backupId, confirm = false, wait = 0, transportId },
  run = runTool,
) {
  if (!confirm) fail('Flashing writes to panel storage. Pass --confirm to proceed.');
  if (!image) fail('Specify --image FILE for bench flash.');
  const session = await readSessionFile(sessionDir);
  const parsed = parseBenchTarget(transport, target);
  if (!['rockusb', 'adb'].includes(parsed.transport)) {
    fail('Persistent flash with read-back verification is supported on rockusb and adb. Use ram-boot for Fastboot/FEL.');
  }
  const backup = backupId
    ? session.backups.find((b) => b.id === backupId && b.readTwice && b.transport === parsed.transport && b.target === parsed.target)
    : [...session.backups]
        .reverse()
        .find((b) => b.readTwice && b.transport === parsed.transport && b.target === parsed.target);
  if (!backup) {
    fail('No verified read-twice backup exists in this session for that target. Run bench backup first.');
  }
  await verifyBackupOnDisk(sessionDir, backup);
  return writeAndVerify(
    sessionDir,
    session,
    {
      parsed,
      backup,
      imagePath: image,
      kind: 'write',
      title: 'Flash ' + parsed.transport + ' ' + parsed.target,
      wait,
      transportId,
    },
    run,
  );
}

export async function runBenchRestore(
  sessionDir,
  { backupId, confirm = false, wait = 0, transportId },
  run = runTool,
) {
  if (!confirm) fail('Restoring writes the verified stock backup back to storage. Pass --confirm to proceed.');
  const session = await readSessionFile(sessionDir);
  const backup = session.backups.find((b) => b.id === backupId && b.readTwice);
  if (!backup) fail('Unknown verified backup ID. Run bench status to list backups.');
  const backupPath = await verifyBackupOnDisk(sessionDir, backup);
  const parsed = parseBenchTarget(backup.transport, backup.target);
  return writeAndVerify(
    sessionDir,
    session,
    {
      parsed,
      backup,
      imagePath: backupPath,
      kind: 'restore',
      title: 'Restore stock backup ' + backup.id + ' (' + parsed.transport + ' ' + parsed.target + ')',
      wait,
      transportId,
    },
    run,
  );
}

export async function runBenchInstall(
  sessionDir,
  { apk, deviceOwner, setHome, disablePkgs = [], confirm = false, wait = 0, transportId },
  run = runTool,
) {
  if (!confirm) fail('Installing an APK or changing launcher/device owner modifies Android state. Pass --confirm to proceed.');
  if (!apk) fail('Specify --apk FILE for bench install.');
  if (deviceOwner && !componentPattern.test(deviceOwner)) fail('Invalid --device-owner component.');
  if (setHome && !componentPattern.test(setHome)) fail('Invalid --set-home component.');
  for (const pkg of disablePkgs) {
    if (!packagePattern.test(pkg)) fail('Invalid --disable-pkg package name.');
  }
  const session = await readSessionFile(sessionDir);
  const meta = await inspectLocalFile(apk);
  const results = await installApk({ apk, deviceOwner, setHome, disablePkgs }, { wait, transportId }, run);
  const formatted = results.map((r) => ({ command: r.command, ok: r.ok, output: redactLines(r.output) }));
  const ok = formatted.length > 0 && formatted.every((r) => r.ok);

  const entry = {
    id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
    at: new Date().toISOString(),
    kind: 'install',
    transport: 'adb',
    impact: 'write',
    title: 'Install debug APK' + (deviceOwner ? ' + Device Owner' : '') + (setHome ? ' + HOME' : ''),
    size: meta.size,
    sha256Prefix: meta.sha256.slice(0, 12),
    status: ok ? 'ok' : 'failed',
    confidence: ok ? 'verified' : 'untested',
    results: formatted,
  };
  session.entries.push(entry);
  await writeSessionFile(sessionDir, session);
  return { session, entry, ok };
}

export function formatStatus(session) {
  const out = [
    'Gather bench · ' + session.device + (session.frame ? ' (' + session.frame + ')' : ''),
    'Created: ' + session.created.slice(0, 10) + ' · Updated: ' + session.updated.slice(0, 10),
    '',
    'Verified backups (' + session.backups.length + '):',
    ...(session.backups.length
      ? session.backups.map(
          (b) =>
            '  ' + b.id + ' · ' + b.transport + ' ' + b.target + ' · ' + b.size + ' bytes · sha256:' + b.sha256.slice(0, 12) + ' · read-twice verified',
        )
      : ['  None yet']),
    '',
    'Entries (' + session.entries.length + '):',
    ...(session.entries.length
      ? session.entries.map(
          (e) =>
            '  ' +
            e.id +
            ' [' +
            e.status +
            '] ' +
            e.kind +
            (e.transport ? ' (' + e.transport + ')' : '') +
            ' · ' +
            e.title,
        )
      : ['  None yet']),
  ];
  return out.join('\n');
}
