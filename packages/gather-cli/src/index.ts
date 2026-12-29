// SPDX-License-Identifier: MIT
import { existsSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

/**
 * Resolves the bundled or workspace Gather CLI entrypoint (`gather/cli.mjs`).
 * Packed npm installs place `gather/` beside `dist/`; workspace checkouts keep it at the repo root.
 */
export function resolveCliEntry(fromUrl: string = import.meta.url): string {
  const here = dirname(fileURLToPath(fromUrl));
  const candidates = [
    resolve(here, '../gather/cli.mjs'),
    resolve(here, '../../../gather/cli.mjs'),
  ];
  for (const candidate of candidates) {
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- fixed bundled or workspace gather/cli.mjs entrypoint
    if (existsSync(candidate)) return candidate;
  }
  throw new Error('Could not locate gather/cli.mjs relative to @glassworks/gather.');
}
