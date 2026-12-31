/* global FixedLengthStream */
import { binaryLimit, chunkSize } from '../public/transfers.mjs';
import { signature } from '../public/names.mjs';
import { imageKind } from './history.mjs';

const deny = () => new Response(null, { status: 404 });
const checksum = (sha) => Uint8Array.from(sha.match(/../g), (part) => parseInt(part, 16));

// Join private parts without buffering the file in the Worker. R2 validates
// the complete SHA-256 before the result can enter the room or back a write.
export async function assemble(bucket, parts, object, size, sha) {
  const { readable, writable } = new FixedLengthStream(size);
  const feed = async () => {
    try {
      for (const key of parts) {
        const part = await bucket.get(key);
        await part.body.pipeTo(writable, { preventClose: true });
      }
      await writable.close();
    } catch (error) {
      await writable.abort(error);
      throw error;
    }
  };
  await Promise.all([bucket.put(object, readable, { sha256: checksum(sha) }), feed()]);
}

export async function transfer(req, env, user, id) {
  const creator = user?.id;
  let name = '';
  try {
    name = decodeURIComponent(req.headers.get('X-Name') || '').slice(0, 400);
  } catch {
    /* An unreadable name falls back to a generic one. */
  }
  const key = /^Bearer ([0-9a-f]{64})$/.exec(req.headers.get('Authorization') || '')?.[1];
  const sha = req.headers.get('X-SHA256');
  const length = Number(req.headers.get('Content-Length'));
  const size = Number(req.headers.get('X-Size') ?? length);
  const offset = Number(req.headers.get('X-Offset') ?? 0);
  const upload = req.headers.get('X-Upload');
  if (
    !key ||
    !req.body ||
    !/^[0-9a-f]{64}$/.test(sha || '') ||
    !Number.isSafeInteger(size) ||
    size <= 0 ||
    size > binaryLimit ||
    !Number.isSafeInteger(offset) ||
    offset < 0 ||
    offset >= size ||
    offset % chunkSize ||
    length !== Math.min(size - offset, chunkSize)
  )
    return deny();
  const room = key.slice(0, 24);
  const stub = env.ROOMS.get(env.ROOMS.idFromName(room));
  const scope = await stub.authorizeTransfer(key, creator, id);
  if (!scope) return deny();
  const freshKey = () => room + '/' + crypto.randomUUID();
  const bucket = env.FILES;
  let object = freshKey(),
    parts;
  try {
    if (size > chunkSize) {
      await bucket.put(object, req.body);
      const next = await stub.addPart(key, creator, id, scope, { upload, object, sha, size, offset, length });
      if (!next) throw Error('Stale transfer');
      if (!next.parts) return Response.json(next);
      parts = next.parts;
      object = freshKey();
      await assemble(bucket, parts, object, size, sha);
    } else await bucket.put(object, req.body, { sha256: checksum(sha) });
    const file = { object, size, sha, name, from: user && signature(user) };
    if (scope.share) {
      const head = await bucket.get(object, { range: { offset: 0, length: Math.min(16, size) } });
      file.image = size <= 15 * 1024 * 1024 && imageKind(new Uint8Array(await head.arrayBuffer()));
    }
    const entry = await stub.completeTransfer(key, creator, id, scope, file);
    if (!entry) throw Error('Transfer expired');
    return Response.json(entry, { headers: { 'Cache-Control': 'no-store' } });
  } catch {
    await bucket.delete(object);
    return deny();
  } finally {
    if (parts) await bucket.delete(parts);
  }
}
