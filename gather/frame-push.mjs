import { draft, scriptLinks } from './checks/frames.mjs';

export async function publishFrame(origin, args, token = process.env.GATHER_FRAME_TOKEN, delegate) {
  const frame = draft(args);
  const links = scriptLinks(frame.id, frame.name, frame.scripts).map((s) => origin + '/check#' + s.id);
  const body = JSON.stringify(frame);
  const local = /^http:\/\/127\.0\.0\.1:[1-9]\d{0,4}$/.test(origin);
  const endpoint = local
    ? new URL('http://127.0.0.1/workspace/frame')
    : new URL('https://gather.glassworks.dev/workspace/frame');
  if (local) endpoint.port = new URL(origin).port;
  if (endpoint.origin !== origin) throw Error('Invalid Gather origin');
  const headers = { 'Content-Type': 'application/json' };
  if (delegate) headers['X-Gather-Agent'] = delegate;
  else if (local) headers.Origin = origin;
  else if (token) headers.Authorization = 'Bearer ' + token;
  else
    return {
      published: false,
      links,
      reviewUrl: origin + '/?frame#' + encodeURIComponent(body),
      message:
        'A signed-in maintainer can review and save this frame in Gather. Do not send the review link to the device owner.',
    };
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- Exact Gather or numeric loopback origin checked above. Only Gather receives authorization. Redirects fail.
  const response = await fetch(endpoint, {
    method: 'POST',
    headers,
    body,
    redirect: 'error',
    signal: AbortSignal.timeout(20000),
  });
  if (!response.ok) throw Error('Gather could not save this frame (' + response.status + ').');
  return { published: true, ...(await response.json()), links };
}
