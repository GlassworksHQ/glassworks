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

/** What is between backticks, as code. */
const withCode = (text: string) => text.split('`').map((part, n) => (n % 2 ? <code key={n}>{part}</code> : part));

/** The same for a text that GitHub shows as Markdown: its headings as headings, its code as code. Every word is as it will be posted. */
export function IssuePreview({ title, body }: Preview) {
  const t = useSetupT();
  return (
    <div className="report-preview" aria-label={t('report.previewLabel')}>
      <b className="report-title">{title}</b>
      {body.split('\n\n').map((part) => {
        const [first = '', ...rest] = part.split('\n');
        const heading = first.startsWith('### ');
        return (
          <div key={part}>
            {heading && <h5>{first.slice(4)}</h5>}
            <pre>{withCode((heading ? rest : [first, ...rest]).join('\n'))}</pre>
          </div>
        );
      })}
    </div>
  );
}

/** What GitHub's form opens with: its title, and each field it has with the text in it. */
export interface FormText { title: string; fields: [label: string, text: string][] }

export function FormPreview({ title, fields }: FormText) {
  const t = useSetupT();
  return (
    <div className="report-preview" aria-label={t('report.previewLabel')}>
      <b className="report-title">{title}</b>
      {fields.map(([label, text]) => <div key={label}><h5>{label}</h5><pre>{text}</pre></div>)}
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
