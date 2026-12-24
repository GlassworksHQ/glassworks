#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Runs Home Assistant's own `original-states` generator (its frontend's source, Apache-2.0, at the build
// frontend_pin.py pins) on Vitro's strategy fixtures, and writes what it generates next to each fixture as the answer
// Vitro's port must give (`OriginalStatesStrategyTest`). The source is HA's TypeScript as it is, run by node with its
// types stripped: `generate-lovelace-config.ts`, `split_by_groups.ts`, `compare.ts`, `compute_entity_name_display.ts`
// and what they import. Three imports are stood in for with copies of the functions the generator calls, because their
// modules pull in the whole frontend: `domainToName` (src/data/integration.ts), `computeUserInitials` (src/data/user.ts)
// and `memoize-one` (npm). The view strategy's own wrapper (`OriginalStatesViewStrategy.generate`, a Lit element) is
// copied below, line for line.
//
// What it touches: reads HA's source from ~/.cache/glassworks-perf/src (branches.mjs fetch; this adds the one folder the
// generator needs that branches.mjs doesn't, src/panels/config/helpers, to that sparse checkout), reads and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/original-states/*.json. No network but that git
// sparse checkout, no Home Assistant.
//
//   node tools/vitro-parity/original-states-oracle.mjs          # write each fixture's `expected`
//   node tools/vitro-parity/original-states-oracle.mjs --check  # exit 1 when one differs from what HA generates
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { register } from "node:module";
import { fileURLToPath, pathToFileURL } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, "..", "..");
const FIXTURES = path.join(REPO, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/original-states");
const PIN = execFileSync("python3", [path.join(HERE, "frontend_pin.py"), "--version"], { encoding: "utf8" }).trim();
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "src");
const SRC = path.join(CACHE, `home-assistant__frontend-${PIN}`);

if (!fs.existsSync(path.join(SRC, ".glassworks-complete"))) {
  console.error(`HA's frontend ${PIN} isn't fetched: node tools/vitro-parity/branches.mjs fetch`);
  process.exit(2);
}
if (!fs.existsSync(path.join(SRC, "src/panels/config/helpers/const.ts"))) {
  execFileSync("git", ["-C", SRC, "sparse-checkout", "add", "src/panels/config/helpers/"], { stdio: "inherit" });
}

// The stand-ins, copied from the pinned source (the file each comes from is named).
const STUBS = {
  // src/data/integration.ts
  "data/integration": `export const domainToName = (localize, domain, manifest) =>
    localize(\`component.\${domain}.title\`) || manifest?.name || domain;`,
  // src/data/user.ts
  "data/user": `export const computeUserInitials = (name) => {
    if (!name) { return "?"; }
    return name.trim().split(" ").slice(0, 3).map((s) => s.substring(0, 1)).join("");
  };`,
  // memoize-one: the last arguments' answer (the generator only calls through it).
  "memoize-one": `export default function memoizeOne(fn) {
    let last; let lastArgs;
    return function (...args) {
      if (lastArgs && args.length === lastArgs.length && args.every((a, i) => a === lastArgs[i])) return last;
      lastArgs = args; last = fn.apply(this, args); return last;
    };
  }`,
};

// Resolves HA's extensionless imports to its .ts files, and the three above to their stand-ins.
register(`data:text/javascript,${encodeURIComponent(`
const STUBS = ${JSON.stringify(STUBS)};
import fs from "node:fs";
import { fileURLToPath, pathToFileURL } from "node:url";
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
}`)}`);

const lovelace = path.join(SRC, "src/panels/lovelace");
const { generateDefaultViewConfig } = await import(pathToFileURL(path.join(lovelace, "common/generate-lovelace-config.ts")).href);
const { computeEntityNameDisplay } = await import(pathToFileURL(path.join(SRC, "src/common/entity/compute_entity_name_display.ts")).href);
const { computeDomain } = await import(pathToFileURL(path.join(SRC, "src/common/entity/compute_domain.ts")).href);

/** `hass.entities` from `list_for_display`'s compressed answer, as HA's frontend expands it (`subscribeEntityRegistryDisplay`). */
function expandEntities(display) {
  const out = {};
  for (const e of display.entities) {
    out[e.ei] = {
      entity_id: e.ei, device_id: e.di, area_id: e.ai, labels: e.lb || [], translation_key: e.tk, platform: e.pl,
      entity_category: e.ec !== undefined ? display.entity_categories[e.ec] : undefined, has_entity_name: e.hn,
      name: e.en, icon: e.ic, hidden: e.hb, display_precision: e.dp, next_name_part: e.np,
    };
  }
  return out;
}

const keyed = (list, key) => Object.fromEntries(list.map((x) => [x[key], x]));

/** HA's message-format placeholders, enough for the strategy's strings (`{type}`). */
const fill = (s, args) => (s || "").replace(/\{(\w+)\}/g, (_, k) => (args && k in args ? String(args[k]) : ""));

function hassOf(fx) {
  const states = Object.fromEntries(fx.states.map((s) => [s.entity_id, s]));
  const entities = expandEntities(fx.entities);
  const devices = keyed(fx.devices, "id");
  const areas = keyed(fx.areas, "area_id");
  const registries = { entities, devices, areas, floors: {} };
  // `hass.localize` has the `title` translations only once a generation has loaded them (`titles_loaded`: a later
  // generation); the strategy's own `localize`, what `loadBackendTranslation("title")` resolved to, always has them.
  const withTitles = { ...fx.ui, ...fx.titles };
  const hassStrings = fx.titles_loaded ? withTitles : { ...fx.ui };
  return {
    states, entities, devices, areas, floors: {},
    localize: (key, args) => fill(hassStrings[key], args),
    titleLocalize: (key, args) => fill(withTitles[key], args),
    config: { state: fx.running === false ? "NOT_RUNNING" : "RUNNING", recovery_mode: !!fx.recovery_mode },
    user: { is_admin: !!fx.is_admin },
    formatEntityName: (stateObj, name, options) => computeEntityNameDisplay(stateObj, name, registries, options),
  };
}

/** `OriginalStatesViewStrategy.generate` (strategies/original-states/original-states-view-strategy.ts), copied. */
function generateView(config, hass, energyPrefs) {
  if (hass.config.state === "NOT_RUNNING") return { cards: [{ type: "starting" }] };
  if (hass.config.recovery_mode) return { cards: [{ type: "recovery-mode" }] };
  const view = generateDefaultViewConfig(hass, hass.titleLocalize, energyPrefs, config.areas, config.hide_entities_without_area, config.hide_energy);
  if (Object.values(hass.states).some((state) => computeDomain(state.entity_id) === "geo_location")) {
    if (view && view.cards) view.cards.push({ type: "map", geo_location_sources: ["all"] });
  }
  if (view.cards.length === 0) {
    return {
      type: "panel",
      cards: [{
        type: "empty-state", icon: "mdi:home-assistant", content_only: true,
        title: hass.localize("ui.panel.lovelace.strategy.original-states.empty_state_title"),
        content: hass.localize("ui.panel.lovelace.strategy.original-states.empty_state_content"),
        ...(hass.user?.is_admin ? { buttons: [{
          text: hass.localize("ui.panel.lovelace.strategy.original-states.empty_state_action"),
          appearance: "filled", variant: "brand",
          tap_action: { action: "navigate", navigation_path: "/config/integrations/dashboard" },
        }] } : {}),
      }],
    };
  }
  return view;
}

const check = process.argv.includes("--check");
let differ = 0;
for (const name of fs.readdirSync(FIXTURES).filter((f) => f.endsWith(".json")).sort()) {
  const file = path.join(FIXTURES, name);
  const fx = JSON.parse(fs.readFileSync(file, "utf8"));
  // `getComputedStyle(document.body)`, for a person with no picture.
  globalThis.document = { body: {} };
  globalThis.getComputedStyle = () => ({ getPropertyValue: (n) => (fx.css_vars || {})[n] || "" });
  const expected = JSON.parse(JSON.stringify(generateView(fx.strategy || { type: "original-states" }, hassOf(fx), fx.energy_prefs)));
  if (check) {
    if (JSON.stringify(expected) !== JSON.stringify(fx.expected)) { differ++; console.error(`${name}: HA generates something else`); }
    continue;
  }
  fx.expected = expected;
  fx.frontend = PIN;
  fs.writeFileSync(file, JSON.stringify(fx, null, 1) + "\n");
  console.log(`${name}: ${expected.cards.length} cards`);
}
process.exit(differ ? 1 : 0);
