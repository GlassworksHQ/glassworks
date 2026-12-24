import type { FrameDesign } from "@glassworks/frame-card";
import { frames } from "./frames";
import { links } from "./links";

/**
 * Obtainium app configuration for Glassworks for generic Android (Android 8+,
 * `dev.glassworks.generic_android`), derived from `frames/generic-android/design/frame.json`
 * so the package ID, release title prefix, tag prefix, and APK asset filter never drift
 * from the release workflow.
 *
 * Obtainium itself requires Android 8+ (minSdk 26), so only the modern `generic-android`
 * release line is offered—never the Android 6–7 legacy build or dedicated-hardware frames.
 */
export const OBTAINIUM_REDIRECT = "https://apps.obtainium.imranr.dev/redirect";

const GENERIC_LINE = "generic-android";
const GITHUB_OWNER = "GlassworksHQ";

export interface ObtainiumAdditionalSettings {
  fallbackToOlderReleases: true;
  filterReleaseTitlesByRegEx: string;
  versionExtractionRegEx: string;
  matchGroupToUse: string;
  apkFilterRegEx: string;
  autoApkFilterByArch: true;
}

export interface ObtainiumAppConfig {
  id: string;
  url: string;
  author: string;
  name: string;
  additionalSettings: string;
}

const escapeRegex = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

function genericReleaseLine(list: FrameDesign[]) {
  for (const f of list) {
    const line = f.release?.lines?.[GENERIC_LINE];
    if (line) return { frame: f, line };
  }
  return undefined;
}

/**
 * Builds the Obtainium import payload for `dev.glassworks.generic_android` from
 * `frames/generic-android/design/frame.json`.
 */
export function obtainiumConfig(list: FrameDesign[] = frames): ObtainiumAppConfig | undefined {
  const found = genericReleaseLine(list);
  const pkg = found?.line.package;
  if (!found || !pkg) return undefined;
  const { frame, line } = found;

  const tagPrefix = line.tag.split("{version}")[0];
  const assetTemplate = line.assets["*"] ?? Object.values(line.assets)[0];
  if (!tagPrefix || !assetTemplate) return undefined;
  const assetPrefix = assetTemplate.split("{abi}")[0];

  // Exclude sibling release lines whose asset prefix extends this one (e.g. generic-android-legacy).
  const siblingSuffixes = Object.entries(frame.release?.lines ?? {})
    .filter(([key]) => key !== GENERIC_LINE)
    .map(([, other]) => (other.assets["*"] ?? Object.values(other.assets)[0] ?? "").split("{abi}")[0])
    .filter((prefix) => prefix.startsWith(assetPrefix) && prefix.length > assetPrefix.length)
    .map((prefix) => escapeRegex(prefix.slice(assetPrefix.length)));

  const exclude = siblingSuffixes.length > 0 ? `(?!${siblingSuffixes.join("|")})` : "";

  const settings: ObtainiumAdditionalSettings = {
    fallbackToOlderReleases: true,
    // Obtainium's filterReleaseTitlesByRegEx matches the GitHub release title (`name`), not `tag_name`.
    filterReleaseTitlesByRegEx: `^${escapeRegex(line.title)} \\d`,
    versionExtractionRegEx: `^${escapeRegex(tagPrefix)}(\\d+\\.\\d+\\.\\d+.*)$`,
    matchGroupToUse: "1",
    apkFilterRegEx: `^${escapeRegex(assetPrefix)}${exclude}.*\\.apk$`,
    autoApkFilterByArch: true,
  };

  return {
    id: pkg,
    url: links.s1,
    author: GITHUB_OWNER,
    name: "Glassworks",
    additionalSettings: JSON.stringify(settings),
  };
}

/** Bare `obtainium://app/...` deep link for devices with Obtainium installed. */
export function obtainiumDeepLink(config: ObtainiumAppConfig): string {
  return `obtainium://app/${encodeURIComponent(JSON.stringify(config))}`;
}

/**
 * Web redirect URL via Obtainium's official redirect handler: attempts the `obtainium://`
 * deep link and falls back cleanly to download/manual instructions if Obtainium isn't installed.
 */
export function obtainiumRedirectUrl(config: ObtainiumAppConfig): string {
  return `${OBTAINIUM_REDIRECT}?r=${encodeURIComponent(obtainiumDeepLink(config))}`;
}

/**
 * 1-tap Obtainium install link for frames that run the Android 8+ `generic-android` app
 * (Generic Android itself and tested devices based on it).
 */
export function obtainiumLink(
  f: FrameDesign,
  list: FrameDesign[] = frames,
): { href: string; deepLink: string; config: ObtainiumAppConfig } | undefined {
  if (!f.release?.app?.includes(GENERIC_LINE)) return undefined;
  const config = obtainiumConfig(list);
  if (!config) return undefined;
  const deepLink = obtainiumDeepLink(config);
  return { href: obtainiumRedirectUrl(config), deepLink, config };
}
