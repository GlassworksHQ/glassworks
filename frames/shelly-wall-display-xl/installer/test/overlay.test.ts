// The overlay contract with the frame's root side: the paths and modes the patched ramdisk carries, and what is refused
// before anything is written.
import { describe, expect, it } from 'vitest';
import { XL_OVERLAY, xlOverlay } from '../src/overlay';
import { ARM64_BUSYBOX, ROOT_FILES } from './fakes';

const enc = new TextEncoder();
const crc32 = (d: Uint8Array) => { let c = ~0; for (const b of d) { c ^= b; for (let k = 0; k < 8; k++) c = (c >>> 1) ^ (0xedb88320 & -(c & 1)); } return ~c >>> 0; };
/** A one-file zip; `method` 8 marks it deflated (its bytes aren't), enough for the STORED check. */
function zip(name: string, data: Uint8Array, method = 0): Uint8Array {
  const n = enc.encode(name);
  const local = new Uint8Array(30 + n.length), cd = new Uint8Array(46 + n.length), end = new Uint8Array(22);
  const lv = new DataView(local.buffer), cv = new DataView(cd.buffer), ev = new DataView(end.buffer);
  lv.setUint32(0, 0x04034b50, true); lv.setUint16(8, method, true); lv.setUint32(14, crc32(data), true);
  lv.setUint32(18, data.length, true); lv.setUint32(22, data.length, true); lv.setUint16(26, n.length, true); local.set(n, 30);
  cv.setUint32(0, 0x02014b50, true); cv.setUint16(10, method, true); cv.setUint32(16, crc32(data), true);
  cv.setUint32(20, data.length, true); cv.setUint32(24, data.length, true); cv.setUint16(28, n.length, true); cd.set(n, 46);
  ev.setUint32(0, 0x06054b50, true); ev.setUint16(8, 1, true); ev.setUint16(10, 1, true); ev.setUint32(12, cd.length, true); ev.setUint32(16, local.length + data.length, true);
  const out = new Uint8Array(local.length + data.length + cd.length + end.length);
  out.set(local); out.set(data, local.length); out.set(cd, local.length + data.length); out.set(end, local.length + data.length + cd.length);
  return out;
}
const base = { ...ROOT_FILES, magiskBusybox: ARM64_BUSYBOX };

describe('the overlay', () => {
  it('carries the rc, the frame config, the shared loader and agent lib, the agent, the update and firstboot services, and Magisk\'s busybox at fixed paths and modes', () => {
    expect(xlOverlay(base).map((f) => [f.path, f.mode.toString(8)])).toEqual([
      ['overlay.d/glassworks.rc', '644'],
      ['overlay.d/sbin/glassworks_frame.sh', '644'],
      ['overlay.d/sbin/glassworks_loader.sh', '755'],
      ['overlay.d/sbin/glassworks_agent_lib.sh', '644'],
      ['overlay.d/sbin/glassworks_agent.sh', '755'],
      ['overlay.d/sbin/glassworks_update.sh', '755'],
      ['overlay.d/sbin/glassworks_firstboot.sh', '755'],
      ['overlay.d/sbin/magisk-busybox', '755'],
    ]);
  });

  it('adds the installer adb key, the boot animation and the runtime resource overlays when given', () => {
    const files = xlOverlay({
      ...base, adbKeys: enc.encode('QAAAAfakekey kiln@test\n'),
      bootAnimation: zip('desc.txt', enc.encode('1280 800 30\n')),
      rros: { 'hotspot-name': zip('AndroidManifest.xml', enc.encode('<m/>')), 'boot-strings': zip('AndroidManifest.xml', enc.encode('<m/>')) },
    });
    expect(files.slice(8).map((f) => [f.path, f.mode.toString(8)])).toEqual([
      [XL_OVERLAY.adbKeys, '600'],
      [XL_OVERLAY.bootAnimation, '644'],
      [`${XL_OVERLAY.rro}/hotspot-name.apk`, '644'],
      [`${XL_OVERLAY.rro}/boot-strings.apk`, '644'],
    ]);
  });

  it('refuses what the panel couldn\'t use', () => {
    expect(() => xlOverlay({ ...base, rc: enc.encode('on boot\n') })).toThrow(/declares no service/);
    expect(() => xlOverlay({ ...base, agentSh: enc.encode('echo') })).toThrow(/glassworks_agent.sh is not a script/);
    const arm32 = ARM64_BUSYBOX.slice(); arm32[18] = 0x28;
    expect(() => xlOverlay({ ...base, magiskBusybox: arm32 })).toThrow(/not an arm64 ELF/);
    expect(() => xlOverlay({ ...base, adbKeys: enc.encode('ssh-rsa AAAA') })).toThrow(/QAAAA/);
    expect(() => xlOverlay({ ...base, bootAnimation: zip('part0/0.png', enc.encode('x'), 8) })).toThrow(/must be STORED/);
    expect(() => xlOverlay({ ...base, rros: { 'hotspot-name': zip('classes.dex', enc.encode('x')) } })).toThrow(/hotspot-name.apk has no AndroidManifest.xml/);
  });
});
