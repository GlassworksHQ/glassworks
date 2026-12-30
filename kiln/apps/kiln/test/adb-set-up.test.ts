// Set-up over adb runs on any device that has Glassworks, with no wizard session around it: Wi-Fi over Improv, then Home
// Assistant over the app's setup channel, then Done. (The wizard's Session runs it for the S1; a device frame's page
// can run it after its own install.)
import type { PanelShell } from '@glassworks/adb';
import { IMPROV_SOCKET } from '@glassworks/app-adb';
import { PacketReader, PacketType, Rpc, State, frame as packet, type ByteStream } from '@glassworks/improv-serial';
import { SETUP_SOCKET } from '@glassworks/setup-channel';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AdbSetUp } from '../src/setup/adbSetUp';
import { simulatedPanel } from '../src/wizard/demo';
import type { Setup } from '../src/wizard/state';
import { demoFrame } from './s1-frame';

function setUp(online: boolean) {
  const panel = simulatedPanel(demoFrame, false, online);
  let setup: Setup = { phase: 'waiting', note: '' };
  let done = false;
  const s = new AdbSetUp({
    panel: () => panel,
    phase: () => setup,
    show: (x) => { setup = x; },
    here: () => true,
    done: () => { done = true; },
    unreachable: (e) => { throw e ?? new Error('unreachable'); },
    app: async () => ({ code: 500 }),
    appName: 'Glassworks',
    wifiName: async () => ({ ssid: 'Home Net' }),
    click: async (_, run) => { await run(); },
    note: () => {},
    lid: () => new AbortController().signal,
    sleep: async () => {},
    openTab: () => null,
    simulated: true,
  });
  return { s, setup: () => setup, done: () => done };
}

describe('set-up over adb, on its own', () => {
  it('a device already on Wi-Fi says so, with its network', async () => {
    const t = setUp(true);
    await t.s.wifi();
    expect(t.setup()).toMatchObject({ phase: 'wifi', on: { ip: '192.0.2.50', ssid: 'Home Net' } });
    expect(t.s.ip).toBe('192.0.2.50');
    t.s.close();
  });

  it('one that isn\'t lists the networks it can see', async () => {
    const t = setUp(false);
    await t.s.wifi();
    await new Promise((r) => setTimeout(r, 1000)); // the simulated scan answers over its own timers
    expect(t.setup()).toMatchObject({ phase: 'wifi' });
    expect((t.setup() as Extract<Setup, { phase: 'wifi' }>).networks?.map((n) => n.ssid)).toContain('Home Net');
    t.s.close();
  });

  it('goes on to Home Assistant over the setup channel, and finish is Done', async () => {
    const t = setUp(true);
    await t.s.homeAssistant();
    expect(t.setup().phase).toBe('ha');
    t.s.finish();
    expect(t.done()).toBe(true);
    t.s.close();
  });
});

describe('set-up over adb, when the app doesn\'t answer as hoped', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  /** A device on Old Net. `join`: what the app does with a new network. */
  function device(join: 'refuses' | 'says nothing' | 'joins, says nothing', o: { setup?: 'silent' | 'stalls' } = {}) {
    let on = 'Old Net';
    let setup: Setup = { phase: 'wifi', status: '', on: { ip: '192.0.2.50', ssid: 'Old Net' } };
    const failed: unknown[] = [];
    const done = vi.fn();
    const io = (write: (d: Uint8Array, send: (p: Uint8Array) => void) => void): ByteStream => {
      let cb: (d: Uint8Array) => void = () => {};
      return { onData: (f) => { cb = f; }, close: async () => {}, write: async (d) => { write(d, (p) => { setTimeout(() => { cb(p); }, 10); }); } };
    };
    const panel: PanelShell = {
      run: async () => ({ out: '1\n', code: 0 }),
      push: async () => {},
      openStream: async (service) => {
        if (service === SETUP_SOCKET) return o.setup === 'stalls' ? new Promise<never>(() => {}) : io(() => {});
        expect(service).toBe(IMPROV_SOCKET);
        return io((d, send) => {
          for (const p of new PacketReader().push(d)) {
            if (p.data[0] === Rpc.RequestState) send(packet(PacketType.State, Uint8Array.of(State.Provisioned)));
            if (p.data[0] === Rpc.WifiSettings) {
              if (join === 'refuses') send(packet(PacketType.Error, Uint8Array.of(3)));
              if (join === 'joins, says nothing') on = 'New Net';
            }
          }
        });
      },
    };
    const s = new AdbSetUp({
      panel: () => panel, phase: () => setup, show: (x) => { setup = x; }, here: () => !failed.length, done,
      unreachable: (e) => { failed.push(e); }, app: async () => undefined, appName: 'Glassworks', wifiName: async () => ({ ssid: on }),
      click: async (_, run) => { await run(); }, note: () => {}, sleep: (ms) => new Promise((r) => { setTimeout(r, ms); }), openTab: () => null,
      lid: (ms = 8000) => { const ac = new AbortController(); setTimeout(() => { ac.abort(); }, ms); return ac.signal; },
    });
    return { s, done, failed, setup: () => setup, settle: async (w: Promise<void>) => { await vi.advanceTimersByTimeAsync(300_000); await w; } };
  }

  it.each([
    ['refuses', 'err'], ['says nothing', 'err'], ['joins, says nothing', 'ok'],
  ] as const)('changing Wi-Fi when the app %s ends in %s: being on the old network isn\'t joining the new one', async (how, step) => {
    const t = device(how);
    await t.settle((async () => {
      const inner = t.s as unknown as { improv?: unknown; openImprov(): Promise<unknown> };
      inner.improv = await inner.openImprov();
      await t.s.joinWifi('New Net', 'made-up');
    })());
    expect(t.setup()).toMatchObject({ phase: 'wifi', joining: { ssid: 'New Net', step } });
    expect(t.s.wifiSsid).toBe(step === 'ok' ? 'New Net' : undefined);
    t.s.close();
  });

  it.each(['silent', 'stalls'] as const)('Home Assistant on an app whose set-up channel %s ends in an error, never in Done', async (setup) => {
    const t = device('refuses', { setup });
    await t.settle(t.s.homeAssistant());
    expect(t.done).not.toHaveBeenCalled();
    expect(t.failed).toHaveLength(1);
    t.s.close();
  });
});
