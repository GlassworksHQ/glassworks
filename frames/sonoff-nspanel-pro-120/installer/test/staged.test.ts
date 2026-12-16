// Offline handoff check. Neither a matching source file nor the manifest alone proves what Kiln serves.
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { sha256Hex } from '@glassworks/kiln-core';
import { assets } from '../../../../kiln/assets.lock.json';

const staged = process.env.NSPANEL_STAGED_ASSETS;
const own = join(__dirname, '../../tools/root');
const shared = join(__dirname, '../../../../frame-agent');
const inputs = [
  ['ns-rc', own, 'glassworks.rc'],
  ['ns-frame-sh', own, 'glassworks_frame.sh'],
  ['ns-agent-sh', own, 'glassworks_agent.sh'],
  ['ns-radio-sh', own, 'glassworks_radio.sh'],
  // built by tools/serial-bridge/build.sh --arch aarch64 (kiln/assets.lock.json pins its URL and SHA-256)
  ['ns-serial-bridge', join(own, '../serial-bridge/out'), 'glassworks_serial_bridge-aarch64'],
  ['ns-modes-sh', own, 'glassworks_modes.sh'],
  ['ns-radio-tool', join(own, '../radio/out'), 'radio-tool'],
  ['ns-otbr-agent', join(own, '../radio/out'), 'otbr-agent'],
  ['ns-ot-ctl', join(own, '../radio/out'), 'ot-ctl'],
  ['ns-rcp', join(own, '../radio/out'), 'rcp.gbl'],
  ['ns-router', join(own, '../radio/out'), 'router.gbl'],
  ['loader-sh', shared, 'glassworks_loader.sh'],
  ['agent-lib-sh', shared, 'glassworks_agent_lib.sh'],
  ['update-sh', shared, 'glassworks_update.sh'],
  ['ns-firstboot-sh', own, 'glassworks_firstboot.sh'],
  ['bundle-keys', shared, 'glassworks_bundle.keys'],
  // the released aarch64 build (kiln/assets.lock.json pins its URL and SHA-256), the Wall Display XL's too
  ['xl-verify', join(shared, 'verify/out'), 'glassworks_verify-pq-aarch64'],
  // built by tools/root/overlays/build.sh (gitignored out/, a throwaway signing key per build)
  ['ns-rro-hotspot-name', join(own, 'overlays/out'), 'hotspot-name.apk'],
] as const;

// Runs without a staged build: each name stages the same source file the offline tests exercise (the shared
// firstboot-sh once stood in for this frame's own first boot, which the root tests check).
it.each(inputs)('stage-assets.mjs stages %s from the tested source', (name, base, file) => {
  const script = readFileSync(join(__dirname, '../../../../kiln/scripts/stage-assets.mjs'), 'utf8');
  const entries = [...script.matchAll(/\{ name: '([\w-]+)', file: repo\('([^']+)'\)/g)].filter(m => m[1] === name);
  expect(entries).toHaveLength(1);
  expect(join(__dirname, '../../../..', entries[0]![2]!)).toBe(join(base, file));
});

it.runIf(staged).each(inputs)('staged %s matches the manifest and offline test input', async (name, base, file) => {
  const manifest: { assets: { name: string; path: string; size: number; sha256: string }[] } =
    JSON.parse(readFileSync(join(staged!, 'manifest.json'), 'utf8'));
  const entries = manifest.assets.filter(a => a.name === name);
  expect(entries).toHaveLength(1);
  const entry = entries[0]!;
  const bytes = readFileSync(join(staged!, entry.path));
  expect(bytes.length).toBe(entry.size);
  const digest = await sha256Hex(bytes);
  expect(digest).toBe(entry.sha256);
  // Remote stages need no local SDK or Docker build. Compare against the lock in a clean checkout.
  const path = join(base, file);
  const expected = existsSync(path) ? await sha256Hex(readFileSync(path)) : assets.find(a => a.name === name)?.sha256;
  expect(digest, `Hold the build. Staged ${name} differs from the tested input.`).toBe(expected);
});
