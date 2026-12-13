// Buffer a whole line before redaction. USB transfers can split even a single identifier.
const limit = 1024 * 1024;
const maxChunk = 65536;
type Send = (payload: object) => Promise<unknown>;

export function consoleFeed(send: Send, sanitize: (s: string) => string, status: (label: string) => void) {
  let sharing:
    | { stream: string; seq: number; queue: string; pending: string; partial: string; discard: boolean; active: boolean }
    | undefined;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let busy = false;

  function schedule(ms = 150) {
    if (!sharing || busy || timer) return;
    timer = setTimeout(() => {
      timer = undefined;
      void flush();
    }, ms);
  }

  function append(value: string) {
    const s = sharing;
    if (!s) return;
    const lines = (s.partial + value.replace(/\r\n?/g, '\n')).split('\n');
    s.partial = lines.pop()!;
    for (const line of lines) {
      if (s.discard || line.length >= maxChunk) s.queue += '[long or partial line omitted]\n';
      else s.queue += sanitize(line).slice(0, maxChunk - 1) + '\n';
      s.discard = false;
    }
    if (s.partial.length >= maxChunk) {
      s.discard = true;
      s.partial = '';
    }
    if (s.queue.length > limit) {
      const tail = s.queue.slice(-limit);
      s.queue = '[earlier output dropped while offline]\n' + tail.slice(tail.indexOf('\n') + 1);
    }
    if (s.queue) schedule();
  }

  async function flush() {
    const s = sharing;
    if (!s || busy) return;
    busy = true;
    let retry = false;
    try {
      if (!s.active) {
        await send({ action: 'start', stream: s.stream, after: s.seq });
        s.active = true;
      }
      while (sharing === s && (s.pending || s.queue)) {
        // Retry the identical record if the relay accepted it but the acknowledgement was lost.
        if (!s.pending) {
          const end = s.queue.lastIndexOf('\n', maxChunk - 1) + 1;
          s.pending = s.queue.slice(0, end);
          s.queue = s.queue.slice(end);
        }
        await send({ action: 'chunk', stream: s.stream, seq: s.seq + 1, text: s.pending });
        s.seq++;
        s.pending = '';
      }
      if (sharing === s) status('Sharing live');
    } catch {
      if (sharing === s) {
        status('Reconnecting…');
        s.active = false;
        retry = true;
      }
    } finally {
      busy = false;
      if (sharing && (!sharing.active || sharing.queue)) schedule(retry ? 1500 : 0);
      if (sharing !== s && s.active) void send({ action: 'stop', stream: s.stream }).catch(() => {});
    }
  }

  function start(history: string, includeRecent: boolean) {
    if (sharing) return;
    sharing = {
      stream: crypto.randomUUID(),
      seq: 0,
      queue: '',
      pending: '',
      partial: '',
      active: false,
      discard: includeRecent ? history.length > limit : !!history && !/[\r\n]$/.test(history),
    };
    status('Connecting…');
    if (includeRecent) append(history.slice(-limit));
    schedule(0);
  }
  function stop() {
    const s = sharing;
    if (!s) return;
    sharing = undefined;
    clearTimeout(timer);
    timer = undefined;
    status('');
    void send({ action: 'stop', stream: s.stream }).catch(() => {});
  }
  return { start, stop, append, enabled: () => !!sharing };
}
