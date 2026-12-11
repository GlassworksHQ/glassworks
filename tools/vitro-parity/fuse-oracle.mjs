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
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { createRequire, register } from "node:module";
import { fileURLToPath, pathToFileURL } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, "..", "..");
const FIXTURE = path.join(REPO, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/fuse/multi-term.json");
const PIN = execFileSync("python3", [path.join(HERE, "frontend_pin.py"), "--version"], { encoding: "utf8" }).trim();
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "src");
const SRC = path.join(CACHE, `home-assistant__frontend-${PIN}`);

if (!fs.existsSync(path.join(SRC, ".glassworks-complete"))) {
  console.error(`HA's frontend ${PIN} isn't fetched: node tools/vitro-parity/branches.mjs fetch`);
  process.exit(2);
}
if (!fs.existsSync(path.join(SRC, "src/resources/fuseMultiTerm.ts"))) {
  execFileSync("git", ["-C", SRC, "sparse-checkout", "add", "src/resources/"], { stdio: "inherit" });
}

// Fuse.js: the version HA's build pins, from this tool's own dependencies.
const require = createRequire(import.meta.url);
// Its package.json isn't exported: the one above its entry point.
let fuseDir = path.dirname(require.resolve("fuse.js"));
while (!fs.existsSync(path.join(fuseDir, "package.json"))) fuseDir = path.dirname(fuseDir);
const fusePkg = JSON.parse(fs.readFileSync(path.join(fuseDir, "package.json"), "utf8"));
const haPin = JSON.parse(fs.readFileSync(path.join(SRC, "package.json"), "utf8")).dependencies["fuse.js"];
if (fusePkg.version !== haPin) {
  console.error(`fuse.js ${fusePkg.version} is installed, HA's frontend ${PIN} pins ${haPin}: npm ci (or update package.json)`);
  process.exit(2);
}
const fuseUrl = pathToFileURL(require.resolve("fuse.js")).href;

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

const { multiTermSortedSearch, multiTermSearch } = await import(pathToFileURL(path.join(SRC, "src/resources/fuseMultiTerm.ts")).href);
const Fuse = (await import(fuseUrl)).default;

/** A `FuseWeightedKey[]` constant of HA's source ([file], [name]): its array literal, evaluated. */
function haKeys(file, name) {
  const text = fs.readFileSync(path.join(SRC, file), "utf8");
  const m = text.match(new RegExp(`export const ${name}: FuseWeightedKey\\[\\] = (\\[[\\s\\S]*?\\]);`));
  if (!m) throw new Error(`${name} not found in ${file}`);
  return Function(`"use strict"; return ${m[1]};`)();
}

const KEYS = {
  entity: haKeys("src/data/entity/entity_picker.ts", "entityComboBoxKeys"),
  device: haKeys("src/data/device/device_picker.ts", "deviceComboBoxKeys"),
  area: haKeys("src/data/area_floor_picker.ts", "areaFloorComboBoxKeys"),
  label: haKeys("src/data/label/label_picker.ts", "labelComboBoxKeys"),
};
for (const f of ["src/data/entity/entity_picker.ts", "src/data/device/device_picker.ts", "src/data/area_floor_picker.ts", "src/data/label/label_picker.ts"]) {
  if (!fs.existsSync(path.join(SRC, f))) throw new Error(`${f} missing from the sparse checkout`);
}

const fx = JSON.parse(fs.readFileSync(FIXTURE, "utf8"));
const out = { ...fx, fuse: fusePkg.version, frontend: PIN, keys: {}, expected: {} };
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

const text = JSON.stringify(out, null, 1) + "\n";
if (process.argv.includes("--check")) {
  if (fs.readFileSync(FIXTURE, "utf8") !== text) {
    console.error("fuse/multi-term.json differs from what HA's search returns: node tools/vitro-parity/fuse-oracle.mjs");
    process.exit(1);
  }
  console.log("fuse/multi-term.json matches HA's search");
} else {
  fs.writeFileSync(FIXTURE, text);
  console.log(`fuse/multi-term.json: ${fx.queries.length} queries over ${Object.keys(fx.groups).length} groups, Fuse.js ${fusePkg.version}, frontend ${PIN}`);
}
