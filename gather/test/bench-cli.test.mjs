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

const SAMPLE_PPT = [
  '00  00004000  uboot',
  '01  00006000  trust',
  '02  00008000  vbmeta',
  '03  0000c800  boot',
  '04  00018000  recovery',
].join('\n');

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

  callCli(['bench', 'init', '--session', sessionDir, '--device', 'Shelly Wall Display X1i'], '', 1);
  assert.match(callCli(['bench', 'status', '--session', sessionDir]).stdout, /Shelly Wall Display X1i/);
  assert.equal((await stat(join(sessionDir, 'session.json'))).mode & 0o777, 0o600);

  const missingTool = callCli(['bench', 'step', 'adb-glassworks', '--session', sessionDir], '', 1);
  assert.match(missingTool.stderr, /not found in PATH/);
});

test('full three-panel bench workflow: recon, mode switch, read-twice backup, verified flash, APK install, screencap, Undo, and research draft', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'x1i-bench');
  await initSession(sessionDir, { device: 'Shelly Wall Display X1i', frame: 'shelly-wall-display-x1i' });

  const captureFile = join(dir, 'quick.json');
  await writeFile(captureFile, JSON.stringify(['1', '11', '30', 'rk3326', 'arm64-v8a']));
  callCli(['run', 'quick', '--frame', 'shelly-wall-display-x1i', '--capture', captureFile, '--session', sessionDir, '--json']);
  callCli(['run', 'quick', '--device', 'Other Panel', '--capture', captureFile, '--session', sessionDir, '--json'], '', 1);

  const adbCalls = [];
  let currentHome = 'cloud.shelly.stargate/.MainActivity';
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
      if (cmd.startsWith('cmd package set-home-activity ')) {
        currentHome = cmd.split(' ').at(-1);
        return ok('Success\n');
      }
      if (cmd.startsWith('cmd package resolve-activity ')) return ok('priority=0\n' + currentHome + '\n');
      if (cmd.startsWith('pm disable-user ')) return ok('Package cloud.shelly.stargate new state: disabled-user\n');
      return ok('ok\n');
    }
    return failRes('unexpected');
  };

  assert.equal((await runBenchStep(sessionDir, { stepId: 'adb-glassworks' }, adbRunner)).ok, true);
  const cap = await runBenchStep(sessionDir, { stepId: 'adb-screenshot' }, adbRunner);
  assert.equal(cap.ok, true);
  assert.deepEqual(await readFile(join(sessionDir, cap.entry.artifacts[0].file)), PNG_SAMPLE);

  const pulled = join(dir, 'build.prop');
  assert.equal((await runBenchPull(sessionDir, { path: '/system/build.prop', out: pulled }, adbRunner)).ok, true);
  await assert.rejects(runBenchPull(sessionDir, { path: '/system/build.prop', out: pulled }, adbRunner), /already exists/);

  await assert.rejects(runBenchStep(sessionDir, { stepId: 'adb-loader' }, adbRunner), /--confirm/);
  assert.equal((await runBenchStep(sessionDir, { stepId: 'adb-loader', confirm: true }, adbRunner)).ok, true);

  const stockBoot = makePattern(1024, 7);
  const patchedBoot = makePattern(1024, 13);
  let flashStorage = Buffer.from(stockBoot);

  const rockusbRunner = async (bin, args) => {
    assert.equal(bin, 'rkdeveloptool');
    if (args[0] === 'ld') return ok('DevNo=1\tVid=0x2207,Pid=0x330c,LocationID=101\tLoader\n');
    if (args[0] === 'ppt') return ok(SAMPLE_PPT);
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

  assert.equal((await runBenchStep(sessionDir, { stepId: 'rockusb-gpt' }, rockusbRunner)).ok, true);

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
  assert.deepEqual(flashStorage, patchedBoot);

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
  assert.deepEqual(instRes.entry.undoCommands, [
    'adb shell pm enable cloud.shelly.stargate',
    'adb shell cmd package set-home-activity cloud.shelly.stargate/.MainActivity',
    'adb shell dpm remove-active-admin dev.glassworks.kiosk/.DeviceAdmin',
  ]);
  const shellSeq = adbCalls.filter((a) => a[2] === 'shell').map((a) => a[3]);
  assert.ok(shellSeq[1].startsWith('dpm set-device-owner'));
  assert.ok(shellSeq[2].startsWith('cmd package set-home-activity'));
  assert.ok(shellSeq[3].startsWith('cmd package resolve-activity'));
  assert.ok(shellSeq[4].startsWith('pm disable-user'));

  const undoRes = await runBenchRestore(sessionDir, { backupId: bkp.backup.id, confirm: true }, rockusbRunner);
  assert.equal(undoRes.ok, true);
  assert.deepEqual(flashStorage, stockBoot);

  const sessionText = await readFile(join(sessionDir, 'session.json'), 'utf8');
  const draft = research([sessionText]);
  assert.match(draft, /# Shelly Wall Display X1i bring-up/);
  assert.match(draft, /Verified read-twice \(stock, 1024 bytes/);
  assert.match(draft, /Undo restore/);
  assert.equal(draft.includes(dir), false);
  assert.doesNotMatch(draft, /SERIAL123456/);
  assert.match(formatStatus(await loadSession(sessionDir)), /\[stock\]/);
});

test('C-1: bench restore succeeds after torn write, read-back mismatch, interrupted started entry, and missing ADB file', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'undo-recovery');
  await initSession(sessionDir, { device: 'Example Panel' });

  const stock = makePattern(1024, 5);
  const img = join(dir, 'patched.bin');
  await writeFile(img, makePattern(1024, 17));
  let disk = Buffer.from(stock);
  let failWritePartially = false;
  let corruptReadback = false;
  let justWrote = false;

  const rkRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'ppt') return ok(SAMPLE_PPT);
    if (args[0] === 'rl') {
      await writeFile(args[3], corruptReadback && justWrote ? makePattern(1024, 99) : disk);
      return ok();
    }
    if (args[0] === 'wl') {
      justWrote = true;
      const incoming = await readFile(args[2]);
      if (failWritePartially) {
        // Torn write: first 256 bytes written, then USB dies.
        incoming.subarray(0, 256).copy(disk, 0);
        return failRes('USB transfer error');
      }
      incoming.copy(disk, 0);
      return ok();
    }
    return failRes();
  };

  const bkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 2', name: 'boot' }, rkRunner);
  assert.equal(bkp.ok, true);

  // Case 1: Torn write (storageState: 'changed') -> restore MUST succeed immediately!
  failWritePartially = true;
  const torn = await runBenchFlash(sessionDir, { transport: 'rockusb', target: '0xc800 2', image: img, confirm: true }, rkRunner);
  assert.equal(torn.ok, false);
  assert.equal(torn.entry.storageState, 'changed');
  failWritePartially = false;
  const undoAfterTorn = await runBenchRestore(sessionDir, { backupId: bkp.backup.id, confirm: true }, rkRunner);
  assert.equal(undoAfterTorn.ok, true);
  assert.deepEqual(disk, stock);

  // Case 2: Read-back mismatch -> restore MUST succeed immediately!
  justWrote = false;
  corruptReadback = true;
  const mismatch = await runBenchFlash(sessionDir, { transport: 'rockusb', target: '0xc800 2', image: img, confirm: true }, rkRunner);
  assert.equal(mismatch.ok, false);
  assert.equal(mismatch.entry.failurePhase, 'verify');
  corruptReadback = false;
  disk = makePattern(1024, 77); // simulate diverged contents
  const undoAfterMismatch = await runBenchRestore(sessionDir, { backupId: bkp.backup.id, confirm: true }, rkRunner);
  assert.equal(undoAfterMismatch.ok, true);
  assert.deepEqual(disk, stock);

  // Case 3: CLI interrupted mid-write (entry left at `started`) -> restore MUST succeed immediately!
  const sess = await loadSession(sessionDir);
  sess.entries.push({
    id: 'entry-099',
    at: new Date().toISOString(),
    kind: 'write',
    transport: 'rockusb',
    impact: 'write',
    title: 'Interrupted write',
    target: '0xc800 2',
    backupId: bkp.backup.id,
    size: 1024,
    writeOk: false,
    readBackMatched: false,
    status: 'started',
    confidence: 'untested',
  });
  await writeFile(join(sessionDir, 'session.json'), JSON.stringify(sess));
  disk = makePattern(1024, 88);
  const undoAfterInterrupted = await runBenchRestore(sessionDir, { backupId: bkp.backup.id, confirm: true }, rkRunner);
  assert.equal(undoAfterInterrupted.ok, true);
  assert.deepEqual(disk, stock);

  // Case 4: ADB file disappeared after failed push -> restore MUST succeed and restore remoteMode via chmod!
  const adbSessionDir = join(dir, 'adb-undo');
  await initSession(adbSessionDir, { device: 'Example Panel' });
  const stockCfg = makePattern(512, 9);
  const newCfg = join(dir, 'new.cfg');
  await writeFile(newCfg, makePattern(512, 11));
  let remoteExists = true;
  let remoteBuf = Buffer.from(stockCfg);
  let failPushAndDelete = false;
  let restoredChmod = '';

  const adbRunner = async (_bin, args) => {
    if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
    if (args[2] === 'shell' && args[3].startsWith('ls -ld ')) {
      return remoteExists ? ok('-rw-r--r-- 1 root root 512 /data/local/tmp/cfg\n') : failRes('No such file or directory');
    }
    if (args[2] === 'shell' && args[3].startsWith('chmod ')) {
      restoredChmod = args[3];
      return ok('');
    }
    if (args[2] === 'pull') {
      if (!remoteExists) return failRes('remote object does not exist');
      await writeFile(args[4], remoteBuf);
      return ok('1 file pulled');
    }
    if (args[2] === 'push') {
      if (failPushAndDelete) {
        remoteExists = false;
        return failRes('broken pipe');
      }
      remoteExists = true;
      remoteBuf = await readFile(args[3]);
      return ok('1 file pushed');
    }
    return failRes();
  };

  const adbBkp = await runBenchBackup(adbSessionDir, { transport: 'adb', target: '/data/local/tmp/cfg', name: 'cfg' }, adbRunner);
  assert.equal(adbBkp.ok, true);
  assert.equal(adbBkp.backup.remoteMode, '0644');
  failPushAndDelete = true;
  const failedAdbFlash = await runBenchFlash(
    adbSessionDir,
    { transport: 'adb', target: '/data/local/tmp/cfg', image: newCfg, confirm: true },
    adbRunner,
  );
  assert.equal(failedAdbFlash.ok, false);
  failPushAndDelete = false;
  const adbUndo = await runBenchRestore(adbSessionDir, { backupId: adbBkp.backup.id, confirm: true }, adbRunner);
  assert.equal(adbUndo.ok, true);
  assert.deepEqual(remoteBuf, stockCfg);
  assert.equal(restoredChmod, 'chmod 0644 /data/local/tmp/cfg');

  // Case 5: Unrelated panel mismatch with NO prior failed/started write requires --force-restore.
  const freshDir = join(dir, 'force-restore');
  await initSession(freshDir, { device: 'Example Panel' });
  disk = Buffer.from(stock);
  const freshBkp = await runBenchBackup(freshDir, { transport: 'rockusb', target: '0xc800 2', name: 'boot' }, rkRunner);
  disk = makePattern(1024, 55);
  await assert.rejects(
    runBenchRestore(freshDir, { backupId: freshBkp.backup.id, confirm: true }, rkRunner),
    /--force-restore/,
  );
  const forced = await runBenchRestore(
    freshDir,
    { backupId: freshBkp.backup.id, forceRestore: true, confirm: true },
    rkRunner,
  );
  assert.equal(forced.ok, true);
  assert.deepEqual(disk, stock);
});

test('C1, C3, M-5, M-6, L-1, L-3: read wall (0xCC only, not all-zero), GPT never-write partitions, filler images, and Copy A hint', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'rockusb-guards');
  await initSession(sessionDir, { device: 'Example Panel' });

  // C1a: 0xCC probe at LBA 65536 refuses backup crossing 32 MiB.
  const wallRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl' && args[1] === '0x10000') {
      await writeFile(args[3], Buffer.alloc(16 * 512, 0xcc));
      return ok();
    }
    return failRes();
  };
  const wallBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 0x4000', name: 'boot' }, wallRunner);
  assert.equal(wallBkp.ok, false);
  assert.match(wallBkp.entry.error, /32 MiB read wall/);

  // L-3: All-zero LBA 65536 is NOT falsely treated as a 0xCC read wall.
  const realBoot = makePattern(1024, 19);
  const zeroProbeRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'ppt') return ok(SAMPLE_PPT);
    if (args[0] === 'rl' && args[1] === '0x10000') {
      await writeFile(args[3], Buffer.alloc(16 * 512, 0x00));
      return ok();
    }
    if (args[0] === 'rl') {
      await writeFile(args[3], realBoot);
      return ok();
    }
    return failRes();
  };
  assert.equal((await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xffff 2', name: 'past-zero' }, zeroProbeRunner)).ok, true);

  // C3 + M-5: GPT/idbloader, U-Boot Copy A/B, AND GPT forbidden partitions (trust at 0x6000, vbmeta at 0x8000) are refused.
  const img = join(dir, 'img.bin');
  await writeFile(img, makePattern(512, 11));
  for (const [target, pattern] of [
    ['0x0 1', /GPT\/idbloader/],
    ['0x4000 0x2000', /U-Boot Copy B/],
    ['0x5000 2', /U-Boot Copy B/],
    ['0x4000 2', /U-Boot Copy A/],
  ]) {
    await assert.rejects(
      runBenchFlash(sessionDir, { transport: 'rockusb', target, image: img, confirm: true }, zeroProbeRunner),
      pattern,
      target,
    );
  }
  const trustBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0x6000 1', name: 'trust' }, async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl') {
      await writeFile(args[3], makePattern(512, 7));
      return ok();
    }
    return failRes();
  });
  assert.equal(trustBkp.ok, true);
  await assert.rejects(
    runBenchFlash(sessionDir, { transport: 'rockusb', target: '0x6000 1', image: img, confirm: true }, zeroProbeRunner),
    /protected partition "trust"/,
  );

  // M-6: Filler / all-0xCC image refused on bench flash!
  const bootBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 1', name: 'b' }, async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl') {
      await writeFile(args[3], makePattern(512, 3));
      return ok();
    }
    return failRes();
  });
  assert.equal(bootBkp.ok, true);
  const ccImg = join(dir, 'cc.bin');
  await writeFile(ccImg, Buffer.alloc(512, 0xcc));
  await assert.rejects(
    runBenchFlash(sessionDir, { transport: 'rockusb', target: '0xc800 1', image: ccImg, confirm: true }, zeroProbeRunner),
    /uniform filler/,
  );

  // L-1: Copy A failure restore hint includes --allow-uboot-a.
  const ubootImg = join(dir, 'uboot_a.bin');
  await writeFile(ubootImg, makePattern(512, 31));
  const ubootStock = makePattern(512, 13);
  await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0x4000 1', name: 'uboota' }, async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'rl') {
      await writeFile(args[3], ubootStock);
      return ok();
    }
    return failRes();
  });
  const failCopyA = await runBenchFlash(
    sessionDir,
    { transport: 'rockusb', target: '0x4000 1', image: ubootImg, allowUbootA: true, confirm: true },
    async (_bin, args) => {
      if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
      if (args[0] === 'ppt') return ok(SAMPLE_PPT);
      if (args[0] === 'rl') {
        await writeFile(args[3], ubootStock);
        return ok();
      }
      if (args[0] === 'wl') return ok(); // read-back returns old stock -> verify mismatch
      return failRes();
    },
  );
  assert.equal(failCopyA.ok, false);
  assert.match(failCopyA.entry.error, /--allow-uboot-a/);
});

test('H-1, H-2, H-3, M-1, M-2, M-3, M-4, L-2, L-5: overlapping stock origin, repeat partial flash tail, install timeout/guards, identifier patterns, fail-closed ls', async (t) => {
  const dir = await makeTemp(t);
  const sessionDir = join(dir, 'pass2-checks');
  await initSession(sessionDir, { device: 'Example Panel' });

  // H-1 + H-2: Flash 1024-byte image A, then backup overlapping 2048-byte range (must be post-write!), then flash 512-byte image B over image A (tail verified against image A, NOT stock!).
  const stock = makePattern(1024, 3);
  const imgA = makePattern(1024, 17);
  const imgB = makePattern(512, 29);
  const imgAFile = join(dir, 'a.bin');
  const imgBFile = join(dir, 'b.bin');
  await writeFile(imgAFile, imgA);
  await writeFile(imgBFile, imgB);
  let disk = Buffer.from(stock);
  const rkRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'ppt') return ok(SAMPLE_PPT);
    if (args[0] === 'rl') {
      const sectors = Number(args[2]);
      const out = sectors === 2 ? disk : Buffer.concat([disk, makePattern((sectors - 2) * 512, 41)]);
      await writeFile(args[3], out);
      return ok();
    }
    if (args[0] === 'wl') {
      const incoming = await readFile(args[2]);
      incoming.copy(disk, 0);
      return ok();
    }
    return failRes();
  };
  const bkp1 = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 2', name: 'boot' }, rkRunner);
  assert.equal(bkp1.backup.origin, 'stock');
  assert.equal((await runBenchFlash(sessionDir, { transport: 'rockusb', target: '0xc800 2', image: imgAFile, confirm: true }, rkRunner)).ok, true);
  // H-1: Overlapping wider range 0xc800 4 after flashing 0xc800 2 MUST be marked post-write!
  const overlapBkp = await runBenchBackup(sessionDir, { transport: 'rockusb', target: '0xc800 4', name: 'wide' }, rkRunner);
  assert.equal(overlapBkp.backup.origin, 'post-write');
  // H-2: Flash smaller 512-byte image B over 1024-byte image A -> untouched tail matches image A's second half!
  const smallOverA = await runBenchFlash(sessionDir, { transport: 'rockusb', target: '0xc800 2', image: imgBFile, confirm: true }, rkRunner);
  assert.equal(smallOverA.ok, true);
  assert.deepEqual(disk.subarray(0, 512), imgB);
  assert.deepEqual(disk.subarray(512, 1024), imgA.subarray(512, 1024));

  // M-1: Pattern-based identifier blocking catches vendor serial, MACs, cpuid, hostname, dumpsys iphonesubinfo.
  for (const cmd of [
    'getprop',
    'getprop ro.vendor.serialno',
    'getprop persist.sys.serialno',
    'getprop ro.boot.wifimacaddr',
    'getprop ro.boot.btmacaddr',
    'getprop ro.boot.cpuid',
    'getprop net.hostname',
    'dumpsys iphonesubinfo',
  ]) {
    await assert.rejects(
      runBenchStep(sessionDir, { transport: 'adb', commands: [cmd] }, async () => ok('0123456789ab')),
      /privacy rules/,
      cmd,
    );
  }

  // L-5: RockUSB/FEL raw `read` is refused clearly rather than misreported as timeout.
  await assert.rejects(
    runBenchStep(sessionDir, { transport: 'rockusb', commands: ['read 0x0 1'] }, async () => ok()),
    /only runs catalog steps/,
  );

  // L-2: Long 10-command bench step title is bounded so research() accepts the session cleanly.
  const manyCmds = Array.from({ length: 10 }, (_, i) => 'getprop ro.build.version.release');
  const longStep = await runBenchStep(sessionDir, { transport: 'adb', commands: manyCmds }, async (_bin, args) => {
    if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
    return ok('11\n');
  });
  assert.equal(longStep.ok, true);
  assert.ok(longStep.entry.title.length <= 160);
  assert.match(research([await readFile(join(sessionDir, 'session.json'), 'utf8')]), /# Example Panel bring-up/);

  // M-2 + H-3: disable-pkg requires set-home, cannot disable set-home pkg, and timeout preserves partial steps & undoCommands!
  const apk = join(dir, 'app.apk');
  await writeFile(apk, Buffer.from('PK\x03\x04apk'));
  await assert.rejects(
    runBenchInstall(sessionDir, { apk, disablePkgs: ['com.vendor.launcher'], confirm: true }, async () => ok()),
    /without --set-home/,
  );
  await assert.rejects(
    runBenchInstall(
      sessionDir,
      { apk, setHome: 'dev.glassworks.kiosk/.Main', disablePkgs: ['dev.glassworks.kiosk'], confirm: true },
      async () => ok(),
    ),
    /same package being set as HOME/,
  );
  let disableCount = 0;
  const partialInstall = await runBenchInstall(
    sessionDir,
    {
      apk,
      setHome: 'dev.glassworks.kiosk/.Main',
      disablePkgs: ['com.vendor.one', 'com.vendor.two'],
      confirm: true,
    },
    async (_bin, args) => {
      if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
      if (args[2] === 'install') return ok('Success\n');
      if (args[2] === 'shell' && args[3].startsWith('cmd package resolve-activity')) {
        return ok(disableCount === 0 ? 'dev.glassworks.kiosk/.Main\n' : 'dev.glassworks.kiosk/.Main\n');
      }
      if (args[2] === 'shell' && args[3].startsWith('cmd package set-home-activity')) return ok('Success\n');
      if (args[2] === 'shell' && args[3].startsWith('pm disable-user')) {
        disableCount += 1;
        if (disableCount === 1) return ok('Package com.vendor.one new state: disabled-user\n');
        throw Error('ADB timeout');
      }
      return ok();
    },
  );
  assert.equal(partialInstall.ok, false);
  assert.equal(partialInstall.entry.status, 'partial');
  assert.ok(partialInstall.entry.undoCommands.includes('adb shell pm enable com.vendor.one'));

  // M-3 & M-4: Executable ADB target refused; failed ls -ld (Permission denied) fails closed!
  const permFailRunner = async (_bin, args) => {
    if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
    if (args[2] === 'shell' && args[3].startsWith('ls -ld ')) return failRes('ls: Permission denied');
    return ok();
  };
  const permBkp = await runBenchBackup(sessionDir, { transport: 'adb', target: '/data/local/tmp/x', name: 'x' }, permFailRunner);
  assert.equal(permBkp.ok, false);
  assert.match(permBkp.entry.error, /refusing fail-open/);

  const execRunner = async (_bin, args) => {
    if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
    if (args[2] === 'shell' && args[3].startsWith('ls -ld ')) return ok('-rwxr-xr-x 1 root root 512 /data/local/tmp/run.sh\n');
    return ok();
  };
  const execBkp = await runBenchBackup(sessionDir, { transport: 'adb', target: '/data/local/tmp/run.sh', name: 'sh' }, execRunner);
  assert.equal(execBkp.ok, false);
  assert.match(execBkp.entry.error, /executable target/);

  // H6: Malformed gather-bench-v1 session rejected by research().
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

  // Low/nits: dangling symlink --out refused; directory pull cleaned up.
  const dangling = join(dir, 'dangling-link');
  await symlink(join(dir, 'does-not-exist'), dangling);
  await assert.rejects(runBenchPull(sessionDir, { path: '/system/build.prop', out: dangling }, async () => ok()), /already exists/);
  const dirOut = join(dir, 'pulled-dir');
  const dirPull = await runBenchPull(sessionDir, { path: '/system/etc', out: dirOut }, async (_bin, args) => {
    if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
    if (args[2] === 'pull') {
      await mkdir(args[4], { recursive: true });
      await writeFile(join(args[4], 'child.txt'), 'hi');
      return ok();
    }
    return failRes();
  });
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

  const rk = await runBenchRamBoot(sessionDir, { transport: 'rockusb', image: img, confirm: true }, async (bin, args) => {
    assert.equal(bin, 'rkdeveloptool');
    if (args[0] === 'ld') return ok('DevNo=1\tVid=0x2207,Pid=0x330c\tMaskrom\n');
    if (args[0] === 'db') return ok('Downloading bootloader succeeded.\n');
    return failRes();
  });
  assert.equal(rk.ok, true);

  const fel = await runBenchRamBoot(sessionDir, { transport: 'fel', image: img, spl: true, confirm: true }, async (bin, args) => {
    assert.equal(bin, 'sunxi-fel');
    if (args[0] === '-l') return ok('USB device 001:002   Allwinner A133    12345678:12345678:12345678:12345678\n');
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
  const combined = research([await readFile(join(sessionDir, 'session.json'), 'utf8')]);
  assert.match(combined, /Studio Mirror 1.1 bring-up/);
  assert.match(combined, /RAM boot via fastboot/);
});

test('H-A, M-A, M-B, M-C & L-A..L-F: ADB chmod on flash + executable restore, scoped recovery gate, fail-closed GPT rows, per-step install flush', async (t) => {
  const dir = await makeTemp(t);

  // H-A + L-B: ADB flash applies backup.remoteMode; restore can overwrite an executable regular file; failed chmod fails restore.
  const adbDir = join(dir, 'adb-mode');
  await initSession(adbDir, { device: 'Example Panel' });
  const stockCfg = makePattern(512, 5);
  const newCfg = join(dir, 'exec-mode.cfg');
  await writeFile(newCfg, makePattern(512, 7));
  let remoteBuf = Buffer.from(stockCfg);
  let remoteLs = '-rw-r--r-- 1 root root 512 /data/local/tmp/cfg\n';
  let failChmod = false;
  const chmodCalls = [];
  const adbRunner = async (_bin, args) => {
    if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
    if (args[2] === 'shell' && args[3].startsWith('ls -ld ')) return ok(remoteLs);
    if (args[2] === 'shell' && args[3].startsWith('chmod ')) {
      chmodCalls.push(args[3]);
      if (failChmod) return failRes('chmod: Operation not permitted');
      remoteLs = '-rw-r--r-- 1 root root 512 /data/local/tmp/cfg\n';
      return ok('');
    }
    if (args[2] === 'pull') {
      await writeFile(args[4], remoteBuf);
      return ok();
    }
    if (args[2] === 'push') {
      remoteBuf = await readFile(args[3]);
      remoteLs = '-rwxrwxrwx 1 root root 512 /data/local/tmp/cfg\n';
      return ok();
    }
    return failRes();
  };
  const cfgBkp = await runBenchBackup(adbDir, { transport: 'adb', target: '/data/local/tmp/cfg', name: 'cfg' }, adbRunner);
  assert.equal(cfgBkp.ok, true);
  const cfgFlash = await runBenchFlash(adbDir, { transport: 'adb', target: '/data/local/tmp/cfg', image: newCfg, confirm: true }, adbRunner);
  assert.equal(cfgFlash.ok, true);
  assert.equal(chmodCalls[0], 'chmod 0644 /data/local/tmp/cfg');

  // Even if remote file somehow became executable (0777), restore succeeds and re-applies 0644.
  remoteLs = '-rwxrwxrwx 1 root root 512 /data/local/tmp/cfg\n';
  const cfgUndo = await runBenchRestore(adbDir, { backupId: cfgBkp.backup.id, confirm: true }, adbRunner);
  assert.equal(cfgUndo.ok, true);
  assert.equal(remoteLs.startsWith('-rw-r--r--'), true);

  // L-B: Failed chmod makes restore fail instead of reporting ok.
  failChmod = true;
  const badChmod = await runBenchRestore(adbDir, { backupId: cfgBkp.backup.id, confirm: true }, adbRunner);
  assert.equal(badChmod.ok, false);

  // M-A: After a torn flash AND a subsequent verified restore, attaching a DIFFERENT panel refuses restore without --force-restore!
  // Also an `unchanged` failed write does NOT turn off the wrong-panel check!
  const maDir = join(dir, 'ma-check');
  await initSession(maDir, { device: 'Example Panel' });
  const stockBoot = makePattern(1024, 3);
  const imgBoot = join(dir, 'b.bin');
  await writeFile(imgBoot, makePattern(1024, 11));
  let disk = Buffer.from(stockBoot);
  let tearWrite = false;
  let failWithoutChange = false;
  const rkRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'ppt') return ok(SAMPLE_PPT);
    if (args[0] === 'rl') {
      await writeFile(args[3], disk);
      return ok();
    }
    if (args[0] === 'wl') {
      if (failWithoutChange) return failRes('immediate USB error');
      const incoming = await readFile(args[2]);
      if (tearWrite) {
        incoming.subarray(0, 128).copy(disk, 0);
        return failRes('mid-write error');
      }
      incoming.copy(disk, 0);
      return ok();
    }
    return failRes();
  };
  const maBkp = await runBenchBackup(maDir, { transport: 'rockusb', target: '0xc800 2', name: 'boot' }, rkRunner);
  tearWrite = true;
  assert.equal((await runBenchFlash(maDir, { transport: 'rockusb', target: '0xc800 2', image: imgBoot, confirm: true }, rkRunner)).ok, false);
  tearWrite = false;
  assert.equal((await runBenchRestore(maDir, { backupId: maBkp.backup.id, confirm: true }, rkRunner)).ok, true);
  // Now attach a DIFFERENT panel -> must refuse without --force-restore!
  disk = makePattern(1024, 91);
  await assert.rejects(runBenchRestore(maDir, { backupId: maBkp.backup.id, confirm: true }, rkRunner), /--force-restore/);

  // Also test `unchanged` failed write does NOT unlock wrong-panel restore.
  disk = Buffer.from(stockBoot);
  failWithoutChange = true;
  const unchangedFail = await runBenchFlash(maDir, { transport: 'rockusb', target: '0xc800 2', image: imgBoot, confirm: true }, rkRunner);
  assert.equal(unchangedFail.entry.storageState, 'unchanged');
  failWithoutChange = false;
  disk = makePattern(1024, 92);
  await assert.rejects(runBenchRestore(maDir, { backupId: maBkp.backup.id, confirm: true }, rkRunner), /--force-restore/);

  // M-B: Unparseable numbered row in rkdeveloptool ppt fails closed instead of extending previous partition.
  const badPptRunner = async (_bin, args) => {
    if (args[0] === 'ld') return ok('DevNo=1\tLoader\n');
    if (args[0] === 'ppt') return ok('00  0000c800  boot\n01  0000c802  vendor data\n');
    if (args[0] === 'rl') {
      await writeFile(args[3], makePattern(1024, 5));
      return ok();
    }
    return ok();
  };
  const mbDir = join(dir, 'mb-check');
  await initSession(mbDir, { device: 'Example Panel' });
  await runBenchBackup(mbDir, { transport: 'rockusb', target: '0xc800 2', name: 'boot' }, badPptRunner);
  await assert.rejects(
    runBenchFlash(mbDir, { transport: 'rockusb', target: '0xc800 2', image: imgBoot, confirm: true }, badPptRunner),
    /Could not parse a numbered row/,
  );

  // M-C + L-E + L-F: Install flushes session.json after EVERY step (with undo recorded BEFORE running), skips ResolverActivity, and leaves no started entry if ADB is missing.
  const mcDir = join(dir, 'mc-check');
  await initSession(mcDir, { device: 'Example Panel' });
  const apk = join(dir, 'a.apk');
  await writeFile(apk, Buffer.from('PK\x03\x04apk'));
  // L-F: missing ADB leaves 0 entries!
  await assert.rejects(
    runBenchInstall(mcDir, { apk, confirm: true }, async () => ok('List of devices attached\n')),
    /No single authorized ADB device/,
  );
  assert.equal((await loadSession(mcDir)).entries.length, 0);

  let midSessionUndo = [];
  const mcRes = await runBenchInstall(
    mcDir,
    {
      apk,
      deviceOwner: 'dev.glassworks.kiosk/.Admin',
      setHome: 'dev.glassworks.kiosk/.Main',
      disablePkgs: ['com.vendor.a', 'com.vendor.b'],
      confirm: true,
    },
    async (_bin, args) => {
      if (args[0] === 'devices') return ok('List of devices attached\nD1 device usb:1-1 transport_id:1\n');
      if (args[2] === 'install') return ok('Success\n');
      if (args[2] === 'shell' && args[3].startsWith('dpm set-device-owner')) return ok('Success\n');
      if (args[2] === 'shell' && args[3].startsWith('cmd package set-home-activity')) return ok('Success\n');
      if (args[2] === 'shell' && args[3].startsWith('cmd package resolve-activity')) {
        // First call returns ResolverActivity (L-E: must NOT become undo command), second returns confirmed HOME.
        const currentEntries = (await loadSession(mcDir)).entries[0].results.length;
        return ok(currentEntries === 0 ? 'android/com.android.internal.app.ResolverActivity\n' : 'dev.glassworks.kiosk/.Main\n');
      }
      if (args[2] === 'shell' && args[3] === 'pm disable-user --user 0 com.vendor.a') {
        return ok('Package com.vendor.a new state: disabled-user\n');
      }
      if (args[2] === 'shell' && args[3] === 'pm disable-user --user 0 com.vendor.b') {
        // Snapshot session.json ON DISK BEFORE this step returns -> must ALREADY contain undo for dpm, com.vendor.a, AND com.vendor.b!
        midSessionUndo = (await loadSession(mcDir)).entries[0].undoCommands ?? [];
        throw Error('timeout');
      }
      return ok();
    },
  );
  assert.equal(mcRes.ok, false);
  assert.deepEqual(midSessionUndo, [
    'adb shell pm enable com.vendor.a',
    'adb shell pm enable com.vendor.b',
    'adb shell dpm remove-active-admin dev.glassworks.kiosk/.Admin',
  ]);
  assert.ok(!midSessionUndo.some((c) => c.includes('ResolverActivity')));

  // L-A: Extra identifier patterns blocked.
  for (const cmd of [
    'getprop ro.boot.sn',
    'getprop persist.sys.sn',
    'getprop persist.service.bdroid.bdaddr',
    'getprop ro.boot.mac_address',
    'getprop ro.boot.ethaddr',
    'settings get secure bluetooth_address',
  ]) {
    await assert.rejects(runBenchStep(mcDir, { transport: 'adb', commands: [cmd] }, async () => ok('VAL')), /privacy rules/, cmd);
  }
});
