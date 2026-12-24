#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Asks Home Assistant's own code whether a card shows under a visibility condition, in each release Vitro supports, and
// writes the answers into Vitro's fixture (`ConditionsLikeHaTest`). The page's half is the frontend's TypeScript as it is
// (Apache-2.0: `common/condition/*`, `ConditionEvaluatorController`, `validate-condition.ts`), run by node with its types
// stripped. Core's half (`subscribe_condition`) is the real handler of the `homeassistant` package, run by
// conditions_oracle.py. Neither is kept in this repo: RELEASES names each by its version, commit and hash.
//
// Each condition is asked six ways ([WAYS]): alone, under a `not`, and next to one that holds or doesn't, checked by core
// or by the page, since HA sends what core can check there as one group and an error fails all of it.
//
// Not asked: a condition only core can judge (`template`, `sun`, `zone`, a device's, an integration's, one with `for`,
// `match` or `enabled`) and `location`. Vitro draws no card with one of these: native-options.json's `condition` sends it to
// HA's own page, which judges it itself.
//
// Stood in for, because their modules pull in the frontend's UI: STUBS below. The window is 1024 by 600, the user "robin".
//
// What it touches: downloads the files in FILES from raw.githubusercontent.com into ~/.cache/glassworks-perf/conditions
// (each release's checked against its hash), and reads and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/conditions/like-ha.json. No Home Assistant runs.
//
// It needs each release's `homeassistant` in a virtual environment of its own (Python 3.14):
//   cd ~/.cache/glassworks-perf/conditions
//   uv venv --python 3.14 2026.12.2 && uv pip install --python 2026.12.2 homeassistant==2026.12.2
//
//   node tools/vitro-parity/conditions-oracle.mjs                 # write the fixture's answers
//   node tools/vitro-parity/conditions-oracle.mjs --check         # exit 1 when one differs
//   node tools/vitro-parity/conditions-oracle.mjs --random 7      # 4,000 made-up conditions, the 7th set of them
// The last writes them to the system's temporary folder and says where: with `GW_VITRO_CONDITIONS=<that file>`
// ConditionsLikeHaTest compares Vitro with those instead.
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { registerHooks } from "node:module";
import { pathToFileURL } from "node:url";
import { mock } from "node:test";
import { REPO, readFixture, under, writeFixture } from "./lib/hasource.mjs";
import { randomConditions } from "./lib/randomconditions.mjs";

const REL = "conditions/like-ha.json";
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "conditions");
const RELEASES = [
  { ha: "2026.10", core: "2026.10.4", frontend: "20260930.5", commit: "901c0a61ad44c7f52f50a986f6b5a81371f97a0a", sha256: "228723d201578857d3195ab6bc80723e1a70e982eae1a15c0cea688c1bee593f" },
  { ha: "2026.11", core: "2026.11.3", frontend: "20261028.8", commit: "1ea5f1ab4f487eee3e4042099d3bc8806e0c68fa", sha256: "dd9a72ff419de4760e14803827da81088fdaa561346af5ff140d5080913fa317" },
  { ha: "2026.12", core: "2026.12.2", frontend: "20261125.6", commit: "048ba8c7e7369839031161fcb7c42347f867dbe3", sha256: "027802c45c145addc4ffd312630d0c56cf3e17af92ed0a4bb3d2b002628c7f80" },
];
const FILES = [
  "src/common/array/ensure-array.ts", "src/common/condition/evaluate-locally.ts", "src/common/condition/extract.ts",
  "src/common/condition/listeners.ts", "src/common/condition/sanitize.ts", "src/common/condition/split.ts",
  "src/common/condition/time-calculator.ts", "src/common/condition/translate.ts",
  "src/common/controllers/condition-evaluator-controller.ts", "src/common/datetime/check_time.ts",
  "src/common/datetime/weekday.ts", "src/common/entity/valid_entity_id.ts", "src/panels/lovelace/common/validate-condition.ts",
];
/** 2026.10's page keeps an entry that isn't a condition: it has no sanitize.ts. */
const ABSENT = { "2026.10": ["src/common/condition/sanitize.ts"] };
const STUBS = {
  "data/automation": `export const CONDITION_ROW_CONFIG_KEYS = ["alias", "note", "enabled"];
    export const pickRowConfig = (row, keys) => Object.fromEntries(keys.filter((k) => k in row).map((k) => [k, row[k]]));
    export const subscribeCondition = (connection, onChange, condition) => connection.subscribeMessage(onChange, { type: "subscribe_condition", condition });`,
  "data/translation": `export const TimeZone = { local: "local", server: "server" };`,
  "data/entity/entity": `export const UNKNOWN = "unknown";`,
  "data/person": `export const getUserPerson = () => undefined;`,
  "data/selector": `export const resolveEntityIDs = () => [];`,
  "entity/compute_domain": `export const computeDomain = (id) => id.substring(0, id.indexOf("."));`,
  "dom/media_query": `export const listenMediaQuery = () => () => {};`,
  "util/ws-error": `export const getWsErrorMessage = (e) => e?.message;`,
};

const HOLDS = { cores: { condition: "state", entity: "light.on", state: "on" }, pages: { condition: "user", users: ["robin"] } };
const not = (...conditions) => ({ condition: "not", conditions });
const or = (...conditions) => ({ condition: "or", conditions });
/** How each condition is asked, in the order of an answer's letters. */
const WAYS = [
  (c) => [c],
  (c) => [not(c)],
  (c) => [or(c, HOLDS.cores)],
  (c) => [or(c, HOLDS.pages)],
  (c) => [not(c, not(HOLDS.cores))],
  (c) => [not(c, not(HOLDS.pages))],
];

/** [release]'s files, downloaded once and checked: the folder they're in. */
async function frontend(release) {
  const root = under(CACHE, release.frontend);
  const hash = crypto.createHash("sha256");
  for (const f of FILES.filter((name) => !ABSENT[release.ha]?.includes(name))) {
    const at = under(root, f);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- under() keeps the path in the cache
    if (!fs.existsSync(at)) { // nosemgrep
      const r = await fetch(`https://raw.githubusercontent.com/home-assistant/frontend/${release.commit}/${f}`);
      if (!r.ok) throw new Error(`${release.frontend} ${f}: ${r.status}`);
      fs.mkdirSync(path.dirname(at), { recursive: true }); // eslint-disable-line security/detect-non-literal-fs-filename -- as above // nosemgrep
      fs.writeFileSync(at, await r.text()); // eslint-disable-line security/detect-non-literal-fs-filename -- as above // nosemgrep
    }
    hash.update(`${f}\n`).update(fs.readFileSync(at)); // eslint-disable-line security/detect-non-literal-fs-filename -- as above // nosemgrep
  }
  const sha256 = hash.digest("hex");
  if (sha256 !== release.sha256) throw new Error(`the files of ${release.frontend} have the hash ${sha256}, not ${release.sha256}`);
  return root;
}

registerHooks({
  resolve(spec, ctx, next) {
    for (const [name, code] of Object.entries(STUBS)) if (spec.endsWith(name)) return { url: `data:text/javascript,${encodeURIComponent(code)}`, shortCircuit: true };
    if (spec === "date-fns" || spec === "@date-fns/tz") return next(spec, { ...ctx, parentURL: import.meta.url });
    if (spec.startsWith(".") && ctx.parentURL?.startsWith(pathToFileURL(CACHE).href)) {
      return { url: `${new URL(spec, ctx.parentURL).href}.ts`, shortCircuit: true, format: "module-typescript" };
    }
    return next(spec, ctx);
  },
});

/** The window's media queries, as far as the cases use them. */
globalThis.matchMedia = (query) => ({
  matches: query.split(",").some((q) => [...q.matchAll(/\((min|max)-(width|height):\s*(\d+)px\)/g)]
    .every(([, side, axis, px]) => (side === "min" ? 1 : -1) * ({ width: 1024, height: 600 }[axis] - px) >= 0)),
});

// eslint-disable-next-line no-unsanitized/method -- one of FILES, kept in the cache by under()
const importFrom = (root, file) => import(pathToFileURL(under(root, file)).href); // nosemgrep

/** Whether [release]'s page shows each of [asked] (a card's whole `visibility`): once to hear what it asks core, once with core's answers. */
async function answers(release, fx, asked) {
  const root = await frontend(release);
  const { ConditionEvaluatorController } = await importFrom(root, "src/common/controllers/condition-evaluator-controller.ts");
  const { evaluateConditionsLocally } = await importFrom(root, "src/common/condition/evaluate-locally.ts");
  const { addEntityToCondition } = await importFrom(root, "src/panels/lovelace/common/validate-condition.ts");
  const sanitize = ABSENT[release.ha] ? null : await importFrom(root, "src/common/condition/sanitize.ts");
  const requests = new Map();
  let replies = null;
  const connection = {
    async subscribeMessage(onChange, msg) {
      const key = JSON.stringify(msg);
      if (!replies) { requests.set(key, msg); return () => {}; }
      const reply = replies.get(key);
      if (reply.refused !== undefined) throw new Error(reply.refused);
      onChange(reply);
      return () => {};
    },
  };
  const hass = {
    connection, states: fx.states, user: { id: fx.user }, locale: { time_zone: "server" }, config: { time_zone: fx.zone },
    localize: (k) => k,
  };
  // conditional-listener-mixin.ts: `setupConditionalListeners`, then `_conditionsVisible` once core has answered.
  async function shows(visibility, host) {
    let result = "unknown";
    let controller;
    try {
      const conditions = sanitize ? sanitize.dropInvalidConditions(visibility) : visibility;
      const context = { entity_id: host };
      controller = new ConditionEvaluatorController({ addController() {}, requestUpdate() {} }, { resubscribeDelay: 0, onResult: (r) => { result = r; } });
      controller.hostConnected();
      controller.observe(host ? conditions.map((c) => addEntityToCondition(c, host)) : conditions, hass, () => context);
      await new Promise((r) => { setTimeout(r, 0); });
      await new Promise((r) => { setImmediate(r); });
      if (conditions.length === 0) return true;
      return result === "unknown" ? evaluateConditionsLocally(conditions, hass, context) === true : result === "visible";
    } catch {
      return null; // the page throws, and never puts the card in
    } finally {
      controller?.hostDisconnected();
    }
  }
  const all = () => Promise.all(asked.map(({ visibility, host }) => shows(visibility, host)));
  await all();
  const sent = [...requests.keys()];
  const reply = JSON.parse(execFileSync(under(CACHE, `${release.core}/bin/python`), ["-I", under(REPO, "tools/vitro-parity/conditions_oracle.py"), release.core], {
    input: JSON.stringify({ states: fx.states, now: fx.now, zone: fx.zone, messages: sent.map((k) => JSON.parse(k)) }), encoding: "utf8", maxBuffer: 1 << 28,
  }));
  replies = new Map(sent.map((k, i) => [k, reply[i]]));
  return all();
}

// 2026.10's page throws from its timer on an entry that isn't a condition, and never hears from core: `shows` then finds no
// result, and its own check throws too.
process.on("uncaughtException", (e) => { if (!/Cannot use 'in' operator/.test(e.message)) { console.error(e); process.exit(1); } });

const letter = (shown) => (shown === null ? "x" : shown ? "y" : "n");
const random = process.argv.includes("--random") ? Number(process.argv[process.argv.indexOf("--random") + 1]) : null;
const fx = readFixture(REL);
if (random !== null) fx.cases = randomConditions(4000, random, Object.keys(fx.states)).map((condition) => ({ condition }));
mock.timers.enable({ apis: ["Date"], now: Date.parse(fx.now) });
const asked = fx.cases.flatMap(({ condition, visibility, host }) => (visibility === undefined ? WAYS.map((way) => ({ visibility: way(condition), host })) : [{ visibility, host }]));
const cases = fx.cases.map(({ shown, ...c }) => ({ ...c, shown: {} })); // eslint-disable-line no-unused-vars
for (const release of RELEASES) {
  const shown = await answers(release, fx, asked);
  let at = 0;
  for (const c of cases) c.shown[release.ha] = Array.from({ length: c.visibility === undefined ? WAYS.length : 1 }, () => letter(shown[at++])).join("");
}
fx.releases = Object.fromEntries(RELEASES.map((r) => [r.ha, `core ${r.core}, frontend ${r.frontend}`]));
const { cases: _, ...head } = fx;
const text = `${JSON.stringify(head, null, 1).slice(0, -2)},\n "cases": [\n${cases.map((c) => `  ${JSON.stringify(c)}`).join(",\n")}\n ]\n}\n`;
if (random === null) {
  writeFixture(REL, text, "Home Assistant's own code");
} else {
  const out = path.join(os.tmpdir(), "vitro-conditions-random.json");
  fs.writeFileSync(out, text);
  console.log(out);
}
console.log(`${cases.length} conditions, ${asked.length} answers from each of ${RELEASES.length} releases`);
process.exit(0);
