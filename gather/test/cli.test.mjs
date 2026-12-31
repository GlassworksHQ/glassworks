import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtemp, writeFile, readFile, stat, rm, link, symlink } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { script, scriptFile, makeScript, profiles, scriptSchema, fromFragment } from '../checks/new-device.mjs';
import { readScript, readEvidence, evidenceFile, reviewEvidence, confidence } from '../checks/evidence.mjs';
import { validateScripts } from '../checks/frames.mjs';
import { loadCheck } from '../cli/files.mjs';
import { collect } from '../cli/transports.mjs';
import { clean } from '../cli/research.mjs';
import { askMissing } from '../cli/questions.mjs';

const cli = fileURLToPath(new URL('../cli.mjs', import.meta.url));
function call(args, input = '', status = 0) {
  // No test process gets access to the machine's native device tools.
  const result = spawnSync(process.execPath, [cli, ...args], {
    env: { ...process.env, PATH: '' },
    input,
    encoding: 'utf8',
    timeout: 8000,
  });
  assert.equal(result.status, status, result.stderr);
  assert.doesNotMatch(result.stdout + result.stderr, /sensitive-detail|private-output|hidden-directory/);
  if (!status) assert.equal(result.stderr, '');
  return result.stdout;
}
async function temp(t) {
  const dir = await mkdtemp(join(tmpdir(), 'gather-cli-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  return (name) => join(dir, name);
}
const ok = (stdout, stderr = '') => ({ ok: true, stdout, stderr });
const result = (rows) => Object.fromEntries(rows);

test('every MCP profile pins its steps and round trips through links, frame definitions and CLI JSON', async () => {
  for (const profile of Object.keys(profiles)) {
    const plan = makeScript('https://gather.glassworks.dev', { device: 'Example Panel', profile });
    assert.deepEqual(plan.cli, ['node', 'gather/cli.mjs', 'plan', plan.url]);
    validateScripts([plan.frameScript]);
    const loaded = await loadCheck(plan.url, {});
    const file = readScript(plan.script);
    assert.deepEqual(file.commands, plan.optionalAdb);
    assert.deepEqual(scriptFile(loaded), plan.script);
    assert.deepEqual(scriptFile(file), plan.script);
    assert.deepEqual(file.steps, profiles[profile].steps);
    assert.equal(file.modeSwitch, undefined);
    assert.ok(!JSON.stringify(plan.script).includes('getprop'));
  }
  const max = script({ steps: scriptSchema.steps.items.enum, device: 'A' + ' '.repeat(79), modeSwitch: 'fastboot' });
  assert.deepEqual(fromFragment(max.fragment).steps, max.steps);
  assert.throws(() => script({ profile: 'quick', steps: ['usb'] }));
  assert.throws(() => script({ profile: 'constructor' }));
  const plan = makeScript('http://127.0.0.1:8792', {
    profile: 'quick',
    device: 'Example Panel',
    modeSwitch: 'fastboot',
  });
  const cliPlan = call(['plan', plan.url]);
  assert.match(cliPlan, /separate owner approval/);
  assert.deepEqual(JSON.parse(call(['plan', plan.url, '--json'])), plan.script);
  assert.deepEqual(JSON.parse(call(['plan', '-', '--json'], JSON.stringify(plan.script))), plan.script);
});

test('frame selection uses this checkout, supports standalone profiles and rejects unknown names', async () => {
  for (const frame of [
    'shelly-wall-display-x1i',
    'shelly-wall-display-x2i',
    'sonoff-nspanel-pro-gen2',
    'sonoff-nspanel-pro-120',
    'dahua-vth5341g',
    'lululemon-mirror-1.1',
    'amazon-fire-tablet',
    'apolosign-calendar',
    'generic-android',
  ]) {
    assert.ok((await loadCheck(undefined, { frame })).steps.includes('model'));
    assert.deepEqual((await loadCheck('handback', { frame })).steps, profiles.handback.steps);
  }
  assert.deepEqual(
    (await loadCheck('Short Android connection', { frame: 'dahua-vth5341g' })).steps,
    profiles.quick.steps,
  );
  await assert.rejects(loadCheck('not a title', { frame: 'generic-android' }));
  await assert.rejects(loadCheck(undefined, { frame: '../bad' }));
});

test('a custom selection is portable, and terminal questions skip missing and prefilled answers', async () => {
  const plan = JSON.parse(call(['plan', '--steps', 'model,port,usage,usb', '--mode-switch', 'rockusb', '--json']));
  assert.deepEqual(plan.steps, ['model', 'port', 'usage', 'usb']);
  const check = readScript(plan);
  assert.equal(check.modeSwitch, 'rockusb');
  assert.deepEqual(check.questions, ['model', 'port', 'usage']);
  const inputs = ['1', ''];
  const answers = new Map([['model', 'Example Panel']]);
  await askMissing(check.questions, answers, async () => inputs.shift());
  assert.deepEqual(Object.fromEntries(answers), { model: 'Example Panel', port: 'USB-C' });
  await assert.rejects(askMissing(['port'], new Map(), async () => '99'));
  call(['run', 'quick', '--mode-switch', 'fastboot', '--via', 'adb'], '', 1);
  call(['plan', 'android', '--steps', 'usb'], '', 1);
});

test('planning is offline and scripts cannot supply executable input, a host path or tool arguments', () => {
  const plan = scriptFile(script({ profile: 'quick' }));
  for (const extra of [
    { commands: ['private-output'] },
    { profile: 'handback' },
    { device: 'bad\nname' },
    { steps: ['__proto__'] },
    { steps: ['adb-version', 'adb-version'] },
    { via: 'adb' },
    { version: 'future' },
    { out: 'hidden-directory' },
  ])
    assert.throws(() => readScript({ ...plan, ...extra }));
  for (const args of [
    ['run', 'quick'],
    ['plan', 'https://example.invalid/check?extra#new-device-v1/usb'],
    ['plan', 'new-device-v1/adb-version~fel'],
    ['run', 'quick', '--via', 'fastboot'],
    ['run', 'quick', '--via', 'adb', '--wait', '61'],
    ['run', 'intake', '--via', 'usb', '--usb-id', 'invalid'],
    ['run', 'android', '--answer', 'model=Example'],
    ['run', 'backup', '--answer', 'copy-proof=private-output'],
    ['run', 'backup', '--via', 'adb'],
    ['plan', 'handback', '--via', 'adb'],
    ['run', 'quick', '--capture', '-', '--via', 'adb'],
  ])
    call(args, '', 1);
  call(['plan', '-'], '{"sensitive-detail":true}', 1);
  call(['run', 'quick', '--capture', '-'], '[{"private-output":"x"}]', 1);
});

test('a short USB window keeps only the partial readings and never reconnects or reboots', async () => {
  const check = script({ profile: 'quick', modeSwitch: 'fastboot' });
  const calls = [];
  const rows = await collect(check, { via: 'adb', wait: 0 }, async (bin, args) => {
    assert.equal(bin, 'adb');
    calls.push(args);
    switch (calls.length) {
      case 1:
        return ok('device\n');
      case 2:
        return ok('List of devices attached\nprivate-output device usb:1-1 transport_id:5\n');
      case 3:
        return ok('1\n');
      case 4:
        return ok('11\n');
      case 5:
        throw Error('sensitive-detail');
      default:
        throw Error('unexpected');
    }
  });
  assert.equal(calls.length, 5);
  assert.deepEqual(
    calls.slice(2),
    check.commands.slice(0, 3).map((cmd) => ['-t', '5', 'shell', cmd]),
  );
  assert.equal(result(rows).Android, '11');
  assert.equal(result(rows)['Startup complete'], 'Yes');
  assert.equal(result(rows)['Android API'], 'Read unavailable');
  assert.equal(result(rows).Platform, 'Read unavailable');
  assert.doesNotMatch(JSON.stringify(rows), /sensitive-detail|private-output/);
  const review = reviewEvidence(JSON.stringify(evidenceFile(check, rows, 'CLI')), clean);
  assert.ok(review.missing.includes('Android API'));
  assert.ok(!review.missing.includes('Android'));
  assert.equal(review.observations.find((row) => row.key === 'Android').confidence, 'verified');
});

test('ambiguous targets, unexpected modes and missing tools stop before any protocol read', async () => {
  const wrong = [
    ['adb', 'private-output device usb:1 transport_id:1\nprivate-output device usb:2 transport_id:2'],
    ['fastboot', 'private-output fastboot usb:1\nprivate-output fastboot usb:2'],
    ['rockusb', 'DevNo=1,Maskrom'],
    ['fel', 'two\nentries'],
  ];
  for (const [via, output] of wrong) {
    const calls = [];
    const rows = await collect(
      script({ steps: via === 'adb' ? ['adb-started'] : [via] }),
      { via, wait: 0 },
      async (bin, args) => {
        calls.push([bin, args]);
        return ok(args.includes('get-state') ? 'device' : output);
      },
    );
    assert.equal(calls.length, via === 'adb' ? 2 : 1, via);
    assert.equal(confidence('CLI', rows[0]), 'untested');
  }
  const missing = JSON.parse(call(['run', 'quick', '--via', 'adb', '--json'], '', 2));
  assert.deepEqual(missing.rows, [['ADB', 'Read unavailable']]);
});

test('recovery readers use only reviewed operations and expose no raw USB or storage details', async () => {
  const cases = [
    [
      'fastboot',
      ['private-output fastboot usb:1-1', 'version: 0.4', 'slot-count: 2'],
      ['devices -l', 'getvar version', 'getvar slot-count'],
      { 'Fastboot protocol': '0.4', 'Fastboot slots': '2' },
    ],
    [
      'rockusb',
      ['DevNo=1,Vid=0x2207,Loader', 'Chip Info: 36 32 33 33 private-output', 'Flash Size: 8192 MB'],
      ['ld', 'rci', 'rfi'],
      { 'Rockchip type': '3326', Storage: '8192 MiB' },
    ],
    [
      'rockusb',
      ['DevNo=1,Vid=0x2207,Loader', 'Chip Info: 36 32 33 private-output', 'private-output'],
      ['ld', 'rci', 'rfi'],
      { 'Rockchip type': 'Unknown', Storage: 'Unknown' },
    ],
    [
      'fel',
      ['USB device 001:002   Allwinner A133    private-output', 'AWUSBFEX soc=00001855 private-output'],
      ['-l', 'ver'],
      { 'Allwinner chip type': '0x1855' },
    ],
    [
      'usb',
      ['Bus 001 Device 001: ID 1234:abcd private-output'],
      ['-d 1234:abcd'],
      { 'USB vendor/product': '1234:abcd', USB: 'One matching entry' },
    ],
  ];
  for (const [via, outputs, expected, values] of cases) {
    const commands = [];
    const response = await collect(
      script({ steps: [via] }),
      { via, usbId: '1234:abcd' },
      async (bin, args) => {
        commands.push(args.join(' '));
        const text = outputs.shift();
        return args[0] === 'getvar' ? ok('', text) : ok(text);
      },
      'linux',
    );
    assert.deepEqual(commands, expected);
    assert.deepEqual(result(response), values);
  }
  const mac = await collect(
    script({ steps: ['usb'] }),
    { via: 'usb', usbId: '1234:abcd' },
    async () =>
      ok(
        JSON.stringify({
          SPUSBDataType: [
            { _items: [{ product_id: '0xabcd', vendor_id: '0x1234 (sample)', _name: 'private-output' }] },
          ],
        }),
      ),
    'darwin',
  );
  assert.equal(result(mac)['USB vendor/product'], '1234:abcd');
  assert.doesNotMatch(JSON.stringify(mac), /private-output/);
});

test('valid saved output is reduced with the same parsers and never elevated to a live reading', () => {
  const values = ['1', '11', '30', 'px30', 'arm64-v8a,sensitive-detail'];
  const json = call(['run', 'quick', '--capture', '-', '--json'], JSON.stringify(values));
  const evidence = readEvidence(json);
  assert.equal(evidence.source, 'Saved capture');
  assert.equal(result(evidence.rows)['CPU architectures'], 'arm64-v8a');
  const draft = call(['research', '-'], json);
  assert.match(draft, /evidence: read/);
  assert.match(draft, /read \| Startup complete — Yes/);
  assert.doesNotMatch(draft, /verified \|/);
  const partial = call(['run', 'quick', '--capture', '-', '--json'], '["1",null,"private-output"]', 2);
  assert.equal(result(readEvidence(partial).rows)['Android API'], 'Read, not recognized');
  assert.match(call(['research', '-'], partial), /untested \| Android — Read unavailable/);
  const layout = call(['run', 'sonoff-layout-v1', '--capture', '-', '--json'], '[7981056,6961119]');
  assert.equal(result(readEvidence(layout).rows)['Original size'], 'Different');
  call(['run', 'sonoff-layout-v1', '--capture', '-'], '[-1,0]', 1);
});

test('serial evidence retains markers only, and the CLI never opens an adapter', () => {
  const text = call(
    ['run', 'recovery', '--serial-log', '-', '--answer', 'entry=Serial only', '--json'],
    'U-Boot private-output\nLinux version private-output\n',
  );
  const fields = result(readEvidence(text).rows);
  assert.equal(fields.Serial, 'U-Boot, Linux version');
  assert.equal(fields['Recovery observed'], 'Serial only');
  assert.equal(confidence('CLI', ['Serial', fields.Serial]), 'read');
  call(['run', 'recovery', '--serial-log', '-'], 'x'.repeat(65537), 1);
});

test('local comparison never claims a recovery and cannot overwrite a file or compare the same inode twice', async (t) => {
  const path = await temp(t);
  const a = path('first-private-output'),
    b = path('second-private-output'),
    out = path('report.json');
  await writeFile(a, 'sample');
  await writeFile(b, 'sample');
  const args = ['run', 'backup', '--compare', a, b, '--json'];
  call([...args, '--out', out]);
  const first = await readFile(out, 'utf8');
  assert.doesNotMatch(first, /sample|private-output|[0-9a-f]{64}/);
  const fields = result(readEvidence(first).rows);
  assert.equal(fields['Stock file comparison'], 'Match');
  assert.equal(fields['Recovery outcome'], 'Not attempted');
  if (process.platform !== 'win32') assert.equal((await stat(out)).mode & 0o777, 0o600);
  await writeFile(b, 'change');
  assert.equal(result(readEvidence(call(args, '', 2)).rows)['Stock file comparison'], 'Differ');
  call([...args, '--out', out], '', 1);
  assert.equal(await readFile(out, 'utf8'), first);
  await link(a, path('alias'));
  call(['run', 'backup', '--compare', a, path('alias')], '', 1);
  if (process.platform !== 'win32') {
    await symlink(a, path('link'));
    call(['run', 'backup', '--compare', b, path('link')], '', 1);
  }
  await writeFile(b, '');
  call(args, '', 1);
});

test('beta recordings stay scoped to the frame, retain only approved facts, and distinguish a stopped step', () => {
  const data = [
    'Test build',
    'sonoff-nspanel-pro-gen2',
    'a'.repeat(40),
    '',
    '1s  private-output · In progress',
    '2s  boot read twice, hashes match',
    '3s  boot flashed and verified',
    '7s  private-output · Stopped',
  ].join('\n');
  const args = ['run', 'trial', '--frame', 'sonoff-nspanel-pro-gen2', '--kiln-report', '-', '--json'];
  const json = call(args, data);
  assert.doesNotMatch(json, /a{40}/);
  const report = readEvidence(json);
  assert.equal(report.source, 'Saved capture');
  const fields = result(report.rows);
  assert.equal(fields['Last Kiln step'], 'Stopped');
  assert.equal(fields['Verified write reported'], 'Reported');
  assert.equal(fields['Matching boot reads'], 'Reported');
  assert.equal(fields['Verified restore reported'], 'Not recorded');
  assert.deepEqual(reviewEvidence(json, clean).attention, ['Last Kiln step']);
  call(args, data.replace('sonoff-nspanel-pro-gen2', 'other-frame'), 1);
  call(args, data.replace('1s  ', 'malformed '), 1);
});

test('untrusted evidence cannot add a device command, smuggle a multiline result or join unrelated devices', async (t) => {
  const report = evidenceFile(script({ device: 'Sample', profile: 'quick' }), [['Startup complete', 'Yes']], 'Browser');
  for (const extra of [
    { command: 'anything' },
    { date: '2026-02-31' },
    { rows: [['Final device state', 'Stock home screen']] },
    { source: 'verified' },
    { rows: [['Startup complete', 'ok\nprivate-output']] },
    { rows: [['ADB', 'ok', 'another field']] },
    { script: { ...report.script, commands: ['anything'] } },
  ])
    assert.throws(() => readEvidence(JSON.stringify({ ...report, ...extra })));
  const file = await temp(t);
  await writeFile(file('one'), JSON.stringify(report));
  await writeFile(file('two'), JSON.stringify({ ...report, script: { ...report.script, device: 'Other' } }));
  call(['research', file('one'), file('two')], '', 1);
});
