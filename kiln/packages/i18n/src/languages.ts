// The languages Glassworks is translated into (docs/i18n.md), and which one a person gets.

/** Every language Glassworks aims to ship, by BCP 47 tag, with its name in itself (for a picker). English is the source. */
export const LANGUAGES: readonly { tag: string; name: string }[] = [
  { tag: 'en', name: 'English' },
  { tag: 'de', name: 'Deutsch' },
  { tag: 'fr', name: 'Français' },
  { tag: 'es', name: 'Español' },
  { tag: 'nl', name: 'Nederlands' },
  { tag: 'it', name: 'Italiano' },
  { tag: 'pt-BR', name: 'Português (Brasil)' },
  { tag: 'pl', name: 'Polski' },
  { tag: 'sv', name: 'Svenska' },
];

/** The language's own name, or the tag itself for one Glassworks doesn't list. */
export const languageName = (tag: string): string => LANGUAGES.find((l) => l.tag.toLowerCase() === tag.toLowerCase())?.name ?? tag;

const base = (tag: string) => tag.toLowerCase().split('-')[0]!;

/**
 * Which of [available] to show for [preferred] (a browser's `navigator.languages`, most wanted first): for each
 * preference in turn, the same tag, else the same language (`de-CH` gives `de`, `pt` and `pt-PT` give `pt-BR`); [fallback]
 * when none matches. The same rule as the panel's.
 */
export function pickLanguage(preferred: readonly string[], available: readonly string[], fallback = 'en'): string {
  for (const want of preferred) {
    if (!want) continue;
    const exact = available.find((a) => a.toLowerCase() === want.toLowerCase());
    if (exact) return exact;
    const same = available.find((a) => base(a) === base(want));
    if (same) return same;
  }
  return fallback;
}
