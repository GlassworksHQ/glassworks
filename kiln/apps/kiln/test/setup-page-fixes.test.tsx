// @vitest-environment jsdom
// The set-up page with what people really type, leave out and skip: an address without http://, a Wi-Fi password left
// empty, a sign-in put off. Kiln's set-up over USB shares the address and the Wi-Fi form.
import { SetupChannel } from '@glassworks/setup-channel';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { LanPage } from '../src/lan/LanPage';
import { LanSession, SIGN_IN_HERE } from '../src/lan/lanSession';
import { ChannelSetup, readAddress } from '../src/setup/channelSetup';
import { Wifi } from '../src/setup/steps';
import type { Setup } from '../src/wizard/state';
import { fakePanel } from './faults/lanPanel';

afterEach(cleanup);

type Panel = ReturnType<typeof fakePanel>;
async function page(o: Parameters<typeof fakePanel>[0] = {}, change: (p: Panel) => void = () => {}) {
  const panel = fakePanel(o);
  panel.paired = true;
  change(panel);
  const navigate = vi.fn();
  const lan = new LanSession({ ...panel, navigate });
  await lan.start();
  const setup = () => (lan.state.view as { setup: Extract<Setup, { phase: 'ha' }> & { note?: string } }).setup;
  return { panel, lan, navigate, setup };
}

describe('an address without http://', () => {
  it.each([
    ['homeassistant.local', 'http://homeassistant.local:8123'],
    [' 192.168.1.20:8123 ', 'http://192.168.1.20:8123'],
    ['homeassistant', 'http://homeassistant:8123'],
    ['home.example.com', 'https://home.example.com'],
    ['192.0.2.20:8123', 'https://192.0.2.20:8123'], // no home network has it, so never in the open
    ['http://home.example.com', 'http://home.example.com'], // typed in full: as it is
  ])('%s signs in at %s', async (typed, url) => {
    const { panel, lan, navigate } = await page({}, (p) => { p.st.ha.discovered = undefined; });
    lan.haAddress = typed;
    lan.signIn(typed);
    await vi.waitFor(() => { expect(navigate).toHaveBeenCalledWith(SIGN_IN_HERE); });
    expect(panel.st.ha.url).toBe(url);
    expect(lan.haAddress).toBe(typed); // the field keeps what the person typed
  });

  it("over USB too, in Kiln's own window", async () => {
    const panel = fakePanel();
    panel.paired = true;
    let phase: Setup = { phase: 'waiting', note: '' };
    const win = { location: { href: 'about:blank' }, closed: false, close: vi.fn() } as unknown as Window;
    const steps = new ChannelSetup({
      open: async () => { const c = new SetupChannel(await panel.openStream()); await c.getState(); return c; },
      phase: () => phase, show: (s) => { phase = s; }, here: () => true, done: () => {}, unreachable: (e) => { throw e; }, app: async () => undefined, openTab: () => win,
    });
    await steps.homeAssistant();
    steps.signIn('192.168.1.20:8123');
    await vi.waitFor(() => { expect(win.location.href).toContain('/signin/continue?then=kiln'); });
    expect(panel.st.ha.url).toBe('http://192.168.1.20:8123');
    expect((phase as { note?: string }).note).toMatch(/window that opened/);
    steps.close();
  });

  it('takes the one the panel found or uses, when it is one the panel would try', () => {
    expect(readAddress('homeassistant.local', { discovered: 'https://homeassistant.local:8123' }).url).toBe('https://homeassistant.local:8123');
    expect(readAddress('homeassistant.local', { url: 'http://homeassistant.local' }).url).toBe('http://homeassistant.local');
    expect(readAddress('homeassistant.local', { discovered: 'http://192.168.1.20:8123' }).url).toBe('http://homeassistant.local:8123');
    // never plain http for a name on the internet, whatever else is known
    expect(readAddress('home.example.com', { url: 'http://home.example.com', discovered: 'http://home.example.com:8123' }).url).toBe('https://home.example.com');
  });

  it('with a path: offers the address without it, as it was typed', () => {
    expect(readAddress('homeassistant.local:8123/lovelace/0').error).toContain('Use just homeassistant.local:8123.');
  });

  it.each(['my home', 'ftp://192.0.2.10', '192.0.2.10:99999', 'http://', 'ha"x.local'])('%s is none: says what one looks like', (typed) => {
    expect(readAddress(typed)).toEqual({ error: 'Check the address. It should look like homeassistant.local or homeassistant.local:8123.' });
  });
});

describe('Sign in on the panel', () => {
  it('keeps an address typed without http://', async () => {
    const { panel, lan } = await page();
    lan.haAddress = '192.168.1.20';
    await lan.skipHa('192.168.1.20');
    expect(panel.st.ha.url).toBe('http://192.168.1.20:8123');
    expect(lan.state.view).toMatchObject({ setup: { phase: 'radio' } });
  });

  it("doesn't lose a mistyped one without a word", async () => {
    const { panel, lan, setup } = await page();
    lan.haAddress = 'http://homeassistant.local:8123/lovelace/0';
    await lan.skipHa(lan.haAddress);
    expect(setup()).toMatchObject({ phase: 'ha', error: expect.stringContaining('Use just http://homeassistant.local:8123.') });
    expect(panel.asked).not.toContain('set_ha');
    lan.haAddress = '';
    await lan.skipHa(''); // emptied: nothing to lose
    expect(setup().phase).toBe('radio');
    expect(panel.asked).not.toContain('set_ha');
  });

  it('goes on when only the panel said an address this page would not take', async () => {
    const { lan, setup } = await page({}, (p) => { p.st.ha.url = 'http://192.168.1.20:8123/lovelace/0'; });
    await lan.skipHa('http://192.168.1.20:8123/lovelace/0');
    expect(setup().phase).toBe('radio');
  });
});

describe('the end of the page', () => {
  const end = async (o: { signedIn: boolean; touch?: boolean }) => {
    const { lan } = await page({ radio: false }, (p) => { p.st.ha.signedIn = o.signedIn; p.st.touch = o.touch; });
    await lan.finish();
    const { container } = render(<LanPage lan={lan} />);
    return { title: screen.getByRole('heading').textContent, text: container.textContent, now: container.querySelector('[aria-current=step]')?.textContent, lit: !!container.querySelector('.ps-lit') };
  };

  it('nobody signed in: says what is left, and where', async () => {
    const e = await end({ signedIn: false });
    expect(e).toMatchObject({ title: 'Now sign in on the panel', now: 'Done', lit: false });
    expect(e.text).toContain('Scan the code on the panel with your phone');
    expect(e.text).toContain('Not signed in');
    expect(e.text).not.toMatch(/all set|is ready/);
  });

  it('a panel without touch: with the phone', async () => {
    expect((await end({ signedIn: false, touch: false })).title).toBe('Now sign in with your phone');
  });

  it('signed in: all set, as before', async () => {
    expect(await end({ signedIn: true })).toMatchObject({ title: "You're all set", now: undefined, lit: true });
  });
});

describe('while the panel takes the address', () => {
  it("doesn't say that the sign-in opens before the panel has answered", async () => {
    let answer!: () => void;
    const { lan, navigate, setup } = await page({}, (p) => { p.setHaGate = new Promise((r) => { answer = r; }); });
    const notes: (string | undefined)[] = [];
    lan.subscribe(() => { notes.push(setup().note); });
    lan.signIn('http://192.0.2.20:8123');
    expect(setup()).toMatchObject({ signingIn: true, note: 'Sending the address to the panel…' });
    expect(navigate).not.toHaveBeenCalled();
    answer();
    await vi.waitFor(() => { expect(navigate).toHaveBeenCalled(); });
    expect(notes.at(-1)).toMatch(/^Opening Home Assistant sign-in/);
  });
});

describe('the Wi-Fi form', () => {
  const networks = [{ ssid: 'Example-Home', rssi: -48, secure: true }, { ssid: 'Example-Guest', rssi: -71, secure: false }];
  const form = () => {
    const joinWifi = vi.fn(async () => {});
    const steps = { click: async (_: string, run: () => unknown) => { await run(); }, wifi: async () => {}, scanWifi: async () => {}, joinWifi, homeAssistant: async () => {} };
    render(<Wifi busy={false} steps={steps} setup={{ phase: 'wifi', status: '', over: 'lan', networks }} />);
    return { joinWifi, connect: () => { fireEvent.click(screen.getByRole('button', { name: 'Connect' })); } };
  };
  const password = () => screen.getByLabelText<HTMLInputElement>('Password');
  const type = (value: string) => { fireEvent.change(password(), { target: { value } }); };

  it('asks for the password of a network that has one, and for 8 characters', () => {
    const { joinWifi, connect } = form();
    connect();
    expect(screen.getByRole('alert').textContent).toBe('This network needs a password.');
    expect(password().getAttribute('aria-invalid')).toBe('true');
    type('seven77');
    expect(screen.queryByRole('alert')).toBeNull();
    connect();
    expect(screen.getByRole('alert').textContent).toBe('That password is too short. Wi-Fi passwords have at least 8 characters.');
    expect(joinWifi).not.toHaveBeenCalled();
    type('eight888');
    connect();
    expect(joinWifi).toHaveBeenCalledWith('Example-Home', 'eight888');
  });

  it('an open network joins without one', () => {
    const { joinWifi, connect } = form();
    fireEvent.click(screen.getByRole('radio', { name: /Example-Guest/ }));
    expect(screen.queryByLabelText('Password')).toBeNull();
    connect();
    expect(joinWifi).toHaveBeenCalledWith('Example-Guest', '');
  });

  it('a typed network can go without one, and needs its name', () => {
    const { joinWifi, connect } = form();
    fireEvent.click(screen.getByRole('radio', { name: 'Type a network name…' }));
    expect(screen.getByText('Leave this empty if the network has no password.')).toBeTruthy();
    connect();
    expect(screen.getByRole('alert').textContent).toBe('Choose a network or enter its name.');
    expect(screen.getByRole('heading').textContent).toBe('Connect to Wi-Fi'); // the form stays: nothing was sent
    expect(joinWifi).not.toHaveBeenCalled();
    fireEvent.change(screen.getByLabelText('Network name'), { target: { value: 'Example-Hidden' } });
    expect(screen.queryByRole('alert')).toBeNull();
    connect();
    expect(joinWifi).toHaveBeenLastCalledWith('Example-Hidden', '');
  });

  it('shows the password only when asked, keeps it from the spelling check, and forgets it with the network', () => {
    form();
    type('made-up-secret');
    expect(password().type).toBe('password');
    fireEvent.click(screen.getByRole('button', { name: 'Show password' }));
    expect(password()).toMatchObject({ type: 'text', value: 'made-up-secret' });
    expect(password().getAttribute('spellcheck')).toBe('false');
    expect(password().getAttribute('autocomplete')).toBe('off');
    fireEvent.click(screen.getByRole('radio', { name: 'Type a network name…' }));
    expect(password()).toMatchObject({ type: 'password', value: '' });
  });

  it('a network that never left this page: the send is what failed', () => {
    const steps = { click: async () => {}, wifi: async () => {}, scanWifi: async () => {}, joinWifi: async () => {}, homeAssistant: async () => {} };
    const { container } = render(<Wifi busy={false} steps={steps} setup={{ phase: 'wifi', status: '', over: 'lan', joining: { ssid: 'Example-Home', step: 'err', unsent: true, error: 'why' } }} />);
    expect(container.querySelector('.prow.bad .plabel')?.textContent).toBe('Send it to the panel');
    expect(container.querySelector('.prow.done')).toBeNull();
  });
});

describe('words', () => {
  const read = (path: string) => JSON.parse(readFileSync(join(process.cwd(), path), 'utf8')) as Record<string, string>;
  // French on the page has the curly apostrophe, the panel the straight one
  const same = (s?: string) => s?.replaceAll('’', "'");

  it.each(['en', 'de', 'es', 'fr', 'it', 'nl', 'pl', 'pt-BR', 'sv'])("the dashboard and password words are the panel's own in %s", (lang) => {
    const here = read(`src/i18n/catalogs/setup/${lang}.json`);
    const panel = read(`../../../core/src/main/resources/dev/glassworks/i18n/onboarding/${lang}.json`);
    for (const [k, p] of Object.entries({
      'ha.engine': 'dashboard.mode', 'ha.browser': 'dashboard.familiar', 'ha.browser.hint': 'dashboard.familiar.detail', 'ha.vitro': 'dashboard.faster',
      'ha.vitro.hint': 'dashboard.faster.detail', 'ha.frontend.detail': 'dashboard.frontend_view', 'ha.mixed.detail': 'dashboard.mixed_view', 'ha.unchecked.detail': 'dashboard.unknown_view',
      'wifi.password.needed': 'wifi.reason.sae_password', 'wifi.password.short': 'wifi.password.short', 'wifi.password.show': 'wifi.password.show', 'wifi.password.hide': 'wifi.password.hide',
    })) expect(same(here[k]), `${lang} ${k}`).toBe(same(panel[`onboarding.${p}`]));
    for (const k of Object.keys(here).filter((x) => /^ha\.(browser|vitro|native|frontend|mixed|unchecked)/.test(x))) expect(here[k], k).not.toMatch(/Vitro|frontend|native/i);
  });

  it("the radio's Off is this page's word, not the panel's English", async () => {
    const { lan, setup } = await page({}, (p) => { p.st.radio.status = 'Off: radio idle'; });
    await lan.radio();
    expect(setup().note).toBe('Status: Off');
    const { madeFrom } = await import('../src/i18n/made');
    expect(madeFrom(setup().note!)).toMatchObject({ key: 'radio.status' });
    expect(read('src/i18n/catalogs/setup/de.json')['radio.state.off']).toBe('Aus');
  });
});
