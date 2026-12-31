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
  // The media page's layouts, and what it calls each class of media.
  ...['auto', 'grid', 'list'].map((layout) => ({
    key: 'ui.components.media-browser.' + layout, source: 'dev/glassworks/engine/vitro/panels/MediaPanelView.kt',
    literals: ['"ui.components.media-browser." + choice.key'],
  })),
  ...['album', 'app', 'artist', 'channel', 'composer', 'contributing_artist', 'directory', 'episode', 'game', 'genre',
    'image', 'movie', 'music', 'playlist', 'podcast', 'season', 'track', 'tv_show', 'url', 'video'].map((name) => ({
    key: 'ui.components.media-browser.class.' + name, source: 'dev/glassworks/engine/vitro/panels/MediaHeader.kt',
    literals: ['"ui.components.media-browser.class." + item.mediaClass'],
  })),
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
  { key: 'ui.card.lock.open', source: LOCK, literals: ['"ui.card.lock.$service"', 'call("open"'] },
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
  // The energy cards' words: `word("…")` after each card's own part of `ui.panel.lovelace.cards.energy.`.
  ...['solar', 'grid', 'gas', 'water', 'battery', 'low_carbon'].map((id) => ({
    key: `ui.panel.lovelace.cards.energy.energy_distribution.${id}`,
    source: 'dev/glassworks/engine/vitro/cards/EnergyDistributionCard.kt',
    literals: ['"ui.panel.lovelace.cards.energy.energy_distribution.$key"', `word("${id}")`],
  })),
  ...Object.entries({
    grid_neutrality_gauge: ['energy_dependency', 'color_explain', 'net_returned_grid', 'net_consumed_grid'],
    self_sufficiency_gauge: ['card_indicates_self_sufficiency_quota', 'self_sufficiency_quota', 'self_sufficiency_could_not_calc'],
    solar_consumed_gauge: ['card_indicates_solar_energy_used', 'card_indicates_solar_energy_used_charge_home_bat', 'self_consumed_solar_energy',
      'self_consumed_solar_could_not_calc', 'not_produced_solar_energy'],
    carbon_consumed_gauge: ['card_indicates_energy_used', 'low_carbon_energy_consumed', 'low_carbon_energy_not_calculated'],
  }).flatMap(([gauge, ids]) => ids.map((id) => ({
    key: `ui.panel.lovelace.cards.energy.${gauge}.${id}`,
    source: 'dev/glassworks/engine/vitro/cards/EnergyGaugeCards.kt',
    literals: ['"ui.panel.lovelace.cards.energy." + kind.words', `"${gauge}"`, `"${id}"`],
  }))),
  // The energy date picker's presets, by HA's keys, and the two energy cards' words after their own prefix.
  ...['today', 'yesterday', 'this_week', 'this_month', 'this_quarter', 'this_year', 'now-7d', 'now-30d', 'now-365d', 'now-12m'].map((id) => ({
    key: `ui.components.date-range-picker.ranges.${id}`,
    source: 'dev/glassworks/engine/vitro/cards/EnergyDateSelectionCard.kt',
    literals: ['"ui.components.date-range-picker.ranges." + it.key'],
  })),
  ...['previous', 'next', 'now', 'compare', 'combine_sources', 'download_data'].map((id) => ({
    key: `ui.panel.lovelace.components.energy_period_selector.${id}`,
    source: 'dev/glassworks/engine/vitro/cards/EnergyDateSelectionCard.kt',
    literals: ['"ui.panel.lovelace.components.energy_period_selector."', `"${id}"`],
  })),
  ...['info', 'compare_previous_year', 'compare_previous_period'].map((id) => ({
    key: `ui.panel.lovelace.cards.energy.energy_compare.${id}`,
    source: 'dev/glassworks/engine/vitro/cards/EnergyCompareCard.kt',
    literals: ['"ui.panel.lovelace.cards.energy.energy_compare."', `"${id}"`],
  })),
  // The energy charts' words, by each chart's own code after EnergyGraphCard's `"ui.panel.lovelace.cards.energy."`.
  ...Object.entries({
    'cards/EnergyGraphCard.kt': [
      ...['no_data', 'no_data_period', 'energy_usage_graph.total_usage', 'energy_usage_graph.total_consumed', 'energy_usage_graph.total_cost', 'energy_solar_graph.total_produced']
        .map((id) => [id, `"${id}"`]),
      ...['energy_gas_graph', 'energy_water_graph'].map((id) => [`${id}.total_consumed`, `"${id}.total_consumed"`]),
    ],
    'cards/EnergyChartWords.kt': [['energy_devices_detail_graph.other_devices', '"ui.panel.lovelace.cards.energy.energy_devices_detail_graph.other_devices"']],
    'energy/EnergyMeterGraph.kt': [
      ['energy_solar_graph.production', '"energy_solar_graph.production"'], ['energy_solar_graph.forecast', '"energy_solar_graph.forecast"'],
      ...['solar', 'gas', 'water'].map((id) => [`energy_distribution.${id}`, '"energy_distribution.${meter.type}"', `"${id}"`]),
    ],
    'energy/EnergyUsageGraph.kt': ['energy_distribution.grid', 'energy_distribution.battery', 'energy_sources_table.named_battery_charged', 'energy_sources_table.named_battery_discharged',
      'energy_usage_graph.named_grid_consumed', 'energy_usage_graph.named_grid_exported', 'energy_usage_graph.combined_from_grid', 'energy_usage_graph.consumed_solar',
      'energy_usage_graph.consumed_battery'].map((id) => [id, `"${id}"`]),
    'energy/EnergyDeviceGraphs.kt': [
      ['energy_devices_detail_graph.untracked', '"energy_devices_detail_graph.untracked"'],
      ...['untracked_consumption', 'over_reported_consumption'].map((id) => [`energy_devices_detail_graph.${id}`, '"energy_devices_detail_graph.$name"', `"${id}"`]),
    ],
    'cards/EnergyDevicesGraphCard.kt': [
      ['energy_devices_graph.untracked', '"energy_devices_graph.untracked"'],
      ...['change_chart_type', 'untracked_consumption', 'total_energy_usage', 'energy_usage', 'previous_energy_usage'].map((id) => [`energy_devices_graph.${id}`, '"ui.panel.lovelace.cards.energy.energy_devices_graph."', `"${id}"`]),
    ],
    'energy/EnergyPowerGraph.kt': [
      ['power_graph.usage', '"power_graph.usage"'], ...['solar', 'grid', 'battery'].map((id) => [`power_graph.${id}`, '"power_graph.${type.key}"', `"${id}"`]),
      ...['named_battery_discharged', 'named_battery_charged', 'named_grid_imported', 'named_grid_exported'].map((id) => [`energy_sources_table.${id}`, '"energy_sources_table.$key"', `"${id}"`]),
    ],
    'energy/EnergySourcesTable.kt': [
      ...['solar', 'gas', 'water'].map((id) => [`energy_sources_table.${id}_total`, '"energy_sources_table.$key"', '"${type}_total"', `"${id}"`]),
      ...['battery_total', 'grid_total', 'total_costs', 'named_battery_discharged', 'named_battery_charged', 'named_grid_imported', 'named_grid_exported']
        .map((id) => [`energy_sources_table.${id}`, '"energy_sources_table.$key"', `"${id}"`]),
      ...['battery', 'grid'].map((id) => [`energy_distribution.${id}`, '"energy_distribution.$type"', `"${id}"`]),
    ],
    'cards/EnergySourcesTableCard.kt': ['source', 'energy', 'previous_energy', 'cost', 'previous_cost']
      .map((id) => [`energy_sources_table.${id}`, '"ui.panel.lovelace.cards.energy.energy_sources_table.$key"', `"${id}"`]),
    'energy/EnergySankey.kt': [
      ...['battery', 'grid', 'solar'].map((id) => [`energy_distribution.${id}`, '"energy_distribution.$type"', `"${id}"`]),
      ...['named_battery_discharged', 'named_battery_charged', 'named_grid_imported', 'named_grid_exported'].map((id) => [`energy_sources_table.${id}`, '"energy_sources_table.$key"', `"${id}"`]),
      ...['other', 'untracked_consumption'].map((id) => [`energy_devices_detail_graph.${id}`, `"energy_devices_detail_graph.${id}"`]),
    ],
    'cards/EnergySankeyCard.kt': ['no_data', 'no_data_period', 'loading'].map((id) => [id, `"${id}"`]),
    'cards/EnergyGridBalanceCard.kt': ['title', 'imported', 'exported', 'net_import', 'net_export']
      .map((id) => [`grid_balance.${id}`, '"ui.panel.lovelace.cards.energy.grid_balance.$key"', `"${id}"`]),
  }).flatMap(([file, keys]) => keys.map(([id, ...literals]) => ({ key: `ui.panel.lovelace.cards.energy.${id}`, source: `dev/glassworks/engine/vitro/${file}`, literals }))),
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
