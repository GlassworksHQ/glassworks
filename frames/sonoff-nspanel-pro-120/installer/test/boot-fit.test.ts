// Private bench inputs only. Build and reopen in memory. No image or USB writer leaves this test.
// Stage Kiln with --remote first so this runs with every release binary, including the hybrid verifier.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { loadOrCreateAdbKey, MemoryKeyStorage } from '@glassworks/adb';
import { expect, it } from 'vitest';
import { loadCompressor, patchBoot } from '@glassworks/bootpatch';
import { sha256Hex } from '@glassworks/kiln-core';
import { openBoot } from '../../../../kiln/packages/bootpatch/src/patch';
import { assets } from '../../../../kiln/assets.lock.json';
import { LAYOUT, STOCK_SHA256, nspanelRecipe } from '../src';

// Test fixtures only. Production accepts supported revisions by layout.
const STOCK_453_BOOT_SHA256 = 'f0ec8bf81a10e3bb07e179c41e7f5f96b159b50622b0f65e4f48e6e5ff9c49d3';
const local = process.env.NSPANEL_BOOT_INPUTS;
const staged = process.env.NSPANEL_STAGED_ASSETS ?? join(__dirname, '../../../../kiln/apps/kiln/public/assets');
it.runIf(local)('fits the branded Kiln recipe with at least 1.75 MiB spare and preserves the kernel and patched RSCE', async () => {
  const boot = new Uint8Array(readFileSync(join(local!, 'boot-stock.img')));
  expect(boot.length).toBe(LAYOUT.parts.boot.sectors * 512);
  expect([STOCK_SHA256.boot, STOCK_453_BOOT_SHA256]).toContain(await sha256Hex(boot));
  const storage = new MemoryKeyStorage();
  const { publicKey } = await loadOrCreateAdbKey(storage);
  const recipe = nspanelRecipe({
    patch: async input => {
      const result = await patchBoot(input);
      const comp = await loadCompressor();
      const before = openBoot(input.boot, comp, 0);
      const { boot: b, ramdisk } = openBoot(result.image, comp, 0);
      // The output is padded to the partition size. Count the actual v0 header and page-aligned sections.
      const used = [b.kernel, b.ramdisk, b.second].reduce(
        (size, part) => size + Math.ceil(part.length / b.pageSize) * b.pageSize, b.pageSize);
      console.info(`Branded boot: ${used} bytes used, ${boot.length - used} free, ${b.ramdisk.length} in the compressed ramdisk`);
      // Stock 4.5.3 leaves 2,068,480 bytes with the 15 fps animation and all radio assets.
      // A 1.75 MiB floor allows 233,472 bytes of growth before this regression test fails.
      expect(boot.length - used).toBeGreaterThanOrEqual(1.75 * 1024 * 1024);
      for (const section of ['kernel', 'second'] as const)
        expect(await sha256Hex(b[section])).toBe(await sha256Hex(before.boot[section]));
      for (const { path, data } of input.overlay)
        expect(await sha256Hex(ramdisk.get(path)!.data)).toBe(await sha256Hex(data));
      // A swapped pair of same-architecture hosts would still pass the path and ELF checks.
      for (const pin of assets.filter(a => a.url.includes('/blobs/nspanel-radio/'))) {
        const file = pin.url.split('/').at(-1);
        const entry = ramdisk.get(`overlay.d/sbin/${file}`)!;
        expect(await sha256Hex(entry.data), file).toBe(pin.sha256);
      }
      const embedded = new TextDecoder().decode(ramdisk.get('overlay.d/sbin/glassworks_adb_keys')!.data);
      const same = await loadOrCreateAdbKey(storage);
      const other = await loadOrCreateAdbKey(new MemoryKeyStorage());
      expect(embedded === `${same.publicKey}\n`).toBe(true);
      expect(embedded.includes(other.publicKey)).toBe(false);
      return result;
    },
  });
  const image = await recipe.patchBoot({
    backup: new Map([['boot', boot]]),
    asset: async name => {
      const bytes = new Uint8Array(readFileSync(join(staged, 'blobs', name)));
      if (name === 'ns-bootanimation') {
        const animation = readFileSync(join(__dirname, '../../../../branding/sonoff-nspanel-pro-120/bootanimation.zip'));
        expect(await sha256Hex(bytes), 'Restage the current boot animation').toBe(await sha256Hex(animation));
      }
      const pin = assets.find(a => a.name === name);
      if (pin) expect(await sha256Hex(bytes)).toBe(pin.sha256);
      return bytes;
    },
    hasAsset: async () => true,
    adbPublicKey: publicKey,
    branding: true,
    log: () => {},
  });
  expect(image.length).toBe(boot.length);
}, 30000);
