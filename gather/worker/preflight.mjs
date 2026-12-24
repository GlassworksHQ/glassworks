// Check the dedicated bucket before attaching the upload-capable Worker to a domain.
// Match the local, lockfile-pinned Wrangler output and fail closed on unknown output.
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';

// eslint-disable-next-line security/detect-non-literal-fs-filename -- the wrangler.json next to this script
const config = JSON.parse(readFileSync(new URL('wrangler.json', import.meta.url)));
const bucket = config.r2_buckets.find((binding) => binding.binding === 'FILES').bucket_name;
const cli = fileURLToPath(new URL('node_modules/wrangler/bin/wrangler.js', import.meta.url));
function wrangler(...args) {
  const result = spawnSync(process.execPath, [cli, 'r2', 'bucket', ...args], {
    cwd: import.meta.dirname,
    encoding: 'utf8',
    timeout: 30000,
    env: { ...process.env, NO_COLOR: '1', WRANGLER_SEND_METRICS: 'false' },
  });
  if (result.status !== 0) {
    const output = result.stdout + '\n' + result.stderr;
    if (output.includes('10042'))
      throw Error('Enable R2 in the Cloudflare dashboard before creating the Gather bucket.');
    if (output.includes('10006')) throw Error('The Gather bucket does not exist or is inaccessible.');
    throw Error('Could not verify R2 ' + args[0] + '. Check the Wrangler account and permissions.');
  }
  return result.stdout;
}

export function verifyStorage(run = wrangler) {
  if (bucket !== 'glassworks-gather-temporary') throw Error('Unexpected bucket name.');
  run('list');
  const publicUrl = run('dev-url', 'get', bucket);
  if (!publicUrl.includes('Public access via the r2.dev URL is disabled.'))
    throw Error('Disable the public bucket URL.');
  if (!run('domain', 'list', bucket).includes('There are no custom domains connected to this bucket.'))
    throw Error('The Gather bucket must not have any public domains.');
  const rules = run('lifecycle', 'list', bucket).split(/\r?\n\s*\r?\n/);
  const expires = rules.some(
    (rule) =>
      /^\s*enabled:\s*Yes\s*$/im.test(rule) &&
      /^\s*prefix:\s*\(all prefixes\)\s*$/im.test(rule) &&
      /^\s*action:\s*Expire objects after 1 days?(?:,|\s*$)/im.test(rule),
  );
  if (!expires) throw Error('A one-day expiry rule covering the entire Gather bucket is required.');
}
if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  try {
    verifyStorage();
    console.log('Gather R2 checks passed.');
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
