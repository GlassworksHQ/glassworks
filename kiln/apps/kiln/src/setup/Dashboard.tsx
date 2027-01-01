import * as Radio from '@radix-ui/react-radio-group';
import { DEFAULT_DASHBOARD, validHaUrl, type DashboardEngine } from '@glassworks/setup-channel';
import { useEffect, useId, useRef, useState } from 'react';
import { DashboardSketch } from './DashboardSketch';
import { readPreviews, WINDOW_SIZE } from './outline';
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
  const id = useId();
  const sheet = `${id}-sheet`;
  const box = `${id}-box`;
  const shade = `${id}-shade`;
  return (
    <svg className={s.art} viewBox="0 0 228 90" preserveAspectRatio="xMidYMax slice" aria-hidden="true">
      <defs>
        <linearGradient id={sheet} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stopColor="currentColor" stopOpacity=".11"/>
          <stop offset="1" stopColor="currentColor" stopOpacity=".04"/>
        </linearGradient>
        <linearGradient id={box} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stopColor="currentColor" stopOpacity=".14"/>
          <stop offset="1" stopColor="currentColor" stopOpacity=".06"/>
        </linearGradient>
        <linearGradient id={shade} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" style={{ stopColor: 'var(--night)' }} stopOpacity="0"/>
          <stop offset="1" style={{ stopColor: 'var(--night)' }} stopOpacity=".22"/>
        </linearGradient>
      </defs>
      {/* Tucked dashboard sheet emerging from behind the bottom fold */}
      <rect x="16.5" y="13.5" width="195" height="90" rx="10.5" fill={`url(#${sheet})`} stroke="currentColor" strokeOpacity=".16" strokeWidth="1"/>
      <g fill={`url(#${box})`} stroke="currentColor" strokeOpacity=".12" strokeWidth="1">
        <rect x="25.5" y="22.5" width="60" height="72" rx="6"/>
        <rect x="92.5" y="22.5" width="51" height="31" rx="6"/>
        <rect x="150.5" y="22.5" width="52" height="31" rx="6"/>
        <rect x="92.5" y="60.5" width="110" height="36" rx="6"/>
      </g>
      <rect x="0" y="72" width="228" height="18" fill={`url(#${shade})`}/>
    </svg>
  );
}

/** Official Vitro "Cast" mark (small cut from site/src/lib/markGeometry.ts). */
function VitroLogo() {
  const id = useId();
  const edge = `${id}-edge`;
  const lit = `${id}-lit`;
  return (
    <svg width="40" height="40" viewBox="0 0 120 120" aria-hidden="true">
      <defs>
        <linearGradient id={lit} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" style={{ stopColor: 'var(--sky)' }}/>
          <stop offset="1" style={{ stopColor: 'var(--violet)' }}/>
        </linearGradient>
        <linearGradient id={edge} x1="0" y1="0" x2="1" y2="0">
          <stop offset="0" style={{ stopColor: 'color-mix(in srgb, var(--sky) 46%, var(--night))' }}/>
          <stop offset=".5" style={{ stopColor: 'color-mix(in srgb, color-mix(in srgb, var(--sky) 25%, var(--violet)) 56%, var(--night))' }}/>
          <stop offset="1" style={{ stopColor: 'color-mix(in srgb, var(--violet) 62%, var(--night))' }}/>
        </linearGradient>
      </defs>
      <path d="M6.44 53.00L6.68 51.55L7.42 50.16L8.60 48.88L10.20 47.75L50.91 24.25L52.86 23.33L55.08 22.64L57.49 22.22L60.00 22.08L62.51 22.22L64.92 22.64L67.14 23.33L69.09 24.25L109.80 47.75L111.40 48.88L112.58 50.16L113.32 51.55L113.56 53.00L113.56 67.00L113.32 68.45L112.58 69.84L111.40 71.12L109.80 72.25L69.09 95.75L67.14 96.67L64.92 97.36L62.51 97.78L60.00 97.92L57.49 97.78L55.08 97.36L52.86 96.67L50.91 95.75L10.20 72.25L8.60 71.12L7.42 69.84L6.68 68.45L6.44 67.00Z" fill={`url(#${edge})`}/>
      <path d="M109.80 47.75L111.40 48.88L112.58 50.16L113.32 51.55L113.56 53.00L113.32 54.45L112.58 55.84L111.40 57.12L109.80 58.25L69.09 81.75L67.14 82.67L64.92 83.36L62.51 83.78L60.00 83.92L57.49 83.78L55.08 83.36L52.86 82.67L50.91 81.75L10.20 58.25L8.60 57.12L7.42 55.84L6.68 54.45L6.44 53.00L6.68 51.55L7.42 50.16L8.60 48.88L10.20 47.75L50.91 24.25L52.86 23.33L55.08 22.64L57.49 22.22L60.00 22.08L62.51 22.22L64.92 22.64L67.14 23.33L69.09 24.25Z" fill={`url(#${lit})`}/>
      <path d="M74.72 37.00L75.50 37.59L75.99 38.27L76.16 39.00L75.99 39.73L75.50 40.41L74.72 41.00L39.22 61.50L38.20 61.95L37.02 62.23L35.75 62.33L34.48 62.23L33.30 61.95L32.29 61.50L21.03 55.00L20.25 54.41L19.76 53.73L19.59 53.00L19.76 52.27L20.25 51.59L21.03 51.00L56.54 30.50L57.55 30.05L58.73 29.77L60.00 29.67L61.27 29.77L62.45 30.05L63.46 30.50Z" fill="white" fillOpacity=".42"/>
      <path d="M98.97 51.00L99.75 51.59L100.24 52.27L100.41 53.00L100.24 53.73L99.75 54.41L98.97 55.00L87.71 61.50L86.70 61.95L85.52 62.23L84.25 62.33L82.98 62.23L81.80 61.95L80.78 61.50L69.53 55.00L68.75 54.41L68.26 53.73L68.09 53.00L68.26 52.27L68.75 51.59L69.53 51.00L80.78 44.50L81.80 44.05L82.98 43.77L84.25 43.67L85.52 43.77L86.70 44.05L87.71 44.50Z" fill="white" fillOpacity=".26"/>
      <path d="M74.72 65.00L75.50 65.59L75.99 66.27L76.16 67.00L75.99 67.73L75.50 68.41L74.72 69.00L63.46 75.50L62.45 75.95L61.27 76.23L60.00 76.33L58.73 76.23L57.55 75.95L56.54 75.50L45.28 69.00L44.50 68.41L44.01 67.73L43.84 67.00L44.01 66.27L44.50 65.59L45.28 65.00L56.54 58.50L57.55 58.05L58.73 57.77L60.00 57.67L61.27 57.77L62.45 58.05L63.46 58.50Z" fill="white" fillOpacity=".26"/>
    </svg>
  );
}

export function Dashboard({ busy, steps, setup, initial, current }: StepProps<'ha'> & { initial: DashboardEngine; current: string }) {
  const t = useSetupT();
  const tx = useText();
  const { ha } = setup;
  const [engine, setEngine] = useState<DashboardEngine>(() => steps.dashboardDraft?.engine ?? initial);
  const [chosen, setChosen] = useState<string | undefined>(() => steps.dashboardDraft?.dashboard);
  const names = ha.dashboards?.length ? ha.dashboards : [current];
  const picked = chosen && names.includes(chosen) ? chosen : names.includes(current) ? current : (names[0] ?? current);
  const disabled = setup.busy || busy;
  const grid = useRef<HTMLDivElement>(null);
  // State replies recreate the names array. Re-observe only when the picker itself changes.
  const pickerOrder = names.length > WINDOW_SIZE ? JSON.stringify(names) : undefined;
  const previews = readPreviews(ha.previews, ha.outlines, names.length);
  useEffect(() => {
    const list = grid.current;
    if (!list || !pickerOrder || !steps.dashboardVisible || typeof IntersectionObserver === 'undefined') return;
    // Radix also mounts hidden form inputs. Only the radio buttons have picker indices.
    const items = Array.from(list.querySelectorAll('[role="radio"]'));
    const visible = new Set<Element>();
    let timer: ReturnType<typeof setTimeout>;
    const observer = new IntersectionObserver((entries) => {
      for (const entry of entries) {
        if (entry.isIntersecting) visible.add(entry.target);
        else visible.delete(entry.target);
      }
      clearTimeout(timer);
      const first = items.findIndex(item => visible.has(item));
      if (first >= 0) timer = setTimeout(() => steps.dashboardVisible?.(first), 120);
    }, { root: list });
    items.forEach(item => { observer.observe(item); });
    return () => { clearTimeout(timer); observer.disconnect(); };
  }, [steps, pickerOrder]);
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
      <h1 id="h">{t('ha.choose')}</h1>
      {setup.note && !setup.error && <p className={`status ${s.note}`} role="status">{tx(setup.note)}</p>}
      <Radio.Root aria-label={t('ha.engine')} value={engine} disabled={disabled}
        onValueChange={(value) => {
          const next = value === 'vitro' ? 'vitro' : 'browser';
          setEngine(next);
          steps.dashboardDraft = { ...steps.dashboardDraft, engine: next };
        }} className={s.engines}>
        <Radio.Item value="browser">
          <svg width="32" height="32" viewBox="0 0 32 32" fill="none" stroke="currentColor" strokeWidth="1.6" aria-hidden="true">
            <rect x="3" y="5" width="26" height="22" rx="5"/><path d="M3 12h26M8 8.6h1m2 0h1m2 0h1"/>
          </svg>
          <span>{t('ha.browser')}<small>{t('ha.browser.hint')}</small></span><Check/>
        </Radio.Item>
        <Radio.Item value="vitro">
          <VitroLogo/>
          <span>{t('ha.vitro')} <em>{t('ha.beta')}</em><small>{t('ha.vitro.hint')}</small></span><Check/>
        </Radio.Item>
      </Radio.Root>
      <div className={s.label}>{t('ha.startup')}<span>{t('ha.count', { count: names.length })}</span></div>
      <Radio.Root ref={grid} className={s.dashboards} value={picked} onValueChange={(value) => {
        setChosen(value);
        steps.dashboardDraft = { ...steps.dashboardDraft, dashboard: value };
      }} aria-label={t('ha.dashboard')} disabled={disabled}>
        {names.map((name, index) => {
          const view = previews.views.get(index);
          const { label, color } = result(name);
          return (
            <Radio.Item key={name} value={name}>
              {view ? <DashboardSketch view={view} previews={previews}/> : <Bento/>}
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
