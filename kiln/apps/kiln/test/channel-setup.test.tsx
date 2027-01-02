// @vitest-environment jsdom
// The setup steps run over any setup channel, not only the wizard's adb one (#34): the same code and
// screens serve the panel's own page over the LAN, where an unpaired browser is refused every change.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { NOT_PAIRED, type PaneChanges, SetupChannel, type SetupState } from '@glassworks/setup-channel';
import type { ByteStream } from '@glassworks/improv-serial';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ChannelSetup, type SetupSteps } from '../src/setup/channelSetup';
import { HomeAssistant, Panes, Radio, RadioNext } from '../src/setup/steps';
import { LanPage } from '../src/lan/LanPage';
import { LanSession } from '../src/lan/lanSession';
import { CODE, fakePanel } from './faults/lanPanel';
import type { Setup } from '../src/wizard/state';
import v120 from './old-panels/1.2.0.json';

afterEach(() => cleanup());

const panelState: SetupState = {
  ip: '192.0.2.10',
  ha: { discovered: 'http://homeassistant.local:8123', url: '', signedIn: false, signinUrl: 'http://192.0.2.10:8099/signin' },
  radio: { mode: 'off', status: 'Off', helper: true, options: [{ id: 'off', label: 'Off', detail: '' }, { id: 'zigbee_tcp', label: 'Zigbee coordinator', detail: '' }] },
};

/** The panel's side of the channel: `state` always answers; a change answers only once `paired`. */
function lanPanel(o: { noRadio?: boolean } = {}) {
  let cb: (c: Uint8Array) => void = () => {};
  const st = structuredClone(panelState);
  if (o.noRadio) delete (st as Partial<typeof panelState>).radio; // a generic frame's state has no radio
  const self = {
    paired: false,
    /** The next write fails as a dropped connection would (no answer at all). */
    failNext: false,
    /** No answer to anything from now on. */
    gone: false,
    /** Why it says no to a radio mode. */
    refuses: undefined as string | undefined,
    asked: [] as string[],
    stream: {
      onData: (f: (c: Uint8Array) => void) => { cb = f; },
      close: async () => {},
      write: async (d: Uint8Array) => {
        if (self.gone) throw new Error('the connection dropped');
        if (self.failNext) { self.failNext = false; throw new Error('the connection dropped'); }
        for (const line of new TextDecoder().decode(d).split('\n').filter(Boolean)) {
          const m = JSON.parse(line);
          self.asked.push(m.op);
          let reply: object;
          if (m.op !== 'state' && !self.paired) reply = { id: m.id, ok: false, error: NOT_PAIRED };
          else if (m.op === 'set_radio' && self.refuses) reply = { id: m.id, ok: false, error: self.refuses };
          else {
            if (m.op === 'set_ha') st.ha.url = m.url;
            if (m.op === 'set_radio') st.radio.mode = m.mode;
            reply = { id: m.id, ok: true, state: st };
          }
          queueMicrotask(() => cb(new TextEncoder().encode(`${JSON.stringify(reply)}\n`)));
        }
      },
    } satisfies ByteStream,
  };
  return self;
}

function controller(panel: ReturnType<typeof lanPanel>, done = () => {}) {
  let phase: Setup = { phase: 'waiting', note: '' };
  const steps = new ChannelSetup({
    open: async () => { const c = new SetupChannel(panel.stream); await c.getState(); return c; },
    phase: () => phase,
    show: (s) => { phase = s; },
    here: () => true,
    done,
    unreachable: (e) => { throw e; },
    app: async () => undefined,
  });
  return { steps, phase: () => phase };
}

describe('the setup steps over the LAN', () => {
  it.each(['dashboard', 'panes'])('says where the panel is when the panel has no %s completion flag (#5290)', async step => {
    const p = fakePanel({ online: true });
    p.st.ha = { signedIn: true, url: 'http://homeassistant.local:8123' };
    if (step === 'dashboard') p.st.ha.engine = 'vitro';
    else p.st.panes = [{ id: 'assist', title: 'Voice', detail: '', on: true }];
    const page = new LanSession(p);
    await page.start();
    await page.showCode();
    await page.enterCode(CODE);
    const view = page.state.view;
    if (view.at !== 'setup' || view.setup.phase !== 'ha') throw new Error('Expected Home Assistant');
    const ui = render(<HomeAssistant busy={false} steps={page} setup={view.setup} />);
    expect(screen.getByText(/kept what you've set so far/)).toBeTruthy();
    ui.rerender(<HomeAssistant busy={false} steps={page} setup={{ ...view.setup, error: 'Not this one' }} />);
    expect(screen.getByRole('alert').textContent).toBe('Not this one');
    expect(screen.queryByText(/kept what you've set so far/)).toBeNull();
    ui.unmount();
    await page.finish();
  });

  it('an unpaired browser reads the state, and is told to pair when it changes something', async () => {
    const panel = lanPanel();
    const c = controller(panel);
    await c.steps.homeAssistant();
    expect(c.phase()).toMatchObject({ phase: 'ha', ha: { discovered: 'http://homeassistant.local:8123' } });
    await c.steps.saveHa('http://192.0.2.20:8123');
    expect(c.phase()).toMatchObject({ phase: 'ha', busy: false, error: NOT_PAIRED });
    // a refusal is an answer: no second channel just to hear it again
    expect(panel.asked).toEqual(['state', 'set_ha']);
    c.steps.close();
  });

  it('a paired browser saves the address and sets the radio, then sees what to do in Home Assistant', async () => {
    const panel = lanPanel();
    panel.paired = true;
    const c = controller(panel);
    await c.steps.homeAssistant();
    await c.steps.saveHa('http://192.0.2.20:8123');
    expect(c.phase()).toMatchObject({ phase: 'radio', radio: { mode: 'off' } });
    await c.steps.applyRadio('zigbee_tcp');
    expect(c.phase()).toMatchObject({ phase: 'radio-next', plan: { title: 'Use the radio in Home Assistant' } });
    expect(panel.asked).toEqual(['state', 'set_ha', 'state', 'set_radio']);
    c.steps.close();
  });

  it('a panel without a radio (the Mirror, any Android device) goes from Home Assistant straight to Done', async () => {
    const panel = lanPanel({ noRadio: true });
    panel.paired = true;
    let done = 0;
    let phase: Setup = { phase: 'waiting', note: '' };
    const steps = new ChannelSetup({
      open: async () => { const c = new SetupChannel(panel.stream); await c.getState(); return c; },
      phase: () => phase, show: (s) => { phase = s; }, here: () => true,
      done: () => { done++; }, unreachable: (e) => { throw e; }, app: async () => undefined,
    });
    await steps.homeAssistant();
    await steps.saveHa('http://192.0.2.20:8123');
    expect(done).toBe(1);
    expect(phase.phase).not.toBe('radio');
    expect(panel.asked).not.toContain('set_radio');
    steps.close();
  });

  it('a Thread router kept as it is, and already answered, sends nothing to the radio', async () => {
    const panel = lanPanel();
    panel.paired = true;
    const c = controller(panel);
    await c.steps.homeAssistant();
    await c.steps.saveHa('');
    (c.steps as unknown as { channel: SetupChannel }).channel.state!.radio = { ...panelState.radio, mode: 'thread_router', status: 'ok Thread router: router', answered: true, options: [{ id: 'thread_router', label: 'Thread router', detail: '' }] };
    expect(c.phase()).toMatchObject({ phase: 'radio' });
    await c.steps.applyRadio('thread_router');
    expect(panel.asked).not.toContain('set_radio');
    expect(c.phase()).toMatchObject({ phase: 'radio-next' });
    c.steps.close();
  });

  it('a role somebody else changed meanwhile is shown, never asked back; a role that works is only answered', async () => {
    const panel = lanPanel();
    panel.paired = true;
    const c = controller(panel);
    await c.steps.homeAssistant();
    await c.steps.saveHa('');
    const channel = (c.steps as unknown as { channel: SetupChannel }).channel;
    const radio = (mode: string, label: string) => ({ ...panelState.radio, mode, status: `ok ${label}`, answered: false, options: [{ id: mode, label, detail: '' }] });
    // The page shows Off, and Home Assistant picks a role: a press on what the page showed isn't a wish for Off.
    channel.state!.radio = radio('thread', 'Thread border router');
    await c.steps.applyRadio('off');
    expect(panel.asked).not.toContain('set_radio');
    expect(c.phase()).toMatchObject({ phase: 'radio', radio: { mode: 'thread' } });
    channel.state!.radio = radio('thread', 'Thread border router');
    await c.steps.applyRadio('thread');
    expect(panel.asked).not.toContain('set_radio');
    expect(panel.asked).toContain('radio.answer');
    c.steps.close();
  });

  it('Not now only answers the step: nothing is asked of the radio, whatever it does', async () => {
    for (const [mode, status] of [['off', 'Off'], ['thread', 'ok Thread border router'], ['thread', 'error thread: otbr-agent stopped']] as const) {
      const panel = lanPanel();
      panel.paired = true;
      let done = 0;
      const c = controller(panel, () => { done++; });
      await c.steps.homeAssistant();
      await c.steps.saveHa('');
      (c.steps as unknown as { channel: SetupChannel }).channel.state!.radio = { ...panelState.radio, mode, status, answered: false };
      await c.steps.answerRadio();
      expect(panel.asked.slice(-1)).toEqual(['radio.answer']);
      expect(panel.asked).not.toContain('set_radio');
      expect(done).toBe(1);
      c.steps.close();
    }
  });

  it('Not now goes on without the panel too, and only asks to pair again', async () => {
    const panel = lanPanel();
    panel.paired = true;
    let done = 0;
    const c = controller(panel, () => { done++; });
    await c.steps.homeAssistant();
    await c.steps.saveHa('');
    panel.paired = false;
    await c.steps.answerRadio();
    expect(c.phase()).toMatchObject({ phase: 'radio', busy: false, error: NOT_PAIRED });
    expect(done).toBe(0);
    panel.gone = true;
    await c.steps.answerRadio();
    expect(done).toBe(1);
    c.steps.close();
  });

  it('says what the panel refused, so that it can be tried again or turned off; a lost connection or the code is no failure', async () => {
    const panel = lanPanel();
    panel.paired = true;
    const c = controller(panel);
    await c.steps.homeAssistant();
    await c.steps.saveHa('');
    panel.refuses = 'error zigbee_tcp: cpcd socket missing';
    await c.steps.applyRadio('zigbee_tcp');
    expect(c.phase()).toMatchObject({ phase: 'radio', busy: false, failed: 'zigbee_tcp', error: expect.stringContaining('cpcd') });
    panel.refuses = undefined;
    panel.paired = false;
    await c.steps.applyRadio('zigbee_tcp');
    expect(c.phase()).toMatchObject({ error: NOT_PAIRED, failed: undefined });
    panel.paired = true;
    panel.failNext = true;
    await c.steps.applyRadio('zigbee_tcp');
    expect(c.phase()).toMatchObject({ phase: 'radio', failed: undefined, error: expect.any(String) });
    c.steps.close();
  });

  it('a close while the channel is still opening keeps nothing open and shows nothing', async () => {
    const panel = lanPanel();
    let phase: Setup = { phase: 'waiting', note: '' };
    let release!: () => void;
    const closed: string[] = [];
    const steps = new ChannelSetup({
      open: async () => {
        await new Promise<void>((r) => { release = r; });
        const c = new SetupChannel(panel.stream);
        await c.getState();
        c.close = async () => { closed.push('late channel'); };
        return c;
      },
      phase: () => phase, show: (st) => { phase = st; }, here: () => true,
      done: () => { phase = { phase: 'waiting', note: 'done' }; }, unreachable: () => {}, app: async () => undefined,
    });
    const opening = steps.homeAssistant();
    await new Promise((r) => setTimeout(r, 0));
    steps.close();
    release();
    await opening;
    expect(phase).toEqual({ phase: 'waiting', note: '' });
    expect(closed).toEqual(['late channel']);
  });

  it('after the connection drops, the switches show what the panel has, and an address typed stays', async () => {
    const p = fakePanel({ online: true });
    p.paired = true;
    p.st.ha = { signedIn: true, url: 'http://192.0.2.30:8123' };
    p.st.panes = [{ id: 'radio', title: 'Radio', detail: '', on: false }, { id: 'assist', title: 'Voice', detail: '', on: false }];
    const page = new LanSession(p);
    render(<LanPage lan={page} />);
    await act(() => page.start());
    const press = async () => { await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Continue' })); await vi.waitFor(() => { expect(page.state.busy).toBeUndefined(); }); }); };

    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'http://192.0.2.20:8123' } });
    p.unsent.set('set_ha', () => {});
    await press();
    expect(screen.getByRole('alert').textContent).toMatch(/the panel now uses http:\/\/192\.0\.2\.30:8123/);
    expect(screen.getByRole<HTMLInputElement>('textbox').value).toBe('http://192.0.2.20:8123');
    await press();

    const on = (name: RegExp) => screen.getByRole<HTMLInputElement>('switch', { name }).checked;
    fireEvent.click(screen.getByRole('switch', { name: /Voice/ }));
    p.unsent.set('panes.change', () => { p.st.panes![0]!.on = true; }); // switched on in Home Assistant meanwhile
    await press();
    expect(screen.getByRole('alert').textContent).toMatch(/what the panel has now/);
    expect([on(/Radio/), on(/Voice/)]).toEqual([true, false]);
    expect(p.asked).not.toContain('panes.change');
    await act(() => page.finish());
  });

  it('a reconnect closes the channel it replaces', async () => {
    const panel = lanPanel();
    const opened: { closed: boolean }[] = [];
    let phase: Setup = { phase: 'waiting', note: '' };
    const steps = new ChannelSetup({
      open: async () => {
        const c = new SetupChannel(panel.stream);
        await c.getState();
        const mark = { closed: false };
        opened.push(mark);
        c.close = async () => { mark.closed = true; };
        return c;
      },
      phase: () => phase, show: (st) => { phase = st; }, here: () => true, done: () => {}, unreachable: () => {}, app: async () => undefined,
    });
    panel.paired = true;
    await steps.homeAssistant();
    panel.failNext = true;
    await steps.saveHa('http://192.0.2.20:8123');
    expect(opened.map((o) => o.closed)).toEqual([true, false]);
    expect(phase).toMatchObject({ phase: 'ha', error: expect.stringMatching(/^Check .+, then try again\. The connection dropped/) });
    await steps.saveHa('http://192.0.2.20:8123');
    expect(phase).toMatchObject({ phase: 'radio' });
    steps.close();
  });

  it('the next steps\' Finish waits while a button\'s work runs', () => {
    const finished: string[] = [];
    const steps: SetupSteps = { click: async () => {}, signIn: () => {}, saveHa: async () => {}, skipHa: async () => {}, panes: async () => {}, applyPanes: async () => {}, radio: async () => {}, applyRadio: async () => {}, answerRadio: async () => {}, finish: () => { finished.push('finish'); } };
    const plan = { title: 'Use the radio in Home Assistant', lead: '', steps: [] };
    const { rerender } = render(<RadioNext busy steps={steps} setup={{ phase: 'radio-next', plan }} />);
    const finish = screen.getByRole('button', { name: 'Finish' });
    expect(finish).toHaveProperty('disabled', true);
    fireEvent.click(finish);
    expect(finished).toEqual([]);
    rerender(<RadioNext busy={false} steps={steps} setup={{ phase: 'radio-next', plan }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Finish' }));
    expect(finished).toEqual(['finish']);
  });

  it('Copy works on the panel\'s plain-HTTP page, where there is no Clipboard API', async () => {
    const copied: string[] = [];
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
    document.execCommand = ((cmd: string) => {
      copied.push(`${cmd}:${document.querySelector('textarea')?.value ?? ''}`);
      return true;
    }) as typeof document.execCommand;
    const steps: SetupSteps = { click: async () => {}, signIn: () => {}, saveHa: async () => {}, skipHa: async () => {}, panes: async () => {}, applyPanes: async () => {}, radio: async () => {}, applyRadio: async () => {}, answerRadio: async () => {}, finish: () => {} };
    const plan = { title: 'Use the radio in Home Assistant', lead: '', steps: [{ title: 'Add the radio', body: '', kv: [['Serial path', 'socket://192.0.2.10:6638', true]] as [string, string, boolean][] }] };
    render(<RadioNext busy={false} steps={steps} setup={{ phase: 'radio-next', plan }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Copy' }));
    await screen.findByRole('button', { name: 'Copied' });
    expect(copied).toEqual(['copy:socket://192.0.2.10:6638']);
  });

  it('the step screens need only SetupSteps, not the wizard\'s session', () => {
    const calls: string[] = [];
    const steps: SetupSteps = {
      click: async (name, run) => { calls.push(name); await run(); },
      signIn: (u) => { calls.push(`signIn ${u}`); }, saveHa: async (u) => { calls.push(`saveHa ${u}`); },
      skipHa: async (u) => { calls.push(`skipHa ${u}`); }, panes: async () => {}, applyPanes: async () => {}, radio: async () => {},
      applyRadio: async (m) => { calls.push(`applyRadio ${m}`); }, answerRadio: async () => { calls.push('answerRadio'); }, finish: () => {},
    };
    const { unmount } = render(<HomeAssistant busy={false} steps={steps} setup={{ phase: 'ha', ha: panelState.ha }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    fireEvent.click(screen.getByRole('button', { name: 'Sign in on the panel' }));
    expect(calls).toEqual(['sign-in', 'signIn http://homeassistant.local:8123', 'skip-ha', 'skipHa http://homeassistant.local:8123']);
    unmount();
    render(<Radio busy={false} steps={steps} setup={{ phase: 'radio', radio: panelState.radio, note: '' }} />);
    act(() => { fireEvent.click(screen.getByRole('button', { name: 'Finish' })); });
    expect(calls.at(-1)).toBe('answerRadio');
  });

  it('HomeAssistant shows a Dashboard select once signed in with custom dashboards and submits it on Continue', async () => {
    const saved: [string, string | undefined][] = [];
    const steps: SetupSteps = {
      click: async (_name, run) => { await run(); },
      signIn: () => {},
      saveHa: async (u, d) => { saved.push([u, d]); },
      skipHa: async () => {},
      panes: async () => {},
      applyPanes: async () => {},
      radio: async () => {},
      applyRadio: async () => {},
      answerRadio: async () => {},
      finish: () => {},
    };
    const { rerender } = render(
      <HomeAssistant busy={false} steps={steps} setup={{
        phase: 'ha',
        ha: { ...panelState.ha, url: 'http://homeassistant.local:8123', signedIn: true, dashboards: ['Default', 'Tablet', 'Energy'], dashboard: 'Default' },
      }} />,
    );
    const select = screen.getByRole('combobox', { name: /Dashboard/ }) as HTMLSelectElement;
    expect(select.value).toBe('Default');
    expect(screen.getByText('Leave on Default for your Home Assistant default dashboard.')).toBeTruthy();
    fireEvent.change(select, { target: { value: 'Tablet' } });
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(saved).toEqual([['http://homeassistant.local:8123', 'Tablet']]);

    // Hidden when only Default exists (no custom dashboards).
    rerender(
      <HomeAssistant busy={false} steps={steps} setup={{
        phase: 'ha',
        ha: { ...panelState.ha, url: 'http://homeassistant.local:8123', signedIn: true, dashboards: ['Default'], dashboard: 'Default' },
      }} />,
    );
    expect(screen.queryByRole('combobox')).toBeNull();
  });
});

describe('the Panes step\'s switches', () => {
  it('are kept by the steps, so a screen that goes and comes back (pairing again) shows what the person set', () => {
    const steps = { click: async (_n: string, run: () => Promise<void> | void) => { await run(); }, signIn: () => {}, saveHa: async () => {}, skipHa: async () => {},
      panes: async () => {}, applyPanes: async () => {}, radio: async () => {}, applyRadio: async () => {}, answerRadio: async () => {}, finish: () => {} } as SetupSteps;
    const setup = { phase: 'panes' as const, panes: [{ id: 'assist', title: 'Voice', detail: 'Assist and timers', on: true }, { id: 'notifications', title: 'Notifications', detail: 'On-screen alerts', on: false }] };
    const first = render(<Panes busy={false} steps={steps} setup={setup} />);
    fireEvent.click(screen.getByRole('switch', { name: /Voice/ }));
    expect(steps.panesDraft).toEqual({ assist: false });
    first.unmount();
    render(<Panes busy={false} steps={steps} setup={setup} />);
    expect((screen.getByRole('switch', { name: /Voice/ }) as HTMLInputElement).checked).toBe(false);
  });

  it('only those that were changed are sent: on, off, neither, and back again', () => {
    const sent: Record<string, boolean>[] = [];
    const steps = { click: async (_n: string, run: () => Promise<void> | void) => { await run(); }, applyPanes: async (c: Record<string, boolean>) => { sent.push(c); } } as unknown as SetupSteps;
    const panes = [{ id: 'assist', title: 'Voice', detail: '', on: true }, { id: 'radio', title: 'Zigbee / Thread radio', detail: '', on: false }];
    render(<Panes busy={false} steps={steps} setup={{ phase: 'panes', panes }} />);
    const go = () => { fireEvent.click(screen.getByRole('button', { name: 'Continue' })); };
    const flip = (name: RegExp) => { fireEvent.click(screen.getByRole('switch', { name })); };
    go();
    flip(/radio/); go();
    flip(/radio/); go();
    flip(/Voice/); go();
    expect(sent).toEqual([{}, { radio: true }, {}, { assist: false }]);
  });

  it('what the panel refused is asked for again, though it stored it; what nobody touched is not', async () => {
    const p = fakePanel({ online: true });
    p.st.ha = { signedIn: true, url: 'http://homeassistant.local:8123' };
    p.st.panes = [{ id: 'assist', title: 'Voice', detail: '', on: true }, { id: 'radio', title: 'Radio', detail: '', on: true }];
    const page = new LanSession(p);
    await page.start();
    await page.showCode();
    await page.enterCode(CODE);
    await page.panes();
    const sent: PaneChanges[] = [];
    const steps = { click: async (_n: string, run: () => Promise<void> | void) => { await run(); }, applyPanes: (c: PaneChanges) => { sent.push(c); return page.applyPanes(c); } } as unknown as SetupSteps;
    const panes = () => { const v = page.state.view as { setup: Extract<Setup, { phase: 'panes' }> }; return <Panes busy={false} steps={steps} setup={v.setup} />; };
    const { rerender } = render(panes());
    const go = async () => { await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Continue' })); await vi.waitFor(() => expect(page.state.view).not.toMatchObject({ setup: { busy: true } })); }); };
    fireEvent.click(screen.getByRole('switch', { name: /Radio/ }));
    // It stores Off, says that the radio didn't stop, and its next state already has the switch off.
    p.panesError = 'Radio: error off: cpcd did not stop';
    p.beforeRefusal = () => { p.push(); };
    await go();
    expect(page.state.view).toMatchObject({ setup: { phase: 'panes', error: expect.stringContaining('did not stop'), panes: [{ on: true }, { id: 'radio', on: false }] } });
    rerender(panes());
    p.panesError = undefined;
    await go();
    expect(sent).toEqual([{ radio: false }, { radio: false }]);
    await vi.waitFor(() => expect(page.state.view).toMatchObject({ at: 'done' }));
    await page.finish();
  });

  // A stand-in for 1.2.0, in its recorded state: a role waits for its agent, so the radio's card says off. It only takes a whole
  // list, and one without the radio ends the role (old-panels.test.ts has its real answers).
  it('after a refusal and a dropped connection, an older panel keeps a role that waits for its agent', async () => {
    const said = structuredClone(v120.states[v120.panels['thread waiting: Panes'].steps[0]!.reply.state!]) as unknown as SetupState;
    const card = (id: string) => said.panes!.find((p) => p.id === id)!;
    card('sendspin').on = false;
    expect(card('radio').on).toBe(false);
    let role = 'thread', lists = 0;
    const open = async () => {
      let cb: (c: Uint8Array) => void = () => {};
      const c = new SetupChannel({
        onData: (f) => { cb = f; }, close: async () => {},
        write: async (d) => {
          const m = JSON.parse(new TextDecoder().decode(d)) as { id: number; op: string; on?: string };
          let r: object = { ok: true, state: said };
          if (m.op === 'panes.change' || m.op === 'radio.answer') r = { ok: false, error: `Unknown request '${m.op}'.` };
          if (m.op === 'panes.set') {
            lists++;
            if (lists === 2) throw new Error('the connection dropped');
            if (!m.on!.split(',').includes('radio')) role = 'off';
            if (lists === 1) r = { ok: false, error: "Music: the player didn't start" };
          }
          queueMicrotask(() => { cb(new TextEncoder().encode(`${JSON.stringify({ id: m.id, ...r })}\n`)); });
        },
      });
      await c.getState();
      return c;
    };
    let phase: Setup = { phase: 'waiting', note: '' };
    const steps = new ChannelSetup({ open, phase: () => phase, show: (x) => { phase = x; }, here: () => true, done: () => {}, unreachable: (e) => { throw e; }, app: async () => undefined });
    await steps.panes();
    // As the pages show it: a dropped connection starts the step over (LanPage, the wizard's screens).
    let working: Promise<void> | void;
    const page = () => <Panes key={steps.fresh} busy={false} setup={phase as Extract<Setup, { phase: 'panes' }>} steps={Object.assign(Object.create(steps) as SetupSteps, {
      click: async (_n: string, run: () => Promise<void> | void) => { working = run(); await working; }, applyPanes: (c: PaneChanges) => steps.applyPanes(c) })} />;
    const view = render(page());
    const go = async () => { fireEvent.click(screen.getByRole('button', { name: 'Continue' })); await act(async () => { await working; }); if (phase.phase === 'panes') view.rerender(page()); };
    fireEvent.click(screen.getByRole('switch', { name: /radio/i }));
    fireEvent.click(screen.getByRole('switch', { name: /music/i }));
    await go();
    expect(phase).toMatchObject({ phase: 'panes', error: expect.stringContaining('player') });
    await go();
    expect(phase).toMatchObject({ phase: 'panes', error: expect.stringContaining('dropped') });
    await go(); // nothing touched on the page that started over
    expect(lists).toBe(3);
    expect(role).toBe('thread');
    steps.close();
  });

  it.each([
    ['left off: the radio is left alone, and the panel isn\'t left to ask', false, {}, ['panes.change', 'radio.answer'], 'done'],
    ['left on (also a role that waits for its agent): its step follows', true, {}, ['panes.change'], 'radio'],
    ['turned on', false, { radio: true }, ['panes.change'], 'radio'],
    ['turned off', true, { radio: false }, ['panes.change'], 'done'],
  ] as const)('the radio card %s', async (_what, on, changed, asks, then) => {
    const p = fakePanel({ online: true });
    p.st.ha = { signedIn: true, url: 'http://homeassistant.local:8123' };
    p.st.panes = [{ id: 'radio', title: 'Radio', detail: '', on }];
    const page = new LanSession(p);
    await page.start();
    await page.showCode();
    await page.enterCode(CODE);
    await page.panes();
    p.asked.length = 0;
    await page.applyPanes(changed);
    expect(p.asked.filter((x) => x !== 'state')).toEqual(asks);
    if (then === 'radio') expect(page.state.view).toMatchObject({ at: 'setup', setup: { phase: 'radio' } });
    else await vi.waitFor(() => expect(page.state.view).toMatchObject({ at: 'done' }));
    await page.finish();
  });
});
