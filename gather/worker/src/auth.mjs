import { mergeScripts } from '../../checks/frames.mjs';
import { DurableObject } from 'cloudflare:workers';
import { lengthen } from './idle.mjs';

const appOrigin = 'https://gather.glassworks.dev';
const callback = appOrigin + '/auth/callback';
const github = 'https://github.com/login/oauth/';
const repo = 'GlassworksHQ/glassworks';
// GitHub App user tokens last eight hours and come with a refresh token that lasts six months
// and works once. A login renews itself with it, so it only ends after six months without use.
const renewMs = 10 * 60000;
const retryMs = 30000;
// A role check makes two calls of up to six seconds. A token this close to its end may end between them.
const endingMs = 30000;
// A token GitHub sends without an expiry gets the same half year, counted from its last use.
const idleMs = 180 * 24 * 3600000;
// Browsers keep a cookie for 400 days at most. However much it is used, a login ends then too,
// so neither it nor its agents outlive the page that can end them.
const longest = 400 * 24 * 3600;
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

// One coding agent's grant, in an object named after the hash of its secret.
export const agentGrant = (env, id) => env.LOGINS.get(env.LOGINS.idFromName('coding-agent:' + id));

// Trade a sign-in code or a refresh token for tokens. GitHub reports a refusal in the body, with a 200.
async function exchange(env, fields) {
  const response = await fetch(github + 'access_token', {
    method: 'POST',
    headers: { Accept: 'application/json' },
    body: new URLSearchParams({
      client_id: env.GITHUB_CLIENT_ID,
      client_secret: env.GITHUB_CLIENT_SECRET,
      ...fields,
    }),
    redirect: 'manual',
    signal: AbortSignal.timeout(6000),
  });
  if (response.status >= 500) throw Error('GitHub is unavailable');
  return response.json();
}
// What a login keeps of GitHub's answer. `access` is when the token ends, null if it never does.
// `expires` is when the login ends unless it is renewed.
function tokens(grant) {
  const { access_token: token, refresh_token: refresh } = grant;
  if (typeof token !== 'string' || !token) return null;
  const now = Date.now();
  const end = (seconds) => (Number(seconds) > 0 ? now + Number(seconds) * 1000 : null);
  const access = end(grant.expires_in);
  if (access && typeof refresh === 'string' && refresh)
    return { token, refresh, access, expires: end(grant.refresh_token_expires_in) ?? now + idleMs };
  return { token, refresh: null, access, expires: access ? access - 300000 : now + idleMs };
}
// Logins from before tokens were renewed have no `access`. They keep their fixed end.
const renews = (login) => !!login?.refresh || login?.access === null;
const expiring = (login, now) => !!login.refresh && login.access - now < renewMs;
// Best effort. The login is already gone here, whatever GitHub answers.
async function revoke(env, token) {
  try {
    const { GITHUB_CLIENT_ID: app, GITHUB_CLIENT_SECRET: secret } = env;
    await api('applications/' + encodeURIComponent(app) + '/token', 'Basic ' + btoa(app + ':' + secret), {
      method: 'DELETE',
      body: JSON.stringify({ access_token: token }),
    });
  } catch {
    /* The token ends by itself. */
  }
}

async function api(path, authorization, init) {
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- the host is fixed to api.github.com and the path holds a validated login or our own client id
  const res = await fetch('https://api.github.com/' + path, {
    ...init,
    headers: {
      Authorization: authorization,
      Accept: 'application/vnd.github+json',
      'User-Agent': 'Glassworks-Gather',
      ...(init?.body ? { 'Content-Type': 'application/json' } : {}),
    },
    redirect: 'manual',
    signal: AbortSignal.timeout(6000),
  });
  if (!res.ok) throw Object.assign(Error('Cannot verify GitHub access'), { status: res.status, ...(await reason(res)) });
  return res.status === 204 ? null : res.json();
}
// Whether GitHub refused for sure, or how long it wants us to wait. Neither means an outage.
async function reason(res) {
  if ([401, 404].includes(res.status)) return { refused: true };
  if (![403, 429].includes(res.status)) return {};
  // A 403 can be a rate limit too, and a secondary one may only say so in its message.
  const { message } = (await res.json().catch(() => null)) ?? {};
  const after = res.headers.get('Retry-After');
  const spent = res.headers.get('X-RateLimit-Remaining') === '0';
  if (res.status === 429 || after || spent || /rate limit|abuse/i.test(message)) {
    // GitHub bans apps that keep asking while limited, and wants them to wait at least a minute.
    const reset = spent ? Number(res.headers.get('X-RateLimit-Reset')) * 1000 - Date.now() : 0;
    const wait = Number(after) * 1000 || reset || 0;
    return { wait: Math.min(Math.max(wait, 60000), 3600000) };
  }
  // GitHub explains a refusal. A page from something in front of it says nothing about the role.
  return { refused: typeof message === 'string' };
}
async function permission(token) {
  const user = await api('user', 'Bearer ' + token);
  if (!Number.isSafeInteger(user.id) || !/^[a-z0-9-]{1,39}$/i.test(user.login)) return null;
  const access = await api('repos/' + repo + '/collaborators/' + user.login + '/permission', 'Bearer ' + token);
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
  async signIn(next) {
    let kept = false;
    try {
      const user = await permission(next.token);
      if (!user) return false;
      const now = Date.now();
      const latest = now + longest * 1000;
      const expires = Math.min(next.expires, latest);
      await this.ctx.storage.setAlarm(expires);
      await this.ctx.storage.put('session', { ...next, user, checked: now, expires, latest });
      kept = true;
      return true;
    } finally {
      // Nobody will use a token that didn't become a login.
      if (!kept) this.ctx.waitUntil(revoke(this.env, next.token));
    }
  }
  async #session() {
    const current = await this.ctx.storage.get('session');
    return current && current.expires > Date.now() ? current : null;
  }
  #verifying;
  #retryAt = 0;
  #askAt = 0;
  // Never returns the refresh token.
  async identify(includeToken = false) {
    let current = await this.#session();
    if (!current) return null;
    // Uploads and downloads arrive in many parts. Recheck the role once a minute rather than
    // on each part. A renewal kills the old tokens at once, so renewals and role checks happen
    // one at a time, and everyone who needs one waits for the same one.
    const now = Date.now();
    if (this.#verifying || !(now - current.checked < recheckMs) || this.#renewable(current, now)) {
      if (!this.#verifying) {
        this.#verifying = this.#verify().finally(() => (this.#verifying = undefined));
        // Finish and store a renewal even if the request that started it is gone.
        this.ctx.waitUntil(this.#verifying.catch(() => {}));
      }
      await this.#verifying;
      // Somebody may have signed out meanwhile.
      current = await this.#session();
      if (!current) return null;
    }
    // Ride out a short GitHub outage. After that, access pauses until GitHub answers again.
    const until = Math.min(current.expires, Date.now() + 300000, current.checked + graceMs);
    if (!(until > Date.now())) throw Error('Cannot verify GitHub access');
    return {
      ...current.user,
      ...(includeToken ? { token: current.token } : {}),
      until,
    };
  }
  // After a failed try, leave GitHub alone for a moment while the old token still works.
  #renewable(current, now) {
    return expiring(current, now) && !(now < this.#retryAt && now < current.access);
  }
  // Renews and checks the role as needed, and deletes the login on a definite refusal. When GitHub
  // gives no clear answer everything stays as it was, and `checked` tells how old the last one is.
  async #verify() {
    let current = await this.#session();
    if (current && this.#renewable(current, Date.now())) current = await this.#renew(current);
    // A token that ended during the check is renewed and gets one more try.
    for (let tries = 0; current && tries < 2; tries++) {
      const now = Date.now();
      if (now - current.checked < recheckMs) return;
      // It ended and couldn't be renewed. GitHub would refuse it, which says nothing about the role.
      if ((current.refresh && current.access <= now) || now < this.#askAt) return;
      let user;
      try {
        user = await permission(current.token);
      } catch (error) {
        if (error.wait) this.#askAt = Date.now() + error.wait;
        if (error.status === 401 && current.refresh && current.access - Date.now() < endingMs) {
          const next = await this.#renew(current);
          if (next?.token === current.token) return;
          current = next;
          continue;
        }
        if (!error.refused) return;
      }
      if (!user || user.id !== current.user.id) return this.clear();
      // Somebody may have signed out during the check. Never write a session back.
      const still = await this.#session();
      if (still?.token !== current.token) return;
      const expires = still.access === null ? Math.min(now + idleMs, still.latest) : still.expires;
      return this.ctx.storage.put('session', { ...still, user, checked: now, expires });
    }
  }
  async #renew(current) {
    let next = null;
    try {
      const grant = await exchange(this.env, { grant_type: 'refresh_token', refresh_token: current.refresh });
      if (grant.error === 'bad_refresh_token') {
        await this.clear();
        return null;
      }
      next = tokens(grant);
    } catch {
      /* Anything but a definite refusal can be tried again. */
    }
    const still = await this.#session();
    if (still?.refresh !== current.refresh) {
      // Signed out meanwhile. That revoked the old token, not the one that just arrived.
      if (next) this.ctx.waitUntil(revoke(this.env, next.token));
      return null;
    }
    if (!next) {
      this.#retryAt = Date.now() + retryMs;
      return still;
    }
    const renewed = { ...still, ...next, expires: Math.min(next.expires, still.latest) };
    await this.ctx.storage.put('session', renewed);
    return renewed;
  }
  // The new sign-in took over this browser's cookie, so nobody could sign this one out anymore.
  async replaced() {
    if (renews(await this.#session())) await this.clear();
  }
  async clear() {
    const ended = await this.ctx.storage.get('session');
    const agents = await this.agents();
    await this.ctx.storage.deleteAll();
    if (ended?.token) this.ctx.waitUntil(revoke(this.env, ended.token));
    // These stopped working just now. Don't leave them around for months.
    for (const id of agents)
      this.ctx.waitUntil(
        agentGrant(this.env, id)
          .release(this.ctx.id.toString())
          .catch(() => {}),
      );
  }
  // Pending challenges live in their own objects, under a hash of the agent's secret.
  // A grant refers to the browser Login object, never to its cookie or GitHub token. Once
  // approved it works for as long as that login lists it.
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
      // The login always ends before this. It only removes what a failed release left behind.
      const expires = Date.now() + longest * 1000;
      await this.ctx.storage.setAlarm(expires);
      await this.ctx.storage.put('delegation', { parent, expires });
      return true;
    });
  }
  async grant() {
    const grant = await this.ctx.storage.get('delegation');
    return grant?.expires > Date.now() ? grant : null;
  }
  async release(parent) {
    const grant = await this.ctx.storage.get('delegation');
    if (grant?.parent === parent) await this.clear();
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
  // A renewed login ends later than its alarm was set for.
  async alarm() {
    const kept = await this.ctx.storage.get(['attempt', 'session', 'delegation']);
    for (const { expires } of kept.values()) {
      if (expires > Date.now()) {
        await this.ctx.storage.setAlarm(expires);
        return;
      }
    }
    await this.clear();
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
    const next = tokens(await exchange(env, { code, code_verifier: verifier, redirect_uri: callback }));
    const fresh = random();
    if (!next || !(await authObject(env, fresh).signIn(next))) return denied();
    const old = value(req, session);
    const replace = async () => old && (await authObject(env, old).replaced());
    try {
      await replace().catch(replace);
    } catch {
      // The old login may still be there, and only its cookie can end it. Keep that one instead.
      await authObject(env, fresh).clear();
      return denied();
    }
    const seconds = renews(next) ? longest : Math.floor((next.expires - Date.now()) / 1000);
    return redirect('/', cookie(handshake), cookie(session, fresh, seconds));
  } catch {
    return denied();
  }
}

// Index the team's active sessions. No transcripts or owner credentials.
export class Workspace extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    ctx.blockConcurrencyWhile(async () => {
      for (const [id, row] of await ctx.storage.list()) if (lengthen(row)) await ctx.storage.put(id, row);
    });
  }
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
      // Team frames are stored here too, and never end.
      if (!row.expires) continue;
      if (row.expires <= now) await this.remove(id);
      else next = Math.min(next, row.expires);
    }
    if (Number.isFinite(next)) await this.ctx.storage.setAlarm(next);
  }
}
