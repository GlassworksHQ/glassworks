// @vitest-environment jsdom
// The Radio setup step: three plain cards with Zigbee | Thread inside the two active ones.
// Tests exact mode mapping for all five modes, missing-mode degradation, active-mode restoration,
// no silent guess / no premature writes before pressing the button, nested named radio groups,
// and that RadioNext still receives the right plan for each active mode.
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { RadioOption, SetupState } from '@glassworks/setup-channel';
import { Radio } from '../src/setup/steps';
import { radioPlan } from '../src/setup/radioPlan';
import type { SetupSteps } from '../src/setup/channelSetup';

afterEach(cleanup);

const ALL_OPTIONS: RadioOption[] = [
  { id: 'off', label: 'Off', detail: 'Idle' },
  { id: 'zigbee_tcp', label: 'Zigbee coordinator', detail: 'ZHA / Z2M' },
  { id: 'thread', label: 'Thread border router', detail: 'OTBR' },
  { id: 'zigbee_router', label: 'Zigbee router (repeater)', detail: 'Repeater', repeater: true },
  { id: 'thread_router', label: 'Thread router (repeater)', detail: 'Repeater', repeater: true },
];

function mountRadio(radio: Partial<SetupState['radio']> = {}, extra: { failed?: string; error?: string; note?: string; busy?: boolean } = {}) {
  const applied: string[] = [];
  const steps: SetupSteps = {
    click: async (_name, run) => { await run(); },
    signIn: () => {},
    saveHa: async () => {},
    skipHa: async () => {},
    panes: async () => {},
    applyPanes: async () => {},
    radio: async () => {},
    applyRadio: async (mode) => { applied.push(mode); },
    answerRadio: async () => { applied.push('answer only'); },
    finish: () => {},
  };
  const setup = {
    phase: 'radio' as const,
    radio: {
      mode: 'off',
      status: 'Off: radio idle',
      helper: true,
      options: ALL_OPTIONS,
      ...radio,
    },
    note: extra.note ?? 'Status: Off: radio idle',
    error: extra.error,
    failed: extra.failed,
    busy: extra.busy,
  };
  render(<Radio busy={false} steps={steps} setup={setup} />);
  return { applied };
}

describe('Radio step: three cards with Zigbee | Thread inside', () => {
  it('defaults to Not now, which only answers the step when Finish is pressed', () => {
    const { applied } = mountRadio();
    const outer = screen.getByRole('radiogroup', { name: 'Radio role' });
    const notNow = within(outer).getByRole('radio', { name: /Not now/ });
    expect(notNow.getAttribute('aria-checked')).toBe('true');
    expect(screen.queryByRole('radiogroup', { name: 'Zigbee or Thread' })).toBeNull();
    expect(applied).toEqual([]);

    fireEvent.click(screen.getByRole('button', { name: 'Finish' }));
    expect(applied).toEqual(['answer only']);
  });

  it.each([
    ['Join the network you have', 'Zigbee', 'zigbee_router', /Zigbee repeater/],
    ['Join the network you have', 'Thread', 'thread_router', /Thread repeater/],
    ['Connect new devices here', 'Zigbee', 'zigbee_tcp', /ZHA or Zigbee2MQTT.*Zigbee coordinator/],
    ['Connect new devices here', 'Thread', 'thread', /Matter devices.*Thread border router/],
  ] as const)('maps %s + %s -> %s with no silent guess and nothing sent before Continue', (cardName, protoName, expectedMode, detailMatch) => {
    const { applied } = mountRadio();

    fireEvent.click(screen.getByRole('radio', { name: cardName }));
    // Neither half is preselected; nothing sent; Continue waits with explanation tied via aria-describedby.
    const inner = screen.getByRole('radiogroup', { name: 'Zigbee or Thread' });
    const zigbee = within(inner).getByRole('radio', { name: 'Zigbee' });
    const thread = within(inner).getByRole('radio', { name: 'Thread' });
    expect(zigbee.getAttribute('aria-checked')).toBe('false');
    expect(thread.getAttribute('aria-checked')).toBe('false');

    const go = screen.getByRole('button', { name: 'Continue' }) as HTMLButtonElement;
    expect(go.disabled).toBe(true);
    const describedBy = go.getAttribute('aria-describedby');
    expect(describedBy).toBeTruthy();
    expect(document.getElementById(describedBy ?? '')?.textContent).toBe('Choose Zigbee or Thread to continue.');
    expect(applied).toEqual([]);

    // Picking a half reveals its plain-language meaning and enables Continue, still sending nothing yet.
    fireEvent.click(within(inner).getByRole('radio', { name: protoName }));
    expect(screen.getByText(detailMatch)).toBeTruthy();
    expect(go.disabled).toBe(false);
    expect(applied).toEqual([]);

    // Only pressing Continue sends the exact mode id.
    fireEvent.click(go);
    expect(applied).toEqual([expectedMode]);
  });

  it('switching between active cards clears the half instead of guessing', () => {
    const { applied } = mountRadio();
    fireEvent.click(screen.getByRole('radio', { name: /Join the network you have/ }));
    fireEvent.click(screen.getByRole('radio', { name: 'Thread' }));
    expect((screen.getByRole('button', { name: 'Continue' }) as HTMLButtonElement).disabled).toBe(false);

    fireEvent.click(screen.getByRole('radio', { name: /Connect new devices here/ }));
    const inner = screen.getByRole('radiogroup', { name: 'Zigbee or Thread' });
    expect(within(inner).getByRole('radio', { name: 'Zigbee' }).getAttribute('aria-checked')).toBe('false');
    expect(within(inner).getByRole('radio', { name: 'Thread' }).getAttribute('aria-checked')).toBe('false');
    expect((screen.getByRole('button', { name: 'Continue' }) as HTMLButtonElement).disabled).toBe(true);
    expect(applied).toEqual([]);
  });

  it.each([
    ['zigbee_router', 'Join the network you have', 'Zigbee'],
    ['thread_router', 'Join the network you have', 'Thread'],
    ['zigbee_tcp', 'Connect new devices here', 'Zigbee'],
    ['thread', 'Connect new devices here', 'Thread'],
  ] as const)('opens with an already active %s selected on %s + %s', (activeMode, cardName, protoName) => {
    const { applied } = mountRadio({ mode: activeMode });
    const outer = screen.getByRole('radiogroup', { name: 'Radio role' });
    expect(within(outer).getByRole('radio', { name: cardName }).getAttribute('aria-checked')).toBe('true');
    const inner = screen.getByRole('radiogroup', { name: 'Zigbee or Thread' });
    expect(within(inner).getByRole('radio', { name: protoName }).getAttribute('aria-checked')).toBe('true');
    const go = screen.getByRole('button', { name: 'Continue' }) as HTMLButtonElement;
    expect(go.disabled).toBe(false);
    expect(applied).toEqual([]);
    fireEvent.click(go);
    expect(applied).toEqual([activeMode]);
  });

  it('shows only the single offered protocol as plain text when the other is absent, and hides cards with neither', () => {
    const zigbeeOnly = ALL_OPTIONS.filter((o) => o.id === 'off' || o.id === 'zigbee_tcp');
    const { applied } = mountRadio({ options: zigbeeOnly });

    // Join card has neither zigbee_router nor thread_router -> hidden.
    expect(screen.queryByRole('radio', { name: /Join the network you have/ })).toBeNull();
    const connect = screen.getByRole('radio', { name: /Connect new devices here/ });
    fireEvent.click(connect);

    // No nested two-part picker when only Zigbee is offered; plain text names it and Continue is ready.
    expect(screen.queryByRole('radiogroup', { name: 'Zigbee or Thread' })).toBeNull();
    expect(screen.getByText(/For ZHA or Zigbee2MQTT/).textContent).toBe('Zigbee: For ZHA or Zigbee2MQTT. Makes this panel a Zigbee coordinator.');
    const go = screen.getByRole('button', { name: 'Continue' }) as HTMLButtonElement;
    expect(go.disabled).toBe(false);
    fireEvent.click(go);
    expect(applied).toEqual(['zigbee_tcp']);
  });

  it('disables the active cards when the root helper is missing, leaving Not now available', () => {
    const { applied } = mountRadio({ helper: false }, { note: "Only “Not now” works until the panel's system software is updated with Kiln." });
    expect(screen.getByText(/Only “Not now” works/)).toBeTruthy();
    expect((screen.getByRole('radio', { name: /Join the network you have/ }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole('radio', { name: /Connect new devices here/ }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole('radio', { name: /Not now/ }) as HTMLButtonElement).disabled).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Finish' }));
    expect(applied).toEqual(['answer only']);
  });

  const radio = (name: RegExp | string) => screen.getByRole('radio', { name }) as HTMLButtonElement;
  const checked = (name: RegExp | string) => radio(name).getAttribute('aria-checked') === 'true';
  const button = (name: string) => screen.getByRole('button', { name }) as HTMLButtonElement;
  const described = (el: Element) => (el.getAttribute('aria-describedby') ?? '').split(' ').map((id) => document.getElementById(id)?.textContent).join(' ');
  /** An arrow key as a browser sends it: Radix moves the focus a moment later, while the key is still down. */
  const arrow = async (key: string) => {
    await act(async () => {
      fireEvent.keyDown(document.activeElement ?? document.body, { key });
      await new Promise((done) => setTimeout(done, 5));
      fireEvent.keyUp(document.activeElement ?? document.body, { key });
    });
  };

  it('arrow keys in Zigbee | Thread stay there, and on the cards they move the cards', async () => {
    const { applied } = mountRadio({ mode: 'thread_router' });
    act(() => { radio('Thread').focus(); });
    for (const [key, now] of [['ArrowRight', 'Zigbee'], ['ArrowDown', 'Thread'], ['ArrowLeft', 'Zigbee'], ['ArrowUp', 'Thread']] as const) {
      await arrow(key);
      expect(document.activeElement, key).toBe(radio(now));
      expect(checked(now), key).toBe(true);
      expect(checked('Join the network you have'), key).toBe(true);
    }
    act(() => { radio('Join the network you have').focus(); });
    await arrow('ArrowDown');
    expect(document.activeElement).toBe(radio('Connect new devices here'));
    expect(checked('Connect new devices here')).toBe(true);
    expect(checked('Zigbee') || checked('Thread')).toBe(false);
    expect(applied).toEqual([]);
  });

  it('a screen reader gets a short name, then what it means, and what Continue waits for', () => {
    mountRadio();
    const join = radio('Join the network you have'); // the whole name, not with the line under it
    expect(described(join)).toBe('Devices near this panel get a better signal.');
    fireEvent.click(join);
    const inner = screen.getByRole('radiogroup', { name: 'Zigbee or Thread' });
    expect(described(inner)).toBe('Choose Zigbee or Thread to continue.');
    fireEvent.click(radio('Thread'));
    expect(described(radio('Thread'))).toBe('Makes this panel a Thread repeater.');
    expect(inner.hasAttribute('aria-describedby')).toBe(false);
  });

  it("back on the card of the panel's own mode, its half is chosen again, whatever was tried meanwhile", () => {
    const { applied } = mountRadio({ mode: 'zigbee_router' });
    fireEvent.click(radio('Thread'));
    fireEvent.click(radio('Connect new devices here'));
    expect(checked('Zigbee') || checked('Thread')).toBe(false);
    fireEvent.click(radio('Not now'));
    fireEvent.click(radio('Join the network you have'));
    expect(checked('Zigbee')).toBe(true);
    fireEvent.click(button('Continue'));
    expect(applied).toEqual(['zigbee_router']);
  });

  it.each([
    ['a mode this page does not know', { mode: 'wisun', options: [...ALL_OPTIONS, { id: 'wisun', label: 'Wi-SUN', detail: 'New' }] }],
    ['a mode the panel no longer offers', { mode: 'zigbee_router', options: ALL_OPTIONS.filter((o) => o.id !== 'zigbee_router') }],
  ])('%s: nothing is chosen for them, and Not now leaves the radio as it is', (_what, state) => {
    const { applied } = mountRadio(state);
    expect(screen.getAllByRole('radio').filter((x) => x.getAttribute('aria-checked') === 'true')).toEqual([]);
    expect(screen.getAllByRole('radio')).toHaveLength(3);
    expect(button('Continue').disabled).toBe(true);
    fireEvent.click(radio('Not now'));
    fireEvent.click(button('Finish'));
    expect(applied).toEqual(['answer only']);
  });

  it('no role offered, or none at all: Not now is the way on', () => {
    for (const options of [ALL_OPTIONS.slice(0, 1), []]) {
      const { applied } = mountRadio({ options });
      expect(screen.getAllByRole('radio')).toEqual([radio('Not now')]);
      fireEvent.click(button('Finish'));
      expect(applied).toEqual(['answer only']);
      cleanup();
    }
  });

  it('without the helper a panel with a role set can go on without switching it off, and only so', () => {
    const { applied } = mountRadio({ mode: 'thread', helper: false });
    expect(checked('Not now')).toBe(true);
    expect(checked('Connect new devices here')).toBe(false);
    fireEvent.click(button('Finish'));
    expect(applied).toEqual(['answer only']);
    cleanup();
    // It went away while the page was open, after a failure too: nothing of a role is left to ask for.
    const steps = { click: async (_: string, run: () => Promise<void>) => { await run(); }, applyRadio: async (m: string) => { applied.push(m); } } as unknown as SetupSteps;
    const page = (helper: boolean) => <Radio busy={false} steps={steps} setup={{
      phase: 'radio', radio: { mode: 'thread', status: 'ok Thread border router', options: ALL_OPTIONS, helper }, note: '', failed: 'thread', error: 'The radio failed.',
    }} />;
    const { rerender } = render(page(true));
    expect((button('Try again') as HTMLButtonElement).disabled).toBe(false);
    rerender(page(false));
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Turn off' })).toBeNull();
    expect((button('Continue') as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(button('Continue'));
    expect(applied).toEqual(['answer only']);
  });

  it('after a failure: Try again asks for the same, Turn off turns it off, and another pick is a fresh question', () => {
    const first = mountRadio({ mode: 'thread' }, { error: 'The radio failed.', failed: 'thread' });
    fireEvent.click(button('Try again'));
    fireEvent.click(button('Turn off'));
    expect(first.applied).toEqual(['thread', 'off']);
    fireEvent.click(radio('Not now'));
    expect(screen.queryByRole('button', { name: 'Turn off' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    expect(screen.queryByText('The radio failed.')).toBeNull();
    fireEvent.click(button('Finish'));
    expect(first.applied.at(-1)).toBe('answer only');
    cleanup();
    // Another half is another pick too.
    const half = mountRadio({ mode: 'thread' }, { error: 'The radio failed.', failed: 'thread' });
    fireEvent.click(radio('Zigbee'));
    fireEvent.click(button('Continue'));
    expect(half.applied).toEqual(['zigbee_tcp']);
    cleanup();
    // What failed was turning it off: one button for that is enough.
    const off = mountRadio({ mode: 'thread' }, { error: 'Still on.', failed: 'off' });
    expect(screen.queryByRole('button', { name: 'Turn off' })).toBeNull();
    fireEvent.click(button('Try again'));
    expect(off.applied).toEqual(['off']);
    cleanup();
    // A raw status stands under what to do; a sentence of the panel's own stands alone.
    for (const [failed, error, first] of [
      ['thread', 'error thread: otbr-agent stopped', "Try again, or turn it off and set it up later in Settings. The radio didn't start."],
      ['off', 'error off: services still running', "Try again. The radio didn't turn off."],
      ['thread', 'Thread border router is not offered on this panel. Still in Off.', undefined],
    ] as const) {
      mountRadio({ mode: 'thread' }, { error, failed });
      const said = screen.getByRole('status');
      expect([...(first ? said.firstChild! : said).childNodes].map((n) => n.textContent)).toEqual(first ? [first, error] : [error]);
      cleanup();
    }
    // A lost connection says nothing about the radio.
    mountRadio({ mode: 'thread' }, { error: 'No answer.' });
    expect(screen.queryByRole('button', { name: 'Turn off' })).toBeNull();
    expect(button('Continue')).toBeTruthy();
  });

  it('radioPlan still produces a follow-up plan for all four active modes and none for off', () => {
    expect(radioPlan('off', '192.0.2.50', 'http://homeassistant.local:8123', undefined)).toBeUndefined();
    for (const mode of ['zigbee_router', 'thread_router', 'zigbee_tcp', 'thread']) {
      const plan = radioPlan(mode, '192.0.2.50', 'http://homeassistant.local:8123', '', { code: 500 });
      expect(plan?.steps.length, mode).toBeGreaterThan(0);
    }
  });
});
