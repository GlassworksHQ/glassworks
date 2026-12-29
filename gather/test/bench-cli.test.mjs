import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtemp, readFile, rm, stat, writeFile, chmod, symlink, mkdir } from 'node:fs/promises';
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

function makePattern(length, seed) {
  const buf = Buffer.alloc(length);
  for (let i = 0; i < length; i += 1) buf[i] = (i * seed + 7) & 0xff;
  return buf;
}

test('CLI lists only runnable Gather bench steps, excludes serial/read-blob, and initializes a private session', async (t) => {
  const stepsOut = callCli(['steps', '--json']).stdout;
  const parsed = JSON.parse(stepsOut);
  assert.ok(parsed.some((s) => s.id === 'adb-glassworks'));
  assert.ok(parsed.some((s) => s.id === 'rockusb-gpt'));
  // M4: non-CLI steps (serial, read-blob) are excluded from `steps`.
  assert.ok(!parsed.some((s) => s.transport === 'serial'));
  assert.ok(!parsed.some((s) => s.id === 'rockusb-loader'));
  assert.ok(listSteps('rockusb').every((s) => s.transport === 'rockusb'));

  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'panel-session');
  const initRes = callCli([
    'bench',
    'init',
    '--session',
    sessionDir,
    '--device',
    'Shelly Wall Display X1i',
    '--frame',
    'shelly-wall-display-x1i',
    '--json',
  ]);
  const session = JSON.parse(initRes.stdout);
  assert.equal(session.version, 'gather-bench-v1');
  assert.equal(session.device, 'Shelly Wall Display X1i');

  callCli(['bench', 'init', '--session', sessionDir, '--device', 'Shelly Wall Display X1i'], '', 1);
  const statusOut = callCli(['bench', 'status', '--session', sessionDir]).stdout;
  assert.match(statusOut, /Shelly Wall Display X1i/);
  const mode = (await stat(join(sessionDir, 'session.json'))).mode & 0o777;
  assert.equal(mode, 0o600);

  // M2: ENOENT surfaces a helpful message instead of generic error.
  const missingTool = callCli(['bench', 'step', 'adb-glassworks', '--session', sessionDir], '', 1);
  assert.match(missingTool.stderr, /not found in PATH/);
});

test('full three-panel bench workflow: recon, mode switch, read-twice backup, verified flash, APK install, screencap, Undo, and research draft', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'x1i-bench');
  await initSession(sessionDir, { device: 'Shelly Wall Display X1i', frame: 'shelly-wall-display-x1i' });

  // 1. Standard Gather check recorded into session via run --session (and rejects mismatched device name).
  const captureFile = join(dir, 'quick.json');
  await writeFile(captureFile, JSON.stringify(['1', '11', '30', 'rk3326', 'arm64-v8a']));
  callCli(['run', 'quick', '--frame', 'shelly-wall-display-x1i', '--capture', captureFile, '--session', sessionDir, '--json']);
  callCli(['run', 'quick', '--device', 'Other Panel', '--capture', captureFile, '--session', sessionDir, '--json'], '', 1);

  // 2. ADB runner with realistic output for install, dpm, HOME set + verify, and pm disable-user.
  const adbCalls = [];
  const adbRunner = async (bin, args) => {
    assert.equal(bin, 'adb');
    adbCalls.push(args);
    if (args[0] === 'devices') return ok('List of devices attached\nSERIAL123456 device usb:1-2 transport_id:7\n');
    if (args[2] === 'exec-out' && args[3] === 'screencap') return ok(PNG_SAMPLE);
    if (args[2] === 'reboot') return ok('');
    if (args[2] === 'pull') {
      await writeFile(args[4], 'ro.build.display.id=1.2.3\n');
      return ok('1 file pulled');
    }
    if (args[2] === 'install') return ok('Performing Streamed Install\nSuccess\n');
    if (args[2] === 'shell') {
      const cmd = args[3];
      if (cmd === 'getprop ro.glassworks.frame.id') return ok('shelly-wall-display-x1i\n');
      if (cmd === 'getprop ro.adb.secure') return ok('1\n');
      if (cmd === 'getprop service.adb.tcp.port') return ok('-1\n');
      if (cmd === 'getenforce') return ok('Enforcing\n');
      if (cmd.startsWith('dpm set-device-owner ')) return ok('Success: Device owner set to package\n');
      if (cmd.startsWith('cmd package set-home-activity ')) return ok('Success\n');
      if (cmd.startsWith('cmd package resolve-activity ')) return ok('priority=0\ndev.glassworks.kiosk/.MainActivity\n');
      if (cmd.startsWith('pm disable-user ')) return ok('Package cloud.shelly.stargate new state: disabled-user\n');
      return ok('ok\n');
    }
    return failRes('unexpected');
  };

  const gwCheck = await runBenchStep(sessionDir, { stepId: 'adb-glassworks' }, adbRunner);
  assert.equal(gwCheck.ok, true);

  const cap = await runBenchStep(sessionDir, { stepId: 'adb-screenshot' }, adbRunner);
  assert.equal(cap.ok, true);
  assert.deepEqual(await readFile(join(sessionDir, cap.entry.artifacts[0].file)), PNG_SAMPLE);

  const pulled = join(dir, 'build.prop');
  const pullRes = await runBenchPull(sessionDir, { path: '/system/build.prop', out: pulled }, adbRunner);
  assert.equal(pullRes.ok, true);
  await assert.rejects(runBenchPull(sessionDir, { path: '/system/build.prop', out: pulled }, adbRunner), /already exists/);

  await assert.rejects(runBenchStep(sessionDir, { stepId: 'adb-loader' }, adbRunner), /--confirm/);
  const rebootRes = await runBenchStep(sessionDir, { stepId: 'adb-loader', confirm: true }, adbRunner);
  assert.equal(rebootRes.ok, true);

  // 3. RockUSB boot partition at 0xc800 (LBA 51200, below 32 MiB wall): backup, flash, Undo restore.
  const stockBoot = makePattern(1024, 7);
  const patchedBoot = makePattern(1024, 13);
  let flashStorage = Buffer.from(stockBoot);

  const rockusbRunner = async (bin, args) => {
    assert.equal(bin, 'rkdeveloptool');
    if (args[0] === 'ld') return ok('DevNo=1\tVid=0x2207,Pid=0x330c,LocationID=101\tLoader\n');
    if (args[0] === 'ppt') return ok('04 boot 0000c800 00000002\n');
    if (args[0] === 'rl') {
      assert.equal(args[1], '0xc800');
      assert.equal(args[2], '2');
      await writeFile(args[3], flashStorage);
      return ok('Read LBA from file ok');
    }
    if (args[0] === 'wl') {
      assert.equal(args[1], '0xc800');
      const incoming = await readFile(args[2]);
      incoming.copy(flashStorage, 0);
      return ok('Write LBA from file ok');
    }
    return failRes('unexpected');
  };

  const gpt = await runBenchStep(sessionDir, { stepId: 'rockusb-gpt' }, rockusbRunner);
  assert.equal(gpt.ok, true);

  const patchedFile = join(dir, 'boot-patched.img');
  await writeFile(patchedFile, patchedBoot);
  await assert.rejects(
    runBenchFlash(sessionDir, { transport: 'rockusb', target: '0xc800 2', image: patchedFile, confirm: true }, rockusbRunner),
    /No verified read-twice stock backup/,
  );

  const bkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 2', name: 'boot' }, rockusbRunner);
  assert.equal(bkp.ok, true);
  assert.equal(bkp.backup.origin, 'stock');
  assert.equal((await stat(join(sessionDir, bkp.backup.file))).mode & 0o777, 0o400);

  const flashRes = await runBenchFlash(
    sessionDir,
    { transport: 'rockusb', target: '0xc800 2', image: patchedFile, confirm: true },
    rockusbRunner,
  );
  assert.equal(flashRes.ok, true);
  assert.equal(flashRes.entry.writeOk, true);
  assert.equal(flashRes.entry.readBackMatched, true);
  assert.deepEqual(flashStorage, patchedBoot);

  // H8: bench install sets & confirms HOME BEFORE disabling stock launcher.
  adbCalls.length = 0;
  const apkFile = join(dir, 'shelly-x1i-debug.apk');
  await writeFile(apkFile, Buffer.from('PK\x03\x04fake-apk-bytes'));
  const instRes = await runBenchInstall(
    sessionDir,
    {
      apk: apkFile,
      deviceOwner: 'dev.glassworks.kiosk/.DeviceAdmin',
      setHome: 'dev.glassworks.kiosk/.MainActivity',
      disablePkgs: ['cloud.shelly.stargate'],
      confirm: true,
    },
    adbRunner,
  );
  assert.equal(instRes.ok, true);
  assert.deepEqual(instRes.entry.undoCommands, ['adb shell pm enable cloud.shelly.stargate']);
  const shellSeq = adbCalls.filter((a) => a[2] === 'shell').map((a) => a[3]);
  assert.ok(shellSeq[0].startsWith('dpm set-device-owner'));
  assert.ok(shellSeq[1].startsWith('cmd package set-home-activity'));
  assert.ok(shellSeq[2].startsWith('cmd package resolve-activity'));
  assert.ok(shellSeq[3].startsWith('pm disable-user'));

  // Verified Undo restore returns exact stock bytes.
  const undoRes = await runBenchRestore(sessionDir, { backupId: bkp.backup.id, confirm: true }, rockusbRunner);
  assert.equal(undoRes.ok, true);
  assert.deepEqual(flashStorage, stockBoot);

  // Research draft keeps structured summary, excludes raw stdout and local paths.
  const sessionText = await readFile(join(sessionDir, 'session.json'), 'utf8');
  const draft = research([sessionText]);
  assert.match(draft, /# Shelly Wall Display X1i bring-up/);
  assert.match(draft, /Verified read-twice \(stock, 1024 bytes/);
  assert.match(draft, /write: completed/);
  assert.match(draft, /read-back: matched/);
  assert.match(draft, /Undo restore/);
  assert.equal(draft.includes(dir), false);
  assert.doesNotMatch(draft, /SERIAL123456/);
  assert.match(formatStatus(await loadSession(sessionDir)), /\[stock\]/);
});

test('C1 & C3: RockUSB 32 MiB 0xCC read wall, 0xCC tails, and protected GPT/U-Boot ranges are refused', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'rockusb-guards');
  await initSession(sessionDir, { device: 'Example Panel' });

  // C1a: Range crossing LBA 65536 (0x10000) triggers probe and is REFUSED when probe returns 0xCC.
  const wallRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl' && args[1] === '0x10000') {
      await writeFile(args[3], Buffer.alloc(16 * 512, 0xcc));
      return ok();
    }
    return failRes('should not read target past wall');
  };
  const wallBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 0x4000', name: 'boot' }, wallRunner);
  assert.equal(wallBkp.ok, false);
  assert.match(wallBkp.entry.error, /32 MiB read wall/);
  assert.equal((await loadSession(sessionDir)).backups.length, 0);

  // C1b: Range crossing LBA 65536 SUCCEEDS when probe returns real non-0xCC bytes (e.g., Dahua / temporary loader).
  const realBoot = makePattern(1024, 19);
  const noWallRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl' && args[1] === '0x10000') {
      await writeFile(args[3], makePattern(16 * 512, 5));
      return ok();
    }
    if (args[0] === 'rl') {
      await writeFile(args[3], realBoot);
      return ok();
    }
    return failRes();
  };
  const okPastWall = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xffff 2', name: 'past-wall' }, noWallRunner);
  assert.equal(okPastWall.ok, true);

  // C1c: Even below LBA 65536, a 512-byte 0xCC tail is rejected as a read-wall tail.
  const ccTail = Buffer.concat([makePattern(512, 3), Buffer.alloc(512, 0xcc)]);
  const tailRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl') {
      await writeFile(args[3], ccTail);
      return ok();
    }
    return failRes();
  };
  const tailBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 2', name: 'tail' }, tailRunner);
  assert.equal(tailBkp.ok, false);
  assert.match(tailBkp.entry.error, /0xCC read-wall tail/);

  // C3: Protected RockUSB ranges (GPT/idbloader < 0x4000, U-Boot Copy A without override, U-Boot Copy B 0x5000..0x5fff) are refused.
  const img = join(dir, 'img.bin');
  await writeFile(img, makePattern(512, 11));
  for (const [target, pattern] of [
    ['0x0 1', /GPT\/idbloader/],
    ['0x40 1', /GPT\/idbloader/],
    ['0x4000 0x2000', /U-Boot Copy B/],
    ['0x5000 2', /U-Boot Copy B/],
    ['0x4000 2', /U-Boot Copy A/],
  ]) {
    await assert.rejects(
      runBenchFlash(sessionDir, { transport: 'rockusb', target, image: img, confirm: true }, noWallRunner),
      pattern,
      target,
    );
  }
});

test('C2, H1, H2, H3, H4: ADB /dev/* & symlinks refused, bench step allowlist, size & tail checks, stock backup origin, and panel matching', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'panel-safety');
  await initSession(sessionDir, { device: 'Example Panel' });
  const img512 = join(dir, 'img512.bin');
  const img1024 = join(dir, 'img1024.bin');
  const img2048 = join(dir, 'img2048.bin');
  await writeFile(img512, makePattern(512, 23));
  await writeFile(img1024, makePattern(1024, 29));
  await writeFile(img2048, makePattern(2048, 31));

  // C2: ADB /dev/* backup and flash are refused.
  await assert.rejects(
    runBenchBackup(sessionDir, { transport: 'adb', target: '/dev/block/by-name/boot' }, async () => ok()),
    /\/dev\/\*/,
  );
  await assert.rejects(
    runBenchFlash(sessionDir, { transport: 'adb', target: '/dev/block/by-name/boot', image: img512, confirm: true }, async () => ok()),
    /\/dev\/\*/,
  );

  // H1: bench step refuses arbitrary mutations like dd even with --confirm.
  await assert.rejects(
    runBenchStep(
      sessionDir,
      { transport: 'adb', commands: ['dd if=/data/local/tmp/x of=/dev/block/by-name/boot'], confirm: true },
      async () => ok(),
    ),
    /only runs catalog steps, read-only commands/,
  );

  // H4a: USB phone + TCP panel both attached -> refused without --transport-id!
  const multiAdbRunner = async (_bin, args) => {
    if (args[0] === 'devices') {
      return ok('List of devices attached\nPHONE1 device usb:1-1 transport_id:1\n192.0.2.5:5555 device transport_id:2\n');
    }
    return ok();
  };
  await assert.rejects(runBenchStep(sessionDir, { stepId: 'adb-glassworks' }, multiAdbRunner), /Multiple ADB devices/);

  // C2b + H2 (ADB): Symlink target refused, and oversized ADB image refused before push.
  let remoteFile = makePattern(512, 5);
  let isSymlink = false;
  const adbFileRunner = async (_bin, args) => {
    if (args[0] === 'devices') return ok('List of devices attached\nDEV1 device usb:1-1 transport_id:3\n');
    if (args[2] === 'shell' && args[3].startsWith('ls -ld ')) {
      return ok(isSymlink ? 'lrwxrwxrwx 1 root root 10 /data/local/tmp/cfg -> /etc/x\n' : '-rw-r--r-- 1 root root 512 /data/local/tmp/cfg\n');
    }
    if (args[2] === 'pull') {
      await writeFile(args[4], remoteFile);
      return ok('1 file pulled');
    }
    if (args[2] === 'push') {
      remoteFile = await readFile(args[3]);
      return ok('1 file pushed');
    }
    return failRes();
  };
  const adbBkp = await runBenchBackup(sessionDir, { transport: 'adb', target: '/data/local/tmp/cfg', name: 'cfg' }, adbFileRunner);
  assert.equal(adbBkp.ok, true);
  // Oversized ADB image (> 512) refused!
  await assert.rejects(
    runBenchFlash(sessionDir, { transport: 'adb', target: '/data/local/tmp/cfg', image: img1024, confirm: true }, adbFileRunner),
    /larger than the verified backup/,
  );
  // Symlink target refused during write!
  isSymlink = true;
  const symRes = await runBenchFlash(sessionDir, { transport: 'adb', target: '/data/local/tmp/cfg', image: img512, confirm: true }, adbFileRunner);
  assert.equal(symRes.ok, false);
  assert.match(symRes.entry.error, /symlink/);
  assert.equal(symRes.entry.writeOk, false);

  // H2 (RockUSB smaller image verifies untouched tail) + H3 (stock vs post-write backup) + H4 (different panel refused).
  let disk = makePattern(1024, 3);
  const rkRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl') {
      await writeFile(args[3], disk);
      return ok();
    }
    if (args[0] === 'wl') {
      const incoming = await readFile(args[2]);
      incoming.copy(disk, 0);
      return ok();
    }
    return failRes();
  };
  const stockBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 2', name: 'part' }, rkRunner);
  assert.equal(stockBkp.backup.origin, 'stock');

  // Flash a 512-byte image over a 1024-byte backup -> verifies prefix + untouched 512-byte tail!
  const halfFlash = await runBenchFlash(sessionDir, { transport: 'rockusb', target: '0xc800 2', image: img512, confirm: true }, rkRunner);
  assert.equal(halfFlash.ok, true);
  assert.equal(halfFlash.entry.readBackMatched, true);

  // Take a second backup AFTER flashing -> marked post-write (NOT stock)!
  const secondBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 2', name: 'part' }, rkRunner);
  assert.equal(secondBkp.backup.origin, 'post-write');

  // Next flash without --backup still uses earliest stock backup (part-01), NOT post-write part-02!
  const secondFlash = await runBenchFlash(sessionDir, { transport: 'rockusb', target: '0xc800 2', image: img1024, confirm: true }, rkRunner);
  assert.equal(secondFlash.ok, true);
  assert.equal(secondFlash.entry.backupId, stockBkp.backup.id);

  // H4: Swap to a different panel (different bytes on disk) -> refused BEFORE writing!
  const originalDisk = Buffer.from(disk);
  disk = makePattern(1024, 99);
  await assert.rejects(
    runBenchFlash(sessionDir, { transport: 'rockusb', target: '0xc800 2', image: img512, confirm: true }, rkRunner),
    /Attached panel target contents do not match/,
  );
  // Restore original disk so Undo succeeds.
  disk = originalDisk;
  const restored = await runBenchRestore(sessionDir, { backupId: stockBkp.backup.id, confirm: true }, rkRunner);
  assert.equal(restored.ok, true);
});

test('H5, H6, H7, H8, M3, M6, M7 & nits: privacy redaction, schema validation, failed writes, install safety, timeouts, and path confinement', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'hardening');
  await initSession(sessionDir, { device: 'Example Panel' });

  // H5: Sensitive identifier commands are blocked in bench step.
  for (const cmd of ['getprop', 'getprop ro.serialno', 'getprop ro.boot.serialno', 'settings get secure android_id']) {
    await assert.rejects(
      runBenchStep(sessionDir, { transport: 'adb', commands: [cmd] }, async () => ok('SECRET-SERIAL')),
      /privacy rules/,
      cmd,
    );
  }

  // H5 + H8 + M7: Failed adb install redacts full local APK path and never disables packages; Android < 7 text failure detected.
  const secretApk = join(dir, 'my-secret-path.apk');
  await writeFile(secretApk, Buffer.from('PK\x03\x04apk'));
  const failInst = await runBenchInstall(
    sessionDir,
    {
      apk: secretApk,
      setHome: 'dev.glassworks.kiosk/.MainActivity',
      disablePkgs: ['com.vendor.launcher'],
      confirm: true,
    },
    async (_bin, args) => {
      if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
      if (args[2] === 'install') return ok('Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE] at ' + secretApk);
      throw Error('should not disable packages after failed install');
    },
  );
  assert.equal(failInst.ok, false);
  assert.equal(failInst.entry.results[0].output.includes(secretApk), false);
  assert.match(failInst.entry.results[0].output, /\[path removed\]/);

  // Nit: `$` in component name is rejected.
  await assert.rejects(
    runBenchInstall(sessionDir, { apk: secretApk, setHome: 'dev.glassworks/.Main$Inner', confirm: true }, async () => ok()),
    /Invalid --set-home/,
  );

  // M3 + Nit: Timeout mid-batch preserves earlier completed commands and marks partial step `untested`.
  let stepCount = 0;
  const partialRes = await runBenchStep(
    sessionDir,
    { transport: 'adb', commands: ['getprop ro.build.type', 'getprop sys.boot_completed'] },
    async (_bin, args) => {
      if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
      stepCount += 1;
      if (stepCount === 1) return ok('userdebug\n');
      throw Error('timeout');
    },
  );
  assert.equal(partialRes.ok, false);
  assert.equal(partialRes.entry.status, 'partial');
  assert.equal(partialRes.entry.confidence, 'untested');
  assert.equal(partialRes.entry.results.length, 2);
  assert.equal(partialRes.entry.results[0].ok, true);

  // H7: Failed write writes `started` entry first, probes storageState, and emits restore hint.
  const disk = makePattern(512, 41);
  const img = join(dir, 'w.bin');
  await writeFile(img, makePattern(512, 43));
  let sawStartedOnDisk = false;
  const bkp = await runBenchBackup(
    sessionDir,
    { transport: 'rockusb', target: '0xc800 1', name: 'w' },
    async (_bin, args) => {
      if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
      if (args[0] === 'rl') {
        await writeFile(args[3], disk);
        return ok();
      }
      return failRes();
    },
  );
  const failWrite = await runBenchFlash(
    sessionDir,
    { transport: 'rockusb', target: '0xc800 1', image: img, confirm: true },
    async (_bin, args) => {
      if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
      if (args[0] === 'rl') {
        await writeFile(args[3], disk);
        return ok();
      }
      if (args[0] === 'wl') {
        const midSession = await loadSession(sessionDir);
        sawStartedOnDisk = midSession.entries.at(-1).status === 'started';
        return failRes('USB timeout');
      }
      return failRes();
    },
  );
  assert.equal(sawStartedOnDisk, true);
  assert.equal(failWrite.ok, false);
  assert.equal(failWrite.entry.failurePhase, 'write');
  assert.equal(failWrite.entry.storageState, 'unchanged');

  // M6: Crafted backup.file escaping session dir is refused!
  const sess = await loadSession(sessionDir);
  sess.backups[0].file = '../outside.bin';
  await writeFile(join(sessionDir, 'session.json'), JSON.stringify(sess));
  await assert.rejects(
    runBenchRestore(sessionDir, { backupId: bkp.backup.id, confirm: true }, async () => ok()),
    /not confined to session backups/,
  );

  // H6: Malformed gather-bench-v1 session trying Markdown/HTML injection is rejected by research().
  const evilSession = {
    version: 'gather-bench-v1',
    device: 'Example Panel',
    created: '2026-12-29T00:00:00.000Z',
    updated: '2026-12-29T00:00:00.000Z',
    backups: [],
    entries: [
      {
        id: 'entry-001',
        at: '2026-12-29T00:00:00.000Z',
        kind: 'ram-boot',
        impact: 'ram-only',
        title: 'Test',
        status: 'ok',
        confidence: 'verified',
        size: '10\n~~~\n' + String.fromCharCode(60) + 'img src=x onerror=alert(1)' + String.fromCharCode(62),
      },
    ],
  };
  assert.throws(() => research([JSON.stringify(evilSession)]), /Invalid size/);

  // Low/nits: dangling symlink --out is refused; directory pull is cleaned up.
  const dangling = join(dir, 'dangling-link');
  await symlink(join(dir, 'does-not-exist'), dangling);
  await assert.rejects(
    runBenchPull(sessionDir, { path: '/system/build.prop', out: dangling }, async () => ok()),
    /already exists/,
  );
  const dirOut = join(dir, 'pulled-dir');
  const dirPull = await runBenchPull(
    sessionDir,
    { path: '/system/etc', out: dirOut },
    async (_bin, args) => {
      if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
      if (args[2] === 'pull') {
        await mkdir(args[4], { recursive: true });
        await writeFile(join(args[4], 'child.txt'), 'hi');
        return ok();
      }
      return failRes();
    },
  );
  assert.equal(dirPull.ok, false);
  await assert.rejects(stat(dirOut));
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

  const check = script({ device: 'Studio Mirror 1.1', profile: 'policy' });
  const ev = evidenceFile(
    check,
    [
      ['Early boot authentication', 'Enabled'],
      ['Bootloader policy', 'Locked'],
      ['Permitted path', 'Confirmed RAM-only test'],
    ],
    'CLI',
  );
  await recordCheckInSession(sessionDir, ev);
  const sessionText = await readFile(join(sessionDir, 'session.json'), 'utf8');
  const combined = research([sessionText]);
  assert.match(combined, /Studio Mirror 1.1 bring-up/);
  assert.match(combined, /RAM boot via fastboot/);
  assert.match(combined, /Confirmed RAM-only test/);
});
