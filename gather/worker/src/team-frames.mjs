import { draft, catalogScripts, validateScripts, mergeScripts } from '../../checks/frames.mjs';
import { pullDesign } from './github.mjs';
import { principal } from './auth.mjs';

// Separate object from the expiring session directory. A frame outlives its rooms.
const store = (env) => env.WORKSPACES.get(env.WORKSPACES.idFromName('frames'));
export async function teamCatalog(data, env) {
  const frames = new Map(data.frames.map((frame) => [frame.id, frame]));
  for (const saved of await store(env).frames()) {
    const main = frames.get(saved.id);
    const frame = main ?? {
      id: saved.id,
      name: saved.name,
      status: 'bring-up',
      summary: '',
      display: saved.display ?? null,
      body: saved.body,
      api: null,
      image: false,
      kiln: null,
      draft: true,
    };
    // A merged design takes over the same id. Never grant a draft an installer
    // or let its scripts replace the repository's reviewed ones.
    const scripts = new Map();
    for (const item of [...catalogScripts(saved.id, frame.name, saved.scripts), ...(frame.scripts ?? [])])
      scripts.set(item.title, item);
    frames.set(saved.id, { ...frame, pr: saved.pr, scripts: [...scripts.values()] });
  }
  return { ...data, frames: [...frames.values()] };
}

function publisher(req, env) {
  if (!env.GATHER_FRAME_TOKEN || env.GATHER_FRAME_TOKEN.length < 32 || req.headers.has('Origin')) return false;
  const encoder = new TextEncoder();
  const expected = encoder.encode('Bearer ' + env.GATHER_FRAME_TOKEN);
  const given = encoder.encode(req.headers.get('Authorization') ?? '');
  return given.length === expected.length && crypto.subtle.timingSafeEqual(given, expected);
}

export async function saveFrame(req, env, isLocal) {
  const sameOrigin = req.headers.get('Origin') === new URL(req.url).origin;
  const user = sameOrigin && (await principal(req, env, true));
  if (!user && !publisher(req, env)) return new Response(null, { status: 403 });
  if (req.headers.get('Content-Type') !== 'application/json' || Number(req.headers.get('Content-Length')) > 8192)
    return new Response(null, { status: 400 });
  let input;
  try {
    const decoder = new TextDecoder();
    let size = 0,
      text = '';
    for await (const chunk of req.body) {
      size += chunk.length;
      if (size > 8192) return new Response(null, { status: 413 });
      text += decoder.decode(chunk, { stream: true });
    }
    input = draft(JSON.parse(text + decoder.decode()));
  } catch {
    return Response.json({ error: 'Invalid Gather frame or script.' }, { status: 400 });
  }
  if (input.pr && !isLocal) {
    try {
      const design = await pullDesign(input.pr, input.id, user?.token);
      if (design?.gather) input.scripts = mergeScripts(validateScripts(design.gather), input.scripts);
      // Copy only numeric measurements from an unmerged PR, never its CSS or URLs.
      if (!input.body && design?.model?.body) {
        const { width, height, depth, radius } = design.model.body;
        input = draft({ ...input, body: { width, height, depth, radius, bezel: design.model.bezel } });
      }
      if (!input.display && design?.display) {
        const { width, height } = design.display;
        input = draft({ ...input, display: { width, height } });
      }
    } catch {
      return Response.json({ error: 'Check the Glassworks PR number and its frame design.' }, { status: 422 });
    }
  }
  if (!(await store(env).putFrame(input)))
    return Response.json({ error: 'Frame or script limit reached.' }, { status: 409 });
  return Response.json({ id: input.id, pr: input.pr, scripts: input.scripts ?? [] });
}
