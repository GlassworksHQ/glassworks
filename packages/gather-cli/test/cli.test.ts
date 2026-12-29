import { spawnSync } from 'node:child_process';
import { describe, expect, it } from 'vitest';
import { resolveCliEntry } from '../src/index.ts';

describe('@glassworks/gather CLI wrapper', () => {
  it('resolves gather/cli.mjs and runs profiles and steps cleanly', () => {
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
});
