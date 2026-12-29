'use client';
import { useEffect, useState } from 'react';
import { useKilnT } from '../i18n/kiln';
import { gatherService } from './gatherService';
import { shareInstalls, sharesInstalls } from './installs';
import { tickets } from './handoff';
import x from './handoff.module.css';

export function StatsChoice() {
  const t = useKilnT();
  const [yes, setYes] = useState<boolean>();
  const [saved, setSaved] = useState(false);
  const [problem, setProblem] = useState(false);
  useEffect(() => {
    if (!gatherService()) return;
    const load = () => {
      setYes(sharesInstalls());
      setSaved(tickets().length > 0);
    };
    load();
    window.addEventListener('storage', load);
    window.addEventListener('kiln-receipt', load);
    return () => {
      window.removeEventListener('storage', load);
      window.removeEventListener('kiln-receipt', load);
    };
  }, []);
  if (yes === undefined) return null;
  return (
    <div className={x.preference}>
      {saved && (
        <a className="link" href="/reports" target="_blank" rel="noreferrer">
          {t('handoff.reports')}
        </a>
      )}
      <label className={x.consent}>
        <input
          type="checkbox"
          checked={yes}
          onChange={(event) => {
            const requested = event.target.checked;
            const enabled = shareInstalls(requested);
            setYes(enabled);
            setProblem(enabled !== requested);
          }}
        />
        {t('stats.toggle')}
      </label>
      <details>
        <summary>{t('stats.details')}</summary>
        <p>{t('stats.scope')}</p>
        <p>{t('stats.privacy')}</p>
      </details>
      {problem && <span role="alert">{t('stats.storage')}</span>}
    </div>
  );
}
