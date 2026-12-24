// SPDX-License-Identifier: MIT
// Made-up visibility conditions for conditions-oracle.mjs's --random run: the same seed gives the same ones.

/** Mulberry32: a small generator with a seed, which Math.random has none of. */
function generator(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** [count] conditions over [entities], some of them unfinished or of a wrong type, as YAML can hold them. */
export function randomConditions(count, seed, entities) {
  const next = generator(seed);
  const pick = (list) => list[Math.floor(next() * list.length)];
  const chance = (p) => next() < p;
  const entity = () => pick([...entities, "light.gone", "", null, "light.ON", " light.on", "light.on, light.off", ["light.on"]]);
  const values = ["on", "off", "5", "", "unknown", "input_select.mode", "sensor.five", "light.gone", 5, true, null, "Infinity", "None"];
  const value = () => (chance(0.25) ? Array.from({ length: Math.floor(next() * 3) }, () => pick(values)) : pick(values));
  const bounds = [0, 1, 4.5, 5, 5.5, "5", "", " 5 ", "0x5", "1e1", "Infinity", "-Infinity", "nan", "sensor.five", "sensor.gone", "light.on", null, true, "abc", [5]];
  const attribute = () => pick(["number", "text", "gone", "none", "list", "yes", "", null]);
  function leaf() {
    const c = {};
    const kind = pick(["state", "state", "numeric_state", "numeric_state", "user", "time", "view_columns", "screen"]);
    if (kind !== "state" || chance(0.8)) c.condition = kind;
    if (kind === "state" || kind === "numeric_state") {
      if (chance(0.9)) c[chance(0.2) ? "entity_id" : "entity"] = entity();
      if (chance(0.25)) c.attribute = attribute();
      const [a, b, of] = kind === "state" ? ["state", "state_not", value] : ["above", "below", () => pick(bounds)];
      if (chance(0.65)) c[a] = of();
      if (chance(0.4)) c[b] = of();
    } else if (kind === "user") {
      if (chance(0.9)) c.users = pick([["robin"], ["kim"], ["kim", "robin"], [], null, "robin", "kim"]);
    } else if (kind === "time") {
      const times = ["10:00", "09:59", "10:00:01", "23:30", "00:00", "", null, "25:00", "8:00", "noon"];
      if (chance(0.7)) c.after = pick(times);
      if (chance(0.7)) c.before = pick(times);
      if (chance(0.4)) c.weekdays = pick([["wed"], ["mon", "tue"], [], "wed", ["Wed"], ["someday"], null]);
    } else if (kind === "view_columns") {
      if (chance(0.7)) c.min = pick([1, 3, "2", "", "abc", null]);
      if (chance(0.7)) c.max = pick([1, 3, "2", "", "abc", null]);
    } else if (chance(0.9)) c.media_query = pick(["(min-width: 600px)", "(max-width: 600px)", "", null, "(min-width: 600px), (max-height: 10px)"]);
    return c;
  }
  function any(depth) {
    if (depth === 0 || chance(0.6)) return leaf();
    const c = { condition: pick(["and", "or", "not"]) };
    if (chance(0.95)) c.conditions = chance(0.03) ? null : Array.from({ length: Math.floor(next() * 4) }, () => (chance(0.02) ? null : any(depth - 1)));
    return c;
  }
  return Array.from({ length: count }, () => any(2));
}
