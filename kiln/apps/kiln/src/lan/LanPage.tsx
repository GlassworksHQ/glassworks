// The panel's own setup page (#34): the frame, rail and cards of Kiln's wizard, with pairing first and
// Kiln's setup steps (src/setup/steps.tsx) after it. It wears the panel's look, not Kiln's: the Glassworks
// lockup and stack here, the panel's colours in lan/lan.css.
import lockup from '@glassworks/brand/lockup-on-dark.svg?raw';
import { useEffect, useState, useSyncExternalStore } from 'react';
import { useText } from '../i18n/I18n';
import { rich } from '../i18n/rich';
import { useSetupT } from '../i18n/setup';
import { HomeAssistant, Panes, Radio, RadioNext, Wifi } from '../setup/steps';
import { FULL_RAIL, type LanSession, type LanView, type RailStep } from './lanSession';
import { LocalReport } from './LocalReport';
import { PanelStack, type PlateLook } from './PanelStack';
import { StarOnGitHub } from '../components/StarOnGitHub';

const LOCKUP = `data:image/svg+xml,${encodeURIComponent(lockup)}`;

function stepOf(v: LanView): RailStep {
  if (v.at === 'done') return 'done';
  if (v.at !== 'setup') return 'pair';
  if (v.setup.phase === 'wifi') return 'wifi';
  if (v.setup.phase === 'panes') return 'panes';
  return v.setup.phase === 'radio' || v.setup.phase === 'radio-next' ? 'radio' : 'ha';
}

/**
 * The stack as the panel's setup screen draws it: the plates set one per step, none on the first and all
 * three on the last; done lights the top plate. A lost panel shows the next plate in rose.
 */
function stackLooks(v: LanView, at: number, steps: number): [PlateLook, PlateLook, PlateLook] {
  if (v.at === 'done') return ['lit', 'outline', 'outline'];
  const set = Math.floor((3 * at) / (steps - 1));
  const looks = [0, 1, 2].map((i): PlateLook => (2 - i < set ? 'outline' : 'ghost')) as [PlateLook, PlateLook, PlateLook];
  if (v.at === 'lost') looks[Math.max(0, 2 - set)] = 'bad';
  return looks;
}

function Pair({ lan, v, busy }: { lan: LanSession; v: Extract<LanView, { at: 'pair' }>; busy: boolean }) {
  const t = useSetupT();
  const tx = useText();
  const [code, setCode] = useState('');
  if (!v.open) {
    return (
      <section className="card" aria-labelledby="h">
        <h2 id="h">{t('lan.pair.off.title')}</h2>
        <p className="lede">{rich(t, 'lan.pair.off.body', { allow: <b>{t('lan.pair.off.allow')}</b> })}</p>
        {v.error && <p className="small">{tx(v.error)}</p>}
        <div className="foot"><span /><button type="button" className="btn ember" disabled={busy} onClick={() => void lan.click('check', () => lan.start())}>{t('lan.pair.off.check')}</button></div>
      </section>
    );
  }
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('lan.pair.title')}</h2>
      <p className="lede">{v.note ? tx(v.note) : t('lan.pair.body')}</p>
      {v.shown && (
        <label className="field"><span>{t('lan.pair.code')}</span>
          <input className="input" value={code} onChange={(e) => setCode(e.target.value)} inputMode="numeric" autoComplete="one-time-code" maxLength={7} autoFocus
            onKeyDown={(e) => { if (e.key === 'Enter') void lan.click('pair', () => lan.enterCode(code)); }} />
        </label>
      )}
      {v.error && <p className="status err" role="alert">{tx(v.error)}</p>}
      <div className="foot">
        {v.shown ? <button type="button" className="link" disabled={busy} onClick={() => void lan.click('code', () => lan.showCode())}>{t('lan.pair.newCode')}</button> : <span />}
        {v.shown
          ? <button type="button" className="btn ember" disabled={busy || code.replace(/\D/g, '').length !== 6} onClick={() => void lan.click('pair', () => lan.enterCode(code))}>{t('lan.pair.pair')}</button>
          : <button type="button" className="btn ember" disabled={busy} onClick={() => void lan.click('code', () => lan.showCode())}>{t('lan.pair.showCode')}</button>}
      </div>
    </section>
  );
}

function Screen({ lan, v, busy }: { lan: LanSession; v: LanView; busy: boolean }) {
  const t = useSetupT();
  const tx = useText();
  switch (v.at) {
    case 'connecting':
      return <section className="card" aria-labelledby="h"><h2 id="h">{t('lan.connecting')}</h2><div className="bar wait"><i /></div></section>;
    case 'pair': return <Pair lan={lan} v={v} busy={busy} />;
    case 'lost':
      return (
        <section className="card err" aria-labelledby="h">
          <h2 id="h">{v.again === 'done' ? t('lan.lost.almostDone') : t('lan.lost.title')}</h2>
          <p className="lede">{tx(v.error)}</p>
          <div className="foot"><span /><button type="button" className="btn ember" disabled={busy} onClick={() => void lan.click('retry', () => lan.retry())}>{t('common.tryAgain')}</button></div>
        </section>
      );
    case 'done':
      return (
        <section className="card" aria-labelledby="h">
          <h2 id="h">{t('lan.done.title')}</h2>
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
          return <section className="card" aria-labelledby="h"><h2 id="h">{t('lan.connecting')}</h2><div className="bar wait"><i /></div></section>;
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
  const step = stepOf(v);
  // On a step the rail doesn't list, the rail is out of date (the panel showed a radio step after all): list them all
  const rail = st.rail.includes(step) ? st.rail : FULL_RAIL;
  const at = rail.indexOf(step);
  const paired = v.at === 'setup' || v.at === 'done';
  const looks = stackLooks(v, at, rail.length);
  return (
    <div className="app">
      <header className="top">
        <span className="brand"><img className="lockup" src={LOCKUP} alt="Glassworks" /></span>
        <span className="narrow small">{v.at === 'done' ? t('lan.top.done') : t('lan.top.stepOf', { at: at + 1, count: rail.length })}</span>
        <span className={`chip ${paired ? 'ok' : 'work'}`}><span className="dot" />{v.at === 'done' ? t('lan.top.setUp') : paired ? t('lan.top.paired') : t('lan.top.notPaired')}</span>
      </header>
      <div className="body">
        <nav className="rail" aria-label={t('lan.rail.label')}>
          <ol className="steps">
            {rail.map((step, i) => {
              const mark = v.at === 'done' || i < at ? 'done' : i > at ? 'todo' : v.at === 'lost' ? 'bad' : 'now';
              return <li key={step} className={mark} aria-current={mark === 'now' ? 'step' : undefined}><span className="mk" /><span>{t(`lan.rail.${step}`)}</span></li>;
            })}
          </ol>
          <div className="rail-stack"><PanelStack looks={looks} width={120} /></div>
        </nav>
        <div className="phone-stack narrow"><PanelStack looks={looks} width={88} /></div>
        <main className="main">
          <Screen lan={lan} v={v} busy={!!st.busy} />
          <LocalReport step={v.at === 'lost' ? t('lan.report.lost') : v.at === 'connecting' ? t('lan.report.connecting') : t(`lan.rail.${step}`)} />
        </main>
      </div>
    </div>
  );
}
