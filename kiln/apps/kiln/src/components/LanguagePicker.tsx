'use client';
// The language Kiln speaks, in the header: each language by its own name. Hidden while Kiln has only English.
import { languageName } from '@glassworks/i18n';
import { AVAILABLE } from '../i18n/available';
import { useLanguage } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';

export function LanguagePicker() {
  const { picked, choose } = useLanguage();
  const t = useKilnT();
  if (!choose || AVAILABLE.length < 2) return null;
  return (
    <select className="lang-pick" aria-label={t('shell.language')} value={picked} onChange={(e) => choose(e.target.value)}>
      {AVAILABLE.map((tag) => <option key={tag} value={tag} lang={tag}>{languageName(tag)}</option>)}
    </select>
  );
}
