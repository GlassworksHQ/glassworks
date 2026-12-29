// The rules InstallFlow keeps whatever the recipe does, with a made-up recipe on simulated fastboot.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Panel } from '@glassworks/adb';
import { webUsbDevices } from '../src/devices';
import type { AdbKey } from '@glassworks/adb';
import { Fastboot } from '@glassworks/fastboot';
import { FakeUboot } from '@glassworks/fel/fakes';
import { InstallFlow, restoreFromBackup, type BackupMeta, type BackupPlan, type FlowUi, type Recipe } from '../src';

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
  return { uboot, saved, install: () => flow.install(new Fastboot(uboot)) };
}

describe('InstallFlow keeps its rules whatever the recipe does', () => {
  it('writes the recipe\'s steps, then boot, once and last', async () => {
    const vbmeta = new Uint8Array(0x10000).fill(3);
    const t = run(recipe({ writesBeforeBoot: async () => [{ part: 'vbmeta', data: vbmeta, what: 'vbmeta' }] }));
    await t.install();
    expect(t.uboot.flashed).toEqual(['vbmeta', 'boot']);
    expect(t.uboot.data('boot')[0]).toBe(MARK);
    expect(t.uboot.rebooted).toBe(true);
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
    expect(t.uboot.flashed).toEqual([]);
    expect(t.uboot.rebooted).toBe(false);
  });

  it('refuses a recipe that writes boot before the last step, and writes nothing', async () => {
    const t = run(recipe({ writesBeforeBoot: async ({ backup }) => [{ part: 'boot', data: backup.get('boot')!, what: 'early boot' }] }));
    await expect(t.install()).rejects.toThrow('this recipe writes boot before the last step; boot is written once, last. Nothing was written.');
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

  it('asks the recipe whether boot is patched, for the backup and for undo', async () => {
    const t = run(recipe());
    expect((await t.install()).meta.bootWasPatched).toBe(false);
    const patched = new Uint8Array(4096); patched[0] = MARK;
    const u = new FakeUboot();
    await expect(restoreFromBackup(plan, new Fastboot(u), new Map([['boot', patched], ['vbmeta', new Uint8Array(4096)]]), () => {}))
      .rejects.toThrow('this backup was taken after an earlier install, so please choose the backup from your first install');
    expect(u.flashed).toEqual([]);
  });

  describe('a part the plan can tell is ours', () => {
    /** The made-up frame's vbmeta is ours when its first byte is 0xee. */
    const withOurs: BackupPlan = { ...plan, ours: { vbmeta: { what: 'verified-boot data', is: async (v) => v[0] === MARK } } };
    const ours = new Uint8Array(4096); ours[0] = MARK;

    it('undo refuses a backup whose part is ours, and writes nothing', async () => {
      const u = new FakeUboot();
      await expect(restoreFromBackup(withOurs, new Fastboot(u), new Map([['boot', new Uint8Array(4096)], ['vbmeta', ours]]), () => {}))
        .rejects.toThrow('this backup\'s verified-boot data is already modified, so please choose the backup from your first install');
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

describe('a WebUSB handoff', () => {
  afterEach(() => vi.restoreAllMocks());

  it('waits for a pick even when another fastboot is the only permitted device', async () => {
    const other = new Fastboot(new FakeUboot());
    const picked = new Fastboot(new FakeUboot());
    vi.spyOn(Fastboot, 'known').mockResolvedValue([{} as USBDevice]);
    const open = vi.spyOn(Fastboot, 'fromDevice').mockResolvedValue(other);
    vi.spyOn(Fastboot, 'request').mockResolvedValue(picked);
    const flow = new InstallFlow(recipe(), {
      asset: async () => new Uint8Array(), hasAsset: async () => false,
      backups: { save: async () => {}, original: async () => undefined },
      key: {} as AdbKey, devices: webUsbDevices(), sleep: () => new Promise((r) => setTimeout(r, 0)),
    }, { log: () => {}, progress: () => {}, partition: () => {}, ask: (_kind, pick) => pick() });
    expect(await flow.connectFastboot()).toBe(picked);
    expect(open).not.toHaveBeenCalled();
  });

  it('does not connect to a previously permitted Android before a pick', async () => {
    vi.spyOn(Panel, 'known').mockResolvedValue([{} as USBDevice]);
    const connect = vi.spyOn(Panel, 'connect').mockResolvedValue({} as Panel);
    expect(await webUsbDevices().knownAdb({} as AdbKey)).toBeUndefined();
    expect(connect).not.toHaveBeenCalled();
  });

  it('only reopens the selected Android in this session, and forgets it on a loader handoff', async () => {
    const key = {} as AdbKey;
    const selected = {} as USBDevice;
    const shell = {} as Panel;
    vi.spyOn(Panel, 'pick').mockResolvedValue(selected);
    const connect = vi.spyOn(Panel, 'connect').mockResolvedValue(shell);
    const installer = new Fastboot(new FakeUboot());
    const devices = webUsbDevices({
      requestLoader: async () => ({ log: () => {} }),
      knownInstaller: async () => undefined,
      requestInstaller: async () => installer,
    });
    await devices.requestAdb(key, { authMs: 2000 });
    expect(connect).toHaveBeenCalledWith(key, selected, { authMs: 2000, exactDevice: true });
    expect(await webUsbDevices().knownAdb(key)).toBeUndefined();
    expect(await devices.knownAdb(key)).toBe(shell);
    expect(connect).toHaveBeenLastCalledWith(key, selected, { authMs: 5000, exactDevice: true });
    connect.mockRejectedValueOnce(new Error('disconnected'));
    expect(await devices.knownAdb(key)).toBeUndefined();
    expect(await devices.requestFastboot()).toBe(installer);
    expect(await devices.knownAdb(key)).toBeUndefined();
    expect(connect).toHaveBeenCalledTimes(3);
  });

  it('drops a late automatic Android reconnect when the person has started another pick', async () => {
    const key = {} as AdbKey;
    const devices = webUsbDevices();
    const close = vi.fn(async () => {});
    vi.spyOn(Panel, 'pick').mockResolvedValueOnce({} as USBDevice).mockResolvedValueOnce({} as USBDevice);
    const connect = vi.spyOn(Panel, 'connect').mockResolvedValue({} as Panel);
    await devices.requestAdb(key);
    let finish!: (panel: Panel) => void;
    connect.mockReturnValueOnce(new Promise((resolve) => { finish = resolve; }));
    const pending = devices.knownAdb(key);
    await devices.requestAdb(key);
    finish({ close } as unknown as Panel);
    expect(await pending).toBeUndefined();
    expect(close).toHaveBeenCalledOnce();
  });

  it('retries the selected handle if Android refuses the key while booting', async () => {
    const key = {} as AdbKey;
    const devices = webUsbDevices();
    const device = {} as USBDevice;
    const shell = {} as Panel;
    const pick = vi.spyOn(Panel, 'pick').mockResolvedValue(device);
    const connect = vi.spyOn(Panel, 'connect').mockRejectedValueOnce(new Error('not ready')).mockResolvedValue(shell);
    await expect(devices.requestAdb(key)).rejects.toThrow('not ready');
    expect(await devices.knownAdb(key)).toBe(shell);
    expect(connect).toHaveBeenLastCalledWith(key, device, expect.objectContaining({ exactDevice: true }));
    expect(pick).toHaveBeenCalledOnce();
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
