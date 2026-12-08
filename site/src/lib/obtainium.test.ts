import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { FRAMES, frameById, frames } from "./frames";
import {
  OBTAINIUM_REDIRECT,
  obtainiumConfig,
  obtainiumDeepLink,
  obtainiumLink,
  obtainiumRedirectUrl,
  type ObtainiumAdditionalSettings,
} from "./obtainium";

/** Mirrors Obtainium's ApkFilterService.filterApksByArch (lib/services/apk_filter_service.dart). */
function filterApksByArch(assets: string[], deviceAbis: string[]): string[] {
  if (assets.length <= 1) return assets;
  const aliases: Record<string, string[]> = {
    "arm64-v8a": ["aarch64", "arm64"],
    "armeabi-v7a": ["armv7", "armeabi"],
    x86_64: ["x64"],
  };
  for (const abi of deviceAbis) {
    const re = new RegExp(`.*(?:${[abi, ...(aliases[abi] ?? [])].join("|")}).*`, "i");
    const matches = assets.filter((name) => re.test(name));
    if (matches.length > 0 && matches.length < assets.length) return matches;
  }
  return assets;
}

describe("obtainiumConfig", () => {
  const config = obtainiumConfig(frames);
  const settings = JSON.parse(config!.additionalSettings) as ObtainiumAdditionalSettings;

  it("derives the generic-android release line from frame.json", () => {
    expect(config).toBeDefined();
    expect(config?.id).toBe("dev.glassworks.generic_android");
    expect(config?.url).toBe("https://github.com/GlassworksHQ/glassworks");
    expect(config?.author).toBe("GlassworksHQ");
    expect(config?.name).toBe("Glassworks");
    expect(settings).toEqual({
      fallbackToOlderReleases: true,
      filterReleaseTitlesByRegEx: "^Glassworks for generic Android \\d",
      versionExtractionRegEx: "^generic-android-v(\\d+\\.\\d+\\.\\d+.*)$",
      matchGroupToUse: "1",
      apkFilterRegEx: "^glassworks-generic-android-(?!legacy-).*\\.apk$",
      autoApkFilterByArch: true,
    });
  });

  it("matches only generic-android release titles across all Glassworks release lines", () => {
    const titleRe = new RegExp(settings.filterReleaseTitlesByRegEx);
    expect(titleRe.test("Glassworks for generic Android 1.0.0")).toBe(true);
    expect(titleRe.test("Glassworks for generic Android 1.0.9 beta")).toBe(true);
    expect(titleRe.test("Glassworks for generic Android 12.34.56")).toBe(true);

    // Other release streams published in GlassworksHQ/glassworks must be ignored.
    expect(titleRe.test("Glassworks for generic Android, legacy build 1.0.0")).toBe(false);
    expect(titleRe.test("Glassworks for generic Android, legacy build 1.0.9 beta")).toBe(false);
    expect(titleRe.test("Glassworks for the Aqara S1 Plus 1.0.0")).toBe(false);
    expect(titleRe.test("Glassworks for the Shelly Wall Display XL 0.2.0")).toBe(false);
    expect(titleRe.test("Shelly Wall Display XL frame 0.2.0")).toBe(false);
    expect(titleRe.test("Shelly Wall Display XL overlays v1.0.0")).toBe(false);
    expect(titleRe.test("glassworks_verify v2.0.0 (hybrid Ed25519 + SLH-DSA)")).toBe(false);
    expect(titleRe.test("voice 0.2.0")).toBe(false);
  });

  it("extracts the Android versionName cleanly from generic-android-v* tags", () => {
    const verRe = new RegExp(settings.versionExtractionRegEx);
    const group = Number(settings.matchGroupToUse);
    expect("generic-android-v1.0.0".match(verRe)?.[group]).toBe("1.0.0");
    expect("generic-android-v1.0.9".match(verRe)?.[group]).toBe("1.0.9");
    expect("generic-android-v2.1.0-beta.1".match(verRe)?.[group]).toBe("2.1.0-beta.1");
    expect("generic-android-legacy-v1.0.0".match(verRe)).toBeNull();
    expect("aqara-s1-plus-v1.0.0".match(verRe)).toBeNull();
  });

  it("filters APK assets to generic-android and auto-selects arm64-v8a vs armeabi-v7a", () => {
    const apkRe = new RegExp(settings.apkFilterRegEx);
    const releaseAssets = [
      "glassworks-generic-android-arm64-v8a-1.0.0.apk",
      "glassworks-generic-android-arm64-v8a-1.0.0.apk.sha256",
      "glassworks-generic-android-armeabi-v7a-1.0.0.apk",
      "glassworks-generic-android-armeabi-v7a-1.0.0.apk.sha256",
    ];
    const matched = releaseAssets.filter((name) => apkRe.test(name));
    expect(matched).toEqual([
      "glassworks-generic-android-arm64-v8a-1.0.0.apk",
      "glassworks-generic-android-armeabi-v7a-1.0.0.apk",
    ]);

    // Never matches legacy or other frames' APKs.
    expect(apkRe.test("glassworks-generic-android-legacy-arm64-v8a-1.0.0.apk")).toBe(false);
    expect(apkRe.test("glassworks-generic-android-legacy-armeabi-v7a-1.0.0.apk")).toBe(false);
    expect(apkRe.test("s1-kiosk-arm64-v8a-1.0.0.apk")).toBe(false);
    expect(apkRe.test("glassworks-shelly-wall-display-xl-arm64-v8a-0.2.0.apk")).toBe(false);

    // Obtainium's autoApkFilterByArch selects the right ABI on both 64-bit and 32-bit devices.
    expect(filterApksByArch(matched, ["arm64-v8a", "armeabi-v7a", "armeabi"])).toEqual([
      "glassworks-generic-android-arm64-v8a-1.0.0.apk",
    ]);
    expect(filterApksByArch(matched, ["armeabi-v7a", "armeabi"])).toEqual([
      "glassworks-generic-android-armeabi-v7a-1.0.0.apk",
    ]);
  });

  it("round-trips cleanly through apps.obtainium.imranr.dev/redirect double-decoding", () => {
    const redirect = obtainiumRedirectUrl(config!);
    expect(redirect.startsWith(`${OBTAINIUM_REDIRECT}?r=`)).toBe(true);

    // Exact logic from apps.obtainium.imranr.dev/src/pages/redirect.astro:
    const parsed = new URL(redirect);
    const r = parsed.searchParams.get("r");
    expect(r).toBe(obtainiumDeepLink(config!));
    expect(r?.startsWith("obtainium://app/")).toBe(true);
    const decoded = JSON.parse(decodeURIComponent(r!.replace("obtainium://app/", "")));
    expect(decoded).toEqual(config);
    expect(JSON.parse(decoded.additionalSettings)).toEqual(settings);
  });
});

describe("obtainiumLink", () => {
  it("applies to generic-android and tested devices running it, not dedicated or legacy frames", () => {
    expect(obtainiumLink(frameById("generic-android")!)?.config.id).toBe("dev.glassworks.generic_android");
    expect(obtainiumLink(frameById("google-pixel-tablet")!)?.config.id).toBe("dev.glassworks.generic_android");
    expect(obtainiumLink(frameById("samsung-galaxy-tab-a-10-1-2016")!)?.config.id).toBe("dev.glassworks.generic_android");

    expect(obtainiumLink(frameById("aqara-s1-plus")!)).toBeUndefined();
    expect(obtainiumLink(frameById("lululemon-mirror")!)).toBeUndefined();
    expect(obtainiumLink(frameById("shelly-wall-display-xl")!)).toBeUndefined();
  });

  it("matches the 1-tap Obtainium link in frames/generic-android/README.md", () => {
    const readme = fs.readFileSync(path.join(FRAMES, "generic-android", "README.md"), "utf8");
    const expected = obtainiumLink(frameById("generic-android")!)!.href;
    expect(readme).toContain(`(${expected})`);
  });
});
