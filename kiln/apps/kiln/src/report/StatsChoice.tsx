'use client';
import * as Dialog from '@radix-ui/react-dialog';
import { Fragment, useEffect, useState } from 'react';
import { examples } from '../../../../../gather/worker/public/install-stats.mjs';
import sheet from '../components/DialogSheet.module.css';
import { useKilnT } from '../i18n/kiln';
import { IS_BETA_BUILD } from '../basePath';
import { gatherService } from './gatherService';
import { choiceElsewhere, shareInstalls, sharesInstalls } from './installs';
import { tickets } from './handoff';
import x from './handoff.module.css';

const tabs = ['success', 'failure', 'abandoned', 'undo', 'download'] as const;

/** The exact JSON Kiln would send, with the field names quieter than their values. */
function Payload({ data }: { data: object }) {
  const fields = Object.entries(data);
  return (
    <pre dir="ltr">
      {'{\n'}
      {fields.map(([name, value], i) => (
        <Fragment key={name}>
          <span>{`  ${JSON.stringify(name)}: `}</span>
          {`${JSON.stringify(value)}${i < fields.length - 1 ? ',' : ''}\n`}
        </Fragment>
      ))}
      {'}'}
    </pre>
  );
}

const iconProps = {
  viewBox: '0 0 24 24',
  width: 17,
  height: 17,
  fill: 'none',
  stroke: 'currentColor',
  strokeWidth: 1.6,
  strokeLinecap: 'round',
  strokeLinejoin: 'round',
  'aria-hidden': true,
} as const;

const ShieldGlyph = () => (
  <svg {...iconProps}>
    <path d="M12 3l7.5 2.8v5.4c0 4.4-3 8-7.5 9.8-4.5-1.8-7.5-5.4-7.5-9.8V5.8zM9 11.8l2.2 2.2 4-4.2" />
  </svg>
);

const CheckboxGlyph = () => (
  <svg {...iconProps}>
    <path d="M7 4h10a3 3 0 0 1 3 3v10a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3V7a3 3 0 0 1 3-3zM8.5 12.2l2.4 2.4 4.6-5" />
  </svg>
);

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
              <span className="dlg-h">{t('stats.example')}</span>
              <div className={x.tabs} role="group" aria-label={t('stats.example')}>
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
              <Payload data={examples[sample]} />
              <p>{t(`stats.${sample}Hint`)}</p>
            </div>
          </div>
          <ul className={x.facts}>
            <li><ShieldGlyph /><p>{t('stats.privacy')}</p></li>
            <li><ShieldGlyph /><p>{t('stats.tries')}</p></li>
            <li><ShieldGlyph /><p>{t('stats.build')}</p></li>
            <li><CheckboxGlyph /><p>{t('stats.setting')}</p></li>
          </ul>
          <div className={x.statsFoot}>
            <a className="link" href="https://www.glassworks.dev/privacy#kiln-stats" target="_blank" rel="noreferrer">
              {t('stats.policy')}
            </a>
            <Dialog.Close className="btn strong">{t('common.close')}</Dialog.Close>
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

/** One quiet item in the footer row, in the same place on the picker and on every step. */
export function StatsChoice() {
  const t = useKilnT();
  const [yes, setYes] = useState<boolean>();
  const [saved, setSaved] = useState(false);
  const [problem, setProblem] = useState(false);
  useEffect(() => {
    if (IS_BETA_BUILD || !gatherService()) return;
    const load = () => {
      setYes(sharesInstalls());
      setSaved(tickets().length > 0);
    };
    load();
    const elsewhere = (event: StorageEvent) => {
      choiceElsewhere(event);
      load();
    };
    window.addEventListener('storage', elsewhere);
    window.addEventListener('kiln-receipt', load);
    return () => {
      window.removeEventListener('storage', elsewhere);
      window.removeEventListener('kiln-receipt', load);
    };
  }, []);
  if (yes === undefined) return null;
  return (
    <div className={x.preference}>
      <div className={x.choice}>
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
      </div>
      {saved && (
        <a className="link" href="/reports" target="_blank" rel="noreferrer">
          {t('handoff.reports')}
        </a>
      )}
      {problem && <span role="alert">{t('stats.storage')}</span>}
    </div>
  );
}
