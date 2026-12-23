#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Runs Home Assistant's own energy functions (src/data/energy.ts and src/common/datetime/calc_date.ts, Apache-2.0, at
// the build frontend_pin.py pins) on Vitro's energy fixtures, and writes what they give next to each fixture as the
// answer Vitro's port must give (`EnergyOracleTest`):
//   - `sums-*.json`: the energy preferences' referenced statistics, `getSummedData`, `computeConsumptionData` and the
//     Home overview energy summary's `formatConsumptionShort(locale, used_total, "kWh")`, the solar consumed gauge, the
//     statistics' growth and the energy distribution card's home ring;
//   - `format-*.json`: `formatConsumptionShort` on its own;
//   - `period-*.json`: the energy collection's day period (`getEnergyLiveDayPeriod`, `getNextEnergyPeriodStart`, …),
//     `getSuggestedPeriod` and `shiftToServerTimeZone`, in a fixture's time zones.
//
// HA's TypeScript is transpiled as it loads (it has `const enum`s, which node's type stripping refuses), with
// `tools/vitro-parity`'s own `typescript`. `date-fns` and `@date-fns/tz` are the versions HA's package.json pins, from
// this tool's package.json. Stood in for: `home-assistant-js-websocket` (the collection's `getCollection` and
// `createStore`, never called here), `memoize-one` (no memo), `@vvo/tzdb` (HA's list of IANA zone names: `Intl`'s
// own), and two that throw if they're reached (`weekstart`, for week ranges; `util/file_download`, the CSV export).
//
// The browser's time zone is the process's: HA reads it once as it loads (`LOCAL_TIME_ZONE`), and plain `Date`s are in
// it. A fixture names its `local_time_zone`, and the oracle runs that fixture in a child with `TZ` set to it.
//
// What it touches: reads HA's source from ~/.cache/glassworks-perf/src (branches.mjs fetch), reads and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/energy/*.json. No network, no Home Assistant.
//
//   node tools/vitro-parity/energy-oracle.mjs          # write each fixture's `expected`
//   node tools/vitro-parity/energy-oracle.mjs --check  # exit 1 when one differs from what HA gives
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { register } from "node:module";
import { fileURLToPath, pathToFileURL } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, "..", "..");
const FIXTURES = path.join(REPO, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/energy");
const PIN = execFileSync("python3", [path.join(HERE, "frontend_pin.py"), "--version"], { encoding: "utf8" }).trim();
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "src");
const SRC = path.join(CACHE, `home-assistant__frontend-${PIN}`);
const NODE_MODULES = pathToFileURL(path.join(HERE, "node_modules") + "/").href;

const check = process.argv.includes("--check");
const one = process.argv.indexOf("--one") >= 0 ? process.argv[process.argv.indexOf("--one") + 1] : undefined;

if (!fs.existsSync(path.join(SRC, ".glassworks-complete"))) {
  console.error(`HA's frontend ${PIN} isn't fetched: node tools/vitro-parity/branches.mjs fetch`);
  process.exit(2);
}
for (const dir of ["src/data/", "src/common/", "src/panels/lovelace/cards/energy/"]) {
  if (!fs.existsSync(path.join(SRC, dir))) execFileSync("git", ["-C", SRC, "sparse-checkout", "add", dir], { stdio: "inherit" });
}

// HA's date functions must be the versions the pinned frontend uses: another release's answer isn't HA's. Its root
// package.json is read from git (the sparse checkout holds only `src/`).
const haPackage = JSON.parse(execFileSync("git", ["-C", SRC, "show", "HEAD:package.json"], { encoding: "utf8" }));
for (const dep of ["date-fns", "@date-fns/tz"]) {
  const want = String(haPackage.dependencies?.[dep] ?? haPackage.devDependencies?.[dep] ?? "").replace(/^[\^~=]/, "");
  const have = JSON.parse(fs.readFileSync(path.join(HERE, "node_modules", dep, "package.json"), "utf8")).version;
  if (want !== have) {
    console.error(`${dep}: HA's frontend ${PIN} pins ${want || "none"}, tools/vitro-parity has ${have}: set it in package.json, npm ci`);
    process.exit(2);
  }
}

// The parent: each fixture in a child whose TZ is the fixture's browser time zone.
if (!one) {
  let differ = 0;
  for (const name of fs.readdirSync(FIXTURES).filter((f) => f.endsWith(".json")).sort()) {
    const fx = JSON.parse(fs.readFileSync(path.join(FIXTURES, name), "utf8"));
    const tz = fx.local_time_zone || "UTC";
    try {
      const out = execFileSync(process.execPath, [fileURLToPath(import.meta.url), "--one", name, ...(check ? ["--check"] : [])],
        { env: { ...process.env, TZ: tz }, encoding: "utf8", stdio: ["ignore", "pipe", "inherit"] });
      process.stdout.write(out);
    } catch (err) {
      if (err.status === 1) differ++;
      else process.exit(err.status || 3);
    }
  }
  process.exit(differ ? 1 : 0);
}

const STUBS = {
  "home-assistant-js-websocket": "export const createStore = () => ({}); export const getCollection = () => ({});",
  "memoize-one": "export default function memoizeOne(fn) { return fn; }",
  "@vvo/tzdb": "export const timeZonesNames = Intl.supportedValuesOf('timeZone');",
  "weekstart": "const no = () => { throw new Error('weekstart is not stood in for'); }; export const getWeekStartByLocale = no; export const getWeekStartByRegion = no; export default { getWeekStartByLocale: no };",
  "util/file_download": "export const fileDownload = () => { throw new Error('fileDownload is not stood in for'); };",
};

register(`data:text/javascript,${encodeURIComponent(`
const STUBS = ${JSON.stringify(STUBS)};
const NM = ${JSON.stringify(NODE_MODULES)};
import fs from "node:fs";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
const ts = createRequire(NM)("typescript");
export async function resolve(spec, ctx, next) {
  for (const [k, v] of Object.entries(STUBS)) {
    if (spec === k || spec.endsWith("/" + k)) return { url: "data:text/javascript," + encodeURIComponent(v), shortCircuit: true };
  }
  if ((spec.startsWith(".") || spec.startsWith("/")) && ctx.parentURL?.startsWith("file:")) {
    const base = new URL(spec, ctx.parentURL);
    for (const ext of ["", ".ts", "/index.ts"]) {
      const u = new URL(base.href + ext);
      if (fs.existsSync(fileURLToPath(u)) && fs.statSync(fileURLToPath(u)).isFile()) return { url: u.href, shortCircuit: true };
    }
  }
  // HA's own packages (date-fns, @date-fns/tz) from this tool's node_modules.
  if (!spec.startsWith(".") && !spec.startsWith("/") && !spec.startsWith("node:") && !spec.startsWith("data:")) {
    return next(spec, { ...ctx, parentURL: NM });
  }
  return next(spec, ctx);
}
export async function load(url, ctx, next) {
  if (url.startsWith("file:") && url.endsWith(".ts")) {
    const out = ts.transpileModule(fs.readFileSync(fileURLToPath(url), "utf8"), {
      fileName: fileURLToPath(url),
      compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022, experimentalDecorators: true, useDefineForClassFields: false },
    });
    return { format: "module", source: out.outputText, shortCircuit: true };
  }
  return next(url, ctx);
}`)}`);

globalThis.customElements = { get: () => undefined, define: () => {}, whenDefined: async () => {} };

const energy = await import(pathToFileURL(path.join(SRC, "src/data/energy.ts")).href);
const { shiftToServerTimeZone } = await import(pathToFileURL(path.join(SRC, "src/common/datetime/calc_date.ts")).href);

const { calculateStatisticsSumGrowth } = await import(pathToFileURL(path.join(SRC, "src/data/recorder.ts")).href);
const { computeEnergyDistributionHomeCircleArcs } = await import(pathToFileURL(path.join(SRC, "src/panels/lovelace/cards/energy/energy-distribution-home-circle.ts")).href);

const file = path.join(FIXTURES, one);
const fx = JSON.parse(fs.readFileSync(file, "utf8"));
const t = (iso) => (iso === undefined || iso === null ? undefined : new Date(iso));
const ms = (d) => (d === undefined ? null : d.getTime());

function sums() {
  const { prefs, info } = fx;
  const data = { prefs, info, stats: fx.stats, statsCompare: fx.stats_compare };
  const { summedData, compareSummedData } = energy.getSummedData(data);
  const { consumption, compareConsumption } = energy.computeConsumptionData(summedData, compareSummedData);
  const bySource = energy.energySourcesByType(prefs);
  return {
    referenced: energy.getReferencedStatisticIds(prefs, info),
    referenced_energy: energy.getReferencedStatisticIds(prefs, info, ["grid", "solar", "home", "battery", "gas", "device"]),
    referenced_water: energy.getReferencedStatisticIds(prefs, info, ["water"]),
    referenced_power: energy.getReferencedStatisticIdsPower(prefs),
    // Each type's sources, by their index in `energy_sources`.
    by_type: Object.fromEntries(Object.entries(bySource).map(([k, v]) => [k, v.map((s) => prefs.energy_sources.indexOf(s))])),
    batteries: prefs.energy_sources.filter((s) => s.type === "battery").map((b) => ({
      directions: energy.isBatteryDirections(b),
      flow: energy.getBatteryFlowStatIds(b) ?? null,
      energy: energy.getBatteryEnergyStatIds(b),
    })),
    summed: summedData,
    compare_summed: compareSummedData ?? null,
    consumption,
    compare_consumption: compareConsumption ?? null,
    formatted: energy.formatConsumptionShort(fx.locale, consumption.total.used_total, "kWh"),
    // The solar consumed gauge, as its card asks for it and as a home without a battery would.
    solar_consumed: energy.calculateSolarConsumedGauge(!!summedData.to_battery || !!summedData.from_battery, summedData) ?? null,
    solar_consumed_no_battery: energy.calculateSolarConsumedGauge(false, summedData) ?? null,
    growth: calculateStatisticsSumGrowth(data.stats, energy.getReferencedStatisticIds(prefs, info)),
    // The energy distribution card's ring round the home, with no carbon signal and with 40% of the grid's from fossil fuel.
    home_circle: [undefined, 0.4].map((share) => {
      const grid = Math.max(consumption.total.used_grid, 0);
      return computeEnergyDistributionHomeCircleArcs({
        usedSolar: consumption.total.used_solar, usedBattery: Math.max(consumption.total.used_battery, 0), usedGrid: grid,
        hasSolar: bySource.solar !== undefined, hasGrid: !!bySource.grid?.some((g) => g.stat_energy_from || g.stat_energy_to),
        highCarbonConsumption: share === undefined ? undefined : grid * share,
      });
    }),
  };
}

function format() {
  return fx.cases.map((c) => energy.formatConsumptionShort(c.locale ?? fx.locale, c.value, c.unit, c.target_unit, c.precision));
}

function period() {
  const config = { time_zone: fx.server_time_zone };
  return fx.cases.map((c) => {
    const locale = { ...fx.locale, time_zone: c.time_zone ?? fx.locale.time_zone };
    const now = t(c.now);
    const rollover = !!c.midnight_rollover;
    const out = {
      first_statistic_at: ms(energy.getEnergyFirstStatisticAt(now, locale, config)),
      fallback_to_yesterday: energy.shouldFallbackEnergyPeriodToYesterday(rollover, now, locale, config),
      next_start: ms(energy.getNextEnergyPeriodStart(rollover, now, locale, config)),
    };
    if (c.current_start !== undefined) {
      const live = energy.getEnergyLiveDayPeriod(rollover, now, locale, config, t(c.current_start));
      out.live_day = { start: ms(live.start), end: ms(live.end) };
      out.next_start_from_period = ms(energy.getNextEnergyPeriodStart(rollover, now, locale, config, t(c.current_start)));
    }
    if (c.range) {
      out.suggested = energy.getSuggestedPeriod(t(c.range.start), t(c.range.end));
      out.suggested_fine = energy.getSuggestedPeriod(t(c.range.start), t(c.range.end), true);
    }
    if (c.shift !== undefined) out.shifted = ms(shiftToServerTimeZone(t(c.shift), locale, config));
    return out;
  });
}

/**
 * The date picker's periods and what they're compared with. `calcDateRange` and `shiftDateRange` are HA's own; what the
 * period selector (`_simpleRange`, `_pickNow`) and `getEnergyData` (`compare`) keep to themselves is written out here as
 * their source has it, on HA's date functions.
 */
async function ranges() {
  const at = (p) => import(pathToFileURL(path.join(SRC, p)).href);
  const { calcDateRange } = await at("src/common/datetime/calc_date_range.ts");
  const { calcDate, calcDateProperty: prop, calcDateDifferenceProperty: diff, shiftDateRange } = await at("src/common/datetime/calc_date.ts");
  const { firstWeekdayIndex } = await at("src/common/datetime/first_weekday.ts");
  const f = await import(pathToFileURL(path.join(HERE, "node_modules/date-fns/index.js")).href);
  const config = { time_zone: fx.server_time_zone };
  const pair = ([start, end]) => ({ start: ms(start), end: ms(end) });
  const RealDate = globalThis.Date;
  return fx.cases.map((c) => {
    const locale = { ...fx.locale, time_zone: c.time_zone ?? fx.locale.time_zone };
    const now = t(c.now);
    // HA reads the clock itself (`new Date()`).
    globalThis.Date = new Proxy(RealDate, { construct: (D, args, target) => Reflect.construct(D, args.length ? args : [now.getTime()], target === globalThis.Date ? D : target) });
    try {
      const l = [locale, config];
      const start = t(c.start), end = t(c.end);
      const kind = () => {
        if (f.differenceInDays(end, start) === 0) return "day";
        if (prop(start, f.isFirstDayOfMonth, ...l) && prop(end, f.isLastDayOfMonth, ...l)) {
          const months = diff(end, start, f.differenceInMonths, ...l);
          if (months === 0) return "month";
          if (months === 2 && start.getMonth() % 3 === 0) return "quarter";
          if (months === 11) return diff(end, start, f.differenceInCalendarYears, ...l) === 0 ? "year" : "12month";
          return "months";
        }
        return "other";
      };
      const today = new Date();
      const pickNow = () => {
        const preset = { month: "this_month", quarter: "this_quarter", year: "this_year", "12month": "now-12m" }[kind()];
        if (preset) return calcDateRange(...l, preset);
        if (kind() === "months") {
          const months = diff(end, start, f.differenceInCalendarMonths, ...l);
          return [calcDate(calcDate(today, f.startOfMonth, ...l), f.subMonths, ...l, months), calcDate(today, f.endOfMonth, ...l)];
        }
        const weekStartsOn = firstWeekdayIndex(locale);
        const weekStart = calcDate(end, f.startOfWeek, ...l, { weekStartsOn }), weekEnd = calcDate(end, f.endOfWeek, ...l, { weekStartsOn });
        if (start.getTime() === weekStart.getTime() && end.getTime() === weekEnd.getTime()) return calcDateRange(...l, "this_week");
        const days = diff(end, start, f.differenceInDays, ...l);
        return [calcDate(calcDate(today, f.subDays, ...l, days), f.startOfDay, ...l, { weekStartsOn }), calcDate(today, f.endOfDay, ...l, { weekStartsOn })];
      };
      const previous = () => [
        prop(start, f.isFirstDayOfMonth, ...l) && prop(end, f.isLastDayOfMonth, ...l)
          ? calcDate(start, f.addMonths, ...l, -diff(end, start, f.differenceInMonths, ...l) - 1)
          : calcDate(start, f.addDays, ...l, (f.differenceInDays(end, start) + 1) * -1),
        f.addMilliseconds(start, -1),
      ];
      const shifted = (forward) => { const r = shiftDateRange(start, end, forward, ...l); return pair([r.start, r.end]); };
      return {
        presets: Object.fromEntries(["today", "yesterday", "this_week", "this_month", "this_quarter", "this_year", "now-7d", "now-30d", "now-365d", "now-12m"]
          .map((key) => [key, pair(calcDateRange(...l, key))])),
        kind: kind(), next: shifted(true), before: shifted(false), now: pair(pickNow()), previous: pair(previous()),
        yoy: pair([calcDate(start, f.addYears, ...l, -1), calcDate(end, f.addYears, ...l, -1)]),
      };
    } finally {
      globalThis.Date = RealDate;
    }
  });
}

const kind = one.split("-")[0];
const expected = kind === "sums" ? sums() : kind === "format" ? format() : kind === "period" ? period() : kind === "ranges" ? await ranges() : null;
if (expected === null) {
  console.error(`${one}: a fixture's name starts with sums-, format-, period- or ranges-`);
  process.exit(3);
}
const json = JSON.parse(JSON.stringify(expected));
if (check) {
  if (JSON.stringify(json) !== JSON.stringify(fx.expected)) {
    console.error(`${one}: HA gives something else`);
    process.exit(1);
  }
  process.exit(0);
}
fx.expected = json;
fx.frontend = PIN;
fs.writeFileSync(file, JSON.stringify(fx, null, 1) + "\n");
console.log(`${one}: written (TZ ${process.env.TZ})`);
