import { describe, expect, it } from 'vitest';
import { X2I_OVERLAY, x2iOverlay } from '../src/overlay';
import { ARM64_BUSYBOX, ROOT_FILES } from './fakes';

describe('x2iOverlay', () => {
  it('packs the shared Shelly Stargate helper and frame-agent files into Magisk overlay.d', () => {
    const files = x2iOverlay({ ...ROOT_FILES, magiskBusybox: ARM64_BUSYBOX });
    const paths = new Set(files.map((f) => f.path));
    expect(paths.has(X2I_OVERLAY.rc)).toBe(true);
    expect(paths.has(X2I_OVERLAY.frameSh)).toBe(true);
    expect(paths.has(X2I_OVERLAY.shellyStargateLibSh)).toBe(true);
    expect(paths.has(X2I_OVERLAY.agentSh)).toBe(true);
    expect(paths.has(X2I_OVERLAY.verify)).toBe(true);
  });

  it('refuses a non-arm64 busybox', () => {
    expect(() => x2iOverlay({ ...ROOT_FILES, magiskBusybox: new Uint8Array(64) })).toThrow(/arm64 ELF/);
  });
});
