// @vitest-environment jsdom
// Done's Optimized line (issue 4769) on the standard flow's session, which every install ends on: it follows the job, says
// what Android really prepared, and never gets in the way of an install that worked. What is read, and what counts as
// prepared, is app-adb's (its fast-start.test.ts); what the page says is done-installed.test.tsx's.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import type { FastStartJob } from '@glassworks/app-adb';
import { FakeMirror } from '@glassworks/lululemon-mirror-installer/fakes';

import { standardOfDevice } from '../src/standard/frame';
import { StandardSession } from '../src/standard/session';
import { withAppStreams } from '../src/wizard/demo';
import { registry } from '../src/wizard/registry';
import { mirrorFrame } from './mirror-frame';

afterEach(() => { registry.clear(); });

const standard = standardOfDevice(mirrorFrame);
const app = standard.appId, dir = '/data/app/~~a==/app-b==';

/** An Android 11 device with the app on it. `now`: what it answers from here on; `cmds`: what it was asked for this. */
function device(serial?: string) {
  const now = { running: false, compiled: 41_547_160, gone: false, pid: 77, stalls: undefined as RegExp | undefined };
  const cmds: string[] = [];
  const inner = withAppStreams(new FakeMirror({ kiosk: 'none' }), { online: true, radio: false });
  const own = (cmd: string): string | undefined => {
    if (cmd.startsWith('f=/proc/')) return `${now.running ? 'running' : 'none: cat: No such file or directory'}\n900.5 100.0\n`;
    if (cmd === `dumpsys package ${app.package}`) return 'primaryCpuAbi=arm64-v8a\nversionCode=7 minSdk=24\n';
    if (cmd === `pm path ${app.package}`) return `package:${dir}/base.apk\n`;
    if (cmd.includes('/base.apk 2>')) return '1000\n';
    if (cmd.includes('/base.odex 2>')) return `${now.compiled}\n`;
    if (cmd === 'dumpsys package dexopt') return `[${app.package}]\narm64: [status=speed-profile] [reason=unknown]\n`;
    if (cmd === 'logcat -d -s Kiln') return '';
    if (cmd === 'getprop ro.build.version.sdk') return '30\n';
    if (cmd.startsWith('nohup sh -c')) return `${++now.pid} 850.0\n`;
    return undefined;
  };
  const p: PanelShell = { ...inner, run: async (cmd, signal) => {
    if (now.gone) throw new Error('the device was disconnected');
    const out = own(cmd);
    if (out === undefined) return inner.run(cmd, signal);
    cmds.push(cmd);
    if (now.stalls?.test(cmd)) return new Promise<never>((_, no) => { signal?.addEventListener('abort', () => { no(signal.reason as Error); }); });
    return { out, code: 0 };
  } };
  return { p: serial ? Object.assign(p, { serial }) : p, now, cmds };
}
const job = (): FastStartJob => ({ app, sdk: 30, isa: 'arm64', at: Date.now(), pid: 77, uptime: 800, want: Promise.resolve({ bytes: 1000, code: 7, listed: 6_707_968 }) });

/** A session on Done, its install's job given. The clock of its waits is short, so a job can still run while a test looks. */
const session = (d: ReturnType<typeof device>, lid = 2) => new StandardSession({
  standard: { ...standard, steps: ['wifi'] }, devices: { knownAdb: async () => d.p, requestAdb: async () => d.p },
  loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, simulated: true,
  sleep: (ms) => new Promise((r) => { setTimeout(r, ms > 10_000 ? 1000 : ms === 8000 ? lid : 2); }),
});
async function done(d: ReturnType<typeof device>, fastStart: FastStartJob | null = job(), lid?: number) {
  const s = session(d, lid);
  await s.handOver(d.p, fastStart ? { fastStart } : {});
  s.finish();
  return s;
}
const start = (s: StandardSession) => s.store.state.done?.fastStart;
/** What only this check reads: other parts of Done ask the device too. */
const looks = (d: ReturnType<typeof device>) => d.cmds.filter((c) => /^(f=\/proc|stat )/.test(c)).length;
const jobs = (d: ReturnType<typeof device>) => d.cmds.filter((c) => c.startsWith('nohup')).length;

describe('Done looks at what Android prepared', () => {
  it('says that it is still preparing, then yes, and Done stays as it was', async () => {
    const d = device();
    d.now.running = true;
    const s = await done(d);
    expect(start(s)).toEqual({ state: 'checking' });
    const { fastStart: _, updates: __, updatesState: ___, managePage: ____, ...before } = s.store.state.done!;
    d.now.running = false;
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'yes' }); });
    expect(s.store.state).toMatchObject({ screen: 'done', done: before });
    expect(s.store.state.failure).toBeUndefined();
    expect(jobs(d)).toBe(0); // it only looked
  });

  it('the cable goes while it waits: it couldn\'t check, and nothing about the install says otherwise', async () => {
    const d = device();
    d.now.running = true;
    const s = await done(d);
    d.now.gone = true;
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'unknown' }); });
    expect(s.store.state.screen).toBe('done');
    expect(s.store.state.failure).toBeUndefined();
  });

  it('stops asking the device once the person leaves Done, and goes on with it on the next Done', async () => {
    const d = device();
    d.now.running = true;
    const s = await done(d);
    await vi.waitFor(() => { expect(looks(d)).toBeGreaterThan(1); });
    s.store.dispatch({ type: 'go', screen: 'setup' });
    await new Promise((r) => { setTimeout(r, 20); });
    const asked = looks(d);
    await new Promise((r) => { setTimeout(r, 40); });
    expect(looks(d)).toBe(asked);
    d.now.running = false;
    s.finish();
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'yes' }); });
    const seen = looks(d);
    s.finish(); // known by now: not read again
    expect(start(s)).toEqual({ state: 'yes' });
    await new Promise((r) => { setTimeout(r, 20); });
    expect(looks(d)).toBe(seen);
  });

  it('a session that closes stops asking too', async () => {
    const d = device();
    d.now.running = true;
    const s = await done(d);
    await vi.waitFor(() => { expect(looks(d)).toBeGreaterThan(1); });
    s.close();
    await new Promise((r) => { setTimeout(r, 20); });
    const asked = looks(d);
    await new Promise((r) => { setTimeout(r, 40); });
    expect(looks(d)).toBe(asked);
  });

  it('an install that started no job, as on Android 6, says nothing of it', async () => {
    const d = device();
    const s = await done(d, null);
    s.store.dispatch({ type: 'go', screen: 'setup' });
    s.finish();
    await new Promise((r) => { setTimeout(r, 10); });
    expect(start(s)).toBeUndefined();
    expect(looks(d)).toBe(0);
  });

  it('says nothing of it where Kiln can never tell, not even while the job runs, and Back from Done brings nothing back', async () => {
    for (const other of [{ sdk: 34 }, { sdk: 29 }, { isa: 'arm' as const }, { isa: undefined }]) {
      const d = device('one');
      d.now.running = true;
      const s = await done(d, { ...job(), ...other });
      expect(start(s), JSON.stringify(other)).toBeUndefined();
      expect(s.keptFastStart).toBeUndefined();
      d.now.running = false;
      await new Promise((r) => { setTimeout(r, 20); });
      expect(start(s), JSON.stringify(other)).toBeUndefined();
      expect(looks(d)).toBe(0);
    }
  });
});

describe('one more try', () => {
  it('starts the same job once, only from the click, and doesn\'t offer another', async () => {
    const d = device();
    d.now.compiled = 564_000;
    const s = await done(d);
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'no' }); });
    await new Promise((r) => { setTimeout(r, 30); });
    expect(jobs(d)).toBe(0); // never by itself
    d.now.running = true;
    await Promise.all([s.tryFastStart(), s.tryFastStart()]); // a double click
    expect(start(s)).toEqual({ state: 'checking', again: true });
    expect(jobs(d)).toBe(1);
    d.now.running = false;
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'no', again: true }); });
    await s.tryFastStart();
    expect(jobs(d)).toBe(1);
  });

  it('that works says yes; with the cable out it couldn\'t check, and starts nothing', async () => {
    for (const gone of [false, true]) {
      const d = device();
      d.now.compiled = 564_000;
      const s = await done(d);
      await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'no' }); });
      d.now.gone = gone;
      d.now.compiled = 41_547_160;
      await s.tryFastStart();
      await vi.waitFor(() => { expect(start(s)).toEqual({ state: gone ? 'unknown' : 'yes', again: true }); });
      expect(jobs(d)).toBe(gone ? 0 : 1);
      expect(s.store.state.screen).toBe('done');
    }
  });

  it.each([['getprop', /^getprop/], ['nohup', /^nohup/]])('a device that stalls at %s keeps no other button from working, Undo least of all, and the try ends', async (at, stalls) => {
    const d = device();
    d.now.compiled = 564_000;
    const s = await done(d, job(), 200);
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'no' }); });
    d.now.stalls = stalls;
    const tried = s.tryFastStart();
    await vi.waitFor(() => { expect(d.cmds.some((c) => c.startsWith(at))).toBe(true); });
    const undo = vi.fn();
    await s.click('undo', undo);
    expect(undo).toHaveBeenCalledTimes(1);
    expect(s.store.state.busy).toBeUndefined();
    await tried;
    expect(start(s)).toEqual({ state: 'unknown', again: true });
  });

  it('starts nothing once the person has left Done, and is still there when they come back', async () => {
    const d = device();
    d.now.compiled = 564_000;
    const s = await done(d, job(), 20);
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'no' }); });
    d.now.stalls = /^getprop/;
    const tried = s.tryFastStart();
    s.store.dispatch({ type: 'go', screen: 'undo', flow: 'undo' });
    await tried;
    expect(jobs(d)).toBe(0);
    s.store.dispatch({ type: 'go', screen: 'setup', flow: 'install' });
    s.finish();
    expect(start(s)).toEqual({ state: 'no' });
  });

  it('that may have started before the person left isn\'t offered again', async () => {
    const d = device();
    d.now.compiled = 564_000;
    const s = await done(d, job(), 50);
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'no' }); });
    d.now.stalls = /^nohup/;
    const tried = s.tryFastStart();
    await vi.waitFor(() => { expect(jobs(d)).toBe(1); });
    s.store.dispatch({ type: 'go', screen: 'setup' });
    await tried;
    s.finish();
    expect(start(s)).toEqual({ state: 'unknown', again: true });
    await s.tryFastStart();
    expect(jobs(d)).toBe(1);
  });

  it('isn\'t there for any other answer', async () => {
    const d = device();
    const s = await done(d);
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'yes' }); });
    await s.tryFastStart();
    expect(jobs(d)).toBe(0);
  });
});

describe('Back from Done, which starts a new session', () => {
  const BASE = '/a-frame';
  const entry = (s: StandardSession) => ({ base: BASE, name: 'A frame', session: s, standard: true });
  /** Done with `d`, then a new session that finds `next` on the cable and goes to Done. */
  async function back(d: ReturnType<typeof device>, next: ReturnType<typeof device>) {
    const first = await done(d);
    registry.set(entry(first));
    await vi.waitFor(() => { expect(start(first)).toBeDefined(); });
    if (!d.now.running) await vi.waitFor(() => { expect(start(first)?.state).not.toBe('checking'); });
    const s = session(next);
    registry.set(entry(s));
    expect(await s.connectPanel()).toBe(true);
    s.finish();
    return s;
  }
  const same = () => { const d = device('one'); return [d, d] as const; };

  it('goes on with the job for the same device: its answer, or the wait for it', async () => {
    const [d, again] = same();
    const s = await back(d, again);
    expect(start(s)).toEqual({ state: 'yes' });
    registry.clear();
    const [e, still] = same();
    e.now.running = true;
    const w = await back(e, still);
    expect(start(w)).toEqual({ state: 'checking' });
    e.now.running = false;
    await vi.waitFor(() => { expect(start(w)).toEqual({ state: 'yes' }); });
    expect(jobs(e)).toBe(0);
  });

  it.each([['getprop', 0], ['nohup', 1]] as const)('while the one more try is at %s: another is offered only if that one can\'t have started', async (at, sent) => {
    const d = device('one');
    d.now.compiled = 564_000;
    const first = await done(d, job(), 200);
    registry.set(entry(first));
    await vi.waitFor(() => { expect(start(first)).toEqual({ state: 'no' }); });
    d.now.stalls = sent ? /^nohup/ : /^getprop/;
    const tried = first.tryFastStart();
    await vi.waitFor(() => { expect(d.cmds.some((c) => c.startsWith(at))).toBe(true); });
    const s = session(d);
    registry.set(entry(s));
    await tried;
    d.now.stalls = undefined;
    expect(await s.connectPanel()).toBe(true);
    s.finish();
    expect(start(s)).toEqual(sent ? { state: 'unknown', again: true } : { state: 'no' });
    await s.tryFastStart();
    expect(jobs(d)).toBe(1);
  });

  it('says nothing of it on another device, or on one that can\'t be told apart', async () => {
    for (const [one, two] of [['one', 'two'], ['one', undefined], [undefined, 'two'], [undefined, undefined]]) {
      const s = await back(device(one), device(two));
      expect(start(s), `${one} then ${two}`).toBeUndefined();
      registry.clear();
    }
  });

  it('keeps no serial anywhere but in memory, and nothing at all for another panel', async () => {
    const d = device('serial-of-one');
    const first = await done(d);
    registry.set(entry(first));
    await vi.waitFor(() => { expect(start(first)).toEqual({ state: 'yes' }); });
    registry.set(entry(session(d)));
    expect(JSON.stringify({ ...sessionStorage, ...localStorage, state: first.store.state })).not.toContain('serial-of-one');
    registry.startOver(BASE);
    const s = session(d);
    registry.set(entry(s));
    await s.connectPanel();
    s.finish();
    expect(start(s)).toBeUndefined();
  });
});
