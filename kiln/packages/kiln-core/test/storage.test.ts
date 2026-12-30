// Undo on a frame whose original system can't open our app storage (BackupPlan.erasesStorage), and the bootloader message
// that stops it (BackupPlan.bootMessage).
import { describe, expect, it } from 'vitest';
import { APP_STORAGE, BackupRefused, PendingReset, SessionClosedError, StorageNotErased, fmtSize, readBootMessage, restoreFromBackup, wipeMessage, type BackupPlan, type InstallerLink, type PendingResetKind } from '../src';

const base: BackupPlan = { parts: ['env', 'boot', 'misc'], restore: ['env', 'boot'], idPrefix: 't', db: 't', isPatched: async (b) => b[0] === 0xee };
const files = () => new Map([['env', new Uint8Array(8)], ['boot', new Uint8Array(8)]]);
interface Storage { read?: () => Promise<Uint8Array>; erase?: () => Promise<void> }
const FULL = new Uint8Array(16).fill(7);
function link(misc: Uint8Array | Error, storage?: Storage) {
  const did: string[] = [];
  const fb: InstallerLink = {
    log: () => {}, getvar: async () => '', partitionSize: async () => 8,
    readPartition: async (p) => { did.push(`read ${p}`); if (misc instanceof Error) throw misc; return misc; },
    flashVerified: async (p) => { did.push(`write ${p}`); },
    reboot: async () => { did.push('restart'); },
    ...(storage ? {
      readStorage: async () => { did.push('read storage'); return storage.read ? storage.read() : FULL; },
      eraseStorage: async () => { did.push('erase'); await storage.erase?.(); },
      flushWrites: async () => { did.push('flush'); },
    } : {}),
  };
  const keep = async (d: Uint8Array) => { did.push(`keep ${d.length}`); };
  return { fb, did, keep };
}
const message = (command: string, recovery = '') => {
  const m = new Uint8Array(4096).fill(0x5a, 2048);
  m.set(new TextEncoder().encode(command), 0);
  m.set(new TextEncoder().encode(recovery), 64);
  return m;
};
const undo = (plan: BackupPlan, fb: InstallerLink, keep?: (d: Uint8Array) => Promise<void>, log: string[] = [], parts: string[] = []) =>
  restoreFromBackup(plan, fb, files(), (l) => log.push(l), (p, phase) => parts.push(`${p} ${phase}`), undefined, undefined, undefined, { keepStorage: keep });

describe('a plan that erases the app storage', () => {
  const plan: BackupPlan = { ...base, erasesStorage: true, bootMessage: 'misc' };
  it('checks, looks at misc, reads and keeps what it erases, erases, then writes and flushes each part', async () => {
    const { fb, did, keep } = link(new Uint8Array(4096), {});
    const log: string[] = [];
    const parts: string[] = [];
    await undo({ ...plan, checkUndo: async () => { did.push('check'); } }, fb, keep, log, parts);
    expect(did).toEqual(['check', 'read misc', 'read storage', 'keep 16', 'erase', 'write env', 'flush', 'write boot', 'flush', 'restart']);
    // the copy is a read of its own: a write is only reported once the erase begins
    expect(parts).toEqual([`${APP_STORAGE} read`, `${APP_STORAGE} write`, `${APP_STORAGE} verify`]);
    expect(log.slice(0, 2)).toEqual(['misc: no request is waiting', `app storage: the ${fmtSize(16)} to erase are kept in this browser`]);
  });

  it.each(['read', 'keep'] as const)('reports no write when it can\'t %s the copy', async (what) => {
    const { fb, keep } = link(new Uint8Array(4096), what === 'read' ? { read: async () => { throw new Error('cable'); } } : {});
    const parts: string[] = [];
    await undo(plan, fb, what === 'keep' ? async () => { throw new Error('QuotaExceededError'); } : keep, [], parts).catch(() => {});
    expect(parts).toEqual([`${APP_STORAGE} read`]);
  });

  it('what the connection itself logs is in undo\'s log', async () => {
    const { fb, keep } = link(new Uint8Array(4096), { erase: async () => { fb.log('flushed'); } });
    const log: string[] = [];
    await undo(plan, fb, keep, log);
    expect(log).toContain('flushed');
  });

  it('checks once, keeps and erases the storage, and only then says that the restore starts writing', async () => {
    const { fb, did, keep } = link(new Uint8Array(4096), {});
    await restoreFromBackup({ ...plan, checkUndo: async () => { did.push('check'); } }, fb, files(), () => {}, undefined, undefined, undefined, undefined,
      { keepStorage: keep, onWriteStart: () => { did.push('write start'); } });
    expect(did).toEqual(['check', 'read misc', 'read storage', 'keep 16', 'erase', 'write start', 'write env', 'flush', 'write boot', 'flush', 'restart']);
  });

  it.each(['checks', 'copy'] as const)('a page closed during the %s stops it with nothing erased', async (during) => {
    let closed = false;
    const { fb, did, keep } = link(new Uint8Array(4096), {});
    const run = restoreFromBackup({ ...plan, checkUndo: async () => { closed = during === 'checks'; } }, fb, files(), () => {}, undefined, undefined, undefined, undefined,
      { keepStorage: async (d) => { await keep(d); closed = true; }, shouldAbort: () => closed });
    await expect(run).rejects.toBeInstanceOf(SessionClosedError);
    expect(did).toEqual(during === 'checks' ? ['read misc'] : ['read misc', 'read storage', 'keep 16']);
  });

  it.each(['env', 'boot'])('a backup without %s is refused before anything is read, never skipped', async (part) => {
    const { fb, did, keep } = link(new Uint8Array(4096), {});
    const backup = files();
    backup.delete(part);
    const run = restoreFromBackup(plan, fb, backup, () => {}, undefined, undefined, undefined, undefined, { keepStorage: keep });
    await expect(run).rejects.toThrow(new BackupRefused(`this backup is missing ${part}`));
    expect(did).toEqual([]);
  });

  it('storage that is empty already has nothing to keep, and is erased all the same', async () => {
    const { fb, did, keep } = link(new Uint8Array(4096), { read: async () => new Uint8Array(16) });
    await undo(plan, fb, keep);
    expect(did.slice(0, 3)).toEqual(['read misc', 'read storage', 'erase']);
  });

  it.each<[string, Uint8Array, PendingResetKind]>([
    ['recovery', message('boot-recovery', 'recovery\n--prompt_and_wipe_data\n--reason=x\n'), 'clear-first'],
    ['our own reset', wipeMessage(), 'clear-first'],
    ['the bootloader', message('bootonce-bootloader'), 'ask-first'],
    ['fastbootd', message('boot-fastboot'), 'ask-first'],
    ['one that only starts like recovery', message('boot-recovery-x'), 'ask-first'],
  ])('a waiting request (%s) stops it before anything is read or erased, and names it', async (_what, misc, kind) => {
    const { fb, did, keep } = link(misc, {});
    const log: string[] = [];
    const err = await undo(plan, fb, keep, log).catch((e: unknown) => e);
    const m = readBootMessage(misc)!;
    expect(err).toBeInstanceOf(PendingReset);
    expect(err).toMatchObject({ kind, command: [m.command, ...m.args].join(' ') });
    expect(log).toContain(`misc: a request is waiting for the next start: ${[m.command, ...m.args].join(' ')}`);
    expect(did).toEqual(['read misc']);
  });

  it.each<[string, Uint8Array | Error]>([['a failed read', new Error('gone')], ['a partition too small', new Uint8Array(1024)]])('a misc that can\'t be read stops it too: %s', async (_what, misc) => {
    const { fb, did, keep } = link(misc, {});
    await expect(undo(plan, fb, keep)).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    expect(did).toEqual(['read misc']);
  });

  it.each(['read', 'keep'] as const)('stops with nothing erased when it can\'t %s what it would erase', async (what) => {
    const { fb, did, keep } = link(new Uint8Array(4096), what === 'read' ? { read: async () => { throw new Error('cable'); } } : {});
    const err = await undo(plan, fb, what === 'keep' ? async () => { throw new DOMException('', 'QuotaExceededError'); } : keep).catch((e: unknown) => e);
    // only a copy this browser couldn't save has a way on in the browser
    expect(err).toMatchObject({ name: 'StorageNotErased', started: false, why: what === 'keep' ? 'copy' : undefined });
    expect((err as Error).message).toContain(what === 'keep' ? 'QuotaExceededError' : 'cable');
    expect(did).not.toContain('erase');
  });

  it('logs what the frame reads from the same bytes as the request, and reads nothing more for it', async () => {
    const { fb, did, keep } = link(message(''), {});
    const log: string[] = [];
    await undo({ ...plan, bootMessageNote: (d) => `byte 2048 is ${d[2048]}` }, fb, keep, log);
    expect(log.slice(0, 2)).toEqual(['misc: byte 2048 is 90', 'misc: no request is waiting']);
    expect(did.filter((x) => x === 'read misc')).toHaveLength(1);
  });

  it('stops there when the erase fails: nothing restored, no restart', async () => {
    const { fb, did, keep } = link(new Uint8Array(4096), { erase: async () => { throw new StorageNotErased('no', true); } });
    await expect(undo(plan, fb, keep)).rejects.toMatchObject({ name: 'StorageNotErased', started: true });
    expect(did.at(-1)).toBe('erase');
  });

  it('refuses a link that can\'t erase, or nowhere to keep the copy, before anything is read', async () => {
    const a = link(new Uint8Array(4096));
    await expect(undo(plan, a.fb, a.keep)).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    const b = link(new Uint8Array(4096), {});
    await expect(undo(plan, b.fb)).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    expect([a.did, b.did]).toEqual([[], []]);
  });

  it('every other plan never reads, keeps or erases it, even over a link that could', async () => {
    const { fb, did, keep } = link(new Uint8Array(4096), {});
    await undo(base, fb, keep);
    expect(did.filter((x) => x !== 'flush')).toEqual(['write env', 'write boot', 'restart']);
  });
});

describe('the bootloader message', () => {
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
