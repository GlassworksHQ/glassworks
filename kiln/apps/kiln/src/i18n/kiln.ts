// The `kiln` namespace: text only Kiln shows (the picker, the shell, the install screens), never the panel's /setup page.
import type { Catalog } from '@glassworks/i18n';
import en from './catalogs/kiln/en.json';
import { hookFor, type Loader } from './I18n';

const others: Record<string, () => Promise<{ default: Catalog }>> = {
  de: () => import('./catalogs/kiln/de.json'),
};

export const loadKiln: Loader = async (lang) => (await others[lang]?.())?.default ?? {};

/** `t` for Kiln's own screens. */
export const useKilnT = hookFor('kiln', en);
