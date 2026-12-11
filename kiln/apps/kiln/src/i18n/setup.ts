// The `setup` namespace: text the panel's own setup page (/setup) can show, shared with Kiln's screens: the set-up steps
// and the component kit (components/Kit.tsx) they are drawn with.
import type { Catalog } from '@glassworks/i18n';
import en from './catalogs/setup/en.json';
import { hookFor, type Loader } from './I18n';
import { textFor } from './made';

const others: Record<string, () => Promise<{ default: Catalog }>> = {
  de: () => import('./catalogs/setup/de.json'),
};

// own keys only: a tag like `constructor` must not reach Object.prototype
export const loadSetup: Loader = async (lang) => (Object.hasOwn(others, lang) ? (await others[lang]!()).default : {});

/** `t` for the setup screens. */
export const useSetupT = hookFor('setup', en);

/** `t` for setup text made outside React (made.ts): import it as `t`. */
export const setupText = textFor('setup', en);
