import { describe, expect, it } from 'vitest';
import { VTH_OVERLAY, vthOverlay } from '../src/overlay';
import { ARM64_BUSYBOX, ROOT_FILES } from './fakes';

describe('vthOverlay', () => {
  it('builds the arm64 frame-agent overlay files', () => {
    const files = vthOverlay({ ...ROOT_FILES, magiskBusybox: ARM64_BUSYBOX });
    const paths = files.map((f) => f.path);
    expect(paths).toContain(VTH_OVERLAY.rc);
    expect(paths).toContain(VTH_OVERLAY.frameSh);
    expect(paths).toContain(VTH_OVERLAY.agentSh);
    expect(paths).toContain(VTH_OVERLAY.magiskBusybox);
    expect(paths).toContain(VTH_OVERLAY.verify);
  });

  it('rejects non-arm64 busybox or missing FRAME_ID', () => {
    expect(() => vthOverlay({ ...ROOT_FILES, magiskBusybox: new Uint8Array(32) })).toThrow(/arm64 ELF/);
    expect(() => vthOverlay({ ...ROOT_FILES, frameSh: new TextEncoder().encode('# empty\n'), magiskBusybox: ARM64_BUSYBOX })).toThrow(/FRAME_ID/);
  });
});
