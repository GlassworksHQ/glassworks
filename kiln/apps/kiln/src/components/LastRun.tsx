'use client';
// "The last run stopped": the kept failure (wizard/registry.ts), with its log as a download, on the
// picker and on Connect, so moving on from the Error screen doesn't lose what went wrong.
import { useSyncExternalStore } from 'react';
import { failureLog, registry } from '../wizard/registry';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';

export function LastRun() {
  const t = useKilnT();
  const tx = useText();
  const f = useSyncExternalStore(registry.subscribe, registry.lastFailure, () => undefined);
  if (!f) return null;
  const download = () => {
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([failureLog(f)], { type: 'text/plain' }));
    a.download = `kiln-log-${f.when.toISOString().slice(0, 19).replace(/[-:T]/g, '')}.txt`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 60_000);
  };
  return (
    <p className="small" role="status">
      {t('lastRun.stopped', { title: tx(f.failure.title) })}{' '}
      <button type="button" className="link" onClick={download}>{t('lastRun.download')}</button>
    </p>
  );
}
