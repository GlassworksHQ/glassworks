// Every read of an install and an Undo, its answer lost, one at a time: nothing waits for ever, and nothing that changes the
// device rests on an answer Kiln never got.
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { GENERIC, LEGACY, installGeneric, isRead, undoGeneric } from '../src';
import { FakeAndroid, fakeGenericApk, loseEach } from './fakes';

beforeEach(() => { vi.useFakeTimers(); });
afterEach(() => { vi.useRealTimers(); });
const advance = (ms: number) => vi.advanceTimersByTimeAsync(ms);
const writes = (cmds: string[]) => cmds.filter((c) => !isRead(c));

const UNCHECKED = /^Check the cable, then run Undo again\..*so Kiln couldn't check what's left to undo\. Nothing was removed this time\.$/;
it('Undo of a device without Glassworks, or a second Undo, never says that it is still installed', async () => {
  const lost = await loseEach(() => new FakeAndroid(), (p) => undoGeneric(p, { moreToRestore: true }), (c) => c.startsWith('dumpsys package ') || c.startsWith('pm path '), advance);
  expect(lost.length).toBeGreaterThan(2);
  for (const x of lost) expect(x.error?.message, x.cmd).toMatch(UNCHECKED);
});

it('Undo: a lost read before the app is removed stops it, one after it is only reported', async () => {
  const lost = await loseEach(() => new FakeAndroid({ installed: 700 }), (p) => undoGeneric(p), isRead, advance);
  expect(lost.length).toBeGreaterThan(5);
  for (const x of lost) {
    const removed = x.before.some((c) => c.startsWith('pm uninstall'));
    expect(writes(x.after), x.cmd).toEqual([]);
    // it says so only once it has read that the app is there
    if (!removed) expect(x.error?.message, x.cmd).toMatch(x.before.includes(`dumpsys package ${GENERIC.package}`) ? /^Check the cable, then run Undo again\..*so Glassworks is still installed\.$/ : UNCHECKED);
    else expect(x.value, x.cmd).toMatchObject({ removed: [expect.anything()], left: [expect.objectContaining({ why: 'unknown' })] });
  }
});

it.each(['ended', 'ended before'] as const)('Undo: a stream that closes without an exit code (%s) is never an answer', async (cut) => {
  const lost = await loseEach(() => new FakeAndroid({ installed: 700 }), (p) => { log.length = 0; return undoGeneric(p, { onStep: (_, d) => { if (d) log.push(d); } }).finally(() => { logs.push([...log]); }); }, () => true, advance, cut);
  const at = (r: RegExp) => { const i = lost.findIndex((x) => r.test(x.cmd)); return { ...lost[i]!, log: logs[i + 1]! }; };
  // the app may still be the admin: nothing is removed on that
  const admin = at(/^dumpsys device_policy$/);
  expect(admin.after).toEqual([]);
  expect(admin.log).not.toContain('device admin removed');
  expect(admin.error?.message).toMatch(/^Check the cable, then run Undo again\..*so Glassworks is still installed\.$/);
  // and it may be gone by now, or not
  const gone = at(/^pm uninstall /);
  expect(gone.after).toEqual([]);
  expect(gone.error?.message).toMatch(/^Check the cable, then run Undo again\. The connection ended while Glassworks was being removed, so Kiln couldn't tell whether it's gone\.$/);
});
const log: string[] = [], logs: string[][] = [];

it('Undo with settings to restore says that the app is gone and to finish', async () => {
  const lost = await loseEach(() => new FakeAndroid({ installed: 700 }), (p) => undoGeneric(p, { moreToRestore: true }), (c) => c === `dumpsys package ${LEGACY.package}`, advance);
  expect(lost.at(-1)?.error?.message).toMatch(/^Check the cable, then run Undo again to finish\. Glassworks was removed/);
});

it.each([['Android 14', {}, fakeGenericApk()], ['Android 6, with its chooser', { sdk: 23, release: '6.0.1' }, fakeGenericApk({ app: LEGACY })]])('install, %s: stops, or goes on where nothing depends on the answer', async (_, o, apk) => {
  const lost = await loseEach(() => new FakeAndroid(o), (p) => installGeneric(p, { apk, handoff: false }), isRead, advance);
  expect(lost.length).toBeGreaterThan(8);
  for (const x of lost) {
    const goesOn = /REQUEST_INSTALL_PACKAGES|get-current-user|lock_settings/.test(x.cmd) || (x.cmd === 'getprop ro.build.version.sdk' && x.before.includes('dumpsys lock_settings')) // the background compile
      || (x.cmd === 'dumpsys package preferred-activities' && x.before.some((c) => c.startsWith('am start -a '))); // the person may still be at the chooser
    if (goesOn) { expect(x.error, x.cmd).toBeUndefined(); expect(x.value, x.cmd).toBeDefined(); continue; }
    expect(x.error?.message, x.cmd).toMatch(/^Check the cable, then try again\./);
    expect(x.after, x.cmd).toEqual([]);
  }
});

it.each([`dumpsys package ${GENERIC.package}`, `appops get ${GENERIC.package} SYSTEM_ALERT_WINDOW`, 'dumpsys device_policy'])('install: what Android allows can\'t be read (%s has no exit code): it stops, and calls nothing refused', async (cmd) => {
  const p = new FakeAndroid(), run = p.run.bind(p), said: string[] = [], phases: string[] = [];
  let at = -1;
  p.run = async (c) => {
    if (at < 0 && c === cmd && p.cmds.some((x) => x.startsWith('dpm set-active-admin'))) { at = p.cmds.length; p.cmds.push(c); return { out: '', code: -1 }; }
    return run(c);
  };
  await expect(installGeneric(p, { apk: fakeGenericApk(), handoff: false, onStep: (s, d) => said.push(s, d ?? ''), onPhase: (x) => phases.push(x.step) }))
    .rejects.toThrow(/^Check the cable, then try again\. Glassworks is installed, but the connection ended before Kiln could read what Android allows it \(/);
  expect(p.cmds.slice(at + 1)).toEqual([]);
  expect(said.join('\n')).not.toMatch(/refused|still off/);
  expect(phases).not.toContain('granted');
});

it('a write is never cut off: the run waits for its answer, and sends nothing meanwhile', async () => {
  const undo = await loseEach(() => new FakeAndroid({ installed: 700 }), (p) => undoGeneric(p), (c) => !isRead(c), advance);
  const job = (c: string) => c.startsWith('nohup '); // the last command, and only for a faster start: its own test below
  const install = await loseEach(() => new FakeAndroid(), (p) => installGeneric(p, { apk: fakeGenericApk(), handoff: false }), (c) => !isRead(c) && !c.startsWith('push ') && !job(c), advance);
  expect(undo.length + install.length).toBeGreaterThan(8);
  for (const x of [...undo, ...install]) expect(x, x.cmd).toEqual({ cmd: x.cmd, before: x.before, after: [] });
});

it('the job for a faster start, which comes last, gets no answer or loses the cable: the install is a success without it', async () => {
  for (const cut of [undefined, new Error('the device was disconnected')]) {
    const [lost] = await loseEach(() => new FakeAndroid(), (p) => installGeneric(p, { apk: fakeGenericApk(), handoff: false }), (c) => c.startsWith('nohup '), advance, cut);
    expect(lost?.error).toBeUndefined();
    expect(lost?.value).toMatchObject({ updated: false });
    expect(lost?.value).not.toHaveProperty('fastStart');
    expect(lost?.after).toEqual([]);
  }
});
