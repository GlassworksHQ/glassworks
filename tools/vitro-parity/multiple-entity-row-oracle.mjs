#!/usr/bin/env node
// SPDX-License-Identifier: MPL-2.0
// Runs multiple-entity-row's own value formatting (`entityStateDisplay`, src/entity.js at the version cards.json pins, MIT) over
// a set of values, formats, units and number formats, and writes what it answers into the fixture Vitro's port must match
// (`MultiEntityRowModelTest`).
//
// What it touches: reads five source files of that tag from GitHub (checked against the hashes below), keeps them in
// memory, and writes engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/rows/multiple-entity-row.json. No Home Assistant.
//
//   node tools/vitro-parity/multiple-entity-row-oracle.mjs          # write the fixture
//   node tools/vitro-parity/multiple-entity-row-oracle.mjs --check  # exit 1 when it differs
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = 'v4.13.1';
const FILES = {
  'entity.js': '9dbf4610350e855b6e2231767b0446d179ed9a870cbd11ce0548a71400f2eb05',
  'util.js': '32124dc67d56305475429a86485aa7a99c012c5d0b1051b4b63add68825d3f56',
  'lib/constants.js': '13c8db24be426a0f6686c7a6831075dd89b756adf94de79bc4ac8c3fd6877d36',
  'lib/format_number.js': '086adce7e4e2579e2562e2e3dbb87c1855ddbdbaf79e4dd4327e7335209930f7',
  'lib/seconds_to_duration.js': '74b7f743f937bb3eeef3db9221b8c670fba456c96cdbf6da5ad241ead263bb50',
};
const here = dirname(fileURLToPath(import.meta.url));
const FIXTURE = resolve(here, '../../engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/rows/multiple-entity-row.json');

// The files stay in memory: each one checked, then loaded from there under a scheme of its own.
const sources = new Map();
for (const [file, sha256] of Object.entries(FILES)) {
  const r = await fetch(`https://raw.githubusercontent.com/benct/lovelace-multiple-entity-row/${TAG}/src/${file}`);
  if (!r.ok) throw new Error(`${file}: ${r.status}`);
  const bytes = Buffer.from(await r.arrayBuffer());
  const got = createHash('sha256').update(bytes).digest('hex');
  if (got !== sha256) throw new Error(`${file} isn't the pinned one (sha256 ${got})`);
  sources.set(`mer-src:${file}`, bytes.toString('utf8'));
}
// The templates' module (TypeScript, with lit) is needed for one test of a string.
sources.set('mer-src:templates.js', 'export const hasTemplate = () => false');

// Its imports have no extension.
registerHooks({
  resolve(spec, ctx, next) {
    if (sources.has(spec)) return { url: spec, shortCircuit: true };
    if (!ctx.parentURL?.startsWith('mer-src:')) return next(spec, ctx);
    const from = new URL(ctx.parentURL.slice('mer-src:'.length), 'file:///');
    const url = `mer-src:${new URL(spec, from).pathname.slice(1).replace(/(\.js)?$/, '.js')}`;
    if (!sources.has(url)) throw new Error(`${ctx.parentURL} imports ${spec}, which isn't in FILES`);
    return { url, shortCircuit: true };
  },
  load(url, ctx, next) {
    return sources.has(url) ? { format: 'module', source: sources.get(url), shortCircuit: true } : next(url, ctx);
  },
});
const { entityStateDisplay } = await import('mer-src:entity.js');

// What Home Assistant formats itself isn't the card's: those answers are left out.
const HA = Symbol('ha');
const hass = (locale) => {
  const mark = () => { throw HA; };
  return { locale, entities: { 'sensor.precise': { display_precision: 1 } }, formatEntityState: mark, formatEntityAttributeValue: mark };
};
const VALUES = ['0', '1', '-1', '21.456', '1500', '-2500000.5', '0.25', '1234567.891', '0.005', '1e3', '70', '255', '59.6', '3661', '86399.9', 'on', 'open wide', 'standby', '', ' ',
  0, 1, -3.14159, 21.5, 1234.5678, 127, 0.1 + 0.2, 45296, 2.5, true, null, undefined];
const FORMATS = [undefined, 'precision0', 'precision1', 'precision2', 'precision3', 'precision', 'kilo', 'kilo1', 'mega', 'mega3', 'milli', 'milli0', 'brightness', 'percent', 'invert', 'position',
  'celsius_to_fahrenheit', 'fahrenheit_to_celsius', 'kilo,precision1', 'invert, precision2', 'precision1,percent', 'position,invert', 'duration', 'duration-m', 'duration-h', 'upper', 'lower', 'capitalize', 'title', 'sideways', 'kilometers'];
const UNITS = [undefined, 'kW', '%', '', false];
const rows = [];
for (const number_format of ['language', 'comma_decimal', 'decimal_comma', 'space_comma', 'none']) {
  for (const value of VALUES) for (const format of FORMATS) for (const unit of UNITS) {
    // A format takes a unit in one way only: all of them for the first two.
    if (![undefined, 'precision1', 'duration'].includes(format) && unit !== undefined && !(unit === 'kW' && ['kilo', 'percent', 'upper', 'sideways'].includes(format))) continue;
    // Everything in English's format, and enough of the others to see where they come in.
    if (number_format !== 'language' && (unit === false || unit === '' || !['1234567.891', '-2500000.5', 1234.5678, '21.456', -3.14159].includes(value))) continue;
    for (const attribute of typeof value === 'string' ? [undefined, 'v'] : ['v']) {
      const s = { entity_id: 'sensor.precise', state: attribute ? 'x' : value, attributes: { unit_of_measurement: 'W', ...(attribute && value !== undefined ? { v: value } : {}) } };
      try {
        const out = entityStateDisplay(hass({ language: 'en', number_format }), s, { ...(attribute ? { attribute } : {}), ...(format ? { format } : {}), ...(unit !== undefined ? { unit } : {}) });
        rows.push([number_format, value === undefined ? { none: true } : value, attribute ? 1 : 0, format ?? null, unit === undefined ? { none: true } : unit, String(out)]);
      } catch (e) {
        if (e !== HA) throw e;
      }
    }
  }
}
const text = `${JSON.stringify({ card: `multiple-entity-row ${TAG}`, columns: ['number_format', 'value', 'attribute', 'format', 'unit', 'shown'], rows }).replaceAll('],[', '],\n[')}\n`;
if (process.argv.includes('--check')) {
  if (!existsSync(FIXTURE) || readFileSync(FIXTURE, 'utf8') !== text) { console.error(`${FIXTURE} isn't what the card answers: run this without --check`); process.exit(1); }
} else {
  mkdirSync(dirname(FIXTURE), { recursive: true });
  writeFileSync(FIXTURE, text);
}
console.log(`${rows.length} values`);
