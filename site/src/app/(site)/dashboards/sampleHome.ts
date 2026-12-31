// Only the published examples reach this simulator. There is no URL, account or service connection.
import type { Dashboard } from "@/lib/dashboards";

type Attributes = Record<string, string | number | boolean | string[] | null>;
type Entity = { state: string; attributes: Attributes };
export type States = Record<string, Entity>;
export type Scene = {
  id: string;
  view: string;
  dark: boolean;
  changes: Record<string, string | Entity>;
};

export type Action = {
  action: "none" | "navigate" | "toggle" | "perform-action" | "more-info";
  navigation_path?: string;
  perform_action?: string;
  target?: { entity_id: string | string[] };
  data?: { brightness_step_pct?: number; brightness_pct?: number; temperature?: number; option?: string; volume_level?: number };
};

type Condition = {
  condition?: "state" | "numeric_state" | "not" | "screen" | "view_columns";
  entity: string;
  attribute?: string;
  state?: string | string[];
  state_not?: string | string[];
  above?: number;
  below?: number;
  conditions?: Condition[];
  media_query?: string;
  min?: number;
  max?: number;
};
export type Layer = {
  type: "state-label" | "image" | "icon" | "conditional";
  entity?: string;
  attribute?: string;
  title?: string;
  image?: string;
  dark_mode_image?: string;
  state_image?: Record<string, string>;
  aspect_ratio?: string;
  icon?: string;
  style: Record<string, string | number>;
  prefix?: string;
  suffix?: string;
  tap_action?: Action;
  hold_action?: Action;
  conditions?: Condition[];
  elements?: Layer[];
};
export type Control = {
  entity: string;
  name: string;
  icon?: string;
  tap_action?: Action;
  hold_action?: Action;
};
export type Layout = {
  image: string;
  width: number;
  height: number;
  elements: Layer[];
  tiles: Control[];
};
export type Example = {
  slug: Dashboard["slug"];
  family?: string;
  ink?: { light: string; dark: string };
  stillImages: Record<string, string>;
  states: States;
  scenes: Scene[];
  views: Record<string, { phone: Layout; tablet: Layout }>;
  lake?: { rooms: Control[]; readings: Control[]; moods: Control[]; player: Control; door: Control; warmth: Control };
};

export function matches(conditions: Condition[], states: States, phone: boolean): boolean {
  return conditions.every(c => {
    if (c.condition === "not") return !matches(c.conditions!, states, phone);
    if (c.condition === "view_columns") {
      const columns = phone ? 1 : 3;
      return columns >= (c.min ?? 1) && columns <= (c.max ?? 3);
    }
    if (c.condition === "screen") {
      const query = c.media_query!;
      if (query.includes("orientation")) return query.includes(phone ? "portrait" : "landscape");
      const width = phone ? 392 : 1280;
      const px = Number(query.match(/(\d+)px/)?.[1]);
      return query.includes("max-width") ? width <= px : width >= px;
    }
    const entity = states[c.entity];
    const value = c.attribute ? entity.attributes[c.attribute] : entity.state;
    if (c.condition === "numeric_state") return Number(value) > (c.above ?? -Infinity) && Number(value) < (c.below ?? Infinity);
    const values = c.state ?? c.state_not;
    const equal = Array.isArray(values) ? values.includes(String(value)) : value === values;
    return c.state_not === undefined ? equal : !equal;
  });
}

export function sceneStates(initial: States, scene: Scene): States {
  const next = { ...initial };
  for (const [id, patch] of Object.entries(scene.changes)) {
    const { state, attributes } = typeof patch === "string" ? { state: patch, attributes: {} } : patch;
    next[id] = { state, attributes: { ...initial[id].attributes, ...attributes } };
  }
  return next;
}

// Postmark, Harbor, Forma and Night Shift share a simulated four-room home.
const rooms = ["living", "kitchen", "bedroom", "studio"];

function refreshReadings(next: States) {
  if (!next["sensor.lights_on"]) return;
  const count = (domain: string, state: string) =>
    rooms.filter(room => next[domain + "." + room]?.state === state).length;
  const lights = count("light", "on");
  const fans = count("fan", "on");
  const charger = next["switch.charger"]?.state === "on" ? 3.6 : 0;
  const readings = {
    "sensor.lights_on": lights,
    "sensor.fans_on": fans,
    "sensor.blinds_open": count("cover", "open"),
    "sensor.demand_kw": (1.1 + lights * 0.07 + fans * 0.05 + charger).toFixed(1),
  };
  for (const [id, value] of Object.entries(readings)) {
    if (next[id]) next[id] = { ...next[id], state: String(value) };
  }
}

export function update(states: States, id: string, state: string, attributes: Attributes = {}): States {
  const entity = states[id];
  const changed = { state, attributes: { ...entity.attributes, ...attributes } };
  const next = { ...states, [id]: changed };
  if (id.startsWith("light.")) {
    const group = next["light.all_indoor"];
    const members = group?.attributes.entity_id;
    if (Array.isArray(members)) {
      if (id === "light.all_indoor") {
        for (const member of members) {
          next[member] = { state, attributes: { ...next[member].attributes, brightness: changed.attributes.brightness } };
        }
      } else if (members.includes(id)) {
        next["light.all_indoor"] = { ...group, state: members.some(member => next[member].state === "on") ? "on" : "off" };
      }
    }
    const sensor = "sensor." + id.slice(6) + "_brightness";
    const level = state === "on" ? Number(changed.attributes.brightness || 255) : 0;
    if (next[sensor]) next[sensor] = { ...next[sensor], state: String(Math.round(100 * level / 255)) };
  }
  refreshReadings(next);
  return next;
}

export function setBrightness(states: States, id: string, percent: number) {
  const brightness = Math.round(Math.max(0, Math.min(100, percent)) * 255 / 100);
  return update(states, id, brightness ? "on" : "off", { brightness });
}

export function toggle(states: States, id: string) {
  const current = states[id].state;
  switch (id.split(".")[0]) {
    case "cover": return update(states, id, current === "closed" ? "open" : "closed", { current_position: current === "closed" ? 100 : 0 });
    case "fan": return update(states, id, current === "on" ? "off" : "on", { percentage: current === "on" ? 0 : 60 });
    case "light": return update(states, id, current === "on" ? "off" : "on", { brightness: states[id].attributes.brightness || 200 });
    case "climate": return update(states, id, current === "heat" ? "off" : "heat", { hvac_action: current === "heat" ? "off" : "heating" });
    case "media_player": return update(states, id, current === "playing" ? "paused" : "playing");
    case "vacuum": return update(states, id, current === "cleaning" ? "docked" : "cleaning");
    case "lock": return update(states, id, current === "locked" ? "unlocked" : "locked");
    case "switch":
    case "input_boolean":
    case "binary_sensor": return update(states, id, current === "on" ? "off" : "on");
    default: return states;
  }
}

// These scene effects belong to Loft's fictional home. A real installation runs the user's scenes.
function loftScene(states: States, scene: string) {
  const members = states["light.all_indoor"]?.attributes.entity_id;
  if (!Array.isArray(members)) return states;
  let next = states;
  for (const mode of ["cooking", "cozy", "gameboard"]) {
    next = update(next, "input_boolean.scene_" + mode, scene === `scene.${mode}_mode` ? "on" : "off");
  }
  for (const id of members) {
    let level = 100;
    if (scene === "scene.cozy_mode" || (scene === "scene.gameboard_mode" && id !== "light.game")) level = 25;
    if (scene === "scene.cooking_mode" && id !== "light.living") level = 60;
    next = setBrightness(next, id, level);
  }
  return next;
}

function roomScene(states: States, evening: boolean) {
  let next = states;
  for (const [i, room] of rooms.entries()) {
    next = setBrightness(next, "light." + room, evening ? [60, 25, 25, 0][i] : 0);
    const fan = room === "bedroom" || (evening && room === "living");
    next = update(next, "fan." + room, fan ? "on" : "off", { percentage: fan ? 65 : 0 });
    next = update(next, "cover." + room, "closed", { current_position: 0 });
  }
  return next;
}

const studioTracks = [["Afterglow", "Mira Sol"], ["Daybreak", "Koko Pier"], ["Sea Glass", "Lumi West"]];
const records = [["Tangerine Sky", "Cora Vale"], ["Soft Focus", "Echo Terrace"], ["Last Ferry", "Elliot North"]];

export function perform(states: States, action: Action): States {
  const targets = action.target?.entity_id;
  if (!targets) return states;
  const ids = Array.isArray(targets) ? targets : [targets];
  return ids.reduce((next, id) => next[id] ? applyAction(next, id, action) : next, states);
}

function applyAction(states: States, id: string, action: Action): States {
  const entity = states[id];
  switch (action.perform_action) {
    case "light.turn_on": {
      const percent = entity.state === "on" ? Math.round(Number(entity.attributes.brightness ?? 255) / 2.55) : 0;
      const step = action.data?.brightness_step_pct;
      return setBrightness(states, id, step === undefined ? action.data?.brightness_pct ?? 100 : percent + step);
    }
    case "light.turn_off": return setBrightness(states, id, 0);
    case "climate.set_temperature": {
      const temperature = action.data?.temperature;
      return temperature === undefined ? states : update(states, id, entity.state, { temperature });
    }
    case "scene.turn_on":
      if (id === "scene.evening" || id === "scene.good_night") return roomScene(states, id === "scene.evening");
      return loftScene(states, id);
    case "fan.turn_off": return update(states, id, "off", { percentage: 0 });
    case "cover.close_cover": return update(states, id, "closed", { current_position: 0 });
    case "cover.open_cover": return update(states, id, "open", { current_position: 100 });
    case "vacuum.start": return update(states, id, "cleaning");
    case "vacuum.pause": return update(states, id, "paused");
    case "vacuum.return_to_base": return update(states, id, "docked");
    case "media_player.media_play_pause": return toggle(states, id);
    case "media_player.volume_up":
    case "media_player.volume_down": {
      const step = action.perform_action === "media_player.volume_up" ? 10 : -10;
      const current = Math.round(Number(entity.attributes.volume_level) * 100);
      return update(states, id, entity.state, { volume_level: Math.min(100, Math.max(0, current + step)) / 100 });
    }
    case "media_player.volume_set": {
      const volume = action.data?.volume_level;
      return volume === undefined ? states : update(states, id, entity.state, { volume_level: volume });
    }
    case "media_player.media_previous_track":
    case "media_player.media_next_track": {
      const playlist = id === "media_player.den" ? records : studioTracks;
      const offset = action.perform_action === "media_player.media_next_track" ? 1 : -1;
      const i = playlist.findIndex(([title]) => title === entity.attributes.media_title);
      const [media_title, media_artist] = playlist[(i + offset + playlist.length) % playlist.length];
      return update(states, id, "playing", { media_title, media_artist });
    }
    default: return states;
  }
}

export function display(entity: Entity) {
  const { state, attributes } = entity;
  if (attributes.device_class === "door") return state === "on" ? "Open" : "Closed";
  if (attributes.unit_of_measurement) return state + " " + attributes.unit_of_measurement;
  return state.charAt(0).toUpperCase() + state.slice(1);
}
