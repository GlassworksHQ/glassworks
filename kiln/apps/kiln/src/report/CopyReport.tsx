import { useState } from 'react';
import { copy } from '../components/copy';

export interface Preview { title: string; body: string }

export function ReportPreview({ title, body }: Preview) {
  return (
    <div className="report-preview" aria-label="Your report as it will appear">
      <b className="report-title">{title}</b>
      <pre>{body}</pre>
    </div>
  );
}

export function CopyReport({ title, body, primary = false }: Preview & { primary?: boolean }) {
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
      }}>Copy report</button>
      {status === 'copied' && <span role="status" className="small">Copied</span>}
      {status === 'manual' && (
        <label className="field manual-report">
          <span role="status">Select the report and copy it manually.</span>
          <textarea className="input" readOnly rows={5} value={text} onFocus={(e) => { e.currentTarget.select(); }} />
        </label>
      )}
    </>
  );
}
