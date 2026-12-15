import test from 'node:test';
import assert from 'node:assert/strict';
import { deviceMessage, transferScope } from '../src/device.mjs';

const steps = [
  ['adb', 'getprop sys.boot_completed'],
  ['fastboot', 'getvar product'],
  ['serial', 'version'],
  ['fel', 'version'],
  ['rockusb', 'info'],
];
function setup() {
  const room = { joined: true, frame: { id: 'aqara-s1-plus' }, keys: { maintainer: 'maintainer' }, creator: 'tester' };
  const events = [];
  const rpc = (action, body = {}, role = 'owner') =>
    deviceMessage(room, role, 'tab', { action, body }, {}, (_, type, fields) => events.push({ type, ...fields }));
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
test('hosted mode rejects shell composition, mislabeled writes, staging and state changes at proposal and claim', async () => {
  const { room, rpc, propose } = setup();
  await rpc('attach');
  assert.equal(transferScope(room, 'maintainer', 'tester', 'stage'), null);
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
