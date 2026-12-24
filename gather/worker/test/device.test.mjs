import test from 'node:test';
import assert from 'node:assert/strict';
import { benchMode, deviceMessage, deviceView, transferScope } from '../src/device.mjs';

const steps = [
  ['adb', 'getprop sys.boot_completed'],
  ['fastboot', 'getvar product'],
  ['serial', 'version'],
  ['fel', 'version'],
  ['rockusb', 'info'],
];
function setup(env = {}) {
  const room = { joined: true, frame: { id: 'aqara-s1-plus' }, keys: { maintainer: 'maintainer' }, creator: 'tester' };
  const events = [],
    reasons = [];
  const rpc = (action, body = {}, role = 'owner') =>
    deviceMessage(
      room,
      role,
      'tab',
      { action, body },
      {
        head: async (object) => {
          const file = room.files?.find((f) => f.object === object);
          return file && { size: file.size, checksums: { toJSON: () => ({ sha256: file.storedSha ?? file.sha }) } };
        },
      },
      (_, type, fields) => events.push({ type, ...fields }),
      benchMode(env),
      (reason) => reasons.push(reason),
    );
  const propose = (transport, cmd, impact = 'read-only', role = 'maintainer') =>
    rpc(
      'propose',
      { title: 'Panel check', explanation: 'Check communication', transport, commands: [cmd], impact },
      role,
    );
  return { room, rpc, events, propose, reasons };
}
test('hosted control switches across all transports, requiring a new connection and a fresh claim', async () => {
  const { room, rpc, events, propose } = setup();
  await rpc('attach');
  for (const [transport, cmd] of steps) {
    assert.ok(await propose(transport, cmd));
    const id = room.device.proposal.id;
    const claim = { id, decision: 'running' };
    assert.equal(await rpc('decision', claim), false);
    assert.ok(await rpc('telemetry', { transports: { [transport]: true } }));
    assert.equal(room.device.autoUntil, 0);
    assert.ok(await rpc('decision', claim));
    assert.equal(await rpc('decision', claim), false);
    assert.ok(await rpc('decision', { id, decision: 'completed', output: 'test' }));
    assert.ok(await rpc('auto', { enabled: true }));
  }
  assert.equal(events.filter((e) => e.type === 'result').length, 5);
});
test('BENCH_MODE=diagnostics rejects shell composition, mislabeled writes, staging and state changes at proposal and claim', async () => {
  const { room, rpc, propose } = setup({ BENCH_MODE: 'diagnostics' });
  await rpc('attach');
  assert.equal(transferScope(room, 'maintainer', 'tester', 'stage', 'diagnostics'), null);
  for (const role of ['agent', 'maintainer']) {
    for (const [transport, cmd, impact] of [
      ['adb', 'getprop sys.boot_completed; echo test'],
      ['adb', 'reboot:bootloader', 'ram-only'],
      ['adb', 'pull-blob /data/private'],
      ['fastboot', 'oem run help'],
      ['fastboot', 'flash-blob boot test', 'write'],
      ['rockusb', 'reset', 'ram-only'],
      ['serial', 'version && help'],
      ['fel', 'version', 'write'],
      ['rockusb', 'read-blob 0 131073'],
    ])
      assert.equal(await propose(transport, cmd, impact, role), false);
  }
  await rpc('telemetry', { transports: { adb: true } });
  assert.ok(await propose(...steps[0]));
  const p = room.device.proposal;
  p.commands = ['unexpected command'];
  assert.equal(await rpc('decision', { id: p.id, decision: 'running' }), false);
  assert.ok(await rpc('decision', { id: p.id, decision: 'rejected' }));
  room.frame.id = 'generic-android';
  assert.equal(await propose('fastboot', 'read-blob boot'), false);
  assert.ok(await propose('adb', 'pull-blob /dev/block/by-name/boot'));
  assert.ok(room.device.proposal.binaryRead);
});

for (const role of ['maintainer', 'agent']) {
  test(
    'hosted ' + role + ' can run reviewed steps across all five transports without expanding the probe grant',
    async () => {
      const { room, rpc, propose } = setup();
      await rpc('attach');
      for (const [transport, commands] of [
        [
          'serial',
          [
            '\x03',
            'mmc dev 2',
            'mmc read 41000000 200 8',
            'fdt header',
            'printenv',
            'setenv bootargs test',
            'booti 41000000 - 42000000',
          ],
        ],
        ['serial', ['boota', 'run bootcmd', 'reset']],
        ['adb', ['pm list packages', 'dumpsys display', 'getprop sys.boot_completed; echo test']],
        ['adb', ['reboot:bootloader']],
        ['fastboot', ['getvar product', 'oem run help']],
        ['fel', ['read 20000 32']],
        ['rockusb', ['read 0 1', 'reset']],
      ]) {
        await rpc('telemetry', { transports: { [transport]: true } });
        await rpc('auto', { enabled: true });
        assert.ok(
          await rpc(
            'propose',
            {
              title: 'Review',
              explanation: 'Inspect device state',
              transport,
              commands,
              impact: 'ram-only',
              paceMs: 8,
              waitPrompt: '=>',
              timeoutMs: 5000,
            },
            role,
          ),
        );
        const { id, paceMs, waitPrompt } = room.device.proposal;
        assert.equal(paceMs, 8);
        assert.equal(waitPrompt, '=>');
        const claim = { id, decision: 'running' };
        assert.equal(await rpc('decision', claim, role), false);
        assert.equal(await rpc('decision', { ...claim, automatic: true }), false);
        assert.ok(await rpc('decision', claim));
        assert.ok(await rpc('decision', { id, decision: 'completed' }));
      }
      assert.equal(await propose('serial', 'mmc write 41000000 200 8', 'ram-only', role), false);
      assert.ok(await propose('serial', 'run bootcmd', 'read-only', role));
      assert.equal(room.device.proposal.impact, 'ram-only');
      await rpc('decision', { id: room.device.proposal.id, decision: 'rejected' });
      room.frame.id = 'generic-android';
      assert.equal(await propose('fastboot', 'read-blob boot', 'read-only', role), false);
    },
  );
  test(
    'hosted ' + role + ' needs an intact matching backup, same epoch and explicit owner consent for each write',
    async () => {
      const { room, rpc, propose } = setup();
      await rpc('attach');
      const file = { id: crypto.randomUUID(), object: 'stage', size: 10, sha: 'a'.repeat(64), staged: true };
      room.files = [file];
      for (const [transport, target] of [
        ['fastboot', 'boot'],
        ['adb', '/dev/block/by-name/boot'],
      ]) {
        await rpc('telemetry', { transports: { [transport]: true } });
        const cmd =
          transport === 'adb' ? 'push-blob ' + file.id + ' ' + target : 'flash-blob ' + target + ' ' + file.id;
        const write = () => propose(transport, cmd, 'write', role);
        assert.equal(await write(), false);
        const backup = {
          id: crypto.randomUUID(),
          object: transport,
          size: 12,
          sha: 'b'.repeat(64),
          backup: { connection: room.device.epoch, target, transport, verified: false },
        };
        room.files.push(backup);
        assert.equal(await write(), false);
        backup.backup.verified = true;
        backup.storedSha = 'c'.repeat(64);
        assert.equal(await write(), false);
        delete backup.storedSha;
        assert.ok(await write());
        const claim = { id: room.device.proposal.id, decision: 'running' };
        assert.equal(await rpc('decision', claim), false);
        claim.backupConfirmed = true;
        assert.equal(await rpc('decision', claim, role), false);
        assert.equal(await rpc('decision', { ...claim, automatic: true }), false);
        await rpc('telemetry', { transports: {} });
        await rpc('telemetry', { transports: { [transport]: true } });
        assert.equal(await rpc('decision', claim), false);
        await rpc('decision', { id: claim.id, decision: 'rejected' });
        assert.equal(await write(), false);
        backup.backup.connection = room.device.epoch;
        assert.ok(await write());
        claim.id = room.device.proposal.id;
        assert.ok(await rpc('decision', claim));
        assert.equal(await rpc('decision', claim), false);
        await rpc('decision', { id: claim.id, decision: 'completed' });
        assert.equal(await write(), false);
      }
    },
  );
}

test('RAM boots pin every staged digest and temporary pushes cannot name block devices or escape the directory', async () => {
  const { room, rpc, propose } = setup();
  await rpc('attach');
  room.files = ['a', 'b'].map((letter) => ({
    object: letter,
    id: crypto.randomUUID(),
    size: 8,
    staged: true,
    sha: letter.repeat(64),
  }));
  const [a, b] = room.files;
  for (const [transport, cmd] of [
    ['fastboot', 'stage-blob ' + a.id],
    ['fastboot', 'boot-blob ' + a.id],
    ['rockusb', 'boot-blob ' + a.id + ' ' + b.id],
    ['fel', 'boot-blob ' + a.id + ' ' + b.id],
    ['adb', 'push-blob ' + a.id + ' /data/local/tmp/test.apk'],
    ['adb', 'pm install /data/local/tmp/test.apk'],
  ]) {
    await rpc('telemetry', { transports: { [transport]: true } });
    assert.ok(await propose(transport, cmd, 'ram-only', 'agent'));
    const claim = { id: room.device.proposal.id, decision: 'running' };
    if (cmd.includes(a.id)) {
      assert.ok(room.device.proposal.commands[0].includes(a.sha));
      a.storedSha = b.sha;
      assert.equal(await rpc('decision', claim), false);
      delete a.storedSha;
    }
    assert.ok(await rpc('decision', claim));
    await rpc('decision', { id: claim.id, decision: 'completed' });
  }
  for (const target of ['/dev/block/by-name/boot', '/data/local/tmp/../boot', '/data/local/tmp/file; reboot'])
    assert.equal(await propose('adb', 'push-blob ' + a.id + ' ' + target, 'ram-only'), false);
});

async function connected(transport = 'serial') {
  const b = setup();
  b.room.keys.owner = 'owner';
  b.room.files = [];
  await b.rpc('attach');
  if (transport) await b.rpc('telemetry', { transports: { [transport]: true } });
  return b;
}
const batch = (b, transport, commands, impact = 'read-only') =>
  b.rpc('propose', { title: 'Review', explanation: 'Check the backup', transport, commands, impact }, 'agent');
function upload(room, id, size = 512) {
  const backup = transferScope(room, 'owner', null, id);
  assert.ok(backup);
  const sha = 'a'.repeat(64);
  room.files.push({ object: id, id, size, sha, backup });
  return { blob: { id, size, sha256: sha } };
}
test('telemetry accepts only coarse state and trouble, and drops stale state on release', async () => {
  const { room, rpc } = await connected();
  const transports = { serial: true };
  const trouble = { transport: 'fastboot', code: 'driver', os: 'win' };
  for (const board of [
    'unknown',
    'autoboot',
    'uboot',
    'linux',
    'android',
    'recovery',
    'loader',
    'maskrom',
    'fel',
    'fastboot',
  ]) {
    assert.ok(await rpc('telemetry', { transports, board, trouble: { ...trouble, raw: 'private' } }));
    const view = deviceView(room, 'tab');
    assert.equal(view.board.state, board);
    assert.ok(view.board.at > 0);
    assert.deepEqual(view.trouble, trouble);
  }
  assert.equal(await rpc('telemetry', { transports, board: 'private' }), false);
  for (const field of Object.keys(trouble))
    assert.equal(await rpc('telemetry', { transports, trouble: { ...trouble, [field]: 'private' } }), false);
  await rpc('telemetry', { transports: {}, board: 'linux' });
  assert.equal(deviceView(room, 'tab').board.state, 'unknown');
});

test('one claim binds up to eight ordered backup uploads and preserves the verified prefix after failure', async () => {
  for (const [transport, command, target] of [
    ['fastboot', 'read-blob boot', 'boot'],
    ['adb', 'pull-blob /path', '/path'],
    ['rockusb', 'read-blob 0x10 1', '0x10 1'],
  ]) {
    const b = await connected(transport);
    const { room, rpc, events } = b;
    assert.equal(await batch(b, transport, Array(9).fill(command)), false);
    assert.equal(await batch(b, transport, [command, 'version']), false);
    assert.ok(await batch(b, transport, Array(8).fill(command)));
    const { id, readIds } = room.device.proposal;
    assert.equal(readIds[0], id);
    assert.equal(new Set(readIds).size, 8);
    assert.ok(await rpc('decision', { id, decision: 'running' }));
    assert.equal(transferScope(room, 'owner', null, readIds[1]), null);
    const results = readIds.slice(0, 3).map((i) => upload(room, i));
    assert.equal(room.files[0].backup.target, target);
    assert.equal(transferScope(room, 'owner', null, id), null);
    results[2].blob.sha256 = 'b'.repeat(64);
    assert.ok(await rpc('decision', { id, decision: 'error', results }));
    assert.deepEqual(
      room.files.map((f) => !!f.backup.verified),
      [true, true, false],
    );
    assert.match(events.at(-1).status, /3 of 8 failed/);
  }
});

test('literal MMC coverage uses U-Boot hex for raw scripts, typed decimal or 0x, and consumes every overlap at claim', async () => {
  const b = await connected();
  const { room, rpc, propose, reasons, events } = b;
  assert.ok(
    await batch(b, 'serial', [
      'read-blob mmc 2.1 16 1',
      'read-blob mmc 2.1 0x11 2 0x42000000',
      'read-blob mmc 2.1 16 1',
    ]),
  );
  const { id, readIds } = room.device.proposal;
  assert.ok(await rpc('decision', { id, decision: 'running' }));
  const results = readIds.map((id, i) => upload(room, id, i === 1 ? 1024 : 512));
  await rpc('decision', { id, decision: 'completed', results });
  assert.deepEqual(
    room.files.map((f) => f.backup.target),
    ['mmc 2.1 16 1', 'mmc 2.1 17 2', 'mmc 2.1 16 1'],
  );
  const invalid = [
    'mmc write 41000000 10 1',
    'mmc dev 2; mmc erase 10 1',
    'mmc dev 1 1; mmc erase 10 1',
    'mmc dev 2 1; mmc write 41000000 a 1',
    'mmc dev 2 1; mmc erase 10 4',
    'mmc dev 2 1; mmc erase ffffffff 2',
    'mmc dev 2 1; mmc write 41000000 10 1 && mmc erase 10 1',
    'mmc dev 2 1; run x; mmc erase 10 1',
    'mmc dev 2 1; mmc write 41000000 10 1; saveenv',
    'mmc dev 2 1; mmc erase 10 1 && mmc erase 20 1',
    'mmc dev 2 1; mmc erase 10 0',
    'mmc dev 2 1; mmc write ffffffff 10 2',
    'mmc dev 2 1; mmc write $addr 10 1',
    'mmc dev 2 1; mmc erase 10 10000000000000001',
    'mmc dev 2 1; mmc write 41000000 10 0x1junk',
  ];
  for (const cmd of invalid) assert.equal(await propose('serial', cmd, 'write'), false, cmd);
  assert.ok(await batch(b, 'serial', ['mmc dev 2 1', 'mmc write 41000000 10 2 && mmc erase 12 1'], 'write'));
  const step = room.device.proposal;
  assert.equal(step.backups.length, 2);
  assert.equal(await propose('serial', 'version'), false);
  assert.equal(reasons.at(-1), 'Another step is waiting.');
  const claim = { id: step.id, decision: 'running', backupConfirmed: true };
  assert.equal(await rpc('decision', { ...claim, backupConfirmed: false }), false);
  assert.ok(await rpc('decision', claim));
  assert.equal(await rpc('decision', claim), false);
  assert.ok(room.files.every((f) => !f.backup.verified));
  await rpc('telemetry', { transports: { serial: true }, generation: 2 });
  await rpc('decision', { id: step.id, decision: 'completed' });
  assert.equal(events.at(-1).status, 'Unknown outcome');
});

test('protected settings, substitutions, shell tricks and unsafe ranges stay refused', async () => {
  const { room, propose, rpc, reasons } = await connected();
  for (const cmd of [
    'mmc bootbus 2',
    'mmc  partconf 0',
    'mmc rst-function 1',
    'mmc hwpartition',
    'mmc rpmb read',
    'mmc dev 2 3',
    'fuse prog 1',
    'FUSE  read 1',
    'mmc w 10 10 10',
    'mmc  WrIte 1 1 1',
    'saveenv',
    'env save',
    'env   erase',
    'fatwrite mmc',
    'mmc\twrite 0 1 1',
    'mmc wr""ite 0 1 1',
    'mmc $op 0 1 1',
    'mmc dev 0; mmc erase 1 1',
    'read-blob mmc 2.3 0 1',
    'read-blob mmc 2 0 2049',
    'read-blob mmc 2 0xffffffff 2',
    'read-blob mmc 2 1 1 ffffff00',
    'read-blob mmc 2 -1 1',
  ]) {
    for (const impact of ['write', 'ram-only', 'read-only'])
      assert.equal(await propose('serial', cmd, impact), false, cmd);
  }
  assert.equal(await propose('fastboot', 'oem run mmc partconf 1', 'ram-only'), false);
  assert.equal(await propose('adb', 'pull-blob /dev/block/mmcblk0rpmb'), false);
  assert.equal(await propose('serial', 'flash-blob mmc 2 1 private', 'write'), false);
  assert.equal(reasons.at(-1), 'Staged file not found.');
  const staged = { object: 'stage', staged: true, id: crypto.randomUUID(), sha: 'a'.repeat(64) };
  room.files.push(staged);
  room.files.push({
    object: 'backup',
    size: 65536,
    id: crypto.randomUUID(),
    sha: 'b'.repeat(64),
    backup: { connection: room.device.epoch, transport: 'serial', verified: true, target: 'mmc 2.0 0 128' },
  });
  for (const size of [0, 511, 513, 66048, 65536]) {
    staged.size = size;
    assert.equal(await propose('serial', 'flash-blob mmc 2 0 ' + staged.id, 'write'), size === 65536);
  }
  await rpc('decision', { id: room.device.proposal.id, decision: 'rejected' });
  assert.ok(await propose('serial', 'run bootcmd'));
  assert.ok(room.device.proposal.unknownEffect);
});

test('armed consent is specific, disconnected, expiring, owner-only and consumed exactly once', async () => {
  for (const change of ['none', 'expired', 'command', 'canceled', 'release']) {
    const { room, propose, rpc } = await connected(null);
    assert.ok(await propose('adb', 'getprop sys.boot_completed'));
    const p = room.device.proposal;
    const arm = { id: p.id, enabled: true };
    assert.equal(await rpc('arm', arm, 'agent'), false);
    assert.ok(await rpc('arm', arm));
    assert.equal(await rpc('arm', arm), false);
    assert.ok(deviceView(room, 'tab').proposal.armedUntil > Date.now());
    if (change === 'expired') p.armedUntil = 1;
    if (change === 'command') p.commands = ['uptime'];
    if (change === 'canceled') await rpc('arm', { id: p.id, enabled: false });
    if (change === 'release') {
      await rpc('telemetry', { transports: { adb: true } });
      await rpc('telemetry', { transports: {} });
    }
    await rpc('telemetry', { transports: { adb: true } });
    const claim = { id: p.id, decision: 'running', armed: true };
    assert.equal(await rpc('decision', claim), change === 'none');
    assert.equal(await rpc('decision', claim), false);
  }
  const { room, rpc, propose } = await connected(null);
  for (const [cmd, impact] of [
    ['run x', 'ram-only'],
    ['save-blob mmc 0 1 1', 'read-only'],
  ]) {
    assert.ok(await propose('serial', cmd, impact));
    const { id } = room.device.proposal;
    assert.equal(await rpc('arm', { id, enabled: true }), false);
    await rpc('decision', { id, decision: 'rejected' });
  }
});

test('a multi-GiB local save has no upload scope and cannot authorize a write', async () => {
  const { room, events, rpc, propose } = await connected('rockusb');
  assert.ok(await propose('rockusb', 'save-blob 0 15000000'));
  const { id } = room.device.proposal;
  assert.ok(await rpc('decision', { id, decision: 'running' }));
  assert.equal(transferScope(room, 'owner', null, id), null);
  const saved = { target: '0 15000000', size: 15000000 * 512, sha256: 'a'.repeat(64) };
  await rpc('decision', {
    id,
    decision: 'completed',
    results: [{ saved: { ...saved, raw: 'private' } }],
    output: 'private',
  });
  assert.deepEqual(events.at(-1).saved, saved);
  assert.doesNotMatch(JSON.stringify(events), /private/);
  assert.equal(room.files.length, 0);
});

test('only commands that can do nothing but read are presented as read only', async () => {
  const { readsOnly } = await import('../../../tools/remote-bench/device-policy.mjs');
  const { steps } = await import('../public/steps.mjs');
  // Every ready-made read must keep its promise, or the owner sees a scarier card than we meant.
  for (const s of steps.filter((s) => s.impact === 'read-only'))
    assert.ok(
      readsOnly(s.transport, s.commands) || s.commands.every((c) => /^(?:read-blob|screencap-blob)/.test(c)),
      s.id,
    );
  for (const s of steps.filter((s) => s.impact !== 'read-only'))
    assert.equal(readsOnly(s.transport, s.commands), false, s.id);
  for (const [transport, command] of [
    ['adb', 'getprop; reboot'],
    ['adb', 'getprop ro.a && rm -rf /data'],
    ['adb', 'getprop $(reboot)'],
    ['adb', 'getprop `reboot`'],
    ['adb', 'getprop ro.a\nreboot'],
    ['adb', 'ls /data > /data/x'],
    ['adb', 'ls /a/../b'],
    ['adb', 'mount -o remount,rw /'],
    ['adb', 'id root|sh'],
    ['adb', 'cat /dev/block/mmcblk0'],
    ['adb', 'dumpsys battery set level 5'],
    ['adb', 'dmesg -c'],
    ['adb', 'logcat -c'],
    ['adb', 'settings put global adb_enabled 0'],
    ['adb', 'wm size reset'],
    ['adb', 'pm list packages; pm uninstall a'],
    ['serial', 'printenv; saveenv'],
    ['serial', 'mmc part; mmc erase 0 1'],
    ['serial', 'mw.b 0 0 1'],
    ['serial', 'run bootcmd'],
    ['fastboot', 'getvar product; erase boot'],
    ['fastboot', 'oem unlock'],
    ['rockusb', 'write 0 1'],
    ['constructor', 'version'],
  ])
    assert.equal(readsOnly(transport, [command]), false, command);
  assert.equal(readsOnly('adb', []), false);
  assert.equal(readsOnly('adb', ['id', 'reboot']), false);
});

test('a write cannot hide in a variable, and Wi-Fi names, tokens and IPv6 stay out of shared text', async () => {
  const { prohibited } = await import('../../../tools/remote-bench/device-policy.mjs');
  const { redact } = await import('../../../tools/remote-bench/policy.mjs');
  for (const [transport, commands] of [
    ['serial', ['setenv x mmc wri 40000000 0 10', 'run x']],
    ['serial', ['setenv x mmc era 0 10']],
    ['serial', ['env set x mmc write 40000000 0 10; run x']],
    ['serial', ['setenv x version', 'run other x']],
    ['fastboot', ['oem run setenv x mmc wri 40000000 0 10', 'oem run run x']],
    ['serial', ['setenv x sunxi_flash write 40000000 boot']],
    ['serial', ['setenv x env sa']],
    ['serial', ['setenv x savee']],
    ['serial', ['setenv x fatwr mmc 0 40000000 a 10']],
    ['serial', ['setenv x nand scrub.chip']],
    ['serial', ['setenv x a=1 mmc wri 40000000 0 10']],
    ['serial', ['setenv x setenv y savee']],
    ['serial', ['setenv -f x savee']],
    ['serial', ['setenv a/b version', 'run a/b']],
    ['serial', ['setenv bootcmd run distro_bootcmd', 'boot']],
  ])
    assert.equal(prohibited(transport, commands), true, commands.join('; '));
  for (const commands of [
    ['setenv bootargs console=ttyS0,115200 root=/dev/mmcblk0p2 rootwait', 'booti 40080000 - 43000000'],
    ['mmc read 40080000 8000 10000', 'run bootcmd'],
    ['setenv loadaddr 40080000'],
    [
      'setenv bootargs console=ttyS0 root=/dev/mmcblk0p2 earlycon=uart8250,mmio32,0xfe660000',
      'booti 40080000 - 43000000',
    ],
    ['setenv bootargs console=ttyS0 rootwait rw earlyprintk'],
    ['setenv boot_targets mmc1 usb ethernet'],
    ['setenv stdout serial'],
    ['setenv bootdelay 5'],
    ['setenv bootcmd run distro_bootcmd'],
    ['setenv x'],
  ])
    assert.equal(prohibited('serial', commands), false, commands.join('; '));
  // The shape of a Home Assistant token, built here so nothing in the repo looks like one.
  const jwt = ['{"alg":"HS256"}', '{"iss":"example"}', 'signature-example']
    .map((part) => Buffer.from(part).toString('base64url'))
    .join('.');
  for (const [line, secret] of [
    ["wlan0: Trying to associate with SSID 'ExampleNet'", 'ExampleNet'],
    ['CTRL-EVENT-SSID-TEMP-DISABLED id=0 ssid="ExampleNet"', 'ExampleNet'],
    ['inet6 fe80::0211:22ff:fe33:4455/64 scope link', '4455'],
    ['inet6 2001:db8:1:2:0211:22ff:fe33:4455/64 scope global', '4455'],
    ['connecting with ' + jwt, jwt.split('.')[1]],
    ['wpa_passphrase: examplepass', 'examplepass'],
    ['sent Bearer abcdefgh.ijkl', 'abcdefgh'],
    ['Extended PAN ID: 1122334455667788', '1122334455667788'],
    ['extpanid 1122334455667788', '1122334455667788'],
    ['mac 001122334455', '001122334455'],
    ["SSID 'O'Brien Family' found", 'Brien'],
    ['Connecting to SSID ExampleNet', 'ExampleNet'],
    ['inet6 addr:fe80::211:22ff:fe33:4455/64', '4455'],
    ['ip:2001:db8:1:2:211:22ff:fe33:4455 ok', '4455'],
  ])
    assert.ok(!redact(line).includes(secret), redact(line));
  for (const line of [
    '12-24 01:02:03.456  1234  5678 I ActivityManager: Start proc 99:com.example/u0a1',
    'mmc0 at addr 0x4000 0x2000 [    1.234567] a::b c::operator()',
    '40000000: 27 05 19 56 aa bb cc dd ee ff 00 11 22 33 44 55  ..V',
    'The SSID is hidden on purpose',
  ])
    assert.equal(redact(line), line);
});

test('filtering stays fast on long and hostile lines', async () => {
  const { redact } = await import('../../../tools/remote-bench/policy.mjs');
  const n = 200000;
  for (const line of [
    'ssid' + ' '.repeat(n),
    'SSID ' + "'".repeat(n),
    'eyJ-'.repeat(n / 4),
    'eyJaaaaaaaaa.'.repeat(n / 13),
    ':'.repeat(n),
    'a:'.repeat(n / 2),
    'fe80::'.repeat(n / 6),
    'network key '.repeat(n / 12),
    'Bearer '.repeat(n / 7),
    'serial'.repeat(n / 6),
    'x'.repeat(n),
  ]) {
    const start = performance.now();
    redact(line);
    const took = performance.now() - start;
    assert.ok(took < 400, line.slice(0, 12) + ' took ' + Math.round(took) + ' ms');
  }
});

test('one partition backed up under two names cannot be written twice on the old copy', async () => {
  const room = { joined: true, frame: { id: 'aqara-s1-plus' }, keys: {}, files: [] };
  const bucket = {
    head: async (object) => {
      const f = room.files.find((x) => x.object === object);
      return f && { size: f.size, checksums: { toJSON: () => ({ sha256: f.sha }) } };
    },
  };
  const go = (action, body, role = 'owner') => deviceMessage(room, role, 'tab', { action, body }, bucket, () => {});
  await go('attach', {});
  await go('telemetry', { transports: { adb: true }, generation: 1 });
  const backup = (target) => ({
    id: crypto.randomUUID(),
    object: target,
    size: 10,
    sha: 'b'.repeat(64),
    backup: { verified: true, connection: room.device.epoch, transport: 'adb', target },
  });
  const id = crypto.randomUUID();
  const paths = ['/dev/block/by-name/boot', '/dev/block/mmcblk0p5'];
  room.files.push({ id, object: 'x', size: 10, sha: 'a'.repeat(64), staged: true }, ...paths.map(backup));
  const write = (path) => ({
    title: 'Write',
    explanation: 'Write the boot image',
    transport: 'adb',
    impact: 'write',
    commands: ['push-blob ' + id + ' ' + path],
  });
  for (const path of ['//dev/block/by-name/boot', '/./dev/x', '/dev/../dev/x', '/proc/self/root/dev/x', '/dev/x/']) {
    room.files.push(backup(path));
    assert.equal(await go('propose', write(path), 'maintainer'), false, path);
  }
  assert.equal(await go('propose', write(paths[0]), 'maintainer'), true);
  const p = room.device.proposal;
  assert.equal(await go('decision', { id: p.id, decision: 'running', backupConfirmed: true }), true);
  assert.equal(await go('decision', { id: p.id, decision: 'completed', results: [{}] }), true);
  // The same result again is a lost confirmation, not a new outcome.
  assert.equal(await go('decision', { id: p.id, decision: 'completed', results: [{}] }), true);
  assert.equal(await go('decision', { id: p.id, decision: 'running', backupConfirmed: true }), false);
  assert.equal(await go('propose', write(paths[1]), 'maintainer'), false);
});
