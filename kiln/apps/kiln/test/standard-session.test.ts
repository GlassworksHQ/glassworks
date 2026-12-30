// @vitest-environment jsdom
// The standard flow's session (#621) on its own: it follows the frame's declared steps, not only on the rail, and a
// session the registry replaced lets go of a device that answers late.
import type { PanelShell } from '@glassworks/adb';
import { FakeMirror } from '@glassworks/lululemon-mirror-installer/fakes';
import { describe, expect, it, vi } from 'vitest';
import { standardOfDevice, type StandardFrame } from '../src/standard/frame';
import { StandardSession } from '../src/standard/session';
import { withAppStreams } from '../src/wizard/demo';
import { Session } from '../src/wizard/session';
import { mirrorFrame } from './mirror-frame';

const on = (f: StandardFrame, p: PanelShell) => new StandardSession({
  standard: f, devices: { knownAdb: async () => p, requestAdb: async () => p },
  loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
});
const mirror = () => withAppStreams(new FakeMirror({ kiosk: 'none' }), { online: true, radio: false });

describe('the declared steps', () => {
  it('a frame that leaves Wi-Fi out goes from App to Home Assistant', async () => {
    const f = { ...standardOfDevice(mirrorFrame), steps: ['set-up', 'home-assistant'] as StandardFrame['steps'] };
    const p = mirror();
    const s = on(f, p);
    await s.handOver(p);
    expect(s.store.state.setup.phase).toBe('settings');
    await s.installApp({ clock24: true, keyboard: false });
    expect(s.store.state.setup.phase).toBe('ha');
  });

  it('a frame that leaves App and Home Assistant out starts at Wi-Fi, and its Continue goes on to Done', async () => {
    const f = { ...standardOfDevice(mirrorFrame), steps: ['wifi'] as StandardFrame['steps'] };
    const p = mirror();
    const s = on(f, p);
    await s.handOver(p);
    expect(s.store.state.setup.phase).toBe('wifi');
    await s.homeAssistant(); // the Wi-Fi step's Continue
    expect(s.store.state.screen).toBe('done');
  });

  it('a frame with every step keeps them all (the Mirror: no Radio, its hardware has none)', async () => {
    expect(standardOfDevice(mirrorFrame).steps).toEqual(['set-up', 'wifi', 'home-assistant', 'shards', 'panes']);
  });
});

describe('a session the registry replaced', () => {
  it('lets go of a device that answers after it closed, and doesn\'t carry on', async () => {
    let answer!: (p: PanelShell) => void;
    const close = vi.fn(async () => {});
    const late = Object.assign(mirror(), { close });
    const s = new StandardSession({
      standard: standardOfDevice(mirrorFrame),
      devices: { knownAdb: () => new Promise<PanelShell>((r) => { answer = r; }), requestAdb: () => new Promise(() => {}) },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
    });
    const route = s.route('wifi');
    await vi.waitFor(() => expect(answer).toBeDefined());
    s.close();
    answer(late);
    await route;
    expect(close).toHaveBeenCalled();
    expect(s.store.state.setup.phase).toBe('waiting'); // nothing went on to Wi-Fi
  });
});

describe('the App step on an app already on', () => {
  it('a device that stops answering a settings command ends in an error, not a wait for ever', async () => {
    const p = mirror();
    const stuck: PanelShell = { ...p, run: (cmd, signal) => (cmd.startsWith('settings put system time_12_24')
      ? new Promise((_, reject) => signal?.addEventListener('abort', () => reject(signal.reason))) : p.run(cmd, signal)) };
    const s = new StandardSession({
      standard: standardOfDevice(mirrorFrame), devices: { knownAdb: async () => stuck, requestAdb: async () => stuck },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
    });
    await s.handOver(stuck);
    await s.installApp({ clock24: true, keyboard: false });
    expect(s.store.state.setup).toMatchObject({ phase: 'settings', error: 'Try again: the Mirror didn\'t answer in time.' });
  });

  it('reconnects via knownAdb if the held handle died while on the Settings screen (e.g. adbd restarted)', async () => {
    const close = vi.fn(async () => {});
    const dead: PanelShell & { close(): Promise<void> } = {
      run: async (_cmd, signal) => new Promise((_, reject) => signal?.addEventListener('abort', () => reject(signal.reason))),
      push: async () => {},
      close,
    };
    const fresh = mirror();
    const s = new StandardSession({
      standard: { ...standardOfDevice(mirrorFrame), steps: ['set-up', 'home-assistant'] as StandardFrame['steps'] },
      devices: { knownAdb: async () => fresh, requestAdb: async () => fresh },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
    });
    await s.handOver(dead);
    await s.installApp({ clock24: true, keyboard: false });
    expect(close).toHaveBeenCalled();
    expect(s.store.state.setup.phase).toBe('ha');
  });
});

describe('the App step after the device went away', () => {
  type Device = PanelShell & { close(): Promise<void>; serial?: string };
  const FIRST = 'serial-of-the-first', OTHER = 'serial-of-the-other';

  /** The device stops answering on the App step, and `back` answers next. */
  async function reconnects(back: PanelShell, o: { frameId?: string; serial?: string; fails?: boolean; held?: string } = {}) {
    const held: Device = { run: async () => { throw new Error('the device was disconnected'); }, push: async () => {}, close: async () => {}, serial: 'held' in o ? o.held : FIRST };
    const asked: string[] = [];
    const wrap = (p: PanelShell, x: typeof o): Device => ({
      ...p,
      serial: x.serial,
      close: vi.fn(async () => {}),
      push: async (...a) => { asked.push('push'); return p.push(...a); },
      run: async (cmd, signal) => {
        asked.push(cmd);
        if (x.fails) throw new Error('closed');
        return x.frameId && cmd === 'getprop ro.glassworks.frame.id' ? { out: x.frameId, code: 0 } : p.run(cmd, signal);
      },
    });
    const first = wrap(back, o);
    let known = first;
    const s = new StandardSession({
      standard: { ...standardOfDevice(mirrorFrame), steps: ['set-up', 'home-assistant'] as StandardFrame['steps'] },
      devices: { knownAdb: async () => known, requestAdb: async () => known },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
    });
    await s.handOver(held);
    const apply = () => s.installApp({ clock24: true, keyboard: false });
    await apply();
    return { s, asked, first, again: async (x: typeof o) => { known = wrap(mirror(), x); await apply(); } };
  }
  const reads = /^(getprop |pm list packages$|true$)/;

  it('another frame gets nothing but the question what it is, and the wrong-device message shows', async () => {
    const { s, asked, first } = await reconnects(mirror(), { frameId: 'aqara-s1-plus' });
    expect(asked.length).toBeGreaterThan(0);
    expect(asked.filter((c) => !reads.test(c))).toEqual([]);
    expect(first.close).toHaveBeenCalled();
    expect(s.store.state.wrongFrame).toMatchObject({ id: 'aqara-s1-plus' });
    s.dismissWrongFrame();
    expect(s.store.state).toMatchObject({ screen: 'error', failure: { wrote: false } });
  });

  it('the installer\'s App step, which puts the app in, never starts on another device', async () => {
    // wizard/session.ts replaces only appStep
    const appStep = vi.fn(async () => ({}));
    class Installing extends StandardSession { protected override appStep = appStep; }
    expect(Object.getOwnPropertyNames(Session.prototype)).toContain('appStep');
    expect(Object.getOwnPropertyNames(Session.prototype)).not.toContain('installApp');
    const other = { ...mirror(), serial: OTHER, close: async () => {} };
    const s = new Installing({
      standard: standardOfDevice(mirrorFrame), devices: { knownAdb: async () => other, requestAdb: async () => other },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
    });
    await s.handOver({ run: async () => { throw new Error('gone'); }, push: async () => {}, serial: FIRST } as PanelShell);
    await s.installApp({ clock24: true, keyboard: false });
    expect(appStep).not.toHaveBeenCalled();
  });

  it('another panel of the same model gets nothing, and its serial goes nowhere', async () => {
    const { s, asked, first, again } = await reconnects(mirror(), { serial: OTHER });
    expect(asked).toEqual([]);
    expect(first.close).toHaveBeenCalled();
    expect(s.store.state.setup).toMatchObject({ phase: 'settings', error: expect.stringMatching(/^Connect the panel you started with/) });
    await again({ serial: OTHER }); // still the wrong one
    expect(s.store.state.setup).toMatchObject({ error: expect.stringMatching(/^Connect the panel you started with/) });
    expect(JSON.stringify(s.store.state)).not.toMatch(/serial-of-the/);
    await again({ serial: FIRST });
    expect(s.store.state.setup.phase).toBe('ha');
    expect(JSON.stringify(s.store.state)).not.toMatch(/serial-of-the/);
  });

  it('one that can\'t be checked gets nothing, and Try again is there', async () => {
    const { s, asked, first } = await reconnects(mirror(), { serial: FIRST, fails: true });
    expect(asked.filter((c) => !reads.test(c))).toEqual([]);
    expect(first.close).toHaveBeenCalled();
    expect(s.store.state.setup).toMatchObject({ phase: 'settings', error: expect.stringMatching(/^Check the cable.*couldn't check which panel/) });
  });

  it.each([
    ['reports none now', FIRST, undefined],
    ['reported none before', undefined, FIRST],
    // the adb library's stand-in, vendor and product id: the same device in another USB mode has another one
    ['never reports one, and changed its USB mode', '18d1x4ee7', '18d1x4ee2'],
    ['only has a stand-in now', FIRST, '2207x0006'],
  ])('the same panel goes on when it %s', async (_, held, serial) => {
    const { s } = await reconnects(mirror(), { held, serial });
    expect(s.store.state.setup.phase).toBe('ha');
  });

  it('a new install in this session is compared with its own connection, not with an older one', async () => {
    const { s, again } = await reconnects(mirror(), { serial: OTHER });
    expect(s.store.state.setup).toMatchObject({ error: expect.stringMatching(/^Connect the panel you started with/) });
    // reinstalled: Android came back without a serial, then went away once more
    await s.handOver({ run: async () => { throw new Error('gone'); }, push: async () => {} });
    await again({ serial: OTHER });
    expect(s.store.state.setup.phase).toBe('ha');
  });
});

describe('a browser that won\'t keep the adb key', () => {
  it('says so, not that the USB port refused', async () => {
    const s = new StandardSession({
      standard: standardOfDevice(mirrorFrame), devices: { knownAdb: async () => mirror(), requestAdb: async () => mirror() },
      loadKey: async () => { throw new DOMException('Access is denied for this document.', 'SecurityError'); }, sleep: async () => {}, simulated: true,
    });
    await s.route('wifi');
    expect(s.store.state).toMatchObject({ screen: 'error', failure: { title: 'This browser won\'t let Kiln save its USB key', fix: expect.stringMatching(/store data/) } });
    expect(s.store.state.failure?.connectHelp).toBeFalsy();
  });
});

describe('Wi-Fi on a device that went off USB', () => {
  it('Try again connects to it again, then asks which Wi-Fi: a frame without touch always has a way on', async () => {
    const close = vi.fn(async () => {});
    // unplugged: every command and stream fails
    const gone: PanelShell & { close(): Promise<void> } = { run: async () => { throw new Error('transferOut: the device was disconnected'); }, push: async () => {}, openStream: async () => { throw new Error('closed'); }, close };
    const back = mirror();
    let known: PanelShell = gone;
    const s = new StandardSession({
      standard: { ...standardOfDevice(mirrorFrame), steps: ['wifi', 'home-assistant'] as StandardFrame['steps'] },
      devices: { knownAdb: async () => known, requestAdb: async () => known },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
    });
    await s.handOver(gone);
    expect(s.store.state.setup).toMatchObject({ phase: 'wifi', unreachable: true });
    known = back; // plugged in again: the browser has it
    await s.click('wifi', () => s.wifi()); // the step's Try again
    expect(close).toHaveBeenCalled();
    expect(s.store.state.setup).toMatchObject({ phase: 'wifi' });
    expect((s.store.state.setup as { unreachable?: boolean }).unreachable).toBeFalsy();
  });
});

describe('Try again', () => {
  it('goes back to the set-up step that stopped, not to the App step', async () => {
    const p = withAppStreams(new FakeMirror({ kiosk: 'none' }), { online: true, radio: false, panes: { cards: [{ id: 'assist', title: 'Voice', detail: 'Assist and timers', on: true }] } });
    const s = on(standardOfDevice(mirrorFrame), p);
    await s.handOver(p);
    await s.panes();
    expect(s.store.state.setup.phase).toBe('panes');
    // the app stopped answering there
    (s as unknown as { fail(at: number, e: unknown, installed: boolean): void }).fail(3, new Error('Glassworks isn\'t answering.'), true);
    expect(s.store.state.screen).toBe('error');
    await s.click('resume', () => s.route('resume'));
    expect(s.store.state).toMatchObject({ screen: 'setup', setup: { phase: 'panes' } });
  });
});

describe('Done twice', () => {
  it('a read the earlier Done started doesn\'t land on the later one', async () => {
    const p = mirror();
    let call = 0;
    const f = {
      ...standardOfDevice(mirrorFrame),
      updates: async () => (++call === 1
        ? new Promise<{ state: string; log: string }>((r) => setTimeout(() => r({ state: 'on', log: 'first' }), 50))
        : { state: 'unknown', log: 'second' }),
    };
    const s = on(f, p);
    await s.handOver(p);
    s.finish();
    s.finish();
    await new Promise((r) => setTimeout(r, 100));
    expect(s.store.state.done?.updates).toEqual(f.silent.unknown);
  });
});
