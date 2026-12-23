#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Asks Apache ECharts 6.1.0, the version HA's frontend 20261125.5 pins, for the ticks of time axes, and writes them as the
// answer Vitro's port must give (`TimeAxis.kt`, `TimeAxisOracleTest`): hourly axes across both nights the clocks change,
// then axes of any length from anywhere, in six time zones.
//
// ECharts isn't a dependency of this folder (nothing else needs it), so install it for the run, without saving it. From the
// repository's root:
//   npm install --prefix tools/vitro --no-save echarts@6.1.0
//   F=engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/charts/time-axis.json
//   node tools/vitro/time-axis-oracle.mjs > $F               # write the committed axes
//   node tools/vitro/time-axis-oracle.mjs --check < $F       # exit 1 when ECharts gives something else
//   node tools/vitro/time-axis-oracle.mjs --axes 10000 > $F  # many more random ones, for one run of the test: don't commit them
//
// It writes the axes to stdout and what it did to stderr. No files, no network.
import { readFileSync } from 'node:fs';
import { init, version } from 'echarts';

const HOUR = 3600000;
const DAY = 24 * HOUR;
/** Each zone with the days its clocks change in 2026, [month, day]; the zones without any take another zone's. */
const ZONES = {
  'Europe/Amsterdam': [[2, 29], [9, 25]],
  'America/New_York': [[2, 8], [10, 1]],
  'America/Chicago': [[2, 8], [10, 1]],
  'Europe/Berlin': [[2, 29], [9, 25]],
  'Asia/Kolkata': [[2, 29], [9, 25]],
  UTC: [[2, 8], [10, 1]],
};
const SPANS = [1 / 60, 1 / 12, 0.25, 0.5, 1, 2, 3, 3.4, 3.6, 3.8, 4, 4.1, 5, 6, 8, 10, 12, 18, 24, 36, 48, 49, 60, 72, 96, 120, 168, 240, 336, 720, 744, 1440, 2400, 4320, 8760, 17520, 43800];

const arg = process.argv.indexOf('--axes');
const random = arg > 0 ? Number(process.argv[arg + 1]) : 240;
if (version !== '6.1.0') throw new Error(`ECharts ${version}, not 6.1.0`);

let seed = 77;
const next = () => (seed = (seed * 1103515245 + 12345) % 2147483648) / 2147483648;
const whole = (a, b) => a + Math.floor(next() * (b - a + 1));
const pick = (list) => list[whole(0, list.length - 1)];

const chart = init(null, null, { renderer: 'svg', ssr: true, width: 500, height: 260 });
/** An axis' ticks: ms after its start, and its level, -1 for an end that isn't on a nice time. `ha-chart-base` picks `minInterval`. */
function axis(start, end, splitNumber = 6) {
  const days = Math.floor((end - start) / 60000) / 1440;
  const minInterval = days >= 89 ? 28 * DAY : days > 2 ? DAY : undefined;
  chart.setOption({ xAxis: { type: 'time', min: start, max: end, minInterval, splitNumber }, yAxis: {}, series: [{ type: 'line', data: [[start, 1], [end, 2]] }] }, true);
  const ticks = chart.getModel().getComponent('xAxis').axis.scale.getTicks();
  return { start, end, split: splitNumber, min: minInterval ?? 0, ticks: ticks.map((t) => [t.value - start, t.notNice ? -1 : t.time.level]) };
}

const zones = {};
for (const [zone, changes] of Object.entries(ZONES)) {
  process.env.TZ = zone;
  const axes = [];
  for (const [month, day] of changes) {
    for (const hours of [3, 4, 5, 6, 12, 24]) {
      // Over the night's change, from midnight, on the hour before, and in the middle of an hour.
      for (const start of [new Date(2026, month, day), new Date(2026, month, day - 1, 23), new Date(2026, month, day, 0, 25, 7)]) axes.push(axis(+start, +start + hours * HOUR));
    }
  }
  for (let i = 0; i < random / Object.keys(ZONES).length; i++) {
    const [month, day] = next() < 0.4 ? pick(changes) : [whole(0, 11), whole(1, 28)];
    const start = +(next() < 0.4 ? new Date(2026, month, day) : new Date(2026, month, day, whole(0, 23), whole(0, 59), whole(0, 59)));
    const span = pick(SPANS) * HOUR * (next() < 0.8 ? 1 : 1 + next() * 0.3);
    axes.push(axis(start, Math.round(start + span) - (next() < 0.3 ? 1 : 0), next() < 0.85 ? 6 : whole(2, 12)));
  }
  zones[zone] = axes;
}
const text = `{\n${Object.entries(zones).map(([zone, axes]) => ` ${JSON.stringify(zone)}: [\n${axes.map((a) => `  ${JSON.stringify(a)}`).join(',\n')}\n ]`).join(',\n')}\n}\n`;
const count = Object.values(zones).flat().length;
const check = process.argv.includes('--check');
if (check && readFileSync(0, 'utf8') !== text) {
  console.error('charts/time-axis.json is not what ECharts gives: run time-axis-oracle.mjs');
  process.exit(1);
}
console.error(`${count} axes ${check ? 'match' : 'from'} ECharts ${version}`);
if (check) process.exit(0);
// The chart keeps the process alive; what's written has to be out first.
process.stdout.write(text, () => process.exit(0));
