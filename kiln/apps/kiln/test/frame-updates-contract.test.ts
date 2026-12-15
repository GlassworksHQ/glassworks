// Cross-layer frame-update contract (#1432): catches every way a frame could promise OTA frame updates in one layer
// while omitting the trust root, installer wiring, staging entry or release line in another. Scans frames/*/ without
// a hardcoded frame list, so any new frame is checked automatically.
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { FRAME_AGENT_OVERLAY, frameAgentOverlay } from '@glassworks/bootpatch';
import type { FrameDesign } from '@glassworks/frame-card';
import { KILN } from '@glassworks/frames/kiln';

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

  const runOnce = async (branding: boolean): Promise<string[]> => {
    const requested: string[] = [];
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
      if (!EXPECTED_POST_OVERLAY_STOP.test(msg) && !overlayError) {
        overlayError = msg;
      }
    }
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
});
