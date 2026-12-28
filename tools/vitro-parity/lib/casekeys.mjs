// What a corpus case may ask for, as the device run (device.mjs, DeviceParityRun.kt) knows it. A key nothing here reads
// would be drawn without it on both sides, and the two plain pictures would match (#4229): so it's an error, not a silence.
//
// Touches: nothing (pure functions over parsed corpus cases).

/** The keys the device run or its report acts on, each with the key it needs beside it ('' for none). */
const READ = {
  card: '', view_config: '', panel: '', fixture: '', dark: '', theme: '', theme_vars: '', resources: '', button_card_templates: '',
  frames: '', device_viewports: '', regions: '', masks: '', text_rows: '', route: '', islands: '', compare: '', ha: '', freeze_clock: '',
  device: '', device_reason: 'device', warmup_card: '', transition: '', before: '', storage: '', energy_compare: 'card',
  more_info: '', more_info_tab: 'more_info', more_info_handoff: 'more_info', more_info_light_color: 'more_info',
  more_info_clean_areas: 'more_info', more_info_camera_talk: 'more_info', more_info_camera_zoom: 'more_info_camera_talk',
  panel_action: 'panel', panel_search: 'panel_action', recorder: 'panel',
  zoom: '', dialog: '', chrome: '', toast: '', popup: '', card_tap: 'card', card_zoom: '', marquee_ms: 'card',
};

/** The keys that ask the device run for nothing, and why. */
export const NOT_DRAWN = {
  id: "the file's name",
  title: 'read by people only',
  generated: 'which generator wrote the case',
  branches: 'the source branches a sweep case covers',
  expect: 'a check of the capture from a real Home Assistant',
  span: "the host's section width: the device run draws every card at its own widths",
  panel_words: "the host compare's: Chromium writes these words otherwise, and here both sides are the panel's GeckoView and Vitro",
};

/** Throws for a key of case [c] that the device run doesn't know, or one it would leave out because of what's missing beside it. */
export function checkCaseKeys(c) {
  for (const key of Object.keys(c)) {
    if (key in NOT_DRAWN) continue;
    if (!(key in READ)) {
      throw new Error(`${c.id}: the device run doesn't know \`${key}\`, so it would draw the case without it on both sides: teach it the key, or say why it needn't (lib/casekeys.mjs)`);
    }
    const needs = READ[key];
    if (needs && !(needs in c)) throw new Error(`${c.id}: \`${key}\` does nothing in the device run without \`${needs}\``);
  }
  if (c.before && c.transition) throw new Error(`${c.id}: \`before\` and \`transition\` both say what changes`);
}

/** Mid-scroll marquee hold time (`marquee_ms`, positive ms, #4025), or null when held at start. */
export function marqueeMs(c) {
  const ms = c.marquee_ms ?? null;
  if (ms === null) return null;
  if (typeof ms !== 'number' || !Number.isInteger(ms) || ms <= 0) {
    throw new Error(`${c.id}: \`marquee_ms\` must be a positive integer (ms), not ${ms}`);
  }
  if (c.view_config || c.more_info || c.dialog || c.panel || c.chrome || c.toast || c.popup) {
    throw new Error(`${c.id}: \`marquee_ms\` is for a plain card case with nothing else opened`);
  }
  return ms;
}

/** What [c]'s energy period is compared with (`energy_compare`), checked as the host does (ParityModel.kt); null for nothing. */
export function energyCompare(c) {
  const mode = c.energy_compare ?? null;
  if (mode === null) return null;
  if (mode !== 'previous' && mode !== 'yoy') throw new Error(`${c.id}: \`energy_compare\` is previous or yoy, not ${mode}`);
  if (!String(c.card?.collection_key ?? '').startsWith('energy_')) throw new Error(`${c.id}: \`energy_compare\` is for a card with a \`collection_key\``);
  return mode;
}

/** The comparison a screen of [cases] asks each side for: `{mode, collections}`, or null. Its batch key keeps one mode to a screen. */
export function screenCompare(cases) {
  const mode = energyCompare(cases[0]);
  return mode && { mode, collections: [...new Set(cases.map((c) => c.card.collection_key))].sort() };
}

/** What HA's page has in `localStorage` for [c] (`storage`), checked; null for nothing. */
export function caseStorage(c) {
  const storage = c.storage ?? null;
  if (storage === null) return null;
  for (const [key, value] of Object.entries(storage)) {
    // The page drops every write of these (parity-extension/content.js), as the host capture does.
    if (key.startsWith('energy-devices-')) throw new Error(`${c.id}: \`storage\` can't hold ${key}: the run keeps the devices charts' own settings out`);
    if (key === 'gwCaseStorage') throw new Error(`${c.id}: \`storage\` can't hold ${key}: the run's own list of what to take away again (parity-extension/content.js)`);
    if (typeof value !== 'string') throw new Error(`${c.id}: \`storage\` holds text, as localStorage does: ${key}`);
  }
  return Object.keys(storage).length ? storage : null;
}

/**
 * [c] as the state change its `before` makes it: the screen draws those states first, then the fake pushes the fixture's. As
 * they are, both sides would only draw the last ones, and nothing would check that Vitro's card follows the change.
 */
export function beforeAsTransition(c) {
  if (!c.before) return c;
  const { before, ...rest } = c;
  const states = { ...(c.fixture?.states || {}) };
  const after = {};
  for (const [id, state] of Object.entries(before.states)) {
    after[id] = states[id] ?? null;
    if (state === null) delete states[id]; else states[id] = state;
  }
  return { ...rest, fixture: { ...c.fixture, states }, transition: { states: after } };
}
