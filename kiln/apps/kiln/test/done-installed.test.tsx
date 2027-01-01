// @vitest-environment jsdom
// Done after an install (issue 4769's redesign): one list, what is left first. The backup that is only in this browser, then
// what the app itself says of Home Assistant, live.
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { SetupState } from '@glassworks/setup-channel';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { ChannelSetup } from '../src/setup/channelSetup';
import type { StandardFrame } from '../src/standard/frame';
import type { StandardSession } from '../src/standard/session';
import { Installed } from '../src/wizard/Installed';
import { registry } from '../src/wizard/registry';
import { demoSession } from '../src/wizard/demo';
import { doneHa, initial, reduce, stillLeft, type DoneState, type WizardState } from '../src/wizard/state';
import { frame as s1, demoFrame as s1Demo } from './s1-frame';

afterEach(() => { cleanup(); registry.clear(); });

const BACKUP = { name: 'b-1.zip', info: '', hint: '' };
const ADDED = { added: true, signedIn: true } as const;
const URL_ = 'http://homeassistant.local:8123/config/integrations';
function show(done: Partial<DoneState>, o: { downloaded?: string; canUndo?: boolean; session?: Partial<StandardSession>; frame?: Partial<StandardFrame>; proveOriginal?: boolean } = {}) {
  cleanup();
  const s: WizardState = { ...initial(), screen: 'done', done: { title: '', ...done }, downloaded: o.downloaded };
  const session = { canUndo: o.canUndo ?? true, undo: vi.fn(async () => {}), tryFastStart: vi.fn(async () => {}), downloadBackup: vi.fn(async () => {}), ...o.session } as unknown as StandardSession;
  render(<Installed s={s} session={session} frame={{ id: 'aqara-s1-plus', name: 'Aqara S1 Plus', the: 'the panel', app: 'Glassworks', silent: s1.silent, credits: [], ...o.frame } as unknown as StandardFrame} proveOriginal={o.proveOriginal} />);
  return session;
}
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const rows = () => screen.getAllByRole('listitem').map((x) => x.textContent);
const row = (name: string) => screen.getByRole('listitem', { name });
const on = { updatesState: 'on', fastStart: { state: 'yes' } } as const;

describe('what is left', () => {
  it('the usual end: only the backup, then nothing', () => {
    show({ backup: BACKUP, ha: ADDED, ...on });
    expect(heading()).toBe('One thing left');
    expect(rows()).toEqual([
      'Save your backupYou need it to go back to the original software. So far it\'s only in this browser.Download',
      'Added to Home Assistant', 'UpdatesAutomatic', 'OptimizedYes',
    ]); // no number: there is no order to follow
    expect(screen.getByRole('button', { name: 'Download' }).className).toContain('ember');
    show({ backup: BACKUP, ha: ADDED, ...on }, { downloaded: 'b-1' });
    expect(heading()).toBe('You’re all set');
    expect(rows()[0]).toBe('Backup downloadedKeep the ZIP somewhere safe.Download again');
    show({ backup: BACKUP, ha: ADDED }, { downloaded: 'an-earlier-one' });
    expect(heading()).toBe('One thing left'); // another backup's download says nothing of this one
  });

  it('a device without a backup is all set at once', () => {
    show({ ha: ADDED, ...on }, { canUndo: false });
    expect(heading()).toBe('You’re all set');
    expect(rows()).toEqual(['Added to Home Assistant', 'UpdatesAutomatic', 'OptimizedYes']);
    expect(screen.queryByRole('button', { name: 'Undo' })).toBeNull();
  });

  it('nobody added it: the backup first, then where to click, with the page a click away', () => {
    const ha = { left: 'add', signedIn: true, url: URL_ } as const;
    show({ backup: BACKUP, ha });
    expect(heading()).toBe('Two things left');
    expect(rows()[1]).toBe('2Add the panel to Home AssistantIn Settings → Devices & services, click Add next to Aqara S1 Plus. Was it there before? Then click Reconfigure.Open');
    const open = () => screen.getByRole('link', { name: 'Open' });
    expect([open().getAttribute('href'), open().getAttribute('target'), open().className]).toEqual([URL_, '_blank', 'btn ghost']);
    show({ backup: BACKUP, ha }, { downloaded: 'b-1' });
    expect(heading()).toBe('One thing left');
    expect(open().className).toBe('btn ember'); // the one thing to do now
    show({ ha: { left: 'add', signedIn: true } });
    expect(screen.queryByRole('link', { name: 'Open' })).toBeNull(); // no address, no button
  });

  it('nobody signed in, or no Wi-Fi: what to do on the device', () => {
    show({ backup: BACKUP, ha: { left: 'sign-in' } });
    expect(rows()[1]).toBe('2Finish on the panelScan the code it shows with your phone, sign in, then tap Add this panel.');
    show({ backup: BACKUP, ha: { left: 'wifi' } });
    expect(rows()[1]).toMatch(/^2Finish on the panelJoin your Wi-Fi there\. Then scan/);
  });

  it('an older app doesn\'t say: neither left nor done, one quiet line', () => {
    show({ backup: BACKUP, ha: { signedIn: true }, ...on });
    expect(heading()).toBe('One thing left');
    expect(document.body.textContent).not.toContain('Added to Home Assistant');
    expect(screen.getByText(/^Not in Home Assistant yet\?/).textContent).toBe('Not in Home Assistant yet? Add it under Settings → Devices & services.');
    show({ ha: ADDED });
    expect(screen.queryByText(/^Not in Home Assistant yet/)).toBeNull();
  });
});

describe('what isn\'t as it should be stays on the page', () => {
  it('all of it at once', () => {
    show({ backup: { ...BACKUP, modified: true, error: 'Kiln couldn\'t read it.' }, ha: { left: 'add' }, updatesState: 'missing', fastStart: { state: 'no' }, keptNewer: '1.4.0', otherLaunchers: ['com.example.kiosk'], managePage: 'http://192.0.2.50:8099/' });
    expect(row('Save your backup').textContent).toContain('The panel already had changed software, so this isn\'t the original. Also keep the backup from before');
    expect(screen.getByRole('alert').textContent).toBe('Kiln couldn\'t read it.');
    expect(row('Updates').textContent).toContain('A tap eachEach update asks for a tap on your panel. Run Kiln again');
    expect(row('Optimized').textContent).toContain('NoGlassworks works, but can take longer to open. Try once more, with the cable in.');
    expect(screen.getByText('Glassworks 1.4.0 was already here')).toBeTruthy();
    expect(screen.getByText('com.example.kiosk')).toBeTruthy();
    expect(screen.getByText(/^You can change these anytime on the/).textContent).toBe('You can change these anytime on the Manage page.');
    expect(screen.getByRole('link', { name: 'Manage page' }).getAttribute('href')).toBe('http://192.0.2.50:8099/');
  });

  it('a changed backup says so after its download too', () => {
    show({ backup: { ...BACKUP, modified: true }, ha: ADDED }, { downloaded: 'b-1' });
    expect(row('Backup downloaded').textContent).toMatch(/isn't the original\. .*Keep the ZIP somewhere safe\./);
    expect(row('Backup downloaded').textContent).not.toContain('only in this browser');
  });

  it('never calls a backup the original where Kiln can\'t prove it', () => {
    show({ backup: BACKUP, ha: ADDED }, { proveOriginal: false });
    expect(document.body.textContent).not.toMatch(/original/);
  });

  it('updates that couldn\'t be read say where to look', () => {
    show({ ha: ADDED, updatesState: 'unknown' });
    expect(row('Updates').textContent).toMatch(/^UpdatesNot confirmed.*Settings → Device/);
  });

  it('Home Assistant has it, but nobody signed in here: a line, in case the device asks', () => {
    show({ ha: { added: true, signedIn: false } });
    expect(heading()).toBe('You’re all set');
    expect(screen.getByText('If the panel asks you to sign in, scan the code it shows with your phone.')).toBeTruthy();
  });

  it('a download that fails says so, and stays to do', async () => {
    const session = show({ backup: BACKUP, ha: ADDED }, { session: { downloadBackup: vi.fn(async () => { throw new Error('x'); }) } });
    fireEvent.click(screen.getByRole('button', { name: 'Download' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/couldn't download your backup/);
    expect(session.downloadBackup).toHaveBeenCalledTimes(1);
    expect(heading()).toBe('One thing left');
  });
});

describe('Optimized', () => {
  const said = (fastStart: DoneState['fastStart'], o = {}) => { const session = show({ ha: ADDED, fastStart }, o); return { session, text: screen.queryByRole('listitem', { name: 'Optimized' })?.textContent }; };

  it('says its stage, that the cable can go while it runs, and nothing where no job was started', () => {
    expect(said({ state: 'checking' }).text).toBe('OptimizedOptimizing…This takes a few minutes. You can unplug the cable: it goes on by itself.');
    expect(said({ state: 'yes' }).text).toBe('OptimizedYes');
    expect(said({ state: 'unknown' }).text).toBe('OptimizedCouldn\'t check');
    expect(said(undefined).text).toBeUndefined();
    for (const state of ['checking', 'yes', 'no', 'unknown'] as const) { said({ state }); expect(heading()).toBe('You’re all set'); } // never something left to do
  });

  it('names what helps, and offers the try once', () => {
    const { session } = said({ state: 'no' });
    fireEvent.click(screen.getByRole('button', { name: 'Try once more' }));
    expect(session.tryFastStart).toHaveBeenCalledTimes(1);
    expect(said({ state: 'no', why: 'memory' }).text).toMatch(/too little free memory\. Wait a few minutes/);
    expect(said({ state: 'no', again: true }).text).toMatch(/The second try didn't change that\. Leave the device on power/);
    expect(within(row('Optimized')).queryByRole('button')).toBeNull();
  });

  it('uses no word only a developer knows', () => {
    for (const f of [{ state: 'checking' }, { state: 'yes' }, { state: 'no' }, { state: 'no', why: 'memory' }, { state: 'no', again: true }, { state: 'unknown' }] as const) {
      expect(said(f).text).not.toMatch(/odex|profile|compil|dexopt|adb|filter|bytes/i);
    }
  });
});

const ha = (o: Partial<SetupState['ha']>) => ({ url: 'http://homeassistant.local:8123', signedIn: true, ...o });

describe('what the app says of Home Assistant', () => {
  it.each([
    ['added', { online: true, ha: ha({ added: true }) }, { added: true, signedIn: true, url: URL_ }],
    ['added, and nobody signed in on it', { online: true, ha: ha({ added: true, signedIn: false }) }, { added: true, signedIn: false, url: URL_ }],
    ['not added', { online: true, ha: ha({ added: false }) }, { left: 'add', signedIn: true, url: URL_ }],
    ['not signed in', { online: true, ha: ha({ added: false, signedIn: false }) }, { left: 'sign-in', signedIn: false, url: URL_ }],
    ['no network', { online: false, ha: ha({ added: false, signedIn: false }) }, { left: 'wifi', signedIn: false, url: URL_ }],
    ['an older app, signed in', { ip: '192.0.2.50', ha: ha({}) }, { signedIn: true, url: URL_ }],
    ['an older app, not signed in', { ip: '192.0.2.50', ha: ha({ signedIn: false }) }, { left: 'sign-in', signedIn: false, url: URL_ }],
    ['an address with a path', { online: true, ha: ha({ added: false, url: 'http://homeassistant.local:8123/lovelace/0' }) }, { left: 'add', signedIn: true, url: URL_ }],
    ['no address yet', { online: true, ha: ha({ added: false, url: '' }) }, { left: 'add', signedIn: true }],
    ['an address that is none', { online: true, ha: ha({ added: false, url: 'javascript:alert(1)' }) }, { left: 'add', signedIn: true }],
  ] as const)('%s', (_, st, want) => { expect(doneHa(st)).toEqual(want); });
});

describe('Done follows the app', () => {
  /** The S1's demo on its way to Done, its app's answers in `app`; `channels`: each connection, with what it was sent. */
  async function toDone(app: Partial<SetupState['ha']>, before?: (c: { push: (o: Partial<SetupState['ha']>) => void }) => void) {
    const s = demoSession(s1Demo, 'radio');
    const channels: { open: boolean; push: (o: Partial<SetupState['ha']>) => void }[] = [];
    const steps = (s as unknown as { steps: { state(): Promise<unknown>; d: { open: (...a: unknown[]) => Promise<unknown> } } }).steps;
    let now: Partial<SetupState['ha']> = app;
    const state = (): SetupState => ({ online: true, ip: '192.0.2.50', ha: ha(now) } as SetupState);
    steps.d.open = async () => {
      const mine = { open: true, push: (o: Partial<SetupState['ha']>) => { now = o; c.state = state(); if (mine.open) c.onState(c.state); } };
      const c = { state: state(), onState: (_: SetupState) => {}, getState: async () => state(), armPairing: async () => state(), close: async () => { mine.open = false; } };
      channels.push(mine);
      return c;
    };
    await steps.state();
    before?.(channels[0]!);
    s.finish();
    const first = s.store.state.done?.ha;
    await vi.waitFor(() => { expect(s.store.state.done?.managePage).toBeTruthy(); });
    return { s, channels, first };
  }
  const left = (s: { store: { state: WizardState } }) => s.store.state.done?.ha;

  it('ticks the line itself once Home Assistant adds the panel, then lets the panel go', async () => {
    const { s, channels } = await toDone({ added: false });
    await vi.waitFor(() => { expect(channels).toHaveLength(2); });
    expect(channels[0]!.open).toBe(false); // set-up's own goes first: the app may restart for what was chosen there
    expect(left(s)?.left).toBe('add');
    channels[1]!.push({ added: true });
    expect(left(s)).toMatchObject({ added: true });
    expect(left(s)?.left).toBeUndefined();
    await vi.waitFor(() => { expect(channels[1]!.open).toBe(false); });
    s.close();
  });

  it('opens with what the app said last, not with what it said when set-up began', async () => {
    const { s, first } = await toDone({ added: false, signedIn: false }, (c) => { c.push({ added: true }); });
    expect(first).toMatchObject({ added: true, signedIn: true });
    expect(first?.left).toBeUndefined();
    s.close();
  });

  it('nothing left there, or an app that doesn\'t say: it doesn\'t keep a connection', async () => {
    for (const app of [{ added: true }, {}]) {
      const { s, channels } = await toDone(app);
      await vi.waitFor(() => { expect(channels.every((c) => !c.open)).toBe(true); });
      expect(left(s)?.left).toBeUndefined();
      s.close();
    }
  });

  it('connects again after the app restarts, stops once it no longer answers, and leaves the channel to a set-up step', async () => {
    vi.useFakeTimers();
    try {
      const open: { state: SetupState; onState: (s: SetupState) => void; getState: () => Promise<SetupState>; close: () => Promise<void> }[] = [];
      let dead = false, there = true;
      const st = () => ({ online: true, ha: ha({ added: false }) } as SetupState);
      const setup = new ChannelSetup({
        open: async () => {
          if (!there) return undefined;
          const c = { state: st(), onState: (_: SetupState) => {}, getState: async () => { if (dead) throw new Error('gone'); c.onState(st()); return st(); }, close: vi.fn(async () => {}) };
          open.push(c); dead = false;
          return c as never;
        },
        phase: () => ({ phase: 'waiting', note: '' }), show: () => {}, here: () => false, done: () => {}, unreachable: () => {}, app: async () => undefined,
      });
      const seen = vi.fn(() => true);
      await setup.follow(seen);
      expect(seen).toHaveBeenCalledTimes(1);
      dead = true; // it restarted: the old connection is gone
      await vi.advanceTimersByTimeAsync(5_000);
      expect(open).toHaveLength(2);
      await vi.advanceTimersByTimeAsync(5_000);
      expect(seen.mock.calls.length).toBeGreaterThan(1);
      const took = vi.fn(); // a step of set-up
      open[1]!.onState = took;
      seen.mockClear();
      await vi.advanceTimersByTimeAsync(60_000);
      expect([seen.mock.calls.length, took.mock.calls.length, vi.mocked(open[1]!.close).mock.calls.length]).toEqual([0, 0, 0]);
      setup.close();

      await setup.follow(seen);
      dead = true; there = false; // the cable
      await vi.advanceTimersByTimeAsync(60_000);
      expect(vi.mocked(open[2]!.close)).toHaveBeenCalled();
      expect(vi.getTimerCount()).toBe(0);
    } finally { vi.useRealTimers(); }
  });

  it('leaving Done, or closing the session, lets the panel go, and a late answer changes nothing', async () => {
    const { s, channels } = await toDone({ added: false });
    await vi.waitFor(() => { expect(channels).toHaveLength(2); });
    s.close();
    expect(channels[1]!.open).toBe(false);
    const was = s.store.state.done;
    channels[1]!.push({ added: true });
    expect(s.store.state.done).toBe(was);
  });
});

describe('the download', () => {
  const kept = { id: 'b-1', created: '', bootWasPatched: false, files: [{ part: 'boot', size: 1, sha256: '' }] };
  it('counts for the backup it was, and still after a reload', () => {
    const at = (state: WizardState) => stillLeft({ ...state, done: { title: '', backup: BACKUP } });
    const one = demoSession(s1Demo, 'connect'), base = '/aqara-s1-plus';
    registry.set({ base, name: 'S1', session: one });
    one.store.dispatch({ type: 'backup', backup: kept });
    expect(at(one.store.state)).toEqual(['backup']);
    one.store.dispatch({ type: 'downloaded', id: 'b-1' });
    const two = demoSession(s1Demo, 'connect');
    registry.set({ base, name: 'S1', session: two });
    expect(at(two.store.state)).toEqual([]);
    expect(two.store.state.backup).toEqual(kept);
    two.store.dispatch({ type: 'backup', backup: { ...kept, id: 'b-2' } }); // the next install's
    expect(stillLeft({ ...two.store.state, done: { title: '', backup: { ...BACKUP, name: 'b-2.zip' } } })).toEqual(['backup']);
  });

  it('is what the session says once the file is out, not before', async () => {
    const s = demoSession(s1Demo, 'connect');
    const d = (s as unknown as { d: { backups: { files: unknown }; download?: unknown } }).d;
    const saved = vi.fn();
    d.download = saved;
    s.store.dispatch({ type: 'backup', backup: kept });
    d.backups.files = async () => { throw new Error('gone'); };
    s.finish();
    await s.downloadBackup();
    expect([saved.mock.calls.length, s.store.state.downloaded]).toEqual([0, undefined]);
    d.backups.files = async () => [{ part: 'boot', data: new Uint8Array(1), sha256: '', crc: 0 }];
    await s.downloadBackup();
    expect([saved.mock.calls.length, s.store.state.downloaded]).toEqual([1, 'b-1']);
    s.close();
  });
});

it('reduce: a download changes nothing else', () => {
  const s = initial();
  expect(reduce(s, { type: 'downloaded', id: 'x' })).toEqual({ ...s, downloaded: 'x' });
});
