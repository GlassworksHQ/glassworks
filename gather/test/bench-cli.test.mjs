import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtemp, readFile, rm, stat, writeFile, chmod } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  formatStatus,
  initSession,
  listSteps,
  loadSession,
  recordCheckInSession,
  runBenchBackup,
  runBenchFlash,
  runBenchInstall,
  runBenchPull,
  runBenchRamBoot,
  runBenchRestore,
  runBenchStep,
} from '../cli/bench.mjs';
import { research } from '../cli/research.mjs';
import { evidenceFile } from '../checks/evidence.mjs';
import { script } from '../checks/new-device.mjs';

const cli = fileURLToPath(new URL('../cli.mjs', import.meta.url));
const ok = (stdout = '', stderr = '') => ({ ok: true, stdout, stderr });
const failRes = (stderr = 'failed', stdout = '') => ({ ok: false, stdout, stderr });

async function makeTemp(t) {
  const dir = await mkdtemp(join(tmpdir(), 'gather-bench-cli-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  return dir;
}

function callCli(args, input = '', status = 0) {
  const res = spawnSync(process.execPath, [cli, ...args], {
    env: { ...process.env, PATH: '' },
    input,
    encoding: 'utf8',
    timeout: 8000,
  });
  assert.equal(res.status, status, res.stderr);
  return res;
}

const PNG_SAMPLE = Buffer.concat([
  Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
  Buffer.from('fake-png-payload-for-test'),
]);

test('CLI lists Gather bench steps including adb-glassworks and initializes a private bench session', async (t) => {
  const stepsOut = callCli(['steps', '--json']).stdout;
  const parsed = JSON.parse(stepsOut);
  assert.ok(parsed.some((s) => s.id === 'adb-glassworks'));
  assert.ok(parsed.some((s) => s.id === 'rockusb-gpt'));
  assert.ok(listSteps('rockusb').every((s) => s.transport === 'rockusb'));

  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'panel-session');
  const initRes = callCli(['bench', 'init', '--session', sessionDir, '--device', 'Shelly Wall Display X1i', '--frame', 'shelly-wall-display-x1i', '--json']);
  const session = JSON.parse(initRes.stdout);
  assert.equal(session.version, 'gather-bench-v1');
  assert.equal(session.device, 'Shelly Wall Display X1i');
  assert.equal(session.frame, 'shelly-wall-display-x1i');

  // Cannot overwrite existing session.
  callCli(['bench', 'init', '--session', sessionDir, '--device', 'Shelly Wall Display X1i'], '', 1);
  // Status renders cleanly.
  const statusOut = callCli(['bench', 'status', '--session', sessionDir]).stdout;
  assert.match(statusOut, /Shelly Wall Display X1i/);
  assert.match(statusOut, /Verified backups \(0\)/);
  // File mode is private (0600).
  const mode = (await stat(join(sessionDir, 'session.json'))).mode & 0o777;
  assert.equal(mode, 0o600);
});

test('full three-panel bench workflow: recon, mode switch, read-twice backup, verified flash, APK install, screencap, Undo, and research draft', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'x1i-bench');
  await initSession(sessionDir, { device: 'Shelly Wall Display X1i', frame: 'shelly-wall-display-x1i' });

  // 1. Standard Gather check recorded into session via run --session.
  const captureFile = join(dir, 'quick.json');
  await writeFile(captureFile, JSON.stringify(['1', '11', '30', 'rk3326', 'arm64-v8a']));
  callCli(['run', 'quick', '--frame', 'shelly-wall-display-x1i', '--capture', captureFile, '--session', sessionDir, '--json']);

  // 2. Read-only Gather step (adb-glassworks) runs without --confirm and redacts private details.
  const adbRunner = async (bin, args) => {
    assert.equal(bin, 'adb');
    if (args[0] === 'devices') return ok('List of devices attached\nSERIAL123456 device usb:1-2 transport_id:7\n');
    if (args[2] === 'exec-out' && args[3] === 'screencap') return ok(PNG_SAMPLE);
    if (args[2] === 'reboot') return ok('');
    if (args[2] === 'pull') {
      await writeFile(args[4], 'ro.build.display.id=1.2.3\n');
      return ok('1 file pulled');
    }
    if (args[2] === 'install') return ok('Success\n');
    if (args[2] === 'shell') {
      const cmd = args[3];
      if (cmd === 'getprop ro.glassworks.frame.id') return ok('shelly-wall-display-x1i\n');
      if (cmd === 'getprop ro.adb.secure') return ok('1\n');
      if (cmd === 'getprop service.adb.tcp.port') return ok('-1\n');
      if (cmd === 'getenforce') return ok('Enforcing\n');
      return ok('ok\n');
    }
    return failRes('unexpected');
  };

  const gwCheck = await runBenchStep(sessionDir, { stepId: 'adb-glassworks' }, adbRunner);
  assert.equal(gwCheck.ok, true);
  assert.equal(gwCheck.entry.impact, 'read-only');

  // 3. Screencap step saves PNG artifact inside sessionDir/artifacts.
  const cap = await runBenchStep(sessionDir, { stepId: 'adb-screenshot' }, adbRunner);
  assert.equal(cap.ok, true);
  assert.equal(cap.entry.kind, 'screencap');
  assert.equal(cap.entry.artifacts.length, 1);
  const pngBytes = await readFile(join(sessionDir, cap.entry.artifacts[0].file));
  assert.deepEqual(pngBytes, PNG_SAMPLE);

  // 4. Pull file from device (refuses overwrite).
  const pulled = join(dir, 'build.prop');
  const pullRes = await runBenchPull(sessionDir, { path: '/system/build.prop', out: pulled }, adbRunner);
  assert.equal(pullRes.ok, true);
  await assert.rejects(runBenchPull(sessionDir, { path: '/system/build.prop', out: pulled }, adbRunner), /already exists/);

  // 5. Mode switch requires --confirm.
  await assert.rejects(runBenchStep(sessionDir, { stepId: 'adb-loader' }, adbRunner), /--confirm/);
  const rebootRes = await runBenchStep(sessionDir, { stepId: 'adb-loader', confirm: true }, adbRunner);
  assert.equal(rebootRes.ok, true);
  assert.equal(rebootRes.entry.kind, 'mode-switch');
  assert.equal(rebootRes.entry.impact, 'ram-only');

  // 6. RockUSB GPT + read-twice verified backup + flash with read-back + Undo restore.
  const stockBoot = Buffer.alloc(1024);
  for (let i = 0; i < stockBoot.length; i += 1) stockBoot[i] = (i * 7 + 3) & 0xff;
  const patchedBoot = Buffer.alloc(1024);
  for (let i = 0; i < patchedBoot.length; i += 1) patchedBoot[i] = (i * 13 + 9) & 0xff;
  let flashStorage = Buffer.from(stockBoot);

  const rockusbRunner = async (bin, args) => {
    assert.equal(bin, 'rkdeveloptool');
    if (args[0] === 'ld') return ok('DevNo=1\tVid=0x2207,Pid=0x330c,LocationID=101\tLoader\n');
    if (args[0] === 'ppt') return ok('00 boot 0x4000 0x2\n');
    if (args[0] === 'rl') {
      assert.equal(args[1], '0x4000');
      assert.equal(args[2], '2');
      await writeFile(args[3], flashStorage);
      return ok('Read LBA from file ok');
    }
    if (args[0] === 'wl') {
      assert.equal(args[1], '0x4000');
      flashStorage = Buffer.from(await readFile(args[2]));
      return ok('Write LBA from file ok');
    }
    return failRes('unexpected');
  };

  const gpt = await runBenchStep(sessionDir, { stepId: 'rockusb-gpt' }, rockusbRunner);
  assert.equal(gpt.ok, true);

  // Flash before backup MUST fail!
  const patchedFile = join(dir, 'boot-patched.img');
  await writeFile(patchedFile, patchedBoot);
  await assert.rejects(
    runBenchFlash(sessionDir, { transport: 'rockusb', target: '0x4000 2', image: patchedFile, confirm: true }, rockusbRunner),
    /No verified read-twice backup/,
  );

  // Verified read-twice backup succeeds and locks file 0400.
  const bkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0x4000 2', name: 'boot' }, rockusbRunner);
  assert.equal(bkp.ok, true);
  assert.equal(bkp.backup.readTwice, true);
  assert.equal(bkp.backup.size, 1024);
  const bkpMode = (await stat(join(sessionDir, bkp.backup.file))).mode & 0o777;
  assert.equal(bkpMode, 0o400);

  // Flash requires --confirm, succeeds with read-back match.
  await assert.rejects(
    runBenchFlash(sessionDir, { transport: 'rockusb', target: '0x4000 2', image: patchedFile }, rockusbRunner),
    /--confirm/,
  );
  const flashRes = await runBenchFlash(
    sessionDir,
    { transport: 'rockusb', target: '0x4000 2', image: patchedFile, confirm: true },
    rockusbRunner,
  );
  assert.equal(flashRes.ok, true);
  assert.equal(flashRes.entry.writeOk, true);
  assert.equal(flashRes.entry.readBackMatched, true);
  assert.deepEqual(flashStorage, patchedBoot);

  // 7. Install debug APK + disable vendor launcher + set device owner & HOME.
  const apkFile = join(dir, 'shelly-x1i-debug.apk');
  await writeFile(apkFile, Buffer.from('PK\x03\x04fake-apk-bytes'));
  const instRes = await runBenchInstall(
    sessionDir,
    {
      apk: apkFile,
      deviceOwner: 'dev.glassworks.kiosk/.DeviceAdmin',
      setHome: 'dev.glassworks.kiosk/.MainActivity',
      disablePkgs: ['cloud.shelly.stargate', 'cloud.shelly.placeholder'],
      confirm: true,
    },
    adbRunner,
  );
  assert.equal(instRes.ok, true);
  assert.equal(instRes.entry.results.length, 5);

  // 8. Verified Undo restore brings storage back to exact stock bytes with read-back match.
  const undoRes = await runBenchRestore(sessionDir, { backupId: bkp.backup.id, confirm: true }, rockusbRunner);
  assert.equal(undoRes.ok, true);
  assert.equal(undoRes.entry.writeOk, true);
  assert.equal(undoRes.entry.readBackMatched, true);
  assert.deepEqual(flashStorage, stockBoot);

  // 9. Research draft from session.json covers checks, backups, verified writes, Undo, and leaks no host paths.
  const sessionText = await readFile(join(sessionDir, 'session.json'), 'utf8');
  const draft = research([sessionText]);
  assert.match(draft, /# Shelly Wall Display X1i bring-up/);
  assert.match(draft, /Verified read-twice \(1024 bytes/);
  assert.match(draft, /write: completed/);
  assert.match(draft, /read-back: matched/);
  assert.match(draft, /Undo restore/);
  assert.doesNotMatch(draft, new RegExp(dir.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')));
  assert.doesNotMatch(draft, /SERIAL123456/);
  assert.match(formatStatus(await loadSession(sessionDir)), /read-twice verified/);
});

test('safety gates: prohibited commands, backup mismatch, filler reads, tampered backups, oversized images, and read-back failures', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'safety-bench');
  await initSession(sessionDir, { device: 'Example Panel' });

  // Prohibited commands are refused even with --confirm.
  await assert.rejects(
    runBenchStep(sessionDir, { transport: 'adb', commands: ['getprop ro.a; echo efuses'], confirm: true }, async () => ok('')),
    /prohibited command/,
  );

  // Filler (all-0xFF) backup read is rejected.
  const fillerRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl') {
      await writeFile(args[3], Buffer.alloc(512, 0xff));
      return ok();
    }
    return failRes();
  };
  const fillerBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0x10 1', name: 'bad' }, fillerRunner);
  assert.equal(fillerBkp.ok, false);
  assert.match(fillerBkp.entry.error, /filler/);
  assert.equal((await loadSession(sessionDir)).backups.length, 0);

  // Disagreeing read-twice backup is rejected.
  let reads = 0;
  const mismatchRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl') {
      reads += 1;
      await writeFile(args[3], Buffer.alloc(512, reads === 1 ? 0x11 : 0x22));
      return ok();
    }
    return failRes();
  };
  const badBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0x10 1', name: 'diff' }, mismatchRunner);
  assert.equal(badBkp.ok, false);
  assert.match(badBkp.entry.error, /disagreed/);
  assert.equal((await loadSession(sessionDir)).backups.length, 0);

  // Good backup, then oversized image refused, then corrupted read-back recorded with failurePhase=verify.
  const goodBuf = Buffer.alloc(512, 0x5a);
  goodBuf[0] = 0x41;
  const writeBuf = Buffer.alloc(512, 0x7b);
  writeBuf[0] = 0x42;
  const goodRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl') {
      await writeFile(args[3], goodBuf);
      return ok();
    }
    if (args[0] === 'wl') return ok();
    return failRes();
  };
  const okBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0x10 1', name: 'good' }, goodRunner);
  assert.equal(okBkp.ok, true);

  // Oversized image (> backup size) refused before writing.
  const bigImg = join(dir, 'big.img');
  await writeFile(bigImg, Buffer.alloc(1024, 0x33));
  await assert.rejects(
    runBenchFlash(sessionDir, { transport: 'rockusb', target: '0x10 1', image: bigImg, confirm: true }, goodRunner),
    /larger than the verified backup/,
  );

  // Read-back mismatch after completed write reports writeOk=true, readBackMatched=false, failurePhase='verify'.
  const smallImg = join(dir, 'small.img');
  await writeFile(smallImg, writeBuf);
  const verifyFail = await runBenchFlash(
    sessionDir,
    { transport: 'rockusb', target: '0x10 1', image: smallImg, confirm: true },
    goodRunner,
  );
  assert.equal(verifyFail.ok, false);
  assert.equal(verifyFail.entry.writeOk, true);
  assert.equal(verifyFail.entry.readBackMatched, false);
  assert.equal(verifyFail.entry.failurePhase, 'verify');

  // Tampering with backup file on disk causes flash/restore to refuse.
  const bkpPath = join(sessionDir, okBkp.backup.file);
  await chmod(bkpPath, 0o600);
  await writeFile(bkpPath, Buffer.alloc(512, 0x99));
  await assert.rejects(
    runBenchRestore(sessionDir, { backupId: okBkp.backup.id, confirm: true }, goodRunner),
    /no longer matches its saved SHA-256/,
  );
});

test('RAM-only trials work for Fastboot, RockUSB MaskROM, and FEL with --confirm', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'ram-bench');
  await initSession(sessionDir, { device: 'Studio Mirror 1.1', frame: 'lululemon-mirror-1.1' });
  const img = join(dir, 'ram-boot.img');
  await writeFile(img, Buffer.from('ANDROID!fake-boot-image'));

  await assert.rejects(runBenchRamBoot(sessionDir, { transport: 'fastboot', image: img }), /--confirm/);

  const fb = await runBenchRamBoot(sessionDir, { transport: 'fastboot', image: img, confirm: true }, async (bin, args) => {
    assert.equal(bin, 'fastboot');
    if (args[0] === 'devices') return ok('MIRROR123 fastboot usb:1-1\n');
    if (args[0] === 'boot') return ok('', 'booting... OKAY\n');
    return failRes();
  });
  assert.equal(fb.ok, true);
  assert.equal(fb.entry.impact, 'ram-only');

  const rk = await runBenchRamBoot(sessionDir, { transport: 'rockusb', image: img, confirm: true }, async (bin, args) => {
    assert.equal(bin, 'rkdeveloptool');
    if (args[0] === 'ld') return ok('DevNo=1\tVid=0x2207,Pid=0x330c\tMaskrom\n');
    if (args[0] === 'db') return ok('Downloading bootloader succeeded.\n');
    return failRes();
  });
  assert.equal(rk.ok, true);

  const fel = await runBenchRamBoot(sessionDir, { transport: 'fel', image: img, spl: true, confirm: true }, async (bin, args) => {
    assert.equal(bin, 'sunxi-fel');
    if (args[0] === '-l') return ok('USB device 001:002 Allwinner A133 AWUSBFEX\n');
    if (args[0] === 'spl') return ok('');
    return failRes();
  });
  assert.equal(fel.ok, true);

  // Also test combining a standalone evidence file + a bench session in research().
  const check = script({ device: 'Studio Mirror 1.1', profile: 'policy' });
  const ev = evidenceFile(check, [['Early boot authentication', 'Enabled'], ['Bootloader policy', 'Locked'], ['Permitted path', 'Confirmed RAM-only test']], 'CLI');
  const sessionText = await readFile(join(sessionDir, 'session.json'), 'utf8');
  const combined = research([JSON.stringify(ev), sessionText]);
  assert.match(combined, /Studio Mirror 1.1 bring-up/);
  assert.match(combined, /RAM boot via fastboot/);
  assert.match(combined, /Confirmed RAM-only test/);

  // And recordCheckInSession works directly.
  await recordCheckInSession(sessionDir, ev);
  assert.equal((await loadSession(sessionDir)).entries.at(-1).kind, 'check');
});
