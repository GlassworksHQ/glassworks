// Kiln over USB signs the panel in to Home Assistant in a window it opens (issue 453): the panel's sign-in with
// then=kiln, whose last page closes that window, and Kiln moves on when the panel reports the sign-in, with no click.
import { SetupChannel, type SetupState } from '@glassworks/setup-channel';
import type { ByteStream } from '@glassworks/improv-serial';
import { describe, expect, it, vi } from 'vitest';
import { ChannelSetup } from '../src/setup/channelSetup';
import type { Setup } from '../src/wizard/state';

/** The panel over the channel; `signIn()` is HA's callback reaching it, which it announces as a state event. */
function panel() {
  let cb: (c: Uint8Array) => void = () => {};
  const st: SetupState = {
    ip: '192.0.2.10',
    ha: { discovered: 'http://homeassistant.local:8123', url: '', signedIn: false, signinUrl: 'http://192.0.2.10:8099/signin' },
    radio: { mode: 'off', status: 'Off', helper: true, options: [{ id: 'off', label: 'Off', detail: '' }] },
  };
  const send = (o: object) => queueMicrotask(() => cb(new TextEncoder().encode(`${JSON.stringify(o)}\n`)));
  const self = {
    st,
    /** set_ha answers only once this settles (a slow save). */
    setHaGate: undefined as Promise<void> | undefined,
    /** state answers only once this settles. */
    stateGate: undefined as Promise<void> | undefined,
    signIn: (dashboards?: string[]) => {
      st.ha.signedIn = true;
      if (dashboards) { st.ha.dashboards = dashboards; st.ha.dashboard = 'Default'; }
      send({ event: 'state', state: st });
    },
    shardError: undefined as string | undefined,
    asked: [] as { op: string; dashboard?: string }[],
    stream: {
      onData: (f: (c: Uint8Array) => void) => { cb = f; },
      close: async () => {},
      write: async (d: Uint8Array) => {
        for (const line of new TextDecoder().decode(d).split('\n').filter(Boolean)) {
          const m = JSON.parse(line);
          self.asked.push(m);
          if (m.op === 'state' && self.stateGate) { const r = { id: m.id, ok: true, state: st }; void self.stateGate.then(() => send(r)); continue; }
          if (m.op === 'set_ha') {
            st.ha.url = m.url;
            if (self.setHaGate) { const r = { id: m.id, ok: true, state: st }; void self.setHaGate.then(() => send(r)); continue; }
          }
          if (m.op === 'shards.install' && self.shardError) {
            send({ id: m.id, ok: false, error: self.shardError });
            continue;
          }
          if (m.op === 'ha.set_dashboard') st.ha.dashboard = m.dashboard;
          send({ id: m.id, ok: true, state: st });
        }
      },
    } satisfies ByteStream,
  };
  return self;
}

function kiln(p: ReturnType<typeof panel>) {
  let phase: Setup = { phase: 'waiting', note: '' };
  const win = { location: { href: 'about:blank' }, closed: false, close: vi.fn() } as unknown as { location: { href: string }; closed: boolean } & Window;
  const openTab = vi.fn(() => win);
  let opens = 0;
  const done = vi.fn();
  const steps = new ChannelSetup({
    open: async () => { opens++; const c = new SetupChannel(p.stream); await c.getState(); return c; },
    phase: () => phase,
    show: (s) => { phase = s; },
    here: () => true,
    has: () => true,
    done,
    unreachable: (e) => { throw e; },
    app: async () => undefined,
    openTab,
  });
  return { steps, win, openTab, phase: () => phase, opens: () => opens, done };
}

describe('Kiln\'s sign-in', () => {
  it.each(['/lovelace/0', '/ha', '/ha/', '/%68a', '/./', '//', '?next=/ha', '/#panel', '?', '#'])('rejects %s before a popup or a channel write', async (suffix) => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    const server = 'https://homeassistant.local:8123';
    const asked = p.asked.length;
    k.steps.signIn(server + suffix);
    expect(k.openTab).not.toHaveBeenCalled();
    expect(k.phase()).toMatchObject({ phase: 'ha', error: expect.stringContaining(server) });
    await k.steps.saveHa(server + suffix, 'Tablet');
    expect(p.asked).toHaveLength(asked);
    expect(p.st.ha.url).toBe('');
    k.steps.signIn(server + '/');
    expect(k.openTab).toHaveBeenCalledTimes(1);
    await vi.waitFor(() => { expect(p.st.ha.url).toBe(server + '/'); });
    k.steps.close();
  });

  // Unlike the LAN page, Kiln keeps the picker open while the sign-in tab travels
  // to the panel and back. The tab closing alone never proves a sign-in.
  for (const cut of ['address pending', 'redirected', 'callback saved', 'checking closure', 'state delivered']) {
    it(`sign-in tab closes [${cut}]`, async () => {
      vi.useFakeTimers();
      const p = panel();
      const k = kiln(p);
      const address = 'http://192.0.2.20:8123';
      try {
        await k.steps.homeAssistant();
        let release!: () => void;
        p.setHaGate = new Promise<void>(resolve => { release = resolve; });
        k.steps.signIn(address);
        if (cut === 'address pending') k.win.closed = true;
        release();
        await vi.advanceTimersByTimeAsync(0);
        if (cut !== 'address pending') expect(k.win.location.href).toMatch(/then=kiln$/);
        if (cut === 'callback saved') p.st.ha.signedIn = true; // no state event
        if (cut === 'state delivered') { p.signIn(); await vi.advanceTimersByTimeAsync(0); }
        k.win.closed = true;
        if (cut === 'checking closure') {
          p.stateGate = new Promise<void>(resolve => { release = resolve; });
          await vi.advanceTimersByTimeAsync(1000);
          p.signIn(); // callback lands while the final state read is pending
          await vi.advanceTimersByTimeAsync(0);
          release();
        }
        await vi.advanceTimersByTimeAsync(1000);
        expect(p.st.ha.url).toBe(address);
        if (cut === 'address pending' || cut === 'redirected') {
          expect(k.phase()).toMatchObject({ phase: 'ha', signingIn: false, note: expect.stringMatching(/closed before/) });
          k.steps.signIn(address);
          expect(k.openTab).toHaveBeenCalledTimes(2);
        } else {
          expect(k.phase()).toMatchObject({ phase: 'radio' });
          expect(p.st.ha.signedIn).toBe(true);
        }
        expect(p.asked.filter(m => m.op === 'set_ha')).toHaveLength(1);
      } finally { k.steps.close(); vi.useRealTimers(); }
    });
  }

  it.each([
    { panel: 'on a network without IPv4', online: true, ip: undefined, says: /IPv4/, not: /Wi-Fi/ },
    { panel: 'offline', online: false, ip: undefined, says: /Wi-Fi/, not: /IPv4/ },
    { panel: 'an older app, which never says whether it is on a network', online: undefined, ip: undefined, says: /Wi-Fi/, not: /IPv4/ },
    { panel: 'not ready, with an address', online: true, ip: '192.0.2.10', says: /Wi-Fi/, not: /IPv4/ },
  ])('says why there is no sign-in link: $panel', async ({ online, ip, says, not }) => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    // The network can change after this step opened: what counts is the answer to saving the address.
    p.st.online = online;
    p.st.ip = ip;
    delete p.st.ha.signinUrl;
    k.steps.signIn('http://[2001:db8::1]:8123');
    await vi.waitFor(() => { expect(k.phase()).toMatchObject({ phase: 'ha', signingIn: false, error: expect.stringMatching(says) }); });
    expect(k.phase()).not.toMatchObject({ error: expect.stringMatching(not) });
    expect(k.win.close).toHaveBeenCalled();
    expect(k.win.location.href).toBe('about:blank');
    // Its network gives it an address: Sign in works, with nothing to reload.
    p.st.online = true;
    p.st.ip = '192.0.2.10';
    p.st.ha.signinUrl = 'http://192.0.2.10:8099/signin';
    await k.steps.state();
    k.steps.signIn('http://[2001:db8::1]:8123');
    await vi.waitFor(() => { expect(k.win.location.href).toMatch(/then=kiln$/); });
    k.steps.close();
  });

  it('asks the panel once more before it says the address it knows of has no sign-in link', async () => {
    const p = panel();
    const url = 'http://192.0.2.20:8123';
    Object.assign(p.st, { online: true, ip: undefined });
    p.st.ha.url = url;
    delete p.st.ha.signinUrl;
    const k = kiln(p);
    await k.steps.homeAssistant();
    const reads = () => p.asked.filter(m => m.op === 'state').length;
    const before = reads();
    k.steps.signIn(url);
    await vi.waitFor(() => { expect(k.phase()).toMatchObject({ signingIn: false, error: expect.stringMatching(/IPv4/) }); });
    expect(reads()).toBe(before + 1);
    // An address from the network since, and no state from the panel yet.
    p.st.ip = '192.0.2.10';
    p.st.ha.signinUrl = 'http://192.0.2.10:8099/signin';
    k.steps.signIn(url);
    await vi.waitFor(() => { expect(k.win.location.href).toMatch(/then=kiln$/); });
    expect(p.asked.some(m => m.op === 'set_ha')).toBe(false);
    k.steps.close();
  });

  it('takes back that the window closed too early when the sign-in arrives after all', async () => {
    vi.useFakeTimers();
    const p = panel();
    const k = kiln(p);
    try {
      await k.steps.homeAssistant();
      k.steps.signIn('http://192.0.2.20:8123');
      await vi.advanceTimersByTimeAsync(0);
      k.win.closed = true;
      await vi.advanceTimersByTimeAsync(1000);
      expect(k.phase()).toMatchObject({ phase: 'ha', signingIn: false, note: expect.stringMatching(/closed before/) });
      p.signIn();
      await vi.advanceTimersByTimeAsync(0);
      expect(k.phase()).toMatchObject({ phase: 'ha', ha: { signedIn: true } });
      expect((k.phase() as { note?: string }).note).toBeUndefined();
    } finally { k.steps.close(); vi.useRealTimers(); }
  });

  it('opens its window inside the click and points it at the panel\'s sign-in for Kiln', async () => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    k.steps.signIn('http://192.0.2.20:8123');
    expect(k.openTab).toHaveBeenCalledTimes(1); // before any await: inside the click
    expect(k.phase()).toMatchObject({ phase: 'ha', signingIn: true, note: 'Sending the address to the panel…' });
    await vi.waitFor(() => expect(k.win.location.href).toBe('http://192.0.2.10:8099/signin/continue?then=kiln'));
    expect(k.phase()).toMatchObject({ note: expect.stringMatching(/window that opened.*moves on by itself/) });
    expect(p.st.ha.url).toBe('http://192.0.2.20:8123');
    k.steps.close();
  });

  it('moves on to the radio step when the panel reports the sign-in, with no click', async () => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    k.steps.signIn('http://192.0.2.20:8123');
    await vi.waitFor(() => expect(k.win.location.href).toMatch(/then=kiln$/));
    p.signIn();
    await vi.waitFor(() => expect(k.phase()).toMatchObject({ phase: 'radio' }));
    k.steps.close();
  });

  it('stays on Home Assistant after sign-in when custom dashboards exist, then saves the chosen dashboard on Continue', async () => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    k.steps.signIn('http://192.0.2.20:8123');
    await vi.waitFor(() => expect(k.win.location.href).toMatch(/then=kiln$/));
    p.signIn(['Default', 'Tablet', 'Energy']);
    await vi.waitFor(() => expect(k.phase()).toMatchObject({ phase: 'ha', ha: { signedIn: true, dashboards: ['Default', 'Tablet', 'Energy'] } }));
    await new Promise((r) => setTimeout(r, 10));
    expect(k.phase()).toMatchObject({ phase: 'ha' });
    await k.steps.saveHa('http://192.0.2.20:8123', 'Tablet');
    expect(p.asked.some((m) => m.op === 'ha.set_dashboard' && m.dashboard === 'Tablet')).toBe(true);
    expect(p.st.ha.dashboard).toBe('Tablet');
    expect(k.phase()).toMatchObject({ phase: 'radio' });
    k.steps.close();
  });

  it('waits for the engine choice even with only Default and sends both choices together', async () => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    k.steps.signIn('http://homeassistant.local:8123');
    await vi.waitFor(() => expect(k.win.location.href).toMatch(/then=kiln$/));
    p.st.ha.engine = 'browser';
    p.st.shards = [];
    p.signIn(['Default']);
    await vi.waitFor(() => expect(k.phase()).toMatchObject({ phase: 'ha', ha: { signedIn: true } }));
    await k.steps.saveHa(p.st.ha.url!, 'Default', 'vitro');
    expect(p.asked.filter((m) => m.op === 'ha.set_dashboard')).toEqual([
      expect.objectContaining({ dashboard: 'Default', engine: 'vitro' }),
    ]);
    expect(k.phase()).toMatchObject({ phase: 'radio' });
    k.steps.close();
  });

  it('keeps a failed install on Shards, retries only missing installs, then continues to Panes', async () => {
    const p = panel();
    p.st.shards = ['photos', 'intercom'].map((id) => ({ id, name: id, description: '', uses: [] }));
    p.st.panes = [{ id: 'assist', title: 'Voice', detail: '', on: true }];
    const k = kiln(p);
    await k.steps.homeAssistant();
    await k.steps.skipHa('');
    expect(k.phase()).toMatchObject({ phase: 'shards' });
    p.shardError = 'Could not download Intercom';
    const ids = ['photos', 'intercom'];
    const first = k.steps.installShards(ids);
    expect(k.phase()).toMatchObject({ phase: 'shards', busy: true });
    await first;
    expect(k.phase()).toMatchObject({ phase: 'shards', busy: false, error: p.shardError });
    p.shardError = undefined;
    p.st.shards.shift();
    await k.steps.installShards(ids);
    expect(p.asked.filter((m) => m.op === 'shards.install')).toEqual([
      expect.objectContaining({ ids }), expect.objectContaining({ ids: ['intercom'] }),
    ]);
    expect(k.phase()).toMatchObject({ phase: 'panes' });
    k.steps.close();
  });

  it('skips Shards without writing when nothing is selected', async () => {
    const p = panel();
    p.st.shards = [{ id: 'photos', name: 'Photos', description: '', uses: [] }];
    const k = kiln(p);
    await k.steps.homeAssistant();
    await k.steps.skipHa('');
    expect(k.phase()).toMatchObject({ phase: 'shards' });
    await k.steps.installShards([]);
    expect(p.asked.some((m) => m.op === 'shards.install')).toBe(false);
    expect(k.phase()).toMatchObject({ phase: 'radio' });
    k.steps.close();
  });

  it('a panel already signed in, with no sign-in from this page, waits for Continue', async () => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    p.signIn();
    await vi.waitFor(() => expect(k.phase()).toMatchObject({ phase: 'ha', ha: { signedIn: true } }));
    await new Promise((r) => setTimeout(r, 10));
    expect(k.phase()).toMatchObject({ phase: 'ha' });
    k.steps.close();
  });

  it('a window closed without a sign-in gives Sign in back', async () => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    k.steps.signIn('http://192.0.2.20:8123');
    await vi.waitFor(() => expect(k.win.location.href).toMatch(/then=kiln$/));
    k.win.closed = true; // cancelled, or closed by hand
    await vi.waitFor(() => expect(k.phase()).toMatchObject({ phase: 'ha', signingIn: false, note: expect.stringMatching(/closed before the panel was signed in/) }), { timeout: 3000 });
    k.steps.close();
  });

  it('a window the panel\'s last page closed moves on, as the sign-in is done', async () => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    k.steps.signIn('http://192.0.2.20:8123');
    await vi.waitFor(() => expect(k.win.location.href).toMatch(/then=kiln$/));
    p.st.ha.signedIn = true; // the callback stored the sign-in, then its page closed the window
    k.win.closed = true;
    await vi.waitFor(() => expect(k.phase()).toMatchObject({ phase: 'radio' }), { timeout: 3000 });
    k.steps.close();
  });

  it('back from a sign-in after the session closed does nothing more', async () => {
    const p = panel();
    const k = kiln(p);
    const back = k.steps.afterSignIn();
    k.steps.close(); // a new session took over while the state was being read
    await back;
    await new Promise((r) => setTimeout(r, 10));
    expect(k.opens()).toBe(1);
    expect(k.phase()).toEqual({ phase: 'waiting', note: '' });
  });

  it('a session closed while the address was saved points no window at the panel', async () => {
    const p = panel();
    let saved!: () => void;
    p.setHaGate = new Promise((r) => { saved = r; });
    const k = kiln(p);
    await k.steps.homeAssistant();
    k.steps.signIn('http://192.0.2.20:8123');
    k.steps.close(); // a new session took over
    saved();
    await new Promise((r) => setTimeout(r, 20));
    expect(k.win.location.href).toBe('about:blank');
    expect(k.win.close).toHaveBeenCalled();
  });

  it('the radio step\'s answer after the session closed shows nothing', async () => {
    const p = panel();
    const k = kiln(p);
    await k.steps.homeAssistant();
    const before = k.phase();
    let answered!: () => void;
    p.stateGate = new Promise((r) => { answered = r; });
    const radio = k.steps.radio();
    k.steps.close(); // a new session took over while the panel was being read
    answered();
    await radio;
    await new Promise((r) => setTimeout(r, 10));
    expect(k.phase()).toBe(before);
    expect(k.done).not.toHaveBeenCalled();
  });
});
