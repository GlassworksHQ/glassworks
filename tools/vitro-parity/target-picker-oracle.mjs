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
import { register } from "node:module";
import Fuse from "fuse.js";
import { PIN, haImport, haReady, readFixture, writeFixture } from "./lib/hasource.mjs";

haReady(["src/resources/", "src/data/", "src/common/", "src/data/entity/entity_picker.ts", "src/data/area_floor_picker.ts",
  "src/common/areas/areas-floor-hierarchy.ts"]);

// The module this script imported: HA's search must build on the same Fuse (its index is checked with instanceof).
const fuseUrl = import.meta.resolve("fuse.js");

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

const { getEntities, entityComboBoxKeys } = await haImport("src/data/entity/entity_picker.ts");
const { getDevices, deviceComboBoxKeys } = await haImport("src/data/device/device_picker.ts");
const { getAreasAndFloors, areaFloorComboBoxKeys } = await haImport("src/data/area_floor_picker.ts");
const { getLabels, labelComboBoxKeys } = await haImport("src/data/label/label_picker.ts");
const { caseInsensitiveStringCompare } = await haImport("src/common/string/compare.ts");
const { multiTermSortedSearch, multiTermSearch } = await haImport("src/resources/fuseMultiTerm.ts");

const SEPARATOR = "________";
const ensureArray = (v) => (v === undefined || v === null ? v : Array.isArray(v) ? v : [v]);

/** `_filterGroup` (ha-target-picker.ts), copied. */
function filterGroup(items, searchTerm, weightedKeys, sort = true) {
  const fuseIndex = Fuse.createIndex(weightedKeys, items);
  if (sort) return multiTermSortedSearch(items, searchTerm, (item) => item.id, fuseIndex);
  return multiTermSearch(items, searchTerm, weightedKeys, fuseIndex, { ignoreLocation: true });
}

/** `_getItemsMemoized` (ha-target-picker.ts), copied for the History panel's picker: no filters, no replace target. */
function getItems(fx, searchTerm, filterType, entityFilter) {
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
      entityFilter, excludeEntities: targetValue?.entity_id ? ensureArray(targetValue.entity_id) : undefined,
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
      entityFilter, excludeDevices: excludeDeviceIds, idPrefix: `device${SEPARATOR}`, nested: true,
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
      (value) => [value.type, value.id].join(SEPARATOR), undefined, undefined, undefined, undefined, entityFilter,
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
      undefined, undefined, undefined, undefined, entityFilter,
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

const fx = readFixture("target-picker/history.json");
const out = { ...fx, frontend: PIN, expected: {} };
for (const q of fx.queries) out.expected[`${q.section ?? "all"}|${q.search}`] = getItems(fx, q.search, q.section);

// ha-panel-logbook passes filterLogbookCompatibleEntities to all four lists (data/logbook.ts).
// For sensors, isNumericEntity(domain, state, undefined) reduces to the attributes and device class.
const { isNumericSensorDeviceClass } = await haImport("src/data/sensor.ts");
out.logbook = getItems(fx, "", undefined, ({ entity_id, attributes }) => {
  const domain = entity_id.split(".")[0];
  return !["counter", "proximity"].includes(domain) && !(domain === "sensor" &&
    ("unit_of_measurement" in attributes || "state_class" in attributes || isNumericSensorDeviceClass(attributes.device_class)));
});

if (writeFixture("target-picker/history.json", JSON.stringify(out, null, 1) + "\n", "HA's lists")) {
  console.log(`target-picker/history.json: ${fx.queries.length} queries, frontend ${PIN}`);
}
