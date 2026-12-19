import * as Radio from '@radix-ui/react-radio-group';
import { DEFAULT_DASHBOARD, validHaUrl, type DashboardEngine } from '@glassworks/setup-channel';
import { useState } from 'react';
import { Foot } from '../components/Nav';
import { useText } from '../i18n/I18n';
import { useSetupT } from '../i18n/setup';
import type { StepProps } from './steps';
import s from './Dashboard.module.css';

function Check() {
  return <span className={s.check} aria-hidden="true"><Radio.Indicator>
    <svg width="14" height="14" viewBox="0 0 16 16" fill="none"><path d="M3 8l3 3 7-7" stroke="currentColor" strokeLinecap="round" strokeLinejoin="round" strokeWidth="2.1"/></svg>
  </Radio.Indicator></span>;
}

function Bento() {
  return (
    <svg className={s.art} viewBox="0 0 228 108" aria-hidden="true">
      <g fill="currentColor">
        <rect x="7" y="7" width="78" height="94" rx="6"/>
        <rect x="90" y="7" width="64" height="44" rx="6"/>
        <rect x="159" y="7" width="62" height="44" rx="6"/>
        <rect x="90" y="56" width="131" height="45" rx="6"/>
      </g>
      <g fill="none" strokeWidth="5" strokeLinecap="round">
        <path stroke="var(--faint)" d="M33 20h26M33 89h26M29 72a25 25 0 1 1 34 0M113 23h28m-28 12h17m52-12h26m-26 12h17"/>
        <path stroke="var(--sky)" d="M29 72a25 25 0 0 1 34-37"/>
        <path stroke="var(--green)" d="M103 89v-6m8 6v-9m8 9V75m8 14V69m8 20V73m8 16v-9m8 9v-6m8 6V78m8 11V74m8 15V67m8 22V72m8 17V77m8 12v-8m8 8v-5"/>
      </g>
      <circle cx="46" cy="54" r="6" fill="var(--sky)"/>
      <circle cx="102" cy="23" r="4" fill="var(--amber)"/>
      <circle cx="171" cy="23" r="4" fill="var(--violet)"/>
    </svg>
  );
}

export function Dashboard({ busy, steps, setup, initial, current }: StepProps<'ha'> & { initial: DashboardEngine; current: string }) {
  const t = useSetupT();
  const tx = useText();
  const { ha } = setup;
  const [engine, setEngine] = useState(initial);
  const [chosen, setChosen] = useState<string>();
  const names = ha.dashboards?.length ? ha.dashboards : [current];
  const picked = chosen && names.includes(chosen) ? chosen : names.includes(current) ? current : names[0]!;
  const disabled = setup.busy || busy;
  const url = ha.url || ha.discovered;
  const host = url && validHaUrl(url) ? new URL(url).hostname : undefined;
  const result = (name: string) => {
    if (engine === 'browser') return { label: t('ha.frontend'), detail: t('ha.browser.detail') };
    const count = ha.compatibility?.[name];
    if (count === 0) return { label: t('ha.native'), detail: t('ha.native.detail'), color: 'var(--green)' };
    if (count === -1) return { label: t('ha.frontend'), detail: t('ha.frontend.detail') };
    if (typeof count === 'number' && count > 0) return { label: t('ha.mixed', { count }), detail: t('ha.mixed.detail', { count }), color: 'var(--violet)' };
    return { label: t('ha.unchecked'), detail: name === DEFAULT_DASHBOARD ? t('ha.default.detail') : t('ha.unchecked.detail') };
  };

  return (
    <section className={`card ${s.picker}`} aria-labelledby="h">
      <div className={s.signed}><i/>{host ? t('ha.signedIn.host', { host }) : t('ha.signedIn.title')}</div>
      <h2 id="h">{t('ha.choose')}</h2>
      <Radio.Root aria-label={t('ha.engine')} value={engine} disabled={disabled}
        onValueChange={(value) => setEngine(value === 'vitro' ? 'vitro' : 'browser')} className={s.engines}>
        <Radio.Item value="browser">
          <svg width="32" height="32" viewBox="0 0 32 32" fill="none" stroke="currentColor" strokeWidth="1.6" aria-hidden="true">
            <rect x="3" y="5" width="26" height="22" rx="5"/><path d="M3 12h26M8 8.6h1m2 0h1m2 0h1"/>
          </svg>
          <span>{t('ha.browser')}<small>{t('ha.browser.hint')}</small></span><Check/>
        </Radio.Item>
        <Radio.Item value="vitro">
          <svg width="40" height="40" viewBox="0 0 40 40" aria-hidden="true">
            <defs><linearGradient id="vitro" x2="1" y2="1"><stop stopColor="var(--sky)"/><stop offset="1" stopColor="var(--violet)"/></linearGradient></defs>
            <path d="M2 17v5q0 1 2 2l14 8q2 1 4 0l14-8q2-1 2-2v-5" fill="var(--violet)" opacity=".65"/>
            <path d="M4 16l14-8q2-1 4 0l14 8q4 2 0 4l-14 8q-2 1-4 0L4 20q-4-2 0-4" fill="url(#vitro)"/>
            <path d="M7 18l13-7 5 3-13 7zm8 4 5-3 5 3-5 3zm8-4 5-3 5 3-5 3z" fill="white" opacity=".4"/>
          </svg>
          <span>{t('ha.vitro')} <em>{t('ha.beta')}</em><small>{t('ha.vitro.hint')}</small></span><Check/>
        </Radio.Item>
      </Radio.Root>
      <div className={s.label}>{t('ha.startup')}<span>{t('ha.count', { count: names.length })}</span></div>
      <Radio.Root className={s.dashboards} value={picked} onValueChange={setChosen} aria-label={t('ha.dashboard')} disabled={disabled}>
        {names.map((name) => {
          const { label, color } = result(name);
          return (
            <Radio.Item key={name} value={name}>
              <Bento/>
              <span className={s.caption}>{name}<small>{engine === 'vitro' && <i style={{ background: color }}/>}{label}</small></span>
              <Check/>
            </Radio.Item>
          );
        })}
      </Radio.Root>
      <div className={s.detail} role="status">
        <svg width="18" height="18" viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true">
          <circle cx="10" cy="10" r="8"/><path d="M10 9v5m0-9v2"/>
        </svg>
        <span>{result(picked).detail}</span>
      </div>
      {setup.error && <p className="status err" role="alert">{tx(setup.error)}</p>}
      <Foot busy={disabled}>
        <span/>
        <button type="button" className="btn ember" disabled={disabled}
          onClick={() => void steps.click('save-ha', () => steps.saveHa(ha.url ?? '', picked, engine))}>
          {setup.busy ? t('panes.saving') : t('common.continue')}
        </button>
      </Foot>
    </section>
  );
}
