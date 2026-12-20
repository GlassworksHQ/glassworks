import { useSetupT } from '../i18n/setup';
import { useState } from 'react';
import { copy } from '../components/copy';

export interface Preview { title: string; body: string }

export function ReportPreview({ title, body }: Preview) {
  const t = useSetupT();
  return (
    <div className="report-preview" aria-label={t('report.previewLabel')}>
      <b className="report-title">{title}</b>
      <pre>{body}</pre>
    </div>
  );
}

export function CopyReport({ title, body, primary = false }: Preview & { primary?: boolean }) {
  const t = useSetupT();
  const [status, setStatus] = useState<'idle' | 'copied' | 'manual'>('idle');
  const text = `${title}\n\n${body}`;
  return (
    <>
      <button type="button" className={primary ? 'btn ember' : 'link'} onClick={(e) => {
        // Keep the fallback selection inside the dialog's focus trap on plain HTTP.
        const dialog = e.currentTarget.closest<HTMLElement>('[role="dialog"]');
        void copy(text, dialog ?? undefined).then(
          (copied) => { setStatus(copied ? 'copied' : 'manual'); },
          () => { setStatus('manual'); },
        );
      }}>{t('report.copy')}</button>
      {status === 'copied' && <span role="status" className="small">{t('radioPlan.copied')}</span>}
      {status === 'manual' && (
        <label className="field manual-report">
          <span role="status">{t('report.manual')}</span>
          <textarea className="input" readOnly rows={5} value={text} onFocus={(e) => { e.currentTarget.select(); }} />
        </label>
      )}
    </>
  );
}
