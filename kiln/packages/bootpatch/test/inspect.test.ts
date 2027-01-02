import { afterEach, describe, expect, it, vi } from 'vitest';
import { gzipSync } from 'node:zlib';
import { inspectBoot, patchBootImage, readBootHeader, unpackRamdisk } from '../src/index';
import { bootId } from '../src/bootimage';
import { fetchWasm } from '../src/compress';
import { S_IFREG, bootImage, cpioNewc, elf, pattern } from './vectors/synth';

const cpio = (extra = '') => cpioNewc([{ name: 'init', mode: S_IFREG | 0o750, data: elf(0xb7, pattern(500, 1)) }, { name: 'init.rc', mode: S_IFREG | 0o750, data: `on init\n${extra}` }]);
const gz = (d: Uint8Array) => new Uint8Array(gzipSync(d));
const image = (o: Partial<Parameters<typeof bootImage>[0]> = {}) => bootImage({
  version: 0, pageSize: 2048, kernel: pattern(5000, 2), ramdisk: gz(cpio()), second: pattern(3000, 3), cmdline: 'console=ttyFIQ0 androidboot.selinux=permissive', id: 'sha1', size: 0x40000, ...o,
});
const magisk = { magiskinit: elf(0xb7, pattern(100, 4)), magisk: elf(0xb7, pattern(100, 5)), initLd: elf(0xb7, pattern(100, 6)) };

describe('a look into a boot image', () => {
  it('says what its header and blocks are', async () => {
    const whole = image();
    const { kernelData, ramdiskData, secondData } = await inspectBoot(whole);
    whole.set(await bootId('SHA-1', [kernelData, ramdiskData, secondData]), 576);
    const b = await inspectBoot(whole);
    expect(b).toMatchObject({ version: 0, pageSize: 2048, kernel: { size: 5000 }, second: { size: 3000 }, id: 'ok', after: 'empty', signed: [] });
    expect(b.cmdline).toBe('console=ttyFIQ0 androidboot.selinux=permissive');
    expect([...(await unpackRamdisk(b.ramdiskData)).files.keys()]).toEqual(['init', 'init.rc']);
  });

  it('describes what the patcher refuses, and never changes it', async () => {
    const odd = image({ tail: pattern(4096, 9) });
    const before = odd.slice();
    await expect(patchBootImage({ boot: odd, headerVersion: 0, magisk, overlay: [] })).rejects.toThrow(/data after its last block/);
    expect(await inspectBoot(odd)).toMatchObject({ after: 'data', signed: [] });
    const footer = image();
    footer.set(new TextEncoder().encode('AVBf'), footer.length - 64);
    expect((await inspectBoot(footer)).signed).toEqual(['AVB footer']);
    const wrong = image();
    wrong[2048]! ^= 1;
    expect((await inspectBoot(wrong)).id).toBe('wrong');
    expect(odd).toEqual(before);
  });

  it('gives up on leftovers that nearly match everywhere, and says that it can\'t tell', async () => {
    const kernel = new Uint8Array(6 << 20).fill(0x41);
    kernel[kernel.length - 1] = 0x42;
    const img = image({ kernel, size: 14 << 20, tail: new Uint8Array(6 << 20).fill(0x41) });
    const began = performance.now();
    expect((await inspectBoot(img)).after).toBe('unclear');
    expect(performance.now() - began).toBeLessThan(3000);
  });

  it('takes a ramdisk whose size counts its padding, as the patcher does', async () => {
    const packed = gz(cpio());
    const padded = new Uint8Array(Math.ceil((packed.length + 1) / 4) * 4);
    padded.set(packed);
    expect((await unpackRamdisk(padded)).files.has('init.rc')).toBe(true);
  });

  it.each<[string, () => Uint8Array, RegExp]>([
    ['one that unpacks to far more than any ramdisk', () => gz(new Uint8Array(3 << 20)), /more than 1 MiB/],
    ['a cut one', () => gz(cpio('x'.repeat(5000))).subarray(0, 300), /./],
    ['damaged gzip', () => { const d = gz(cpio()); d.fill(0xff, 20, 60); return d; }, /./],
    ['gzip with no cpio in it', () => gz(pattern(5000, 7)), /no cpio header/],
    ['another format', () => pattern(500, 8), /Unsupported ramdisk format/],
    ['nothing', () => new Uint8Array(0), /./],
  ])('%s ends with an error', async (_what, data, why) => {
    await expect(unpackRamdisk(data(), { bytes: 1 << 20, ms: 5000 })).rejects.toThrow(why);
  });

  it.each<[string, Uint8Array]>([['nothing', new Uint8Array(0)], ['all cc', new Uint8Array(8192).fill(0xcc)], ['a header alone', image().slice(0, 2048)], ['noise', pattern(8192, 1)]])('%s is no image, or one that says why', async (_what, d) => {
    await expect(inspectBoot(d)).rejects.toThrow();
    expect(() => readBootHeader(d)).not.toThrow();
  });
});

describe('the download of the compressors', () => {
  afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });
  it('ends when nothing comes, in words the page knows, so that the next try starts a new one', async () => {
    const late = new AbortController();
    const timeout = vi.spyOn(AbortSignal, 'timeout').mockReturnValue(late.signal);
    vi.stubGlobal('fetch', (_url: URL, { signal }: RequestInit) => Promise.resolve({ ok: true, arrayBuffer: () => new Promise((_, no) => { signal!.addEventListener('abort', () => { no(signal!.reason as Error); }); }) }));
    const load = fetchWasm(new URL('https://kiln.example/bootpatch.wasm'));
    setTimeout(() => { late.abort(new DOMException('The operation timed out.', 'TimeoutError')); }, 5);
    await expect(load).rejects.toThrow('could not download bootpatch.wasm: The operation timed out.');
    expect(timeout).toHaveBeenCalledWith(60_000);
  });
});
