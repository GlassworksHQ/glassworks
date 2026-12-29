import { execFile } from 'node:child_process';
import { setTimeout as delay } from 'node:timers/promises';
import { adbPath, readSpec } from '../../tools/remote-bench/device-policy.mjs';

const lines = (text) => text.split(/\r?\n/).filter((s) => s.trim());

// Fixed native bench binaries only; no shell invocation, no arbitrary executables.
export function runTool(bin, args, { timeout = 15000, binary = false, maxBuffer = 16 * 1024 * 1024 } = {}) {
  return new Promise((resolve, reject) => {
    // eslint-disable-next-line security/detect-child-process -- fixed native device tools only, shell disabled
    execFile(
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
        const stderrText = Buffer.isBuffer(stderr) ? stderr.toString('utf8') : stderr;
        if (err && (err.killed || typeof err.code !== 'number')) return reject(Error('Tool failed or timed out.'));
        resolve({ ok: !err, stdout, stderr: stderrText });
      },
    );
  });
}

export async function pinAdb(run, { wait = 0, transportId } = {}) {
  if (transportId !== undefined && !/^\d{1,10}$/.test(String(transportId))) {
    throw Error('Use a numeric --transport-id from adb devices -l.');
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
        const usb = list.filter((s) => /\susb:\S+/.test(s));
        const targets = usb.length ? usb : list;
        if (targets.length === 1) {
          const id = /\stransport_id:(\d{1,10})\b/.exec(targets[0])?.[1];
          if (id) return id;
        }
        if (targets.length > 1) throw Error('Multiple ADB devices connected. Disconnect extras or pass --transport-id.');
      }
    }
    if (Date.now() >= end) break;
    await delay(Math.min(250, end - Date.now()));
  } while (Date.now() < end);
  throw Error('No single authorized ADB device available.');
}

export async function requireFastboot(run) {
  const list = await run('fastboot', ['devices', '-l'], { timeout: 5000 });
  const rows = lines(String(list.stdout));
  if (!list.ok || rows.length !== 1 || !/\sfastboot\s+usb:\S+/.test(rows[0])) {
    throw Error('Expected exactly one USB device in Fastboot mode.');
  }
}

export async function requireRockusb(run, mode = 'loader') {
  const list = await run('rkdeveloptool', ['ld'], { timeout: 5000 });
  const devices = lines(String(list.stdout)).filter((s) => s.includes('DevNo='));
  if (!list.ok || devices.length !== 1) {
    throw Error('Expected exactly one RockUSB device.');
  }
  const isMaskrom = /\bmaskrom\b/i.test(devices[0]);
  const isLoader = /\bloader\b/i.test(devices[0]) && !isMaskrom;
  if (mode === 'loader' && !isLoader) throw Error('Expected a single RockUSB device in Loader mode.');
  if (mode === 'maskrom' && !isMaskrom) throw Error('Expected a single RockUSB device in MaskROM mode.');
}

export async function requireFel(run) {
  const list = await run('sunxi-fel', ['-l'], { timeout: 5000 });
  if (!list.ok || lines(String(list.stdout)).length !== 1 || !/\bAWUSBFEX\b/.test(String(list.stdout))) {
    throw Error('Expected exactly one device in Allwinner FEL mode.');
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
    if (!spec || spec.size > 1024 * 1024 * 1024) throw Error('Use RockUSB target "startLba sectors" (up to 1 GiB).');
    const [rawStart, rawSectors] = spec.target.split(' ');
    const start = '0x' + Number(rawStart).toString(16);
    const sectors = Number(rawSectors);
    return { transport, target: start + ' ' + sectors, start, sectors, size: spec.size };
  }
  if (transport === 'adb') {
    if (!adbPath(text)) throw Error('Use an absolute ADB path without traversal or /proc|/sys.');
    return { transport, target: text };
  }
  if (transport === 'fel') {
    const range = parseFelRange(text);
    if (!range) throw Error('Use FEL target "hexAddr byteLength".');
    return { transport, target: range.target, addr: range.addr, size: range.length };
  }
  if (transport === 'fastboot') {
    const spec = readSpec('fastboot', 'read-blob ' + text);
    if (!spec) throw Error('Use a plain Fastboot partition name (letters, digits, underscore).');
    return { transport, target: spec.target };
  }
  throw Error('Unsupported transport for target.');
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
  if (!getvar) throw Error('Unsupported Fastboot step command: ' + command);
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
  throw Error('Unsupported RockUSB step command: ' + command);
}

async function execFelCommand(run, command) {
  if (command === 'version') {
    const ver = await run('sunxi-fel', ['ver'], { timeout: 8000 });
    return { ok: ver.ok, command, output: String(ver.stdout).trim() };
  }
  throw Error('Unsupported FEL step command: ' + command);
}

export async function execStep(transport, commands, opts = {}, run = runTool) {
  let adbId;
  if (transport === 'adb') adbId = await pinAdb(run, opts);
  else if (transport === 'fastboot') await requireFastboot(run);
  else if (transport === 'rockusb') await requireRockusb(run, 'loader');
  else if (transport === 'fel') await requireFel(run);
  else throw Error('CLI bench steps support adb, fastboot, rockusb and fel.');

  const results = [];
  for (const command of commands) {
    let entry;
    if (transport === 'adb') entry = await execAdbCommand(run, adbId, command);
    else if (transport === 'fastboot') entry = await execFastbootCommand(run, command);
    else if (transport === 'rockusb') entry = await execRockusbCommand(run, command);
    else entry = await execFelCommand(run, command);
    results.push(entry);
    if (entry.disconnected) break;
  }
  return results;
}

export async function readTarget(parsed, destFile, opts = {}, run = runTool) {
  if (parsed.transport === 'rockusb') {
    await requireRockusb(run, 'loader');
    const res = await run('rkdeveloptool', ['rl', parsed.start, String(parsed.sectors), destFile], {
      timeout: Math.max(30000, Math.ceil(parsed.size / (256 * 1024)) * 1000),
    });
    if (!res.ok) throw Error('RockUSB read failed.');
    return;
  }
  if (parsed.transport === 'adb') {
    const id = await pinAdb(run, opts);
    const res = await run('adb', ['-t', id, 'pull', parsed.target, destFile], { timeout: 120000 });
    if (!res.ok) throw Error('ADB pull failed.');
    return;
  }
  if (parsed.transport === 'fel') {
    await requireFel(run);
    const res = await run('sunxi-fel', ['read', parsed.addr, String(parsed.size), destFile], { timeout: 60000 });
    if (!res.ok) throw Error('FEL read failed.');
    return;
  }
  throw Error('Native read-back is not supported for ' + parsed.transport + '.');
}

export async function writeTarget(parsed, imageFile, opts = {}, run = runTool) {
  if (parsed.transport === 'rockusb') {
    await requireRockusb(run, 'loader');
    const res = await run('rkdeveloptool', ['wl', parsed.start, imageFile], {
      timeout: Math.max(60000, Math.ceil((parsed.size ?? 64 * 1024 * 1024) / (128 * 1024)) * 1000),
    });
    if (!res.ok) throw Error('RockUSB write failed.');
    return;
  }
  if (parsed.transport === 'adb') {
    const id = await pinAdb(run, opts);
    const res = await run('adb', ['-t', id, 'push', imageFile, parsed.target], { timeout: 120000 });
    if (!res.ok) throw Error('ADB push failed.');
    return;
  }
  throw Error('Persistent write with read-back verification is supported on rockusb and adb.');
}

export async function ramBoot(transport, { image, spl = false }, _opts = {}, run = runTool) {
  if (transport === 'fastboot') {
    await requireFastboot(run);
    const res = await run('fastboot', ['boot', image], { timeout: 60000 });
    if (!res.ok) throw Error('Fastboot RAM boot failed.');
    return (String(res.stdout) + '\n' + String(res.stderr)).trim() || 'Fastboot RAM boot started.';
  }
  if (transport === 'rockusb') {
    await requireRockusb(run, 'maskrom');
    const res = await run('rkdeveloptool', ['db', image], { timeout: 60000 });
    if (!res.ok) throw Error('RockUSB MaskROM loader download failed.');
    return String(res.stdout).trim() || 'RockUSB MaskROM RAM loader downloaded.';
  }
  if (transport === 'fel') {
    await requireFel(run);
    const res = await run('sunxi-fel', [spl ? 'spl' : 'uboot', image], { timeout: 60000 });
    if (!res.ok) throw Error('FEL RAM boot failed.');
    return String(res.stdout).trim() || 'FEL RAM boot started.';
  }
  throw Error('RAM boot supports fastboot, rockusb (MaskROM), and fel.');
}

export async function installApk({ apk, deviceOwner, setHome, disablePkgs = [] }, opts = {}, run = runTool) {
  const id = await pinAdb(run, opts);
  const steps = [];
  const inst = await run('adb', ['-t', id, 'install', '-r', apk], { timeout: 120000 });
  steps.push({ command: 'adb install -r [apk]', ok: inst.ok, output: (String(inst.stdout) + '\n' + String(inst.stderr)).trim() });
  if (!inst.ok) return steps;

  for (const pkg of disablePkgs) {
    const res = await run('adb', ['-t', id, 'shell', 'pm', 'disable-user', '--user', '0', pkg], { timeout: 10000 });
    steps.push({ command: 'pm disable-user --user 0 ' + pkg, ok: res.ok, output: String(res.stdout || res.stderr).trim() });
  }
  if (deviceOwner) {
    const res = await run('adb', ['-t', id, 'shell', 'dpm', 'set-device-owner', deviceOwner], { timeout: 10000 });
    steps.push({ command: 'dpm set-device-owner ' + deviceOwner, ok: res.ok, output: String(res.stdout || res.stderr).trim() });
  }
  if (setHome) {
    const res = await run('adb', ['-t', id, 'shell', 'cmd', 'package', 'set-home-activity', setHome], { timeout: 10000 });
    steps.push({ command: 'cmd package set-home-activity ' + setHome, ok: res.ok, output: String(res.stdout || res.stderr).trim() });
  }
  return steps;
}
