// Cross-layer frame-update contract (#1432): catches every way a frame could promise OTA frame updates in one layer
// while omitting the trust root, installer wiring, staging entry or release line in another. Scans frames/*/ without
// a hardcoded frame list, so any new frame is checked automatically.
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import { FRAME_AGENT_OVERLAY, frameAgentOverlay, type OverlayFile } from '@glassworks/bootpatch';
import type { FrameDesign } from '@glassworks/frame-card';
import { KILN } from '@glassworks/frames/kiln';
import { BUNDLE_ONLY, bundleEntries, newestRelease, payloadParityProblems, type ParityInput } from './frame-payload';

// The recipes' patchBoot() hands its finished overlay to bootpatch's patchBoot(): keep that list (what Kiln writes into
// the ramdisk) and stop there, since the probe has no real boot image or Magisk to patch with. The boot splash swaps
// (Rockchip RSCE logos) pass the probe's stand-in boot through: they ran before the overlay, so on the XL and the
// NSPanel a branded probe used to stop at the splash and never assemble its overlay at all.
const capture = vi.hoisted(() => ({ overlay: undefined as { path: string; mode: number; data: Uint8Array }[] | undefined, STOP: 'overlay captured before boot patching' }));
vi.mock('@glassworks/bootpatch', async (importOriginal) => {
  const real = await importOriginal<typeof import('@glassworks/bootpatch')>();
  return {
    ...real,
    replaceBootRsceEntries: async (boot: Uint8Array) => boot,
    replaceBootRsceLogos: async (boot: Uint8Array) => boot,
    patchBoot: async (input: { overlay?: OverlayFile[] }) => {
      capture.overlay = input.overlay;
      throw new Error(capture.STOP);
    },
  };
});

const REPO = fileURLToPath(new URL('../../../..', import.meta.url));
const FRAMES_DIR = join(REPO, 'frames');
const FOLDERS = readdirSync(FRAMES_DIR, { withFileTypes: true }).filter((d) => d.isDirectory()).map((d) => d.name).sort();
const INSTALLS_BUNDLES = /^\s*service\s+\S+.*glassworks_loader\.sh\s+install\b/m;
const enc = new TextEncoder();

interface LockAsset {
  name: string;
  url: string;
  sha256: string;
}

interface RecipeProbe {
  /** Assets actually requested by recipe.patchBoot() with branding disabled (real overlay assembly runs). */
  patchBootAssets: string[];
  /** Extra assets requested by recipe.patchBoot() when branding is enabled (e.g. bootanimation, splash). */
  brandedPatchBootAssets?: string[];
  /** Assets declared in recipe.fel.installAssets, if the recipe prefetches them before writing. */
  installAssets?: string[];
  /** Assets declared in recipe.fel.optionalInstallAssets, if the recipe prefetches staged optional assets. */
  optionalInstallAssets?: string[];
  /** Assets declared in recipe.fel.brandingAssets, if the recipe prefetches them for branded installs. */
  brandingAssets?: string[];
  /** Assets declared in recipe.fel.loader, installAssets, optionalInstallAssets, and brandingAssets. */
  declaredAssets: string[];
  /** Non-null if overlay assembly threw (e.g. frameAgentOverlay refusing a missing verifier/key). */
  overlayError?: string;
  /** The files recipe.patchBoot(branding=true) puts in the ramdisk, every optional asset present. */
  bootOverlay?: OverlayFile[];
}

interface FrameCheckInput {
  id: string;
  design: FrameDesign;
  rcText?: string;
  frameShText?: string;
  recipe?: RecipeProbe;
  stagedNames: Set<string>;
  repoFiles: Map<string, string>;
  locked: Map<string, LockAsset>;
}

/** Parse staged asset names (and their repo-relative paths, when declared via repo('...')) from kiln/scripts/stage-assets.mjs. */
function parseStageAssets(): { names: Set<string>; repoFiles: Map<string, string> } {
  const src = readFileSync(join(REPO, 'kiln/scripts/stage-assets.mjs'), 'utf8');
  const names = new Set<string>();
  const repoFiles = new Map<string, string>();
  for (const m of src.matchAll(/\{\s*name:\s*'([^']+)'[^}\n]*\}/g)) {
    const name = m[1]!;
    names.add(name);
    const repoMatch = /file:\s*repo\('([^']+)'\)/.exec(m[0]);
    if (repoMatch) repoFiles.set(name, repoMatch[1]!);
  }
  return { names, repoFiles };
}

function parseAssetsLock(): Map<string, LockAsset> {
  const raw = JSON.parse(readFileSync(join(REPO, 'kiln/assets.lock.json'), 'utf8')) as { assets: LockAsset[] };
  return new Map(raw.assets.map((a) => [a.name, a]));
}

/** Minimal stored (method 0) ZIP so magiskBusybox() unpacks our stub in recipe.patchBoot() without a real Magisk APK. */
function zipStored(files: Record<string, Uint8Array>): Uint8Array {
  const crcTable = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
    crcTable[i] = c >>> 0;
  }
  const crc32 = (data: Uint8Array) => {
    let c = 0xffffffff;
    for (let i = 0; i < data.length; i++) c = crcTable[(c ^ data[i]!) & 0xff]! ^ (c >>> 8);
    return (c ^ 0xffffffff) >>> 0;
  };
  const parts: Uint8Array[] = [];
  const central: Uint8Array[] = [];
  let off = 0;
  for (const [name, data] of Object.entries(files)) {
    const nb = enc.encode(name);
    const crc = crc32(data);
    const lh = new Uint8Array(30 + nb.length);
    const lv = new DataView(lh.buffer);
    lv.setUint32(0, 0x04034b50, true);
    lv.setUint16(4, 20, true);
    lv.setUint32(14, crc, true);
    lv.setUint32(18, data.length, true);
    lv.setUint32(22, data.length, true);
    lv.setUint16(26, nb.length, true);
    lh.set(nb, 30);
    parts.push(lh, data);

    const ch = new Uint8Array(46 + nb.length);
    const cv = new DataView(ch.buffer);
    cv.setUint32(0, 0x02014b50, true);
    cv.setUint16(4, 20, true);
    cv.setUint16(6, 20, true);
    cv.setUint32(16, crc, true);
    cv.setUint32(20, data.length, true);
    cv.setUint32(24, data.length, true);
    cv.setUint16(28, nb.length, true);
    cv.setUint32(42, off, true);
    ch.set(nb, 46);
    central.push(ch);
    off += lh.length + data.length;
  }
  const cdSize = central.reduce((s, a) => s + a.length, 0);
  const eocd = new Uint8Array(22);
  const ev = new DataView(eocd.buffer);
  ev.setUint32(0, 0x06054b50, true);
  ev.setUint16(8, central.length, true);
  ev.setUint16(10, central.length, true);
  ev.setUint32(12, cdSize, true);
  ev.setUint32(16, off, true);
  const out = new Uint8Array(off + cdSize + 22);
  let p = 0;
  for (const a of [...parts, ...central, eocd]) { out.set(a, p); p += a.length; }
  return out;
}

const EM_ARM = 0x28;
const EM_AARCH64 = 0xb7;

/** Minimal little-endian ELF header with the right e_machine so architecture-specific overlay checks pass. */
function elfStub(machine: number, tail = ''): Uint8Array {
  const extra = enc.encode(tail);
  const out = new Uint8Array(20 + extra.length);
  out.set([0x7f, 0x45, 0x4c, 0x46, machine === EM_AARCH64 ? 2 : 1, 1, 1], 0);
  out[18] = machine & 0xff;
  out[19] = (machine >>> 8) & 0xff;
  out.set(extra, 20);
  return out;
}

const STUB_MAGISK_APK = zipStored({
  'lib/armeabi-v7a/libbusybox.so': elfStub(EM_ARM, 'busybox'),
  'lib/arm64-v8a/libbusybox.so': elfStub(EM_AARCH64, 'busybox'),
});
const STUB_RRO_APK = zipStored({
  'AndroidManifest.xml': enc.encode('stub-manifest'),
});
const STUB_HYBRID_VERIFY_ARM = elfStub(EM_ARM, '--hybrid');
const STUB_HYBRID_VERIFY_ARM64 = elfStub(EM_AARCH64, '--hybrid');
/** The only expected stops AFTER overlay assembly has succeeded and patchBoot() begins reading Magisk/boot payloads. */
const EXPECTED_POST_OVERLAY_STOP = /^Magisk APK has no lib\/[^/]+\/libmagiskinit\.so$|not an Android boot image/;

/**
 * Run a wizard recipe's real patchBoot() with both branding=false and branding=true to observe every requested asset and
 * verify overlay assembly. hasAsset() answers yes for every name, so each optional branch runs and asks for its asset:
 * in Kiln, hasAsset() is "is it staged?", so an optional asset stage-assets.mjs forgets is skipped without a word and
 * the boot image ships without it (#1454's XL overlays, #2306's Mirror 1.1 hotspot-name overlay). Asking for every one
 * here turns that silence into the "does not stage" error below.
 */
async function probeWizardRecipe(
  entry: Extract<Awaited<ReturnType<NonNullable<(typeof KILN)[string]>>>, { kind: 'wizard' }>,
  repoFiles: Map<string, string>,
  locked: Map<string, LockAsset>,
): Promise<RecipeProbe> {
  const { recipe } = entry.frame;
  const fel = recipe.fel;
  const declaredAssets = [
    ...fel.loader,
    ...(fel.installAssets ?? []),
    ...(fel.optionalInstallAssets ?? []),
    ...(fel.brandingAssets ?? []),
  ];
  let overlayError: string | undefined;

  let bootOverlay: OverlayFile[] | undefined;
  const runOnce = async (branding: boolean): Promise<string[]> => {
    const requested: string[] = [];
    capture.overlay = undefined;
    try {
      await recipe.patchBoot({
        backup: new Map([['boot', new Uint8Array(64)]]),
        asset: async (name: string) => {
          requested.push(name);
          if (name === 'magisk') return STUB_MAGISK_APK;
          const rel = repoFiles.get(name);
          if (rel && existsSync(join(REPO, rel))) return new Uint8Array(readFileSync(join(REPO, rel)));
          const lock = locked.get(name);
          if (lock && /(?:glassworks|s1kiosk)_verify/.test(lock.url)) {
            return /aarch64|arm64/i.test(lock.url) ? STUB_HYBRID_VERIFY_ARM64 : STUB_HYBRID_VERIFY_ARM;
          }
          if (lock?.url.includes('/blobs/nspanel-radio/') || lock?.url.includes('/blobs/nspanel-gen2-radio/')) return elfStub(EM_AARCH64, `stub:${name}`);
          if (lock && /\.apk$/i.test(lock.url)) return STUB_RRO_APK;
          return elfStub(lock && /aarch64|arm64/i.test(lock.url) ? EM_AARCH64 : EM_ARM, `stub:${name}`);
        },
        hasAsset: async () => true,
        adbPublicKey: 'QAAAAtestkey test@kiln',
        branding,
        log: () => {},
      } as never);
      if (!overlayError) overlayError = `recipe.patchBoot(branding=${branding}) returned without reaching boot patching`;
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      if (!EXPECTED_POST_OVERLAY_STOP.test(msg) && msg !== capture.STOP && !overlayError) {
        overlayError = msg;
      }
    }
    if (branding) bootOverlay = capture.overlay;
    return [...new Set(requested)];
  };

  const unbranded = await runOnce(false);
  const branded = await runOnce(true);
  const unbrandedSet = new Set(unbranded);
  return {
    patchBootAssets: unbranded,
    brandedPatchBootAssets: branded.filter((a) => !unbrandedSet.has(a)),
    installAssets: fel.installAssets ? [...fel.installAssets] : undefined,
    optionalInstallAssets: fel.optionalInstallAssets ? [...fel.optionalInstallAssets] : undefined,
    brandingAssets: fel.brandingAssets ? [...fel.brandingAssets] : undefined,
    declaredAssets: [...new Set(declaredAssets)],
    overlayError,
    bootOverlay,
  };
}

/** Pure cross-layer validator for one frame; returns human-readable errors (empty when consistent). */
export function frameUpdateProblems(input: FrameCheckInput): string[] {
  const { id, design, rcText, frameShText, recipe, stagedNames, repoFiles, locked } = input;
  const out: string[] = [];
  const caps = new Set(design.agent?.capabilities ?? []);
  const hasAgentCap = caps.has('frame-bundle');
  const hasSignedRelease = design.release?.frame?.bundle === 'signed';
  const hasRcBundleService = rcText !== undefined && INSTALLS_BUNDLES.test(rcText);

  // Every asset declared or requested by a wizard recipe (both unbranded and branded) must be staged by stage-assets.mjs.
  if (recipe) {
    if (recipe.overlayError) out.push(`${id}: recipe.patchBoot() overlay assembly failed: ${recipe.overlayError}`);
    const allUsed = new Set([
      ...recipe.declaredAssets,
      ...recipe.patchBootAssets,
      ...(recipe.brandedPatchBootAssets ?? []),
    ]);
    for (const asset of allUsed) {
      if (!stagedNames.has(asset)) out.push(`${id}: Kiln recipe uses '${asset}', which kiln/scripts/stage-assets.mjs does not stage`);
    }
    if (recipe.installAssets) {
      const prefetched = new Set([...recipe.installAssets, ...(recipe.optionalInstallAssets ?? [])]);
      for (const asset of recipe.patchBootAssets) {
        if (!prefetched.has(asset)) out.push(`${id}: recipe.patchBoot() requests '${asset}', which is missing from recipe.fel.installAssets`);
      }
      const prefetchedBranded = new Set([
        ...prefetched,
        ...(recipe.brandingAssets ?? []),
      ]);
      for (const asset of recipe.brandedPatchBootAssets ?? []) {
        if (!prefetchedBranded.has(asset)) out.push(`${id}: recipe.patchBoot(branding=true) requests '${asset}', which is missing from recipe.fel.brandingAssets`);
      }
    }
  }

  // Three-way symmetry: agent capability, signed release line, and root .rc install service must all agree.
  if (hasAgentCap || hasSignedRelease || hasRcBundleService) {
    if (!hasAgentCap) out.push(`${id}: has signed frame release or glassworks_loader.sh install in glassworks.rc, but frame.json agent.capabilities lacks 'frame-bundle'`);
    if (!hasSignedRelease) out.push(`${id}: declares frame-bundle / glassworks_loader.sh install, but frame.json has no signed release.frame`);
    if (!hasRcBundleService) out.push(`${id}: declares frame-bundle / signed release.frame, but tools/root/glassworks.rc has no glassworks_loader.sh install service`);

    if (!frameShText) {
      out.push(`${id}: signed frame bundle has no tools/root/glassworks_frame.sh`);
    } else {
      if (!new RegExp(`^FRAME_ID=${id}$`, 'm').test(frameShText)) out.push(`${id}: tools/root/glassworks_frame.sh does not set FRAME_ID=${id}`);
      if (!/^BOOT_FRAME_VERSION=\d+\.\d+\.\d+$/m.test(frameShText)) out.push(`${id}: tools/root/glassworks_frame.sh does not set a semver BOOT_FRAME_VERSION`);
    }

    if (!recipe) {
      out.push(`${id}: signed frame bundle has no Kiln wizard recipe in packages/frames/src/kiln.ts`);
    } else {
      const requested = recipe.patchBootAssets;
      const verifierAssets = requested.filter((n) => {
        const lock = locked.get(n);
        return !!lock && /(?:glassworks|s1kiosk)_verify/.test(lock.url);
      });
      if (!verifierAssets.length) {
        out.push(`${id}: Kiln recipe.patchBoot() requests no verifier binary pinned in kiln/assets.lock.json`);
      }
      const hasKeyAsset = requested.includes('bundle-keys') || requested.includes('bundle-pub');
      if (!hasKeyAsset) {
        out.push(`${id}: Kiln recipe.patchBoot() requests neither 'bundle-keys' nor 'bundle-pub'`);
      }
      const keyring = design.release?.frame?.keyring;
      if (keyring) {
        if (!requested.includes('bundle-keys')) {
          out.push(`${id}: release.frame.keyring is set, but Kiln recipe.patchBoot() does not request 'bundle-keys'`);
        }
        const stagedKeyring = repoFiles.get('bundle-keys');
        if (stagedKeyring && stagedKeyring !== keyring) {
          out.push(`${id}: release.frame.keyring is '${keyring}', but stage-assets.mjs stages 'bundle-keys' from '${stagedKeyring}'`);
        }
        const hasHybridVerifier = verifierAssets.some((n) => /-pq-/.test(locked.get(n)!.url));
        if (verifierAssets.length && !hasHybridVerifier) {
          out.push(`${id}: release.frame.keyring is set, but its pinned verifier in kiln/assets.lock.json is not a hybrid (-pq-) build`);
        }
      }
      const pubkey = design.release?.frame?.pubkey;
      if (pubkey) {
        if (!requested.includes('bundle-pub')) {
          out.push(`${id}: release.frame.pubkey is set, but Kiln recipe.patchBoot() does not request 'bundle-pub'`);
        }
        const stagedPub = repoFiles.get('bundle-pub');
        if (stagedPub && stagedPub !== pubkey) {
          out.push(`${id}: release.frame.pubkey is '${pubkey}', but stage-assets.mjs stages 'bundle-pub' from '${stagedPub}'`);
        }
      }
    }
  }
  return out;
}

describe('cross-layer frame-update contract', () => {
  const { names: stagedNames, repoFiles } = parseStageAssets();
  const locked = parseAssetsLock();

  it('every non-committed staged blob in stage-assets.mjs is pinned in assets.lock.json with a 64-hex sha256', () => {
    const dynamicApks = new Set(
      FOLDERS.map((id) => join(FRAMES_DIR, id, 'design/installer.json'))
        .filter((p) => existsSync(p))
        .map((p) => (JSON.parse(readFileSync(p, 'utf8')) as { apk?: { asset?: string } }).apk?.asset)
        .filter((a): a is string => typeof a === 'string' && a.length > 0),
    );
    expect(dynamicApks.size).toBeGreaterThan(0);
    for (const name of stagedNames) {
      if (dynamicApks.has(name)) continue;
      const repoPath = repoFiles.get(name);
      const committed = repoPath !== undefined && existsSync(join(REPO, repoPath));
      if (!committed) {
        const entry = locked.get(name);
        expect(entry, `${name} is not committed at ${repoPath ?? '(external)'} and must be pinned in kiln/assets.lock.json`).toBeDefined();
        expect(entry!.url, `${name} url`).toMatch(/^https:\/\//);
        expect(entry!.sha256, `${name} sha256`).toMatch(/^[0-9a-f]{64}$/);
      }
    }
  });

  it.each(FOLDERS)('%s: frame.json, tools/root, stage-assets, assets.lock and live Kiln recipe agree', async (id) => {
    const dir = join(FRAMES_DIR, id);
    const design = JSON.parse(readFileSync(join(dir, 'design/frame.json'), 'utf8')) as FrameDesign;
    const rcPath = join(dir, 'tools/root/glassworks.rc');
    const frameShPath = join(dir, 'tools/root/glassworks_frame.sh');
    let recipe: RecipeProbe | undefined;
    if (KILN[id]) {
      const entry = await KILN[id]!();
      if (entry.kind === 'wizard') {
        recipe = await probeWizardRecipe(entry, repoFiles, locked);
      }
    }
    expect(frameUpdateProblems({
      id,
      design,
      rcText: existsSync(rcPath) ? readFileSync(rcPath, 'utf8') : undefined,
      frameShText: existsSync(frameShPath) ? readFileSync(frameShPath, 'utf8') : undefined,
      recipe,
      stagedNames,
      repoFiles,
      locked,
    })).toEqual([]);
  });

  it.each(FOLDERS)('%s: Kiln\'s boot image and the signed frame bundle carry the same runtime files', async (id) => {
    const design = JSON.parse(readFileSync(join(FRAMES_DIR, id, 'design/frame.json'), 'utf8')) as FrameDesign;
    const script = design.release?.frame?.script;
    const entry = KILN[id] ? await KILN[id]!() : undefined;
    if (design.release?.frame?.bundle !== 'signed' || !script || entry?.kind !== 'wizard') return;
    const recipe = await probeWizardRecipe(entry, repoFiles, locked);
    expect(recipe.bootOverlay, `${id}: recipe.patchBoot() never reached boot patching (${recipe.overlayError})`).toBeDefined();
    const frameSh = readFileSync(join(FRAMES_DIR, id, 'tools/root/glassworks_frame.sh'), 'utf8');
    const changelog = design.release.frame.changelog;
    expect(payloadParityProblems({
      id,
      boot: recipe.bootOverlay!,
      bundle: bundleEntries(join(REPO, script), readFileSync(join(REPO, script), 'utf8'), REPO),
      read: (rel) => existsSync(join(REPO, rel)) ? new Uint8Array(readFileSync(join(REPO, rel))) : undefined,
      bootStamp: /^BOOT_FRAME_VERSION=(\S+)$/m.exec(frameSh)?.[1],
      released: changelog && existsSync(join(REPO, changelog)) ? newestRelease(readFileSync(join(REPO, changelog), 'utf8')) : undefined,
      bundleOnly: BUNDLE_ONLY[id],
    })).toEqual([]);
  });

  it('pins exactly the NSPanel radio builds used by the frame bundle and its mode helper', () => {
    const root = join(FRAMES_DIR, 'sonoff-nspanel-pro-120/tools/root');
    const path = join(root, 'frame-bundle.sh');
    const signed = bundleEntries(path, readFileSync(path, 'utf8'), REPO).map(e => e.dest);
    const modes = readFileSync(join(root, 'glassworks_modes.sh'), 'utf8');
    const radio = [...locked.values()].filter(a => a.url.includes('/blobs/nspanel-radio/'));
    expect(radio.map(a => basename(a.url)).sort()).toEqual(['ot-ctl', 'otbr-agent', 'radio-tool', 'rcp.gbl', 'router.gbl']);
    expect(signed).toContain('services/modes.sh');
    for (const asset of radio) {
      const file = basename(asset.url);
      expect(asset.name).toBe(`ns-${basename(file, '.gbl')}`);
      expect(signed).toContain(file.endsWith('.gbl') ? `radio/${file}` : `bin/${file}`);
      if (file.endsWith('.gbl')) {
        const role = basename(file, '.gbl').toUpperCase();
        expect(modes).toContain(`ZR_${role}_SHA=${asset.sha256}`);
      }
    }
  });

  it('pins exactly the NSPanel Pro (Gen 2) MG24 radio builds used by its frame bundle and agent', () => {
    const root = join(FRAMES_DIR, 'sonoff-nspanel-pro-gen2/tools/root');
    const path = join(root, 'frame-bundle.sh');
    const signed = bundleEntries(path, readFileSync(path, 'utf8'), REPO).map(e => e.dest);
    const agent = readFileSync(join(root, 'glassworks_agent.sh'), 'utf8');
    const radio = [...locked.values()].filter(a => a.url.includes('/blobs/nspanel-gen2-radio/'));
    expect(radio.map(a => basename(a.url)).sort()).toEqual(['ncp.gbl', 'rcp.gbl', 'router.gbl']);
    expect(signed).toContain('services/modes.sh');
    for (const host of ['bin/radio-tool', 'bin/otbr-agent', 'bin/ot-ctl']) {
      expect(signed).toContain(host);
    }
    for (const asset of radio) {
      const file = basename(asset.url);
      expect(asset.name).toBe(`gen2-${basename(file, '.gbl')}`);
      expect(signed).toContain(`radio/${file}`);
      const role = basename(file, '.gbl').toUpperCase();
      expect(agent).toContain(`GEN2_${role}_SHA=${asset.sha256}`);
    }
  });

  // The frames' root shell suites (tools/root/test/run.sh) run their scripts from this overlay in CI's root job
  // (GW_TEST_SCRIPTS), not from the source tree: a script Kiln's boot image lacks fails there as on a fresh install.
  it.each(FOLDERS)('%s: writes Kiln\'s assembled boot overlay for the root shell suite (GW_BOOT_OVERLAY_OUT)', async (id) => {
    if (!existsSync(join(FRAMES_DIR, id, 'tools/root/test/run.sh'))) return;
    const entry = KILN[id] ? await KILN[id]!() : undefined;
    if (entry?.kind !== 'wizard') throw new Error(`${id}: has a root shell suite but no Kiln wizard recipe`);
    const recipe = await probeWizardRecipe(entry, repoFiles, locked);
    expect(recipe.bootOverlay, `${id}: recipe.patchBoot() never reached boot patching (${recipe.overlayError})`).toBeDefined();
    const out = process.env.GW_BOOT_OVERLAY_OUT;
    const dir = out ? join(out, id) : mkdtempSync(join(tmpdir(), `gw-overlay-${id}-`));
    try {
      mkdirSync(dir, { recursive: true });
      for (const f of recipe.bootOverlay!) {
        // Only what lands where the rc runs it: the rc itself and the flat sbin files. Anything else would be flattened in.
        const inSbin = f.path.startsWith(`${FRAME_AGENT_OVERLAY.sbin}/`) && !f.path.slice(FRAME_AGENT_OVERLAY.sbin.length + 1).includes('/');
        if (!inSbin && f.path !== FRAME_AGENT_OVERLAY.rc) continue;
        const name = inSbin ? f.path.slice(FRAME_AGENT_OVERLAY.sbin.length + 1) : basename(f.path);
        expect(name, f.path).toMatch(/^[A-Za-z0-9._-]+$/);
        writeFileSync(join(dir, name), f.data, { mode: f.mode });
      }
      expect(existsSync(join(dir, 'glassworks_agent.sh')), `${id}: no glassworks_agent.sh in the overlay`).toBe(true);
    } finally {
      if (!out) rmSync(dir, { recursive: true, force: true });
    }
  });

  it('every frame whose real committed glassworks.rc installs bundles is caught without verifier/key and passes with them', () => {
    const rooted = FOLDERS.filter((id) => {
      const p = join(FRAMES_DIR, id, 'tools/root/glassworks.rc');
      return existsSync(p) && INSTALLS_BUNDLES.test(readFileSync(p, 'utf8'));
    });
    expect(rooted.length).toBeGreaterThanOrEqual(2);
    const readBytes = (p: string) => new Uint8Array(readFileSync(join(REPO, p)));
    const shared = {
      loaderSh: readBytes('frame-agent/glassworks_loader.sh'),
      agentLibSh: readBytes('frame-agent/glassworks_agent_lib.sh'),
      updateSh: readBytes('frame-agent/glassworks_update.sh'),
      firstbootSh: readBytes('frame-agent/glassworks_firstboot.sh'),
      magiskBusybox: enc.encode('bb'),
    };
    for (const id of rooted) {
      const design = JSON.parse(readFileSync(join(FRAMES_DIR, id, 'design/frame.json'), 'utf8')) as FrameDesign;
      const rc = readBytes(`frames/${id}/tools/root/glassworks.rc`);
      const frameSh = readBytes(`frames/${id}/tools/root/glassworks_frame.sh`);
      const agentSh = enc.encode('#!/system/bin/sh\n');
      expect(() => frameAgentOverlay({ ...shared, rc, frameSh, agentSh }), `${id}: must fail without verify/key`).toThrow(/no verify and key/);
      const bundleKeys = design.release?.frame?.keyring ? readBytes(design.release.frame.keyring) : undefined;
      const bundlePub = design.release?.frame?.pubkey ? readBytes(design.release.frame.pubkey) : undefined;
      const files = frameAgentOverlay({ ...shared, rc, frameSh, agentSh, verify: STUB_HYBRID_VERIFY_ARM64, bundleKeys, bundlePub });
      expect(files.map((f) => f.path), id).toContain(FRAME_AGENT_OVERLAY.verify);
      if (bundleKeys) expect(files.map((f) => f.path), id).toContain(FRAME_AGENT_OVERLAY.bundleKeys);
    }
  });

  describe('catches the #1432 failure modes', () => {
    const xlDir = join(FRAMES_DIR, 'shelly-wall-display-xl');
    const xlDesign = JSON.parse(readFileSync(join(xlDir, 'design/frame.json'), 'utf8')) as FrameDesign;
    const xlRc = readFileSync(join(xlDir, 'tools/root/glassworks.rc'), 'utf8');
    const xlFrameSh = readFileSync(join(xlDir, 'tools/root/glassworks_frame.sh'), 'utf8');
    const xlAssets = ['magisk', 'xl-rc', 'xl-frame-sh', 'loader-sh', 'agent-lib-sh', 'xl-agent-sh', 'update-sh', 'firstboot-sh', 'xl-verify', 'bundle-keys'];
    const base: FrameCheckInput = {
      id: 'shelly-wall-display-xl',
      design: xlDesign,
      rcText: xlRc,
      frameShText: xlFrameSh,
      recipe: { patchBootAssets: xlAssets, installAssets: xlAssets, declaredAssets: xlAssets },
      stagedNames,
      repoFiles,
      locked,
    };

    it('fails when agent.capabilities and glassworks.rc declare frame-bundle with no release.frame', () => {
      const noFrameRel: FrameDesign = { ...xlDesign, release: { ...xlDesign.release, frame: undefined } };
      expect(frameUpdateProblems({ ...base, design: noFrameRel }).join('\n')).toMatch(/no signed release\.frame/);
    });

    it('fails when recipe.patchBoot() omits the verifier or keyring asset', () => {
      const without = (drop: string): RecipeProbe => ({
        patchBootAssets: xlAssets.filter((a) => a !== drop),
        installAssets: xlAssets.filter((a) => a !== drop),
        declaredAssets: xlAssets.filter((a) => a !== drop),
      });
      expect(frameUpdateProblems({ ...base, recipe: without('xl-verify') }).join('\n')).toMatch(/requests no verifier binary/);
      expect(frameUpdateProblems({ ...base, recipe: without('bundle-keys') }).join('\n')).toMatch(/neither 'bundle-keys' nor 'bundle-pub'/);
    });

    it('fails when recipe.fel.installAssets forgets to prefetch an asset requested by patchBoot()', () => {
      const missingPrefetch: RecipeProbe = {
        patchBootAssets: xlAssets,
        installAssets: xlAssets.filter((a) => a !== 'xl-verify'),
        declaredAssets: xlAssets,
      };
      expect(frameUpdateProblems({ ...base, recipe: missingPrefetch }).join('\n')).toMatch(/missing from recipe\.fel\.installAssets/);
    });

    it('fails when a recipe requests an asset that stage-assets.mjs does not stage', () => {
      const unstaged: RecipeProbe = {
        patchBootAssets: [...xlAssets, 'missing-blob'],
        installAssets: [...xlAssets, 'missing-blob'],
        declaredAssets: [...xlAssets, 'missing-blob'],
      };
      expect(frameUpdateProblems({ ...base, recipe: unstaged }).join('\n')).toMatch(/stage-assets\.mjs does not stage/);
    });

    it('fails when an optional asset the recipe asks for is not staged (#2306: Mirror 1.1 hotspot-name overlay)', () => {
      const optional: RecipeProbe = {
        patchBootAssets: [...xlAssets, 'xl-rro-not-staged'],
        installAssets: xlAssets,
        optionalInstallAssets: ['xl-rro-not-staged'],
        declaredAssets: [...xlAssets, 'xl-rro-not-staged'],
      };
      expect(frameUpdateProblems({ ...base, recipe: optional }).join('\n')).toMatch(/'xl-rro-not-staged', which kiln\/scripts\/stage-assets\.mjs does not stage/);
    });

    it('fails when glassworks.rc omits the bundle install service on a signed frame', () => {
      expect(frameUpdateProblems({ ...base, rcText: 'service glassworks_agent /system/bin/sh\n' }).join('\n')).toMatch(/no glassworks_loader\.sh install service/);
    });
  });

  describe('boot image vs frame bundle parity catches', () => {
    const file = (path: string, text: string) => ({ path: `overlay.d/sbin/${path}`, data: enc.encode(text) });
    const rc = 'service glassworks_agent /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh run agent\n';
    const base: ParityInput = {
      id: 'test-frame',
      boot: [
        { path: 'overlay.d/glassworks.rc', data: enc.encode(rc) },
        file('glassworks_loader.sh', 'loader'),
        file('glassworks_frame.sh', 'frame'),
        file('glassworks_agent.sh', 'agent'),
        file('glassworks_radio.sh', 'radio'),
        file('glassworks_serial_bridge', 'bridge'),
        file('glassworks_verify', 'verify'),
      ],
      bundle: [
        { dest: 'services/frame.sh', src: 'frame.sh' },
        { dest: 'services/agent.sh', src: 'agent.sh' },
        { dest: 'services/radio.sh', src: 'radio.sh' },
        { dest: 'bin/glassworks_serial_bridge' },
      ],
      read: (rel) => enc.encode(rel.replace(/\.sh$/, '')),
      bootStamp: '0.3.0',
      released: '0.3.0',
    };

    const withRc = (text: string) => base.boot.map((f) => f.path === 'overlay.d/glassworks.rc' ? { ...f, data: enc.encode(text) } : f);

    it('nothing when both carry the same files and the stamp matches the release', () => {
      expect(payloadParityProblems(base)).toEqual([]);
    });

    it('a bundle file the boot image lacks (#2446: radio helper and serial bridge)', () => {
      const boot = base.boot.filter((f) => !/radio|bridge/.test(f.path));
      expect(payloadParityProblems({ ...base, boot }).join('\n')).toMatch(/bundle carries services\/radio\.sh[\s\S]*bundle carries bin\/glassworks_serial_bridge/);
    });

    it('a boot file the bundle lacks, and a boot copy that differs from the bundle source', () => {
      const bundle = base.bundle.filter((e) => e.dest !== 'services/radio.sh');
      expect(payloadParityProblems({ ...base, bundle }).join('\n')).toMatch(/boot image carries overlay\.d\/sbin\/glassworks_radio\.sh/);
      const boot = base.boot.map((f) => f.path.endsWith('glassworks_agent.sh') ? { ...f, data: enc.encode('older agent') } : f);
      expect(payloadParityProblems({ ...base, boot }).join('\n')).toMatch(/glassworks_agent\.sh is not the bundle's services\/agent\.sh/);
    });

    it('a boot stamp below the newest release (the XL at 0.2.1 against 1.1.5)', () => {
      expect(payloadParityProblems({ ...base, bootStamp: '0.2.1', released: '1.1.5' }).join('\n')).toMatch(/BOOT_FRAME_VERSION 0\.2\.1 is below the newest frame release 1\.1\.5/);
    });

    it('a boot stamp above the newest release, which hides the releases up to it', () => {
      expect(payloadParityProblems({ ...base, bootStamp: '1.2.0', released: '1.1.5' }).join('\n')).toMatch(/BOOT_FRAME_VERSION 1\.2\.0 is above the newest frame release 1\.1\.5/);
    });

    it('a boot image without its rc', () => {
      const boot = base.boot.filter((f) => f.path !== 'overlay.d/glassworks.rc');
      expect(payloadParityProblems({ ...base, boot }).join('\n')).toMatch(/has no overlay\.d\/glassworks\.rc/);
    });

    it('a stamp at the release on a frame with bundle-only files, which then never gets offered', () => {
      const bundle = [...base.bundle, { dest: 'sisdk/' }];
      expect(payloadParityProblems({ ...base, bundle, bundleOnly: { 'sisdk/': 'release-built' } }).join('\n')).toMatch(/is not below the newest frame release/);
      expect(payloadParityProblems({ ...base, bundle, bundleOnly: { 'sisdk/': 'release-built' }, bootStamp: '0.2.0' })).toEqual([]);
    });

    it('services that run from /dev/glassworks_boot without a copy of a file they use', () => {
      const devRc = [
        'on post-fs-data',
        '    copy ${MAGISKTMP}/glassworks_loader.sh /dev/glassworks_boot/glassworks_loader.sh',
        '    copy ${MAGISKTMP}/glassworks_frame.sh /dev/glassworks_boot/glassworks_frame.sh',
        '    copy ${MAGISKTMP}/glassworks_agent.sh /dev/glassworks_boot/glassworks_agent.sh',
        '    copy ${MAGISKTMP}/glassworks_serial_bridge /dev/glassworks_boot/glassworks_serial_bridge',
        'service glassworks_agent /system/bin/sh /dev/glassworks_boot/glassworks_loader.sh run agent',
      ].join('\n');
      const problems = payloadParityProblems({ ...base, boot: withRc(devRc) }).join('\n');
      expect(problems).toMatch(/never copies glassworks_radio\.sh there/);
      // the verifier is boot-only, but bundle installs on the NSPanel run it from /dev/glassworks_boot
      expect(problems).toMatch(/never copies glassworks_verify there/);
      const noCopies = devRc.split('\n').filter((l) => !l.includes(' copy ')).join('\n');
      expect(payloadParityProblems({ ...base, boot: withRc(noCopies) }).join('\n')).toMatch(/never copies glassworks_loader\.sh there/);
      const renamed = devRc.replace('${MAGISKTMP}/glassworks_frame.sh', '${MAGISKTMP}/glassworks_agent.sh');
      expect(payloadParityProblems({ ...base, boot: withRc(renamed) }).join('\n')).toMatch(/copies glassworks_agent\.sh to \/dev\/glassworks_boot\/glassworks_frame\.sh: a copy keeps its name/);
    });

    it('a bundle file at a path its consumer does not open (the serial bridge outside bin/)', () => {
      const bundle = base.bundle.map((e) => e.dest === 'bin/glassworks_serial_bridge' ? { dest: 'glassworks_serial_bridge' } : e);
      expect(payloadParityProblems({ ...base, bundle }).join('\n')).toMatch(/boot image carries overlay\.d\/sbin\/glassworks_serial_bridge, which the frame bundle doesn't \(want bin\/glassworks_serial_bridge/);
    });

    it('bundle entries are only the arguments make-bundle.py gets', () => {
      const script = [
        '# make-bundle.py --file "services/old.sh=$REPO/old.sh" (a comment naming the tool)',
        'EXTRA=(--file "ot-ctl=$REPO/ot-ctl:0700")',
        'UNUSED=(--dir "bootwriter=$REPO/bootwriter")',
        'python3 make-bundle.py --frame x \\',
        '  --file "services/agent.sh=$REPO/agent.sh:0755" ${EXTRA[@]+"${EXTRA[@]}"} \\',
        '  --dir "sisdk=$REPO/sisdk"  # release-built',
        '  # --file "services/radio.sh=$REPO/radio.sh:0755"',
        'echo --file "bin/x=$REPO/x"',
      ].join('\n');
      expect(bundleEntries('/repo/frames/x/tools/root/frame-bundle.sh', script, '/repo')).toEqual([
        { dest: 'services/agent.sh', src: 'agent.sh' },
        { dest: 'sisdk/', src: 'sisdk' },
        { dest: 'ot-ctl', src: 'ot-ctl' },
      ]);
    });
  });
});
