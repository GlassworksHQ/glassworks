// @vitest-environment jsdom
// A release line with no stable release yet (#4902): Kiln downloads its newest X.Y.Z-beta.N APK through
// Refract, shows one quiet beta line before the person starts (and not repeated on later steps), keeps
// stable-line pages unchanged, and handles beta version strings cleanly in report validation and links.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { fakeMirrorApk } from '@glassworks/lululemon-mirror-installer/fakes';
import { fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { AndroidLanding } from '../src/components/AndroidLanding';
import { ApkDownload } from '../src/components/ApkDownload';
import { DevicePage } from '../src/device/DevicePage';
import { download, type Release } from '../src/device/onDevice/model';
import { OnDeviceFrame, TabletScreens } from '../src/device/onDevice/OnDevicePage';
import { Screens } from '../src/device/UsbPage';
import { loadFrameNames } from '../src/i18n/frameNames';
import { I18nProvider } from '../src/i18n/I18n';
import { loadKiln } from '../src/i18n/kiln';
import { loadSetup } from '../src/i18n/setup';
import { demoRelease, fakeReleaseRoute } from '../src/release/demo';
import { EMPTY, problems } from '../src/report/report';
import { demoSession, enterDemo } from '../src/wizard/demo';
import { registry } from '../src/wizard/registry';
import { Session } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';
import { ANDROID_BASE, android, androidSim, AndroidSession } from './android-frame';
import { MIRROR_BASE, mirrorEntry, mirrorFrame } from './mirror-frame';
import { demoFrame as s1Demo, frame as s1Ui } from './s1-frame';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  window.scrollTo = (() => {}) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});

const open: Session[] = [];
afterEach(() => {
  cleanup();
  for (const s of open.splice(0)) s.close();
  registry.clear();
  vi.unstubAllGlobals();
  history.replaceState(null, '', '/');
});

describe('beta-only release line (#4902)', () => {
  it('builds Refract download URLs for -beta.N tags and versions', () => {
    const r: Release = {
      state: 'out',
      tag: 'generic-android-v1.3.0-beta.10',
      version: '1.3.0-beta.10',
      assets: ['glassworks-generic-android-arm64-v8a-1.3.0-beta.10.apk'],
      beta: true,
    };
    expect(download(r, 'arm64-v8a')).toEqual({
      href: 'https://refract.glassworks.dev/glassworks/generic-android-v1.3.0-beta.10/glassworks-generic-android-arm64-v8a-1.3.0-beta.10.apk',
      name: 'glassworks-generic-android-arm64-v8a-1.3.0-beta.10.apk',
      version: '1.3.0-beta.10',
    });
  });

  it('accepts a beta version in the report form', () => {
    const p = problems({ ...EMPTY, model: 'Panel', android: '11', osKind: 'stock', flow: 'usb', worked: 'yes', didnt: 'none', appVersion: '1.3.0-beta.10' });
    expect(p.appVersion).toBeUndefined();
  });

  it('wizard Connect shows one quiet beta line before starting, no warning box, one ember button, and hides it for stable and later steps', async () => {
    const stable = demoSession(s1Demo, 'connect');
    open.push(stable);
    render(<Wizard session={stable} frame={s1Ui} base="/aqara-s1-plus" />);
    await act(() => enterDemo(stable, s1Demo, 'connect'));
    expect(screen.queryByText(/This is a beta\./)).toBeNull();
    cleanup();

    const beta = demoSession(s1Demo, 'connect-beta');
    open.push(beta);
    render(<Wizard session={beta} frame={s1Ui} base="/aqara-s1-plus" />);
    await act(() => enterDemo(beta, s1Demo, 'connect-beta'));
    expect(screen.getByText("This is a beta. There's no finished release yet.")).toBeTruthy();
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    expect(document.querySelector('.warnbox')).toBeNull();

    // Not repeated once past Connect (e.g. on Firing)
    await act(() => { beta.store.dispatch({ type: 'start', flow: 'install', now: Date.now() }); });
    expect(screen.queryByText(/This is a beta\./)).toBeNull();
  });

  const sessionWith = (checkBeta: () => Promise<boolean>) => {
    const s = new Session({
      recipe: s1Ui.recipe,
      frame: s1Ui,
      devices: {
        knownFastboot: async () => undefined,
        requestFastboot: async () => { throw new Error('unused'); },
        knownAdb: async () => undefined,
        requestAdb: async () => { throw new Error('unused'); },
      },
      requestFel: async () => { throw new Error('unused'); },
      asset: async () => new Uint8Array(),
      hasAsset: async () => false,
      checkBeta,
      backups: { save: async () => {}, original: async () => undefined, files: async () => [] },
      loadKey: async () => ({ publicKey: 'QAAAAtest kiln@test' }) as never,
    });
    open.push(s);
    return s;
  };

  it('wizard Session.checkBeta queries once on Connect and surfaces a beta line', async () => {
    const checkBeta = vi.fn(async () => true);
    render(<Wizard session={sessionWith(checkBeta)} frame={s1Ui} base="/aqara-s1-plus" />);
    await screen.findByText("This is a beta. There's no finished release yet.");
    expect(checkBeta).toHaveBeenCalledOnce();
  });

  it('asks again after a failed look-up, and shows a late answer while the browser waits for a pick', async () => {
    const checkBeta = vi.fn<() => Promise<boolean>>().mockRejectedValueOnce(new Error('502')).mockResolvedValue(true);
    const s = sessionWith(checkBeta);
    await act(async () => { render(<Wizard session={s} frame={s1Ui} base="/aqara-s1-plus" />); });
    expect(checkBeta).toHaveBeenCalledOnce();
    expect(screen.queryByText(/This is a beta\./)).toBeNull();

    await act(async () => { s.store.dispatch({ type: 'busy', busy: 'connect' }); });
    expect(checkBeta).toHaveBeenCalledTimes(2);
    expect(screen.getByText("This is a beta. There's no finished release yet.")).toBeTruthy();

    await act(async () => { s.store.dispatch({ type: 'busy', busy: undefined }); });
    expect(checkBeta).toHaveBeenCalledTimes(2);
  });

  it('renders the German beta line on Connect', async () => {
    const [kiln, setup, names] = await Promise.all([loadKiln('de'), loadSetup('de'), loadFrameNames('de')]);
    const beta = demoSession(s1Demo, 'connect-beta');
    open.push(beta);
    render(
      <I18nProvider loaders={{}} initial={{ lang: 'de', catalogs: { kiln, setup, names } }}>
        <Wizard session={beta} frame={s1Ui} base="/aqara-s1-plus" />
      </I18nProvider>,
    );
    await act(() => enterDemo(beta, s1Demo, 'connect-beta'));
    expect(screen.getByText('Das ist eine Beta. Eine fertige Version gibt es noch nicht.')).toBeTruthy();
  });

  it('DevicePage shows the beta line on the first screen when the release is a beta, and not when stable', async () => {
    const apk = fakeMirrorApk();
    const { tag, apk: name } = demoRelease('generic-android-legacy', 'beta');
    expect(tag).toBe('generic-android-legacy-v0.2.0-beta.1');
    vi.stubGlobal('fetch', fakeReleaseRoute('beta', apk, async () => {}, 'generic-android-legacy'));
    history.replaceState(null, '', '/lululemon-mirror?apk=release&mode=app');
    render(<DevicePage frame={mirrorFrame} demo={mirrorEntry} base={MIRROR_BASE} />);
    await screen.findByText('Glassworks 0.2.0-beta.1');
    expect(screen.getByRole('link', { name }).getAttribute('href')).toBe(`https://github.com/GlassworksHQ/glassworks/releases/tag/${tag}`);
    expect(screen.getByText("This is a beta. There's no finished release yet.")).toBeTruthy();
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    expect(document.querySelector('.warnbox')).toBeNull();

    cleanup();
    registry.clear();
    vi.stubGlobal('fetch', fakeReleaseRoute('out', apk, async () => {}, 'generic-android-legacy'));
    history.replaceState(null, '', '/lululemon-mirror?apk=release&mode=app');
    render(<DevicePage frame={mirrorFrame} demo={mirrorEntry} base={MIRROR_BASE} />);
    await screen.findByText('Glassworks 0.2.0');
    expect(screen.queryByText(/This is a beta\./)).toBeNull();
  });

  it('UsbPage shows the beta line on Find only, and not on Brand or Undo', async () => {
    const apk = fakeGenericApk({ abis: ['arm64-v8a'] });
    const session = new AndroidSession({
      findUsb: async () => ({ vendorId: 0x18d1 }),
      connect: async () => { throw new Error('unused'); },
      release: fakeReleaseRoute('beta', apk, async () => {}, 'generic-android'),
    }, true);
    render(<Screens session={session} base={ANDROID_BASE} />);
    await screen.findByText('Glassworks 0.2.0-beta.1');
    expect(screen.getByText("This is a beta. There's no finished release yet.")).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Not in the list? Pick your brand' }));
    expect(screen.queryByText(/This is a beta\./)).toBeNull();
  });

  it('OnDevicePage, ApkDownload, and AndroidLanding show the beta line before starting, and not for stable', async () => {
    const betaRel: Release = {
      state: 'out',
      tag: 'generic-android-v1.3.0-beta.1',
      version: '1.3.0-beta.1',
      assets: ['glassworks-generic-android-arm64-v8a-1.3.0-beta.1.apk'],
      beta: true,
    };
    const stableRel: Release = {
      state: 'out',
      tag: 'generic-android-v1.3.0',
      version: '1.3.0',
      assets: ['glassworks-generic-android-arm64-v8a-1.3.0.apk'],
    };
    const od = android.onDevice!;
    const facts = androidSim.browsers!.known!;
    const on = od.identify(facts);
    render(
      <OnDeviceFrame frame={{ ...android, onDevice: od }} base={ANDROID_BASE}>
        <TabletScreens on={on} load={async () => betaRel} />
      </OnDeviceFrame>,
    );
    await screen.findByText("This is a beta. There's no finished release yet.");
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    cleanup();

    render(<ApkDownload lines={od.lines} load={async () => betaRel} />);
    await screen.findByText("This is a beta. There's no finished release yet.");
    cleanup();

    render(<ApkDownload lines={od.lines} load={async () => stableRel} />);
    await screen.findByText('v1.3.0 · No USB needed');
    expect(screen.queryByText(/This is a beta\./)).toBeNull();
    cleanup();

    render(<AndroidLanding onBrowseAll={() => {}} load={async () => betaRel} read={async () => facts} identify={od.identify} />);
    await screen.findByText("This is a beta. There's no finished release yet.");
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    cleanup();

    render(<AndroidLanding onBrowseAll={() => {}} load={async () => stableRel} read={async () => facts} identify={od.identify} />);
    await screen.findByRole('link', { name: 'Get Glassworks' });
    expect(screen.queryByText(/This is a beta\./)).toBeNull();
  });
});
