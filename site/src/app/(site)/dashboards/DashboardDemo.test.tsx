import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { imageSize } from "image-size";
import { renderToStaticMarkup } from "react-dom/server";
import { expect, it } from "vitest";
import { dashboardPrompt, dashboards, dollhouseInspiration, loftSource } from "@/lib/dashboards";
import { DashboardDetailPage } from "./[slug]/DashboardDetailPage";
import { DemoPicture } from "./DemoPicture";
import { GalleryPage } from "./GalleryPage";
import { loadExample } from "./loadExample";
import { perform, sceneStates, setBrightness, toggle, update, type Example, type States } from "./sampleHome";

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

it("credits the original GitHub project and keeps the upstream MIT notice with Loft", () => {
  const loft = dashboards.find(d => d.slug === "loft")!;
  for (const text of [
    renderToStaticMarkup(<GalleryPage lang="en" />),
    renderToStaticMarkup(<DashboardDetailPage lang="es" slug="loft" />),
    dashboardPrompt(loft),
    readFileSync("public/dashboards/examples/loft/dashboard.yaml", "utf8"),
  ]) {
    expect(text).toContain(loftSource.author);
    expect(text).toContain(loftSource.url);
    expect(text).toContain("Handj");
  }
  expect(readFileSync(join("public", loftSource.license), "utf8")).toContain("Copyright (c) 2026 Rudy Mens - LazyAdmin.nl");
});

it("Loft shares light groups and scenes across rooms and gives each moving layer a still frame", () => {
  const example = loadExample("loft");
  const start = example.states;
  const home = picture(example, start, false);
  expect(home).toContain("room-christmas");
  expect(home).toContain("526km");
  expect(home).toContain("hour-19");
  const off = toggle(start, "light.all_indoor");
  expect(off["light.living"].state).toBe("off");
  expect(off["light.bedside"].state).toBe("off");
  expect(picture(example, off, false)).toContain("room-silent");
  const cozy = perform(toggle(off, "input_boolean.winter"), {
    action: "perform-action", perform_action: "scene.turn_on", target: { entity_id: "scene.cozy_mode" },
  });
  expect(cozy["light.all_indoor"].state).toBe("on");
  expect(picture(example, cozy, false)).toContain("room-cozy");
  expect(start["light.living"].state).toBe("on");
  expect(start["input_boolean.scene_cozy"].state).toBe("off");

  const cleaning = perform(start, { action: "perform-action", perform_action: "vacuum.start", target: { entity_id: "vacuum.pip" } });
  for (const phone of [true, false]) {
    const view = phone ? "home" : "more";
    expect(picture(example, cleaning, phone, view)).toMatch(/vacuum-trail-day\.webp/);
    expect(picture(example, start, phone, view)).not.toContain("vacuum-trail");
    for (const [where, device] of [[view, "vacuum-trail"], ["bedroom", "fan-blades"]]) {
      const still = picture(example, cleaning, phone, where, false);
      expect(still).toContain(device);
      for (const file of still.match(/\/demo\/www\/loft\/[\w.-]+-still\.webp/g) ?? []) {
        expect(existsSync(file.replace("/demo/", "public/dashboards/examples/loft/")), file).toBe(true);
      }
      expect(still).toContain("-still.webp");
    }
  }
});

it("Loft applies the actual bedroom and garage actions from both layouts", () => {
  const { states, views } = loadExample("loft");
  for (const device of ["phone", "tablet"] as const) {
    const tap = (view: string, title: string) =>
      perform(states, views[view][device].elements.find(el => el.title === title)!.tap_action!);
    expect(tap("garage", "Garage target 15 degrees")["climate.garage"].attributes.temperature).toBe(15);
    expect(tap("bedroom", "Bedside 25%")["light.bedside"].attributes.brightness).toBe(64);
    expect(tap("bedroom", "Bedside 0%")["light.bedside"].state).toBe("off");
    expect(tap("game", "Play or pause speaker")["media_player.stereo"].state).toBe("paused");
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
