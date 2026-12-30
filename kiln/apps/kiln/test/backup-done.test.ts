// @vitest-environment jsdom
// Done offers the backup a run in this tab made, from whichever session reaches Done: the one that
// installed, a new one (set-up entered again after leaving, S1's renew), or one after a reload. The
// backup is the person's only copy outside this browser.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { demoFrame as s1Demo } from './s1-frame';
import { demoSession } from '../src/wizard/demo';
import { registry } from '../src/wizard/registry';
import type { Session, SessionDeps } from '../src/wizard/session';

// bootpatch's wasm can't load under Node here; the demo's stock boot isn't patched
vi.mock('@glassworks/bootpatch', async (orig) => ({ ...(await orig<object>()), isMagiskPatched: async () => false }));
vi.spyOn(console, 'error').mockImplementation(() => {});
const sessions: Session[] = [];
afterEach(() => { registry.clear(); sessionStorage.clear(); for (const s of sessions.splice(0)) s.close(); });

const entry = (session: Session) => ({ base: '/aqara-s1-plus', name: 'Aqara S1 Plus', session });
const until = async (what: string, f: () => boolean) => {
  for (let i = 0; i < 2500 && !f(); i++) await new Promise((r) => setTimeout(r, 10));
  if (!f()) throw new Error(`timed out waiting for ${what}`);
};

/** The simulated install, through the real InstallFlow, up to the app's settings. Returns the backup's id. */
async function install(s: Session): Promise<string> {
  void s.click('connect', () => s.connectFel());
  await until('the fastboot ask', () => s.store.state.ask?.kind === 'fastboot');
  void s.asks.click();
  await until('the adb ask', () => s.store.state.ask?.kind === 'adb');
  void s.asks.click();
  await until('settings', () => s.store.state.screen === 'setup' && s.store.state.setup.phase === 'settings');
  return s.store.state.backup!.id;
}

const downloads = (s: Session) => {
  const got: string[] = [];
  (s as unknown as { d: { download: (name: string) => void } }).d.download = (name) => got.push(name);
  return got;
};

describe('Done\'s backup download', () => {
  it('exports the saved ZIP after a write fails without leaving the recovery screen', async () => {
    const session = demoSession(s1Demo, 'run');
    sessions.push(session);
    const deps = (session as unknown as { d: SessionDeps }).d;
    const device = await deps.devices.requestFastboot();
    vi.spyOn(device, 'flashVerified').mockRejectedValue(new Error('write failed'));
    deps.devices.requestFastboot = async () => device;
    const save = vi.fn();
    deps.download = save;
    void session.click('connect', () => session.connectFel());
    await until('the fastboot ask', () => session.store.state.ask?.kind === 'fastboot');
    await session.asks.click();
    await until('the failed write', () => session.store.state.screen === 'error');
    const { backup, failure } = session.store.state;
    if (!backup || !failure?.backup) throw new Error('Expected a saved backup for this failure');
    expect(failure.backup.name).toBe(`${backup.id}.zip`);
    await session.downloadBackup();
    expect(save).toHaveBeenCalledWith(failure.backup.name, expect.any(Blob));
    session.store.dispatch({ type: 'backup', backup: { ...backup, id: 'different-run' } });
    const files = vi.spyOn(deps.backups, 'files');
    await session.downloadBackup();
    expect(files).not.toHaveBeenCalled();
    expect(save).toHaveBeenCalledTimes(1);
    session.store.dispatch({ type: 'backup', backup });
    expect(session.store.state.screen).toBe('error');
    await session.route('undo');
    expect(session.store.state.screen).toBe('undo');
  }, 30_000);

  it('is offered by the session that installed', async () => {
    const one = demoSession(s1Demo, 'run');
    sessions.push(one);
    registry.set(entry(one));
    const id = await install(one);
    one.finish();
    expect(one.store.state.done!.backup!.name).toBe(`${id}.zip`);
    const got = downloads(one);
    await one.downloadBackup();
    expect(got).toEqual([`${id}.zip`]);
  }, 30_000);

  it('is offered after set-up in a new session, and after a reload', async () => {
    const one = demoSession(s1Demo, 'run');
    sessions.push(one);
    registry.set(entry(one));
    const id = await install(one);

    const two = demoSession(s1Demo, 'app'); // set-up entered again: S1's renew makes a new session
    sessions.push(two);
    registry.set(entry(two));
    const back = two.route('resume');
    await until('the question whether it is the same panel', () => !!two.store.state.samePanel);
    two.answerSamePanel('same');
    await back;
    two.finish();
    expect(two.store.state.done!.backup).toMatchObject({ name: `${id}.zip`, info: expect.stringMatching(/^9 files · /) });
    const got = downloads(two);
    await two.downloadBackup(); // its files come from this browser's store, not from session one
    expect(got).toEqual([`${id}.zip`]);

    vi.resetModules(); // a reload: new modules, the same tab's sessionStorage
    const again = await import('../src/wizard/registry');
    const demo = await import('../src/wizard/demo');
    const three = demo.demoSession(s1Demo, 'app');
    sessions.push(three);
    again.registry.set(entry(three));
    three.finish();
    expect(three.store.state.done!.backup!.name).toBe(`${id}.zip`);
    again.registry.clear();
  }, 30_000);

  it('is not offered when no run in this tab made a backup', () => {
    const s = demoSession(s1Demo, 'app');
    sessions.push(s);
    registry.set(entry(s));
    s.finish();
    expect(s.store.state.done!.backup).toBeUndefined();
  });

  it('a download that fails after leaving Done doesn\'t bring Done back', async () => {
    const s = demoSession(s1Demo, 'app');
    sessions.push(s);
    registry.set(entry(s));
    s.store.dispatch({ type: 'backup', backup: { id: 's1-backup-20261112-101500', created: '', bootWasPatched: false, files: [{ part: 'boot', size: 1, sha256: '' }] } });
    s.finish();
    let fail!: (e: Error) => void;
    (s as unknown as { d: { backups: { files: () => Promise<never> } } }).d.backups.files = () => new Promise((_, rej) => { fail = rej; });
    const going = s.downloadBackup();
    await s.openUndo(); // Undo, while this browser's store is still reading
    fail(new Error('The operation failed for reasons unrelated to the database itself.'));
    await going;
    expect(s.store.state.screen).toBe('undo');
  });

  it('a download that fails on Done says so there', async () => {
    const s = demoSession(s1Demo, 'app');
    sessions.push(s);
    registry.set(entry(s));
    s.store.dispatch({ type: 'backup', backup: { id: 's1-backup-20261112-101500', created: '', bootWasPatched: false, files: [{ part: 'boot', size: 1, sha256: '' }] } });
    s.finish();
    (s as unknown as { d: { backups: { files: () => Promise<never> } } }).d.backups.files = () => Promise.reject(new Error('quota'));
    await s.downloadBackup();
    expect(s.store.state.done!.backup!.error).toMatch(/Kiln couldn't read the backup saved in this browser \(quota\)/);
  });
});
