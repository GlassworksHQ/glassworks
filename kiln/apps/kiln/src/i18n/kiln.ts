// The `kiln` namespace: text only Kiln shows (the picker, the shell, the install screens), never the panel's /setup page.
import type { Catalog } from '@glassworks/i18n';
import en from './catalogs/kiln/en.json';
import { hookFor, type Loader } from './I18n';
import { textFor } from './made';

const others: Record<string, () => Promise<{ default: Catalog }>> = {
  de: () => import('./catalogs/kiln/de.json'),
};

// own keys only: a tag like `constructor` must not reach Object.prototype
export const loadKiln: Loader = async (lang) => (Object.hasOwn(others, lang) ? (await others[lang]!()).default : {});

/** `t` for Kiln's own screens. */
export const useKilnT = hookFor('kiln', en);

/** `t` for Kiln's text made outside React (made.ts): import it as `t`. */
export const kilnText = textFor('kiln', en);
