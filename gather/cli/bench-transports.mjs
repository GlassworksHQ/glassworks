import { execFile } from 'node:child_process';
import { setTimeout as delay } from 'node:timers/promises';
import { adbPath, readSpec } from '../../tools/remote-bench/device-policy.mjs';

export class BenchError extends Error {
  safe = true;
}
export function fail(message) {
  throw new BenchError(message);
}

export const ROCKUSB_READ_WALL_LBA = 65536;
export const ROCKUSB_READ_WALL_SECTORS = 16;
export const ROCKUSB_READ_WALL_FILL = 0xcc;

const lines = (text) => text.split(/\r?\n/).filter((s) => s.trim());
const activeChildren = new Set();

export function trackChild(child) {
  activeChildren.add(child);
  return () => activeChildren.delete(child);
}

export function killActiveTools(signal = 'SIGTERM') {
  for (const child of activeChildren) {
    try {
      child.kill(signal);
    } catch {
      // Ignore already-exited child processes.
    }
  }
}

// Fixed native bench binaries only; no shell invocation, no arbitrary executables.
export function runTool(bin, args, { timeout = 15000, binary = false, maxBuffer = 16 * 1024 * 1024 } = {}) {
  return new Promise((resolve, reject) => {
    // eslint-disable-next-line security/detect-child-process -- fixed native device tools only, shell disabled
    const child = execFile(
      bin,
      args,
      {
        shell: false,
        windowsHide: true,
        timeout,
        maxBuffer,
        encoding: binary ? 'buffer' : 'utf8',
        killSignal: 'SIGKILL',
      },
      (err, stdout, stderr) => {
        activeChildren.delete(child);
        const stderrText = Buffer.isBuffer(stderr) ? stderr.toString('utf8') : stderr;
        if (err && err.code === 'ENOENT') {
          return reject(new BenchError('Required tool "' + bin + '" was not found in PATH.'));
        }
        if (err && (err.killed || typeof err.code !== 'number')) {
          return reject(new BenchError('Tool "' + bin + '" timed out or was interrupted.'));
        }
        resolve({ ok: !err, stdout, stderr: stderrText });
      },
    );
    activeChildren.add(child);
  });
}

export async function pinAdb(run, { wait = 0, transportId, pinnedAdbId } = {}) {
  if (pinnedAdbId) return pinnedAdbId;
  if (transportId !== undefined && !/^\d{1,10}$/.test(String(transportId))) {
    fail('Use a numeric --transport-id from adb devices -l.');
  }
  const end = Date.now() + wait * 1000;
  do {
    const devices = await run('adb', ['devices', '-l'], { timeout: 5000 });
    if (devices.ok) {
      const list = lines(String(devices.stdout)).filter((s) => /^\S+\s+device\s+/.test(s));
      if (transportId !== undefined) {
        const expected = String(transportId);
        const match = list.find((s) => /\stransport_id:(\d{1,10})\b/.exec(s)?.[1] === expected);
        if (match) return expected;
      } else {
        // Count ALL authorized devices (USB + TCP) so a USB phone is never silently chosen when a TCP panel is attached.
        if (list.length === 1) {
          const id = /\stransport_id:(\d{1,10})\b/.exec(list[0])?.[1];
          if (id) return id;
        }
        if (list.length > 1) {
          fail('Multiple ADB devices connected (USB/TCP). Disconnect extras or pass --transport-id.');
        }
      }
    }
    if (Date.now() >= end) break;
    await delay(Math.min(250, end - Date.now()));
  } while (Date.now() < end);
  fail('No single authorized ADB device available.');
}

export async function requireFastboot(run) {
  const list = await run('fastboot', ['devices', '-l'], { timeout: 5000 });
  const rows = lines(String(list.stdout));
  if (!list.ok || rows.length !== 1 || !/\sfastboot\s+usb:\S+/.test(rows[0])) {
    fail('Expected exactly one USB device in Fastboot mode.');
  }
}

export async function requireRockusb(run, mode = 'loader') {
  const list = await run('rkdeveloptool', ['ld'], { timeout: 5000 });
  const devices = lines(String(list.stdout)).filter((s) => s.includes('DevNo='));
  if (!list.ok || devices.length !== 1) {
    fail('Expected exactly one RockUSB device.');
  }
  const isMaskrom = /\bmaskrom\b/i.test(devices[0]);
  const isLoader = /\bloader\b/i.test(devices[0]) && !isMaskrom;
  if (mode === 'loader' && !isLoader) fail('Expected a single RockUSB device in Loader mode.');
  if (mode === 'maskrom' && !isMaskrom) fail('Expected a single RockUSB device in MaskROM mode.');
}

export async function requireFel(run) {
  const list = await run('sunxi-fel', ['-l'], { timeout: 5000 });
  const rows = lines(String(list.stdout));
  if (!list.ok || rows.length !== 1 || !/^USB device\b.*\bAllwinner\b/i.test(rows[0])) {
    fail('Expected exactly one device in Allwinner FEL mode.');
  }
}

export function parseFelRange(target) {
  const parts = String(target ?? '').trim().split(/\s+/);
  if (parts.length !== 2) return;
  const [addrRaw, lenRaw] = parts;
  if (!/^(?:0x)?[0-9a-f]+$/i.test(addrRaw) || !/^(?:0x[0-9a-f]+|\d+)$/i.test(lenRaw)) return;
  const addr = parseInt(addrRaw, 16);
  const length = Number(lenRaw);
  if (!Number.isSafeInteger(addr) || addr < 0 || !Number.isSafeInteger(length) || length <= 0 || length > 64 * 1024 * 1024) {
    return;
  }
  return { addr: '0x' + addr.toString(16), length, target: '0x' + addr.toString(16) + ' ' + length };
}

export function parseBenchTarget(transport, target) {
  const text = String(target ?? '').trim();
  if (transport === 'rockusb') {
    const spec = readSpec('rockusb', 'read-blob ' + text);
    if (!spec || spec.size > 1024 * 1024 * 1024) fail('Use RockUSB target "startLba sectors" (up to 1 GiB).');
    const [rawStart, rawSectors] = spec.target.split(' ');
    const startLba = Number(rawStart);
    const start = '0x' + startLba.toString(16);
    const sectors = Number(rawSectors);
    return { transport, target: start + ' ' + sectors, start, startLba, sectors, size: spec.size };
  }
  if (transport === 'adb') {
    if (!adbPath(text)) fail('Use an absolute ADB path without traversal or /proc|/sys.');
    return { transport, target: text };
  }
  if (transport === 'fel') {
    const range = parseFelRange(text);
    if (!range) fail('Use FEL target "hexAddr byteLength".');
    return { transport, target: range.target, addr: range.addr, size: range.length };
  }
  if (transport === 'fastboot') {
    const spec = readSpec('fastboot', 'read-blob ' + text);
    if (!spec) fail('Use a plain Fastboot partition name (letters, digits, underscore).');
    return { transport, target: spec.target };
  }
  fail('Unsupported transport for target.');
}

// Parse `rkdeveloptool ppt` lines (e.g. "01  00004000  uboot" or "04 boot 0000c800 00000002").
// Fail closed on any numbered partition row that does not parse so an adjacent partition is never silently absorbed.
export function parseRockusbGpt(text) {
  const entries = [];
  const hexLba = /^[0-9a-fA-F]{4,8}$/;
  const optHex = /^(?:0x)?[0-9a-fA-F]+$/;
  const partName = /^[A-Za-z0-9_.-]+$/;
  for (const line of lines(String(text ?? ''))) {
    const trimmed = line.trim();
    if (/^(?:\*+|-{3,}|NO\b|Partition\b)/i.test(trimmed)) continue;
    const cols = trimmed.split(/\s+/);
    if (!/^\d+$/.test(cols[0] ?? '')) continue;
    if (cols.length === 3 && hexLba.test(cols[1]) && partName.test(cols[2])) {
      entries.push({ startLba: parseInt(cols[1], 16), name: cols[2].toLowerCase() });
      continue;
    }
    if ((cols.length === 3 || cols.length === 4) && partName.test(cols[1]) && optHex.test(cols[2]) && (!cols[3] || optHex.test(cols[3]))) {
      const startLba = parseInt(cols[2].replace(/^0x/i, ''), 16);
      const sectors = cols[3] ? parseInt(cols[3].replace(/^0x/i, ''), 16) : undefined;
      entries.push({ startLba, ...(sectors ? { sectors } : {}), name: cols[1].toLowerCase() });
      continue;
    }
    fail('Could not parse a numbered row in rkdeveloptool ppt; refusing fail-open storage write.');
  }
  entries.sort((a, b) => a.startLba - b.startLba);
  for (let i = 0; i < entries.length; i += 1) {
    if (entries[i].sectors === undefined && entries[i + 1]) {
      entries[i].sectors = entries[i + 1].startLba - entries[i].startLba;
    }
  }
  return entries;
}

export async function readRockusbGpt(run = runTool) {
  await requireRockusb(run, 'loader');
  const ppt = await run('rkdeveloptool', ['ppt'], { timeout: 10000 });
  if (!ppt.ok) fail('Could not read RockUSB partition table (rkdeveloptool ppt).');
  return parseRockusbGpt(ppt.stdout);
}

async function execAdbCommand(run, id, command) {
  if (command === 'screencap-blob') {
    const res = await run('adb', ['-t', id, 'exec-out', 'screencap', '-p'], { timeout: 15000, binary: true });
    const buf = Buffer.isBuffer(res.stdout) ? res.stdout : Buffer.from(String(res.stdout), 'binary');
    const pngMagic = buf.length >= 8 && buf.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]));
    if (!res.ok || !pngMagic) return { ok: false, command, output: 'Screencap did not return a valid PNG.' };
    return { ok: true, command, output: 'Captured PNG (' + buf.length + ' bytes)', png: buf };
  }
  if (/^reboot(?::(?:bootloader|loader|recovery))?$/.test(command)) {
    const mode = command.includes(':') ? [command.split(':')[1]] : [];
    const res = await run('adb', ['-t', id, 'reboot', ...mode], { timeout: 10000 });
    return { ok: res.ok, command, output: res.ok ? 'Reboot requested (' + command + ')' : 'Reboot command failed.' };
  }
  const slow = /^(?:dumpsys|logcat)\b/.test(command);
  const res = await run('adb', ['-t', id, 'shell', command], { timeout: slow ? 20000 : 8000 });
  const disconnected = !res.ok && /(?:error:|offline|unauthorized|closed|disconnect)/i.test(res.stderr);
  return {
    ok: res.ok,
    disconnected,
    command,
    output: res.ok ? String(res.stdout).trim() : (res.stderr || 'Command returned non-zero status.').trim(),
  };
}

async function execFastbootCommand(run, command) {
  if (command === 'reboot') {
    const res = await run('fastboot', ['reboot'], { timeout: 10000 });
    return { ok: res.ok, command, output: res.ok ? 'Fastboot reboot requested.' : 'Fastboot reboot failed.' };
  }
  const getvar = /^getvar ([a-zA-Z0-9_:.-]+)$/.exec(command);
  if (!getvar) fail('Unsupported Fastboot step command.');
  const res = await run('fastboot', ['getvar', getvar[1]], { timeout: 8000 });
  const combined = (String(res.stdout) + '\n' + String(res.stderr)).trim();
  return { ok: res.ok, command, output: combined };
}

async function execRockusbCommand(run, command) {
  if (command === 'info') {
    const rci = await run('rkdeveloptool', ['rci'], { timeout: 8000 });
    const rfi = await run('rkdeveloptool', ['rfi'], { timeout: 8000 });
    return {
      ok: rci.ok && rfi.ok,
      command,
      output: [String(rci.stdout).trim(), String(rfi.stdout).trim()].filter(Boolean).join('\n'),
    };
  }
  if (command === 'gpt') {
    const ppt = await run('rkdeveloptool', ['ppt'], { timeout: 10000 });
    return { ok: ppt.ok, command, output: String(ppt.stdout).trim() };
  }
  if (command === 'reset') {
    const rd = await run('rkdeveloptool', ['rd'], { timeout: 10000 });
    return { ok: rd.ok, command, output: rd.ok ? 'RockUSB reset requested.' : 'RockUSB reset failed.' };
  }
  fail('Unsupported RockUSB step command.');
}

async function execFelCommand(run, command) {
  if (command === 'version') {
    const ver = await run('sunxi-fel', ['ver'], { timeout: 8000 });
    return { ok: ver.ok, command, output: String(ver.stdout).trim() };
  }
  fail('Unsupported FEL step command.');
}

export async function execStep(transport, commands, opts = {}, run = runTool) {
  let adbId;
  if (transport === 'adb') adbId = await pinAdb(run, opts);
  else if (transport === 'fastboot') await requireFastboot(run);
  else if (transport === 'rockusb') await requireRockusb(run, 'loader');
  else if (transport === 'fel') await requireFel(run);
  else fail('CLI bench steps support adb, fastboot, rockusb and fel.');

  const results = [];
  for (const command of commands) {
    let entry;
    try {
      if (transport === 'adb') entry = await execAdbCommand(run, adbId, command);
      else if (transport === 'fastboot') entry = await execFastbootCommand(run, command);
      else if (transport === 'rockusb') entry = await execRockusbCommand(run, command);
      else entry = await execFelCommand(run, command);
    } catch (err) {
      if (err instanceof BenchError && /Unsupported .* step command/.test(err.message)) throw err;
      // Preserve earlier completed steps instead of losing the whole batch on timeout/disconnect.
      results.push({ ok: false, disconnected: true, command, output: 'Command timed out or lost connection.' });
      break;
    }
    results.push(entry);
    if (entry.disconnected) break;
  }
  return results;
}

export async function probeRockusbReadWall(probeFile, run = runTool) {
  await requireRockusb(run, 'loader');
  const res = await run(
    'rkdeveloptool',
    ['rl', '0x' + ROCKUSB_READ_WALL_LBA.toString(16), String(ROCKUSB_READ_WALL_SECTORS), probeFile],
    { timeout: 15000 },
  );
  if (!res.ok) fail('RockUSB read-wall probe at LBA 65536 failed.');
}

function parseModeBits(lsLine) {
  const m = /^([-dlbcps])([r-])([w-])([xSs-])([r-])([w-])([xSs-])([r-])([w-])([xTt-])/.exec(lsLine);
  if (!m) return;
  const type = m[1];
  const exec = /[xXsStT]/.test(m[4] + m[7] + m[10]);
  const u = (m[2] === 'r' ? 4 : 0) + (m[3] === 'w' ? 2 : 0) + (/[xs]/.test(m[4]) ? 1 : 0);
  const g = (m[5] === 'r' ? 4 : 0) + (m[6] === 'w' ? 2 : 0) + (/[xs]/.test(m[7]) ? 1 : 0);
  const o = (m[8] === 'r' ? 4 : 0) + (m[9] === 'w' ? 2 : 0) + (/[xt]/.test(m[10]) ? 1 : 0);
  return { type, exec, octal: '0' + u + g + o };
}

// Fail closed: require ls -ld to succeed and prove a regular file (non-executable unless allowExecutable on restore).
export async function inspectAdbRegularFile(target, { allowMissing = false, allowExecutable = false, ...opts } = {}, run = runTool) {
  const id = await pinAdb(run, opts);
  const res = await run('adb', ['-t', id, 'shell', 'ls -ld ' + target], { timeout: 8000 });
  const text = (String(res.stdout ?? '') + '\n' + String(res.stderr ?? '')).trim();
  if (!res.ok || /Permission denied|Operation not permitted/i.test(text)) {
    if (allowMissing && /No such file/i.test(text)) return { missing: true };
    fail('Could not verify ADB target file type (refusing fail-open write).');
  }
  if (/No such file/i.test(text)) {
    if (allowMissing) return { missing: true };
    fail('ADB target file does not exist.');
  }
  const firstLine = lines(text)[0] ?? '';
  const mode = parseModeBits(firstLine);
  if (!mode) fail('Could not parse ADB target file type from ls -ld.');
  if (mode.type === 'l') fail('Refusing ADB write to a symlink target (adb push unlinks symlinks instead of writing the target).');
  if (mode.type !== '-') fail('Refusing ADB write to a non-regular file target.');
  if (mode.exec && !allowExecutable) {
    fail('Refusing ADB backup/write on an executable target (adb push does not preserve execute/ownership metadata safely).');
  }
  return { missing: false, mode: mode.octal };
}

export async function readTarget(parsed, destFile, opts = {}, run = runTool) {
  const timeout = Math.max(120000, Math.ceil((opts.expectedSize ?? parsed.size ?? 0) / (256 * 1024)) * 1000);
  if (parsed.transport === 'rockusb') {
    await requireRockusb(run, 'loader');
    const res = await run('rkdeveloptool', ['rl', parsed.start, String(parsed.sectors), destFile], { timeout });
    if (!res.ok) fail('RockUSB read failed.');
    return;
  }
  if (parsed.transport === 'adb') {
    const id = await pinAdb(run, opts);
    const res = await run('adb', ['-t', id, 'pull', parsed.target, destFile], { timeout });
    if (!res.ok) fail('ADB pull failed.');
    return;
  }
  if (parsed.transport === 'fel') {
    await requireFel(run);
    const res = await run('sunxi-fel', ['read', parsed.addr, String(parsed.size), destFile], { timeout });
    if (!res.ok) fail('FEL read failed.');
    return;
  }
  fail('Native read-back is not supported for ' + parsed.transport + '.');
}

export async function writeTarget(parsed, imageFile, opts = {}, run = runTool) {
  const timeout = Math.max(120000, Math.ceil((opts.expectedSize ?? parsed.size ?? 0) / (128 * 1024)) * 1000);
  if (parsed.transport === 'rockusb') {
    await requireRockusb(run, 'loader');
    const res = await run('rkdeveloptool', ['wl', parsed.start, imageFile], { timeout });
    if (!res.ok) fail('RockUSB write failed.');
    return;
  }
  if (parsed.transport === 'adb') {
    const id = await pinAdb(run, opts);
    await inspectAdbRegularFile(
      parsed.target,
      { ...opts, pinnedAdbId: id, allowMissing: Boolean(opts.allowMissing), allowExecutable: Boolean(opts.allowExecutable) },
      run,
    );
    const res = await run('adb', ['-t', id, 'push', imageFile, parsed.target], { timeout });
    if (!res.ok) fail('ADB push failed.');
    if (opts.restoreMode && /^0[0-7]{3}$/.test(opts.restoreMode)) {
      const ch = await run('adb', ['-t', id, 'shell', 'chmod ' + opts.restoreMode + ' ' + parsed.target], { timeout: 8000 });
      const chOut = (String(ch.stdout ?? '') + '\n' + String(ch.stderr ?? '')).trim();
      if (!ch.ok || /Error|Operation not permitted|Permission denied|No such file/i.test(chOut)) {
        fail('ADB chmod failed while applying target permissions.');
      }
    }
    return;
  }
  fail('Persistent write with read-back verification is supported on rockusb and adb.');
}

export async function ramBoot(transport, { image, spl = false }, _opts = {}, run = runTool) {
  if (transport === 'fastboot') {
    await requireFastboot(run);
    const res = await run('fastboot', ['boot', image], { timeout: 60000 });
    if (!res.ok) fail('Fastboot RAM boot failed.');
    return (String(res.stdout) + '\n' + String(res.stderr)).trim() || 'Fastboot RAM boot started.';
  }
  if (transport === 'rockusb') {
    await requireRockusb(run, 'maskrom');
    const res = await run('rkdeveloptool', ['db', image], { timeout: 60000 });
    if (!res.ok) fail('RockUSB MaskROM loader download failed.');
    return String(res.stdout).trim() || 'RockUSB MaskROM RAM loader downloaded.';
  }
  if (transport === 'fel') {
    await requireFel(run);
    const res = await run('sunxi-fel', [spl ? 'spl' : 'uboot', image], { timeout: 60000 });
    if (!res.ok) fail('FEL RAM boot failed.');
    return String(res.stdout).trim() || 'FEL RAM boot started.';
  }
  fail('RAM boot supports fastboot, rockusb (MaskROM), and fel.');
}

const shellFailure = /\b(?:Error|Exception|Failure|Unknown|SecurityException|Not allowed|not found|already)\b/i;

async function safeShell(run, id, command, timeout = 10000) {
  try {
    return await run('adb', ['-t', id, 'shell', command], { timeout });
  } catch (err) {
    return { ok: false, stdout: '', stderr: err?.message || 'Command timed out.' };
  }
}

export async function installApk({ apk, deviceOwner, setHome, disablePkgs = [] }, opts = {}, run = runTool) {
  const id = await pinAdb(run, opts);
  const onProgress = opts.onProgress;
  const steps = [];
  const undoEnable = [];
  const undoTail = [];
  const currentUndo = () => [...undoEnable, ...undoTail];
  const emit = async () => {
    if (onProgress) await onProgress(steps, currentUndo());
  };
  const addUndo = async (cmd, front = false) => {
    const target = front ? undoEnable : undoTail;
    if (!target.includes(cmd)) target.push(cmd);
    await emit();
  };

  let previousHome;
  if (setHome) {
    const prev = await safeShell(
      run,
      id,
      'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME',
    );
    const prevLine = lines(String(prev.stdout ?? '')).at(-1);
    if (prev.ok && /^[A-Za-z0-9._]+\/[A-Za-z0-9._$]+$/.test(prevLine ?? '') && !prevLine.startsWith('android/')) {
      previousHome = prevLine;
    }
  }

  let inst;
  try {
    inst = await run('adb', ['-t', id, 'install', '-r', apk], { timeout: 120000 });
  } catch (err) {
    inst = { ok: false, stdout: '', stderr: err?.message || 'Install timed out.' };
  }
  const instOut = (String(inst.stdout) + '\n' + String(inst.stderr)).trim();
  const instOk = inst.ok && /\bSuccess\b/.test(instOut) && !/\bFailure\b/i.test(instOut);
  steps.push({ command: 'adb install -r [apk]', ok: instOk, output: instOut });
  await emit();
  if (!instOk) return { steps, undoCommands: currentUndo() };

  if (deviceOwner) {
    // Record undo BEFORE running the mutating step so timeouts or Ctrl+C never lose recovery commands.
    await addUndo('adb shell dpm remove-active-admin ' + deviceOwner);
    const res = await safeShell(run, id, 'dpm set-device-owner ' + deviceOwner);
    const out = (String(res.stdout) + '\n' + String(res.stderr)).trim();
    const ok = res.ok && /\bSuccess\b/i.test(out) && !shellFailure.test(out);
    steps.push({ command: 'dpm set-device-owner ' + deviceOwner, ok, output: out });
    await emit();
    if (!ok) return { steps, undoCommands: currentUndo() };
  }

  // Set and confirm HOME BEFORE disabling any stock launcher so the panel is never left without a launcher.
  if (setHome) {
    if (previousHome && previousHome !== setHome) {
      // Put HOME restoration ahead of dpm removal (and after pm enable, which lives in undoEnable).
      undoTail.unshift('adb shell cmd package set-home-activity ' + previousHome);
      await emit();
    }
    const res = await safeShell(run, id, 'cmd package set-home-activity ' + setHome);
    const out = (String(res.stdout) + '\n' + String(res.stderr)).trim();
    const setOk = res.ok && !shellFailure.test(out);
    steps.push({ command: 'cmd package set-home-activity ' + setHome, ok: setOk, output: out });
    await emit();
    if (!setOk) return { steps, undoCommands: currentUndo() };

    const check = await safeShell(
      run,
      id,
      'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME',
    );
    const resolved = String(check.stdout ?? '').trim();
    const pkgPrefix = setHome.split('/')[0] + '/';
    const homeConfirmed = check.ok && (resolved.includes(setHome) || resolved.includes(pkgPrefix));
    steps.push({ command: 'verify HOME activity', ok: homeConfirmed, output: resolved || 'HOME not resolved' });
    await emit();
    if (!homeConfirmed) return { steps, undoCommands: currentUndo() };
  }

  for (const pkg of disablePkgs) {
    // Package-enable MUST precede set-home-activity in Undo so Android accepts re-selecting the launcher.
    await addUndo('adb shell pm enable ' + pkg, true);
    const res = await safeShell(run, id, 'pm disable-user --user 0 ' + pkg);
    const out = (String(res.stdout) + '\n' + String(res.stderr)).trim();
    const ok = res.ok && /new state:\s*disabled/i.test(out) && !shellFailure.test(out);
    steps.push({ command: 'pm disable-user --user 0 ' + pkg, ok, output: out });
    await emit();
    if (!ok) return { steps, undoCommands: currentUndo() };
  }
  return { steps, undoCommands: currentUndo() };
}
