import fs from "node:fs";
import path from "node:path";
import { CAPABILITIES, PANE_ALIASES, PANE_IDS, RATING_KEYS, agentProblems, creditProblems, keyProblems, kindProblems, testedProblems, type FrameDesign, type Stage } from "@glassworks/frame-card";

/*
 * The frame catalog: every `frames/<id>/design/frame.json` in this repo, read at build time (the
 * site runs from site/, so they are in ../frames). Kiln reads the same files, and the card that draws them
 * is the same package, so the site, Kiln and the data can't drift. A new frame appears here in the
 * same commit; nothing is written by hand in site/.
 */
export const FRAMES = path.join(process.cwd(), "../frames");

/** Kiln's site: a frame's `kiln` route is relative to it. */
export const KILN = "https://kiln.glassworks.dev";

/* shipping stages first, then the planned ones; by name within a stage */
const ORDER: Record<Stage, number> = { stable: 0, beta: 1, alpha: 2, development: 3, planned: 4 };

/*
 * frame.json is written by hand, so the fields every page relies on are checked when it is read:
 * a bad file fails the build here, naming the file, instead of crashing a page later.
 */
function check(file: string, f: FrameDesign, id: string, all: FrameDesign[]) {
  const bad = (why: string) => {
    throw new Error(`${file}: ${why} (format: frames/README.md)`);
  };
  if (f.id !== id) bad(`id "${f.id}" isn't its folder's name "${id}"`);
  // only FrameDesign's own fields: a stray `serial` or a misspelt key fails here
  const keys = keyProblems(f);
  if (keys.length) bad(keys.join("; "));
  if (!(f.status in ORDER)) bad(`status "${f.status}" isn't one of ${Object.keys(ORDER).join(", ")}`);
  // full frame, device frame or tested device; a tested device names the frame it installs as (#403)
  const kind = kindProblems(f, all);
  if (kind.length) bad(kind.join("; "));
  // a tested device says who tested it and on what (issue 700)
  const tested = testedProblems(f);
  if (tested.length) bad(tested.join("; "));
  // it rates only panes that exist (a pane it doesn't rate is worked out from `provides`; issue 231)
  for (const [p, r] of Object.entries(f.panes ?? {})) {
    if (!PANE_IDS.includes(p) && !(p in PANE_ALIASES)) bad(`panes.${p}: no pane has that id`);
    if (!r?.support) bad(`panes.${p}.support is missing`);
  }
  for (const c of f.provides ?? []) if (!(c in CAPABILITIES)) bad(`provides: "${c}" isn't a capability word`);
  for (const r of RATING_KEYS) if (!f.ratings?.[r]?.value) bad(`ratings.${r} is missing`);
  // its frame agent's capabilities, in the spec's words (docs/frame-agent.md)
  const agent = agentProblems(f);
  if (agent.length) bad(agent.join("; "));
  // a credit names who, links them and their project, and says what we use (frames/README.md#credits)
  const credits = creditProblems(f);
  if (credits.length) bad(credits.join("; "));
  // a route on Kiln: resolved against it, it must stay there ("//host/x" or "/\\host" would leave)
  if (f.kiln && (!f.kiln.startsWith("/") || new URL(f.kiln, KILN).origin !== new URL(KILN).origin)) {
    bad(`kiln "${f.kiln}" should be a route on ${KILN}, starting with a single /`);
  }
  if (f.install?.href && !URL.canParse(f.install.href)) bad(`install.href "${f.install.href}" should be a full URL`);
  if (f.install?.href && !/^https?:$/.test(new URL(f.install.href).protocol)) bad(`install.href "${f.install.href}" should be http(s)`);
  // the render is served from /frames/<id>/render.webp: a .webp next to frame.json, nothing else
  if (f.render && (!/^[\w-]+\.webp$/.test(f.render) || !fs.existsSync(path.join(path.dirname(file), f.render)))) {
    bad(`render "${f.render}" should be a .webp file next to frame.json`);
  }
}

const file = (id: string) => path.join(FRAMES, id, "design", "frame.json");

function load(): FrameDesign[] {
  const ids = fs
    .readdirSync(FRAMES, { withFileTypes: true })
    .filter((e) => e.isDirectory() && fs.existsSync(file(e.name)))
    .map((e) => e.name);
  const all = ids.map((id) => JSON.parse(fs.readFileSync(file(id), "utf8")) as FrameDesign);
  all.forEach((f, i) => check(file(ids[i]!), f, ids[i]!, all));
  return all.sort((a, b) => ORDER[a.status] - ORDER[b.status] || a.name.localeCompare(b.name, "en"));
}

export const frames: FrameDesign[] = load();

/**
 * The frames the site's device lists show. A tested device runs the generic Android app as it is, so Generic Android
 * stands for it there; it keeps its own page.
 */
export const listedFrames = frames.filter((f) => f.kind !== "tested");

export const frameById = (id: string) => frames.find((f) => f.id === id);

/**
 * Where to install it, and whether that is Kiln: Kiln's page for the frame whenever it installs from
 * Kiln (a tested device's is its base's, as in Kiln's picker), else `install.href`, the frame's own installer.
 */
export function installLink(f: FrameDesign, list: FrameDesign[] = frames): { href: string; kiln: boolean } | undefined {
  const route = f.kiln ?? (f.kind === "tested" && f.base ? list.find((x) => x.id === f.base)?.kiln : undefined);
  if (route) return { href: new URL(route, KILN).href, kiln: true };
  // the parsed URL, so a value like "https:host" can never resolve against this site
  return f.install.href ? { href: new URL(f.install.href).href, kiln: false } : undefined;
}

/**
 * Kiln's page that downloads the app's APK from the device's own browser, no computer (installer.json `onDevice`,
 * /android/tablet for generic Android): for a frame that installs from Kiln and declares one, or a tested device whose
 * base does. Kiln picks the build there (32 or 64-bit, or the legacy build for Android 6 and 7), so this links the page,
 * never one APK.
 */
export function downloadLink(f: FrameDesign, list: FrameDesign[] = frames): { href: string } | undefined {
  const owner = f.kiln ? f : f.kind === "tested" && f.base ? list.find((x) => x.id === f.base) : undefined;
  if (!owner?.kiln) return undefined;
  let installer: { onDevice?: { route?: string } };
  try {
    installer = JSON.parse(fs.readFileSync(path.join(FRAMES, owner.id, "design", "installer.json"), "utf8"));
  } catch {
    return undefined;
  }
  const route = installer.onDevice?.route;
  if (!route) return undefined;
  return { href: new URL(`${owner.kiln.replace(/\/+$/, "")}/${route}`, KILN).href };
}

/** The home page's hero panel: a frame, its Kiln page and its page here. */
export type HeroPanel = { frame: FrameDesign; href: string; page: string };

/**
 * The frame the home page opens on: the first in catalog order (furthest along first) that has a
 * render to show and installs from Kiln, so the hero's Install button always leads to Kiln.
 */
export function heroPanel(list: FrameDesign[] = frames): HeroPanel | undefined {
  for (const f of list) {
    const install = installLink(f, list);
    if (f.render && install?.kiln) return { frame: f, href: install.href, page: `/frames/${f.id}` };
  }
  return undefined;
}
