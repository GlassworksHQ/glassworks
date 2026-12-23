// The display data Vitro reads live from HA (HaDisplay), cut down to the entities one corpus case shows.
//
// Touches: nothing (pure functions); capture.mjs fetches the inputs and writes the result through the scrubber.

/**
 * The list_for_display fields HaDisplay.applyRegistry reads (`ai`: an alert card names the area; `hb` and `ec`: a home
 * summary leaves hidden and categorized entities out). Labels etc. stay out.
 */
const ENTRY_KEYS = ['ei', 'pl', 'tk', 'dp', 'ic', 'di', 'en', 'ai', 'np', 'hb', 'ec'];

/**
 * The fixture's `display` block for [ids]: their registry entries, their devices' names (the one HA shows,
 * `name_by_user` else `name`; HA's device ids replaced by `device-1`, `device-2`, ... in entity order, since they
 * are unique to one HA), and the icons and English state labels HaDisplay reads for them: per domain, the default
 * (`_`) and the entities' device classes ([deviceClasses]: entity id -> device class); per integration, the
 * entries' own translation keys. [icons] and [translations] are lookups: (category, name) -> HA's `resources`
 * for that one name. [areas] is `config/area_registry/list`; of it the block keeps the areas in [areaIds] (the ones
 * the case's area cards name) and the ones its entities or their devices are in, with the fields HaDisplay.applyAreas
 * reads, and has no `areas` key without any. A device keeps its `area_id`. Of [targets] ([targetNames]), the
 * devices keep their ids, as the case's config has them, and what has one of the labels keeps it.
 */
export function buildDisplay(ids, registry, devices, icons, translations, deviceClasses = {}, areas = [], areaIds = [], floors = [], targets = { devices: [], labels: [] }) {
  const byId = new Map((registry.entities || []).map((e) => [e.ei, e]));
  const deviceIds = new Map();
  const named = new Set(targets.devices);
  const labelsOf = (all) => (all || []).filter((l) => targets.labels.includes(l));
  let last = 0;
  const addDevice = (id) => {
    if (deviceIds.has(id)) return;
    if (named.has(id)) return void deviceIds.set(id, id);
    do last++; while (named.has(`device-${last}`));
    deviceIds.set(id, `device-${last}`);
  };
  const entities = [];
  for (const id of [...ids].sort()) {
    const e = byId.get(id);
    if (!e) continue;
    const out = {};
    for (const k of ENTRY_KEYS) if (e[k] !== undefined && e[k] !== null) out[k] = e[k];
    if (out.di) {
      addDevice(out.di);
      out.di = deviceIds.get(out.di);
    }
    if (labelsOf(e.lb).length) out.lb = labelsOf(e.lb);
    entities.push(out);
  }
  // Follow parent_device_id transitively so parent devices (and their areas/floors) are kept with synthetic ids too.
  const devicesById = new Map(devices.map((x) => [x.id, x]));
  // A device a target names is there without an entity the case shows too: left out, Vitro would say that it's gone.
  for (const id of named) if (devicesById.has(id)) addDevice(id);
  const deviceQueue = [...deviceIds.keys()];
  for (let i = 0; i < deviceQueue.length; i++) {
    const d = devicesById.get(deviceQueue[i]);
    const pid = d && d.parent_device_id;
    if (pid && !deviceIds.has(pid)) {
      addDevice(pid);
      deviceQueue.push(pid);
    }
  }
  const deviceList = [];
  for (const [real, synthetic] of deviceIds) {
    const d = devicesById.get(real);
    if (!d) continue;
    const name = d.name_by_user || d.name;
    const parentId = d.parent_device_id && deviceIds.get(d.parent_device_id);
    // Keep unnamed devices when they carry an area_id or parent_device_id so area/floor lookups match HA (#885).
    const labels = labelsOf(d.labels);
    if (name || d.area_id || parentId || named.has(real) || labels.length) {
      deviceList.push({
        id: synthetic,
        ...(name ? { name } : {}),
        ...(d.area_id ? { area_id: d.area_id } : {}),
        ...(parentId ? { parent_device_id: parentId } : {}),
        ...(labels.length ? { labels } : {}),
      });
    }
  }
  const domains = [...new Set([...ids].map((id) => id.split('.')[0]))].sort();
  const keyed = entities.filter((e) => e.tk && e.pl);
  const platforms = [...new Set(keyed.map((e) => e.pl))].sort();
  // Per domain: the default and the device classes the case's entities have.
  const classes = (domain) => new Set(['_', ...[...ids].filter((id) => id.startsWith(domain + '.')).map((id) => deviceClasses[id]).filter(Boolean)]);
  const componentIcons = {};
  for (const d of domains) {
    const all = icons('entity_component', d);
    if (!all) continue;
    componentIcons[d] = Object.fromEntries(Object.entries(all).filter(([k]) => classes(d).has(k)));
  }
  // Per integration: the entries' own [domain][translation key].
  const entityIcons = {};
  for (const e of keyed) {
    const icon = icons('entity', e.pl)?.[e.ei.split('.')[0]]?.[e.tk];
    if (icon === undefined) continue;
    const dom = e.ei.split('.')[0];
    ((entityIcons[e.pl] ||= {})[dom] ||= {})[e.tk] = icon;
  }
  const componentLabels = {};
  for (const d of domains) {
    // A state's labels, and its attributes' (a climate's hvac_action "Heating", as a tile's state_content shows it),
    // and the class's own name (a `device_class` attribute, as computeAttributeValueDisplay writes it: "Temperature").
    const prefixes = [...classes(d)].flatMap((c) => [`component.${d}.entity_component.${c}.state.`, `component.${d}.entity_component.${c}.state_attributes.`]);
    const names = new Set([...classes(d)].filter((c) => c !== '_').map((c) => `component.${d}.entity_component.${c}.name`));
    for (const [k, v] of Object.entries(translations('entity_component', d) || {})) if (names.has(k) || prefixes.some((p) => k.startsWith(p))) componentLabels[k] = v;
  }
  const entityLabels = {};
  for (const e of keyed) {
    const prefix = `component.${e.pl}.entity.${e.ei.split('.')[0]}.${e.tk}.state`;
    for (const [k, v] of Object.entries(translations('entity', e.pl) || {})) {
      if (k.startsWith(prefix + '.') || k.startsWith(prefix + '_attributes.')) entityLabels[k] = v;
    }
  }
  const areaList = [];
  // The areas the case's area cards name, and the ones its entities (or their devices) are in: an alert card and a
  // More Info dialog's title show that area's name.
  const deviceAreas = deviceList.map((d) => d.area_id).filter(Boolean);
  // In the area registry's order, as HA's `hass.areas` holds them (a vacuum's clean-areas view follows it, #1907).
  const wantedAreas = new Set([...areaIds, ...entities.map((e) => e.ai).filter(Boolean), ...deviceAreas]);
  for (const a of areas) {
    if (!wantedAreas.has(a.area_id)) continue;
    const out = {};
    for (const k of AREA_KEYS) if (a[k] !== undefined && a[k] !== null) out[k] = a[k];
    if (labelsOf(a.labels).length) out.labels = labelsOf(a.labels);
    areaList.push(out);
  }
  const floorList = [];
  // In the floor registry's order, as `hass.floors` holds them.
  const wantedFloors = new Set(areaList.map((a) => a.floor_id).filter(Boolean));
  for (const f of floors) {
    if (!wantedFloors.has(f.floor_id)) continue;
    // Its icon and level too, when it has them: `ha-floor-icon` draws one or the other (a vacuum's areas by floor, #1907).
    if (f?.name) floorList.push({ floor_id: f.floor_id, name: f.name, ...(f.icon ? { icon: f.icon } : {}), ...(Number.isInteger(f.level) ? { level: f.level } : {}) });
  }
  return {
    entities,
    devices: deviceList,
    ...(areaList.length ? { areas: areaList } : {}),
    ...(floorList.length ? { floors: floorList } : {}),
    requested: { domains, platforms },
    icons: { entity_component: componentIcons, entity: entityIcons },
    translations: { entity_component: componentLabels, entity: entityLabels },
  };
}

/** The area registry fields HaDisplay.applyAreas reads. */
const AREA_KEYS = ['area_id', 'name', 'icon', 'picture', 'temperature_entity_id', 'humidity_entity_id', 'floor_id'];

/** True when a card in [config] reads every area: a home summary (the climate one, each area's temperature sensor). */
export function readsAllAreas(config) {
  const walk = (v) => Array.isArray(v) ? v.some(walk) : !!v && typeof v === 'object' && (v.type === 'home-summary' || Object.values(v).some(walk));
  return walk(config);
}

/**
 * The areas a reference of [config] keeps, of HA's [areas] (`config/area_registry/list`): every one for a card that
 * reads every area ([readsAllAreas]), else the ones its cards name ([referencedAreas]).
 */
export function capturedAreaIds(config, areas) {
  return readsAllAreas(config) ? areas.map((a) => a.area_id) : referencedAreas(config);
}

/** The `target`s of [config]'s logbook cards that name devices, areas, floors or labels, nested cards included. */
function registryTargets(config) {
  const out = [];
  const walk = (v) => {
    if (Array.isArray(v)) v.forEach(walk);
    else if (v && typeof v === 'object') {
      if (v.type === 'logbook' && ['device_id', 'area_id', 'floor_id', 'label_id'].some((k) => v.target?.[k]?.length)) out.push(v.target);
      Object.values(v).forEach(walk);
    }
  };
  walk(config);
  return out;
}

/**
 * The entities HA asked the logbook for, of [calls], where a card's target doesn't name them itself (it names an area,
 * say): Vitro finds them in the reference's registry, so it holds them like the ones a card names.
 */
export function targetEntities(config, calls) {
  if (!registryTargets(config).length) return [];
  return [...new Set(calls.filter((c) => c.request?.type === 'logbook/event_stream').flatMap((c) => c.request.entity_ids || []))];
}

/**
 * The devices and labels the logbook cards' targets in [config] name, for [buildDisplay], and the devices HA says that a
 * named one was split into (`list_composite_splits` in [calls]).
 */
export function targetNames(config, calls = []) {
  const targets = registryTargets(config);
  const devices = targets.flatMap((t) => t.device_id ?? []);
  const splits = calls.filter((c) => c.request?.type === 'config/device_registry/list_composite_splits').map((c) => c.result || {});
  const parts = devices.flatMap((id) => splits.flatMap((s) => s[id]?.split_ids ?? []));
  return { devices: [...new Set([...devices, ...parts])], labels: [...new Set(targets.flatMap((t) => t.label_id ?? []))] };
}

/** The areas [config]'s area cards name (`type: area`, `area: <id>`), nested cards included. */
export function referencedAreas(config) {
  const out = new Set();
  const walk = (v) => {
    if (Array.isArray(v)) v.forEach(walk);
    else if (v && typeof v === 'object') {
      if (v.type === 'area' && typeof v.area === 'string' && v.area) out.add(v.area);
      // A shortcut to an area's page is named after the area.
      const m = typeof v.navigation_path === 'string' && v.navigation_path.match(/^\/config\/areas\/area\/([^/?]+)/);
      if (m) out.add(m[1]);
      Object.values(v).forEach(walk);
    }
  };
  walk(config);
  return [...out];
}
