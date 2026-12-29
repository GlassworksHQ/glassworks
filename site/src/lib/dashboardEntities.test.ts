import { readFileSync } from "node:fs";
import { join } from "node:path";
import { expect, it } from "vitest";
import { auditDashboard, parseYaml } from "./vitroCompat";
import { dashboardIds, inventory, suggest, adapt } from "./dashboardEntities";

const source = (slug: string) => readFileSync(join(__dirname, "../../public/dashboards/examples", slug, "dashboard.yaml"), "utf8");

it.each([["rooms", 28, 5], ["lake-house", 18, 1]] as const)("keeps the real %s cards, actions and layout intact", (slug, count, views) => {
  const yaml = source(slug);
  const ids = dashboardIds(yaml);
  expect(ids).toHaveLength(count);
  expect(adapt(yaml, {})).toBe(yaml);
  const replacements = Object.fromEntries(ids.map(id => [id, id + "_new"]));
  const output = adapt(yaml, replacements);
  const expected = JSON.parse(JSON.stringify(parseYaml(yaml), (_, value) =>
    typeof value === "string" && Object.hasOwn(replacements, value) ? replacements[value] : value));
  expect(parseYaml(output)).toEqual(expected);
  const result = auditDashboard(output);
  expect(result.views).toHaveLength(views);
  expect(result.triggers).toEqual([]);
});

it("matches IDs locally and never treats friendly names or malformed lines as YAML", () => {
  const list = inventory('light.kitchen_left Küche "Links"\nlight.kitchen_right O\'Brien\nlight.kitchen_left\nlight.küche\nlight.bad":\nlight.a__b\nsensor.kitchen');
  expect(list).toEqual(["light.kitchen_left", "light.kitchen_right", "sensor.kitchen"]);
  expect(suggest("light.kitchen", list)).toEqual(["light.kitchen_left", "light.kitchen_right"]);
  expect(suggest("light.kitchen", [...list, "light.kitchen"])).toEqual(["light.kitchen"]);
  expect(suggest("sensor.kitchen_temperature", ["sensor.upstairs_kitchen_temperature"])).toEqual(["sensor.upstairs_kitchen_temperature"]);
  expect(suggest("light.den", ["light.garden", "sensor.den"])).toEqual([]);
});

it("updates both the window and its toggle, the graph list and mood actions without cascading or blanking missing IDs", () => {
  const original = source("lake-house");
  const result = adapt(original, {
    "light.kitchen": "light.study",
    "light.study": "light.desk",
    "light.living": 'light.bad"\nviews: []',
    "light.bedroom": "light.küche",
    "light.studio": "switch.studio",
    "sensor.living_temperature": "sensor.indoor",
    "input_select.mood": "input_select.evening",
  });
  expect(result.match(/entity: light\.study$/gm)).toHaveLength(2);
  expect(result.match(/entity: light\.desk$/gm)).toHaveLength(2);
  expect(result.match(/entity_id: input_select\.evening$/gm)).toHaveLength(4);
  expect(result).toContain("- sensor.indoor");
  expect(result).toContain("perform_action: input_select.select_option");
  for (const name of ["living", "bedroom", "studio"]) expect(result).toContain("entity: light." + name);
  expect(result).toContain("entity: cover.study_blind");
});
