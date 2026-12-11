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
import { I18nProvider, type Namespace } from '../src/i18n/I18n';
import { loadKiln } from '../src/i18n/kiln';
import { loadSetup } from '../src/i18n/setup';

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
  it('has a file for every language Kiln lists, in every namespace, and nothing else', () => {
    for (const ns of NAMESPACES) {
      expect(readdirSync(`${root}${ns}`).sort(), ns).toEqual(AVAILABLE.map((l) => `${l}.json`).sort());
    }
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
          expect([...argumentsOf(m)].sort(), `${ns}/${lang}: ${key}`).toEqual([...argumentsOf(en[key]!)].sort());
        }
      }
    }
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
    await act(() => new Promise((r) => setTimeout(r, 0)));
    expect(screen.getByRole('heading', { name: 'Neu beginnen?' })).toBeTruthy();
    expect(screen.getByText('Schritt 2 von 3')).toBeTruthy();
    expect(document.documentElement.lang).toBe('de');
    expect(document.documentElement.hasAttribute(PENDING_ATTR)).toBe(false);

    // the open dialog hides the rest from the accessibility tree, the picker with it
    fireEvent.change(screen.getByRole('combobox', { name: 'Sprache', hidden: true }), { target: { value: 'en' } });
    await act(() => new Promise((r) => setTimeout(r, 0)));
    expect(screen.getByRole('heading', { name: 'Start over?' })).toBeTruthy();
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
      <I18nProvider loaders={{ setup: () => new Promise(() => {}), kiln: loadKiln }} initial={undefined} timeoutMs={20}>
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
