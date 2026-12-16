// Whether the `vitro-harness` dashboard is this tool's to overwrite.
//
// Touches: the test page's history for cases entering a view from a warm-up card.

export const HARNESS = 'vitro-harness';
export const HARNESS_TITLE = 'Vitro harness';
/** The key every config capture.mjs saves carries, so a later run knows the dashboard is its own. */
export const MARKER_KEY = 'glassworks_vitro_harness';
export const MARKER_VALUE = 'tools/vitro-parity/capture.mjs';

/**
 * The element HA's page shows for a card: its `hui-<type>-card`, a custom card's own tag, or HA's error card for a type
 * HA always loads but has no element for (`section`: `setConfig` on a plain element throws).
 */
const ERROR_CARD_TYPES = new Set(['section']);
export const cardElement = (card) => (card.type.startsWith('custom:') ? card.type.slice(7)
  : ERROR_CARD_TYPES.has(card.type) ? 'hui-error-card' : `hui-${card.type}-card`);

/**
 * A separate view of the fake dashboard loads the card's code before HA builds the measured view.
 * The stack keeps the warm-up card out of the target's top-level slots, even when both cards have the same type.
 */
export function warmup(id, card) {
  if (!card) return null;
  const path = `warmup-${id}`;
  return {
    view: { title: path, path, type: 'panel', visible: false, cards: [{ type: 'vertical-stack', cards: [card] }] },
    navigation: { from: `/${HARNESS}/${path}`, to: `/${HARNESS}/${id}`, element: cardElement(card) },
  };
}

/** Self-contained for Chromium and GeckoView. Poll again after navigation, before measuring the target. */
export function enterCase({ from, to, element, checkOnly = false }, page = window) {
  if (page.location.pathname === to) return true;
  if (page.location.pathname !== from || !page.customElements.get(element)) return false;

  // HA registers the element before the warm-up view necessarily displays it. Follow both
  // the light DOM and open shadow roots, including the stack around the card.
  function visibleCard(root) {
    for (const child of root.children) {
      if (child.localName === element && child.isConnected) {
        const { width, height } = child.getBoundingClientRect();
        if (width > 0 && height > 0 && page.getComputedStyle(child).visibility === 'visible') return true;
      }
      if (child.shadowRoot && visibleCard(child.shadowRoot)) return true;
      if (visibleCard(child)) return true;
    }
    return false;
  }
  if (!visibleCard(page.document)) return false;
  if (checkOnly) return true;
  page.history.pushState(null, '', to + page.location.search);
  page.dispatchEvent(new CustomEvent('location-changed', { detail: { replace: false } }));
  return false;
}

/** Keep warm-up subscriptions out of the replay, including their late replies. */
export async function navigateFromWarmup(page, navigation, graphs) {
  await page.waitForFunction(enterCase, { ...navigation, checkOnly: true }, { timeout: 15000 });
  graphs.reset();
  await page.waitForFunction(enterCase, navigation, { timeout: 15000 });
}

/** What capture.mjs creates the dashboard with. */
export const HARNESS_META = { url_path: HARNESS, title: HARNESS_TITLE, icon: 'mdi:test-tube', show_in_sidebar: false, require_admin: true, mode: 'storage' };

/**
 * Why the existing `vitro-harness` dashboard ([entry] from lovelace/dashboards/list, [config] its current config,
 * or null when it has none) may not be overwritten, or null when it's this tool's: hidden, admin-only and storage
 * mode as created, and its config either empty, marked with [MARKER_KEY], or one an earlier version of this tool
 * saved (its title, and nothing but views named after corpus cases, [caseIds]).
 */
export function notOurs(entry, config, caseIds) {
  if (entry.mode !== 'storage' || entry.require_admin !== true || entry.show_in_sidebar !== false || entry.title !== HARNESS_TITLE) {
    return `it isn't the hidden, admin-only storage dashboard "${HARNESS_TITLE}" this tool creates`;
  }
  if (config == null || (typeof config === 'object' && Object.keys(config).length === 0)) return null;
  if (config[MARKER_KEY] === MARKER_VALUE) return null;
  const views = Array.isArray(config.views) ? config.views : null;
  const ids = new Set(caseIds);
  if (config.title === HARNESS_TITLE && views && views.every((v) => ids.has(v.path))) return null;
  return `its config isn't one this tool saved (no "${MARKER_KEY}" marker)`;
}
