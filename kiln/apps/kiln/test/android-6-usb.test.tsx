// @vitest-environment jsdom
// Android 6 and 7 over USB, with the release's APK: once Kiln has read the device, it takes the legacy build from its own
// release line. The first screen's download is for Android 8 and newer, since nothing is known of the device yet.
import { act, cleanup, render, screen } from '@testing-library/react';
import { FakeAndroid, fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { GENERIC, LEGACY, undoGeneric } from '@glassworks/generic-android-installer';
import { readFileSync } from 'node:fs';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { demoRelease, fakeReleaseRoute, type FakeRelease } from '../src/release/demo';
import { I18nProvider } from '../src/i18n/I18n';
import { registry } from '../src/wizard/registry';
import { Screens } from '../src/device/UsbPage';
import { android, ANDROID_BASE, androidDemo, AndroidSession } from './android-frame';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(() => { cleanup(); registry.clear(); });

const ABIS = ['arm64-v8a', 'armeabi-v7a'] as const;
const builds = (app: typeof GENERIC) => Object.fromEntries(ABIS.map((a) => [a, fakeGenericApk({ app, abis: [a] })]));
const OLD = 'generic-android-legacy';
const reads = (c: string) => c.startsWith('getprop') || c === 'pm list packages';

/** Both lines as Kiln's route and Refract answer them, and what was asked for. */
function releases(legacy: FakeRelease = 'out', legacyBuilds: Record<string, Uint8Array> = builds(LEGACY)) {
  const asked: string[] = [];
  const now = fakeReleaseRoute('out', builds(GENERIC), async () => {}, 'generic-android');
  const old = fakeReleaseRoute(legacy, legacyBuilds, async () => {}, OLD);
  const get = (async (u: RequestInfo | URL, init?: RequestInit) => { asked.push(String(u)); return (String(u).includes(OLD) ? old : now)(u, init); }) as typeof fetch;
  return { get, asked, files: () => asked.filter((u) => u.endsWith('.apk')).map((u) => u.split('/').at(-1)) };
}
async function run(tablets: FakeAndroid | FakeAndroid[], r = releases()) {
  const queue = [tablets].flat();
  const s = new AndroidSession({
    findUsb: async () => ({ vendorId: 0x18d1 }), connect: async () => (queue.length > 1 ? queue.shift()! : queue[0]!),
    release: r.get, sleep: async () => {}, setupTries: 1,
  }, true);
  await s.loadRelease();
  await s.find();
  s.toSteps();
  await s.connect();
  return { s, r };
}
/** From the stop back to the first screen, with the next tablet. */
async function next(s: AndroidSession) {
  s.restart();
  await s.find();
  s.toSteps();
  await s.connect();
}
const old = (o: Partial<ConstructorParameters<typeof FakeAndroid>[0]> = {}) => new FakeAndroid({ sdk: 23, release: '6.0.1', picksAfter: 1, ...o });

describe('Android 6 and 7 over USB', () => {
  it.each([[23, '6.0.1'], [24, '7.0'], [25, '7.1.1']])('API %i gets the legacy build, for its processor, and Undo takes it off again', async (sdk, release) => {
    const tablet = old({ sdk, release, abilist: 'armeabi-v7a,armeabi' });
    const { s, r } = await run(tablet);
    expect(s.state.error).toBeUndefined();
    expect(s.state.screen).toBe('done');
    expect(s.state.plan?.app).toBe(LEGACY);
    const name = demoRelease(OLD).apk.replace('arm64-v8a', 'armeabi-v7a');
    expect(s.state.release).toMatchObject({ state: 'ready', name, tag: demoRelease(OLD).tag });
    expect(r.files()).toEqual([demoRelease('generic-android').apk, name]);
    // decided from reads alone, before anything went on
    const first = tablet.cmds.findIndex((c) => !reads(c));
    expect(tablet.cmds.indexOf('getprop ro.build.version.sdk')).toBeLessThan(first);
    expect((await undoGeneric(tablet)).removed).toEqual([LEGACY]);
  });

  it.each([[26, '8.0.0'], [34, '14']])('API %i keeps the build the first screen downloaded', async (sdk, release) => {
    const { s, r } = await run(new FakeAndroid({ sdk, release }));
    expect(s.state.plan?.app).toBe(GENERIC);
    expect(r.asked.filter((u) => u.includes(OLD))).toEqual([]);
  });

  it('below Android 6 it is refused without a download, and says why', async () => {
    const tablet = old({ sdk: 22, release: '5.1' });
    const { s, r } = await run(tablet);
    expect(s.state.error).toMatch(/needs Android 6 \(API 23\) or newer, and this device runs Android 5\.1/);
    expect(r.asked.filter((u) => u.includes(OLD))).toEqual([]);
    expect(tablet.cmds.filter((c) => !reads(c))).toEqual([]);
  });

  it('a newer tablet after an older one gets its own build again', async () => {
    const { s, r } = await run([old({ installFails: 'Failure [INSTALL_FAILED_USER_RESTRICTED]' }), new FakeAndroid()]);
    expect(s.state.screen).toBe('error');
    s.restart();
    await s.find();
    s.toSteps();
    await s.connect();
    expect(s.state.error).toBeUndefined();
    expect(s.state.plan?.app).toBe(GENERIC);
    expect(r.asked.filter((u) => u.endsWith('/latest'))).toHaveLength(2); // each line looked up once
  });

  it.each([
    ['no legacy release', releases('none'), /Kiln couldn’t find the legacy build of Glassworks for Android, which this device needs for Android 6\.0\. Nothing was changed\./],
    ['none for its processor', releases('out', { 'arm64-v8a': builds(LEGACY)['arm64-v8a']! }), /couldn’t find the legacy build/],
    ['a file that isn\'t the published one', releases('bad'), /SHA-256|match/],
  ])('%s: nothing is written, and the page leads to the install on the tablet itself', async (_, r, why) => {
    const tablet = old({ abilist: 'armeabi-v7a,armeabi' });
    const { s } = await run(tablet, r);
    expect(s.state.error).toMatch(why);
    expect(tablet.cmds.filter((c) => !reads(c))).toEqual([]);
    render(<Screens session={s} base={ANDROID_BASE} />);
    expect(screen.getByRole('link', { name: 'See the steps' }).getAttribute('href')).toBe('/android/tablet');
    expect(screen.getByRole('button', { name: 'Try again' })).toBeTruthy();
  });

  it('a stop after the download doesn\'t lead there, nor does one on a newer tablet', async () => {
    for (const tablet of [old({ installFails: 'Failure [INSTALL_FAILED_USER_RESTRICTED]' }), new FakeAndroid({ installFails: 'Failure [INSTALL_FAILED_USER_RESTRICTED]' })]) {
      const { s } = await run(tablet);
      expect(s.state.screen).toBe('error');
      render(<Screens session={s} base={ANDROID_BASE} />);
      expect(screen.queryByRole('link', { name: 'See the steps' })).toBeNull();
      cleanup();
    }
  });

  it('nor does a newer tablet whose build is missing, or a stop before Kiln has read the device again', async () => {
    const r = releases();
    const get = (async (u: RequestInfo | URL, init?: RequestInit) => {
      const res = await r.get(u, init);
      if (!String(u).endsWith('/generic-android/latest')) return res;
      const { release } = await res.json() as { release: { assets: string[] } };
      return Response.json({ release: { ...release, assets: release.assets.filter((a) => !a.includes('armeabi-v7a')) } });
    }) as typeof fetch;
    const { s } = await run(new FakeAndroid({ abilist: 'armeabi-v7a,armeabi' }), { ...r, get });
    expect(s.state.error).toMatch(/has no armeabi-v7a build/);
    render(<Screens session={s} base={ANDROID_BASE} />);
    expect(screen.queryByRole('link', { name: 'See the steps' })).toBeNull();
    cleanup();
    const gone = old();
    const again = (await run([old(), gone], releases('none'))).s;
    expect(again.state.older).toBe(true);
    gone.run = async () => { throw new DOMException('The device was disconnected.', 'NetworkError'); };
    again.restart();
    await again.find();
    again.toSteps();
    await again.connect();
    expect(again.state.screen).toBe('error');
    render(<Screens session={again} base={ANDROID_BASE} />);
    expect(screen.queryByRole('link', { name: 'See the steps' })).toBeNull();
  });

  it('a second older tablet, with another processor, gets its build from the release already looked up', async () => {
    const r = releases();
    const fails = { installFails: 'Failure [INSTALL_FAILED_USER_RESTRICTED]' };
    const { s } = await run([old({ ...fails, abilist: 'armeabi-v7a,armeabi' }), old({ abilist: 'arm64-v8a,armeabi-v7a' })], r);
    s.restart();
    await s.find();
    s.toSteps();
    await s.connect();
    expect(s.state).toMatchObject({ screen: 'done', plan: { app: LEGACY, abi: 'arm64-v8a' } });
    expect(r.asked.filter((u) => u.endsWith('/latest'))).toHaveLength(2);
  });

  it('an older tablet, a newer one, then an older one: each gets its own build', async () => {
    const fails = { installFails: 'Failure [INSTALL_FAILED_USER_RESTRICTED]' };
    const { s } = await run([old(fails), new FakeAndroid({ sdk: 33, release: '13', ...fails }), old()]);
    expect(s.state).toMatchObject({ screen: 'error', plan: { app: LEGACY } });
    await next(s);
    expect(s.state).toMatchObject({ screen: 'error', plan: { app: GENERIC } });
    await next(s);
    expect(s.state).toMatchObject({ screen: 'done', plan: { app: LEGACY } });
  });

  it('a legacy build GitHub gives no SHA-256 for is never downloaded', async () => {
    const tablet = old();
    const { s, r } = await run(tablet, releases('undigested'));
    expect(s.state).toMatchObject({ screen: 'error', release: { state: 'looking' } });
    expect(s.state.error).toMatch(/GitHub.s list didn.t give one/);
    expect(r.files()).toEqual([demoRelease('generic-android').apk]);
    expect(tablet.cmds.filter((c) => !reads(c))).toEqual([]);
  });

  // another app's APK under our name, then the release put right
  const other = (app: typeof GENERIC) => Object.fromEntries(ABIS.map((a) => [a, fakeGenericApk({ app, package: 'com.example.other', abis: [a] })]));
  it.each([
    ['the legacy build', old({ abilist: 'armeabi-v7a,armeabi' }), OLD, LEGACY],
    ['another processor\'s build, on Android 8 and newer', new FakeAndroid({ abilist: 'armeabi-v7a,armeabi' }), 'generic-android', GENERIC],
  ])('%s refused: Try again is open, and looks the release up anew', async (_, tablet, line, app) => {
    const good = releases();
    let fixed = false;
    const bad = fakeReleaseRoute('out', { ...builds(app), 'armeabi-v7a': other(app)['armeabi-v7a']! }, async () => {}, line);
    const get = (async (u: RequestInfo | URL, init?: RequestInit) => {
      const answer = await good.get(u, init); // notes what was asked for
      return !fixed && String(u).includes(`/${line}`) || !fixed && String(u).includes('armeabi-v7a') ? bad(u, init) : answer;
    }) as typeof fetch;
    const { s } = await run(tablet, { ...good, get });
    expect(s.state.error).toMatch(/^The release's armeabi-v7a build can't go on .*com\.example\.other.*Nothing was changed\.$/);
    expect(tablet.cmds.filter((c) => !reads(c))).toEqual([]);
    render(<Screens session={s} base={ANDROID_BASE} />);
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Try again' }).disabled).toBe(false);
    const looked = () => good.asked.filter((u) => u.endsWith(`/${line}/latest`)).length;
    const before = looked();
    fixed = true;
    await act(() => s.connect());
    expect(looked()).toBe(before + 1);
    expect(s.state).toMatchObject({ screen: 'done', plan: { app, abi: 'armeabi-v7a' } });
  });

  it('what became of one tablet\'s build says nothing of the next one', async () => {
    const { s } = await run([old(), old({ abilist: 'x86' })], releases('none'));
    expect(s.state).toMatchObject({ older: true, release: { state: 'none' } });
    await next(s);
    expect(s.state.error).toMatch(/runs x86/);
    render(<Screens session={s} base={ANDROID_BASE} />);
    expect(screen.queryByRole('link', { name: 'See the steps' })).toBeNull();
  });

  it('nor does it when the next one stops answering after its version was read', async () => {
    const gone = old();
    const run0 = gone.run.bind(gone);
    gone.run = async (c, ...more) => { if (c.includes('abilist')) throw new DOMException('The device was disconnected.', 'NetworkError'); return run0(c, ...more); };
    const { s } = await run([old(), gone], releases('none'));
    await next(s);
    expect(s.state).toMatchObject({ screen: 'error', older: true });
    render(<Screens session={s} base={ANDROID_BASE} />);
    expect(screen.queryByRole('link', { name: 'See the steps' })).toBeNull();
  });

  it('in German, a refusal is German to its last word', async () => {
    const de = (ns: string): Record<string, string> => JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/${ns}/de.json`, 'utf8')) as Record<string, string>;
    const { s } = await run(old(), releases('none'));
    render(<I18nProvider loaders={{}} initial={{ lang: 'de', catalogs: { setup: de('setup'), kiln: de('kiln') } }}><Screens session={s} base={ANDROID_BASE} /></I18nProvider>);
    const lede = document.querySelector('.lede')?.textContent;
    expect(lede).toMatch(/^Kiln hat den Legacy-Build von .* nicht gefunden, den dieses Gerät für Android 6\.0 braucht\. Es wurde nichts geändert\.$/);
  });

  it('the first screen says Android 6, with the release\'s APK too', () => {
    expect(android.needs).toEqual({ release: 'Android 6', local: 'Android 6' });
  });

  it('?demo=done-legacy and ?demo=error-legacy show both ends', async () => {
    const done = await androidDemo('done-legacy', true);
    expect(done.state).toMatchObject({ screen: 'done', plan: { app: LEGACY } });
    const error = await androidDemo('error-legacy', true);
    expect(error.state).toMatchObject({ screen: 'error', older: true });
  });
});
