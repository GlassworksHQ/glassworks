#!/usr/bin/env node
// Run any Kiln Recipe against remote hardware through Remote Bench Relay,
// with owner-approved steps and `--until check|backup|patch|full` safety stops.
//
// Example (dry-run through verified backup + bootpatch, zero flash writes):
//   npx tsx tools/remote-bench/run-recipe.mjs \
//     --recipe frames/lululemon-mirror-1.1/installer/src/recipe.ts \
//     --export mirror11 \
//     --until patch \
//     --assets-dir /tmp/mirror11-assets \
//     --out /tmp/mirror11-dryrun

import { access, readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { createServer } from 'vite';
import {
  BenchAdbPanel,
  BenchClient,
  BenchFastbootLink,
  BenchUbootSerial,
  VALID_UNTIL,
  runKilnRecipe,
} from './kiln-adapter.mjs';

function parseArgs(argv) {
  const args = {
    control: process.env.BENCH_CONTROL_URL || 'http://127.0.0.1:8789',
    until: 'patch',
    branding: true,
    transport: 'fastboot',
  };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--recipe') args.recipePath = argv[++i];
    else if (a === '--export') args.exportName = argv[++i];
    else if (a === '--until') args.until = argv[++i];
    else if (a === '--assets-dir') args.assetsDir = argv[++i];
    else if (a === '--out') args.outDir = argv[++i];
    else if (a === '--control') args.control = argv[++i];
    else if (a === '--transport') args.transport = argv[++i];
    else if (a === '--adb-key') args.adbKeyPath = argv[++i];
    else if (a === '--batch-reads') args.batchReads = true;
    else if (a === '--skip-loader') args.skipLoader = true;
    else if (a === '--no-branding') args.branding = false;
    else if (a === '-h' || a === '--help') args.help = true;
    else throw new Error(`Unknown flag: ${a}`);
  }
  return args;
}

function usage() {
  console.log(`Usage:
  npx tsx tools/remote-bench/run-recipe.mjs \\
    --recipe <path-to-recipe.ts-or-mjs> \\
    [--export <named-export>] \\
    [--until check|backup|patch|full] \\
    [--transport fastboot|uboot-adb] \\
    [--assets-dir <dir-with-asset-files>] \\
    [--out <dir-for-backup-and-patched-boot>] \\
    [--adb-key <path-to-adb-pubkey>] \\
    [--batch-reads] [--no-branding] \\
    [--control http://127.0.0.1:8789]`);
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help || !args.recipePath) {
    usage();
    process.exit(args.help ? 0 : 2);
  }
  if (!VALID_UNTIL.has(args.until)) {
    throw new Error(`--until must be one of: ${[...VALID_UNTIL].join(', ')}`);
  }

  if (args.batchReads && args.transport !== 'fastboot') throw new Error('--batch-reads requires the Fastboot link');
  const absRecipe = resolve(args.recipePath);
  let vite = null;
  let mod;
  if (absRecipe.endsWith('.ts') || absRecipe.endsWith('.tsx')) {
    vite = await createServer({
      root: process.cwd(),
      configFile: false,
      server: { middlewareMode: true },
      appType: 'custom',
      logLevel: 'error',
    });
    mod = await vite.ssrLoadModule(absRecipe);
  } else {
    mod = await import(pathToFileURL(absRecipe).href);
  }
  try {
    const candidate = args.exportName ? mod[args.exportName] : (mod.default ?? Object.values(mod).find(v => v && typeof v === 'object' && 'backup' in v && 'patchBoot' in v));
    const recipe = typeof candidate === 'function' ? candidate() : candidate;
    if (!recipe || typeof recipe.checkLayout !== 'function' || typeof recipe.patchBoot !== 'function') {
      throw new Error(`Could not find a Kiln Recipe export in ${args.recipePath}${args.exportName ? ` (export "${args.exportName}")` : ''}`);
    }

    const client = new BenchClient(args.control);
    const panel = new BenchAdbPanel(client);
    const uboot = new BenchUbootSerial(client);
    const link = args.transport === 'uboot-adb' && typeof mod.createBenchInstallerLink === 'function'
      ? mod.createBenchInstallerLink(uboot, panel)
      : new BenchFastbootLink(client);
    const loader = !args.skipLoader && typeof mod.createBenchLoader === 'function'
      ? mod.createBenchLoader(uboot, panel)
      : undefined;

    const assetsDir = args.assetsDir ? resolve(args.assetsDir) : null;
    const hasAsset = async (name) => {
      if (!assetsDir) return false;
      try { await access(resolve(assetsDir, name)); return true; } catch { return false; }
    };
    const getAsset = async (name) => {
      if (!assetsDir) throw new Error(`Asset "${name}" requested, but --assets-dir was not provided.`);
      return new Uint8Array(await readFile(resolve(assetsDir, name)));
    };
    const adbPublicKey = args.adbKeyPath ? (await readFile(resolve(args.adbKeyPath), 'utf8')).trim() : undefined;

    const report = await runKilnRecipe({
      recipe,
      loader,
      link,
      panel,
      getAsset,
      hasAsset,
      adbPublicKey,
      branding: args.branding,
      until: args.until,
      batchReads: args.batchReads,
      outDir: args.outDir ? resolve(args.outDir) : undefined,
    });
    console.log('\n=== Kiln Recipe Report ===');
    // Hashes stay in private verification data. Never dump setup results or device identifiers.
    console.log(JSON.stringify({
      until: report.until,
      backup: Object.entries(report.backup).map(([part, file]) => ({ part, size: file.size })),
      patched: report.bootPatched?.recognizedPatched,
      writes: report.writes.map(({ part, size }) => ({ part, size })),
      setUp: report.setUpResult != null,
    }, null, 2));
  } finally {
    if (vite) await vite.close();
  }
}

main().catch((err) => {
  console.error(`[run-recipe] ${err.message}`);
  process.exit(1);
});
