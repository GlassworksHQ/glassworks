'use client';
// Done after an install, on every frame: a short list of what is left (a backup that is only in this browser, then Home
// Assistant), with the rest ticked. A backup keeps its place once it is downloaded. Details show only where something needs a decision.
import Link from 'next/link';
import { useState, type ReactNode } from 'react';
import { BuiltOn, stepCredits } from '../components/Credit';
import { CheckGlyph, Note } from '../components/Kit';
import { Foot } from '../components/Nav';
import { StarOnGitHub } from '../components/StarOnGitHub';
import { opened } from '../device/say';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { upperFirst } from '../i18n/made';
import { rich } from '../i18n/rich';
import type { StandardFrame } from '../standard/frame';
import type { StandardSession } from '../standard/session';
import { shownUpdates, stillLeft, type DoneState, type WizardState } from './state';
import x from './screens.module.css';
import y from './Installed.module.css';

type T = ReturnType<typeof useKilnT>;

/** The page's heading. */
export function installedTitle(t: T, s: Pick<WizardState, 'done' | 'downloaded'>): string {
  const n = stillLeft(s).length;
  return n === 0 ? t('done.title') : n === 1 ? t('done.left.one') : t('done.left.two');
}

/** What the live region says of it: the heading, and that Home Assistant has the device, which can come while the page is open. */
export function installedSays(t: T, s: Pick<WizardState, 'done' | 'downloaded'>): string {
  const ha = s.done?.ha;
  return ha?.added && !ha.left ? `${installedTitle(t, s)}. ${t('done.ha.added')}` : installedTitle(t, s);
}

type Mark = { n?: number } | 'ok' | 'look' | 'open' | 'busy' | 'plain';

function MarkOf({ mark }: { mark: Mark }) {
  if (typeof mark === 'object') return <span className={y.mark} aria-hidden="true">{mark.n}</span>;
  if (mark === 'ok') return <span className={`${y.mark} ${y.ok}`} aria-hidden="true"><CheckGlyph size={12} /></span>;
  if (mark === 'look') return <span className={`${y.mark} ${y.look}`} aria-hidden="true">!</span>;
  const dot = mark === 'open' ? x.dotWarn : mark === 'busy' ? `${x.dotWarn} ${x.dotPulse}` : y.plain;
  return <span className={`${y.mark} ${y.bare}`} aria-hidden="true"><i className={`${x.dot} ${dot}`} /></span>;
}

/** Something to do, or done: its name, what it is about, and its button. */
function Task({ id, mark, title, act, children }: { id: string; mark: Mark; title: string; act?: ReactNode; children?: ReactNode }) {
  return (
    <li className={y.item} aria-labelledby={id}>
      <MarkOf mark={mark} />
      <div className={y.what}><b id={id}>{title}</b>{children}</div>
      {act && <div className={y.act}>{act}</div>}
    </li>
  );
}

/** One line: its name, its answer beside it, and what to do about it below, only where something is. */
function Line({ id, mark, title, value, live, children }: { id: string; mark: Mark; title: string; value?: string; live?: boolean; children?: ReactNode }) {
  return (
    <li className={`${y.item} ${y.line}`} aria-labelledby={id}>
      <MarkOf mark={mark} />
      <span id={id} className={y.name}>{title}</span>
      {value && <span className={y.value} role={live ? 'status' : undefined}>{value}</span>}
      {children && <div className={y.more}>{children}</div>}
    </li>
  );
}

function Backup({ backup, saved, mark, session, proveOriginal, the }: { backup: NonNullable<DoneState['backup']>; saved: boolean; mark: Mark; session: StandardSession; proveOriginal: boolean; the: string }) {
  const t = useKilnT();
  const tx = useText();
  const [preparing, setPreparing] = useState(false);
  const [failed, setFailed] = useState(false);
  const save = async () => {
    // nothing to download, but what comes after it can be seen
    if (session.simulated) { session.store.dispatch({ type: 'downloaded', id: backup.name.replace(/\.zip$/, '') }); return; }
    setFailed(false);
    setPreparing(true);
    try { await session.downloadBackup(); } catch { setFailed(true); } finally { setPreparing(false); }
  };
  return (
    <Task id="backup-h" mark={mark} title={saved ? t('done.saved') : t('done.save')}
      act={<button type="button" className={saved ? 'btn ghost' : 'btn ember'} disabled={preparing} onClick={() => { void save(); }}>
        {preparing ? t('backup.preparing') : saved ? t('done.saved.again') : t('done.backup.download')}
      </button>}>
      <span>
        {backup.modified ? `${upperFirst(t('done.save.modified', { the }))} ` : saved ? '' : `${proveOriginal ? t('done.save.body') : t('done.save.neutral')} `}
        {saved ? t('done.saved.body') : t('done.save.only')}
      </span>
      {saved && session.simulated && <span role="status">{t('backup.demo')}</span>}
      {failed && <span role="alert" className={y.err}>{t('backup.failed')}</span>}
      {backup.error && <span role="alert" className={y.err}>{tx(backup.error)}</span>}
    </Task>
  );
}

function FastStart({ start, app, busy, again }: { start: NonNullable<DoneState['fastStart']>; app: string; busy: boolean; again: () => void }) {
  const t = useKilnT();
  const { state } = start;
  const line = (mark: Mark, value: string, more?: ReactNode) => <Line id="fast-h" mark={mark} title={t('done.fast.title')} value={value} live>{more}</Line>;
  if (state === 'checking') return line('busy', t('done.fast.checking'), <span>{t('done.fast.checking.body')}</span>);
  if (state === 'yes') return line('ok', t('done.fast.yes'));
  if (state === 'unknown') return line('plain', t('done.fast.unknown'));
  return line('look', t('done.fast.no'), <>
    <span>{t('done.fast.no.body', { app })} {start.again ? t('done.fast.no.again') : start.why === 'memory' ? t('done.fast.no.memory') : t('done.fast.no.try')}</span>
    {!start.again && <button type="button" className="btn ghost" disabled={busy} onClick={again}>{t('done.fast.try')}</button>}
  </>);
}

/** What makes Glassworks the home screen after all: `connect` runs the app's install again, `fastboot` the one that replaces the system. */
export interface HomeActions { connect: () => void; fastboot?: () => void }

/** `children`: what the frame's own install has to say on its last page. */
export function Installed({ s, session, frame, children, home, proveOriginal = true }: { s: WizardState; session: StandardSession; frame: StandardFrame; children?: ReactNode; home?: HomeActions; proveOriginal?: boolean }) {
  const t = useKilnT();
  const tx = useText();
  const d = s.done;
  if (!d) return null;
  const { the, app, name } = frame;
  const { ha } = d;
  const left = stillLeft(s);
  /** Numbered while there is an order to follow; the only one left has a dot. */
  const markOf = (what: 'home' | 'backup' | 'ha'): Mark => (!left.includes(what) ? 'ok' : left.length === 1 ? 'open' : { n: left.indexOf(what) + 1 });
  const updates = shownUpdates(d, frame.silent);
  const automatic = updates?.tone === 'y';
  const path = t('done.ha.path');
  const addThis = <b>{t('done.ha.addThis')}</b>;
  return (
    <section className="card" aria-labelledby="h">
      <p className={x.eyebrow}><i className={x.dot} aria-hidden="true" />{t('done.installed', { app })}</p>
      <h1 id="h">{installedTitle(t, s)}</h1>
      <ul className={y.list}>
        {d.homeLeft && (
          <Task id="home-h" mark={markOf('home')} title={t('done.home.title')}
            act={d.homeLeft.held === undefined
              ? home && <button type="button" className="btn ember" onClick={home.connect}>{t('done.home.connect')}</button>
              : home?.fastboot && <button type="button" className="btn ember" onClick={home.fastboot}>{t('done.home.fastboot')}</button>}>
            <span>{d.homeLeft.held === undefined
              ? t('done.home.opened', { the, opened: tx(opened(d.homeLeft.opened)) })
              : t('done.home.held', { app: d.homeLeft.held })}</span>
          </Task>
        )}
        {d.backup && <Backup backup={d.backup} saved={!left.includes('backup')} mark={markOf('backup')} session={session} proveOriginal={proveOriginal} the={the} />}
        {ha?.left === 'add' && (
          <Task id="ha-h" mark={markOf('ha')} title={t('done.ha.add', { the })}
            act={ha.url && <a className={left.length === 1 ? 'btn ember' : 'btn ghost'} href={ha.url} target="_blank" rel="noopener">{t('done.manage.open')}</a>}>
            <span>{rich(t, 'done.ha.add.body', { add: <b>{t('done.ha.add.button')}</b>, reconfigure: <b>{t('keep.haAsks.reconfigure')}</b> }, { name, path })}</span>
          </Task>
        )}
        {(ha?.left === 'sign-in' || ha?.left === 'wifi') && (
          <Task id="ha-h" mark={markOf('ha')} title={t('done.ha.finish', { the })}>
            <span>{ha.left === 'wifi' ? rich(t, 'done.ha.wifi.body', { addThis }) : rich(t, 'done.ha.signIn.body', { addThis })}</span>
          </Task>
        )}
        {ha?.added && !ha.left && <Line id="ha-h" mark="ok" title={t('done.ha.added')} />}
        {updates && (
          <Line id="updates-h" mark={automatic ? 'ok' : d.updatesState === 'unknown' ? 'plain' : 'look'} title={t('done.updates')} value={automatic ? t('done.updates.on') : tx(updates.word)}>
            {!automatic && <span>{tx(updates.line)}</span>}
          </Line>
        )}
        {d.fastStart && <FastStart start={d.fastStart} app={app} busy={!!s.busy} again={() => { void session.tryFastStart(); }} />}
      </ul>
      {d.keptNewer && (
        <Note tone="info" title={t('done.keptNewer.title', { app, version: d.keptNewer })}>{t('done.keptNewer.body')}</Note>
      )}
      {!!d.otherLaunchers?.length && (
        <Note tone="turn" title={t('done.launchers.title', { app })}>
          {rich(t, 'done.launchers.body', { apps: <code>{d.otherLaunchers.join(', ')}</code> })}
        </Note>
      )}
      {!ha?.left && !ha?.added && <p className="small">{t('done.ha.maybe', { path })}</p>}
      {ha?.added && !ha.left && !ha.signedIn && <p className="small">{t('done.ha.asks', { the })}</p>}
      {d.managePage && <p className="small">{rich(t, 'done.settings', { page: <a className="link" href={d.managePage} target="_blank" rel="noopener">{t('done.settings.page')}</a> })}</p>}
      {children}
      <Foot back={null}>
        <Link className="btn ghost" href="/">{t('done.backToKiln')}</Link>
        {session.canUndo && <button type="button" className="btn ghost" onClick={() => { void session.undo(); }}>{t('done.undo')}</button>}
      </Foot>
      <div className={y.credits}><BuiltOn credits={stepCredits(frame.id, frame.credits)} /><StarOnGitHub /></div>
    </section>
  );
}
