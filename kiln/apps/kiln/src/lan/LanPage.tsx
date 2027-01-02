// The panel's own setup page (#34): Kiln's Uplight frame (steps along the top, words on the left, the panel in the
// light on the right, one column on a phone), with pairing first and Kiln's setup steps (src/setup/steps.tsx) after it.
// It belongs to the panel, not to Kiln: the Glassworks mark and stack here, the panel's colours in lan/lan.css.
import { useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react';
import { useText } from '../i18n/I18n';
import { rich } from '../i18n/rich';
import { useSetupT } from '../i18n/setup';
import { HomeAssistant, Panes, Radio, RadioNext, Wifi } from '../setup/steps';
import { FULL_RAIL, stepOf, type LanSession, type LanView } from './lanSession';
import { GlassworksMark } from '../components/Mark';
import { NavContext } from '../components/Nav';
import { LocalReport } from './LocalReport';
import { PanelPicture, type Looks, type PlateLook } from './PanelStack';
import { StarOnGitHub } from '../components/StarOnGitHub';

/** Every step's foot in the Uplight order: the one main button first. */
const NAV = { uplight: true };

/**
 * The stack as the panel's setup screen draws it: the plates set one per step, none on the first and all
 * three on the last; done lights the top plate.
 */
function stackLooks(v: LanView, at: number, steps: number): Looks {
  if (v.at === 'done' && !v.signIn) return ['lit', 'outline', 'outline'];
  const set = Math.floor((3 * at) / (steps - 1));
  return [0, 1, 2].map((i): PlateLook => (2 - i < set ? 'outline' : 'ghost')) as [PlateLook, PlateLook, PlateLook];
}

function Pair({ lan, v, busy }: { lan: LanSession; v: Extract<LanView, { at: 'pair' }>; busy: boolean }) {
  const t = useSetupT();
  const tx = useText();
  const [code, setCode] = useState('');
  if (!v.open) {
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{t('lan.pair.off.title')}</h1>
        <p className="lede">{rich(t, 'lan.pair.off.body', { allow: <b>{t('lan.pair.off.allow')}</b> })}</p>
        {v.error && <p className="small">{tx(v.error)}</p>}
        <div className="foot"><button type="button" className="btn ember" disabled={busy} onClick={() => void lan.click('check', () => lan.start())}>{t('lan.pair.off.check')}</button></div>
      </section>
    );
  }
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('lan.pair.title')}</h1>
      <p className="lede">{v.note ? tx(v.note) : v.shown ? t('lan.pair.body') : t('lan.pair.before')}</p>
      {v.shown && (
        <label className="field"><span>{t('lan.pair.code')}</span>
          <input className="input digits" value={code} onChange={(e) => { setCode(e.target.value); }} inputMode="numeric" autoComplete="one-time-code" maxLength={7} autoFocus
            onKeyDown={(e) => { if (e.key === 'Enter') void lan.click('pair', () => lan.enterCode(code)); }} />
        </label>
      )}
      {v.error && <p className="status err" role="alert">{tx(v.error)}</p>}
      <div className="foot">
        {v.shown
          ? <button type="button" className="btn ember" disabled={busy || code.replace(/\D/g, '').length !== 6} onClick={() => void lan.click('pair', () => lan.enterCode(code))}>{t('lan.pair.pair')}</button>
          : <button type="button" className="btn ember" disabled={busy} onClick={() => void lan.click('code', () => lan.showCode())}>{t('lan.pair.showCode')}</button>}
        {v.shown && <button type="button" className="link" disabled={busy} onClick={() => void lan.click('code', () => lan.showCode())}>{t('lan.pair.newCode')}</button>}
      </div>
    </section>
  );
}

function Screen({ lan, v, busy }: { lan: LanSession; v: LanView; busy: boolean }) {
  const t = useSetupT();
  const tx = useText();
  switch (v.at) {
    case 'connecting':
      return <section className="card" aria-labelledby="h"><h1 id="h">{t('lan.connecting')}</h1><div className="bar wait"><i /></div></section>;
    case 'pair': return <Pair lan={lan} v={v} busy={busy} />;
    case 'lost':
      return (
        <section className="card" aria-labelledby="h">
          <h1 id="h">{v.again === 'done' ? t('lan.lost.almostDone') : t('lan.lost.title')}</h1>
          <p className="status err" role="alert">{tx(v.error)}</p>
          <div className="foot"><button type="button" className="btn ember" disabled={busy} onClick={() => void lan.click('retry', () => lan.retry())}>{t('common.tryAgain')}</button></div>
        </section>
      );
    case 'done':
      if (v.signIn) {
        return (
          <section className="card" aria-labelledby="h">
            <h1 id="h">{lan.touch === false ? t('lan.done.signInPhone.title') : t('lan.done.signIn.title')}</h1>
            <p className="lede">{t('lan.done.signIn.body')}</p>
          </section>
        );
      }
      return (
        <section className="card" aria-labelledby="h">
          <h1 id="h">{t('lan.done.title')}</h1>
          <p className="lede">{t('lan.done.body')}</p>
          <StarOnGitHub />
        </section>
      );
    case 'setup': {
      const s = v.setup;
      switch (s.phase) {
        case 'wifi': return <Wifi busy={busy} steps={lan} setup={s} />;
        case 'ha': return <HomeAssistant key={`ha ${lan.fresh}`} busy={busy} steps={lan} setup={s} />;
        case 'panes': return <Panes key={`panes ${lan.fresh}`} busy={busy} steps={lan} setup={s} />;
        case 'radio': return <Radio key={`${s.radio.mode} ${lan.fresh}`} busy={busy} steps={lan} setup={s} />;
        case 'radio-next': return <RadioNext busy={busy} steps={lan} setup={s} />;
        default:
          return <section className="card" aria-labelledby="h"><h1 id="h">{t('lan.connecting')}</h1><div className="bar wait"><i /></div></section>;
      }
    }
  }
}

export function LanPage({ lan }: { lan: LanSession }) {
  const t = useSetupT();
  // index.html's title is English: the page's own language once it draws
  useEffect(() => { document.title = t('lan.page.title'); }, [t]);
  const st = useSyncExternalStore(lan.subscribe, lan.get, lan.get);
  const v = st.view;
  const step = stepOf(v, st.last);
  // On a step the rail doesn't list, the rail is out of date (the panel showed a radio step after all): list them all
  const rail = st.rail.includes(step) ? st.rail : FULL_RAIL;
  const at = rail.indexOf(step);
  const finished = v.at === 'done' && !v.signIn;
  const chip = v.at === 'done' && v.signIn ? ['work', t('lan.top.notSignedIn')] : v.at === 'done' ? ['ok', t('lan.top.setUp')] : v.at === 'setup' ? ['ok', t('lan.top.paired')]
    : v.at === 'lost' ? ['bad', t('lan.report.lost')] : v.at === 'connecting' ? ['work', t('lan.report.connecting')] : ['work', t('lan.top.notPaired')];
  const looks = stackLooks(v, at, rail.length);
  // As in Kiln (Shell.tsx): a new step under a press took the pressed button with it, so focus goes to the new heading,
  // for a screen reader and the keyboard. Not on the first load, and not away from a control that's still there.
  const main = useRef<HTMLElement>(null);
  const said = useRef<string | undefined>(undefined);
  useLayoutEffect(() => {
    const h = main.current?.querySelector<HTMLHeadingElement>('h1, h2');
    if (!h || h.textContent === said.current) return;
    const first = said.current === undefined;
    said.current = h.textContent;
    if (first || (document.activeElement && document.activeElement !== document.body)) return;
    h.tabIndex = -1;
    h.focus({ preventScroll: true });
    if (h.getBoundingClientRect().top < 0) scrollTo(0, 0);
  });
  return (
    <div className="app">
      <header className="top">
        <span className="brand"><GlassworksMark width={28} />Glassworks</span>
        <nav aria-label={t('lan.rail.label')}>
          <ol className="steps">
            {rail.map((step, i) => {
              const mark = finished || i < at ? 'done' : i > at ? 'todo' : v.at === 'lost' ? 'bad' : 'now';
              return <li key={step} className={mark} aria-current={mark === 'now' || mark === 'bad' ? 'step' : undefined}>{t(`lan.rail.${step}`)}</li>;
            })}
          </ol>
        </nav>
        <span className="narrow small">{finished ? t('lan.top.done') : t('lan.top.stepOf', { at: at + 1, count: rail.length })}</span>
        <span className={`chip ${chip[0]}`}><span className="dot" />{chip[1]}</span>
      </header>
      <div className="body">
        <main className="main" ref={main}>
          <NavContext value={NAV}><Screen lan={lan} v={v} busy={!!st.busy} /></NavContext>
          <LocalReport step={v.at === 'lost' ? t('lan.report.lost') : v.at === 'connecting' ? t('lan.report.connecting') : t(`lan.rail.${step}`)} />
        </main>
        <PanelPicture looks={looks} at={at / (rail.length - 1)} code={v.at === 'pair' && v.shown} lost={v.at === 'lost'} />
      </div>
    </div>
  );
}
