'use client';
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useState } from 'react';
import { examples } from '../../../../../gather/worker/public/install-stats.mjs';
import sheet from '../components/DialogSheet.module.css';
import { useKilnT } from '../i18n/kiln';
import { gatherService } from './gatherService';
import { shareInstalls, sharesInstalls } from './installs';
import { tickets } from './handoff';
import x from './handoff.module.css';

const tabs = ['success', 'failure', 'tablet'] as const;
function StatsDetails() {
  const t = useKilnT();
  const [sample, setSample] = useState<(typeof tabs)[number]>('success');
  return (
    <Dialog.Root>
      <Dialog.Trigger className={`link ${x.explain}`}>{t('stats.details')}</Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className={`sheet dialog ${sheet.sheet} ${x.stats}`}>
          <Dialog.Title asChild>
            <h3>{t('stats.title')}</h3>
          </Dialog.Title>
          <Dialog.Description>{t('stats.scope')}</Dialog.Description>
          <div className={x.samples}>
            <div className={x.sampleHead}>
              <span>{t('stats.example')}</span>
              <div role="group" aria-label={t('stats.example')}>
                {tabs.map((tab) => (
                  <button
                    type="button"
                    key={tab}
                    aria-pressed={sample === tab}
                    onClick={() => {
                      setSample(tab);
                    }}
                  >
                    {t(`stats.${tab}`)}
                  </button>
                ))}
              </div>
            </div>
            <div aria-live="polite" aria-atomic="true">
              <pre dir="ltr">{JSON.stringify(examples[sample], null, 2)}</pre>
              <p>{t(`stats.${sample}Hint`)}</p>
            </div>
          </div>
          <p>{t('stats.privacy')}</p>
          <p>{t('stats.setting')}</p>
          <div className={x.statsFoot}>
            <a className="link" href="https://www.glassworks.dev/privacy#kiln-stats" target="_blank" rel="noreferrer">
              {t('stats.policy')}
            </a>
            <Dialog.Close className="btn strong sm">{t('common.close')}</Dialog.Close>
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

export function StatsChoice({ upfront = false }: { upfront?: boolean }) {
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
    <div className={upfront ? `${x.preference} ${x.upfront}` : x.preference}>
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
            const stored = shareInstalls(requested);
            setYes(sharesInstalls());
            setProblem(!stored);
          }}
        />
        {t('stats.toggle')}
      </label>
      <StatsDetails />
      {problem && <span role="alert">{t('stats.storage')}</span>}
    </div>
  );
}
