'use client';
// What the error screen adds when the panel isn't the chosen one (wizard/wrongChip.ts): the maker's panels to compare, and
// the way back to the picker. Kiln never goes on with another panel by itself.
import { INSTALLERS } from '@glassworks/frames/catalog';
import { FRAMES } from '../frames/catalog';
import { useDesigns } from '../i18n/frameNames';
import { useEveryFrameWords } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import s from './WrongPanel.module.css';

/** How to tell a panel from the maker's others (installer.json `picker.tell`), in the person's language. */
export function useTell(): (id: string) => string | undefined {
  const words = useEveryFrameWords();
  return (id) => {
    const own = words?.get(id)?.picker?.tell;
    return typeof own === 'string' ? own : INSTALLERS[id]?.picker?.tell;
  };
}

export function PanelsToCompare({ ids }: { ids: readonly string[] }) {
  const t = useKilnT();
  const tell = useTell();
  const designs = useDesigns(FRAMES);
  return (
    <>
      {ids.length > 0 && (
        <ul className={s.panels}>
          {ids.map((id) => {
            const f = designs.find((x) => x.id === id);
            return f && <li key={id}><b>{f.name}</b><span>{tell(id) ?? f.summary}</span></li>;
          })}
        </ul>
      )}
      <p className="small">{t('wrongPanel.right', { report: t('problem.title') })}</p>
    </>
  );
}
