// node --test tools/vitro-parity/test/typelists.test.mjs
// HA's lists of card types and row domains against Vitro's (lib/typelists.mjs), on a made-up 2027.1 frontend.
import test from 'node:test';
import assert from 'node:assert/strict';
import { cardTypes, rowDomains, rowTypes, unknownToVitro } from '../lib/typelists.mjs';

const CARDS = (more = '') => `import "../cards/hui-tile-card";
const ALWAYS_LOADED_TYPES = new Set([
  "tile",
  "entities",
]);

const LAZY_LOAD_TYPES = {
  map: () => import("../cards/hui-map-card"),
  "history-graph": () =>
    import("../cards/hui-history-graph-card"),${more}
};
export const x = { other: 1 };
`;
const ROWS = (more = '') => `export const DOMAIN_TO_ELEMENT_TYPE = {
  _domain_not_found: "simple",
  light: "toggle",
  // Temporary.
  weather: "weather",${more}
};
`;
const MANIFEST = { nativeCoreTypes: ['tile', 'entities', 'history-graph'], haOnlyCoreTypes: ['map'], nativeOptions: { defs: { rowConfig: { own: { light: 'toggle', weather: 'weather' } } } } };

test('the lists are read from the source', () => {
  assert.deepEqual(cardTypes(CARDS()), ['entities', 'history-graph', 'map', 'tile']);
  assert.deepEqual(rowDomains(ROWS()), ['light', 'weather']);
  // A longer name that starts the same isn't the list.
  assert.deepEqual(rowDomains(`const DOMAIN_TO_ELEMENT_TYPES_OLD = {\n  fan: "fan",\n};\n${ROWS()}`), ['light', 'weather']);
  assert.deepEqual(rowTypes(ROWS()), { light: 'toggle', weather: 'weather' });
  assert.throws(() => rowDomains('nothing'), /DOMAIN_TO_ELEMENT_TYPE/);
});

test('another way of writing the lists is read or refused, never taken for nothing new', () => {
  assert.deepEqual(rowTypes(ROWS().replaceAll('\n  ', '\n    ').replaceAll('"', "'")), { light: 'toggle', weather: 'weather' });
  assert.deepEqual(cardTypes(CARDS().replaceAll('"', "'")), ['entities', 'history-graph', 'map', 'tile']);
  assert.throws(() => rowDomains('const DOMAIN_TO_ELEMENT_TYPE = {\n  ...ROWS,\n};'), /reads as empty/);
  assert.throws(() => rowTypes('const DOMAIN_TO_ELEMENT_TYPE = {\n  light: "toggle",\n  fan: FAN_ROW,\n};'), /no row type read for fan/);
});

test('what a new frontend adds is named, and nothing else', () => {
  assert.deepEqual(unknownToVitro(CARDS(), ROWS(), MANIFEST), []);
  const found = unknownToVitro(CARDS('\n  "heat-pump": () => import("../cards/hui-heat-pump-card"),'), ROWS('\n  heat_pump: "heat-pump",'), MANIFEST);
  assert.equal(found.length, 2);
  assert.match(found[0], /card type "heat-pump"/);
  assert.match(found[1], /row domain "heat_pump": HA draws it as "heat-pump"/);
  // A domain that gets another row than before.
  assert.match(unknownToVitro(CARDS(), ROWS().replace('"toggle"', '"light"'), MANIFEST)[0], /row domain "light": HA draws it as "light"/);
});
