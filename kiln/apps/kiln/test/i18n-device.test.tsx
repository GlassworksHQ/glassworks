// @vitest-environment jsdom
// The device flows in another language (docs/i18n.md): the image install's screens, its rail, and what its session made
// in English (a connect error, a blocked reason), in German; the device's own name stays the frame's `the`.
import { act, cleanup, render, screen } from '@testing-library/react';
import { readFileSync } from 'node:fs';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { ImageFlow } from '../src/device/DevicePage';
import { fallbackWords } from '../src/device/inPlace';
import { ReceiveScreen } from '../src/device/InPlaceScreens';
import { imageDemo, type ImageDemo } from '../src/device/imageDemo';
import { pickedNothing } from '../src/device/say';
import { I18nProvider } from '../src/i18n/I18n';
import { handTo, mirrorEntry } from './mirror-frame';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(() => cleanup());

const de = (ns: string): Record<string, string> => JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/${ns}/de.json`, 'utf8'));
const german = { lang: 'de', catalogs: { setup: de('setup'), kiln: de('kiln') } };

async function show(d: ImageDemo) {
  const out = await imageDemo(mirrorEntry, d, true, {}, handTo().handOver);
  render(<I18nProvider loaders={{}} initial={german}><ImageFlow image={out.image} app={out.app} /></I18nProvider>);
  await act(() => new Promise((r) => setTimeout(r, 50)));
  return out;
}

describe('the image install in German', () => {
  it('asks the owner to confirm startup after a restore', async () => {
    await show('place-undo-startup');
    expect(screen.getByRole('heading', { name: 'Startbildschirm prüfen' })).toBeTruthy();
    expect(document.body.textContent).toContain('The Mirror hat alles angenommen, was Kiln geschrieben hat.');
    expect(screen.getByRole('button', { name: 'Ich sehe den ursprünglichen Startbildschirm' })).toBeTruthy();
  });

  it('names the choice, its rail and its button in German, with the frame naming the device', async () => {
    await show('image-choose');
    expect(screen.getByRole('heading', { name: 'Wie möchtest du the Mirror einrichten?' })).toBeTruthy();
    expect([...document.querySelectorAll('.steps > li')].map((li) => li.textContent)).toContain('Auswählen');
    expect(screen.getByRole('button', { name: 'Weiter' })).toBeTruthy();
  });

  it('shows what the session made in English in German: a stopped write, and a connect nobody picked', async () => {
    const { image } = await show('flash-error');
    expect(screen.getByRole('heading', { name: 'Die Installation wurde angehalten' })).toBeTruthy();
    const said = pickedNothing(image.frame);
    expect(said).toBe("Nothing was picked. Click Connect and pick the Mirror, listed as “Android”, in the browser's list.");
    act(() => (image as unknown as { set(p: object): void }).set({ connectError: said, wifiOnFailed: true }));
    expect(screen.getByText('Es wurde nichts ausgewählt. Klicke auf „Verbinden“ und wähle the Mirror, aufgeführt als „Android“, in der Liste des Browsers.')).toBeTruthy();
  });
});

describe('the in-place copy in German', () => {
  it('shows the transfer, its channel, the time left and why it moved to Bluetooth', () => {
    const why = fallbackWords({ reason: 'timeout' } as Parameters<typeof fallbackWords>[0]);
    expect(why).toBe('The local network stopped answering, so Kiln switched to Bluetooth.');
    render(<I18nProvider loaders={{}} initial={german}>
      <ReceiveScreen stage="transferring" channel="ble" bluetoothAvailable progress={{ receivedBytes: 2 * 1024 * 1024, totalBytes: 8 * 1024 * 1024, bytesPerSecond: 20 * 1024, etaSeconds: 300 }}
        agentPageUrl={null} fallbackReason={why} errorMessage={null} words={{ the: 'the Mirror' }} onConnectBluetooth={() => {}} onPickFile={() => {}} />
    </I18nProvider>);
    expect(screen.getByRole('heading', { name: 'Kopieren von the Mirror' })).toBeTruthy();
    expect(screen.getByText('Das lokale Netzwerk hat nicht mehr geantwortet, daher hat Kiln zu Bluetooth gewechselt.')).toBeTruthy();
    expect(screen.getByText('Noch etwa 5 Minuten')).toBeTruthy();
    expect(screen.getByText('2.0 MB von 8.0 MB · 20 KB/s')).toBeTruthy();
  });
});
