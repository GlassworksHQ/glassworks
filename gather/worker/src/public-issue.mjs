// GitHub, as the reports bot: a GitHub App that may only write issues of this repository. Nothing here logs a title, a text or a
// key, only what GitHub's status was. Off unless PUBLIC_ISSUES is "on" and the app's three secrets are set.
import { labels, repository } from '../public/public-issue.mjs';

const api = 'https://api.github.com';
const githubOrigins = new Set([api]);
const minute = 60_000;
/** New issues, for everyone together. What is over that waits. */
export const openLimits = { hour: 3, day: 10 };
/** An issue waits this long for its first report's owner, who may delete it again right away. */
export const grace = minute;
/** An issue's text is written at most this often. */
export const pace = 60 * minute;
/** How often we look whether an issue with live reports was closed. */
export const look = 6 * 60 * minute;
const pauses = [1, 5, 30].map((n) => n * minute);
export const nextTry = (now, tries) => now + (pauses[tries - 1] ?? look);
export const issuesReady = (env) => env.PUBLIC_ISSUES === 'on' && !!env.REPORTS_APP_ID && !!env.REPORTS_APP_INSTALLATION_ID && !!env.REPORTS_APP_PRIVATE_KEY;

const base64url = (bytes) => btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const derLength = (n) => (n < 128 ? [n] : n < 256 ? [0x81, n] : [0x82, Math.floor(n / 256), n % 256]);
/** The key as Web Crypto takes it (PKCS #8). GitHub gives it in the older form for RSA alone (PKCS #1), which goes inside. */
function keyBytes(pem) {
  const bytes = Uint8Array.from(atob(pem.replace(/\\n/g, '\n').replace(/-----[^-]+-----|\s/g, '')), (c) => c.charCodeAt(0));
  if (!pem.includes('BEGIN RSA PRIVATE KEY')) return bytes;
  const rsa = [0x02, 1, 0, 0x30, 13, 6, 9, 0x2a, 0x86, 0x48, 0x86, 0xf7, 13, 1, 1, 1, 5, 0];
  const inside = [...rsa, 4, ...derLength(bytes.length), ...bytes];
  return Uint8Array.from([0x30, ...derLength(inside.length), ...inside]);
}

function request(url, options) {
  if (githubOrigins.has(url.origin)) {
    return fetch(url, options);
  }
  throw Error('Invalid GitHub origin');
}
async function github(token, path, method = 'GET', data) {
  const r = await request(new URL(path, api), {
    method,
    headers: { Accept: 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28', 'User-Agent': 'glassworks-gather-reports', Authorization: 'Bearer ' + token, ...(data && { 'Content-Type': 'application/json' }) },
    redirect: 'manual',
    signal: AbortSignal.timeout(15_000),
    body: data && JSON.stringify(data),
  });
  if (!r.ok) {
    await r.body?.cancel();
    // GitHub says 403 for too many requests as well, and then it says when to come back.
    const busy = r.status === 403 && (r.headers.has('Retry-After') || r.headers.get('X-RateLimit-Remaining') === '0');
    throw Object.assign(Error('GitHub answers ' + r.status), { status: r.status, refused: [301, 403, 404, 410, 422].includes(r.status) && !busy });
  }
  return r.json();
}

let kept;
/** A token for this repository's issues alone, whatever else the app may do. Kept until shortly before it ends. */
async function tokenFor(env) {
  const now = Date.now();
  const whose = env.REPORTS_APP_ID + '/' + env.REPORTS_APP_INSTALLATION_ID;
  if (kept?.whose === whose && kept.until > now) return kept.token;
  const key = await crypto.subtle.importKey('pkcs8', keyBytes(env.REPORTS_APP_PRIVATE_KEY), { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign']);
  const part = (data) => base64url(new TextEncoder().encode(JSON.stringify(data)));
  const seconds = Math.floor(now / 1000);
  // From a minute ago, for clocks that differ. GitHub takes ten minutes at most.
  const text = part({ alg: 'RS256', typ: 'JWT' }) + '.' + part({ iat: seconds - 60, exp: seconds + 480, iss: env.REPORTS_APP_ID });
  const jwt = text + '.' + base64url(await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, new TextEncoder().encode(text)));
  const { token, expires_at: ends } = await github(jwt, '/app/installations/' + encodeURIComponent(env.REPORTS_APP_INSTALLATION_ID) + '/access_tokens', 'POST', {
    repositories: [repository.split('/')[1]],
    permissions: { issues: 'write' },
  });
  if (typeof token !== 'string') throw Error('GitHub gave no token');
  kept = { whose, token, until: (Date.parse(ends) || now) - 5 * minute };
  return token;
}
const issues = '/repos/' + repository + '/issues';
async function ask(env, path, method, data) {
  try {
    return await github(await tokenFor(env), issues + path, method, data);
  } catch (error) {
    if (error.status === 401) kept = undefined;
    throw error;
  }
}
const numberOf = (issue) => {
  if (!Number.isSafeInteger(issue?.number)) throw Error('GitHub gave no issue');
  return issue.number;
};

export const openIssue = async (env, { title, body }) => numberOf(await ask(env, '', 'POST', { title, body, labels }));
export const writeIssue = (env, number, body) => ask(env, '/' + number, 'PATCH', { body });
/** What became of it: { body, state }, where a closed one is 'completed' or 'ended' (not planned, a duplicate or gone). */
export async function readIssue(env, number) {
  try {
    const { body, state, state_reason: why, closed_at: closed } = await ask(env, '/' + number);
    return { body: body ?? '', state: state === 'open' ? 'open' : why === 'completed' || !why ? 'completed' : 'ended', closed: Date.parse(closed) || undefined };
  } catch (error) {
    if ([301, 404, 410].includes(error.status)) return { body: '', state: 'ended' };
    throw error;
  }
}
/** More pages than GitHub can have of them in any outage we'd wait for. */
const maxPages = 10;
/**
 * An issue GitHub opened without us hearing of it: one of the bot's since then, with one of these references in it. Throws
 * when it can't say that there is none, because then another one would be the second.
 */
export async function findIssue(env, since, references) {
  const from = since - 5 * minute;
  for (let page = 1; page <= maxPages; page++) {
    const query = new URLSearchParams({ labels: labels.at(-1), state: 'all', sort: 'created', direction: 'desc', per_page: '100', page: String(page), since: new Date(from).toISOString() });
    const all = await ask(env, '?' + query);
    if (!Array.isArray(all)) throw Error('GitHub gave no list');
    const found = all.find((issue) => issue.user?.type === 'Bot' && references.some((reference) => issue.body?.includes('`' + reference + '`')));
    if (found) return numberOf(found);
    // The newest come first, so older ones can't be it.
    if (all.length < 100 || Date.parse(all.at(-1).created_at) < from) return;
  }
  throw Error('GitHub has too many issues to look through');
}

const letter = /[\w-]/;
/** A text without this reference, wherever it is, and otherwise just as it was. */
export function without(text, reference) {
  const parts = text.split(reference);
  // Only the whole name, not the beginning of a longer one.
  return parts.reduce((done, part, n) => done + (letter.test(parts[n - 1].at(-1) ?? '') || letter.test(part[0] ?? '') ? reference : 'deleted') + part);
}
/** The references in a text of ours. */
export const referencesIn = (text) => [...(text ?? '').matchAll(/`(K-[A-Z0-9]{6})`/g)].map(([, reference]) => reference);
