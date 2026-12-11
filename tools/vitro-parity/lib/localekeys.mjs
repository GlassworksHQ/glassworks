// The frontend keys a Kotlin source asks HaText for (locale-data.mjs). Pure: no files, no page.

/** A string literal of a frontend key's characters, dots included: `"ui.card.lock.lock"`, `"panel.light"`. */
const LITERAL = /"([A-Za-z0-9_.\-]+)"/g;

/** A key of HA's frontend translations: `state.`, `state_badge.` or `ui.` and at least two more parts. */
const FRONTEND = /^(?:state|state_badge|ui)\.[A-Za-z0-9_\-]/;

/**
 * The keys Vitro's code builds at run time, which no literal names whole (#1966): each with the Kotlin file (its path
 * under engines/engine-vitro/src/main/java) that builds it from a literal start. locale-data.mjs copies them with the
 * literal ones, and `--check` fails when that file no longer holds the start, so the list follows the code. Add one
 * here when a key is built (`"ui.panel.x." + name`, `"ui.panel.x.$state"`), never by hand to the string files.
 */
export const BUILT_KEYS = [
  // The climate control's − and + names: `"ui.components.climate-control." + when (handle) { … }`.
  ...['temperature', 'lower_temperature', 'upper_temperature'].flatMap((t) => ['down', 'up'].map((d) => ({
    key: `ui.components.climate-control.${t}_${d}`,
    source: 'dev/glassworks/engine/vitro/cards/MoreInfoClimate.kt',
  }))),
  // The Lights panel's area badge: `"ui.panel.lovelace.strategy.light.$state"` and `…turn_${turn}_area`.
  ...['on', 'off', 'turn_on_area', 'turn_off_area'].map((k) => ({
    key: `ui.panel.lovelace.strategy.light.${k}`,
    source: 'dev/glassworks/engine/vitro/model/LightPanel.kt',
  })),
];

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
