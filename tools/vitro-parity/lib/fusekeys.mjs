// SPDX-License-Identifier: MIT
// HA's `FuseWeightedKey[]` constants (`entityComboBoxKeys` and the like), read from its TypeScript source as data, for
// the oracles (lib/hasource.mjs haKeys). Touches: nothing; it parses the text it's given.

const KEYS = /export const (\w+): FuseWeightedKey\[\] = \[([\s\S]*?)\];/g;
const KEY = /\{\s*name:\s*"([\w.]+)",\s*weight:\s*(\d+(?:\.\d+)?),?\s*\}/g;

/**
 * The constant [name] in [text]: each entry a `{ name, weight }` literal. Anything else in it (a getter, a spread, a
 * computed weight) is an error, never run; so is a missing constant.
 */
export function parseKeys(text, name) {
  for (const [, found, body] of text.matchAll(KEYS)) {
    if (found !== name) continue;
    const keys = [...body.matchAll(KEY)].map(([, n, w]) => ({ name: n, weight: Number(w) }));
    if (body.replace(KEY, "").replace(/[\s,]/g, "") !== "") throw new Error(`${name} holds more than { name, weight } literals`);
    return keys;
  }
  throw new Error(`${name} not found`);
}
