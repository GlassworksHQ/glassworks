// The install on a simulated Mirror 1.1 (mirror.ts): Kiln's real flow and link, and the RAM helper's real script. The power
// goes after every write, flush and sync, on a Mirror with its own system and on one that has Glassworks already.
//
// With GW_TOYBOX=<path to AOSP android-10.0.0's toybox> everything runs a second time with the tools the Mirror has.
import { join } from 'node:path';
import { describe, expect, it, vi } from 'vitest';
import type { AdbKey } from '@glassworks/adb';
import { InstallFlow, WritesRefused } from '@glassworks/kiln-core';
import { RAMHELPER_OPS_SH, blankUbootEnv, mirror11Recipe } from '../src/index';
import { ENV_AT, GW_ENV, KEPT, Mirror, OLDER, PATCHED, START, STOCK, after, same, storage, type Cut, type Kept, type Started, type State } from './mirror';

vi.mock('@glassworks/bootpatch', async (real) => ({ ...await real<object>(), isMagiskPatched: async (b: Uint8Array) => b[0] === 0xee }));

const recipe = {
  ...mirror11Recipe({ parts: { boot: 65536, boot_b: 65536, vbmeta_a: 4096, misc: 4096, dtbo_a: 4096, uboot_env: 4096 }, isPatched: async (b) => b[0] === 0xee }),
  patchBoot: async () => PATCHED,
  writesAfterBoot: async () => [{ part: 'uboot_env', data: GW_ENV, what: 'Enabling persistent boot' }],
};
/** The whole install step, as Kiln runs it once the RAM helper is up. */
const install = (m: Mirror, cut?: Cut, log: string[] = []) => new InstallFlow(recipe, {
  asset: async () => new Uint8Array(), hasAsset: async () => false, key: {} as AdbKey, devices: {} as never,
  backups: { save: async () => {}, original: async () => undefined },
}, { log: (l) => log.push(l), progress: () => {}, partition: () => {}, ask: () => new Promise(() => {}) }).install(m.connect(cut));

const isInstalled = (m: Mirror) => {
  expect(m.env()).toEqual(GW_ENV);
  expect(m.bytes('boot_b')).toEqual(PATCHED);
  expect(m.bytes('misc').subarray(0x400)).toEqual(STOCK.misc.subarray(0x400));
  m.untouched();
};

describe.each<[string, string | undefined]>([
  ['this computer\'s tools', undefined],
  ...(process.env.GW_TOYBOX ? [['Android 10\'s toybox', process.env.GW_TOYBOX] as [string, string]] : []),
])('Mirror 1.1 install, on a simulated Mirror (%s)', (_name, toybox) => {
  /** A Mirror with its own system, never changed by Glassworks. */
  const stock = (from?: State) => {
    const m = new Mirror(toybox, from);
    if (!from) {
      const disk = m.bytes('mmcblk2');
      disk.set(blankUbootEnv(), ENV_AT);
      m.put('mmcblk2', disk); m.put('boot_b', STOCK.boot_b); m.put('userdata', storage('hardware'));
    }
    return m;
  };
  const again = (from?: State) => new Mirror(toybox, from);
  /** One with an older Glassworks: its environment starts boot_b already, and the install writes another image there. */
  const update = (from?: State) => { const m = new Mirror(toybox, from); if (!from) m.put('boot_b', OLDER); return m; };

  it.each([['its own system', stock, 'stock'], ['Glassworks already', again, 'glassworks'], ['an older Glassworks', update, 'glassworks']] as const)('on a Mirror with %s: checks first, then writes boot_b, erases the app storage, writes the U-Boot environment, and nothing else', async (_what, mirror, was) => {
    const m = mirror();
    expect(await m.start()).toBe(was);
    const log: string[] = [];
    await install(m, undefined, log);
    expect(m.writes).toEqual(['boot_b 0 65536', 'userdata 0 4096', `userdata 0 ${START}`, `mmcblk2 ${ENV_AT} 4096`]);
    const at = (line: string) => { const i = log.findIndex((l) => l.includes(line)); expect(i, line).toBeGreaterThan(-1); return i; };
    expect(at('app storage: free to erase, and writes can be flushed to the eMMC')).toBeLessThan(at('Writing boot_b to eMMC'));
    at('app storage flushed to the eMMC (its cache: write back)');
    expect(m.restarted).toBe(true);
    isInstalled(m);
    expect(await m.start()).toBe('launcher'); // Android on storage of its own, before Kiln adds the app
  });

  /** The power goes after each event of a whole install, and the eMMC keeps each of KEPT: what starts then. Installing again has to finish from every state left. */
  async function sweep(mirror: (from?: State) => Mirror, until?: (s: Started) => boolean) {
    const whole = mirror();
    await install(whole);
    const known: { state: State; started: Started }[] = [];
    const seen: { event: number; kept: Kept; started: Started }[] = [];
    for (let event = 1; event <= whole.events; event++) {
      const cut = mirror();
      const err = await install(cut, { event, kept: 'none' }).catch((e: unknown) => e);
      if (event < whole.events) expect(err).toBeInstanceOf(Error); // the last one is the restart's own sync
      for (const kept of KEPT) {
        const state = after(cut.crash!, kept);
        let hit = known.find((x) => same(x.state, state));
        if (!hit) {
          const m = mirror(state);
          m.untouched();
          hit = { state, started: await m.start() };
          known.push(hit);
          if (until?.(hit.started)) return { events: whole.events, seen: [{ event, kept, started: hit.started }] };
          if (!until) { await install(m); isInstalled(m); expect(await m.start()).toBe('launcher'); }
        }
        seen.push({ event, kept, started: hit.started });
      }
    }
    return { events: whole.events, seen };
  }

  it.each([
    ['its own system', stock, ['stock', 'launcher'], ['recovery']],
    ['Glassworks already', again, ['glassworks', 'launcher'], ['restart loop']],
    // its environment starts boot_b while the install writes it: half of the new image is the second moment
    ['an older Glassworks', update, ['glassworks', 'launcher'], ['nothing', 'restart loop']],
  ] as const)(
    'on a Mirror with %s, the power goes at any moment: a system starts, but for the moments named here, and installing again finishes from every one', async (_what, mirror, fine, torn) => {
      const { events, seen } = await sweep(mirror);
      expect(events).toBeGreaterThan(12);
      // half of the very first 4 KiB of the app storage is the one moment that leaves storage no system can open, as for Undo
      const bad = seen.filter((x) => !(fine as readonly Started[]).includes(x.started));
      expect(bad.every((x) => x.kept === 'half of the last')).toBe(true);
      expect([...new Set(bad.map((x) => x.started))]).toEqual(torn);
      expect(bad.filter((x) => x.started === torn.at(-1))).toHaveLength(1); // the 4 KiB: one write, flushed by itself
      // and once the restart is asked for, Glassworks' own Android always starts
      expect(seen.filter((x) => x.event === events).every((x) => x.started === 'launcher')).toBe(true);
    }, 120_000);

  it('without the flushes, the same sweep finds a Mirror that starts Glassworks\' environment without its boot_b, or on the old storage', async () => {
    const bad = (s: Started) => s === 'nothing' || s === 'recovery' || s === 'restart loop';
    const { seen } = await sweep((from) => {
      const m = stock(from);
      m.script = RAMHELPER_OPS_SH.replace(/(of="\$dst" bs=(?:4096|1048576) count=[14]) conv=notrunc,fsync/g, '$1 conv=notrunc').replace(/of=(\S+) bs=4096 conv=notrunc,fsync/g, 'of=$1 bs=4096 conv=notrunc');
      expect(m.script).not.toBe(RAMHELPER_OPS_SH);
      return m;
    }, bad);
    expect(seen).toHaveLength(1);
    expect(bad(seen[0]!.started)).toBe(true);
  }, 120_000);

  it.each<[string, (m: Mirror) => void, 'flush' | undefined]>([
    ['dd that can\'t flush', (m) => { m.script = RAMHELPER_OPS_SH.replaceAll('bs=1 count=1 conv=notrunc,fsync', 'bs=1 count=1 conv=notrunc,nosuchflag'); }, 'flush'],
    ['/data on the eMMC', (m) => { m.mounts = '/dev/block/mmcblk2p9 /data f2fs rw 0 0\n'; }, undefined],
    ['userdata mounted elsewhere', (m) => { m.mounts += `${join(m.dir, 'dev/userdata')} /mnt/x f2fs rw 0 0\n`; }, undefined],
  ])('a helper with %s: stops before the first write', async (_what, change, why) => {
    const m = stock();
    change(m);
    const err = await install(m).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(WritesRefused);
    expect((err as WritesRefused).why).toBe(why);
    expect(m.writes).toEqual([]);
    expect(await m.start()).toBe('stock');
  });

  it('a flush the eMMC doesn\'t confirm stops the install before the app storage is touched, and installing again finishes', async () => {
    const m = stock();
    m.script = RAMHELPER_OPS_SH.replace('of=/dev/block/mmcblk2 bs=4096 conv=notrunc,fsync', 'of=/dev/block/mmcblk2 bs=4096 conv=notrunc,nosuchflag');
    expect(m.script).not.toBe(RAMHELPER_OPS_SH);
    await expect(install(m)).rejects.toThrow(/did not confirm the write/);
    expect(m.restarted).toBe(false);
    expect(m.writes).toEqual(['boot_b 0 65536']);
    expect(m.bytes('userdata')).toEqual(storage('hardware'));
    expect(await m.start()).toBe('stock');
    m.script = RAMHELPER_OPS_SH;
    await install(m);
    isInstalled(m);
  });

  it.each<[string, string, string | undefined]>([
    ['in use by then', 'echo "$(readlink -f /dev/block/by-name/userdata) /mnt/x f2fs rw 0 0" >> /proc/mounts', undefined],
    ['dd that can\'t flush any more', 'dd() { case "$*" in *flush.probe*) return 1 ;; esac; command dd "$@"; }', 'flush'],
  ])('an app storage that can\'t be erased any more after boot_b is written (%s): refused, and never called "nothing written"', async (_what, first, why) => {
    const m = stock();
    // free at the check, refused by the time of the erase
    m.script = RAMHELPER_OPS_SH.replace('erase-userdata)\n', `erase-userdata)\n        ${first}\n`);
    const err = await install(m).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(WritesRefused);
    expect(err).toMatchObject({ wrote: true, why, message: expect.stringContaining('The app storage wasn\'t emptied') });
    expect(m.writes).toEqual(['boot_b 0 65536']);
    expect(m.bytes('userdata')).toEqual(storage('hardware'));
    expect(await m.start()).toBe('stock');
  });
});
