import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { BenchClient, BenchFastbootLink, runKilnRecipe } from './kiln-adapter.mjs';
import { createBenchRelay, detectWriteCommand, validateProposal } from './server.mjs';

const dir = dirname(fileURLToPath(import.meta.url));
const builtHtmlPath = join(dir, 'build', 'client.html');

test('built branded client.html contains Glassworks mark, CSP hash, and valid bundled JS', () => {
  const html = readFileSync(builtHtmlPath, 'utf8');
  assert.match(html, /<svg\b/, 'embedded Glassworks SVG mark');
  assert.doesNotMatch(html, /SCRIPT_HASH/, 'CSP hash substituted');
  assert.doesNotMatch(html, /\/\* BUNDLE \*\//, 'bundle substituted');
  assert.match(html, /Remote hardware bench/);
  const m = html.match(/<script>([\s\S]*?)<\/script>/);
  assert.ok(m, 'built client.html has script block');
  new Function(m[1]);
});

test('validateProposal checks transports, explanations, and enforces impact escalation on writes', () => {
  assert.match(validateProposal({ transport: 'bogus', title: 'x', explanation: 'Reads info safely', impact: 'read-only', commands: ['info'] }) || '', /transport/);
  assert.match(validateProposal({ title: 'x', explanation: 'short', impact: 'read-only', commands: ['printenv'] }) || '', /explanation/);
  assert.match(validateProposal({ title: 'x', explanation: 'Reads environment variables', impact: 'bogus', commands: ['printenv'] }) || '', /impact/);

  for (const transport of ['serial', 'adb', 'fastboot', 'fel', 'rockusb']) {
    assert.equal(
      validateProposal({ transport, title: 'Probe', explanation: 'Read-only hardware probe', impact: 'read-only', commands: ['version'] }),
      null,
    );
  }

  for (const writeCmd of [
    'saveenv',
    'mmc write 0x43000000 0x48000 2',
    'dd if=a of=/dev/mmcblk2',
    'fastboot flash boot boot.img',
    'pm disable-user --user 0 com.mirror.launcher',
    'settings put global adb_enabled 1',
  ]) {
    assert.ok(detectWriteCommand(writeCmd), `expected write detection for: ${writeCmd}`);
    assert.match(
      validateProposal({ title: 'x', explanation: 'Attempts write mislabeled', impact: 'read-only', commands: [writeCmd] }) || '',
      /impact="write"/,
    );
    assert.equal(
      validateProposal({ title: 'x', explanation: 'Explicit write with backup', impact: 'write', commands: [writeCmd] }),
      null,
    );
  }
});

test('end-to-end relay isolates public port, enforces token, and routes multi-transport approve + reject', async () => {
  const relay = createBenchRelay({ publicPort: 0, controlPort: 0, htmlPath: builtHtmlPath });
  const info = await relay.start();
  try {
    const pubBase = `http://127.0.0.1:${info.publicPort}`;

    const homeRes = await fetch(`${pubBase}/`);
    assert.equal(homeRes.status, 200);
    assert.match(await homeRes.text(), /Glassworks/);

    const forgedPropose = await fetch(`${pubBase}/propose`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title: 't', explanation: 'should fail on public port', impact: 'read-only', commands: ['version'] }),
    });
    assert.equal(forgedPropose.status, 404);

    const badTok = await fetch(`${pubBase}/session/wrongtoken/telemetry`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ serialConnected: true }),
    });
    assert.equal(badTok.status, 404);

    // ADB read-only proposal -> owner approval
    const propRes = await fetch(`${info.controlUrl}/propose`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        transport: 'adb',
        title: 'Inspect device properties',
        explanation: 'Reads Android device model and API level over USB ADB without writing anything.',
        impact: 'read-only',
        commands: ['getprop ro.product.device', 'getprop ro.build.version.sdk'],
      }),
    });
    assert.equal(propRes.status, 201);
    const prop = await propRes.json();
    assert.equal(prop.transport, 'adb');

    const waitPromise = fetch(`${info.controlUrl}/proposals/${prop.id}/wait?timeoutMs=5000`).then(r => r.json());
    const decRes = await fetch(`${pubBase}/session/${info.token}/decision`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: prop.id, decision: 'completed', output: 'mirror_v1_1\n29\n', durationMs: 31 }),
    });
    assert.equal(decRes.status, 200);

    const done = await waitPromise;
    assert.equal(done.status, 'completed');
    assert.equal(done.output, 'mirror_v1_1\n29\n');

    // Storage write rejection flow
    const prop2 = await (await fetch(`${info.controlUrl}/propose`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        transport: 'serial',
        title: 'Clear misc BCB',
        explanation: 'Clears boot-recovery flag in misc sector 0.',
        impact: 'write',
        commands: ['mmc write 0x43000000 0x48000 2'],
      }),
    })).json();
    const wait2 = fetch(`${info.controlUrl}/proposals/${prop2.id}/wait?timeoutMs=5000`).then(r => r.json());
    await fetch(`${pubBase}/session/${info.token}/decision`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: prop2.id, decision: 'rejected', reason: 'Want to inspect first' }),
    });
    const res2 = await wait2;
    assert.equal(res2.status, 'rejected');
    assert.equal(res2.reason, 'Want to inspect first');
  } finally {
    await relay.stop();
  }
});

test('kiln-adapter drives a Kiln Recipe through --until patch with verified boot double-read and zero flash writes', async () => {
  const relay = createBenchRelay({ publicPort: 0, controlPort: 0, htmlPath: builtHtmlPath });
  const info = await relay.start();
  const pubBase = `http://127.0.0.1:${info.publicPort}/session/${info.token}`;
  const outDir = mkdtempSync(join(tmpdir(), 'bench-recipe-'));
  const stockBoot = new Uint8Array([0x41, 0x4e, 0x44, 0x52, 0x4f, 0x49, 0x44, 0x21, 1, 2, 3, 4]);
  const stockVbmeta = new Uint8Array([0x41, 0x56, 0x42, 0x30, 9, 8, 7, 6]);
  const parts = { boot: stockBoot, vbmeta: stockVbmeta };
  const seenProposals = [];

  // Simulated hardware owner auto-approving read-only fastboot proposals via SSE-less poll
  let stopOwner = false;
  const ownerLoop = (async () => {
    while (!stopOwner) {
      const { proposals } = await (await fetch(`${pubBase}/pending`)).json();
      for (const p of proposals) {
        seenProposals.push(p);
        assert.equal(p.impact, 'read-only', `unexpected non-read-only proposal under --until patch: ${p.title}`);
        const cmd = p.commands[0];
        let output = '';
        if (cmd.startsWith('getvar partition-size:')) {
          const name = cmd.slice('getvar partition-size:'.length);
          output = `partition-size:${name}: 0x${parts[name].byteLength.toString(16)}\n`;
        } else if (cmd.startsWith('read-blob ')) {
          const name = cmd.slice('read-blob '.length);
          const up = await (await fetch(`${pubBase}/blobs`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/octet-stream' },
            body: parts[name],
          })).json();
          output = `read-blob ${name} -> blob:${up.id} ${up.size} ${up.sha256}\n`;
        }
        await fetch(`${pubBase}/decision`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ id: p.id, decision: 'completed', output, durationMs: 5 }),
        });
      }
      await new Promise(r => setTimeout(r, 15));
    }
  })();

  const mockRecipe = {
    async checkLayout(fb) {
      assert.equal(await fb.partitionSize('boot'), stockBoot.byteLength);
      assert.equal(await fb.partitionSize('vbmeta'), stockVbmeta.byteLength);
      return 'mock layout OK';
    },
    backup: {
      parts: ['boot', 'vbmeta'],
      restore: ['boot'],
      idPrefix: 'mock',
      db: 'mock',
      isPatched: async (b) => b[b.length - 1] === 0xff,
    },
    patching: 'mock patching',
    async patchBoot({ backup }) {
      const next = new Uint8Array(backup.get('boot'));
      next[next.length - 1] = 0xff;
      return next;
    },
    writesBeforeBoot: async () => { throw new Error('must never be called under --until patch'); },
  };

  try {
    const client = new BenchClient(info.controlUrl, { waitTimeoutMs: 5000, log: () => {} });
    const link = new BenchFastbootLink(client);
    const report = await runKilnRecipe({
      recipe: mockRecipe,
      link,
      getAsset: async () => new Uint8Array(),
      until: 'patch',
      outDir,
      log: () => {},
    });

    assert.equal(report.layout, 'mock layout OK');
    assert.equal(report.backup.boot.size, stockBoot.byteLength);
    assert.equal(report.backup.boot.sha256, createHash('sha256').update(stockBoot).digest('hex'));
    assert.equal(report.bootPatched.recognizedPatched, true);
    assert.deepEqual(report.writes, []);
    // 2 partitionSize + 2 reads of boot (double-read!) + 1 read of vbmeta = 5 read-only proposals
    assert.equal(seenProposals.length, 5);
    assert.equal(readFileSync(join(outDir, 'boot.img')).byteLength, stockBoot.byteLength);
    assert.equal(readFileSync(join(outDir, 'boot-patched.img')).at(-1), 0xff);

    // Defense-in-depth: refuse flash-blob unless impact="write"
    assert.ok(detectWriteCommand('flash-blob boot id sha'));
    assert.match(
      validateProposal({ transport: 'fastboot', title: 'Flash', explanation: 'Attempt mislabeled flash', impact: 'ram-only', commands: ['flash-blob boot id sha'] }) || '',
      /impact="write"/,
    );
  } finally {
    stopOwner = true;
    await ownerLoop;
    rmSync(outDir, { recursive: true, force: true });
    await relay.stop();
  }
});
