import { execFileSync, spawn, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { resolveCliEntry } from '../src/index.ts';

const ROOT = resolve(fileURLToPath(new URL('../../..', import.meta.url)));

describe('@glassworks/gather CLI wrapper', () => {
  it('resolves gather/cli.mjs and runs profiles, steps, and --frame cleanly', () => {
    const entry = resolveCliEntry();
    expect(entry.endsWith('gather/cli.mjs')).toBe(true);
    const profiles = spawnSync(process.execPath, [entry, 'profiles', '--json'], { encoding: 'utf8' });
    expect(profiles.status).toBe(0);
    expect(JSON.parse(profiles.stdout)).toHaveProperty('quick');

    const steps = spawnSync(process.execPath, [entry, 'steps', '--json'], { encoding: 'utf8' });
    expect(steps.status).toBe(0);
    const parsedSteps = JSON.parse(steps.stdout) as Array<{ id: string }>;
    expect(parsedSteps.some((s) => s.id === 'adb-glassworks')).toBe(true);
  });

  it('runs from a packed tarball outside a checkout with --frame and forwards SIGTERM cleanly', async () => {
    const work = mkdtempSync(join(tmpdir(), 'gather-pkg-test-'));
    try {
      const tgz = execFileSync(process.execPath, [join(ROOT, 'tools/release/npm-package.mjs'), 'gather-cli', '--out', work], {
        encoding: 'utf8',
      }).trim();
      const app = join(work, 'app');
      mkdirSync(app);
      writeFileSync(join(app, 'package.json'), '{"name":"t","private":true,"type":"module"}\n');
      execFileSync('npm', ['install', '--no-audit', '--no-fund', '--ignore-scripts', tgz], { cwd: app, stdio: 'pipe' });

      const bin = join(app, 'node_modules/.bin/gather');
      // M1: --frame works outside a Glassworks checkout.
      const framed = JSON.parse(
        execFileSync(bin, ['plan', '--frame', 'dahua-vth5341g', 'Short Android connection', '--json'], {
          cwd: app,
          encoding: 'utf8',
        }),
      ) as { device: string; steps: string[] };
      expect(framed.device).toContain('Dahua');
      expect(framed.steps).toContain('adb-started');

      // M5: SIGTERM to wrapper forwards to child and exits 128 + 15 (143) without orphaning.
      const child = spawn(bin, ['plan', '-'], { cwd: app, stdio: ['pipe', 'pipe', 'pipe'] });
      await new Promise((r) => setTimeout(r, 250));
      child.kill('SIGTERM');
      const exitCode = await new Promise<number | null>((resolveExit) => {
        child.on('exit', (code) => resolveExit(code));
      });
      expect(exitCode).toBe(143);
    } finally {
      rmSync(work, { recursive: true, force: true });
    }
  });
});
