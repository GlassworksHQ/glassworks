import { redact } from './policy.mjs';

// Console sharing is independent of proposal lifetimes. Nothing here is serialized to disk.
export const terminalLimit = 1024 * 1024;

export function createTerminal(publish) {
  let owner,
    stream,
    seq = 0,
    recent = '';
  const followers = new Set();
  const snapshot = () => ({ live: !!owner, reset: true, text: recent });
  function stop(tab) {
    if (tab !== owner) return;
    owner = undefined;
    publish({ live: false, text: '' });
    for (const res of followers) res.end();
    followers.clear();
  }
  function receive(tab, body) {
    if (typeof body.stream !== 'string' || !body.stream || body.stream.length > 64) return false;
    if (body.action === 'start') {
      if (owner && (owner !== tab || stream !== body.stream)) return false;
      if (stream !== body.stream) {
        seq = Number.isSafeInteger(body.after) && body.after >= 0 ? body.after : 0;
        recent = '';
        stream = body.stream;
      }
      owner = tab;
      publish(snapshot());
      return true;
    }
    if (owner !== tab || stream !== body.stream) return false;
    if (body.action === 'stop') {
      stop(tab);
      return true;
    }
    if (body.action !== 'chunk' || !Number.isSafeInteger(body.seq) || body.seq < 1 || typeof body.text !== 'string') return false;
    if (body.seq <= seq) return true; // Lost acknowledgement.
    if (body.seq !== seq + 1 || body.text.length > 65536 || !body.text.endsWith('\n')) return false;
    const text = redact(body.text.replace(/[\x00-\x08\x0b-\x1f\x7f-\x9f]/g, ''));
    recent += text;
    if (recent.length > terminalLimit) {
      recent = recent.slice(-terminalLimit);
      recent = recent.slice(recent.indexOf('\n') + 1);
    }
    seq = body.seq;
    publish({ live: true, text });
    for (const res of followers) {
      if (res.writableLength > terminalLimit) res.destroy();
      else res.write(text);
    }
    return true;
  }
  function read(res, follow) {
    res.writeHead(200, {
      'Content-Type': 'text/plain; charset=utf-8',
      'Cache-Control': 'no-store',
      'X-Accel-Buffering': 'no',
      'X-Bench-Live': owner ? 'yes' : 'no',
    });
    if (!follow) return res.end(recent);
    res.flushHeaders();
    res.write(recent);
    followers.add(res);
    res.on('close', () => followers.delete(res));
  }
  return { receive, read, stop, snapshot, live: () => !!owner };
}
