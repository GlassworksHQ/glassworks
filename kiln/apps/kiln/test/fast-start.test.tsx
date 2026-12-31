// @vitest-environment jsdom
// Done's fast start block (issue 4769) on the standard flow's session, which every install ends on: it follows the job, says
// what Android really prepared, and never gets in the way of an install that worked. What is read, and what counts as
// prepared, is app-adb's (its fast-start.test.ts).
import type { ReactNode } from 'react';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import type { FastStartJob } from '@glassworks/app-adb';
import { FakeMirror } from '@glassworks/lululemon-mirror-installer/fakes';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { FastStart } from '../src/components/FastStart';
import { standardOfDevice } from '../src/standard/frame';
import { StandardSession } from '../src/standard/session';
import { withAppStreams } from '../src/wizard/demo';
import { mirrorFrame } from './mirror-frame';

afterEach(cleanup);

const standard = standardOfDevice(mirrorFrame);
const app = standard.appId, dir = '/data/app/~~a==/app-b==';

/** An Android 11 device with the app on it. `now`: what it answers from here on; `cmds`: what it was asked for this. */
function device() {
  const now = { running: false, compiled: 41_547_160, gone: false, pid: 77 };
  const cmds: string[] = [];
  const inner = withAppStreams(new FakeMirror({ kiosk: 'none' }), { online: true, radio: false });
  const own = (cmd: string): string | undefined => {
    if (cmd.startsWith('grep -qs')) return `${now.running ? 'running\n' : ''}900.5 100.0\n`;
    if (cmd === `dumpsys package ${app.package}`) return 'primaryCpuAbi=arm64-v8a\n';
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
    return { out, code: 0 };
  } };
  return { p, now, cmds };
}
const job = (): FastStartJob => ({ app, sdk: 30, at: Date.now(), pid: 77, uptime: 800, want: Promise.resolve({ bytes: 1000, listed: 6_707_968 }) });

/** A session on Done, its install's job given. The clock of its waits is short, so a job can still run while a test looks. */
async function done(d: ReturnType<typeof device>, fastStart: FastStartJob | null = job()) {
  const s = new StandardSession({
    standard: { ...standard, steps: ['wifi'] }, devices: { knownAdb: async () => d.p, requestAdb: async () => d.p },
    loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, simulated: true,
    sleep: (ms) => new Promise((r) => { setTimeout(r, ms > 10_000 ? 1000 : 2); }),
  });
  await s.handOver(d.p, fastStart ? { fastStart } : {});
  s.finish();
  return s;
}
const start = (s: StandardSession) => s.store.state.done?.fastStart;
/** What only this check reads: other parts of Done ask the device too. */
const looks = (d: ReturnType<typeof device>) => d.cmds.filter((c) => /^(grep -qs|stat )/.test(c)).length;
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

  it('isn\'t there for any other answer', async () => {
    const d = device();
    const s = await done(d);
    await vi.waitFor(() => { expect(start(s)).toEqual({ state: 'yes' }); });
    await s.tryFastStart();
    expect(jobs(d)).toBe(0);
  });
});

describe('the block', () => {
  const show = (start: Parameters<typeof FastStart>[0]['start'], again = vi.fn()) => { cleanup(); render(<FastStart start={start} app="Glassworks" again={again} />); return document.body.textContent; };

  it('says that the cable can go whenever nothing here needs it, and never calls the install into question', () => {
    for (const state of ['checking', 'yes', 'unknown'] as const) {
      expect(show({ state })).toContain('You can unplug the cable');
      expect(screen.queryByRole('button')).toBeNull();
      expect(screen.queryByRole('alert')).toBeNull();
      expect(document.body.textContent).not.toMatch(/fail|error|wrong|problem|again/i);
    }
    expect(show({ state: 'no' })).toContain('Glassworks works, but can take longer to open.');
    expect(show(undefined)).toBe('');
  });

  it('names what helps first, then the rest, and offers the try once', () => {
    const again = vi.fn();
    const text = show({ state: 'no' }, again)!;
    expect(text.indexOf('Try once more here')).toBeLessThan(text.indexOf('leave the device on power'));
    fireEvent.click(screen.getByRole('button', { name: 'Try once more' }));
    expect(again).toHaveBeenCalledTimes(1);
    expect(show({ state: 'no', why: 'memory' })).toMatch(/too little free memory.*Wait a few minutes/);
    const after = show({ state: 'no', again: true });
    expect(after).toContain('The second try didn\'t change that. Leave the device on power');
    expect(after).not.toContain('If that doesn\'t help');
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('uses no word only a developer knows', () => {
    for (const s of [{ state: 'checking' }, { state: 'yes' }, { state: 'no' }, { state: 'no', why: 'memory' }, { state: 'no', again: true }, { state: 'unknown' }] as const) {
      expect(show(s)).not.toMatch(/odex|profile|compil|dexopt|adb|filter|bytes/i);
    }
  });
});
