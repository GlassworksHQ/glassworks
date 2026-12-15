import test from 'node:test';
import assert from 'node:assert/strict';
import { benchMode, deviceMessage, transferScope } from '../src/device.mjs';

const steps = [
  ['adb', 'getprop sys.boot_completed'],
  ['fastboot', 'getvar product'],
  ['serial', 'version'],
  ['fel', 'version'],
  ['rockusb', 'info'],
];
function setup(env = {}) {
  const room = { joined: true, frame: { id: 'aqara-s1-plus' }, keys: { maintainer: 'maintainer' }, creator: 'tester' };
  const events = [];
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
    );
  const propose = (transport, cmd, impact = 'read-only', role = 'maintainer') =>
    rpc(
      'propose',
      { title: 'Panel check', explanation: 'Check communication', transport, commands: [cmd], impact },
      role,
    );
  return { room, rpc, events, propose };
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
