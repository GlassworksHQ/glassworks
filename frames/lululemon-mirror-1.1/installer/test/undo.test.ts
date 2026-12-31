// Undo on a simulated Mirror 1.1: Kiln's real link and recipe, and the RAM helper's real script run over files in place
// of the eMMC. A write is only on the eMMC for good after a real flush: until then a power cut may keep all of it, none,
// half, or only the last one. The power goes after every write, flush and sync, and then the Mirror starts the way its
// boot chain does (research/undo.md).
//
// With GW_TOYBOX=<path to AOSP android-10.0.0's toybox> everything runs a second time with the tools the Mirror has.
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { BackupRefused, PendingReset, StorageNotErased, restoreFromBackup } from '@glassworks/kiln-core';
import { RAMHELPER_OPS_SH, blankUbootEnv, buildUbootEnvImage } from '../src/index';
import { ENV_AT, GW_ENV, KEPT, Mirror, PATCHED, START, STOCK, TO_RECOVERY, after, backup, fill, plan, same, storage, type Cut, type Kept, type Started, type State } from './mirror';

const undo = (m: Mirror, cut?: Cut, files = backup(), log: string[] = []) =>
  restoreFromBackup(plan, m.connect(cut), files, (l) => log.push(l), undefined, undefined, undefined, undefined, { keepStorage: async (start) => { m.kept.push(start); } });
const isBack = (m: Mirror) => {
  expect(m.env()).toEqual(STOCK.uboot_env);
  expect(m.bytes('boot_b')).toEqual(STOCK.boot_b);
  m.untouched();
};
/** The power goes after each event of a whole Undo, and the eMMC keeps each of KEPT: what starts then. From every different state left, Undo again has to finish. */
async function sweep(mirror: (from?: State) => Mirror, until?: Started) {
  const whole = mirror();
  await undo(whole);
  const known: { state: State; started: Started }[] = [];
  const seen: { event: number; kept: Kept; started: Started }[] = [];
  for (let event = 1; event <= whole.events; event++) {
    const cut = mirror();
    // the last one is the restart's own sync: Undo is done by then, and a lost connection is what it expects
    const err = await undo(cut, { event, kept: 'none' }).catch((e: unknown) => e);
    if (event < whole.events) expect(err).toBeInstanceOf(Error); else expect(err).toBeUndefined();
    for (const kept of KEPT) {
      const state = after(cut.crash!, kept);
      let hit = known.find((x) => same(x.state, state));
      if (!hit) {
        const m = mirror(state);
        m.untouched();
        hit = { state, started: await m.start() };
        known.push(hit);
        if (until) { if (hit.started === until) return { events: whole.events, seen: [{ event, kept, started: hit.started }] }; seen.push({ event, kept, started: hit.started }); continue; }
        // a request that this start left in misc has to be cleared first (the tool in tools/uart-booti-test.html), and Undo
        // has to run before the next start, which would only ask again
        const again = await undo(m).catch((e: unknown) => e);
        if (again instanceof PendingReset) {
          expect(['restart loop', 'recovery']).toContain(hit.started);
          m.clearRequest();
          expect(await m.start()).toBe(hit.started);
          await expect(undo(m)).rejects.toBeInstanceOf(PendingReset);
          m.clearRequest();
          await undo(m);
        } else expect(again).toBeUndefined();
        expect(await m.start()).toBe('stock');
        isBack(m);
      }
      seen.push({ event, kept, started: hit.started });
    }
  }
  return { events: whole.events, seen };
}

describe.each<[string, string | undefined]>([
  ['this computer\'s tools', undefined],
  ...(process.env.GW_TOYBOX ? [['Android 10\'s toybox', process.env.GW_TOYBOX] as [string, string]] : []),
])('Mirror 1.1 Undo, on a simulated Mirror (%s)', (_name, toybox) => {
  const mirror = (from?: State) => new Mirror(toybox, from);

  it('reads and keeps the start of userdata, erases it, then writes the U-Boot environment, then boot_b, and nothing else', async () => {
    const m = mirror();
    expect(await m.start()).toBe('glassworks');
    const log: string[] = [];
    await undo(m, undefined, undefined, log);
    expect(m.kept).toEqual([storage('software', true).slice(0, START)]);
    expect(m.writes).toEqual(['userdata 0 4096', `userdata 0 ${START}`, `mmcblk2 ${ENV_AT} 4096`, 'boot_b 0 65536']);
    // research/undo.md and the test plan ask for these lines, so each has to reach the log people see
    expect(log.filter((l) => /^(misc|app storage|(uboot_env|boot_b) restored)/.test(l))).toEqual([
      `misc: slot data at 0x800: ${Array(32).fill('00').join(' ')}`,
      'misc: no request is waiting',
      'app storage: the 4 MiB to erase are kept in this browser',
      'app storage flushed to the eMMC (its cache: write back)',
      'app storage erased and read back',
      'uboot_env restored and verified',
      'boot_b restored and verified',
    ]);
    expect(m.restarted).toBe(true);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('the power goes after every write, flush and sync, and the eMMC keeps all, none, half or only the last of what nobody flushed', async () => {
    const { events, seen } = await sweep(mirror);
    expect(events).toBe(13); // erase: 2 writes and 2 flushes; each restore: 1 write, 1 sync, 2 flushes; the restart's sync
    // Half of the very first 4 KiB is the one moment that leaves storage no system can open
    expect(seen.filter((x) => !['glassworks', 'launcher', 'stock'].includes(x.started))).toEqual([{ event: 1, kept: 'half of the last', started: 'restart loop' }]);
    // the stock system only ever starts once its environment is back for good, or this cut kept it
    expect(new Set(seen.filter((x) => x.event <= 4).map((x) => x.started))).toEqual(new Set(['glassworks', 'launcher', 'restart loop']));
    expect(new Set(seen.filter((x) => x.event >= 7).map((x) => x.started))).toEqual(new Set(['stock']));
  }, 120_000);

  it('without the flushes, the same sweep finds a Mirror that waits in recovery', async () => {
    const { seen } = await sweep((from) => {
      const m = mirror(from);
      m.script = RAMHELPER_OPS_SH.replace(/(of="\$dst" bs=(?:4096|1048576) count=[14]) conv=notrunc,fsync/g, '$1 conv=notrunc');
      expect(m.script).not.toBe(RAMHELPER_OPS_SH);
      return m;
    }, 'recovery');
    expect(seen).toMatchObject([{ started: 'recovery' }]);
  }, 120_000);

  it.each([[1, 'read'], [2, 'erase'], [3, 'env'], [4, 'boot_b']] as const)('read %i fails (%s): Undo stops with an error, the Mirror starts, and Undo again finishes', async (failRead, what) => {
    const m = mirror();
    const err = await undo(m, { failRead }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(Error);
    expect(err instanceof StorageNotErased ? err.started : undefined).toBe(what === 'read' ? false : what === 'erase' ? true : undefined);
    if (what === 'read') expect(m.writes).toEqual([]);
    expect(m.restarted).toBe(false);
    m.unplug('none');
    expect(await m.start()).toBe(what === 'read' ? 'glassworks' : what === 'erase' || what === 'env' ? 'launcher' : 'stock');
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('unplugged after the last write, before the restart: the stock system starts', async () => {
    const m = mirror();
    const link = m.connect();
    link.reboot = async () => { throw new Error('the device was disconnected'); };
    await expect(restoreFromBackup(plan, link, backup(), () => {}, undefined, undefined, undefined, undefined, { keepStorage: async () => {} })).rejects.toThrow('disconnected');
    m.unplug('none');
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('a request waiting in misc stops Undo before anything is read, erased or removed', async () => {
    const m = mirror();
    m.put('misc', TO_RECOVERY);
    const err = await undo(m).catch((e: unknown) => e);
    expect(err).toMatchObject({ name: 'PendingReset', kind: 'clear-first', command: 'boot-recovery --prompt_and_wipe_data' });
    expect([m.writes, m.kept]).toEqual([[], []]);
    expect(m.bytes('misc')).toEqual(TO_RECOVERY);
    expect(await m.start()).toBe('glassworks'); // Glassworks' start doesn't look at misc
  });

  it.each<[string, Started, (m: Mirror) => void]>([
    ['half of the first 4 KiB erased', 'restart loop', (m) => { const u = m.bytes('userdata'); u.fill(0, 0, 2048); m.put('userdata', u); }],
    ['the Undo before this one, which left Glassworks\' storage', 'recovery', (m) => {
      const disk = m.bytes('mmcblk2'); disk.set(STOCK.uboot_env, ENV_AT);
      m.put('mmcblk2', disk); m.put('boot_b', STOCK.boot_b);
    }],
  ])('a Mirror that asks for recovery at every start (%s): clearing only helps when Undo runs before the next start', async (_what, started, state) => {
    const m = mirror();
    state(m);
    expect(await m.start()).toBe(started);
    await expect(undo(m)).rejects.toBeInstanceOf(PendingReset);
    m.clearRequest();
    expect(await m.start()).toBe(started); // the request is back
    await expect(undo(m)).rejects.toBeInstanceOf(PendingReset);
    m.clearRequest();
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it.each([['uboot_env', [], 'launcher'], ['boot_b', ['boot_b 0 65536'], 'stock']] as const)('%s reads back with a wrong byte: Undo stops there, without a restart, and Undo again finishes', async (part, after_, started) => {
    const m = mirror();
    m.script = RAMHELPER_OPS_SH.replace(`mv -f "$K/verify-${part}.img.tmp"`, `printf x 1<> "$K/verify-${part}.img.tmp"; mv -f "$K/verify-${part}.img.tmp"`);
    expect(m.script).not.toBe(RAMHELPER_OPS_SH);
    const log: string[] = [];
    await expect(undo(m, undefined, undefined, log)).rejects.toThrow(`Read-back verification failed for ${part} at byte 0`);
    expect(m.writes.slice(2)).toEqual([`mmcblk2 ${ENV_AT} 4096`, ...after_]);
    expect(log).not.toContain(`${part} restored and verified`);
    expect(m.restarted).toBe(false);
    m.unplug('none');
    expect(await m.start()).toBe(started);
    m.script = RAMHELPER_OPS_SH;
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('a flush the eMMC doesn\'t confirm stops Undo before boot_b, and Undo again finishes', async () => {
    const m = mirror();
    m.script = RAMHELPER_OPS_SH.replace('if dd if=/dev/null of=/dev/block/mmcblk2', 'if false && dd if=/dev/null of=/dev/block/mmcblk2');
    expect(m.script).not.toBe(RAMHELPER_OPS_SH);
    await expect(undo(m)).rejects.toThrow('the eMMC did not confirm the write');
    expect(m.writes).toEqual(['userdata 0 4096', `userdata 0 ${START}`, `mmcblk2 ${ENV_AT} 4096`]);
    expect(m.restarted).toBe(false);
    m.unplug('none');
    expect(await m.start()).toBe('launcher');
    m.script = RAMHELPER_OPS_SH;
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it.each<[string, Uint8Array, RegExp | undefined]>([
    ['blank', blankUbootEnv(), undefined],
    ['erased flash', fill(4096, 0xff), undefined],
    ['one of its own', buildUbootEnvImage({ bootcmd: 'run mine', note: 'private' }), /^uboot_env: the backup has a U-Boot environment of its own\. Until boot_b is back too/],
    ['other bytes U-Boot ignores', fill(4096, 0x42), /^uboot_env: the backup's isn't blank, but its checksum is wrong/],
  ])('a saved U-Boot environment (%s) goes back as it was, and the log says when it isn\'t blank, without what is in it', async (_what, env, line) => {
    const m = mirror();
    const log: string[] = [];
    await undo(m, undefined, new Map([...backup(), ['uboot_env', env]]), log);
    expect(m.env()).toEqual(env);
    expect(m.bytes('boot_b')).toEqual(STOCK.boot_b);
    const said = log.filter((l) => /^uboot_env: the backup/.test(l));
    expect(said).toHaveLength(line ? 1 : 0);
    if (line) expect(said[0]).toMatch(line);
    expect(log.join('\n')).not.toMatch(/run mine|private/);
  });

  it('logs the slot data from the one read of misc, also when a request stops it', async () => {
    const m = mirror();
    const misc = TO_RECOVERY.slice();
    misc.set([0x00, 0x41, 0x42, 0x30, 0x01], 0x800);
    m.put('misc', misc);
    const link = m.connect();
    const reads: string[] = [];
    const read = link.readPartition.bind(link);
    link.readPartition = (n, p) => { reads.push(n); return read(n, p); };
    const log: string[] = [];
    await expect(restoreFromBackup(plan, link, backup(), (l) => log.push(l), undefined, undefined, undefined, undefined, { keepStorage: async () => {} })).rejects.toBeInstanceOf(PendingReset);
    expect(log.find((l) => l.startsWith('misc: slot data'))).toMatch(/^misc: slot data at 0x800: 00 41 42 30 01 00( 00){26}$/);
    expect(reads.filter((n) => n === 'misc')).toHaveLength(1);
  });

  it('a helper whose dd can\'t flush writes nothing, and the error says that another try won\'t help', async () => {
    const m = mirror();
    m.script = RAMHELPER_OPS_SH.replaceAll('bs=1 count=1 conv=notrunc,fsync', 'bs=1 count=1 conv=notrunc,nosuchflag');
    await expect(undo(m)).rejects.toMatchObject({ name: 'StorageNotErased', started: false, why: 'flush' });
    expect(m.writes).toEqual([]);
  });

  it('a copy of the storage that doesn\'t arrive whole stops Undo with nothing written', async () => {
    const m = mirror();
    m.script = RAMHELPER_OPS_SH.replace('done_msg "ok ${sum%% *}"', 'done_msg "ok 00"');
    await expect(undo(m)).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    expect([m.writes, m.kept]).toEqual([[], []]);
  });

  it.each([
    ['/data on the eMMC', '/dev/block/mmcblk2p9 /data f2fs rw 0 0\n'],
    ['/data mounted over the RAM one', '/dev/block/ram0 /data ext4 rw 0 0\n/dev/block/dm-3 /data f2fs rw 0 0\n'],
    ['no /data at all', 'tmpfs /dev tmpfs rw 0 0\n'],
    ['userdata mounted elsewhere', '/dev/block/ram0 /data ext4 rw 0 0\nUSERDATA /mnt/x f2fs rw 0 0\n'],
  ])('refuses with nothing written: %s', async (_what, mounts) => {
    const m = mirror();
    m.mounts = mounts.replace('USERDATA', join(m.dir, 'dev/userdata'));
    await expect(undo(m)).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    // and the erase refuses by itself too, whatever ran before it
    await expect(m.connect().eraseStorage()).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    expect(m.writes).toEqual([]);
    expect(await m.start()).toBe('glassworks');
  });

  it.each<[string, (f: Map<string, Uint8Array>) => void]>([
    ['no uboot_env', (f) => f.delete('uboot_env')],
    ['no boot_b', (f) => f.delete('boot_b')],
    ['a short boot_b', (f) => f.set('boot_b', STOCK.boot_b.slice(1))],
    ['a long uboot_env', (f) => f.set('uboot_env', new Uint8Array(8192))],
    ['Glassworks\' own uboot_env', (f) => f.set('uboot_env', GW_ENV)],
    ['a patched boot_b', (f) => f.set('boot_b', PATCHED)],
    ['no vbmeta_a', (f) => f.delete('vbmeta_a')],
    ['other firmware\'s vbmeta_a', (f) => f.set('vbmeta_a', fill(4096, 0x5c))],
  ])('refuses a backup with %s before anything is erased', async (_what, change) => {
    const m = mirror();
    const files = backup();
    change(files);
    await expect(undo(m, undefined, files)).rejects.toBeInstanceOf(BackupRefused);
    expect(m.writes).toEqual([]);
    expect(await m.start()).toBe('glassworks');
  });
});
