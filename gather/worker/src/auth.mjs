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
// After a refusal access is off. GitHub is asked again half a minute later, and if there is still no
// clear answer after an hour, the login ends.
const confirmMs = 30000;
const doubtMs = 3600000;
// How long a login that was signed in to again waits for the browser to show its new cookie.
const claimMs = 10 * 60000;
// Why an agent's access ended. Its grant keeps one of these and the time for a while, and nothing else.
const endings = ['signed-out', 'replaced', 'role', 'refused', 'renewal', 'expired', 'revoked', 'limit'];
const noteMs = 30 * 24 * 3600000;
// Outlives a sign-in, which takes ten minutes at most, and the minute or two after that in which GitHub is asked.
const turnMs = 20 * 60000;
const handshake = '__Host-gather-login';
// Tells the sign-ins of one browser that they belong together. It opens nothing.
const shared = '__Host-gather-browser';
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
export const loginById = (env, id) => env.LOGINS.get(env.LOGINS.idFromString(id));
// A delegated request is constructed by the Worker after validating its private credential.
// No request header on its own can select an account or provide a GitHub access token.
const delegated = new WeakMap();
export function withAgent(req, user) {
  delegated.set(req, user);
  return req;
}
export async function browserLogin(req, env) {
  const key = local(new URL(req.url), env) ? 'local-approval' : value(req, session);
  if (key) return (await authObject(env, key).root()).login;
}
// Asks the object that the tabs of one browser share. While a new version goes out, it can still run the one from before
// there were turns. Then there is no answer, and the sign-in goes on without one.
async function turns(env, key, ask) {
  try {
    return await ask(authObject(env, 'browser:' + key));
  } catch (error) {
    if (!error?.message?.includes('does not implement')) throw error;
  }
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
// When the alarm of a login has something to do next.
const nextLook = ({ unclaimed, since, doubt, expires }, now) =>
  Math.min(expires, unclaimed ? since + claimMs : Infinity, doubt ? now + confirmMs : Infinity);
const expiring = (login, now) => !!login.refresh && login.access - now < renewMs;
function begun(next, user) {
  const now = Date.now(),
    latest = now + longest * 1000;
  return { ...next, user, checked: now, expires: Math.min(next.expires, latest), latest };
}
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
  if (res.status === 429 || after || spent || /rate limit|abuse|login attempts/i.test(message)) {
    // GitHub bans apps that keep asking while limited, and wants them to wait at least a minute.
    const reset = spent ? Number(res.headers.get('X-RateLimit-Reset')) * 1000 - Date.now() : 0;
    const wait = Number(after) * 1000 || reset || 0;
    return { wait: Math.min(Math.max(wait, 60000), 3600000) };
  }
  // GitHub explains a refusal. A page from something in front of it says nothing about the role.
  return { refused: typeof message === 'string' };
}
// Null means that GitHub said clearly that this person has no such role. An answer with something missing says nothing.
async function permission(token) {
  const user = await api('user', 'Bearer ' + token);
  if (!Number.isSafeInteger(user?.id) || !/^[a-z0-9-]{1,39}$/i.test(user.login ?? '')) throw Error('Incomplete answer');
  const access = await api('repos/' + repo + '/collaborators/' + user.login + '/permission', 'Bearer ' + token);
  if (typeof access?.role_name !== 'string' || !Number.isSafeInteger(access.user?.id)) throw Error('Incomplete answer');
  if (!allowed.has(access.role_name) || access.user.id !== user.id) return null;
  return { id: String(user.id), login: user.login };
}

// Only opaque random keys reach the browser. A login and an authorization attempt
// use separate object names, so replaying a consumed callback cannot resume a session.
export class Login extends DurableObject {
  async begin(state, verifier, seen) {
    const expires = Date.now() + 600000;
    await this.ctx.storage.setAlarm(expires);
    await this.ctx.storage.put('attempt', { state, verifier, seen, expires });
  }
  // With `whole` also the turn from when it began. A Worker from before there were turns expects only the verifier.
  async consume(state, whole = false) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const attempt = await this.ctx.storage.get('attempt');
      if (!attempt || attempt.expires <= Date.now() || state !== attempt.state) return null;
      await this.ctx.storage.deleteAll();
      return whole ? attempt : attempt.verifier;
    });
  }
  get #id() {
    return this.ctx.id.toString();
  }
  // A browser keeps the cookie of the answer that arrives last, and two tabs can each have a sign-in on its way, also
  // when nobody was signed in before. So they share one of these objects, which knows the browser's latest sign-in or
  // sign-out. One that finishes late finds a newer one here and changes nothing.
  async turn() {
    const last = await this.ctx.storage.get('turn');
    return last?.expires > Date.now() ? last : undefined;
  }
  // When GitHub sends the browser back. `seen` is the turn from when the sign-in began, and `cookie` the login the
  // browser shows now. If neither is the latest, the browser is about to get a newer answer. Null then.
  async enter(seen, cookie) {
    const last = await this.turn();
    return !last || last.id === seen || last.cookie === cookie ? { id: last?.id } : null;
  }
  // `keep` writes the login down. Until it is done every other tab waits here, so none gets in between. If it couldn't,
  // the turn goes back. False if it was another tab's.
  async take(id, cookie, keep) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const last = await this.turn();
      if (last && last.id !== id) return false;
      // Nothing may be thrown in here. It would reset this object for the other tabs too.
      const kept = await this.#next(cookie).then(keep).catch(() => false);
      if (!kept) await (last ? this.ctx.storage.put('turn', last) : this.ctx.storage.delete('turn')).catch(() => {});
      return true;
    });
  }
  // The answer to a sign-out takes any cookie from the browser, so the latest login ends with it.
  async leave() {
    return this.ctx.blockConcurrencyWhile(async () => {
      const last = await this.turn();
      if (last?.cookie) await loginById(this.env, last.cookie).signOut();
      await this.#next();
    });
  }
  async #next(cookie) {
    const expires = Date.now() + turnMs;
    await this.ctx.storage.setAlarm(expires);
    await this.ctx.storage.put('turn', { id: random(), cookie, expires });
  }
  // The login a cookie leads to. After signing in again that is an earlier one.
  async root() {
    const to = await this.ctx.storage.get('account');
    return { login: to?.login ?? this.#id, cookie: this.#id };
  }
  // `prior` is the login this browser had. It goes on under this cookie, or it ends. False if nobody was signed in,
  // and null if that is because another tab signed in or out meanwhile. `turn` is this browser's turn since the callback.
  // Browsers from before there were turns have none.
  async signIn(next, prior, turn) {
    let used = false;
    try {
      const user = await permission(next.token);
      if (!user) return false;
      // GitHub isn't asked anything after this. Once it began, it goes on even if the object with the turn is reset.
      let writing;
      const keep = () => (writing ??= this.#keep(next, user, prior).then((done) => (used = done)));
      const taken = turn && (await turns(this.env, turn.key, (b) => b.take(turn.id, this.#id, keep)).catch(() => true));
      if (taken === false) return null;
      if (!taken) return await keep();
      // Without a turn nothing was written down, and nothing may be later.
      await (writing ??= Promise.resolve(false));
      // Another tab may have signed in or out since. Then its answer counts, and this one must not replace it. The token
      // ends with this login, or it stays with the earlier one that goes on.
      if (used && (await turns(this.env, turn.key, (b) => b.turn()))?.cookie !== this.#id) {
        await this.clear('replaced');
        return null;
      }
      return used;
    } finally {
      // Nobody will use a token that didn't become a login.
      if (!used) this.ctx.waitUntil(revoke(this.env, next.token));
    }
  }
  async #keep(next, user, prior) {
    const joined = prior && (await this.#join(next, user, prior));
    if (!joined) {
      const login = begun(next, user);
      await this.ctx.storage.setAlarm(login.expires);
      await this.ctx.storage.put('session', login);
    }
    return joined !== 'busy';
  }
  // The same person signed in again. Their agents belong to the login they had, so that one goes on with the new tokens,
  // and this object only leads there. Nothing is ever moved, so nothing can be left halfway.
  async #join(next, user, prior) {
    const expires = Date.now() + longest * 1000;
    await this.ctx.storage.setAlarm(expires);
    await this.ctx.storage.put('account', { login: prior.login, expires });
    const go = () => loginById(this.env, prior.login).continueAs(next, user, this.#id, prior.cookie);
    const joined = await go().catch(go);
    if (joined !== 'kept') await this.ctx.storage.deleteAll();
    return joined;
  }
  // Takes over the new sign-in in one write, which also ends the old cookie. From then until the browser shows the new
  // one, nobody has access: the answer that carries it may get lost, and then nobody could see or revoke the agents.
  // A login that can't go on ends here too, in the same step. Later, a newer cookie could have shown up in between.
  async continueAs(next, user, cookie, old) {
    const agents = await this.agents();
    const current = await this.#session();
    const now = Date.now();
    // Another try after a lost answer. If somebody signed out in between, that revoked the new token too.
    if (!current) return this.#taken === cookie && 'busy';
    if (current.cookie === cookie) return 'kept';
    // Every cookie that leads here was this login's once, so the browser signed in again after this request left with
    // the old one. It keeps the newer cookie, however many there were in between. The request carries the cookie since
    // the callback, and from there it takes GitHub's answers a minute or two, so ten minutes are plenty. After that it's
    // a browser that went back to an old cookie, for example after a crash, and that one counts like the last.
    // If the newer cookie never showed up, its answer was lost, and this is another try.
    const late = (current.cookie ?? this.#id) !== old && now - current.since < claimMs;
    if (late && (!current.unclaimed || now - current.since < recheckMs)) return 'busy';
    // One that can't renew itself keeps its fixed end.
    if (!renews(current)) return false;
    // Only for the person GitHub just confirmed with the old login itself.
    const same = user.id === current.user.id && !current.doubt && now - current.checked < recheckMs;
    if (!agents.length || !same) {
      await this.clear('replaced');
      return false;
    }
    await this.ctx.storage.setAlarm(now + claimMs);
    await this.ctx.storage.put('session', { ...begun(next, user), cookie, since: now, unclaimed: true });
    this.#taken = cookie;
    this.ctx.waitUntil(revoke(this.env, current.token));
    return 'kept';
  }
  async #session() {
    const current = await this.ctx.storage.get('session');
    if (current?.unclaimed && Date.now() - current.since >= claimMs) return null;
    return current && current.expires > Date.now() ? current : null;
  }
  // The cookie of the last sign-in this login went on with.
  #taken;
  #verifying;
  #retryAt = 0;
  #askAt = 0;
  // For a browser. Only the cookie of the last sign-in works.
  async browser(includeToken = false, cookie = this.#id) {
    const to = await this.ctx.storage.get('account');
    if (to) return loginById(this.env, to.login).browser(includeToken, this.#id);
    const current = await this.#session();
    if (!current || (current.cookie ?? this.#id) !== cookie) return null;
    if (current.unclaimed) {
      const claimed = { ...current, unclaimed: false };
      await this.ctx.storage.setAlarm(nextLook(claimed, Date.now()));
      await this.ctx.storage.put('session', claimed);
    }
    return this.identify(includeToken, { cookie });
  }
  // The login as somebody may use it right now. An agent can wait a moment for its maintainer's browser.
  async #usable({ patient, cookie }) {
    let current = await this.#session();
    for (let i = 0; patient && current?.unclaimed && i < 20; i++) {
      await new Promise((resolve) => setTimeout(resolve, 250));
      current = await this.#session();
    }
    if (current?.unclaimed) throw Error('Waiting for the browser');
    return cookie && (current?.cookie ?? this.#id) !== cookie ? null : current;
  }
  // Never returns the refresh token.
  async identify(includeToken = false, who = {}) {
    let current = await this.#usable(who);
    if (!current) return null;
    // Uploads and downloads arrive in many parts. Recheck the role once a minute rather than
    // on each part. A renewal kills the old tokens at once, so renewals and role checks happen
    // one at a time, and everyone who needs one waits for the same one.
    const now = Date.now();
    if (this.#verifying || current.doubt || !(now - current.checked < recheckMs) || this.#renewable(current, now)) {
      await this.#ask();
      // Somebody may have signed out or in again meanwhile.
      current = await this.#usable(who);
      if (!current) return null;
    }
    // Ride out a short GitHub outage. After that, access pauses until GitHub answers again.
    // A refusal is no outage: the last good answer doesn't count any more.
    const until = Math.min(current.expires, Date.now() + 300000, current.checked + graceMs);
    if (current.doubt || !(until > Date.now())) throw Error('Cannot verify GitHub access');
    return {
      ...current.user,
      ...(includeToken ? { token: current.token } : {}),
      until,
    };
  }
  #ask(force = false) {
    if (!this.#verifying) {
      this.#verifying = this.#verify(force).finally(() => (this.#verifying = undefined));
      // Finish and store a renewal even if the request that started it is gone.
      this.ctx.waitUntil(this.#verifying.catch(() => {}));
    }
    return this.#verifying;
  }
  // Ask GitHub now, however fresh the last answer is.
  async recheck() {
    await this.#verifying?.catch(() => {});
    await this.#ask(true);
  }
  // After a failed try, leave GitHub alone for a moment while the old token still works.
  #renewable(current, now) {
    return expiring(current, now) && !(now < this.#retryAt && now < current.access);
  }
  // Renews and checks the role as needed. It deletes the login when GitHub says that the role is gone, or refuses the
  // token twice. One refusal only sets `doubt`, because GitHub sometimes refuses by mistake. When GitHub gives no
  // clear answer everything stays as it was, and `checked` tells how old the last one is.
  async #verify(force) {
    let current = await this.#session();
    if (current && this.#renewable(current, Date.now())) current = await this.#renew(current);
    // A token that ended during the check is renewed and gets one more try.
    for (let tries = 0; current && tries < 2; tries++) {
      const now = Date.now();
      if (current.doubt && now - current.doubt >= doubtMs) return this.clear('refused');
      if (!force && now - (current.doubt ?? current.checked) < (current.doubt ? confirmMs : recheckMs)) return;
      // It ended and couldn't be renewed. GitHub would refuse it, which says nothing about the role.
      if ((current.refresh && current.access <= now) || now < this.#askAt) return;
      let user,
        refused = false;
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
        refused = true;
      }
      // Somebody may have signed out or in again during the check. Never write a session back, and an answer about an
      // old token says nothing about the new one.
      const still = await this.#session();
      if (still?.token !== current.token) return;
      if (refused) {
        if (still.doubt) return now - still.doubt >= confirmMs ? this.clear('refused') : undefined;
        const doubt = Date.now();
        await this.ctx.storage.setAlarm(doubt + confirmMs);
        return this.ctx.storage.put('session', { ...still, doubt });
      }
      if (user?.id !== still.user.id) return this.clear('role');
      const expires = still.access === null ? Math.min(now + idleMs, still.latest) : still.expires;
      return this.ctx.storage.put('session', { ...still, user, checked: now, expires, doubt: undefined });
    }
  }
  async #renew(current) {
    let next = null;
    try {
      const grant = await exchange(this.env, { grant_type: 'refresh_token', refresh_token: current.refresh });
      if (grant.error === 'bad_refresh_token') {
        if ((await this.#session())?.refresh === current.refresh) await this.clear('renewal');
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
  // With any cookie this login ever had: the request may have left before the browser got its new one, and the answer
  // takes that one away too.
  async signOut() {
    const to = await this.ctx.storage.get('account');
    if (to) await loginById(this.env, to.login).signOut();
    await this.clear('signed-out');
  }
  async clear(why) {
    const ended = await this.ctx.storage.get('session');
    const agents = await this.agents();
    await this.ctx.storage.deleteAll();
    if (ended?.token) this.ctx.waitUntil(revoke(this.env, ended.token));
    // These stopped working just now. Don't leave them around for months.
    for (const id of agents)
      this.ctx.waitUntil(
        agentGrant(this.env, id)
          .release(this.#id, why)
          .catch(() => {}),
      );
  }
  // Pending challenges live in their own objects, under a hash of the agent's secret.
  // A grant refers to the browser Login object, never to its cookie or GitHub token. Once
  // approved it works for as long as that login lists it.
  async challenge() {
    return this.ctx.blockConcurrencyWhile(async () => {
      if (await this.ctx.storage.get('delegation')) return false;
      await this.ctx.storage.delete('ended');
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
  async release(parent, why) {
    const grant = await this.ctx.storage.get('delegation');
    if (grant?.parent === parent) await this.#end(why);
  }
  async #end(why) {
    await this.ctx.storage.deleteAll();
    if (!endings.includes(why)) return;
    const at = Date.now(),
      expires = at + noteMs;
    await this.ctx.storage.setAlarm(expires);
    await this.ctx.storage.put('ended', { why, at, expires });
  }
  // Only for somebody with the agent's secret, whose hash names this object.
  async ended() {
    const note = await this.ctx.storage.get('ended');
    return note?.expires > Date.now() ? { why: note.why, at: note.at } : undefined;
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
  // Adds nobody if the login ended since the browser was asked who it is.
  async addAgent(id, max = 10, local = false) {
    return this.ctx.blockConcurrencyWhile(async () => {
      if (!local && !(await this.#session())) return { agents: [], evicted: [] };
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
  // A renewed login ends later than its alarm was set for. One that GitHub refused is asked about again.
  async alarm() {
    if ((await this.#session())?.doubt) await this.#ask().catch(() => {});
    const { session, ...rest } = Object.fromEntries(
      await this.ctx.storage.get(['attempt', 'turn', 'account', 'session', 'delegation', 'ended']),
    );
    const now = Date.now();
    const next = session ? nextLook(session, now) : Object.values(rest)[0]?.expires;
    if (next > now) return this.ctx.storage.setAlarm(next);
    if (rest.delegation?.parent) return this.#end('expired');
    await this.clear(session?.unclaimed ? 'replaced' : 'expired');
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
    return await authObject(env, key).browser(includeToken);
  } catch {
    return null;
  }
}

// Our pages send no referrer, and then a browser doesn't name the origin of a form either. It still says that the form
// came from this site, in a header no page can set.
const ours = ({ headers }) =>
  headers.get('Origin') === appOrigin ||
  (headers.get('Origin') === 'null' && headers.get('Sec-Fetch-Site') === 'same-origin');

export async function auth(req, env) {
  const url = new URL(req.url);
  if (!hosted(url, env)) return new Response(null, { status: 404 });
  if (url.pathname === '/auth/logout' && req.method === 'POST' && ours(req)) {
    const key = value(req, session);
    if (key) await authObject(env, key).signOut();
    const browser = value(req, shared);
    if (browser) await turns(env, browser, (b) => b.leave());
    return redirect('/', cookie(session));
  }
  if (req.method !== 'GET') return new Response(null, { status: 405 });
  if (url.pathname === '/auth/login') {
    const key = random(),
      state = random(),
      verifier = random();
    const challenge = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier));
    const browser = value(req, shared) ?? random();
    await authObject(env, key).begin(state, verifier, (await turns(env, browser, (b) => b.turn()))?.id);
    const args = new URLSearchParams({
      client_id: env.GITHUB_CLIENT_ID,
      redirect_uri: callback,
      state,
      code_challenge: base64url(new Uint8Array(challenge)),
      code_challenge_method: 'S256',
    });
    return redirect(github + 'authorize?' + args, cookie(handshake, key, 600), cookie(shared, browser, turnMs / 1000));
  }
  const denied = () => redirect('/?access=denied', cookie(handshake));
  // Nothing is wrong with this person's role. The page shows what the browser has now.
  const late = () => redirect('/', cookie(handshake));
  if (url.pathname !== '/auth/callback') return new Response(null, { status: 404 });
  const key = value(req, handshake),
    code = url.searchParams.get('code');
  if (!key || !code) return denied();
  try {
    const attempt = await authObject(env, key).consume(url.searchParams.get('state'), true);
    if (!attempt) return denied();
    // An object from before there were turns answers with the verifier alone.
    const { verifier = attempt, seen } = attempt;
    const old = value(req, session);
    const prior = old && (await authObject(env, old).root());
    const browser = value(req, shared);
    const turn = browser && (await turns(env, browser, (b) => b.enter(seen, prior?.cookie)));
    if (turn === null) return late();
    // Before GitHub hands out another token, in case that ends the old one. What it says is read from the login later.
    if (prior) await loginById(env, prior.login).recheck().catch(() => {});
    const next = tokens(await exchange(env, { code, code_verifier: verifier, redirect_uri: callback }));
    if (!next) return denied();
    const fresh = random();
    // If this fails, the old login is still there or ended for good, and the browser keeps the cookie it has.
    const done = await authObject(env, fresh).signIn(next, prior, turn && { ...turn, key: browser });
    if (!done) return done === null ? late() : denied();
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
