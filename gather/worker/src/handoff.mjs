// An owner has a random browser credential, a maintainer has a Gather login. These routes never
// accept a room seat, ask for a device action or expose an R2 key to either browser.
import { digest, knownKeys, pieceSize } from '../public/kiln-report.mjs';
import { principal } from './auth.mjs';
import { kilnOrigin } from './kiln.mjs';
import { assemble } from './transfer.mjs';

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

export async function readJson(req, limit = 8192) {
  if (
    !req.body ||
    req.headers.get('Content-Type') !== 'application/json' ||
    Number(req.headers.get('Content-Length')) > limit
  )
    return;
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
  try {
    return JSON.parse(new TextDecoder().decode(bytes.subarray(0, length)));
  } catch {
    /* malformed input */
  }
}

async function action(req) {
  const input = await readJson(req);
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

async function owner(req, env, path, cors, isLocal) {
  if (req.method === 'OPTIONS')
    return json(204, undefined, {
      ...cors,
      'Access-Control-Allow-Methods': 'GET, POST, PUT',
      'Access-Control-Allow-Headers': 'Authorization, Content-Type, X-Upload, X-Offset',
      'Access-Control-Max-Age': '600',
    });
  const key = /^Bearer ([a-f0-9]{64})$/i.exec(req.headers.get('Authorization') ?? '')?.[1];
  if (!digest(key)) return json(401, undefined, cors);
  const id = await idOf(key);
  const box = inbox(env);
  if (path === '/kiln-reports/mine/boot' && req.method === 'PUT') return upload(req, id, box, env.FILES, cors);
  if (path !== '/kiln-reports/mine') return json(404, undefined, cors);
  if (req.method === 'GET') return receipt(await box.view(id, true), cors);
  const input = req.method === 'POST' && (await action(req));
  if (!input) return json(400, undefined, cors);
  if (input.op === 'create') {
    if (!knownKeys(input, ['op', 'facts', 'keep']) || ![undefined, 'week'].includes(input.keep)) return json(400, undefined, cors);
    if (!isLocal && !(await env.REPORT_LIMIT.limit({ key: req.headers.get('CF-Connecting-IP') || 'unknown' })).success)
      return json(429, undefined, cors);
    return receipt(await box.submit(id, input.facts, input.keep), cors);
  }
  return receipt(await box.owner(id, input), cors);
}

export async function handoff(req, env, url, isLocal) {
  if (!env.KILN_INBOX || !env.FILES) return json(404);
  const origin = req.headers.get('Origin');
  const fromKiln = origin === kilnOrigin(isLocal);
  const cors = fromKiln ? { 'Access-Control-Allow-Origin': origin, Vary: 'Origin' } : {};
  try {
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
    if (!(await principal(req, env))) return json(401);
    const box = inbox(env);
    if (url.pathname === '/kiln-reports' && req.method === 'GET') return receipt(await box.list());
    const match = /^\/kiln-reports\/([a-f0-9]{32})(\/boot)?$/.exec(url.pathname);
    if (!match) return json(404);
    const id = match[1];
    if (match[2]) return req.method === 'GET' ? await download(id, env, box) : json(405);
    if (req.method === 'GET') return receipt(await box.view(id, false));
    const input = req.method === 'POST' && (await action(req));
    return input ? receipt(await box.maintain(id, input)) : json(400);
  } catch {
    return json(503, undefined, cors);
  }
}
