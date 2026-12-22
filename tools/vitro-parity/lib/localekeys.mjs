// The frontend keys a Kotlin source asks HaText for (locale-data.mjs). Pure: no files, no page.

/** A string literal of a frontend key's characters, dots included: `"ui.card.lock.lock"`, `"panel.light"`. */
const LITERAL = /"([A-Za-z0-9_.\-]+)"/g;

/** A key of HA's frontend translations: `state.`, `state_badge.` or `ui.` and at least two more parts. */
const FRONTEND = /^(?:state|state_badge|ui)\.[A-Za-z0-9_\-]/;

/**
 * The keys Vitro's code builds at run time, which no literal names whole (#1966): each with the Kotlin file (its path
 * under engines/engine-vitro/src/main/java) that builds it, and every literal that file must hold for it to build
 * that key: the template and the key's own branch (`"temperature_up"`, `"on" to "off"`). locale-data.mjs copies them
 * with the literal ones, and `--check` fails when the file no longer holds one of them, so the list follows the code
 * key by key. Add one here when a key is built (`"ui.panel.x." + name`, `"ui.panel.x.$state"`), never by hand to the
 * string files.
 */
const CLIMATE = 'dev/glassworks/engine/vitro/cards/MoreInfoClimate.kt';
const LOCK = 'dev/glassworks/engine/vitro/cards/MoreInfoLock.kt';
const MEDIA = 'dev/glassworks/engine/vitro/cards/MoreInfoMedia.kt';
const LIGHTS = 'dev/glassworks/engine/vitro/model/LightPanel.kt';
// LightPanel's badge: `val (state, turn) = if (on) "on" to "off" else "off" to "on"`.
const ON = '"on" to "off"';
const OFF = '"off" to "on"';
export const BUILT_KEYS = [
  ...['light', 'fan', 'cover-shutter', 'cover-blind', 'cover-curtain', 'cover-shade', 'cover-awning',
    'cover-garage', 'cover-gate', 'cover-door', 'cover-window', 'cover-damper', 'switch']
    .flatMap((group) => ['on', 'off'].map((action) => ({
      key: `ui.card_features.area_controls.${group}.${action}`,
      source: 'dev/glassworks/engine/vitro/cards/AreaControls.kt',
      literals: ['"ui.card_features.area_controls." + "$key.$action"', `"${group}"`, `"${action}"`],
    }))),
  // data/panel.ts uses the panel's title as a key, with the title itself as fallback.
  ...['demo', 'apps', 'energy', 'calendar', 'states', 'map', 'logbook', 'history', 'todo', 'media_browser',
    'light', 'security', 'climate', 'home', 'maintenance'].map((title) => ({
    key: 'panel.' + title, source: 'dev/glassworks/engine/vitro/data/SidebarPanel.kt', literals: ['"panel.$title"'],
  })),
  // The climate control's − and + names: `"ui.components.climate-control." + when (handle) { … "temperature_up" … }`.
  ...['temperature', 'lower_temperature', 'upper_temperature'].flatMap((t) => ['down', 'up'].map((d) => ({
    key: `ui.components.climate-control.${t}_${d}`,
    source: CLIMATE,
    literals: ['"ui.components.climate-control." + when', `"${t}_${d}"`],
  }))),
  // The code prompt uses the service name. Lock and Unlock are also named by the buttons.
  { key: 'ui.card.lock.open', source: LOCK, literals: ['"ui.card.lock.$service"', 'call("open")'] },
  // more-info-media_player labels each icon button by its action or the label passed with its icon.
  ...[
    'repeat_set', 'media_previous_track', 'media_pause', 'media_play', 'media_stop', 'media_next_track', 'shuffle_set',
    'media_volume_down', 'media_volume_up', 'media_volume_mute', 'media_volume_unmute',
    'browse_media', 'join', 'source', 'sound_mode', 'turn_on', 'turn_off',
  ].map((label) => ({
    key: `ui.card.media_player.${label}`,
    source: MEDIA,
    literals: ['"ui.card.media_player.$label"', `"${label}"`],
  })),
  // A calendar event's recurrence in words: rrule.js's ids, each after `"ui.components.calendar.event.rrule."`.
  ...['every', 'years', 'year', 'months', 'month', 'weeks', 'week', 'weekdays', 'weekday', 'days', 'day', 'until', 'for', 'in', 'on',
    'on the', 'and', 'or', 'at', 'last', 'time', 'times'].map((id) => ({
    key: `ui.components.calendar.event.rrule.${id}`,
    source: 'dev/glassworks/engine/vitro/cards/CalendarRecurrence.kt',
    literals: ['"ui.components.calendar.event.rrule."', `"${id}"`],
  })),
  // A media player's row in an entities card: a player that's only on offers both.
  {
    key: 'ui.card.media_player.media_play_pause',
    source: 'dev/glassworks/engine/vitro/cards/MediaPlayerRow.kt',
    literals: ['"ui.card.media_player.$label"', '"media_play_pause"'],
  },
  // The Lights panel's area badge: `"ui.panel.lovelace.strategy.light.$state"` and `…turn_${turn}_area`.
  { key: 'ui.panel.lovelace.strategy.light.on', source: LIGHTS, literals: ['"ui.panel.lovelace.strategy.light.$state"', ON] },
  { key: 'ui.panel.lovelace.strategy.light.off', source: LIGHTS, literals: ['"ui.panel.lovelace.strategy.light.$state"', OFF] },
  { key: 'ui.panel.lovelace.strategy.light.turn_on_area', source: LIGHTS, literals: ['"ui.panel.lovelace.strategy.light.turn_${turn}_area"', OFF] },
  { key: 'ui.panel.lovelace.strategy.light.turn_off_area', source: LIGHTS, literals: ['"ui.panel.lovelace.strategy.light.turn_${turn}_area"', ON] },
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
