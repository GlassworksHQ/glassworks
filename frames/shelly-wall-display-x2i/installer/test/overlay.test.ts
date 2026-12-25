import { describe, expect, it } from 'vitest';
import { fakeApk } from '@glassworks/app-adb/fakes';
import { X2I_OVERLAY, x2iOverlay } from '../src/overlay';
import { ARM64_BUSYBOX, ROOT_FILES } from './fakes';

describe('x2iOverlay', () => {
  const base = () => ({
    ...ROOT_FILES,
    magiskBusybox: ARM64_BUSYBOX,
  });

  it('includes shared Shelly Stargate helper alongside the standard frame-agent files', () => {
    const files = x2iOverlay(base());
    const paths = files.map((f) => f.path);
    expect(paths).toContain(X2I_OVERLAY.rc);
    expect(paths).toContain(X2I_OVERLAY.frameSh);
    expect(paths).toContain(X2I_OVERLAY.shellyStargateLibSh);
    expect(paths).toContain(X2I_OVERLAY.verify);
    expect(paths).toContain(X2I_OVERLAY.bundleKeys);
    expect(paths).toContain(X2I_OVERLAY.magiskBusybox);
  });

  it('adds valid RRO APKs and rejects zips without AndroidManifest.xml', () => {
    const apk = fakeApk('dev.glassworks.shelly_xl.overlay.hotspotname', { minSdk: 30 });
    const files = x2iOverlay({ ...base(), rros: { 'hotspot-name': apk } });
    expect(files.map((f) => f.path)).toContain(`${X2I_OVERLAY.rro}/hotspot-name.apk`);
    expect(() => x2iOverlay({ ...base(), rros: { 'hotspot-name': new Uint8Array([1, 2, 3, 4]) } })).toThrow();
  });

  it('rejects empty shelly_stargate_lib.sh', () => {
    expect(() => x2iOverlay({ ...base(), shellyStargateLibSh: new Uint8Array(0) })).toThrow(/empty/);
  });

  it('rejects non-arm64 busybox or verify ELF', () => {
    expect(() => x2iOverlay({ ...base(), magiskBusybox: new Uint8Array(32) })).toThrow(/arm64 ELF/);
    expect(() => x2iOverlay({ ...base(), verify: new Uint8Array(32) })).toThrow(/arm64 ELF/);
  });
});
