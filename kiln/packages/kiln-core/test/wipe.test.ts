// Undo's factory reset through misc (wipe.ts): the message's format, read first and written only over an empty one,
// the rest of the partition untouched, written after every restore part, and installer.json's wayBack checked.
import { describe, expect, it, vi } from 'vitest';
import { Fastboot } from '@glassworks/fastboot';
import { FakeUboot } from '@glassworks/fel/fakes';
import { BCB_BYTES, WipeFailed, WipeRefused, checkWipe, frameWayBack, queueWipe, restoreFromBackup, wipeMessage, type BackupPlan } from '../src';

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
});
