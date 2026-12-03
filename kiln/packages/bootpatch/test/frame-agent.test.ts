import { describe, expect, it } from 'vitest';
import { FRAME_AGENT_OVERLAY, frameAgentOverlay } from '../src';

const enc = new TextEncoder();

function storedZip(name = 'desc.txt'): Uint8Array {
  const n = enc.encode(name);
  const cd = new Uint8Array(46 + n.length);
  const c = new DataView(cd.buffer);
  c.setUint32(0, 0x02014b50, true);
  c.setUint16(28, n.length, true);
  cd.set(n, 46);
  const end = new Uint8Array(22);
  const e = new DataView(end.buffer);
  e.setUint32(0, 0x06054b50, true);
  e.setUint16(10, 1, true);
  e.setUint32(12, cd.length, true);
  e.setUint32(16, 0, true);
  const zip = new Uint8Array(cd.length + end.length);
  zip.set(cd); zip.set(end, cd.length);
  return zip;
}

const base = {
  rc: enc.encode('service glassworks_agent /system/bin/sh\n'),
  frameSh: enc.encode('FRAME_ID=test\n'),
  loaderSh: enc.encode('#!/system/bin/sh\n'),
  agentLibSh: enc.encode('# lib\n'),
  agentSh: enc.encode('#!/system/bin/sh\n'),
  updateSh: enc.encode('#!/system/bin/sh\n'),
  firstbootSh: enc.encode('#!/system/bin/sh\n'),
  magiskBusybox: enc.encode('bb'),
};

describe('frameAgentOverlay', () => {
  it('emits the core frame-agent paths with default 0755 executable mode', () => {
    const files = frameAgentOverlay(base);
    expect(files.map((f) => [f.path, f.mode.toString(8)])).toEqual([
      [FRAME_AGENT_OVERLAY.rc, '644'],
      [FRAME_AGENT_OVERLAY.frameSh, '644'],
      [FRAME_AGENT_OVERLAY.loaderSh, '755'],
      [FRAME_AGENT_OVERLAY.agentLibSh, '644'],
      [FRAME_AGENT_OVERLAY.agentSh, '755'],
      [FRAME_AGENT_OVERLAY.updateSh, '755'],
      [FRAME_AGENT_OVERLAY.firstbootSh, '755'],
      [FRAME_AGENT_OVERLAY.magiskBusybox, '755'],
    ]);
  });

  it('includes optional verify, bundlePub, adbKeys, bootAnimation, custom execMode, and extra files', () => {
    const files = frameAgentOverlay({
      ...base,
      verify: enc.encode('elf'),
      bundlePub: enc.encode(`${'ab'.repeat(32)}\n`),
      adbKeys: enc.encode('QAAAAtest host@dev\n'),
      bootAnimation: storedZip(),
      execMode: 0o700,
      extra: [{ path: 'overlay.d/sbin/custom.sh', mode: 0o700, data: enc.encode('#!/bin/sh\n') }],
    });
    expect(files.map((f) => [f.path, f.mode.toString(8)])).toEqual([
      [FRAME_AGENT_OVERLAY.rc, '644'],
      [FRAME_AGENT_OVERLAY.frameSh, '644'],
      [FRAME_AGENT_OVERLAY.loaderSh, '700'],
      [FRAME_AGENT_OVERLAY.agentLibSh, '644'],
      [FRAME_AGENT_OVERLAY.agentSh, '700'],
      [FRAME_AGENT_OVERLAY.updateSh, '700'],
      [FRAME_AGENT_OVERLAY.firstbootSh, '700'],
      [FRAME_AGENT_OVERLAY.magiskBusybox, '700'],
      [FRAME_AGENT_OVERLAY.verify, '700'],
      [FRAME_AGENT_OVERLAY.bundlePub, '644'],
      [FRAME_AGENT_OVERLAY.adbKeys, '600'],
      [FRAME_AGENT_OVERLAY.bootAnimation, '644'],
      ['overlay.d/sbin/custom.sh', '700'],
    ]);
  });

  it('rejects bad adb keys, bad public keys, empty verifier, empty busybox, and empty boot animation', () => {
    expect(() => frameAgentOverlay({ ...base, adbKeys: enc.encode('ssh-rsa AAAA') })).toThrow(/QAAAA/);
    expect(() => frameAgentOverlay({ ...base, bundlePub: enc.encode('not-hex') })).toThrow(/public key/);
    expect(() => frameAgentOverlay({ ...base, verify: new Uint8Array(0) })).toThrow(/verifier/);
    expect(() => frameAgentOverlay({ ...base, magiskBusybox: new Uint8Array(0) })).toThrow(/busybox/);
    expect(() => frameAgentOverlay({ ...base, bootAnimation: new Uint8Array(0) })).toThrow(/boot animation/);
  });

  // #1432: the Shelly XL's boot image declared the install service with nothing to check a bundle against.
  describe('a frame that installs bundles', () => {
    const rc = enc.encode('service glassworks_bundle /system/bin/sh ${MAGISKTMP}/glassworks_loader.sh install\n    oneshot\n');
    const trust = { verify: enc.encode('elf'), bundlePub: enc.encode(`${'ab'.repeat(32)}\n`) };

    it('takes the hybrid keyring alone as the key', () => {
      const bundleKeys = enc.encode(`${'ab'.repeat(32)} ${'cd'.repeat(32)}\n`);
      const hybrid = enc.encode('elf --hybrid');
      const files = frameAgentOverlay({ ...base, rc, verify: hybrid, bundleKeys });
      expect(files.find((f) => f.path === FRAME_AGENT_OVERLAY.bundleKeys)?.mode).toBe(0o644);
      expect(files.some((f) => f.path === FRAME_AGENT_OVERLAY.bundlePub)).toBe(false);
      expect(() => frameAgentOverlay({ ...base, rc, bundleKeys })).toThrow(/installs frame bundles/);
      expect(() => frameAgentOverlay({ ...base, rc, verify: trust.verify, bundleKeys })).toThrow(/hybrid verifier/);
      expect(() => frameAgentOverlay({ ...base, rc, verify: trust.verify, bundleKeys: enc.encode('ab cd\n'), verify: hybrid })).toThrow(/keyring/);
      const five = enc.encode(`${'ab'.repeat(32)} ${'cd'.repeat(32)}\n`.repeat(5));
      expect(() => frameAgentOverlay({ ...base, rc, verify: hybrid, bundleKeys: five })).toThrow(/keyring/);
    });

    it('needs both the verifier and the bundle key', () => {
      expect(() => frameAgentOverlay({ ...base, rc })).toThrow(/installs frame bundles/);
      expect(() => frameAgentOverlay({ ...base, rc, verify: trust.verify })).toThrow(/installs frame bundles/);
      expect(() => frameAgentOverlay({ ...base, rc, bundlePub: trust.bundlePub })).toThrow(/installs frame bundles/);
      expect(frameAgentOverlay({ ...base, rc, ...trust }).map((f) => f.path)).toEqual(
        expect.arrayContaining([FRAME_AGENT_OVERLAY.verify, FRAME_AGENT_OVERLAY.bundlePub]),
      );
    });

    it('builds without them only when the issue that adds them is named, and not once they are there', () => {
      expect(frameAgentOverlay({ ...base, rc, bundleTrustPending: '#1432' })).toHaveLength(8);
      expect(() => frameAgentOverlay({ ...base, rc, ...trust, bundleTrustPending: '#1432' })).toThrow(/drop it/);
    });

    it('leaves a frame without the install service alone', () => {
      expect(frameAgentOverlay(base)).toHaveLength(8);
    });
  });
});
