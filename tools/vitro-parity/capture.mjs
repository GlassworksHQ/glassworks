#!/usr/bin/env node
// Vitro parity harness, Home Assistant side (#793): renders every corpus case in HA's real frontend, in
// headless Chromium at each panel's CSS size and density, and writes the reference renders that
// VitroParityHarnessTest compares Vitro against.
//
// Where its Home Assistant comes from:
//   - The committed corpus: the fake Home Assistant (tools/perf/fakeha.py with tools/vitro-parity/fakehome.py), started
//     here on 127.0.0.1 with a random token and stopped at the end. It serves HA's pinned frontend and answers from
//     each case's `fixture` and the corpus's home.json; nobody's real HA is read or written. The community cards it
//     serves are downloaded once, pinned by SHA-256 (cards.py), into a cache outside the repo.
//   - A local corpus (--root, real dashboards): the real HA in ha.json, as below. `--fakeha` makes a local corpus of
//     card cases with fixtures use the fake too; `--real-ha` is refused for the committed corpus.
//
// What it touches:
//   - Home Assistant (real HA mode only), through the credentials in ha.json (VITRO_PARITY_HA, default
//     ~/.t3/glassworks-m1/vitro-parity/ha.json). It WRITES ONE DASHBOARD ONLY: `vitro-harness` (admin-only,
//     not in the sidebar), created if missing and overwritten on every run. It never changes an entity
//     state or any other dashboard; everything else is read-only (states, themes, config, render_template, and
//     HA's own Roboto from /static, which every captured page gets as a font from its start, kept in memory). The
//     app's own Inter (core/src/main/res/font/inter.ttf, read only, checked by SHA-256) goes into every page the same way.
//   - A case's own stylesheets and fonts (`resources`, #811): served to HA's page from the corpus's fixtures/ folder
//     at /local/vitro-harness-fixtures/ (a route in the browser; the request never reaches HA) and put in the page
//     as HA's loadCSS does. Nothing is added to HA's Lovelace resources.
//   - The corpus folder (default engines/engine-vitro/src/test/parity, or --root): writes refs/<frame>/<case>.png
//     and .json, refs/shared.json, and assets/ (HA's own /static images a case shows). For --root pointing
//     at a local corpus, also dashboards/<url_path>.json (the real dashboards' configs).
//   - Chromium with a throwaway profile (playwright-core; Playwright's own Chromium if installed, else
//     Google Chrome, or CHROME=<path>), with a panel's overlay scrollbars. It must have a CJK font (Ubuntu:
//     fonts-noto-cjk): the capture checks both first and stops if either is off (#1869, lib/browser.mjs).
// The token and the HA origin are never printed or written: logs go through redact(), and the files hold
// only scrubbed entity states, rendered templates and themes (see scrub.mjs).
//
//   node tools/vitro-parity/capture.mjs prepare [--root <dir>]          save vitro-harness, fetch real dashboards' configs and assets
//   node tools/vitro-parity/capture.mjs capture [--root <dir>] [--frames s1,tablet] [--cases a,b] [--templates <file>]
//
// tools/vitro-parity/run.sh runs both with the Gradle steps in between; see the README.
import { expandFilter } from './lib/panel-filter.mjs';
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { createHash } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { execFileSync, spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { connect, loadCredentials, redact } from './lib/ha.mjs';
import { referencedEntities, scrubStates, scrubText, scrubTextAt, checkDenylist, findPrivate, hasMacFragment, pickerDeviceKeys, scrubGraphCalls } from './lib/scrub.mjs';
import { buildCaseRef, buildSharedRef, captureEnvNote, captureGroups, checkCorpusTree, checkCorpusWrite, frameMixRefusal, isCommittedCorpus, parseArgs, pick, refCaptureEnv, sharedInputsDiffer, writeCorpusFile, writeCorpusFiles, writesShared } from './lib/args.mjs';
import { aliasPaths, assetDestination, canonicalPath, capturableImage, staleAssets } from './lib/assets.mjs';
import { buttonCardTemplates, caseDeclarations, caseTheme, viewThemeOf, withMjpegToken, withoutMjpegToken } from './lib/batches.mjs';
import { cameraCodecGaps, camerasConnecting, holdCameraControls, releaseCameraControls, streamWaitDone } from './lib/camerahold.mjs';
import { STRATEGY_DEVICE_KEYS, applyEntityEvent, followsAllEntities, pickKeys, snapshotStates, unmetExpectations, usesOriginalStates } from './lib/states.mjs';
import { haMissing, imageOutcomes, imageResponse, noteSaved } from './lib/images.mjs';
import { buildDisplay, capturedAreaIds, targetEntities, targetNames } from './lib/display.mjs';
import { cardTap, cardZoom, tapPoint } from './lib/cardtap.mjs';
import { typePickerSearch } from './lib/pickersearch.mjs';
import { wsRecorder, snapshotCalls, pendingOneShots, pendingFirstEvents, restHistoryRequest, keepCall, energyEntities } from './lib/wsdata.mjs';
import { HARNESS, HARNESS_META, MARKER_KEY, MARKER_VALUE, cardElement, navigateFromWarmup, notOurs, warmup } from './lib/harness.mjs';
import { notCollected } from './lib/wanted.mjs';
import { FIXTURE_PREFIX, fixtureBody, fixtureFile, fixtureFrames, fixtureResources } from './lib/fixtures.mjs';
import { awaitPanelReady, cardTapState, cardZoomSettle, masonrySettle, moreInfoDialog } from './lib/devicepage.mjs';
import { afterGrow, captureMode, capturedWithTouch } from './lib/pointer.mjs';
import { installCaptureFonts, ROBOTO_FACES } from './lib/panel-fonts.mjs';
import { interBytes } from './lib/inter.mjs';
import { checkCaptureEnv, launchForCapture, newCaptureContext, openCaptureDocument } from './lib/browser.mjs';
import { topLevelViewCards } from './lib/slots.mjs';
import { slotTexts } from './lib/texts.mjs';
import { onlyFake } from './lib/corpus.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const DEFAULT_CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
/** CSS px of page around each card in the reference crop, so an offset card still shows. */
const MARGIN = 8;

// The kiosk's own CSS (engines/engine-gecko/src/main/assets/extension/content.js, HUI_CSS, the same string): no header, but a
// subview keeps HA's toolbar, its back arrow and title (#1001). content.test.mjs checks that the copies match.
const HUI_CSS = ':host > div:not(:has(.header ha-icon-button-arrow-prev)) { --header-height: 0px !important; } :host > div:not(:has(.header ha-icon-button-arrow-prev)) .header { display: none !important; } :host > div:not(:has(.header ha-icon-button-arrow-prev)) #view { padding-top: 0 !important; min-height: 100vh !important; } .header .action-items { display: none !important; }';

// The HA the capture talks to: ha.json's in real HA mode, the fake's (set by startFake) otherwise.
let creds = null;
const log = (...a) => console.log(redact(a.join(' '), creds));
/** The fake HA's process, while it runs: stopped on every exit. */
let fakeChild = null;
process.on('exit', () => { try { fakeChild?.kill(); } catch {} });

function fail(msg) {
  console.error(redact(msg, creds));
  process.exit(1);
}

// Whatever escapes still goes through redact(): the token and the origin never reach stderr.
process.on('uncaughtException', (e) => fail(`capture.mjs: ${e?.stack || e}`));
process.on('unhandledRejection', (e) => fail(`capture.mjs: ${e?.stack || e}`));

const USAGE = 'usage: capture.mjs prepare|capture [--root <dir>] [--frames s1,tablet] [--cases a,b] [--templates <file>] [--fakeha|--real-ha] [--ha <release>] [--capture-env 2|3|4|5]';
let args;
try {
  args = parseArgs(process.argv.slice(2));
} catch (e) {
  fail(`${e.message}\n${USAGE}`);
}
if (!['prepare', 'capture'].includes(args.cmd)) fail(USAGE);

const corpusRoot = resolve(args.root || DEFAULT_CORPUS);
// Any checkout's, through any path or symlink: its rules below hold whatever names it.
const committed = isCommittedCorpus(corpusRoot);
// The committed corpus is always drawn from the fake HA: its references must not depend on anyone's real home.
if (committed && args['real-ha']) fail('--real-ha: the committed corpus is captured from the fake HA only (its fixtures); a real HA is for a local corpus (--root)');
const fakeMode = committed || Boolean(args.fakeha);
// Before anything of a real HA's is read: no place this capture writes may lead into the committed corpus.
for (const dir of ['refs', 'assets', 'dashboards', 'fixtures']) {
  try {
    checkCorpusWrite(join(corpusRoot, dir), { fake: fakeMode });
    checkCorpusTree(join(corpusRoot, dir), { fake: fakeMode });
  } catch (e) {
    fail(e.message);
  }
}
// The HA release the fake serves (frontend_pin.py): the corpus's default, or an older one for the cases that keep
// its references (`"ha": "2026.11"`). The fake and the tools read it from GW_VITRO_PARITY_HA.
const pinPy = join(dirname(fileURLToPath(import.meta.url)), 'frontend_pin.py');
const pinOut = (flag, env) => execFileSync(process.env.PYTHON || 'python3', [pinPy, flag], { encoding: 'utf8', env }).trim();
const DEFAULT_RELEASE = pinOut('--default', process.env);
const release = args.ha || DEFAULT_RELEASE;
if (args.ha && !fakeMode) fail('--ha: a real HA is the release it runs');
if (fakeMode) {
  // A reference says which HA drew it, so the fake serves only a pinned frontend: never GW_PERF_FRONTEND's stub.
  if (process.env.GW_PERF_FRONTEND) fail('GW_PERF_FRONTEND is set: the capture serves the pinned frontend only (unset it)');
  process.env.GW_VITRO_PARITY_HA = release;
  try { pinOut('--version', process.env); } catch { fail(`--ha ${release}: not a release frontend_pin.py pins`); }
}
/** Whether [c] is captured with this run's release: a case's `ha`, else the default release. */
const ofRelease = (c) => (c.ha || DEFAULT_RELEASE) === release;
if (!fakeMode) {
  creds = loadCredentials();
  if (!creds) fail('no Home Assistant credentials (set VITRO_PARITY_HA or create ~/.t3/glassworks-m1/vitro-parity/ha.json); the CI-safe part needs none: ./gradlew :engine-vitro:testDebugUnitTest');
}
const allFrames = JSON.parse(readFileSync(join(DEFAULT_CORPUS, 'frames.json'), 'utf8')).frames;
let frameIds;
try {
  frameIds = pick(args.frames, allFrames.map((f) => f.id), 'frame');
} catch (e) {
  fail(e.message);
}
const frames = allFrames.filter((f) => frameIds.has(f.id));

/**
 * The controls in the case's card (shadow roots included) and how many are enabled: buttons, switches, sliders,
 * selects and inputs HA's and Mushroom's cards draw.
 */
const CONTROLS_JS = () => {
  const SEL = 'ha-control-button, ha-control-switch, ha-control-slider, ha-control-select, ha-slider, ha-switch, ha-entity-toggle, ' +
    'ha-icon-button, mushroom-button, mushroom-slider, mushroom-select, ha-select, ha-textfield, button, input, select';
  const card = document.querySelector('home-assistant')?.shadowRoot?.querySelector('home-assistant-main');
  const found = [];
  const walk = (root) => {
    for (const el of root.querySelectorAll('*')) {
      if (el.matches(SEL)) found.push(el);
      if (el.shadowRoot) walk(el.shadowRoot);
    }
  };
  if (card) walk(card.shadowRoot || card);
  const shown = found.filter((e) => { const r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; });
  const enabled = shown.filter((e) => !e.disabled && !e.hasAttribute('disabled') && e.getAttribute('aria-disabled') !== 'true');
  return { total: shown.length, enabled: enabled.length };
};

/** Whether HA's error card is a valid render of [c]: a generated case's config (the branch sweep's, the combinations') can be one HA refuses. The state matrix's never is. */
const errorCardOk = (c) => typeof c.generated === 'string' && c.generated !== 'tools/vitro-parity/matrix.py';

/** Generators whose cases HA's frontend draws get no reference: the harness checks their route alone. */
const GENERATED_ONLY_ROUTED = ['tools/vitro-parity/sweep.py', 'tools/vitro-parity/combos.py'];

/** Whether the harness compares [c] with a reference (a generated case Vitro hands off isn't). */
/** A panel case's element: `/history?…` is HA's `ha-panel-history`. Null for any other case. */
function panelElement(c) {
  return c.panel ? `ha-panel-${c.panel.replace(/^\//, '').split(/[/?#]/)[0]}` : null;
}

function needsReference(c) {
  return !(c.compare === 'route' || c.panel_words || (c.route === 'frontend' && GENERATED_ONLY_ROUTED.includes(c.generated)));
}

function loadCases() {
  const cases = loadCasesAll();
  let ids;
  try {
    ids = pick(args.cases, cases.map((c) => c.id), `case in ${join(corpusRoot, 'corpus')}:`, { glob: true });
  } catch (e) {
    fail(e.message);
  }
  const picked = cases.filter((c) => ids.has(c.id));
  // A case of another release is captured by a run of that release (`--ha`), never with this one's frontend.
  const other = picked.filter((c) => !ofRelease(c));
  if (other.length && args.cases) fail(`${other.map((c) => `${c.id} (HA ${c.ha || DEFAULT_RELEASE})`).join(', ')}: capture with --ha <its release>`);
  if (other.length) log(`${other.length} case(s) of another HA release left as they are${other.length <= 10 ? `: ${other.map((c) => c.id).join(', ')}` : ''}`);
  return picked.filter(ofRelease);
}

/**
 * The harness dashboard: one sections view per card case, one section holding the one card; a view case
 * (`view_config`: a whole view, for the view layouts) is its own view as written. The cases' custom:button-card
 * templates (`button_card_templates`) sit at the top of the dashboard, where button-card reads them; a template name two
 * cases define differently fails, since one dashboard can hold only one.
 */
function harnessConfig(cases) {
  let templates;
  try { templates = buttonCardTemplates(cases); } catch (e) { fail(e.message); }
  return {
    title: HARNESS_META.title,
    [MARKER_KEY]: MARKER_VALUE,
    ...(Object.keys(templates).length ? { button_card_templates: templates } : {}),
    views: cases.filter((c) => c.card || c.view_config).map((c) => {
      if (c.view_config) {
        const theme = viewThemeOf(c);
        return { ...c.view_config, ...(theme ? { theme } : {}), title: c.id, path: c.id };
      }
      const span = c.span || 1;
      return {
        title: c.id,
        path: c.id,
        type: 'sections',
        max_columns: span,
        ...(viewThemeOf(c) ? { theme: viewThemeOf(c) } : {}),
        sections: [{ type: 'grid', ...(span > 1 ? { column_span: span } : {}), cards: [c.card] }],
      };
    }),
  };
}

async function saveHarness(ha, config, caseIds) {
  const list = await ha.call({ type: 'lovelace/dashboards/list' });
  const entry = list.find((d) => d.url_path === HARNESS);
  if (!entry) {
    log(`creating dashboard ${HARNESS} (admin-only, hidden from the sidebar)`);
    await ha.call({ type: 'lovelace/dashboards/create', ...HARNESS_META });
  } else {
    // Never overwrite a dashboard of the same name that this tool didn't make.
    let current = null;
    try {
      current = await ha.call({ type: 'lovelace/config', url_path: HARNESS, force: true });
    } catch (e) {
      if (!/config_not_found/.test(String(e.message))) throw e;
    }
    const why = notOurs(entry, current, caseIds);
    if (why) fail(`refusing to overwrite the dashboard ${HARNESS}: ${why}. Rename or delete it in Home Assistant, or point this tool at another HA.`);
  }
  // The only write this tool makes to Home Assistant.
  await ha.call({ type: 'lovelace/config/save', url_path: HARNESS, config });
}


/** Path -> sha256 of the image this run saved there: a second, different one is a conflict (noteSaved). */
const savedDigests = new Map();

/** Asset paths this run saved or found unchanged; a full, clean refresh deletes every other file in assets/. */
const keptAssets = new Set();
/** Files a capture run writes, held until every capture succeeded ([stage]): [path, data]. */
const staged = new Map();
const stage = (path, data) => staged.set(path, Buffer.isBuffer(data) ? data : Buffer.from(data));

/** Every file under assets/, as the HA path it stands for (`/static/icons/x.png`). */
function existingAssets() {
  const root = join(corpusRoot, 'assets');
  if (!existsSync(root)) return [];
  const out = [];
  const walk = (dir, rel) => {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      if (e.isDirectory()) walk(join(dir, e.name), `${rel}/${e.name}`);
      else out.push(`${rel}/${e.name}`);
    }
  };
  walk(root, '');
  return out;
}

/** Saves an image HA serves at [path] (fetched from [url], default the path) under assets/. */
async function fetchAsset(path, url = path) {
  // Checked before the fetch: a path that leaves assets/ (or /static/, for the committed corpus) is never requested.
  const out = assetDestination(join(corpusRoot, 'assets'), path, committed);
  if ((url !== path && !url.startsWith(path + '?')) || canonicalPath(url) !== path) throw new Error(`asset ${path}: fetch URL is another path`);
  const res = await fetch(creds.origin + url, { headers: { Authorization: `Bearer ${creds.token}` } });
  if (!res.ok) throw new Error(`asset ${path}: HTTP ${res.status}`);
  const bytes = Buffer.from(await res.arrayBuffer());
  // A reference already drew this path: a fetch with other bytes fails (its caller logs it) and the drawn image
  // stays. The fetch itself sets nothing a later drawn image is checked against: what a reference draws wins.
  const drawnDigest = savedDigests.get(path);
  if (drawnDigest && drawnDigest !== createHash('sha256').update(bytes).digest('hex')) {
    throw new Error(`asset ${path}: a reference drew another image at this path in this run`);
  }
  // Staged with the references: a failed refresh writes no picture either.
  stage(out, bytes);
  keptAssets.add(path);
  log(`asset ${path}`);
}

async function prepare() {
  if (fakeMode) {
    log('fake HA: nothing to prepare (the fake serves the harness dashboard from the corpus itself)');
    return;
  }
  const ha = await connect(creds);
  const cases = loadCases();
  const cardCases = cases.filter((c) => c.card || c.view_config);
  if (cardCases.length) {
    const all = loadCasesAll();
    const harnessIds = all.filter((c) => c.card || c.view_config).map((c) => c.id);
    await saveHarness(ha, harnessConfig(all), harnessIds);
    log(`saved ${HARNESS}: ${harnessIds.length} views (every corpus case)`);
  }
  for (const c of cases.filter((c) => c.dashboard)) {
    if (committed) fail(`${c.id}: real dashboards belong in a local corpus (--root), never in the committed one`);
    const cfg = await ha.call({ type: 'lovelace/config', url_path: c.dashboard, force: true });
    mkdirSync(join(corpusRoot, 'dashboards'), { recursive: true });
    const dashboardFile = join(corpusRoot, 'dashboards', `${c.dashboard}.json`);
    try { writeCorpusFile(dashboardFile, JSON.stringify(cfg, null, 1) + '\n', { fake: fakeMode }); } catch (e) { fail(e.message); }
    log(`dashboard ${c.dashboard}`);
  }
  ha.close();
}

// prepare saves every card case so a later --cases capture still finds its view.
function loadCasesAll() {
  const dir = join(corpusRoot, 'corpus');
  return readdirSync(dir).filter((f) => f.endsWith('.json')).sort().map((f) => ({ id: f.replace(/\.json$/, ''), ...JSON.parse(readFileSync(join(dir, f), 'utf8')) }));
}


/**
 * Runs in the page: the top-level card slots, in order, document px. A Sections view's are the grid cells of each grid
 * section; another view's are its top-level cards (`topLevelViewCards`, lib/slots.mjs, passed in as source: a
 * stack's rows are part of the stack's slot, never slots of their own). The view's badges come last, each its own slot.
 */
const slotsInPage = (topLevelViewCards) => {
  const all = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => { all.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
  walk(document);
  const row = all.find((e) => e.localName === 'hui-view-badges' && !e.hidden);
  // An entity-filter badge draws nothing itself: the badges in it are the slots (#4438).
  const badges = row && row.shadowRoot ? [...row.shadowRoot.querySelectorAll('.badges hui-badge')].filter((b) => ![...b.children].some((c) => c.localName === 'hui-entity-filter-badge')) : [];
  const pillOf = (root) => {
    for (const e of root.querySelectorAll('*')) {
      const own = e.localName === 'ha-badge' && e.shadowRoot ? e.shadowRoot.querySelector('.badge') : e.shadowRoot && pillOf(e.shadowRoot);
      if (own) return own;
    }
    return null;
  };
  // GeckoView lays a border out in whole device px, rounded down (`CardSurface.borderPx`). Chromium lays HA's 1 px out as
  // 1.5 device px at 1.5x, and a row of eight badges ended 8 device px further than on a panel. It takes no width between
  // whole CSS px, so a badge's padding gives the difference, once.
  for (const pill of badges.map(pillOf)) {
    if (!pill || pill.dataset.gwBorder) continue;
    const { borderLeftWidth, paddingLeft } = getComputedStyle(pill);
    const border = parseFloat(borderLeftWidth);
    const over = border - Math.max(Math.floor(border * devicePixelRatio), 1) / devicePixelRatio;
    if (!(border > 0) || !(parseFloat(paddingLeft) > 0)) continue;
    if (over > 0) pill.style.padding = `0 ${parseFloat(paddingLeft) - over}px`;
    pill.dataset.gwBorder = 'whole';
  }
  // The corners a badge is drawn with (`ha-badge`'s `.badge`), CSS px across, from the top left clockwise: where two
  // don't fit beside each other all of them are made smaller, as CSS does (a pill's 999 px on 36 px are 18).
  const cornerOf = (badge, r) => {
    const pill = pillOf(badge);
    if (!pill) return {};
    const s = getComputedStyle(pill);
    // "6px", "50%", or both ways of an ellipse: "6px 8px".
    const both = ['TopLeft', 'TopRight', 'BottomRight', 'BottomLeft'].map((c) => {
      const [x, y] = String(s[`border${c}Radius`]).split(' ');
      const px = (v, side) => (v.endsWith('%') ? (parseFloat(v) / 100) * side : parseFloat(v)) || 0;
      return [px(x, r.width), px(y || x, r.height)];
    });
    const [tl, tr, br, bl] = both;
    const fit = (room, sum) => (sum > room ? room / sum : 1);
    const f = Math.min(fit(r.width, tl[0] + tr[0]), fit(r.width, bl[0] + br[0]), fit(r.height, tl[1] + bl[1]), fit(r.height, tr[1] + br[1]));
    return { corners: both.map(([x]) => Math.round(x * f * 100) / 100) };
  };
  const slots = [];
  for (const sec of all.filter((e) => e.localName === 'hui-grid-section')) {
    for (const cell of sec.shadowRoot.querySelectorAll('.container > .card')) {
      if (cell.classList.contains('hidden')) continue;
      const card = cell.querySelector('hui-card');
      const inner = card && [...(card.children)].find((c) => c.localName !== 'style');
      let r = cell.getBoundingClientRect();
      let fixed = false;
      // A card card-mod pins (`position: fixed`) leaves its grid cell empty: its own box is the slot.
      if ((r.width < 1 || r.height < 1) && inner) {
        const ir = inner.getBoundingClientRect();
        const ha = inner.shadowRoot && inner.shadowRoot.querySelector('ha-card');
        r = ir.width >= 1 && ir.height >= 1 ? ir : (ha ? ha.getBoundingClientRect() : ir);
        fixed = true;
      }
      if (r.width < 1 || r.height < 1) continue;
      slots.push({ x: r.x + scrollX, y: r.y + scrollY, w: r.width, h: r.height, type: inner ? inner.localName : null, ...(fixed ? { fixed } : {}) });
    }
  }
  const vf = all.find((e) => e.localName === 'hui-view-footer');
  if (vf && !vf.hidden && vf.shadowRoot) {
    const cell = vf.shadowRoot.querySelector('.container > .card');
    const card = cell && (cell.querySelector('hui-card') || cell.firstElementChild);
    if (cell && card && !card.hidden) {
      const inner = card.localName === 'hui-card' ? [...card.children].find((c) => c.localName !== 'style') : card;
      let r = cell.getBoundingClientRect();
      if ((r.width < 1 || r.height < 1) && inner) {
        const ir = inner.getBoundingClientRect();
        const ha = inner.shadowRoot && inner.shadowRoot.querySelector('ha-card');
        r = ir.width >= 1 && ir.height >= 1 ? ir : (ha ? ha.getBoundingClientRect() : ir);
      }
      if (r.width >= 1 && r.height >= 1) {
        slots.push({ x: r.x + scrollX, y: r.y + scrollY, w: r.width, h: r.height, type: inner ? inner.localName : null });
      }
    }
  }
  // The other view layouts (masonry, sidebar, layout-card's): every top-level card, in document order.
  if (!all.some((e) => e.localName === 'hui-grid-section' || e.localName === 'hui-view-footer')) {
    for (const card of topLevelViewCards(document)) {
      const inner = [...card.children].find((c) => c.localName !== 'style');
      const r = card.getBoundingClientRect();
      if (r.width < 1 || r.height < 1) continue;
      slots.push({ x: r.x + scrollX, y: r.y + scrollY, w: r.width, h: r.height, type: inner ? inner.localName : null });
    }
  }
  // The view's badges (`hui-view-badges`), after its cards.
  for (const badge of badges) {
    const inner = [...badge.children].find((c) => c.localName !== 'style');
    const r = badge.getBoundingClientRect();
    if (r.width < 1 || r.height < 1) continue;
    slots.push({ x: r.x + scrollX, y: r.y + scrollY, w: r.width, h: r.height, type: inner ? inner.localName : null, ...cornerOf(badge, r) });
  }
  // A panel case's page (`panel`: HA's History panel, #1736) has no cards: its panel element is its one slot, the
  // whole page, once it's done loading (no spinner of its own left: its charts or its empty state drawn).
  if (!slots.length) {
    const panel = all.find((e) => e.localName.startsWith('ha-panel-') && e.localName !== 'ha-panel-lovelace');
    const loading = panel && panel.shadowRoot && panel.shadowRoot.querySelector('ha-spinner');
    const r = panel && panel.getBoundingClientRect();
    if (panel && !loading && r.width >= 1 && r.height >= 1) {
      // It scrolls inside itself (its page is 100vh): how much more its scrolling content has than it shows.
      let scrollExcess = 0;
      const inside = (root) => root.querySelectorAll('*').forEach((e) => {
        const o = getComputedStyle(e).overflowY;
        if ((o === 'auto' || o === 'scroll') && e.clientHeight > 0) scrollExcess = Math.max(scrollExcess, e.scrollHeight - e.clientHeight);
        if (e.shadowRoot) inside(e.shadowRoot);
      });
      if (panel.shadowRoot) inside(panel.shadowRoot);
      slots.push({ x: r.x + scrollX, y: r.y + scrollY, w: r.width, h: r.height, type: panel.localName, scrollExcess });
    }
  }
  // The page's size without a card's helper hung on <body> that draws nothing until pressed and takes no pointer:
  // bar-card's `action-handler-bar` (absolute, 100 px on a touch screen, half below <body>'s content) would make every
  // page 50 px taller than its window, whatever the window's height, so a grown page would never fit. Hidden for the
  // measurement only, in the same task (nothing is drawn in between).
  const helpers = [...document.body.children].filter((e) => e.localName !== 'home-assistant' && e.localName !== 'script'
    && getComputedStyle(e).position === 'absolute' && getComputedStyle(e).pointerEvents === 'none');
  const shown = helpers.map((e) => e.style.display);
  helpers.forEach((e) => { e.style.display = 'none'; });
  const size = { docW: document.documentElement.scrollWidth, docH: document.documentElement.scrollHeight };
  helpers.forEach((e, i) => { e.style.display = shown[i]; });
  return { slots, ...size };
};
/** [slotsInPage] as the expression page.evaluate runs, with lib/slots.mjs's walk inlined. */
const SLOTS_JS = `(${slotsInPage})(${topLevelViewCards})`;

/**
 * Runs in the page: the URLs of the images drawn inside the given slots (document px): <img> sources, SVG <image>
 * hrefs and CSS background images, read from the rendered DOM (shadow roots included), never from configs. HA's
 * launch-screen logos and anything else the page loaded but doesn't show in a card are left out.
 */
const DRAWN_IMAGES_JS = (slots) => {
  const drawn = new Set();
  const broken = new Set();
  // Drawn <img>s with no picture yet: an MJPEG stream before its first part shows nothing (haMissing).
  const blank = new Set();
  const inside = (r) => r.width > 0 && r.height > 0 && slots.some((s) =>
    r.right > s.x - scrollX && r.left < s.x - scrollX + s.w && r.bottom > s.y - scrollY && r.top < s.y - scrollY + s.h);
  // Drawn means shown: no hidden, transparent or undisplayed element on the way up (shadow hosts included).
  const visible = (el) => {
    for (let e = el; e && e.nodeType === 1; e = e.parentElement || (e.getRootNode && e.getRootNode().host)) {
      const st = getComputedStyle(e);
      if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || +st.opacity === 0) return false;
    }
    return true;
  };
  const walk = (root) => root.querySelectorAll('*').forEach((e) => {
    if (e.shadowRoot) walk(e.shadowRoot);
    const r = e.getBoundingClientRect();
    if (!inside(r) || !visible(e)) return;
    if (e.localName === 'img' && e.currentSrc) {
      // Loaded but undecodable (a 200 text/html, a corrupt file): HA shows no picture there.
      if (e.complete && e.naturalWidth === 0) broken.add(e.currentSrc);
      else {
        drawn.add(e.currentSrc);
        if (e.naturalWidth === 0) blank.add(e.currentSrc);
      }
    }
    if (e.localName === 'image') {
      const h = e.getAttribute('href') || e.getAttribute('xlink:href');
      if (h) drawn.add(new URL(h, location.href).href);
    }
    const bg = getComputedStyle(e).backgroundImage;
    if (bg && bg !== 'none') for (const m of bg.matchAll(/url\(["']?([^"')]+)["']?\)/g)) drawn.add(new URL(m[1], location.href).href);
  });
  walk(document);
  return { drawn: [...drawn].sort(), broken: [...broken].sort(), blank: [...blank].sort() };
};


/**
 * Runs in the page: the open More Info dialog's surface (document px), as a slot: HA's `<dialog>` inside its wa-dialog
 * (a centred dialog) or wa-drawer (a bottom sheet), whichever `ha-adaptive-dialog` chose for the window. Null while
 * none is open.
 */
const DIALOG_JS = () => {
  const find = (root, name) => {
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) return e;
      if (e.shadowRoot) { const f = find(e.shadowRoot, name); if (f) return f; }
    }
    return null;
  };
  const mi = find(document, 'ha-more-info-dialog');
  // The dialog's own view, or a child view of it (`ha-more-info-view-*`, a vacuum's clean-areas view: #1907).
  const childView = (root) => {
    for (const e of root.querySelectorAll('*')) {
      if (e.localName.startsWith('ha-more-info-view-') && !e.localName.endsWith('-header-action')) return e;
      if (e.shadowRoot) { const f = childView(e.shadowRoot); if (f) return f; }
    }
    return null;
  };
  if (!mi || !mi.shadowRoot || !(find(mi.shadowRoot, 'ha-more-info-info') || childView(mi.shadowRoot))) return null;
  for (const host of ['wa-dialog', 'wa-drawer']) {
    const w = find(mi.shadowRoot, host);
    const d = w && w.shadowRoot && w.shadowRoot.querySelector('dialog');
    if (!d) continue;
    const r = d.getBoundingClientRect();
    if (r.width >= 1 && r.height >= 1) {
      const slot = { x: r.x + scrollX, y: r.y + scrollY, w: r.width, h: r.height, type: 'ha-more-info-dialog', mode: host === 'wa-drawer' ? 'bottom-sheet' : 'dialog' };
      // The explicit On/Off pair has no visible text. Capture HA's localized names in command order.
      const toggle = find(mi.shadowRoot, 'ha-state-control-toggle');
      if (toggle && !toggle.shadowRoot) return null;
      const commands = toggle?.shadowRoot.querySelectorAll('ha-control-button') ?? [];
      const labels = Array.from(commands, (el) => el.shadowRoot?.querySelector('button')?.getAttribute('aria-label'));
      if (labels.length && (labels.length !== 2 || labels.some((label) => !label))) return null;
      // [] records a measured absence. An older slot without the key was never checked.
      return { ...slot, toggleButtons: labels };
    }
  }
  return null;
};

/**
 * A vacuum's clean-areas view (#1907, `more_info_clean_areas`): taps the dialog's "Cleaning · By area" button, waits
 * for the view to read the vacuum's registry entry (its area cards or its empty state, no spinner), then taps the
 * areas [picks] names (area ids), in order, as a user picks them.
 */
async function openVacuumCleanAreas(page, picks) {
  // In the page: the clean-areas view's shadow root (or the vacuum dialog's, [what] 'dialog'), searched through every shadow root.
  const rootOf = (what) => {
    const find = (root, name) => {
      for (const e of root.querySelectorAll('*')) {
        if (e.localName === name) return e;
        if (e.shadowRoot) { const f = find(e.shadowRoot, name); if (f) return f; }
      }
      return null;
    };
    return find(document, what === 'dialog' ? 'more-info-vacuum' : 'ha-more-info-view-vacuum-clean-areas')?.shadowRoot || null;
  };
  const tap = (el) => `((el) => { if (!el) return 'none'; el.click(); return 'ok'; })(${el})`;
  // A retry of the case (a state, image, graph or body that changed) finds the view still open from the attempt before:
  // reused when its picks are the case's, in order (each picked card's badge), else the case fails saying so.
  const pickedNow = `(() => { const sr = (${rootOf})('view'); if (!sr) return null; return [...sr.querySelectorAll('.area-card.selected')]
    .map((c) => [Number(c.querySelector('.badge')?.textContent), c.dataset.areaId]).sort((a, b) => a[0] - b[0]).map((x) => x[1]); })()`;
  const already = await page.evaluate(pickedNow);
  if (already) {
    if (JSON.stringify(already) === JSON.stringify(picks)) return;
    throw new Error(`HA's clean-areas view is open with ${already.join(', ') || 'none'} picked, not ${picks.join(', ') || 'none'}`);
  }
  const opened = await page.evaluate(tap(`(${rootOf})('dialog')?.querySelector('.clean-areas-button')`));
  if (opened === 'none') throw new Error("HA's vacuum More Info has no clean-areas button");
  const loaded = `(() => { const sr = (${rootOf})('view'); return Boolean(sr && !sr.querySelector('ha-spinner') && sr.querySelector('.area-card, .empty, ha-alert')); })()`;
  const t0 = Date.now();
  while (!(await page.evaluate(loaded))) {
    if (Date.now() - t0 > 10000) throw new Error("HA's clean-areas view didn't load");
    await page.waitForTimeout(100);
  }
  // Every requested area's card is there before any is tapped.
  const card = (id) => `(${rootOf})('view')?.querySelector('.area-card[data-area-id=' + JSON.stringify(${JSON.stringify(id)}) + ']')`;
  for (const id of picks) if (!(await page.evaluate(`Boolean(${card(id)})`))) throw new Error(`HA's clean-areas view has no area ${id}`);
  for (const id of picks) await page.evaluate(tap(card(id)));
}

/**
 * A panel case's step after its page settles (`panel_action`, #1736): `add_target` taps the History panel's sources pane
 * "Add target" (`ha-target-picker`'s `ha-generic-picker`), waits for its picker's list (`ha-picker-combo-box` in its
 * popover, rows drawn), then types [search] (`panel_search`) into the picker's search field, as a user does, and waits
 * for its list to show what that finds. `zoom` shows 40 to 60 % of the History panel's charts, as its zoom bar does (#3783).
 */
async function panelAction(page, action, search) {
  if (action === 'zoom') {
    await page.locator('ha-panel-history').evaluate((el) => el._zoomSliderChanged({ detail: { start: 40, end: 60 } }));
    await page.locator('ha-panel-history .zoom-bar').waitFor();
    // The charts' own animation to the new axes.
    await page.waitForTimeout(1500);
    const shown = await page.locator('ha-panel-history ha-chart-base').evaluateAll((els) => els.map((el) => el._zoomRange));
    if (!shown.length || shown.some((r) => r?.[0] !== 40 || r?.[1] !== 60)) throw new Error(`HA's charts aren't zoomed: ${JSON.stringify(shown)}`);
    return;
  }
  const filterTag = {
    filter_integrations: 'ha-filter-integrations',
    filter_types: 'ha-filter-entity-types',
    filter_types_scrolled: 'ha-filter-entity-types',
    filter_causes: 'ha-filter-logbook-causes',
  }[action];
  if (filterTag) {
    const filter = page.locator(filterTag);
    await expandFilter(filter);
    await filter.locator('ha-list-item-option').first().waitFor({ state: 'attached' });
    if (search) await filter.locator('ha-input-search input').fill(search);
    await filter.evaluate(async (el) => {
      await el.updateComplete;
      await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
      await Promise.all(el.shadowRoot.getAnimations({ subtree: true }).map((a) => a.finished.catch(() => {})));
    });
    if (action === 'filter_types_scrolled') {
      await page.locator('ha-filter-pane .content.ha-scrollbar').evaluate((el) => { el.scrollTop = el.scrollHeight; });
    }
    return;
  }
  if (action !== 'add_target') throw new Error(`unknown panel_action ${action}`);
  const find = `(root, name) => {
    const walk = (r) => { for (const e of r.querySelectorAll('*')) { if (e.localName === name) return e; if (e.shadowRoot) { const f = walk(e.shadowRoot); if (f) return f; } } return null; };
    return walk(root);
  }`;
  const picker = `(${find})(document, 'ha-target-picker')?.shadowRoot?.querySelector('ha-generic-picker')`;
  const opened = await page.evaluate(`((p) => { const b = p?.shadowRoot?.querySelector('ha-button'); if (!b) return 'none'; b.click(); return 'ok'; })(${picker})`);
  if (opened === 'none') throw new Error("HA's sources pane has no Add target button");
  const rows = `((p) => { const box = p && (${find})(p.shadowRoot, 'ha-picker-combo-box'); if (!box || !box.shadowRoot) return -1;
    return box.shadowRoot.querySelectorAll('ha-combo-box-item, ha-list-item-option, ha-section-title').length; })(${picker})`;
  const t0 = Date.now();
  while ((await page.evaluate(rows)) <= 0) {
    if (Date.now() - t0 > 10000) throw new Error("HA's add-target picker didn't open");
    await page.waitForTimeout(100);
  }
  if (search) {
    const valueJs = `((p) => { const box = p && (${find})(p.shadowRoot, 'ha-picker-combo-box'); const f = box && box.shadowRoot.querySelector('ha-input-search'); return f ? f.value : null; })(${picker})`;
    await typePickerSearch(page, search, { valueJs });
    // Its list follows the field after a debounce.
    await page.waitForTimeout(400);
  }
  // The popover's own opening animation.
  await page.waitForTimeout(500);
}

/** The areas a case's vacuum maps its segments to (its fixture entity's `op.vacuum.area_mapping`): its display lists them. */
const mappedAreaIds = (c) => (c.fixture?.entities || [])
  .filter((e) => e.ei === c.more_info)
  .flatMap((e) => Object.keys(e.op?.vacuum?.area_mapping || {}));

/** Opens HA's More Info dialog for [entityId], as a card's tap does (`hass-more-info`), and waits for its surface. */
async function openMoreInfo(page, entityId) {
  if (await page.evaluate(DIALOG_JS)) return;
  await page.evaluate((id) => {
    document.querySelector('home-assistant').dispatchEvent(new CustomEvent('hass-more-info', { detail: { entityId: id }, bubbles: true, composed: true }));
  }, entityId);
  const t0 = Date.now();
  while (Date.now() - t0 < 10000) {
    if (await page.evaluate(DIALOG_JS)) return;
    await page.waitForTimeout(100);
  }
  throw new Error(`HA's More Info dialog for ${entityId} didn't open`);
}

/**
 * Follows HA's subscribe_entities stream on the page's own socket, so the states are exactly what it drew, and
 * records the history and statistics calls its graphs make, with their answers ([graphs], see wsdata.mjs).
 */
function recordStates(page, graphs) {
  const states = {};
  page.on('websocket', (ws) => {
    if (!ws.url().endsWith('/api/websocket')) return;
    // Per socket: message ids start again on every connection, and a new connection's first event replaces.
    const entitySubs = new Set();
    const seen = new Set();
    const graphSocket = graphs.socket();
    const each = (payload, fn) => {
      let m;
      try { m = JSON.parse(payload); } catch { return; }
      (Array.isArray(m) ? m : [m]).forEach(fn);
    };
    ws.on('framesent', (f) => each(f.payload, (m) => { if (m.type === 'subscribe_entities') entitySubs.add(m.id); graphSocket.sent(m); }));
    ws.on('framereceived', (f) => each(f.payload, (m) => {
      graphSocket.received(m);
      if (m.type !== 'event' || !entitySubs.has(m.id)) return;
      const first = !seen.has(m.id);
      seen.add(m.id);
      applyEntityEvent(states, m.event || {}, first);
    }));
  });
  return states;
}

/**
 * The images HA's page loads (capturableImage: /local/ and /static/ on HA's origin), path -> body, and the image
 * paths it asked for but didn't get. After each case, the ones drawn in its cards are saved (saveDrawnImages), so
 * whatever HA drew, Vitro's fixture server serves.
 */
function recordImages(page) {
  const images = imageOutcomes();
  const chain = (res) => {
    const urls = [res.url()];
    for (let r = res.request().redirectedFrom(); r; r = r.redirectedFrom()) urls.push(r.url());
    return urls;
  };
  const onOrigin = (urls) => urls.map((url) => {
    try { const u = new URL(url); return u.origin === creds.origin ? u.pathname : null; } catch { return null; }
  }).filter(Boolean);
  page.on('response', (res) => {
    const urls = chain(res);
    const paths = aliasPaths(urls, creds.origin, res.status(), res.headers()['content-type']);
    if (paths.length) {
      // One body under every path that led to it: a redirected <img> keeps the URL it asked for.
      images.success(paths, res.body().catch(() => null));
      return;
    }
    if (res.request().resourceType() !== 'image') return;
    // An error or a 2xx that isn't a picture is HA's missing picture; an MJPEG stream is HA's picture once a part
    // shows (haMissing at the screenshot); another 2xx picture is drawn, kept here or not (lib/images.mjs).
    const outcome = imageResponse(res.status(), res.headers()['content-type']);
    if (outcome === 'failed') images.failure(onOrigin(urls));
    else if (outcome === 'stream') images.stream(onOrigin(urls));
    else if (outcome === 'loaded') for (const p of onOrigin(urls)) images.failed.delete(p);
  });
  page.on('requestfailed', (req) => {
    if (req.resourceType() !== 'image') return;
    const urls = [];
    for (let r = req; r; r = r.redirectedFrom()) urls.push(r.url());
    // A stream's response only ends by being aborted (the dialog closing, the next case): that's no missing picture.
    images.failure(onOrigin(urls), /ERR_ABORTED/.test(req.failure()?.errorText || ''));
  });
  return images;
}

/**
 * Writes into assets/ the images HA both loaded and drew in the case's cards ([drawn]: URLs from DRAWN_IMAGES_JS),
 * through assetDestination's checks; new or changed ones are logged. Returns the drawn image paths HA asked for
 * and didn't get.
 */
async function saveDrawnImages(loaded, drawn) {
  const paths = new Set();
  for (const url of drawn) {
    try {
      const u = new URL(url);
      if (u.origin === creds.origin) paths.add(u.pathname);
    } catch {}
  }
  for (const path of [...paths].sort()) {
    if (!loaded.has(path)) continue;
    // A fixture's own picture is in the corpus already (fixtures/): Vitro's fixture server hands it over from there.
    if (path.startsWith(FIXTURE_PREFIX)) continue;
    const bytes = await loaded.get(path);
    if (!bytes) throw new Error(`image ${path}: HA loaded it but its body couldn't be read`);
    const out = assetDestination(join(corpusRoot, 'assets'), path, committed);
    const conflict = noteSaved(savedDigests, path, createHash('sha256').update(bytes).digest('hex'));
    if (conflict) throw new Error(conflict);
    keptAssets.add(path);
    // Against what this run will write there (a picture fetched earlier in the run), else the file on disk: the
    // image HA drew is the one kept.
    const pending = staged.get(out);
    if (pending ? pending.equals(bytes) : existsSync(out) && readFileSync(out).equals(bytes)) continue;
    stage(out, bytes);
    log(`asset ${path} (HA drew it)`);
  }
}

/**
 * Roboto as the panels have it: a font the page can use from its first script. HA's `@font-face` asks for
 * `local("Roboto")` before its own woff2, and a panel (Android) has Roboto as a system font. A capture host without
 * it gets the woff2, which loads only once something asks for it, so HA's charts measure their axis labels
 * (measureTextWidth, on a canvas) in the fallback font, then draw them in Roboto: the axis came out ~2 px wider
 * than on a panel. HA's own files, from its `/static`, added to each page before HA's code runs; kept in memory.
 */
async function robotoFaces() {
  const faces = [];
  for (const [name, weight] of ROBOTO_FACES) {
    const res = await fetch(`${creds.origin}/static/fonts/roboto/Roboto-${name}.woff2`);
    if (!res.ok) fail(`HA's Roboto ${name}: HTTP ${res.status}`);
    faces.push({ family: 'Roboto', weight, data: Buffer.from(await res.arrayBuffer()).toString('base64') });
  }
  return faces;
}

/**
 * Inter for a theme that names it (`Vitro Glass`'s font family): the variable Inter 4.001 Vitro draws with, the
 * file the app bundles (`core/src/main/res/font/inter.ttf`, its license and source in THIRD-PARTY-NOTICES.md),
 * pinned by SHA-256. Without it the page takes whatever Inter the capture host has installed: a static Inter
 * collection resolves every weight under 400 to Inter Thin, and HA's light text came out hairline-thin. One face for
 * the whole weight axis; Chromium sets the optical size from the font size, as Vitro does (Inter.opticalSize).
 */
function interFace() {
  let bytes;
  try { bytes = interBytes(); } catch (e) { fail(e.message); }
  return { family: 'Inter', weight: '100 900', data: bytes.toString('base64') };
}

async function newPage(browser, frame, dark, now, cardModUrl, tz, fonts, captureEnv) {
  const ctx = await newCaptureContext(browser, {
    viewport: { width: frame.width, height: frame.height }, deviceScaleFactor: frame.density,
    // A touch frame's browser has a coarse pointer, which HA's chart legend styles for (40 px rows).
    hasTouch: frame.input === 'touch',
    timezoneId: tz, locale: 'en-US', reducedMotion: 'reduce',
  });
  // Every page starts as a fresh browser's: HA's frontend keeps the last language it applied in localStorage
  // (`selectedLanguage`), and a case with no language of its own must not inherit the one before it.
  await ctx.addInitScript(() => { try { localStorage.removeItem('selectedLanguage'); } catch {} });
  // The devices chart writes whether it's bars or a donut as it starts, and the next page would start from that.
  await ctx.addInitScript(() => {
    const { setItem } = Storage.prototype;
    Storage.prototype.setItem = function (key, value) { if (!String(key).startsWith('energy-devices-')) setItem.call(this, key, value); };
  });
  // apexcharts-card keeps each series' history in IndexedDB and, on the next load, only asks for what came after it:
  // the cases of one page would share it. Dropped before each load's scripts run (the card's open waits for it).
  await ctx.addInitScript(() => { try { indexedDB.deleteDatabase('apexchart-card'); } catch {} });
  // Before anything else in the page (see robotoFaces and interFace). A face added from bytes is ready without a
  // request, and wins over a system font of the same name.
  await ctx.addInitScript(installCaptureFonts, { faces: fonts, captureEnv });
  await ctx.addInitScript(([origin, token, dark, now, cardModUrl, css]) => {
    // Vitro's clock gets the same instant (refs/*.json "now"): the page's clock stands still.
    const RealDate = Date;
    class FixedDate extends RealDate {
      constructor(...a) { if (a.length) super(...a); else super(now); }
      static now() { return now; }
    }
    window.Date = FixedDate;
    // Everything below is for HA's own page: never a frame a dashboard embeds (an iframe or webpage card).
    if (window.top !== window || location.origin !== origin) return;
    try {
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: token, token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: RealDate.now() + 1e12, refresh_token: 'x' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
      localStorage.setItem('selectedTheme', JSON.stringify({ theme: 'default', dark }));
    } catch (e) {}
    // card-mod first, as `frontend: extra_module_url` loads it on the panels: otherwise styling races.
    if (cardModUrl) {
      const add = () => { const sc = document.createElement('script'); sc.type = 'module'; sc.src = cardModUrl; (document.head || document.documentElement).appendChild(sc); };
      if (document.documentElement) add(); else document.addEventListener('DOMContentLoaded', add);
    }
    setInterval(() => {
      const sr = (el) => el && el.shadowRoot;
      const ha = document.querySelector('home-assistant');
      const main = sr(ha) && sr(ha).querySelector('home-assistant-main');
      const panel = sr(main) && sr(main).querySelector('ha-panel-lovelace');
      const hui = sr(sr(panel) && sr(panel).querySelector('hui-root'));
      if (hui && !hui.querySelector('style#gw-kiosk')) {
        const st = document.createElement('style'); st.id = 'gw-kiosk'; st.textContent = css; hui.appendChild(st);
      }
    }, 100);
  }, [creds.origin, creds.token, dark, now, cardModUrl, HUI_CSS]);
  // A case's fixture stylesheets and fonts: answered here, never by HA.
  const fixturesDir = join(corpusRoot, 'fixtures');
  await ctx.route((url) => url.origin === creds.origin && url.pathname.startsWith(FIXTURE_PREFIX), async (route) => {
    const hit = fixtureBody(fixturesDir, new URL(route.request().url()).pathname);
    if (!hit) return route.fulfill({ status: 404, body: '' });
    return route.fulfill({ status: 200, contentType: hit.type, body: hit.body });
  });
  const page = await ctx.newPage();
  if (frame.input === 'touch') touchPages.add(page);
  page.on('pageerror', (e) => log(`  pageerror: ${scrubText(e.message, creds).slice(0, 200)}`));
  const graphs = wsRecorder({ fake: fakeMode });
  // HA's REST history (mini-graph-card reads it this way): recorded with the WebSocket calls, answered or not.
  const restCalls = new Map();
  page.on('request', (req) => {
    if (!req.url().startsWith(creds.origin + '/api/history/period')) return;
    const request = restHistoryRequest(req.url());
    if (request) restCalls.set(req, graphs.push({ request, events: [] }));
  });
  page.on('requestfinished', async (req) => {
    const call = restCalls.get(req);
    if (!call) return;
    restCalls.delete(req);
    try {
      const res = await req.response();
      if (res && res.ok()) call.result = await res.json();
      else call.error = { code: `http_${res ? res.status() : 'none'}` };
    } catch (e) {
      call.error = { code: 'unreadable', message: String(e.message || e) };
    }
  });
  page.on('requestfailed', (req) => {
    const call = restCalls.get(req);
    if (!call) return;
    restCalls.delete(req);
    call.error = { code: 'failed' };
  });
  const states = recordStates(page, graphs);
  const images = recordImages(page);
  return { ctx, page, states, images, graphs };
}

/** The pages of touch frames (`hasTouch`), whose screenshots must keep HA's coarse-pointer styling. */
const touchPages = new WeakSet();

/**
 * A screenshot of the whole page, for the settle loop's comparisons. Playwright's `fullPage` draws beyond the window,
 * and that turns touch emulation off: HA's page would be drawn for a fine pointer (the chart legend's 24 px rows). On
 * a touch frame the window grows to the page for a plain screenshot instead, then goes back. The reference's own PNG
 * is taken by [captureShot], in the one layout its slots and texts are measured in.
 */
async function fullShot(page, opts) {
  if (!touchPages.has(page) || touchOff.has(page)) return page.screenshot({ ...opts, fullPage: true });
  const vp = page.viewportSize();
  const h = await page.evaluate(() => Math.ceil(document.documentElement.scrollHeight));
  const grow = h > vp.height;
  if (grow) await page.setViewportSize({ width: vp.width, height: h });
  try {
    return await page.screenshot(opts);
  } finally {
    if (grow) await page.setViewportSize(vp);
  }
}

/** The window each grown page had ([growTo]), to put back. */
/** The pages whose pointer is on a tapped card ([restoreWindow]). */
const tapped = new Set();
const grownPages = new WeakMap();

/** Grows [page]'s window to [height] CSS px (`grow` capture mode), remembering the panel's own. */
async function growTo(page, height) {
  const vp = grownPages.get(page) ?? page.viewportSize();
  grownPages.set(page, vp);
  await page.setViewportSize({ width: vp.width, height });
}

/** Touch pages whose touch emulation is off for a pinned page's capture (`pinned` mode). */
const touchOff = new WeakSet();

/** One DevTools session per touch page, kept open: an override goes away with the session that set it. */
const touchSessions = new WeakMap();

/** Turns [page]'s touch emulation on or off (HA's coarse or fine pointer). */
async function setTouch(page, on) {
  let cdp = touchSessions.get(page);
  if (!cdp) {
    cdp = await page.context().newCDPSession(page);
    touchSessions.set(page, cdp);
  }
  await cdp.send('Emulation.setTouchEmulationEnabled', on ? { enabled: true, maxTouchPoints: 1 } : { enabled: false });
}

/**
 * Puts a page back the way the panel has it, once a case's reference is taken: a grown window back to the panel's
 * size, and touch emulation back on after a pinned page's full-page shot turned it off.
 */
async function restoreWindow(page) {
  // Off the card a `card_tap` clicked: the page is the next case's too, and its card would stand under the pointer.
  if (tapped.delete(page)) await page.mouse.move(0, 0);
  const vp = grownPages.get(page);
  if (vp) {
    grownPages.delete(page);
    await page.setViewportSize(vp);
  }
  if (touchOff.has(page)) {
    touchOff.delete(page);
    await setTouch(page, true);
  }
}

/**
 * The reference's PNG, in the layout the case's slots and texts are measured in ([mode], `lib/pointer.mjs`). A touch
 * capture checks HA's page still has its coarse pointer and fails the case otherwise. A pinned page was settled again
 * with touch emulation off before anything was measured, so its slots, PNG and texts all describe the fine-pointer
 * layout its reference records.
 */
async function captureShot(page, mode, opts) {
  if (mode === 'mouse' || mode === 'pinned') return page.screenshot({ ...opts, fullPage: true });
  // An open dialog: the window as it shows it, never a full page (lib/pointer.mjs).
  if (mode === 'dialog') return page.screenshot(opts);
  if (!(await page.evaluate(() => matchMedia('(pointer: coarse)').matches))) {
    throw new Error('a touch frame\'s page lost its coarse pointer: HA would draw it for a mouse');
  }
  return page.screenshot(opts);
}

/** Waits until the slots exist and two screenshots 400 ms apart are the same (animations, images, fonts). */
/**
 * Stops the page's CSS animations, transitions and Web Animations, in the document and every shadow root: a finite
 * one jumps to its end, an infinite one is cancelled. Run before the card is measured and
 * again before each screenshot and text read, so the PNG, the slots and the texts show one still frame (the
 * screenshot's own `animations: 'disabled'` resumes them afterwards).
 */
const FREEZE_JS = () => {
  // The document's animations and every shadow root's (document.getAnimations() may leave those out), walked down
  // through each open shadow root.
  const roots = [document];
  for (let i = 0; i < roots.length; i++) {
    for (const el of roots[i].querySelectorAll('*')) if (el.shadowRoot) roots.push(el.shadowRoot);
  }
  const seen = new Set();
  for (const root of roots) {
    for (const a of root.getAnimations ? root.getAnimations() : []) {
      if (seen.has(a)) continue;
      seen.add(a);
      try {
        const t = a.effect && a.effect.getComputedTiming();
        if (t && t.iterations === Infinity) a.cancel(); else a.finish();
      } catch {}
    }
  }
};

/**
 * Runs in the page: HA's media-control cards whose artwork isn't as wide as the card is tall yet. The card measures
 * itself on its first draw and then on its ResizeObserver, which it attaches only if that first draw had an `ha-card`.
 * In the capture a card can draw before its entity's state arrives (an `hui-warning`, no `ha-card`), so its observer
 * never watches the card it draws once the state is there: the art keeps the first, wrong measure (165 px on a 201 px
 * card). A fresh HA page, which has the states before the card draws, re-measures. Such a card is attached again
 * once (`connectedCallback` attaches the observer to the drawn card, as when HA shows a cached view again), and the
 * capture waits for the measure. Returns the cards still waiting.
 */
const MEDIA_MEASURE_JS = () => {
  const waiting = [];
  const walk = (root) => {
    for (const el of root.querySelectorAll('*')) {
      if (el.shadowRoot) walk(el.shadowRoot);
      if (el.localName !== 'hui-media-control-card' || !el.shadowRoot) continue;
      const card = el.shadowRoot.querySelector('ha-card');
      const art = el.shadowRoot.querySelector('.image');
      if (!card || !art || !el.isConnected) continue;
      if (parseFloat(art.style.width) === card.offsetHeight) continue;
      waiting.push(`${card.offsetWidth}x${card.offsetHeight} art ${art.style.width}`);
      if (el.__gwMeasured) continue;
      el.__gwMeasured = true;
      const parent = el.parentNode;
      const next = el.nextSibling;
      parent.removeChild(el);
      parent.insertBefore(el, next);
    }
  };
  walk(document);
  return waiting;
};

/** Waits (5 s at most) until every media-control card measured the card it draws (MEDIA_MEASURE_JS). */
async function awaitMediaMeasure(page) {
  const t0 = Date.now();
  let waiting = await page.evaluate(MEDIA_MEASURE_JS);
  while (waiting.length) {
    if (Date.now() - t0 > 5000) throw new Error(`media-control card never measured its height: ${waiting.join(', ')}`);
    // The card's observer measures 250 ms after the last resize (HA's debounce).
    await page.waitForTimeout(300);
    waiting = await page.evaluate(MEDIA_MEASURE_JS);
  }
}

/**
 * A masonry view laid out by its cards' settled sizes, as the device run's web side has it (lib/devicepage.mjs,
 * masonrySettle): HA's first pass weighs a card inside a container without its state object, any later pass with it,
 * and Vitro places the settled layout. When HA's columns differ from what the settled sizes give, HA lays the view out
 * again through its own `card-updated` (at most three times a page). Pages without a masonry view are left alone.
 */
async function settleMasonry(page) {
  const run = `(${masonrySettle})({}).then((m) => ({ pending: m.pending, relayouts: m.relayouts }))`;
  for (let i = 0; i < 4; i++) {
    const m = await page.evaluate(run);
    if (!m.pending) return;
    await page.waitForTimeout(500);
  }
}

/**
 * Waits until no camera stream on the page is still connecting, 10 s at most (lib/camerahold.mjs): HA's HLS player
 * plays only once its master playlist answers, after two 1 s segments, so a screenshot right away showed "Connecting"
 * over a stream that was about to play (#2943). One that never connects is captured as HA draws it.
 */
async function awaitCameraStreams(page, since) {
  const t0 = Date.now();
  for (;;) {
    const connecting = await page.evaluate(camerasConnecting);
    // A stream in a codec this browser can't play (a still with no VP9 rendition) never connects: the case fails,
    // naming it, before the wait runs out (#2943 review). Only the fake HA reports codecs; a real HA has the 10 s rule.
    if (connecting.length) {
      const gaps = await cameraCodecGaps(fetch, creds.origin, connecting, { fake: fakeMode, since, waitStart: t0 });
      if (gaps.length) {
        throw new Error(`the host browser plays no H.264, and the fake HA streamed ${gaps.join(', ')}: give each ` +
          "camera still a VP9 rendition in the corpus's fixtures/videos (tools/vitro-parity/still_video.py)");
      }
    }
    if (streamWaitDone(connecting.length, Date.now() - t0)) return;
    await page.waitForTimeout(250);
  }
}

async function settle(page, expectType, timeoutMs, plain = false, errorCardOk = false, goneOk = false, panel = null) {
  const t0 = Date.now();
  // A camera player the last case held (below) gets HA's own overlay behaviour back first.
  await page.evaluate(releaseCameraControls);
  let info;
  let errorSince = 0;
  let goneSince = 0;
  while (Date.now() - t0 < timeoutMs) {
    info = await page.evaluate(SLOTS_JS);
    // After an in-app navigation the last view's card can linger for a moment: wait for this case's card.
    if (info.slots.length && (!expectType || info.slots[0].type === expectType)) break;
    // [goneOk]: after a transition HA may hide the card (a conditional card whose condition core now says fails):
    // no card at all, once that has lasted 2 s, is HA's drawing of the change.
    if (goneOk && !info.slots.length) {
      goneSince ||= Date.now();
      if (Date.now() - goneSince > 2000) { expectType = null; break; }
    } else goneSince = 0;
    // A generated case whose config HA refuses (a branch sweep's arm that leaves out a required field): HA's error
    // card is HA's drawing of it, once it has stayed for 5 s (a custom card's script still loading shows it briefly).
    if (errorCardOk && info.slots[0]?.type === 'hui-error-card') {
      errorSince ||= Date.now();
      if (Date.now() - errorSince > 5000) { expectType = 'hui-error-card'; break; }
    } else errorSince = 0;
    // A real dashboard can legitimately show no card (everything hidden by conditions, e.g. a night mode).
    if (!expectType && Date.now() - t0 > 8000) break;
    await page.waitForTimeout(250);
  }
  if (expectType && info.slots[0]?.type !== expectType) throw new Error(`expected <${expectType}>, the page shows <${info.slots[0]?.type}>`);
  // A native panel's strings and rows (#3017): raw states hold still as well as HA's own. Every settle of a case
  // passes its panel, after a transition or a grow too (Codacy r4981175750).
  await awaitPanelReady(page, panel);
  await page.evaluate(async () => { await document.fonts.ready; });
  await page.waitForTimeout(800);
  await awaitMediaMeasure(page);
  await settleMasonry(page);
  await awaitCameraStreams(page, t0);
  let prev = null;
  for (let i = 0; i < 8; i++) {
    await page.evaluate(FREEZE_JS);
    // HA's camera overlay hidden and held, as the device run captures it (lib/camerahold.mjs, #2943).
    await page.evaluate(holdCameraControls);
    // CSS animations, transitions and Web Animations stopped at their end state, so a card that animates despite
    // reduced motion doesn't leave an arbitrary frame (timers and requestAnimationFrame still run).
    // [plain]: the window as it is (an open dialog's size follows the window, which a grown one would change).
    const shot = plain ? await page.screenshot({ animations: 'disabled' }) : await fullShot(page, { animations: 'disabled' });
    if (prev && shot.equals(prev)) {
      await page.evaluate(FREEZE_JS);
      return { info: await page.evaluate(SLOTS_JS), stable: true };
    }
    prev = shot;
    await page.waitForTimeout(400);
  }
  await page.evaluate(FREEZE_JS);
  return { info: await page.evaluate(SLOTS_JS), stable: false };
}

function clipFor(slot, info) {
  const x = Math.max(0, Math.floor(slot.x - MARGIN));
  const y = Math.max(0, Math.floor(slot.y - MARGIN));
  const r = Math.min(info.docW, Math.ceil(slot.x + slot.w + MARGIN));
  const b = Math.min(info.docH, Math.ceil(slot.y + slot.h + MARGIN));
  return { x, y, width: r - x, height: b - y };
}

/**
 * The instant the page's clock (and Vitro's clock card) shows: the most recent 10:08:00 in HA's time zone. A fixed
 * time of day keeps the clock's digits, and so its score, the same from one capture to the next.
 */
function pinnedNow(timeZone) {
  const t = Date.now();
  const parts = Object.fromEntries(new Intl.DateTimeFormat('en-US', { timeZone, hour: 'numeric', minute: 'numeric', second: 'numeric', hourCycle: 'h23' })
    .formatToParts(new Date(t)).filter((p) => p.type !== 'literal').map((p) => [p.type, +p.value]));
  const sinceMidnight = (parts.hour * 60 + parts.minute) * 60 + parts.second;
  const back = (sinceMidnight - (10 * 60 + 8) * 60 + 86400) % 86400;
  return t - (t % 1000) - back * 1000;
}

/**
 * Starts the fake HA (fakeha.py with fakehome.py) on a free port of 127.0.0.1 and hands it the corpus's shared inputs
 * (home.json), the harness dashboard and the fixtures folder. Sets [creds] to it (a random token: the fake accepts
 * any, and a random one never meets a word in a card that the redaction would then hide). Returns its "now" (ms).
 */
async function startFake(cases) {
  const tools = join(ROOT, 'tools');
  const script = `import sys; sys.path[:0] = ${JSON.stringify([join(tools, 'perf'), join(tools, 'vitro-parity')])}
import fakeha, fakehome
srv = fakeha.serve(0, harness=False, home=fakehome)
print("serving on", srv.server_address[1], flush=True)
srv.serve_forever()`;
  const child = spawn(process.env.PYTHON || 'python3', ['-c', script], { stdio: ['ignore', 'pipe', 'pipe'] });
  fakeChild = child;
  const port = await new Promise((ok, no) => {
    let out = '';
    const t = setTimeout(() => no(new Error(`the fake HA didn't start in 300 s (the first run fetches HA's frontend):\n${out}`)), 300000);
    const on = (d) => { out += d; const m = out.match(/serving on (\d+)/); if (m) { clearTimeout(t); ok(+m[1]); } };
    child.stdout.on('data', on);
    child.stderr.on('data', on);
    child.on('exit', (code) => { clearTimeout(t); no(new Error(`the fake HA exited (${code}):\n${out}`)); });
  });
  creds = { origin: `http://127.0.0.1:${port}`, token: randomBytes(16).toString('hex') };
  const homeFile = join(corpusRoot, 'home.json');
  if (!existsSync(homeFile)) fail(`no ${homeFile}: the fake HA's shared inputs (now, config, themes, user)`);
  const home = JSON.parse(readFileSync(homeFile, 'utf8'));
  fakeHomeProfile = home.user_data?.language ?? null;
  const dashboard = harnessConfig(cases);
  for (const c of cases) {
    const start = warmup(c.id, c.warmup_card);
    if (start) dashboard.views.push(start.view);
  }
  dashboard.views = dashboard.views.map((view) => fixtureFrames(view, port));
  // Its browser (Playwright's HeadlessChrome) plays no H.264: the camera stills' HLS in VP9 (#2943). The device run
  // asks for no codec, and keeps H.264.
  const res = await fakePost('/vitro-parity/home', { ...home, fixtures_dir: join(corpusRoot, 'fixtures'), dashboard, stream_codec: 'vp9' });
  log(`fake HA on 127.0.0.1, frontend pinned (tools/vitro-parity/frontend_pin.py), now ${new Date(res.now * 1000).toISOString()}`);
  return Math.round(res.now * 1000);
}

async function fakePost(path, body) {
  const r = await fetch(creds.origin + path, { method: 'POST', body: JSON.stringify(body), headers: { 'Content-Type': 'application/json' } });
  if (!r.ok) throw new Error(`fake HA ${path}: HTTP ${r.status} ${await r.text()}`);
  return r.json();
}

/**
 * The `language` user data HA's page draws a case with (language, number_format, time_format, …), or null for a
 * user with no profile. On the fake, as fakehome.user_data answers it: the case fixture's `user_data.language` when
 * the case sets that key (null included), else home.json's. On a real HA, the signed-in account's own (read once).
 */
let realProfile = null;
let fakeHomeProfile = null;
function profileLocale(c) {
  const own = c.fixture?.user_data;
  const v = !fakeMode ? realProfile
    : (own && typeof own === 'object' && Object.prototype.hasOwnProperty.call(own, 'language') ? own.language : fakeHomeProfile);
  return v && typeof v === 'object' ? v : null;
}

/**
 * Points the fake HA at one case: its states, registries and data come from the case's `fixture` from now on, and its
 * own theme ([caseTheme] over HA's [themes]) is one of HA's themes until the next case.
 */
async function fakeCase(c, themes) {
  if (!c.fixture || typeof c.fixture !== 'object') throw new Error('no `fixture` in the case: the fake HA has nothing to serve it (see the README, "Fixtures")');
  const own = caseDeclarations([c], themes);
  // More Info's camera with the access token its MJPEG stream needs, as the device batches give it (#2938).
  return fakePost('/vitro-parity/case', { id: c.id, fixture: withMjpegToken(c.more_info, c.fixture), themes: own });
}

const round = (v) => Math.round(v * 100) / 100;
const roundRect = (r) => Object.fromEntries(Object.entries(r).map(([k, v]) => [k, typeof v === 'number' ? round(v) : v]));

async function capture() {
  const fakeNow = fakeMode ? await startFake(loadCasesAll()) : null;
  const ha = await connect(creds);
  // A real HA's user draws in their own profile's language and formats (read only).
  if (!fakeMode) realProfile = (await ha.call({ type: 'frontend/get_user_data', key: 'language' }).catch(() => null))?.value ?? null;
  const [haConfig, themes, resources] = await Promise.all([
    ha.call({ type: 'get_config' }), ha.call({ type: 'frontend/get_themes' }), ha.call({ type: 'lovelace/resources' }),
  ]);
  const cardModUrl = resources.map((r) => r.url).find((u) => /card-mod\.js/.test(u)) || null;
  // The display data Vitro reads live (HaDisplay): fetched once, cut down per case.
  // The fake HA's registries are the current case's: fetched again for each case (loadRegistries).
  let registry, devices, areas, floors;
  const loadRegistries = async () => {
    [registry, devices, areas, floors] = await Promise.all([
      ha.call({ type: 'config/entity_registry/list_for_display' }),
      ha.call({ type: 'config/device_registry/list' }),
      ha.call({ type: 'config/area_registry/list' }),
      ha.call({ type: 'config/floor_registry/list' }).catch(() => []),
    ]);
  };
  await loadRegistries();
  const displayCache = new Map();
  // Translations are in the case's language: the one its user's profile sets (fixture `user_data.language`), as
  // HA's page asks for them, else English.
  let language = 'en';
  const fetchDisplay = async (type, category, names) => {
    const lang = type === 'frontend/get_translations' ? language : '';
    const want = names.filter((n) => !displayCache.has(`${type}|${category}|${n}|${lang}`));
    if (want.length) {
      const res = await ha.call({ type, category, integration: want, ...(lang ? { language: lang } : {}) });
      for (const n of want) {
        let mine;
        if (type === 'frontend/get_icons') mine = res.resources?.[n];
        else mine = Object.fromEntries(Object.entries(res.resources || {}).filter(([k]) => k.startsWith(`component.${n}.`)));
        displayCache.set(`${type}|${category}|${n}|${lang}`, mine);
      }
    }
  };
  const displayFor = async (ids, shown, areaIds, targets) => {
    const first = buildDisplay(ids, registry, devices, () => undefined, () => undefined);
    const { domains, platforms } = first.requested;
    await fetchDisplay('frontend/get_icons', 'entity_component', domains);
    await fetchDisplay('frontend/get_icons', 'entity', platforms);
    await fetchDisplay('frontend/get_translations', 'entity_component', domains);
    await fetchDisplay('frontend/get_translations', 'entity', platforms);
    const deviceClasses = Object.fromEntries(Object.entries(shown).map(([id, st]) => [id, st.a?.device_class]).filter(([, dc]) => dc));
    return buildDisplay(ids, registry, devices,
      (category, n) => displayCache.get(`frontend/get_icons|${category}|${n}|`),
      (category, n) => displayCache.get(`frontend/get_translations|${category}|${n}|${language}`), deviceClasses, areas, areaIds, floors, targets);
  };
  if (!cardModUrl) log('card-mod is not a Lovelace resource: card_mod styles will not apply in HA');
  const cases = loadCases();
  // A case's own theme is served by the fake HA (#3438): a real HA has only the themes its owner made.
  for (const c of cases) if ((caseTheme(c) || c.profile_vars) && !fakeMode) fail(`${c.id}: \`theme_vars\` needs the fake HA (capture.mjs capture), which serves the case's own theme`);
  const wantedFile = args.templates || join(ROOT, 'engines', 'engine-vitro', 'build', 'vitro-parity', committed ? 'templates-wanted.json' : 'templates-wanted-local.json');
  const wanted = existsSync(wantedFile) ? JSON.parse(readFileSync(wantedFile, 'utf8')) : {};
  const uncollected = notCollected(cases, wanted);
  if (uncollected) fail(uncollected);

  const refs = join(corpusRoot, 'refs');
  mkdirSync(refs, { recursive: true });
  const shared = buildSharedRef({
    fake: fakeMode,
    haVersion: haConfig.version,
    haConfig: { time_zone: haConfig.time_zone, unit_system: haConfig.unit_system, language: haConfig.language, currency: haConfig.currency, location_name: 'Home' },
    themes,
  });
  const sharedText = scrubText(JSON.stringify(shared, null, 1), creds);
  if (committed) checkDenylist(sharedText, 'refs/shared.json');
  // Every reference is drawn with these inputs (themes, config): a partial refresh can't change them under the
  // references it leaves alone. Written only after the whole capture succeeds.
  const sharedFile = join(refs, 'shared.json');
  // Only the default release's refresh writes refs/shared.json; an older release's references record their own HA
  // version, and share the config and themes the default's capture wrote.
  const ownShared = release === DEFAULT_RELEASE;
  const partial = Boolean(args.cases || args.frames) || !ownShared;
  // The capture environment's revision (#1869): each reference records its own, and each case's reference stands
  // alone, so a partial refresh goes ahead beside older ones and says how many there are. It refuses only to leave
  // one case at different revisions on different frames (--frames).
  const revisionOf = (id, frame) => {
    const file = join(refs, frame, `${id}.json`);
    return existsSync(file) ? refCaptureEnv(JSON.parse(readFileSync(file, 'utf8'))) : null;
  };
  const frameNames = allFrames.map((f) => f.id);
  const groups = captureGroups({ cases: cases.filter(needsReference), allFrames: frameNames, revisionOf, args });
  if (partial) {
    for (const [current, members] of groups) {
      const mix = frameMixRefusal({ cases: members, selected: frameIds, allFrames: frameNames, revisionOf, current });
      if (mix) fail(`capture.mjs capture: ${mix}`);
    }
    const revisions = allFrames.flatMap((f) => (existsSync(join(refs, f.id)) ? readdirSync(join(refs, f.id)) : [])
      .filter((n) => n.endsWith('.json')).map((n) => revisionOf(n.slice(0, -5), f.id)));
    const note = captureEnvNote(revisions, args['capture-env'] ? Number(args['capture-env']) : undefined);
    if (note) log(note);
  }
  // HA's version, config and themes, not the capture environment's revision: a stamp alone changes nothing drawn.
  if (ownShared && partial && existsSync(sharedFile) && sharedInputsDiffer(readFileSync(sharedFile, 'utf8'), JSON.parse(sharedText))) {
    fail('HA\'s shared inputs (version, config or themes) changed since the references were taken: run a full --refresh, without --cases or --frames');
  }

  const fonts = [...await robotoFaces(), interFace()];
  // The fake HA's fixed now (home.json); a real HA's pinned 10:08.
  const now = fakeNow ?? pinnedNow(haConfig.time_zone);
  let failures = 0;
  // Browser flags apply to the whole process. Finish one revision before launching the next.
  for (const [captureEnv, members] of groups) {
    const browser = await launchForCapture(captureEnv);
    try {
      await checkCaptureEnv(browser, captureEnv);
      for (const frame of frames) await captureFrame(browser, captureEnv, members, frame);
    } finally {
      await browser.close();
    }
  }

  async function captureFrame(browser, captureEnv, members, frame) {
    for (const dark of [true, false]) {
      const group = members.filter((c) => (!c.frames || c.frames.includes(frame.id)) && (c.dark ?? true) === dark);
      if (!group.length) continue;
      const { ctx, page, states, images, graphs } = await newPage(browser, frame, dark, now, cardModUrl, haConfig.time_zone, fonts, captureEnv);
      let loaded = false;
      let kept = [];
      for (const c of group) {
        const t0 = Date.now();
        images.failed.clear();
        // The history and statistics this case's cards ask for, from its navigation on.
        graphs.reset();
        try {
          // A panel case opens its own URL on HA (`/history?entity_id=…&start_date=…&end_date=…`).
          const path = c.panel ?? (c.card || c.view_config ? `/${HARNESS}/${c.id}` : `/${c.dashboard}/${c.view}`);
          const resources = fixtureResources(c);
          const refused = onlyFake(c, fakeMode);
          if (refused) throw new Error(refused);
          // The fake HA serves this case's fixture from now on; its page loads afresh (new states, new registries).
          const selected = fakeMode ? await fakeCase(c, themes.themes) : null;
          if (fakeMode) await loadRegistries();
          // Each fake panel mounts with its own four recorder preferences, including an empty set.
          // Use an inert same-origin document before HA's decorators read storage.
          if (fakeMode && c.panel) {
            await page.goto(creds.origin + '/static/icons/favicon-16x16.png');
            await page.evaluate((values) => {
              for (const key of ['historySourceFilters', 'logbookSourceFilters', 'historyPickedValue', 'logbookPickedValue']) {
                if (values?.[key]) localStorage.setItem(key, JSON.stringify(values[key]));
                else localStorage.removeItem(key);
              }
            }, c.recorder);
          }
          // What the case's page keeps in localStorage (`storage`) is gone again before the next case's.
          if (fakeMode && (c.storage || kept.length)) {
            await page.goto(creds.origin + '/static/icons/favicon-16x16.png');
            await page.evaluate(([old, values]) => {
              for (const key of old) localStorage.removeItem(key);
              for (const [key, value] of Object.entries(values)) localStorage.setItem(key, value);
            }, [kept, c.storage || {}]);
            kept = Object.keys(c.storage || {});
            // The page drops every write of these (see the init script): the case's would be gone without a word.
            const dropped = kept.filter((key) => key.startsWith('energy-devices-'));
            if (dropped.length) throw new Error(`\`storage\` can't hold ${dropped.join(', ')}: the capture keeps the devices charts' own settings out`);
          }
          const userLocale = profileLocale(c);
          language = userLocale?.language || 'en';
          // A case with its own stylesheets gets a page of its own, and the next case a fresh one: what a sheet
          // declares (a font) stays in the page it was added to.
          // A More Info case too: its dialog stays open on the page, so it starts from a fresh one and leaves it.
          // A panel case too: HA's panel reads its URL as it starts, and the next case starts from the harness again.
          if (fakeMode || !loaded || c.dashboard || resources.length || c.more_info || c.panel) {
            const start = fakeMode && warmup(c.id, c.warmup_card);
            await openCaptureDocument(page, creds.origin + (start ? start.navigation.from : path), fakeMode);
            if (start) await navigateFromWarmup(page, start.navigation, graphs);
            loaded = !c.dashboard && !resources.length && !c.more_info && !c.panel;
          } else {
            await page.evaluate((p) => { history.pushState(null, '', p); window.dispatchEvent(new CustomEvent('location-changed', { detail: { replace: false } })); scrollTo(0, 0); }, path);
          }
          // A comparison (`energy_compare`) once the card has its data, as the energy date picker's menu asks for one.
          if (c.energy_compare) {
            const collections = `(() => { const k = document.querySelector('home-assistant')?.hass?.connection; return k ? Object.keys(k).filter((x) => x.startsWith('_energy_')).map((x) => k[x]) : []; })()`;
            await page.waitForFunction(`${collections}.length && ${collections}.every((x) => x.state)`, null, { timeout: 15000 });
            await page.evaluate(`${collections}.forEach((x) => { x.setCompare(${JSON.stringify(c.energy_compare)}); x.refresh(); })`);
            // It stays on in the page's collection, which another case's card would find: the next case gets a page of its own.
            loaded = false;
          }
          if (resources.length) {
            // As HA's loadLovelaceResources does for `type: css`: a <link rel=stylesheet> in <head>, per resource.
            await page.evaluate(async (urls) => {
              await Promise.all(urls.map((href) => new Promise((ok, fail) => {
                const link = document.createElement('link');
                link.rel = 'stylesheet';
                link.type = 'text/css';
                link.onload = ok;
                link.onerror = () => fail(new Error(`fixture stylesheet ${href} didn't load`));
                link.href = href;
                document.head.appendChild(link);
              })));
            }, resources.map((r) => new URL(r.url, creds.origin).toString()));
          }
          // A panel case's "config" is its URL, decoded: the entity ids in it are the ones its page reads.
          const config = c.panel ? { panel: decodeURIComponent(c.panel) } : c.card ?? c.view_config ?? JSON.parse(readFileSync(join(corpusRoot, 'dashboards', `${c.dashboard}.json`), 'utf8'));
          // A config with auto-entities, or a panel's picker, keeps every state the page held, in its order
          // (followsAllEntities).
          const allStates = Boolean(fakeMode && c.recorder) || followsAllEntities(config, c.panel_action);
          const outDir = join(refs, frame.id);
          mkdirSync(outDir, { recursive: true });
          let info, stable, clip, slots, png, texts, templates, ids, drawnStates, drawn, display, drawnGraphs, loadedAtShot, mode;
          let statesBefore = null;
          // A transition case's card as it was drawn before the change: where the capture crops if HA then hides it.
          let clipBefore = null;
          // The PNG, its texts and the states saved with them must be one instant: an entity that changes while
          // they're taken makes the pair disagree, so the capture starts over (three tries).
          for (let attempt = 1; ; attempt++) {
            // A window an earlier attempt (or a failed case) grew goes back to the panel's size first.
            await restoreWindow(page);
            // A retry after the change meets the page as the change left it: a card HA hid stays hidden.
            ({ info, stable } = await settle(page, c.card ? cardElement(c.card) : panelElement(c), c.dashboard ? 20000 : 15000, Boolean(c.more_info), errorCardOk(c), Boolean(statesBefore), c.panel));
            // A transition case (`transition`: a change pushed after the first render): the card drew its first states; the fake HA now
            // changes them (an entity going unavailable, coming back, removed, added, a control's state) and the
            // page draws again. The states before are kept, so Vitro draws the same change.
            if (c.transition && fakeMode && !statesBefore) {
              const before = referencedEntities(config, states);
              for (const id of Object.keys(c.transition.states)) before.add(id);
              if (allStates) for (const id of Object.keys(states)) before.add(id);
              statesBefore = snapshotStates(states, before, allStates);
              if (c.card && info.slots.length) clipBefore = clipFor(info.slots[0], info);
              await fakePost('/vitro-parity/transition', { states: c.transition.states });
              await page.waitForTimeout(300);
              ({ info, stable } = await settle(page, c.card ? cardElement(c.card) : null, 15000, false, errorCardOk(c), true, c.panel));
            }
            // A More Info case (#885): the dialog opens over the card's view, as a tap on the card opens it, and settles.
            if (c.more_info) {
              await openMoreInfo(page, c.more_info);
              if (c.more_info_light_color) {
                await page.waitForFunction(moreInfoDialog, { moreInfoLightColor: true }, { timeout: 10000 });
              }
              if (Array.isArray(c.more_info_clean_areas)) await openVacuumCleanAreas(page, c.more_info_clean_areas);
              // A two-way camera's Talk state (#2880): its player's events, as the device run's probe sends them.
              if (c.more_info_camera_talk) {
                await page.waitForFunction(moreInfoDialog, { moreInfo: c.more_info, moreInfoCameraTalk: c.more_info_camera_talk }, { timeout: 15000, polling: 100 });
              }
              // Over a case's own view with no card (`view_config`, #3056) there is no card to wait for: the dialog is
              // the page, as the first settle found it.
              ({ stable } = await settle(page, c.card ? cardElement(c.card) : null, 15000, true, false, false, c.panel));
            }
            // A graph waits on one-shot answers (the statistics card asks for statistics after its metadata): a call
            // still unanswered means the card isn't drawn yet. Wait for them (10 s at most), then settle again.
            const pending = () => [...pendingOneShots(graphs.calls), ...pendingFirstEvents(graphs.calls)];
            if (pending().length) {
              const w0 = Date.now();
              while (pending().length && Date.now() - w0 < 10000) await page.waitForTimeout(100);
              const left = pending();
              if (left.length) throw new Error(`graph call(s) never answered: ${left.join(', ')}`);
              if (attempt >= 3) throw new Error('graph answers kept arriving during the capture (3 tries)');
              log(`${frame.id}/${c.id}: a graph answer arrived after the page settled: again`);
              continue;
            }
            // On a touch panel, a page taller than the window is measured and shot in a window grown to it: the PNG,
            // the slots and the texts below all describe that one layout (lib/pointer.mjs).
            mode = captureMode({ touch: touchPages.has(page), docHeight: info.docH, viewportHeight: page.viewportSize().height, slots: info.slots, dialog: Boolean(c.more_info) });
            if (mode === 'grow') {
              // The page may grow with the window (a height in vh): after it settles, it must fit the window it was
              // grown for, or the screenshot would cut it short. Grown again if not, a few times at most.
              for (let grows = 1; ; grows++) {
                await growTo(page, Math.ceil(info.docH));
                ({ info, stable } = await settle(page, c.card ? cardElement(c.card) : null, c.dashboard ? 20000 : 15000, false, errorCardOk(c), false, c.panel));
                if (afterGrow({ docHeight: info.docH, viewportHeight: page.viewportSize().height, grows }) === 'fits') break;
              }
            }
            // A panel scrolls inside itself, so its page is never taller than the window: the window grows by what its
            // content scrolls, and the panel (100vh) grows with it until it shows all of it, every chart (a few times at
            // most). restoreWindow puts the window back after the case.
            for (let grows = 1; c.panel && info.slots[0]?.scrollExcess > 0; grows++) {
              if (grows > 3) throw new Error(`the ${panelElement(c)} page still scrolls inside after 3 grows`);
              await growTo(page, page.viewportSize().height + Math.ceil(info.slots[0].scrollExcess));
              ({ info, stable } = await settle(page, panelElement(c), 15000, false, errorCardOk(c), false, c.panel));
            }
            const tap = cardTap(c);
            if (tap && info.slots.length) {
              // A mouse's click, which leaves the pointer on the card: what a finger's tap does in GeckoView, and doesn't here.
              const at = tapPoint(info.slots[0], tap);
              tapped.add(page);
              await page.mouse.click(at.x, at.y);
              ({ info, stable } = await settle(page, c.card ? cardElement(c.card) : null, 15000, false, errorCardOk(c), false, c.panel));
              // A graph still waiting for its history takes no tap, and its picture would pass for a tapped one.
              const state = await page.evaluate(cardTapState, tap);
              if (!state.touched) throw new Error(`the tap showed nothing: ${JSON.stringify(state)}`);
            }
            if (cardZoom(c)) {
              for (let i = 0; await page.evaluate(cardZoomSettle, Boolean(c.more_info)); i++) {
                if (i > 60) throw new Error("HA's charts aren't zoomed");
                await page.waitForTimeout(200);
              }
              ({ info, stable } = await settle(page, c.card ? cardElement(c.card) : null, 15000, Boolean(c.more_info), errorCardOk(c), false, c.panel));
            }
            if (c.panel && c.panel_action) {
              await panelAction(page, c.panel_action, c.panel_search);
              ({ info, stable } = await settle(page, panelElement(c), 15000, false, errorCardOk(c), false, c.panel));
            }
            if (mode === 'pinned') {
              // The whole capture with a fine pointer, as its reference will say: touch off before anything is
              // measured, and on again once the case is done (restoreWindow).
              log(`${frame.id}/${c.id}: a pinned card on a page taller than the window: captured with a fine pointer`);
              touchOff.add(page);
              await setTouch(page, false);
              ({ info, stable } = await settle(page, c.card ? cardElement(c.card) : null, c.dashboard ? 20000 : 15000, false, errorCardOk(c), false, c.panel));
            }
            const hidden = !info.slots.length && c.card && statesBefore && clipBefore;
            if (!info.slots.length && c.card && !hidden) throw new Error('no card on the page');
            if (!info.slots.length && !c.card && !c.more_info) log(`${frame.id}/${c.id}: HA shows no card (all hidden?): comparing the whole page`);
            if (hidden) {
              // HA hid the card after the change: no card slot, and the crop is where the card was, so Vitro must
              // leave that place empty too.
              log(`${frame.id}/${c.id}: HA hides the card after the change: comparing where it was`);
              slots = [];
              clip = clipBefore;
            } else if (c.more_info) {
              // The one slot is the dialog's surface; the crop around it stays inside the window.
              const d = await page.evaluate(DIALOG_JS);
              if (!d) throw new Error('the More Info dialog closed during the capture');
              slots = [{ ...d, scope: 'more-info' }];
              const vp = page.viewportSize();
              clip = clipFor(d, { docW: vp.width, docH: vp.height });
            } else if (c.card) {
              slots = [info.slots[0]];
              clip = clipFor(slots[0], info);
            } else {
              // A panel's slot says how much it scrolled inside (scrollExcess): the capture's business, not the reference's.
              slots = info.slots.map(({ scrollExcess, ...s }) => s);
              clip = { x: 0, y: 0, width: info.docW, height: info.docH };
            }
            ids = referencedEntities(config, states);
            // A card that filters every state (auto-entities) drew from all the page held: Vitro gets them all, in the
            // page's order.
            if (allStates) for (const id of Object.keys(states)) ids.add(id);
            if (c.more_info) ids.add(c.more_info);
            // The entities a case expects a state of are part of its snapshot even when HA has no state for them yet:
            // one that appears during the capture then starts it over, like any other change.
            for (const id of Object.keys(c.expect || {})) ids.add(id);
            // An energy card's entities are named by the home's energy preferences, not by its config.
            for (const id of energyEntities(graphs.calls)) if (states[id]) ids.add(id);
            // A logbook card's target can stand for entities it doesn't name.
            for (const id of targetEntities(config, graphs.calls)) if (states[id]) ids.add(id);
            drawnStates = snapshotStates(states, ids, allStates);
            // The history and statistics the graphs drew, as of the screenshot (an answer after it would be data HA
            // never showed: the same check as the states).
            drawnGraphs = snapshotCalls(graphs.calls).filter((call) => keepCall(call, fakeMode, config, c.more_info));
            // The images the screenshot shows, read just before it and checked again after (bracketed like the
            // states): saved for Vitro's fixture server after the checks.
            drawn = await page.evaluate(DRAWN_IMAGES_JS, slots);
            // The bodies those images came with, as of the screenshot: a later response for the same URL must not
            // be saved beside a picture of the earlier one.
            loadedAtShot = new Map(images.loaded);
            // Kept in memory until every check passes: a failed case leaves no PNG behind.
            await page.evaluate(FREEZE_JS);
            png = await captureShot(page, mode, { clip, animations: 'disabled' });
            await page.evaluate(FREEZE_JS);
            texts = [];
            for (const [i, s] of slots.entries()) for (const t of await page.evaluate(slotTexts, s)) texts.push({ slot: i, ...roundRect(t) });
            // A wrapped text's line starts are offsets into its text: scrubbed here with it, so they stay where its
            // words are (the whole reference is scrubbed again below, which leaves a scrubbed text as it is).
            texts = texts.map((t) => {
              if (!t.breaks) return t;
              const { text, offsets } = scrubTextAt(t.text, t.breaks, creds);
              return { ...t, text, breaks: offsets };
            });
            if (c.more_info) slots = slots.map(({ scope, ...rest }) => rest);
            // The templates Vitro asks for, rendered now.
            templates = {};
            for (const tpl of wanted[c.id] || []) {
              const r = await ha.renderTemplate(tpl);
              templates[tpl] = r.error ? { error: String(r.error) } : { result: typeof r.result === 'string' ? r.result : JSON.stringify(r.result) };
            }
            // A transition case's entities HA removed keep their registry entries: HA's `hass.entities` is the entity
            // registry, which a state removed from `hass.states` doesn't touch, and cards read it without a state (the
            // statistic card's display precision, getNumberFormatOptions(undefined, hass.entities[id])).
            display = await displayFor(statesBefore ? new Set([...ids, ...Object.keys(statesBefore)]) : ids, drawnStates,
              [...capturedAreaIds(config, areas), ...(Array.isArray(c.more_info_clean_areas) ? mappedAreaIds(c) : [])], targetNames(config, drawnGraphs));
            // One instant for the PNG, its states and its images: anything that moved meanwhile starts it over.
            const sameStates = JSON.stringify(snapshotStates(states, ids, allStates)) === JSON.stringify(drawnStates);
            const sameImages = JSON.stringify(await page.evaluate(DRAWN_IMAGES_JS, slots)) === JSON.stringify(drawn);
            const sameGraphs = JSON.stringify(graphs.calls.filter((call) => keepCall(call, fakeMode, config, c.more_info))) === JSON.stringify(drawnGraphs);
            // Only the drawn images' bodies: another card loading a picture meanwhile changes nothing here.
            const drawnPaths = drawn.drawn.map((url) => { try { const u = new URL(url); return u.origin === creds.origin ? u.pathname : null; } catch { return null; } }).filter(Boolean);
            const sameBodies = drawnPaths.every((p) => images.loaded.get(p) === loadedAtShot.get(p));
            if (sameStates && sameImages && sameGraphs && sameBodies) break;
            if (attempt >= 3) throw new Error('entity states, drawn images or graph data kept changing during the capture (3 tries)');
            log(`${frame.id}/${c.id}: ${!sameStates ? 'an entity' : !sameImages ? 'a drawn image' : 'graph data'} changed during the capture: again`);
          }
          await restoreWindow(page);
          // A case that covers one state (a light on, an alarm disarmed) keeps its reference when HA isn't in it.
          const unmet = unmetExpectations(c.expect, drawnStates);
          if (unmet.length) throw new Error(`not in the state the case expects (${unmet.join('; ')}): neither its PNG nor its JSON is written`);
          // The screenshot shows what the JSON scrubs: check the raw text HA drew and the templates before writing.
          if (committed) {
            const shown = findPrivate(JSON.stringify({ texts, templates }), creds);
            if (shown.length) throw new Error(`the card shows ${shown.join(', ')}: neither its PNG nor its JSON is written`);
          }
          const shownStates = drawnStates; // the states the PNG shows
          // The fake's states are the case's own made-up fixture: kept whole (artwork, media titles, a person's user),
          // so Vitro gets what HA drew. A real HA's lose what scrubStates drops.
          // The case's own states: not the token the harness gave More Info's camera to serve it (withMjpegToken).
          const caseStates = withoutMjpegToken(scrubStates(shownStates, creds, { keepPictures: !committed || fakeMode, synthetic: fakeMode }), c.more_info, c.fixture);
          // A local corpus also keeps the pictures its entities show (plants, artwork), for Vitro's fixture server.
          if (!committed) {
            for (const id of ids) {
              const pic = states[id]?.a?.entity_picture;
              if (typeof pic !== 'string') continue;
              if (pic.startsWith('/')) await fetchAsset(pic.split('?')[0], pic).catch((e) => log(`  picture: ${scrubText(String(e.message), creds)}`));
            }
          }
          // Device names can carry a MAC fragment (an ESPHome default like "AirDot 4c83f8"): check the block too.
          if (committed) {
            const inDisplay = findPrivate(JSON.stringify(display), creds);
            if (inDisplay.length) throw new Error(`the display data holds ${inDisplay.join(', ')}: neither file is written`);
          }
          // Drawn images HA asked for and didn't get, or got and couldn't decode: Vitro must not get them either.
          const onHa = (url) => { try { const u = new URL(url); return u.origin === creds.origin ? u.pathname : null; } catch { return null; } };
          const failedDrawn = haMissing(drawn, images, onHa);
          // Whether HA's page drew for an administrator (`hass.user.is_admin`): HA's error and warning cards title
          // themselves for one only. Written only for a user who isn't, so every other reference stays as it is.
          const pageAdmin = await page.evaluate(() => document.querySelector('home-assistant')?.hass?.user?.is_admin === true);
          const ref = buildCaseRef({
            oraclePatch: c.fixture?.oracle_patch,
            oraclePatchSha256: selected?.oraclePatchSha256,
            captureEnv,
            fake: fakeMode,
            png,
            fields: {
              case: c.id, frame: frame.id, haVersion: haConfig.version, now, stable,
              viewport: { width: frame.width, height: frame.height, density: frame.density, ...(capturedWithTouch(mode) ? { touch: true } : {}) },
              clip, docSize: { width: info.docW, height: info.docH }, slots: slots.map(roundRect), texts,
              states: caseStates, templates, display,
              // A view HA's `original-states` strategy generates: the answers Vitro's generator reads (GeneratedDashboards),
              // from the same fake HA the page generated its view from, so Vitro's own generation is what's compared.
              ...(usesOriginalStates(config) ? { strategy_inputs: {
                // Scrubbed as the case's own states are: a real home's private attributes (coordinates, ids, keys)
                // never enter a reference; the fake HA's made-up ones are kept whole.
                states: strategyStates(await ha.call({ type: 'get_states' }), creds, { keepPictures: !committed || fakeMode, synthetic: fakeMode }),
                entities: await ha.call({ type: 'config/entity_registry/list_for_display' }),
                // Only the fields the generator reads: a device's serial number, connections and the like never enter a reference.
                devices: (await ha.call({ type: 'config/device_registry/list' })).map((d) => pickKeys(d, STRATEGY_DEVICE_KEYS)),
                areas: (await ha.call({ type: 'config/area_registry/list' })).map((a) => pickKeys(a, ['area_id', 'name'])),
                titles: (await ha.call({ type: 'frontend/get_translations', language, category: 'title' })).resources,
              } } : {}),
              // A transition case: the states the card drew first, and the controls HA's card has after the change and
              // how many of them it leaves enabled (a tap on one HA disables must not act in Vitro either).
              ...(statesBefore ? { statesBefore: withoutMjpegToken(scrubStates(statesBefore, creds, { keepPictures: !committed || fakeMode, synthetic: fakeMode }), c.more_info, c.fixture), controls: await page.evaluate(CONTROLS_JS) } : {}),
              // The user's language and formats HA's page drew with (its `language` user data), for Vitro's same
              // settings. Only written when the case sets some, so an English reference doesn't change.
              ...(userLocale ? { locale: userLocale } : {}),
              ...(pageAdmin ? {} : { user: { is_admin: false } }),
              // Image paths HA's page asked for and didn't get: Vitro missing them too is no capture gap. Only
              // written when there are some, so a clean reference doesn't change.
              ...(failedDrawn.length ? { imagesHaMissing: failedDrawn } : {}),
              // The history and statistics calls the card's graphs made and what came back, for Vitro's same calls.
              // Only written when there are some.
              ...(drawnGraphs.length ? { ws: fakeMode ? pickerDeviceKeys(drawnGraphs) : scrubGraphCalls(drawnGraphs) } : {}),
            },
          });
          if (!committed) {
            // Pictures that templates point at (a plant's image entity inside Markdown, say), unredacted from the raw text.
            const raw = JSON.stringify({ templates, states: shownStates });
            for (const m of new Set(raw.match(/\/api\/[a-z_]+_proxy\/[^"'\s)\\]+/g) || [])) {
              await fetchAsset(m.split('?')[0], m.replace(/&amp;/g, '&')).catch((e) => log(`  picture: ${scrubText(String(e.message), creds)}`));
            }
          }
          const text = scrubText(JSON.stringify(ref, null, 1), creds);
          if (committed) {
            checkDenylist(text, `refs/${frame.id}/${c.id}`);
            // scrubText replaces whole addresses, not the end of a MAC in a name: check everything that's written
            // (states, texts, templates, display data), not just what the card draws.
            if (hasMacFragment(text)) throw new Error('the reference holds a MAC fragment (a device or entity name?): neither file is written');
          }
          await saveDrawnImages(loadedAtShot, drawn.drawn.filter((url) => !failedDrawn.includes(onHa(url))));
          stage(join(outDir, `${c.id}.png`), png);
          stage(join(outDir, `${c.id}.json`), text + '\n');
          log(`${frame.id}/${c.id}: ${slots.length} card(s), ${texts.length} texts, ${Object.keys(caseStates).length} states, ${Object.keys(templates).length} templates${stable ? '' : ' (still moving)'} in ${Date.now() - t0} ms`);
        } catch (e) {
          failures++;
          log(`${frame.id}/${c.id}: FAILED ${scrubText(String(e.message || e), creds).slice(0, 300)}`);
        }
      }
      await ctx.close();
    }
  }

  if (fakeMode) {
    // Commands the fake didn't know: the frontend or a card asked for something no fixture answers.
    const st = await (await fetch(creds.origin + '/vitro-parity/state')).json();
    if (st.unknown.length) log(`fake HA: commands it doesn't answer (the pages got an error for them): ${st.unknown.join(', ')}`);
  }
  ha.close();
  // One generation: the cases' files, their images and the shared inputs are written together, and only when every
  // selected capture succeeded. A failure leaves the corpus as it was (a retry then compares against the same inputs).
  if (failures) fail(`${failures} capture(s) failed: nothing was written`);
  // Each file checked where it goes, as it resolves now, before any is written: a committed corpus takes only the
  // fake HA's captures.
  try {
    // An existing shared file already has the same HA inputs on a partial refresh.
    const shareIt = writesShared({ ownShared, partial, committedExists: existsSync(sharedFile) });
    writeCorpusFiles([...staged, ...(shareIt ? [[sharedFile, sharedText + '\n']] : [])], { fake: fakeMode });
  } catch (e) {
    fail(e.message);
  }
  // Only a full refresh that captured everything knows what no reference uses anymore: an image HA stopped loading
  // or drawing must not stay in assets/, where the fixture server would keep handing it to Vitro. (An older
  // release's cases aren't captured by it, so it keeps every asset while the corpus has such a case.)
  if (!partial && !loadCasesAll().some((c) => !ofRelease(c))) {
    for (const p of staleAssets(existingAssets(), keptAssets)) {
      rmSync(assetDestination(join(corpusRoot, 'assets'), p, false));
      log(`asset ${p} removed: no reference draws it anymore`);
    }
  }
}

try {
  if (args.cmd === 'prepare') await prepare();
  else await capture();
} catch (e) {
  fail(`capture.mjs ${args.cmd}: ${e?.stack || e}`);
}
process.exit(0);

/**
 * `get_states`' answer for a reference's `strategy_inputs`: in HA's order, each state scrubbed by `scrubStates` (as the
 * case's own `states` are), as `{entity_id, state, attributes}`, what Vitro's generator reads.
 */
function strategyStates(list, creds, opts) {
  const compressed = Object.fromEntries(list.map((st) => [st.entity_id, { s: st.state, a: st.attributes }]));
  const scrubbed = scrubStates(compressed, creds, opts);
  return list.map((st) => ({ entity_id: st.entity_id, state: scrubbed[st.entity_id].s, attributes: scrubbed[st.entity_id].a }));
}
