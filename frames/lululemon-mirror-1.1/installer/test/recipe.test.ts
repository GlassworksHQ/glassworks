import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';
import { withNewer } from '@glassworks/app-adb/fakes';
import { describe, expect, it } from 'vitest';
import { restoreFromBackup, type InstallerLink } from '@glassworks/kiln-core';
import { Mirror11AdbInstallerLink } from '../src/usb';
import { MIRROR11_APP } from '../src/app';
import { provision } from '../src/provision';
import {
  MIRROR11_GPT_NAMES,
  UBOOT_ENV_SIZE,
  blankUbootEnv,
  buildBootargsChunks,
  buildPersistentBootcmd,
  buildUbootEnvImage,
  isGlassworksUbootEnv,
  mirror11Overlay,
  mirror11Recipe,
  parseBootHeader,
  parseMdHexDump,
  parseMmcPartNames,
  parseUbootEnvImage,
  parseVbmetaInfo,
  ubootEnvForPatchedBoot,
} from '../src/index';

const here = dirname(fileURLToPath(import.meta.url));
const rootToolsDir = join(here, '..', '..', 'tools', 'root');

/** Minimal synthetic Android boot header v1 image (pageSize=2048) for unit tests. */
function makeHeaderV1Boot(kernelBytes: number, ramdiskData: Uint8Array, totalSize = 65536): Uint8Array {
  const page = 2048;
  const img = new Uint8Array(totalSize);
  img.set(new TextEncoder().encode('ANDROID!'), 0);
  const view = new DataView(img.buffer);
  view.setUint32(8, kernelBytes, true);
  view.setUint32(16, ramdiskData.byteLength, true);
  view.setUint32(36, page, true);
  view.setUint32(40, 1, true); // header_version = 1
  view.setUint32(1632, 1648, true); // header_size = 1648
  const kPages = Math.ceil(kernelBytes / page);
  img.set(ramdiskData, (1 + kPages) * page);
  return img;
}

function fakeArm64Elf(tag = ''): Uint8Array {
  const b = new Uint8Array(64);
  b.set([0x7f, 0x45, 0x4c, 0x46], 0); // \x7fELF
  b[18] = 0xb7; // EM_AARCH64
  if (tag) b.set(new TextEncoder().encode(tag), 24);
  return b;
}

const fakeKeyring = new TextEncoder().encode(`${'a'.repeat(64)} ${'b'.repeat(64)}\n`);

function makeSyntheticVbmeta(authSize = 64, auxSize = 128): Uint8Array {
  const total = 256 + authSize + auxSize;
  const buf = new Uint8Array(Math.max(4096, total));
  buf.set(new TextEncoder().encode('AVB0'), 0);
  const view = new DataView(buf.buffer);
  view.setBigUint64(12, BigInt(authSize), false);
  view.setBigUint64(20, BigInt(auxSize), false);
  buf[256] = 0x42;
  return buf;
}

describe('Mirror 1.1 U-Boot environment block', () => {
  it('round-trips CRC32-checked 4 KiB env and detects Glassworks marker', async () => {
    const cmd = buildPersistentBootcmd({
      kernelSectors: 0xf200,
      ramdiskStartOffsetSectors: 0xf204,
      ramdiskSectors: 0x3800,
      ramdiskBytes: 0x700000,
    });
    expect(cmd).toContain('mmc read 0x43000000 0x4000 0x80');
    expect(cmd).toContain('mmc read 0x40480000 0x28004 0xf200');
    expect(cmd).toContain('fdt set /chosen bootargs "$a1 $a2 $a3 $a4"');
    expect(cmd).toContain('booti 0x40480000 0x44800000:0x700000 0x43000040');

    const vbmeta = await parseVbmetaInfo(makeSyntheticVbmeta());
    expect(vbmeta.size).toBe(256 + 64 + 128);
    expect(vbmeta.digest).toMatch(/^[0-9a-f]{64}$/);
    const chunks = buildBootargsChunks({ vbmeta });
    expect(chunks.map(([k]) => k)).toEqual(['a1', 'a2', 'a3', 'a4']);
    expect(chunks[2]![1]).toContain('androidboot.keystore=software');
    expect(chunks[3]![1]).toContain(`androidboot.vbmeta.size=${vbmeta.size}`);

    const mdSample = '45002000: 41 56 42 30 00 00 00 01 00 00 00 00 00 00 00 00    AVB0............\n';
    expect(Array.from(parseMdHexDump(mdSample, '45002000').subarray(0, 4))).toEqual([0x41, 0x56, 0x42, 0x30]);

    const env = buildUbootEnvImage({
      glassworks_frame: 'lululemon-mirror-1.1',
      bootdelay: '2',
      bootcmd: cmd,
    });
    expect(env.byteLength).toBe(UBOOT_ENV_SIZE);
    expect(await isGlassworksUbootEnv(env)).toBe(true);
    const parsed = parseUbootEnvImage(env);
    expect(parsed?.bootdelay).toBe('2');
    expect(parsed?.bootcmd).toBe(cmd);

    // Corrupted byte fails CRC32
    const bad = new Uint8Array(env);
    bad[10] = (bad[10] ?? 0) ^ 0xff;
    expect(parseUbootEnvImage(bad)).toBeNull();
    expect(await isGlassworksUbootEnv(bad)).toBe(false);

    // Stock blank 4 KiB block fails CRC32 (stock "bad CRC, using default environment" -> boota mmc2)
    expect(parseUbootEnvImage(blankUbootEnv())).toBeNull();
    expect(await isGlassworksUbootEnv(blankUbootEnv())).toBe(false);
  });

  it('derives exact sector offsets for booti from a header-v1 boot image + vbmeta_a', async () => {
    const ram = gzipSync(new Uint8Array([1, 2, 3, 4]));
    const boot = makeHeaderV1Boot(4096, new Uint8Array(ram));
    const parsedBoot = parseBootHeader(boot);
    expect(parsedBoot.headerVersion).toBe(1);
    const env = await ubootEnvForPatchedBoot(boot, makeSyntheticVbmeta());
    expect(await isGlassworksUbootEnv(env)).toBe(true);
    const vars = parseUbootEnvImage(env)!;
    expect(vars.bootdelay).toBe('2');
    expect(vars.initrd_high).toBe('0xffffffffffffffff');
    expect(vars.fdt_high).toBe('0xffffffffffffffff');
    expect(vars.stock_bootcmd).toBe('boota mmc2');
    expect(vars.a4).toContain('androidboot.vbmeta.size=448');
    expect(vars.bootcmd).toContain('mmc read 0x44800000 0x2800c '); // 0x28000 + (1 + 2)*2048/512 = 0x2800c
  });
});

describe('Mirror 1.1 overlay validation', () => {
  const realRc = readFileSync(join(rootToolsDir, 'glassworks.rc'));
  const realFrameSh = readFileSync(join(rootToolsDir, 'glassworks_frame.sh'));
  const realAgentSh = readFileSync(join(rootToolsDir, 'glassworks_agent.sh'));
  const stubSh = new TextEncoder().encode('#!/system/bin/sh\nexit 0\n');

  it('accepts the real PR 2 Mirror 1.1 root files and refuses u:r:su:s0', () => {
    const files = mirror11Overlay({
      rc: realRc,
      frameSh: realFrameSh,
      loaderSh: stubSh,
      agentLibSh: stubSh,
      agentSh: realAgentSh,
      updateSh: stubSh,
      firstbootSh: stubSh,
      magiskBusybox: fakeArm64Elf(),
      verify: fakeArm64Elf('--hybrid'),
      bundleKeys: fakeKeyring,
    });
    expect(files.some((f) => f.path.endsWith('glassworks.rc'))).toBe(true);
    expect(files.some((f) => f.path.endsWith('glassworks_frame.sh'))).toBe(true);

    const badRc = new TextEncoder().encode('service bad /system/bin/sh /x\n    seclabel u:r:su:s0\n');
    expect(() => mirror11Overlay({
      rc: badRc,
      frameSh: realFrameSh,
      loaderSh: stubSh,
      agentLibSh: stubSh,
      agentSh: realAgentSh,
      updateSh: stubSh,
      firstbootSh: stubSh,
      magiskBusybox: fakeArm64Elf(),
      verify: fakeArm64Elf('--hybrid'),
      bundleKeys: fakeKeyring,
    })).toThrow(/u:r:su:s0/);
  });
});

describe('Mirror 1.1 Kiln recipe', () => {
  it('parses real mmc part output and checks chip + layout + patch + writesAfterBoot order', async () => {
    const sampleMmcPart = MIRROR11_GPT_NAMES.map(
      (n, i) => `  ${i + 1}\t0x00004000\t0x00005fff\t"${n}"`,
    ).join('\n');
    expect(parseMmcPartNames(sampleMmcPart)).toEqual([...MIRROR11_GPT_NAMES]);

    const smallBoot = makeHeaderV1Boot(4096, new Uint8Array(gzipSync(new Uint8Array([7, 8, 9]))));
    const patchedBoot = makeHeaderV1Boot(4096, new Uint8Array(gzipSync(new Uint8Array([7, 8, 9, 10, 11]))));
    const smallParts: Record<string, number> = {
      uboot_env: UBOOT_ENV_SIZE,
      dtbo_a: 4096,
      vbmeta_a: 4096,
      misc: 4096,
      boot_b: smallBoot.byteLength,
      boot: smallBoot.byteLength,
    };

    const recipe = mirror11Recipe({
      parts: smallParts,
      busybox: async () => fakeArm64Elf(),
      patch: async () => ({ image: patchedBoot, log: ['mock patched v1'], wasMagisk: false, magiskConfig: '' }),
      isPatched: async (b) => b.byteLength === patchedBoot.byteLength && b[6144] === patchedBoot[6144],
    });

    const chipMsg = await recipe.fel.checkChip({
      log: () => {},
      inspectUboot: async () => ({ partitions: [...MIRROR11_GPT_NAMES], envHex: '' }),
    });
    expect(chipMsg).toContain('12 GPT partitions');

    const link: InstallerLink = {
      log: () => {},
      getvar: async () => '',
      partitionSize: async (name) => smallParts[name]!,
      readPartition: async (name) => (name === 'boot' ? smallBoot : new Uint8Array(smallParts[name]!)),
      flashVerified: async () => {},
      reboot: async () => {},
    };
    expect(await recipe.checkLayout(link)).toContain('lululemon Studio Mirror 1.1');

    const realRc = readFileSync(join(rootToolsDir, 'glassworks.rc'));
    const realFrameSh = readFileSync(join(rootToolsDir, 'glassworks_frame.sh'));
    const realAgentSh = readFileSync(join(rootToolsDir, 'glassworks_agent.sh'));
    const stubSh = new TextEncoder().encode('#!/system/bin/sh\nexit 0\n');
    const assets: Record<string, Uint8Array> = {
      magisk: new Uint8Array([1]),
      'mirror11-rc': realRc,
      'mirror11-frame-sh': realFrameSh,
      'loader-sh': stubSh,
      'agent-lib-sh': stubSh,
      'mirror11-agent-sh': realAgentSh,
      'update-sh': stubSh,
      'firstboot-sh': stubSh,
      'mirror11-verify': fakeArm64Elf('--hybrid'),
      'bundle-keys': fakeKeyring,
    };
    const backup = new Map<string, Uint8Array>([
      ['uboot_env', blankUbootEnv()],
      ['vbmeta_a', makeSyntheticVbmeta()],
      ['boot', smallBoot],
    ]);

    const out = await recipe.patchBoot({
      backup,
      asset: async (n) => assets[n]!,
      hasAsset: async () => false,
      adbPublicKey: '',
      branding: false,
      log: () => {},
    });
    expect(out).toBe(patchedBoot);
    // U-Boot env must NEVER be written before boot_b
    expect(await recipe.writesBeforeBoot({ backup, asset: async (n) => assets[n]!, adbPublicKey: '', branding: false, log: () => {} })).toEqual([]);
    // U-Boot env IS written after boot_b verifies
    const after = await recipe.writesAfterBoot!({ backup, asset: async (n) => assets[n]!, adbPublicKey: '', branding: false, log: () => {} });
    expect(after).toHaveLength(1);
    expect(after[0]!.part).toBe('uboot_env');
    expect(await isGlassworksUbootEnv(after[0]!.data)).toBe(true);
  });

  it('restores saved stock boot_b (not boot_a) last during Undo, after the erase, and propagates explicit reboot errors', async () => {
    const stockBootA = new Uint8Array(64).fill(0xaa);
    const stockBootB = new Uint8Array(64).fill(0xbb);
    const stockEnv = blankUbootEnv();
    const recipe = mirror11Recipe({ isPatched: async () => false });
    const written = new Map<string, Uint8Array>();
    const order: string[] = [];
    let rebooted = false;
    const link: InstallerLink = {
      log: () => {},
      getvar: async () => '',
      partitionSize: async (name) => (name === 'uboot_env' ? UBOOT_ENV_SIZE : 64),
      readPartition: async (name) => new Uint8Array(name === 'misc' ? 4096 : 64),
      flashVerified: async (name, data) => { order.push(name); written.set(name, data.slice()); },
      readStorage: async () => new Uint8Array(64).fill(1),
      eraseStorage: async () => { order.push('app storage'); },
      flushWrites: async () => { order.push('flush'); },
      reboot: async () => { rebooted = true; },
    };
    const files = new Map<string, Uint8Array>([
      ['boot', stockBootA],
      ['boot_b', stockBootB],
      ['uboot_env', stockEnv],
      ['vbmeta_a', new Uint8Array(64)],
    ]);
    await restoreFromBackup(recipe.backup, link, files, () => {}, undefined, undefined, undefined, undefined, { keepStorage: async () => { order.push('kept'); } });
    expect(order).toEqual(['kept', 'app storage', 'uboot_env', 'flush', 'boot_b', 'flush']);
    expect(written.get('boot_b')).toEqual(stockBootB);
    expect(rebooted).toBe(true);

    // Explicit `err` from RAM helper on reboot must propagate instead of silently succeeding.
    const errLink = new Mirror11AdbInstallerLink({
      run: async (cmd) => (cmd.includes('op.done') ? { out: 'err reboot refused\n', code: 0 } : { out: '', code: 0 }),
      push: async () => {},
    });
    await expect(errLink.reboot()).rejects.toThrow(/RAM helper op "reboot" failed/);
  });
});

it('a newer Glassworks stays, with its settings, and set-up goes on with it', async () => {
  let home = '';
  const p = withNewer({
    push: async () => {},
    run: async (cmd: string) => {
      if (cmd.startsWith('cmd package set-home-activity ')) home = cmd.split(' ').at(-1)!;
      return { out: cmd.startsWith('cmd package resolve-activity') ? home : '', code: 0 };
    },
  }, MIRROR11_APP.package);
  expect(await provision(p, { apk: new Uint8Array([1, 2, 3]) })).toEqual({ keptNewer: '9.9.9' });
  expect(home).toContain(MIRROR11_APP.package);
  expect(p.cmds.filter((c) => /^pm (?:uninstall|clear)/.test(c))).toEqual([]);
});
