// The lululemon Studio Mirror 1.1 (NXP i.MX8M Mini) recipe for Kiln:
//
// 1. Connect over 1.8 V A53_UART (`u-boot=>`, bootdelay=2): verify the 12-partition EFI GPT (`mmc part`)
//    and check the 4 KiB U-Boot env slot at LBA 0x2000 (0x400000) without writing anything.
// 2. RAM-only backup & flash helper (zero eMMC writes): enter `fastboot usb 0`, stage the RAM-only Magisk
//    helper ramdisk into DRAM (0x44800000), and `booti` the device's own stock `boot_a` kernel + `dtbo_a`
//    onto `/dev/block/ram0` so WebUSB ADB comes up with root while leaving stock eMMC untouched.
// 3. Backup over WebUSB ADB: read `uboot_env` (4 KiB at 0x400000), `dtbo_a`, `vbmeta_a`, `misc`, `boot_b`,
//    and `boot_a` (read twice, verified identical).
// 4. Patch `boot_a` in memory with `@glassworks/bootpatch` (header v1, Magisk arm64-v8a, `preinitDevice: 'metadata'`,
//    `u:r:magisk:s0` root services, Android 10 framework-res RRO, and 1080x1920 boot animation).
// 5. Write patched boot to `boot_b` ONLY (`boot_a`, `dtbo_a`, `vbmeta_a`, `super`, `boot0`, `boot1` stay
//    byte-exact stock), read back, verify and flush; then empty the start of `userdata`, flushed and read back; ONLY
//    AFTER both, write the 4 KiB CRC32 U-Boot env
//    at 0x400000 (`bootdelay=2`, `bootcmd` booting `boot_b` + `dtbo_a`) and read back to verify.
// 6. Provision `:generic-android` over ADB (provision.ts).
//
// Undo, over the same RAM helper: checks the backup against this Mirror and that no request for recovery waits in `misc`,
// keeps the start of the app storage and erases it (stock Android's hardware key store can't open storage made with
// Glassworks' software one, and would wait in recovery), puts back `uboot_env` (blank on a stock Mirror, so U-Boot runs
// its own `boota mmc2`), then `boot_b`, each flushed to the eMMC, and restarts. Wherever Undo stops after the erase's
// first 4 KiB, the Mirror starts: before `uboot_env`, the patched Android on empty storage, with the Mirror's own launcher
// and without Glassworks; after it, stock. research/undo.md has every step and what is left when it stops there.
import { isMagiskPatched, magiskBusybox, patchBoot, type PatchInput, type PatchResult } from '@glassworks/bootpatch';
import { BackupRefused, type AppResult, type InstallerLink, type LoaderDevice, type PatchContext, type Recipe } from '@glassworks/kiln-core';
import {
  BOOT_A_LBA,
  DTBO_A_LBA,
  LOAD_ADDRS,
  MIRROR11_GPT_NAMES,
  MIRROR11_PARTS,
  UBOOT_ENV_LBA,
  UBOOT_ENV_SECTORS,
  UBOOT_ENV_SIZE,
  VBMETA_A_LBA,
  buildBootargsChunks,
  buildPersistentBootcmd,
  buildUbootEnvImage,
  isGlassworksUbootEnv,
  parseBootHeader,
  parseMdHexDump,
  parseMmcPartStartLba,
  parseUbootEnvImage,
  parseVbmetaInfo,
  planConcatenatedRamdiskBoot,
  type BootHeaderInfo,
  type VbmetaInfo,
} from './layout';
import { MIRROR11_RROS, mirror11Overlay } from './overlay';
import { provision, type ProvisionOptions } from './provision';
import { buildMirror11RamHelperArchive } from './ramhelper';

export type AssetName =
  | 'magisk' | 'mirror11-rc' | 'mirror11-frame-sh' | 'loader-sh' | 'agent-lib-sh' | 'mirror11-agent-sh'
  | 'update-sh' | 'firstboot-sh' | 'mirror11-verify' | 'bundle-keys'
  | 'mirror11-bootanimation' | 'mirror11-rro-hotspot-name' | 'mirror11-apk';

export type SetUpOptions = Omit<ProvisionOptions, 'apk'>;

export interface Mirror11Loader extends LoaderDevice {
  /** Reads `mmc part` + env slot header at `u-boot=>` (strictly read-only). */
  inspectUboot(): Promise<{ partitions: string[]; envHex: string }>;
  /** Optional RAM-only boot step (stages RAM helper ramdisk into DRAM and runs `booti`, zero eMMC writes). */
  bootRamHelper?(
    onProgress: (x: number) => void,
    ramdisk?: Uint8Array,
    ask?: <T>(kind: 'fastboot' | 'adb' | 'connect', action: () => Promise<T>, signal: AbortSignal) => Promise<T>,
  ): Promise<void>;
}

export interface Mirror11RecipeOptions {
  patch?: (input: PatchInput) => Promise<PatchResult>;
  busybox?: (magiskApk: Uint8Array) => Promise<Uint8Array>;
  isPatched?: (boot: Uint8Array) => Promise<boolean>;
  /** Override expected partition sizes (e.g. scaled-down unit tests). */
  parts?: Readonly<Record<string, number>>;
}

/** Derives exact sector offsets & vbmeta args for U-Boot `booti` from patched boot + stock vbmeta_a. */
export async function ubootEnvForPatchedBoot(patchedBoot: Uint8Array, vbmetaA: Uint8Array): Promise<Uint8Array> {
  const hdr = parseBootHeader(patchedBoot);
  const vbmeta = await parseVbmetaInfo(vbmetaA);
  const page = hdr.pageSize;
  const kernelPages = Math.ceil(hdr.kernelSize / page);
  const kernelSectors = Math.ceil(hdr.kernelSize / 512);
  const ramdiskStartOffsetSectors = ((1 + kernelPages) * page) / 512;
  const ramdiskSectors = Math.ceil(hdr.ramdiskSize / 512);
  const bootcmd = buildPersistentBootcmd({
    kernelSectors,
    ramdiskStartOffsetSectors,
    ramdiskSectors,
    ramdiskBytes: hdr.ramdiskSize,
  });
  const vars: Record<string, string> = {
    glassworks_frame: 'lululemon-mirror-1.1',
    bootdelay: '2',
    initrd_high: '0xffffffffffffffff',
    fdt_high: '0xffffffffffffffff',
    bootcmd,
    stock_bootcmd: 'boota mmc2',
  };
  for (const [k, v] of buildBootargsChunks({ vbmeta })) vars[k] = v;
  return buildUbootEnvImage(vars);
}

export function mirror11Recipe(o: Mirror11RecipeOptions = {}): Recipe<AssetName, SetUpOptions, AppResult, Mirror11Loader> {
  const expectedParts = o.parts ?? MIRROR11_PARTS;
  const isPatched = o.isPatched ?? isMagiskPatched;
  // Stash the last patched boot image so writesAfterBoot can compute its exact U-Boot env sector offsets.
  let lastPatchedBoot: Uint8Array | null = null;

  return {
    fel: {
      async checkChip(dev) {
        const { partitions } = await dev.inspectUboot();
        for (const need of MIRROR11_GPT_NAMES) {
          if (!partitions.includes(need)) {
            throw new Error(`Expected Mirror 1.1 GPT partition "${need}" not found in mmc part (${partitions.join(', ')}). Nothing was changed.`);
          }
        }
        return `NXP i.MX8M Mini U-Boot OK (${partitions.length} GPT partitions verified, zero writes)`;
      },
      loader: ['magisk'],
      installAssets: [
        'magisk', 'mirror11-rc', 'mirror11-frame-sh', 'loader-sh', 'agent-lib-sh', 'mirror11-agent-sh',
        'update-sh', 'firstboot-sh', 'mirror11-verify', 'bundle-keys',
      ],
      optionalInstallAssets: MIRROR11_RROS.map((n) => `mirror11-rro-${n}` as const),
      brandingAssets: ['mirror11-bootanimation'],
      async boot(dev, loader, onProgress, ask) {
        if (dev.bootRamHelper) await dev.bootRamHelper(onProgress, loader[0], ask);
      },
      reconnectAskAfterMs: 45_000,
    },

    async checkLayout(link) {
      for (const [name, want] of Object.entries(expectedParts)) {
        const size = await link.partitionSize(name);
        if (size !== want) {
          throw new Error(`${name} is ${size} bytes, not ${want}. Nothing was changed.`);
        }
      }
      return 'partition sizes OK (lululemon Studio Mirror 1.1)';
    },

    backup: {
      // Read stock boot_a (as 'boot', read twice!) plus boot_b, uboot_env (0x400000), dtbo_a, vbmeta_a, misc.
      // Undo puts back the original uboot_env, then the saved stock boot_b; boot_a, boot0, boot1, dtbo_a, vbmeta_a, misc, super stay untouched.
      parts: ['uboot_env', 'dtbo_a', 'vbmeta_a', 'misc', 'boot_b', 'boot'],
      restore: ['uboot_env', 'boot_b'],
      erasesStorage: true,
      bootMessage: 'misc',
      // The slot data starts at 2 KiB. The install and Undo take slot a for the active one, so the log keeps what it said.
      bootMessageNote: (misc) => `slot data at 0x800: ${Array.from(misc.subarray(0x800, 0x820), (b) => b.toString(16).padStart(2, '0')).join(' ')}`,
      restoreBoot: 'boot_b',
      idPrefix: 'mirror11-backup',
      db: 'mirror11-backups',
      isPatched,
      ours: {
        uboot_env: { what: 'U-Boot environment', is: isGlassworksUbootEnv },
      },
      // The app storage goes first, so everything after it has to fit before anything is erased.
      async checkUndo(fb, files) {
        for (const part of ['uboot_env', 'boot_b']) {
          const [have, want] = [files.get(part)?.length ?? 0, await fb.partitionSize(part)];
          if (have !== want) throw new BackupRefused(`this backup's ${part} is ${have} bytes, not ${want}. Nothing was written.`);
        }
        // vbmeta_a signs the stock system Undo goes back to: the same bytes mean the same firmware (not the same Mirror)
        const saved = files.get('vbmeta_a');
        const now = await fb.readPartition('vbmeta_a');
        if (!saved || saved.length !== now.length || !saved.every((b, i) => b === now[i])) {
          throw new BackupRefused('this backup is from a Mirror with other firmware. Nothing was written.');
        }
        // Never a reason to refuse, which would take the way back away. What is in it stays out of the log.
        const env = files.get('uboot_env');
        if (env && ![0x00, 0xff].some((blank) => env.every((b) => b === blank))) {
          fb.log(parseUbootEnvImage(env)
            ? 'uboot_env: the backup has a U-Boot environment of its own. Until boot_b is back too, its start command may not fit boot_b: if Undo stops in between, run it again'
            : 'uboot_env: the backup\'s isn\'t blank, but its checksum is wrong, so U-Boot starts with its own settings');
        }
      },
    },

    patching: 'Adding Magisk root, the Mirror 1.1 frame agent, and Glassworks\' boot screens',

    async patchBoot(ctx: PatchContext<AssetName>) {
      const { backup, asset, branding, log } = ctx;
      const has = async (n: AssetName) => (await ctx.hasAsset?.(n)) ?? false;
      const [magiskApk, rc, frameSh, loaderSh, agentLibSh, agentSh, updateSh, firstbootSh, verify, bundleKeys] = await Promise.all([
        asset('magisk'), asset('mirror11-rc'), asset('mirror11-frame-sh'), asset('loader-sh'), asset('agent-lib-sh'),
        asset('mirror11-agent-sh'), asset('update-sh'), asset('firstboot-sh'), asset('mirror11-verify'), asset('bundle-keys'),
      ]);
      const rros: Partial<Record<(typeof MIRROR11_RROS)[number], Uint8Array>> = {};
      for (const name of MIRROR11_RROS) {
        if (await has(`mirror11-rro-${name}`)) rros[name] = await asset(`mirror11-rro-${name}`);
      }
      const overlay = mirror11Overlay({
        rc, frameSh, loaderSh, agentLibSh, agentSh, updateSh, firstbootSh, verify, bundleKeys, rros,
        magiskBusybox: await (o.busybox ?? ((apk) => magiskBusybox(apk, 'arm64-v8a')))(magiskApk),
        adbKeys: ctx.adbPublicKey ? new TextEncoder().encode(`${ctx.adbPublicKey}\n`) : undefined,
        bootAnimation: branding && (await has('mirror11-bootanimation')) ? await asset('mirror11-bootanimation') : undefined,
      });
      const boot = backup.get('boot')!;
      const patched = await (o.patch ?? patchBoot)({
        boot,
        magiskApk,
        overlay,
        abi: 'arm64-v8a',
        preinitDevice: 'metadata',
      });
      patched.log.forEach((l) => log(l));
      lastPatchedBoot = patched.image;
      return patched.image;
    },

    // Never touch U-Boot env before boot_b is written and read-back verified.
    writesBeforeBoot: async () => [],

    // Flip the 4 KiB U-Boot env at 0x400000 ONLY AFTER boot_b verified.
    async writesAfterBoot({ backup }) {
      if (!lastPatchedBoot) throw new Error('patchBoot must run before writesAfterBoot');
      const vbmetaA = backup.get('vbmeta_a');
      if (!vbmetaA) throw new Error('backup lacks vbmeta_a required for U-Boot env bootargs');
      return [{
        part: 'uboot_env',
        data: await ubootEnvForPatchedBoot(lastPatchedBoot, vbmetaA),
        what: 'Enabling persistent boot from boot_b (boot_a stays untouched)',
      }];
    },

    async setUp(panel, opts, { asset, step }) {
      return provision(panel, { ...opts, apk: await asset('mirror11-apk') }, step);
    },
  };
}

/** The real Mirror 1.1 install recipe. */
export const mirror11 = mirror11Recipe();

// --- Remote Bench adapter hooks (used by tools/remote-bench/run-recipe.mjs) ---

interface BenchUboot {
  log: (line: string) => void;
  run(commands: string[], opts: { title: string; explanation: string; impact?: string; waitPrompt?: string; timeoutMs?: number }): Promise<string>;
  stageRam?(bytes: Uint8Array, opts?: { title?: string; explanation?: string }): Promise<{ id: string; size: number; sha256: string }>;
}

interface BenchClientLike {
  proposeAndWait(spec: {
    transport: string;
    title: string;
    explanation: string;
    impact: string;
    commands: string[];
    timeoutMs?: number;
  }): Promise<{ output?: string }>;
  downloadBlob(id: string, sha256: string): Promise<Uint8Array>;
  deleteBlob(id: string): Promise<void>;
}

interface BenchPanel {
  client?: BenchClientLike;
  run(cmd: string): Promise<{ out: string; code: number }>;
  pull(path: string): Promise<Uint8Array>;
  push(path: string, data: Uint8Array): Promise<void>;
}

/** Parses `mmc part` output into partition names. */
export function parseMmcPartNames(output: string): string[] {
  const names: string[] = [];
  for (const line of output.split(/\r?\n/)) {
    const m = line.match(/^\s*\d+\s+0x[0-9a-f]+\s+0x[0-9a-f]+\s+"([^"]+)"/i);
    if (m) names.push(m[1]!);
  }
  return names;
}

/** Creates a Mirror11Loader driven through Remote Bench's WebSerial U-Boot bridge. */
export function createBenchLoader(uboot: BenchUboot): Mirror11Loader {
  let cachedVbmeta: VbmetaInfo | null = null;
  let cachedBootHeader: BootHeaderInfo | null = null;
  let cachedLbas: { bootA: number; dtboA: number; vbmetaA: number } | null = null;
  return {
    log: (line) => uboot.log(line),
    async inspectUboot() {
      const out = await uboot.run(
        [
          'mmc dev 2',
          'mmc part',
          `mmc read 0x45001000 0x${UBOOT_ENV_LBA.toString(16)} ${UBOOT_ENV_SECTORS}`,
          'md.b 0x45001000 0x40',
          `mmc read 0x45002000 0x${VBMETA_A_LBA.toString(16)} 8`,
          'md.b 0x45002000 0x1000',
          `mmc read 0x45003000 0x${BOOT_A_LBA.toString(16)} 1`,
          'md.b 0x45003000 0x40',
        ],
        {
          title: 'Mirror 1.1 recipe Step 1 (checkChip): inspect GPT, 0x400000 env, vbmeta_a, & boot_a header (read-only)',
          explanation: 'Verifies the 12-partition Mirror 1.1 GPT layout via mmc part, checks the 4 KiB U-Boot env slot at LBA 0x2000 (0x400000), reads vbmeta_a (4 KiB) for AVB digest, and reads boot_a header (64 B) for dynamic kernel/ramdisk sizes. Strictly read-only.',
          impact: 'read-only',
          timeoutMs: 30_000,
        },
      );
      cachedLbas = {
        bootA: parseMmcPartStartLba(out, 'boot_a') ?? BOOT_A_LBA,
        dtboA: parseMmcPartStartLba(out, 'dtbo_a') ?? DTBO_A_LBA,
        vbmetaA: parseMmcPartStartLba(out, 'vbmeta_a') ?? VBMETA_A_LBA,
      };
      const vbBytes = parseMdHexDump(out, '45002000');
      if (vbBytes.byteLength >= 256) {
        cachedVbmeta = await parseVbmetaInfo(vbBytes);
      }
      const hdrBytes = parseMdHexDump(out, '45003000');
      if (hdrBytes.byteLength >= 64) {
        cachedBootHeader = parseBootHeader(hdrBytes);
      }
      return { partitions: parseMmcPartNames(out), envHex: out };
    },
    async bootRamHelper(_onProgress, magiskApk) {
      if (!uboot.stageRam) return;
      if (!cachedVbmeta) throw new Error('vbmeta_a AVB size/digest was not read during checkChip');
      if (!cachedBootHeader) throw new Error('boot_a header was not read during checkChip');
      if (!magiskApk?.byteLength) throw new Error('Magisk APK is required to build RAM helper overlay');

      const overlayArchive = await buildMirror11RamHelperArchive(magiskApk);
      const plan = planConcatenatedRamdiskBoot({
        bootHeader: cachedBootHeader,
        vbmeta: cachedVbmeta,
        overlayBytes: overlayArchive.byteLength,
        bootALba: cachedLbas?.bootA,
        dtboALba: cachedLbas?.dtboA,
      });

      await uboot.run(['fastboot usb 0'], {
        title: 'Mirror 1.1 recipe Step 2a (RAM helper): enter fastboot usb 0',
        explanation: 'Starts U-Boot USB download gadget so Kiln can stage the browser-built Magisk overlay archive into DRAM (0x44800000). Writes zero eMMC blocks. Click Connect Fastboot after approving.',
        impact: 'ram-only',
        waitPrompt: '',
        timeoutMs: 10_000,
      });

      await uboot.stageRam(overlayArchive, {
        title: 'Mirror 1.1 recipe Step 2b (RAM helper): stage Magisk overlay archive',
        explanation: `Downloads the browser-built Magisk RAM helper overlay archive (${overlayArchive.byteLength} bytes, zero stock bytes) into DRAM at 0x44800000. Writes zero eMMC blocks.`,
      });

      const prepCommands = ['\x03', ...plan.commands.slice(0, -1)];
      const bootiCmd = plan.commands.at(-1)!;
      await uboot.run(prepCommands, {
        title: 'Mirror 1.1 recipe Step 2c (RAM helper): load stock kernel + stock ramdisk + DTB + AVB bootargs into RAM',
        explanation: 'Exits fastboot (Ctrl+C), reads stock dtbo_a, stock boot_a kernel, and stock boot_a ramdisk directly before the staged overlay archive, zeros NUL padding, and sets AVB + software-keystore + RAM-only /data bootargs.',
        impact: 'ram-only',
        waitPrompt: 'u-boot=>',
        timeoutMs: 35_000,
      });

      await uboot.run([bootiCmd], {
        title: 'Mirror 1.1 recipe Step 2d (RAM helper): boot concatenated RAM helper via booti',
        explanation: 'Boots stock Android 10 in RAM with Magisk + WebUSB ADB (zero eMMC writes). After ~50 s when Android finishes booting, click Connect ADB for Step 3 (read-only layout check & backup).',
        impact: 'ram-only',
        waitPrompt: '',
        timeoutMs: 15_000,
      });
    },
  };
}

const ADB_PART_PATH: Record<string, string> = {
  boot: '/dev/block/by-name/boot_a',
  boot_b: '/dev/block/by-name/boot_b',
  dtbo_a: '/dev/block/by-name/dtbo_a',
  vbmeta_a: '/dev/block/by-name/vbmeta_a',
  misc: '/dev/block/by-name/misc',
};

/**
 * Creates an `InstallerLink` for Mirror 1.1 over Remote Bench's root-in-RAM WebUSB ADB session:
 * - Reads partitions cleanly via root `dd` -> tmp -> `adb pull-blob` (SHA-256 verified)
 * - Writes `boot` strictly to `boot_b` (NEVER `boot_a`!) and `uboot_env` to `/dev/block/mmcblk2` @ `0x400000`,
 *   verifying every write by read-back SHA-256.
 */
export function createBenchInstallerLink(_uboot: BenchUboot, panel: BenchPanel): InstallerLink {
  const cachedSizes = new Map<string, number>();
  let bootReadCount = 0;
  return {
    log: () => {},
    async getvar(name) {
      if (name === 'product') return 'mirror_v1_1';
      return '';
    },
    async partitionSize(name) {
      if (name === 'uboot_env') return UBOOT_ENV_SIZE;
      if (cachedSizes.has(name)) return cachedSizes.get(name)!;
      if (!ADB_PART_PATH[name]) throw new Error(`Unknown Mirror 1.1 partition "${name}"`);
      if (panel.client) {
        const cmd = 'i=0; while [ $i -lt 90 ]; do [ "$(getprop sys.glassworks.ramhelper.ready)" = "1" ] && break; sleep 1; i=$((i+1)); done; cat /data/local/tmp/kiln/sizes.txt';
        const done = await panel.client.proposeAndWait({
          transport: 'adb',
          title: 'Mirror 1.1 recipe Step 3 (checkLayout): read partition sizes (read-only)',
          explanation: 'Waits up to 90 s for the RAM helper root service (u:r:magisk:s0) to finish staging read-only partition snapshots in RAM and prints exact byte sizes of boot_a, boot_b, dtbo_a, vbmeta_a, and misc.',
          impact: 'read-only',
          commands: [cmd],
          timeoutMs: 120_000,
        });
        for (const line of String(done.output || '').split(/\r?\n/)) {
          const m = line.match(/^([a-z0-9_]+)=(\d+)$/);
          if (m) cachedSizes.set(m[1]!, Number.parseInt(m[2]!, 10));
        }
        const got = cachedSizes.get(name);
        if (got && Number.isSafeInteger(got)) return got;
        throw new Error(`Could not parse size of ${name} from layout check output`);
      }
      const dev = ADB_PART_PATH[name]!;
      const r = await panel.run(`blockdev --getsize64 ${dev}`);
      const n = Number.parseInt(r.out.trim(), 10);
      if (!Number.isSafeInteger(n) || n <= 0) throw new Error(`Could not read size of ${dev}: ${r.out}`);
      cachedSizes.set(name, n);
      return n;
    },
    async readPartition(name) {
      const file = name === 'boot'
        ? `/data/local/tmp/kiln/boot_${(++bootReadCount === 1 ? 1 : 2)}.img`
        : `/data/local/tmp/kiln/${name}.img`;
      if (panel.client) {
        const done = await panel.client.proposeAndWait({
          transport: 'adb',
          title: `Mirror 1.1 backup: pull ${name}${name === 'boot' ? ` (read #${bootReadCount})` : ''} (read-only)`,
          explanation: `Pulls SHA-256-verified snapshot of ${name} from RAM /data/local/tmp/kiln/ over WebUSB ADB. Strictly read-only, zero eMMC writes.`,
          impact: 'read-only',
          commands: [`pull-blob ${file}`],
          timeoutMs: 240_000,
        });
        const m = String(done.output || '').match(/->\s*blob:([0-9a-f-]+)\s+(\d+)\s+([0-9a-f]{64})/i);
        if (!m) throw new Error(`Mirror 1.1 readPartition(${name}): missing blob handle in bench output`);
        try {
          return await panel.client.downloadBlob(m[1]!, m[3]!);
        } finally {
          await panel.client.deleteBlob(m[1]!);
        }
      }
      return panel.pull(file);
    },
    async flashVerified(name, data) {
      const tmp = `/data/local/tmp/kiln-write-${name}.bin`;
      await panel.push(tmp, data);
      try {
        if (name === 'uboot_env') {
          if (data.byteLength !== UBOOT_ENV_SIZE) throw new Error(`uboot_env must be ${UBOOT_ENV_SIZE} bytes`);
          const w = await panel.run(`su -c "dd if=${tmp} of=/dev/block/mmcblk2 bs=512 seek=${UBOOT_ENV_LBA} count=${UBOOT_ENV_SECTORS} conv=notrunc,fsync"`);
          if (w.code !== 0) throw new Error(`Write to uboot_env failed: ${w.out}`);
        } else if (name === 'boot' || name === 'boot_b') {
          // NEVER write boot_a — Mirror 1.1 always writes Glassworks' patched boot into boot_b only.
          const w = await panel.run(`su -c "dd if=${tmp} of=/dev/block/by-name/boot_b bs=1048576 conv=fsync"`);
          if (w.code !== 0) throw new Error(`Write to boot_b failed: ${w.out}`);
        } else {
          throw new Error(`Refusing write to protected Mirror 1.1 partition "${name}"`);
        }
        const readBack = await this.readPartition(name === 'boot' ? 'boot_b' : name);
        if (readBack.byteLength < data.byteLength) throw new Error(`Read-back of ${name} shorter than write`);
        for (let i = 0; i < data.byteLength; i++) {
          if (readBack[i] !== data[i]) throw new Error(`Read-back verification failed for ${name} at byte ${i}`);
        }
      } finally {
        await panel.run(`rm -f ${tmp}`).catch(() => {});
      }
    },
    async reboot() {
      await panel.run('su -c "reboot"');
    },
  };
}
