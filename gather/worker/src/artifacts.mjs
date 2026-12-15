// The public endpoint never accepts an object key, filename or an arbitrary destination.
// The room supplies the type and checks the capability both before and after upload.
export const types = {
  photo: { title: 'Panel photo', name: 'panel.jpg', max: 10 * 1024 * 1024 },
  screenshot: { title: 'Panel screenshot', name: 'screenshot.png', max: 10 * 1024 * 1024 },
  boot: { title: 'Original boot image', name: 'boot.img', max: 64 * 1024 * 1024 },
};
export { fileLimit as limit } from '../public/transfers.mjs';
const deny = () => new Response(null, { status: 404 });
export async function artifact(req, env, user, key, id) {
  const stub = env.ROOMS.get(env.ROOMS.idFromName(key.slice(0, 24)));
  const access = await stub.access(key, user?.id, id, req.method);
  if (!access) return deny();
  if (req.method === 'GET') {
    const range = req.headers.get('Range');
    const match = /^bytes=(\d+)-(\d+)$/.exec(range ?? '');
    const offset = Number(match?.[1]),
      end = Number(match?.[2]);
    if (range && (!match || end < offset || end >= access.size)) return deny();
    const object = await env.FILES.get(access.object, match ? { range: { offset, length: end - offset + 1 } } : {});
    if (!object) return deny();
    return new Response(object.body, {
      status: match ? 206 : 200,
      headers: {
        'Cache-Control': 'private, no-store',
        'Content-Type': 'application/octet-stream',
        'Content-Disposition': 'attachment; filename="' + access.name + '"',
        'Content-Length': String(match ? end - offset + 1 : object.size),
        ...(match ? { 'Content-Range': 'bytes ' + offset + '-' + end + '/' + object.size } : {}),
        'X-Content-Type-Options': 'nosniff',
        'X-SHA256': access.sha,
      },
    });
  }
  if (req.method === 'DELETE') {
    if (!(await stub.removeFile(key, user?.id, id))) return deny();
    return new Response(null, { status: 204 });
  }
  const size = Number(req.headers.get('Content-Length'));
  const sha = req.headers.get('X-SHA256');
  const archive = req.headers.get('X-Archive') === 'yes';
  if (
    !req.body ||
    !Number.isSafeInteger(size) ||
    size <= 0 ||
    size > types[access.check].max ||
    !/^[a-f0-9]{64}$/.test(sha || '') ||
    (archive && access.check !== 'boot') ||
    req.headers.get('X-Consent') !== 'share'
  )
    return new Response(null, { status: 400 });
  const object = key.slice(0, 24) + '/' + crypto.randomUUID();
  const bytes = Uint8Array.from(sha.match(/../g), (pair) => parseInt(pair, 16));
  try {
    const saved = await env.FILES.put(object, req.body, { sha256: bytes });
    if (saved.size !== size) throw Error('Size mismatch');
    const signature = {
      photo: [255, 216, 255],
      screenshot: [137, 80, 78, 71, 13, 10, 26, 10],
      boot: [65, 78, 68, 82, 79, 73, 68, 33],
    }[access.check];
    const head = await env.FILES.get(object, { range: { offset: 0, length: signature.length } });
    const actual = new Uint8Array(await head.arrayBuffer());
    if (!signature.every((value, i) => actual[i] === value)) throw Error('Unexpected file type');
  } catch {
    await env.FILES.delete(object);
    return new Response(null, { status: 422 });
  }
  // A simultaneous decline, duplicate upload or expired room must fail closed.
  if (!(await stub.completeFile(key, { id, object, sha, archive, size }))) {
    await env.FILES.delete(object);
    return deny();
  }
  return new Response(null, { status: 204 });
}
