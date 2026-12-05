// The npm workspace root is the repo root (#114), so code in frames/ and packages/ finds its
// dependencies by Node's own lookup, with no `paths` or `resolve.dedupe` in between. From every
// workspace, each dependency it declares is found, and it is the one copy the repo root has.
import { existsSync, globSync, readFileSync, realpathSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { describe, expect, it } from 'vitest';

const REPO = join(__dirname, '..', '..');
const json = (f: string) => JSON.parse(readFileSync(join(REPO, f), 'utf8'));
const root = json('package.json') as { workspaces: string[] };

/** Node's lookup: the nearest node_modules/<name> from `dir` upward. */
function lookup(dir: string, name: string): string | undefined {
  for (let d = dir; ; d = dirname(d)) {
    const hit = join(d, 'node_modules', name);
    if (existsSync(hit)) return realpathSync(hit);
    if (dirname(d) === d) return undefined;
  }
}

const workspaces = root.workspaces.flatMap((w) => globSync(`${w}/package.json`, { cwd: REPO })).map(dirname);
const deps = workspaces.flatMap((w) => {
  const p = json(`${w}/package.json`) as { dependencies?: Record<string, string>; peerDependencies?: Record<string, string> };
  return Object.keys({ ...p.dependencies, ...p.peerDependencies }).map((d) => [w, d] as const);
});

describe('one workspace at the repo root', () => {
  it('lists Kiln, its packages and app, every frame recipe and the shared packages', () => {
    for (const w of ['kiln', 'kiln/packages/kiln-core', 'kiln/apps/kiln', 'frames/aqara-s1-plus/installer', 'packages/frame-card']) {
      expect(workspaces).toContain(w);
    }
  });

  it("leaves Refract out: its wrangler and workerd stay in its own lockfile, not everyone's npm ci", () => {
    expect(workspaces).not.toContain('kiln/workers/refract');
    expect(existsSync(join(REPO, 'kiln/workers/refract/package-lock.json'))).toBe(true);
    const lock = readFileSync(join(REPO, 'package-lock.json'), 'utf8');
    for (const p of ['wrangler', 'miniflare', 'workerd']) expect(lock).not.toContain(`"node_modules/${p}"`);
  });

  it.each(deps)('%s finds %s, the same copy as the repo root', (w, dep) => {
    const found = lookup(join(REPO, w), dep);
    expect(found, `${dep} from ${w}`).toBeDefined();
    expect(found).toBe(lookup(REPO, dep));
  });

  it('keeps every workspace package private (npm-package.mjs strips private only when publishing)', () => {
    const publicPkgs = workspaces.filter((w) => {
      const p = json(`${w}/package.json`) as { private?: boolean };
      return p.private !== true;
    });
    expect(publicPkgs).toEqual([]);
  });

  it('forbids workspace packages from importing the legacy kiln/src/ page', () => {
    const pkgSources = globSync('{kiln/packages/*/src,frames/*/installer/src}/**/*.{ts,tsx,js,mjs}', { cwd: REPO });
    expect(pkgSources.length).toBeGreaterThan(20);
    const bad: string[] = [];
    for (const rel of pkgSources) {
      const text = readFileSync(join(REPO, rel), 'utf8');
      for (const m of text.matchAll(/(?:from|import)\s*\(?['"]([^'"]+)['"]/g)) {
        const spec = m[1]!;
        if (spec.startsWith('.')) {
          const target = join(dirname(join(REPO, rel)), spec);
          if (target.startsWith(join(REPO, 'kiln/src'))) bad.push(`${rel}: ${spec}`);
        }
      }
    }
    expect(bad).toEqual([]);
  });

  it('keeps DOM access (document./window.) out of kiln/packages/*/src', () => {
    // Only openSignInWindow's injectable default in setup-channel touches window.open.
    const allowed = new Set(['kiln/packages/setup-channel/src/channel.ts']);
    const files = globSync('kiln/packages/*/src/**/*.{ts,tsx}', { cwd: REPO });
    expect(files.length).toBeGreaterThan(15);
    const hits: string[] = [];
    for (const rel of files) {
      if (allowed.has(rel)) continue;
      const lines = readFileSync(join(REPO, rel), 'utf8').split('\n');
      lines.forEach((line, i) => {
        const code = line.replace(/\/\/.*$/, '').replace(/^\s*\*.*$/, '');
        if (/\b(document|window)\./.test(code)) hits.push(`${rel}:${i + 1}: ${line.trim()}`);
      });
    }
    expect(hits).toEqual([]);
  });
});
