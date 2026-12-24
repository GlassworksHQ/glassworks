'use client';

// Only a dedicated bench build has the local rewrite. What it sends is progress.ts's: never a session, form, error
// message or USB object. Log lines must match a complete, known installer message.
import { lazy, Suspense, useEffect, useState } from 'react';
import { DIAGNOSTICS } from './diagnostics';
import { progress, watchProgress } from './progress';
import { useKilnT } from '../i18n/kiln';

/** What the bench is told now, its lines apart: only new ones are sent. */
function reading() {
  const now = progress();
  if (!now) return undefined;
  return { snapshot: now.snapshot, lines: now.diagnostic ? [...now.log, DIAGNOSTICS[now.diagnostic]] : now.log };
}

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
  const t = useKilnT();
  const [key, setKey] = useState('');
  const [requests, setRequests] = useState('');
  const [sharing, share] = useState(false);
  const [online, setOnline] = useState(false);
  const [temporary, setTemporary] = useState(false);
  const [liveLines, setLiveLines] = useState<string[]>([]);
  const [expired, setExpired] = useState(false);
  const stop = () => { remember(''); share(false); setKey(''); };
  useEffect(() => {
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
    let busy = false, dirty = false, closed = false, known = JSON.stringify(reading());
    const pending: string[] = [];
    let send: (() => void) | undefined;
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
      const now = reading();
      if (closed || busy || !now) return;
      busy = true;
      dirty = false;
      const batch = now.lines;
      const events = pending.slice();
      try {
        const delta = [...events, ...batch.filter(l => !sent.has(l))];
        const res = await post({ ...now.snapshot, lines: delta });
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
    const unwatch = watchProgress(() => {
      const next = JSON.stringify(reading());
      if (next === known) return;
      known = next;
      send?.();
    });
    void flush();
    const heartbeat = setInterval(flush, 4000);
    return () => {
      closed = true;
      navigator.usb?.removeEventListener('connect', usb);
      navigator.usb?.removeEventListener('disconnect', usb);
      unwatch();
      clearInterval(heartbeat);
      clearTimeout(timer);
      send = undefined;
      void post({ stop: true }).catch(() => {});
    };
  }, [sharing, key, requests]);
  if (expired) return <aside className="bench-sharing" role="status">{t('bench.ended')}</aside>;
  if (!key) return null;
  return (
    <aside className="bench-sharing" aria-label={t('bench.name')}>
      {sharing ? <>
        <span role="status">{online ? t('bench.sharing') : t('bench.connecting')}</span>
        {requests && <Suspense fallback={<span>{t('bench.opening')}</span>}>
          <Support credential={requests} lines={liveLines} />
        </Suspense>}
        {temporary && <span>{t('bench.temporary')}</span>}
        <button className="link" onClick={stop}>{t('bench.stop')}</button>
      </> : <>
        <span>{t('bench.ask')} {requests && t('bench.askRequests')}</span>
        {requests && <button className="link" onClick={() => { setTemporary(!remember(key + '&requests=' + requests)); share(true); }}>{t('bench.shareRequests')}</button>}
        <button className="link" onClick={() => { setRequests(''); setTemporary(!remember(key)); share(true); }}>{requests ? t('bench.progressOnly') : t('bench.shareProgress')}</button>
        <button className="link" onClick={stop}>{t('bench.noThanks')}</button>
      </>}
    </aside>
  );
}
