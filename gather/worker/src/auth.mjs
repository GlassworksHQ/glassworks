import { mergeScripts } from '../../checks/frames.mjs';
import { DurableObject } from 'cloudflare:workers';

const appOrigin = 'https://gather.glassworks.dev';
const callback = appOrigin + '/auth/callback';
const github = 'https://github.com/login/oauth/';
const repo = 'GlassworksHQ/glassworks';
// GitHub App user tokens last eight hours. Stay just inside that, so a long
// bring-up is not interrupted by an hourly sign-in.
const lifetime = 8 * 3600 - 300;
const recheckMs = 60000;
const graceMs = 10 * 60000;
const handshake = '__Host-gather-login';
const session = '__Host-gather';
const allowed = new Set(['maintain', 'admin']);
const random = () => base64url(crypto.getRandomValues(new Uint8Array(32)));
function base64url(bytes) {
  return btoa(String.fromCharCode(...bytes))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replaceAll('=', '');
}
function value(req, name) {
  const raw = (req.headers.get('cookie') || '')
    .split(/;\s*/)
    .find((c) => c.startsWith(name + '='))
    ?.slice(name.length + 1);
  return /^[\w-]{43}$/.test(raw || '') ? raw : undefined;
}
function cookie(name, key = '', seconds = 0) {
  return name + '=' + key + '; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=' + seconds;
}
function redirect(location, ...cookies) {
  const headers = new Headers({ Location: location, 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer' });
  for (const c of cookies) headers.append('Set-Cookie', c);
  return new Response(null, { status: 303, headers });
}
const authObject = (env, key) => env.LOGINS.get(env.LOGINS.idFromName(key));
// A delegated request is constructed by the Worker after validating its private credential.
// No request header on its own can select an account or provide a GitHub access token.
const delegated = new WeakMap();
export function withAgent(req, user) {
  delegated.set(req, user);
  return req;
}
export function browserLogin(req, env) {
  const key = local(new URL(req.url), env) ? 'local-approval' : value(req, session);
  if (key) return env.LOGINS.idFromName(key).toString();
}
export const hosted = (url, env) =>
  url.origin === appOrigin && env.LOCAL_DEMO !== '1' && !!env.GITHUB_CLIENT_ID && !!env.GITHUB_CLIENT_SECRET;
export const local = (url, env) =>
  env.LOCAL_DEMO === '1' && /^http:\/\/(?:127\.0\.0\.1|localhost):\d+$/.test(url.origin);

async function api(path, token) {
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- the host is fixed to api.github.com and the login in the path is validated
  const res = await fetch('https://api.github.com/' + path, {
    headers: {
      Authorization: 'Bearer ' + token,
      Accept: 'application/vnd.github+json',
      'User-Agent': 'Glassworks-Gather',
    },
    redirect: 'manual',
    signal: AbortSignal.timeout(6000),
  });
  if (!res.ok) throw Object.assign(Error('Cannot verify GitHub access'), { status: res.status });
  return res.json();
}
async function permission(token) {
  const user = await api('user', token);
  if (!Number.isSafeInteger(user.id) || !/^[a-z0-9-]{1,39}$/i.test(user.login)) return null;
  const access = await api('repos/' + repo + '/collaborators/' + user.login + '/permission', token);
  if (!allowed.has(access.role_name) || access.user?.id !== user.id) return null;
  return { id: String(user.id), login: user.login };
}

// Only opaque random keys reach the browser. A login and an authorization attempt
// use separate object names, so replaying a consumed callback cannot resume a session.
export class Login extends DurableObject {
  async begin(state, verifier) {
    const expires = Date.now() + 600000;
    await this.ctx.storage.setAlarm(expires);
    await this.ctx.storage.put('attempt', { state, verifier, expires });
  }
  async consume(state) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const attempt = await this.ctx.storage.get('attempt');
      if (!attempt || attempt.expires <= Date.now() || state !== attempt.state) return null;
      await this.ctx.storage.deleteAll();
      return attempt.verifier;
    });
  }
  async signIn(token, seconds) {
    const user = await permission(token);
    if (!user) return false;
    const now = Date.now();
    const expires = now + seconds * 1000;
    await this.ctx.storage.setAlarm(expires);
    await this.ctx.storage.put('session', { token, user, expires, checked: now });
    return true;
  }
  async identify(includeToken = false) {
    const current = await this.ctx.storage.get('session');
    if (!current || current.expires <= Date.now()) return null;
    let user = current.user;
    const now = Date.now();
    // Uploads and downloads arrive in many parts. Recheck the role once a minute
    // rather than on each part, and ride out a short GitHub outage. A definite
    // refusal still ends the session at once.
    if (!(now - current.checked < recheckMs)) {
      try {
        user = await permission(current.token);
      } catch (error) {
        const refused =
          [401, 403, 404].includes(error.status) && !(error.status === 403 && now - current.checked < graceMs);
        if (refused) user = null;
        else if (!(now - current.checked < graceMs)) throw error;
      }
      if (!user || user.id !== current.user.id) {
        await this.clear();
        return null;
      }
      // Somebody may have signed out during the check. Never write a session back.
      const still = await this.ctx.storage.get('session');
      if (still?.token !== current.token) return null;
      if (user !== current.user) await this.ctx.storage.put('session', { ...still, checked: now });
    }
    return {
      ...user,
      ...(includeToken ? { token: current.token } : {}),
      until: Math.min(current.expires, Date.now() + 300000),
    };
  }
  async clear() {
    await this.ctx.storage.deleteAll();
  }
  // Pending challenges live in their own objects, under a hash of the agent's secret.
  // A grant refers to the browser Login object, never to its cookie or GitHub token.
  async challenge() {
    return this.ctx.blockConcurrencyWhile(async () => {
      if (await this.ctx.storage.get('delegation')) return false;
      const expires = Date.now() + 5 * 60_000;
      await this.ctx.storage.setAlarm(expires);
      await this.ctx.storage.put('delegation', { expires });
      return true;
    });
  }
  async approve(parent) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const pending = await this.ctx.storage.get('delegation');
      if (!pending || pending.parent || pending.expires <= Date.now()) return false;
      const expires = Date.now() + lifetime * 1000;
      await this.ctx.storage.setAlarm(expires);
      await this.ctx.storage.put('delegation', { parent, expires });
      return true;
    });
  }
  async grant() {
    const grant = await this.ctx.storage.get('delegation');
    return grant?.expires > Date.now() ? grant : null;
  }
  async agents() {
    const list = await this.ctx.storage.get('agents');
    if (Array.isArray(list)) return list.filter((x) => typeof x === 'string');
    const legacy = await this.ctx.storage.get('agent');
    return typeof legacy === 'string' ? [legacy] : [];
  }
  async hasAgent(id) {
    return (await this.agents()).includes(id);
  }
  async addAgent(id, max = 10) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const list = (await this.agents()).filter((x) => x !== id);
      list.push(id);
      const evicted = list.length > max ? list.splice(0, list.length - max) : [];
      await this.ctx.storage.put('agents', list);
      await this.ctx.storage.delete('agent');
      return { agents: list, evicted };
    });
  }
  async removeAgent(id) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const list = await this.agents();
      if (!id) {
        await this.ctx.storage.delete('agents');
        await this.ctx.storage.delete('agent');
        return { removed: list, agents: [] };
      }
      const next = list.filter((x) => x !== id);
      if (next.length) await this.ctx.storage.put('agents', next);
      else await this.ctx.storage.delete('agents');
      await this.ctx.storage.delete('agent');
      return { removed: list.includes(id) ? [id] : [], agents: next };
    });
  }
  alarm() {
    return this.clear();
  }
}

export async function principal(req, env, includeToken = false) {
  const agent = delegated.get(req);
  if (agent) {
    const { token, ...user } = agent;
    return includeToken ? agent : user;
  }
  if (local(new URL(req.url), env)) return { id: 'demo', login: 'Local maintainer', until: Date.now() + 3600000 };
  const key = value(req, session);
  if (!key) return null;
  try {
    return await authObject(env, key).identify(includeToken);
  } catch {
    return null;
  }
}

export async function auth(req, env) {
  const url = new URL(req.url);
  if (!hosted(url, env)) return new Response(null, { status: 404 });
  if (url.pathname === '/auth/logout' && req.method === 'POST' && req.headers.get('Origin') === appOrigin) {
    const key = value(req, session);
    if (key) await authObject(env, key).clear();
    return redirect('/', cookie(session));
  }
  if (req.method !== 'GET') return new Response(null, { status: 405 });
  if (url.pathname === '/auth/login') {
    const key = random(),
      state = random(),
      verifier = random();
    const challenge = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier));
    await authObject(env, key).begin(state, verifier);
    const args = new URLSearchParams({
      client_id: env.GITHUB_CLIENT_ID,
      redirect_uri: callback,
      state,
      code_challenge: base64url(new Uint8Array(challenge)),
      code_challenge_method: 'S256',
    });
    return redirect(github + 'authorize?' + args, cookie(handshake, key, 600));
  }
  const denied = () => redirect('/?access=denied', cookie(handshake));
  if (url.pathname !== '/auth/callback') return new Response(null, { status: 404 });
  const key = value(req, handshake),
    code = url.searchParams.get('code');
  if (!key || !code) return denied();
  try {
    const verifier = await authObject(env, key).consume(url.searchParams.get('state'));
    if (!verifier) return denied();
    const response = await fetch(github + 'access_token', {
      method: 'POST',
      headers: { Accept: 'application/json' },
      body: new URLSearchParams({
        client_id: env.GITHUB_CLIENT_ID,
        client_secret: env.GITHUB_CLIENT_SECRET,
        code,
        code_verifier: verifier,
        redirect_uri: callback,
      }),
      redirect: 'manual',
      signal: AbortSignal.timeout(6000),
    });
    const grant = response.ok ? await response.json() : {};
    const token = grant.access_token;
    const next = random();
    const seconds = Math.min(lifetime, Number(grant.expires_in) > 600 ? Number(grant.expires_in) - 300 : lifetime);
    if (typeof token !== 'string' || !token || !(await authObject(env, next).signIn(token, seconds))) return denied();
    return redirect('/', cookie(handshake), cookie(session, next, seconds));
  } catch {
    return denied();
  }
}

// Index the team's active sessions. No transcripts or owner credentials.
export class Workspace extends DurableObject {
  async frames() {
    return [...(await this.ctx.storage.list({ prefix: 'frame:' })).values()];
  }
  async putFrame(frame) {
    return this.ctx.storage.transaction(async (tx) => {
      const key = 'frame:' + frame.id;
      const prior = await tx.get(key);
      if (!prior && (await tx.list({ prefix: 'frame:', limit: 100 })).size >= 100) return false;
      const scripts = mergeScripts(prior?.scripts, frame.scripts);
      if (scripts.length > 12) return false;
      await tx.put(key, { ...prior, ...frame, scripts });
      return true;
    });
  }

  async list() {
    const now = Date.now();
    return [...(await this.ctx.storage.list()).values()]
      .filter((row) => row.expires > now)
      .sort((a, b) => b.expires - a.expires);
  }
  async add(row) {
    await this.ctx.storage.put(row.key.slice(0, 24), row);
    if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(row.expires);
  }
  async summary(id, fields) {
    const row = await this.ctx.storage.get(id);
    if (row) await this.ctx.storage.put(id, { ...row, ...fields });
  }
  async remove(id) {
    await this.ctx.storage.delete(id);
  }
  async alarm() {
    const now = Date.now();
    let next = Infinity;
    for (const [id, row] of await this.ctx.storage.list()) {
      if (row.expires <= now) await this.remove(id);
      else next = Math.min(next, row.expires);
    }
    if (Number.isFinite(next)) await this.ctx.storage.setAlarm(next);
  }
}
