// How the device parity run (device.mjs) packs corpus cases into screens: many cards per screenshot, each card in a
// section of its own, so one app start and one settle draws a whole batch.
//
// Touches: nothing (pure functions over parsed corpus cases and their references).
//
// The device run is the visual judge, and it isn't tied to any panel: every screen is one canvas ([CANVAS]: one
// density, as tall as an API 29 emulator draws reliably), and every card is drawn at each of [WIDTHS]. A Sections
// view does the sizing, as HA's frontend and Vitro both lay it out: a theme pins its six columns to [GRID]
// (`--ha-view-sections-column-min-width` = max-width), and each width is a section of its own `column_span`, 1 to 4.
// Its card fills the section (`grid_options.columns: full`), so the card is that wide on both sides. Six columns
// fit this canvas. Vitro accepts wider views too, but a section still spans at most four columns here.
//
// The rules that keep a batch's cards from changing each other:
//   - One card per section: a case's four sections, three cases' at a time, fill whole rows of the six columns
//     ([sectionOrder]), and a section never stretches to its neighbours (HA's grid aligns sections to the top). A case
//     of another theme, color scheme, profile or user goes to another batch.
//   - A Bubble horizontal button stack fixes its bar to the viewport. Each width gets a separate screen
//     ([onlyWidth]) so that even a second copy of the same card cannot cover it.
//   - One fixture per batch: the cases' fixtures merged. A case joins a batch only when everything it shares with the
//     batch is identical (an entity in the same state, a device with the same name); otherwise the next batch.
//   - A screen holds at most [MAX_ISLANDS] island pages: Vitro draws each in its own GeckoView page, and hands a view
//     with more than its budget to HA's frontend. And at most [MAX_ISLAND_AREA] of them, by their size: the emulator
//     composites every island's surface in software, so a screen of twelve tall charts never finished drawing where
//     twelve small Mushroom cards drew in seconds. And at most [MAX_ISLAND_LOAD] of them, by the work of their cards: a
//     Bubble Card page takes the time of three others.
//   - A transition (`t-*`) shares a screen with transitions only, and an entity its change touches with no other case
//     on it: the screen draws every case's states before, then the fake pushes the changes of them all at once
//     ([batch.transition]), and each card is captured after its own. A static case would see the change too.
//   - A whole view (`view_config`) and a More Info case (`more_info`) are never packed: a view is its own screen, drawn
//     as written at the canvas's width, and a More Info case's screen draws its card at every width, then opens the
//     entity's More Info over it on both sides (HA's `ha-more-info-dialog`, Vitro's sheet), and compares the dialog
//     ([batch.more_info]). A case with its own stylesheets (`resources`) shares a screen only with cases of the same
//     ones (its batch key): the fake HA lists them as Lovelace resources for that screen, and both sides load them as
//     a panel does. One HA's frontend draws (route frontend) isn't run on the device.
import { cardTap, cardZoom } from './cardtap.mjs';
import { beforeAsTransition, caseStorage, energyCompare, marqueeMs } from './casekeys.mjs';
import { within } from './localestrings.mjs';
import { oracleStamp } from './args.mjs';

/**
 * The screen every batch is drawn on, in CSS px at [density] (`wm size`, `wm density`). The width holds [GRID]'s six
 * columns, their gaps and the view's padding (1068 px, and some slack); the height is the batch budget: 8100 px, as
 * tall as the emulator's GPU emulation draws a window (a 12000 px one came out black, a 6000 px one drew).
 */
export const CANVAS = { width: 1080, height: 5400, density: densityOf(process.env.DEVICE_DENSITY) };

/**
 * The run's density: 1.5, or DEVICE_DENSITY from 1 up to that (docs/ci.md, "The 1x draw"). The canvas keeps its CSS size,
 * so past 1.5 it's larger than the emulator's display.
 */
export function densityOf(v) {
  if (!v) return 1.5;
  if (!/^1(\.\d+)?$/.test(v) || +v > 1.5) throw new Error(`DEVICE_DENSITY ${v}: from 1 to 1.5`);
  return +v;
}

/**
 * Panel-agnostic viewport profiles for native panels, pickers and bottom sheets (#2122). They all share [CANVAS]'s
 * density and fit inside the emulator's 1620x8100 skin so switching viewports needs only `wm size`:
 *   - handset (360x780): <= 450 wide, a real phone (Glassworks Pocket), where HA's dialogs change their header and fill the screen;
 *   - small (320x640): Home's welcome moves its button below the message (#5447);
 *   - phone (480x1280): <= 500 wide, a small panel such as a 480 px NSPanel, for views whose styles change there (#3567);
 *   - narrow (720x1280): <= 870 wide, narrow panel layout and tall bottom sheets;
 *   - compact (960x480): > 870 wide and <= 500 tall, wide panel with bottom-sheet pickers and compact bottom sheets;
 *   - wide (1080x720): > 870 wide and > 500 tall, wide panel with popover pickers and centered dialogs.
 *   - phone-tall and wide-tall: the same widths for a whole scrolling panel, down to its last row.
 */
export const VIEWPORTS = {
  phone: { id: 'phone', width: 480, height: 1280, density: CANVAS.density },
  handset: { id: 'handset', width: 360, height: 780, density: CANVAS.density },
  small: { id: 'small', width: 320, height: 640, density: CANVAS.density },
  square: { id: 'square', width: 720, height: 720, density: CANVAS.density },
  narrow: { id: 'narrow', width: 720, height: 1280, density: CANVAS.density },
  compact: { id: 'compact', width: 960, height: 480, density: CANVAS.density },
  wide: { id: 'wide', width: 1080, height: 720, density: CANVAS.density },
  'phone-tall': { id: 'phone-tall', width: 480, height: 2400, density: CANVAS.density },
  'wide-tall': { id: 'wide-tall', width: 1080, height: 1600, density: CANVAS.density },
};

/**
 * The app's Zoom a case is drawn at (`zoom`, #4239), checked; 0 for automatic, as the run draws every other case. The
 * screen keeps its device pixels and its density, and both sides get the setting: the page is [canvasFor] CSS px wide.
 */
export function zoomOf(c) {
  const zoom = c.zoom ?? null;
  if (zoom === null) return 0;
  if (typeof zoom !== 'number' || !(zoom >= 0.5 && zoom <= 4) || c.frames?.length !== 0) {
    throw new Error(`${c.id}: \`zoom\` is a number from 0.5 to 4, with \`"frames": []\`: the host harness has no such setting`);
  }
  if (zoom > 1.5 && zoomTooFar(c)) throw new Error(`${c.id}: \`zoom\` above 1.5 needs a \`view_config\` or a \`panel\``);
  return zoom;
}

/** Whether [c]'s zoom leaves the card screens' six columns too little of the canvas's width: past the run's density they no longer fit. */
const zoomTooFar = (c) => c.zoom > CANVAS.density && !c.view_config && !c.panel;

/** The screen of [viewport] (null for [CANVAS]) at [zoom]: as many device pixels, of `zoom` to a CSS px. */
export function canvasFor(viewport, zoom = 0) {
  const base = viewport ? VIEWPORTS[viewport] : CANVAS;
  if (!zoom) return base;
  const scale = base.density / zoom;
  return { ...base, width: base.width * scale, height: base.height * scale, density: zoom };
}

const VIEWPORT_ORDER = [null, 'wide', 'compact', 'square', 'narrow', 'phone', 'handset', 'small', 'wide-tall', 'phone-tall'];

/**
 * Which viewport profiles [c] runs at on the device (#2122):
 *   - a panel case (`panel`): uses explicit profiles for the Sources filters, otherwise mapped from its frames and whether it opens a picker (`panel_action`: bottom sheet at
 *     `compact` and popover at `wide`; narrow panels at `narrow`);
 *   - a More Info case with `device_viewports`: those bottom-sheet viewports in addition to its centered `dialog` on [CANVAS];
 *   - any other case: [] (runs on [CANVAS]).
 */
/** The access token More Info's camera, and an image entity with a fixture picture, get: made up, and shaped like no real one (hard rule 2, secret scanners). */
export const PARITY_CAMERA_TOKEN = 'parity-fixture-token';

/**
 * [fixture] with the access token HA's MJPEG stream needs for More Info's camera [moreInfo]: HA's
 * computeMJPEGStreamUrl draws the stream only with one (frontend 20261125.1), and the fake camera endpoint takes any
 * ([PARITY_CAMERA_TOKEN]). A copy, so the case keeps its own fixture; snapshots (no More Info camera), STREAM
 * cameras, an unavailable camera (HA gives it none) and a camera with a token of its own are left alone. The device batches and the host capture both use it,
 * so both draw the same camera (#2938: the host refs stayed black at "Connecting" without it).
 *
 * An `image.*` entity with a picture under the harness's fixtures gets one too, on any case: HA's computeImageUrl
 * builds `/api/image_proxy/…?token=…` from it, and so does Vitro (#3637).
 */
export function withMjpegToken(moreInfo, fixture) {
  const needs = Object.entries(fixture?.states ?? {}).filter(([id, state]) => {
    // An unavailable entity's state has no state_attributes in HA, so it has no access_token either.
    if (!state || state.state === 'unavailable' || state.attributes?.access_token) return false;
    if (id.startsWith('image.')) return String(state.attributes?.entity_picture ?? '').startsWith('/local/vitro-harness-fixtures/');
    return id === moreInfo && id.startsWith('camera.') && !(state.attributes?.supported_features & 2);
  });
  if (!needs.length) return fixture;
  const tokened = needs.map(([id, state]) => [id, { ...state, attributes: { ...state.attributes, access_token: PARITY_CAMERA_TOKEN } }]);
  return { ...fixture, states: { ...fixture.states, ...Object.fromEntries(tokened) } };
}

/**
 * A reference's recorded [states] (`{s, a, …}` per entity) without the access token [withMjpegToken] gave More Info's
 * camera [moreInfo] or an image entity when the case was served: a reference records the case's own states, as its [fixture] has them,
 * not what the harness adds (a token in a committed reference is a private attribute, and a state out of step with
 * its fixture: #2948 review). Only the harness's own token is taken out ([PARITY_CAMERA_TOKEN]): one a transition
 * gives the camera is the case's. A copy when it takes one out; [states] as they are otherwise.
 */
export function withoutMjpegToken(states, moreInfo, fixture) {
  const served = withMjpegToken(moreInfo, fixture);
  if (served === fixture) return states;
  const given = Object.keys(served.states).filter((id) => served.states[id] !== fixture.states[id] && states?.[id]?.a?.access_token === PARITY_CAMERA_TOKEN);
  if (!given.length) return states;
  const out = { ...states };
  for (const id of given) {
    const a = { ...states[id].a };
    delete a.access_token;
    out[id] = { ...states[id], a };
  }
  return out;
}

export function caseViewports(c) {
  if (Array.isArray(c.device_viewports) && c.device_viewports.length) {
    for (const v of c.device_viewports) {
      if (!(v in VIEWPORTS)) throw new Error(`${c.id}: unknown device_viewport ${v}`);
    }
    return [...new Set(c.device_viewports)];
  }
  if (c.panel) {
    const frames = Array.isArray(c.frames) && c.frames.length ? c.frames : ['s1', 'tablet', 'mirror'];
    const out = [];
    if (frames.includes('mirror')) out.push('narrow');
    if (c.panel_action && frames.includes('s1')) out.push('compact');
    if (frames.includes('tablet') || (!c.panel_action && frames.includes('s1'))) out.push('wide');
    return out.length ? out : ['wide'];
  }
  return [];
}

/**
 * Groups a shard's batches by viewport ([VIEWPORT_ORDER]), preserving order within each group, so the emulator
 * changes `wm size` once per profile. The zoomed ones come last, by their zoom: GeckoView takes it as its
 * process starts, so each needs an app start of its own.
 */
export function sortByViewport(batches) {
  const rank = (b) => {
    const i = VIEWPORT_ORDER.indexOf(b.viewport ?? null);
    return i >= 0 ? i : VIEWPORT_ORDER.length;
  };
  return batches.map((b, idx) => ({ b, idx })).sort((a, b) => (a.b.zoom || 0) - (b.b.zoom || 0) || rank(a.b) - rank(b.b) || a.idx - b.idx).map((x) => x.b);
}

/** The Sections grid every card screen uses: six 150 px columns 24 px apart, so a section of span n is 174n − 24 px wide. */
export const GRID = { column: 150, gap: 24, columns: 6 };

/**
 * The card widths, CSS px, a section of span 1 to 4 each. Each sits in a different layout band of the cards that change
 * with their width, at least 20 px from every breakpoint in HA's frontend (2026.12) and the pinned community cards,
 * and each is wider than its section's own grid needs (a span-n section has 12n columns with 8 px gaps between):
 *   - 150: a half-width tile in HA's narrowest sections column (156). Under the 300 px where entity rows (fan, number,
 *     input_number) drop their state and the media control card goes narrow, under the energy period selector's 275,
 *     the weather forecast's 180 ("very very narrow") and the thermostat dial's 190 (its small size).
 *   - 324: a full card in HA's narrowest sections column (320): rows show their state, the weather is "narrow"
 *     (300–375), the media control card is under its 350.
 *   - 498: a full card in HA's default 500 px column, the width most cards have: every card's wide layout (past the
 *     weather's 375 and the energy selector's 425).
 *   - 672: a card two columns wide (a `column_span: 2` section); the calendar card's 870 px desktop toolbar stays out
 *     of reach, as on every panel but a desktop.
 */
export const WIDTHS = [
  { css: 150, span: 1 },
  { css: 324, span: 2 },
  { css: 498, span: 3 },
  { css: 672, span: 4 },
];

/**
 * The widths an island card is drawn at: the narrow layout and the width most cards have. An island draws the card with
 * the card's own code in a web page, so how its layout follows its width is the card's, not Vitro's: two widths judge
 * the island (its fonts, HA's variables, its size), and the run skips the other two for a quarter of its screens.
 */
export const ISLAND_WIDTHS = WIDTHS.filter((w) => w.css === 150 || w.css === 498);

/** Whether Vitro draws [c] in islands: an island card, or a native card holding one. */
export const inIslands = (c) => c.route === 'island' || !!c.islands;

/** The widths [c] is drawn at: [ISLAND_WIDTHS] for a case in islands, else all of [WIDTHS]. */
export const widthsOf = (c) => (inIslands(c) ? ISLAND_WIDTHS : WIDTHS);

/** The share of a screen's six columns [c]'s sections take: its rows, for the height a screen needs. */
export const rowsOf = (c) => widthsOf(c).reduce((n, w) => n + w.span, 0) / GRID.columns;

/** The width label of a card's key in reports (`w320/tile-light`), or `view` for a whole view drawn on the canvas. */
export const widthKey = (w) => (w == null ? 'view' : `w${typeof w === 'number' ? w : w.css}`);

/** The key of a More Info case's one comparison in reports (`dialog/more-info-light`): the dialog, at no card width. */
export const DIALOG_KEY = 'dialog';

/** The theme that pins the Sections grid to [GRID], as theme variables (HA's theme format: no leading `--`). */
export const GRID_VARS = {
  'ha-view-sections-column-min-width': `${GRID.column}px`,
  'ha-view-sections-column-max-width': `${GRID.column}px`,
  'ha-view-sections-column-gap': `${GRID.gap}px`,
};
export const GRID_THEME = 'Device parity grid';

/** The grid theme over [theme] (a case's own named theme, or none): its name and its variables. */
export function gridTheme(theme, themes = {}) {
  if (!theme) return { name: GRID_THEME, vars: { ...GRID_VARS } };
  return { name: `${theme} · ${GRID_THEME}`, vars: { ...(themes[theme] || {}), ...GRID_VARS } };
}

/** Where a case's own theme is named ([caseTheme]): the case's id follows. */
export const CASE_THEME_PREFIX = 'Parity case ';

/**
 * A card case's own theme (#3438): its `theme_vars` (HA's theme format: no leading `--`) over its named `theme`'s
 * variables, or over HA's default with none, as a theme named after the case. The fake HA serves it only while that
 * case is current (POST /vitro-parity/case `themes`), so the shared themes every reference is drawn with
 * (refs/shared.json) stay as they are and a themed case needs only its own capture. Vitro's host render adds the same
 * theme ([ParityCase.themesFor]), and the device run lists every case's in its home. A named theme with `modes` keeps
 * them, so a mode's own variable still wins over the case's, as in HA. Null for a case with no `theme_vars`; throws for
 * a case that isn't a card (a view, dashboard or panel picks its own theme).
 */
export function caseTheme(c, themes = {}) {
  const vars = c.theme_vars;
  if (vars == null) return null;
  if (typeof vars !== 'object' || Array.isArray(vars) || !Object.keys(vars).length) throw new Error(`${c.id}: \`theme_vars\` is an object of theme variables`);
  if (!c.card && !c.view_config) throw new Error(`${c.id}: \`theme_vars\` is for a card or view case; a dashboard or panel picks its own theme`);
  for (const [k, v] of Object.entries(vars)) {
    if (k.startsWith('--') || typeof v !== 'string') throw new Error(`${c.id}: theme variable ${k} is written as HA's themes write it: no leading --, a string value`);
  }
  const base = c.theme ?? c.view_config?.theme;
  return { name: `${CASE_THEME_PREFIX}${c.id}`, vars: { ...(base ? themes[base] || {} : {}), ...vars } };
}

/** The theme a card case's view names: its own ([caseTheme]), else its `theme`, else none. */
export const viewThemeOf = (c) => caseTheme(c)?.name ?? c.theme ?? null;

/** [themes] (`frontend/get_themes`' `themes`) with each of [cases]' own themes ([caseTheme]) added. */
export function withCaseThemes(cases, themes = {}) {
  const out = { ...themes };
  for (const c of cases) {
    const own = caseTheme(c, themes);
    if (own) {
      if (Object.hasOwn(themes, own.name)) {
        throw new Error(`${c.id}: case theme ${own.name} collides with a shared theme of the same name`);
      }
      out[own.name] = own.vars;
    }
  }
  return out;
}

/**
 * The cases' custom:button-card templates, as one dashboard's `button_card_templates`: button-card reads them at the top
 * of the dashboard, both where HA's references are captured (capture.mjs) and on the device (device.mjs). A dashboard
 * holds one template of a name, so a name two cases define differently throws.
 */
export function buttonCardTemplates(cases) {
  const templates = {};
  for (const c of cases.filter((x) => (x.card || x.view_config) && x.button_card_templates)) {
    for (const [name, t] of Object.entries(c.button_card_templates)) {
      if (name in templates && JSON.stringify(templates[name]) !== JSON.stringify(t)) {
        throw new Error(`${c.id}: button-card template ${name} is defined differently by another case; give it a name of its own`);
      }
      templates[name] = t;
    }
  }
  return templates;
}

/** HA's themes (`frontend/get_themes`' `themes`) with the grid theme over each of them added. */
export function withGridThemes(themes = {}) {
  const out = { ...themes, [GRID_THEME]: gridTheme(null).vars };
  for (const name of Object.keys(themes)) out[gridTheme(name, themes).name] = gridTheme(name, themes).vars;
  return out;
}

/**
 * [card] sized to fill a section of [span] columns: `grid_options.columns: full`, the rest of its grid options kept. A
 * card that sets its own column count keeps the same share of the section (a 3-column tile is a quarter of it).
 */
export function sizedCard(card, span) {
  const g = card.grid_options || {};
  const c = g.columns;
  const columns = typeof c === 'number' && c < 12 ? c * span : 'full';
  const scaled = {};
  for (const k of ['min_columns', 'max_columns']) if (typeof g[k] === 'number') scaled[k] = Math.min(g[k] * span, 12 * span);
  return { ...card, grid_options: { ...g, ...scaled, columns } };
}

/** Fixture keys that hold one value per entity id (merged key by key). */
const BY_ID = ['states', 'history', 'todo', 'timer_list', 'forecast', 'calendar', 'release_notes'];
/** Registry lists, merged by their id field. */
const LISTS = { entities: 'ei', devices: 'id', areas: 'area_id', floors: 'floor_id', users: 'id', persons: 'id' };

const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

/** Why [c] isn't drawn on the device (yet), or null when it is. */
export function skipReason(c) {
  if (c.route === 'frontend') return "HA's frontend draws it with Vitro on too: nothing to compare";
  if (c.compare === 'route') return 'compared by route only';
  // A view the host judges and the device can't yet: its whole-view ink and SSIM add up sub-pixel text offsets (#1687).
  if (c.device === false) return `judged on the host: ${c.device_reason}`;
  if (zoomTooFar(c)) return `its zoom of ${c.zoom} needs more than this run's ${CANVAS.density}x: the 1.5x run draws it`;
  return null;
}

/**
 * The language a screen's user profile sets (its `language` user data), as fakehome.user_data answers it: the batch
 * fixture's `user_data`, else the home's; null for a user with no profile or no language in it. The device run hands
 * it to GeckoView's page as the `selectedLanguage` HA itself stores after it applies a profile's language
 * (parity-extension/content.js): on Gecko, HA's number formats come from an Intl polyfill that only knows the
 * languages it has loaded, and a page that starts in English formats a German profile's first numbers in English, for
 * good (docs/research/vitro-device-parity.md, "The German numbers").
 */
export function profileLanguage(fixture, home) {
  for (const src of [fixture?.user_data, home?.user_data]) {
    if (src && typeof src === 'object' && Object.prototype.hasOwnProperty.call(src, 'language')) {
      const lang = src.language?.language;
      return typeof lang === 'string' && lang ? lang : null;
    }
  }
  return null;
}

/**
 * Whether the device run holds both sides' clocks still at the fake's instant for [c]: every case, unless it says
 * `"freeze_clock": false`. HA's page and Vitro's island pages get a `Date` that reads the instant from before their first
 * script, and Vitro's own cards read it from VitroClock (device.mjs, DeviceParityRun; Vitro writes it into its island
 * pages). Anything that shows the time then prints the same text on every draw: a clock's digits and seconds, a timer's time left, "5 minutes ago", a graph's time
 * axis and a playing media player's position (`media_position` plus the time since `media_position_updated_at`). Held
 * for clock and timer cases only, the media control cards and the home views kept moving between screenshots on both
 * sides; held for all, nothing that had held still before moved, and those did too (docs/research/vitro-device-parity.md,
 * "One held clock"). A case that says `false` gets a screen of its own kind, on the emulator's clock.
 */
export function holdsClock(c) {
  return c.freeze_clock !== false;
}

/**
 * A case's own stylesheets (`resources`: `type: css` files under the corpus's fixtures/ folder, lib/fixtures.mjs), as
 * the fake HA lists them in `lovelace/resources` for its screen; [] for none.
 */
export function caseResources(c) {
  return (c.resources || []).map((r) => ({ type: r.type, url: r.url }));
}

/** What must be equal for two cases to share a screen. */
export function batchKey(c) {
  if (c.panel) return `panel:${c.id}`;
  if (c.view_config) return `view:${c.id}`;
  // A More Info case's dialog or an action dialog (confirm / code entry) opens over its whole screen: a screen of its own.
  if (c.more_info) return `more-info:${c.id}`;
  if (c.dialog) return `dialog:${c.id}`;
  if (c.toast) return `toast:${c.id}`;
  // A Bubble pop-up covers its whole screen too.
  if (c.popup) return `popup:${c.id}`;
  // One finger, one touched card on the page.
  if (cardTap(c)) return `tap:${c.id}`;
  // A zoomed timeline is taller than the screen planned for it.
  if (cardZoom(c)) return `zoom:${c.id}`;
  const fx = c.fixture || {};
  return JSON.stringify({
    ...(zoomOf(c) ? { zoom: c.zoom } : {}),
    dark: c.dark !== false, theme: viewThemeOf(c),
    // A single page visits one warm-up view before entering this batch.
    ...(c.warmup_card ? { warmup_card: c.warmup_card } : {}),
    // Asked of the page's energy collections, and kept in its storage: every card on the screen would follow.
    ...(energyCompare(c) ? { energy_compare: c.energy_compare } : {}),
    ...(marqueeMs(c) ? { marquee_ms: marqueeMs(c) } : {}),
    ...(caseStorage(c) ? { storage: c.storage } : {}),
    user_data: fx.user_data ?? null, admin: fx.admin ?? null,
    ...(fx.components ? { components: fx.components } : {}),
    // The fake serves one HA release at a time (#2882, lib/fakerelease.mjs): a case of another has screens of its own.
    ...(c.ha ? { ha: c.ha } : {}),
    // All the cards on a screen run the same frontend modules.
    ...(fx.oracle_patch !== undefined ? { oraclePatch: fx.oracle_patch } : {}),
    // A stylesheet reaches every card on its page (a font it declares, a rule it sets): only cases with the same ones
    // share a screen.
    ...(c.resources?.length ? { resources: caseResources(c) } : {}),
    // A transition's screen pushes a change after its first draw: a static case must never be on it.
    ...(c.transition ? { transition: true } : {}),
    // HA's devices charts share their shape on a page: the ones after a donut alone would be donuts too.
    ...(donutAlone(c.card) ? { donut: true } : {}),
    // A case that keeps the emulator's running clock shares a screen only with others that do (holdsClock).
    ...(!holdsClock(c) ? { live_clock: true } : {}),
  });
}

/** A devices chart that is a donut from the start (`modes`), which HA writes for every other one of the page. */
const donutAlone = (card) => card?.type === 'energy-devices-graph' && Array.isArray(card.modes) && card.modes[0] === 'pie';

/**
 * Merges [fx] into [into] (a merged fixture), or returns false and leaves [into] alone when they disagree on
 * anything they share. `logbook` (a list of entries the cards filter) must be identical or absent on one side.
 */
export function mergeFixture(into, fx) {
  fx = fx || {};
  for (const k of Object.keys(fx)) {
    if (k === 'user_data' || k === 'admin') continue; // in the batch key
    if (BY_ID.includes(k)) {
      for (const [id, v] of Object.entries(fx[k] || {})) if (into[k] && id in into[k] && !same(into[k][id], v)) return false;
    } else if (k in LISTS) {
      const key = LISTS[k];
      const have = new Map((into[k] || []).map((e) => [e[key] ?? JSON.stringify(e), e]));
      for (const e of fx[k] || []) {
        const id = e[key] ?? JSON.stringify(e);
        if (have.has(id) && !same(have.get(id), e)) return false;
      }
    } else if (k in into && !same(into[k], fx[k])) {
      return false;
    }
  }
  for (const k of Object.keys(fx)) {
    if (BY_ID.includes(k)) into[k] = { ...(into[k] || {}), ...fx[k] };
    else if (k in LISTS) {
      const key = LISTS[k];
      const seen = new Set((into[k] || []).map((e) => e[key] ?? JSON.stringify(e)));
      into[k] = [...(into[k] || []), ...(fx[k] || []).filter((e) => !seen.has(e[key] ?? JSON.stringify(e)))];
    } else into[k] = fx[k];
  }
  return true;
}

/**
 * Keep the finalized screen's profile, defaults and ordering on a retry. A shared entity may
 * have been inserted first by a case in the other half, and glob filters follow state order.
 */
export function splitFixture(parent, cases) {
  const fixture = { ...parent };
  for (const [key, value] of Object.entries(parent)) {
    if (!BY_ID.includes(key) && !Array.isArray(value)) continue;
    const owners = cases.filter((c) => Object.hasOwn(c.fixture || {}, key));
    if (!owners.length) {
      delete fixture[key];
    } else if (BY_ID.includes(key)) {
      const ids = new Set(owners.flatMap((c) => Object.keys(c.fixture[key] || {})));
      fixture[key] = Object.fromEntries(Object.entries(value).filter(([id]) => ids.has(id)));
    } else if (key in LISTS) {
      const id = (row) => row[LISTS[key]] ?? JSON.stringify(row);
      const ids = new Set(owners.flatMap((c) => (c.fixture[key] || []).map(id)));
      fixture[key] = value.filter((row) => ids.has(id(row)));
    }
    // Other lists (including logbook) are identical across all owners by mergeFixture.
  }
  return fixture;
}

/**
 * How many community cards (`custom:`) a case draws, nested ones included.
 */
export function customCards(c) {
  return (JSON.stringify(c.card || c.view_config || {}).match(/"type":\s*"custom:/g) || []).length;
}

/**
 * How many island pages a case costs on one screen: its community cards when Vitro draws it in islands (`route:
 * island`, or `islands` for a native card holding one), once per width it's drawn at. Native ports of community cards
 * (Mushroom, Bubble Card) cost nothing extra.
 */
export function islandCards(c, onlyWidth) {
  if (!inIslands(c)) return 0;
  return Math.max(1, customCards(c)) * (c.view_config || onlyWidth ? 1 : widthsOf(c).length);
}

/**
 * The entity ids [c]'s card names that its own fixture doesn't have (a case about a missing entity), among [domains]
 * (the domains any fixture has, so a file name or an icon isn't taken for an entity).
 */
export function absentEntities(c, domains) {
  const own = new Set(Object.keys(c.fixture?.states || {}));
  const ids = JSON.stringify(c.card || c.view_config || {}).match(/"([a-z_]+\.[a-z0-9_]+)"/g) || [];
  return new Set(ids.map((q) => q.slice(1, -1)).filter((id) => domains.has(id.split('.')[0]) && !own.has(id)));
}

/**
 * The most island pages a screen holds: Vitro's own budget for a view on a device with 2 GiB or more
 * (`IslandBudget.LARGE`, which the emulator's 4 GB gets). A view with more goes whole to HA's frontend, and the run
 * would then split the screen in halves until each card is alone: a dozen redraws for one screen.
 */
export const MAX_ISLANDS = 12;

/**
 * The most island surface a screen holds, in CSS px² ([islandArea] of its cases, summed). CI's emulator draws every
 * GeckoView surface in software (`-gpu swangle_indirect`), and what an island screen costs it goes with those surfaces'
 * pixels, not their count: twelve apexcharts islands (6 cases at 150 and 498 px, about 1.96 million CSS px² planned, 3.2
 * million device px drawn) never all drew within the 57 s island wait on any run from 2026-12-03 to 12-05, and four
 * (1.9 million px drawn) took 55 s, while every island screen of 1.26 million px drawn or less drew within 25 s
 * (docs/research/vitro-device-parity.md, "A screen of twelve chart islands"). Planned heights run about a third over
 * what the device draws. 450,000 is provisional (#1721): two mini-media-player screens planned at 583,200 and 585,144
 * (ten and twelve islands, 1.12 and 1.06 million device px drawn) starved the window's buffer queue on two of the
 * three runs read (13 and 9 dequeue timeouts, the window's surface lost as often) and no island page settled within
 * the wait. Their islands were also flipping between two layouts (an overflow answer applied before its viewport,
 * addressed in island-overflow.js but not yet shown on a device), which by itself kept the third run's screen from
 * settling with no starvation: that may have been most of the load. The heaviest screens that drew in time were
 * planned at 455,000 with twelve islands (18 s) and 598,752 with four chart islands; 450,000 splits both screens and
 * costs six more over the corpus. Raise it again if the mini-media-player screens settle at 600,000 with the layout
 * fix.
 */
export const MAX_ISLAND_AREA = 450_000;

/**
 * The most island work a screen holds ([islandLoad] of its cases, summed), counted in ordinary island pages. What a page
 * costs CI's emulator depends on the card in it (#3564): each page runs its card's whole script, and Bubble Card's and
 * mini-media-player's are the work of three others. Over 538 island screens of six CI runs (2026-12-22, wait until every
 * page had drawn, of the 57 s there are): twelve Mushroom pages took 8 s, while eight Bubble pages took 52 s and twelve
 * 33 s, up to 58 with the CPU stalled for up to 83% of it, out of time on 7 of 26 screens, and six to eight
 * mini-media-player pages took up to 51 s. Four of either never took over 16 s: that's what 12 leaves them.
 */
export const MAX_ISLAND_LOAD = 12;

/** The cards whose island page is the work of several ordinary ones ([MAX_ISLAND_LOAD]). */
const HEAVY_PAGES = { 'custom:bubble-card': 3, 'custom:mini-media-player': 3 };

/** The island work of [c], in ordinary pages: [islandCards], each by its card. */
export function islandLoad(c, onlyWidth) {
  const pages = islandCards(c, onlyWidth);
  const types = [...JSON.stringify(c.card || c.view_config || {}).matchAll(/"type":\s*"(custom:[^"]+)"/g)].map((m) => m[1]);
  // A page holds one community card, those inside it included in the count: the average of what's there.
  return types.length ? pages * types.reduce((n, type) => n + (HEAVY_PAGES[type] ?? 1), 0) / types.length : pages;
}

/**
 * How much island surface case [c] puts on a screen, in CSS px²: for a case Vitro draws in islands ([inIslands]), its
 * card at each width it's drawn at ([widthsOf]), [cardHeight] tall (the planned height of its card, the same at every
 * width: an estimate, as the screen's height is); 0 for a native case. A whole view is a screen of its own whatever
 * its size, so its islands are counted at the canvas's width.
 */
export function islandArea(c, cardHeight, onlyWidth) {
  if (!inIslands(c) || !(cardHeight > 0)) return 0;
  if (c.view_config) return CANVAS.width * cardHeight;
  if (onlyWidth) return onlyWidth.css * cardHeight;
  return widthsOf(c).reduce((a, w) => a + w.css * cardHeight, 0);
}

/**
 * [cases] with each transition case's changed entities its own: the second and later transitions of an entity get it
 * under another id (`light.desk_tr2`), renamed wherever the case names it (its card, its fixture, its change). A screen
 * can hold one change of an entity, and most transitions change the same few (one light, in 134 of them): without
 * this, each would take a screen of its own. Both engines draw the renamed entity, so what they're compared on is the
 * same; only a text that shows the id itself (HA's "Entity not found" warning) reads the new one. `aliases` records it.
 * A case with `before` is a transition here ([beforeAsTransition]).
 */
export function aliasTransitions(cases) {
  const seen = new Map();
  return cases.map(beforeAsTransition).map((c) => {
    if (!c.transition) return c;
    const rename = {};
    for (const id of Object.keys(c.transition.states || {}).sort()) {
      const n = (seen.get(id) || 0) + 1;
      seen.set(id, n);
      if (n > 1) rename[id] = `${id}_tr${n}`;
    }
    if (!Object.keys(rename).length) return c;
    let text = JSON.stringify({ card: c.card, view_config: c.view_config, fixture: c.fixture, transition: c.transition });
    for (const [from, to] of Object.entries(rename)) {
      // The whole id only: not a longer one it starts (`light.desk_lamp`), nor a file name (`light.desk.png`).
      text = text.replace(new RegExp(`(?<![\\w.])${from.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}(?![\\w.])`, 'g'), to);
    }
    return { ...c, ...JSON.parse(text), aliases: rename };
  });
}

/** The entity ids a transition case's change touches (`transition.states`: a new state, or null for one removed). */
export const changedEntities = (c) => new Set(Object.keys(c.transition?.states || {}));

// Bubble fixes this bar to the viewport, even inside another card. Its buttons and background gradient
// can cover unrelated cards on HA's page, while Vitro clips the island to its own bounds (#3314).
function hasFixedOverlay(config) {
  if (!config || typeof config !== 'object') return false;
  if (config.type === 'custom:bubble-card' && config.card_type === 'horizontal-buttons-stack') return true;
  return Object.values(config).some(hasFixedOverlay);
}

/**
 * Stable packing group for a batchable case: its card type (`tile`, `custom:mushroom-light-card`, etc.), so adding,
 * editing, or removing a case only repacks screens of that card type instead of cascading across unrelated screens.
 */
export function batchGroup(c) {
  return c.card?.type || (c.transition ? 'transition' : 'other');
}

/**
 * The batches: [{id, key, cases: [id], fixture, view, height, transition?, live_clock?}], in a stable order (`live_clock`:
 * this screen's clocks run, where every other screen's stand at the fake's instant, [holdsClock]). A transition batch's
 * `transition` is its cases' changes merged, entity id to its new state (null: removed), for the run to push after
 * the screen drew its states before. [heightOf](case) is the CSS height
 * of the case's row (its tallest width), [budget] the screen's CSS height, [maxCards] the most cases on one screen,
 * [maxIslands] the most island pages ([islandCards]), [maxIslandLoad] the most island work ([islandLoad]) and [maxIslandArea] the most island surface ([islandAreaOf]: by
 * default [islandArea] with the card's height read back from its row's, [heightOf] over [rowsOf]). A case taller than
 * the budget, or with more island work or surface than its budget, gets a screen of its own.
 */
export function planBatches(cases, {
  heightOf, budget = CANVAS.height, maxCards = 60, maxIslands = MAX_ISLANDS, maxIslandLoad = MAX_ISLAND_LOAD, maxIslandArea = MAX_ISLAND_AREA,
  islandAreaOf = (c) => islandArea(c, heightOf(c) / rowsOf(c)), gap = 24, prefix = 'b', groupBy = batchGroup,
}) {
  // A limit that isn't a number would compare false with everything and let every case through.
  for (const [k, v] of Object.entries({ budget, maxCards, maxIslands, maxIslandLoad, maxIslandArea })) {
    if (!(v > 0)) throw new Error(`planBatches: ${k} ${v} isn't a number above 0`);
  }
  const open = []; // {key, cases, fixture, height, islands, load, area, absent, transition, changed}
  const out = [];
  const domains = new Set(cases.flatMap((c) => Object.keys(c.fixture?.states || {}).map((id) => id.split('.')[0])));
  const sorted = [...cases].sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
  for (const c of sorted) {
    const key = batchKey(c);
    const group = groupBy ? groupBy(c) : '';
    const h = heightOf(c) + gap;
    const area = islandAreaOf(c);
    const load = islandLoad(c);
    if (c.panel) {
      for (const vp of caseViewports(c)) {
        out.push({ key: `${key}:${vp}`, cases: [c], fixture: mergeIn({}, c.fixture), height: VIEWPORTS[vp].height, islands: 0, area: 0,
          transition: c.transition ? { ...c.transition.states } : null, viewport: vp });
      }
      continue;
    }
    if (c.chrome) {
      const vps = caseViewports(c);
      for (const vp of (vps.length ? vps : ['wide'])) {
        out.push({ key: `${key}:${vp}`, cases: [c], fixture: mergeIn({}, c.fixture), height: VIEWPORTS[vp].height, islands: islandCards(c), area, transition: null, viewport: vp });
      }
      continue;
    }
    if (c.toast || c.popup) {
      const vps = caseViewports(c);
      for (const vp of (vps.length ? vps : ['wide'])) {
        out.push({ key: `${key}:${vp}`, cases: [c], fixture: mergeIn({}, c.fixture), height: VIEWPORTS[vp].height, islands: islandCards(c), area, transition: null, viewport: vp });
      }
      continue;
    }
    // These widths would otherwise be sections of the same viewport. A fixed bar would
    // cover its own siblings, and a touch on one ends the one before it. A view or dialog has a single comparison of its own.
    if (!c.view_config && !c.more_info && !c.dialog && (hasFixedOverlay(c.card) || cardTap(c) || cardZoom(c))) {
      for (const onlyWidth of widthsOf(c)) {
        out.push({ key, cases: [c], fixture: mergeIn({}, c.fixture), height: h, onlyWidth,
          transition: c.transition ? { ...c.transition.states } : null });
      }
      continue;
    }
    // A fixed grid slot can be shorter than the chart and its header. Keep its two widths side by side
    // on their own screen so the chart cannot paint through a transparent island in the next row (#2704).
    const spillsDown = inIslands(c) && c.card?.type === 'custom:apexcharts-card' && c.card.grid_options?.rows > 0;
    if (c.view_config || c.more_info || c.dialog || spillsDown || needsClearSides(c).length) {
      out.push({ key, cases: [c], fixture: mergeIn({}, c.fixture), height: h, islands: islandCards(c), area, transition: c.transition ? { ...c.transition.states } : null, viewport: null });
      for (const vp of caseViewports(c)) {
        out.push({ key: `${key}:${vp}`, cases: [c], fixture: mergeIn({}, c.fixture), height: VIEWPORTS[vp].height, islands: islandCards(c), area, transition: c.transition ? { ...c.transition.states } : null, viewport: vp });
      }
      continue;
    }
    let placed = false;
    for (const b of open) {
      if (b.key !== key || b.group !== group || b.cases.length >= maxCards || (b.height + h > budget && b.cases.length)) continue;
      if (b.islands + islandCards(c) > maxIslands && b.cases.length) continue;
      if (load > 0 && b.load + load > maxIslandLoad && b.cases.length) continue;
      if (area > 0 && b.area + area > maxIslandArea && b.cases.length) continue;
      // A case that leaves an entity out must not find it in another case's fixture, either way round.
      const absent = absentEntities(c, domains);
      if ([...absent].some((id) => id in (b.fixture.states || {})) || Object.keys(c.fixture?.states || {}).some((id) => b.absent.has(id))) continue;
      // A transition changes its entities for every card on the screen: one it changes is no other case's, either way
      // round (in a fixture, left out, or changed by another case).
      const changed = changedEntities(c);
      const own = new Set([...Object.keys(c.fixture?.states || {}), ...absent, ...changed]);
      if ([...changed].some((id) => id in (b.fixture.states || {}) || b.absent.has(id) || b.changed.has(id)) || [...b.changed].some((id) => own.has(id))) continue;
      const trial = structuredClone(b.fixture);
      if (!mergeFixture(trial, c.fixture)) continue;
      b.fixture = trial;
      if (c.transition) b.transition = { ...(b.transition || {}), ...c.transition.states };
      for (const id of changed) b.changed.add(id);
      b.cases.push(c);
      b.height += h;
      b.islands += islandCards(c);
      b.load += load;
      b.area += area;
      for (const id of absentEntities(c, domains)) b.absent.add(id);
      placed = true;
      break;
    }
    if (!placed) {
      const b = { key, group, cases: [c], fixture: mergeIn({}, c.fixture), height: h, islands: islandCards(c), load, area, absent: absentEntities(c, domains),
        transition: c.transition ? { ...c.transition.states } : null, changed: changedEntities(c) };
      open.push(b);
      out.push(b);
    }
  }
  // Each batch's fixture keeps the profile and user its key holds.
  return out.map((b, i) => {
    const first = b.cases[0];
    const fx = b.fixture;
    // HA's computeMJPEGStreamUrl needs an access_token (withMjpegToken; the host capture uses it too).
    const tokened = withMjpegToken(first.more_info, fx);
    if (tokened !== fx) fx.states = tokened.states;
    if (first.fixture && 'user_data' in first.fixture) fx.user_data = first.fixture.user_data;
    if (first.fixture && 'admin' in first.fixture) fx.admin = first.fixture.admin;
    const id = `${prefix}${String(i).padStart(3, '0')}`;
    const vp = b.viewport || null;
    const zoom = zoomOf(first);
    const chromeDashboard = first.chrome && !first.panel ? {
      title: first.chrome.title || 'Home Assistant',
      ...(first.button_card_templates ? { button_card_templates: first.button_card_templates } : {}),
      views: (Array.isArray(first.chrome.views) && first.chrome.views.length ? first.chrome.views : [first.view_config])
        .map((v, idx) => ({ ...v, path: idx === 0 ? id : (v.path || `${id}-${idx}`) })),
    } : null;
    return { id, key: b.key, cases: b.cases.map((c) => c.id), fixture: fx,
      view: batchView(id, b.cases, b.onlyWidth), ...(b.onlyWidth ? { onlyWidth: b.onlyWidth } : {}),
      height: b.height, ...(b.transition ? { transition: b.transition } : {}),
      ...(!holdsClock(first) ? { live_clock: true } : {}), ...(vp ? { viewport: vp } : {}),
      ...(vp || zoom ? { canvas: canvasFor(vp, zoom) } : {}), ...(zoom ? { zoom } : {}),
      ...(chromeDashboard ? { chrome_dashboard: chromeDashboard } : {}), ...screenExtras(first) };
  });
}

/** A panel is one slot on both draws. Cards count each width and a whole view supplies its own count. */
export function batchSlots(batch, first, slots, slotsBefore) {
  const widths = batch.onlyWidth ? 1 : WIDTHS.length;
  const count = (read) => first.view_config ? -1 : batch.cases.filter((id) => read(id) > 0).length * widths;
  const expectSlots = first.panel || first.chrome || first.toast || first.popup ? 1 : count(slots);
  const expectBefore = batch.transition ? (first.panel ? 1 : count(slotsBefore)) : null;
  return { expectSlots, expectBefore };
}

/**
 * What a screen takes from its first case beyond its fixture (the batch key makes it every case's): its stylesheets
 * (`resources`, which the fake lists as Lovelace resources while it draws) and a More Info case's entity (`more_info`,
 * whose dialog the run opens once the cards have drawn), with the light group's color mode, the vacuum's area picks
 * (`more_info_clean_areas`, #1907) or the camera's Talk state (`more_info_camera_talk`, #2880). `popup`: the `#hash` of a
 * pop-up card on the view (Bubble Card's), which the run follows as a link once the cards have drawn (#3362).
 */
export function screenExtras(c) {
  // The host's page plays no stream in Vitro, so there's no picture to zoom there.
  if (c.more_info_camera_zoom != null && (c.more_info_camera_zoom !== true || !c.more_info_camera_talk || c.frames?.length !== 0)) {
    throw new Error(`more_info_camera_zoom is true or nothing, with more_info_camera_talk and \`"frames": []\` (${c.more_info})`);
  }
  if (c.more_info && c.more_info_handoff === true) {
    const subview = c.more_info_tab ? 'more_info_tab'
      : Array.isArray(c.more_info_clean_areas) ? 'more_info_clean_areas'
      : c.more_info_light_color ? 'more_info_light_color'
      : c.more_info_camera_talk ? 'more_info_camera_talk' : null;
    if (subview) throw new Error(`more_info_handoff cannot be combined with ${subview} on ${c.more_info}`);
  }
  return {
    ...(c.resources?.length ? { resources: caseResources(c) } : {}),
    ...(c.more_info ? { more_info: c.more_info } : {}),
    ...(c.more_info && c.more_info_handoff === true ? { more_info_handoff: true } : {}),
    ...(c.more_info && c.more_info_tab ? { more_info_tab: c.more_info_tab } : {}),
    ...(c.dialog ? { dialog: c.dialog } : {}),
    ...(c.more_info && c.more_info_light_color ? { more_info_light_color: true } : {}),
    ...(c.more_info && Array.isArray(c.more_info_clean_areas) ? { more_info_clean_areas: c.more_info_clean_areas } : {}),
    ...(c.more_info && c.more_info_camera_talk ? { more_info_camera_talk: c.more_info_camera_talk } : {}),
    // The camera's picture zoomed, with its player's controls up (#2424).
    ...(c.more_info_camera_zoom ? { more_info_camera_zoom: true } : {}),
    // A two-way camera (its fixture's `camera_capabilities`, #2880): Vitro gets a player that can talk, step or not.
    ...(c.more_info && Object.values(c.fixture?.camera_capabilities || {}).some((cap) => cap?.two_way_audio === true) ? { camera_can_talk: true } : {}),
    ...(c.panel ? { panel: c.panel } : {}),
    ...(c.panel && c.panel_action ? { panel_action: c.panel_action } : {}),
    ...(c.panel && c.panel_search ? { panel_search: c.panel_search } : {}),
    ...(c.panel && c.recorder ? { recorder: c.recorder } : {}),
    ...(c.chrome ? { chrome: c.chrome } : {}),
    ...(c.toast ? { toast: c.toast } : {}),
    ...(c.popup ? { popup: c.popup } : {}),
    ...(cardTap(c) ? { card_tap: c.card_tap } : {}),
    ...(cardZoom(c) ? { card_zoom: true } : {}),
    // What the cards' energy period is compared with, once they have drawn (#4229), and what HA's page has kept before it loads.
    ...(energyCompare(c) ? { energy_compare: c.energy_compare } : {}),
    ...(marqueeMs(c) ? { marquee_ms: marqueeMs(c) } : {}),
    ...(caseStorage(c) ? { storage: c.storage } : {}),
    ...(Array.isArray(c.regions) && c.regions.length ? { regions: c.regions } : {}),
  };
}

/** A frontend fix belongs to the reference only. Vitro's own islands and hand-offs run stock HA. */
export function fixtureForEngine(batch, engine) {
  if (engine === 'web' || batch.fixture?.oracle_patch === undefined) return batch.fixture;
  const stock = { ...batch.fixture };
  delete stock.oracle_patch;
  return stock;
}

/**
 * The per-screen `batch.json` manifest written by `device.mjs` and read by `DeviceParityReportTest` (#2122, #2211).
 * Persists the same screen markers (`viewport`, `more_info`, `panel`, `chrome`, `resources`, `redrawn`, `load`, `adb`)
 * the driver sent to the renderers so the report never loses them.
 */
export function batchManifest(batch, cases, { adb = null } = {}) {
  return {
    id: batch.id,
    cases: batch.cases,
    ...oracleStamp(batch.fixture?.oracle_patch, batch.oraclePatchSha256),
    sections: batchSections(cases, batch.onlyWidth),
    view: batch.view,
    canvas: batch.canvas || CANVAS,
    ...(batch.viewport ? { viewport: batch.viewport } : {}),
    ...(batch.zoom ? { zoom: batch.zoom } : {}),
    ...(batch.more_info ? { more_info: batch.more_info } : {}),
    ...(batch.more_info_tab ? { more_info_tab: batch.more_info_tab } : {}),
    ...(batch.dialog ? { dialog: batch.dialog } : {}),
    ...(batch.panel ? { panel: batch.panel } : {}),
    ...(batch.panel_action ? { panel_action: batch.panel_action } : {}),
    ...(batch.chrome ? { chrome: batch.chrome } : {}),
    ...(batch.toast ? { toast: batch.toast } : {}),
    ...(batch.popup ? { popup: batch.popup } : {}),
    ...(batch.card_tap ? { card_tap: batch.card_tap } : {}),
    ...(batch.card_zoom ? { card_zoom: true } : {}),
    ...(batch.energy_compare ? { energy_compare: batch.energy_compare } : {}),
    ...(batch.marquee_ms ? { marquee_ms: batch.marquee_ms } : {}),
    ...(batch.storage ? { storage: batch.storage } : {}),
    ...(batch.resources ? { resources: batch.resources } : {}),
    ...(batch.redrawn ? { redrawn: batch.redrawn } : {}),
    ...(batch.loads !== undefined ? { load: batch.loads } : {}),
    ...(adb ? { adb } : {}),
  };
}

/**
 * Resolves a batch's `batch.json` manifest path under [out], refusing any batch id that escapes [out]
 * (delegating the lexical boundary check to [within] from `lib/localestrings.mjs`).
 */
export function batchManifestPath(out, batchId) {
  if (typeof batchId !== 'string' || !batchId || /[\\/]/.test(batchId) || batchId === '.' || batchId === '..') {
    throw new Error(`invalid batch id: ${batchId}`);
  }
  return within(out, `${batchId}/batch.json`);
}

function mergeIn(into, fx) {
  mergeFixture(into, fx);
  return into;
}

/** The default number of columns in a screen's Sections view (`max_columns`). */
export const ROW_COLUMNS = GRID.columns;

/**
 * A column layout centers its minimum column width (300 px by default) even in a narrower slot.
 * Once the overhang exceeds the section gap, either neighbour can end up under it (#2707).
 * Island pages clip at their left edge. Grid layouts have their own right-spill rule below.
 */
function needsClearSides(c) {
  const card = c.card;
  if (inIslands(c) || card?.type !== 'custom:layout-card') return [];
  if (['grid', 'grid-layout', 'custom:grid-layout'].includes(card.layout_type)) return [];
  const width = Number(card.layout?.width);
  const column = width > 0 ? width : 300;
  return widthsOf(c).filter((w) => w.css + 2 * GRID.gap < column);
}

/**
 * Whether [c]'s section at [width] paints past its right edge, onto the section after it in its row:
 * - at 150 and 324 px, a layout-card grid (`custom:grid-layout`) of two or more cards lays its later columns out at
 *   their min-content width, wider than the section, on both sides (HA's page and Vitro): two tiles with long names run
 *   up to 120 px past 324 px. With a `mediaquery`, which can ask for more columns, past 498 px too. A neighbour there was
 *   scored with that spill in it, and past half its crop not at all (DeviceParityReportTest, NeighbourSpill; #1481,
 *   #1597).
 * - at 150 px, a mini-media-player with a text-to-speech row (`tts`) keeps its field and "Send" button on one line,
 *   which ends almost 100 px past the section on both sides. It covered over half of the card after it.
 * - at 150 px, a Bubble Card separator (`card_type: "separator"`) with two or more `sub_button` items lays its icon,
 *   title and sub-buttons on one non-wrapping row that spills onto the next section; when that neighbour is a
 *   transparent island (`x-census-button-card-js-custom-field-html`), HA shows the spill through it while Vitro's
 *   later island surface cannot replay an earlier island (`IslandSpill.hasSurface`).
 * - at 150 and 324 px, a tile's timer presets as buttons (`timer-presets`) stand on one line, and a timer has as many as
 *   Home Assistant offers: nine of them ran onto the card after them, which then wasn't judged.
 */
export function spillsRight(c, width) {
  const [narrow, single, full] = WIDTHS.map((w) => w.css);
  if (width > full) return false;
  let spills = false;
  const walk = (o) => {
    if (Array.isArray(o)) o.forEach(walk);
    else if (o && typeof o === 'object') {
      if (o.type === 'custom:layout-card' && o.layout_type === 'custom:grid-layout' && Array.isArray(o.cards) && o.cards.length >= 2 && (width <= single || o.layout?.mediaquery)) spills = true;
      if (width === narrow && o.type === 'custom:mini-media-player' && o.tts) spills = true;
      if (width === narrow && o.type === 'custom:bubble-card' && o.card_type === 'separator' && Array.isArray(o.sub_button) && o.sub_button.length >= 2) spills = true;
      if (width === narrow && o.type === 'custom:horizon-card' && o.language) spills = true;
      if (width <= single && o.type === 'timer-presets' && o.style !== 'dropdown') spills = true;
      Object.values(o).forEach(walk);
    }
  };
  walk(c.card);
  return spills;
}

/**
 * The rows HA and Vitro lay [order] (sections of one row each, [{span}]) out in: CSS's sparse auto-placement, a
 * section after the one before it when it fits there, else at the next row's start, never back in an earlier row's
 * gap (HA's sections view, Vitro's HaGridLayout).
 */
export function flowRows(order, columns = GRID.columns) {
  const rows = [];
  let row = null;
  for (const s of order) {
    if (row && row.used + s.span <= columns) { row.items.push(s); row.used += s.span; } else { row = { used: s.span, items: [s] }; rows.push(row); }
  }
  return rows;
}

/** [items] in rows of six columns: first fit, widest first. A row it closes has no room for any section after it. */
function firstFit(items) {
  const rows = [];
  for (const it of [...items].sort((a, b) => b.span - a.span)) {
    const row = rows.find((r) => r.used + it.span <= GRID.columns);
    if (row) { row.items.push(it); row.used += it.span; } else rows.push({ used: it.span, items: [it] });
  }
  return rows;
}

/**
 * Takes out of [pool] the sections that fill [room] columns: exactly when the pool allows (a row it fills has no room
 * for the next section, so it ends where it should), else as many as fit; of fills as wide, the one with the widest
 * sections (a four-column section pairs with the fewest others, so it goes while it can). Widest first.
 */
function fillColumns(pool, room) {
  const have = [0, 0, 0, 0, 0];
  for (const s of pool) have[s.span]++;
  let best = [0, 0, 0, 0, 0];
  let bestSum = -1;
  for (let a = Math.min(have[4], Math.floor(room / 4)); a >= 0; a--) {
    for (let b = Math.min(have[3], Math.floor((room - 4 * a) / 3)); b >= 0; b--) {
      for (let c = Math.min(have[2], Math.floor((room - 4 * a - 3 * b) / 2)); c >= 0; c--) {
        const d = Math.min(have[1], room - 4 * a - 3 * b - 2 * c);
        const sum = 4 * a + 3 * b + 2 * c + d;
        // Widest first, so the first fill of a width is the one with the widest sections.
        if (sum > bestSum) { best = [0, d, c, b, a]; bestSum = sum; }
      }
    }
  }
  const taken = [];
  for (let span = 4; span >= 1; span--) {
    for (let k = 0; k < best[span]; k++) taken.push(...pool.splice(pool.findIndex((s) => s.span === span), 1));
  }
  return taken;
}

/**
 * The sections of [cases] ([widthsOf] each), in the order that lays them out in the view. HA and Vitro place
 * a section after the one before it when it fits there and on the next row when it doesn't ([flowRows]).
 *   - A section that spills past its right edge ([spillsRight]) ends a row, so its spill runs into the canvas's margin
 *     or the row's empty columns, never onto another case: each gets a row of its own, filled from the other sections
 *     to the six columns where they allow, and those rows come first, full ones before ones with room left. A fill
 *     takes every section that fits, so the first row of the rest starts wider than any such room; a spiller the order
 *     still leaves with a section after it in its row ([flowRows]) goes last on the screen, where nothing follows it.
 *   - The rest: first fit, widest first, which never leaves room in a row for a later section, so the rows are these.
 *     Three cases at every width fill five whole rows.
 * [{case, width, span}]; DeviceParityReportTest pairs each side's slots by their index here, wherever a section lands.
 */
export function sectionOrder(cases, onlyWidth) {
  return sectionPlan(cases, onlyWidth).order;
}

function sectionPlan(cases, onlyWidth) {
  if (onlyWidth) {
    return { columns: ROW_COLUMNS, order: [{ case: cases[0].id, width: onlyWidth.css, span: onlyWidth.span }] };
  }
  const overhang = cases.length === 1 ? needsClearSides(cases[0]) : [];
  if (overhang.length) {
    // With six columns, 3 | 4+2 | 1 keeps the narrowest section alone. If the second
    // also spills, use four columns: each adjacent pair in 3 | 2 | 4 | 1 exceeds four.
    const [one, two, three, four] = WIDTHS;
    const isolateAll = overhang.length > 1;
    const widths = isolateAll ? [three, two, four, one] : [three, four, two, one];
    return {
      columns: isolateAll ? four.span : ROW_COLUMNS,
      order: widths.map((w) => ({ case: cases[0].id, width: w.css, span: w.span })),
    };
  }
  const items = cases.flatMap((c) => widthsOf(c).map((w) => ({ case: c.id, width: w.css, span: w.span, spills: spillsRight(c, w.css) })));
  const pool = items.filter((s) => !s.spills).sort((a, b) => b.span - a.span);
  const spillRows = items.filter((s) => s.spills).map((s) => {
    const fill = fillColumns(pool, GRID.columns - s.span);
    return { used: s.span + fill.reduce((n, f) => n + f.span, 0), items: [...fill, s] };
  });
  // Full rows first, then the ones with room, the least room first.
  spillRows.sort((a, b) => b.used - a.used);
  const rows = [...spillRows, ...firstFit(pool)];
  let order = rows.flatMap((r) => r.items);
  // A spilling section the rows above still leave with a neighbour after it (two spill rows with room in a row; none in
  // the corpus: test/batches.test.mjs) goes last, where nothing follows it.
  const blocked = (o) => flowRows(o).flatMap((r) => r.items.slice(0, -1)).filter((s) => s.spills);
  for (const s of blocked(order)) order = [...order.filter((x) => x !== s), s];
  return { columns: ROW_COLUMNS, order: order.map(({ spills, ...s }) => s) };
}

/**
 * The cases of [cases] (corpus cases) a reason Vitro logged for handing a screen to HA's frontend names: every card
 * type in backticks (`custom:auto-entities`, `picture-elements`: a community card, or a built-in one with a hyphen, never
 * a word that is also an option's name) that a case's card config holds. Empty when it names
 * none of them, or all of them (nothing to split out).
 *
 * Of a type Vitro draws natively and in islands (a Mushroom card with card-mod styles it can't draw), only the cases in
 * islands (`islands`): an island that finds its card needs HA's own elements sends every island of that type to HA's
 * frontend, and no native one. All of them then, too: each gets a screen of its own at once. A screen with six such
 * cards of 27 was halved until its budget was spent, and two were never judged (#3815).
 */
export function culprits(reason, cases) {
  const types = [...String(reason || '').matchAll(/`([a-z][a-z0-9_:-]*)`/g)].map((m) => m[1]).filter((t) => /^custom:|-/.test(t));
  if (!types.length) return [];
  const hit = cases.filter((c) => types.some((t) => JSON.stringify(c.card || c.view_config || {}).includes(`"type":"${t}"`)));
  const inIsland = hit.filter((c) => c.islands);
  if (inIsland.length && cases.length > 1) return inIsland.map((c) => c.id);
  return hit.length && hit.length < cases.length ? hit.map((c) => c.id) : [];
}

/**
 * The batch's view: a whole view case as written; otherwise one Sections view on the grid theme ([gridTheme] over the
 * cases' own theme) with a row per case, a section per width, its card filling the section ([sizedCard]).
 */
export function batchView(id, cases, onlyWidth) {
  if (cases.length === 1 && cases[0].panel) return { title: id, path: id, cards: [] };
  if (cases.length === 1 && cases[0].view_config) {
    const theme = viewThemeOf(cases[0]);
    return { ...cases[0].view_config, ...(theme ? { theme } : {}), title: id, path: id };
  }
  const c0 = cases[0];
  const { columns, order } = sectionPlan(cases, onlyWidth);
  return {
    title: id,
    path: id,
    type: 'sections',
    max_columns: columns,
    theme: gridTheme(viewThemeOf(c0)).name,
    sections: order.map((s) => ({ type: 'grid', column_span: s.span, cards: [sizedCard(cases.find((c) => c.id === s.case).card, s.span)] })),
  };
}

/**
 * Pass the screen’s [onlyWidth] for a fixed overlay, just as [batchView] does.
 * What each section of [batch]'s view holds, in order: [{case, width}] (width in CSS px, null for a whole view's).
 * DeviceParityReportTest pairs each side's slots by it.
 */
export function batchSections(cases, onlyWidth) {
  if (cases.length === 1 && (cases[0].view_config || cases[0].panel || cases[0].dialog || cases[0].toast || cases[0].popup)) return null;
  return sectionOrder(cases, onlyWidth).map(({ case: id, width }) => ({ case: id, width }));
}

/** Splits [cases] in two halves for a retry (a crash or a timeout): the culprit ends up alone. */
export function halves(cases) {
  const m = Math.ceil(cases.length / 2);
  return [cases.slice(0, m), cases.slice(m)].filter((h) => h.length);
}

// Per planned screen, in seconds, rounded from measured web + Vitro times. Two-way camera talk dialogs take ~117–145 s;
// multi-card batches scale with card count instead of a flat 70 s so heavy card batches and camera talk dialogs spread
// evenly across shards. Each viewport pays its own cost. See README, "On a pull request".
export function screenCost(batch) {
  if (batch.camera_can_talk || batch.more_info_camera_talk) return 120;
  if (batch.more_info) return batch.viewport ? 32 : 40;
  if (batch.dialog) return 32;
  if (batch.panel || batch.chrome || batch.toast || batch.popup) return 20;
  if (batch.transition) return 53;
  if (batch.key?.startsWith('view:')) return 48;
  return batch.cases.length > 1 ? Math.round(Math.min(110, 42 + batch.cases.length * 1.5)) : 32;
}

export const SCREENS_PER_SHARD = 36;
const TYPICAL_SECONDS = 42; // Scaled with the updated screenCost weights so full corpus stays at 29 balanced shards.

/** Deal the heaviest screens first, reversing each round so a shard that took a heavy screen gets a
 * lighter one next. Counts differ by at most one. Keep the original order within each shard. */
export function shardPlan(batches, count) {
  const costs = batches.map(screenCost);
  const total = costs.reduce((sum, seconds) => sum + seconds, 0);
  const target = Math.ceil(Math.max(batches.length, total / TYPICAL_SECONDS) / SCREENS_PER_SHARD);
  const n = count ?? Math.max(1, target);
  const sizes = Array(n).fill(0);
  const seconds = Array(n).fill(0);
  const assignment = [];
  const order = batches.map((_, i) => i).sort((a, b) => costs[b] - costs[a]);
  for (const [rank, index] of order.entries()) {
    const slot = rank % n;
    const i = Math.floor(rank / n) % 2 ? n - 1 - slot : slot;
    assignment[index] = i;
    sizes[i]++;
    seconds[i] += costs[index];
  }
  return { assignment, sizes, seconds };
}

/** Shard [i] of [n] (0-based), also used for an explicit local --shard i/n. */
export function shard(batches, i, n) {
  const { assignment } = shardPlan(batches, n);
  return batches.filter((_, k) => assignment[k] === i);
}
