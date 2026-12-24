#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Asks Home Assistant's own code whether a card shows under a visibility condition, in each release Vitro supports, and
// writes the answers into Vitro's fixture (`ConditionsLikeHaTest`). The page's half is the frontend's TypeScript as it is
// (Apache-2.0: `common/condition/*`, `ConditionEvaluatorController`, `validate-condition.ts`), run by node with its types
// stripped, straight from git. Core's half (`subscribe_condition`) is the real handler of the `homeassistant` package, run by
// conditions_oracle.py. Neither is kept in this repo: RELEASES names each by its version and
// git commit, which is the hash of all that's in it.
//
// Each condition is asked six ways ([WAYS]): alone, under a `not`, and next to one that holds or doesn't, checked by core
// or by the page, since HA sends what core can check there as one group and an error fails all of it.
//
// It also asks whether a conditional card takes the condition in its config at all (`valid`): `validateConditionalConfig`
// throws for an unfinished one, and the card is an error card.
//
// Not asked: a condition only core can judge (`template`, `sun`, `zone`, a device's, an integration's, one with `for`,
// `match` or `enabled`) and `location`. Vitro draws no card with one of these: native-options.json's `condition` sends it to
// HA's own page, which judges it itself.
//
// Stood in for, because their modules pull in the frontend's UI: STUBS below. The window is 1024 by 600, the user "robin".
//
// What it touches: fetches the three commits into a bare git repository, ~/.cache/glassworks-perf/conditions/frontend.git
// (only the files it reads), and reads and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/conditions/like-ha.json. No Home Assistant runs.
//
// It needs each release's `homeassistant` in a virtual environment of its own (Python 3.14):
//   cd ~/.cache/glassworks-perf/conditions
//   uv venv --python 3.14 2026.12.2 && uv pip install --python 2026.12.2 homeassistant==2026.12.2
//
//   node tools/vitro-parity/conditions-oracle.mjs                 # write the fixture's answers
//   node tools/vitro-parity/conditions-oracle.mjs --check         # exit 1 when one differs
//   node tools/vitro-parity/conditions-oracle.mjs --random 7 > /tmp/random.json   # 4,000 made-up ones, the 7th set
// With `GW_VITRO_CONDITIONS=/tmp/random.json` ConditionsLikeHaTest compares Vitro with those instead.
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { registerHooks } from "node:module";
import { mock } from "node:test";
import { REPO, readFixture, under, writeFixture } from "./lib/hasource.mjs";
import { randomConditions } from "./lib/randomconditions.mjs";

const REL = "conditions/like-ha.json";
/** Where git keeps the frontend's commits, and the environments of core are. */
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "conditions");
const RELEASES = [
  { ha: "2026.10", core: "2026.10.4", frontend: "20260930.5", commit: "901c0a61ad44c7f52f50a986f6b5a81371f97a0a", page: () => import("ha://2026.10/entry") },
  { ha: "2026.11", core: "2026.11.3", frontend: "20261028.8", commit: "1ea5f1ab4f487eee3e4042099d3bc8806e0c68fa", page: () => import("ha://2026.11/entry") },
  { ha: "2026.12", core: "2026.12.2", frontend: "20261125.6", commit: "048ba8c7e7369839031161fcb7c42347f867dbe3", page: () => import("ha://2026.12/entry") },
];
/**
 * What this script calls of the page's code, as a module of its own for each release. 2026.10 has no sanitize.ts: its page
 * keeps an entry that isn't a condition.
 */
const ENTRY = `export { ConditionEvaluatorController } from "./src/common/controllers/condition-evaluator-controller";
export { evaluateConditionsLocally } from "./src/common/condition/evaluate-locally";
export { addEntityToCondition, validateConditionalConfig } from "./src/panels/lovelace/common/validate-condition";
`;
const SANITIZE = 'export { dropInvalidConditions } from "./src/common/condition/sanitize";';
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

const GIT_DIR = under(CACHE, "frontend.git");
const git = (...args) => execFileSync("git", ["--git-dir", GIT_DIR, ...args], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"], maxBuffer: 1 << 26 });

/** Fetches the releases' commits that aren't there yet. */
function fetchCommits() {
  execFileSync("git", ["init", "-q", "--bare", GIT_DIR]);
  const have = git("rev-list", "--all").split("\n");
  const missing = RELEASES.filter((r) => !have.includes(r.commit));
  for (const { ha, commit } of missing) {
    git("fetch", "-q", "--depth", "1", "--filter=blob:none", "https://github.com/home-assistant/frontend", `${commit}:refs/heads/ha-${ha}`);
  }
}

// `ha://<release>/<path>`: a file of that release's commit. Everything else it asks for is stood in for or this tool's own.
registerHooks({
  resolve(spec, ctx, next) {
    for (const [name, code] of Object.entries(STUBS)) if (spec.endsWith(name)) return { url: `data:text/javascript,${encodeURIComponent(code)}`, shortCircuit: true };
    if (spec === "date-fns" || spec === "@date-fns/tz") return next(spec, { ...ctx, parentURL: import.meta.url });
    if (spec.startsWith("ha://")) return { url: spec, shortCircuit: true };
    if (spec.startsWith(".") && ctx.parentURL?.startsWith("ha://")) return { url: `${new URL(spec, ctx.parentURL).href}.ts`, shortCircuit: true };
    return next(spec, ctx);
  },
  load(url, ctx, next) {
    if (!url.startsWith("ha://")) return next(url, ctx);
    const { host, pathname } = new URL(url);
    const release = RELEASES.find((r) => r.ha === host);
    const source = pathname === "/entry" ? ENTRY + (host === "2026.10" ? "" : SANITIZE) : git("show", `${release.commit}:${pathname.slice(1)}`);
    return { format: "module-typescript", source, shortCircuit: true };
  },
});

/** The window's media queries, as far as the cases use them. */
globalThis.matchMedia = (query) => ({
  matches: query.split(",").some((q) => [...q.matchAll(/\((min|max)-(width|height):\s*(\d+)px\)/g)]
    .every(([, side, axis, px]) => (side === "min" ? 1 : -1) * ({ width: 1024, height: 600 }[axis] - px) >= 0)),
});

/** How a page breaks on what isn't a condition, or isn't a list of them: `null in …`, `(a mapping).map`, `for (… of a mapping)`. */
const BREAKS = /Cannot use 'in' operator|\.(map|every) is not a function|is not iterable/;
const breaks = (e) => { if (!(e instanceof TypeError && BREAKS.test(e.message))) throw e; };

/** Whether [release]'s page shows each of [asked] (a card's whole `visibility`): once to hear what it asks core, once with core's answers. */
async function answers(release, fx, asked) {
  const { ConditionEvaluatorController, evaluateConditionsLocally, addEntityToCondition, dropInvalidConditions, validateConditionalConfig } = await release.page();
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
      const conditions = dropInvalidConditions ? dropInvalidConditions(visibility) : visibility;
      const context = { entity_id: host };
      controller = new ConditionEvaluatorController({ addController() {}, requestUpdate() {} }, { resubscribeDelay: 0, onResult: (r) => { result = r; } });
      // It subscribes from a timer. 2026.10's breaks there on an entry that isn't a condition, and never hears from core.
      const subscribe = controller._subscribe;
      controller._subscribe = function subscribeOrBreak() { try { subscribe.call(this); } catch (e) { breaks(e); } };
      controller.hostConnected();
      controller.observe(host ? conditions.map((c) => addEntityToCondition(c, host)) : conditions, hass, () => context);
      await new Promise((r) => { setTimeout(r, 0); });
      await new Promise((r) => { setImmediate(r); });
      if (conditions.length === 0) return true;
      return result === "unknown" ? evaluateConditionsLocally(conditions, hass, context) === true : result === "visible";
    } catch (e) {
      breaks(e);
      return null; // the page never puts the card in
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
  const valid = (condition) => {
    try { return validateConditionalConfig([condition]); } catch (e) { breaks(e); return null; }
  };
  return { shown: await all(), valid: fx.cases.map((c) => ("condition" in c ? letter(valid(c.condition)) : "y")) };
}

const letter = (shown) => (shown === null ? "x" : shown ? "y" : "n");
const random = process.argv.includes("--random") ? Number(process.argv[process.argv.indexOf("--random") + 1]) : null;
const fx = readFixture(REL);
if (random !== null) fx.cases = randomConditions(4000, random, Object.keys(fx.states)).map((condition) => ({ condition }));
fetchCommits();
mock.timers.enable({ apis: ["Date"], now: Date.parse(fx.now) });
const asked = fx.cases.flatMap(({ condition, visibility, host }) => (visibility === undefined ? WAYS.map((way) => ({ visibility: way(condition), host })) : [{ visibility, host }]));
const cases = fx.cases.map((c) => ({ ...c, shown: {}, valid: {} }));
for (const release of RELEASES) {
  const { shown, valid } = await answers(release, fx, asked);
  cases.forEach((c, i) => { c.valid[release.ha] = valid[i]; });
  let at = 0;
  for (const c of cases) c.shown[release.ha] = Array.from({ length: c.visibility === undefined ? WAYS.length : 1 }, () => letter(shown[at++])).join("");
}
// Taken in each release unless it says otherwise; one letter when they agree.
for (const c of cases) {
  const each = new Set(Object.values(c.valid));
  if (each.size === 1) [c.valid] = each;
  if (c.valid === "y") delete c.valid;
}
fx.releases = Object.fromEntries(RELEASES.map((r) => [r.ha, `core ${r.core}, frontend ${r.frontend}`]));
const head = { ...fx };
delete head.cases;
const text = `${JSON.stringify(head, null, 1).slice(0, -2)},\n "cases": [\n${cases.map((c) => `  ${JSON.stringify(c)}`).join(",\n")}\n ]\n}\n`;
if (random === null) writeFixture(REL, text, "Home Assistant's own code");
else process.stdout.write(text);
console.error(`${cases.length} conditions, ${asked.length} answers from each of ${RELEASES.length} releases`);
