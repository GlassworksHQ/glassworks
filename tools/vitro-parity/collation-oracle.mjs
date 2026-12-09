#!/usr/bin/env node
// SPDX-License-Identifier: MIT
/**
 * The order HA's frontend sorts names in for its generated dashboards: `stringCompare` (src/common/string/compare.ts,
 * frontend 20261125.1) is `new Intl.Collator(language, { numeric: true }).compare`, and Array#sort is stable. Node's
 * Intl is the same ICU collation a browser's is. Writes the expected order per language to
 * engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/original-states/collation.json, which
 * HaStringCollationTest compares HaStringCompare with. Made-up names only.
 *
 *   node tools/vitro-parity/collation-oracle.mjs
 */
import { writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const OUT = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'original-states', 'collation.json');

// The order matters where two names collate equal: a stable sort keeps them as given ("Lamp 2" before "Lamp 02").
const NAMES = [
  'Lamp 10', 'Lamp 2', 'Lamp 02', 'lamp 3', 'Lamp 1a', 'Lamp 1 b',
  'Room 9', 'Room 10', 'Room 100', 'Room 010',
  'résumé', 'Resume', 'resume', 'Résumé', 'Élan', 'elan', 'Elan',
  'Ärger', 'Arger', 'Zebra', 'Øl', 'Ol', 'Ångström', 'Angstrom',
  'Œuvre', 'oeuvre', 'Straße', 'Strasse', 'ñandu', 'nandu', 'ozone',
  'a b', 'ab', 'a-b', 'a_b', 'A.b',
  'sensor_2', 'sensor_10', 'Sensor 3',
  'Kitchen', 'kitchen', 'KITCHEN',
  'Room ٣', 'Room 4',
];
const LANGUAGES = ['en', 'de', 'sv', 'fr', 'nl', 'es'];

const sorted = {};
for (const lang of LANGUAGES) {
  const c = new Intl.Collator(lang, { numeric: true });
  sorted[lang] = [...NAMES].sort((a, b) => c.compare(a, b));
}
const out = {
  _comment: "HA's stringCompare order (Intl.Collator(language, { numeric: true }), stable): written by tools/vitro-parity/collation-oracle.mjs.",
  frontend: '20261125.1',
  icu: process.versions.icu,
  names: NAMES,
  sorted,
};
writeFileSync(OUT, JSON.stringify(out, null, 1) + '\n');
console.log(`collation-oracle: ${LANGUAGES.length} languages, ${NAMES.length} names, ICU ${process.versions.icu} -> ${OUT}`);
