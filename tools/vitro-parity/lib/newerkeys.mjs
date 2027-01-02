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
