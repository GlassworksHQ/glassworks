/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

function vitroSeedStorage(store, origin, seed) {
  if (!seed || typeof seed !== 'object') return 0;
  const BASE = '__vitro_ha_storage';
  const own = (o, k) => Object.prototype.hasOwnProperty.call(o, k);
  // What the island took last, from whichever HA (owned), and from this one only (base).
  let owned = {};
  let sameOrigin = false;
  try {
    const b = JSON.parse(store.getItem(BASE) || 'null');
    if (b && b.items && typeof b.items === 'object') { owned = b.items; sameOrigin = b.origin === origin; }
  } catch (e) {}
  const base = sameOrigin ? owned : {};
  const planned = {};
  const writes = [];
  for (const k of Object.keys(seed)) {
    const v = seed[k];
    if (k === BASE || typeof v !== 'string') continue;
    planned[k] = v;
    if (base[k] !== v && store.getItem(k) !== v) writes.push(k);
  }
  // Dropped by HA (or put in by another HA) and unchanged by the island since: it goes.
  const removals = Object.keys(owned).filter((k) => k !== BASE && !own(planned, k) && store.getItem(k) === owned[k]);
  const record = (items) => JSON.stringify({ origin: origin, items: items });
  try { store.setItem(BASE, record(planned)); } catch (e) { return 0; }
  let changed = 0;
  const failed = [];
  for (const k of writes) { try { store.setItem(k, planned[k]); changed++; } catch (e) { failed.push(k); } }
  for (const k of removals) { try { store.removeItem(k); changed++; } catch (e) { failed.push(k); } }
  if (failed.length) {
    // The value the island still holds for a key it couldn't change is the one it took before (or none).
    const took = Object.assign({}, planned);
    for (const k of failed) { if (own(owned, k)) took[k] = owned[k]; else delete took[k]; }
    try { store.setItem(BASE, record(took)); } catch (e) {
      // No room for that one: the record written above, less the keys that failed (shorter, so it fits). A failed
      // key is then taken from HA's copy again at the next start, and what the island changed elsewhere stays its own.
      const kept = Object.assign({}, planned);
      for (const k of failed) delete kept[k];
      try { store.setItem(BASE, record(kept)); } catch (e2) { try { store.removeItem(BASE); } catch (e3) {} }
    }
  }
  return changed;
}
