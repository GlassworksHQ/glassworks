import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { imageSize } from "image-size";
import { renderToStaticMarkup } from "react-dom/server";
import { expect, it } from "vitest";
import { dashboardPrompt, dashboards, dollhouseInspiration } from "@/lib/dashboards";
import { DashboardDetailPage } from "./[slug]/DashboardDetailPage";
import { DemoPicture } from "./DemoPicture";
import { GalleryPage } from "./GalleryPage";
import { loadExample } from "./loadExample";
import { sceneStates, setBrightness, toggle, update, type Example, type States } from "./sampleHome";

function picture(example: Example, states: States, phone: boolean, view = example.scenes[0].view, motion = true, dark = false) {
  const layout = example.views[view][phone ? "phone" : "tablet"];
  return renderToStaticMarkup(
    <DemoPicture root="/demo" act={() => {}} {...{ layout, states, dark, phone, motion }} />
  );
}

it.each(dashboards)("pairs each $title scene with the actual Vitro phone and tablet captures", d => {
  const example = loadExample(d.slug);
  const folder = join(process.cwd(), "public/dashboards/examples", d.slug);
  const yaml = readFileSync(join(folder, "dashboard.yaml"), "utf8");
  const assets = new Set(yaml.match(/\/local\/[\w/.-]+/g));
  expect(assets.size).toBeGreaterThan(0);
  for (const file of assets) expect(existsSync(join(folder, file.replace("/local/", "www/"))), file).toBe(true);
  expect(new Set(example.scenes.map(scene => scene.id)).size).toBe(4);
  expect(new Set(example.scenes.map(scene => scene.dark))).toEqual(new Set([false, true]));
  for (const scene of example.scenes) {
    const states = sceneStates(example.states, scene);
    for (const phone of [true, false]) {
      const file = `${scene.id}-${phone ? "phone" : "tablet"}.jpg`;
      expect(imageSize(readFileSync(join(folder, "demo", file)))).toMatchObject(
        phone ? { width: 1080, height: 2340 } : { width: 1280, height: 800 }
      );
      const html = picture(example, states, phone, scene.view, true, scene.dark);
      expect(html).not.toMatch(/undefined|NaN|https?:\/\//);
      expect(html).toContain("<button");
    }
  }
});

it("keeps the original wall panel credit with the gallery, example, prompt and YAML", () => {
  const { author, url } = dollhouseInspiration;
  const dollhouse = dashboards.find(d => d.slug === "dollhouse")!;
  for (const text of [
    renderToStaticMarkup(<GalleryPage lang="en" />),
    renderToStaticMarkup(<DashboardDetailPage lang="es" slug="dollhouse" />),
    dashboardPrompt(dollhouse),
    readFileSync("public/dashboards/examples/dollhouse/dashboard.yaml", "utf8"),
  ]) {
    expect(text).toContain(author);
    expect(text).toContain(url);
  }
});

it("Dollhouse animates only active devices, with a still alternative and a fresh reset for each visitor", () => {
  const example = loadExample("dollhouse");
  const home = sceneStates(example.states, example.scenes[0]);
  const quiet = toggle(toggle(home, "vacuum.robot"), "fan.living");
  for (const phone of [true, false]) {
    const live = picture(example, home, phone);
    expect(live).toContain("/cleaning.webp");
    expect(live).toContain("/fan.webp");
    const still = picture(example, home, phone, "home", false, true);
    expect(still).toContain("/cleaning-still.webp");
    expect(still).toContain("/fan-still.webp");
    expect(still).toContain("sky-dark.webp");
    const stopped = picture(example, quiet, phone);
    expect(stopped).toContain("/docked.webp");
    expect(stopped).not.toMatch(/\/(fan|cleaning)\.webp/);
    const offline = picture(example, update(home, "light.living", "unavailable"), phone);
    expect(offline).toContain("light-offline.webp");
    expect(offline).not.toContain('aria-label="Living light"');
  }
  expect(sceneStates(example.states, example.scenes[0])["vacuum.robot"].state).toBe("cleaning");
});

it("Rooms updates brightness in the room and the overview and clamps the dimmer at both ends", () => {
  const example = loadExample("rooms");
  const dim = setBrightness(example.states, "light.living", 28);
  expect(dim["sensor.living_brightness"].state).toBe("28");
  expect(picture(example, dim, true, "living")).toContain("28 %");
  expect(picture(example, dim, false)).not.toEqual(picture(example, example.states, false));
  expect(setBrightness(dim, "light.living", -1)["light.living"].state).toBe("off");
  expect(setBrightness(dim, "light.living", 110)["sensor.living_brightness"].state).toBe("100");
  expect(example.states["sensor.living_brightness"].state).toBe("78");
});

it("Lake House uses the same lights for compact buttons and windows, and links each mood to its sample scene", () => {
  const example = loadExample("lake-house");
  const { rooms, moods } = example.lake!;
  const lights = rooms.filter(c => c.entity.startsWith("light."));
  expect(lights).toHaveLength(5);
  for (const light of lights) {
    expect(light.tap_action?.action).toBe("toggle");
    expect(light.hold_action?.action).toBe("more-info");
    expect(picture(example, toggle(example.states, light.entity), false)).not.toBe(picture(example, example.states, false));
  }
  expect(moods.map(c => c.tap_action?.data?.option?.toLowerCase())).toEqual(example.scenes.map(s => s.id));
  const film = sceneStates(example.states, example.scenes.find(s => s.id === "film")!);
  for (const phone of [true, false]) {
    const dusk = picture(example, example.states, phone);
    expect(dusk).toContain("/sunset.webp");
    expect(dusk).toContain("/smoke-sunset.webp");
    expect(picture(example, example.states, phone, "lakehouse", false)).toContain("/smoke-sunset-still.webp");
    const night = picture(example, example.states, phone, "lakehouse", true, true);
    expect(night).toContain("/scene.webp");
    expect(night).toContain("/smoke.webp");
    expect(picture(example, example.states, phone, "lakehouse", false, true)).toContain("/smoke.png");
    const stopped = picture(example, film, phone, "lakehouse", true, true);
    expect(stopped).toContain("/blind.png");
    expect(stopped).not.toContain("/smoke");
  }
});
