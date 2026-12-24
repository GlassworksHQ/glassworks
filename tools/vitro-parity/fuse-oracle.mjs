#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Runs Home Assistant's own picker search (its frontend's `src/resources/fuseMultiTerm.ts`, Apache-2.0, at the build
// frontend_pin.py pins) on Fuse.js 7.5.0, the version that build's package.json pins (checked: a different one stops
// here), and writes what it returns into Vitro's fixture as the answer Vitro's port must give (`FuseSearchTest`).
//
// For each group of the fixture (entities, devices, areas and floors, labels), it builds the index as
// `ha-target-picker` does (`Fuse.createIndex(keys, items)`, the group's keys read from HA's own `*ComboBoxKeys`), and
// searches it as `_filterGroup` does: `multiTermSortedSearch` for the sorted groups, `multiTermSearch` (unsorted, with
// `ignoreLocation`) for the others. The keys it read go into the fixture too, so Vitro's copies are checked against HA's.
//
// What it touches: reads HA's source from ~/.cache/glassworks-perf/src (branches.mjs fetch; this adds
// src/resources/ to that sparse checkout), Fuse.js from tools/vitro-parity/node_modules (npm ci), and reads and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/fuse/multi-term.json. No network but that git
// sparse checkout, no Home Assistant.
//
//   node tools/vitro-parity/fuse-oracle.mjs          # write the fixture's `keys` and `expected`
//   node tools/vitro-parity/fuse-oracle.mjs --check  # exit 1 when they differ from what HA's search returns
import { register } from "node:module";
import Fuse from "fuse.js";
import { PIN, haImport, haKeys, haReady, haShow, readFixture, writeFixture } from "./lib/hasource.mjs";

haReady(["src/resources/"]);

// Fuse.js: this tool's own dependency, the version HA's build pins.
const haPin = JSON.parse(haShow("package.json")).dependencies["fuse.js"];
if (Fuse.version !== haPin) {
  console.error(`fuse.js ${Fuse.version} is installed, HA's frontend ${PIN} pins ${haPin}: npm ci (or update package.json)`);
  process.exit(2);
}
// The module this script imported: HA's search must build on the same Fuse (its index is checked with instanceof).
const fuseUrl = import.meta.resolve("fuse.js");

// HA's TypeScript as it is, its types stripped by node; `fuse.js` resolves to this tool's copy.
register(`data:text/javascript,${encodeURIComponent(`
import fs from "node:fs";
import { fileURLToPath } from "node:url";
export async function resolve(spec, ctx, next) {
  if (spec === "fuse.js") return { url: ${JSON.stringify(fuseUrl)}, shortCircuit: true };
  if ((spec.startsWith(".") || spec.startsWith("/")) && ctx.parentURL?.startsWith("file:")) {
    const base = new URL(spec, ctx.parentURL);
    for (const ext of ["", ".ts", "/index.ts"]) {
      const u = new URL(base.href + ext);
      if (fs.existsSync(fileURLToPath(u)) && fs.statSync(fileURLToPath(u)).isFile()) return { url: u.href, shortCircuit: true, format: u.href.endsWith(".ts") ? "module-typescript" : undefined };
    }
  }
  return next(spec, ctx);
}`)}`);

const { multiTermSortedSearch, multiTermSearch } = await haImport("src/resources/fuseMultiTerm.ts");

// Each group's keys, HA's own `*ComboBoxKeys`, read as data (haKeys).
const KEYS = {
  entity: haKeys("src/data/entity/entity_picker.ts", "entityComboBoxKeys"),
  device: haKeys("src/data/device/device_picker.ts", "deviceComboBoxKeys"),
  area: haKeys("src/data/area_floor_picker.ts", "areaFloorComboBoxKeys"),
  label: haKeys("src/data/label/label_picker.ts", "labelComboBoxKeys"),
};

const fx = readFixture("fuse/multi-term.json");
const out = { ...fx, fuse: Fuse.version, frontend: PIN, keys: {}, expected: {} };
for (const [group, { sorted, items }] of Object.entries(fx.groups)) {
  const keys = KEYS[group];
  out.keys[group] = keys;
  // `_filterGroup`: the group's index (`Fuse.createIndex`), then HA's own search over it.
  const index = Fuse.createIndex(keys, items);
  out.expected[group] = {};
  for (const q of fx.queries) {
    const found = sorted
      ? multiTermSortedSearch(items, q, (item) => item.id, index)
      : multiTermSearch(items, q, keys, index, { ignoreLocation: true });
    out.expected[group][q] = found.map((item) => item.id);
  }
}

if (writeFixture("fuse/multi-term.json", JSON.stringify(out, null, 1) + "\n", "HA's search")) {
  console.log(`fuse/multi-term.json: ${fx.queries.length} queries over ${Object.keys(fx.groups).length} groups, Fuse.js ${Fuse.version}, frontend ${PIN}`);
}
