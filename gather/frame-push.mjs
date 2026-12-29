import { draft, scriptLinks } from './checks/frames.mjs';

export async function publishFrame(origin, args, token = process.env.GATHER_FRAME_TOKEN) {
  const frame = draft(args);
  const links = scriptLinks(frame.id, frame.name, frame.scripts).map((s) => origin + '/check#' + s.id);
  const body = JSON.stringify(frame);
  const local = origin.startsWith('http://127.0.0.1:');
  const headers = { 'Content-Type': 'application/json' };
  if (local) headers.Origin = origin;
  else if (token) headers.Authorization = 'Bearer ' + token;
  else
    return {
      published: false,
      links,
      reviewUrl: origin + '/?frame#' + encodeURIComponent(body),
      message:
        'A signed-in maintainer can review and save this frame in Gather. Do not send the review link to the device owner.',
    };
  const response = await fetch(origin + '/workspace/frame', {
    method: 'POST',
    headers,
    body,
    redirect: 'error',
    signal: AbortSignal.timeout(20000),
  });
  if (!response.ok) throw Error('Gather could not save this frame (' + response.status + ').');
  return { published: true, ...(await response.json()), links };
}
