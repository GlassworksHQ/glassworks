// Look up an installer, never accept an installer URL from a frame or PR.
export const betaSchema = {
  pr: { type: 'integer', minimum: 1, maximum: 999999999 },
  frame: {
    type: 'string',
    pattern: '^[a-z0-9][a-z0-9.-]{0,80}$',
    description: 'Frame folder name, for example generic-android.',
  },
};

export async function kilnBeta({ pr, frame }, token) {
  if (
    !Number.isInteger(pr) ||
    pr < 1 ||
    pr > 999999999 ||
    typeof frame !== 'string' ||
    !/^[a-z0-9][a-z0-9.-]{0,80}$/.test(frame)
  )
    throw Error('Invalid PR or frame.');
  const repo = 'GlassworksHQ/glassworks';
  async function get(path, query = {}) {
    const headers = { 'User-Agent': 'Glassworks-Gather' };
    if (token) headers.Authorization = 'Bearer ' + token;
    const url = new URL('https://api.github.com');
    url.pathname = '/repos/' + repo + path;
    url.search = new URLSearchParams(query).toString();
    // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- Only pathname and search are set on the fixed GitHub API origin. Redirects are not followed.
    const r = await fetch(url, {
      headers,
      redirect: 'manual',
      signal: AbortSignal.timeout(6000),
    });
    if (!r.ok) throw Error('Cannot verify the Kiln preview.');
    return r.json();
  }
  const pull = await get('/pulls/' + pr);
  const sha = pull.head?.sha;
  const author = pull.user?.login;
  const assoc = pull.author_association;
  if (
    pull.state !== 'open' ||
    pull.base?.ref !== 'main' ||
    pull.head?.repo?.full_name?.toLowerCase() !== repo.toLowerCase() ||
    !/^[a-f0-9]{40}$/.test(sha)
  )
    return { ready: false, reason: 'Requires an open Glassworks PR targeting main.' };
  if (
    typeof author !== 'string' ||
    !/^[a-z0-9-]{1,39}$/i.test(author) ||
    !['OWNER', 'MEMBER', 'COLLABORATOR'].includes(assoc)
  )
    return { ready: false, reason: 'Only pull requests authored by a maintainer can be used as a Kiln beta.' };
  if (token) {
    const access = await get('/collaborators/' + encodeURIComponent(author) + '/permission');
    if (!['maintain', 'admin'].includes(access.role_name))
      return { ready: false, reason: 'Only pull requests authored by a maintainer can be used as a Kiln beta.' };
  }
  const environment = 'kiln-beta-' + pr + '-' + frame;
  const pending = {
    ready: false,
    pr,
    frame,
    sha,
    workflow: 'https://github.com/' + repo + '/actions/workflows/kiln-beta.yml',
  };
  const list = await get('/deployments', { sha, environment, task: 'kiln-beta' });
  const deployment = list.find(
    (entry) =>
      entry.task === 'kiln-beta' &&
      entry.environment === environment &&
      entry.sha === sha &&
      entry.creator?.login === 'github-actions[bot]' &&
      Number.isSafeInteger(entry.id),
  );
  if (!deployment) return pending;
  const [last] = await get('/deployments/' + deployment.id + '/statuses', { per_page: '1' });
  if (last?.state !== 'success' || last.creator?.login !== 'github-actions[bot]') return pending;
  const route = deployment.payload?.route ?? '/' + frame;
  if (typeof route !== 'string' || !/^\/[a-z0-9][a-z0-9.-]{0,80}$/.test(route)) return pending;
  const link = new URL(last.environment_url);
  const sameOrigin = link.origin === 'https://kiln.glassworks.dev' && link.href === `${link.origin}/beta/${pr}${route}`;
  const legacyPreview = /^https:\/\/[a-z0-9-]+\.vercel\.app$/.test(link.origin) && link.href === link.origin + route;
  if (!sameOrigin && !legacyPreview) return pending;
  return { ready: true, pr, frame, sha, url: link.href };
}
