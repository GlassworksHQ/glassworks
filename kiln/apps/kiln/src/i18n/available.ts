// Catalogs present in both namespaces, in languages.json order.
export { AVAILABLE } from './loaders.generated';

/** Where a picked language is remembered on this browser. */
export const LANG_KEY = 'kiln.lang';

/** Set on <html> while a language other than English loads, so the page doesn't show English first (globals.css). */
export const PENDING_ATTR = 'data-i18n-pending';
