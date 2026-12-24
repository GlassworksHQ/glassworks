// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

// Put `const TEMPLATES = ["return …;", …];` in front of this file, then run it with node and with qjs, and compare.
// Runs each template with made-up states, in Node and in QuickJS alike: prints one JSON line for each.
const NOW = 1798070400000;
const RealDate = Date;
globalThis.Date = class extends RealDate { constructor(...a) { a.length ? super(...a) : super(NOW); } static now() { return NOW; } };
const STATES = ["on", "off", "21.5", "unavailable", "2026-12-23T18:00:00+00:00", "heat"];
const attrs = (id, i) => ({ friendly_name: "Name " + id.split(".").pop(), brightness: 128, temperature: 21, current_temperature: 20.5, unit_of_measurement: "°C",
  battery_level: 40, rgb_color: [10, 20, 30], hvac_action: "heating", percentage: 33, current_position: 50, volume_level: 0.4, media_title: "Song", icon: "mdi:lamp", options: ["a", "b"], forecast: [{ temperature: 3, condition: "sunny" }] });
const ent = (id, i) => ({ entity_id: id, state: STATES[(i + id.length) % STATES.length], attributes: attrs(id, i), last_changed: "2026-12-23T17:00:00+00:00", last_updated: "2026-12-23T17:00:00+00:00" });
const all = (i) => new Proxy({}, { get: (t, k) => (typeof k === "string" && k.includes(".") ? (t[k] ??= ent(k, i)) : undefined), has: (t, k) => typeof k === "string" && k.includes(".") });
const vars = () => new Proxy({}, { get: (t, k) => (typeof k === "string" ? (/ent|id$/.test(k) ? "sensor." + k : "10") : undefined) });
const out = [];
for (const [n, src] of TEMPLATES.entries()) {
  const row = { n, r: [] };
  let f;
  try { f = new Function("states", "entity", "user", "hass", "variables", "html", "helpers", `'use strict'; ${src}`); } catch (e) { row.compile = String(e.name); }
  for (let i = 0; f && i < STATES.length; i++) {
    const states = all(i);
    const entity = ent(["light.a", "switch.zone_program_enabled", "sensor.b", "climate.c", "binary_sensor.d", "input_select.e"][i], i);
    const me = { _config: { entity: entity.entity_id }, _hass: { states }, config: { entity: entity.entity_id }, hass: { states } };
    try {
      const v = f.call(me, states, entity, { name: "User", id: "u", is_admin: true, is_owner: true }, { states, user: { name: "User" }, language: "en", config: { time_zone: "UTC", unit_system: { temperature: "°C" } }, locale: { language: "en" }, themes: { darkMode: true } }, vars(), (s, ...x) => ({ html: s.join("|") }), undefined);
      row.r.push(v === undefined ? "undefined" : typeof v === "object" ? JSON.stringify(v) : typeof v + ":" + v);
    } catch (e) { row.r.push("ERR " + e.name + (e.name === "ReferenceError" ? " " + String(e.message).replace(/[^\w ]/g, "") : "")); }
  }
  out.push(row);
}
(typeof print === "function" ? print : console.log)(JSON.stringify(out));
