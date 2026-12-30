// The first connection after an install: the app, the settings and the Wi-Fi password go to whatever answers, so it has to
// be the panel that was just installed. Two panels of one model on one computer, in virtual time, with the real InstallFlow.
import type { PanelShell } from '@glassworks/adb';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { registry } from '../src/wizard/registry';
import { Session, Store, type SessionDeps } from '../src/wizard/session';
import { initial } from '../src/wizard/state';
import { kilnFrame as frame } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';

const A = 'serial-of-a', B = 'serial-of-b', ID = frame.id;
const READS = /^(getprop |pm list packages$)/;

interface Plugged { serial?: string; id?: string; booted?: boolean }
type Device = PanelShell & Plugged & { asked: string[]; open: number };

function device(o: Plugged): Device {
  const d: Device = {
    id: ID, booted: true, ...o, asked: [], open: 0,
    run: async (cmd) => {
      d.asked.push(cmd);
      return { out: cmd === 'getprop ro.glassworks.frame.id' ? d.id ?? '' : cmd === 'getprop sys.boot_completed' && d.booted ? '1\n' : '', code: 0 };
    },
    push: async () => { d.asked.push('push'); },
    close: async () => { d.open--; },
  };
  return d;
}

/** A session whose panel was just written and restarts. `on`: what this browser may use and is plugged in, the first one first. */
async function installed(o: { on?: Device[]; restarted?: string } = {}) {
  const usb = { on: o.on ?? [], pick: undefined as Device | undefined };
  const opened = (d: Device) => { d.open++; return d; };
  const deps = {
    frame, recipe: frame.recipe, backups: {},
    asset: async () => new Uint8Array(4), hasAsset: async () => false,
    loadKey: async () => ({ publicKey: 'QAAA kiln@test' }), requestFel: () => new Promise(() => {}),
    devices: {
      knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}),
      knownAdb: async () => (usb.on[0] ? opened(usb.on[0]) : undefined),
      knownAdbCount: async () => usb.on.length,
      requestAdb: async () => opened(usb.pick!),
    },
  } as unknown as SessionDeps;
  const s = new Session(deps, initial('install'));
  const inside = s as unknown as { keyReady: Promise<never>; getFlow(k: never): unknown; waitForPanel(): Promise<void>; restarted?: string; panel?: Device };
  inside.getFlow(await inside.keyReady);
  inside.restarted = o.restarted;
  const wait = inside.waitForPanel();
  return {
    s, usb, wait,
    get panel() { return inside.panel; },
    pick: async (d: Device) => { usb.pick = d; void s.asks.click(); await vi.advanceTimersByTimeAsync(3000); },
  };
}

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

  it('the panel with the serial it had before the flash goes on, though another is plugged in', async () => {
    const a = device({ serial: A }), b = device({ serial: B });
    const t = await installed({ on: [b], restarted: A });
    t.usb.on = [a, b];
    await vi.advanceTimersByTimeAsync(20_000);
    expect(t.panel).toBe(a);
    expect(b.asked).toEqual([]);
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
    expect(slow.open).toBeLessThanOrEqual(0);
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
    registry.startOver('/s1');
    expect(kept.size).toBe(0);
    expect(one.session.close).toHaveBeenCalled();
    const next = entry();
    registry.set(next.e);
    expect(next.session.store.state.backup).toBeUndefined();
    expect(next.session.store.state.changed).not.toBe('written');
    expect(next.session.goOnFromEarlier).not.toHaveBeenCalled();
  });
});
