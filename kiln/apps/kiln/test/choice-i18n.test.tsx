// @vitest-environment jsdom
// Mirror choice screen translates summaries, trade-offs, licences, and durations across all languages.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { cleanup, render } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { AppSession } from '../src/device/appSession';
import { ImageFlow } from '../src/device/DevicePage';
import { imageDemo } from '../src/device/imageDemo';
import { I18nProvider } from '../src/i18n/I18n';
import { loadFrameNames } from '../src/i18n/frameNames';
import { REPO } from './contract/harness';
import { mirrorEntry, mirrorFrame } from './mirror-frame';
import { MIRROR_IMAGES } from '@glassworks/lululemon-mirror-installer';

const LANGS = ['de', 'fr', 'es', 'nl', 'it', 'pt-BR', 'pl', 'sv'] as const;

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});

afterEach(() => { cleanup(); });

const readCatalog = (ns: string, lang: string) =>
  JSON.parse(readFileSync(join(REPO, 'kiln/apps/kiln/src/i18n/catalogs', ns, `${lang}.json`), 'utf8'));

describe('Mirror choice screen localization', () => {
  it.each(LANGS)('renders translated summaries, trade-offs, licences, and durations in %s', async (lang) => {
    const names = await loadFrameNames(lang);
    const { image } = await imageDemo(mirrorEntry, 'image-choose-open', true);
    const app = new AppSession({ frame: mirrorFrame, connect: async () => { throw new Error('off'); } }, true);

    render(
      <I18nProvider
        loaders={{}}
        initial={{
          lang,
          catalogs: { setup: readCatalog('setup', lang), kiln: readCatalog('kiln', lang), names },
        }}
      >
        <ImageFlow image={image} app={app} />
      </I18nProvider>,
    );

    const text = document.body.textContent ?? '';
    expect(text).not.toContain('Keeps lululemon’s system');
    expect(text).not.toContain('Saves a restore point');
    expect(text).not.toContain('Replaces lululemon’s system');
    expect(text).not.toContain('Loses hardware video decoding');
    expect(text).not.toContain('Replaces everything on the Mirror');
    expect(text).not.toContain('the image’s parts keep their own');
    expect(text).not.toContain('about 10 minutes');
    if (lang !== 'fr') expect(text).not.toContain('20–30 minutes');
  });

  it('says in English exactly what each recipe says, so the two can’t drift apart', () => {
    const words = mirrorFrame.words as Record<string, string | undefined>;
    for (const r of MIRROR_IMAGES) {
      expect(words[`choice.${r.id}.summary`]).toBe(r.summary);
      expect(words[`choice.${r.id}.trade`]).toBe(r.advice?.trade);
      if (r.community) expect(words[`choice.${r.id}.licence`]).toBe(r.licence);
    }
  });

  it('never says Undo brings everything back: app data starts fresh', () => {
    const ptBR = JSON.stringify(JSON.parse(readFileSync(join(REPO, 'frames/lululemon-mirror/design/words/pt-BR.json'), 'utf8')));
    expect(ptBR).not.toContain('Desfazer restaura tudo');
  });

  it('uses a non-breaking hyphen before Tablet in the German Android landing title', () => {
    const de = readCatalog('kiln', 'de');
    expect(de['landing.android.title']).toContain('\u2011Tablet');
    expect(de['landing.android.title']).not.toContain(' -Tablet');
  });
});
