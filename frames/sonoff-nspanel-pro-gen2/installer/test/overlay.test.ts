import { describe, expect, it } from 'vitest';
import { fakeApk } from '@glassworks/app-adb/fakes';
import { GEN2_OVERLAY, gen2Overlay } from '../src/overlay';
import { ARM64_BUSYBOX, ROOT_FILES } from './fakes';

describe('gen2Overlay', () => {
  const base = () => ({
    ...ROOT_FILES,
    magiskBusybox: ARM64_BUSYBOX,
  });

  it('includes radio helper and serial bridge alongside the standard frame-agent files', () => {
    const files = gen2Overlay(base());
    const byPath = new Map(files.map((f) => [f.path, f]));
    expect(byPath.has(GEN2_OVERLAY.rc)).toBe(true);
    expect(byPath.has(GEN2_OVERLAY.frameSh)).toBe(true);
    expect(byPath.has(GEN2_OVERLAY.agentLibSh)).toBe(true);
    expect(byPath.has(GEN2_OVERLAY.agentSh)).toBe(true);
    expect(byPath.has(GEN2_OVERLAY.firstbootSh)).toBe(true);
    expect(byPath.has(GEN2_OVERLAY.updateSh)).toBe(true);
    expect(byPath.has(GEN2_OVERLAY.verify)).toBe(true);
    expect(byPath.has(GEN2_OVERLAY.bundleKeys)).toBe(true);
    expect(byPath.has(GEN2_OVERLAY.magiskBusybox)).toBe(true);
    expect(byPath.get(GEN2_OVERLAY.radioSh)?.mode).toBe(0o644);
    expect(byPath.get(GEN2_OVERLAY.serialBridge)?.mode).toBe(0o700);
    expect(byPath.get(GEN2_OVERLAY.modesSh)?.mode).toBe(0o644);
    expect(byPath.get(GEN2_OVERLAY.radioTool)?.mode).toBe(0o700);
    expect(byPath.get(GEN2_OVERLAY.otbrAgent)?.mode).toBe(0o700);
    expect(byPath.get(GEN2_OVERLAY.otCtl)?.mode).toBe(0o700);
    expect(byPath.get(GEN2_OVERLAY.ncp)?.mode).toBe(0o600);
    expect(byPath.get(GEN2_OVERLAY.rcp)?.mode).toBe(0o600);
    expect(byPath.get(GEN2_OVERLAY.router)?.mode).toBe(0o600);
  });

  it('adds valid RRO APKs and rejects zips without AndroidManifest.xml', () => {
    const hotspotApk = fakeApk('dev.glassworks.shelly_xl.overlay.hotspotname', { minSdk: 30 });
    const bootStringsApk = fakeApk('dev.glassworks.shelly_xl.overlay.bootstrings', { minSdk: 30 });
    const files = gen2Overlay({ ...base(), rros: { 'hotspot-name': hotspotApk, 'boot-strings': bootStringsApk } });
    const paths = files.map((f) => f.path);
    expect(paths).toContain(`${GEN2_OVERLAY.rro}/hotspot-name.apk`);
    expect(paths).toContain(`${GEN2_OVERLAY.rro}/boot-strings.apk`);
    expect(() => gen2Overlay({ ...base(), rros: { 'hotspot-name': new Uint8Array([1, 2, 3, 4]) } })).toThrow();
  });

  it('rejects empty radioSh, empty bundleKeys, empty radio GBLs, and non-arm64 radio hosts', () => {
    expect(() => gen2Overlay({ ...base(), radioSh: new Uint8Array(0) })).toThrow(/empty/);
    expect(() => gen2Overlay({ ...base(), modesSh: new Uint8Array(0) })).toThrow(/empty/);
    expect(() => gen2Overlay({ ...base(), bundleKeys: new Uint8Array(0) })).toThrow(/empty/);
    expect(() => gen2Overlay({ ...base(), serialBridge: new Uint8Array([0x7f, 0x45, 0x4c, 0x46]) })).toThrow(/arm64 ELF/);
    expect(() => gen2Overlay({ ...base(), radioTool: new Uint8Array([0x7f, 0x45, 0x4c, 0x46]) })).toThrow(/arm64 ELF/);
    expect(() => gen2Overlay({ ...base(), ncp: new Uint8Array(0) })).toThrow(/radio firmware/);
    expect(() => gen2Overlay({ ...base(), rcp: new Uint8Array(0) })).toThrow(/radio firmware/);
    expect(() => gen2Overlay({ ...base(), router: new Uint8Array(0) })).toThrow(/radio firmware/);
  });
});
