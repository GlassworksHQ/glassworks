// The connection to a Gather room, one way: Kiln says where it is, and reads two things back, the key that lets this tab
// carry on after a reload and the reason a room closed it. There is no other message, so there is nothing a room could
// ask Kiln to do. It never throws, and never waits on anything the install does.
import { kilnText } from '../i18n/kiln';
import { madeFrom } from '../i18n/made';
import { progress, watchProgress } from './progress';
import { maxLines, phaseName, readProgress, stepName } from './progress-rules.mjs';
import type { Saved } from './gatherResume';

/** `paused`: this page isn't the shared frame's. `ended`: the room closed it. `unreachable`: no way to it. */
export type LinkState = 'connecting' | 'sharing' | 'paused' | 'reconnecting' | 'ended' | 'unreachable';

export interface GatherLink {
  /** Stops sharing: the room is told, and the key is worth nothing after. */
  stop(): void;
  /** The page is going: closes, and gives what the next one needs to carry on. */
  leave(): Saved | undefined;
}

/** The least time between two messages. Only the newest progress goes, never a queue of it. */
const EVERY_MS = 1000;
const ANSWER_MS = 15_000;
const WAIT_MS = [1000, 2000, 4000, 8000, 15_000, 30_000];
/** How long to keep trying: a link nobody answered, and sharing that was cut. */
const GIVE_UP_MS = { link: 60_000, resume: 10 * 60_000 };
/** The room's own closes, which trying again can't change: ended, taken over, refused. */
const FINAL = new Set([4000, 4001, 4003]);

/**
 * What may be told now, or undefined on another page. A step's name goes only when it's Kiln's own fixed text: one made
 * with an argument, or from the frame's words, goes as "Device".
 */
export function shareable(frame: string, usb?: 'attached' | 'detached') {
  const now = progress();
  if (!now || now.snapshot.frame !== frame) return undefined;
  const { step, state, phase, percent, at, total } = now.snapshot;
  const text = madeFrom(step);
  return readProgress({
    frame,
    step: text && !text.args && stepName.test(step) ? step : kilnText('usb.rail.device'),
    state,
    phase: phase && phaseName.test(phase) ? phase : undefined,
    percent: percent === undefined ? undefined : Math.min(100, Math.max(0, percent)),
    at,
    total,
    usb,
    lines: now.log.slice(-maxLines),
  });
}

/** The key in a room's answer; anything else it says is nothing to Kiln. */
function resumeKey(data: unknown): string | undefined {
  try {
    const key: unknown = JSON.parse(String(data))?.resume;
    return typeof key === 'string' && /^[a-f0-9]{64}$/.test(key) ? key : undefined;
  } catch { return undefined; }
}

export function openGather(o: { url: string; frame: string; key: string; resumed: boolean; onState(s: LinkState): void }): GatherLink {
  let { key, resumed } = o;
  let socket: WebSocket | undefined;
  let done = false;
  let accepted = false;
  let sent = '';
  let sentAt = -Infinity;
  let tries = 0;
  let lostAt: number | undefined;
  let usb: 'attached' | 'detached' | undefined;
  let answer: ReturnType<typeof setTimeout> | undefined;
  let retry: ReturnType<typeof setTimeout> | undefined;
  let next: ReturnType<typeof setTimeout> | undefined;

  const say = () => {
    if (done) return;
    const now = progress();
    if (now ? now.snapshot.frame !== o.frame : accepted) o.onState('paused');
    else if (accepted) o.onState('sharing');
    else o.onState(resumed ? 'reconnecting' : 'connecting');
  };
  const drop = () => {
    clearTimeout(answer);
    clearTimeout(next);
    next = undefined;
    const old = socket;
    socket = undefined;
    accepted = false;
    try { old?.close(); } catch { /* already gone */ }
  };
  const finish = () => {
    done = true;
    clearTimeout(retry);
    unwatch();
    navigator.usb?.removeEventListener('connect', attached);
    navigator.usb?.removeEventListener('disconnect', detached);
    removeEventListener('online', online);
    removeEventListener('offline', offline);
    drop();
  };
  const end = (state: 'ended' | 'unreachable') => { finish(); o.onState(state); };
  const lost = () => {
    drop();
    if (done) return;
    lostAt ??= performance.now();
    if (performance.now() - lostAt > (resumed ? GIVE_UP_MS.resume : GIVE_UP_MS.link)) {
      end(resumed ? 'ended' : 'unreachable');
      return;
    }
    say();
    const step = WAIT_MS[Math.min(tries++, WAIT_MS.length - 1)] ?? 30_000;
    // nosemgrep: rules_lgpl_javascript_crypto_rule-node-insecure-random-generator -- jitter so reconnects spread out and nothing secret
    const wait = step * (0.8 + Math.random() * 0.4);
    clearTimeout(retry);
    retry = setTimeout(open, wait);
  };
  const push = () => {
    if (done || next || socket?.readyState !== WebSocket.OPEN) return;
    const wait = sentAt + EVERY_MS - performance.now();
    // a slow network: wait for what's on its way, then send only the newest
    if (wait > 0 || socket.bufferedAmount > 0) {
      next = setTimeout(() => { next = undefined; push(); }, Math.max(wait, 250));
      return;
    }
    const now = shareable(o.frame, usb);
    const packet = now && JSON.stringify({ op: 'share', ...now });
    if (!packet || packet === sent) return;
    try { socket.send(packet); } catch { return; }
    sent = packet;
    sentAt = performance.now();
  };
  // a link works once, so it isn't spent before there is something to say
  function open() {
    retry = undefined;
    if (done || socket) return;
    say();
    if (!shareable(o.frame)) { lostAt = undefined; return; }
    let ws: WebSocket;
    try { ws = new WebSocket(o.url, ['gather', key]); } catch { lost(); return; }
    socket = ws;
    sent = '';
    sentAt = -Infinity;
    answer = setTimeout(() => { if (socket === ws) lost(); }, ANSWER_MS);
    ws.onopen = () => { if (socket === ws) push(); };
    ws.onmessage = (e) => {
      const fresh = socket === ws ? resumeKey(e.data) : undefined;
      if (!fresh) return;
      clearTimeout(answer);
      key = fresh;
      resumed = true;
      accepted = true;
      tries = 0;
      lostAt = undefined;
      say();
    };
    ws.onclose = (e) => {
      if (socket !== ws) return;
      if (FINAL.has(e.code)) end('ended'); else lost();
    };
  }
  const changed = () => {
    if (done) return;
    if (!socket && !retry) open(); else { say(); push(); }
  };
  const attached = () => { usb = 'attached'; push(); };
  const detached = () => { usb = 'detached'; push(); };
  const online = () => { if (retry) { lostAt = undefined; clearTimeout(retry); open(); } };
  const offline = () => { if (socket) lost(); };

  const unwatch = watchProgress(changed);
  navigator.usb?.addEventListener('connect', attached);
  navigator.usb?.addEventListener('disconnect', detached);
  addEventListener('online', online);
  addEventListener('offline', offline);
  open();

  return {
    stop() {
      if (done) return;
      try { if (socket?.readyState === WebSocket.OPEN) socket.send(JSON.stringify({ op: 'stop' })); } catch { /* the close says it too */ }
      finish();
    },
    leave() {
      if (done) return undefined;
      finish();
      return { key, frame: o.frame };
    },
  };
}
