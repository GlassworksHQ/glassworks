#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Runs Home Assistant's own add-target picker lists (its frontend's `getEntities`, `getDevices`, `getAreasAndFloors` and
// `getLabels`, `src/data/*_picker.ts`, Apache-2.0, at the build frontend_pin.py pins) on Vitro's fixture, groups and
// searches them as `ha-target-picker`'s `_getItemsMemoized` does (copied below, line for line, for the History panel's
// picker: no domain, device class or entity filter), and writes the rows it gives into the fixture as the answer
// Vitro's port must give (`TargetPickerItemsTest`). The search is HA's `fuseMultiTerm.ts` on Fuse.js 7.5.0, as
// fuse-oracle.mjs runs it.
//
// Stood in for, because their modules pull in the frontend's UI: `domainToName` (src/data/integration.ts, copied),
// `computeRTL` (src/common/util/compute_rtl.ts: the fixture's language is left to right), `memoize-one` (npm, a plain
// call), `@mdi/js` (the one icon path getLabels names), `home-assistant-js-websocket` (types only) and
// `getDeviceEntityDisplayLookup`
// (src/data/device/device_registry.ts, copied; only filters call it).
//
// What it touches: reads HA's source from ~/.cache/glassworks-perf/src (branches.mjs fetch; this adds the folders the
// lists need to that sparse checkout), Fuse.js from tools/vitro-parity/node_modules (npm ci), and reads and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/target-picker/history.json. No Home Assistant.
//
//   node tools/vitro-parity/target-picker-oracle.mjs          # write the fixture's `expected`
//   node tools/vitro-parity/target-picker-oracle.mjs --check  # exit 1 when it differs from what HA's lists give
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { createRequire, register } from "node:module";
import { fileURLToPath, pathToFileURL } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, "..", "..");
const FIXTURE = path.join(REPO, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/target-picker/history.json");
const PIN = execFileSync("python3", [path.join(HERE, "frontend_pin.py"), "--version"], { encoding: "utf8" }).trim();
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "src");
const SRC = path.join(CACHE, `home-assistant__frontend-${PIN}`);

if (!fs.existsSync(path.join(SRC, ".glassworks-complete"))) {
  console.error(`HA's frontend ${PIN} isn't fetched: node tools/vitro-parity/branches.mjs fetch`);
  process.exit(2);
}
for (const dir of ["src/resources/", "src/data/", "src/common/"]) {
  if (!fs.existsSync(path.join(SRC, dir))) execFileSync("git", ["-C", SRC, "sparse-checkout", "add", dir], { stdio: "inherit" });
}
for (const f of ["src/data/entity/entity_picker.ts", "src/data/area_floor_picker.ts", "src/common/areas/areas-floor-hierarchy.ts"]) {
  if (!fs.existsSync(path.join(SRC, f))) execFileSync("git", ["-C", SRC, "sparse-checkout", "add", path.dirname(f) + "/"], { stdio: "inherit" });
}

const require = createRequire(import.meta.url);
const fuseUrl = pathToFileURL(require.resolve("fuse.js")).href;

const STUBS = {
  // src/data/integration.ts
  "data/integration": `export const domainToName = (localize, domain, manifest) =>
    localize(\`component.\${domain}.title\`) || manifest?.name || domain;`,
  "/integration": `export const domainToName = (localize, domain, manifest) =>
    localize(\`component.\${domain}.title\`) || manifest?.name || domain;`,
  // src/common/util/compute_rtl.ts: left to right, as the fixture's language is.
  "util/compute_rtl": `export const computeRTL = () => false; export const computeDirectionStyles = () => "";`,
  // memoize-one: a plain call.
  "memoize-one": `export default function memoizeOne(fn) { return fn; }`,
  // home-assistant-js-websocket: imported for its types only, by modules the lists import.
  "home-assistant-js-websocket": `export {};`,
  // @mdi/js: the label picker's one icon.
  "@mdi/js": `export const mdiLabel = "mdiLabel";`,
  // src/data/device/device_registry.ts's getDeviceEntityDisplayLookup (only filters call it).
  "device_registry": `export const getDeviceEntityDisplayLookup = (entities) => {
    const out = {};
    for (const e of entities) { if (!e.device_id) continue; (out[e.device_id] ??= []).push(e); }
    return out;
  };`,
};

register(`data:text/javascript,${encodeURIComponent(`
const STUBS = ${JSON.stringify(STUBS)};
import fs from "node:fs";
import { fileURLToPath } from "node:url";
export async function resolve(spec, ctx, next) {
  if (spec === "fuse.js") return { url: ${JSON.stringify(fuseUrl)}, shortCircuit: true };
  for (const [k, v] of Object.entries(STUBS)) {
    if (spec === k || spec.endsWith(k) || spec.endsWith(k + ".ts")) return { url: "data:text/javascript," + encodeURIComponent(v), shortCircuit: true };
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

const src = (f) => pathToFileURL(path.join(SRC, f)).href;
const { getEntities, entityComboBoxKeys } = await import(src("src/data/entity/entity_picker.ts"));
const { getDevices, deviceComboBoxKeys } = await import(src("src/data/device/device_picker.ts"));
const { getAreasAndFloors, areaFloorComboBoxKeys } = await import(src("src/data/area_floor_picker.ts"));
const { getLabels, labelComboBoxKeys } = await import(src("src/data/label/label_picker.ts"));
const { caseInsensitiveStringCompare } = await import(src("src/common/string/compare.ts"));
const { multiTermSortedSearch, multiTermSearch } = await import(src("src/resources/fuseMultiTerm.ts"));
const Fuse = (await import(fuseUrl)).default;

const SEPARATOR = "________";
const ensureArray = (v) => (v === undefined || v === null ? v : Array.isArray(v) ? v : [v]);

/** `_filterGroup` (ha-target-picker.ts), copied. */
function filterGroup(items, searchTerm, weightedKeys, sort = true) {
  const fuseIndex = Fuse.createIndex(weightedKeys, items);
  if (sort) return multiTermSortedSearch(items, searchTerm, (item) => item.id, fuseIndex);
  return multiTermSearch(items, searchTerm, weightedKeys, fuseIndex, { ignoreLocation: true });
}

/** `_getItemsMemoized` (ha-target-picker.ts), copied for the History panel's picker: no filters, no replace target. */
function getItems(fx, searchTerm, filterType) {
  const { states, registries, labels, configEntryLookup, language } = fx.hass;
  const localize = (key, args) => (fx.strings[key] ?? "").replace(/\{(\w+)\}/g, (_, k) => (args && k in args ? String(args[k]) : ""));
  const i18n = { localize, language, locale: { language }, translationMetadata: { translations: {} } };
  const targetValue = fx.picked;
  const sortBySortingLabel = (a, b) => caseInsensitiveStringCompare(a.sorting_label, b.sorting_label, language);
  const items = [];
  if (!filterType || filterType === "entity") {
    let entityItems = getEntities({
      states, entities: registries.entities, devices: registries.devices, areas: registries.areas, floors: registries.floors,
      localize, language, translationMetadata: i18n.translationMetadata,
      excludeEntities: targetValue?.entity_id ? ensureArray(targetValue.entity_id) : undefined,
      idPrefix: `entity${SEPARATOR}`,
    }).sort(sortBySortingLabel);
    if (searchTerm) entityItems = filterGroup(entityItems, searchTerm, entityComboBoxKeys);
    if (!filterType && entityItems.length) items.push(localize("ui.components.target-picker.type.entities"));
    items.push(...entityItems);
  }
  if (!filterType || filterType === "device") {
    const selectedDeviceIds = targetValue?.device_id ? ensureArray(targetValue.device_id) : undefined;
    const excludeDeviceIds = selectedDeviceIds
      ? [...selectedDeviceIds, ...Object.values(registries.devices)
          .filter((device) => device.parent_device_id !== null && selectedDeviceIds.includes(device.parent_device_id))
          .map((device) => device.id)]
      : undefined;
    let deviceItems = getDevices({
      states, areas: registries.areas, devices: registries.devices, entities: registries.entities,
      localize, language, translationMetadata: i18n.translationMetadata, configEntryLookup,
      excludeDevices: excludeDeviceIds, idPrefix: `device${SEPARATOR}`, nested: true,
    });
    if (searchTerm) deviceItems = filterGroup(deviceItems, searchTerm, deviceComboBoxKeys, false);
    deviceItems = deviceItems.map((item, index) => {
      if (!item.is_child) return item;
      const nextItem = deviceItems[index + 1];
      return { ...item, last: !nextItem || !nextItem.is_child };
    });
    if (!filterType && deviceItems.length) items.push(localize("ui.components.target-picker.type.devices"));
    items.push(...deviceItems);
  }
  if (!filterType || filterType === "area") {
    let areasAndFloors = getAreasAndFloors(states, registries.floors, registries.areas, registries.devices, registries.entities,
      (value) => [value.type, value.id].join(SEPARATOR), undefined, undefined, undefined, undefined, undefined,
      targetValue?.area_id ? ensureArray(targetValue.area_id) : undefined,
      targetValue?.floor_id ? ensureArray(targetValue.floor_id) : undefined);
    if (searchTerm) areasAndFloors = filterGroup(areasAndFloors, searchTerm, areaFloorComboBoxKeys, false);
    if (!filterType && areasAndFloors.length) items.push(localize("ui.components.target-picker.type.areas"));
    items.push(...areasAndFloors.map((item, index) => {
      const nextItem = areasAndFloors[index + 1];
      if (!nextItem || (item.type === "area" && nextItem.type === "floor")) return { ...item, last: true };
      return item;
    }));
  }
  if (!filterType || filterType === "label") {
    let labelItems = getLabels(states, registries.areas, registries.devices, registries.entities, labels,
      undefined, undefined, undefined, undefined, undefined,
      targetValue?.label_id ? ensureArray(targetValue.label_id) : undefined, `label${SEPARATOR}`).sort(sortBySortingLabel);
    if (searchTerm) labelItems = filterGroup(labelItems, searchTerm, labelComboBoxKeys);
    if (!filterType && labelItems.length) items.push(localize("ui.components.target-picker.type.labels"));
    items.push(...labelItems);
  }
  // What a row shows, and where it sits: its id, texts, and the tree's flags.
  return items.map((item) => typeof item === "string" ? { title: item } : {
    id: item.id, primary: item.primary, secondary: item.secondary || null, domain_name: item.domain_name || null,
    is_child: Boolean(item.is_child), last: Boolean(item.last),
  });
}

const fx = JSON.parse(fs.readFileSync(FIXTURE, "utf8"));
const out = { ...fx, frontend: PIN, expected: {} };
for (const q of fx.queries) out.expected[`${q.section ?? "all"}|${q.search}`] = getItems(fx, q.search, q.section);

const text = JSON.stringify(out, null, 1) + "\n";
if (process.argv.includes("--check")) {
  if (fs.readFileSync(FIXTURE, "utf8") !== text) {
    console.error("target-picker/history.json differs from HA's lists: node tools/vitro-parity/target-picker-oracle.mjs");
    process.exit(1);
  }
  console.log("target-picker/history.json matches HA's lists");
} else {
  fs.writeFileSync(FIXTURE, text);
  console.log(`target-picker/history.json: ${fx.queries.length} queries, frontend ${PIN}`);
}
