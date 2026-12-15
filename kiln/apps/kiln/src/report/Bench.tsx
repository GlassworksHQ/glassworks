'use client';

// Only a dedicated bench build has the local rewrite. Never serialize a session, form,
// error message or USB object. Log lines must match a complete, known installer message.
import { lazy, Suspense, useEffect, useState } from 'react';
import { DIAGNOSTICS, type Diagnostic } from './diagnostics';

export interface BenchDetails {
  phase?: string;
  fraction?: number;
  log: string[];
}
interface Snapshot {
  frame: string;
  step: string;
  phase?: string;
  state: string;
  percent?: number;
  demo: boolean;
  at?: number;
  total?: number;
}
const milestone = /^(?:boot read twice, hashes match|U-Boot started from RAM; waiting for its fastboot|installer started; waiting for it to reconnect|app downloaded and checked|Loader saved in this browser and verified|rebooting into Android|adb connected; waiting for Android to finish starting|adb stopped answering \(adbd restarted\?\); connecting again|(?:boot|vbmeta|recovery|misc|dtbo|logo|env|splash|bootloader|vendor_boot)(?:_[ab])? (?:saved, \d+ [KM]iB|flashed and verified|restored and verified))$/;

export function safeLines(log: string[]) {
  return log.filter(line => milestone.test(line.replace(/^\d\d:\d\d:\d\d /, ''))).slice(-60);
}

let current: Snapshot | undefined;
let gatherUpdate: ((s: Snapshot) => void) | undefined;
function watchGather(update: (s: Snapshot) => void) {
  gatherUpdate = update;
  if (current) update(current);
  return () => { if (gatherUpdate === update) gatherUpdate = undefined; };
}
let lines: string[] = [];
let send: (() => void) | undefined;

export function useBench(step: string, state: string, diagnostic?: Diagnostic, details?: BenchDetails, at?: number, total?: number) {
  useEffect(() => {
    if (process.env.NEXT_PUBLIC_KILN_BENCH !== '1') return;
    const frame = location.pathname.split('/')[1] || 'Kiln';
    const phase = details?.phase ?? diagnostic;
    const percent = details?.fraction === undefined ? undefined : Math.round(details.fraction * 100);
    const snap = { frame, step, phase, state, percent, at, total, demo: new URLSearchParams(location.search).has('demo') };
    const log = safeLines(details?.log ?? []);
    if (diagnostic) log.push(DIAGNOSTICS[diagnostic]);
    if (JSON.stringify(snap) === JSON.stringify(current) && log.join('\n') === lines.join('\n')) return;
    current = snap;
    gatherUpdate?.(snap);
    lines = log;
    send?.();
  }, [step, state, diagnostic, details, at, total]);
}

const Gather = lazy(() => import('./Gather'));
const Support = lazy(() => import('./KilnSupport'));
const invite = /^([a-f0-9]{64})(?:&requests=([a-f0-9]{64}))?$/;
const sessionKey = 'kiln:bench-sharing';

function remember(key: string) {
  try {
    if (key) sessionStorage.setItem(sessionKey, key);
    else sessionStorage.removeItem(sessionKey);
    return true;
  } catch { return false; }
}

export function Bench() {
  const [gather, setGather] = useState('');
  const [key, setKey] = useState('');
  const [requests, setRequests] = useState('');
  const [sharing, share] = useState(false);
  const [online, setOnline] = useState(false);
  const [temporary, setTemporary] = useState(false);
  const [liveLines, setLiveLines] = useState<string[]>([]);
  const [expired, setExpired] = useState(false);
  const stop = () => { remember(''); share(false); setKey(''); };
  useEffect(() => {
    if (process.env.NODE_ENV !== 'production' && location.origin === 'http://127.0.0.1:5174' &&
        /^#gather=[a-f0-9]{64}$/.test(location.hash)) {
      const credential = location.hash.slice(8);
      history.replaceState(history.state, '', location.pathname + location.search);
      remember('');
      if (new URLSearchParams(location.search).has('demo')) setGather(credential);
      return;
    }
    const match = location.hash.startsWith('#bench=') && invite.exec(location.hash.slice(7));
    if (match) {
      history.replaceState(history.state, '', location.pathname + location.search);
      remember('');
      setKey(match[1]!);
      setRequests(match[2] ?? '');
      return;
    }
    // A new invite always needs a click. Restore only consent already given in this tab.
    try {
      const prior = sessionStorage.getItem(sessionKey);
      const saved = prior && invite.exec(prior);
      if (saved && !window.opener) {
        setKey(saved[1]!);
        setRequests(saved[2] ?? '');
        share(true);
      }
    } catch { /* Storage disabled. Consent lasts only for this page. */ }
  }, []);
  useEffect(() => {
    if (!key || !sharing) return;
    let sent = new Set<string>();
    let busy = false, dirty = false, closed = false;
    const pending: string[] = [];
    const usb = (event: Event) => {
      if (pending.length < 12) pending.push(event.type === 'connect' ? 'USB device attached' : 'USB device detached');
      send?.();
    };
    navigator.usb?.addEventListener('connect', usb);
    navigator.usb?.addEventListener('disconnect', usb);
    let timer: ReturnType<typeof setTimeout> | undefined;
    const post = (body: unknown) => fetch('/__bench', {
      method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + key },
      body: JSON.stringify(body), signal: AbortSignal.timeout(5000), keepalive: true,
    });
    const flush = async () => {
      if (closed || busy || !current) return;
      busy = true;
      dirty = false;
      const batch = lines;
      const events = pending.slice();
      try {
        const delta = [...events, ...batch.filter(l => !sent.has(l))];
        const res = await post({ ...current, lines: delta });
        if (!closed && requests && res.ok && delta.length) setLiveLines(delta);
        if (res.ok) { sent = new Set(batch); pending.splice(0, events.length); }
        if (!closed && (res.status === 401 || res.status === 403 || res.status === 404)) {
          setExpired(true);
          remember('');
          share(false);
          setKey('');
        }
        if (!closed) setOnline(res.ok);
      } catch { if (!closed) setOnline(false); }
      busy = false;
      if (dirty && !closed) send?.();
    };
    send = () => {
      dirty = true;
      if (!timer) timer = setTimeout(() => { timer = undefined; void flush(); }, 180);
    };
    void flush();
    const heartbeat = setInterval(flush, 4000);
    return () => {
      closed = true;
      navigator.usb?.removeEventListener('connect', usb);
      navigator.usb?.removeEventListener('disconnect', usb);
      clearInterval(heartbeat);
      clearTimeout(timer);
      send = undefined;
      void post({ stop: true }).catch(() => {});
    };
  }, [sharing, key, requests]);
  if (gather) return <Suspense fallback={null}><Gather credential={gather} watch={watchGather} /></Suspense>;
  if (expired) return <aside className="bench-sharing" role="status">Sharing ended. Open a new Remote Bench invitation to share again.</aside>;
  if (!key) return null;
  return (
    <aside className="bench-sharing" aria-label="Remote Bench">
      {sharing ? <>
        <span role="status">{online ? 'Sharing Kiln progress with Remote Bench' : 'Connecting to Remote Bench…'}</span>
        {requests && <Suspense fallback={<span>Opening requests…</span>}>
          <Support credential={requests} lines={liveLines} />
        </Suspense>}
        {temporary && <span>Sharing ends if you reload this page.</span>}
        <button className="link" onClick={stop}>Stop sharing</button>
      </> : <>
        <span>Share steps, USB events and filtered logs? {requests && 'Support also lists saved partition names and sizes. You review requests before sharing diagnostics, files or screenshots.'}</span>
        {requests && <button className="link" onClick={() => { setTemporary(!remember(key + '&requests=' + requests)); share(true); }}>Share and review requests</button>}
        <button className="link" onClick={() => { setRequests(''); setTemporary(!remember(key)); share(true); }}>{requests ? 'Progress only' : 'Share progress'}</button>
        <button className="link" onClick={stop}>No thanks</button>
      </>}
    </aside>
  );
}
