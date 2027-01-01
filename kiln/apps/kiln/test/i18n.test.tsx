// @vitest-environment jsdom
// Kiln in other languages (docs/i18n.md): the catalogs agree with English and with the list of languages, the early
// script picks what the provider picks, and the screens speak the chosen language, English without a provider.
import { argumentsOf, format, pickLanguage } from '@glassworks/i18n';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { StartOverDialog } from '../src/components/Nav';
import { Shell } from '../src/components/Shell';
import { AVAILABLE, LANG_KEY, PENDING_ATTR } from '../src/i18n/available';
import { earlyScript } from '../src/i18n/early';
import { displayFrame, loadFrameNames } from '../src/i18n/frameNames';
import { I18nProvider, useLanguage, useText, type Namespace } from '../src/i18n/I18n';
import { KilnI18n } from '../src/i18n/KilnI18n';
import { kilnText, loadKiln } from '../src/i18n/kiln';
import { rich } from '../src/i18n/rich';
import { loadSetup, setupText, useSetupT } from '../src/i18n/setup';
import { LanPage } from '../src/lan/LanPage';
import { FULL_RAIL, RAN_OUT, type LanSession, type LanView } from '../src/lan/lanSession';
import { joinNote } from '../src/setup/channelSetup';
import { radioPlan } from '../src/setup/radioPlan';
import { Wifi } from '../src/setup/steps';

afterEach(() => {
  cleanup();
  localStorage.clear();
  document.documentElement.removeAttribute(PENDING_ATTR);
  document.documentElement.lang = '';
});

// jsdom gives import.meta.url an http scheme; vitest runs from this app's folder
const root = join(process.cwd(), 'src/i18n/catalogs/');
const NAMESPACES: Namespace[] = ['setup', 'kiln'];
const read = (ns: string, lang: string): Record<string, string> => JSON.parse(readFileSync(`${root}${ns}/${lang}.json`, 'utf8'));

describe('catalogs', () => {
  it('registers every discovered language in both namespaces', () => {
    const tags = new Set(NAMESPACES.flatMap((ns) => readdirSync(join(root, ns))
      .filter((file) => file.endsWith('.json')).map((file) => file.slice(0, -5))));
    for (const tag of tags) {
      for (const ns of NAMESPACES) {
        expect(readdirSync(join(root, ns)), `Missing ${ns}/${tag}.json`).toContain(`${tag}.json`);
      }
      expect(AVAILABLE, `Run check.py --update-loaders for ${tag}`).toContain(tag);
    }
    expect(AVAILABLE[0]).toBe('en');
  });

  it('loads every listed language, and English for the rest', async () => {
    for (const lang of AVAILABLE.filter((l) => l !== 'en')) {
      expect(await loadSetup(lang)).toEqual(read('setup', lang));
      expect(await loadKiln(lang)).toEqual(read('kiln', lang));
    }
    expect(await loadKiln('xx')).toEqual({});
    for (const odd of ['constructor', 'toString', '__proto__', 'hasOwnProperty']) {
      expect(await loadSetup(odd), odd).toEqual({});
      expect(await loadKiln(odd), odd).toEqual({});
    }
  });

  it("keeps each translation to English's keys and arguments, and every message well formed", () => {
    for (const ns of NAMESPACES) {
      const en = read(ns, 'en');
      for (const m of Object.values(en)) expect(() => format(m)).not.toThrow();
      for (const lang of AVAILABLE.filter((l) => l !== 'en')) {
        for (const [key, m] of Object.entries(read(ns, lang))) {
          expect(en, `${ns}/${lang}: ${key}`).toHaveProperty([key]);
          // a form of an argument (`{the.dat}`, docs/i18n.md) is that argument
          const base = (m: string) => [...new Set([...argumentsOf(m)].map((x) => x.split('.')[0]))].sort();
          expect(base(m), `${ns}/${lang}: ${key}`).toEqual(base(en[key]!));
        }
      }
    }
  });
});

describe('frame text at the flow boundary', () => {
  it('shows the German recovery steps while keeping missing text and the session in English', async () => {
    const patch = (await loadFrameNames('de')).frames?.get('aqara-s1-plus');
    const frame = {
      the: 'the panel', recoverySteps: ['Unplug', 'Unscrew', 'Lift', 'Find', 'Hold', 'Release'],
      time: { total: 'about 10 minutes', steps: { install: 'a minute' } },
      drivers: { win: 'Windows driver' }, undo: { keep: { detail: 'Keep settings' } },
    };
    const view = displayFrame(frame, patch);
    expect(view.recoverySteps[1]).toContain('9 Schrauben');
    expect(view.time).toEqual({ total: 'etwa 10 Minuten', steps: { install: 'a minute' } });
    expect(view.drivers.win).toContain('im Wiederherstellungsmodus');
    expect(view.undo.keep.detail).toContain('Einstellungen');
    expect(view.the).toBe('the panel');
    expect(frame.recoverySteps[1]).toBe('Unscrew');
    expect(displayFrame(frame)).toBe(frame);
  });

  it('routes words to the standard, USB and image views and leaves machine data alone', () => {
    const connect = { title: 'Connect', pick: 'USB device' };
    const words = { 'inPlace.startOver': 'Start over' };
    const frame = {
      board: 'board', apk: { line: 'line', abi: 'abi' }, connect, imageFlow: { inPlace: { words } },
      help: { undo: 'https://example.org' }, drivers: { guide: 'https://example.org' },
      grants: { camera: { name: 'Camera' } },
    };
    expect(displayFrame(frame, { words: { asks: { connect: { title: 'Verbinden' } } } }).connect.title).toBe('Verbinden');
    const view = displayFrame(frame, { device: {
      words: { 'inPlace.startOver': 'Neu starten' }, connect: { title: 'Verbinden', pick: 'x' },
      board: 'x', apk: { line: 'x', abi: 'x' }, help: { undo: 'x' }, drivers: { guide: 'x' },
      grants: { camera: { name: 'Kamera' } },
    } });
    expect(view).toEqual({ ...frame, connect: { ...connect, title: 'Verbinden' },
      imageFlow: { inPlace: { words: { 'inPlace.startOver': 'Neu starten' } } }, grants: { camera: { name: 'Kamera' } } });
  });
});

describe('the early script', () => {
  const run = (languages: string[], picked?: string) => {
    document.documentElement.removeAttribute(PENDING_ATTR);
    localStorage.clear();
    if (picked) localStorage.setItem(LANG_KEY, picked);
    vi.spyOn(navigator, 'languages', 'get').mockReturnValue(languages);
    new Function(earlyScript())();
    return document.documentElement.hasAttribute(PENDING_ATTR);
  };

  it('hides the page exactly when the provider would pick a language other than English', () => {
    vi.useFakeTimers();
    for (const prefs of [['de-AT'], ['en-US', 'de'], ['ja', 'de'], ['fr-CA'], ['ja'], []]) {
      expect(run(prefs), prefs.join()).toBe(pickLanguage(prefs, AVAILABLE) !== 'en');
    }
    expect(run(['de'], 'en')).toBe(false);
    expect(run(['en'], 'de')).toBe(true);
    vi.advanceTimersByTime(2500);
    expect(document.documentElement.hasAttribute(PENDING_ATTR)).toBe(false);
    vi.useRealTimers();
  });
});

const steps = [
  { name: 'Connect', mark: 'done' as const },
  { name: 'Install', mark: 'now' as const },
  { name: 'Set up', mark: 'todo' as const },
];

describe('screens', () => {
  it('speak English with no provider, as every other test renders them', () => {
    render(<StartOverDialog open onOpenChange={() => {}} onConfirm={() => {}} resets={[]} keeps={[]} the="the panel" />);
    expect(screen.getByRole('heading', { name: 'Start over?' })).toBeTruthy();
    expect(screen.getByText('The install begins again from its first screen. Nothing more is written to the panel until you go on.')).toBeTruthy();
  });

  it("follow the browser's language, and a pick, which is remembered", async () => {
    vi.spyOn(navigator, 'languages', 'get').mockReturnValue(['de-DE', 'en']);
    document.documentElement.setAttribute(PENDING_ATTR, '');
    render(
      <I18nProvider loaders={{ setup: loadSetup, kiln: loadKiln }}>
        <Shell steps={steps} level={1}>
          <StartOverDialog open onOpenChange={() => {}} onConfirm={() => {}} resets={[]} keeps={[]} the="das Panel" />
        </Shell>
      </I18nProvider>,
    );
    // the catalogs load by dynamic import: as long as that takes on a busy machine
    expect(await screen.findByRole('heading', { name: 'Neu beginnen?' }, { timeout: 2000 })).toBeTruthy();
    expect(screen.getByText('Schritt 2 von 3')).toBeTruthy();
    expect(document.documentElement.lang).toBe('de');
    expect(document.documentElement.hasAttribute(PENDING_ATTR)).toBe(false);

    // the open dialog hides the rest from the accessibility tree, the picker with it
    fireEvent.change(screen.getByRole('combobox', { name: 'Sprache', hidden: true }), { target: { value: 'en' } });
    expect(await screen.findByRole('heading', { name: 'Start over?' }, { timeout: 2000 })).toBeTruthy();
    expect(screen.getByText('Step 2 of 3')).toBeTruthy();
    expect(localStorage.getItem(LANG_KEY)).toBe('en');
  });

  it('fall back to English, key by key, for text a language lacks', async () => {
    render(
      <I18nProvider loaders={{ setup: async () => ({ 'nav.startOver.title': 'Neu beginnen?' }) }} initial={{ lang: 'de', catalogs: { setup: { 'nav.startOver.title': 'Neu beginnen?' } } }}>
        <StartOverDialog open onOpenChange={() => {}} onConfirm={() => {}} resets={[]} keeps={[]} the="the panel" />
      </I18nProvider>,
    );
    expect(screen.getByRole('heading', { name: 'Neu beginnen?' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Keep going' })).toBeTruthy();
  });

  it("keep a namespace that never loads in English, and still apply the others and show the page", async () => {
    document.documentElement.setAttribute(PENDING_ATTR, '');
    render(
      <I18nProvider loaders={{ setup: () => new Promise(() => {}), kiln: async () => read('kiln', 'de') }} initial={undefined} timeoutMs={20}>
        <Shell steps={steps} level={1}>
          <StartOverDialog open onOpenChange={() => {}} onConfirm={() => {}} resets={[]} keeps={[]} the="the panel" />
        </Shell>
      </I18nProvider>,
    );
    vi.spyOn(navigator, 'languages', 'get').mockReturnValue(['de']);
    fireEvent.change(screen.getByRole('combobox', { hidden: true }), { target: { value: 'de' } });
    await act(() => new Promise((r) => setTimeout(r, 60)));
    expect(screen.getByText('Schritt 2 von 3')).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Start over?' })).toBeTruthy();
    expect(document.documentElement.hasAttribute(PENDING_ATTR)).toBe(false);
  });

  it('show a pick at once, and let a newer pick win over a slower one', async () => {
    let finishGerman: (c: Record<string, string>) => void = () => {};
    const kiln = (lang: string) => (lang === 'de' ? new Promise<Record<string, string>>((r) => { finishGerman = r; }) : loadKiln(lang));
    render(
      <I18nProvider loaders={{ kiln }}>
        <Shell steps={steps} level={1}><p>body</p></Shell>
      </I18nProvider>,
    );
    await act(() => new Promise((r) => setTimeout(r, 0)));
    const pick = () => screen.getByRole('combobox') as HTMLSelectElement;
    fireEvent.change(pick(), { target: { value: 'de' } });
    expect(pick().value).toBe('de');
    expect(screen.getByText('Step 2 of 3')).toBeTruthy();
    fireEvent.change(pick(), { target: { value: 'en' } });
    await act(() => new Promise((r) => setTimeout(r, 0)));
    await act(async () => { finishGerman(read('kiln', 'de')); await new Promise((r) => setTimeout(r, 0)); });
    expect(pick().value).toBe('en');
    expect(screen.getByText('Step 2 of 3')).toBeTruthy();
  });
});

// A session's text (made.ts): English in its state, the person's language on screen.
const german = () => ({ lang: 'de', catalogs: { setup: read('setup', 'de'), kiln: read('kiln', 'de') } });

function Show({ s }: { s?: string }) {
  const tx = useText();
  const { choose } = useLanguage();
  return <><p data-testid="shown">{tx(s)}</p><button type="button" onClick={() => choose?.('en')}>en</button></>;
}

describe('frame names', () => {
  it.each([
    ['the panel', 'Auf dem Panel erledigen'],
    ['the Mirror', 'Auf dem Mirror erledigen'],
    ['the tablet', 'Auf dem Tablet erledigen'],
    [undefined, 'Auf dem Panel erledigen'],
    ['my device', 'Auf my device erledigen'],
  ])('names %s in the dative on the Wi-Fi step', async (the, skip) => {
    localStorage.setItem(LANG_KEY, 'de');
    const wifi = { the, click: vi.fn(), wifi: vi.fn(), scanWifi: vi.fn(), joinWifi: vi.fn(), homeAssistant: vi.fn() };
    render(<KilnI18n><Wifi busy={false} steps={wifi} setup={{ phase: 'wifi', status: '' }} /></KilnI18n>);
    expect(screen.getByRole('button', { name: `Do it on ${the ?? 'the panel'}` })).toBeTruthy();
    expect(await screen.findByRole('button', { name: skip })).toBeTruthy();
  });

  it('keeps both names English when the message falls back to English', async () => {
    const names = await loadFrameNames('de');
    const initial = { lang: 'de', catalogs: { kiln: {}, names } };
    render(
      <I18nProvider loaders={{}} initial={initial}>
        <Show s={kilnText('image.row.connect', { the: 'the tablet' })} />
        <Show s={kilnText('app.checks.ready', { short: 'tablet' })} />
      </I18nProvider>,
    );
    expect(screen.getByText('Connect to the tablet')).toBeTruthy();
    expect(screen.getByText('Your tablet is ready for the install')).toBeTruthy();
  });

  it('shows English arguments from a session in the current language', async () => {
    localStorage.setItem(LANG_KEY, 'de');
    const note = kilnText('standard.connecting', { the: 'the Mirror' });
    expect(note).toBe('Connecting to the Mirror. Make sure it\'s powered on and plugged in.');
    render(<KilnI18n><Show s={note} /></KilnI18n>);
    expect(await screen.findByText('Verbindung zu dem Mirror wird hergestellt. Achte darauf, dass der Mirror läuft und angeschlossen ist.')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'en' }));
    expect(await screen.findByText('Connecting to the Mirror. Make sure it\'s powered on and plugged in.')).toBeTruthy();
  });
});

describe('text made outside React', () => {
  it('stays English in the state, and shows in the language picked, following a new pick', async () => {
    const note = joinNote('Home Net');
    expect(note).toBe("The panel is switching to Home Net now. This page can't follow it across networks, so continue on the panel's screen and reconnect this device to your regular Wi-Fi.");
    render(<I18nProvider loaders={{ setup: loadSetup }} initial={german()}><Show s={note} /></I18nProvider>);
    expect(screen.getByTestId('shown').textContent).toBe(format(read('setup', 'de')['wifi.lan.joinNote']!, { ssid: 'Home Net' }));
    fireEvent.click(screen.getByRole('button', { name: 'en' }));
    await act(() => new Promise((r) => setTimeout(r, 0)));
    expect(screen.getByTestId('shown').textContent).toBe(note);
  });

  it("translates the arguments it names as made, and leaves the panel's own words as they are", () => {
    const nested = setupText('radio.status', { status: setupText('radio.switching') }, ['status']);
    const { rerender } = render(<I18nProvider loaders={{ setup: loadSetup }} initial={german()}><Show s={nested} /></I18nProvider>);
    expect(screen.getByTestId('shown').textContent).toBe('Status: Funk wird umgeschaltet…');
    rerender(<I18nProvider loaders={{ setup: loadSetup }} initial={german()}><Show s="Zigbee coordinator, 3 devices" /></I18nProvider>);
    expect(screen.getByTestId('shown').textContent).toBe('Zigbee coordinator, 3 devices');
  });

  it("keeps a network's name as it is, even one that reads like a text Kiln made (CodeRabbit on #1949)", () => {
    const ssid = setupText('lan.connectingNote'); // "Connecting to the panel.", a valid SSID
    render(<I18nProvider loaders={{ setup: loadSetup }} initial={german()}><Show s={joinNote(ssid)} /></I18nProvider>);
    expect(screen.getByTestId('shown').textContent).toBe(format(read('setup', 'de')['wifi.lan.joinNote']!, { ssid: 'Connecting to the panel.' }));
  });

  it("names the device by its Noun: English's text in the state, the language's own on screen (#1948)", () => {
    const panel = { text: 'das Panel', forms: { acc: 'das Panel', dat: 'dem Panel' }, en: 'the panel' };
    const skip = setupText('wifi.skip', { the: panel });
    expect(skip).toBe('Do it on the panel');
    render(<I18nProvider loaders={{ setup: loadSetup }} initial={german()}><Show s={skip} /></I18nProvider>);
    // the German asks for the dative (`auf {the.dat}`), and the Noun has it
    expect(screen.getByTestId('shown').textContent).toBe('Auf dem Panel erledigen');
  });

  it('the radio instructions leave a place to fill in when the panel has no address', () => {
    expect(JSON.stringify(radioPlan('zigbee_tcp', undefined, '', ''))).toContain('socket://PANEL_IP:6638');
    expect(JSON.stringify(radioPlan('zigbee_tcp', '192.0.2.10', '', ''))).toContain('socket://192.0.2.10:6638');
  });

  it('carries a radio plan whole into another language', () => {
    const plan = radioPlan('zigbee_tcp', '192.0.2.10', 'http://homeassistant.local:8123', '')!;
    expect(plan.steps[0]!.title).toBe('First, add the panel to Home Assistant');
    render(<I18nProvider loaders={{ setup: loadSetup }} initial={german()}><Show s={plan.steps[0]!.title} /></I18nProvider>);
    expect(screen.getByTestId('shown').textContent).toBe('Füge zuerst das Panel zu Home Assistant hinzu');
  });
});

describe("the panel's setup page (/setup)", () => {
  const page = (view: LanView, lang = 'de') => {
    const state = { view, rail: FULL_RAIL };
    const lan = { subscribe: () => () => {}, get: () => state } as unknown as LanSession;
    return render(<I18nProvider loaders={{ setup: loadSetup }} initial={{ lang, catalogs: { setup: read('setup', lang) } }}><LanPage lan={lan} /></I18nProvider>);
  };

  it("speaks the phone's language: its title, rail, screens, and the session's notes", () => {
    page({ at: 'pair', open: true, shown: false, note: RAN_OUT });
    expect(document.title).toBe('Dieses Panel einrichten · Glassworks');
    expect(screen.getByRole('heading', { name: 'Mit dem Panel koppeln' })).toBeTruthy();
    expect(screen.getByText(read('setup', 'de')['lan.pair.ranOut']!)).toBeTruthy();
    expect(screen.getByRole('navigation', { name: 'Schritte' }).textContent).toContain('WLAN');
    expect(screen.getByRole('button', { name: 'Code auf dem Panel anzeigen' })).toBeTruthy();
  });

  it('offers the shortened server address inline without submitting the form', () => {
    const address = 'https://homeassistant.local';
    const error = setupText('ha.error.serverAddress', { address });
    page({ at: 'setup', setup: { phase: 'ha', ha: { signedIn: false }, error } });
    const template = read('setup', 'de')['ha.error.serverAddress'];
    if (!template) throw new Error('Missing German server address message');
    expect(screen.getByRole('alert').textContent).toBe(format(template, { address }));
    fireEvent.click(screen.getByRole('button', { name: address }));
    expect((screen.getByRole('textbox') as HTMLInputElement).value).toBe(address);
  });

  it.each(AVAILABLE)('points to the panel’s Security section and highlights its action in %s', (lang) => {
    const file = join(process.cwd(), '../../../core/src/main/resources/dev/glassworks/i18n/settings', `${lang}.json`);
    const settings: Record<string, string> = JSON.parse(readFileSync(file, 'utf8'));
    const { container } = page({ at: 'pair', open: false, shown: false }, lang);
    const allow = settings['settings.security.allowSetup']!;
    const message = container.querySelector('.lede')!;
    expect(message.textContent).toContain(settings['settings.security.title']);
    expect(message.querySelector('b')!.textContent).toBe(allow);
    expect(message.textContent).toBe(format(read('setup', lang)['lan.pair.off.body']!, { allow }));
  });
});

describe('rich', () => {
  function Bold() {
    const t = useSetupT();
    return <p data-testid="rich">{rich(t, 'lan.pair.off.body', { allow: <b>{t('lan.pair.off.allow')}</b> })}</p>;
  }

  it('is the English sentence with the markup in place, without a provider', () => {
    render(<Bold />);
    const p = screen.getByTestId('rich');
    expect(p.querySelector('b')!.textContent).toBe('Allow setup over the network');
    expect(p.textContent).toContain('Settings → Security and choose Allow setup over the network.');
  });
});
