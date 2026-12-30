// Undo on a frame whose original system can't open our app storage (BackupPlan.erasesStorage), and the bootloader message
// Undo only reads (BackupPlan.bootMessage).
import { describe, expect, it } from 'vitest';
import { APP_STORAGE, StorageNotErased, readBootMessage, restoreFromBackup, wipeMessage, type BackupPlan, type InstallerLink } from '../src';

const base: BackupPlan = { parts: ['env', 'boot', 'misc'], restore: ['env', 'boot'], idPrefix: 't', db: 't', isPatched: async (b) => b[0] === 0xee };
const files = () => new Map([['env', new Uint8Array(8)], ['boot', new Uint8Array(8)]]);
function link(misc: Uint8Array | Error, erase?: () => Promise<void>) {
  const did: string[] = [];
  const fb: InstallerLink = {
    log: () => {}, getvar: async () => '', partitionSize: async () => 8,
    readPartition: async (p) => { did.push(`read ${p}`); if (misc instanceof Error) throw misc; return misc; },
    flashVerified: async (p) => { did.push(`write ${p}`); },
    reboot: async () => { did.push('restart'); },
    ...(erase ? { eraseStorage: async () => { did.push('erase'); await erase(); } } : {}),
  };
  return { fb, did };
}
const message = (command: string, recovery = '') => {
  const m = new Uint8Array(4096).fill(0x5a, 2048);
  m.set(new TextEncoder().encode(command), 0);
  m.set(new TextEncoder().encode(recovery), 64);
  return m;
};

describe('a plan that erases the app storage', () => {
  const plan: BackupPlan = { ...base, erasesStorage: true };
  it('erases after the checks and before the first write, and says so', async () => {
    const { fb, did } = link(new Uint8Array(4096), async () => {});
    const log: string[] = [];
    const parts: string[] = [];
    await restoreFromBackup({ ...plan, checkUndo: async () => { did.push('check'); } }, fb, files(), (l) => log.push(l), (p, phase) => parts.push(`${p} ${phase}`));
    expect(did).toEqual(['check', 'erase', 'write env', 'write boot', 'restart']);
    expect(parts).toEqual([`${APP_STORAGE} write`, `${APP_STORAGE} verify`]);
    expect(log[0]).toBe('app storage erased and read back');
  });

  it('stops there when the erase fails: nothing restored, no restart', async () => {
    const { fb, did } = link(new Uint8Array(4096), async () => { throw new StorageNotErased('no', true); });
    await expect(restoreFromBackup(plan, fb, files(), () => {})).rejects.toBeInstanceOf(StorageNotErased);
    expect(did).toEqual(['erase']);
  });

  it('refuses a link that can\'t erase before anything is written', async () => {
    const { fb, did } = link(new Uint8Array(4096));
    await expect(restoreFromBackup(plan, fb, files(), () => {})).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    expect(did).toEqual([]);
  });

  it('every other plan never erases, even over a link that could', async () => {
    const { fb, did } = link(new Uint8Array(4096), async () => {});
    expect(await restoreFromBackup(base, fb, files(), () => {})).toEqual({});
    expect(did).toEqual(['write env', 'write boot', 'restart']);
  });
});

describe('the bootloader message Undo reads', () => {
  const plan: BackupPlan = { ...base, bootMessage: 'misc' };
  it('is logged and returned, and undo goes on', async () => {
    const { fb, did } = link(message('boot-recovery', 'recovery\n--prompt_and_wipe_data\n--reason=x\n'));
    const log: string[] = [];
    expect(await restoreFromBackup(plan, fb, files(), (l) => log.push(l))).toEqual({ waiting: { command: 'boot-recovery', args: ['--prompt_and_wipe_data', '--reason=x'] } });
    expect(log[0]).toBe('misc: a request is waiting for the next start: boot-recovery --prompt_and_wipe_data --reason=x');
    expect(did).toEqual(['read misc', 'write env', 'write boot', 'restart']);
  });

  it('a failed read is logged and never stops undo', async () => {
    const { fb, did } = link(new Error('gone'));
    const log: string[] = [];
    expect(await restoreFromBackup(plan, fb, files(), (l) => log.push(l))).toEqual({});
    expect(log[0]).toBe('misc: couldn\'t read whether a request is waiting (gone)');
    expect(did.at(-1)).toBe('restart');
  });

  it.each<[string, Uint8Array, ReturnType<typeof readBootMessage>]>([
    ['empty', new Uint8Array(4096), undefined],
    ['unwritten flash', new Uint8Array(4096).fill(0xff), undefined],
    ['arguments left over without a command', message('', 'recovery\n--wipe_data\n'), undefined],
    ['our own reset', wipeMessage(), { command: 'boot-recovery', args: ['--wipe_data'] }],
    ['a command alone', message('bootonce-bootloader'), { command: 'bootonce-bootloader', args: [] }],
    ['no recovery line first', message('boot-recovery', '--wipe_data\n'), { command: 'boot-recovery', args: [] }],
    ['bytes that aren\'t text', message('boot-\u0001x', 'recovery\n--a\u0007b\n'), { command: 'boot-?x', args: ['--a?b'] }],
  ])('%s', (_what, data, want) => { expect(readBootMessage(data)).toEqual(want); });

  it('a partition too small for one is an error', () => { expect(() => readBootMessage(new Uint8Array(1024))).toThrow('1024 bytes'); });
});
