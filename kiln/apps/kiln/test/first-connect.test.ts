// The first connection after an install: the app, the settings and the Wi-Fi password go to whatever answers, so it has to
// be the panel that was just installed. Two panels of one model on one computer, in virtual time, with the real InstallFlow.
import { AdbBusy } from '@glassworks/adb';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { registry } from '../src/wizard/registry';
import { Store } from '../src/wizard/session';
import { initial } from '../src/wizard/state';
import { device, installed, READS } from './faults/firstStart';
import { kilnFrame as frame } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';

const A = 'serial-of-a', B = 'serial-of-b';

beforeEach(() => { vi.useFakeTimers(); });
afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); registry.clear(); });

describe('the first connection after an install', () => {
  it('goes on by itself when only the installed panel can be it', async () => {
    const t = await installed();
    await vi.advanceTimersByTimeAsync(20_000);
    const a = device({ serial: A });
    t.usb.on = [a];
    await vi.advanceTimersByTimeAsync(5000);
    expect(t.panel).toBe(a);
    expect(t.s.store.state.setup.phase).toBe('settings');
    expect(a.open).toBe(1);
  });

  it.each([
    ['of the same model', { serial: B }],
    ['of the same model without a serial', {}],
    ['of another frame', { serial: B, id: 'lululemon-mirror' }],
    ['that Kiln can\'t name', { serial: B, id: '' }],
  ])('another device %s that was allowed earlier is only asked what it is, and the person picks', async (_, other) => {
    const b = device(other), a = device({ serial: A });
    const t = await installed({ on: [b] });
    await vi.advanceTimersByTimeAsync(30_000);
    expect(t.panel).toBeUndefined();
    expect(t.s.store.state.ask).toMatchObject({ kind: 'adb' });
    expect(b.asked.length).toBeGreaterThan(0);
    t.usb.on = [b, a];
    await vi.advanceTimersByTimeAsync(30_000);
    expect(b.asked.filter((c) => !READS.test(c))).toEqual([]);
    expect(b.open).toBe(0);
    await t.pick(a);
    expect(t.panel).toBe(a);
    expect(t.s.store.state.setup.phase).toBe('settings');
    expect(JSON.stringify(t.s.store.state)).not.toMatch(/serial-of/);
  });

  it('one plugged in while the panel restarts, with another serial than the panel had, is asked about', async () => {
    const t = await installed({ restarted: A });
    const b = device({ serial: B });
    t.usb.on = [b];
    await vi.advanceTimersByTimeAsync(30_000);
    expect(t.panel).toBeUndefined();
    expect(t.s.store.state.ask).toMatchObject({ kind: 'adb' });
    expect(b.open).toBe(0);
  });

  it('the panel with the serial it had before the flash goes on, though another came along meanwhile', async () => {
    const a = device({ serial: A }), b = device({ serial: B });
    const t = await installed({ restarted: A });
    t.usb.on = [a, b];
    await vi.advanceTimersByTimeAsync(20_000);
    expect(t.panel).toBe(a);
    expect(b.asked).toEqual([]);
  });

  it('a panel that is on adb while the installed one still restarts isn\'t it, though Kiln restarted that one into its loader', async () => {
    // it went back to Android, and another one was put into the loader by hand
    const a = device({ serial: A });
    const t = await installed({ on: [a], restarted: A });
    await vi.advanceTimersByTimeAsync(30_000);
    expect(t.panel).toBeUndefined();
    expect(t.s.store.state.ask).toMatchObject({ kind: 'adb' });
    expect(a.asked.filter((c) => !READS.test(c))).toEqual([]);
    expect(a.open).toBe(0);
  });

  it('a pick while Kiln looks at the same device: one connection at a time, and the pick\'s stays', async () => {
    const t = await installed();
    await vi.advanceTimersByTimeAsync(26_000);
    expect(t.s.store.state.ask).toMatchObject({ kind: 'adb' });
    const a = device({ serial: A, slow: 4000 });
    t.usb.on = [a];
    await vi.advanceTimersByTimeAsync(2000);
    expect(a.open).toBe(1); // Kiln's own look
    await t.pick(a, 1000);
    await vi.advanceTimersByTimeAsync(20_000);
    expect(a.clash).toBeUndefined();
    expect(t.panel).toBe(a);
    expect(a.open).toBe(1);
    await expect(t.link!.run('true')).resolves.toMatchObject({ code: 0 });
  });

  it('while the browser\'s list is open Kiln doesn\'t look; closed with nothing picked, it does again', async () => {
    const t = await installed();
    await vi.advanceTimersByTimeAsync(26_000);
    let close!: (e: Error) => void;
    const inside = t.s as unknown as { d: { devices: { requestAdb(): Promise<never> } } };
    inside.d.devices.requestAdb = () => new Promise((_, reject) => { close = reject; });
    void t.s.asks.click();
    const a = device({ serial: A });
    t.usb.on = [a];
    await vi.advanceTimersByTimeAsync(10_000);
    expect(a.asked.length + a.open).toBeLessThanOrEqual(1);
    expect(t.panel).toBeUndefined();
    close(new DOMException('No device selected.', 'NotFoundError'));
    await vi.advanceTimersByTimeAsync(3000);
    expect(t.panel).toBe(a);
  });

  it('another program holding the picked device: the sheet says what to do, in this language', async () => {
    const t = await installed({ on: [device({ serial: B })] });
    await vi.advanceTimersByTimeAsync(30_000);
    (t.s as unknown as { d: { devices: { requestAdb(): Promise<never> } } }).d.devices.requestAdb = async () => { throw new AdbBusy(); };
    await t.pick(undefined);
    expect(t.s.store.state.ask?.error).toMatch(/^Close any other Kiln tab/);
  });

  it('a pick of another frame is refused in words, and the next pick works', async () => {
    const t = await installed({ on: [device({ serial: B })] });
    await vi.advanceTimersByTimeAsync(30_000);
    const wrong = device({ id: 'lululemon-mirror' });
    await t.pick(wrong);
    expect(wrong.open).toBe(0);
    expect(t.s.store.state.ask?.error).toMatch(/^Pick .+ you're installing on\. This one is /);
    const a = device({ serial: A });
    await t.pick(a);
    expect(t.panel).toBe(a);
  });

  it('after the time is up, Try again doesn\'t take another panel silently', async () => {
    const t = await installed();
    const slow = device({ serial: A, booted: false });
    t.usb.on = [slow];
    await vi.advanceTimersByTimeAsync(7 * 60_000);
    expect(t.s.store.state.screen).toBe('error');
    expect(slow.open).toBe(0);
    const b = device({ serial: B });
    t.usb.on = [b];
    void t.s.route('resume');
    await vi.advanceTimersByTimeAsync(1000);
    expect(t.s.store.state.samePanel).toBe('unsure');
    expect(b.asked.filter((c) => !READS.test(c))).toEqual([]);
  });

  it.each([
    ['nothing answers', undefined],
    ['the panel still starts', { serial: A, booted: false }],
  ])('closing while %s ends the wait and lets the panel go', async (_, on) => {
    const t = await installed();
    const a = on && device(on);
    if (a) t.usb.on = [a];
    await vi.advanceTimersByTimeAsync(17_000);
    if (a) expect(a.open).toBe(1);
    t.s.close();
    await vi.advanceTimersByTimeAsync(5000);
    await t.wait;
    if (a) expect(a.open).toBe(0);
    const late = device({ serial: A });
    t.usb.on = [late];
    await vi.advanceTimersByTimeAsync(6 * 60_000);
    expect(late.asked).toEqual([]);
    expect(t.panel).toBeUndefined();
    expect(t.s.store.state.screen).not.toBe('error');
  });
});

describe('what the tab knows of the panel before', () => {
  const kept = new Map<string, string>();
  beforeEach(() => {
    kept.clear();
    vi.stubGlobal('sessionStorage', new Proxy({
      getItem: (k: string) => kept.get(k) ?? null, setItem: (k: string, v: string) => { kept.set(k, v); }, removeItem: (k: string) => { kept.delete(k); },
    }, { ownKeys: () => [...kept.keys()], getOwnPropertyDescriptor: () => ({ enumerable: true, configurable: true }) }));
  });
  const entry = () => {
    const session = { store: new Store(initial('install')), close: vi.fn(), goOnFromEarlier: vi.fn() };
    return { session, e: { session, frame, base: '/s1' } as unknown as Parameters<typeof registry.set>[0] };
  };
  const setUp = (session: ReturnType<typeof entry>['session']) => {
    session.store.dispatch({ type: 'go', screen: 'setup', flow: 'install' });
    session.store.dispatch({ type: 'setup', setup: { phase: 'settings', update: false } });
  };

  it('set-up under way is asked about after Back and after a reload, without a serial kept, until Done', async () => {
    const one = entry();
    registry.set(one.e);
    expect(one.session.goOnFromEarlier).not.toHaveBeenCalled();
    setUp(one.session);
    const back = entry();
    registry.set(back.e);
    expect(back.session.goOnFromEarlier).toHaveBeenCalled();
    expect([...kept]).toEqual([['kiln:set-up:/s1', '1']]);
    vi.resetModules();
    const fresh = (await import('../src/wizard/registry')).registry;
    const reloaded = entry();
    fresh.set(reloaded.e);
    expect(reloaded.session.goOnFromEarlier).toHaveBeenCalled();
    setUp(reloaded.session);
    reloaded.session.store.dispatch({ type: 'go', screen: 'done' });
    expect(kept.has('kiln:set-up:/s1')).toBe(false);
    const next = entry();
    fresh.set(next.e);
    expect(next.session.goOnFromEarlier).not.toHaveBeenCalled();
    fresh.clear();
  });

  it('"Set up this one instead" takes neither the backup nor what was changed along', () => {
    const one = entry();
    registry.set(one.e);
    setUp(one.session);
    one.session.store.dispatch({ type: 'changed', by: 'written' });
    one.session.store.dispatch({ type: 'backup', backup: { id: 'backup-of-a', partitions: 1 } as never });
    expect([...kept.keys()].sort()).toEqual(['kiln:backup:/s1', 'kiln:changed:/s1', 'kiln:set-up:/s1']);
    for (const k of ['app', 'credits', 'pending']) kept.set(`kiln:standard:/s1:${k}`, 'x');
    kept.set('kiln:standard:/other:app', 'x');
    registry.startOver('/s1');
    expect([...kept.keys()]).toEqual(['kiln:standard:/other:app']);
    kept.clear();
    expect(kept.size).toBe(0);
    expect(one.session.close).toHaveBeenCalled();
    const next = entry();
    registry.set(next.e);
    expect(next.session.store.state.backup).toBeUndefined();
    expect(next.session.store.state.changed).not.toBe('written');
    expect(next.session.goOnFromEarlier).not.toHaveBeenCalled();
  });
});
