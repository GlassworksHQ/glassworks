#!/usr/bin/env node
/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// What js-yaml writes for a range of attribute values, for HaYamlTest: Vitro's port (HaYaml.kt) has to write the same.
//     npm pack js-yaml@5.5.0 && tar xzf js-yaml-5.5.0.tgz   (the version in Home Assistant's frontend, its package.json)
//     node tools/vitro-parity/yaml-cases.mjs package/dist/js-yaml.mjs > engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/data/yaml-cases.json
// Touches nothing: no network, no Home Assistant.
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const { dump, YAML11_SCHEMA } = await import(pathToFileURL(path.resolve(process.argv[2])).href);

const words = 'The quick brown fox jumps over the lazy dog and runs along the river until the evening comes, then it goes home. ';
const strings = [
  '', ' ', '  ', 'a', 'a ', ' a', 'on', 'On', 'ON', 'oN', 'off', 'yes', 'No', 'y', 'N', 'true', 'TRUE', 'tRUE', 'null', 'Null', '~', 'nil', '=', '<<', '<', '-', '--', '---', '- a', '-a', '-1', '?', '? a', '?a', ':', ':a', 'a:', 'a: b', 'a:b',
  '::', '#', '#a', 'a#', 'a #b', 'a# b', 'a ##', ',', '[a]', '{a}', 'a, b', 'a]', '&a', '*a', '!a', '|', '>', '%', '@a', '`a', "'", '"', "it's", '"a"', "a 'b' \"c\"", '\\', 'a\\b',
  '0', '1', '-0', '+1', '01', '08', '0o7', '0x1F', '0xZ', '0b1', '1_000', '1:30', '12:30:45', '22:61', '1.5', '1.', '.5', '.', '-.5', '1e3', '1e+3', '1.5e-3', '1.5e3', '1e999', '.inf', '-.INF', '.nan', '-.', '+.', '._', '1,5', '1.2.3', '192.0.2.1', '1 2', '1__0', '_1', '1_', '12:30.5', '1.5_0', '0.1.', '+', '+-1',
  '2026-12-25', '2026-13-25', '2026-02-29', '2024-02-29', '2026-12-25T10:00:00', '2026-12-25T10:00:00+00:00', '2026-12-25 10:00:00 Z', '2026-12-25T10:00:00.123456+01:00', '2026-12-25T24:00:00', '2026-1-5T1:02:03', '2026-12-25T10:00', '26-12-25',
  'light.desk', 'http://192.0.2.1:8123/api/camera_proxy/camera.a?token=abc', '/local/a b.png', 'mdi:lamp', '50%', '20 °C', 'Küche', '日本語', '😀', 'a😀b', '\ud800', 'a\ud800b', '\u00a0', 'a\u00a0b', '\u00ad', '\u200b', '\ufeffa', '\u2028', '\u0085', '\x00', '\x07', '\x1b[0m', '\x7f', 'a\tb', '\ta', 'a\t', '\ufffe', 'a\rb', 'a\r\nb', '\u3000', '\u2003a',
  '\n', '\n\n', 'a\n', 'a\n\n', '\na', '\n\na', 'a\nb', 'a\n\nb', 'a \nb', 'a\n b', ' a\nb', 'a\n\n b\nc', 'a\nb\n', 'a\nb\n\n', 'on\noff', 'a: b\nc: d', '- a\n- b', '\t\n', 'a\n\tb', "it's\nfine", '# a\nb', '\n a',
  words, words.trim(), words.repeat(3).trim(), `${words}\n${words}`, `${words}\n\n${words}\n`, `${words}\n  ${words}`, `  ${words}`, `\n${words}`, 'x'.repeat(81), 'x'.repeat(200), `${'x'.repeat(100)} ${'y'.repeat(100)}`, `${'x'.repeat(79)} y`, `${'x'.repeat(77)} y`, `${'x'.repeat(76)} y`, `${'x'.repeat(75)} yy`, 'word '.repeat(40), 'word  word '.repeat(20), `${'w '.repeat(60)}\tend`, `on ${words}`, `# ${words}`, `${words}: ${words}`, `'${words}'`, `a b\n${words}\nc`, `${words}\n\n\n${words}`,
];
const numbers = [0, 1, -1, 20, 20.5, 0.1, -0.5, 1e21, 1e-7, 1.5e-7, 1.5e300, 123456789012345680000, 1e20, 4294967296, 9007199254740993, 0.30000000000000004, 100, 1e5, 21.0];
const long = Object.fromEntries(Array.from({ length: 4 }, (_, i) => [`k${i}`, words]));
const others = [
  true, false, null, [], {}, [[]], [{}], { a: [] }, { a: {} }, [1, 2, 3], [[1, 2], [3]], [[[1]]], [{ a: 1 }], [{ a: 1, b: 2 }, { a: 3 }], { a: { b: { c: 1 } } }, { a: [1, [2, { b: [3] }]] }, { a: null, b: [null] }, [null, true, 1.5],
  { on: 1, '1': 2, 'a b': 3, 'a: b': 4, '': 5, '#': 6, "it's": 7, 'a\nb': 8, '2026-12-25': 9, null: 10, '10': 11, '02': 12, '-1': 13 }, { [`${'k'.repeat(1025)}`]: 1 }, { [words]: words }, { 'a\nb': { c: 1 }, 'c\nd': [1, 2], 'e\n': [] },
  { a: 'x\n\n' }, { a: 'x\n\n', b: 1 }, ['x\n\n'], [['a\nb', 'c']], { a: { b: { c: { d: { e: words } } } } }, long, [long], { a: ` ${words}\n${words}` }, [' a\nb'], { a: [' a\nb', words] },
  { forecast: [{ datetime: '2026-12-25T11:00:00+00:00', condition: 'sunny', temperature: 21.5, templow: null, wind_bearing: '180', precipitation: 0 }, { datetime: '2026-12-26', condition: 'on' }] },
  { entity_id: 'light.desk', state: 'on', last_changed: '2026-12-25T10:00:00.123Z', last_updated: '2026-12-25T10:00:00.000Z', attributes: { effect_list: null, supported_color_modes: ['color_temp', 'hs'], brightness: 180, rgb_color: [255, 147.5, 41], friendly_name: 'Desk', off_with_transition: false, supported_features: 44 } },
  { entity_id: 'sensor.none', state: 'unknown', attributes: {} },
];
const values = [...strings.map((s) => ({ v: s })), ...strings.map((s) => [s]), ...numbers.map((v) => ({ v })), ...others];
// A map as its pairs: the test's JSON reader doesn't keep the order of keys.
const pairs = (v) => (Array.isArray(v) ? v.map(pairs) : v !== null && typeof v === 'object' ? { map: Object.entries(v).map(([k, x]) => [k, pairs(x)]) } : v);
process.stdout.write('[\n' + values.map((value) => JSON.stringify({ value: pairs(value), dump: dump(value), editor: dump(value, { schema: YAML11_SCHEMA, noRefs: true }) })
  .replace(/[\u007f-\uffff]/g, (c) => `\\u${c.charCodeAt(0).toString(16).padStart(4, '0')}`)).join(',\n') + '\n]\n');
