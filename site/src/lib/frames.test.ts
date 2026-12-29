import type { FrameDesign } from "@glassworks/frame-card";
import { describe, expect, it } from "vitest";
import { frameSeo, hardwareTier, ratingText, tierLabel } from "./frameText";
import { textFor } from "../i18n/text";
import { downloadLink, frameById, frames, heroPanel, installLink } from "./frames";

const fake = (id: string, extra: Partial<FrameDesign>) => ({ id, name: id, install: {}, ...extra }) as FrameDesign;

const t = textFor("en");

describe("heroPanel", () => {
  it("opens on the S1, with Kiln's page for it", () => {
    const hero = heroPanel(frames);
    expect(hero?.frame.id).toBe("aqara-s1-plus");
    expect(hero?.frame.name).toBe("Aqara S1 Plus");
    expect(hero?.href).toBe("https://kiln.glassworks.dev/aqara-s1-plus");
    expect(hero?.page).toBe("/frames/aqara-s1-plus");
  });

  it("needs both a render and a Kiln install", () => {
    const noRender = fake("no-render", { kiln: "/no-render" });
    const ownInstaller = fake("own-installer", { render: "render.webp", install: { href: "https://example.com/" } as FrameDesign["install"] });
    const both = fake("both", { render: "render.webp", kiln: "/both" });
    expect(heroPanel([noRender, ownInstaller, both])?.frame.id).toBe("both");
    expect(heroPanel([noRender, ownInstaller])).toBeUndefined();
  });
});

describe("installLink", () => {
  it("keeps the NXP Mirror 1.1 installer separate from the original Qualcomm Mirror installer", () => {
    const nxp = frameById("lululemon-mirror-1.1")!;
    expect(nxp.status).toBe("alpha");
    expect(installLink(nxp)?.href).toBe("https://kiln.glassworks.dev/lululemon-mirror-1.1");
    expect(downloadLink(nxp)).toBeUndefined();
    expect(installLink(frameById("lululemon-mirror")!)?.href).toBe("https://kiln.glassworks.dev/lululemon-mirror");
  });

  it("sends a tested device to its base's Kiln page, as Kiln's picker does", () => {
    const base = fake("base", { kiln: "/base" });
    const tested = fake("tested", { kind: "tested", base: "base" } as Partial<FrameDesign>);
    expect(installLink(tested, [base, tested])).toEqual({ href: "https://kiln.glassworks.dev/base", kiln: true });
    expect(installLink(fake("alone", {}), [base])).toBeUndefined();
    expect(installLink(frameById("google-pixel-tablet")!)?.href).toBe("https://kiln.glassworks.dev/android");
    expect(installLink(frameById("samsung-galaxy-tab-a-10-1-2016")!)?.href).toBe("https://kiln.glassworks.dev/android");
  });
});

describe("downloadLink", () => {
  it("links Kiln's on-device download page for generic Android and the tested devices on it", () => {
    expect(downloadLink(frameById("generic-android")!)?.href).toBe("https://kiln.glassworks.dev/android/tablet");
    expect(downloadLink(frameById("google-pixel-tablet")!)?.href).toBe("https://kiln.glassworks.dev/android/tablet");
  });

  it("has none for a frame whose installer declares no on-device page", () => {
    expect(downloadLink(frameById("aqara-s1-plus")!)).toBeUndefined();
    expect(downloadLink(fake("alone", {}))).toBeUndefined();
  });
});


describe("public device tiers", () => {
  it("keeps the Android app separate and distinguishes verified installs from community reports", () => {
    expect(hardwareTier(frameById("generic-android")!)).toBeNull();
    expect(tierLabel(t, frameById("google-pixel-tablet")!)).toBe("Frame");
    expect(tierLabel(t, frameById("samsung-galaxy-tab-a-10-1-2016")!)).toBe("Tested");
    expect(tierLabel(t, frameById("aqara-s1-plus")!)).toBe("Full device frame");
  });
});

describe("frame install copy and specs", () => {
  it("omits a Root row from every frame's hardware specs and softens the system access rating", () => {
    for (const f of frames) {
      expect(f.specs.map((sp) => sp.label), f.id).not.toContain("Root");
    }
    expect(t("rating.root")).toBe("System access");
    expect(ratingText(t, "root", "required")).toBe("Handled by Kiln");
    expect(ratingText(t, "root", "yes")).toBe("Handled by Kiln");
    expect(ratingText(t, "root", "none")).toBe("Not needed");
  });

  it("highlights the Shelly Wall Display XL's bezel buttons and LEDs", () => {
    const shelly = frameById("shelly-wall-display-xl")!;
    const buttons = shelly.specs.find((sp) => sp.label === "Buttons");
    expect(buttons?.value).toMatch(/4 physical bezel buttons.*LEDs/i);
  });

  it("gives the Mirror 1.1 page a plain-language search description and points Gen 1 owners to Mirror 1.1", () => {
    const nxp = frameById("lululemon-mirror-1.1")!;
    const seo = frameSeo(t, "en", nxp);
    expect(seo.description).toMatch(/Android 10.*no Raspberry Pi needed/i);
    expect(seo.description.indexOf("no Raspberry Pi needed.") + "no Raspberry Pi needed.".length).toBeLessThanOrEqual(160);
    expect(t("device.mirror.notice")).toMatch(/Mirror 1\.1/i);
    expect(t("device.mirror.notice")).not.toMatch(/Only the original Qualcomm MSM8916 model is supported/i);
  });
});
