// The first connection after an install: the app, the settings and the Wi-Fi password go to whatever answers, so it has to
// be the panel that was just installed. Two panels of one model on one computer, in virtual time, with the real InstallFlow.
import { AdbBusy } from '@glassworks/adb';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { KeyBlocked, usbKey } from '../src/device/usbKey';
import { registry } from '../src/wizard/registry';
import { Store } from '../src/wizard/session';
import { initial } from '../src/wizard/state';
import { device, installed, page, READS } from './faults/firstStart';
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

  // A went back to Android, B was put into the loader by hand and installed on, and the first start takes too long
  describe.each([['before', 0], ['after', 1]] as const)('Try again with A %s B in the browser\'s list', (_, at) => {
    it.each([['in time', 30_000], ['when the time is already up', 7 * 60_000]] as const)('B was picked %s: A gets nothing without a question, B goes on', async (_when, wait) => {
      const a = device({ serial: A }), b = device({ serial: B, booted: false });
      const t = await installed({ on: [a], restarted: A });
      await vi.advanceTimersByTimeAsync(wait);
      await t.pick(b);
      await vi.advanceTimersByTimeAsync(7 * 60_000);
      expect(t.s.store.state.screen).toBe('error');
      b.booted = true;
      t.usb.on = at === 0 ? [a, b] : [b, a];
      const asked = a.asked.length;
      void t.s.route('resume');
      await vi.advanceTimersByTimeAsync(3000);
      if (at === 0) {
        expect(t.s.store.state.samePanel).toBe('unsure');
        expect(t.panel).toBeUndefined();
        t.usb.on = [b, a];
        t.s.answerSamePanel('again');
        await vi.advanceTimersByTimeAsync(3000);
      }
      expect(t.panel).toBe(b);
      expect(t.s.store.state).toMatchObject({ screen: 'setup', setup: { phase: 'settings' } });
      expect(a.asked.slice(asked).filter((c) => !READS.test(c))).toEqual([]);
      expect(a.open).toBe(0);
    });
  });

  it('a picked panel without a serial is asked about on Try again', async () => {
    const a = device({ serial: A }), b = device({ booted: false });
    const t = await installed({ on: [a], restarted: A });
    await vi.advanceTimersByTimeAsync(30_000);
    await t.pick(b);
    await vi.advanceTimersByTimeAsync(7 * 60_000);
    t.usb.on = [a];
    void t.s.route('resume');
    await vi.advanceTimersByTimeAsync(3000);
    expect(t.s.store.state.samePanel).toBe('unsure');
  });

  it('when the browser can\'t say what is plugged in, the person picks', async () => {
    const t = await installed({ count: () => Promise.reject(new Error('no answer')) });
    t.usb.on = [device({ serial: B })];
    await vi.advanceTimersByTimeAsync(30_000);
    expect(t.panel).toBeUndefined();
    expect(t.s.store.state.ask).toMatchObject({ kind: 'adb' });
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

describe('a pick of a device that waits for "Allow USB debugging"', () => {
  const ALLOW = /^Tap Allow on its screen, then pick it again\. Or pick another device\.$/;
  const phone = () => device({ serial: 'serial-of-a-phone', locked: true });
  type Run = Awaited<ReturnType<typeof installed>>;
  const inSetUp = async (on: Parameters<typeof device>[0][]) => {
    const usb = { on: on.map((o) => device(o)) } as Run['usb'];
    const s = page(usb);
    return { s, usb, get panel() { return (s as unknown as { panel?: { of: unknown } }).panel?.of; }, pick: async (d: Run['usb']['pick'], ms = 3000) => { usb.pick = d; void s.asks.click(); await vi.advanceTimersByTimeAsync(ms); } };
  };
  const stopped = async (t: { s: Run['s']; pick: Run['pick'] }, kind: string) => {
    expect(t.s.store.state.ask).toMatchObject({ kind });
    await t.pick(phone(), 55_000);
    expect(t.s.store.state.ask).toMatchObject({ busy: true }); // time to walk to it and tap
    await vi.advanceTimersByTimeAsync(10_000);
    expect(t.s.store.state.ask?.busy).toBeFalsy();
    expect(t.s.store.state.ask?.error).toMatch(ALLOW);
  };

  it.each(['found by itself', 'picked'])('on the first start: it ends, and the right panel is %s', async (how) => {
    const t = await installed();
    await vi.advanceTimersByTimeAsync(30_000);
    await stopped(t, 'adb');
    const a = device({ serial: A });
    if (how === 'picked') await t.pick(a); else { t.usb.on = [a]; await vi.advanceTimersByTimeAsync(3000); }
    expect(t.panel).toBe(a);
    expect(t.s.store.state.setup.phase).toBe('settings');
  });

  it('when set-up connects: it ends, "Not now" is there, and the next pick works', async () => {
    const t = await inSetUp([]);
    void t.s.route('resume');
    await vi.advanceTimersByTimeAsync(1000);
    await stopped(t, 'connect');
    expect(t.s.asks.declinable()).toBe(true);
    const a = device({ serial: A });
    await t.pick(a);
    expect(t.panel).toBe(a);
    expect(t.s.store.state.setup.phase).toBe('settings');
  });

  it('on the App step, after the connection was lost: it ends, and the next pick goes on', async () => {
    const t = await inSetUp([{ serial: A }]);
    void t.s.route('resume');
    await vi.advanceTimersByTimeAsync(1000);
    const [a] = t.usb.on;
    expect(t.panel).toBe(a);
    a!.epoch++; a!.open = 0; // unplugged
    t.usb.on = [phone()];
    void t.s.installApp({ clock24: true, keyboard: false });
    await vi.advanceTimersByTimeAsync(20_000);
    await stopped(t, 'connect');
    await t.pick(a);
    expect(t.panel).toBe(a);
    expect(t.s.store.state.ask).toBeUndefined();
  });

  it('the browser\'s list left open is never cut off', async () => {
    const t = await installed();
    t.usb.leftOpen = true;
    await vi.advanceTimersByTimeAsync(30_000);
    void t.s.asks.click();
    await vi.advanceTimersByTimeAsync(20 * 60_000);
    expect(t.s.store.state.ask).toMatchObject({ kind: 'adb', busy: true });
    expect(t.s.store.state.ask?.error).toBeUndefined();
  });
});

it('a browser that never answers for its key ends in the advice for blocked site data, not in a wait', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => {});
  const end = expect(usbKey(() => new Promise(() => {}))).rejects.toBeInstanceOf(KeyBlocked);
  await vi.advanceTimersByTimeAsync(30_000);
  await end;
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
    const session = { store: new Store(initial('install')), close: vi.fn(), goOnFromEarlier: vi.fn(), keptNewer: undefined as string | undefined };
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

  it('the newer version an install kept is still named on Done after Back or a reload, and not after another install or Done', async () => {
    const one = entry();
    registry.set(one.e);
    one.session.keptNewer = '1.4.0'; // the App step found it
    setUp(one.session);
    expect(kept.get('kiln:kept-newer:/s1')).toBe('1.4.0');
    const back = entry();
    registry.set(back.e);
    expect(back.session.keptNewer).toBe('1.4.0');
    vi.resetModules();
    const fresh = (await import('../src/wizard/registry')).registry;
    const reloaded = entry();
    fresh.set(reloaded.e);
    expect(reloaded.session.keptNewer).toBe('1.4.0');
    reloaded.session.keptNewer = undefined; // the App step ran again and put its own on
    setUp(reloaded.session);
    expect(kept.has('kiln:kept-newer:/s1')).toBe(false);
    reloaded.session.keptNewer = '1.5.0';
    setUp(reloaded.session);
    reloaded.session.store.dispatch({ type: 'go', screen: 'done' });
    expect(kept.has('kiln:kept-newer:/s1')).toBe(false);
    const next = entry(); // another panel, after Done
    fresh.set(next.e);
    expect(next.session.keptNewer).toBeUndefined();
    fresh.clear();
  });

  it('"Set up this one instead" takes neither the backup nor what was changed along', () => {
    const one = entry();
    registry.set(one.e);
    setUp(one.session);
    one.session.keptNewer = '1.4.0';
    one.session.store.dispatch({ type: 'changed', by: 'written' });
    one.session.store.dispatch({ type: 'backup', backup: { id: 'backup-of-a', partitions: 1 } as never });
    expect([...kept.keys()].sort()).toEqual(['kiln:backup:/s1', 'kiln:changed:/s1', 'kiln:kept-newer:/s1', 'kiln:set-up:/s1']);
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
    expect(next.session.keptNewer).toBeUndefined();
    expect(next.session.goOnFromEarlier).not.toHaveBeenCalled();
  });
});
