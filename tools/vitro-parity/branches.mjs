#!/usr/bin/env node
// The branch list: every config field the render path of each card, row, tile feature and chip Vitro draws natively
// reads in its upstream source, and every branch arm on it, so the parity corpus's cases come from the source instead of
// from someone's guess at which edge cases matter.
//
// What it touches: `fetch` clones the upstream sources at their pins into ~/.cache/glassworks-perf/src (network,
// read-only upstream). Without it, reads only those clones and tools/vitro-parity/cards.json, and writes
// engines/engine-vitro/src/test/parity/branches.json, engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json,
// and the `haReads` section of site/public/vitro-compat.json. No HA, no device.
//
//     node tools/vitro-parity/branches.mjs fetch     clone each source at its pin (once per pin)
//     node tools/vitro-parity/branches.mjs           write branches.json, ha-reads.json, and site/public/vitro-compat.json's haReads
//     node tools/vitro-parity/branches.mjs --check   exit 1 when the committed outputs differ from the sources, or HA has a
//                                                    card type or a row domain that Vitro's lists don't
//
// The pins are the harness's own: HA's frontend is the build tools/vitro-parity/frontend_pin.py pins (its git tag in
// home-assistant/frontend), and each community card is the release tools/vitro-parity/cards.json pins. When a pin moves,
// `fetch` then a run lists the new fields and branches, and tools/vitro-parity/sweep.py turns them into cases.
//
// What counts as a branch (TypeScript's parser, no type checker): every read of a field of the card's config type, from
// the config itself (`this._config.icon`, `config.icon`, `context.config.icon`), a string-keyed getter
// (`this.getValue("icon")`) or a local that holds one (`const icon = this._config.icon`), classified by where it sits:
//
//   truthiness   `if (x)`, `!x`, `x ? a : b`, `x && …`        arms: set, unset (and "" for a string, false for a boolean)
//   default      `x ?? d`, `x || d`                           arms: unset, the default when it's a literal
//   compare      `x === "lit"`, `x !== false`                 arms: each literal
//   switch       `switch (x) { case "a": … }`                 arms: each case
//   includes     `["a", "b"].includes(x)`                     arms: each element
//   length       `x.length`, `x?.length`                      arms: [] and a list
//   read         passed on (to an element, a helper)          arms: set, unset, empty
//
// plus the values of an enum (a union of literals in the config type, an editor schema's select options). The editor
// schemas (`name: "field"` with a selector) add their options and their `default`.
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { createHash } from "node:crypto";
import ts from "typescript";
import { unknownToVitro } from "./lib/typelists.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, "..", "..");
const OUT = path.join(REPO, "engines/engine-vitro/src/test/parity/branches.json");
export const HA_READS = path.join(REPO, "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json");
export const SITE_COMPAT = path.join(REPO, "site/public/vitro-compat.json");
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "src");
export const MARK = "tools/vitro-parity/branches.mjs";

// ---- the sources and their pins

/**
 * HA's frontend build the harness draws its references with (tools/vitro-parity/frontend_pin.py, the corpus's default
 * release unless GW_VITRO_PARITY_HA picks another), which is also its git tag.
 */
export function frontendPin() {
  return execFileSync("python3", [path.join(HERE, "frontend_pin.py"), "--version"], { encoding: "utf8" }).trim();
}

function cardPin(name) {
  const cards = JSON.parse(fs.readFileSync(path.join(HERE, "cards.json"), "utf8")).cards;
  const c = cards.find((x) => x.name === name);
  if (!c) throw new Error(`cards.json pins no ${name}`);
  return { repo: c.repo, ref: c.version };
}

/** Native custom cards other than Mushroom's, by the cards.json name of their source. */
const CUSTOM = {
  "custom:bubble-card": "Bubble-Card",
  "custom:auto-entities": "lovelace-auto-entities",
  "custom:layout-card": "lovelace-layout-card",
  "custom:stack-in-card": "stack-in-card",
  "custom:mod-card": "lovelace-card-mod",
  "custom:mini-media-player": "mini-media-player",
};

/** Custom entities rows Vitro draws, by the cards.json name of their source. */
const CUSTOM_ROWS = { "custom:slider-entity-row": "slider-entity-row", "custom:multiple-entity-row": "multiple-entity-row" };

export function sources() {
  const out = {
    frontend: { repo: "home-assistant/frontend", ref: frontendPin(), sparse: ["src/panels/lovelace/", "src/data/", "src/common/"] },
    mushroom: cardPin("lovelace-mushroom"),
  };
  for (const name of [...Object.values(CUSTOM), ...Object.values(CUSTOM_ROWS)]) out[name] = cardPin(name);
  return out;
}

const srcDir = (s) => path.join(CACHE, `${s.repo.replace("/", "__")}-${s.ref}`);
/** Written once a source's clone and checkout have both succeeded: a half-made one is never reused or read. */
const COMPLETE = ".glassworks-complete";
const complete = (dir) => fs.existsSync(path.join(dir, COMPLETE));

function fetchSources() {
  fs.mkdirSync(CACHE, { recursive: true });
  for (const [id, s] of Object.entries(sources())) {
    const dir = srcDir(s);
    if (complete(dir)) { console.log(`${id}: ${s.repo} ${s.ref} (cached)`); continue; }
    // a clone an earlier fetch left halfway: start over
    fs.rmSync(dir, { recursive: true, force: true });
    const url = `https://github.com/${s.repo}`;
    if (s.sparse) {
      execFileSync("git", ["clone", "-q", "--filter=blob:none", "--no-checkout", "--depth", "1", "--branch", s.ref, url, dir], { stdio: "inherit" });
      execFileSync("git", ["-C", dir, "sparse-checkout", "set", "--no-cone", ...s.sparse], { stdio: "inherit" });
      execFileSync("git", ["-C", dir, "-c", "advice.detachedHead=false", "checkout", "-q", s.ref], { stdio: "inherit" });
    } else {
      execFileSync("git", ["-c", "advice.detachedHead=false", "clone", "-q", "--depth", "1", "--branch", s.ref, url, dir], { stdio: "inherit" });
    }
    fs.writeFileSync(path.join(dir, COMPLETE), `${commitOf(dir)}\n`);
    console.log(`${id}: ${s.repo} ${s.ref} -> ${dir}`);
  }
}

const commitOf = (dir) => execFileSync("git", ["-C", dir, "rev-parse", "HEAD"], { encoding: "utf8" }).trim();

// ---- the targets: the upstream cards, rows, tile features and Mushroom chips this extractor reads

const FE = "src/panels/lovelace";
/** Built-in HA frontend cards extracted from home-assistant/frontend. */
const BUILTIN_CARDS = [
  "alarm-panel", "alert", "area", "button", "calendar", "clock", "conditional", "date", "discovered-devices", "distribution",
  "empty-state", "energy-carbon-consumed-gauge", "energy-compare", "energy-date-selection", "energy-devices-detail-graph", "energy-devices-graph",
  "energy-distribution", "energy-gas-graph", "energy-grid-balance", "energy-grid-neutrality-gauge", "energy-sankey", "energy-self-sufficiency-gauge",
  "energy-solar-consumed-gauge", "energy-solar-graph", "energy-sources-table", "energy-usage-graph", "energy-water-graph", "entities", "entity", "entity-button", "entity-filter", "gas-flow-sankey", "gas-sankey", "gauge", "glance", "grid",
  "heading", "history-graph", "home-summary", "horizontal-stack", "humidifier", "iframe", "light", "logbook",
  "markdown", "media-control", "picture", "picture-elements", "picture-entity", "picture-glance",
  "plant-status", "power-sankey", "power-sources-graph", "repairs", "section", "sensor", "shopping-list", "shortcut", "starting", "statistic",
  "statistics-graph", "thermostat", "tile", "timer-list", "todo-list", "toggle-group", "updates", "vertical-stack", "water-flow-sankey", "water-sankey",
  "weather-forecast",
];
/** Mushroom cards extracted from piitaya/lovelace-mushroom (without the `custom:mushroom-` prefix or `-card` suffix). */
const MUSHROOM_CARDS = [
  "alarm-control-panel", "chips", "climate", "cover", "empty", "entity", "fan", "humidifier",
  "light", "lock", "media-player", "number", "person", "select", "template", "title", "vacuum",
];
/** Tile features extracted from home-assistant/frontend. */
const TILE_FEATURES = [
  "alarm-modes", "area-controls", "bar-gauge", "button", "climate-fan-modes", "climate-hvac-modes", "climate-preset-modes", "climate-swing-horizontal-modes",
  "climate-swing-modes", "counter-actions", "cover-open-close", "cover-position", "cover-position-favorite", "cover-tilt",
  "cover-tilt-favorite", "cover-tilt-position", "date-set", "fan-direction", "fan-oscillate", "fan-preset-modes", "fan-speed",
  "humidifier-modes", "humidifier-toggle", "lawn-mower-commands",
  "light-brightness", "light-color", "light-color-favorites", "light-color-temp", "light-effect", "lock-commands", "lock-open-door", "media-player-playback",
  "media-player-sound-mode", "media-player-source", "media-player-volume-buttons",
  "media-player-volume-slider", "numeric-input", "precipitation-forecast", "select-options",
  "target-humidity", "target-temperature", "temperature-forecast", "timer-actions", "timer-presets", "toggle", "update-actions",
  "vacuum-commands", "vacuum-fan-speed", "valve-open-close", "valve-position", "valve-position-favorite",
];
/**
 * Tile features drawn by HuiModeSelectCardFeatureBase (hui-mode-select-card-feature-base.ts), whose render path
 * reads their `style`: its file is theirs too, so configReads derives the field.
 */
const MODE_SELECT_FEATURES = new Set([
  "climate-fan-modes", "climate-preset-modes", "climate-swing-modes", "climate-swing-horizontal-modes",
  "fan-direction", "fan-preset-modes", "humidifier-modes", "light-effect", "vacuum-fan-speed",
]);
/** Mushroom chips extracted from piitaya/lovelace-mushroom. */
const MUSHROOM_CHIPS = ["action", "alarm-control-panel", "back", "entity", "light", "menu", "quickbar", "spacer", "template", "weather"];
/**
 * Native targets whose upstream source this extractor doesn't read yet, with why:
 * test/branches.test.mjs fails on any other native target in native-options.json missing from targets().
 */
export const UNSWEPT = {
  "card:custom:clock-weather-card": "hand-written clock-weather-card* cases cover its options (source not extracted yet)",
  "card:custom:bar-card": "hand-written bar-card* cases cover its options (source not extracted yet)",
  "card:custom:gap-card": "the hand-written layout-card-gap-in-stack case shows its height, the only option it draws",
  "card:custom:horizon-card": "hand-written horizon-card* cases and HorizonCardTest cover its options (source not extracted yet)",
  "card:custom:layout-break": "it has no options and draws nothing; layout-card-gap-in-stack has one",
  "card:custom:mini-graph-card": "hand-written mini-graph-card* cases cover its options (source not extracted yet)",
  "card:custom:modern-circular-gauge": "hand-written modern-circular-gauge* cases cover its options (source not extracted yet)",
  "card:custom:swipe-card": "cards.json pins no source for it, so the harness can't load it in HA either",
  "card:custom:vertical-stack-in-card": "hand-written vertical-stack-in-card* cases cover its options (source not extracted yet)",
  "card:custom:weather-card": "cards.json pins no source for it, so the harness can't load it in HA either",
  "card:energy-heat-graph": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergyResourceGraphTest covers it until the pin moves (#5264)",
  "card:energy-resource-graph": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergyResourceGraphTest covers it until the pin moves (#5264)",
  "card:heat-sankey": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergySankeyJanuaryTest covers it until the pin moves (#5264)",
  "card:energy-resource-sankey": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergySankeyJanuaryTest covers it until the pin moves (#5264)",
  "card:energy-resource-flow-sankey": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergySankeyJanuaryTest covers it until the pin moves (#5264)",
  "card:gas-devices-graph": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergyDevicesJanuaryTest covers it until the pin moves (#5264)",
  "card:gas-devices-detail-graph": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergyDevicesJanuaryTest covers it until the pin moves (#5264)",
  "card:water-devices-graph": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergyDevicesJanuaryTest covers it until the pin moves (#5264)",
  "card:water-devices-detail-graph": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergyDevicesJanuaryTest covers it until the pin moves (#5264)",
  "card:heat-devices-graph": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergyDevicesJanuaryTest covers it until the pin moves (#5264)",
  "card:heat-devices-detail-graph": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; EnergyDevicesJanuaryTest covers it until the pin moves (#5264)",
  "feature:time-set": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; TileTimeSetTest covers it until the pin moves (#5266)",
  "feature:timer-progress": "Home Assistant 2027.1's, which the pinned frontend doesn't have yet; TileTimerProgressTest covers it until the pin moves (#5266)",
  "feature:trend-graph": "hand-written tile-trend-graph-* cases cover its options with a sensor's history, which a sweep case has no fixture for (#1933; sweeping it is #1935)",
  "feature:water-heater-operation-modes": "hand-written tile-water-heater* cases cover its options (the sweep's home has no water heater)",
  "row:cast": "the hand-written entities-cast-row case shows each option that changes what a browser that can't cast draws (name, icon, hide_if_unavailable); view and dashboard only matter once one can",
  "row:custom:mushroom-template-card": "the row is the card itself, whose options card:custom:mushroom-template-card sweeps; hand-written entities-mushroom-template-* cases cover it as a row",
  "row:custom:mini-graph-card": "the row is the card itself, whose options card:custom:mini-graph-card sweeps; hand-written entities-mini-graph-row covers it as a row",
};
/**
 * Config fields for untyped targets that can't be derived from configReads(root, files) alone:
 * - Bubble Card is pure JS whose configReads finds 150+ keys across all card types (most unsupported). A card type with
 *   files of its own is derived from those instead (JS_CARD_FILES);
 * - climate-hvac-modes and select-options inherit `style` from hui-mode-select-card-feature-base.ts.
 * Kept here so branches.json never depends on native-options.json; test/branches.test.mjs fails if
 * native-options.json claims a field on an untyped target that is neither derived nor listed here.
 */
export const UNTYPED_FIELDS = {
  "card:custom:bubble-card": [
    "attribute", "button_action", "button_type", "card_layout", "card_type", "columns", "double_tap_action",
    "entity", "force_icon", "hold_action", "icon", "modules", "name", "rows", "scrolling_effect",
    "show_attribute", "show_icon", "show_last_changed", "show_last_updated", "show_name",
    "show_state", "state_color", "tap_action", "use_accent_color",
  ],
  "feature:climate-hvac-modes": ["style"],
  "feature:select-options": ["style"],
};
/** A pure-JS card's files whose config reads are its fields: Bubble Card's pop-up, media player and standalone sub-buttons. */
const JS_CARD_FILES = {
  "custom:bubble-card": /^src\/(cards\/(pop-up|media-player|sub-buttons)|components\/slider)\//,
};
/** Cards whose file doesn't follow hui-<type>-card.ts. */
const CARD_FILES = {
  "vertical-stack": [`${FE}/cards/hui-vertical-stack-card.ts`, `${FE}/cards/hui-stack-card.ts`],
  "horizontal-stack": [`${FE}/cards/hui-horizontal-stack-card.ts`, `${FE}/cards/hui-stack-card.ts`],
  grid: [`${FE}/cards/hui-grid-card.ts`, `${FE}/cards/hui-stack-card.ts`],
  section: [`${FE}/sections/hui-grid-section.ts`],
  tile: [`${FE}/cards/hui-tile-card.ts`, `${FE}/cards/tile/badges/tile-badge.ts`],
  clock: [`${FE}/cards/hui-clock-card.ts`, `${FE}/cards/clock/hui-clock-card-digital.ts`, `${FE}/cards/clock/hui-clock-card-analog.ts`, `${FE}/cards/clock/clock-date-format.ts`],
  "entity-button": [`${FE}/cards/hui-entity-button-card.ts`, `${FE}/cards/hui-button-card.ts`],
  "shopping-list": [`${FE}/cards/hui-todo-list-card.ts`],
  entities: [`${FE}/cards/hui-entities-card.ts`],
  "water-sankey": [`${FE}/cards/water-gas/hui-water-gas-sankey-card.ts`],
  "gas-sankey": [`${FE}/cards/water-gas/hui-water-gas-sankey-card.ts`],
  "water-flow-sankey": [`${FE}/cards/water-gas/hui-water-gas-flow-sankey-card.ts`],
  "gas-flow-sankey": [`${FE}/cards/water-gas/hui-water-gas-flow-sankey-card.ts`],
};
/** Mushroom's shared helpers that read the card config (its appearance and its state info). */
const MUSHROOM_SHARED = ["src/utils/appearance.ts", "src/utils/base-card.ts", "src/utils/info.ts", "src/shared/state-info.ts"];
/** A Mushroom card's own helpers that read its config, beside its card file (the media player's name, state and icon). */
const MUSHROOM_HELPERS = {
  "media-player": ["src/cards/media-player-card/utils.ts"],
};
/** Rows by their `type` (special rows), and the plain entity row (no type), by the domain the generator uses. */
const ROW_FILES = {
  "(entity)": [`${FE}/entity-rows/hui-toggle-entity-row.ts`, `${FE}/components/hui-generic-entity-row.ts`],
  "(entity:sensor)": [`${FE}/entity-rows/hui-sensor-entity-row.ts`, `${FE}/components/hui-generic-entity-row.ts`],
  "simple-entity": [`${FE}/entity-rows/hui-simple-entity-row.ts`, `${FE}/components/hui-generic-entity-row.ts`],
  "toggle-entity": [`${FE}/entity-rows/hui-toggle-entity-row.ts`, `${FE}/components/hui-generic-entity-row.ts`],
  attribute: [`${FE}/special-rows/hui-attribute-row.ts`, `${FE}/components/hui-generic-entity-row.ts`],
  section: [`${FE}/special-rows/hui-section-row.ts`],
  button: [`${FE}/special-rows/hui-button-row.ts`],
  "call-service": [`${FE}/special-rows/hui-call-service-row.ts`, `${FE}/special-rows/hui-button-row.ts`],
  "perform-action": [`${FE}/special-rows/hui-call-service-row.ts`, `${FE}/special-rows/hui-button-row.ts`],
  text: [`${FE}/special-rows/hui-text-row.ts`],
  weblink: [`${FE}/special-rows/hui-weblink-row.ts`],
  buttons: [`${FE}/special-rows/hui-buttons-row.ts`, `${FE}/components/hui-buttons-base.ts`],
  conditional: [`${FE}/special-rows/hui-conditional-row.ts`, `${FE}/components/hui-conditional-base.ts`],
  divider: [`${FE}/special-rows/hui-divider-row.ts`],
};

/** Every upstream target this extractor reads, with the source files its render path is in. */
export function targets() {
  const out = {};
  for (const type of BUILTIN_CARDS) {
    const files = CARD_FILES[type] || [`${FE}/cards/${type.startsWith("energy-") || type.startsWith("power-") ? "energy/" : ""}hui-${type}-card.ts`];
    out[`card:${type}`] = { source: "frontend", files, editors: [`${FE}/editor/config-elements/hui-${type}-card-editor.ts`] };
  }
  for (const n of MUSHROOM_CARDS) {
    const d = `src/cards/${n}-card`;
    // EmptyCard extends MushroomBaseElement (no config at all), not MushroomBaseCard.
    const shared = n === "empty" ? [] : MUSHROOM_SHARED;
    out[`card:custom:mushroom-${n}-card`] = {
      source: "mushroom",
      files: [`${d}/${n}-card.ts`, ...(MUSHROOM_HELPERS[n] || []), ...shared],
      types: [`${d}/${n}-card-config.ts`],
      editors: [`${d}/${n}-card-editor.ts`],
    };
  }
  for (const [type, source] of Object.entries(CUSTOM)) {
    out[`card:${type}`] = { source, files: type === "custom:mod-card" ? ["src/mod-card.ts"] : "src", js: type === "custom:bubble-card", own: JS_CARD_FILES[type] };
  }
  for (const [row, files] of Object.entries(ROW_FILES)) {
    out[`row:${row}`] = { source: "frontend", files };
  }
  for (const [row, source] of Object.entries(CUSTOM_ROWS)) out[`row:${row}`] = { source, files: "src" };
  for (const f of TILE_FEATURES) {
    const files = [`${FE}/card-features/hui-${f}-card-feature.ts`, ...(MODE_SELECT_FEATURES.has(f) ? [`${FE}/card-features/hui-mode-select-card-feature-base.ts`] : [])];
    out[`feature:${f}`] = { source: "frontend", files, editors: [`${FE}/editor/config-elements/hui-${f}-card-feature-editor.ts`] };
  }
  for (const chip of MUSHROOM_CHIPS) {
    out[`chip:${chip}`] = { source: "mushroom", files: [`src/cards/chips-card/chips/${chip}-chip.ts`], types: ["src/utils/lovelace/chip/types.ts"], editors: [`src/cards/chips-card/chips/${chip}-chip-editor.ts`] };
  }
  return out;
}

// ---- parsing

const parsed = new Map();
function parse(file) {
  if (!parsed.has(file)) {
    const text = fs.readFileSync(file, "utf8");
    parsed.set(file, ts.createSourceFile(file, text, ts.ScriptTarget.Latest, true, file.endsWith(".js") ? ts.ScriptKind.JS : ts.ScriptKind.TS));
  }
  return parsed.get(file);
}

function walk(node, fn) {
  fn(node);
  ts.forEachChild(node, (c) => walk(c, fn));
}

const lineOf = (sf, node) => sf.getLineAndCharacterOfPosition(node.getStart(sf)).line + 1;

/** A community card's own source files: everything under src/ but its editor, translations and tests. */
function sourceFiles(root) {
  const out = [];
  const visit = (d) => {
    for (const e of fs.readdirSync(path.join(root, d), { withFileTypes: true })) {
      const p = `${d}/${e.name}`;
      if (e.isDirectory()) { if (!/^(editor|localize|locales|translations|test|tests|__tests__)$/.test(e.name)) visit(p); }
      else if (/\.(ts|js)$/.test(e.name) && !/(\.d\.ts|\.test\.[tj]s|editor\.[tj]s)$/.test(e.name)) out.push(p);
    }
  };
  visit("src");
  return out.sort();
}

/** Every .ts file under [root]'s [dirs], for finding a type by name. */
function tsFiles(root, dirs) {
  const out = [];
  const visit = (d) => {
    if (!fs.existsSync(d)) return;
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      const p = path.join(d, e.name);
      if (e.isDirectory()) visit(p);
      else if (e.name.endsWith(".ts") && !e.name.endsWith(".d.ts")) out.push(p);
    }
  };
  for (const d of dirs) visit(path.join(root, d));
  return out.sort();
}

/** Type declarations by name across a source tree: name -> [node, sourceFile]. Found by a text scan first, then parsed. */
export function typeIndex(root, dirs) {
  const idx = new Map();
  for (const f of tsFiles(root, dirs)) {
    const text = fs.readFileSync(f, "utf8");
    // types, and the constant arrays a type reads (`(typeof MODES)[number]`), which may sit in a file of their own
    if (!/\b(interface|type)\s+\w/.test(text) && !/\bconst\s+\w+\s*=\s*\[/.test(text)) continue;
    const sf = parse(f);
    for (const st of sf.statements) {
      if ((ts.isInterfaceDeclaration(st) || ts.isTypeAliasDeclaration(st)) && !idx.has(st.name.text)) idx.set(st.name.text, [st, sf]);
      // `const X = ["a", "b"] as const` backs `(typeof X)[number]`
      if (ts.isVariableStatement(st)) {
        for (const d of st.declarationList.declarations) {
          if (ts.isIdentifier(d.name) && d.initializer && !idx.has(`const:${d.name.text}`)) idx.set(`const:${d.name.text}`, [d, sf]);
        }
      }
    }
  }
  return idx;
}

/** Fields every card config has, from LovelaceCardConfig: not the card's own. */
export const BASE_FIELDS = new Set(["type", "index", "view_index", "view_layout", "layout_options", "grid_options", "visibility", "disabled", "card_mod", "theme", "entity_id"]);

function literalValue(n) {
  if (!n) return undefined;
  if (ts.isParenthesizedExpression(n) || ts.isAsExpression(n)) return literalValue(n.expression);
  if (ts.isStringLiteral(n) || ts.isNoSubstitutionTemplateLiteral(n)) return n.text;
  if (ts.isNumericLiteral(n)) return Number(n.text);
  if (n.kind === ts.SyntaxKind.TrueKeyword) return true;
  if (n.kind === ts.SyntaxKind.FalseKeyword) return false;
  if (ts.isPrefixUnaryExpression(n) && n.operator === ts.SyntaxKind.MinusToken && ts.isNumericLiteral(n.operand)) return -Number(n.operand.text);
  if (ts.isLiteralTypeNode(n)) return literalValue(n.literal);
  return undefined;
}

/** A type node as a field kind: {kind: string|boolean|number|array|object|action, values: [literals]}. */
function kindOf(node, idx, seen = new Set()) {
  const k = { kinds: new Set(), values: [] };
  const add = (o) => { o.kinds.forEach((x) => k.kinds.add(x)); k.values.push(...o.values); };
  if (!node) { k.kinds.add("any"); return k; }
  switch (node.kind) {
    case ts.SyntaxKind.StringKeyword: k.kinds.add("string"); return k;
    case ts.SyntaxKind.BooleanKeyword: k.kinds.add("boolean"); return k;
    case ts.SyntaxKind.NumberKeyword: k.kinds.add("number"); return k;
    case ts.SyntaxKind.AnyKeyword: case ts.SyntaxKind.UnknownKeyword: k.kinds.add("any"); return k;
  }
  if (ts.isLiteralTypeNode(node)) {
    const v = literalValue(node.literal);
    if (v !== undefined) { k.kinds.add(typeof v); k.values.push(v); }
    return k;
  }
  if (ts.isUnionTypeNode(node)) { node.types.forEach((t) => add(kindOf(t, idx, seen))); return k; }
  if (ts.isParenthesizedTypeNode(node)) return kindOf(node.type, idx, seen);
  if (ts.isArrayTypeNode(node) || ts.isTupleTypeNode(node)) { k.kinds.add("array"); return k; }
  if (ts.isTypeLiteralNode(node)) { k.kinds.add("object"); return k; }
  const queried = ts.isIndexedAccessTypeNode(node) && (ts.isParenthesizedTypeNode(node.objectType) ? node.objectType.type : node.objectType);
  if (queried && ts.isTypeQueryNode(queried)) {
    // (typeof X)[number] over `const X = [...] as const`
    const name = queried.exprName.getText();
    const d = idx.get(`const:${name}`);
    let init = d && d[0].initializer;
    while (init && (ts.isAsExpression(init) || ts.isParenthesizedExpression(init))) init = init.expression;
    if (init && ts.isArrayLiteralExpression(init)) init.elements.forEach((e) => { const v = literalValue(e); if (v !== undefined) { k.kinds.add(typeof v); k.values.push(v); } });
    else k.kinds.add("any");
    return k;
  }
  if (ts.isTypeReferenceNode(node)) {
    const name = node.typeName.getText();
    if (name === "Array" || name === "ReadonlyArray") { k.kinds.add("array"); return k; }
    if (name === "Record") { k.kinds.add("object"); return k; }
    if (/ActionConfig$/.test(name)) { k.kinds.add("action"); return k; }
    if (seen.has(name)) { k.kinds.add("object"); return k; }
    const d = idx.get(name);
    if (!d) { k.kinds.add("object"); return k; }
    if (ts.isTypeAliasDeclaration(d[0])) return kindOf(d[0].type, idx, new Set([...seen, name]));
    k.kinds.add("object");
    return k;
  }
  k.kinds.add("object");
  return k;
}

/** A superstruct schema's kind: `string()`, `optional(enums(LAYOUTS))`, `layoutStruct`, `union([...])`. */
function structKind(n, idx, seen = new Set()) {
  const k = { kinds: new Set(), values: [], optional: false };
  n = strip(n);
  if (!n) { k.kinds.add("any"); return k; }
  if (ts.isIdentifier(n)) {
    if (seen.has(n.text)) { k.kinds.add("any"); return k; }
    const d = idx.get(`const:${n.text}`);
    if (d && d[0].initializer) return structKind(d[0].initializer, idx, new Set([...seen, n.text]));
    k.kinds.add("any");
    return k;
  }
  if (!ts.isCallExpression(n)) { k.kinds.add("any"); return k; }
  const fn = n.expression.getText();
  const arg = n.arguments[0];
  switch (fn) {
    case "optional": { const i = structKind(arg, idx, seen); i.optional = true; return i; }
    case "string": k.kinds.add("string"); return k;
    case "boolean": k.kinds.add("boolean"); return k;
    case "number": case "integer": k.kinds.add("number"); return k;
    case "array": k.kinds.add("array"); return k;
    case "object": case "type": case "record": case "assign": k.kinds.add("object"); return k;
    case "literal": { const v = literalValue(arg); if (v !== undefined) { k.kinds.add(typeof v); k.values.push(v); } return k; }
    case "enums": {
      let a = strip(arg);
      if (a && ts.isIdentifier(a)) { const d = idx.get(`const:${a.text}`); a = d && strip(d[0].initializer); }
      if (a && ts.isArrayLiteralExpression(a)) for (const e of a.elements) { const v = literalValue(e); if (v !== undefined) { k.kinds.add(typeof v); k.values.push(v); } }
      if (!k.kinds.size) k.kinds.add("string");
      return k;
    }
    case "union": {
      if (arg && ts.isArrayLiteralExpression(arg)) for (const e of arg.elements) { const i = structKind(e, idx, seen); i.kinds.forEach((x) => k.kinds.add(x)); k.values.push(...i.values); }
      return k;
    }
  }
  if (/actionConfigStruct/i.test(fn) || /actionConfigStruct/i.test(n.getText())) { k.kinds.add("action"); return k; }
  k.kinds.add("any");
  return k;
}

/** A superstruct `object({...})` (or `assign(a, b)`) const's keys into [out]. */
function structFields(name, idx, out, seen = new Set()) {
  if (seen.has(name)) return;
  seen.add(name);
  const d = idx.get(`const:${name}`);
  let init = d && strip(d[0].initializer);
  if (!init || !ts.isCallExpression(init)) return;
  const fn = init.expression.getText();
  if (fn === "assign") { for (const a of init.arguments) if (ts.isIdentifier(strip(a))) structFields(strip(a).text, idx, out, seen); return; }
  if ((fn === "object" || fn === "type") && init.arguments[0] && ts.isObjectLiteralExpression(init.arguments[0])) {
    for (const p of init.arguments[0].properties) {
      if (!ts.isPropertyAssignment(p)) continue;
      const f = p.name.getText().replace(/["']/g, "");
      if (BASE_FIELDS.has(f) || out.has(f)) continue;
      const sk = structKind(p.initializer, idx);
      if (/action$/.test(f) && sk.kinds.has("any")) { sk.kinds.delete("any"); sk.kinds.add("action"); }
      out.set(f, { kinds: sk.kinds, values: sk.values, optional: sk.optional, deprecated: false });
    }
  }
}

/** The fields of a config type: name -> {kind, values, optional}, through `extends`, intersections and aliases. */
function fieldsOf(name, idx, out = new Map(), seen = new Set()) {
  if (seen.has(name)) return out;
  seen.add(name);
  const d = idx.get(name);
  if (!d) return out;
  const [decl] = d;
  const members = (list) => {
    for (const m of list) {
      if (!ts.isPropertySignature(m) || !m.name) continue;
      const f = m.name.getText().replace(/^["']|["']$/g, "");
      if (BASE_FIELDS.has(f) || out.has(f)) continue;
      const deprecated = ts.getJSDocTags(m).some((t) => t.tagName.text === "deprecated");
      out.set(f, { ...kindOf(m.type, idx), optional: !!m.questionToken, deprecated });
    }
  };
  const fromType = (t) => {
    if (!t) return;
    if (ts.isTypeReferenceNode(t) && t.typeName.getText() === "Infer" && t.typeArguments?.[0] && ts.isTypeQueryNode(t.typeArguments[0])) {
      structFields(t.typeArguments[0].exprName.getText(), idx, out);
      return;
    }
    if (ts.isTypeReferenceNode(t) && t.typeName.getText() === "Omit" && t.typeArguments?.length === 2) {
      const inner = new Map();
      fromTypeInto(t.typeArguments[0], inner);
      const drop = kindOf(t.typeArguments[1], idx).values;
      for (const [k, v] of inner) if (!drop.includes(k) && !out.has(k)) out.set(k, v);
      return;
    }
    if (ts.isTypeLiteralNode(t)) members(t.members);
    else if (ts.isIntersectionTypeNode(t)) t.types.forEach(fromType);
    else if (ts.isParenthesizedTypeNode(t)) fromType(t.type);
    else if (ts.isTypeReferenceNode(t)) fieldsOf(t.typeName.getText(), idx, out, seen);
    else if (ts.isUnionTypeNode(t)) t.types.forEach(fromType);
  };
  function fromTypeInto(t, into) {
    // an Omit's inner type, read into its own map first
    if (ts.isTypeReferenceNode(t) && t.typeName.getText() === "Infer" && t.typeArguments?.[0] && ts.isTypeQueryNode(t.typeArguments[0])) structFields(t.typeArguments[0].exprName.getText(), idx, into);
    else if (ts.isTypeReferenceNode(t)) fieldsOf(t.typeName.getText(), idx, into, new Set(seen));
    else if (ts.isTypeLiteralNode(t)) for (const m of t.members) if (ts.isPropertySignature(m) && m.name) into.set(m.name.getText(), { ...kindOf(m.type, idx), optional: !!m.questionToken });
    else if (ts.isTypeReferenceNode(t) || ts.isIntersectionTypeNode(t)) fromType(t);
  }
  if (ts.isInterfaceDeclaration(decl)) {
    members(decl.members);
    for (const h of decl.heritageClauses || []) for (const e of h.types) fieldsOf(e.expression.getText(), idx, out, seen);
  } else fromType(decl.type);
  return out;
}

/** The config type a file's element keeps: `_config?: X`, `config?: X` or `setConfig(config: X)`. */
function configTypeOf(sf) {
  let found = null;
  const isParam = (name, n) => {
    for (let p = n; p; p = p.parent) if (p.typeParameters?.some((tp) => tp.name.text === name)) return true;
    return false;
  };
  // `class X extends MushroomBaseCard<PersonCardConfig>`: the base keeps `_config?: T`
  walk(sf, (n) => {
    if (found || !ts.isClassDeclaration(n)) return;
    for (const h of n.heritageClauses || []) for (const e of h.types) {
      const arg = e.typeArguments?.[0];
      if (!found && arg && ts.isTypeReferenceNode(arg) && /Config$/.test(arg.typeName.getText())) found = arg.typeName.getText();
    }
  });
  walk(sf, (n) => {
    if (found) return;
    if ((ts.isPropertyDeclaration(n) || ts.isMethodDeclaration(n)) && n.type && ts.isTypeReferenceNode(n.type) && isParam(n.type.typeName.getText(), n)) return;
    if (ts.isPropertyDeclaration(n) && n.name && /^_?config$/.test(n.name.getText()) && n.type && ts.isTypeReferenceNode(n.type)) found = n.type.typeName.getText();
    if (ts.isMethodDeclaration(n) && n.name.getText() === "setConfig" && n.parameters[0]?.type && ts.isTypeReferenceNode(n.parameters[0].type)) found = n.parameters[0].type.typeName.getText();
  });
  return found;
}

// ---- reads and branches

const strip = (n) => {
  while (n && (ts.isNonNullExpression(n) || ts.isParenthesizedExpression(n) || ts.isAsExpression(n))) n = n.expression;
  return n;
};

/** Whether [n] is the config object: `this._config`, `this.config`, `config`, `_config`, `context.config`, `cardConfig`. */
function isConfigExpr(n) {
  n = strip(n);
  if (!n) return false;
  if (ts.isIdentifier(n)) return /^(_?config|cardConfig|card_config)$/.test(n.text);
  if (ts.isPropertyAccessExpression(n)) return /^_?config$/.test(n.name.text) && (n.expression.kind === ts.SyntaxKind.ThisKeyword || ts.isIdentifier(strip(n.expression)));
  return false;
}

/** The outermost node of a read: through `!`, `?.` and parentheses, and a sub-field (`x.action`). */
function climb(n) {
  let sub = null;
  for (;;) {
    const p = n.parent;
    if (p && (ts.isNonNullExpression(p) || ts.isParenthesizedExpression(p) || ts.isAsExpression(p))) { n = p; continue; }
    if (p && ts.isPropertyAccessExpression(p) && p.expression === n && sub === null && p.name.text !== "length") { sub = p.name.text; n = p; continue; }
    return { node: n, sub };
  }
}

/** How a read is used: [{how, value?}] (see the header). */
function classify(read) {
  const { node, sub } = climb(read);
  const p = node.parent;
  const out = [];
  const lit = (x) => literalValue(strip(x));
  if (p && ts.isPropertyAccessExpression(p) && p.name.text === "length") return [{ how: "length", sub }];
  if (p && ts.isBinaryExpression(p)) {
    const op = p.operatorToken.kind;
    if ((op === ts.SyntaxKind.QuestionQuestionToken || op === ts.SyntaxKind.BarBarToken) && p.left === node) {
      const v = lit(p.right);
      out.push({ how: "default", sub, value: v, expr: v === undefined ? p.right.getText().slice(0, 60) : undefined });
      // `x || y` in a condition is truthiness too
      return out;
    }
    if ([ts.SyntaxKind.EqualsEqualsEqualsToken, ts.SyntaxKind.ExclamationEqualsEqualsToken, ts.SyntaxKind.EqualsEqualsToken, ts.SyntaxKind.ExclamationEqualsToken].includes(op)) {
      const other = p.left === node ? p.right : p.left;
      const v = lit(other);
      if (v !== undefined) return [{ how: "compare", sub, value: v }];
      if (strip(other)?.kind === ts.SyntaxKind.UndefinedKeyword || (ts.isIdentifier(strip(other)) && strip(other).text === "undefined")) return [{ how: "truthiness", sub }];
      return [{ how: "read", sub }];
    }
    if (op === ts.SyntaxKind.AmpersandAmpersandToken || op === ts.SyntaxKind.BarBarToken) return [{ how: "truthiness", sub }];
  }
  if (p && ts.isPrefixUnaryExpression(p) && p.operator === ts.SyntaxKind.ExclamationToken) return [{ how: "truthiness", sub }];
  if (p && (ts.isIfStatement(p) || ts.isWhileStatement(p)) && p.expression === node) return [{ how: "truthiness", sub }];
  if (p && ts.isConditionalExpression(p) && p.condition === node) return [{ how: "truthiness", sub }];
  if (p && ts.isCallExpression(p) && ts.isIdentifier(p.expression) && p.expression.text === "Boolean") return [{ how: "truthiness", sub }];
  if (p && ts.isSwitchStatement(p) && p.expression === node) {
    const values = [];
    for (const c of p.caseBlock.clauses) if (ts.isCaseClause(c)) { const v = lit(c.expression); if (v !== undefined) values.push(v); }
    return values.map((value) => ({ how: "switch", sub, value }));
  }
  if (p && ts.isCallExpression(p) && p.arguments.includes(node) && ts.isPropertyAccessExpression(p.expression) && p.expression.name.text === "includes") {
    const arr = strip(p.expression.expression);
    if (arr && ts.isArrayLiteralExpression(arr)) return arr.elements.map(lit).filter((v) => v !== undefined).map((value) => ({ how: "includes", sub, value }));
  }
  return [{ how: "read", sub }];
}

/**
 * Every read of [fields] in [sf]: from the config, a string-keyed getter (`this.getValue("icon")`, `getValue("icon")`),
 * and locals holding one in the same function (`const icon = …`, `const { icon } = this._config`).
 */
function reads(sf, fields) {
  const out = [];
  const aliases = new Map(); // identifier declaration -> field
  const fieldOfInit = (init) => {
    init = strip(init);
    if (!init) return null;
    if (ts.isPropertyAccessExpression(init) && isConfigExpr(init.expression) && fields.has(init.name.text)) return init.name.text;
    if (ts.isCallExpression(init) && init.arguments.length === 1 && ts.isStringLiteral(init.arguments[0]) && fields.has(init.arguments[0].text)
      && /get|value|template/i.test(init.expression.getText())) return init.arguments[0].text;
    return null;
  };
  walk(sf, (n) => {
    if (ts.isVariableDeclaration(n) && n.initializer) {
      if (ts.isIdentifier(n.name)) {
        const f = fieldOfInit(n.initializer);
        if (f) aliases.set(n.name, f);
      } else if (ts.isObjectBindingPattern(n.name) && isConfigExpr(n.initializer)) {
        for (const el of n.name.elements) {
          const key = bindingKey(sf, el);
          if (key !== undefined && fields.has(key) && ts.isIdentifier(el.name)) aliases.set(el.name, key);
        }
      }
    }
  });
  const aliasByName = new Map();
  for (const [decl, f] of aliases) {
    // the function the local lives in: its uses are reads of the field
    let scope = decl.parent;
    while (scope && !ts.isFunctionLike(scope) && !ts.isSourceFile(scope)) scope = scope.parent;
    aliasByName.set(decl, { f, scope, name: decl.text });
  }
  walk(sf, (n) => {
    if (ts.isPropertyAccessExpression(n) && fields.has(n.name.text) && isConfigExpr(n.expression)) {
      // an assignment target (`this._config.tap_action = …`) is no read
      const p = climb(n).node.parent;
      if (p && ts.isBinaryExpression(p) && p.operatorToken.kind === ts.SyntaxKind.EqualsToken && p.left === climb(n).node) return;
      out.push({ field: n.name.text, node: n });
    } else if (ts.isElementAccessExpression(n) && isConfigExpr(n.expression) && ts.isStringLiteral(n.argumentExpression) && fields.has(n.argumentExpression.text)) {
      out.push({ field: n.argumentExpression.text, node: n });
    } else if (ts.isCallExpression(n) && n.arguments.length === 1 && ts.isStringLiteral(n.arguments[0]) && fields.has(n.arguments[0].text)
      && /^(this\.)?(get\w*|_get\w*|\w*[vV]alue)$/.test(n.expression.getText())) {
      out.push({ field: n.arguments[0].text, node: n });
    }
  });
  /** Whether a function-like [n] (not the alias's own scope) declares [name] itself: a parameter or a local. */
  const shadows = (n, name) => {
    let found = false;
    for (const p of n.parameters || []) walk(p.name, (b) => { if (ts.isIdentifier(b) && b.text === name) found = true; });
    if (!found && n.body) walk(n.body, (d) => {
      if (found || d === n.body) return;
      if ((ts.isVariableDeclaration(d) || ts.isBindingElement(d)) && ts.isIdentifier(d.name) && d.name.text === name) found = true;
    });
    return found;
  };
  for (const { f, scope, name } of aliasByName.values()) {
    if (!scope) continue;
    const walkScope = (node) => {
      if (node !== scope && ts.isFunctionLike(node) && shadows(node, name)) return;
      ts.forEachChild(node, walkScope);
      visit(node);
    };
    const visit = (n) => {
      if (ts.isIdentifier(n) && n.text === name && !(ts.isVariableDeclaration(n.parent) && n.parent.name === n)
        && !(ts.isPropertyAccessExpression(n.parent) && n.parent.name === n) && !ts.isBindingElement(n.parent)) {
        out.push({ field: f, node: n });
      }
    };
    walkScope(scope);
  }
  return out;
}

// ---- what the render path reads that its config type doesn't declare

/** The file a relative import [spec] of [sf] names, or null (a package, or no such file). */
function importedFile(sf, spec) {
  if (!spec.startsWith(".")) return null;
  const base = path.resolve(path.dirname(sf.fileName), spec);
  for (const f of [base, `${base}.ts`, `${base}.js`, path.join(base, "index.ts")]) if (fs.existsSync(f) && fs.statSync(f).isFile()) return f;
  return null;
}

/** The function [name] declares at [sf]'s top level (`function x()`, `const x = () => …`), or null. */
function topFunction(sf, name) {
  for (const st of sf.statements) {
    if (ts.isFunctionDeclaration(st) && st.name?.text === name && st.body) return st;
    if (ts.isVariableStatement(st)) {
      for (const d of st.declarationList.declarations) {
        const init = strip(d.initializer);
        if (ts.isIdentifier(d.name) && d.name.text === name && init && (ts.isArrowFunction(init) || ts.isFunctionExpression(init))) return init;
      }
    }
  }
  return null;
}

/** The class [name] declares in [sf], or the one it imports under that name: [classNode, sourceFile] or null. */
function classNamed(sf, name) {
  for (const st of sf.statements) if (ts.isClassDeclaration(st) && st.name?.text === name) return [st, sf];
  const imp = importOf(sf, name);
  if (!imp) return null;
  const other = parse(imp.file);
  for (const st of other.statements) if (ts.isClassDeclaration(st) && st.name?.text === imp.name) return [st, other];
  return null;
}

/** The file and exported name [local] is imported from in [sf], or null. */
function importOf(sf, local) {
  for (const st of sf.statements) {
    if (!ts.isImportDeclaration(st) || !st.importClause?.namedBindings || !ts.isNamedImports(st.importClause.namedBindings)) continue;
    for (const el of st.importClause.namedBindings.elements) {
      if (el.name.text !== local) continue;
      const file = importedFile(sf, st.moduleSpecifier.text);
      return file ? { file, name: (el.propertyName || el.name).text } : null;
    }
  }
  return null;
}

/** A class member [m] as a function: a method, or a property holding one (`x = () => …`, `x = memoizeOne((c) => …)`). */
function memberFunction(m) {
  if (ts.isMethodDeclaration(m) && m.body) return m;
  let init = ts.isPropertyDeclaration(m) && strip(m.initializer);
  if (init && ts.isCallExpression(init) && init.arguments.length) init = strip(init.arguments[0]);
  return init && (ts.isArrowFunction(init) || ts.isFunctionExpression(init)) ? init : null;
}

/** The method [name] of [cls] or a class it extends (through imports): [function node, sourceFile] or null. */
function methodOf(cls, sf, name, depth = 0) {
  let shadowed = false;
  for (const m of cls.members) {
    if (m.name?.getText() !== name) continue;
    if (m.modifiers?.some((mod) => mod.kind === ts.SyntaxKind.StaticKeyword)) continue;
    const fn = memberFunction(m);
    if (fn) return [fn, sf];
    // A non-function property/accessor (e.g. `renderOption = extFn`) or abstract declaration shadows any base method.
    if (!ts.isMethodDeclaration(m) || m.modifiers?.some((mod) => mod.kind === ts.SyntaxKind.AbstractKeyword)) shadowed = true;
  }
  if (shadowed || depth > 4) return null;
  const base = baseClass(cls, sf);
  return base ? methodOf(base[0], base[1], name, depth + 1) : null;
}

/** The class [cls] extends, as [classNode, sourceFile], or null (none, or one this can't find). */
function baseClass(cls, sf) {
  for (const h of cls.heritageClauses || []) if (h.token === ts.SyntaxKind.ExtendsKeyword) return classNamed(sf, h.types[0].expression.getText());
  return null;
}

function isSubclassOf(sub, anc, depth = 0) {
  if (!sub || !anc) return false;
  if (sub[0] === anc[0] && sub[1].fileName === anc[1].fileName) return true;
  if (depth > 6) return false;
  const base = baseClass(sub[0], sub[1]);
  return base ? isSubclassOf(base, anc, depth + 1) : false;
}

/** The class whose lexical `this` applies at [n], or null when a non-arrow function rebinds `this` (or outside any class). */
function thisClass(n) {
  for (let p = n.parent; p; p = p.parent) {
    if (ts.isFunctionDeclaration(p) || ts.isFunctionExpression(p)) return null;
    if (ts.isClassLike(p)) return p;
  }
  return null;
}

const enclosingClass = (n) => { while (n && !ts.isClassLike(n)) n = n.parent; return n; };
const enclosingFunction = (n) => { for (let p = n.parent; p; p = p.parent) if (ts.isFunctionLike(p)) return p; return null; };

/** Whether a binding name (identifier or destructuring pattern) declares [name]. */
function bindingHasName(node, name) {
  if (!node) return false;
  if (ts.isIdentifier(node)) return node.text === name;
  if (ts.isObjectBindingPattern(node) || ts.isArrayBindingPattern(node)) {
    return node.elements.some((el) => ts.isBindingElement(el) && bindingHasName(el.name, name));
  }
  return false;
}

/** Whether [body] contains a hoisted `var` declaration binding [name] (without crossing into nested functions). */
function hasHoistedVar(body, name) {
  let found = false;
  const visit = (n) => {
    if (found) return;
    if (n !== body && ts.isFunctionLike(n)) return;
    if (ts.isVariableDeclarationList(n) && (n.flags & (ts.NodeFlags.Let | ts.NodeFlags.Const)) === 0) {
      if (n.declarations.some((d) => bindingHasName(d.name, name))) { found = true; return; }
    }
    ts.forEachChild(n, visit);
  };
  visit(body);
  return found;
}

/** A string constant [name] names at [sf]'s top level (its own, or imported), or undefined. */
function constString(sf, name) {
  for (const st of sf.statements) {
    if (ts.isVariableStatement(st)) {
      const isConst = (st.declarationList.flags & ts.NodeFlags.Const) !== 0;
      for (const d of st.declarationList.declarations) {
        if (ts.isIdentifier(d.name) && d.name.text === name) {
          if (!isConst) return undefined;
          const v = literalValue(d.initializer);
          return typeof v === "string" ? v : undefined;
        }
        if (bindingHasName(d.name, name)) return undefined;
      }
    } else if ((ts.isFunctionDeclaration(st) || ts.isClassDeclaration(st)) && st.name?.text === name) {
      return undefined;
    }
  }
  const imp = importOf(sf, name);
  return imp ? constString(parse(imp.file), imp.name) : undefined;
}

/**
 * Resolves identifier [expr] to its innermost lexical binding:
 * - `{ kind: "const", decl }` for a prior `const` identifier declaration (or top-level `const` referenced from a function/class),
 * - `{ kind: "param", param }` for a non-destructured function parameter with no hoisted `var` shadowing it,
 * - `{ kind: "opaque" }` for any other shadowing binding (let/var, later/TDZ const, destructured, loop, catch, function/class),
 * - `{ kind: "unbound" }` when no enclosing scope binds the identifier.
 */
function lexicalBindingAt(expr) {
  const name = expr.text;
  const deferredAtTopLevel = !!(enclosingFunction(expr) || enclosingClass(expr));
  for (let p = expr.parent; p; p = p.parent) {
    if (ts.isBlock(p) || ts.isCaseBlock(p) || ts.isModuleBlock(p) || ts.isSourceFile(p)) {
      const stmts = ts.isCaseBlock(p) ? p.clauses.flatMap((c) => c.statements) : p.statements;
      for (const st of stmts) {
        if (ts.isVariableStatement(st)) {
          const isConst = (st.declarationList.flags & ts.NodeFlags.Const) !== 0;
          for (const d of st.declarationList.declarations) {
            if (ts.isIdentifier(d.name) && d.name.text === name) {
              if (!isConst || (!(ts.isSourceFile(p) && deferredAtTopLevel) && d.end > expr.pos)) return { kind: "opaque" };
              return { kind: "const", decl: d };
            }
            if (bindingHasName(d.name, name)) return { kind: "opaque" };
          }
        } else if ((ts.isFunctionDeclaration(st) || ts.isClassDeclaration(st)) && st.name?.text === name) {
          return { kind: "opaque" };
        }
      }
      if (ts.isSourceFile(p) && hasHoistedVar(p, name)) return { kind: "opaque" };
    } else if (ts.isForStatement(p) || ts.isForInStatement(p) || ts.isForOfStatement(p)) {
      if (p.initializer && ts.isVariableDeclarationList(p.initializer)) {
        if (p.initializer.declarations.some((d) => bindingHasName(d.name, name))) return { kind: "opaque" };
      }
    } else if (ts.isCatchClause(p)) {
      if (p.variableDeclaration && bindingHasName(p.variableDeclaration.name, name)) return { kind: "opaque" };
    } else if (ts.isFunctionLike(p)) {
      if (p.body && hasHoistedVar(p.body, name)) return { kind: "opaque" };
      for (const param of p.parameters || []) {
        if (ts.isIdentifier(param.name) && param.name.text === name) return { kind: "param", param };
        if (bindingHasName(param.name, name)) return { kind: "opaque" };
      }
      if (p.name && ts.isIdentifier(p.name) && p.name.text === name) return { kind: "opaque" };
    } else if (ts.isClassLike(p)) {
      if (p.name && ts.isIdentifier(p.name) && p.name.text === name) return { kind: "opaque" };
    }
  }
  return { kind: "unbound" };
}

/**
 * Resolves identifier [expr] in [sf] to a string constant using lexical scope: returns undefined (recording an escape
 * at the caller) whenever any enclosing parameter, local, loop, catch, or hoisted `var` binding shadows the name
 * without being a prior lexical string-literal `const`.
 */
function constStringAt(sf, expr) {
  const b = lexicalBindingAt(expr);
  if (b.kind === "const") {
    const v = literalValue(b.decl.initializer);
    return typeof v === "string" ? v : undefined;
  }
  if (b.kind === "unbound") {
    const imp = importOf(sf, expr.text);
    return imp ? constString(parse(imp.file), imp.name) : undefined;
  }
  return undefined;
}

/** The string key a destructured binding element reads, or undefined when a computed key can't be resolved. */
function bindingKey(sf, el) {
  const prop = el.propertyName || el.name;
  if (ts.isIdentifier(prop)) return prop.text;
  if (ts.isStringLiteral(prop) || ts.isNoSubstitutionTemplateLiteral(prop)) return prop.text;
  if (ts.isNumericLiteral(prop)) return String(Number(prop.text));
  if (ts.isComputedPropertyName(prop)) {
    const expr = strip(prop.expression);
    if (!expr) return undefined;
    const lit = literalValue(expr);
    if (typeof lit === "string" || typeof lit === "number") return String(lit);
    if (ts.isIdentifier(expr)) return constStringAt(sf, expr);
  }
  return undefined;
}

/** Array methods whose callback's parameter is an item, never the card's config (`badges.map((config) => …)`). */
const ITEM_CALLBACKS = new Set(["map", "filter", "forEach", "some", "every", "find", "findIndex", "flatMap", "reduce"]);

/** Whether identifier [id] is bound by an item callback's parameter (see ITEM_CALLBACKS) before any other binding. */
function boundToItem(id) {
  for (let n = id.parent; n; n = n.parent) {
    if (!ts.isFunctionLike(n)) continue;
    let binds = false;
    for (const p of n.parameters || []) walk(p.name, (b) => { if (ts.isIdentifier(b) && b.text === id.text) binds = true; });
    if (!binds) continue;
    const call = n.parent;
    return !!call && ts.isCallExpression(call) && ts.isPropertyAccessExpression(call.expression) && ITEM_CALLBACKS.has(call.expression.name.text);
  }
  return false;
}

/** The tag of the element a Lit binding (a template span) sits on: `<hui-x .config=${…}>` gives `hui-x`. */
function bindingTag(span) {
  const tpl = span.parent;
  let text = tpl.head.text;
  for (const s of tpl.templateSpans) { if (s === span) break; text += "${}" + s.literal.text; }
  const m = [...text.matchAll(/<([a-zA-Z][\w-]*)/g)].pop();
  return m ? m[1] : null;
}

const MAP_LOOKUP_METHODS = new Set(["get", "has", "delete"]);

/** Returns `"weak"` for a WeakMap, `"map"` for a Map, or null when neither is proven. */
function mapKindSpec(init, typeNode) {
  init = strip(init);
  if (init && ts.isNewExpression(init)) {
    const ctor = strip(init.expression);
    if (ts.isIdentifier(ctor)) {
      if (ctor.text === "WeakMap") return "weak";
      if (ctor.text === "Map") return "map";
    }
  }
  if (typeNode && ts.isTypeReferenceNode(typeNode)) {
    const t = typeNode.typeName.getText();
    if (/^(Readonly)?WeakMap$/.test(t)) return "weak";
    if (/^(Readonly)?Map$/.test(t)) return "map";
  }
  return null;
}

const isStaticMod = (n) => !!n.modifiers?.some((m) => m.kind === ts.SyntaxKind.StaticKeyword);

function inStaticClassMember(expr, cls) {
  for (let p = expr.parent; p && p !== cls; p = p.parent) {
    if (p.parent === cls) return ts.isClassStaticBlockDeclaration(p) || isStaticMod(p);
  }
  return false;
}

function classMemberName(m) {
  if (!m.name) return null;
  if (ts.isIdentifier(m.name) || ts.isStringLiteral(m.name) || ts.isNoSubstitutionTemplateLiteral(m.name) || ts.isPrivateIdentifier(m.name)) {
    return m.name.text;
  }
  return null;
}

function mapKindMember(cls, sf, name, isStatic = false, depth = 0) {
  for (const m of cls.members) {
    if (ts.isConstructorDeclaration(m) && !isStatic) {
      for (const p of m.parameters || []) {
        const isProp = !!p.modifiers?.some((mod) => [
          ts.SyntaxKind.PublicKeyword, ts.SyntaxKind.PrivateKeyword,
          ts.SyntaxKind.ProtectedKeyword, ts.SyntaxKind.ReadonlyKeyword,
        ].includes(mod.kind));
        if (isProp && ts.isIdentifier(p.name) && p.name.text === name) return mapKindSpec(p.initializer, p.type);
      }
      continue;
    }
    if (isStaticMod(m) !== isStatic) continue;
    if (classMemberName(m) !== name) continue;
    return ts.isPropertyDeclaration(m) ? mapKindSpec(m.initializer, m.type) : null;
  }
  if (depth > 4) return null;
  const base = baseClass(cls, sf);
  return base ? mapKindMember(base[0], base[1], name, isStatic, depth + 1) : null;
}

/** Whether [expr] is proven to hold a WeakMap (`"weak"`) or Map (`"map"`), or null unless every concrete receiver agrees. */
function mapKindReceiver(sf, expr, receiver = null, receiversFor = (c, s) => [[c, s]]) {
  expr = strip(expr);
  if (!expr) return null;
  if (ts.isPropertyAccessExpression(expr) && expr.expression.kind === ts.SyntaxKind.ThisKeyword) {
    const cls = thisClass(expr);
    if (!cls) return null;
    const isStatic = inStaticClassMember(expr, cls);
    const decl = [cls, sf];
    const concrete = receiver && isSubclassOf(receiver, decl) ? [receiver] : receiversFor(cls, sf);
    if (!concrete.length) return null;
    let kind = null;
    for (const recv of concrete) {
      const k = mapKindMember(recv[0], recv[1], expr.name.text, isStatic);
      if (!k) return null;
      if (kind === null) kind = k;
      else if (kind !== k) return null;
    }
    return kind;
  }
  if (ts.isIdentifier(expr)) {
    const b = lexicalBindingAt(expr);
    if (b.kind === "const") return mapKindSpec(b.decl.initializer, b.decl.type);
    if (b.kind === "param") return mapKindSpec(null, b.param.type);
  }
  return null;
}

/**
 * Whether argument [i] of a call to [callee] is proven to be a key-only use that cannot later expose the config:
 * `hash(config)`, argument 0 of a proven Map/WeakMap lookup/removal (`get`/`has`/`delete`), or argument 0 of a
 * proven WeakMap's `set` (WeakMap keys are not iterable; `Map.set(config, ...)` is an escape because iterating the
 * Map's keys or entries can later read fields of the config).
 */
function isKeyOnlyArg(sf, callee, i, receiver = null, receiversFor = (c, s) => [[c, s]]) {
  if (i !== 0) return false;
  if (ts.isIdentifier(callee) && callee.text === "hash") return true;
  if (ts.isPropertyAccessExpression(callee)) {
    const method = callee.name.text;
    if (MAP_LOOKUP_METHODS.has(method)) return mapKindReceiver(sf, callee.expression, receiver, receiversFor) !== null;
    if (method === "set") return mapKindReceiver(sf, callee.expression, receiver, receiversFor) === "weak";
  }
  return false;
}

/**
 * Every key of the config the render path in [files] reads, typed or not: LovelaceCardConfig's `[key: string]: any` lets
 * a card read a key its own type doesn't declare, and a helper it hands the whole config (`handleAction(…, config, …)`,
 * a `migrate…Config(config)`, a method of its own or of the class it extends) reads keys too. It follows the config into
 * a helper's parameter (through imports and `this`/`super` methods, a few calls deep), into a copy (`{...config, x}`,
 * `const {a, ...rest} = config`), and into an element of the target's own files (`<hui-clock-card-analog
 * .config=${…}>`). Returns {reads: key -> [where], escapes: [where the whole config goes somewhere this can't follow]}:
 * a target with an escape may read keys this doesn't see.
 */
export function configReads(root, files) {
  const reads = new Map();
  const escapes = new Set();
  const seenFiles = new Set();
  const followed = new Map(); // `${file}:${pos}:${i}` -> { done, returnsConfig }
  const followedFns = new Set();
  const rel = (sf) => path.relative(root, sf.fileName).split(path.sep).join("/");
  const add = (key, sf, n) => {
    if (!reads.has(key)) reads.set(key, new Set());
    reads.get(key).add(`${rel(sf)}:${lineOf(sf, n)}`);
  };
  const escape = (sf, n, what) => escapes.add(`${rel(sf)}:${lineOf(sf, n)} ${what}`);
  // the elements the target's own files define: a binding of the config to one of them is read there
  const own = new Set();
  const fileClasses = [];
  for (const f of files) {
    const full = path.join(root, f);
    for (const m of fs.readFileSync(full, "utf8").matchAll(/customElement\(\s*["']([\w-]+)["']\s*\)/g)) own.add(m[1]);
    const sf = parse(full);
    walk(sf, (n) => { if (ts.isClassDeclaration(n) && n.name) fileClasses.push([n, sf]); });
  }
  const isAbstract = (cls) => !!cls.modifiers?.some((m) => m.kind === ts.SyntaxKind.AbstractKeyword);
  const classKey = (c) => (c ? `${c[1].fileName}:${c[0].pos}` : "");
  const fileReceiversFor = (declCls, sf) => {
    const decl = [declCls, sf];
    const subs = fileClasses.filter((c) => c[0] !== declCls && !isAbstract(c[0]) && isSubclassOf(c, decl));
    return isAbstract(declCls) ? subs : [decl, ...subs];
  };
  const resolveCall = (sf, n, receiver) => {
    const callee = strip(n.expression);
    if (ts.isIdentifier(callee)) {
      const fn = topFunction(sf, callee.text);
      if (fn) return [[fn, sf, null]];
      const imp = importOf(sf, callee.text);
      if (imp) {
        const fsf = parse(imp.file);
        const ifn = topFunction(fsf, imp.name);
        if (ifn) return [[ifn, fsf, null]];
      }
      return null;
    }
    if (ts.isPropertyAccessExpression(callee) && [ts.SyntaxKind.ThisKeyword, ts.SyntaxKind.SuperKeyword].includes(callee.expression.kind)) {
      const declCls = thisClass(n);
      if (!declCls) return null;
      const decl = [declCls, sf];
      const concrete = receiver && isSubclassOf(receiver, decl) ? [receiver] : fileReceiversFor(declCls, sf);
      if (callee.expression.kind === ts.SyntaxKind.ThisKeyword) {
        if (!concrete.length) return null;
        const targets = [];
        for (const recv of concrete) {
          const found = methodOf(recv[0], recv[1], callee.name.text);
          if (!found) return null;
          targets.push([found[0], found[1], recv]);
        }
        return targets;
      }
      // `super` always looks up relative to the declaring class, while keeping the concrete `this` receiver.
      const base = baseClass(declCls, sf);
      const found = base && methodOf(base[0], base[1], callee.name.text);
      if (!found) return null;
      return (concrete.length ? concrete : [decl]).map((recv) => [found[0], found[1], recv]);
    }
    return null;
  };
  const addBoundNames = (name, set) => {
    if (ts.isIdentifier(name)) set.add(name.text);
    else if (ts.isObjectBindingPattern(name) || ts.isArrayBindingPattern(name)) {
      for (const el of name.elements) if (ts.isBindingElement(el)) addBoundNames(el.name, set);
    }
  };
  const scanFile = (sf, receiver = null) => {
    const fk = `${sf.fileName}#${classKey(receiver)}`;
    if (seenFiles.has(fk)) return;
    seenFiles.add(fk);
    scan(sf, sf, (x) => { x = strip(x); return !!x && isConfigExpr(x) && !(ts.isIdentifier(x) && boundToItem(x)); }, 0, null, receiver);
  };
  /** Follows the config into argument [i] of [fn] (in [fsf]), called at [n] of [sf]. Returns whether [fn] returns the config or a copy of it. */
  const follow = (sf, n, what, fn, fsf, i, depth, receiver = null) => {
    const param = fn.parameters[i];
    if (!param) {
      if (fn.parameters.some((p) => p.dotDotDotToken)) escape(sf, n, `${what}(config)`);
      return false;
    }
    if (param.dotDotDotToken) { escape(sf, n, `${what}(config)`); return false; }
    const k = `${fsf.fileName}:${fn.pos}:${i}#${classKey(receiver)}`;
    if (followed.has(k)) {
      const prev = followed.get(k);
      if (!prev.done) escape(sf, n, `${what}(config): recursive`);
      return prev.returnsConfig;
    }
    const entry = { done: false, returnsConfig: false };
    followed.set(k, entry);
    followedFns.add(fn);
    if (ts.isObjectBindingPattern(param.name)) {
      for (const el of param.name.elements) {
        if (el.dotDotDotToken) continue;
        const dk = bindingKey(fsf, el);
        if (dk !== undefined) add(dk, fsf, el);
        else escape(fsf, el, "{ […]: … }");
      }
      if (param.name.elements.some((el) => el.dotDotDotToken)) escape(fsf, param, "...rest parameter");
    } else if (ts.isIdentifier(param.name) && fn.body) {
      if (depth >= 5) { escape(sf, n, `${what}(config): too deep`); entry.done = true; return false; }
      const p = param.name.text;
      entry.returnsConfig = scan(fsf, fn.body, (x) => { x = strip(x); return !!x && ts.isIdentifier(x) && x.text === p; }, depth + 1, fn, receiver);
    }
    entry.done = true;
    // a setConfig keeps the config: every read of it in that class's file counts
    if (ts.isMethodDeclaration(fn) && fn.name.getText() === "setConfig") scanFile(fsf, receiver);
    return entry.returnsConfig;
  };
  /** Scans [body] of [sf], where [isCfg] tells the config apart, [depth] calls from the card. Returns whether [fnNode] returns the config or a copy of it. */
  const scan = (sf, body, isCfg, depth, fnNode, receiver = null) => {
    const rootScope = fnNode || body;
    const isLexicalScope = (n) =>
      ts.isFunctionLike(n) || ts.isBlock(n) || ts.isForStatement(n) || ts.isForInStatement(n)
      || ts.isForOfStatement(n) || ts.isCatchClause(n) || ts.isCaseBlock(n);
    const scopeOf = (n) => {
      for (let p = n.parent; p && p !== body; p = p.parent) if (isLexicalScope(p)) return p;
      return rootScope;
    };
    const fnScopeOf = (n) => {
      for (let p = n.parent; p && p !== body; p = p.parent) if (ts.isFunctionLike(p)) return p;
      return rootScope;
    };
    const varScopeOf = (d) => {
      if (ts.isCatchClause(d.parent)) return d.parent;
      const blockScoped = ts.isVariableDeclarationList(d.parent) && (d.parent.flags & (ts.NodeFlags.Let | ts.NodeFlags.Const)) !== 0;
      return blockScoped ? scopeOf(d) : fnScopeOf(d);
    };
    const declared = new Map();
    const localVars = new Map();
    const aliases = new Map();
    const fnParams = new Set();
    const addTo = (map, scope, name) => {
      let s = map.get(scope);
      if (!s) { s = new Set(); map.set(scope, s); }
      if (s.has(name)) return false;
      s.add(name);
      return true;
    };
    if (fnNode) {
      for (const p of fnNode.parameters || []) {
        const names = new Set();
        addBoundNames(p.name, names);
        for (const name of names) { addTo(declared, fnNode, name); fnParams.add(name); }
      }
    }
    walk(body, (n) => {
      if (ts.isVariableDeclaration(n)) {
        const sc = varScopeOf(n);
        const names = new Set();
        addBoundNames(n.name, names);
        for (const name of names) {
          addTo(declared, sc, name);
          if (!(fnNode && sc === fnNode && fnParams.has(name))) addTo(localVars, sc, name);
        }
      } else if (ts.isFunctionLike(n)) {
        for (const p of n.parameters || []) {
          const names = new Set();
          addBoundNames(p.name, names);
          for (const name of names) {
            addTo(declared, n, name);
            if (fnNode) addTo(localVars, n, name);
          }
        }
      }
    });
    const isAlias = (id) => {
      if (!ts.isIdentifier(id)) return false;
      for (let s = scopeOf(id); s; s = s === rootScope ? null : scopeOf(s)) {
        if (aliases.get(s)?.has(id.text)) return true;
        if (declared.get(s)?.has(id.text)) return false;
      }
      return false;
    };
    const isLocalVar = (id) => {
      if (!ts.isIdentifier(id)) return false;
      for (let s = scopeOf(id); s; s = s === rootScope ? null : scopeOf(s)) {
        if (localVars.get(s)?.has(id.text)) return true;
        if (declared.get(s)?.has(id.text)) return false;
      }
      return false;
    };
    const declScope = (id) => {
      for (let s = scopeOf(id); s; s = s === rootScope ? null : scopeOf(s)) {
        if (declared.get(s)?.has(id.text)) return s;
      }
      return null;
    };
    const returnedCalls = new Set();
    const checkedCalls = new Set();
    const cfg = (n) => { n = strip(n); return !!n && (isAlias(n) || returnedCalls.has(n) || (isCfg(n) && !isLocalVar(n))); };
    /** An object literal that copies the config (`{...config, x: 1}`). */
    const copies = (n) => { n = strip(n); return !!n && ts.isObjectLiteralExpression(n) && n.properties.some((p) => ts.isSpreadAssignment(p) && holdsConfig(p.expression)); };
    /** An expression that evaluates to the config or a copy of it (including ternaries, fallbacks, and returned copies). */
    const holdsConfig = (n) => {
      n = strip(n);
      if (!n) return false;
      if (cfg(n) || copies(n)) return true;
      if (ts.isConditionalExpression(n)) return holdsConfig(n.whenTrue) || holdsConfig(n.whenFalse);
      if (ts.isBinaryExpression(n)) {
        const op = n.operatorToken.kind;
        if (op === ts.SyntaxKind.BarBarToken || op === ts.SyntaxKind.QuestionQuestionToken) return holdsConfig(n.left) || holdsConfig(n.right);
        if (op === ts.SyntaxKind.AmpersandAmpersandToken) return holdsConfig(n.right);
      }
      return false;
    };
    // locals that hold the config, a copy of it, what's left of it (`...rest`), or a returned copy from a helper: until none is new
    for (let grew = true; grew;) {
      grew = false;
      walk(body, (n) => {
        if (ts.isVariableDeclaration(n) && n.initializer && holdsConfig(n.initializer)) {
          const sc = varScopeOf(n);
          if (ts.isIdentifier(n.name)) {
            if (addTo(aliases, sc, n.name.text)) grew = true;
          } else if (ts.isObjectBindingPattern(n.name)) {
            for (const el of n.name.elements) {
              if (!el.dotDotDotToken) {
                const dk = bindingKey(sf, el);
                if (dk !== undefined) add(dk, sf, el);
                else escape(sf, el, "{ […]: … }");
              } else if (ts.isIdentifier(el.name) && addTo(aliases, sc, el.name.text)) grew = true;
            }
          }
        } else if (ts.isBinaryExpression(n) && n.operatorToken.kind === ts.SyntaxKind.EqualsToken && holdsConfig(n.right)) {
          const left = strip(n.left);
          if (ts.isIdentifier(left)) {
            const sc = declScope(left);
            if (sc && addTo(aliases, sc, left.text)) grew = true;
          }
        } else if (ts.isCallExpression(n)) {
          const callee = strip(n.expression);
          n.arguments.forEach((arg, i) => {
            if (!holdsConfig(arg) || isKeyOnlyArg(sf, callee, i, receiver, fileReceiversFor)) return;
            const ck = `${n.pos}:${i}`;
            if (checkedCalls.has(ck)) return;
            checkedCalls.add(ck);
            const what = callee.getText();
            const found = resolveCall(sf, n, receiver);
            if (!found) { escape(sf, n, `${what}(config)`); return; }
            for (const [fn, fsf, nextRecv] of found) {
              if (follow(sf, n, what, fn, fsf, i, depth, nextRecv)) {
                if (!returnedCalls.has(n)) { returnedCalls.add(n); grew = true; }
              }
            }
          });
        } else if (ts.isNewExpression(n) && n.arguments?.length) {
          const callee = strip(n.expression);
          n.arguments.forEach((arg, i) => {
            if (!holdsConfig(arg)) return;
            const ck = `${n.pos}:${i}`;
            if (checkedCalls.has(ck)) return;
            checkedCalls.add(ck);
            escape(sf, n, `new ${callee.getText()}(config)`);
          });
        }
      });
    }
    const climbUse = (n) => {
      let cur = n;
      let up = cur.parent;
      while (up && (
        ts.isParenthesizedExpression(up) || ts.isAsExpression(up) || ts.isNonNullExpression(up)
        || (ts.isConditionalExpression(up) && (up.whenTrue === cur || up.whenFalse === cur))
        || (ts.isBinaryExpression(up) && (
          ([ts.SyntaxKind.BarBarToken, ts.SyntaxKind.QuestionQuestionToken].includes(up.operatorToken.kind) && (up.left === cur || up.right === cur))
          || (up.operatorToken.kind === ts.SyntaxKind.AmpersandAmpersandToken && up.right === cur)
        ))
      )) { cur = up; up = up.parent; }
      return [cur, up];
    };
    const isTrackedReturn = (cur, up) => !!up && (
      (ts.isReturnStatement(up) && up.expression === cur && (fnNode ? enclosingFunction(up) === fnNode : followedFns.has(enclosingFunction(up))))
      || (ts.isArrowFunction(up) && up.body === cur && (fnNode ? up === fnNode : followedFns.has(up)))
    );
    const isTrackedUse = (cur, up) => !!up && (
      (ts.isPropertyAccessExpression(up) && up.expression === cur)
      || (ts.isElementAccessExpression(up) && up.expression === cur)
      || (ts.isVariableDeclaration(up) && up.initializer === cur && (ts.isIdentifier(up.name) || ts.isObjectBindingPattern(up.name)))
      || (ts.isBinaryExpression(up) && up.operatorToken.kind === ts.SyntaxKind.EqualsToken && up.right === cur && (cfg(up.left) || isConfigExpr(up.left)))
      || (ts.isSpreadAssignment(up) && up.expression === cur)
      || (ts.isCallExpression(up) && up.arguments.includes(cur))
      || (ts.isNewExpression(up) && !!up.arguments?.includes(cur))
      || (ts.isTemplateSpan(up) && up.expression === cur)
      || (ts.isExpressionStatement(up) && up.expression === cur)
      || isTrackedReturn(cur, up)
    );
    /** Whether [n] at file level holds a tracked config value (an alias, copy, returned copy, or property like `this._config`), not a bare callback parameter like `({ config }) => config`. */
    const leaksAtFileLevel = (n) => {
      n = strip(n);
      if (!n) return false;
      if (isAlias(n) || returnedCalls.has(n) || copies(n) || (ts.isPropertyAccessExpression(n) && isCfg(n))) return true;
      if (ts.isConditionalExpression(n)) return leaksAtFileLevel(n.whenTrue) || leaksAtFileLevel(n.whenFalse);
      if (ts.isBinaryExpression(n)) {
        const op = n.operatorToken.kind;
        if (op === ts.SyntaxKind.BarBarToken || op === ts.SyntaxKind.QuestionQuestionToken) return leaksAtFileLevel(n.left) || leaksAtFileLevel(n.right);
        if (op === ts.SyntaxKind.AmpersandAmpersandToken) return leaksAtFileLevel(n.right);
      }
      return false;
    };
    let returnsConfig = !!fnNode && ts.isArrowFunction(fnNode) && !ts.isBlock(fnNode.body) && holdsConfig(fnNode.body);
    walk(body, (n) => {
      if (ts.isPropertyAccessExpression(n) && holdsConfig(n.expression)) add(n.name.text, sf, n);
      else if (ts.isElementAccessExpression(n) && holdsConfig(n.expression)) {
        const arg = strip(n.argumentExpression);
        const key = ts.isStringLiteral(arg) ? arg.text : ts.isIdentifier(arg) ? constStringAt(sf, arg) : undefined;
        if (typeof key === "string") add(key, sf, n);
        else escape(sf, n, "config[…]");
      } else if ((ts.isSpreadAssignment(n) || ts.isSpreadElement(n)) && holdsConfig(n.expression)) {
        // a copy: kept as the config (assigned to it, a local, returned to a tracked caller) or handed on (a call's argument, followed above)
        const [cur, up] = climbUse(n.parent);
        if (!(ts.isSpreadAssignment(n) && isTrackedUse(cur, up))) escape(sf, n, "...config");
      } else if (ts.isTemplateSpan(n) && holdsConfig(n.expression)) {
        // Only a custom element defined in the target's own files is scanned here; plain tags (e.g. `<div .config=${…}>`
        // read back via `ev.currentTarget.config`) and external custom elements escape.
        const tag = bindingTag(n);
        if (!tag || !own.has(tag)) escape(sf, n, `<${tag ?? "?"}> \${config}`);
      } else if (ts.isCallExpression(n) && returnedCalls.has(n)) {
        // a helper returned the config or a copy: its use at the caller must be followed, or recorded as an escape
        const [cur, up] = climbUse(n);
        if (!isTrackedUse(cur, up)) escape(sf, n, `${strip(n.expression).getText()}(config) return`);
      } else if (ts.isBinaryExpression(n) && n.operatorToken.kind === ts.SyntaxKind.EqualsToken && holdsConfig(n.right)) {
        const r = strip(n.right);
        if (!(cfg(n.left) || isConfigExpr(n.left)) && !returnedCalls.has(r) && !copies(r)) escape(sf, n, `${n.left.getText()} = config`);
      } else if (ts.isReturnStatement(n) && n.expression && holdsConfig(n.expression)) {
        if (fnNode && enclosingFunction(n) === fnNode) returnsConfig = true;
        else if (!fnNode && followedFns.has(enclosingFunction(n))) { /* returned by a helper in this file whose callers track it */ }
        else if (fnNode || leaksAtFileLevel(n.expression)) {
          const r = strip(n.expression);
          if (!returnedCalls.has(r) && !copies(r)) escape(sf, n, "return config");
        }
      } else if (ts.isArrowFunction(n) && !ts.isBlock(n.body) && holdsConfig(n.body)) {
        if (fnNode && n === fnNode) returnsConfig = true;
        else if (!fnNode && followedFns.has(n)) { /* returned by a helper in this file whose callers track it */ }
        else if (fnNode || leaksAtFileLevel(n.body)) {
          const r = strip(n.body);
          if (!returnedCalls.has(r) && !copies(r)) escape(sf, n, "=> config");
        }
      } else if (ts.isArrayLiteralExpression(n)) {
        for (const el of n.elements) {
          const r = strip(el);
          if (holdsConfig(r) && !returnedCalls.has(r) && !copies(r)) escape(sf, el, "[config]");
        }
      } else if (ts.isObjectLiteralExpression(n)) {
        for (const prop of n.properties) {
          const val = ts.isPropertyAssignment(prop) ? prop.initializer : ts.isShorthandPropertyAssignment(prop) ? prop.name : null;
          if (!val) continue;
          const r = strip(val);
          if (holdsConfig(r) && !returnedCalls.has(r) && !copies(r)) escape(sf, prop, "{config}");
        }
      }
    });
    return returnsConfig;
  };
  for (const f of files) scanFile(parse(path.join(root, f)));
  return {
    reads: new Map([...reads].sort(([a], [b]) => a.localeCompare(b)).map(([k, v]) => [k, [...v].sort(sortLoc)])),
    escapes: [...escapes].sort(sortLoc),
  };
}

/** An editor schema's options per field: `{name: "x", selector: {select: {options: [...]}}, default: …}`. */
function editorValues(sf, fields) {
  const out = new Map();
  walk(sf, (n) => {
    if (!ts.isObjectLiteralExpression(n)) return;
    const prop = (o, k) => o.properties.find((p) => ts.isPropertyAssignment(p) && p.name.getText().replace(/["']/g, "") === k);
    const nameP = prop(n, "name");
    const name = nameP && literalValue(nameP.initializer);
    if (typeof name !== "string" || !fields.has(name)) return;
    const vals = out.get(name) || { values: [], line: lineOf(sf, n) };
    const def = prop(n, "default");
    if (def) { const v = literalValue(def.initializer); if (v !== undefined) vals.values.push({ value: v, how: "editor-default" }); }
    const selector = prop(n, "selector");
    if (selector && ts.isObjectLiteralExpression(selector.initializer)) {
      const visit = (m) => {
        // An object selector's `fields` (a list of objects, `buttons: [{appearance: …}]`) and a nested `schema` hold
        // their own fields' options: values of those, not of this field.
        if (ts.isPropertyAssignment(m) && ["fields", "schema"].includes(m.name.getText().replace(/["']/g, ""))) return;
        if (ts.isPropertyAssignment(m) && m.name.getText() === "options" && ts.isArrayLiteralExpression(m.initializer)) {
          for (const e of m.initializer.elements) {
            if (ts.isObjectLiteralExpression(e)) { const v = prop(e, "value"); const lv = v && literalValue(v.initializer); if (lv !== undefined) vals.values.push({ value: lv, how: "editor-option" }); }
            else { const lv = literalValue(e); if (lv !== undefined) vals.values.push({ value: lv, how: "editor-option" }); }
          }
        }
        if (ts.isPropertyAssignment(m) && m.name.getText() === "boolean") vals.values.push({ value: true, how: "editor-option", boolean: true }, { value: false, how: "editor-option", boolean: true });
        ts.forEachChild(m, visit);
      };
      visit(selector.initializer);
    }
    if (vals.values.length) out.set(name, vals);
  });
  return out;
}

// ---- arms

const key = (v) => JSON.stringify(v);

/** One target's fields and their arms, with where in the source each comes from. */
export function extractTarget(id, t, root, idx) {
  if (t.files === "src") t = { ...t, files: sourceFiles(root) };
  const files = t.files.filter((f) => fs.existsSync(path.join(root, f)));
  const missing = t.files.filter((f) => !fs.existsSync(path.join(root, f)));
  if (!files.length) return { source: t.source, files: [], missing, fields: {}, note: "no source file found at the pin" };
  let fields = new Map();
  let typeName = null;
  if (!t.js) {
    for (const f of files) {
      const tn = configTypeOf(parse(path.join(root, f)));
      if (!tn) continue;
      if (!typeName) typeName = tn;
      fieldsOf(tn, idx, fields);
      if (!id.startsWith("row:")) break;
    }
  }
  // The keys it reads that its type doesn't declare, and where the whole config goes that configReads can't follow.
  const cr = configReads(root, files);
  // Untyped TypeScript targets derive their fields from what the upstream render path actually reads (configReads),
  // plus any non-derivable fields listed in UNTYPED_FIELDS. JS targets (Bubble Card) derive them only from the files of
  // the card types in JS_CARD_FILES, so unsupported ones don't flood the sweep, and take the rest from UNTYPED_FIELDS.
  // Either way, branches.json never depends on native-options.json.
  const typed = fields.size > 0;
  let fieldsFrom = null;
  if (!typed) {
    if (t.js) {
      // `config.cards.some(…)` is a read of `cards`, not of a `some` option.
      const derived = t.own ? [...configReads(root, files.filter((f) => t.own.test(f))).reads.keys()].filter((k) => !(k in Array.prototype)) : [];
      for (const k of [...(UNTYPED_FIELDS[id] || []), ...derived]) if (!BASE_FIELDS.has(k)) fields.set(k, { kinds: new Set(["any"]), values: [], optional: true });
      if (derived.length) fieldsFrom = "configReads";
      else if (fields.size) fieldsFrom = "branches.mjs";
    } else {
      const derived = [...cr.reads.keys()].filter((k) => !BASE_FIELDS.has(k));
      for (const k of derived) fields.set(k, { kinds: new Set(["any"]), values: [], optional: true });
      const extra = (UNTYPED_FIELDS[id] || []).filter((k) => !BASE_FIELDS.has(k) && !fields.has(k));
      for (const k of extra) fields.set(k, { kinds: new Set(["any"]), values: [], optional: true });
      if (derived.length) fieldsFrom = "configReads";
      else if (extra.length) fieldsFrom = "branches.mjs";
    }
  }
  const names = new Set(fields.keys());
  const arms = new Map(); // field -> Map(key -> arm)
  const readAt = new Map();
  const addArm = (field, value, from) => {
    if (!arms.has(field)) arms.set(field, new Map());
    const m = arms.get(field);
    const k = key(value);
    if (!m.has(k)) m.set(k, { value, from: [] });
    if (!m.get(k).from.includes(from)) m.get(k).from.push(from);
  };
  for (const f of files) {
    const sf = parse(path.join(root, f));
    for (const r of reads(sf, names)) {
      const where = `${f}:${lineOf(sf, r.node)}`;
      if (!readAt.has(r.field)) readAt.set(r.field, []);
      readAt.get(r.field).push(where);
      const kind = fields.get(r.field);
      for (const c of classify(r.node)) {
        const from = `${where} ${c.how}${c.sub ? `(.${c.sub})` : ""}`;
        const wrap = (v) => (c.sub ? { [c.sub]: v } : v);
        switch (c.how) {
          case "truthiness":
            addArm(r.field, "$unset", from);
            addArm(r.field, c.sub ? wrap("$set") : "$set", from);
            if (!c.sub && kind.kinds.has("string")) addArm(r.field, "", from);
            if (!c.sub && kind.kinds.has("boolean")) { addArm(r.field, false, from); addArm(r.field, true, from); }
            break;
          case "default":
            addArm(r.field, "$unset", from);
            if (c.value !== undefined) addArm(r.field, wrap(c.value), from);
            addArm(r.field, c.sub ? wrap("$set") : "$set", from);
            break;
          case "compare": case "switch": case "includes":
            addArm(r.field, wrap(c.value), from);
            addArm(r.field, "$unset", from);
            break;
          case "length":
            addArm(r.field, c.sub ? wrap([]) : [], from);
            addArm(r.field, "$set", from);
            break;
          default:
            addArm(r.field, "$unset", from);
            addArm(r.field, "$set", from);
            if (kind.kinds.has("string") && kind.optional) addArm(r.field, "", from);
            if (kind.kinds.has("array") && kind.optional) addArm(r.field, [], from);
        }
      }
    }
  }
  // An enum's values (the config type), and the editor's options and defaults, for every field the render reads.
  for (const [f, kind] of fields) {
    if (!readAt.has(f)) continue;
    for (const v of kind.values) addArm(f, v, `${typeName}.${f}: type`);
  }
  for (const e of t.editors || []) {
    const p = path.join(root, e);
    if (!fs.existsSync(p)) continue;
    for (const [f, vals] of editorValues(parse(p), names)) {
      if (!readAt.has(f)) continue;
      for (const v of vals.values) {
        // an editor toggle the editor saves as something else (the sensor card's `detail` is 1 or 2): not a config value
        const kind = fields.get(f).kinds;
        if (v.boolean && !kind.has("boolean") && !kind.has("any")) continue;
        addArm(f, v.value, `${e}:${vals.line} ${v.how}`);
      }
    }
  }
  // Where the render path checks the entity's availability (`isAvailable`, `UNAVAILABLE`, `isUnavailableState`) or
  // disables a control (`.disabled=${…}`, `?disabled=${…}`, `disabled: …`): what transition cases
  // flip availability from, and where a control HA disables must not act in Vitro.
  const availability = [];
  for (const f of files) {
    const sf = parse(path.join(root, f));
    const text = sf.getFullText();
    const AVAIL = /\b(isAvailable|isUnavailableState|UNAVAILABLE_STATES|UNAVAILABLE|isActive|"unavailable")\b|[.?]disabled=\$\{/g;
    for (const m of text.matchAll(AVAIL)) {
      const line = sf.getLineAndCharacterOfPosition(m.index).line + 1;
      // an import line names the helper, it doesn't check anything
      const src = text.split("\n")[line - 1].trim();
      if (/^import\b|^\}\s*from\b|^[A-Za-z_]+,$/.test(src)) continue;
      availability.push(`${f}:${line} ${m[0].includes("disabled") ? "disabled" : m[1]}`);
    }
  }
  const out = {};
  for (const f of [...names].sort()) {
    const kind = fields.get(f);
    const entry = {
      kind: [...kind.kinds].sort().join("|"),
      ...(kind.optional === false ? { required: true } : {}),
      ...(kind.deprecated ? { deprecated: true } : {}),
    };
    if (!readAt.has(f)) { entry.reads = []; entry.arms = []; out[f] = entry; continue; }
    entry.reads = [...new Set(readAt.get(f))].sort(sortLoc);
    // a read whose branch values didn't resolve (a `case` on a constant): still a read, with its plain arms
    if (!arms.has(f)) { addArm(f, "$unset", `${entry.reads[0]} read`); addArm(f, "$set", `${entry.reads[0]} read`); }
    // A boolean's "any value" is true: `$set` and true are one arm.
    if (entry.kind === "boolean" && arms.get(f).has(key("$set"))) {
      const set = arms.get(f).get(key("$set"));
      arms.get(f).delete(key("$set"));
      for (const fr of set.from) addArm(f, true, fr);
    }
    entry.arms = [...arms.get(f).values()].map((a) => ({ value: a.value, from: [...new Set(a.from)].sort(sortLoc) }))
      .sort((a, b) => key(a.value).localeCompare(key(b.value)));
    out[f] = entry;
  }
  const others = Object.fromEntries([...cr.reads].filter(([k]) => !names.has(k) && !BASE_FIELDS.has(k)));
  return {
    source: t.source, type: typeName, ...(fieldsFrom ? { fieldsFrom } : {}), files, ...(missing.length ? { missing } : {}),
    availability: [...new Set(availability)].sort(sortLoc), fields: out,
    ...(Object.keys(others).length ? { untyped: others } : {}), ...(cr.escapes.length ? { escapes: cr.escapes } : {}),
  };
}

const sortLoc = (a, b) => {
  const [fa, la] = a.split(" ")[0].split(":");
  const [fb, lb] = b.split(" ")[0].split(":");
  return fa === fb ? Number(la) - Number(lb) || a.localeCompare(b) : fa.localeCompare(fb);
};

export function extract() {
  const src = sources();
  const roots = {};
  const meta = {};
  for (const [id, s] of Object.entries(src)) {
    const dir = srcDir(s);
    if (!complete(dir)) throw new Error(`${s.repo} ${s.ref} isn't fetched (or its fetch didn't finish): node tools/vitro-parity/branches.mjs fetch`);
    roots[id] = dir;
    meta[id] = { repo: s.repo, ref: s.ref, commit: commitOf(dir) };
  }
  const indexes = {};
  for (const id of Object.keys(roots)) indexes[id] = typeIndex(roots[id], id === "frontend" ? ["src/panels/lovelace", "src/data"] : ["src"]);
  const out = {
    _comment: "Generated by tools/vitro-parity/branches.mjs from the upstream sources at their pins: every config field the render path of each card, row, tile feature and chip reads, and each branch arm on it (a value, `$unset` for the field left out, `$set` for any value). Depends only on the upstream sources at their pins and branches.mjs; whether Vitro claims a field is read from native-options.json at read time. tools/vitro-parity/sweep.py makes the parity cases. Don't edit by hand.",
    generated: MARK,
    sources: meta,
    // What the card pins come from: test_sweep.py fails when it changed since this was written.
    inputs: Object.fromEntries([["cards.json", path.join(HERE, "cards.json")]]
      .map(([k, f]) => [k, createHash("sha256").update(fs.readFileSync(f)).digest("hex")])),
    targets: {},
  };
  const all = targets();
  for (const id of Object.keys(all).sort()) {
    const t = all[id];
    out.targets[id] = extractTarget(id, t, roots[t.source], indexes[t.source] || new Map());
  }
  out.view = viewReads(roots, indexes);
  return out;
}

/**
 * What a view's own config is read for: the fields of HA's view types (LovelaceViewConfig has no index signature, so
 * HA's code reads no other key), and the keys layout-card's view layouts read from theirs.
 */
function viewReads(roots, indexes) {
  const fields = new Map();
  for (const t of VIEW_TYPES) fieldsOf(t, indexes.frontend, fields);
  const lc = configReads(roots["lovelace-layout-card"], VIEW_LAYOUT_FILES);
  const keys = new Set([...fields.keys(), ...BASE_FIELDS, ...lc.reads.keys()]);
  return {
    types: VIEW_TYPES, files: { "lovelace-layout-card": VIEW_LAYOUT_FILES },
    keys: [...keys].sort(), ...(lc.escapes.length ? { escapes: lc.escapes } : {}),
  };
}

/** Keys counted as read on every card though HA's code doesn't read them, and why. */
const ALSO_READ = {
  style: "card-mod before 4 styled a card from its `style:` key: native-options.json's `ignored.anyCard` says which cards may ignore it, and why",
};

const VIEW_TYPES = ["LovelaceViewConfig", "LovelaceStrategyViewConfig"];
const VIEW_LAYOUT_FILES = ["src/layouts/base-layout.ts", "src/layouts/base-column-layout.ts", "src/layouts/masonry.ts", "src/layouts/horizontal.ts", "src/layouts/vertical.ts", "src/layouts/grid.ts"];

/**
 * The keys HA's own code reads, for Vitro's strict compat rule (compat/NativeOptions.kt): a key a card's spec in
 * native-options.json doesn't list, and HA never reads for that card, is one HA ignores, so Vitro ignores it too. Per
 * built-in card whose reads [branches] fully knows: its config type's fields, the keys it reads beyond them, and the
 * fields every card has, and ALSO_READ. A card whose config goes somewhere configReads can't follow (`escapes`), or
 * that isn't one of HA's own, isn't listed, so every key it doesn't claim still falls back.
 */
export function haReads(branches) {
  const cards = {};
  for (const [id, t] of Object.entries(branches.targets)) {
    if (!id.startsWith("card:") || t.source !== "frontend" || !t.type || t.escapes?.length || t.missing?.length) continue;
    const type = id.slice("card:".length);
    if (type === "section") continue;
    cards[type] = [...new Set([...Object.keys(t.fields), ...Object.keys(t.untyped || {}), ...BASE_FIELDS, ...Object.keys(ALSO_READ)])].sort();
  }
  return {
    about: "Generated by tools/vitro-parity/branches.mjs from HA's frontend at its pin (branches.json): every key HA's own code reads from each built-in card's config, and from a view's. A key a card's native-options.json spec doesn't list and HA never reads passes, as HA ignores it (compat/NativeOptions.kt). A card that isn't listed has no such keys. `alsoRead`: keys counted as read on every card though HA doesn't read them, and why. Don't edit by hand.",
    frontend: branches.sources.frontend.ref,
    alsoRead: ALSO_READ,
    cards,
    ...(branches.view.escapes?.length ? {} : { view: branches.view.keys }),
  };
}

export const dump = (o) => JSON.stringify(o, null, 1) + "\n";

/** ha-reads.json: a card's keys on one line. */
export function dumpReads(r) {
  const line = (keys) => JSON.stringify(keys).replace(/","/g, '", "');
  const cards = Object.entries(r.cards).map(([t, keys]) => `    ${JSON.stringify(t)}: ${line(keys)}`).join(",\n");
  return `{\n  "about": ${JSON.stringify(r.about)},\n  "frontend": ${JSON.stringify(r.frontend)},\n  "alsoRead": ${JSON.stringify(r.alsoRead)},\n  "cards": {\n${cards}\n  }`
    + (r.view ? `,\n  "view": ${line(r.view)}` : "") + "\n}\n";
}

/** Replaces `haReads` in site/public/vitro-compat.json from the engine's ha-reads.json without churning the rest of the file. */
export function withSiteHaReads(text, readsObj) {
  const parsed = JSON.parse(text);
  const formatted = `"haReads": ${JSON.stringify(readsObj, null, 2).replace(/\n/g, "\n  ")}`;
  const tailRe = /"haReads":\s*\{[\s\S]*\}\r?\n\}\r?\n?$/;
  if (tailRe.test(text) && Object.keys(parsed).at(-1) === "haReads") {
    const out = text.replace(tailRe, `${formatted}\n}\n`);
    try {
      if (JSON.stringify({ ...parsed, haReads: readsObj }) === JSON.stringify(JSON.parse(out))) return out;
    } catch {
      // Regex replacement produced malformed JSON; fall back to full serialization below.
    }
  }
  return JSON.stringify({ ...parsed, haReads: readsObj }, null, 2) + "\n";
}

function main(argv) {
  if (argv[0] === "fetch") { fetchSources(); return 0; }
  const extracted = extract();
  const out = dump(extracted);
  const reads = dumpReads(haReads(extracted));
  const readsObj = JSON.parse(reads);
  const haveSite = fs.existsSync(SITE_COMPAT) ? fs.readFileSync(SITE_COMPAT, "utf8") : "";
  const wantSite = haveSite ? withSiteHaReads(haveSite, readsObj) : "";
  if (argv.includes("--check")) {
    // A new frontend's card types and row domains, which Vitro takes for HA's error card and simple row.
    const create = path.join(srcDir(sources().frontend), FE, "create-element");
    const unknown = unknownToVitro(parse(`${create}/create-card-element.ts`).text, parse(`${create}/create-row-element.ts`).text, JSON.parse(haveSite));
    if (unknown.length) {
      console.error(`branches.mjs: Home Assistant's frontend has what Vitro's lists don't:\n  ${unknown.join("\n  ")}`);
      return 1;
    }
    const have = fs.existsSync(OUT) ? fs.readFileSync(OUT, "utf8") : "";
    const haveReads = fs.existsSync(HA_READS) ? fs.readFileSync(HA_READS, "utf8") : "";
    if (have !== out || haveReads !== reads || !haveSite || haveSite !== wantSite) {
      console.error("branches.mjs: branches.json, ha-reads.json or site/public/vitro-compat.json differs from the sources at their pins: run node tools/vitro-parity/branches.mjs, then python3 tools/vitro-parity/sweep.py");
      return 1;
    }
    console.log("branches.mjs: branches.json, ha-reads.json and site/public/vitro-compat.json match the sources");
    return 0;
  }
  fs.writeFileSync(OUT, out);
  fs.writeFileSync(HA_READS, reads);
  if (haveSite) fs.writeFileSync(SITE_COMPAT, wantSite);
  const t = JSON.parse(out).targets;
  const arms = Object.values(t).reduce((n, x) => n + Object.values(x.fields).reduce((m, f) => m + f.arms.length, 0), 0);
  console.log(`branches.mjs: ${Object.keys(t).length} targets, ${arms} arms -> ${path.relative(REPO, OUT)}`);
  return 0;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === path.resolve(process.argv[1])) process.exit(main(process.argv.slice(2)));
