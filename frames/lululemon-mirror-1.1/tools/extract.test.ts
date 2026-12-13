import { createHash } from 'node:crypto';
import { crc32 } from 'node:zlib';
import { describe, expect, it, vi } from 'vitest';
import { buildGpt } from '@glassworks/rockusb/fakes';
import { checkDisk } from './backup.ts';
import { inspectAndroid, inspectBackup, saveImage, type Source } from './extract.ts';
import { checkHeader, layout, MiB } from './images.ts';

const capacity = 15 * 1024 * MiB;
function gpt(superStart = 300000) {
  const data = buildGpt([
    { name: 'boot_a', startLba: 2048, sectors: 131072 },
    { name: 'boot_b', startLba: 140000, sectors: 131072 },
    { name: 'super', startLba: superStart, sectors: 524288 },
    { name: 'userdata', startLba: 900000, sectors: 1000000 },
  ]);
  const h = new DataView(data.buffer, 512);
  h.setBigUint64(24, 1n, true);
  h.setBigUint64(32, BigInt(capacity / 512 - 1), true);
  h.setBigUint64(40, 34n, true);
  h.setBigUint64(48, BigInt(capacity / 512 - 34), true);
  h.setUint32(16, 0, true);
  h.setUint32(16, crc32(data.subarray(512, 604)), true);
  return data;
}

describe('read-only sources', () => {
  it('only offers super and boot_a and slices the exact GPT ranges', async () => {
    const slice = vi.fn((start: number) => start === 0 ? new Blob([gpt().slice()]) : new Blob());
    const result = await inspectBackup({ size: capacity, slice } as unknown as Blob);
    expect(result.sources.map(s => s.part)).toEqual(['super', 'boot_a']);
    expect(slice.mock.calls).toEqual([[0, 32768], [300000 * 512, 300000 * 512 + 256 * MiB], [MiB, 65 * MiB]]);
  });

  it('rejects damaged, overlapping and truncated backups', () => {
    const bad = gpt();
    bad[1050] = 7;
    expect(() => layout(bad, capacity)).toThrow();
    expect(() => layout(gpt(2048), capacity)).toThrow();
    expect(() => layout(gpt(), capacity - 512)).toThrow();
    expect(() => layout(new Uint8Array(32768), capacity)).toThrow();
  });

  it('rejects internal disks, partitions, non-USB devices and mounted sources', () => {
    const path = '/dev/disk99';
    const disk = { DeviceNode: path, Internal: false, Whole: true, BusProtocol: 'USB', DeviceBlockSize: 512, TotalSize: capacity };
    checkDisk(path, disk);
    for (const change of [{ Internal: true }, { Whole: false }, { BusProtocol: 'SATA' }, { MountPoint: '/Volumes/Example' }, { DeviceBlockSize: 4096 }]) {
      expect(() => checkDisk(path, { ...disk, ...change })).toThrow();
    }
  });

  it('stops on a different board before checking partitions', async () => {
    const run = vi.fn(async () => ({ code: 0, out: 'msm8916' }));
    await expect(inspectAndroid({ run, pullChunks: vi.fn() }, new AbortController().signal)).rejects.toThrow(/mirror_v1_1/);
    expect(run).toHaveBeenCalledTimes(1);
  });

  it('only opens the selected, readable partition on an authorized Mirror', async () => {
    const pullChunks = vi.fn(async function* () { yield Uint8Array.of(42); });
    const run = async (cmd: string) => {
      if (cmd === 'getprop ro.product.device') return { code: 0, out: 'mirror_v1_1' };
      if (cmd === 'getprop ro.build.version.sdk') return { code: 0, out: '29' };
      if (cmd.endsWith('blockdev --getsize64 /dev/block/by-name/super')) return { code: 0, out: String(3 * 1024 * MiB) };
      return { code: 1, out: '' };
    };
    const signal = new AbortController().signal;
    const { sources } = await inspectAndroid({ run, pullChunks }, signal);
    expect(sources.map(s => s.part)).toEqual(['super']);
    expect(pullChunks).not.toHaveBeenCalled();
    for await (const chunk of sources[0]!.read(signal)) expect(chunk[0]).toBe(42);
    expect(pullChunks).toHaveBeenCalledWith('/dev/block/by-name/super', signal);
  });

  it('keeps the report useful when ordinary ADB cannot read storage', async () => {
    const run = vi.fn(async (command: string) => {
      if (command === 'getprop ro.product.device') return { code: 0, out: 'mirror_v1_1' };
      if (command === 'getprop ro.build.version.sdk') return { code: 0, out: '29' };
      if (command === 'pm list packages -s') return { code: 0, out: [
        'package:com.android.settings', 'package:com.android.provision', 'package:com.android.permissioncontroller',
        'package:com.mirror.launcher', 'package:example.private',
      ].join('\n') };
      return { code: 1, out: 'Permission denied' };
    });
    const pullChunks = vi.fn();
    const result = await inspectAndroid({ run, pullChunks }, new AbortController().signal);
    expect(result.sources).toEqual([]);
    expect(result.report).toContain('Settings · name found');
    expect(result.report).toContain('Android Provision · name found');
    expect(result.report).toContain('Setup wizard · no standard name found');
    expect(result.report).toContain('Permission controller · name found');
    expect(result.report).toContain('Package installer · no standard name found');
    expect(result.report).toContain('Mirror launcher · name found');
    expect(result.report).not.toContain('example.private');
    expect(pullChunks).not.toHaveBeenCalled();
    expect(run.mock.calls.map(([cmd]) => cmd).join(' ')).not.toMatch(/userdata|reboot|\bsu\b|setprop/);
  });
});

function fixture() {
  const bytes = new Uint8Array(32768);
  const view = new DataView(bytes.buffer);
  view.setUint32(4096, 0x616c4467, true);
  view.setUint32(8192, 0x616c4467, true);
  view.setUint32(12288, 0x414c5030, true);
  const source: Source = {
    part: 'super', size: bytes.length,
    async *read() { yield bytes.subarray(0, 28); yield bytes.subarray(28); },
  };
  const written: Uint8Array<ArrayBuffer>[] = [];
  let saved: File = new File([], 'test');
  const sink = {
    write: async (b: Uint8Array) => { written.push(b.slice()); },
    abort: vi.fn(async () => {}),
    close: vi.fn(async () => { saved = new File(written, 'test'); }),
  };
  const dest = {
    getFile: async () => saved,
    createWritable: vi.fn(async () => sink as unknown as FileSystemWritableFileStream),
  };
  const controller = new AbortController();
  const run = () => saveImage(source, dest, controller.signal, () => {});
  return { bytes, source, sink, dest, run, controller };
}

describe('verified output', () => {
  it('checks Android headers across chunks and matches an independent SHA-256', async () => {
    const { bytes, run, dest } = fixture();
    expect(() => checkHeader('boot_a', bytes)).toThrow();
    expect(await run()).toBe(createHash('sha256').update(bytes).digest('hex'));
    expect((await dest.getFile()).size).toBe(bytes.length);
    await expect(run()).rejects.toThrow(/Existing files/);
    expect(dest.createWritable).toHaveBeenCalledTimes(1);
  });

  it.each(['short', 'long', 'wrong header', 'cancel'])('discards output on %s', async reason => {
    const { bytes, source, sink, run, controller } = fixture();
    if (reason === 'short') source.size++;
    if (reason === 'long') source.size--;
    if (reason === 'wrong header') bytes.fill(0);
    if (reason === 'cancel') sink.write = async () => { controller.abort(); };
    await expect(run()).rejects.toThrow();
    expect(sink.abort).toHaveBeenCalledOnce();
    expect(sink.close).not.toHaveBeenCalled();
  });

  it('rejects a same-length readback with changed content', async () => {
    const bad = fixture();
    bad.dest.getFile = async () => bad.sink.close.mock.calls.length ? new File([new Uint8Array(bad.bytes.length)], 'test') : new File([], 'test');
    await expect(bad.run()).rejects.toThrow(/SHA-256/);
  });
});
