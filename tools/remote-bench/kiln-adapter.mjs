// Kiln Recipe adapter for Remote Bench Relay.
//
// Wraps any Kiln `Recipe` (`LoaderDevice`, `InstallerLink`, `PanelShell`) over Remote Bench's
// owner-gated proposal protocol so the real Kiln installer code can be exercised step-by-step
// against remote hardware with explicit owner approval at every read, RAM stage, or write.
//
// Safety gates (`until`):
//   - 'check'  : chip + layout checks only (strictly read-only, zero writes)
//   - 'backup' : runs through verified backup (double-reads `boot`) and saves files to `outDir`
//   - 'patch'  : runs backup + `recipe.patchBoot(ctx)` + verifies `isPatched`, saves patched boot (zero flash writes)
//   - 'full'   : runs the complete install (every write still gated by owner approval)
//   - 'undo'   : runs the recipe's backup-verified undo path

import { createHash } from 'node:crypto';
import { mkdir, mkdtemp, readFile, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { readTarget, writeTargets } from './backups.mjs';
import { detectWriteCommand } from './server.mjs';

const BLOB_RE = /->\s*blob:([0-9a-f-]+)\s+(\d+)\s+([0-9a-f]{64})/i;

export class BenchClient {
  constructor(controlUrl = 'http://127.0.0.1:8789', { waitTimeoutMs = 300_000, log = console.log } = {}) {
    this.controlUrl = controlUrl.replace(/\/+$/, '');
    this.waitTimeoutMs = waitTimeoutMs;
    this.log = log;
    this.backups = new Map();
  }

  async status() {
    const res = await fetch(`${this.controlUrl}/status`);
    if (!res.ok) throw new Error(`Bench status failed: HTTP ${res.status}`);
    return res.json();
  }

  async uploadBlob(bytes) {
    const buf = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    const localSha = createHash('sha256').update(buf).digest('hex');
    const res = await fetch(`${this.controlUrl}/blobs`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/octet-stream' },
      body: buf,
    });
    if (!res.ok) throw new Error(`Blob upload failed: HTTP ${res.status}`);
    const meta = await res.json();
    if (meta.sha256 !== localSha || meta.size !== buf.byteLength) {
      throw new Error(`Blob upload SHA-256 mismatch: expected ${localSha}, got ${meta.sha256}`);
    }
    return meta;
  }

  async downloadBlob(id, wantSha) {
    const res = await fetch(`${this.controlUrl}/blobs/${encodeURIComponent(id)}`);
    if (!res.ok) throw new Error(`Blob download failed (${id}): HTTP ${res.status}`);
    const bytes = new Uint8Array(await res.arrayBuffer());
    const gotSha = createHash('sha256').update(bytes).digest('hex');
    if (wantSha && gotSha !== wantSha.toLowerCase()) {
      throw new Error(`Blob download SHA-256 mismatch (${id}): expected ${wantSha}, got ${gotSha}`);
    }
    return bytes;
  }

  async deleteBlob(id) {
    if ([...this.backups.values()].some(ref => ref.id === id)) return;
    await fetch(`${this.controlUrl}/blobs/${encodeURIComponent(id)}`, { method: 'DELETE' }).catch(() => {});
  }

  async releaseBackups() {
    const refs = [...this.backups.values()];
    this.backups.clear();
    for (const ref of refs) await this.deleteBlob(ref.id);
  }

  async proposeAndWait(spec) {
    if (spec.impact === 'write' && !spec.backups) {
      const targets = new Set(spec.commands.flatMap(writeTargets));
      spec = { ...spec, backups:[...targets].map(target => this.backups.get(target)).filter(Boolean) };
    }
    const res = await fetch(`${this.controlUrl}/propose`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(spec),
    });
    const body = await res.json();
    if (!res.ok) throw new Error(`Proposal rejected by relay (${res.status}): ${body.error || JSON.stringify(body)}`);
    this.log(`[bench] queued ${spec.transport} [${spec.impact}]: ${spec.title}`);

    try {
      return await this.waitForResult(body.id, spec);
    } catch (e) {
      if (spec.impact === 'read-only' && spec.commands.some(cmd => readTarget(spec.transport, cmd))) {
        await fetch(this.controlUrl + '/proposals/' + body.id + '/discard-reads', { method:'POST' }).catch(() => {});
      }
      throw e;
    }
  }

  async waitForResult(id, spec) {
    const waitRes = await fetch(`${this.controlUrl}/proposals/${id}/wait?timeoutMs=${this.waitTimeoutMs}`);
    const done = await waitRes.json();
    if (waitRes.status === 408 || done.timedOutWaiting) {
      throw new Error(`Timed out waiting for owner approval on "${spec.title}"`);
    }
    if (!waitRes.ok) throw new Error(done.error || 'Relay wait failed');
    if (done.status === 'rejected') {
      throw new Error(`Rejected by hardware owner ("${spec.title}"): ${done.reason || 'no reason'}`);
    }
    if (done.status === 'error' && spec.transport === 'adb' && spec.commands.length === 1 && done.results?.[0]?.exitCode) return done;
    if (done.status !== 'completed') throw new Error(`Execution error ("${spec.title}"): ${done.error || done.status}`);
    if (this.retainReads) {
      for (const {cmd,blob} of done.results ?? []) {
        const target = readTarget(spec.transport,cmd);
        if (target && blob && !this.backups.has(target)) this.backups.set(target, {id:blob.id,sha256:blob.sha256});
      }
    }
    return done;
  }
}

export function parseBlobResult(output, label) {
  const m = String(output || '').match(BLOB_RE);
  if (!m) throw new Error(`${label}: missing blob handle in bench output`);
  return { id: m[1], size: Number(m[2]), sha256: m[3].toLowerCase() };
}

/** Implements Kiln's `PanelShell` over Remote Bench's `adb` transport. */
export class BenchAdbPanel {
  constructor(client, { label = 'Kiln recipe' } = {}) {
    this.client = client;
    this.label = label;
  }

  async run(cmd, _signal) {
    const knownRead = /^(?:getprop(?: [\w.-]+)?|id|uname(?: -[a-z]+)?|(?:cat|ls|stat|blockdev --getsize64) \/[\w./-]+|dumpsys [\w.]+|settings get \w+ [\w.]+)$/;
    const impact = detectWriteCommand(cmd) ? 'write' : knownRead.test(cmd) ? 'read-only' : 'ram-only';
    const done = await this.client.proposeAndWait({
      transport: 'adb',
      title: `${this.label}: adb shell`,
      explanation: `Runs an ADB shell command requested by the Kiln recipe (${impact}).`,
      impact,
      commands: [cmd],
      timeoutMs: 60_000,
    });
    const result = done.results?.[0];
    if (result) return { out: result.stdout, code: result.exitCode };
    const raw = done.output || '';
    const exitMatch = raw.match(/\[exit (-?\d+)\]\s*$/);
    const code = exitMatch ? Number(exitMatch[1]) : 0;
    const stripped = raw
      .replace(/^\$ [^\n]*\n/, '')
      .replace(/\[exit -?\d+\]\s*$/, '');
    return { out: stripped, code };
  }

  async push(path, data, _mode = 0o644) {
    const meta = await this.client.uploadBlob(data);
    const impact = 'write';
    try {
      await this.client.proposeAndWait({
        transport: 'adb',
        title: `${this.label}: adb push ${path} (${meta.size} B)`,
        explanation: `Pushes SHA-256-verified blob to ${path} over WebUSB ADB.`,
        impact,
        commands: [`push-blob ${meta.id} ${meta.sha256} ${path}`],
        timeoutMs: 180_000,
      });
    } finally {
      await this.client.deleteBlob(meta.id);
    }
  }

  async pull(path, o = {}) {
    const cmd = o.maxBytes ? `pull-blob ${path} ${o.maxBytes}` : `pull-blob ${path}`;
    const done = await this.client.proposeAndWait({
      transport: 'adb',
      title: `${this.label}: adb pull ${path}`,
      explanation: `Reads ${path} over WebUSB ADB and uploads a SHA-256-verified blob back to the recipe runner (strictly read-only).`,
      impact: 'read-only',
      commands: [cmd],
      timeoutMs: 180_000,
    });
    const meta = done.results?.[0]?.blob ?? parseBlobResult(done.output, `adb pull ${path}`);
    try {
      return await this.client.downloadBlob(meta.id, meta.sha256);
    } finally {
      await this.client.deleteBlob(meta.id);
    }
  }

  async rebootToBootloader() {
    await this.client.proposeAndWait({
      transport: 'adb',
      title: `${this.label}: reboot to bootloader`,
      explanation: 'Asks the device over ADB to restart into bootloader mode.',
      impact: 'ram-only',
      commands: ['reboot:bootloader'],
      timeoutMs: 20_000,
    });
  }
}

/** Implements Kiln's `InstallerLink` over Remote Bench's `fastboot` transport. */
export class BenchFastbootLink {
  constructor(client, { label = 'Kiln recipe', log = () => {} } = {}) {
    this.client = client;
    this.label = label;
    this.log = log;
  }

  async getvar(name) {
    const done = await this.client.proposeAndWait({
      transport: 'fastboot',
      title: `${this.label}: fastboot getvar ${name}`,
      explanation: `Reads fastboot variable "${name}" (strictly read-only).`,
      impact: 'read-only',
      commands: [`getvar ${name}`],
      timeoutMs: 20_000,
    });
    if (done.results?.[0]) return done.results[0].stdout;
    const m = (done.output || '').match(new RegExp(`^${name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}:\\s*(.*)$`, 'm'));
    return m ? m[1].trim() : '';
  }

  async partitionSize(name) {
    const v = await this.getvar(`partition-size:${name}`);
    const n = Number.parseInt(v, 16);
    if (!/^0x[0-9a-f]+$/i.test(v) || !Number.isSafeInteger(n)) {
      throw new Error(`No partition ${name} (${v})`);
    }
    return n;
  }

  async readPartition(name) {
    const done = await this.client.proposeAndWait({
      transport: 'fastboot',
      title: `${this.label}: read partition ${name}`,
      explanation: `Reads partition "${name}" over WebUSB Fastboot for backup verification (strictly read-only).`,
      impact: 'read-only',
      commands: [`read-blob ${name}`],
      timeoutMs: 180_000,
    });
    const meta = done.results?.[0]?.blob ?? parseBlobResult(done.output, `fastboot readPartition(${name})`);
    try {
      return await this.client.downloadBlob(meta.id, meta.sha256);
    } finally {
      await this.client.deleteBlob(meta.id);
    }
  }

  async readPartitions(parts) {
    if (!parts.every(p => /^[a-z0-9_]+$/.test(p))) throw new Error('Invalid backup partition');
    const commands = parts.map(p => 'read-blob ' + p);
    const done = await this.client.proposeAndWait({
      transport: 'fastboot', impact: 'read-only', commands,
      title: this.label + ' · Back up partitions',
      explanation: 'Copy each listed partition to the engineer for backup. Read boot twice to verify the copies match.',
      timeoutMs: 180_000,
    });
    const results = done.results ?? [];
    try {
      if (results.length !== commands.length) throw new Error('Incomplete backup batch');
      const copies = [];
      for (const [i, result] of results.entries()) {
        const meta = result.blob;
        if (result.cmd !== commands[i] || !meta?.size) throw new Error('Invalid backup result for ' + parts[i]);
        const bytes = await this.client.downloadBlob(meta.id, meta.sha256);
        if (bytes.length !== meta.size) throw new Error('Incomplete backup of ' + parts[i]);
        copies.push(bytes);
      }
      return copies;
    } finally {
      for (const result of results) if (result.blob) await this.client.deleteBlob(result.blob.id);
    }
  }

  async flashVerified(name, data) {
    const meta = await this.client.uploadBlob(data);
    try {
      await this.client.proposeAndWait({
        transport: 'fastboot',
        title: `${this.label}: flash & verify ${name} (${meta.size} B)`,
        explanation: `Flashes SHA-256-verified image to partition "${name}" and verifies read-back.`,
        impact: 'write',
        commands: [`flash-blob ${name} ${meta.id} ${meta.sha256}`],
        timeoutMs: 300_000,
      });
    } finally {
      await this.client.deleteBlob(meta.id);
    }
  }

  async reboot() {
    await this.client.proposeAndWait({
      transport: 'fastboot',
      title: `${this.label}: fastboot reboot`,
      explanation: 'Reboots the device from Fastboot.',
      impact: 'ram-only',
      commands: ['reboot'],
      timeoutMs: 20_000,
    });
  }
}

/** Thin WebSerial U-Boot + Fastboot RAM-staging bridge for U-Boot-based Kiln recipes (e.g. Mirror 1.1). */
export class BenchUbootSerial {
  constructor(client, { label = 'Kiln recipe', log = () => {} } = {}) {
    this.client = client;
    this.label = label;
    this.log = log;
  }

  async run(commands, { title, explanation, impact = 'read-only', waitPrompt = 'u-boot=>', timeoutMs = 30_000, paceMs = 6 } = {}) {
    const done = await this.client.proposeAndWait({
      transport: 'serial',
      title: title || `${this.label}: U-Boot command`,
      explanation: explanation || 'Executes U-Boot serial commands requested by the Kiln recipe.',
      impact,
      commands,
      waitPrompt,
      timeoutMs,
      paceMs,
    });
    return done.output || '';
  }

  async stageRam(bytes, { title = `${this.label}: stage RAM payload`, explanation } = {}) {
    const meta = await this.client.uploadBlob(bytes);
    try {
      await this.client.proposeAndWait({
        transport: 'fastboot',
        title: `${title} (${meta.size} B)`,
        explanation: explanation || `Downloads SHA-256-verified payload (${meta.size} bytes) into U-Boot Fastboot RAM buffer without writing eMMC.`,
        impact: 'ram-only',
        commands: [`stage-blob ${meta.id} ${meta.sha256}`],
        timeoutMs: 120_000,
      });
      return meta;
    } finally {
      await this.client.deleteBlob(meta.id);
    }
  }
}

function bytesEqual(a, b) {
  if (a.byteLength !== b.byteLength) return false;
  for (let i = 0; i < a.byteLength; i++) if (a[i] !== b[i]) return false;
  return true;
}

export const VALID_UNTIL = new Set(['check', 'backup', 'patch', 'full']);

/**
 * Executes a Kiln `Recipe` up to the requested safety stop (`until`):
 *   - 'check'  : checkChip + checkLayout (read-only)
 *   - 'backup' : + verified backup (boot read twice) saved to `outDir`
 *   - 'patch'  : + patchBoot + isPatched verification saved to `outDir` (ZERO flash writes)
 *   - 'full'   : + writesBeforeBoot + flashVerified(boot) + writesAfterBoot + reboot + setUp
 */
export async function runKilnRecipe(options) {
  if (options.until !== 'full') return runSteps(options);
  const client = options.link.client ?? options.panel?.client;
  const outDir = options.outDir ?? await mkdtemp(join(tmpdir(), 'bench-backup-'));
  (options.log ?? console.log)('[recipe] private backup directory ' + outDir);
  if (client instanceof BenchClient) client.retainReads = true;
  try {
    return await runSteps({...options, outDir});
  } finally {
    if (client instanceof BenchClient) {
      client.retainReads = false;
      await client.releaseBackups();
    }
  }
}

async function runSteps({
  recipe,
  loader,
  link,
  panel,
  getAsset,
  hasAsset = async () => false,
  adbPublicKey,
  branding = true,
  setUpOptions = {},
  until = 'patch',
  batchReads = false,
  outDir,
  log = console.log,
}) {
  if (!VALID_UNTIL.has(until)) {
    throw new Error(`Invalid until="${until}". Must be one of: ${[...VALID_UNTIL].join(', ')}`);
  }

  const report = {
    until,
    chip: null,
    layout: null,
    backup: {},
    bootPatched: null,
    writes: [],
    setUpResult: null,
  };

  // 1. Chip check (read-only)
  if (loader && recipe.fel?.checkChip) {
    report.chip = await recipe.fel.checkChip(loader);
    log(`[recipe] checkChip: ${report.chip}`);
  }

  // 2. Loader boot (only if needed and never writes when until === 'check' and fel.writes is set)
  if (loader && recipe.fel?.boot) {
    if (recipe.fel.writes && until !== 'full') {
      throw new Error(`Recipe's loader boot writes flash ("${recipe.fel.writes.title}"), refused under --until ${until}.`);
    }
    const loaderBlobs = [];
    for (const name of recipe.fel.loader || []) loaderBlobs.push(await getAsset(name));
    await recipe.fel.boot(loader, loaderBlobs, () => {});
    log('[recipe] loader boot complete');
  }

  // 3. Layout check (read-only)
  report.layout = await recipe.checkLayout(link);
  log(`[recipe] checkLayout: ${report.layout}`);
  if (until === 'check') return report;

  // 4. Verified backup (boot read twice, matching InstallFlow's rule)
  const backup = new Map();
  if (outDir) await mkdir(outDir, { recursive: true });
  const copies = batchReads
    ? await link.readPartitions(recipe.backup.parts.flatMap(part => part === 'boot' ? [part, part] : [part]))
    : undefined;
  const read = part => copies ? copies.shift() : link.readPartition(part);
  for (const part of recipe.backup.parts) {
    log(`[recipe] backing up ${part}...`);
    const first = await read(part);
    if (part === 'boot') {
      const second = await read(part);
      if (!bytesEqual(first, second)) {
        throw new Error(`Backup verification failed: two reads of "${part}" did not match.`);
      }
      log(`[recipe] boot double-read matched (${first.byteLength} bytes)`);
    }
    if (!first?.length) throw new Error('Empty backup of ' + part);
    const sha256 = createHash('sha256').update(first).digest('hex');
    backup.set(part, first);
    report.backup[part] = { size: first.byteLength, sha256 };
    if (outDir) {
      const path = join(outDir, part + '.img');
      await writeFile(path, first, { mode:0o600, flag: until === 'full' ? 'wx' : 'w' });
      if (until === 'full' && createHash('sha256').update(await readFile(path)).digest('hex') !== sha256)
        throw new Error('Saved backup verification failed for ' + part);
    }
  }
  const alreadyPatched = await recipe.backup.isPatched(backup.get('boot'));
  log(`[recipe] backup complete (${backup.size} partitions, boot alreadyPatched=${alreadyPatched})`);
  if (until === 'backup') return report;

  // 5. Patch boot in memory (still ZERO flash writes)
  const patchCtx = {
    backup,
    asset: getAsset,
    hasAsset,
    adbPublicKey,
    branding,
    log: (line) => log(`[patch] ${line}`),
  };
  const patchedBoot = await recipe.patchBoot(patchCtx);
  const patchedSha = createHash('sha256').update(patchedBoot).digest('hex');
  if (!alreadyPatched && bytesEqual(patchedBoot, backup.get('boot'))) {
    throw new Error('patchBoot returned unchanged boot image for stock backup');
  }
  const recognizedPatched = await recipe.backup.isPatched(patchedBoot);
  report.bootPatched = { size: patchedBoot.byteLength, sha256: patchedSha, recognizedPatched };
  if (outDir) await writeFile(join(outDir, 'boot-patched.img'), patchedBoot);
  log(`[recipe] patchBoot OK (${patchedBoot.byteLength} bytes, sha256=${patchedSha.slice(0, 16)}…, isPatched=${recognizedPatched})`);
  if (until === 'patch') return report;

  // 6. Full flash sequence (writesBeforeBoot -> boot last -> writesAfterBoot -> reboot)
  const before = await recipe.writesBeforeBoot(patchCtx);
  const after = await recipe.writesAfterBoot?.(patchCtx) ?? [];
  for (const part of ['boot', ...before.map(s => s.part), ...after.map(s => s.part)]) {
    if (!backup.has(part) || !recipe.backup.restore.includes(part)) throw new Error('Missing restorable backup of ' + part);
  }
  if ([...before,...after].some(step => step.part === 'boot')) throw new Error('The recipe must write boot exactly once.');
  for (const step of before) {
    log(`[recipe] flashing ${step.part} (${step.what})...`);
    await link.flashVerified(step.part, step.data);
    report.writes.push({ part: step.part, size: step.data.byteLength, what: step.what });
  }
  log('[recipe] flashing boot (last)...');
  await link.flashVerified('boot', patchedBoot);
  report.writes.push({ part: 'boot', size: patchedBoot.byteLength, what: 'Patched boot image' });

  if (after.length) {
    for (const step of after) {
      log(`[recipe] flashing ${step.part} (${step.what})...`);
      await link.flashVerified(step.part, step.data);
      report.writes.push({ part: step.part, size: step.data.byteLength, what: step.what });
    }
  }
  await link.reboot();

  // 7. ADB provisioning (optional if panel supplied)
  if (panel && recipe.setUp) {
    report.setUpResult = await recipe.setUp(panel, setUpOptions, {
      asset: getAsset,
      hasAsset,
      step: (s) => log(`[setUp] ${s}`),
      log: (s) => log(`[setUp] ${s}`),
    });
  }
  return report;
}
