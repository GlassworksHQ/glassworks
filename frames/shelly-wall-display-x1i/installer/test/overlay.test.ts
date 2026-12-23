import { describe, expect, it } from 'vitest';
import { fakeApk } from '@glassworks/app-adb/fakes';
import { X1I_OVERLAY, x1iOverlay } from '../src/overlay';
import { ARM64_BUSYBOX, ROOT_FILES } from './fakes';

describe('x1iOverlay', () => {
  const base = () => ({
    ...ROOT_FILES,
    magiskBusybox: ARM64_BUSYBOX,
  });

  it('includes shared Shelly Stargate helper alongside the standard frame-agent files', () => {
    const files = x1iOverlay(base());
    const paths = files.map((f) => f.path);
    expect(paths).toContain(X1I_OVERLAY.rc);
    expect(paths).toContain(X1I_OVERLAY.frameSh);
    expect(paths).toContain(X1I_OVERLAY.shellyStargateLibSh);
    expect(paths).toContain(X1I_OVERLAY.verify);
    expect(paths).toContain(X1I_OVERLAY.bundleKeys);
    expect(paths).toContain(X1I_OVERLAY.magiskBusybox);
  });

  it('adds valid RRO APKs and rejects zips without AndroidManifest.xml', () => {
    const apk = fakeApk('dev.glassworks.shelly_xl.overlay.hotspotname', { minSdk: 30 });
    const files = x1iOverlay({ ...base(), rros: { 'hotspot-name': apk } });
    expect(files.map((f) => f.path)).toContain(`${X1I_OVERLAY.rro}/hotspot-name.apk`);
    expect(() => x1iOverlay({ ...base(), rros: { 'hotspot-name': new Uint8Array([1, 2, 3, 4]) } })).toThrow();
  });

  it('rejects empty shelly_stargate_lib.sh', () => {
    expect(() => x1iOverlay({ ...base(), shellyStargateLibSh: new Uint8Array(0) })).toThrow(/empty/);
  });
});
