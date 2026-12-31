import { createHash, randomBytes } from 'node:crypto';
import { constants, rmSync } from 'node:fs';
import { chmod, lstat, mkdir, open, rename, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { prohibited, readsOnly } from '../../tools/remote-bench/device-policy.mjs';
import { label } from '../checks/new-device.mjs';
import { confidence as rowConfidence } from '../checks/evidence.mjs';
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
  inspectAdbRegularFile,
  installApk,
  killActiveTools,
  parseBenchTarget,
  pinAdb,
  probeRockusbReadWall,
  ramBoot,
  readRockusbGpt,
  readTarget,
  runTool,
  writeTarget,
} from './bench-transports.mjs';

export { BenchError, killActiveTools };
export const benchVersion = 'gather-bench-v1';

const activeTempFiles = new Set();
export function cleanupTempFiles() {
  for (const file of activeTempFiles) {
    try {
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- tracked temporary file created by this process
      rmSync(file, { force: true });
    } catch {
      // Ignore cleanup failures during signal exit.
    }
  }
  activeTempFiles.clear();
}

const safeId = /^[a-z0-9][a-z0-9._-]{0,63}$/;
const componentPattern = /^[A-Za-z0-9._]+\/[A-Za-z0-9._]+$/;
const packagePattern = /^[A-Za-z0-9._]+$/;

// Protected RockUSB eMMC regions (see docs/restore-rockusb.md).
const UBOOT_A_START = 0x4000;
const UBOOT_B_START = 0x5000;
const UBOOT_B_END = 0x6000;

const FORBIDDEN_GPT_PARTITIONS = new Set([
  'gpt',
  'parameter',
  'idbloader',
  'trust',
  'vbmeta',
  'vbmeta_a',
  'vbmeta_b',
  'misc',
  'recovery',
  'resource',
  'kernel',
  'dtbo',
  'super',
  'userdata',
  'security',
  'frp',
  'keypart',
  'stsn',
  'stback',
  'smatek',
  'dhstorage',
  'baseparameter',
  'backup',
  'cache',
  'metadata',
  'oem',
]);
const ALLOWED_GPT_PARTITIONS = new Set(['boot', 'boot_a', 'boot_b', 'bootlogo', 'uboot', 'uboot_a']);

// Pattern-based identifier guard: blocks bare getprop and properties/settings/dumpsys that return serials, MACs, IDs or secrets.
const sensitivePropPattern =
  /(?:serial|macaddr|mac_address|btmac|wifimac|btaddr|bdaddr|ethaddr|bluetooth_address|wifi_mac|mac$|cpuid|imei|meid|imsi|iccid|hostname|android_id|uuid|udid|dsn|bssid|ssid|token|secret|password|(?:^|[._])sn(?:$|[._]))/i;
const sensitiveDumpsys = /^dumpsys\s+(?:iphonesubinfo|telecom|wifi|bluetooth_manager|account|user|clipboard)\b/i;

function isSensitiveCommand(command) {
  const c = command.trim();
  if (c === 'getprop') return true;
  const prop = /^getprop\s+([A-Za-z0-9_.-]+)$/.exec(c);
  if (prop && sensitivePropPattern.test(prop[1])) return true;
  const setting = /^settings get (?:system|secure|global)\s+([A-Za-z0-9_.-]+)$/.exec(c);
  if (setting && sensitivePropPattern.test(setting[1])) return true;
  if (sensitiveDumpsys.test(c)) return true;
  return false;
}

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

function redactLines(text, extraPaths = [], maxChars = 4096) {
  const safe = redactPaths(text, extraPaths).trim();
  return safe.length > maxChars ? safe.slice(0, maxChars) + '\n[truncated]' : safe;
}

function boundTitle(text, max = 160) {
  const s = String(text ?? '').replace(/[\r\n\t]+/g, ' ').trim();
  return s.length > max ? s.slice(0, max - 3) + '...' : s;
}

function targetsOverlap(transport, targetA, targetB) {
  if (targetA === targetB) return true;
  if (transport !== 'rockusb') return false;
  try {
    const a = parseBenchTarget('rockusb', targetA);
    const b = parseBenchTarget('rockusb', targetB);
    return a.startLba < b.startLba + b.sectors && b.startLba < a.startLba + a.sectors;
  } catch {
    return false;
  }
}

function targetCovers(transport, coveringTarget, coveredTarget) {
  if (coveringTarget === coveredTarget) return true;
  if (transport !== 'rockusb') return false;
  try {
    const c = parseBenchTarget('rockusb', coveringTarget);
    const t = parseBenchTarget('rockusb', coveredTarget);
    return c.startLba <= t.startLba && c.startLba + c.sectors >= t.startLba + t.sectors;
  } catch {
    return false;
  }
}

function processAlive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (err) {
    return err?.code === 'EPERM';
  }
}

// Cross-process lock spanning a complete bench read-modify-write operation so concurrent CLI runs never clobber `started` entries.
async function withSessionLock(sessionDir, fn) {
  const lockPath = join(sessionDir, '.session.lock');
  for (let attempt = 0; attempt < 2; attempt += 1) {
    try {
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- fixed lock filename inside operator session dir
      const fh = await open(lockPath, constants.O_CREAT | constants.O_EXCL | constants.O_WRONLY, 0o600);
      try {
        await fh.writeFile(JSON.stringify({ pid: process.pid, at: new Date().toISOString() }) + '\n', 'utf8');
      } finally {
        await fh.close();
      }
      activeTempFiles.add(lockPath);
      try {
        return await fn();
      } finally {
        activeTempFiles.delete(lockPath);
        await rm(lockPath, { force: true }).catch(() => {});
      }
    } catch (err) {
      if (err?.code !== 'EEXIST') throw err;
      // Check if an existing lock belongs to a dead process (stale lock).
      let stale = false;
      try {
        // eslint-disable-next-line security/detect-non-literal-fs-filename -- fixed lock filename inside operator session dir
        const existingFh = await open(lockPath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
        try {
          const info = JSON.parse(await existingFh.readFile('utf8'));
          if (!processAlive(info.pid)) stale = true;
        } finally {
          await existingFh.close();
        }
      } catch {
        stale = false;
      }
      if (stale && attempt === 0) {
        await rm(lockPath, { force: true }).catch(() => {});
        continue;
      }
      fail('Another Gather bench command is currently using this session directory. Wait for it to finish before retrying.');
    }
  }
}

// Stage a private immutable copy of an operator-selected image before validation so concurrent edits cannot cause TOCTOU writes.
async function stageImageCopy(sessionDir, sourcePath) {
  const stagePath = join(sessionDir, 'backups', '.stage-' + randomBytes(6).toString('hex') + '.tmp');
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- operator-selected source file, no symlinks
  const srcFh = await open(sourcePath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = await srcFh.stat();
    if (!st.isFile() || st.size === 0) fail('Expected a non-empty regular file.');
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- private temporary copy inside session backups dir
    const dstFh = await open(stagePath, constants.O_CREAT | constants.O_EXCL | constants.O_WRONLY, 0o600);
    activeTempFiles.add(stagePath);
    try {
      for await (const chunk of srcFh.createReadStream({ autoClose: false })) {
        await dstFh.write(chunk);
      }
    } finally {
      await dstFh.close();
    }
  } catch (err) {
    activeTempFiles.delete(stagePath);
    await rm(stagePath, { force: true }).catch(() => {});
    throw err;
  } finally {
    await srcFh.close();
  }
  return stagePath;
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

async function computeCombinedSha256(imagePath, basePath, imageSize) {
  const hash = createHash('sha256');
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- verified image file
  const imgFh = await open(imagePath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    for await (const chunk of imgFh.createReadStream({ autoClose: false })) hash.update(chunk);
  } finally {
    await imgFh.close();
  }
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- verified pre-write read file
  const baseFh = await open(basePath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = await baseFh.stat();
    if (imageSize < st.size) {
      for await (const chunk of baseFh.createReadStream({ start: imageSize, autoClose: false })) hash.update(chunk);
    }
  } finally {
    await baseFh.close();
  }
  return hash.digest('hex');
}

async function readSessionFile(sessionDir) {
  const path = join(sessionDir, 'session.json');
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- validated session directory
  const fh = await open(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const st = await fh.stat();
    if (!st.isFile() || st.size > 16 * 1024 * 1024) fail('Invalid bench session file.');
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
    // Only uniform 0xCC (the Rockchip stock loader read wall) triggers refusal; an all-zero sector past 32 MiB is not a 0xCC wall.
    if (probe.size !== ROCKUSB_READ_WALL_SECTORS * 512 || probe.allCC) {
      fail(
        'RockUSB 32 MiB read wall detected at LBA 65536 (0xCC filler). Stock U-Boot Loader cannot read past 32 MiB; refusing range crossing LBA 65536. Use Kiln or a read-wall-free loader.',
      );
    }
  } finally {
    await rm(probeTmp, { force: true }).catch(() => {});
  }
}

function overlapsUbootA(parsed) {
  return parsed.transport === 'rockusb' && parsed.startLba < UBOOT_B_START && parsed.startLba + parsed.sectors > UBOOT_A_START;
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
  if (overlapsUbootA(parsed)) {
    if (!allowUbootA || parsed.startLba !== UBOOT_A_START || parsed.sectors > 4096) {
      fail(
        'Refusing RockUSB write overlapping U-Boot Copy A (LBA 0x4000..0x4fff). Use BOOT_START BOOT_SECTORS from rockusb-gpt, or pass --allow-uboot-a for a <= 2 MiB Copy A write.',
      );
    }
  }
}

async function checkRockusbGptRange(parsed, allowUbootA, run) {
  if (parsed.transport !== 'rockusb') return;
  const gpt = await readRockusbGpt(run);
  if (!gpt.length) fail('RockUSB partition table returned no entries; refusing blind storage write.');
  const endLba = parsed.startLba + parsed.sectors;
  const overlapping = gpt.filter((p) => {
    const pEnd = p.sectors !== undefined ? p.startLba + p.sectors : Number.MAX_SAFE_INTEGER;
    return parsed.startLba < pEnd && endLba > p.startLba;
  });
  for (const part of overlapping) {
    if (FORBIDDEN_GPT_PARTITIONS.has(part.name)) {
      fail('Refusing RockUSB write overlapping protected partition "' + part.name + '".');
    }
  }
  if (overlapping.length !== 1) {
    fail('RockUSB write range must stay inside a single partition from rkdeveloptool ppt.');
  }
  const targetPart = overlapping[0];
  if (!ALLOWED_GPT_PARTITIONS.has(targetPart.name)) {
    fail('Refusing RockUSB write to partition "' + targetPart.name + '" (only boot/bootlogo or uboot Copy A with --allow-uboot-a are permitted).');
  }
  if (targetPart.name === 'uboot' || targetPart.name === 'uboot_a') {
    if (!allowUbootA) fail('Refusing RockUSB write to "' + targetPart.name + '" without --allow-uboot-a.');
    if (parsed.startLba !== targetPart.startLba || parsed.sectors > 4096) {
      fail('Refusing RockUSB write past U-Boot Copy A (first 2 MiB of uboot). Never overwrite Copy B.');
    }
  }
  if (targetPart.sectors !== undefined && endLba > targetPart.startLba + targetPart.sectors) {
    fail('RockUSB write range extends past the end of partition "' + targetPart.name + '".');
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

export async function recordCheckInSession(sessionDir, evidence, failed = false) {
  return withSessionLock(sessionDir, async () => {
    const session = await readSessionFile(sessionDir);
    const checkDevice = evidence.script?.device;
    if (checkDevice && checkDevice !== session.device) {
      fail('Check device name does not match this bench session’s device.');
    }
    const levels = (evidence.rows ?? [])
      .filter(([key]) => key !== 'Note')
      .map((row) => rowConfidence(evidence.source, row));
    const derivedConfidence = failed
      ? 'untested'
      : levels.includes('verified')
        ? 'verified'
        : levels.includes('read')
          ? 'read'
          : 'untested';
    session.entries.push({
      id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
      at: new Date().toISOString(),
      kind: 'check',
      impact: 'read-only',
      title: boundTitle(evidence.script?.version ?? 'gather-check'),
      status: failed ? 'failed' : 'ok',
      confidence: derivedConfidence,
      evidence,
    });
    await writeSessionFile(sessionDir, session);
    return session;
  });
}

function isAllowedBenchCommand(transport, command) {
  if ((transport === 'rockusb' || transport === 'fel') && /^read\b/.test(command)) return false;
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
  return withSessionLock(sessionDir, async () => {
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
    if (resolvedCommands.length > 64) {
      fail('A bench step may contain at most 64 commands (matching the research report limit).');
    }
    if (prohibited(resolvedTransport, resolvedCommands)) {
      fail('Refused by Gather device policy: prohibited command.');
    }
    if (resolvedCommands.some((c) => isSensitiveCommand(c))) {
      fail('Refused: reading device serial numbers, MACs, or hardware identifiers is blocked by Gather privacy rules.');
    }
    if (!stepId && resolvedCommands.some((c) => !isAllowedBenchCommand(resolvedTransport, c))) {
      fail(
        'Refused: bench step only runs catalog steps, supported read-only commands, screencap-blob, or explicit reboots. Use bench backup/flash/restore/install for binary reads, storage or app changes.',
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
      title: boundTitle(resolvedTitle ?? resolvedCommands.join('; ')),
      commands: resolvedCommands,
      status: ok ? 'ok' : partial ? 'partial' : 'failed',
      confidence: ok ? 'verified' : 'untested',
      results: formatted,
      ...(artifacts.length ? { artifacts } : {}),
    };
    session.entries.push(entry);
    await writeSessionFile(sessionDir, session);
    return { session, entry, ok };
  });
}

export async function runBenchPull(sessionDir, { path: remotePath, out, wait = 0, transportId }, run = runTool) {
  return withSessionLock(sessionDir, async () => {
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
      title: boundTitle('Pull ' + parsed.target),
      target: parsed.target,
      status: ok ? 'ok' : 'failed',
      confidence: ok ? 'verified' : 'untested',
      ...(meta ? { size: meta.size, sha256Prefix: meta.sha256.slice(0, 12) } : { error: note }),
    };
    session.entries.push(entry);
    await writeSessionFile(sessionDir, session);
    return { session, entry, ok };
  });
}

export async function runBenchBackup(
  sessionDir,
  { transport, target, name, wait = 0, transportId },
  run = runTool,
) {
  return withSessionLock(sessionDir, async () => {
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
      (e) =>
        (e.kind === 'write' || e.kind === 'restore') &&
        e.transport === parsed.transport &&
        targetsOverlap(parsed.transport, e.target, parsed.target),
    );
    const origin = hasPriorWrite ? 'post-write' : 'stock';

    const backupsDir = join(sessionDir, 'backups');
    const tmp1 = join(backupsDir, '.read1-' + randomBytes(6).toString('hex') + '.tmp');
    const tmp2 = join(backupsDir, '.read2-' + randomBytes(6).toString('hex') + '.tmp');
    activeTempFiles.add(tmp1);
    activeTempFiles.add(tmp2);
    let ok = false;
    let backup;
    let failureReason = '';

    try {
      await checkRockusbReadWall(sessionDir, parsed, run);
      const pinnedAdbId = parsed.transport === 'adb' ? await pinAdb(run, { wait, transportId }) : undefined;
      let remoteMode;
      if (parsed.transport === 'adb') {
        const info = await inspectAdbRegularFile(parsed.target, { pinnedAdbId }, run);
        remoteMode = info.mode;
      }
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
      activeTempFiles.delete(tmp1);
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
        ...(remoteMode ? { remoteMode } : {}),
        readTwice: true,
        verifiedAt: new Date().toISOString(),
      };
      session.backups.push(backup);
      ok = true;
    } catch (err) {
      failureReason = redactLines(err.message, [sessionDir, process.cwd()]);
    } finally {
      activeTempFiles.delete(tmp1);
      activeTempFiles.delete(tmp2);
      await rm(tmp1, { force: true }).catch(() => {});
      await rm(tmp2, { force: true }).catch(() => {});
    }

    const entry = {
      id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
      at: new Date().toISOString(),
      kind: 'backup',
      transport: parsed.transport,
      impact: 'read-only',
      title: boundTitle('Backup (' + origin + ') ' + parsed.transport + ' ' + parsed.target),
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
  });
}

export async function runBenchRamBoot(sessionDir, { transport, image, spl = false, confirm = false }, run = runTool) {
  if (!confirm) fail('RAM boot changes running memory on the panel. Pass --confirm to proceed.');
  if (!image) fail('Specify --image FILE for bench ram-boot.');
  return withSessionLock(sessionDir, async () => {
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
      title: boundTitle('RAM boot via ' + transport + (spl ? ' (SPL)' : '')),
      status: ok ? 'ok' : 'failed',
      confidence: ok ? 'verified' : 'untested',
      size: meta.size,
      sha256Prefix: meta.sha256.slice(0, 12),
      output,
    };
    session.entries.push(entry);
    await writeSessionFile(sessionDir, session);
    return { session, entry, ok };
  });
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

// Only clear a pending/failed write when a later verified write/restore fully covers the affected range.
function hasPendingOrFailedWrite(session, parsed) {
  const verifiedCovers = [];
  for (let i = session.entries.length - 1; i >= 0; i -= 1) {
    const e = session.entries[i];
    if ((e.kind !== 'write' && e.kind !== 'restore') || e.transport !== parsed.transport) continue;
    if (!targetsOverlap(parsed.transport, e.target, parsed.target)) continue;
    if (e.status === 'ok' && e.readBackMatched === true) {
      if (targetCovers(parsed.transport, e.target, parsed.target)) return false;
      verifiedCovers.push(e.target);
      continue;
    }
    const isUnresolved = e.status === 'started' || (e.status === 'failed' && e.storageState !== 'unchanged');
    if (isUnresolved && !verifiedCovers.some((cover) => targetCovers(parsed.transport, cover, e.target))) {
      return true;
    }
  }
  return false;
}

async function writeAndVerify(
  sessionDir,
  session,
  { parsed, backup, backupPath, imagePath, kind, title, allowUbootA = false, forceRestore = false, wait, transportId },
  run,
) {
  // Stage a private immutable copy of the image before validating so external changes cannot alter bytes mid-flight (TOCTOU).
  const stagedImage = await stageImageCopy(sessionDir, imagePath);
  const preTmp = join(sessionDir, 'backups', '.pre-' + randomBytes(6).toString('hex') + '.tmp');
  activeTempFiles.add(preTmp);
  try {
    const imageMeta = await inspectLocalFile(stagedImage);
    if (kind === 'write' && (imageMeta.filler || imageMeta.ccWallTail)) {
      fail('Refusing to flash a uniform filler or 0xCC-tailed image.');
    }
    if (imageMeta.size > backup.size) {
      fail('Image is larger than the verified backup (' + backup.size + ' bytes). Refusing write.');
    }
    if (parsed.transport === 'rockusb' && imageMeta.size % 512 !== 0) {
      fail('RockUSB write image size must be a multiple of 512 bytes.');
    }

    // Probe 32 MiB read wall and verify GPT partition boundaries BEFORE touching storage.
    await checkRockusbReadWall(sessionDir, parsed, run);
    await checkRockusbGptRange(parsed, allowUbootA, run);
    const pinnedAdbId = parsed.transport === 'adb' ? await pinAdb(run, { wait, transportId }) : undefined;

    // Pre-write read: tie flashes to the session's panel, and capture the live tail for partial-size writes.
    // For `restore`, NEVER strand the panel after a torn/mismatched/interrupted write or missing ADB file.
    let preHash;
    let preMeta;
    let preReadMissing = false;
    const recovering = kind === 'restore' && (forceRestore || hasPendingOrFailedWrite(session, parsed));
    try {
      await readTarget(parsed, preTmp, { pinnedAdbId, expectedSize: backup.size }, run);
      preMeta = await inspectLocalFile(preTmp, { prefixLength: imageMeta.size });
      preHash = preMeta.sha256;
    } catch (err) {
      if (kind === 'restore' && (forceRestore || (parsed.transport === 'adb' && recovering))) {
        preReadMissing = true;
      } else if (kind === 'restore') {
        fail('Pre-restore read failed. Pass --force-restore to overwrite the target anyway.');
      } else {
        throw err;
      }
    }

    const expected = expectedHashesForTarget(session, backup, parsed);
    if (!preReadMissing && !expected.has(preHash)) {
      if (kind === 'write') {
        fail(
          'Attached panel target contents do not match this session’s backup or last verified write. Confirm the same panel is connected before writing.',
        );
      }
      if (!recovering) {
        fail(
          'Attached panel target contents do not match this session’s backup or last verified write. If recovering from an unexpected state, pass --force-restore.',
        );
      }
    }

    const expectedFullSha256 =
      parsed.transport === 'rockusb' && imageMeta.size < backup.size && preMeta
        ? await computeCombinedSha256(stagedImage, preTmp, imageMeta.size)
        : imageMeta.sha256;
    const expectedTailSha256 = parsed.transport === 'rockusb' && imageMeta.size < backup.size ? preMeta?.tailSha256 : undefined;

    // Persist a `started` entry BEFORE writing so Ctrl+C or a crash never leaves an unrecorded mutation.
    const entry = {
      id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
      at: new Date().toISOString(),
      kind,
      transport: parsed.transport,
      impact: 'write',
      title: boundTitle(title),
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
    activeTempFiles.add(verifyTmp);
    const ubootFlag = allowUbootA || overlapsUbootA(parsed) ? ' --allow-uboot-a' : '';
    const restoreHint =
      'Do NOT reboot yet. Restore verified backup with: gather bench restore --session DIR --backup ' +
      backup.id +
      ubootFlag +
      ' --confirm';

    try {
      await writeTarget(
        parsed,
        stagedImage,
        {
          pinnedAdbId,
          expectedSize: imageMeta.size,
          allowMissing: kind === 'restore' && recovering,
          allowExecutable: kind === 'restore' && Boolean(backup.remoteMode),
          restoreMode: backup.remoteMode,
        },
        run,
      );
      writeOk = true;
      await checkRockusbReadWall(sessionDir, parsed, run);
      await readTarget(parsed, verifyTmp, { pinnedAdbId, expectedSize: backup.size }, run);
      if (parsed.transport === 'rockusb' && imageMeta.size < backup.size) {
        const readBack = await inspectLocalFile(verifyTmp, { prefixLength: imageMeta.size });
        const prefixOk = readBack.size === backup.size && readBack.prefixSha256 === imageMeta.sha256;
        const tailOk = expectedTailSha256 === undefined || readBack.tailSha256 === expectedTailSha256;
        if (!prefixOk || !tailOk) {
          failurePhase = 'verify';
          failureReason =
            (!prefixOk
              ? 'Read-back prefix SHA-256 did not match written image. '
              : 'Untouched tail after written image changed unexpectedly. ') + restoreHint;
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
      const cleanErr = redactLines(err.message, [imagePath, stagedImage, backupPath, sessionDir, process.cwd()]);
      if (!writeOk) {
        try {
          await readTarget(parsed, verifyTmp, { pinnedAdbId, expectedSize: backup.size }, run);
          const afterMeta = await inspectLocalFile(verifyTmp);
          storageState = preHash && afterMeta.sha256 === preHash ? 'unchanged' : 'changed';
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
      activeTempFiles.delete(verifyTmp);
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
  } finally {
    activeTempFiles.delete(preTmp);
    activeTempFiles.delete(stagedImage);
    await rm(preTmp, { force: true }).catch(() => {});
    await rm(stagedImage, { force: true }).catch(() => {});
  }
}

export async function runBenchFlash(
  sessionDir,
  { transport, target, image, backupId, allowUbootA = false, confirm = false, wait = 0, transportId },
  run = runTool,
) {
  if (!confirm) fail('Flashing writes to panel storage. Pass --confirm to proceed.');
  if (!image) fail('Specify --image FILE for bench flash.');
  return withSessionLock(sessionDir, async () => {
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
        allowUbootA,
        wait,
        transportId,
      },
      run,
    );
  });
}

export async function runBenchRestore(
  sessionDir,
  { backupId, allowUbootA = false, forceRestore = false, confirm = false, wait = 0, transportId },
  run = runTool,
) {
  if (!confirm) fail('Restoring writes the verified backup back to storage. Pass --confirm to proceed.');
  return withSessionLock(sessionDir, async () => {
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
        allowUbootA,
        forceRestore,
        wait,
        transportId,
      },
      run,
    );
  });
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
  if (disablePkgs.length > 0 && !setHome) {
    fail('Refusing --disable-pkg without --set-home: confirm a replacement HOME launcher before disabling packages.');
  }
  if (setHome && disablePkgs.includes(setHome.split('/')[0])) {
    fail('Refusing to disable the same package being set as HOME.');
  }

  return withSessionLock(sessionDir, async () => {
    const session = await readSessionFile(sessionDir);
    const meta = await inspectLocalFile(apk);
    // Pin ADB before recording `started` so a missing device never leaves a bogus started entry.
    const pinnedAdbId = await pinAdb(run, { wait, transportId });
    const extraPaths = [apk, sessionDir, process.cwd()];
    const entry = {
      id: 'entry-' + String(session.entries.length + 1).padStart(3, '0'),
      at: new Date().toISOString(),
      kind: 'install',
      transport: 'adb',
      impact: 'write',
      title: boundTitle('Install debug APK' + (deviceOwner ? ' + Device Owner' : '') + (setHome ? ' + HOME' : '')),
      size: meta.size,
      sha256Prefix: meta.sha256.slice(0, 12),
      status: 'started',
      confidence: 'untested',
      results: [],
    };
    session.entries.push(entry);
    await writeSessionFile(sessionDir, session);

    const onProgress = async (steps, undoCommands) => {
      entry.results = steps.map((r) => ({ command: r.command, ok: r.ok, output: redactLines(r.output, extraPaths) }));
      if (undoCommands.length) entry.undoCommands = [...undoCommands];
      await writeSessionFile(sessionDir, session);
    };
    const { steps: results, undoCommands } = await installApk(
      { apk, deviceOwner, setHome, disablePkgs },
      { pinnedAdbId, onProgress },
      run,
    );
    const formatted = results.map((r) => ({ command: r.command, ok: r.ok, output: redactLines(r.output, extraPaths) }));
    const ok = formatted.length > 0 && formatted.every((r) => r.ok);

    entry.status = ok ? 'ok' : formatted.some((r) => r.ok) ? 'partial' : 'failed';
    entry.confidence = ok ? 'verified' : 'untested';
    entry.results = formatted;
    if (undoCommands.length) entry.undoCommands = undoCommands;
    await writeSessionFile(sessionDir, session);
    return { session, entry, ok };
  });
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
