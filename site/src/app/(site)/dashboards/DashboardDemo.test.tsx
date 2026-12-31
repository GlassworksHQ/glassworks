import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { imageSize } from "image-size";
import { renderToStaticMarkup } from "react-dom/server";
import { expect, it } from "vitest";
import { dashboardPrompt, dashboards, designCredits, dollhouseInspiration, galleryEntries, loftSource, postmarkStyles } from "@/lib/dashboards";
import { dashboardDetailMetadata, DashboardDetailPage } from "./[slug]/DashboardDetailPage";
import { DemoPicture } from "./DemoPicture";
import { GalleryPage } from "./GalleryPage";
import { loadExample } from "./loadExample";
import { matches, perform, sceneStates, setBrightness, toggle, update, type Example, type Layer, type States } from "./sampleHome";

function picture(example: Example, states: States, phone: boolean, view = example.scenes[0].view, motion = true, dark = false) {
  const layout = example.views[view][phone ? "phone" : "tablet"];
  return renderToStaticMarkup(
    <DemoPicture root="/demo" stillImages={example.stillImages} act={() => {}} {...{ layout, states, dark, phone, motion }} />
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
        phone ? { width: 1080, height: 2340 } : { width: 1280, height: "family" in d ? 809 : 800 }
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

function elements(layers: Layer[]): Layer[] {
  return layers.flatMap(layer => layer.elements ? elements(layer.elements) : [layer]);
}

it("gives each dashboard and Postmark style a distinct search description", () => {
  const descriptions = dashboards.map(d => dashboardDetailMetadata("en", d.slug).description);
  expect(new Set(descriptions).size).toBe(dashboards.length);
});

it("lists each design once and links all four Postmark downloads from the style picker", () => {
  const index = renderToStaticMarkup(<GalleryPage lang="en" />);
  for (const d of galleryEntries) expect(index).toContain(`href="/dashboards/${d.slug}"`);
  for (const { slug } of postmarkStyles) {
    if (slug !== "postmark") expect(index).not.toContain(`href="/dashboards/${slug}"`);
    const page = renderToStaticMarkup(<DashboardDetailPage lang="es" slug={slug} />);
    for (const look of postmarkStyles) expect(page).toContain(`href="/es/dashboards/${look.slug}"`);
    expect(page).toContain(`download="${slug}.yaml"`);
    expect(page).toContain(`/examples/${slug}/dashboard-still.yaml`);
    expect(page).toContain(`/examples/${slug}/${slug}-theme.yaml`);
  }
  for (const d of dashboards) {
    if (!("family" in d) || !designCredits[d.family].length) continue;
    const detail = renderToStaticMarkup(<DashboardDetailPage lang="en" slug={d.slug} />);
    const yaml = readFileSync(`public/dashboards/examples/${d.slug}/dashboard.yaml`, "utf8");
    for (const { url } of designCredits[d.family]) {
      for (const source of [index, detail, dashboardPrompt(d), yaml]) expect(source).toContain(url);
    }
  }
});

it.each(dashboards)("resolves every $title view, action target and reduced-motion asset locally", d => {
  const example = loadExample(d.slug);
  const file = (src: string) => join("public/dashboards/examples", d.slug, src.replace(/^\/local\//, "www/"));
  for (const views of Object.values(example.views)) {
    for (const layout of Object.values(views)) {
      for (const layer of elements(layout.elements)) {
        const action = layer.tap_action;
        if (action?.navigation_path) expect(example.views[action.navigation_path]).toBeDefined();
        const targets = action?.target?.entity_id;
        if (targets) for (const entity of [targets].flat()) expect(example.states[entity], entity).toBeDefined();
        if (layer.entity) expect(example.states[layer.entity], layer.entity).toBeDefined();
      }
    }
  }
  const stillFiles = Object.values(example.stillImages);
  if (d.slug !== "rooms") expect(stillFiles.length).toBeGreaterThan(0);
  for (const [animated, still] of Object.entries(example.stillImages)) {
    expect(readFileSync(file(animated)).subarray(0, 100).includes("ANIM"), animated).toBe(true);
    expect(readFileSync(file(still)).subarray(0, 100).includes("ANIM"), still).toBe(false);
  }
});

it.each(["phone", "tablet"] as const)("runs the actual Side A transport and volume actions on a %s", device => {
  const side = loadExample("sidea");
  const start = side.states;
  const tap = (title: string, states = start) =>
    perform(states, side.views.home[device].elements.find(layer => layer.title === title)!.tap_action!);
  const phone = device === "phone";
  expect(picture(side, start, phone)).toContain("record-day.webp");
  expect(picture(side, start, phone, "home", false)).toContain("record-day-still.webp");
  const paused = tap("Play or pause the record");
  const html = picture(side, paused, phone);
  expect(html).toContain("rest-day.webp");
  expect(html).not.toContain("levels-day.webp");
  expect(tap("Play or pause", paused)["media_player.den"].state).toBe("playing");
  const next = tap("Next track");
  expect(picture(side, next, phone)).toContain("Soft Focus");
  expect(tap("Previous track", next)["media_player.den"].attributes.media_title).toBe("Tangerine Sky");
  expect(tap("Volume up")["media_player.den"].attributes.volume_level).toBe(0.65);
  expect(tap("Volume down")["media_player.den"].attributes.volume_level).toBe(0.45);
  expect(start["media_player.den"].attributes.volume_level).toBe(0.55);
});

it.each([
  { slug: "forma", player: "media_player.stereo", edges: [0.325, 0.625], rooms: ["living", "bedroom", "kitchen", "studio"] },
  { slug: "sidea", player: "media_player.den", edges: Array.from({ length: 10 }, (_, i) => (10 * i + 5) / 100), rooms: ["home"] },
] as const)("selects exactly one $slug volume indicator on both sides of each boundary", ({ slug, player, edges, rooms }) => {
  const { states, views } = loadExample(slug);
  for (const room of rooms) {
    for (const device of ["phone", "tablet"] as const) {
      const indicators = views[room][device].elements.filter(layer =>
        layer.conditions?.some(c => c.entity === player && c.attribute === "volume_level"));
      expect(indicators).toHaveLength(edges.length + 1);
      const selected = (volume_level: number | "unavailable") => {
        const home = update(states, player, "playing", { volume_level });
        return indicators.flatMap((layer, i) => matches(layer.conditions!, home, device === "phone") ? [i] : []);
      };
      expect(selected("unavailable")).toEqual([]);
      expect(selected(0)).toEqual([0]);
      expect(selected(1)).toEqual([edges.length]);
      edges.forEach((edge, i) => {
        expect(selected(edge - Number.EPSILON)).toEqual([i]);
        expect(selected(edge)).toEqual([i + 1]);
        expect(selected(edge + Number.EPSILON)).toEqual([i + 1]);
      });
    }
  }
});

it("Opal changes temperature without changing its fan or the initial preset", () => {
  const opal = loadExample("opal");
  const set = opal.views.home.phone.elements.find(layer => layer.title === "Set 23 degrees")!;
  const hotter = perform(opal.states, set.tap_action!);
  expect(hotter["climate.living"].attributes.temperature).toBe(23);
  expect(opal.states["climate.living"].attributes.temperature).toBe(21);
  expect(picture(opal, hotter, true)).toContain("blades-day.webp");
  expect(picture(opal, toggle(hotter, "fan.living"), true)).not.toContain("blades-day.webp");
});

it("updates room counts, media and energy from the controls in the downloaded dashboards", () => {
  function tap(d: Example, view: string, name: string, start = d.states) {
    const el = elements(d.views[view].tablet.elements).find(layer => layer.title === name)!;
    return el.tap_action!.action === "toggle" ? toggle(start, el.entity!) : perform(start, el.tap_action!);
  }
  const post = loadExample("postmark");
  const off = tap(post, "home", "All lights off");
  expect(off["sensor.lights_on"].state).toBe("0");
  expect(post.states["sensor.lights_on"].state).toBe("3");
  expect(tap(post, "home", "Stop all fans")["sensor.fans_on"].state).toBe("0");
  expect(tap(post, "home", "Close all blinds")["sensor.blinds_open"].state).toBe("0");
  expect(tap(post, "home", "Open all blinds")["sensor.blinds_open"].state).toBe("4");
  const harbor = loadExample("harbor");
  const charging = tap(harbor, "power", "Toggle car charger");
  expect(charging["sensor.demand_kw"].state).toBe("5.0");
  expect(harbor.states["sensor.demand_kw"].state).toBe("1.4");
  const forma = loadExample("forma");
  expect(tap(forma, "studio", "Volume 80%")["media_player.stereo"].attributes.volume_level).toBe(0.8);
  expect(tap(forma, "studio", "Next")["media_player.stereo"].attributes.media_artist).toBe("Koko Pier");
  const night = loadExample("nightshift");
  const asleep = tap(night, "home", "Good night scene");
  expect(asleep["sensor.lights_on"].state).toBe("0");
  expect(asleep["fan.bedroom"].state).toBe("on");
  const paused = tap(night, "home", "Pause vacuum");
  expect(paused["vacuum.pip"].state).toBe("paused");
  expect(tap(night, "home", "Start vacuum", paused)["vacuum.pip"].state).toBe("cleaning");
});
