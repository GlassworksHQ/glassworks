import { patchBootImage } from '@glassworks/bootpatch';
import { ARM64_BUSYBOX, ARM64_MAGISK, ARM64_VERIFY, BUNDLE_KEYS, arm64Boot } from '@glassworks/sonoff-nspanel-pro-gen2-installer/fakes';
import { MIRROR11_GPT_NAMES, blankUbootEnv, mirror11Recipe, type Mirror11Loader } from '@glassworks/lululemon-mirror-1.1-installer';
import { Mirror11AdbInstallerLink } from '../../../../../frames/lululemon-mirror-1.1/installer/src/usb';
import type { Fixture, Panel } from './panel';
import { check } from './recorder';

function connect(p: Panel) {
  const { rec } = p;
  const ram = new Map<string, Uint8Array>();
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
      const part = file.split('/').at(-1)!.replace(/^verify-/, '').replace(/(_[12])?\.img$/, '');
      return rec.command(`pull ${file}`, async () => {
        const data = p.bytes(part).slice();
        if (file.includes('/verify-')) p.read(part, data);
        return data;
      });
    },
    async run(cmd) {
      const ok = (out = 'ok') => ({ code: 0, out });
      if (cmd.includes('sizes.txt')) return rec.command('read sizes', async () =>
        ok([...p.disk.parts].map(([n, b]) => `${n}=${b.length}`).join('\n')));
      if (cmd.startsWith('cat ')) return rec.command('read op.done', async () => ok());
      const op = /'(write-boot-b|write-uboot-env|format-userdata|reboot)'/.exec(cmd)?.[1];
      check(op, 'unexpected RAM helper command');
      if (op.startsWith('write-')) {
        const name = op.slice(6).replace('-', '_');
        const data = ram.get(`/data/local/tmp/kiln/write-${name}.img`)!;
        return rec.command(op, async () => { p.write(name, data, false); return ok(); }, async () => p.write(name, data, true));
      }
      return rec.command(op, async () => {
        if (op === 'reboot') p.restart();
        else rec.require(p.flow === 'install' && p.verified.has('boot_b'), 'unexpected userdata format');
        return ok();
      });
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
    recipe: () => mirror11Recipe({ parts, busybox: async () => ARM64_BUSYBOX, patch: async () => patch }),
    asset: name => name.endsWith('bootanimation') ? new Uint8Array() : assets[name] ?? enc.encode('#!/system/bin/sh\n'),
  };
}
