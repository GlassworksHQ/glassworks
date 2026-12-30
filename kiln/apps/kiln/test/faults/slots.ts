import { createHash } from 'node:crypto';
import { patchBootImage } from '@glassworks/bootpatch';
import { ARM64_BUSYBOX, ARM64_MAGISK, ARM64_VERIFY, BUNDLE_KEYS, arm64Boot } from '@glassworks/sonoff-nspanel-pro-gen2-installer/fakes';
import { MIRROR11_GPT_NAMES, blankUbootEnv, mirror11Recipe, parseUbootEnvImage, type Mirror11Loader } from '@glassworks/lululemon-mirror-1.1-installer';
import { Mirror11AdbInstallerLink } from '../../../../../frames/lululemon-mirror-1.1/installer/src/usb';
import type { Fixture, Panel } from './panel';
import { check, equal } from './recorder';

/** Whose keys made the app storage: a stock Mirror's hardware ones, Glassworks' software ones, or nobody's yet. */
const STORAGE = 'storage';
const KEYS = { empty: new Uint8Array([0]), hardware: new Uint8Array([1]), software: new Uint8Array([2]), torn: new Uint8Array([3]) };
/** The start of userdata Undo reads and keeps, and its SHA-256 as the helper says it. */
const START = new Uint8Array(4 << 20).fill(7);
const START_SUM = createHash('sha256').update(START).digest('hex');
const ours = (parts: ReadonlyMap<string, Uint8Array>) => !!parts.get('uboot_env')!.some((b) => b !== 0) && !!parseUbootEnvImage(parts.get('uboot_env')!);

function connect(p: Panel) {
  const { rec } = p;
  const ram = new Map<string, Uint8Array>();
  let answer = '';
  const loader: Mirror11Loader = {
    log() {},
    inspectUboot: () => rec.command('inspect U-Boot', async () => ({ partitions: [...MIRROR11_GPT_NAMES], envHex: '' })),
    bootRamHelper: () => rec.command('fastboot RAM helper', async () => { p.disk.mode = 'loader'; }, async () => {}),
  };
  const link = new Mirror11AdbInstallerLink({
    async push(file, bytes) {
      return rec.command(`push ${file}`, async () => { ram.set(file, bytes.slice()); },
        async () => { ram.set(file, bytes.slice(0, bytes.length >>> 1)); });
    },
    async pull(file) {
      if (file.endsWith('/userdata_start.img')) return rec.command(`pull ${file}`, async () => START.slice());
      const part = file.split('/').at(-1)!.replace(/^verify-/, '').replace(/(_[12])?\.img$/, '');
      return rec.command(`pull ${file}`, async () => {
        const data = p.bytes(part).slice();
        if (file.includes('/verify-')) p.read(part, data);
        return data;
      });
    },
    async run(cmd) {
      const ok = (out = 'ok') => { answer = out; return { code: 0, out }; };
      if (cmd.includes('sizes.txt')) return rec.command('read sizes', async () =>
        ok([...p.disk.parts].map(([n, b]) => `${n}=${b.length}`).join('\n')));
      if (cmd.startsWith('cat ')) return rec.command('read op.done', async () => ({ code: 0, out: answer }));
      const op = /'(write-boot-b|write-uboot-env|check-install|read-userdata|erase-userdata|flush-emmc|reboot)'/.exec(cmd)?.[1];
      check(op, 'unexpected RAM helper command');
      if (op.startsWith('write-')) {
        const name = op.slice(6).replace('-', '_');
        const data = ram.get(`/data/local/tmp/kiln/write-${name}.img`)!;
        return rec.command(op, async () => { p.write(name, data, false); return ok(); }, async () => p.write(name, data, true));
      }
      if (op === 'reboot') return rec.command(op, async () => {
        p.restart();
        p.disk.parts.set(STORAGE, ours(p.disk.parts) ? KEYS.software : KEYS.hardware);
        return ok();
      });
      if (op === 'read-userdata') return rec.command(op, async () => ok(`ok ${START_SUM}`));
      if (op === 'flush-emmc') return rec.command(op, async () => ok());
      if (op === 'check-install') { rec.require(p.flow === 'install' && !p.writes, 'the install looked only after it wrote'); return rec.command(op, async () => ok()); }
      const set = async (keys: Uint8Array) => {
        if (p.flow === 'install') rec.require(p.verified.has('boot_b'), 'the app storage was erased before boot_b was in place');
        else {
          rec.require(p.flow === 'keep' && !p.writes, 'the app storage was not erased first');
          rec.require((await p.backups.list()).some(m => m.checkpoint && m.id.includes('-before-undo-')), 'erased before a copy was kept');
        }
        p.disk.parts.set(STORAGE, keys);
      };
      // stopped partway, the erase may have left its first 4 KiB half written: the one state only another run ends
      return rec.command(op, async () => { await set(KEYS.empty); return ok(); }, async () => { await set(KEYS.torn); });
    },
  });
  return { loader, installer: async () => link };
}

export async function slots(): Promise<Fixture> {
  const boot = arm64Boot(65536);
  const vbmeta = new Uint8Array(4096);
  vbmeta.set(new TextEncoder().encode('AVB0'));
  new DataView(vbmeta.buffer).setBigUint64(12, 64n);
  const stock = new Map<string, Uint8Array>([
    ['boot', boot], ['boot_b', boot.slice()], ['uboot_env', blankUbootEnv()],
    ['dtbo_a', new Uint8Array(4096)], ['vbmeta_a', vbmeta], ['misc', new Uint8Array(4096)],
  ]);
  const parts = Object.fromEntries([...stock].map(([n, b]) => [n, b.length]));
  const patch = await patchBootImage({ boot, magisk: ARM64_MAGISK, overlay: [], preinitDevice: 'metadata' });
  const enc = new TextEncoder();
  const assets: Record<string, Uint8Array> = {
    'mirror11-rc': enc.encode('service test /system/bin/sh\n  seclabel u:r:magisk:s0\n'),
    'mirror11-frame-sh': enc.encode('#!/system/bin/sh\nFRAME_ID=lululemon-mirror-1.1\n'),
    'mirror11-verify': ARM64_VERIFY, 'bundle-keys': BUNDLE_KEYS,
  };
  return {
    stock, patched: patch.image, connect,
    wontStart(parts, finished) {
      const keys = parts.get(STORAGE) ?? KEYS.hardware;
      if (ours(parts) && !equal(parts.get('boot_b')!, patch.image)) return 'U-Boot starts a boot_b that is not Glassworks\'';
      if (equal(keys, KEYS.empty) || equal(keys, ours(parts) ? KEYS.software : KEYS.hardware)) return undefined;
      if (equal(keys, KEYS.torn) && !finished) return undefined;
      return 'the app storage is the other system\'s, or torn: it doesn\'t start';
    },
    recipe: () => mirror11Recipe({ parts, busybox: async () => ARM64_BUSYBOX, patch: async () => patch }),
    asset: name => name.endsWith('bootanimation') ? new Uint8Array() : assets[name] ?? enc.encode('#!/system/bin/sh\n'),
  };
}
