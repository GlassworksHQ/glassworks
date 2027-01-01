import { redact } from '../../../tools/remote-bench/policy.mjs';

const source = 'GlassworksHQ/glassworks';
const archive = 'GlassworksHQ/glassworks-private-bins';
const prefixes = {
  'aqara-s1-plus': 's1',
  'sonoff-nspanel-pro-120': 'nspanel-pro-120',
  'shelly-wall-display-xl': 'shelly-xl',
  'lululemon-mirror': 'mirror',
};
const response = (body, status = 200) => Response.json(body, { status, headers: { 'Cache-Control': 'no-store' } });
async function github(path, token, method = 'GET', data, upload = false) {
  const headers = { 'User-Agent': 'Glassworks-Gather', Accept: 'application/vnd.github+json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  if (data) headers['Content-Type'] = upload ? 'application/octet-stream' : 'application/json';
  const url = (upload ? 'https://uploads.github.com/repos/' : 'https://api.github.com/repos/') + path;
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- the host is one of two fixed GitHub API bases
  const res = await fetch(url, {
    method,
    headers,
    redirect: 'manual',
    signal: AbortSignal.timeout(upload ? 90000 : 10000),
    body: upload ? data : data && JSON.stringify(data),
  });
  if (!res.ok) throw Error('GitHub request failed');
  return res.json();
}
export function frameAsset(sha, id, file) {
  if (
    !/^[a-f0-9]{40}$/.test(sha) ||
    !/^[a-z0-9][a-z0-9.-]{0,80}$/.test(id) ||
    !['render.webp', 'frame.json'].includes(file)
  )
    throw Error('Invalid frame asset');
  const url = new URL('https://raw.githubusercontent.com');
  url.pathname = '/' + source + '/' + sha + '/frames/' + id + '/design/' + file;
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- Fixed raw.githubusercontent.com origin, validated SHA and frame slug, two file names, no redirects.
  return fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(7000) });
}

// A research PR may have no design yet. Only read data from the pinned
// public revision. Never send the maintainer's token to raw content.
export async function pullDesign(number, id, token) {
  const pr = await github(source + '/pulls/' + number, token);
  if (pr.number !== number || !/^[a-f0-9]{40}$/.test(pr.head?.sha)) throw Error('Invalid PR');
  const response = await frameAsset(pr.head.sha, id, 'frame.json');
  if (response.status === 404) return null;
  if (!response.ok || Number(response.headers.get('Content-Length')) > 131072) throw Error('Design unavailable');
  const data = await response.json();
  if (data.id !== id) throw Error('Unexpected design');
  return data;
}

export async function revisions(frame, token) {
  try {
    const commits = await github(source + '/commits?per_page=3&path=frames/' + encodeURIComponent(frame) + '/', token);
    return response(
      commits
        .filter((c) => /^[0-9a-f]{40}$/.test(c.sha))
        .slice(0, 3)
        .map((c) => ({ sha: c.sha, title: redact(c.commit.message.split('\n')[0]).slice(0, 96) })),
    );
  } catch {
    return response([], 503);
  }
}
export function reference(raw) {
  if (typeof raw !== 'string') return;
  const match = raw
    .trim()
    .match(/^(?:#|https:\/\/github\.com\/GlassworksHQ\/glassworks\/(issues|pull)\/)?([1-9]\d{0,8})\/?$/i);
  if (match) return { number: Number(match[2]), kind: match[1]?.toLowerCase() };
}
async function lookup(raw, token) {
  const parsed = reference(raw);
  if (!parsed) return;
  const item = await github(source + '/issues/' + parsed.number, token);
  const kind = item.pull_request ? 'pull' : 'issues';
  if (
    (parsed.kind && parsed.kind !== kind) ||
    item.number !== parsed.number ||
    item.html_url !== 'https://github.com/' + source + '/' + kind + '/' + parsed.number
  )
    return;
  return {
    number: parsed.number,
    kind,
    title: redact(item.title).slice(0, 160),
    state: item.pull_request?.merged_at ? 'merged' : item.state,
  };
}
async function archiveAccess(token) {
  const repo = await github(archive, token);
  return repo.full_name === archive && repo.visibility === 'private' && repo.permissions?.push === true;
}
export async function integrationCheck(token) {
  // Probe the caller's actual app grants without sending any room data to GitHub.
  const [issues, archivePush] = await Promise.all([
    github(source + '/issues?per_page=1', token)
      .then(Array.isArray)
      .catch(() => false),
    archiveAccess(token).catch(() => false),
  ]);
  return response({ issues, archivePush });
}
export async function githubAction(stub, key, user, b, env) {
  // A page that hears 401 goes back to the sign-in. Not every 403 below means that.
  if (!user) return response({ error: 'Sign in required' }, 401);
  if (!b || !(await stub.manages(key, user.id))) return response({ error: 'Room access required.' }, 403);
  if (b.op === 'link' || b.op === 'unlink') {
    try {
      const ref = b.op === 'link' ? await lookup(b.ref, user.token) : reference(b.ref);
      if (!ref) return response({ error: 'Use a Glassworks issue or pull request URL or number.' }, 400);
      if (!(await stub.link(key, user.id, ref, b.op === 'unlink')))
        return response({ error: 'Room unavailable or link limit reached.' }, 409);
      return response({ ok: true });
    } catch {
      return response({ error: 'Could not verify this issue or pull request on GitHub.' }, 422);
    }
  }
  if (
    !user.token ||
    !env.FILES ||
    !['draft', 'publish'].includes(b.op) ||
    b.confirm !== true ||
    typeof b.version !== 'string' ||
    // eslint-disable-next-line security/detect-unsafe-regex -- each repeat starts with a literal dot: linear
    !/^\d+(?:\.\d+){1,3}$/.test(b.version)
  )
    return response({ error: 'Review the stock image, version and destination with a signed-in maintainer.' }, 400);
  let claim, releaseId;
  try {
    if (!(await archiveAccess(user.token)))
      return response({ error: 'Write access to the private firmware archive is required.' }, 403);
    claim = await stub.claimArchive(key, user.id, b);
    if (!claim)
      return response({ error: 'No eligible approved image, or this release is already being handled.' }, 409);
    if (claim.moved) {
      claim = undefined;
      return response({ error: 'The session is filed under another frame now. Check it and confirm again.' }, 409);
    }
    const { frame, file } = claim;
    // The session may have moved to another frame since the draft. Its release keeps its name.
    const tag = file.release?.tag ?? (prefixes[frame] ?? frame) + '-stock-' + b.version;
    const manifest = new TextEncoder().encode(file.sha + '  boot.img\n');
    const sum = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', manifest)), (v) =>
      v.toString(16).padStart(2, '0'),
    ).join('');
    const releases = archive + '/releases';
    if (b.op === 'draft') {
      const object = await env.FILES.get(file.object);
      if (!object || object.size !== file.size || object.checksums.toJSON().sha256 !== file.sha)
        throw Error('Unverified image');
      const draft = await github(releases, user.token, 'POST', {
        tag_name: tag,
        name: frame + ' · Stock ' + b.version,
        body: 'Stock image for ' + frame + '. Verify SHA256SUMS before use.',
        draft: true,
        make_latest: 'false',
      });
      if (!draft.draft || !Number.isSafeInteger(draft.id)) throw Error('Invalid draft');
      releaseId = draft.id;
      const dest = releases + '/' + releaseId + '/assets?name=';
      await github(dest + 'boot.img', user.token, 'POST', object.body, true);
      await github(dest + 'SHA256SUMS', user.token, 'POST', manifest, true);
    } else releaseId = file.release.id;
    const releasePath = releases + '/' + releaseId;
    const check = await github(releasePath, user.token);
    if (
      !check.draft ||
      check.tag_name !== tag ||
      check.assets?.length !== 2 ||
      !check.assets.some((a) => a.name === 'boot.img' && a.size === file.size && a.digest === 'sha256:' + file.sha) ||
      !check.assets.some((a) => a.name === 'SHA256SUMS' && a.digest === 'sha256:' + sum)
    )
      throw Error('Digest mismatch');
    if (b.op === 'publish') {
      const published = await github(releasePath, user.token, 'PATCH', { draft: false, make_latest: 'false' });
      if (published.draft !== false || published.id !== releaseId) throw Error('Publish not confirmed');
    }
    await stub.finishArchive(claim.lock, { id: releaseId, tag, version: b.version, published: b.op === 'publish' });
    return response({ ok: true });
  } catch {
    if (claim) await stub.finishArchive(claim.lock, null);
    return response(
      {
        error: claim
          ? 'GitHub could not confirm the release. Inspect the private drafts before retrying.'
          : 'Cannot access the private GitHub archive.',
      },
      502,
    );
  }
}
