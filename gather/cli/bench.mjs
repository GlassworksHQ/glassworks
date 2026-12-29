import { createHash, randomBytes } from 'node:crypto';
import { constants } from 'node:fs';
import { chmod, lstat, mkdir, open, rename, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { prohibited, readsOnly } from '../../tools/remote-bench/device-policy.mjs';
import { label } from '../checks/new-device.mjs';
import { frameIdPattern } from '../checks/frames.mjs';
import { steps as catalogSteps } from '../worker/public/steps.mjs';
import { clean } from './research.mjs';
import {
  BenchError,
  ROCKUSB_READ_WALL_FILL,
  ROCKUSB_READ_WALL_LBA,
  ROCKUSB_READ_WALL_SECTORS,
  execStep,
  fail,
  installApk,
  parseBenchTarget,
  pinAdb,
  probeRockusbReadWall,
  ramBoot,
  readTarget,
  runTool,
  writeTarget,
} from './bench-transports.mjs';

export { BenchError };
export const benchVersion = 'gather-bench-v1';

const safeId = /^[a-z0-9][a-z0-9._-]{0,63}$/;
const componentPattern = /^[A-Za-z0-9._]+\/[A-Za-z0-9._]+$/;
const packagePattern = /^[A-Za-z0-9._]+$/;

// Protected RockUSB eMMC regions (see docs/restore-rockusb.md).
const UBOOT_A_START = 0x4000;
const UBOOT_B_START = 0x5000;
const UBOOT_B_END = 0x6000;

// Sensitive identifier commands that must never leak bare serials or device IDs into logs/sessions.
const sensitiveCommand =
  /^(?:getprop(?:\s+(?:ro\.(?:boot\.)?serialno|ro\.ril\.oem\.sno|persist\.radio\.serialno|ril\.serialnumber))?|settings get secure (?:android_id|bluetooth_address|wifi_mac))$/i;

export function listSteps(transport) {
  const runnable = catalogSteps.filter(
    (s) => s.transport !== 'serial' && !s.commands.some((c) => /^(?:read|save|flash)-blob\b/.test(c)),
  );
  return transport ? runnable.filter((s) => s.transport === transport) : runnable;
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

function redactPaths(text, extraPaths = []) {
  let out = String(text ?? '');
  for (const p of extraPaths) {
    if (p && p.length >= 3) out = out.split(p).join('[path removed]');
  }
  out = out.replace(/(?:\/(?:private\/)?(?:Users|home|var\/folders|tmp)\/[^\s:'"<>]+|[A-Za-z]:\\Users\\[^\s:'"<>]+)/g, '[path removed]');
  return clean(out);
}

function redactLines(text, extraPaths = [], maxChars = 8192) {
  const safe = redactPaths(text, extraPaths).trim();
  return safe.length > maxChars ? safe.slice(0, maxChars) + '\n[truncated]' : safe;
}

async function inspectLocalFile(filePath, { prefixLength } = {}) {
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- operator-selected local file, no symlinks
  const fh = await open(filePath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = await fh.stat();
    if (!st.isFile() || st.size === 0) fail('Expected a non-empty regular file.');
    const hash = createHash('sha256');
    const prefixHash = prefixLength !== undefined ? createHash('sha256') : undefined;
    const tailHash = prefixLength !== undefined ? createHash('sha256') : undefined;
    let offset = 0;
    let allZero = true;
    let allFF = true;
    let allCC = true;
    let curCCRun = 0;
    let maxCCRun = 0;
    for await (const chunk of fh.createReadStream({ autoClose: false })) {
      hash.update(chunk);
      if (prefixHash && tailHash) {
        if (offset + chunk.length <= prefixLength) {
          prefixHash.update(chunk);
        } else if (offset >= prefixLength) {
          tailHash.update(chunk);
        } else {
          const split = prefixLength - offset;
          prefixHash.update(chunk.subarray(0, split));
          tailHash.update(chunk.subarray(split));
        }
      }
      offset += chunk.length;
      for (let i = 0; i < chunk.length; i += 1) {
        const b = chunk[i];
        if (allZero && b !== 0x00) allZero = false;
        if (allFF && b !== 0xff) allFF = false;
        if (allCC && b !== ROCKUSB_READ_WALL_FILL) allCC = false;
        if (b === ROCKUSB_READ_WALL_FILL) {
          curCCRun += 1;
          if (curCCRun > maxCCRun) maxCCRun = curCCRun;
        } else {
          curCCRun = 0;
        }
      }
    }
    const trailingCC = curCCRun;
    return {
      size: st.size,
      sha256: hash.digest('hex'),
      ...(prefixHash && tailHash ? { prefixSha256: prefixHash.digest('hex'), tailSha256: tailHash.digest('hex') } : {}),
      allCC,
      filler: allZero || allFF || allCC,
      ccWallTail: trailingCC >= 512 || maxCCRun >= 8192,
    };
  } finally {
    await fh.close();
  }
}

async function computeCombinedSha256(imagePath, backupPath, imageSize) {
  const hash = createHash('sha256');
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- verified image file
  const imgFh = await open(imagePath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    for await (const chunk of imgFh.createReadStream({ autoClose: false })) hash.update(chunk);
  } finally {
    await imgFh.close();
  }
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- verified backup file inside session
  const bkpFh = await open(backupPath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = await bkpFh.stat();
    if (imageSize < st.size) {
      for await (const chunk of bkpFh.createReadStream({ start: imageSize, autoClose: false })) hash.update(chunk);
    }
  } finally {
    await bkpFh.close();
  }
  return hash.digest('hex');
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

async function ensureNotExists(filePath) {
  // Use lstat so dangling symlinks are also detected and refused.
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- check operator-provided destination
  const exists = await lstat(filePath).then(() => true, () => false);
  if (exists) fail('Output already exists. Choose a new file.');
}

async function checkRockusbReadWall(sessionDir, parsed, run) {
  if (parsed.transport !== 'rockusb' || parsed.startLba + parsed.sectors <= ROCKUSB_READ_WALL_LBA) return;
  const probeTmp = join(sessionDir, 'backups', '.wall-' + randomBytes(6).toString('hex') + '.tmp');
  try {
    await probeRockusbReadWall(probeTmp, run);
    const probe = await inspectLocalFile(probeTmp);
    if (probe.size !== ROCKUSB_READ_WALL_SECTORS * 512 || probe.allCC || probe.filler) {
      fail(
        'RockUSB 32 MiB read wall detected at LBA 65536 (0xCC filler). Stock U-Boot Loader cannot read past 32 MiB; refusing range crossing LBA 65536. Use Kiln or a read-wall-free loader.',
      );
    }
  } finally {
    await rm(probeTmp, { force: true }).catch(() => {});
  }
}

function checkProtectedRockusbRange(parsed, allowUbootA = false) {
  if (parsed.transport !== 'rockusb') return;
  const endLba = parsed.startLba + parsed.sectors;
  if (parsed.startLba < UBOOT_A_START) {
    fail('Refusing RockUSB write overlapping GPT/idbloader (below LBA 0x4000).');
  }
  if (parsed.startLba < UBOOT_B_END && endLba > UBOOT_B_START) {
    fail('Refusing RockUSB write overlapping U-Boot Copy B (LBA 0x5000..0x5fff). Never overwrite the fallback bootloader copy.');
  }
  if (parsed.startLba < UBOOT_B_START && endLba > UBOOT_A_START) {
    if (!allowUbootA || parsed.startLba !== UBOOT_A_START || parsed.sectors > 4096) {
      fail(
        'Refusing RockUSB write overlapping U-Boot Copy A (LBA 0x4000..0x4fff). Use BOOT_START BOOT_SECTORS from rockusb-gpt, or pass --allow-uboot-a for a <= 2 MiB Copy A write.',
      );
    }
  }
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
  const checkDevice = evidence.script?.device;
  if (checkDevice && checkDevice !== session.device) {
    fail('Check device name does not match this bench session’s device.');
  }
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

function isAllowedBenchCommand(transport, command) {
  if (readsOnly(transport, [command])) return true;
  if (transport === 'adb' && (command === 'screencap-blob' || /^reboot(?::(?:bootloader|loader|recovery))?$/.test(command))) {
    return true;
  }
  if (transport === 'fastboot' && command === 'reboot') return true;
  if (transport === 'rockusb' && command === 'reset') return true;
  return false;
}

export async function runBenchStep(
  sessionDir,
  { stepId, transport, commands, title, confirm = false, wait = 0, transportId, out },
  run = runTool,
) {
  if (out) await ensureNotExists(out);
  const session = await readSessionFile(sessionDir);
  let resolvedTransport = transport;
  let resolvedCommands = commands ?? [];
  let resolvedTitle = title;
  const stepName = stepId;

  if (stepId) {
    const found = listSteps().find((s) => s.id === stepId);
    if (!found) fail('Unknown or non-CLI Gather step ID. Run `steps` to list supported IDs.');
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
  if (resolvedCommands.some((c) => sensitiveCommand.test(c.trim()))) {
    fail('Refused: reading device serial numbers or hardware identifiers is blocked by Gather privacy rules.');
  }
  if (!stepId && resolvedCommands.some((c) => !isAllowedBenchCommand(resolvedTransport, c))) {
    fail(
      'Refused: bench step only runs catalog steps, read-only commands, screencap-blob, or explicit reboots. Use bench backup/flash/restore/install for storage or app changes.',
    );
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
  const extraPaths = [sessionDir, process.cwd()];
  for (const r of results) {
    if (r.png) {
      const filename = 'screencap-' + String(session.entries.length + 1).padStart(3, '0') + '.png';
      const outPath = join(sessionDir, 'artifacts', filename);
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- generated filename inside session artifacts dir
      await writeFile(outPath, r.png, { mode: 0o600, flag: 'wx' });
      artifacts.push({ kind: 'screencap', file: 'artifacts/' + filename, size: r.png.length });
    }
    formatted.push({ command: r.command, ok: r.ok, output: redactLines(r.output, extraPaths) });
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
    confidence: ok ? 'verified' : 'untested',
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
  await ensureNotExists(out);

  let ok = false;
  let meta;
  let note = '';
  try {
    const pinnedAdbId = await pinAdb(run, { wait, transportId });
    await readTarget(parsed, out, { pinnedAdbId }, run);
    meta = await inspectLocalFile(out);
    ok = true;
  } catch (err) {
    note = redactLines(err.message, [out, sessionDir, process.cwd()]);
    await rm(out, { recursive: true, force: true }).catch(() => {});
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
  if (parsed.transport === 'adb' && /^\/dev(?:\/|$)/.test(parsed.target)) {
    fail('Refusing ADB backup from /dev/*: use RockUSB, FEL, or Kiln for raw partition reads.');
  }

  const slug = name
    ? name.toLowerCase()
    : parsed.transport + '-' + parsed.target.replace(/[^a-zA-Z0-9]+/g, '-').replace(/^-|-$/g, '').toLowerCase();
  const id = slug.slice(0, 48) + '-' + String(session.backups.length + 1).padStart(2, '0');
  if (!safeId.test(id)) fail('Use a plain alphanumeric --name for the backup.');

  const hasPriorWrite = session.entries.some(
    (e) => (e.kind === 'write' || e.kind === 'restore') && e.transport === parsed.transport && e.target === parsed.target,
  );
  const origin = hasPriorWrite ? 'post-write' : 'stock';

  const backupsDir = join(sessionDir, 'backups');
  const tmp1 = join(backupsDir, '.read1-' + randomBytes(6).toString('hex') + '.tmp');
  const tmp2 = join(backupsDir, '.read2-' + randomBytes(6).toString('hex') + '.tmp');
  let ok = false;
  let backup;
  let failureReason = '';

  try {
    await checkRockusbReadWall(sessionDir, parsed, run);
    const pinnedAdbId = parsed.transport === 'adb' ? await pinAdb(run, { wait, transportId }) : undefined;
    await readTarget(parsed, tmp1, { pinnedAdbId }, run);
    const first = await inspectLocalFile(tmp1);
    if (parsed.size !== undefined && first.size !== parsed.size) {
      fail('First read length did not match requested target size.');
    }
    if (first.filler || first.ccWallTail) {
      fail('Read returned uniform filler or 0xCC read-wall tail; refusing to treat as a valid backup.');
    }

    await readTarget(parsed, tmp2, { pinnedAdbId }, run);
    const second = await inspectLocalFile(tmp2);
    if (second.size !== first.size || second.sha256 !== first.sha256) {
      fail('Independent stock reads disagreed (SHA-256 mismatch); backup rejected.');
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
      origin,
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
    failureReason = redactLines(err.message, [sessionDir, process.cwd()]);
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
    title: 'Backup (' + origin + ') ' + parsed.transport + ' ' + parsed.target,
    target: parsed.target,
    origin,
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
    output = redactLines(await ramBoot(transport, { image, spl }, {}, run), [image, sessionDir, process.cwd()]);
    ok = true;
  } catch (err) {
    output = redactLines(err.message, [image, sessionDir, process.cwd()]);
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

async function verifyBackupOnDisk(sessionDir, backup, parsed) {
  if (!safeId.test(backup.id) || backup.file !== 'backups/' + backup.id + '.bin') {
    fail('Backup record path is not confined to session backups/. Refusing write.');
  }
  if (parsed.size !== undefined && backup.size !== parsed.size) {
    fail('Recorded backup size does not match target size. Refusing write.');
  }
  const fullPath = join(sessionDir, 'backups', backup.id + '.bin');
  const current = await inspectLocalFile(fullPath);
  if (current.size !== backup.size || current.sha256 !== backup.sha256) {
    fail('Recorded backup no longer matches its saved SHA-256 on disk. Refusing write.');
  }
  return fullPath;
}

function expectedHashesForTarget(session, backup, parsed) {
  const hashes = new Set([backup.sha256]);
  for (const e of session.entries) {
    if (
      (e.kind === 'write' || e.kind === 'restore') &&
      e.transport === parsed.transport &&
      e.target === parsed.target &&
      e.readBackMatched === true &&
      typeof e.postFullSha256 === 'string'
    ) {
      hashes.add(e.postFullSha256);
    }
  }
  return hashes;
}

async function writeAndVerify(
  sessionDir,
  session,
  { parsed, backup, backupPath, imagePath, kind, title, wait, transportId },
  run,
) {
  const imageMeta = await inspectLocalFile(imagePath);
  if (imageMeta.size > backup.size) {
    fail('Image is larger than the verified backup (' + backup.size + ' bytes). Refusing write.');
  }
  if (parsed.transport === 'rockusb' && imageMeta.size % 512 !== 0) {
    fail('RockUSB write image size must be a multiple of 512 bytes.');
  }

  // Probe 32 MiB read wall BEFORE touching storage, and pin ADB once for the entire operation.
  await checkRockusbReadWall(sessionDir, parsed, run);
  const pinnedAdbId = parsed.transport === 'adb' ? await pinAdb(run, { wait, transportId }) : undefined;

  // Tie session to the connected panel: confirm live bytes match the backup or last verified write.
  const preTmp = join(sessionDir, 'backups', '.pre-' + randomBytes(6).toString('hex') + '.tmp');
  let preHash;
  try {
    await readTarget(parsed, preTmp, { pinnedAdbId, expectedSize: backup.size }, run);
    const preMeta = await inspectLocalFile(preTmp);
    preHash = preMeta.sha256;
  } finally {
    await rm(preTmp, { force: true }).catch(() => {});
  }
  const expected = expectedHashesForTarget(session, backup, parsed);
  if (!expected.has(preHash)) {
    fail(
      'Attached panel target contents do not match this session’s backup or last verified write. Confirm the same panel is connected before writing.',
    );
  }

  const expectedFullSha256 =
    parsed.transport === 'rockusb' && imageMeta.size < backup.size
      ? await computeCombinedSha256(imagePath, backupPath, imageMeta.size)
      : imageMeta.sha256;
  const backupTailMeta =
    parsed.transport === 'rockusb' && imageMeta.size < backup.size
      ? await inspectLocalFile(backupPath, { prefixLength: imageMeta.size })
      : undefined;

  // Persist a `started` entry BEFORE writing so Ctrl+C or a crash never leaves an unrecorded mutation.
  const entry = {
    id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
    at: new Date().toISOString(),
    kind,
    transport: parsed.transport,
    impact: 'write',
    title,
    target: parsed.target,
    backupId: backup.id,
    backupOrigin: backup.origin ?? 'stock',
    size: imageMeta.size,
    sha256Prefix: imageMeta.sha256.slice(0, 12),
    writeOk: false,
    readBackMatched: false,
    status: 'started',
    confidence: 'untested',
  };
  session.entries.push(entry);
  await writeSessionFile(sessionDir, session);

  let writeOk = false;
  let readBackMatched = false;
  let failurePhase = '';
  let failureReason = '';
  let storageState;
  const verifyTmp = join(sessionDir, 'backups', '.verify-' + randomBytes(6).toString('hex') + '.tmp');
  const restoreHint = 'Do NOT reboot yet. Restore verified backup with: gather bench restore --session DIR --backup ' + backup.id + ' --confirm';

  try {
    await writeTarget(parsed, imagePath, { pinnedAdbId, expectedSize: imageMeta.size }, run);
    writeOk = true;
    await checkRockusbReadWall(sessionDir, parsed, run);
    await readTarget(parsed, verifyTmp, { pinnedAdbId, expectedSize: backup.size }, run);
    if (parsed.transport === 'rockusb' && imageMeta.size < backup.size) {
      const readBack = await inspectLocalFile(verifyTmp, { prefixLength: imageMeta.size });
      const prefixOk = readBack.size === backup.size && readBack.prefixSha256 === imageMeta.sha256;
      const tailOk = readBack.tailSha256 === backupTailMeta.tailSha256;
      if (!prefixOk || !tailOk) {
        failurePhase = 'verify';
        failureReason =
          (!prefixOk ? 'Read-back prefix SHA-256 did not match written image. ' : 'Untouched tail after written image changed unexpectedly. ') +
          restoreHint;
      } else {
        readBackMatched = true;
      }
    } else {
      const readBack = await inspectLocalFile(verifyTmp);
      if (readBack.size !== imageMeta.size || readBack.sha256 !== imageMeta.sha256) {
        failurePhase = 'verify';
        failureReason = 'Read-back SHA-256 did not match written image. ' + restoreHint;
      } else {
        readBackMatched = true;
      }
    }
  } catch (err) {
    failurePhase = writeOk ? 'verify' : 'write';
    const cleanErr = redactLines(err.message, [imagePath, backupPath, sessionDir, process.cwd()]);
    if (!writeOk) {
      // Best-effort post-failure read-back probe to check whether storage was partially modified.
      try {
        await readTarget(parsed, verifyTmp, { pinnedAdbId, expectedSize: backup.size }, run);
        const afterMeta = await inspectLocalFile(verifyTmp);
        storageState = afterMeta.sha256 === preHash ? 'unchanged' : 'changed';
      } catch {
        storageState = 'unknown';
      }
      failureReason =
        cleanErr +
        ' (storage state: ' +
        storageState +
        '). ' +
        (storageState === 'unchanged' ? 'Storage appears unchanged.' : restoreHint);
    } else {
      failureReason = cleanErr + '. ' + restoreHint;
    }
  } finally {
    await rm(verifyTmp, { force: true }).catch(() => {});
  }

  const ok = writeOk && readBackMatched;
  entry.writeOk = writeOk;
  entry.readBackMatched = readBackMatched;
  entry.status = ok ? 'ok' : 'failed';
  entry.confidence = ok ? 'verified' : 'untested';
  if (ok) entry.postFullSha256 = expectedFullSha256;
  if (failurePhase) {
    entry.failurePhase = failurePhase;
    entry.error = failureReason;
  }
  if (storageState) entry.storageState = storageState;
  await writeSessionFile(sessionDir, session);
  return { session, entry, ok };
}

export async function runBenchFlash(
  sessionDir,
  { transport, target, image, backupId, allowUbootA = false, confirm = false, wait = 0, transportId },
  run = runTool,
) {
  if (!confirm) fail('Flashing writes to panel storage. Pass --confirm to proceed.');
  if (!image) fail('Specify --image FILE for bench flash.');
  const session = await readSessionFile(sessionDir);
  const parsed = parseBenchTarget(transport, target);
  if (!['rockusb', 'adb'].includes(parsed.transport)) {
    fail('Persistent flash with read-back verification is supported on rockusb and adb. Use ram-boot for Fastboot/FEL.');
  }
  if (parsed.transport === 'adb' && /^\/dev(?:\/|$)/.test(parsed.target)) {
    fail('Refusing ADB flash to /dev/*: adb push unlinks symlinks like /dev/block/by-name/* instead of writing block devices. Use RockUSB or Kiln.');
  }
  checkProtectedRockusbRange(parsed, allowUbootA);

  const matches = session.backups.filter((b) => b.readTwice && b.transport === parsed.transport && b.target === parsed.target);
  const backup = backupId
    ? matches.find((b) => b.id === backupId)
    : matches.find((b) => (b.origin ?? 'stock') === 'stock');
  if (!backup) {
    fail('No verified read-twice stock backup exists in this session for that target. Run bench backup first.');
  }
  const backupPath = await verifyBackupOnDisk(sessionDir, backup, parsed);
  return writeAndVerify(
    sessionDir,
    session,
    {
      parsed,
      backup,
      backupPath,
      imagePath: image,
      kind: 'write',
      title: 'Flash ' + parsed.transport + ' ' + parsed.target + ' (stock backup ' + backup.id + ')',
      wait,
      transportId,
    },
    run,
  );
}

export async function runBenchRestore(
  sessionDir,
  { backupId, allowUbootA = false, confirm = false, wait = 0, transportId },
  run = runTool,
) {
  if (!confirm) fail('Restoring writes the verified backup back to storage. Pass --confirm to proceed.');
  const session = await readSessionFile(sessionDir);
  const backup = session.backups.find((b) => b.id === backupId && b.readTwice);
  if (!backup) fail('Unknown verified backup ID. Run bench status to list backups.');
  const parsed = parseBenchTarget(backup.transport, backup.target);
  if (parsed.transport === 'adb' && /^\/dev(?:\/|$)/.test(parsed.target)) {
    fail('Refusing ADB restore to /dev/*: use RockUSB or Kiln for block device restores.');
  }
  checkProtectedRockusbRange(parsed, allowUbootA);
  const backupPath = await verifyBackupOnDisk(sessionDir, backup, parsed);
  const originLabel = (backup.origin ?? 'stock') === 'stock' ? 'stock' : 'post-write (NOT stock)';
  return writeAndVerify(
    sessionDir,
    session,
    {
      parsed,
      backup,
      backupPath,
      imagePath: backupPath,
      kind: 'restore',
      title: 'Restore ' + originLabel + ' backup ' + backup.id + ' (' + parsed.transport + ' ' + parsed.target + ')',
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
  const { steps: results, undoCommands } = await installApk({ apk, deviceOwner, setHome, disablePkgs }, { wait, transportId }, run);
  const extraPaths = [apk, sessionDir, process.cwd()];
  const formatted = results.map((r) => ({ command: r.command, ok: r.ok, output: redactLines(r.output, extraPaths) }));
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
    ...(undoCommands.length ? { undoCommands } : {}),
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
            '  ' +
            b.id +
            ' [' +
            (b.origin ?? 'stock') +
            '] · ' +
            b.transport +
            ' ' +
            b.target +
            ' · ' +
            b.size +
            ' bytes · sha256:' +
            b.sha256.slice(0, 12) +
            ' · read-twice verified',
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
