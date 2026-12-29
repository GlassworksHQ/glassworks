#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// `npx @glassworks/gather <command>` — delegates straight to the zero-dependency Gather CLI.
import { spawnSync } from 'node:child_process';
import { resolveCliEntry } from './index.ts';

// eslint-disable-next-line security/detect-child-process -- fixed bundled or workspace gather/cli.mjs entrypoint, shell disabled
const result = spawnSync(process.execPath, [resolveCliEntry(), ...process.argv.slice(2)], {
  stdio: 'inherit',
  shell: false,
});
if (result.error) throw result.error;
process.exit(result.status ?? 1);
