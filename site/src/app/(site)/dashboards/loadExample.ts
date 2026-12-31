import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { cache } from "react";
import { imageSize } from "image-size";
import { dashboards } from "@/lib/dashboards";
import { parseYaml } from "@/lib/vitroCompat";
import { matches, type Control, type Example, type Layer, type Layout } from "./sampleHome";

type Card = Control & {
  type: string;
  image: string;
  elements: Layer[];
  cards: Card[];
  entities: (Control | string)[];
  view_layout?: { "grid-area"?: string };
};

type View = {
  path: string;
  sections?: { visibility: NonNullable<Layer["conditions"]>; cards: Card[] }[];
  cards: Card[];
};

const control = ({ entity, name, icon, tap_action, hold_action }: Control): Control =>
  ({ entity, name, icon, tap_action, hold_action });

// Read the checked-in YAML on the server. Leave the compatibility checker, unused layouts and HACS styles out of the client.
export const loadExample = cache((slug: Example["slug"]): Example => {
  const dir = join(process.cwd(), "public/dashboards/examples", slug);
  const item = dashboards.find(d => d.slug === slug)!;
  const { artwork } = item;
  const stillImages: Record<string, string> = {};
  for (const file of readdirSync(join(dir, "www", artwork))) {
    if (!file.endsWith("-still.webp")) continue;
    const path = `/local/${artwork}/${file}`;
    stillImages[path.replace(/-still\.webp$/, ".webp")] = path;
  }
  if (slug === "lake-house") stillImages["/local/lakehouse/smoke.webp"] = "/local/lakehouse/smoke.png";
  const read = (path: string) => readFileSync(join(dir, path), "utf8");
  const { views, button_card_templates } = parseYaml(read("dashboard.yaml")) as {
    views: View[];
    button_card_templates?: { room: Pick<Control, "tap_action" | "hold_action"> };
  };
  const example: Example = {
    slug,
    stillImages,
    states: JSON.parse(read("demo/states.json")),
    scenes: JSON.parse(read("demo/scenes.json")),
    views: {},
  };

  if ("family" in item) {
    type Palette = { "primary-text-color": string };
    const themes = parseYaml(read(item.theme)) as Record<string, { modes: { light: Palette; dark: Palette } }>;
    const { light, dark } = themes[item.title].modes;
    example.ink = { light: light["primary-text-color"], dark: dark["primary-text-color"] };
    example.family = item.family;
  }

  function layout(view: View, phone: boolean): Layout {
    const cards = view.sections
      ? view.sections.find(section => matches(section.visibility, example.states, phone))?.cards
      : view.cards;
    const picture = cards?.find(c => c.type === "picture-elements");
    if (!picture || !cards) throw new Error(`Missing ${slug}/${view.path} picture for ${phone ? "phone" : "tablet"}`);
    const { width, height } = imageSize(readFileSync(join(dir, picture.image.replace(/^\/local\//, "www/"))));
    return { image: picture.image, width, height, elements: picture.elements, tiles: cards.filter(c => c.type === "tile").map(control) };
  }

  for (const view of views) example.views[view.path] = { phone: layout(view, true), tablet: layout(view, false) };
  if (slug === "lake-house") {
    const cards = views[0].cards;
    const area = (name: string) => cards.find(card => card.view_layout?.["grid-area"] === name)!;
    const compact = cards.find(card => card.cards?.some(c => c.type === "glance"))!.cards;
    const [player, door] = area("player").cards;
    const graph = area("warmth");
    const sensor = graph.entities[0];
    example.lake = {
      rooms: compact.find(c => c.type === "grid")!.cards.map(card => control({ ...button_card_templates?.room, ...card })),
      readings: compact.find(c => c.type === "glance")!.entities.map(item =>
        typeof item === "string" ? { entity: item, name: String(example.states[item].attributes.friendly_name) } : control(item)),
      moods: area("moods").cards.map(control),
      warmth: { name: graph.name, entity: typeof sensor === "string" ? sensor : sensor.entity },
      player: control(player), door: control(door),
    };
  }
  return example;
});
