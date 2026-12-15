// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// Builds rockusb-backup.html and uboot-patch.html: self-contained pages (inline script, no network) that opens straight
// from disk in Chrome or Edge. Run from the repo root:
//   npx --yes esbuild@0.24.2 --version   # pinned bundler, fetched once
//   node tools/nspanel-pro/rockusb-backup/build.mjs
import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
function page(entry, out, title, main) {
  const js = execFileSync('npx', ['--yes', 'esbuild@0.24.2', join(here, entry), '--bundle', '--format=iife', '--target=chrome110', '--minify-syntax', '--legal-comments=none'], { encoding: 'utf8', maxBuffer: 1 << 26 });
  if (js.includes('</script')) throw new Error('bundle contains </script');

  const html = `<!doctype html>
  <html lang="en">
  <head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>${title}</title>
  <style>
    :root { color-scheme: light dark; --bg: #fafafa; --fg: #1d1d1f; --muted: #6e6e73; --box: #fff; --line: #d2d2d7; --accent: #0a66c2; }
    @media (prefers-color-scheme: dark) { :root { --bg: #111; --fg: #f5f5f7; --muted: #a1a1a6; --box: #1c1c1e; --line: #3a3a3c; --accent: #4ea1ff; } }
    body { margin: 0; background: var(--bg); color: var(--fg); font: 15px/1.5 system-ui, sans-serif; }
    main { max-width: 760px; margin: 0 auto; padding: 24px 16px; }
    h1 { font-size: 22px; margin: 0 0 4px; }
    p { color: var(--muted); margin: 0 0 16px; }
    .row { display: flex; flex-wrap: wrap; gap: 8px; margin: 16px 0; }
    button { font: inherit; padding: 8px 14px; border-radius: 8px; border: 1px solid var(--line); background: var(--box); color: var(--fg); cursor: pointer; }
    button.primary { background: var(--accent); border-color: var(--accent); color: #fff; }
    button:disabled { opacity: .45; cursor: default; }
    pre { background: var(--box); border: 1px solid var(--line); border-radius: 8px; padding: 12px; overflow: auto; font: 13px/1.45 ui-monospace, Consolas, monospace; white-space: pre-wrap; }
    #log { max-height: 260px; }
    progress { width: 100%; height: 10px; }
    #status { font-variant-numeric: tabular-nums; color: var(--muted); }
  </style>
  </head>
  <body>
  <main>
  ${main}</main>
  <script>${js}</script>
  </body>
  </html>
  `;
  writeFileSync(join(here, out), html);
  console.log(`wrote ${out} (${(html.length / 1024).toFixed(1)} KiB)`);
}

page('main.ts', 'rockusb-backup.html', 'RockUSB eMMC Backup', `  <h1>RockUSB eMMC Backup</h1>
  <p>Reads the whole eMMC of a Rockchip device in Loader mode and saves it as a raw image. Read-only: it never writes to the device. To leave Loader, unplug USB.</p>
  <div class="row">
    <button id="connect" class="primary">Connect</button>
    <button id="backup">Back up to file</button>
    <button id="low">Back up first 32 MiB</button>
    <button id="verify">Read again and compare</button>
    <button id="stop">Stop</button>
  </div>
  <progress id="bar" value="0" max="1"></progress>
  <div id="status">&nbsp;</div>
  <pre id="facts">Put the device in Loader mode, then Connect.</pre>
  <pre id="log"></pre>
`);
page('uboot-main.ts', 'uboot-patch.html', 'U-Boot Read-Wall Patch', `  <h1>U-Boot Read-Wall Patch</h1>
  <p>NSPanel Pro 120 only. Patches or restores Copy A of U-Boot so RockUSB reads the whole eMMC. Copy B is never written. Every write is read back. Save the stock U-Boot to this computer first: Patch stays off until you do. Details: frames/sonoff-nspanel-pro-120/research/hardware.md.</p>
  <div class="row">
    <button id="connect" class="primary">Connect</button>
    <button id="save">Save stock U-Boot</button>
    <button id="patch">Patch Copy A</button>
    <button id="restore">Restore Copy A to stock</button>
  </div>
  <pre id="facts">Put the panel in Loader mode (UBOOT pad), then Connect.</pre>
  <pre id="log"></pre>
`);
