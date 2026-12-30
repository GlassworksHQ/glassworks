// @vitest-environment jsdom
// The standard flow's session (#621) on its own: it follows the frame's declared steps, not only on the rail, and a
// session the registry replaced lets go of a device that answers late.
import { AdbAuthTimeout, AdbBusy, KeyStorageError, type PanelShell } from '@glassworks/adb';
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
    const dead: PanelShell & { close(): Promise<void>; serial: string } = {
      serial: 'the-same',
      run: async (_cmd, signal) => new Promise((_, reject) => signal?.addEventListener('abort', () => reject(signal.reason))),
      push: async () => {},
      close,
    };
    const fresh = Object.assign(mirror(), { serial: 'the-same' });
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

describe('a device that went away and came back', () => {
  type Device = PanelShell & { close(): Promise<void>; serial?: string };
  interface Kind { frameId?: string; serial?: string; fails?: boolean }
  const FIRST = 'serial-of-the-first', OTHER = 'serial-of-the-other';
  const reads = /^(getprop |pm list packages$|true$)/;

  /** A session on a device with [held]'s serial that stopped answering. `plug` puts another one on the cable. */
  async function lost(o: { held?: string; session?: typeof StandardSession; changed?: boolean } = {}) {
    const asked: string[] = [];
    const closed: Device[] = [];
    let gone = false;
    const wrap = (x: Kind, log: string[]): Device => {
      const p = mirror();
      const d: Device = {
        ...p,
        serial: x.serial,
        close: async () => { closed.push(d); },
        push: async (...a) => { log.push('push'); return p.push(...a); },
        openStream: async (service) => { log.push(service); return p.openStream!(service); },
        run: async (cmd, signal) => {
          log.push(cmd);
          if (x.fails) throw new Error('raw: closed');
          return x.frameId && cmd === 'getprop ro.glassworks.frame.id' ? { out: x.frameId, code: 0 } : p.run(cmd, signal);
        },
      };
      return d;
    };
    const held = wrap({ serial: 'held' in o ? o.held : FIRST }, []);
    const run = held.run;
    held.run = async (cmd, signal) => { if (gone) throw new DOMException('The device was disconnected.', 'NetworkError'); return run(cmd, signal); };
    let known: Device | undefined;
    const requestAdb = vi.fn(async () => known!);
    const s = new (o.session ?? StandardSession)({
      standard: { ...standardOfDevice(mirrorFrame), steps: ['set-up', 'home-assistant'] as StandardFrame['steps'] },
      devices: { knownAdb: async () => known, requestAdb },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
    });
    s.asks.open = (_, action) => action();
    await s.handOver(held);
    gone = true;
    return {
      s, asked, closed, requestAdb,
      plug: (x: Kind) => { asked.length = 0; known = wrap(x, asked); return known; },
      app: () => s.installApp({ clock24: true, keyboard: false }),
      /** A later step stopped; Try again. */
      retry: async () => {
        (s as unknown as { fail(at: number, e: unknown, installed: boolean): void }).fail(3, new Error('gone'), true);
        return s.route('home-assistant');
      },
      question: async () => { await vi.waitFor(() => { expect(s.store.state.samePanel).toBeDefined(); }); return s.store.state.samePanel; },
    };
  }

  describe.each(['app', 'retry'] as const)('on %s', (way) => {
    const go = (t: Awaited<ReturnType<typeof lost>>) => (way === 'app' ? t.app() : t.retry());

    it('another frame gets nothing but the question what it is, and the wrong-device message shows', async () => {
      const t = await lost();
      const p = t.plug({ frameId: 'aqara-s1-plus', serial: OTHER });
      await go(t);
      expect(t.asked.length).toBeGreaterThan(0);
      expect(t.asked.filter((c) => !reads.test(c))).toEqual([]);
      expect(t.closed).toContain(p);
      expect(t.s.store.state.wrongFrame).toMatchObject({ id: 'aqara-s1-plus' });
      // the first device has the app: "nothing was changed" would be wrong
      t.s.dismissWrongFrame();
      expect(t.s.store.state).toMatchObject({ screen: 'error', failure: { happened: 'The new software is already on your panel.' } });
    });

    it('a device with another serial is another one: nothing goes to it, until the first is back', async () => {
      const t = await lost();
      const p = t.plug({ serial: OTHER });
      const work = go(t);
      expect(await t.question()).toBe('other');
      expect(t.asked.filter((c) => !reads.test(c))).toEqual([]);
      const still = t.plug({ serial: OTHER }); // Try again, with the same one: the browser's list
      t.s.answerSamePanel('again');
      await vi.waitFor(() => { expect(t.requestAdb).toHaveBeenCalled(); });
      expect(await t.question()).toBe('other');
      expect(t.asked.filter((c) => !reads.test(c))).toEqual([]);
      t.plug({ serial: FIRST });
      t.s.answerSamePanel('again');
      await work;
      expect(t.s.store.state.setup.phase).toBe('ha');
      expect(t.closed).toEqual(expect.arrayContaining([p, still]));
      expect(JSON.stringify(t.s.store.state)).not.toMatch(/serial-of-the/);
    });

    it.each([
      ['none, though the first had one', FIRST, undefined],
      ['the adb library\'s stand-in for none', FIRST, '2207x0006'],
      ['one, though the first had none', undefined, OTHER],
      ['none, as the first', undefined, undefined],
      ['a stand-in, as the first', '18d1x4ee7', '18d1x4ee2'],
    ])('a device with %s may be the first or not, whatever frame it names: Kiln asks', async (_, held, serial) => {
      for (const frameId of [undefined, 'lululemon-mirror']) {
        const t = await lost({ held });
        const p = t.plug({ serial, frameId });
        const work = go(t);
        expect(await t.question()).toBe('unsure');
        expect(t.asked.filter((c) => !reads.test(c))).toEqual([]);
        t.s.answerSamePanel('again');
        await vi.waitFor(() => { expect(t.closed).toContain(p); });
        expect(await t.question()).toBe('unsure');
        t.s.answerSamePanel('same');
        await work;
        expect(t.s.store.state.setup.phase).toBe('ha');
      }
    });

    it('one that can\'t be checked gets nothing, and the log has why', async () => {
      const t = await lost();
      const p = t.plug({ serial: FIRST, fails: true });
      await go(t);
      expect(t.asked.filter((c) => !reads.test(c))).toEqual([]);
      expect(t.closed).toContain(p);
      expect(JSON.stringify(t.s.store.state)).toMatch(/Check the cable, then try again\. Kiln couldn't check which panel/);
      expect(t.s.store.state.log.join('\n')).toMatch(/raw: closed/);
    });

    it('the lost connection is closed before the next one opens', async () => {
      const t = await lost();
      const order: string[] = [];
      const held = (t.s as unknown as { panel: Device }).panel;
      held.close = async () => { await new Promise((r) => { setTimeout(r, 20); }); order.push('closed'); };
      const devices = (t.s as unknown as { sd: { devices: { knownAdb(): Promise<unknown> } } }).sd.devices;
      const known = devices.knownAdb;
      devices.knownAdb = async () => { order.push('open'); return known(); };
      t.plug({ serial: FIRST });
      await go(t);
      expect(order).toEqual(['closed', 'open']);
    });

    it('a session closed at the question lets the device go and does nothing more', async () => {
      const t = await lost();
      const p = t.plug({ serial: OTHER });
      const work = go(t);
      await t.question();
      t.s.close();
      await work;
      expect(t.closed).toContain(p);
      expect(t.asked.filter((c) => !reads.test(c))).toEqual([]);
    });
  });

  it('another program holding the device is what the error says, not the cable', async () => {
    const t = await lost();
    (t.s as unknown as { sd: { devices: { knownAdb(): Promise<unknown> } } }).sd.devices.knownAdb = async () => { throw new AdbBusy(); };
    await t.app();
    const shown = JSON.stringify(t.s.store.state.setup);
    expect(shown).toMatch(/Close any other Kiln tab/);
  });

  it('a device that stays silent is waited for once, then the browser\'s list opens', async () => {
    const t = await lost();
    const silent = vi.fn(async () => { throw new AdbAuthTimeout(); });
    t.plug({ serial: FIRST });
    (t.s as unknown as { sd: { devices: { knownAdb(): Promise<unknown> } } }).sd.devices.knownAdb = silent;
    await t.app();
    expect(silent).toHaveBeenCalledTimes(1);
    expect(t.requestAdb).toHaveBeenCalledTimes(1);
    expect(t.s.store.state.setup.phase).toBe('ha');
    expect(JSON.stringify(t.s.store.state)).not.toMatch(/Check the cable/);
  });

  it('after "Try another device" on the App step, the app still goes only to the first', async () => {
    const appStep = vi.fn(async () => ({}));
    class Installing extends StandardSession { protected override appStep = appStep; } // as wizard/session.ts
    expect(Object.getOwnPropertyNames(Session.prototype)).toContain('appStep');
    expect(Object.getOwnPropertyNames(Session.prototype)).not.toContain('installApp');
    const t = await lost({ session: Installing });
    t.plug({ frameId: 'aqara-s1-plus', serial: OTHER });
    await t.app();
    t.s.dismissWrongFrame();
    t.plug({ serial: OTHER }); // this frame's, but not the first
    const work = t.s.route('resume');
    expect(await t.question()).toBe('other');
    expect(appStep).not.toHaveBeenCalled();
    t.plug({ serial: FIRST });
    t.s.answerSamePanel('again');
    await work;
    await t.app();
    expect(appStep).toHaveBeenCalledTimes(1);
  });

  it('a new install in this session is compared with its own connection, not with an older one', async () => {
    const t = await lost();
    const away = async () => { throw new Error('gone'); };
    await t.s.handOver({ run: away, push: async () => {}, serial: OTHER } as PanelShell);
    t.plug({ serial: OTHER });
    await t.app();
    expect(t.s.store.state.setup.phase).toBe('ha');
  });

  it('nothing says "nothing was changed" once something was, and still does before', async () => {
    const s = new StandardSession({
      standard: standardOfDevice(mirrorFrame), devices: { knownAdb: async () => Object.assign(mirror(), { run: async (c: string) => ({ out: c.includes('frame.id') ? 'aqara-s1-plus' : '', code: 0 }) }), requestAdb: async () => mirror() },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
    });
    await s.route('wifi');
    s.dismissWrongFrame();
    expect(s.store.state.failure).toMatchObject({ happened: 'Nothing was changed.' });
  });
});

describe('what set-up was still trying when the person left', () => {
  it('never replaces the screen that came after it, nor where Try again goes', async () => {
    vi.useFakeTimers();
    try {
      let gone = false;
      const p = mirror();
      const panel: PanelShell = { ...p, run: async (c, x) => { if (gone) throw new Error('gone'); return c.startsWith('grep -c') ? { out: '1\n', code: 0 } : p.run(c, x); }, openStream: async (x) => { if (gone) throw new Error('gone'); return p.openStream!(x); } };
      const s = new StandardSession({
        standard: { ...standardOfDevice(mirrorFrame), steps: ['set-up', 'home-assistant'] as StandardFrame['steps'] },
        devices: { knownAdb: async () => panel, requestAdb: async () => panel }, loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never,
      });
      await s.handOver(panel);
      void s.homeAssistant();
      await vi.advanceTimersByTimeAsync(1000);
      expect(s.store.state.setup.phase).toBe('ha');
      gone = true;
      (s as unknown as { steps: { channel: { close(): Promise<void>; getState(): Promise<never> } } }).steps.channel.getState = async () => { throw new Error('gone'); };
      await vi.advanceTimersByTimeAsync(3500); // the poll noticed, and is reconnecting
      s.store.dispatch({ type: 'go', screen: 'undo', flow: 'undo' });
      await vi.advanceTimersByTimeAsync(120_000);
      expect(s.store.state.screen).toBe('undo');
      expect((s as unknown as { stopped?: string }).stopped).toBeUndefined();
      s.close();
    } finally { vi.useRealTimers(); }
  });
});

describe('a browser that won\'t keep the adb key', () => {
  it('says so, not that the USB port refused', async () => {
    const s = new StandardSession({
      standard: standardOfDevice(mirrorFrame), devices: { knownAdb: async () => mirror(), requestAdb: async () => mirror() },
      loadKey: async () => { throw new KeyStorageError(new DOMException('Access is denied for this document.', 'SecurityError')); }, sleep: async () => {}, simulated: true,
    });
    await s.route('wifi');
    expect(s.store.state).toMatchObject({ screen: 'error', failure: { title: 'This browser won\'t let Kiln save its USB key', fix: expect.stringMatching(/store data/) } });
    expect(s.store.state.failure?.connectHelp).toBeFalsy();
    expect(s.store.state.log.join('\n')).toMatch(/Access is denied for this document/);
  });

  it('doesn\'t blame site data for a damaged key', async () => {
    const s = new StandardSession({
      standard: standardOfDevice(mirrorFrame), devices: { knownAdb: async () => mirror(), requestAdb: async () => mirror() },
      loadKey: async () => { throw new Error('The saved ADB key is damaged.'); }, sleep: async () => {}, simulated: true,
    });
    await s.route('wifi');
    expect(s.store.state).toMatchObject({ screen: 'error', failure: { raw: 'The saved ADB key is damaged.' } });
    expect(JSON.stringify(s.store.state.failure)).not.toMatch(/store data/);
  });
});

describe('Wi-Fi on a device that went off USB', () => {
  it('Try again connects to it again, then asks which Wi-Fi: a frame without touch always has a way on', async () => {
    const close = vi.fn(async () => {});
    // unplugged: every command and stream fails
    const gone: PanelShell & { close(): Promise<void>; serial: string } = { serial: 'the-same', run: async () => { throw new Error('transferOut: the device was disconnected'); }, push: async () => {}, openStream: async () => { throw new Error('closed'); }, close };
    const back = Object.assign(mirror(), { serial: 'the-same' });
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

describe('a newer app that the App step kept', () => {
  it('is named on Done', async () => {
    // a frame whose install is through already: its App step only applies the settings, and the app stays the one it is
    const tablet = mirror();
    const handed = on(standardOfDevice(mirrorFrame), tablet);
    await handed.handOver(tablet, { keptNewer: '1.4.0' });
    await handed.installApp({ clock24: true, keyboard: false });
    expect(handed.store.state.setup.phase).toBe('wifi');
    handed.finish();
    expect(handed.store.state.done).toMatchObject({ keptNewer: '1.4.0' });

    class Kept extends StandardSession { protected override appStep = async () => ({ keptNewer: '1.4.0' }); }
    const p = mirror();
    const s = new Kept({
      standard: { ...standardOfDevice(mirrorFrame), steps: ['set-up', 'home-assistant'] }, devices: { knownAdb: async () => p, requestAdb: async () => p },
      loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {}, simulated: true,
    });
    await s.handOver(p);
    await s.installApp({ clock24: true, keyboard: false });
    s.finish();
    expect(s.store.state.done).toMatchObject({ keptNewer: '1.4.0' });
    s.close();
  });
});
