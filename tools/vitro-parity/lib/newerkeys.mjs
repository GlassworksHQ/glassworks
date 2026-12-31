/**
 * [missing], the keys the pinned frontend doesn't have, against [newer], the English of keys a later release brought, by
 * release (newer-en.json): [missing] left over, and [stale], the entries there the pinned frontend has by now or nothing uses.
 */
export function newerKeys(newer, keys, missing) {
  const listed = Object.values(newer).flatMap((words) => Object.keys(words));
  return { missing: missing.filter((k) => !listed.includes(k)), stale: listed.filter((k) => !missing.includes(k) || !keys.includes(k)) };
}
