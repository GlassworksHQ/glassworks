// Authorizing a coding agent is an explicit action in the maintainer's authenticated browser.
// No room link, frame publisher token, fingerprint or verification URL grants this access.
import { agentGrant as getGrant, browserLogin, loginById as login, principal, withAgent } from './auth.mjs';
import { readJson } from './handoff.mjs';
import { digest, isReference } from '../public/kiln-report.mjs';

const json = (data, status = 200) => Response.json(data, { status, headers: { 'Cache-Control': 'private, no-store' } });
const deny = () => json({ error: 'Maintainer authorization required' }, 401);
const fingerprint = async (secret) => {
  const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(secret));
  return Array.from(new Uint8Array(hash), (b) => b.toString(16).padStart(2, '0')).join('');
};

async function account(env, id, local, patient = true) {
  const grant = await getGrant(env, id).grant();
  if (!grant?.parent) return;
  const parent = login(env, grant.parent);
  // Asked first too: a revoked agent whose grant is still around must not keep the login alive.
  if (!(await parent.hasAgent(id))) return;
  const user = local ? { id: 'demo', login: 'Local maintainer', until: grant.expires } : await parent.identify(true, { patient });
  if (!user || !(await parent.hasAgent(id))) return;
  return { ...user, delegated: id, until: Math.min(grant.expires, user.until, Date.now() + 60_000) };
}

// A room asks this for each message, and everybody in it waits for the answer.
export async function activeAgent(env, id, local) {
  return Boolean(await account(env, id, local, false));
}

export async function access(req, env, url, local) {
  const origin = req.headers.get('Origin');
  const secret = req.headers.get('X-Gather-Agent');
  if (secret) {
    if (origin || req.headers.has('Cookie') || !digest(secret)) return deny();
    const id = await fingerprint(secret);
    const stub = getGrant(env, id);
    if (req.method === 'POST') {
      if (!(await stub.challenge())) return json({ error: 'Start a new authorization.' }, 409);
      return json({ id }, 201);
    }
    if (req.method === 'DELETE') {
      await stub.clear();
      return json({ revoked: true });
    }
    const user = req.method === 'GET' && (await account(env, id, local));
    if (user) return json({ login: user.login });
    return json({ error: 'Maintainer authorization required', ended: await stub.ended() }, 401);
  }
  if (req.headers.get('X-Gather') !== 'access' || (origin && origin !== url.origin)) return deny();
  const user = await principal(req, env);
  const parentId = user && (await browserLogin(req, env));
  if (!parentId) return deny();
  const parent = login(env, parentId);
  const activeAgents = async () => {
    const ids = await parent.agents();
    const live = [];
    for (const id of ids) {
      const grant = await getGrant(env, id).grant();
      if (grant?.parent === parentId) live.push(id);
      else await parent.removeAgent(id);
    }
    return live;
  };
  const clearOwnedGrant = (id, why) => getGrant(env, id).release(parentId, why);
  if (req.method === 'GET') {
    const agents = await activeAgents();
    return json({ login: user.login, agents, active: agents.at(-1) ?? null });
  }
  if (req.method !== 'POST' || origin !== url.origin) return deny();
  const body = await readJson(req, 512);
  if (body?.op === 'revoke') {
    if (body.id !== undefined && !digest(body.id)) return json({ error: 'Invalid agent.' }, 400);
    const { removed } = await parent.removeAgent(body.id ?? null);
    for (const id of removed) await clearOwnedGrant(id, 'revoked');
    const agents = await activeAgents();
    return json({ login: user.login, agents, active: agents.at(-1) ?? null, revoked: true });
  }
  if (body?.op !== 'authorize' || !digest(body.id))
    return json({ error: 'This approval is no longer available.' }, 409);
  // Prune expired or self-revoked agents before adding so dead entries never evict a live agent.
  await activeAgents();
  if (!(await getGrant(env, body.id).approve(parentId)))
    return json({ error: 'This approval is no longer available.' }, 409);
  const added = await parent.addAgent(body.id, undefined, local);
  if (!added.agents.includes(body.id)) await clearOwnedGrant(body.id);
  for (const old of added.evicted) await clearOwnedGrant(old, 'limit');
  const agents = await activeAgents();
  // Somebody signed out or revoked it meanwhile.
  if (!agents.includes(body.id)) return json({ error: 'This approval is no longer available.' }, 409);
  return json({ login: user.login, agents, active: body.id });
}

// Only the fixed, existing maintainer endpoints can be called this way. In particular this
// cannot mint another grant, become an owner, act on the owner's receipt or submit statistics.
function permitted(path, method) {
  if (method === 'GET')
    return (
      ['/workspace', '/seat', '/revisions', '/integrations', '/kiln-beta', '/kiln-stats', '/kiln-reports'].includes(
        path,
      ) ||
      /^\/kiln-reports\/[0-9a-f]{32}(?:\/boot)?$/.test(path) ||
      (path.startsWith('/kiln-reports/') && isReference(path.slice(14))) ||
      /^\/artifacts\/[a-f0-9-]{36}$/.test(path)
    );
  if (method === 'POST')
    return ['/rooms', '/rooms/frame', '/workspace/frame', '/github'].includes(path) || /^\/kiln-reports\/[0-9a-f]{32}$/.test(path);
  if (method === 'PUT') return /^\/transfer\/(?:stage|share|[a-f0-9-]{36})$/.test(path);
  return method === 'DELETE' && /^\/artifacts\/[a-f0-9-]{36}$/.test(path);
}

export async function asMaintainer(req, env, url, local) {
  if (req.headers.has('Origin') || req.headers.has('Cookie')) return;
  const socket = url.pathname === '/maintainer-events';
  let secret = req.headers.get('X-Gather-Agent');
  const headers = new Headers(req.headers);
  if (socket) {
    const match = /^gather,\s*([a-f0-9]{64}),\s*delegate\.([a-f0-9]{64})$/.exec(
      headers.get('Sec-WebSocket-Protocol') ?? '',
    );
    if (secret || !match || req.method !== 'GET' || headers.get('Upgrade') !== 'websocket') return;
    secret = match[2];
    headers.set('Sec-WebSocket-Protocol', 'gather, ' + match[1]);
    url.pathname = '/events';
  } else if (!permitted(url.pathname, req.method)) return;
  if (!digest(secret)) return;
  const user = await account(env, await fingerprint(secret), local);
  if (!user) return;
  headers.delete('X-Gather-Agent');
  headers.set('Origin', url.origin);
  headers.set('X-Gather', 'inbox');
  return withAgent(new Request(url, { method: req.method, headers, body: req.body }), user);
}
