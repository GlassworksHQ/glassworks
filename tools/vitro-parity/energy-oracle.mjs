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
//     `getSuggestedPeriod` and `shiftToServerTimeZone`, in a fixture's time zones;
//   - `graph-*.json`: what each of HA's energy charts draws of a home's statistics: its series, their colors and bars with
//     the ends they round off, the legend and the totals;
//   - `sankey-*.json`: what HA's flow cards make of a home, its nodes and links, and where HA's layout of
//     them puts each in a box;
//   - `badges-*.json`: what HA's energy badges say of several homes: their label and their number.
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
for (const dir of ["src/data/", "src/common/", "src/components/chart/", "src/panels/lovelace/cards/energy/", "src/panels/lovelace/badges/energy/"]) {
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
  // The labels' decimals come from ECharts' own number functions, which the chart's test covers.
  "chart/y-axis-fraction-digits": "export const computeYAxisFractionDigits = () => 1; export const createYAxisPrecisionBounds = () => ({});",
  "echarts/echarts": "export class LinearGradient { constructor(...at) { this.at = at; } }",
  // The fixtures' colors are six hex digits, which these leave as they are.
  "culori": "const no = () => { throw new Error('culori is not stood in for'); }; export const parse = (c) => (/^#[0-9a-f]{6}$/i.test(c) ? c : no()); export const formatHex = (c) => c.toLowerCase(); export const wcagLuminance = no; export const wcagContrast = no; export const oklch = no;",
  "color-name": "export default {};",
  "sankey/install": "export default {};",
  "fit-label-font-size": "export const fitLabelFontSize = () => { throw new Error('fitLabelFontSize is not stood in for'); };",
  // The box a chart is laid out in, given by the fixture.
  "echarts/lib/util/layout": "export const createBoxLayoutReference = (series) => ({ refContainer: series.box });",
  "lit": "export const html = (_, ...values) => { globalThis.__vitroHtml?.(values); return null; }; export const css = () => null; export const nothing = null; export class LitElement {} export class ReactiveElement {}",
};

register(`data:text/javascript,${encodeURIComponent(`
const STUBS = ${JSON.stringify(STUBS)};
const NM = ${JSON.stringify(NODE_MODULES)};
const SRC = ${JSON.stringify(pathToFileURL(SRC + "/").href)};
import fs from "node:fs";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
const ts = createRequire(NM)("typescript");
const UI = /^echarts|^lit\\/|^@lit|^@mdi|data\\/context|decorators|components\\/ha-|collection-controller|tooltip-formatter|chart\\/ha-(?!sankey)|mixins|util\\/|resources\\/(?!echarts\\/)|types$/;
export async function resolve(spec, ctx, next) {
  // An ha-src: import is a file of the pinned source, never one outside it.
  if (spec.startsWith("ha-src:")) {
    const file = new URL(spec.slice(7), SRC).href;
    if (!file.startsWith(SRC)) throw new Error(spec + " is outside Home Assistant's source");
    return { url: file, shortCircuit: true };
  }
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
    const text = fs.readFileSync(fileURLToPath(url), "utf8");
    const out = ts.transpileModule(text, {
      fileName: fileURLToPath(url),
      compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022, experimentalDecorators: true, useDefineForClassFields: false },
    });
    // A card's own file is run for what it works out, never drawn: what it draws with stands in as one empty function.
    const card = /\\/cards\\/(energy|water-gas)\\/|\\/badges\\/energy\\/|\\/ha-sankey-chart/.test(url);
    const source = !card ? out.outputText : out.outputText
      .replace(/^import (?:type )?\\{([^}]*)\\} from "([^"]*)";/gm, (whole, names, from) => UI.test(from)
        ? "const {" + names.replace(/ as /g, ": ") + "} = globalThis.__vitroUi;" : whole)
      .replace(/^import "[^"]*";/gm, "");
    return { format: "module", source, shortCircuit: true };
  }
  return next(url, ctx);
}`)}`);

// `@decorator(…)` and `new Controller(…)` alike: called, it gives a function that does nothing. A mixin gives its class back,
// and `@customElement(…)` keeps the ones that HA doesn't export.
globalThis.__vitroCards = {};
globalThis.__vitroUi = new Proxy({}, { get: (_, name) => function stub(what) {
  if (name === "customElement") return (Card) => { globalThis.__vitroCards[what] = Card; };
  return typeof what === "function" ? what : () => undefined;
} });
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

/** HA's energy charts on the fixture's data: each card's own code, given its words, names, theme and forecasts. */
async function graph() {
  const at = (p) => import(pathToFileURL(path.join(SRC, "src/panels/lovelace/cards/energy", p)).href);
  const { generateEnergySolarGraphData } = await at("energy-solar-graph-data.ts");
  const { generateEnergyGasGraphData } = await at("energy-gas-graph-data.ts");
  const { generateEnergyDevicesDetailGraphData } = await at("energy-devices-detail-graph-data.ts");
  const { generatePowerSourcesGraphData } = await at("power-sources-graph-data.ts");
  const { HuiEnergyUsageGraphCard } = await at("hui-energy-usage-graph-card.ts");
  const { HuiEnergyWaterGraphCard } = await at("hui-energy-water-graph-card.ts");
  const { HuiEnergyDevicesGraphCard } = await at("hui-energy-devices-graph-card.ts");
  const { getCommonOptions } = await at("common/energy-chart-options.ts");
  const { endOfDay } = await import(pathToFileURL(path.join(HERE, "node_modules/date-fns/index.js")).href);
  const now = t(fx.now);
  const energyData = {
    prefs: fx.prefs, info: fx.info, start: t(fx.start), end: t(fx.end), startCompare: t(fx.start_compare), endCompare: t(fx.end_compare),
    stats: fx.stats, statsCompare: fx.stats_compare, statsMetadata: fx.metadata, gasUnit: fx.gas_unit, waterUnit: fx.water_unit,
  };
  const words = "ui.panel.lovelace.cards.energy.";
  const localize = (key, args) => key.replace(words, "") + (args ? JSON.stringify(args) : "");
  const states = fx.states;
  // An entity's whole name (device and entity, as by default), or its device's alone.
  const formatEntityName = (s, type) => (type.some((part) => part.type === "entity") ? s.name : s.device ?? "");
  const computedStyles = { getPropertyValue: (name) => fx.theme[name] ?? "" };
  globalThis.getComputedStyle = () => computedStyles;
  const locale = fx.locale;
  // HA says which devices are past `max_devices` on the console.
  console.warn = () => {};
  const RealDate = globalThis.Date;
  globalThis.Date = new Proxy(RealDate, { construct: (D, args, target) => Reflect.construct(D, args.length ? args : [now.getTime()], target === globalThis.Date ? D : target),
    get: (D, k) => (k === "now" ? () => now.getTime() : D[k]) });
  const point = (p) => {
    const value = p?.value ?? p;
    const s = p?.itemStyle ?? {};
    return [value[0], value[1], value[2] ?? null, s.borderWidth === 0 ? "flat" : s.borderRadius ? (s.borderRadius[0] ? "top" : "bottom") : ""];
  };
  const series = (all) => all.map((d) => ({
    id: d.id, name: d.name ?? "", stack: d.stack ?? "", type: d.type, color: d.itemStyle?.borderColor ?? d.color ?? d.lineStyle?.color ?? null, z: d.z ?? null, data: d.data.map(point),
  }));
  const legend = (all) => (all ?? []).map((l) => ({ id: l.id, secondary: l.secondaryIds ?? [], name: l.name, value: l.value ?? null, opens: l.noLabelClick === undefined ? null : !l.noLabelClick }));
  const card = (Card, config) => Object.assign(new Card(), {
    isConnected: true, _config: config, _i18n: { localize, locale }, _states: states, _formatters: { formatEntityName }, _ui: { themes: { darkMode: fx.dark } },
    _hassConfig: { location_name: "Home" }, _hiddenStats: [], updateComplete: Promise.resolve(), _data: energyData,
  });
  try {
    const out = {};
    for (const combine of [false, true]) {
      const params = { localize, states, formatEntityName, darkMode: fx.dark, energyData, computedStyles, now: endOfDay(now) };
      const solar = generateEnergySolarGraphData({ ...params, forecasts: fx.forecasts, combineSources: combine });
      const gas = generateEnergyGasGraphData({ ...params, combinedName: combine ? localize(words + "energy_distribution.gas") : undefined });
      const water = card(HuiEnergyWaterGraphCard, { combine_sources: combine });
      water._getStatistics(energyData);
      const usage = card(HuiEnergyUsageGraphCard, { combine_sources: combine });
      usage._getStatistics(energyData);
      const power = generatePowerSourcesGraphData({ ...params, formatPower: (w) => energy.formatPowerShort(locale, w), start: energyData.start, end: energyData.end ?? endOfDay(now), now: now.getTime(), combineSources: combine });
      out[combine ? "combined" : "apart"] = {
        solar: { series: series(solar.chartData), total: solar.total }, gas: { series: series(gas.chartData), total: gas.total },
        water: { series: series(water._chartData), total: water._total },
        usage: { series: series(usage._chartData), legend: legend(usage._legendData), total: usage._total ?? null, cost: usage._totalCost ?? null },
        power: { series: series(power.chartData), legend: legend(power.legendData) },
      };
    }
    const detail = (config) => {
      const d = generateEnergyDevicesDetailGraphData({ localize, locale, states, formatEntityName, darkMode: fx.dark, energyData, config, computedStyles, now: endOfDay(now), untrackedOrder: 0 });
      return { series: series(d.chartData), legend: legend(d.legendData) };
    };
    out.detail = detail({});
    out.detail_two = detail({ max_devices: 2 });
    const devices = async (config, type) => {
      const c = card(HuiEnergyDevicesGraphCard, config);
      c._chartType = type;
      await c._getStatistics(energyData);
      const slices = c._chartData[0].data;
      const other = type === "pie" ? c._chartData[c._chartData.length - 1].data[0] : null;
      return {
        slices: slices.map((d, i) => ({ id: d.id, name: type === "pie" && d.id === "untracked" ? d.name : c._getDeviceName(d.name), value: d.value[0], color: d.itemStyle.borderColor, compared: fx.stats_compare ? c._chartData[1].data[i]?.value[0] ?? null : null })),
        legend: c._legendData.map((l) => ({ id: l.id, name: l.name, value: l.value, opens: !l.noLabelClick })), total: other,
      };
    };
    // The fine axis is the power card's, which never hands on the period it's compared with.
    const axis = (fine) => {
      const { xAxis: x } = getCommonOptions(energyData.start, energyData.end ?? endOfDay(now), locale, {}, "kWh", ...(fine ? [undefined, undefined] : [energyData.startCompare, energyData.endCompare]), undefined, fine);
      return { min: x.min.getTime(), max: x.max.getTime(), splits: x.splitNumber ?? null };
    };
    out.axis = axis(false);
    out.axis_fine = axis(true);
    out.devices = await devices({}, "bar");
    out.devices_apart = await devices({ hide_compound_stats: true, max_devices: 2 }, "bar");
    out.devices_pie = await devices({}, "pie");
    return out;
  } finally {
    globalThis.Date = RealDate;
  }
}

/** HA's flow cards on the fixture's home, each way its configs ask for, and HA's layout of them in the fixture's boxes. */
async function sankey() {
  const at = (p) => import(pathToFileURL(path.join(SRC, "src", p)).href);
  await at("panels/lovelace/cards/energy/hui-energy-sankey-card.ts");
  await at("panels/lovelace/cards/energy/hui-power-sankey-card.ts");
  await at("panels/lovelace/cards/water-gas/hui-water-gas-sankey-card.ts");
  await at("panels/lovelace/cards/water-gas/hui-water-gas-flow-sankey-card.ts");
  const { HaSankeyChart } = await at("components/chart/ha-sankey-chart.ts");
  const { default: layout } = await at("resources/echarts/components/sankey/sankey-layout.ts");
  const words = "ui.panel.lovelace.cards.energy.";
  const localize = (key, args) => key.replace(words, "") + (args ? JSON.stringify(args) : "");
  globalThis.getComputedStyle = () => ({ getPropertyValue: (name) => fx.theme[name] ?? "" });
  // An entity's friendly name, its whole name (device and entity) or its device's alone.
  const formatEntityName = (s, type) => (!type ? s.attributes.friendly_name ?? "" : type.some((part) => part.type === "entity") ? s.name : s.device ?? "");
  const place = (data, vertical, [width, height]) => {
    const chart = Object.assign(new HaSankeyChart(), { data, vertical });
    const option = chart._computeData(data, width);
    const hostGraph = { data: { getRawDataItem: (i) => option.nodes[i] }, edgeData: { getRawDataItem: (i) => option.links[i] } };
    const thing = (more) => { const own = {}; return { hostGraph, getLayout: () => own, setLayout: (l) => Object.assign(own, l), ...more }; };
    const nodes = option.nodes.map((n, dataIndex) => thing({ id: n.id, dataIndex, inEdges: [], outEdges: [] }));
    const edges = option.links.map((l, dataIndex) => {
      const edge = thing({ dataIndex, node1: nodes.find((n) => n.id === l.source), node2: nodes.find((n) => n.id === l.target) });
      edge.node1.outEdges.push(edge);
      edge.node2.inEdges.push(edge);
      return edge;
    });
    // What ECharts' own layout, which runs before HA's, leaves for it (`computeNodeValues`, `computeNodeBreadths`).
    const sum = (all) => all.reduce((total, e) => total + option.links[e.dataIndex].value, 0);
    nodes.forEach((n) => n.setLayout({ value: Math.max(sum(n.outEdges), sum(n.inEdges), option.nodes[n.dataIndex].value), depth: option.nodes[n.dataIndex].depth }));
    const series = { box: { width, height }, get: (key) => (key === "nodeAlign" ? "justify" : option[key]), getGraph: () => ({ nodes, edges }) };
    layout({ eachSeriesByType: (_, run) => run(series) }, undefined);
    const by = (key) => (a, b) => (key(a) < key(b) ? -1 : key(a) > key(b) ? 1 : 0);
    return {
      boxes: nodes.map((n) => { const l = n.getLayout(); return [n.id, l.x, l.y, l.dx, l.dy]; }).sort(by((b) => b[0])),
      bands: edges.map((e) => { const l = e.getLayout(); return [`${e.node1.id} > ${e.node2.id}`, vertical ? l.dx : l.dy, l.x, l.y, ...l.targets.flatMap((p) => [p.x, p.y, p.type === "line" ? 0 : 1])]; }).sort(by((b) => b[0])),
    };
  };
  const draw = (Card, config) => {
    let data = null;
    globalThis.__vitroHtml = (values) => { data = values.find((v) => v?.nodes) ?? data; };
    Object.assign(new Card(), {
      _config: { group_by_floor: true, group_by_area: true, ...config }, _i18n: { localize, locale: fx.locale }, _states: fx.states, _registries: fx.registries, _darkMode: fx.dark,
      _formatEntityName: formatEntityName, _hassConfig: { location_name: "Home" },
      _data: { prefs: fx.prefs, stats: fx.stats, statsMetadata: fx.metadata },
    }).render();
    if (!data) return null;
    return {
      nodes: data.nodes.map((n) => ({ id: n.id, label: n.label, value: n.value, color: n.color, index: n.index, opens: n.entityId ?? null, group: n.group ?? null })),
      links: data.links.map((l) => [l.source, l.target, l.value ?? null]),
      wide: place(data, false, fx.boxes[0]), tall: place(data, true, fx.boxes[1]),
    };
  };
  // A home's fixture has its energy and power, or its water and gas (`meters`).
  const kinds = fx.meters ? ["water", "gas", "water-flow", "gas-flow"] : ["energy", "power"];
  return fx.configs.map((config) => Object.fromEntries(kinds.map((kind) => [kind, draw(globalThis.__vitroCards[`hui-${kind}-sankey-card`], config)])));
}

/** HA's energy badges on each of the fixture's homes. */
async function badges() {
  await import("ha-src:src/panels/lovelace/badges/energy/hui-power-total-badge.ts");
  await import("ha-src:src/panels/lovelace/badges/energy/hui-gas-total-badge.ts");
  await import("ha-src:src/panels/lovelace/badges/energy/hui-water-total-badge.ts");
  const localize = (key) => key.replace("ui.panel.lovelace.cards.energy.", "");
  const out = [];
  for (const home of fx.homes) {
    const says = {};
    for (const what of ["power", "gas", "water"]) {
      let values = null;
      globalThis.__vitroHtml = (v) => { values = v; };
      Object.assign(new globalThis.__vitroCards[`hui-${what}-total-badge`](), {
        _config: home.config ?? {}, _i18n: { localize, locale: { ...fx.locale, ...home.locale } }, _states: home.states, _data: { prefs: home.prefs },
      }).render();
      says[what] = [values[0], values[values.length - 1]];
    }
    out.push(says);
  }
  return out;
}

const kind = one.split("-")[0];
const expected = kind === "sums" ? sums() : kind === "format" ? format() : kind === "period" ? period() : kind === "ranges" ? await ranges() : kind === "graph" ? await graph() : kind === "sankey" ? await sankey() : kind === "badges" ? await badges() : null;
if (expected === null) {
  console.error(`${one}: a fixture's name starts with sums-, format-, period-, ranges-, graph-, sankey- or badges-`);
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
// A chart's fixture has thousands of rows: an object of values, or a list of them, on a line of its own.
const text = (v, at = "") => {
  const flat = (o) => o === null || typeof o !== "object" || Object.values(o).every((x) => x === null || typeof x !== "object");
  if (flat(v)) return JSON.stringify(v);
  const list = Array.isArray(v);
  const lines = Object.entries(v).map(([k, x]) => `${at} ${list ? "" : JSON.stringify(k) + ": "}${text(x, at + " ")}`);
  return `${list ? "[" : "{"}\n${lines.join(",\n")}\n${at}${list ? "]" : "}"}`;
};
fs.writeFileSync(file, (kind === "graph" || kind === "sankey" ? text(fx) : JSON.stringify(fx, null, 1)) + "\n");
console.log(`${one}: written (TZ ${process.env.TZ})`);
