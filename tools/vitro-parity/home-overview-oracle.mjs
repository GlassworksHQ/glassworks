#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Runs Home Assistant's own Home overview generator (`HomeOverviewViewStrategy.generate`,
// src/panels/lovelace/strategies/home/home-overview-view-strategy.ts, Apache-2.0, at the build frontend_pin.py pins) on
// Vitro's Home overview fixtures, and writes what it generates next to each fixture as the answer Vitro's port must give
// (`HomeOverviewOracleTest`). The same for the Lights panel the overview's Lights summary opens (`LightViewStrategy`,
// src/panels/light/strategies/light-view-strategy.ts) on its fixtures (`LightPanelOracleTest`). The generator is HA's TypeScript as it is, run by node with its types stripped; the
// `@customElement` decorators its strategy files carry (node can't strip decorators) are taken off as each file loads,
// and Lit's `ReactiveElement` is an empty class. A few modules the generator's imports pull in only for their types or
// for the frontend's UI are stood in for (named below), each with the functions the generator calls, copied.
//
// What it touches: reads HA's source from ~/.cache/glassworks-perf/src (branches.mjs fetch; this adds the folders it
// needs that branches.mjs doesn't to that sparse checkout), reads and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/{home-area,home-overview,home-media-players,home-other-devices,light-panel,climate-panel,security-panel,maintenance-panel}/*.json. No network but that git
// sparse checkout, no Home Assistant.
//
//   node tools/vitro-parity/home-overview-oracle.mjs          # write each fixture's `expected`
//   node tools/vitro-parity/home-overview-oracle.mjs --check  # exit 1 when one differs from what HA generates
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { register } from "node:module";
import { fileURLToPath, pathToFileURL } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, "..", "..");
const RESOURCES = path.join(REPO, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro");
const PIN = execFileSync("python3", [path.join(HERE, "frontend_pin.py"), "--version"], { encoding: "utf8" }).trim();
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "src");
const SRC = path.join(CACHE, `home-assistant__frontend-${PIN}`);

if (!fs.existsSync(path.join(SRC, ".glassworks-complete"))) {
  console.error(`HA's frontend ${PIN} isn't fetched: node tools/vitro-parity/branches.mjs fetch`);
  process.exit(2);
}
for (const dir of ["src/panels/climate/", "src/panels/security/", "src/panels/maintenance/", "src/panels/light/", "src/data/", "src/common/"]) {
  if (!fs.existsSync(path.join(SRC, dir))) execFileSync("git", ["-C", SRC, "sparse-checkout", "add", dir], { stdio: "inherit" });
}

const EF = pathToFileURL(path.join(SRC, "src/common/entity/entity_filter.ts")).href;
const CC = pathToFileURL(path.join(SRC, "src/panels/lovelace/strategies/usage_prediction/common-controls-section-strategy.ts")).href;

// Stand-ins: Lit (the strategies extend its ReactiveElement only to be custom elements), and what the generator
// reaches through an import only to draw HA's UI.
const STUBS = {
  // Maintenance imports the registry modules for its summary helpers. The view itself never subscribes.
  "home-assistant-js-websocket": `export const createCollection = () => { throw new Error("unexpected registry subscription"); };`,
  "lit": `export class ReactiveElement {} export class LitElement {} export const html = () => ""; export const css = () => ""; export const nothing = undefined;`,
  "lit/decorators": `export const customElement = () => (c) => c; export const property = () => () => {}; export const state = () => () => {}; export const query = () => () => {};`,
  // src/data/energy.ts: the overview calls getEnergyPreferences only through preloadHomeEnergyPreferences, which the
  // fixture's energy_prefs answer.
  "data/energy": `export const getEnergyPreferences = (callWS) => callWS({ type: "energy/get_prefs" });`,
  // src/components/ha-floor-icon.ts (a Lit element): floorDefaultIcon, copied.
  "components/ha-floor-icon": `export const floorDefaultIcon = (floor) => { switch (floor.level) { case 0: return "mdi:home-floor-0"; case 1: return "mdi:home-floor-1"; case 2: return "mdi:home-floor-2"; case 3: return "mdi:home-floor-3"; case -1: return "mdi:home-floor-negative-1"; } return "mdi:home"; };`,
  "memoize-one": `export default function memoizeOne(fn) { let last; let lastArgs; return function (...args) { if (lastArgs && args.length === lastArgs.length && args.every((a, i) => a === lastArgs[i])) return last; lastArgs = args; last = fn.apply(this, args); return last; }; }`,
  // The strategies the overview imports a function or a filter list from, each a Lit element whose module pulls in HA's
  // UI: those functions and lists, copied from the pinned source.
  // src/panels/climate/strategies/climate-view-strategy.ts
  "climate/strategies/climate-view-strategy": `import { generateEntityFilter } from "${EF}";
    export const climateEntityFilters = [
      { domain: "climate", entity_category: "none" }, { domain: "humidifier", entity_category: "none" },
      { domain: "fan", entity_category: "none" }, { domain: "water_heater", entity_category: "none" },
      { domain: "cover", device_class: ["awning", "blind", "curtain", "shade", "shutter", "window", "none"], entity_category: "none" },
      { domain: "binary_sensor", device_class: ["window"], entity_category: "none" },
    ];
    export const hasClimateEntities = (hass) => {
      const hasAreaSensor = Object.values(hass.areas).some((area) =>
        (area.temperature_entity_id && hass.states[area.temperature_entity_id]) || (area.humidity_entity_id && hass.states[area.humidity_entity_id]));
      if (hasAreaSensor) return true;
      const entityIds = Object.keys(hass.states);
      return climateEntityFilters.some((filter) => entityIds.some(generateEntityFilter(hass.states, hass.entities, hass.devices, hass.areas, hass.floors, filter)));
    };`,
  // src/panels/security/strategies/security-view-strategy.ts
  "security/strategies/security-view-strategy": `import { findFilteredEntities } from "${EF}";
    export const securityEntityFilters = [
      { domain: "camera", entity_category: "none" }, { domain: "alarm_control_panel", entity_category: "none" },
      { domain: "lock", entity_category: "none" },
      { domain: "cover", device_class: ["door", "garage", "gate", "window"], entity_category: "none" },
      { domain: "binary_sensor", device_class: ["lock", "door", "window", "garage_door", "opening", "carbon_monoxide", "gas", "glass_break", "moisture", "safety", "smoke", "tamper"], entity_category: "none" },
      { domain: "binary_sensor", device_class: ["tamper"], entity_category: "diagnostic" },
    ];
    export const findSecurityEntities = (sources) => findFilteredEntities(sources, securityEntityFilters);`,
  // src/panels/lovelace/strategies/get-strategy.ts: generateLovelaceSectionStrategy for the one section strategy the
  // overview generates (common-controls), with generateStrategy's error card.
  "get-strategy": `import { CommonControlsSectionStrategy } from "${CC}";
    export const generateLovelaceSectionStrategy = async (config, hass) => {
      const { strategy, ...base } = config;
      let generated;
      try { generated = await CommonControlsSectionStrategy.generate(strategy, hass); }
      catch (err) { if (err?.constructor?.name === "HarnessError") throw err; console.error("section strategy:", err); generated = { cards: [{ type: "markdown", content: \`Error loading the section strategy:\n> \${err}\` }] }; }
      return { ...base, ...generated };
    };`,
  // src/common/entity/alert_active.ts: the two functions security-alerts.ts calls (its color helper pulls in HA's CSS).
  "entity/alert_active": `export const ALERT_DOMAINS = ["alarm_control_panel", "binary_sensor", "cover", "lock"];
    export const computeAlertActiveStates = (entityId) => { switch (entityId.substr(0, entityId.indexOf("."))) {
      case "alarm_control_panel": return ["triggered"]; case "cover": return ["open"]; case "lock": return ["jammed", "unlocked", "open"]; default: return ["on"]; } };
    export const isAlertActive = (stateObj) => computeAlertActiveStates(stateObj.entity_id).includes(stateObj.state);`,
  // The tile features' support checks the panels' tiles import through areas-strategy-helper.ts, each from a Lit
  // element's module that pulls in HA's UI: each check, its FromState and what it reads (computeDomain, supportsFeature,
  // the feature bits, lightSupportsBrightness), copied from the pinned source.
  ...Object.fromEntries(Object.entries({
    "alarm-modes": `(s) => dom(s) === "alarm_control_panel"`,
    "cover-open-close": `(s) => dom(s) === "cover" && (sf(s, 1) || sf(s, 2))`,
    "fan-speed": `(s) => dom(s) === "fan" && sf(s, 1)`,
    "light-brightness": `(s) => dom(s) === "light" && (s.attributes.supported_color_modes?.some((m) => ["hs", "xy", "rgb", "rgbw", "rgbww", "color_temp", "brightness", "white"].includes(m)) || false)`,
    "lock-commands": `(s) => dom(s) === "lock"`,
    "target-temperature": `(s) => (dom(s) === "climate" && (sf(s, 1) || sf(s, 2))) || (dom(s) === "water_heater" && sf(s, 1))`,
  }).map(([f, fromState]) => {
    const name = "supports" + f.split("-").map((w) => w[0].toUpperCase() + w.slice(1)).join("") + "CardFeature";
    return [`card-features/hui-${f}-card-feature`, `const dom = (s) => s.entity_id.substr(0, s.entity_id.indexOf("."));
      const sf = (s, feature) => (s.attributes.supported_features & feature) !== 0;
      const fromState = ${fromState};
      export const ${name} = (hass, context) => { const stateObj = context.entity_id ? hass.states[context.entity_id] : undefined; if (!stateObj) return false; return fromState(stateObj); };`];
  })),
  // src/data/usage_prediction.ts
  "data/usage_prediction": `export const getCommonControlsUsagePrediction = (hass) => hass.callWS({ type: "usage_prediction/common_control" });`,
};

register(`data:text/javascript,${encodeURIComponent(`
const STUBS = ${JSON.stringify(STUBS)};
import fs from "node:fs";
import { fileURLToPath } from "node:url";
export async function resolve(spec, ctx, next) {
  for (const [k, v] of Object.entries(STUBS)) {
    if (spec === k || spec.endsWith("/" + k)) return { url: "data:text/javascript," + encodeURIComponent(v), shortCircuit: true };
  }
  if ((spec.startsWith(".") || spec.startsWith("/")) && ctx.parentURL?.startsWith("file:")) {
    const base = new URL(spec, ctx.parentURL);
    for (const ext of ["", ".ts", "/index.ts"]) {
      const u = new URL(base.href + ext);
      if (fs.existsSync(fileURLToPath(u)) && fs.statSync(fileURLToPath(u)).isFile()) return { url: u.href, shortCircuit: true, format: u.href.endsWith(".ts") ? "module-typescript" : undefined };
    }
  }
  return next(spec, ctx);
}
export async function load(url, ctx, next) {
  if (url.startsWith("file:") && url.endsWith(".ts")) {
    // node strips types but not decorators: a class decorator line goes, the class stays.
    const src = fs.readFileSync(fileURLToPath(url), "utf8").replace(/^@customElement\\([^)]*\\)\\s*$/gm, "");
    return { format: "module-typescript", source: src, shortCircuit: true };
  }
  return next(url, ctx);
}`)}`);

// A browser's registry of custom elements, empty: a module of HA's that asks it at load finds nothing defined.
globalThis.customElements = { get: () => undefined, define: () => {}, whenDefined: async () => {} };

/** [root] joined with [rel], which must stay under it: the paths below are the script's own, never an argument's. */
function under(root, rel) {
  const resolved = path.resolve(root, rel);
  if (!resolved.startsWith(path.resolve(root) + path.sep)) throw new Error(`${rel} isn't under ${root}`);
  return resolved;
}

/** The generators' modules in HA's pinned frontend checkout, by name: nothing else is imported from it. */
const FRONTEND_MODULES = {
  otherDevices: "src/panels/lovelace/strategies/home/home-other-devices-view-strategy.ts",
  mediaPlayers: "src/panels/lovelace/strategies/home/home-media-players-view-strategy.ts",
  homeArea: "src/panels/lovelace/strategies/home/home-area-view-strategy.ts",
  homeOverview: "src/panels/lovelace/strategies/home/home-overview-view-strategy.ts",
  maintenance: "src/panels/maintenance/strategies/maintenance-view-strategy.ts",
  light: "src/panels/light/strategies/light-view-strategy.ts",
  climate: "src/panels/climate/strategies/climate-view-strategy.ts",
  security: "src/panels/security/strategies/security-view-strategy.ts",
};
const frontendModule = (name) =>
  // eslint-disable-next-line no-unsanitized/method -- an allowlisted module, checked to stay under the pinned frontend (under)
  import(pathToFileURL(under(SRC, FRONTEND_MODULES[name])).href);
const { HomeOtherDevicesViewStrategy } = await frontendModule("otherDevices");
const { HomeMMediaPlayersViewStrategy } = await frontendModule("mediaPlayers");
const { HomeAreaViewStrategy } = await frontendModule("homeArea");
const { HomeOverviewViewStrategy } = await frontendModule("homeOverview");
const { MaintenanceViewStrategy } = await frontendModule("maintenance");
const { LightViewStrategy } = await frontendModule("light");
const { ClimateViewStrategy } = await frontendModule("climate");
const { SecurityViewStrategy } = await frontendModule("security");

// The fixture folders below are literal paths from the repo's root: nothing else is listed or read.
process.chdir(REPO);

/** Each fixture folder, its files, and the generator HA's frontend runs on them. */
const GENERATORS = [
  {
    dir: "home-area",
    files: fs.readdirSync("engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/home-area"),
    generate: (fx, hass) => HomeAreaViewStrategy.generate({ type: "home-area", area: fx.area, home_panel: true }, hass),
  },
  {
    dir: "home-overview",
    files: fs.readdirSync("engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/home-overview"),
    generate: (fx, hass) => HomeOverviewViewStrategy.generate(fx.strategy, hass),
  },
  {
    dir: "maintenance-panel",
    files: fs.readdirSync("engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/maintenance-panel"),
    generate: (fx, hass) => MaintenanceViewStrategy.generate({ type: "maintenance" }, hass),
  },
  {
    dir: "home-media-players",
    files: fs.readdirSync("engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/home-media-players"),
    generate: (fx, hass) => HomeMMediaPlayersViewStrategy.generate({ type: "home-media-players" }, hass),
  },
  {
    dir: "home-other-devices",
    files: fs.readdirSync("engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/home-other-devices"),
    generate: (fx, hass) => HomeOtherDevicesViewStrategy.generate({ type: "home-other-devices", home_panel: true }, hass),
  },
  // `LIGHT_LOVELACE_VIEW_CONFIG`'s strategy: the Lights panel takes no options.
  {
    dir: "light-panel",
    files: fs.readdirSync("engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/light-panel"),
    generate: (fx, hass) => LightViewStrategy.generate({ type: "light" }, hass),
  },
  // `CLIMATE_LOVELACE_VIEW_CONFIG`'s: the Climate panel takes none either.
  {
    dir: "climate-panel",
    files: fs.readdirSync("engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/climate-panel"),
    generate: (fx, hass) => ClimateViewStrategy.generate({ type: "climate" }, hass),
  },
  // `ha-panel-security`'s: its `security` system data's alert and favorite entities (`this._config?.…`, undefined
  // without them) on `SECURITY_LOVELACE_VIEW_CONFIG`'s strategy.
  {
    dir: "security-panel",
    files: fs.readdirSync("engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/security-panel"),
    generate: (fx, hass) => SecurityViewStrategy.generate(
      { type: "security", alert_entities: fx.security?.alert_entities, favorite_entities: fx.security?.favorite_entities }, hass),
  },
];

/** `hass.entities` from `list_for_display`'s compressed answer, as HA's frontend expands it. */
function expandEntities(display) {
  const out = {};
  for (const e of display.entities) {
    out[e.ei] = {
      entity_id: e.ei, device_id: e.di, area_id: e.ai, labels: e.lb || [], platform: e.pl,
      entity_category: e.ec !== undefined ? display.entity_categories[e.ec] : undefined, hidden: e.hb,
    };
  }
  return out;
}

const keyed = (list, key) => Object.fromEntries(list.map((x) => [x[key], x]));
const fill = (s, args) => (s || "").replace(/\{(\w+)\}/g, (_, k) => (args && k in args ? String(args[k]) : ""));

/** The oracle's own failure (a command the fixture doesn't serve): never recorded as HA's error. */
class HarnessError extends Error {}

function hassOf(fx) {
  return {
    states: Object.fromEntries(fx.states.map((s) => [s.entity_id, s])),
    entities: expandEntities(fx.entities),
    devices: keyed(fx.devices, "id"),
    areas: keyed(fx.areas, "area_id"),
    floors: keyed(fx.floors || [], "floor_id"),
    panels: Object.fromEntries((fx.panels || []).map((p) => [p, { url_path: p }])),
    user: { is_admin: !!fx.is_admin },
    config: { state: "RUNNING", components: fx.components || [] },
    // A fresh connection per fixture: the energy preferences' cache is keyed by it.
    connection: {},
    localize: (key, args) => fill(fx.ui[key], args),
    callWS: async (msg) => {
      if (msg.type === "energy/get_prefs") return fx.energy_prefs;
      if (msg.type === "usage_prediction/common_control") {
        if (fx.prediction_error) throw { code: "unknown_error", message: "Failed" };
        return { entities: fx.prediction || [] };
      }
      throw new HarnessError("not served: " + msg.type);
    },
  };
}

const check = process.argv.includes("--check");
let differ = 0;
for (const { dir, files, generate } of GENERATORS) for (const fileName of files.filter((f) => f.endsWith(".json")).sort()) {
  const name = `${dir}/${fileName}`;
  const file = path.join(RESOURCES, dir, fileName);
  const fx = JSON.parse(fs.readFileSync(file, "utf8"));
  let expected;
  try {
    expected = JSON.parse(JSON.stringify(await generate(fx, hassOf(fx))));
  } catch (err) {
    // The oracle's own failure isn't HA's answer: stop, and fix the fixture or the stand-ins.
    if (err instanceof HarnessError || err?.code === "ERR_MODULE_NOT_FOUND") {
      console.error(`${name}: the oracle failed, not HA: ${err.message}`);
      process.exit(3);
    }
    // HA's view strategy throws: `generateLovelaceViewStrategy` shows its error card; Vitro sends the view to HA's page.
    expected = { error: true, message: String(err?.message ?? err) };
  }
  if (check) {
    if (JSON.stringify(expected) !== JSON.stringify(fx.expected)) { differ++; console.error(`${name}: HA generates something else`); }
    continue;
  }
  fx.expected = expected;
  fx.frontend = PIN;
  fs.writeFileSync(file, JSON.stringify(fx, null, 1) + "\n");
  console.log(`${name}: ${expected.error ? "error" : expected.type + ", " + (expected.sections || expected.cards || []).length + " sections/cards"}`);
}
process.exit(differ ? 1 : 0);
