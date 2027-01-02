import { describe, expect, it, vi } from 'vitest';
import type { ByteStream } from '@glassworks/improv-serial';
import { kilnSignInUrl, openSignInWindow, SetupChannel, validHaUrl, type SetupState } from '../src/channel';

const base: SetupState = {
  ip: '192.168.1.50',
  ha: { discovered: 'http://homeassistant.local:8123', url: '', signedIn: false, signinUrl: 'http://192.168.1.50:8099/signin' },
  radio: { mode: 'off', status: 'Off', helper: false, options: [{ id: 'off', label: 'Off', detail: '' }] },
};

/** The app's side: JSON lines, replies echo the id, pushes state events. */
function fakeApp(): ByteStream & { sent: object[]; push(o: object): void } {
  let cb: (c: Uint8Array) => void = () => {};
  const state = structuredClone(base);
  const self = {
    sent: [] as object[],
    onData: (f: (c: Uint8Array) => void) => { cb = f; },
    close: async () => {},
    push: (o: object) => cb(new TextEncoder().encode(`${JSON.stringify(o)}\n`)),
    write: async (d: Uint8Array) => {
      for (const line of new TextDecoder().decode(d).split('\n').filter(Boolean)) {
        const m = JSON.parse(line);
        self.sent.push(m);
        if (m.op === 'set_radio' && !state.radio.helper && m.mode !== 'off') { queueMicrotask(() => self.push({ id: m.id, ok: false, error: 'needs the root helper' })); continue; }
        if (m.op === 'set_ha') state.ha.url = m.url;
        if (m.op === 'ha.set_dashboard') state.ha.dashboard = m.dashboard;
        if (m.op === 'wifi.join' && state.online) { queueMicrotask(() => self.push({ id: m.id, ok: false, error: 'The panel is on a network already.' })); continue; }
        if (m.op === 'wifi.scan') { queueMicrotask(() => self.push({ id: m.id, ok: true, state, networks: [{ ssid: 'Example-WiFi', rssi: -50, secure: true }] })); continue; }
        if (m.op === 'set_online') { state.online = true; continue; }
        // reply split across two chunks, to exercise line reassembly
        const out = new TextEncoder().encode(`${JSON.stringify({ id: m.id, ok: true, state })}\n`);
        queueMicrotask(() => { cb(out.subarray(0, 7)); cb(out.subarray(7)); });
      }
    },
  };
  return self;
}

describe('setup channel', () => {
  it('state, set_ha round trip; replies matched by id', async () => {
    const app = fakeApp();
    const c = new SetupChannel(app);
    expect((await c.getState()).ha.discovered).toBe('http://homeassistant.local:8123');
    expect((await c.setHa('http://ha.local:8123')).ha.url).toBe('http://ha.local:8123');
    expect(app.sent).toEqual([{ id: 1, op: 'state' }, { id: 2, op: 'set_ha', url: 'http://ha.local:8123' }]);
  });

  it('hints at the first visible dashboard without sending its label or requiring an answer with outlines', async () => {
    const app = fakeApp();
    const c = new SetupChannel(app);
    expect((await c.getState(23)).ha.outlines).toBeUndefined();
    expect(app.sent).toEqual([{ id: 1, op: 'state', firstDashboard: 23 }]);
    app.push({ event: 'state', state: { ...base, ha: { ...base.ha, outlines: { 23: ['dg', '2m'] } } } });
    expect(c.state?.ha.outlines?.[23]).toEqual(['dg', '2m']);
  });

  it('errors come back as rejections; pushed events update the state', async () => {
    const app = fakeApp();
    const c = new SetupChannel(app);
    await expect(c.setRadio('zigbee_tcp')).rejects.toThrow(/root helper/);
    const seen: boolean[] = [];
    c.onState = (s) => seen.push(s.ha.signedIn);
    app.push({ event: 'state', state: { ...base, ha: { ...base.ha, signedIn: true } } });
    expect(seen).toEqual([true]);
    expect(c.state?.ha.signedIn).toBe(true);
  });

  it('thread_join starts the join; its progress comes in pushed states', async () => {
    const app = fakeApp();
    const c = new SetupChannel(app);
    await c.joinThread();
    expect(app.sent).toEqual([{ id: 1, op: 'radio.thread_join' }]);
    app.push({ event: 'state', state: { ...base, radio: { ...base.radio, mode: 'thread_router', threadJoin: { phase: 'joined', role: 'child' } } } });
    expect(c.state?.radio.threadJoin).toEqual({ phase: 'joined', role: 'child' });
  });

  it('radio.answer asks nothing of the radio, and an older app is told nothing for it', async () => {
    const answer = async (radio: Partial<SetupState['radio']>, old: boolean, error = `Unknown request 'radio.answer'.`) => {
      const sent: string[] = [];
      let cb: (c: Uint8Array) => void = () => {};
      const c = new SetupChannel({
        onData: (f) => { cb = f; }, close: async () => {},
        write: async (d) => {
          const m = JSON.parse(new TextDecoder().decode(d));
          sent.push(m.mode ? `${m.op} ${m.mode}` : m.op);
          const r = old && m.op === 'radio.answer' ? { id: m.id, ok: false, error } : { id: m.id, ok: true, state: { ...base, radio: { ...base.radio, ...radio } } };
          queueMicrotask(() => cb(new TextEncoder().encode(`${JSON.stringify(r)}\n`)));
        },
      });
      await c.answerRadio().catch((e: Error) => sent.push(e.message));
      return sent;
    };
    expect(await answer({ mode: 'thread', answered: false }, false)).toEqual(['radio.answer']);
    // An older app is told nothing at all, in Off either: a role on its way there says "Off, not answered" too.
    for (const radio of [{ mode: 'off', answered: false }, { mode: 'thread', answered: false }, { mode: 'off', answered: true }, { mode: 'off' }]) {
      expect(await answer(radio, true)).toEqual(['radio.answer', 'state']);
    }
    expect(await answer({}, true, 'Pair with the panel first.')).toEqual(['radio.answer', 'Pair with the panel first.']);
  });

  it('panes.change names only what was changed, and an older app gets the whole list with the radio left alone', async () => {
    const change = async (changed: Record<string, boolean>, old: boolean) => {
      const sent: string[] = [];
      let cb: (c: Uint8Array) => void = () => {};
      const panes = [['assist', true], ['sendspin', false], ['radio', false]].map(([id, on]) => ({ id: String(id), title: '', detail: '', on: !!on }));
      const c = new SetupChannel({
        onData: (f) => { cb = f; }, close: async () => {},
        write: async (d) => {
          const m = JSON.parse(new TextDecoder().decode(d));
          if (m.op !== 'state') sent.push(`${m.op} +${m.on}${m.off === undefined ? '' : ` -${m.off}`}`);
          const r = old && m.op === 'panes.change' ? { id: m.id, ok: false, error: `Unknown request 'panes.change'.` } : { id: m.id, ok: true, state: { ...base, panes } };
          queueMicrotask(() => cb(new TextEncoder().encode(`${JSON.stringify(r)}\n`)));
        },
      });
      await c.changePanes(changed);
      return sent;
    };
    expect(await change({}, false)).toEqual(['panes.change + -']);
    expect(await change({ sendspin: true, assist: false, radio: false }, false)).toEqual(['panes.change +sendspin -assist,radio']);
    // "on" asks nothing of an older app's radio; off the list it would turn off a role that only waits for its agent.
    expect((await change({}, true)).at(-1)).toBe('panes.set +assist,radio');
    expect((await change({ sendspin: true, assist: false }, true)).at(-1)).toBe('panes.set +sendspin,radio');
    expect((await change({ radio: true }, true)).at(-1)).toBe('panes.set +assist,radio');
    expect((await change({ radio: false }, true)).at(-1)).toBe('panes.set +assist');
  });

  it('wifi.scan answers with the networks; wifi.join sends the network and is refused while online', async () => {
    const app = fakeApp();
    const c = new SetupChannel(app);
    expect(await c.scanWifi()).toEqual([{ ssid: 'Example-WiFi', rssi: -50, secure: true }]);
    await c.joinWifi('Example-WiFi', 'correct horse');
    expect(app.sent).toEqual([{ id: 1, op: 'wifi.scan' }, { id: 2, op: 'wifi.join', ssid: 'Example-WiFi', password: 'correct horse' }]);
    await app.write(new TextEncoder().encode(`${JSON.stringify({ op: 'set_online' })}\n`));
    await expect(c.joinWifi('Example-WiFi', 'correct horse')).rejects.toThrow(/on a network/);
  });

  it('validates addresses', () => {
    expect(validHaUrl('http://homeassistant.local:8123')).toBe(true);
    expect(validHaUrl('https://ha.example.com/dash')).toBe(true);
    expect(validHaUrl('homeassistant.local')).toBe(false);
    expect(validHaUrl("http://x'; reboot")).toBe(false);
  });

  it('allows three minutes for one install request with every selected id', async () => {
    vi.useFakeTimers();
    try {
      const app = fakeApp();
      const channel = new SetupChannel({ ...app, write: async (d) => { app.sent.push(JSON.parse(new TextDecoder().decode(d))); } });
      const result = channel.installShards(['photos', 'intercom']);
      expect(app.sent).toEqual([{ id: 1, op: 'shards.install', ids: ['photos', 'intercom'] }]);
      const settled = vi.fn();
      const checked = result.catch(settled);
      await vi.advanceTimersByTimeAsync(179_999);
      expect(settled).not.toHaveBeenCalled();
      await vi.advanceTimersByTimeAsync(1);
      await checked;
      expect(settled).toHaveBeenCalledWith(expect.objectContaining({ message: expect.stringContaining('shards.install') }));
    } finally {
      vi.useRealTimers();
    }
  });

  it('ha.set_dashboard sends the chosen dashboard label and updates state', async () => {
    const app = fakeApp();
    const c = new SetupChannel(app);
    const st = await c.setDashboard('Tablet');
    expect(st.ha.dashboard).toBe('Tablet');
    expect(app.sent).toEqual([{ id: 1, op: 'ha.set_dashboard', dashboard: 'Tablet' }]);
  });
});

describe('Kiln\'s sign-in window (issue 453)', () => {
  it('goes to the panel\'s sign-in for Kiln, on the address the panel gave', () => {
    expect(kilnSignInUrl('http://192.0.2.10:8099/signin')).toBe('http://192.0.2.10:8099/signin/continue?then=kiln');
  });

  it('opens a pop-up, or a tab where the browser won\'t', () => {
    const win = {} as Window;
    const popup = vi.fn(() => win);
    expect(openSignInWindow(popup)).toBe(win);
    expect(popup).toHaveBeenCalledExactlyOnceWith('about:blank', 'glassworks-signin', expect.stringContaining('popup'));
    const tabOnly = vi.fn((_u: string, target: string) => (target === '_blank' ? win : null));
    expect(openSignInWindow(tabOnly)).toBe(win);
    expect(tabOnly).toHaveBeenLastCalledWith('about:blank', '_blank');
    expect(openSignInWindow(() => null)).toBeNull();
  });
});
