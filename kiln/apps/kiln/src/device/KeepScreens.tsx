'use client';
// Keeping the device's Home Assistant device over a reflash (issue 580, design approved in PR 590): the step
// before the flash that reads Home Assistant's ESPHome key from the running app over adb, the way on
// when Kiln can't reach it, and what Done says. Same design as the rest of Kiln (docs/design/kiln).
// The key never reaches these screens: ImageState holds its 4-hex fingerprint at most.
import { Foot } from '../components/Nav';
import type { DeviceFrame } from '@glassworks/kiln-core';
import { cap, useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';
import type { ImageSession, ImageState, KeyStep } from './imageSession';
import { lines } from './rich';
import { connectAndPick, picking, thenConnectAndPick } from './say';
import '../components/SilentUpdates.css';

type P = { d?: DeviceFrame; f: ImageSession; s: ImageState };

/** The key went into this tab and still has to go back (Kiln warns before the tab closes). */
export const keyHeld = (k?: KeyStep) => k?.state === 'held' || k?.state === 'handed' || k?.state === 'refused';

/** What Home Assistant asks after a reflash that couldn't keep its key: one confirmation, the same device. */
export function HaAsksOnce({ d }: { d: DeviceFrame }) {
  const t = useKilnT();
  return (
    <div className="how">
      <b>{t('keep.haAsks.title')}</b>
      <span className="small">
        {rich(t, 'keep.haAsks.body', { attention: <b>{t('keep.haAsks.attention')}</b>, reconfigure: <b>{t('keep.haAsks.reconfigure')}</b>, submit: <b>{t('keep.haAsks.submit')}</b> }, { the: d.the })}
      </span>
    </div>
  );
}

function Fingerprint({ fingerprint }: { fingerprint: string }) {
  const t = useKilnT();
  return (
    <div className="well">
      <div className="grow">
        <span className="small">{t('keep.key')}</span>
        <span>{rich(t, 'keep.fingerprint', { fingerprint: <code>{fingerprint}</code> })}</span>
      </div>
    </div>
  );
}

function Connect({ f, s, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const READ_ROWS = [t('keep.read.answers'), t('keep.read.key'), t('keep.read.restart', { the: d.the })];
  const steps = lines(d.words['keep.steps']);
  const at = s.key?.state === 'reading' ? s.key.at : undefined;
  const reading = at !== undefined && !s.connecting;
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('keep.title', { the: d.the })}</h2>
      <p className="lede">{t('keep.lede', { the: d.the })}</p>
      {reading ? (
        <ol className="join" aria-live="polite">
          {READ_ROWS.map((r, i) => <li key={r} className={i < at! ? 'done' : i === at ? 'cur' : ''}>{r}</li>)}
        </ol>
      ) : steps.length === 1 ? (
        <p className="small">{steps[0]}</p>
      ) : (
        <ol className="join">
          {steps.map((x) => <li key={x}>{x}</li>)}
        </ol>
      )}
      {!reading && <p className="small">{tx(thenConnectAndPick(d))}</p>}
      {s.connecting && <p className="status work" role="status">{tx(picking(d))}</p>}
      {s.connectError && <p className="status err" role="alert">{tx(s.connectError)}</p>}
      <Foot busy={reading || s.connecting}>
        <button type="button" className="link foot-alt" onClick={() => { f.skipKeep(); }}>{t('keep.firstTime')}</button>
        <button type="button" className="btn ember" disabled={reading || s.connecting} onClick={() => void f.readKey()}>{reading ? t('keep.reading') : t('common.connect')}</button>
      </Foot>
    </section>
  );
}

/**
 * The key is read (or there was none, or an old app can't give it), and Kiln restarted the device into fastboot: one
 * more pick in the browser's list.
 */
function Restarted({ f, s, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const k = s.key as Extract<KeyStep, { state: 'held' } | { state: 'none' } | { state: 'unreachable' }>;
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{cap(t('keep.restarting', { the: d.the }))}</h2>
      <p className="lede">
        {tx(connectAndPick(d))}
        {k.state === 'none' ? ` ${t('keep.notAdded')}` : k.state === 'unreachable' ? ` ${t('keep.asksOnce')}` : ''}
      </p>
      {k.state === 'held' && <Fingerprint fingerprint={k.fingerprint} />}
      {k.state === 'held' && <p className="small">{t('keep.keepTab')}</p>}
      {s.connecting && <p className="status work" role="status">{tx(picking(d))}</p>}
      {s.connectError && <p className="status err" role="alert">{tx(s.connectError)}</p>}
      <Foot busy={s.connecting}>
        <button type="button" className="link foot-alt" onClick={() => { f.skipKeep(); }}>{t('keep.stillGlassworks')}</button>
        <button type="button" className="btn ember" disabled={s.connecting} onClick={() => void f.connectFastboot()}>{t('common.connect')}</button>
      </Foot>
    </section>
  );
}

/** Kiln can't read the key: the reflash still works, and Home Assistant asks once. */
function Unreachable({ f, s, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const k = s.key as Extract<KeyStep, { state: 'unreachable' }>;
  const old = k.why === 'old-app';
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{old ? t('keep.old.title') : t('keep.unreachable.title', { short: d.short })}</h2>
      <p className="lede">{t('keep.unreachable.lede')}</p>
      <p className="small">{old ? t('keep.old.body', { app: k.app ?? '' }) : t('keep.unreachable.body')}</p>
      <HaAsksOnce d={d} />
      {s.connectError && <p className="status err" role="alert">{tx(s.connectError)}</p>}
      <Foot busy={s.connecting}>
        {old
          ? <button type="button" className="btn ghost" onClick={() => f.skipKeep()}>{t('keep.manual')}</button>
          : <button type="button" className="btn ghost" onClick={() => f.toKeep()}>{t('common.tryAgain')}</button>}
        <button type="button" className="btn ember" disabled={s.connecting} onClick={() => (old ? void f.restartOld() : f.skipKeep())}>{old ? t('keep.restartFastboot') : t('keep.continueInstall')}</button>
      </Foot>
    </section>
  );
}

export function ImageKeep(p: P) {
  const k = p.s.key;
  if (k?.state === 'held' || k?.state === 'none' || (k?.state === 'unreachable' && k.restarted)) return <Restarted {...p} />;
  if (k?.state === 'unreachable') return <Unreachable {...p} />;
  return <Connect {...p} />;
}

/** Done: whether Home Assistant kept the device, in the Silent updates block's look. Nothing on a first install. */
export function KeyOutcome({ k, d }: { k?: KeyStep; d: DeviceFrame }) {
  const t = useKilnT();
  if (!k || k.state === 'reading' || k.state === 'held') return null;
  const [word, tone, line] =
    k.state === 'handed' ? [t('keep.outcome.same'), 'y', t('keep.outcome.same.body')]
    : k.state === 'none' ? [t('keep.outcome.notAdded'), 'n', t('keep.outcome.notAdded.body')]
    : [t('keep.outcome.confirm'), 'w', k.state === 'refused' ? t('keep.outcome.refused') : t('keep.outcome.unread')];
  return (
    <>
      <div className="su" role="group" aria-label="Home Assistant">
        <div className="spread"><span>Home Assistant</span><i className={tone}>{word}</i></div>
        <span className="small">{line}</span>
      </div>
      {tone === 'w' && <HaAsksOnce d={d} />}
    </>
  );
}
