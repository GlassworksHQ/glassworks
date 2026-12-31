// What a step's page is called in the browser's tab. The server names each page in English (app/[frame]/frames.ts), as a
// prerendered page has no language; in the browser useTabTitle puts the person's language there.
import { FRAMES, INSTALLERS } from '@glassworks/frames/catalog';
import { useEffect } from 'react';
import en from '../i18n/catalogs/kiln/en.json';
import { useInstaller } from '../i18n/frameNames';
import { useLanguage } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { routeTitles } from './routeTitles';

const english = (key: string) => (en as Record<string, string>)[key] ?? key;

/**
 * Keeps the tab in the person's language. Next writes a page's English title again after each step, whenever it commits
 * the route, so this answers what the title becomes rather than setting it once. A title the screens set themselves
 * ("Your turn", the guides) is translated already and stays.
 */
export function useTabTitle(id: string) {
  const t = useKilnT();
  const { lang } = useLanguage();
  const own = useInstaller(id);
  useEffect(() => {
    const plain = INSTALLERS[id];
    if (lang === 'en' || !plain || !own) return;
    const name = FRAMES.find((f) => f.id === id)?.name ?? id;
    const ours = (own.device as { name?: string } | undefined)?.name ?? (own.words as { name?: string } | undefined)?.name ?? name;
    const theirs = routeTitles(plain, english);
    const titles = new Map([[`${name} · Kiln`, t('wizard.title', { name: ours })]]);
    for (const [route, title] of Object.entries(routeTitles(own, t))) titles.set(`${theirs[route]} · ${name}`, `${title} · ${ours}`);
    const say = () => {
      const title = titles.get(document.title);
      if (title && title !== document.title) document.title = title;
    };
    say();
    const head = new MutationObserver(say);
    head.observe(document.head, { childList: true, subtree: true, characterData: true });
    return () => { head.disconnect(); };
  }, [id, lang, own, t]);
}
