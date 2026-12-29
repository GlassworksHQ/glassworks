// Undo's factory reset through misc (wipe.ts): the message's format, read first and written only over an empty one,
// the rest of the partition untouched, written after every restore part, and installer.json's wayBack checked.
import { describe, expect, it, vi } from 'vitest';
import { Fastboot } from '@glassworks/fastboot';
import { FakeUboot } from '@glassworks/fel/fakes';
import { BCB_BYTES, InstallFlow, PendingReset, WipeFailed, WipeRefused, checkWipe, frameWayBack, frameWords, queueWipe, restoreFromBackup, wipeMessage, type BackupPlan, type Recipe } from '../src';

const plan: BackupPlan = {
  parts: ['boot', 'vbmeta'], restore: ['boot', 'vbmeta'],
  idPrefix: 'test-backup', db: 'test-backups', isPatched: async (boot) => boot[0] === 0xee,
};
const text = (b: Uint8Array) => new TextDecoder().decode(b.subarray(0, b.indexOf(0) < 0 ? b.length : b.indexOf(0)));

/** A made-up panel with a misc whose message is `head` (empty by default) and whose rest is the fake's pattern. */
function panel(head: Uint8Array = new Uint8Array(BCB_BYTES)) {
  const u = new FakeUboot([['boot', 0x8000], ['vbmeta', 0x10000], ['misc', 0x10000], ['super', 0x40000]]);
  u.data('misc').set(head, 0);
  return { u, fb: new Fastboot(u), before: u.data('misc').slice() };
}
const files = () => new Map([['boot', new Uint8Array(0x8000)], ['vbmeta', new Uint8Array(0x10000)]]);

describe('the wipe request', () => {
  it('is AOSP\'s bootloader_message: boot-recovery, then recovery --wipe_data', () => {
    const m = wipeMessage();
    expect(m.length).toBe(2048);
    expect(text(m.subarray(0, 32))).toBe('boot-recovery');
    expect(m.subarray(32, 64).every((b) => b === 0)).toBe(true); // status
    expect(text(m.subarray(64, 64 + 768))).toBe('recovery\n--wipe_data\n');
    expect(m.subarray(64 + 768).every((b) => b === 0)).toBe(true); // stage and reserved
  });

  it('goes over an empty message, leaves the rest of misc as it was, and is read back (fastboot)', async () => {
    const { u, fb, before } = panel();
    const logs: string[] = [];
    await queueWipe(fb, 'misc', await checkWipe(fb, 'misc'), (l) => logs.push(l));
    const after = u.data('misc');
    expect(after.subarray(0, BCB_BYTES)).toEqual(wipeMessage());
    expect(after.subarray(BCB_BYTES)).toEqual(before.subarray(BCB_BYTES));
    expect(u.flashed).toEqual(['misc']);
    expect(logs).toEqual(['misc: factory reset requested for the next start (recovery --wipe_data), written and read back']);
  });

  it('a run that stopped after it: the same request again writes nothing', async () => {
    const { u, fb } = panel(wipeMessage());
    const logs: string[] = [];
    await queueWipe(fb, 'misc', await checkWipe(fb, 'misc'), (l) => logs.push(l));
    expect(u.flashed).toEqual([]);
    expect(logs).toEqual(['misc: factory reset already requested for the next start']);
  });

  it('refuses another message, naming its command, and writes nothing', async () => {
    const other = new Uint8Array(BCB_BYTES);
    other.set(new TextEncoder().encode('boot-recovery'));
    other.set(new TextEncoder().encode('recovery\n--update_package=/cache/x.zip\n'), 64);
    const { u, fb } = panel(other);
    await expect(checkWipe(fb, 'misc')).rejects.toThrow('The panel already has a pending recovery command ("boot-recovery"), so Kiln stopped before scheduling a factory reset. Nothing was changed.');
    expect(u.flashed).toEqual([]);
  });
});

describe('when the request doesn\'t take', () => {
  /** misc's first write fails its read-back; `putBack`: whether writing misc back as it was works */
  function failing(putBack: boolean) {
    const p = panel();
    const real = p.fb.flashVerified.bind(p.fb);
    let n = 0;
    vi.spyOn(p.fb, 'flashVerified').mockImplementation(async (part, data, on) => {
      if (part === 'misc' && (n++ === 0 || !putBack)) throw new Error('misc: read-back does not match what was written');
      return real(part, data, on);
    });
    return p;
  }

  it('a refusal is a WipeRefused, for the failure screen', async () => {
    const other = new Uint8Array(BCB_BYTES);
    other.set(new TextEncoder().encode('bootonce-bootloader'));
    await expect(checkWipe(panel(other).fb, 'misc')).rejects.toBeInstanceOf(WipeRefused);
    const small = new FakeUboot([['misc', 1024]]);
    await expect(checkWipe(new Fastboot(small), 'misc')).rejects.toBeInstanceOf(WipeRefused);
  });

  it('puts misc back as it was, and says the request failed', async () => {
    const { u, fb, before } = failing(true);
    const logs: string[] = [];
    await expect(queueWipe(fb, 'misc', await checkWipe(fb, 'misc'), (l) => logs.push(l))).rejects.toThrow(/^misc: read-back does not match/);
    expect(u.data('misc')).toEqual(before);
    expect(logs).toEqual(['misc: the request didn\'t read back; misc put back as it was and read back']);
  });

  it('says so when putting misc back didn\'t read back either', async () => {
    const { fb } = failing(false);
    const logs: string[] = [];
    await expect(queueWipe(fb, 'misc', await checkWipe(fb, 'misc'), (l) => logs.push(l))).rejects.toThrow('putting misc back as it was didn\'t read back either');
    expect(logs).toEqual(['misc: the request didn\'t read back, and putting misc back didn\'t either']);
  });

  it('after the restore: a WipeFailed that says the original software is back, and the panel restarts', async () => {
    const { u, fb } = failing(true);
    const err = await restoreFromBackup(plan, fb, files(), () => {}, undefined, undefined, 'misc').catch((e) => e);
    expect(err).toBeInstanceOf(WipeFailed);
    expect(err.message).toMatch(/^Your original software was restored, but Kiln couldn't schedule the factory reset \(misc: read-back/);
    expect(u.flashed.slice(0, 2)).toEqual(['boot', 'vbmeta']);
    expect(u.rebooted).toBe(true);
  });
});

describe('undo with the factory reset', () => {
  it('restores every part, then asks for the reset, then restarts', async () => {
    const { u, fb } = panel();
    await restoreFromBackup(plan, fb, files(), () => {}, undefined, undefined, 'misc');
    expect(u.flashed).toEqual(['boot', 'vbmeta', 'misc']);
    expect(u.data('misc').subarray(0, BCB_BYTES)).toEqual(wipeMessage());
    expect(u.rebooted).toBe(true);
  });

  it('checks misc with the backup: a refusal there writes nothing at all', async () => {
    const other = new Uint8Array(BCB_BYTES);
    other.set(new TextEncoder().encode('bootonce-bootloader'));
    const { u, fb } = panel(other);
    await expect(restoreFromBackup(plan, fb, files(), () => {}, undefined, undefined, 'misc')).rejects.toThrow(/already has a pending recovery command/);
    expect(u.flashed).toEqual([]);
    expect(u.rebooted).toBe(false);
  });

  it('without it, misc is never read or written', async () => {
    const { u, fb } = panel();
    await restoreFromBackup(plan, fb, files(), () => {});
    expect(u.flashed).toEqual(['boot', 'vbmeta']);
    expect(u.commands.some((c) => c.includes('misc'))).toBe(false);
  });
});

describe('waiting reset guard before Keep and Install (#5189)', () => {
  const installRecipe = (parts: readonly string[] = ['boot', 'vbmeta', 'misc']): Recipe<string, Record<string, never>, void> => ({
    fel: { checkChip: async () => 'ok', loader: [], boot: async () => {} },
    checkLayout: async () => 'ok',
    backup: { ...plan, parts },
    patching: 'patching',
    patchBoot: async ({ backup }) => {
      const boot = backup.get('boot');
      if (!boot) throw new Error('missing boot');
      const out = boot.slice();
      out[0] = 0xee;
      return out;
    },
    writesBeforeBoot: async () => [],
    setUp: async () => {},
  });

  function installFlow(u: FakeUboot, parts: readonly string[] = ['boot', 'vbmeta', 'misc'], restoreLoader?: () => Promise<void>) {
    const recipe = installRecipe(parts);
    if (restoreLoader) recipe.restoreLoader = restoreLoader;
    const fb = new Fastboot(u);
    const noop = () => {};
    const flow = new InstallFlow(recipe, {
      asset: async () => new Uint8Array(0),
      hasAsset: async () => false,
      backups: { save: async () => {}, original: async () => undefined },
      key: { publicKey: 'QAAAA test@example' } as never,
      devices: {
        knownFastboot: async () => fb,
        requestFastboot: async () => fb,
        knownAdb: async () => undefined,
        requestAdb: async () => { throw new Error('no adb'); },
      },
      sleep: async () => {},
    }, { progress: noop, partition: noop, log: noop, ask: async () => { throw new Error('no ask'); } });
    return { flow, fb };
  }

  it('interrupted factory reset -> Keep: stops before any write, never restarts, leaves misc unchanged, and never runs restoreLoader', async () => {
    const { u, fb } = panel(wipeMessage());
    const reboot = vi.spyOn(fb, 'reboot');
    const restoreLoader = vi.fn(async () => { await fb.reboot(); });
    const err = await restoreFromBackup(plan, fb, files(), () => {}, undefined, restoreLoader, undefined, 'misc').catch((e: unknown) => e);
    expect(err).toBeInstanceOf(PendingReset);
    expect((err as PendingReset).kind).toBe('own-wipe');
    expect((err as PendingReset).command).toBe('boot-recovery');
    expect(u.flashed).toEqual([]);
    expect(u.rebooted).toBe(false);
    expect(reboot).not.toHaveBeenCalled();
    expect(restoreLoader).not.toHaveBeenCalled();
    expect(u.data('misc').subarray(0, BCB_BYTES)).toEqual(wipeMessage());
  });

  it('interrupted factory reset -> Install: stops before any write, never restarts, leaves misc unchanged, and never runs restoreLoader', async () => {
    const { u } = panel(wipeMessage());
    const restoreLoader = vi.fn(async () => {});
    const { flow, fb } = installFlow(u, ['boot', 'vbmeta', 'misc'], restoreLoader);
    const reboot = vi.spyOn(fb, 'reboot');
    const err = await flow.install(fb, { checkPendingReset: 'misc' }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(PendingReset);
    expect((err as PendingReset).kind).toBe('own-wipe');
    expect(u.flashed).toEqual([]);
    expect(u.rebooted).toBe(false);
    expect(reboot).not.toHaveBeenCalled();
    expect(restoreLoader).not.toHaveBeenCalled();
    expect(u.data('misc').subarray(0, BCB_BYTES)).toEqual(wipeMessage());
  });

  it('interrupted factory reset -> Factory: still works and finishes cleanly', async () => {
    const { u, fb } = panel(wipeMessage());
    await restoreFromBackup(plan, fb, files(), () => {}, undefined, undefined, 'misc');
    expect(u.flashed).toEqual(['boot', 'vbmeta']);
    expect(u.data('misc').subarray(0, BCB_BYTES)).toEqual(wipeMessage());
    expect(u.rebooted).toBe(true);
  });

  it('unknown command in command field stops Keep and Install as other, sanitizing non-ASCII bytes', async () => {
    const other = new Uint8Array(BCB_BYTES);
    other.set(new TextEncoder().encode('bootonce-bootloader'));
    other[4] = 0x07;
    const { u, fb } = panel(other);
    const err = await restoreFromBackup(plan, fb, files(), () => {}, undefined, undefined, undefined, 'misc').catch((e: unknown) => e);
    expect(err).toBeInstanceOf(PendingReset);
    expect((err as PendingReset).kind).toBe('other');
    expect((err as PendingReset).command).toBe('boot?nce-bootloader');
    expect((err as PendingReset).message).toMatch(/waiting request/);
    expect((err as PendingReset).message).not.toMatch(/recovery command/);
    expect(u.flashed).toEqual([]);
    expect(u.rebooted).toBe(false);

    const { u: u2 } = panel(other);
    const { flow, fb: fb2 } = installFlow(u2, ['boot', 'vbmeta']);
    const err2 = await flow.install(fb2, { checkPendingReset: 'misc' }).catch((e: unknown) => e);
    expect(err2).toBeInstanceOf(PendingReset);
    expect((err2 as PendingReset).kind).toBe('other');
    expect(u2.flashed).toEqual([]);
    expect(u2.rebooted).toBe(false);
  });

  it('allows all-0x00, all-0xFF, and empty command with junk in status/recovery/stage/reserved', async () => {
    for (const head of [
      new Uint8Array(BCB_BYTES),
      new Uint8Array(BCB_BYTES).fill(0xff),
      (() => {
        const h = new Uint8Array(BCB_BYTES);
        h.fill(0x55, 32); // junk in status, recovery, stage, reserved; command[0..31] is all 0x00
        h.set(new TextEncoder().encode('recovery\n--wipe_data\n'), 64);
        return h;
      })(),
      (() => {
        const h = new Uint8Array(BCB_BYTES);
        h.fill(0xff, 0, 32); // erased flash in command; junk in other fields
        h.fill(0xaa, 32);
        return h;
      })(),
    ]) {
      const { u, fb } = panel(head);
      await restoreFromBackup(plan, fb, files(), () => {}, undefined, undefined, undefined, 'misc');
      expect(u.flashed).toEqual(['boot', 'vbmeta']);
      expect(u.rebooted).toBe(true);
    }
  });

  it('refuses misc too small and propagates unreadable misc as a normal error without writing or restarting', async () => {
    const small = new FakeUboot([['boot', 0x8000], ['vbmeta', 0x10000], ['misc', 1024]]);
    const fbSmall = new Fastboot(small);
    const smallErr = await restoreFromBackup(plan, fbSmall, files(), () => {}, undefined, undefined, undefined, 'misc').catch((e: unknown) => e);
    expect(smallErr).toBeInstanceOf(Error);
    expect(smallErr).not.toBeInstanceOf(PendingReset);
    expect((smallErr as Error).message).toMatch(/smaller than expected/);
    expect(small.flashed).toEqual([]);
    expect(small.rebooted).toBe(false);

    const { u, fb } = panel();
    const realRead = fb.readPartition.bind(fb);
    vi.spyOn(fb, 'readPartition').mockImplementation(async (part, on) => {
      if (part === 'misc') throw new Error('transferIn: the device was disconnected');
      return realRead(part, on);
    });
    await expect(restoreFromBackup(plan, fb, files(), () => {}, undefined, undefined, undefined, 'misc'))
      .rejects.toThrow(/device was disconnected/);
    expect(u.flashed).toEqual([]);
    expect(u.rebooted).toBe(false);
  });

  it('without checkPendingReset, Install never reads misc when it is not in backup.parts', async () => {
    const { u } = panel(wipeMessage());
    const { flow, fb } = installFlow(u, ['boot', 'vbmeta']);
    await flow.install(fb);
    expect(u.commands.some((c) => c.includes('misc'))).toBe(false);
    expect(u.rebooted).toBe(true);
  });
});

describe('installer.json wayBack', () => {
  it('takes the depths in order, and the wipe partition for factory', () => {
    expect(frameWayBack({ how: 'restore-backup', depths: ['keep', 'factory'], wipe: { part: 'misc', why: 'x' } }))
      .toEqual({ depths: ['keep', 'factory'], wipe: { part: 'misc' } });
    expect(frameWayBack({ how: 'restore-backup', depths: ['factory', 'keep'] })).toEqual({ depths: ['factory', 'keep'] });
  });

  it('refuses what undo couldn\'t run', () => {
    expect(() => frameWayBack({ how: 'restore-blocks', restore: 'x' })).toThrow('wayBack.how: restore-backup');
    expect(() => frameWayBack({ how: 'restore-backup', depths: [] })).toThrow('wayBack.depths');
    expect(() => frameWayBack({ how: 'restore-backup', depths: ['keep', 'keep'] })).toThrow('wayBack.depths');
    expect(() => frameWayBack({ how: 'restore-backup', depths: ['fresh'] })).toThrow('wayBack.depths');
    expect(() => frameWayBack({ how: 'restore-backup', depths: ['keep', 'factory'], wipe: {} })).toThrow('wayBack.wipe.part: missing');
    expect(() => frameWayBack({ how: 'restore-backup', depths: ['keep'], wipe: { part: 'misc' } })).toThrow('only the factory depth wipes');
  });

  it('frameWords accepts optional help.pendingReset and rejects empty string', () => {
    const base = {
      name: 'Panel', short: 'Panel', app: 'Glassworks', photoAlt: 'alt', felPick: 'pick',
      asks: {
        fastboot: { title: 't', body: 'b', pick: 'p' },
        adb: { title: 't', body: 'b', pick: 'p' },
        connect: { title: 't', body: 'b', pick: 'p' },
      },
      drivers: { win: 'w', linux: 'l' },
      help: { recovery: 'https://example.com/r', undo: 'https://example.com/u', undoCli: 'cmd', drivers: 'https://example.com/d', learn: 'https://example.com/l' },
      undo: {
        factory: { title: 'f', detail: 'd', restored: 'r' },
        keep: { title: 'k', detail: 'd', restored: 'r' },
        giveBack: { lede: 'l', giving: 'g', back: 'b', stillOn: 's' },
      },
      silent: { on: { word: 'On', tone: 'y', line: 'line' } },
    };
    expect(frameWords(base, ['on']).help.pendingReset).toBeUndefined();
    expect(frameWords({ ...base, help: { ...base.help, pendingReset: 'https://example.com/pr' } }, ['on']).help.pendingReset)
      .toBe('https://example.com/pr');
    expect(() => frameWords({ ...base, help: { ...base.help, pendingReset: '' } }, ['on'])).toThrow('help.pendingReset');
  });
});
