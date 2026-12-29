import { describe, expect, it } from 'vitest';
import { type PatchResult, readBootRsce, replaceBootRsceLogos, rsceHashMismatches } from '@glassworks/bootpatch';
import { bootImage, pattern } from '@glassworks/bootpatch/synth';
import { RockUsbInstaller, RockUsbLoader } from '@glassworks/kiln-core';
import { SIM_LAYOUT } from '../src/layout';
import { gen2Recipe, isTemporaryLoader, splashLogos, temporaryLoader } from '../src/recipe';
import { ARM64_BUSYBOX, ROOT_FILES, fakeGen2, loaders } from './fakes';

describe('gen2Recipe', () => {
  it('lifts the 32 MiB read wall on Copy A only and verifies partition sizes', async () => {
    const x = await fakeGen2({ layout: SIM_LAYOUT });
    const recipe = gen2Recipe({ layout: SIM_LAYOUT });
    const loader = new RockUsbLoader(x.device);
    const chipMsg = await recipe.fel.checkChip(loader);
    expect(chipMsg).toContain('chip 3326');
    expect(chipMsg).toContain('Copy A stock, Copy B stock');

    await recipe.fel.boot(loader, [], () => {});
    expect(await isTemporaryLoader(x.copyA())).toBe(true);
    expect(await isTemporaryLoader(x.copyB())).toBe(false);
    expect(x.device.unlocked).toBe(true);

    const inst = await RockUsbInstaller.open(x.device, SIM_LAYOUT, temporaryLoader);
    expect(await recipe.checkLayout(inst)).toContain('SONOFF NSPanel Pro (Gen 2)');
  });

  it('recognizes temporary vs stock legacy loader copies', async () => {
    const { stock, temporary } = await loaders(SIM_LAYOUT.loader.copyBytes);
    expect(await isTemporaryLoader(stock)).toBe(false);
    expect(await isTemporaryLoader(temporary)).toBe(true);
  });

  it('declares all required bundle assets including radio modes, tools, and MG24 GBLs', () => {
    const recipe = gen2Recipe({ layout: SIM_LAYOUT });
    expect(recipe.fel.installAssets).toEqual([
      'magisk', 'gen2-rc', 'gen2-frame-sh', 'loader-sh', 'agent-lib-sh',
      'gen2-agent-sh', 'ns-radio-sh', 'ns-serial-bridge', 'ns-modes-sh',
      'ns-radio-tool', 'ns-otbr-agent', 'ns-ot-ctl', 'gen2-ncp', 'gen2-rcp',
      'gen2-router', 'update-sh', 'firstboot-sh', 'xl-verify', 'bundle-keys',
    ]);
    expect(recipe.fel.optionalInstallAssets).toEqual(['xl-rro-hotspot-name', 'xl-rro-boot-strings']);
    expect(recipe.fel.brandingAssets).toEqual(['gen2-bootanimation', 'gen2-splash']);
    expect(recipe.backup.idPrefix).toBe('sonoff-gen2-backup');
    expect(recipe.backup.db).toBe('sonoff-gen2-backups');
  });
});

const enc = new TextEncoder();

/** An 8-bit RLE8 BMP of `w` × `h` that holds only the end-of-bitmap code. */
function rle8Bmp(w: number, h: number, seed = 1): Uint8Array {
  const palette = 256 * 4;
  const header = 14 + 40;
  const buf = new Uint8Array(header + palette + 2);
  const v = new DataView(buf.buffer);
  buf[0] = 0x42; buf[1] = 0x4d;
  v.setUint32(2, buf.length, true);
  v.setUint32(10, header + palette, true);
  v.setUint32(14, 40, true);
  v.setInt32(18, w, true);
  v.setInt32(22, h, true);
  v.setUint16(26, 1, true);
  v.setUint16(28, 8, true);
  v.setUint32(30, 1, true);
  buf.fill(seed, header, header + palette);
  buf.set([0, 1], header + palette);
  return buf;
}

function fakeRsce(files: { name: string; data: Uint8Array }[]): Uint8Array {
  const blk = 512;
  let dataBlock = 1 + files.length;
  const offsets = files.map((f) => { const at = dataBlock; dataBlock += Math.max(1, Math.ceil(f.data.length / blk)); return at; });
  const out = new Uint8Array(dataBlock * blk);
  const v = new DataView(out.buffer);
  out.set(enc.encode('RSCE'), 0);
  out[8] = 1; out[9] = 1; out[10] = 1;
  v.setUint32(12, files.length, true);
  files.forEach((f, i) => {
    const at = (1 + i) * blk;
    out.set(enc.encode('ENTR'), at);
    out.set(enc.encode(f.name), at + 4);
    v.setUint32(at + 260, offsets[i]!, true);
    v.setUint32(at + 264, f.data.length, true);
    out.set(f.data, offsets[i]! * blk);
  });
  return out;
}

const rsceBoot = (names: string[]) => bootImage({
  version: 2, pageSize: 2048, kernel: pattern(4096, 1), ramdisk: pattern(2048, 2),
  second: fakeRsce(names.map((name, i) => ({ name, data: name.endsWith('.bmp') ? rle8Bmp(48, 48, i + 1) : pattern(700, i + 5) }))),
  dtb: pattern(1024, 3), id: 'sha1', size: 0x40000,
});

const ASSETS: Partial<Record<string, Uint8Array>> = {
  'gen2-rc': ROOT_FILES.rc, 'gen2-frame-sh': ROOT_FILES.frameSh, 'loader-sh': ROOT_FILES.loaderSh,
  'agent-lib-sh': ROOT_FILES.agentLibSh, 'gen2-agent-sh': ROOT_FILES.agentSh, 'ns-radio-sh': ROOT_FILES.radioSh,
  'ns-serial-bridge': ROOT_FILES.serialBridge, 'ns-modes-sh': ROOT_FILES.modesSh, 'ns-radio-tool': ROOT_FILES.radioTool,
  'ns-otbr-agent': ROOT_FILES.otbrAgent, 'ns-ot-ctl': ROOT_FILES.otCtl, 'gen2-ncp': ROOT_FILES.ncp, 'gen2-rcp': ROOT_FILES.rcp,
  'gen2-router': ROOT_FILES.router, 'update-sh': ROOT_FILES.updateSh, 'firstboot-sh': ROOT_FILES.firstbootSh,
  'xl-verify': ROOT_FILES.verify, 'bundle-keys': ROOT_FILES.bundleKeys,
};

describe('the boot splash', () => {
  // SONOFF 4.10.0's resource image has logo.bmp but no logo_kernel.bmp; earlier firmware has both.
  const FW_410 = ['rk-kernel.dtb', 'battery_1.bmp', 'logo.bmp', 'battery_0.bmp'];
  const EARLIER = ['rk-kernel.dtb', 'logo.bmp', 'logo_kernel.bmp'];

  it('replaces both logos when the image has both, and logo.bmp alone when it has no logo_kernel.bmp', () => {
    expect(splashLogos(rsceBoot(EARLIER))).toEqual(['logo.bmp', 'logo_kernel.bmp']);
    expect(splashLogos(rsceBoot(FW_410))).toEqual(['logo.bmp']);
  });

  it('asks for both logos, so the swap refuses, when logo.bmp is missing or the image has no resources', async () => {
    expect(splashLogos(rsceBoot(['rk-kernel.dtb', 'logo_kernel.bmp']))).toEqual(['logo.bmp', 'logo_kernel.bmp']);
    expect(splashLogos(pattern(4096, 9))).toEqual(['logo.bmp', 'logo_kernel.bmp']);
    const boot = rsceBoot(['rk-kernel.dtb', 'logo_kernel.bmp']);
    await expect(replaceBootRsceLogos(boot, rle8Bmp(480, 480), splashLogos(boot))).rejects.toThrow(/no logo\.bmp/);
  });

  it('puts the Glassworks splash into a 4.10.0 boot image before patching it', async () => {
    const boot = rsceBoot(FW_410);
    const splash = rle8Bmp(480, 480, 9);
    const lines: string[] = [];
    let patchedFrom: Uint8Array | undefined;
    const recipe = gen2Recipe({
      layout: SIM_LAYOUT,
      busybox: async () => ARM64_BUSYBOX,
      patch: async (input) => { patchedFrom = input.boot; return { image: input.boot, log: [] } as unknown as PatchResult; },
    });
    await recipe.patchBoot({
      backup: new Map([['boot', boot]]),
      asset: async (n) => (n === 'gen2-splash' ? splash : ASSETS[n] ?? enc.encode(`# ${n}\n`)),
      hasAsset: async (n) => n === 'gen2-splash',
      adbPublicKey: '',
      branding: true,
      log: (l) => { lines.push(l); },
    });
    const files = readBootRsce(patchedFrom!).entries;
    expect(files.map((e) => e.path)).toEqual(FW_410);
    expect(await rsceHashMismatches(readBootRsce(patchedFrom!))).toEqual([]);
    expect(files.find((e) => e.path === 'logo.bmp')?.data).toEqual(splash);
    expect(lines).toContain('splash: logo.bmp replaced in the boot image\'s resources');
  });
});
