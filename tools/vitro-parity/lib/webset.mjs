// The stored pictures of Home Assistant's page (lib/webcache.mjs) as a workflow artifact: which sets count, and
// getting one. lib/keptset.mjs decides which a run reads.
//
// An artifact and not a cache entry: GitHub evicts what no run read lately once the caches pass 10 GB, and a nightly's
// set was gone within an hour. A set counts only from a full run of pr.yml on this repository's main whose storing job
// succeeded, never from a pull request or a fork. Whatever else is red there says nothing about Home Assistant's pictures:
// a screen its page didn't draw is never stored (isCacheableWebResult, lib/webcache.mjs). Whatever goes wrong here, the run
// draws every screen afresh and says so; it never fails for it.
//
// CLI, for CI (pr.yml):
//   webset.mjs fetch <folder>     # puts artifact $SET, checked against $DIGEST, into <folder>
//
// Touches: GitHub's API through gh (reads); writes only $RUNNER_TEMP, <folder>, and the job summary.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { appendFileSync, closeSync, mkdtempSync, openSync, readFileSync, readdirSync, renameSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

/** Not `vitro-parity-*`: vitro-parity-issues downloads those. */
export const NAME = 'web-pictures-';
const HASH = /^sha256:[0-9a-f]{64}$/;

/** The job of a full run that stores its set (pr.yml). */
export const STORING_JOB = 'vitro-parity-web-cache';

/** Whether [run] (GitHub's account of it) is one that may store a set: a nightly or manual run of pr.yml on this main. */
export function storesSets(run) {
  return run?.path === '.github/workflows/pr.yml' && run.head_branch === 'main' && ['schedule', 'workflow_dispatch'].includes(run.event)
    && run.repository?.id > 0 && run.repository.id === run.head_repository?.id;
}

/**
 * The newest set for [key] among [artifacts], GitHub's list of those with its name. [runOf] asks for a run by its id and
 * [storedBy] for how its storing job ended: the rest of the run may be red, or still going on.
 */
export function pickSet(key, artifacts, runOf, storedBy) {
  const candidates = artifacts
    .filter((a) => a.name === NAME + key && !a.expired && HASH.test(a.digest ?? '') && a.workflow_run?.head_branch === 'main')
    .sort((a, b) => Date.parse(b.created_at) - Date.parse(a.created_at));
  for (const a of candidates) if (storesSets(runOf(a.workflow_run.id)) && storedBy(a.workflow_run.id) === 'success') return { id: a.id, digest: a.digest, run: a.workflow_run.id, at: a.created_at, drawn: runOf(a.workflow_run.id).created_at };
  return null;
}

export const say = (text) => {
  console.error(text);
  if (process.env.GITHUB_STEP_SUMMARY) appendFileSync(process.env.GITHUB_STEP_SUMMARY, text + '\n\n');
};
export const FRESH = "every screen of Home Assistant's page is drawn afresh";
export const line = (e) => String(e?.message ?? e).split('\n')[0];

/** GitHub gave no answer: that says nothing about whether a set is there. */
export class GitHubError extends Error {}

/** The pauses before a read is tried again, ms. GW_GH_PAUSES (a comma list) is for the tests. */
const PAUSES = (process.env.GW_GH_PAUSES ?? '2000,5000,10000').split(',').map(Number);

/** What another try can mend: a server error, no answer in time, no connection. Not a refusal (403, 404). */
const PASSING = /HTTP 5\d\d|timed? ?out|ETIMEDOUT|ECONNRESET|connection re(?:set|fused)|unexpected EOF|error connecting|TLS handshake/i;

/**
 * `gh api [args]`, read again after a passing error. [what] names the read in the [GitHubError] of one that gave no answer
 * at all. [to] is a file for the answer.
 */
export function ghApi(what, args, { timeout = 60_000, pauses = PAUSES, to = null } = {}) {
  for (let tries = 1; ; tries++) {
    const out = to === null ? 'pipe' : openSync(to, 'w');
    try {
      return execFileSync('gh', ['api', ...args], { encoding: 'utf8', maxBuffer: 16 << 20, timeout, stdio: ['ignore', out, 'pipe'] });
    } catch (e) {
      const said = String(e.stderr ?? '').trim().split('\n').pop() || (e.code === 'ETIMEDOUT' ? `no answer in ${timeout / 1000} s` : line(e));
      const again = (e.code === 'ETIMEDOUT' || PASSING.test(said)) && tries <= pauses.length;
      console.error(`${what}, try ${tries}: ${said}${again ? '; asking again' : ''}`);
      if (!again) throw new GitHubError(`${what}: ${said}${tries > 1 ? `, ${tries} times` : ''}`);
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, pauses[tries - 1]);
    } finally {
      if (out !== 'pipe') closeSync(out);
    }
  }
}

/** GitHub's answers about [repo]'s Actions, each asked once: `artifacts` by name, and the newest `set` for a key. */
export function github(repo) {
  const known = new Map();
  const once = (what, get) => { if (!known.has(what)) known.set(what, get()); return known.get(what); };
  const ask = (path) => once(path, () => JSON.parse(ghApi(path.split('?')[0], [`repos/${repo}/actions/${path}`])));
  // A full run has over 90 jobs. GitHub answered 502 to a page of 100 of them, every time, and 30 in 5 s (2026-12-30).
  const storedBy = (id) => once(`stored ${id}`, () => ghApi(`the jobs of run ${id}`, ['--paginate', `repos/${repo}/actions/runs/${id}/jobs?per_page=30`,
    '-q', `.jobs[] | select(.name == "${STORING_JOB}") | .conclusion`]).trim());
  const artifacts = (name) => ask(`artifacts?name=${name}&per_page=20`).artifacts;
  return { artifacts, set: (key) => pickSet(key, artifacts(NAME + key), (id) => ask(`runs/${id}`), storedBy) };
}

/** Artifact [id] of [repo] as a zip file at [zip]. */
export function downloadTo(repo, id, zip) {
  ghApi(`artifact ${id}`, [`repos/${repo}/actions/artifacts/${id}/zip`], { to: zip, timeout: 300_000, pauses: PAUSES.slice(0, 1) });
}

/** Gets the artifact into [folder], whole and checked, or not at all. */
export function fetchSet(folder, { set, digest, download, temp = process.env.RUNNER_TEMP || tmpdir() }) {
  const dir = mkdtempSync(join(temp, 'web-set-'));
  try {
    const zip = join(dir, 'set.zip');
    if (!/^\d+$/.test(set ?? '') || !HASH.test(digest ?? '')) throw new Error('no set was named');
    download(set, zip);
    const got = `sha256:${createHash('sha256').update(readFileSync(zip)).digest('hex')}`;
    if (got !== digest) throw new Error(`its hash is ${got}, not ${digest}`);
    execFileSync('unzip', ['-q', zip, '-d', join(dir, 'set')]);
    rmSync(folder, { recursive: true, force: true });
    renameSync(join(dir, 'set'), folder);
    return null;
  } catch (e) {
    return line(e);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

const [command, folder] = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url) ? process.argv.slice(2) : [];
if (command === 'fetch' && folder) {
  const why = fetchSet(folder, {
    set: process.env.SET,
    digest: process.env.DIGEST,
    download: (id, zip) => downloadTo(process.env.REPO, id, zip),
  });
  if (!why) {
    const screens = readdirSync(folder).filter((f) => f.endsWith('.json')).length;
    say(`The stored pictures show ${screens} screens of Home Assistant's page. One that isn't among them is drawn afresh.`);
  } else {
    say(`The stored pictures couldn't be used (${why}): ${FRESH}.`);
    console.log(`::warning title=Stored pictures::They couldn't be used, so ${FRESH}.`);
  }
} else if (command !== undefined) {
  console.error('usage: webset.mjs fetch <folder>');
  process.exitCode = 2;
}
