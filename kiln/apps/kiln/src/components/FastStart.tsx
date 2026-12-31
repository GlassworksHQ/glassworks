'use client';
// Done's fast start block (issue 4769), on every frame whose install has Android prepare the app: whether it really did, once
// Kiln has looked. It never changes that the install worked, and says when the cable can go.
import { useKilnT } from '../i18n/kiln';
import type { FastStartState } from '../wizard/state';
import './SilentUpdates.css';

const TONE = { checking: 'n', yes: 'y', no: 'w', unknown: 'n' } as const;

/** `again`: Kiln's one more try, offered once and only when it is sure that the app isn't prepared. */
export function FastStart({ start, app, busy, again }: { start?: FastStartState; app: string; busy?: boolean; again: () => void }) {
  const t = useKilnT();
  if (!start) return null;
  const { state } = start;
  const word = state === 'checking' ? t('done.fast.checking') : state === 'yes' ? t('done.fast.yes') : state === 'no' ? t('done.fast.no') : t('done.fast.unknown');
  return (
    <div className="su" role="group" aria-label={t('done.fast.title')}>
      <div className="spread"><span>{t('done.fast.title')}</span><i className={TONE[state]} role="status">{word}</i></div>
      <span className="small">
        {state === 'checking' ? t('done.fast.checking.body', { app })
          : state === 'yes' ? t('done.fast.yes.body', { app })
          : state === 'unknown' ? t('done.fast.unknown.body', { app })
          : <>{t('done.fast.no.body', { app })} {start.again ? t('done.fast.no.again') : start.why === 'memory' ? t('done.fast.no.memory') : t('done.fast.no.try')}</>}
      </span>
      {state === 'no' && !start.again && <>
        <div className="su-act"><button type="button" className="btn ghost" disabled={busy} onClick={again}>{t('done.fast.try')}</button></div>
        <span className="small">{t('done.fast.no.idle')}</span>
      </>}
    </div>
  );
}
