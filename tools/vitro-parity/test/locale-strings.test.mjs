// locale-data.mjs's key list (#1966): every literal key and every key the code builds (BUILT_KEYS), and a built key
// whose source no longer builds it reported, key by key, so the list follows the code. Reads two Kotlin sources; no
// frontend, no browser.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { BUILT_KEYS } from '../lib/localekeys.mjs';
import { FRAGMENTS, TEST_LANGUAGES, testStrings, usedKeys, within } from '../lib/localestrings.mjs';
import { missingKeys, newerKeys, otherWords } from '../lib/newerkeys.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const JAVA = join(ROOT, 'engines/engine-vitro/src/main/java');
const SOURCES = [...new Set(BUILT_KEYS.map((b) => b.source))];

/** The built keys' real sources, by path, each with [edit] applied to it. */
function sources(edit = (text) => text) {
  return Object.fromEntries(SOURCES.map((s) => [join(JAVA, s), edit(readFileSync(join(JAVA, s), 'utf8'), s)]));
}

test('every built key is used, and current in its source', () => {
  const { keys, stale } = usedKeys(sources());
  for (const { key } of BUILT_KEYS) assert.ok(keys.includes(key), key);
  assert.deepEqual(stale, []);
});

test('a branch gone from its source makes that key stale, and only that key', () => {
  const { stale } = usedKeys(sources((t) => t.replace('"temperature_up"', '"temperature_raise"')));
  assert.equal(stale.length, 1, stale.join('\n'));
  assert.ok(stale[0].startsWith('ui.components.climate-control.temperature_up ('), stale[0]);
  // "lower_temperature_up" and "upper_temperature_up" hold "temperature_up" too: only the quoted literal counts.
  const lights = usedKeys(sources((t) => t.replace('"on" to "off"', 'true to false'))).stale.map((s) => s.split(' ')[0]).sort();
  assert.deepEqual(lights, ['ui.panel.lovelace.strategy.light.on', 'ui.panel.lovelace.strategy.light.turn_off_area']);
});

test('a template gone makes every key it built stale, and a source file gone too', () => {
  const { stale } = usedKeys(sources((t) => t.replace('"ui.components.climate-control." + when', 'climateName(')));
  assert.equal(stale.length, 6, stale.join('\n'));
  const none = usedKeys({}).stale;
  assert.equal(none.length, BUILT_KEYS.length);
  assert.ok(none.every((s) => s.includes('(no dev/glassworks/')), none.join('\n'));
});

test('a key of a later release is listed until the pinned frontend has it', () => {
  const newer = { '2027.1': { 'ui.a.heat': 'Heat', 'ui.a.gas': 'Gas', 'ui.a.gone': 'Gone' } };
  assert.deepEqual(newerKeys(newer, ['ui.a.heat', 'ui.a.gas', 'ui.a.typo'], ['ui.a.heat', 'ui.a.typo']), { missing: ['ui.a.typo'], stale: ['ui.a.gas', 'ui.a.gone'] });
});

test('a key only an older release has is listed while Vitro asks for it, and goes when the pinned frontend has it', () => {
  const older = { '2026.11': { 'ui.a.device': 'Add device', 'ui.a.back': 'Back', 'ui.a.unused': 'Unused' } };
  // `back` is in the pinned frontend again, and nothing asks for `unused`.
  assert.deepEqual(newerKeys(older, ['ui.a.back', 'ui.a.device', 'ui.a.typo'], ['ui.a.device', 'ui.a.typo']), { missing: ['ui.a.typo'], stale: ['ui.a.back', 'ui.a.unused'] });
});

test('an older word is exactly what its own release says', () => {
  const older = { '2026.10': { 'ui.a.gone': 'Gone' }, '2026.11': { 'ui.a.device': 'Add device', 'ui.a.area': 'Add Area', 'ui.a.none': 'None' } };
  const says = { '2026.11': { 'ui.a.device': 'Add device', 'ui.a.area': 'Add area' } };
  assert.deepEqual(otherWords(older, (release) => says[release] ?? null), {
    wrong: ['2026.11 ui.a.area: "Add Area", and the release says "Add area"', '2026.11 ui.a.none: "None", and the release says nothing'],
    unread: ['2026.10'],
  });
});

test('missingKeys checks exact cached partition and rejects unclassified, overlapping, or stale keys when uncached', () => {
  const keys = ['ui.a.kept', 'ui.a.new', 'ui.a.only_old'];
  const says = { '2026.11': { 'ui.a.kept': 'Kept', 'ui.a.only_old': 'Old' } };
  const exact = { '2026.11': { missing: ['ui.a.new'], present: ['ui.a.kept', 'ui.a.only_old'] } };
  assert.deepEqual(missingKeys(exact, keys, (r) => says[r] ?? null), {
    expected: exact,
    problems: [],
    unread: [],
  });
  // Uncached: complete, sorted, disjoint partition passes.
  assert.deepEqual(missingKeys(exact, keys, () => null), {
    expected: exact,
    problems: [],
    unread: ['2026.11'],
  });
  // Uncached: a new key in neither list fails with the exact refresh command; overlap and stale keys also fail.
  const bad = missingKeys(
    { '2026.11': { missing: ['ui.a.kept'], present: ['ui.a.kept', 'ui.a.gone'] } },
    keys,
    () => null,
  );
  assert.deepEqual(bad.unread, ['2026.11']);
  assert.ok(bad.problems.some((p) => p.includes('both missing and present') && p.includes('ui.a.kept')), bad.problems.join('\n'));
  assert.ok(bad.problems.some((p) => p.includes('keys nothing uses') && p.includes('ui.a.gone')), bad.problems.join('\n'));
  assert.ok(
    bad.problems.some((p) => p.includes('GW_VITRO_PARITY_HA=2026.11') && p.includes('ui.a.new') && p.includes('ui.a.only_old')),
    bad.problems.join('\n'),
  );
  // Cached: diffs against the real release frontend.
  const diff = missingKeys({ '2026.11': { missing: ['ui.a.kept'], present: ['ui.a.new', 'ui.a.only_old'] } }, keys, (r) => says[r] ?? null);
  assert.deepEqual(diff.expected, exact);
  assert.equal(diff.problems.length, 2);
  assert.ok(diff.problems[0].includes('+ ui.a.new') && diff.problems[0].includes('- ui.a.kept'), diff.problems[0]);
  assert.ok(diff.problems[1].includes('+ ui.a.kept') && diff.problems[1].includes('- ui.a.new'), diff.problems[1]);
});

test('the keys are sorted and each once', () => {
  const { keys } = usedKeys({ '/a.kt': '"ui.card.lock.lock" "ui.card.lock.lock" "state.default.on"' }, []);
  assert.deepEqual(keys, ['state.default.on', 'ui.card.lock.lock']);
});

test('a file the generator reads or writes stays inside its directory', () => {
  const dir = join(ROOT, 'engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/locale');
  assert.equal(within(dir, 'strings-en.json'), join(dir, 'strings-en.json'));
  for (const bad of ['../strings-en.json', '../../x.json', '/etc/passwd', '', '.']) assert.throws(() => within(dir, bad), bad);
});

test('the generator reads the same fragments in the same order as HaFrontend', () => {
  const frontend = readFileSync(join(JAVA, 'dev/glassworks/engine/vitro/data/HaFrontend.kt'), 'utf8');
  const list = frontend.match(/val FRAGMENTS = listOf\(([^)]*)\)/);
  assert.ok(list, 'expected the Kotlin FRAGMENTS list');
  assert.deepEqual(FRAGMENTS, JSON.parse('[' + list[1] + ']'));
});

test('a host fixture cannot supply a label only found in an unrelated panel fragment', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'vitro-words-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const base = join(dir, 'static/translations');
  for (const part of ['', 'lovelace', 'config', 'history', 'logbook', 'energy', 'map']) {
    mkdirSync(join(base, part), { recursive: true });
    for (const lang of TEST_LANGUAGES) {
      const file = join(base, part, lang + '-' + 'a'.repeat(32) + '.json');
      writeFileSync(file, JSON.stringify({ ui: { common: { cancel: part || 'core' }, panel: { [part]: { title: part } } } }));
    }
  }
  const keys = ['ui.common.cancel', 'ui.panel.history.title', 'ui.panel.logbook.title', 'ui.panel.energy.title', 'ui.panel.map.title'];
  const { files, missing } = testStrings(dir, keys);
  assert.deepEqual(missing, ['ui.panel.map.title']);
  for (const text of Object.values(files)) {
    assert.deepEqual(JSON.parse(text), {
      'ui.common.cancel': 'energy',
      'ui.panel.energy.title': 'energy',
      'ui.panel.history.title': 'history',
      'ui.panel.logbook.title': 'logbook',
    });
  }
});

test('the test strings cover a language with few and many plural forms, so Vitro\'s choice of them is tested (#2971)', () => {
  // German and French have only one and other. HA 20261125.1-.3 lost Russian's and Polish's few and many in every
  // browser (an English-only Intl.PluralRules polyfill); nothing in the tests read them.
  const fewMany = TEST_LANGUAGES.filter((lang) => {
    const categories = new Intl.PluralRules(lang).resolvedOptions().pluralCategories;
    return categories.includes('few') && categories.includes('many');
  });
  assert.ok(fewMany.length, `none of ${TEST_LANGUAGES.join(', ')} has few and many plural forms`);
  const dir = join(ROOT, 'engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/locale');
  for (const lang of fewMany) assert.ok(existsSync(join(dir, `strings-${lang}.json`)), `strings-${lang}.json`);
});
