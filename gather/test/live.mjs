// Start a throwaway local Worker, run the live tests against it, stop it.
import { spawn } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';

const port = process.env.GATHER_PORT || '8794';
const cwd = fileURLToPath(new URL('../worker/', import.meta.url));
const store = mkdtempSync(join(tmpdir(), 'gather-live-'));
const args = ['dev', '--ip', '127.0.0.1', '--port', port, '--var', 'LOCAL_DEMO:1', '--persist-to', store];
const worker = spawn('node_modules/.bin/wrangler', args, { cwd, stdio: 'ignore', detached: true });
const stop = () => {
  try {
    process.kill(-worker.pid, 'SIGKILL');
  } catch {
    /* Already gone. */
  }
  rmSync(store, { recursive: true, force: true });
};
process.on('exit', stop);
const ready = () =>
  fetch('http://127.0.0.1:' + port + '/health').then(
    (r) => r.ok,
    () => false,
  );
for (let i = 0; !(await ready()); i++) {
  if (i > 120 || worker.exitCode !== null) throw Error('The local Worker did not start.');
  await delay(250);
}
const test = spawn(process.execPath, ['--test', '../test/live-ui.test.mjs'], {
  cwd,
  stdio: 'inherit',
  env: { ...process.env, GATHER_LIVE_TEST: '1', GATHER_PORT: port },
});
test.on('exit', (code) => process.exit(code ?? 1));
