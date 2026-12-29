'use client';
import { useState } from 'react';
import { logExcerpt } from '../../../../../tools/remote-bench/log-excerpt.mjs';
import { useKilnT } from '../i18n/kiln';
import x from './handoff.module.css';

export function LogReview({
  log,
  busy,
  included,
  change,
}: {
  log: readonly string[];
  busy: boolean;
  included: boolean;
  change: (text: string) => void;
}) {
  const t = useKilnT();
  const [lines, setLines] = useState<string[]>();
  const close = () => {
    change('');
    setLines(undefined);
  };
  if (!lines)
    return (
      <button
        type="button"
        className={'link ' + x.logReview}
        disabled={busy}
        onClick={() => {
          setLines(logExcerpt(log));
        }}
      >
        {t('handoff.log.review')}
      </button>
    );
  return (
    <div className={x.logBox}>
      <h4>{t('handoff.log.title')}</h4>
      {lines.length ? (
        <>
          <p className="small">{t('handoff.log.explain')}</p>
          <ol>
            {lines.map((line, i) => (
              <li key={i}>
                <code>{line}</code>
                <button
                  type="button"
                  className="link"
                  disabled={busy}
                  aria-label={t('handoff.log.removeLine', { number: i + 1 })}
                  onClick={() => {
                    change('');
                    setLines(lines.filter((_, n) => n !== i));
                  }}
                >
                  {t('handoff.log.remove')}
                </button>
              </li>
            ))}
          </ol>
          <label className={x.consent}>
            <input
              type="checkbox"
              checked={included}
              disabled={busy}
              onChange={(event) => {
                change(event.target.checked ? lines.join('\n') : '');
              }}
            />
            {t('handoff.log.include')}
          </label>
        </>
      ) : (
        <p className="small">{t('handoff.log.empty')}</p>
      )}
      <button type="button" className="link" disabled={busy} onClick={close}>
        {t('handoff.log.discard')}
      </button>
    </div>
  );
}
