// Content-addressed cache of `web` (GeckoView / Home Assistant frontend) renders for the device parity run.
//
// In CI, rendering HA's frontend in GeckoView takes roughly two-thirds of every shard's draw time, even though the
// pinned HA frontend, pinned community cards, batch layout and most corpus cards do not change between PRs. Each screen
// is cached under a SHA-256 of every input that shapes its `web` render (never the batch id, so shifting ids or
// changing shard counts still hits). Nightly and manual full runs redraw `web` fresh and save the cache; PR and push
// runs restore and read it.
//
// CLI:
//   node tools/vitro-parity/lib/webcache.mjs --global-hash     # prints the global render-environment hash
//   git diff --name-only --no-renames <base> | node tools/vitro-parity/lib/webcache.mjs --changed-inputs   # which of these files change it
//
// Touches: reads repo files to compute --global-hash, and stdin for --changed-inputs; reads/writes only the cache dir passed by the caller.
import { createHash } from 'node:crypto';
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { CANVAS, fixtureForEngine, profileLanguage } from './batches.mjs';
import { textsMissing } from './confighold.mjs';

/** 2: a screen's key names the emulator's image and its cases' own theme variables. */
export const WEB_CACHE_SCHEMA = 2;

/**
 * Repo files whose contents can change what GeckoView draws on the `web` side.
 * A change to any of these invalidates the global cache key until the next refresh run draws fresh renders.
 */
export const GLOBAL_INPUTS = [
  'tools/perf/hafrontend.py',
  'tools/perf/fakeha.py',
  'tools/perf/dashboards.py',
  'tools/perf/camera.py',
  'tools/perf/webrtc.py',
  'tools/perf/haicons.py',
  'tools/perf/haicons.json',
  'tools/vitro-parity/fakehome.py',
  'tools/vitro-parity/hacore-2026.11.3.json',
  'tools/vitro-parity/hacore-2026.12.4.json',
  'tools/vitro-parity/frontend_pin.py',
  'tools/vitro-parity/cards.json',
  'tools/vitro-parity/oracle_patches.py',
  'tools/vitro-parity/draw-ci.sh',
  'tools/vitro-parity/sdk-pins.txt',
  'tools/vitro-parity/device.mjs',
  'tools/vitro-parity/lib/batches.mjs',
  'tools/vitro-parity/lib/casekeys.mjs',
  'tools/vitro-parity/lib/localestrings.mjs',
  'tools/vitro-parity/lib/devicepage.mjs',
  'tools/vitro-parity/lib/harness.mjs',
  'tools/vitro-parity/lib/slots.mjs',
  'tools/vitro-parity/lib/corpus.mjs',
  'tools/vitro-parity/lib/inter.mjs',
  'tools/vitro-parity/lib/fixtures.mjs',
  'tools/vitro-parity/lib/fake.mjs',
  'engines/engine-gecko/build.gradle.kts',
  'engines/engine-vitro/src/androidTest/assets/parity-extension/content.js',
  'engines/engine-vitro/src/androidTest/assets/parity-extension/manifest.json',
  'engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/device/DeviceParityRun.kt',
  'engines/engine-vitro/src/test/parity/home.json',
];

/** Directories whose every file is an input too: the oracle patches, the pictures, fonts and sheets cases load, and what DeviceParityRun.kt draws a screen with. */
export const GLOBAL_INPUT_DIRS = ['tools/vitro-parity/oracle-patches', 'engines/engine-vitro/src/test/parity/fixtures', 'engines/engine-vitro/src/deviceParity'];

/** Those of [files] (repo paths) that are part of the key: a pull request that changes one leaves no stored picture valid. */
export function changedInputs(files) {
  return files.filter((f) => GLOBAL_INPUTS.includes(f) || GLOBAL_INPUT_DIRS.some((d) => f.startsWith(`${d}/`)));
}

/** Deterministic JSON stringifier with recursively sorted object keys. */
export function canonicalJson(value) {
  if (value === null || typeof value !== 'object') return JSON.stringify(value);
  if (Array.isArray(value)) return '[' + value.map((v) => (v === undefined ? 'null' : canonicalJson(v))).join(',') + ']';
  const keys = Object.keys(value).filter((k) => value[k] !== undefined).sort();
  return '{' + keys.map((k) => JSON.stringify(k) + ':' + canonicalJson(value[k])).join(',') + '}';
}

function listFilesSorted(dir) {
  if (!existsSync(dir)) return [];
  const out = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) out.push(...listFilesSorted(full));
    else if (entry.isFile()) out.push(full);
  }
  return out.sort();
}

/** SHA-256 hash (first 32 hex chars) of all global inputs affecting `web` renders. */
export function webCacheGlobalHash(root) {
  const h = createHash('sha256');
  h.update(`schema:${WEB_CACHE_SCHEMA}\n`);
  for (const rel of GLOBAL_INPUTS) {
    const full = join(root, rel);
    h.update(`file:${rel}\n`);
    if (existsSync(full)) h.update(readFileSync(full));
    else h.update('<missing>');
    h.update('\n');
  }
  for (const dir of GLOBAL_INPUT_DIRS) {
    for (const full of listFilesSorted(join(root, dir))) {
      const rel = full.slice(root.length + 1).replace(/\\/g, '/');
      h.update(`file:${rel}\n`);
      h.update(readFileSync(full));
      h.update('\n');
    }
  }
  return h.digest('hex').slice(0, 32);
}

/** Whether a view references button-card or templates (and therefore depends on `dashboardTemplates`). */
function viewUsesButtonCardTemplates(view) {
  const text = JSON.stringify(view ?? null);
  return text.includes('button-card') || text.includes('"template"') || text.includes('"variables"');
}

/** Whether this batch is eligible for web render caching at all (independent of draw outcome). */
export function isWebCacheEligible(batch) {
  if (!batch) return false;
  if (batch.more_info_handoff) return false;
  if (batch.live_clock) return false;
  if (batch.camera_can_talk || batch.more_info_camera_talk) return false;
  return true;
}

/** Whether [batch] actually involves a camera entity (rather than inheriting a stale 5-min transport record). */
export function hasBatchCamera(batch) {
  if (!batch) return false;
  if (typeof batch.more_info === 'string' && batch.more_info.startsWith('camera.')) return true;
  const states = batch.fixture?.states;
  return !!(states && typeof states === 'object' && Object.keys(states).some((id) => id.startsWith('camera.')));
}

/** A covered pop-up has no slot, or a card's behind it. Old panel stacks lack the settled corner measurements (#4541). */
function hasExpectedSurface(batch, webJson) {
  const slots = webJson.dump.slots;
  if (batch?.popup) return slots.length === 1 && slots[0]?.type === 'bubble-pop-up' && !webJson.dump.popUpCover;
  if (batch?.view?.type === 'panel' && slots[0]?.type === 'hui-horizontal-stack-card') return !!slots[0].corners?.length;
  return true;
}

/** Whether a completed `web` result may be stored in the cache. */
export function isCacheableWebResult(batch, webJson) {
  if (!isWebCacheEligible(batch) || !webJson || typeof webJson !== 'object') return false;
  if (webJson.ready !== true || webJson.blank === true || webJson.loaded === false) return false;
  if (textsMissing(webJson.dump)) return false; // HA's cards may keep an empty or a raw text (#3777)
  if (hasBatchCamera(batch)) return false;
  if (!Array.isArray(webJson.dump?.slots) || !hasExpectedSurface(batch, webJson)) return false;
  if (batch.card_zoom && webJson.dump.cardZoomPending !== 0) return false; // its charts weren't zoomed, or nobody looked
  if (batch.overflow) return false;
  const dpr = webJson.dump.dpr ?? (batch.canvas || CANVAS).density;
  const bottom = Math.max(0, ...webJson.dump.slots.map((x) => (x.y + x.h) * dpr + (webJson.dump.viewY || 0)));
  if (webJson.screen?.h && bottom > webJson.screen.h && (batch.cases?.length || 0) > 1) return false;
  return true;
}

/** View without the synthetic batch id (`b000`, `b001`, ...) that `batchView` writes into `title`/`path`. */
function normalizedView(batch) {
  const v = batch.view;
  if (!v || typeof v !== 'object' || !batch.id) return v ?? null;
  const sameTitle = v.title === batch.id;
  const samePath = v.path === batch.id;
  if (!sameTitle && !samePath) return v;
  return { ...v, ...(sameTitle ? { title: '<batch>' } : {}), ...(samePath ? { path: '<batch>' } : {}) };
}

/** Chrome dashboard without synthetic batch ids (`b000` on view 0, `b000-1` etc. on later views) written by `planBatches`. */
function normalizedChromeDashboard(batch) {
  const cd = batch.chrome_dashboard;
  if (!cd || typeof cd !== 'object' || !batch.id || !Array.isArray(cd.views)) return cd ?? null;
  let changed = false;
  const views = cd.views.map((v, idx) => {
    if (!v || typeof v !== 'object') return v;
    const expected = idx === 0 ? batch.id : `${batch.id}-${idx}`;
    if (v.path !== expected) return v;
    changed = true;
    return { ...v, path: idx === 0 ? '<batch>' : `<batch>-${idx}` };
  });
  return changed ? { ...cd, views } : cd;
}

/** Content-addressed key for one screen's `web` render. Never includes `batch.id`. */
export function webScreenKey({ batch, casesById, release, fakeApp, dashboardTemplates, home, globalHash, emulatorImage }) {
  const c0 = batch.cases?.length ? casesById.get(batch.cases[0]) : null;
  const view = normalizedView(batch);
  const payload = {
    schema: WEB_CACHE_SCHEMA,
    globalHash,
    emulatorImage: emulatorImage ?? null,
    release: release ?? null,
    fakeApp: fakeApp ?? null,
    view,
    // The view only names a case's theme; its variables are the case's (caseTheme, lib/batches.mjs).
    theme_vars: (batch.cases ?? []).map((id) => casesById.get(id)?.theme_vars ?? null),
    warmup_card: c0?.warmup_card ?? null,
    fixture: fixtureForEngine(batch, 'web') ?? null,
    resources: batch.resources || [],
    chrome_dashboard: normalizedChromeDashboard(batch),
    chrome: batch.chrome ?? null,
    panel: batch.panel ?? null,
    panel_action: batch.panel_action ?? null,
    panel_search: batch.panel_search ?? null,
    recorder: batch.recorder ?? null,
    toast: batch.toast ?? null,
    popup: batch.popup ?? null,
    card_tap: batch.card_tap ?? null,
    ...(batch.card_zoom ? { card_zoom: true } : {}),
    ...(batch.energy_compare ? { energy_compare: batch.energy_compare } : {}),
    ...(batch.marquee_ms ? { marquee_ms: batch.marquee_ms } : {}),
    ...(batch.storage ? { storage: batch.storage } : {}),
    more_info: batch.more_info ?? null,
    more_info_tab: batch.more_info_tab ?? null,
    more_info_clean_areas: batch.more_info_clean_areas ?? null,
    more_info_light_color: !!batch.more_info_light_color,
    dialog: batch.dialog ?? null,
    regions: batch.regions ?? null,
    transition: batch.transition ?? null,
    canvas: batch.canvas || CANVAS,
    viewport: batch.viewport ?? null,
    onlyWidth: !!batch.onlyWidth,
    dark: c0 ? c0.dark !== false : true,
    lang: profileLanguage(batch.fixture, home),
    expectSlots: batch.expectSlots ?? null,
    expectBefore: batch.expectBefore ?? null,
    templates: viewUsesButtonCardTemplates(batch.view) ? (dashboardTemplates || {}) : {},
  };
  return createHash('sha256').update(canonicalJson(payload)).digest('hex').slice(0, 40);
}

/** Which of a cached dump's slots the probe had at a whole pixel, in order: Vitro starts those cards from it too (WholeTops). */
export function webWholeTopsFromDump(dump) {
  return (Array.isArray(dump?.slots) ? dump.slots : []).map((s) => s?.wholeTop === true);
}

/** Mirror of CalendarScrollPick.webScrolls(dump) in Kotlin (#1453). */
export function webCalendarScrollsFromDump(dump) {
  const out = {};
  const cals = dump?.calendars;
  if (!Array.isArray(cals)) return out;
  for (const c of cals) {
    if (!c || typeof c !== 'object') continue;
    const scrollers = Array.isArray(c.scrollers) ? c.scrollers : [];
    let best = null;
    for (const s of scrollers) {
      if (!s || typeof s !== 'object') continue;
      const h = Number(s.height) || 0;
      if (!best || h > (Number(best.height) || 0)) best = s;
    }
    const sec = String(typeof c.section === 'number' ? c.section : -1);
    (out[sec] ||= []).push(best ? Number(best.top) || 0 : 0);
  }
  return out;
}

const VALID_KEY = /^[0-9a-f]{40}$/;

function pathsFor(cacheDir, key) {
  if (!VALID_KEY.test(key)) throw new Error(`invalid web cache key: ${key}`);
  return { png: join(cacheDir, `${key}.png`), json: join(cacheDir, `${key}.json`) };
}

/** Returns `{ pngPath, json }` if a valid cached `web` render of [batch] exists for `key`, else null. */
export function readWebCache(cacheDir, key, batch) {
  if (!cacheDir || !key || !VALID_KEY.test(key)) return null;
  const { png, json } = pathsFor(cacheDir, key);
  if (!existsSync(png) || !existsSync(json)) return null;
  try {
    const parsed = JSON.parse(readFileSync(json, 'utf8'));
    if (textsMissing(parsed?.dump) || parsed?.ready !== true || parsed?.blank === true || parsed?.loaded === false || !Array.isArray(parsed?.dump?.slots) || !hasExpectedSurface(batch, parsed)) {
      return null;
    }
    return { pngPath: png, json: parsed };
  } catch {
    return null;
  }
}

/** Atomically writes a `web` render (`pngPath` + `webJson`) into `cacheDir` under `key`. */
export function writeWebCache(cacheDir, key, pngPath, webJson) {
  if (!cacheDir || !key || !existsSync(pngPath)) return false;
  mkdirSync(cacheDir, { recursive: true });
  const { png, json } = pathsFor(cacheDir, key);
  const tag = `${process.pid}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  const tmpPng = `${png}.${tag}.tmp`;
  const tmpJson = `${json}.${tag}.tmp`;
  copyFileSync(pngPath, tmpPng);
  writeFileSync(tmpJson, JSON.stringify(webJson));
  renameSync(tmpPng, png);
  renameSync(tmpJson, json);
  return true;
}

// CLI entrypoint for CI (`node tools/vitro-parity/lib/webcache.mjs --global-hash`).
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
  if (process.argv[2] === '--global-hash') {
    process.stdout.write(webCacheGlobalHash(root) + '\n');
  } else if (process.argv[2] === '--changed-inputs') {
    for (const f of changedInputs(readFileSync(0, 'utf8').split('\n'))) console.log(f);
  } else {
    console.error('usage: webcache.mjs --global-hash | --changed-inputs');
    process.exit(2);
  }
}
