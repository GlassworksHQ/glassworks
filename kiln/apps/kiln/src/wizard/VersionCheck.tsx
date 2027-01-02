'use client';
// A panel whose partition table Kiln doesn't know: the read-only check its error page offers (kiln-core reader.ts, the frame's
// `versionCheck`). It asks for the panel again, reads, and ends in a report the person sees in full before it goes anywhere.
// Their panel's own startup software stays on their computer, and saving it comes before sending.
import type { CheckStage, VersionFacts } from '@glassworks/kiln-core';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Note } from '../components/Kit';
import { Foot } from '../components/Nav';
import { LoaderStopped } from '@glassworks/kiln-core';
import { nothingPicked } from '../device/adbAsk';
import { rich } from '../device/rich';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { checkNote } from '../report/checkNote';
import { browserLine } from '../report/problem';
import { ReportTrigger, type Subject } from '../report/ReportForm';
import { useStopHere } from '../report/stopHere';
import { stopFor } from '../report/tries';
import type { StandardSession } from '../standard/session';
import { explain } from './explain';
import type { Session } from './session';
import type { Failure, WizardState } from './state';
import x from './screens.module.css';

/** How much of the whole each part takes, by what it reads: the startup software twice is most of it, then programs of its system. */
const SHARE: Record<CheckStage, [from: number, size: number]> = { boot: [0, 0.34], again: [0.34, 0.34], try: [0.68, 0.04], system: [0.72, 0.28] };
/** Before this much is through, or this soon, a time left would only be a guess. */
const TELL_AFTER = 0.04, TELL_AFTER_MS = 2_500;

/** `again`: why a newer check didn't begin. The finished report stays. */
type State = { at: 'running'; stage: CheckStage; done: number; began: number } | { at: 'done'; facts: VersionFacts; save?: 'busy' | 'saved' | 'failed'; again?: { why: unknown } } | { at: 'stopped'; why: unknown };

export interface VersionCheckView {
  /** Starts it: call it straight from the click, which opens the browser's list. Undefined: this page offers none. */
  start?: () => void;
  /** It was started, and the browser's list is open or the panel being opened. */
  busy?: boolean;
  /** That, or why the last try ended, for the page that offers it. */
  stopped?: ReactNode;
  /** The check's own screen, in place of that page. */
  screen?: ReactNode;
}

export function useVersionCheck(session: StandardSession, s: Pick<WizardState, 'flow'>, failure: Failure): VersionCheckView {
  const t = useKilnT();
  const tx = useText();
  const wizard = 'checkVersion' in session ? session as Session : undefined;
  const offered = !!failure.partitions && s.flow === 'install' && !!wizard?.canCheckVersion;
  const [state, setState] = useState<State>();
  const [busy, setBusy] = useState(false);
  const running = useRef<AbortController | undefined>(undefined);
  useEffect(() => () => { running.current?.abort(); }, []);
  // What was pressed is gone with its page, so the next one's heading gets the focus and is read out.
  const page = state?.at === 'stopped' ? undefined : state?.at, last = useRef(page);
  useEffect(() => {
    if (last.current === page) return;
    last.current = page;
    const h = document.getElementById('h');
    h?.setAttribute('tabindex', '-1');
    h?.focus({ preventScroll: true });
  }, [page]);
  // the footer's "Report a problem" is about the check as soon as there is one
  const subject = state?.at === 'done' ? (): Subject => ({
    frame: session.standard.id, about: failure.diagnosis, failure: state.facts, found: checkNote(state.facts), browser: browserLine(), stopped: stopFor(failure),
  }) : undefined;
  useStopHere(subject);
  if (!offered) return {};

  const start = () => {
    if (running.current) return; // one click, one check
    const mine = new AbortController();
    running.current = mine;
    setBusy(true);
    let began: number | undefined;
    const live = (next: State | undefined | ((s?: State) => State)) => { if (running.current === mine) { setBusy(false); setState(next); } };
    const end = (next: Parameters<typeof live>[0]) => { live(next); if (running.current === mine) running.current = undefined; };
    wizard.checkVersion((stage, fraction) => {
      const [from, size] = SHARE[stage];
      began ??= Date.now();
      live({ at: 'running', stage, done: from + size * Math.min(1, Math.max(0, fraction)), began });
    }, mine.signal).then(
      (facts) => { end({ at: 'done', facts }); },
      (why: unknown) => { end(mine.signal.aborted ? undefined : (s) => (s?.at === 'done' ? { ...s, again: { why } } : { at: 'stopped', why })); },
    );
  };
  const stop = () => { running.current?.abort(); running.current = undefined; setBusy(false); setState(undefined); };
  const picking = busy && <p className="status work" role="status">{t('ask.selecting', { the: session.standard.the })}</p>;

  if (state?.at === 'running') {
    const percent = Math.round(state.done * 100), past = Date.now() - state.began;
    const left = state.done > TELL_AFTER && past > TELL_AFTER_MS ? (past / state.done) * (1 - state.done) / 1000 : undefined;
    const stage = t(`versionCheck.stage.${state.stage}`);
    return { screen: (
      <section className="card" aria-labelledby="h">
        <p className={x.eyebrow}><i className={`${x.dot} ${x.dotWarn} ${x.dotPulse}`} aria-hidden="true" />{t('versionCheck.start')}</p>
        <h1 id="h">{t('versionCheck.running.title')}</h1>
        <p className="lede">{t('versionCheck.running.body')}</p>
        <div className="progress">
          <div className="progress-head">
            <span className="progress-count">{percent}%</span>
            {left !== undefined && <span className="progress-time">{left > 90 ? t('firing.eta.minutesLeft', { min: Math.round(left / 60) }) : t('firing.eta.underMinuteLeft')}</span>}
          </div>
          <div className="meter" role="progressbar" aria-label={t('versionCheck.running.title')} aria-valuemin={0} aria-valuemax={100} aria-valuenow={percent} aria-valuetext={`${stage}, ${percent}%`}><i style={{ width: `${Math.max(2, percent)}%` }} /></div>
          <p role="status">{stage}</p>
        </div>
        <Foot back={null}><button type="button" className="btn ghost" onClick={stop}>{t('inPlace.stop')}</button></Foot>
      </section>
    ) };
  }
  const ended = (e: unknown) => {
    const why = explain(e, 2, 'none'), unpicked = nothingPicked(e);
    // only the connect step starts the Loader of a panel that waits in its boot ROM
    const connect = e instanceof LoaderStopped && e.why === 'warm' && <button type="button" className="btn ghost" onClick={() => { session.retryConnection(); }}>{t('common.tryAgain')}</button>;
    return <Note tone="info" role="alert" title={unpicked ? undefined : tx(why.title)} action={connect || undefined}>{unpicked ? t('ask.notPicked') : tx(why.fix ?? why.body)}</Note>;
  };
  if (state?.at === 'done' && subject) {
    const { facts, save, again } = state;
    const first = facts.backup && save !== 'saved';
    const keep = () => {
      if (!facts.backup) return;
      // only of this check: a newer one has a page of its own
      const now = (next: typeof save) => { setState((s) => (s?.at === 'done' && s.facts === facts ? { ...s, save: next } : s)); };
      now('busy');
      wizard.saveChecked(facts.backup).then(() => { now('saved'); }, () => { now('failed'); });
    };
    const step = (n: number, body: ReactNode) => <li><span className={x.stepNum} aria-hidden="true">{n}</span><div className={x.checkStep}>{body}</div></li>;
    return { screen: (
      <section className="card" aria-labelledby="h">
        <p className={x.eyebrow}><i className={x.dot} aria-hidden="true" />{t('versionCheck.start')}</p>
        <h1 id="h">{t('versionCheck.done.title')}</h1>
        <div className={x.plainSafeNote}><Note tone="ok" role="status">{t('explain.said.layout')}</Note></div>
        {facts.changed && <Note tone="info">{t('versionCheck.changed')}</Note>}
        <ol className={x.stepList}>
          {facts.backup && step(1, <>
            <p>{rich(t('versionCheck.save'))}</p>
            <button type="button" className={first ? 'btn ember' : 'btn ghost'} disabled={save === 'busy'} aria-busy={save === 'busy' || undefined} onClick={keep}>{save === 'saved' ? t('versionCheck.save.again') : t('versionCheck.save.button')}</button>
            {save === 'failed' && <p className="status err" role="alert">{t('backup.failed')}</p>}
          </>)}
          {step(facts.backup ? 2 : 1, <>
            <p>{rich(t('versionCheck.send'))} {t('versionCheck.number')}</p>
            <ReportTrigger className={first ? 'btn ghost' : 'btn ember'} subject={subject}>{t('versionCheck.see')}</ReportTrigger>
          </>)}
        </ol>
        {picking || (again && ended(again.why))}
        <Foot back={null}><button type="button" className="link" disabled={busy} onClick={start}>{t('versionCheck.again')}</button></Foot>
      </section>
    ) };
  }
  if (busy || state?.at !== 'stopped') return { start, busy, stopped: picking };
  return { start, stopped: ended(state.why) };
}
