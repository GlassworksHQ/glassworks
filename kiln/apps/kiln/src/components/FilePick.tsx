'use client';
// Kiln's own file picker control: hides the browser's native "Choose File" chrome behind Kiln's button while keeping
// the real <input type="file"> labeled, keyboard-focusable, and reachable by screen readers and tests.
import { useId, useState } from 'react';
import { useKilnT } from '../i18n/kiln';
import s from './FilePick.module.css';

export function FilePick({ label, accept, fileName, onFile }: {
  label: string;
  accept: string;
  fileName?: string;
  onFile: (file: File) => void;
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
    </div>
  );
}
