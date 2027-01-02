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
 * For each supported release in [listed] (release -> sorted array of Vitro keys that release lacks), compares [listed]
 * against [keys] (every key Vitro asks for) and [english](release, keys) (the release's own English by key, or null
 * when its frontend isn't in the cache). Returns `{ expected, problems, unread }`.
 */
export function missingKeys(listed, keys, english) {
  const keySet = new Set(keys);
  const expected = {};
  const problems = [];
  const unread = [];
  for (const release of Object.keys(listed).sort()) {
    const committed = listed[release];
    const says = english(release, keys);
    if (!says) {
      unread.push(release);
      const stale = committed.filter((k) => !keySet.has(k));
      if (stale.length) problems.push(`${release}: keys nothing uses:\n  ${stale.join('\n  ')}`);
      const sorted = [...new Set(committed)].sort();
      if (JSON.stringify(sorted) !== JSON.stringify(committed)) problems.push(`${release}: not sorted and unique`);
      expected[release] = committed;
      continue;
    }
    const absent = keys.filter((k) => !(k in says)).sort();
    expected[release] = absent;
    const was = new Set(committed);
    const now = new Set(absent);
    const lines = [];
    for (const k of absent) if (!was.has(k)) lines.push(`+ ${k}`);
    for (const k of committed) if (!now.has(k)) lines.push(`- ${k}`);
    if (lines.length) problems.push(`${release} (+ added, - removed):\n  ${lines.join('\n  ')}`);
    else if (JSON.stringify(committed) !== JSON.stringify(absent)) problems.push(`${release}: not sorted`);
  }
  return { expected, problems, unread };
}
