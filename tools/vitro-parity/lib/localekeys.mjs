// The frontend keys a Kotlin source asks HaText for (locale-data.mjs). Pure: no files, no page.

/** A string literal of a frontend key's characters, dots included: `"ui.card.lock.lock"`, `"panel.light"`. */
const LITERAL = /"([A-Za-z0-9_.\-]+)"/g;

/** A key of HA's frontend translations: `state.`, `state_badge.` or `ui.` and at least two more parts. */
const FRONTEND = /^(?:state|state_badge|ui)\.[A-Za-z0-9_\-]/;

/**
 * Every string literal in [source] shaped like a frontend key (`"ui.card.lock.lock"`, `"state.default.unknown"`) or a
 * panel's name (`"panel.light"`). Matched in two flat steps, a literal of key characters and then its shape, so no
 * pattern repeats a repetition: a long or malformed string costs one pass.
 */
export function frontendKeys(source) {
  const keys = new Set();
  for (const m of source.matchAll(LITERAL)) {
    const k = m[1];
    const parts = k.split('.');
    if (parts.some((p) => p === '')) continue;
    if (FRONTEND.test(k) ? parts.length >= 3 : parts[0] === 'panel' && parts.length === 2) keys.add(k);
  }
  return [...keys].sort();
}
