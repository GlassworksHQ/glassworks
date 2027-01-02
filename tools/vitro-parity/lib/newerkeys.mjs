/**
 * [missing], the keys the pinned frontend doesn't have, against [newer], the English of keys another release has, by
 * release: a later one brought them (newer-en.json), or it's the last one before they went (older-en.json). [missing] left
 * over, and [stale], the entries there the pinned frontend has or nothing uses.
 */
export function newerKeys(newer, keys, missing) {
  const listed = Object.values(newer).flatMap((words) => Object.keys(words));
  return { missing: missing.filter((k) => !listed.includes(k)), stale: listed.filter((k) => !missing.includes(k) || !keys.includes(k)) };
}

/**
 * The entries of [listed] (words by release) that their own release says otherwise, or not at all. [english] gives a
 * release's English by key, or null when its frontend isn't here: [unread] names those releases.
 */
export function otherWords(listed, english) {
  const wrong = [], unread = [];
  for (const [release, words] of Object.entries(listed)) {
    const says = english(release, Object.keys(words));
    if (!says) { unread.push(release); continue; }
    for (const [key, word] of Object.entries(words)) {
      if (says[key] !== word) wrong.push(`${release} ${key}: ${JSON.stringify(word)}, and the release says ${says[key] === undefined ? 'nothing' : JSON.stringify(says[key])}`);
    }
  }
  return { wrong, unread };
}

/**
 * For each supported release in [listed] (release -> `{ missing, present }`, partitioning every key Vitro asks for into
 * what that release lacks vs ships), compares [listed] against [keys] and [english](release, keys) (the release's own
 * English by key, or null when its frontend isn't cached). Returns `{ expected, problems, unread }`.
 *
 * Even when a release's frontend is uncached (such as CI), every key in [keys] must appear in exactly one of `missing`
 * or `present`, and no unused key may remain: adding a key without classifying it fails offline.
 */
export function missingKeys(listed, keys, english) {
  const keySet = new Set(keys);
  const expected = {};
  const problems = [];
  const unread = [];
  for (const release of Object.keys(listed).sort()) {
    const entry = listed[release] && typeof listed[release] === 'object' && !Array.isArray(listed[release])
      ? listed[release]
      : { missing: Array.isArray(listed[release]) ? listed[release] : [], present: [] };
    const committedMissing = Array.isArray(entry.missing) ? entry.missing : [];
    const committedPresent = Array.isArray(entry.present) ? entry.present : [];
    const says = english(release, keys);
    if (!says) {
      unread.push(release);
      for (const [name, list] of [['missing', committedMissing], ['present', committedPresent]]) {
        const sorted = [...new Set(list)].sort();
        if (JSON.stringify(sorted) !== JSON.stringify(list)) problems.push(`${release}.${name}: not sorted and unique`);
      }
      const missSet = new Set(committedMissing);
      const presSet = new Set(committedPresent);
      const overlap = committedMissing.filter((k) => presSet.has(k));
      if (overlap.length) problems.push(`${release}: keys in both missing and present:\n  ${overlap.join('\n  ')}`);
      const stale = [...new Set([...committedMissing, ...committedPresent])].filter((k) => !keySet.has(k)).sort();
      if (stale.length) problems.push(`${release}: keys nothing uses:\n  ${stale.join('\n  ')}`);
      const unclassified = keys.filter((k) => !missSet.has(k) && !presSet.has(k));
      if (unclassified.length) {
        problems.push(
          `${release}: keys not classified in missing-en.json (run GW_VITRO_PARITY_HA=${release} python3 tools/vitro-parity/frontend_pin.py && node tools/vitro-parity/locale-data.mjs --strings):\n  ${unclassified.join('\n  ')}`,
        );
      }
      expected[release] = { missing: committedMissing, present: committedPresent };
      continue;
    }
    const absent = keys.filter((k) => !(k in says)).sort();
    const present = keys.filter((k) => k in says).sort();
    expected[release] = { missing: absent, present };
    for (const [name, committed, actual] of [['missing', committedMissing, absent], ['present', committedPresent, present]]) {
      const was = new Set(committed);
      const now = new Set(actual);
      const lines = [];
      for (const k of actual) if (!was.has(k)) lines.push(`+ ${k}`);
      for (const k of committed) if (!now.has(k)) lines.push(`- ${k}`);
      if (lines.length) problems.push(`${release}.${name} (+ added, - removed):\n  ${lines.join('\n  ')}`);
      else if (JSON.stringify(committed) !== JSON.stringify(actual)) problems.push(`${release}.${name}: not sorted`);
    }
  }
  return { expected, problems, unread };
}
