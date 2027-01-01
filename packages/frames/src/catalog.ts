// Every frame Kiln lists, from its design data (frames/<id>/design: frame.json, the format in frames/README.md, and
// installer.json, the format in docs/design/kiln/frames-as-data.md). Only JSON and images: the picker, the routes and
// the release route read it without loading any frame's code. kiln.ts loads that, for the frames in ENGINE.
import { enginePublished, type FrameDesign } from '@glassworks/frame-card';
import { gradeSummary, type Rubric, type Summary } from '../../../tools/perf/grade';
import rubricJson from '../../../tools/perf/page/rubric.json';
import amazonFireTablet from '../../../frames/amazon-fire-tablet/design/frame.json';
import amazonFireTabletInstaller from '../../../frames/amazon-fire-tablet/design/installer.json';
import amazonFireTabletRender from '../../../frames/amazon-fire-tablet/design/render.webp';
import apolosignCalendar from '../../../frames/apolosign-calendar/design/frame.json';
import apolosignCalendarInstaller from '../../../frames/apolosign-calendar/design/installer.json';
import apolosignCalendarRender from '../../../frames/apolosign-calendar/design/render.webp';
import s1PlusClarity from '../../../frames/aqara-s1-plus/clarity/clarity.json';
import s1PlusVitroClarity from '../../../frames/aqara-s1-plus/clarity/vitro/clarity.json';
import s1Plus from '../../../frames/aqara-s1-plus/design/frame.json';
import s1PlusInstaller from '../../../frames/aqara-s1-plus/design/installer.json';
import s1PlusRender from '../../../frames/aqara-s1-plus/design/render.webp';
import dahuaVth5341gVitroClarity from '../../../frames/dahua-vth5341g/clarity/vitro/clarity.json';
import dahuaVth5341g from '../../../frames/dahua-vth5341g/design/frame.json';
import dahuaVth5341gInstaller from '../../../frames/dahua-vth5341g/design/installer.json';
import dahuaVth5341gRender from '../../../frames/dahua-vth5341g/design/render.webp';
import genericAndroid from '../../../frames/generic-android/design/frame.json';
import genericAndroidInstaller from '../../../frames/generic-android/design/installer.json';
import genericAndroidRender from '../../../frames/generic-android/design/render.webp';
import pixelTabletClarity from '../../../frames/google-pixel-tablet/clarity/clarity.json';
import pixelTabletVitroClarity from '../../../frames/google-pixel-tablet/clarity/vitro/clarity.json';
import pixelTablet from '../../../frames/google-pixel-tablet/design/frame.json';
import pixelTabletRender from '../../../frames/google-pixel-tablet/design/render.webp';
import mirrorClarity from '../../../frames/lululemon-mirror/clarity/clarity.json';
import mirrorVitroClarity from '../../../frames/lululemon-mirror/clarity/vitro/clarity.json';
import mirror from '../../../frames/lululemon-mirror/design/frame.json';
import mirrorInstaller from '../../../frames/lululemon-mirror/design/installer.json';
import mirrorRender from '../../../frames/lululemon-mirror/design/render.webp';
import mirrorV11 from '../../../frames/lululemon-mirror-1.1/design/frame.json';
import mirrorV11Installer from '../../../frames/lululemon-mirror-1.1/design/installer.json';
import mirrorV11Render from '../../../frames/lululemon-mirror-1.1/design/render.webp';
import metaPortal from '../../../frames/meta-portal/design/frame.json';
import metaPortalInstaller from '../../../frames/meta-portal/design/installer.json';
import metaPortalRender from '../../../frames/meta-portal/design/render.webp';
import metaPortalGo from '../../../frames/meta-portal-go/design/frame.json';
import metaPortalGoInstaller from '../../../frames/meta-portal-go/design/installer.json';
import metaPortalGoRender from '../../../frames/meta-portal-go/design/render.webp';
import metaPortalPlus from '../../../frames/meta-portal-plus/design/frame.json';
import metaPortalPlusInstaller from '../../../frames/meta-portal-plus/design/installer.json';
import metaPortalPlusRender from '../../../frames/meta-portal-plus/design/render.webp';
import galaxyTabA2016 from '../../../frames/samsung-galaxy-tab-a-10-1-2016/design/frame.json';
import galaxyTabA2016Render from '../../../frames/samsung-galaxy-tab-a-10-1-2016/design/render.webp';
import galaxyTabA2019 from '../../../frames/samsung-galaxy-tab-a-10-1-2019/design/frame.json';
import galaxyTabA2019Render from '../../../frames/samsung-galaxy-tab-a-10-1-2019/design/render.webp';
import shellyX1i from '../../../frames/shelly-wall-display-x1i/design/frame.json';
import shellyX1iInstaller from '../../../frames/shelly-wall-display-x1i/design/installer.json';
import shellyX1iRender from '../../../frames/shelly-wall-display-x1i/design/render.webp';
import shellyX2iClarity from '../../../frames/shelly-wall-display-x2i/clarity/clarity.json';
import shellyX2iVitroClarity from '../../../frames/shelly-wall-display-x2i/clarity/vitro/clarity.json';
import shellyX2i from '../../../frames/shelly-wall-display-x2i/design/frame.json';
import shellyX2iInstaller from '../../../frames/shelly-wall-display-x2i/design/installer.json';
import shellyX2iRender from '../../../frames/shelly-wall-display-x2i/design/render.webp';
import shellyXlClarity from '../../../frames/shelly-wall-display-xl/clarity/clarity.json';
import shellyXlVitroClarity from '../../../frames/shelly-wall-display-xl/clarity/vitro/clarity.json';
import shellyXl from '../../../frames/shelly-wall-display-xl/design/frame.json';
import shellyXlInstaller from '../../../frames/shelly-wall-display-xl/design/installer.json';
import shellyXlRender from '../../../frames/shelly-wall-display-xl/design/render.webp';
import nspanelPro120 from '../../../frames/sonoff-nspanel-pro-120/design/frame.json';
import nspanelPro120Installer from '../../../frames/sonoff-nspanel-pro-120/design/installer.json';
import nspanelPro120Render from '../../../frames/sonoff-nspanel-pro-120/design/render.webp';
import nspanelProGen2 from '../../../frames/sonoff-nspanel-pro-gen2/design/frame.json';
import nspanelProGen2Installer from '../../../frames/sonoff-nspanel-pro-gen2/design/installer.json';
import nspanelProGen2Render from '../../../frames/sonoff-nspanel-pro-gen2/design/render.webp';

export const FRAMES = [s1Plus, mirror, genericAndroid, pixelTablet, galaxyTabA2016, galaxyTabA2019, shellyXl, shellyX1i, shellyX2i, nspanelPro120, nspanelProGen2, mirrorV11, apolosignCalendar, metaPortal, metaPortalPlus, metaPortalGo, amazonFireTablet, dahuaVth5341g] as FrameDesign[];

/**
 * The frame whose install a frame uses: its own, or for a tested device (`kind` tested), its `base`'s. A tested device
 * has no recipe of its own (frame-card kindProblems); it installs as its base does.
 */
export const installsAs = (f: Pick<FrameDesign, 'id' | 'kind' | 'base'>): string => (f.kind === 'tested' && f.base ? f.base : f.id);

/** Where Kiln installs a frame: its `kiln` route, or a tested device's base's. Undefined where Kiln doesn't. */
export const kilnRoute = (f: Pick<FrameDesign, 'id' | 'kind' | 'base' | 'kiln'>): string | undefined =>
  f.kiln ?? (f.kind === 'tested' ? FRAMES.find((x) => x.id === installsAs(f))?.kiln : undefined);

/** An image import's URL: Next gives `{ src }`, Vite (the tests) a string. */
const url = (m: string | { src: string }) => (typeof m === 'string' ? m : m.src);

/** Each frame's render (frame.json `render`, made by tools/showcase/render.mjs), by frame id. */
export const RENDERS: Record<string, string> = {
  [s1Plus.id]: url(s1PlusRender),
  [mirror.id]: url(mirrorRender),
  [mirrorV11.id]: url(mirrorV11Render),
  [genericAndroid.id]: url(genericAndroidRender),
  [pixelTablet.id]: url(pixelTabletRender),
  [galaxyTabA2016.id]: url(galaxyTabA2016Render),
  [galaxyTabA2019.id]: url(galaxyTabA2019Render),
  [shellyXl.id]: url(shellyXlRender),
  [shellyX1i.id]: url(shellyX1iRender),
  [shellyX2i.id]: url(shellyX2iRender),
  [nspanelPro120.id]: url(nspanelPro120Render),
  [nspanelProGen2.id]: url(nspanelProGen2Render),
  [apolosignCalendar.id]: url(apolosignCalendarRender),
  [metaPortal.id]: url(metaPortalRender),
  [metaPortalPlus.id]: url(metaPortalPlusRender),
  [metaPortalGo.id]: url(metaPortalGoRender),
  [amazonFireTablet.id]: url(amazonFireTabletRender),
  [dahuaVth5341g.id]: url(dahuaVth5341gRender),
};

/** Derived Clarity result for a measured frame (computed from clarity.json + tools/perf/page/rubric.json). */
export type FrameClarity =
  | { state: 'graded'; name: string; grade: string; meaning: string; band: 'ok' | 'mid' | 'bad'; provisional: boolean }
  | { state: 're-measure' | 'not-comparable'; name: string; why: string };

const RUBRIC = rubricJson as unknown as Rubric;
const CLARITY_NAME = RUBRIC.name ?? 'Clarity';
const CLARITY_SCHEMA = 'glassworks.perf-summary/3';
const CLARITY_BAND = (letter: string): 'ok' | 'mid' | 'bad' =>
  letter === 'A+' || letter === 'A' || letter === 'B' ? 'ok' : letter === 'C' || letter === 'D' ? 'mid' : 'bad';

export function deriveClarity(summary: unknown): FrameClarity {
  const s = summary as Summary & { schema?: string };
  const g = gradeSummary(s, RUBRIC);
  if (g.status === 'graded' && s.schema !== CLARITY_SCHEMA) {
    return {
      state: 're-measure',
      name: CLARITY_NAME,
      why: `Measured with an older summary (${s.schema ?? 'unknown'}), before ${CLARITY_NAME} v${RUBRIC.clarity}.`,
    };
  }
  if (g.status === 'graded' && g.grade) {
    return {
      state: 'graded',
      name: CLARITY_NAME,
      grade: g.grade,
      meaning: g.meaning ?? '',
      band: CLARITY_BAND(g.grade),
      provisional: Boolean(g.provisional),
    };
  }
  return {
    state: g.status === 'not-comparable' ? 'not-comparable' : 're-measure',
    name: CLARITY_NAME,
    why: g.why ?? (g.status === 'not-comparable' ? 'Not comparable to other panels.' : 'Needs to be measured again.'),
  };
}

/** Published Clarity summaries, by frame id (tracks every frame with a clarity.json regardless of grading state). */
const PUBLISHED_CLARITY: readonly (readonly [string, unknown])[] = [
  [s1Plus.id, s1PlusClarity],
  [pixelTablet.id, pixelTabletClarity],
  [mirror.id, mirrorClarity],
  [shellyX2i.id, shellyX2iClarity],
  [shellyXl.id, shellyXlClarity],
];

/** Clarity results by frame id, derived from each measured frame's `frames/<id>/clarity/clarity.json`. */
export const CLARITY: Record<string, FrameClarity> = Object.fromEntries(
  PUBLISHED_CLARITY.map(([id, summary]) => [id, deriveClarity(summary)]),
);

/** Frames with a published Clarity result (`frames/<id>/clarity/clarity.json`); kiln/apps/kiln/test/frame-designs.test.ts keeps it true. */
export const MEASURED: ReadonlySet<string> = new Set(PUBLISHED_CLARITY.map(([id]) => id));

/**
 * Vitro's Clarity summaries, by frame id: every `frames/<id>/clarity/vitro/clarity.json` (frame-designs.test.ts keeps
 * the list whole). Each frame's own data says whether its Vitro grade may be shown (frame.json engines, `published`).
 */
const VITRO_SUMMARIES: readonly (readonly [string, unknown])[] = [
  [s1Plus.id, s1PlusVitroClarity],
  [dahuaVth5341g.id, dahuaVth5341gVitroClarity],
  [pixelTablet.id, pixelTabletVitroClarity],
  [mirror.id, mirrorVitroClarity],
  [shellyX2i.id, shellyX2iVitroClarity],
  [shellyXl.id, shellyXlVitroClarity],
];

/** Frames with a Vitro Clarity result, shown or not; kiln/apps/kiln/test/frame-designs.test.ts keeps it true. */
export const VITRO_MEASURED: ReadonlySet<string> = new Set(VITRO_SUMMARIES.map(([id]) => id));

/**
 * Vitro's Clarity results by frame id, only where the frame's frame.json publishes Vitro's grade (glassworks.dev shows
 * the same), and only a summary that says it measured Vitro. The picker shows it beside the frame's own grade.
 */
export const VITRO_CLARITY: Record<string, FrameClarity> = Object.fromEntries(
  VITRO_SUMMARIES.filter(([id, summary]) => {
    const f = FRAMES.find((x) => x.id === id);
    return !!f && enginePublished(f, 'vitro') && (summary as { engine?: string }).engine === 'vitro';
  }).map(([id, summary]) => [id, deriveClarity(summary)]),
);

/** A frame's release line: its tags (`{version}` is the version) and the files a tag may serve (`{abi}`: one per frame.json `abis`). */
export interface Release { line: string; tag: string; assets: string[] }

/**
 * How a flow step reaches the device. `agent`: the frame's own agent on the running device (an in-place install's
 * bundle). `rockusb`: a Rockchip device's RockUSB Loader, through the frame's own USB (kiln-core `FrameUsb`, rockusb.ts).
 */
export const FLOW_TRANSPORTS = ['fel', 'fastboot', 'adb', 'usb', 'agent', 'rockusb', 'serial', 'none'] as const;
export type FlowTransport = (typeof FLOW_TRANSPORTS)[number];

/** Which of the engine's flows runs a flow: whole images, the app alone, or the stock software changed in place. */
export const FLOW_ENGINES = ['image', 'app', 'in-place'] as const;
export type FlowEngine = (typeof FLOW_ENGINES)[number];

/**
 * A way back. `restore-backup`: Kiln's undo routes; `restore-blocks`: the restore image an in-place install kept
 * (`restore`, the file its `in-place` step names) puts back every block it changed. Others are the frame's own words.
 */
export type WayBack = { how: 'restore-blocks'; restore: string } | { how: string; [k: string]: unknown };

/** A flow step as installer.json declares it (docs/design/kiln/frames-as-data.md). `transport` is one of FLOW_TRANSPORTS. */
export interface FlowStep { id: string; route?: string; title?: string; transport?: string; downloads?: readonly string[] }

/** A flow of installer.json. `engine`: which engine flow runs it; `wayBack`: its own, in place of the frame's. */
export interface Flow { steps: FlowStep[]; engine?: FlowEngine; wayBack?: WayBack }

/** What Kiln reads of a frame's installer.json before it loads the frame. */
export interface Installer {
  route: string;
  /** `time.total`: how long its install usually takes, which the picker's What you'll need says (FrameWords `time`). */
  words?: { name: string; the: string; short: string; time?: { total?: string } };
  device?: { the: string; short: string };
  /**
   * Its flows' steps (docs/design/kiln/frames-as-data.md). `route`: the step's address under the frame's route ("" is
   * the route itself), `title` the first part of that page's title. Kiln gives every frame its steps' routes, the
   * standard flow's after them, and resumes at each.
   */
  flows?: Record<string, Flow>;
  /** The way back: `restore-backup` has Kiln's undo routes. */
  wayBack?: WayBack;
  /** The device has a touchscreen. Without one (false), set-up never offers "do it on the panel". */
  touch?: boolean;
  /** The picker's What you'll need bar for this frame: optional short row label, what to have at hand, and its way back. */
  picker?: { label?: string; needs: string[]; wayBack: string };
  /** An install from the device's own browser, at `route` under the frame's, its page's title `title`. */
  onDevice?: { route: string; title: string; lines: { generic: string; legacy: string } };
  /**
   * The standard flow after its install (Kiln's App, Wi-Fi, Home Assistant, Panes, Radio, Done): every step unless this
   * says otherwise. `remove`: a step it leaves out, by name, with why. A step its hardware lacks needs no line here.
   */
  setUp?: { remove?: Record<string, string> };
  releases?: Release[];
  /** The first installer page's links: its hash links (/#/wifi) lead here. */
  legacy?: { hashLinks?: boolean };
}

/** An installer.json as Kiln reads it, checked where it comes in: a frame names no page of its own (issue 621). */
function installer(d: Omit<Installer, 'flows'> & { page?: unknown; flows?: Record<string, { steps: FlowStep[]; engine?: string; wayBack?: WayBack }> }): Installer {
  if (d.page !== undefined) throw new Error('installer.json page: gone. Every frame runs on Kiln\'s one page, from its flows');
  const restoreFile = (w: WayBack | undefined, at: string) => {
    if (w?.how === 'restore-blocks' && (typeof w.restore !== 'string' || !w.restore)) throw new Error(`installer.json ${at}: restore-blocks needs its restore file`);
  };
  restoreFile(d.wayBack, 'wayBack');
  for (const [name, flow] of Object.entries(d.flows ?? {})) {
    if (flow.engine !== undefined && !(FLOW_ENGINES as readonly string[]).includes(flow.engine)) throw new Error(`installer.json flows.${name}.engine: ${flow.engine}`);
    restoreFile(flow.wayBack, `flows.${name}.wayBack`);
    for (const s of flow.steps) {
      if (s.transport !== undefined && !(FLOW_TRANSPORTS as readonly string[]).includes(s.transport)) throw new Error(`installer.json flows.${name}.${s.id}: transport ${s.transport}`);
    }
  }
  return d as Installer;
}

/** Each frame's installer.json, by frame id. */
export const INSTALLERS: Record<string, Installer> = {
  [s1Plus.id]: installer(s1PlusInstaller),
  [mirror.id]: installer(mirrorInstaller),
  [mirrorV11.id]: installer(mirrorV11Installer),
  [genericAndroid.id]: installer(genericAndroidInstaller),
  [shellyXl.id]: installer(shellyXlInstaller),
  [shellyX1i.id]: installer(shellyX1iInstaller),
  [shellyX2i.id]: installer(shellyX2iInstaller),
  [nspanelPro120.id]: installer(nspanelPro120Installer),
  [nspanelProGen2.id]: installer(nspanelProGen2Installer),
  [apolosignCalendar.id]: installer(apolosignCalendarInstaller),
  [metaPortal.id]: installer(metaPortalInstaller),
  [metaPortalPlus.id]: installer(metaPortalPlusInstaller),
  [metaPortalGo.id]: installer(metaPortalGoInstaller),
  [amazonFireTablet.id]: installer(amazonFireTabletInstaller),
  [dahuaVth5341g.id]: installer(dahuaVth5341gInstaller),
};

/** The frames Kiln's shared wizard runs, by id: kiln.ts has a loader for each, and its routes are theirs. */
export const ENGINE: readonly string[] = [s1Plus.id, mirror.id, mirrorV11.id, genericAndroid.id, shellyXl.id, shellyX1i.id, shellyX2i.id, nspanelPro120.id, nspanelProGen2.id, apolosignCalendar.id, metaPortal.id, metaPortalPlus.id, metaPortalGo.id, amazonFireTablet.id, dahuaVth5341g.id];

/** The frame.json `abis` of each frame, for `{abi}` in its release assets. */
export const ABIS: Record<string, readonly string[]> = Object.fromEntries(FRAMES.map((f) => [f.id, (f as FrameDesign & { abis?: string[] }).abis ?? []]));

/** A dedicated frame identified on a connected device over ADB. */
export interface DetectedFrame {
  id: string;
  name: string;
  route: string;
  /** True when the panel already carries Glassworks' frame id or frame-specific APK (can resume at `<route>/set-up`). */
  hasGlassworks: boolean;
}

export interface DeviceIdentity {
  frameId?: string;
  hardware?: string;
  productVersion?: string;
  device?: string;
  model?: string;
  packages?: readonly string[];
}

const byId = (id: string, hasGlassworks: boolean): DetectedFrame | undefined => {
  const f = FRAMES.find((x) => x.id === id);
  const entry = Object.hasOwn(INSTALLERS, id) ? INSTALLERS[id] : undefined;
  if (!f || !entry) return undefined;
  return { id: f.id, name: f.name, route: entry.route, hasGlassworks };
};

// Both Mirror variants use generic APKs. Neither generic package can identify a device.
const dedicatedApps = new Map([
  ['sh.edm.s1kiosk', s1Plus.id],
  [shellyXl.release.lines['shelly-wall-display-xl'].package, shellyXl.id],
  [shellyX1i.app.id, shellyX1i.id],
  [shellyX2i.app.id, shellyX2i.id],
  [nspanelPro120.app.id, nspanelPro120.id],
  [nspanelProGen2.app.id, nspanelProGen2.id],
  [dahuaVth5341g.app.id, dahuaVth5341g.id],
]);

/** Installed apps can corroborate the hardware, but a stray APK must never override the device. */
export function detectFrameFromIdentity(d: DeviceIdentity): DetectedFrame | undefined {
  const frameId = d.frameId?.trim();
  if (frameId) {
    const frame = byId(frameId, true);
    if (frame) return frame;
  }
  const apps = new Set<string>();
  for (const pkg of d.packages ?? []) {
    const id = dedicatedApps.get(pkg.trim());
    if (id) apps.add(id);
  }
  if (d.hardware?.trim() === 'sun50iw10p1') return byId(s1Plus.id, apps.has(s1Plus.id));
  if (/^NSPanel120P_\d+\.\d+\.\d+$/.test(d.productVersion?.trim() ?? ''))
    return byId(nspanelPro120.id, apps.has(nspanelPro120.id));
  if (/^ns_relay_\d+\.\d+\.\d+$/.test(d.productVersion?.trim() ?? ''))
    return byId(nspanelProGen2.id, apps.has(nspanelProGen2.id));
  if (/^shelly_x1i_\d+\.\d+\.\d+$/.test(d.productVersion?.trim() ?? ''))
    return byId(shellyX1i.id, apps.has(shellyX1i.id));
  if (d.hardware?.trim() === 'rk30board' && /^shelly_x2_\d+\.\d+\.\d+$/.test(d.productVersion?.trim() ?? ''))
    return byId(shellyX2i.id, apps.has(shellyX2i.id));
  if (['omni', 'atlas', 'aloha'].includes(d.device?.trim() ?? '') && /^(?:Portal|Portal\s+Mini)$/i.test(d.model?.trim() ?? ''))
    return byId(metaPortal.id, false);
  if (['cipher', 'ohana'].includes(d.device?.trim() ?? '') && /^Portal(?:\s+Plus|\+)$/i.test(d.model?.trim() ?? ''))
    return byId(metaPortalPlus.id, false);
  if (d.device?.trim() === 'terry' && /^(?:Portal|Portal\s+Go)$/i.test(d.model?.trim() ?? ''))
    return byId(metaPortalGo.id, false);
  if (apps.size > 1) throw new Error('Several Glassworks apps are installed. Kiln could not identify this panel.');
  const [id] = apps;
  return id ? byId(id, true) : undefined;
}
