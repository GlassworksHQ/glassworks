'use client';
// Kiln's own file picker control: hides the browser's native "Choose File" chrome behind Kiln's button while keeping
// the real <input type="file"> labeled, keyboard-focusable, and reachable by screen readers and tests.
import { useId, useState, type ReactNode } from 'react';
import { useKilnT } from '../i18n/kiln';
import s from './FilePick.module.css';

export function FilePick({ label, hint, accept, fileName, onFile, disabled }: {
  label: string;
  hint?: ReactNode;
  accept: string;
  fileName?: string;
  onFile: (file: File) => void;
  /** Something that uses the last file is running. */
  disabled?: boolean;
}) {
  const id = useId();
  const t = useKilnT();
  const [picked, setPicked] = useState<string>();
  const shown = fileName ?? picked;
  return (
    <div className={`field ${s.field}`}>
      <span className={s.label}>{label}</span>
      <div className={s.row}>
        <input
          id={id}
          type="file"
          disabled={disabled}
          accept={accept}
          className={s.input}
          aria-label={label}
          onChange={(e) => {
            const f = e.target.files?.[0];
            if (!f) return;
            setPicked(f.name);
            onFile(f);
          }}
        />
        <label htmlFor={id} className={`btn ghost ${s.btn}`}>
          {shown ? t('undo.backup.another') : t('undo.backup.choose')}
        </label>
        {shown && <span className={s.name}>{shown}</span>}
      </div>
      {hint && <span className={s.hint}>{hint}</span>}
    </div>
  );
}
