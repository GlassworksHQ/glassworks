// Private bench inputs only. Build and reopen in memory. No image or USB writer leaves this test.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { loadOrCreateAdbKey, MemoryKeyStorage } from '@glassworks/adb';
import { expect, it } from 'vitest';
import { frameAgentOverlay, loadCompressor, magiskBusybox, patchBoot } from '@glassworks/bootpatch';
import { sha256Hex } from '@glassworks/kiln-core';
import { openBoot } from '../../../../kiln/packages/bootpatch/src/patch';
import { assets } from '../../../../kiln/assets.lock.json';
import { STOCK_SHA256 } from '../src/stock';

const local = process.env.NSPANEL_BOOT_INPUTS;
it.runIf(local)('fits the development first-boot overlay and preserves the stock kernel and second stage', async () => {
  const read = (base: string, name: string) => new Uint8Array(readFileSync(join(base, name)));
  const own = (name: string) => read(join(__dirname, '../../tools/root'), name);
  const shared = (name: string) => read(join(__dirname, '../../../../frame-agent'), name);
  const boot = read(local!, 'boot-stock.img');
  const magiskApk = read(local!, 'Magisk-v31.1.apk');
  expect(await sha256Hex(boot)).toBe(STOCK_SHA256.boot);
  expect(await sha256Hex(magiskApk)).toBe(assets.find(a => a.name === 'magisk')!.sha256);
  // As in Kiln's PatchContext, only the public half from this session may reach the image.
  const storage = new MemoryKeyStorage();
  const { publicKey } = await loadOrCreateAdbKey(storage);
  const adbKeys = new TextEncoder().encode(`${publicKey}\n`);
  const overlay = frameAgentOverlay({
    adbKeys,
    rc: own('glassworks.rc'), frameSh: own('glassworks_frame.sh'), loaderSh: shared('glassworks_loader.sh'),
    agentSh: own('glassworks_agent.sh'), agentLibSh: shared('glassworks_agent_lib.sh'),
    updateSh: shared('glassworks_update.sh'), firstbootSh: own('glassworks_firstboot.sh'),
    magiskBusybox: await magiskBusybox(magiskApk, 'arm64-v8a'),
  });
  const { image } = await patchBoot({ boot, magiskApk, abi: 'arm64-v8a', headerVersion: 0, overlay });
  const comp = await loadCompressor();
  const a = openBoot(boot, comp, 0);
  const b = openBoot(image, comp, 0);
  expect(image.length).toBe(boot.length);
  for (const section of ['kernel', 'second'] as const)
    expect(await sha256Hex(b.boot[section])).toBe(await sha256Hex(a.boot[section]));
  for (const { path, data } of overlay)
    expect(await sha256Hex(b.ramdisk.get(path)!.data)).toBe(await sha256Hex(data));
  const embedded = new TextDecoder().decode(b.ramdisk.get('overlay.d/sbin/glassworks_adb_keys')!.data);
  const same = await loadOrCreateAdbKey(storage);
  const other = await loadOrCreateAdbKey(new MemoryKeyStorage());
  expect(embedded === `${same.publicKey}\n`).toBe(true);
  expect(embedded.includes(other.publicKey)).toBe(false);
}, 30000);
