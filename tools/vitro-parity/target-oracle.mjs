#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Runs Home Assistant's own target resolver (`resolveEntityIDs`, its frontend's `src/data/selector.ts`, Apache-2.0, at the
// build frontend_pin.py pins) on Vitro's made-up home, and writes the entities it gives for each target into the fixture:
// what Vitro's port must give (`HaTargetTest`). Every entity of that home has a state, as the resolver leaves out one
// without.
//
// Stood in for, because their modules pull in the frontend's UI and the resolver doesn't call them for a target without a
// filter: `deep-clone-simple`, `home-assistant-js-websocket` and `memoize-one` (npm), `isHelperDomain` (src/panels/config/helpers/const.ts) and `getServiceCallEntityIds`
// (src/data/service.ts).
//
// What it touches: reads HA's source from ~/.cache/glassworks-perf/src (branches.mjs fetch; this adds the folders the
// resolver needs to that sparse checkout), and reads and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/targets/home.json. No Home Assistant.
//
//   node tools/vitro-parity/target-oracle.mjs          # write the fixture's `expected` lists
//   node tools/vitro-parity/target-oracle.mjs --check  # exit 1 when one differs from what HA's resolver gives
import { register } from "node:module";
import { PIN, haImport, haReady, readFixture, writeFixture } from "./lib/hasource.mjs";

haReady(["src/data/selector.ts", "src/data/device/", "src/common/array/", "src/common/entity/", "src/common/string/"]);

const STUBS = {
  "deep-clone-simple": "export default function deepClone(v) { return structuredClone(v); }",
  "home-assistant-js-websocket": "export const createCollection = () => {}; export const getCollection = () => {};",
  "memoize-one": "export default function memoizeOne(fn) { return fn; }",
  "helpers/const": "export const isHelperDomain = () => false;",
  "./service": "export const getServiceCallEntityIds = () => [];",
};

register(`data:text/javascript,${encodeURIComponent(`
const STUBS = ${JSON.stringify(STUBS)};
import fs from "node:fs";
import { fileURLToPath } from "node:url";
export async function resolve(spec, ctx, next) {
  for (const [k, v] of Object.entries(STUBS)) {
    if (spec === k || spec.endsWith(k)) return { url: "data:text/javascript," + encodeURIComponent(v), shortCircuit: true };
  }
  if (spec.startsWith(".") && ctx.parentURL?.startsWith("file:")) {
    for (const ext of [".ts", "/index.ts"]) {
      const u = new URL(new URL(spec, ctx.parentURL).href + ext);
      if (fs.existsSync(fileURLToPath(u))) return { url: u.href, shortCircuit: true, format: "module-typescript" };
    }
  }
  return next(spec, ctx);
}`)}`);

const { resolveEntityIDs } = await haImport("src/data/selector.ts");

const REL = "targets/home.json";
const fx = readFixture(REL);
/** `hass`'s registries from the lists Home Assistant sends, which the fixture holds and Vitro reads. */
const keyed = (list, key) => Object.fromEntries(list.map((o) => [o[key], o]));
const entities = keyed(fx.entities.map((e) => ({ entity_id: e.ei, device_id: e.di, area_id: e.ai, labels: e.lb ?? [], hidden: e.hb,
  entity_category: { 0: "config", 1: "diagnostic" }[e.ec] })), "entity_id");
const devices = keyed(fx.devices, "id");
const areas = keyed(fx.areas, "area_id");
const states = Object.fromEntries(Object.keys(entities).map((id) => [id, { entity_id: id, state: "on", attributes: {} }]));
const hass = { states, entities, devices, areas };

for (const c of fx.cases) c.expected = resolveEntityIDs(hass, c.target, entities, devices, areas).sort();
if (writeFixture(REL, JSON.stringify(fx, null, 1) + "\n", `the resolver of HA's frontend ${PIN}`)) {
  console.log(`${fx.cases.length} targets, from frontend ${PIN}`);
}
