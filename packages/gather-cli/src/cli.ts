#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// `npx @glassworks/gather <command>` — delegates to the zero-dependency Gather CLI and forwards signals cleanly.
import { spawn } from 'node:child_process';
import { constants as osConstants } from 'node:os';
import { resolveCliEntry } from './index.ts';

// eslint-disable-next-line security/detect-child-process -- fixed bundled or workspace gather/cli.mjs entrypoint, shell disabled
const child = spawn(process.execPath, [resolveCliEntry(), ...process.argv.slice(2)], {
  stdio: 'inherit',
  shell: false,
});

const forward = (signal: NodeJS.Signals) => {
  if (!child.killed) child.kill(signal);
};
for (const sig of ['SIGINT', 'SIGTERM', 'SIGHUP'] as const) {
  process.on(sig, () => {
    forward(sig);
  });
}

child.on('error', (err) => {
  console.error(err.message);
  process.exit(1);
});

child.on('exit', (code, signal) => {
  if (signal) {
    const num = Object.hasOwn(osConstants.signals, signal) ? osConstants.signals[signal] : 15;
    process.exit(128 + num);
  }
  process.exit(code ?? 1);
});
