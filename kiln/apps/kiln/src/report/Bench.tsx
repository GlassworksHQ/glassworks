'use client';

// Only a dedicated bench build has the local rewrite. Never serialize a session, form,
// error message or USB object. Log lines must match a complete, known installer message.
import { useEffect, useState } from 'react';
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
    lines = log;
    send?.();
  }, [step, state, diagnostic, details, at, total]);
}

export function Bench() {
  const [key, setKey] = useState('');
  const [sharing, share] = useState(false);
  const [online, setOnline] = useState(false);
  useEffect(() => {
    const match = /^#bench=([a-f0-9]{64})$/.exec(location.hash);
    if (!match) return;
    history.replaceState(history.state, '', location.pathname + location.search);
    setKey(match[1]!);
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
        const res = await post({ ...current, lines: [...events, ...batch.filter(l => !sent.has(l))] });
        if (res.ok) { sent = new Set(batch); pending.splice(0, events.length); }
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
  }, [sharing, key]);
  if (!key) return null;
  return (
    <aside className="bench-sharing" aria-label="Remote Bench">
      {sharing ? <>
        <span role="status">{online ? 'Sharing Kiln progress with Remote Bench' : 'Connecting to Remote Bench…'}</span>
        <button className="link" onClick={() => setKey('')}>Stop sharing</button>
      </> : <>
        <span>Share steps, USB connection events and filtered installer logs with the person who sent this link?</span>
        <button className="link" onClick={() => share(true)}>Share progress</button>
        <button className="link" onClick={() => setKey('')}>No thanks</button>
      </>}
    </aside>
  );
}
