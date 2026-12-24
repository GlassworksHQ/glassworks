'use client';
// Sharing this install's progress with a Gather room: asks first, every time a link opens it, then one line with Stop
// sharing, always in view, until it's stopped or the room is gone. Progress only (progress-rules.mjs), one way
// (gatherLink.ts): a room can't ask Kiln for anything.
import { lazy, Suspense, useEffect, useRef, useState } from 'react';
import { useKilnT } from '../i18n/kiln';
import type { Invite } from './GatherInvite';
import { openGather, type GatherLink, type LinkState } from './gatherLink';
import { save, takeSaved } from './gatherResume';
import './gather.css';

// The local demo's simulated checks: not in a production build at all.
const Checks = process.env.NODE_ENV !== 'production' ? lazy(() => import('./Gather')) : undefined;

export default function Share({ invite }: { invite: Invite }) {
  const t = useKilnT();
  const [mode, setMode] = useState<'ask' | 'progress' | 'checks' | 'off'>(invite.resumed ? 'progress' : 'ask');
  const [state, setState] = useState<LinkState>(invite.resumed ? 'reconnecting' : 'connecting');
  const link = useRef<GatherLink | undefined>(undefined);
  useEffect(() => {
    if (mode !== 'progress') return;
    const open = (o: Pick<Invite, 'key' | 'frame' | 'resumed'>) => { link.current = openGather({ url: invite.url, ...o, onState: setState }); };
    // a tick later, so an effect React runs twice (development) doesn't spend the link on the first
    const first = setTimeout(() => { open(invite); });
    const leave = () => {
      const saved = link.current?.leave();
      link.current = undefined;
      if (saved) save(saved);
    };
    // the browser kept the page and brought it back
    const back = (e: PageTransitionEvent) => {
      const saved = e.persisted ? takeSaved() : undefined;
      if (saved) open({ ...saved, resumed: true });
    };
    addEventListener('pagehide', leave);
    addEventListener('pageshow', back);
    return () => {
      clearTimeout(first);
      removeEventListener('pagehide', leave);
      removeEventListener('pageshow', back);
      link.current?.stop();
      link.current = undefined;
    };
  }, [mode, invite]);
  // A sheet that asks for a click treats one outside it as its own: this strip's stays the strip's, and Stop sharing
  // works while one is open.
  const strip = useRef<HTMLElement>(null);
  useEffect(() => {
    const own = (e: Event) => { e.stopPropagation(); };
    const el = strip.current;
    el?.addEventListener('pointerdown', own);
    return () => el?.removeEventListener('pointerdown', own);
  }, [mode]);
  if (mode === 'off') return null;
  if (mode === 'checks') return Checks ? <Suspense fallback={null}><Checks credential={invite.key} /></Suspense> : null;
  const over = state === 'ended' || state === 'unreachable';
  return (
    <aside ref={strip} className="bench-sharing gather-sharing" aria-label={t('gather.name')}>
      {mode === 'ask' ? <>
        <span className="gather-ask"><b>{t('gather.ask')}</b> {t('gather.what')}</span>
        <span className="gather-choices">
          <button className="btn strong sm" onClick={() => { setMode('progress'); }}>{t('bench.shareProgress')}</button>
          {invite.demo && Checks && <button className="btn ghost sm" onClick={() => { setMode('checks'); }}>{t('bench.shareRequests')}</button>}
          <button className="btn ghost sm" onClick={() => { setMode('off'); }}>{t('bench.noThanks')}</button>
        </span>
      </> : <>
        <span role="status">{
          state === 'sharing' ? <><i className="gather-live" aria-hidden="true" />{t('gather.sharing')}</>
            : state === 'paused' ? t('gather.paused')
            : state === 'reconnecting' ? t('gather.reconnecting')
            : state === 'ended' ? t('gather.ended')
            : state === 'unreachable' ? t('gather.unreachable')
            : t('gather.connecting')
        }</span>
        <button className="btn ghost sm" onClick={() => { setMode('off'); }}>{over ? t('shell.close') : t('bench.stop')}</button>
      </>}
    </aside>
  );
}
