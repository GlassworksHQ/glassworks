import { describe, expect, it } from 'vitest';
import { XL_RESCUE_RC, XL_RESCUE_SH, xlRescueBoot, xlRescueOverlay } from '../src/rescue';

const dec = (b: Uint8Array) => new TextDecoder().decode(b);

describe('xlRescueOverlay', () => {
  it('ships only rescue.rc and rescue.sh with executable mode on the script', () => {
    const files = xlRescueOverlay();
    expect(files.map((f) => [f.path, f.mode.toString(8)])).toEqual([
      ['overlay.d/rescue.rc', '644'],
      ['overlay.d/sbin/rescue.sh', '755'],
    ]);
    expect(dec(files[0]!.data)).toBe(XL_RESCUE_RC);
    expect(dec(files[1]!.data)).toBe(XL_RESCUE_SH);
    expect(XL_RESCUE_SH).toContain('pm enable cloud.shelly.stargate');
    expect(XL_RESCUE_SH).toContain('pm enable cloud.shelly.placeholder');
    expect(XL_RESCUE_SH).toContain('am start -a android.intent.action.MAIN -c android.intent.category.HOME');
  });
});

describe('xlRescueBoot', () => {
  it('refuses an already Magisk-patched boot image', async () => {
    await expect(xlRescueBoot(new Uint8Array(64), new Uint8Array(64), {
      isPatched: async () => true,
      patch: async () => { throw new Error('must not patch'); },
    })).rejects.toThrow(/not on its original boot image/);
  });

  it('patches a clean stock boot image with arm64 Magisk, cache preinit, and the rescue overlay', async () => {
    const boot = new Uint8Array([1, 2, 3, 4]);
    const magiskApk = new Uint8Array([5, 6, 7, 8]);
    let seen: { abi: string; preinitDevice?: string; paths: string[] } | undefined;
    const res = await xlRescueBoot(boot, magiskApk, {
      isPatched: async () => false,
      patch: async (input) => {
        seen = { abi: input.abi, preinitDevice: input.preinitDevice, paths: input.overlay.map((o) => o.path) };
        return { image: new Uint8Array([9, 9, 9, 9]), log: ['patched rescue'] };
      },
    });
    expect(seen).toEqual({
      abi: 'arm64-v8a',
      preinitDevice: 'cache',
      paths: ['overlay.d/rescue.rc', 'overlay.d/sbin/rescue.sh'],
    });
    expect(res.log).toEqual(['patched rescue']);
  });
});
