// The rules InstallFlow keeps whatever the recipe does, with a made-up recipe on simulated fastboot.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AdbKey } from '@glassworks/adb';
import { Fastboot } from '@glassworks/fastboot';
import { FakeUboot } from '@glassworks/fel/fakes';
import {
  BackupIntegrityError, BackupRefused, BackupStore, BootMismatchError, BootUnreadableError, InstallFlow, LOADER_KEPT, LOADER_PUT_BACK, PendingReset, StaleInterruptedRecordError, WipeRefused, checkRestorable, restoreFromBackup, wipeMessage,
  type BackupMeta, type BackupPlan, type FlowUi, type InstallStop, type Recipe,
} from '../src';
import { installFakeIdb } from './fakeIdb';

let restoreIdb: (() => void) | undefined;
afterEach(() => { restoreIdb?.(); restoreIdb = undefined; vi.useRealTimers(); });

/** The made-up frame marks a patched boot with 0xee in its first byte. */
const MARK = 0xee;
const plan: BackupPlan = {
  parts: ['boot', 'vbmeta'], restore: ['boot', 'vbmeta'],
  idPrefix: 'test-backup', db: 'test-backups', isPatched: async (boot) => boot[0] === MARK,
};

function recipe(over: Partial<Recipe<'blob', undefined, undefined>> = {}): Recipe<'blob', undefined, undefined> {
  return {
    fel: { checkChip: async () => 'chip ok', loader: [], boot: async () => {} },
    checkLayout: async () => 'layout ok',
    backup: plan,
    patching: 'Patching',
    patchBoot: async ({ backup }) => { const b = backup.get('boot')!.slice(); b[0] = MARK; return b; },
    writesBeforeBoot: async () => [],
    setUp: async () => undefined,
    ...over,
  };
}

function run(r: Recipe<'blob', undefined, undefined>, uboot = new FakeUboot(), fetchAhead?: () => Promise<unknown>, progress: FlowUi['progress'] = () => {}) {
  const saved: BackupMeta[] = [];
  const ui: FlowUi = { log: () => {}, progress, partition: () => {}, ask: (_, action) => action() };
  const flow = new InstallFlow(r, {
    asset: async () => new Uint8Array(0), hasAsset: async () => false, ...(fetchAhead ? { fetchAhead } : {}),
    backups: { save: async (m) => { saved.push(m); }, original: async () => undefined },
    key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
    devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); }, knownAdb: async () => undefined, requestAdb: async () => { throw new Error('x'); } },
  }, ui);
  const stops: InstallStop[] = [];
  return { uboot, saved, stops, install: () => flow.install(new Fastboot(uboot), { onStop: (s) => { stops.push(s); } }) };
}

describe('InstallFlow keeps its rules whatever the recipe does', () => {
  it.each(['flash', 'verify'] as const)('reports a stop at the start of %s, before any read-back progress', async (phase) => {
    class Interrupted extends FakeUboot {
      override async out(data: Uint8Array) {
        const writing = data.length < 64 && new TextDecoder().decode(data) === 'flash:boot';
        if (phase === 'flash' ? writing : this.flashed.length > 0) throw new Error('transfer interrupted');
        await super.out(data);
      }
    }
    const t = run(recipe(), new Interrupted());
    await expect(t.install()).rejects.toThrow('transfer interrupted');
    expect(t.stops).toEqual([{ check: phase }]);
    expect(t.uboot.flashed).toEqual(phase === 'verify' ? ['boot'] : []);
    expect(t.uboot.rebooted).toBe(false);
  });

  it('writes the recipe\'s steps, then boot, once and last', async () => {
    const vbmeta = new Uint8Array(0x10000).fill(3);
    const t = run(recipe({ writesBeforeBoot: async () => [{ part: 'vbmeta', data: vbmeta, what: 'vbmeta' }] }));
    await t.install();
    expect(t.uboot.flashed).toEqual(['vbmeta', 'boot']);
    expect(t.uboot.data('boot')[0]).toBe(MARK);
    expect(t.uboot.rebooted).toBe(true);
    expect(t.stops).toEqual([]);
  });

  it('a download for after the writes (the app): started with the install, finished before the first write', async () => {
    const uboot = new FakeUboot();
    let done!: () => void;
    const started: number[] = [];
    // the flow says it waits for the download only once the backup is saved
    let waiting!: () => void;
    const waits = new Promise<void>((r) => { waiting = r; });
    const t = run(recipe(), uboot, () => { started.push(uboot.commands.length); return new Promise<void>((r) => { done = r; }); },
      (p) => { if (p.sub === 'Downloading the app') waiting(); });
    const install = t.install();
    await waits;
    // started before the device was asked anything; the backup ran meanwhile, and nothing is written yet
    expect(started).toEqual([0]);
    expect(t.saved).toHaveLength(1);
    expect(uboot.flashed).toEqual([]);
    done();
    await install;
    expect(uboot.flashed).toEqual(['boot']);
  });

  it('a download for after the writes that fails stops the install with nothing written', async () => {
    const t = run(recipe(), new FakeUboot(), async () => { throw new Error('There\'s no Glassworks release to install yet'); });
    await expect(t.install()).rejects.toThrow('There\'s no Glassworks release to install yet');
    expect(t.stops).toEqual([{ check: 'appDownload' }]);
    expect(t.uboot.flashed).toEqual([]);
    expect(t.uboot.rebooted).toBe(false);
  });

  it('refuses a recipe that writes boot before the last step, and writes nothing', async () => {
    const t = run(recipe({ writesBeforeBoot: async ({ backup }) => [{ part: 'boot', data: backup.get('boot')!, what: 'early boot' }] }));
    await expect(t.install()).rejects.toThrow('this recipe writes boot before the last step; boot is written once, last. Nothing was written.');
    expect(t.stops).toEqual([{ check: 'writePlan' }]);
    expect(t.uboot.flashed).toEqual([]);
  });

  it.each([
    ['not backed up', { ...plan, parts: ['boot'], restore: ['boot'] }],
    ['backed up but not restored on undo', { ...plan, restore: ['boot'] }],
  ])('refuses a write of a part that is %s, and writes nothing', async (_, backup) => {
    const vbmeta = new Uint8Array(0x10000).fill(3);
    const t = run(recipe({ backup, writesBeforeBoot: async () => [{ part: 'vbmeta', data: vbmeta, what: 'vbmeta' }] }));
    await expect(t.install()).rejects.toThrow('this recipe writes vbmeta without backing it up and restoring it on undo. Nothing was written.');
    expect(t.uboot.flashed).toEqual([]);
  });

  it.each([
    ['no boot', { ...plan, parts: ['vbmeta'], restore: ['vbmeta'] }, 'it doesn\'t read boot'],
    ['a restore part it never reads', { ...plan, restore: ['boot', 'spare'] }, 'it doesn\'t read spare'],
    // undo would flash nothing and report success
    ['boot left out of restore', { ...plan, restore: [] }, 'it doesn\'t restore boot'],
    // a recipe written in plain JS can leave it out
    ['no isPatched', { ...plan, isPatched: undefined } as unknown as BackupPlan, 'it has no isPatched'],
    ['an ours check on a part undo doesn\'t write', { ...plan, ours: { spare: { what: 'spare', is: async () => true } } }, 'it tells whether spare is ours, but undo doesn\'t restore spare'],
  ])('refuses a backup plan with %s before reading anything', async (_, backup, why) => {
    const t = run(recipe({ backup }));
    await expect(t.install()).rejects.toThrow(`this recipe's backup plan is broken: ${why}. Nothing was read.`);
    expect(t.uboot.commands).toEqual([]);
    await expect(restoreFromBackup(backup, new Fastboot(t.uboot), new Map(), () => {})).rejects.toThrow('backup plan is broken');
    expect(t.uboot.commands).toEqual([]);
  });

  it('refuses a patch that leaves a stock boot unchanged, and writes nothing', async () => {
    const t = run(recipe({ patchBoot: async ({ backup }) => backup.get('boot')!.slice() }));
    await expect(t.install()).rejects.toThrow('the patch left boot unchanged, so there is nothing to install. Nothing was written.');
    expect(t.uboot.flashed).toEqual([]);
  });

  it('a re-run on a patched boot may produce the same boot, and writes it', async () => {
    const uboot = new FakeUboot();
    uboot.data('boot')[0] = MARK;
    const t = run(recipe({ patchBoot: async ({ backup }) => backup.get('boot')!.slice() }), uboot);
    const r = await t.install();
    expect(r.meta.bootWasPatched).toBe(true);
    expect(t.uboot.flashed).toEqual(['boot']);
  });

  it('undo refuses a backup that lacks a restore part, and writes nothing', async () => {
    const u = new FakeUboot();
    await expect(restoreFromBackup(plan, new Fastboot(u), new Map([['boot', new Uint8Array(4096)]]), () => {}))
      .rejects.toThrow('this backup is missing vbmeta');
    expect(u.flashed).toEqual([]);
  });

  it.each(['boot', 'vbmeta'])('refuses, never skips, a check on %s when its data is gone after the first look', async (part) => {
    const files = new Map([['boot', new Uint8Array(4096)], ['vbmeta', new Uint8Array(4096)]]);
    let looks = 0;
    const get = files.get.bind(files);
    files.get = (p) => (p === part && ++looks > 1 ? undefined : get(p));
    const withOurs: BackupPlan = { ...plan, ours: { vbmeta: { what: 'vbmeta', is: async () => false } } };
    const refused = checkRestorable(withOurs, files);
    await expect(refused).rejects.toBeInstanceOf(BackupRefused);
    await expect(refused).rejects.toThrow(`this backup is missing ${part}`);
  });

  it('asks the recipe whether boot is patched, for the backup and for undo', async () => {
    const t = run(recipe());
    expect((await t.install()).meta.bootWasPatched).toBe(false);
    const patched = new Uint8Array(4096); patched[0] = MARK;
    const u = new FakeUboot();
    await expect(restoreFromBackup(plan, new Fastboot(u), new Map([['boot', patched], ['vbmeta', new Uint8Array(4096)]]), () => {}))
      .rejects.toThrow("this backup was taken after an earlier install, so please choose the backup made before Glassworks was installed on your panel's current firmware");
    expect(u.flashed).toEqual([]);
  });

  describe('a part the plan can tell is ours', () => {
    /** The made-up frame's vbmeta is ours when its first byte is 0xee. */
    const withOurs: BackupPlan = { ...plan, ours: { vbmeta: { what: 'verified-boot data', is: async (v) => v[0] === MARK } } };
    const ours = new Uint8Array(4096); ours[0] = MARK;

    it('undo refuses a backup whose part is ours, and writes nothing', async () => {
      const u = new FakeUboot();
      await expect(restoreFromBackup(withOurs, new Fastboot(u), new Map([['boot', new Uint8Array(4096)], ['vbmeta', ours]]), () => {}))
        .rejects.toThrow("this backup's verified-boot data is already modified, so please choose the backup made before Glassworks was installed on your panel's current firmware");
      expect(u.flashed).toEqual([]);
      expect(u.rebooted).toBe(false);
    });

    it('a patched boot is still the refusal undo gives first', async () => {
      await expect(restoreFromBackup(withOurs, new Fastboot(new FakeUboot()), new Map([['boot', ours], ['vbmeta', ours]]), () => {}))
        .rejects.toThrow('this backup was taken after an earlier install');
    });

    it('undo restores the backup when the part is not ours', async () => {
      const u = new FakeUboot();
      await restoreFromBackup(withOurs, new Fastboot(u), new Map([['boot', new Uint8Array(4096)], ['vbmeta', new Uint8Array(4096)]]), () => {});
      expect(u.flashed).toEqual(['boot', 'vbmeta']);
    });
  });
  it.each(['restored', 'unconfirmed'] as const)('reports a boot inspection stop once the loader outcome is known (%s)', async (loader) => {
    const t = run(recipe({
      backup: { ...plan, isPatched: async () => { throw new Error('inspection failed'); } },
      restoreLoader: async () => {
        expect(t.stops).toEqual([]);
        if (loader === 'unconfirmed') throw new Error('restore failed');
      },
    }));
    await expect(t.install()).rejects.toThrow('inspection failed');
    expect(t.stops).toEqual([{ check: 'bootInspect', loader }]);
    expect(t.uboot.flashed).toEqual([]);
  });

  it('distinguishes preparing an image from checking the original even with the same error', async () => {
    const t = run(recipe({ patchBoot: async () => { throw new Error('inspection failed'); } }));
    await expect(t.install()).rejects.toThrow('inspection failed');
    expect(t.saved).toHaveLength(1);
    expect(t.stops).toEqual([{ check: 'bootPrepare' }]);
    expect(t.uboot.flashed).toEqual([]);
  });

  it('calls onUnparsedBackup and does not save for Undo if isPatched throws on a read backup', async () => {
    const raw: { id: string; parts: string[] }[] = [];
    const saved: BackupMeta[] = [];
    const uboot = new FakeUboot();
    const flow = new InstallFlow(recipe({
      backup: { ...plan, isPatched: async () => { throw new Error('unrecognized boot layout'); } },
    }), {
      asset: async () => new Uint8Array(0), hasAsset: async () => false,
      backups: { save: async (m) => { saved.push(m); }, original: async () => undefined },
      onUnparsedBackup: (id, files) => raw.push({ id, parts: files.map((f) => f.part) }),
      key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
      devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); }, knownAdb: async () => undefined, requestAdb: async () => { throw new Error('x'); } },
    }, { log: () => {}, progress: () => {}, partition: () => {}, ask: (_, action) => action() });
    await expect(flow.install(new Fastboot(uboot))).rejects.toThrow('unrecognized boot layout');
    expect(saved).toHaveLength(0);
    expect(uboot.flashed).toEqual([]);
    expect(raw).toHaveLength(1);
    expect(raw[0]!.id).toMatch(/^test-backup-diagnostic-\d{8}-\d{6}$/);
    expect(raw[0]!.parts).toEqual(['boot', 'vbmeta']);
  });
});

describe('InstallFlow.connectAdb', () => {
  it('connects again when adbd restarts under it while Android starts (seen on a panel, 2026-12-12)', async () => {
    // the first connection goes dead: its shell never answers until the check's deadline aborts it
    const dead = {
      run: (_cmd: string, signal?: AbortSignal) => new Promise<never>((_, reject) => signal?.addEventListener('abort', () => reject(signal.reason))),
      push: async () => {}, close: async () => { closed++; },
    };
    const live = { run: async () => ({ out: '1\n', code: 0 }), push: async () => {} };
    let closed = 0;
    const found = [dead, live];
    const logs: string[] = [];
    const flow = new InstallFlow(recipe(), {
      asset: async () => new Uint8Array(0), hasAsset: async () => false,
      backups: { save: async () => {}, original: async () => undefined },
      key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
      devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); },
        knownAdb: async () => found.shift(), requestAdb: async () => { throw new Error('x'); } },
    }, { log: (l) => logs.push(l), progress: () => {}, partition: () => {}, ask: (_, action) => action() });
    const timeout = AbortSignal.timeout;
    AbortSignal.timeout = () => timeout.call(AbortSignal, 5); // the deadline, short for the test
    try {
      expect(await flow.connectAdb()).toBe(live);
    } finally {
      AbortSignal.timeout = timeout;
    }
    expect(closed).toBe(1);
    expect(logs.some((l) => /stopped answering.*connecting again/.test(l))).toBe(true);
  });
});

describe('InstallFlow backup collision retry and post-save read-back verification', () => {
  it('saves under the next free second id when two store instances save in the same second', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-20T10:15:30Z'));
    const store1 = new BackupStore('two-tabs-db');
    const store2 = new BackupStore('two-tabs-db');
    const ui: FlowUi = { log: () => {}, progress: () => {}, partition: () => {}, ask: (_, action) => action() };
    const mkFlow = (backups: BackupStore) => new InstallFlow(recipe(), {
      asset: async () => new Uint8Array(0), hasAsset: async () => false, backups,
      key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
      devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); }, knownAdb: async () => undefined, requestAdb: async () => { throw new Error('x'); } },
    }, ui);

    const u1 = new FakeUboot(); u1.data('boot').fill(0x11);
    const u2 = new FakeUboot(); u2.data('boot').fill(0x22);
    const [r1, r2] = await Promise.all([
      mkFlow(store1).install(new Fastboot(u1)),
      mkFlow(store2).install(new Fastboot(u2)),
    ]);

    expect(r1.meta.id).not.toBe(r2.meta.id);
    expect(r1.meta.id).toMatch(/^test-backup-\d{8}-\d{6}$/);
    expect(r2.meta.id).toMatch(/^test-backup-\d{8}-\d{6}$/);
    const all = await store1.originals();
    expect(all).toHaveLength(2);
    // Both backups remain intact with their own boot bytes
    const byId = new Map(await Promise.all(all.map(async (m) => [m.id, (await store1.files(m)).find((f) => f.part === 'boot')!.data[0]] as const)));
    expect(byId.get(r1.meta.id)).toBe(0x11);
    expect(byId.get(r2.meta.id)).toBe(0x22);
  });

  it('stops before writing, puts the loader back, and never fires onBackupVerified when post-save read-back fails', async () => {
    const uboot = new FakeUboot();
    const logs: string[] = [];
    let loaderRestored = false;
    let verifiedCount = 0;
    const flow = new InstallFlow(recipe({
      restoreLoader: async () => { loaderRestored = true; },
    }), {
      asset: async () => new Uint8Array(0), hasAsset: async () => false,
      backups: {
        save: async () => {},
        original: async () => undefined,
        files: async (meta) => { throw new BackupIntegrityError(`backup ${meta.id}'s boot does not match its checksum (damaged)`); },
      },
      onBackupVerified: () => { verifiedCount++; },
      key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
      devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); }, knownAdb: async () => undefined, requestAdb: async () => { throw new Error('x'); } },
    }, { log: (l) => logs.push(l), progress: () => {}, partition: () => {}, ask: (_, action) => action() });

    const stopped = vi.fn();
    await expect(flow.install(new Fastboot(uboot), { onStop: stopped })).rejects.toBeInstanceOf(BackupIntegrityError);
    expect(stopped).toHaveBeenCalledWith({ check: 'backupVerify', loader: 'restored' });
    expect(uboot.flashed).toEqual([]);
    expect(loaderRestored).toBe(true);
    expect(verifiedCount).toBe(0);
    expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(true);
  });
});

describe('restoreFromBackup recovery-mode boot comparison', () => {
  const backupFiles = () => new Map([['boot', new Uint8Array(4096).fill(1)], ['vbmeta', new Uint8Array(4096).fill(2)]]);

  it('logs a match, reports check progress, and restores normally when compareBoot returns match', async () => {
    const u = new FakeUboot();
    const logs: string[] = [];
    const checks: [number, number][] = [];
    const p: BackupPlan = { ...plan, compareBoot: () => ({ status: 'match', stockAlready: false }) };
    await restoreFromBackup(p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined, undefined, undefined, undefined, {
      onCheckProgress: (done, total) => checks.push([done, total]),
    });
    expect(u.flashed).toEqual(['boot', 'vbmeta']);
    expect(checks.length).toBeGreaterThan(0);
    expect(logs.some((l) => l.includes('boot matches this backup'))).toBe(true);
  });

  it('stops with nothing written, throws BootMismatchError with installedSha256, and restores the RockUSB loader on mismatch', async () => {
    const u = new FakeUboot();
    const logs: string[] = [];
    let loaderRestored = false;
    const p: BackupPlan = {
      ...plan,
      compareBoot: () => ({ status: 'mismatch', diffs: ['kernel'], summary: 'different kernel' }),
    };
    const err = await restoreFromBackup(
      p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined, async () => { loaderRestored = true; },
    ).catch((e) => e);
    expect(err).toBeInstanceOf(BootMismatchError);
    expect((err as BootMismatchError).installedSha256).toMatch(/^[0-9a-f]{64}$/);
    expect((err as BootMismatchError).loaderKept).toBe(false);
    expect(u.flashed).toEqual([]);
    expect(loaderRestored).toBe(true);
    expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(true);
    expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(false);
  });

  it('preserves the restoreLoader failure message and signals onLoaderUnconfirmed on a healthy panel mismatch', async () => {
    const u = new FakeUboot();
    let unconfirmed = 0;
    const p: BackupPlan = {
      ...plan,
      compareBoot: () => ({ status: 'mismatch', diffs: ['kernel'], summary: 'different kernel' }),
    };
    await expect(restoreFromBackup(
      p, new Fastboot(u), backupFiles(), () => {}, undefined, async () => { throw new Error('usb write stalled'); },
      undefined, undefined, { onLoaderUnconfirmed: () => { unconfirmed++; } },
    )).rejects.toThrow(/Kiln couldn't automatically restore the original loader \(usb write stalled\)/);
    expect(unconfirmed).toBe(1);
  });

  it('keeps the temporary loader open without calling restoreLoader on interrupted, corrupt header id, or keepLoader stops', async () => {
    // 1. Proven interrupted mismatch
    {
      const u = new FakeUboot();
      const logs: string[] = [];
      let loaderRestored = false;
      const p: BackupPlan = {
        ...plan,
        compareBoot: () => ({ status: 'mismatch', diffs: ['kernel'], summary: 'different kernel' }),
      };
      const err = await restoreFromBackup(
        p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined,
        async () => { loaderRestored = true; }, undefined, undefined,
        { isInterrupted: async () => true },
      ).catch((e) => e) as BootMismatchError;
      expect(err).toBeInstanceOf(BootMismatchError);
      expect(err.interrupted).toBe(true);
      expect(err.loaderKept).toBe(true);
      expect(loaderRestored).toBe(false);
      expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(true);
      expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(false);
    }

    // 2. Corrupt header id (half-written boot without a browser fingerprint)
    {
      const u = new FakeUboot();
      const logs: string[] = [];
      let loaderRestored = false;
      const p: BackupPlan = {
        ...plan,
        compareBoot: () => ({ status: 'mismatch', diffs: ['kernel'], summary: 'different kernel', corrupt: true }),
      };
      const err = await restoreFromBackup(
        p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined,
        async () => { loaderRestored = true; },
      ).catch((e) => e) as BootMismatchError;
      expect(err).toBeInstanceOf(BootMismatchError);
      expect(err.corrupt).toBe(true);
      expect(err.interrupted).toBe(false);
      expect(err.loaderKept).toBe(true);
      expect(loaderRestored).toBe(false);
      expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(true);
      expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(false);
    }

    // 3. Panel arrived with Kiln's temporary loader (hadTemporaryLoader: true):
    //    - when boot is NOT positively whole -> keeps loader on mismatch, BackupRefused, WipeRefused, and USB read error
    //    - when boot IS positively whole -> restores original loader and reboots!
    for (const kind of ['mismatch', 'refused', 'wipeRefused', 'readError'] as const) {
      const u = new FakeUboot([['boot', 0x4000], ['vbmeta', 0x4000], ['misc', 0x4000]]);
      const logs: string[] = [];
      let loaderRestored = false;
      const fb = new Fastboot(u);
      if (kind === 'readError') {
        fb.readPartition = async () => { throw new Error('transfer error: disconnected'); };
      }
      if (kind === 'wipeRefused') {
        u.data('misc').set(new TextEncoder().encode('bootonce-bootloader'), 0);
      }
      const p: BackupPlan = kind === 'mismatch'
        ? { ...plan, compareBoot: () => ({ status: 'mismatch', diffs: ['cmdline'], summary: 'different startup options' }), isWholeBoot: () => false }
        : kind === 'refused'
          ? { ...plan, checkUndo: async () => { throw new BackupRefused('wrong loader copy'); }, isWholeBoot: () => false }
          : kind === 'wipeRefused'
            ? { ...plan, isWholeBoot: () => false }
            : { ...plan, compareBoot: () => ({ status: 'match', stockAlready: false }) };
      const err = await restoreFromBackup(
        p, fb, backupFiles(), (l) => logs.push(l), undefined,
        async () => { loaderRestored = true; },
        kind === 'wipeRefused' ? 'misc' : undefined,
        undefined,
        { hadTemporaryLoader: true },
      ).catch((e) => e);
      if (kind === 'mismatch') {
        expect(err).toBeInstanceOf(BootMismatchError);
        expect((err as BootMismatchError).loaderKept).toBe(true);
      } else if (kind === 'refused') {
        expect(err).toBeInstanceOf(BackupRefused);
      } else if (kind === 'wipeRefused') {
        expect(err).toBeInstanceOf(WipeRefused);
      } else {
        expect(err).toBeInstanceOf(Error);
      }
      expect(loaderRestored).toBe(false);
      expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(true);
      expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(false);
    }

    // Whole boot + arrived with temporary loader -> restores original loader and reboots!
    for (const kind of ['mismatch', 'refused'] as const) {
      const u = new FakeUboot();
      const logs: string[] = [];
      let loaderRestored = false;
      const p: BackupPlan = kind === 'mismatch'
        ? { ...plan, compareBoot: () => ({ status: 'mismatch', diffs: ['cmdline'], summary: 'different startup options' }), isWholeBoot: () => true }
        : { ...plan, checkUndo: async () => { throw new BackupRefused('wrong loader copy'); }, isWholeBoot: () => true };
      const err = await restoreFromBackup(
        p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined,
        async () => { loaderRestored = true; }, undefined, undefined,
        { hadTemporaryLoader: true },
      ).catch((e) => e);
      expect(err).toBeInstanceOf(kind === 'mismatch' ? BootMismatchError : BackupRefused);
      if (err instanceof BootMismatchError) expect(err.loaderKept).toBe(false);
      expect(loaderRestored).toBe(true);
      expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(true);
      expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(false);
    }
  });

  it('InstallFlow.install applies the shared loader-recovery rule when arriving with temporary loader', async () => {
    const wholeBoot = new Uint8Array(0x8000);
    wholeBoot[1] = 0xaa;
    const tornBoot = new Uint8Array(0x8000);
    tornBoot[1] = 0xee;
    const isWholeBoot = (b: Uint8Array) => b[1] === 0xaa;

    // 1. Arrived with temporary loader + torn boot + early Install stop (storage full / isPatched / appDownload / layout):
    //    MUST keep temporary loader, log LOADER_KEPT, and report stop.loader = 'kept'!
    for (const failAt of ['layout', 'bootInspect', 'backupSave', 'appDownload'] as const) {
      const u = new FakeUboot([['boot', tornBoot.slice()], ['vbmeta', 0x4000]]);
      const logs: string[] = [];
      let loaderRestored = false;
      const stops: InstallStop[] = [];
      const flow = new InstallFlow(recipe({
        checkLayout: async () => { if (failAt === 'layout') throw new Error('layout mismatch'); return 'layout ok'; },
        backup: {
          ...plan,
          isWholeBoot,
          isPatched: async () => { if (failAt === 'bootInspect') throw new Error('bad ramdisk'); return false; },
        },
        restoreLoader: async () => { loaderRestored = true; },
      }), {
        asset: async () => new Uint8Array(0), hasAsset: async () => false,
        fetchAhead: failAt === 'appDownload' ? () => Promise.reject(new Error('HTTP 503')) : undefined,
        backups: {
          save: async () => { if (failAt === 'backupSave') throw new DOMException('Quota exceeded', 'QuotaExceededError'); },
          original: async () => undefined,
        },
        key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
        devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); }, knownAdb: async () => undefined, requestAdb: async () => { throw new Error('x'); } },
      }, { log: (l) => logs.push(l), progress: () => {}, partition: () => {}, ask: (_, action) => action() });

      await expect(flow.install(new Fastboot(u), { hadTemporaryLoader: true, onStop: (s) => stops.push(s) })).rejects.toThrow();
      expect(loaderRestored, failAt).toBe(false);
      expect(stops.at(-1)?.loader, failAt).toBe('kept');
      expect(logs.some((l) => l.includes(LOADER_KEPT)), failAt).toBe(true);
      expect(logs.some((l) => l.includes(LOADER_PUT_BACK)), failAt).toBe(false);
    }

    // 2. Arrived with temporary loader + WHOLE boot + early Install stop -> restores original loader!
    {
      const u = new FakeUboot([['boot', wholeBoot.slice()], ['vbmeta', 0x4000]]);
      const logs: string[] = [];
      let loaderRestored = false;
      const stops: InstallStop[] = [];
      const flow = new InstallFlow(recipe({
        backup: { ...plan, isWholeBoot },
        restoreLoader: async () => { loaderRestored = true; },
      }), {
        asset: async () => new Uint8Array(0), hasAsset: async () => false,
        backups: { save: async () => { throw new DOMException('Quota exceeded', 'QuotaExceededError'); }, original: async () => undefined },
        key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
        devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); }, knownAdb: async () => undefined, requestAdb: async () => { throw new Error('x'); } },
      }, { log: (l) => logs.push(l), progress: () => {}, partition: () => {}, ask: (_, action) => action() });

      await expect(flow.install(new Fastboot(u), { hadTemporaryLoader: true, onStop: (s) => stops.push(s) })).rejects.toThrow();
      expect(loaderRestored).toBe(true);
      expect(stops.at(-1)?.loader).toBe('restored');
      expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(true);
      expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(false);
    }

    // 3. No `isWholeBoot` verifier on the plan + arrived with temporary loader -> no proof, so BOTH Install and Undo keep the loader!
    {
      const u = new FakeUboot([['boot', wholeBoot.slice()], ['vbmeta', 0x4000]]);
      const logs: string[] = [];
      let loaderRestored = false;
      const stops: InstallStop[] = [];
      const flow = new InstallFlow(recipe({
        restoreLoader: async () => { loaderRestored = true; },
      }), {
        asset: async () => new Uint8Array(0), hasAsset: async () => false,
        backups: { save: async () => { throw new DOMException('Quota exceeded', 'QuotaExceededError'); }, original: async () => undefined },
        key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
        devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); }, knownAdb: async () => undefined, requestAdb: async () => { throw new Error('x'); } },
      }, { log: (l) => logs.push(l), progress: () => {}, partition: () => {}, ask: (_, action) => action() });

      await expect(flow.install(new Fastboot(u), { hadTemporaryLoader: true, onStop: (s) => stops.push(s) })).rejects.toThrow();
      expect(loaderRestored).toBe(false);
      expect(stops.at(-1)?.loader).toBe('kept');
      expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(true);
      expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(false);

      const undoLogs: string[] = [];
      let undoLoaderRestored = false;
      const undoPlan: BackupPlan = { ...plan, compareBoot: () => ({ status: 'mismatch', diffs: ['cmdline'], summary: 'different startup options' }) };
      const err = await restoreFromBackup(
        undoPlan, new Fastboot(new FakeUboot([['boot', wholeBoot.slice()], ['vbmeta', 0x4000]])), backupFiles(),
        (l) => undoLogs.push(l), undefined, async () => { undoLoaderRestored = true; }, undefined, undefined,
        { hadTemporaryLoader: true },
      ).catch((e) => e);
      expect(err).toBeInstanceOf(BootMismatchError);
      expect((err as BootMismatchError).loaderKept).toBe(true);
      expect(undoLoaderRestored).toBe(false);
      expect(undoLogs.some((l) => l.includes(LOADER_KEPT))).toBe(true);
      expect(undoLogs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(false);
    }

    // 4. Synchronous throw from `isWholeBoot` + arrived with temporary loader -> treated as no proof, keeps loader and preserves original error!
    {
      const syncThrow = (): boolean => { throw new Error('sync boom'); };
      const u = new FakeUboot([['boot', wholeBoot.slice()], ['vbmeta', 0x4000]]);
      const logs: string[] = [];
      let loaderRestored = false;
      const stops: InstallStop[] = [];
      const flow = new InstallFlow(recipe({
        backup: { ...plan, isWholeBoot: syncThrow },
        restoreLoader: async () => { loaderRestored = true; },
      }), {
        asset: async () => new Uint8Array(0), hasAsset: async () => false,
        backups: { save: async () => { throw new DOMException('Quota exceeded', 'QuotaExceededError'); }, original: async () => undefined },
        key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
        devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); }, knownAdb: async () => undefined, requestAdb: async () => { throw new Error('x'); } },
      }, { log: (l) => logs.push(l), progress: () => {}, partition: () => {}, ask: (_, action) => action() });

      await expect(flow.install(new Fastboot(u), { hadTemporaryLoader: true, onStop: (s) => stops.push(s) })).rejects.toThrow(/Quota exceeded/);
      expect(loaderRestored).toBe(false);
      expect(stops.at(-1)?.loader).toBe('kept');
      expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(true);

      const undoLogs: string[] = [];
      let undoRestored = false;
      const undoPlan: BackupPlan = {
        ...plan,
        compareBoot: () => ({ status: 'mismatch', diffs: ['cmdline'], summary: 'different startup options' }),
        isWholeBoot: syncThrow,
      };
      const err = await restoreFromBackup(
        undoPlan, new Fastboot(new FakeUboot([['boot', wholeBoot.slice()], ['vbmeta', 0x4000]])), backupFiles(),
        (l) => undoLogs.push(l), undefined, async () => { undoRestored = true; }, undefined, undefined,
        { hadTemporaryLoader: true },
      ).catch((e) => e);
      expect(err).toBeInstanceOf(BootMismatchError);
      expect((err as BootMismatchError).loaderKept).toBe(true);
      expect(undoRestored).toBe(false);
      expect(undoLogs.some((l) => l.includes(LOADER_KEPT))).toBe(true);
    }

    // 5. PendingReset with hadTemporaryLoader: true -> never restores loader, never logs PUT_BACK or KEPT, never restarts
    {
      const u = new FakeUboot([['boot', wholeBoot.slice()], ['vbmeta', 0x4000], ['misc', 0x4000]]);
      u.data('misc').set(wipeMessage(), 0);
      const logs: string[] = [];
      let loaderRestored = false;
      const stops: InstallStop[] = [];
      const flow = new InstallFlow(recipe({
        backup: { ...plan, isWholeBoot },
        restoreLoader: async () => { loaderRestored = true; },
      }), {
        asset: async () => new Uint8Array(0), hasAsset: async () => false,
        backups: { save: async () => {}, original: async () => undefined },
        key: { publicKey: 'QAAAA test' } as AdbKey, sleep: async () => {},
        devices: { knownFastboot: async () => undefined, requestFastboot: async () => { throw new Error('x'); }, knownAdb: async () => undefined, requestAdb: async () => { throw new Error('x'); } },
      }, { log: (l) => logs.push(l), progress: () => {}, partition: () => {}, ask: (_, action) => action() });

      await expect(flow.install(new Fastboot(u), { checkPendingReset: 'misc', hadTemporaryLoader: true, onStop: (s) => stops.push(s) })).rejects.toBeInstanceOf(PendingReset);
      expect(loaderRestored).toBe(false);
      expect(stops.at(-1)?.loader).toBeUndefined();
      expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(false);
      expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(false);
      expect(u.rebooted).toBe(false);
    }
  });

  it('bound bootOverride always re-reads installed boot and proceeds ONLY when both backupId and installedSha256 match', async () => {
    const u = new FakeUboot();
    const logs: string[] = [];
    let compareCalls = 0;
    const p: BackupPlan = {
      ...plan,
      compareBoot: () => { compareCalls++; return { status: 'mismatch', diffs: ['kernel'], summary: 'different kernel' }; },
    };
    const err = await restoreFromBackup(p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined, undefined, undefined, undefined, { backupId: 'b-1' })
      .catch((e) => e) as BootMismatchError;
    expect(err).toBeInstanceOf(BootMismatchError);

    // Wrong backupId -> STILL stops!
    await expect(restoreFromBackup(p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined, undefined, undefined, undefined, {
      backupId: 'b-2',
      bootOverride: { kind: 'mismatch', backupId: 'b-1', installedSha256: err.installedSha256 },
    })).rejects.toBeInstanceOf(BootMismatchError);
    expect(u.flashed).toEqual([]);

    // Wrong installedSha256 (a different panel plugged in!) -> STILL stops!
    await expect(restoreFromBackup(p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined, undefined, undefined, undefined, {
      backupId: 'b-1',
      bootOverride: { kind: 'mismatch', backupId: 'b-1', installedSha256: 'ff'.repeat(32) },
    })).rejects.toBeInstanceOf(BootMismatchError);
    expect(u.flashed).toEqual([]);

    // Exact backupId AND installedSha256 -> re-reads boot and proceeds!
    const beforeCalls = compareCalls;
    await restoreFromBackup(p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined, undefined, undefined, undefined, {
      backupId: 'b-1',
      bootOverride: { kind: 'mismatch', backupId: 'b-1', installedSha256: err.installedSha256 },
    });
    expect(compareCalls).toBe(beforeCalls + 1);
    expect(u.flashed).toEqual(['boot', 'vbmeta']);
    expect(logs.some((l) => l.includes('despite boot mismatch'))).toBe(true);
  });

  it('retries USB read error once, then throws connection error with loader put-back if second read fails', async () => {
    const u = new FakeUboot();
    const fb = new Fastboot(u);
    const origRead = fb.readPartition.bind(fb);
    let bootReads = 0;
    let compared = false;
    fb.readPartition = async (part, on) => {
      if (!compared && part === 'boot') {
        bootReads++;
        if (bootReads === 1) throw new Error('transfer error');
      }
      return origRead(part, on);
    };
    const p: BackupPlan = { ...plan, compareBoot: () => { compared = true; return { status: 'match', stockAlready: false }; } };
    await restoreFromBackup(p, fb, backupFiles(), () => {});
    expect(bootReads).toBe(2);
    expect(u.flashed).toEqual(['boot', 'vbmeta']);

    const u2 = new FakeUboot();
    const fb2 = new Fastboot(u2);
    let failAttempts = 0;
    fb2.readPartition = async () => { failAttempts++; throw new Error('transfer error: disconnected'); };
    const logs: string[] = [];
    let loaderRestored = false;
    await expect(restoreFromBackup(p, fb2, backupFiles(), (l) => logs.push(l), undefined, async () => { loaderRestored = true; }))
      .rejects.toThrow(/transfer error/);
    expect(failAttempts).toBe(2);
    expect(u2.flashed).toEqual([]);
    expect(loaderRestored).toBe(true);
    expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(true);
  });

  it('throws BootUnreadableError on unreadable boot while keeping recovery loader open, and proceeds only with matching bound override', async () => {
    const u = new FakeUboot();
    const logs: string[] = [];
    let loaderRestored = false;
    const p: BackupPlan = {
      ...plan,
      compareBoot: () => ({ status: 'unreadable', reason: 'missing ANDROID! header' }),
    };
    const err = await restoreFromBackup(p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined, async () => { loaderRestored = true; }, undefined, undefined, { backupId: 'b-1' })
      .catch((e) => e) as BootUnreadableError;
    expect(err).toBeInstanceOf(BootUnreadableError);
    expect(err.installedSha256).toMatch(/^[0-9a-f]{64}$/);
    expect(err.loaderKept).toBe(true);
    expect(u.flashed).toEqual([]);
    expect(loaderRestored).toBe(false);
    expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(true);
    expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(false);

    await expect(restoreFromBackup(p, new Fastboot(u), backupFiles(), () => {}, undefined, undefined, undefined, undefined, {
      backupId: 'b-1',
      bootOverride: { kind: 'unreadable', backupId: 'b-1', installedSha256: 'aa'.repeat(32) },
    })).rejects.toBeInstanceOf(BootUnreadableError);

    await restoreFromBackup(p, new Fastboot(u), backupFiles(), (l) => logs.push(l), undefined, undefined, undefined, undefined, {
      backupId: 'b-1',
      bootOverride: { kind: 'unreadable', backupId: 'b-1', installedSha256: err.installedSha256 },
    });
    expect(u.flashed).toEqual(['boot', 'vbmeta']);
  });

  it('pending reset check runs before boot comparison and wins even when boot mismatches or override is confirmed', async () => {
    const u = new FakeUboot([['boot', 0x4000], ['vbmeta', 0x4000], ['misc', 0x4000]]);
    u.data('misc').set(wipeMessage(), 0);
    let compared = false;
    let loaderRestored = false;
    const p: BackupPlan = {
      ...plan,
      compareBoot: () => {
        compared = true;
        return { status: 'mismatch', diffs: ['kernel'], summary: 'different kernel' };
      },
    };
    const logs: string[] = [];
    const err = await restoreFromBackup(
      p,
      new Fastboot(u),
      backupFiles(),
      (l) => logs.push(l),
      undefined,
      async () => { loaderRestored = true; },
      undefined,
      'misc',
      { backupId: 'b-1', hadTemporaryLoader: true, bootOverride: { kind: 'mismatch', backupId: 'b-1', installedSha256: '00'.repeat(32) } },
    ).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(PendingReset);
    expect(compared).toBe(false);
    expect(loaderRestored).toBe(false);
    expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(false);
    expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(false);
    expect(u.flashed).toEqual([]);
    expect(u.rebooted).toBe(false);
  });

  it('calls onBeforeWrite after checks pass and before first write, never stops if it throws, and tags interrupted errors via isInterrupted', async () => {
    const u = new FakeUboot([['boot', 0x4000], ['vbmeta', 0x4000]]);
    const events: string[] = [];
    const pMatch: BackupPlan = {
      ...plan,
      compareBoot: () => { events.push('compare'); return { status: 'match', stockAlready: false }; },
    };
    const fb = new Fastboot(u);
    const origFlash = fb.flashVerified.bind(fb);
    fb.flashVerified = async (part, data, onProgress) => {
      events.push(`write:${part}`);
      return origFlash(part, data, onProgress);
    };
    const logs: string[] = [];
    await restoreFromBackup(pMatch, fb, backupFiles(), (l) => { logs.push(l); }, undefined, undefined, undefined, undefined, {
      onBeforeWrite: async () => { events.push('beforeWrite'); throw new Error('storage full'); },
    });
    expect(events).toEqual(['compare', 'beforeWrite', 'write:boot', 'write:vbmeta']);
    expect(logs.some((l) => l.includes('storage full'))).toBe(true);

    // Mismatch and unreadable both consult isInterrupted and set err.interrupted without calling onBeforeWrite
    for (const status of ['mismatch', 'unreadable'] as const) {
      let hookCalled = false;
      const pFail: BackupPlan = {
        ...plan,
        compareBoot: () => (status === 'mismatch'
          ? { status: 'mismatch', diffs: ['kernel'], summary: 'different kernel' }
          : { status: 'unreadable', reason: 'bad header' }),
      };
      const err = await restoreFromBackup(pFail, new Fastboot(u), backupFiles(), () => {}, undefined, undefined, undefined, undefined, {
        onBeforeWrite: async () => { hookCalled = true; },
        isInterrupted: async () => true,
      }).catch((e: unknown) => e);
      expect(hookCalled).toBe(false);
      expect(err).toBeInstanceOf(status === 'mismatch' ? BootMismatchError : BootUnreadableError);
      expect((err as BootMismatchError | BootUnreadableError).interrupted).toBe(true);
    }
  });

  it('requireInterrupted throws StaleInterruptedRecordError only on whole patched boot (!stockAlready && isPatched), and carries on for stock boot, trailing-byte stock boot, or throwing isPatched', async () => {
    const files = backupFiles();
    const backupBoot = files.get('boot')!;
    const patchedBoot = new Uint8Array(0x4000).fill(0xbb);
    const uPatched = new FakeUboot([['boot', patchedBoot.slice()], ['vbmeta', 0x4000]]);
    const pPatched: BackupPlan = {
      ...plan,
      compareBoot: () => ({ status: 'match', stockAlready: false }),
      isWholeBoot: async () => true,
      isPatched: async (b) => b.length === patchedBoot.length && b[0] === 0xbb,
    };
    const err = await restoreFromBackup(pPatched, new Fastboot(uPatched), files, () => {}, undefined, undefined, undefined, undefined, {
      requireInterrupted: true,
    }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(StaleInterruptedRecordError);
    expect(uPatched.flashed).toEqual([]);
    expect(uPatched.rebooted).toBe(true);

    // Finished stock boot with trailing leftover bytes from a larger patched boot: stockAlready is false,
    // yet isPatched is false -> carry on and write/verify every restore part instead of throwing stale.
    const stockWithTrailing = new Uint8Array(0x4000).fill(0xee);
    stockWithTrailing.set(backupBoot, 0);
    const uTrailing = new FakeUboot([['boot', stockWithTrailing], ['vbmeta', 0x4000]]);
    const pTrailing: BackupPlan = {
      ...plan,
      compareBoot: () => ({ status: 'match', stockAlready: false }),
      isWholeBoot: async () => true,
      isPatched: async () => false,
    };
    await restoreFromBackup(pTrailing, new Fastboot(uTrailing), files, () => {}, undefined, undefined, undefined, undefined, {
      requireInterrupted: true,
    });
    expect(uTrailing.flashed).toEqual(['boot', 'vbmeta']);
    expect(uTrailing.rebooted).toBe(true);

    // If isPatched throws on the installed boot (while returning false for the backup boot in checkRestorable),
    // carry on instead of throwing stale.
    const uThrowing = new FakeUboot([['boot', patchedBoot.slice()], ['vbmeta', 0x4000]]);
    const pThrowing: BackupPlan = {
      ...plan,
      compareBoot: () => ({ status: 'match', stockAlready: false }),
      isWholeBoot: async () => true,
      isPatched: async (b) => {
        if (b.length === patchedBoot.length && b[0] === 0xbb) throw new Error('corrupt ramdisk');
        return false;
      },
    };
    await restoreFromBackup(pThrowing, new Fastboot(uThrowing), files, () => {}, undefined, undefined, undefined, undefined, {
      requireInterrupted: true,
    });
    expect(uThrowing.flashed).toEqual(['boot', 'vbmeta']);
    expect(uThrowing.rebooted).toBe(true);

    // When boot already equals the backup (stockAlready: true) — e.g. cut during vbmeta/bootloader/Copy A or boot read-back —
    // carry on and write every restore part again, verified.
    const uStock = new FakeUboot([['boot', backupBoot.slice()], ['vbmeta', 0x4000]]);
    const pStock: BackupPlan = {
      ...plan,
      compareBoot: () => ({ status: 'match', stockAlready: true }),
      isWholeBoot: async () => true,
    };
    await restoreFromBackup(pStock, new Fastboot(uStock), files, () => {}, undefined, undefined, undefined, undefined, {
      requireInterrupted: true,
    });
    expect(uStock.flashed).toEqual(['boot', 'vbmeta']);
    expect(uStock.rebooted).toBe(true);
  });

  it('refuses an unparseable backup boot as BackupRefused and restores the loader when installed boot is whole', async () => {
    const files = backupFiles();
    const u = new FakeUboot([['boot', 0x4000], ['vbmeta', 0x4000]]);
    const logs: string[] = [];
    let loaderRestored = false;
    const pBadBackup: BackupPlan = {
      ...plan,
      compareBoot: () => ({ status: 'unreadable', which: 'backup', reason: 'backup boot: missing ANDROID! header' }),
      isWholeBoot: async () => true,
    };
    const err = await restoreFromBackup(
      pBadBackup,
      new Fastboot(u),
      files,
      (l) => { logs.push(l); },
      undefined,
      async () => { loaderRestored = true; },
      undefined,
      undefined,
      { hadTemporaryLoader: true },
    ).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(BackupRefused);
    expect(err).not.toBeInstanceOf(BootUnreadableError);
    expect(loaderRestored).toBe(true);
    expect(logs.some((l) => l.includes(LOADER_PUT_BACK))).toBe(true);
    expect(logs.some((l) => l.includes(LOADER_KEPT))).toBe(false);
    expect(u.flashed).toEqual([]);
  });
});
