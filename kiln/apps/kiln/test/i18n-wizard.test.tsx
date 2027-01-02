// @vitest-environment jsdom
// The wizard in another language (docs/i18n.md): its rail, its screens, and what its session made in English (a failure
// explained, Done), shown in German; and the same screens in English without a provider, as every other test has them.
import { act, cleanup, render, screen } from '@testing-library/react';
import { readFileSync } from 'node:fs';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { frame as s1PlusUi, demoFrame as s1Demo } from './s1-frame';
import { I18nProvider } from '../src/i18n/I18n';
import { demoSession } from '../src/wizard/demo';
import { explain } from '../src/wizard/explain';
import { Wizard } from '../src/wizard/Wizard';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(() => cleanup());

const read = (ns: string): Record<string, string> => JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/${ns}/de.json`, 'utf8'));
const panel = { text: 'das Panel', forms: { acc: 'das Panel', dat: 'dem Panel' }, en: 'the panel' };
const german = { lang: 'de', catalogs: { setup: read('setup'), kiln: read('kiln'), names: { the: new Map([['the panel', panel]]) } } };

function wizard(de: boolean) {
  const s = demoSession(s1Demo, 'connect');
  const page = <Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />;
  render(de ? <I18nProvider loaders={{}} initial={german}>{page}</I18nProvider> : page);
  return s;
}

describe('the wizard in German', () => {
  it('names its rail and Connect screen in German, and stays English without a provider', () => {
    const s = wizard(true);
    expect(screen.getByRole('heading', { name: 'Versetzen wir das Panel in den Wiederherstellungsmodus' })).toBeTruthy();
    expect(screen.getAllByText('Installieren').length).toBeGreaterThan(0);
    expect(screen.getByRole('button', { name: 'Verbinden' })).toBeTruthy();
    s.close();
    cleanup();
    const en = wizard(false);
    expect(screen.getByRole('heading', { name: 'Let’s put the panel in recovery mode' })).toBeTruthy();
    en.close();
  });

  it('shows a failure the session explained in English in German', () => {
    const s = wizard(true);
    const failure = explain(new DOMException('No device selected.', 'NotFoundError'), 1, 'none');
    expect(failure.title).toBe("Kiln can't see your panel");
    act(() => s.store.dispatch({ type: 'fail', failure }));
    expect(screen.getByRole('heading', { name: 'Kiln sieht dein Panel nicht' })).toBeTruthy();
    expect(screen.getByText('Keine Sorge, es wurde nichts auf dein Panel geschrieben.')).toBeTruthy();
    s.close();
  });
});
