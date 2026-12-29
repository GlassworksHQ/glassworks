'use client';

import { useEffect, useState } from 'react';
import { useKilnT } from '../i18n/kiln';
import { shareable } from './gatherLink';
import { progress, watchProgress } from './progress';
import './beta.css';

export function betaInfo(build: string) {
  const match = /^([1-9]\d{0,8}):([a-f0-9]{40}):([a-z0-9][a-z0-9.-]{0,80})$/.exec(build);
  const [, pr, revision, frame] = match ?? [];
  if (pr && revision && frame) return { pr, revision, frame };
}

// Use Gather's existing allowlist. Keep changes of phase, not every progress tick.
// No browser storage, device queries, network requests or raw installer logs.
export function recordBeta(frame: string, demo: string, changed: (report: string) => void) {
  const started = Date.now();
  const events: string[] = [];
  const seen = new Set<string>();
  let previous = '';
  const record = () => {
    const current = shareable(frame);
    if (!current || location.pathname.split('/')[1] !== frame) return;
    const { state, phase, step, at, total, lines } = current;
    const label = [progress()?.snapshot.demo ? demo : '', at ? at + '/' + total : '', step, phase, state].filter(Boolean).join(' · ');
    const elapsed = Math.floor((Date.now() - started) / 1000) + 's  ';
    const additions: string[] = [];
    if (previous !== label) additions.push(label);
    previous = label;
    for (const raw of lines ?? []) {
      const line = raw.replace(/^\d\d:\d\d:\d\d /, '');
      if (!seen.has(line)) additions.push(line);
      seen.add(line);
    }
    if (!additions.length) return;
    events.push(...additions.map(line => elapsed + line));
    if (events.length > 200) events.splice(0, events.length - 200);
    changed(events.join('\n'));
  };
  record();
  return watchProgress(record);
}

export function BetaReport({ build }: { build: string }) {
  const t = useKilnT();
  const info = betaInfo(build);
  const [recording, setRecording] = useState(false);
  const [report, setReport] = useState('');
  const [review, setReview] = useState(false);
  const frame = info?.frame;
  const [demo] = useState(() => t('beta.demo'));
  useEffect(() => {
    if (recording && frame) return recordBeta(frame, demo, setReport);
  }, [recording, frame, demo]);
  if (!info) return null;
  const heading = t('beta.heading', { pr: info.pr, revision: info.revision.slice(0, 10) });
  const text = heading + '\n' + info.frame + '\n' + info.revision + '\n\n' + report;
  return <aside className="kiln-beta" aria-label={heading}>
    <strong>{heading}</strong>
    <span>{t('beta.notice')}</span>
    <button className="btn strong sm" onClick={() => {
      if (recording) { setRecording(false); setReview(true); }
      else { setReport(''); setRecording(true); setReview(false); }
    }}>{recording ? t('beta.stop') : t('beta.record')}</button>
    {review && <div>
      <textarea aria-label={t('beta.report')} readOnly rows={7} value={text} onFocus={e => { e.currentTarget.select(); }} />
      <a className="btn ghost sm" download={'kiln-beta-' + info.pr + '.txt'}
        href={'data:text/plain;charset=utf-8,' + encodeURIComponent(text)}>{t('beta.report')}</a>
      <button className="btn ghost sm" onClick={() => { setReview(false); setReport(''); }}>{t('beta.discard')}</button>
    </div>}
  </aside>;
}
