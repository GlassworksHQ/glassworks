/* global HTMLRewriter */
// An owner has a random browser credential, a maintainer has a Gather login. These routes never
// accept a room seat, ask for a device action or expose an R2 key to either browser.
import { digest, isReference, knownKeys, pieceSize, referenceOf, reportId } from '../public/kiln-report.mjs';
import { principal } from './auth.mjs';
import { kilnOrigin } from './kiln.mjs';
import { issuesReady } from './public-issue.mjs';
import { mailLanguage, mailReady, replyReady, signedEvent } from './mail.mjs';
import { mailIn } from './mail-in.mjs';
import { languages, mailWords } from './mail-words.mjs';
import { assemble } from './transfer.mjs';
import { network } from './handoff-network.mjs';

const json = (status, data, cors = {}) =>
  new Response(data === undefined ? null : JSON.stringify(data), {
    status,
    headers: { 'Content-Type': 'application/json', 'Cache-Control': 'private, no-store', ...cors },
  });
const receipt = ({ status, data }, cors) => json(status, data, cors);
const inbox = (env) => env.KILN_INBOX.get(env.KILN_INBOX.idFromName('private-v1'));
const idOf = async (key) => {
  const sha = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(key));
  return Array.from(new Uint8Array(sha, 0, 16), (n) => n.toString(16).padStart(2, '0')).join('');
};

async function readBytes(req, limit) {
  if (!req.body || Number(req.headers.get('Content-Length')) > limit) return;
  const reader = req.body.getReader();
  const bytes = new Uint8Array(limit);
  let length = 0;
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    if (length + value.length > bytes.length) {
      await reader.cancel();
      return;
    }
    bytes.set(value, length);
    length += value.length;
  }
  return bytes.subarray(0, length);
}

export async function readJson(req, limit = 8192) {
  const bytes = req.headers.get('Content-Type') === 'application/json' && (await readBytes(req, limit));
  if (!bytes) return;
  try {
    return JSON.parse(new TextDecoder().decode(bytes));
  } catch {
    /* malformed input */
  }
}

async function action(req, limit) {
  const input = await readJson(req, limit);
  if (typeof input?.op === 'string') return input;
}

async function download(id, env, box) {
  const file = await box.download(id);
  if (!file) return json(404);
  const object = await env.FILES.get(file.object);
  if (!object || object.size !== file.size || (await box.download(id))?.object !== file.object) return json(410);
  return new Response(object.body, {
    headers: {
      'Content-Type': 'application/octet-stream',
      'Content-Length': String(file.size),
      'Content-Disposition': 'attachment; filename="boot.img"',
      'X-Content-Type-Options': 'nosniff',
      'X-SHA256': file.sha,
      'Cache-Control': 'private, no-store',
    },
  });
}

// Finalize outside the Durable Object. A deletion, decline or expiry during assembly invalidates the grant.
async function upload(req, id, box, bucket, cors) {
  const uploadId = req.headers.get('X-Upload');
  const rawOffset = req.headers.get('X-Offset');
  const offset = Number(rawOffset),
    length = Number(req.headers.get('Content-Length'));
  if (
    !req.body ||
    req.headers.get('Content-Type') !== 'application/octet-stream' ||
    !/^[a-f0-9-]{36}$/.test(uploadId ?? '') ||
    !/^\d{1,9}$/.test(rawOffset ?? '') ||
    !Number.isInteger(length) ||
    length < 1 ||
    length > pieceSize
  )
    return json(400, undefined, cors);
  const grant = await box.permit(id, uploadId, offset, length);
  if (!grant) {
    // A replay can still be sending a full, bounded chunk. Discard its bytes so an early
    // connection reset doesn't hide the conflict from the browser resuming the upload.
    await req.body.pipeTo(new WritableStream());
    return json(409, undefined, cors);
  }
  const fresh = () => 'kiln-inbox/' + id + '/' + crypto.randomUUID();
  const part = fresh();
  let object = part;
  let retain = false;
  try {
    const saved = await bucket.put(part, req.body);
    if (saved.size !== length) return json(422, undefined, cors);
    if (offset === 0) {
      const header = await bucket.get(part, { range: { offset: 0, length: 8 } });
      if ((await header.text()) !== 'ANDROID!') return json(422, undefined, cors);
    }
    if (offset + length === grant.size) {
      object = fresh();
      await assemble(bucket, [...grant.parts, part], object, grant.size, grant.sha);
    }
    // A lost RPC response is ambiguous. Never remove an object which might have committed.
    // The bucket's one-day orphan policy covers interrupted Worker requests.
    retain = true;
    const result = await box.commitPart(id, uploadId, offset, length, object);
    retain = result.status === 200;
    return receipt(result, cors);
  } catch {
    return json(retain ? 503 : 422, undefined, cors);
  } finally {
    if (!retain) await bucket.delete(object);
    if (object !== part) await bucket.delete(part);
  }
}

const sender = (req) => network(req.headers.get('CF-Connecting-IP'));
const tooOften = async (req, env, isLocal) => !isLocal && !(await env.REPORT_LIMIT.limit({ key: sender(req) })).success;
const preflight = (cors) =>
  json(204, undefined, {
    ...cors,
    'Access-Control-Allow-Methods': 'GET, POST, PUT',
    'Access-Control-Allow-Headers': 'Authorization, Content-Type, X-Upload, X-Offset',
    'Access-Control-Max-Age': '600',
  });

// The link in a mail, opened in any browser. That browser makes a key of its own, which only ever reads the reply.
async function linked(req, env, path, cors, isLocal) {
  if (req.method === 'OPTIONS') return preflight(cors);
  const box = inbox(env);
  if (path === '/kiln-reports/link/again' && req.method === 'POST') {
    const input = await readJson(req);
    if (!knownKeys(input, ['id']) || !reportId(input.id)) return json(400, undefined, cors);
    if (await tooOften(req, env, isLocal)) return json(429, undefined, cors);
    await box.again(input.id);
    // The same answer whether there is such a report or not.
    return json(202, undefined, cors);
  }
  const key = /^Bearer ([a-f0-9]{64})$/i.exec(req.headers.get('Authorization') ?? '')?.[1];
  if (path !== '/kiln-reports/link') return json(404, undefined, cors);
  if (!digest(key)) return json(401, undefined, cors);
  if (req.method === 'GET') return receipt(await box.shared(await idOf(key)), cors);
  const input = req.method === 'POST' && (await readJson(req));
  if (!input || !knownKeys(input, ['token'])) return json(400, undefined, cors);
  if (await tooOften(req, env, isLocal)) return json(429, undefined, cors);
  return receipt(await box.open(input.token, await idOf(key)), cors);
}

const emptyStopPage = `<!doctype html>
<html>
<meta charset="utf-8"><meta name="viewport" content="width=device-width"><meta name="robots" content="noindex">
<title data-word="title"></title>
<link rel="stylesheet" href="/mail.css">
<main>
<h1 data-word="title"></h1>
<p data-word="said"></p>
<form method="post"><button name="stop" value="1" data-word="stop"></button><p data-word="stopBody"></p></form>
<form method="post"><button name="never" value="1" data-word="never"></button><p data-word="neverBody"></p></form>
</main>
</html>`;

/** The page with these words in it: the two buttons, or only what `said` tells. The rewriter writes them as text, never as markup. */
const stopPage = (status, language, words) =>
  new HTMLRewriter()
    .on('html', {
      element(page) {
        page.setAttribute('lang', language);
      },
    })
    .on('form', {
      element(form) {
        if (words.said) form.remove();
      },
    })
    .on('[data-word]', {
      element(place) {
        const word = words[place.getAttribute('data-word')];
        if (word) place.setInnerContent(word);
        else place.remove();
      },
    })
    .transform(
      new Response(emptyStopPage, {
        status,
        headers: {
          'Content-Type': 'text/html; charset=utf-8',
          'Cache-Control': 'no-store',
          'Referrer-Policy': 'no-referrer',
          'X-Content-Type-Options': 'nosniff',
          'Content-Security-Policy':
            "default-src 'none'; style-src 'self'; font-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'",
        },
      }),
    );

// Which button was pressed: ours, or a mail app's own (RFC 8058, in either kind of form).
async function stopChoice(req) {
  const bytes = await readBytes(req, 2048);
  const headers = { 'Content-Type': req.headers.get('Content-Type') ?? '' };
  const form = bytes && (await new Response(bytes, { headers }).formData().catch(() => undefined));
  if (form?.get('never') === '1') return 'never';
  if (form?.get('stop') === '1' || form?.get('List-Unsubscribe') === 'One-Click') return 'stop';
}

/**
 * The longest event that is read. One about a mail lists all its recipients and files. What is longer is no answer of ours
 * and no bounce. It gets a yes all the same: Resend turns a webhook off that keeps saying no, and the bounces with it.
 */
const maxEvent = 256 * 1024;

/** "Stop these emails". A page with a button, because mail filters open links. Mail apps' own button posts at once. */
export async function mailRoutes(req, env, url) {
  if (!env.KILN_INBOX) return json(404);
  const box = inbox(env);
  if (url.pathname === '/mail/events') {
    const length = Number(req.headers.get('Content-Length'));
    if (req.method !== 'POST' || !(length > 0)) return json(400);
    if (length > maxEvent) return json(200, {});
    const event = await signedEvent(env, req.headers, await req.text());
    if (!event) return json(401);
    // Anything but a 200 makes Resend send it again.
    if (event.type === 'email.received') return json((await mailIn(event.data, env, box)) === 'again' ? 503 : 200, {});
    const state = { 'email.bounced': 'refused', 'email.suppressed': 'refused', 'email.complained': 'refused', 'email.failed': 'failed' };
    if (Object.hasOwn(state, event.type) && typeof event.data?.tags?.mail === 'string') await box.mailEvent(event.data.tags.mail, state[event.type]);
    return json(200, {});
  }
  if (url.pathname !== '/mail/stop' || !['GET', 'POST'].includes(req.method)) return json(404);
  const token = url.searchParams.get('t');
  const language = await box.stopPage(token);
  const guess = languages.find((l) => (req.headers.get('Accept-Language') ?? '').toLowerCase().startsWith(l.slice(0, 2)));
  const w = mailWords(language ?? guess);
  const shown = language ?? guess ?? 'en';
  if (!language) return stopPage(410, shown, { title: w.stop, said: w.ended });
  const choice = req.method === 'POST' && (await stopChoice(req));
  // The forms have no action, so they post to this same address, with the link's own token.
  if (!choice) return stopPage(req.method === 'GET' ? 200 : 400, shown, { ...w, title: w.stopTitle });
  const never = choice === 'never';
  await box.stopMail(token, never);
  return stopPage(200, shown, { title: w.stop, said: never ? w.neverDone : w.stopped });
}

async function owner(req, env, path, cors, isLocal) {
  if (req.method === 'OPTIONS') return preflight(cors);
  const key = /^Bearer ([a-f0-9]{64})$/i.exec(req.headers.get('Authorization') ?? '')?.[1];
  if (!digest(key)) return json(401, undefined, cors);
  const id = await idOf(key);
  const box = inbox(env);
  if (path === '/kiln-reports/mine/boot' && req.method === 'PUT') return upload(req, id, box, env.FILES, cors);
  if (path !== '/kiln-reports/mine') return json(404, undefined, cors);
  if (req.method === 'GET') return receipt(await box.view(id, true), cors);
  // A long note, in any script, and an excerpt.
  const input = req.method === 'POST' && (await action(req, 24 * 1024));
  if (!input) return json(400, undefined, cors);
  if (input.op === 'create') {
    const known =
      knownKeys(input, ['op', 'facts', 'keep', 'mail', 'confirm', 'public']) &&
      [undefined, true].includes(input.confirm) &&
      [undefined, true].includes(input.public) &&
      [undefined, 'week', 'month'].includes(input.keep) &&
      (input.mail === undefined || mailLanguage(input.mail));
    if (!known) return json(400, undefined, cors);
    if (await tooOften(req, env, isLocal)) return json(429, undefined, cors);
    return receipt(await box.submit(id, await referenceOf(key), input.facts, input.keep, input.mail, input.confirm, isLocal ? undefined : sender(req), input.public), cors);
  }
  if (input.op === 'contact') {
    if (![undefined, true].includes(input.confirm) || (input.mail !== undefined && !mailLanguage(input.mail))) return json(400, undefined, cors);
    if (await tooOften(req, env, isLocal)) return json(429, undefined, cors);
  }
  return receipt(await box.owner(id, input), cors);
}

export async function handoff(req, env, url, isLocal) {
  if (!env.KILN_INBOX || !env.FILES) return json(404);
  const origin = req.headers.get('Origin');
  const fromKiln = origin === kilnOrigin(isLocal);
  const cors = fromKiln ? { 'Access-Control-Allow-Origin': origin, Vary: 'Origin' } : {};
  try {
    // What Kiln may promise before anything is sent. A Gather from before this doesn't answer it.
    if (url.pathname === '/kiln-reports/offers' && req.method === 'GET')
      return fromKiln ? json(200, { week: true, month: true, every: true, confirms: true, ...(issuesReady(env) && { issues: true }), mail: mailReady(env), ...(replyReady(env) && { answers: true }) }, cors) : json(403);
    if (url.pathname.startsWith('/kiln-reports/link')) {
      if (!fromKiln) return json(403);
      return await linked(req, env, url.pathname, cors, isLocal);
    }
    if (url.pathname.startsWith('/kiln-reports/mine')) {
      if (!fromKiln) return json(403);
      return await owner(req, env, url.pathname, cors, isLocal);
    }
    // No CORS on team routes. Even a signed-in maintainer must be in Gather, not in an owner iframe.
    if (
      req.headers.get('X-Gather') !== 'inbox' ||
      (origin && origin !== url.origin) ||
      (req.method !== 'GET' && origin !== url.origin)
    )
      return json(403);
    const user = await principal(req, env);
    if (!user) return json(401);
    const box = inbox(env);
    if (url.pathname === '/kiln-reports' && req.method === 'GET') {
      const { unread, ...list } = await box.list();
      // Beside the list, which is only the reports for everyone who reads it.
      return receipt(list, unread && { 'X-Unread-Answers': JSON.stringify(unread) });
    }
    const name = url.pathname.slice('/kiln-reports/'.length);
    if (isReference(name)) {
      const id = req.method === 'GET' && (await box.find(name));
      if (id) return receipt(await box.view(id, false));
      // One that a public issue names is gone, not unknown.
      const gone = req.method === 'GET' && (await box.gone(name));
      return gone ? json(410, gone) : json(404);
    }
    const match = /^\/kiln-reports\/([a-f0-9]{32})(\/boot)?$/.exec(url.pathname);
    if (!match) return json(404);
    const id = match[1];
    if (match[2]) return req.method === 'GET' ? await download(id, env, box) : json(405);
    if (req.method === 'GET') return receipt(await box.view(id, false));
    const input = req.method === 'POST' && (await action(req));
    // For good, for its owner too, and for everybody to see. So only a person does these, never somebody's agent.
    if (['delete', 'issue'].includes(input?.op)) {
      if (user.delegated) return json(403);
      if (!knownKeys(input, ['op'])) return json(400);
      return receipt(await (input.op === 'delete' ? box.remove(id) : box.openIssue(id)));
    }
    return input ? receipt(await box.maintain(id, input)) : json(400);
  } catch {
    return json(503, undefined, cors);
  }
}
