// @vitest-environment jsdom
// Which try of an install a result was, the computer's system and Kiln's own version: what leaves Kiln, and what doesn't.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { INSTALLERS } from '@glassworks/frames/catalog';
import { validOutcome } from '../../../../gather/worker/public/install-stats.mjs';
import { InstallMeasurement, choiceElsewhere, countApkDownload, shareInstalls } from '../src/report/installs';
import { clientSystem } from '../src/report/system';
import { forgetTries, stopsInRow } from '../src/report/tries';

const xl = 'shelly-wall-display-xl', gen2 = 'sonoff-nspanel-pro-gen2';
let sent: Record<string, unknown>[] = [];
const said = async () => { await Promise.resolve(); await Promise.resolve(); return sent.splice(0); };
beforeEach(() => {
  sent = [];
  localStorage.clear();
  sessionStorage.clear();
  forgetTries();
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '' });
  vi.stubGlobal('fetch', async (_url: string, init: RequestInit) => {
    const body = JSON.parse(String(init.body)) as Record<string, unknown>;
    expect(validOutcome(body, INSTALLERS)).toBe(true);
    sent.push(body);
    return new Response(null, { status: 204 });
  });
});
afterEach(() => { vi.unstubAllGlobals(); shareInstalls(true); });

const run = (frame: string, end: (m: InstallMeasurement) => void, m = new InstallMeasurement()) => { m.begin(frame, false, 'boot', 'connected'); end(m); return m; };
const stop = (m: InstallMeasurement) => { m.fail('boot', 'usbSilent', 'connected', 'read'); };
const done = (m: InstallMeasurement) => { m.success(); };
const closed = (m: InstallMeasurement) => { m.fail('connect', 'usbNotPicked', 'none', 'pick'); };

describe('which try it was', () => {
  it('goes out as 1st, 2nd, 3rd to 5th or later, and starts again after a finished install', async () => {
    for (let i = 0; i < 6; i++) run(xl, stop);
    run(xl, done);
    run(xl, stop);
    expect((await said()).map((x) => [x.result, x.try])).toEqual([
      ['failure', 1], ['failure', 2], ['failure', 3], ['failure', 3], ['failure', 3], ['failure', 4], ['success', 4], ['failure', 1],
    ]);
  });

  it('is counted per frame, across sessions of the open page', async () => {
    run(xl, stop); run(gen2, stop); run(xl, done);
    expect((await said()).map((x) => [x.frame, x.try])).toEqual([[xl, 1], [gen2, 1], [xl, 2]]);
  });

  it('a closed device list is no try', async () => {
    run(xl, closed); run(xl, stop); run(xl, closed); run(xl, done);
    const all = await said();
    expect(all.map((x) => [x.result, x.try])).toEqual([['abandoned', undefined], ['failure', 1], ['success', 2]]);
    expect(all[0]).not.toHaveProperty('try');
  });

  it('closed device lists count once per open page and device, however often the list is opened', async () => {
    for (let i = 0; i < 5; i++) run(xl, closed);
    const m = run(xl, closed); // the same install session again
    run(xl, closed, m);
    expect(m.active).toBe(false);
    run(gen2, closed); run(gen2, closed);
    expect((await said()).map((x) => [x.frame, x.reason])).toEqual([[xl, 'usbNotPicked'], [gen2, 'usbNotPicked']]);
    window.dispatchEvent(new Event('pagehide')); // one that wasn't counted leaves nothing behind
    m.abandonCurrent('leftFlow');
    expect(await said()).toEqual([]);
    run(xl, done); // a finished install starts the tries again, not the visit
    run(xl, closed);
    expect((await said()).map((x) => [x.result, x.try])).toEqual([['success', 1]]);
  });

  it('a counted closed list is never stored, and a reload or an opt-out forgets it', async () => {
    shareInstalls(false);
    run(xl, closed); // not sent, so not counted either
    shareInstalls(true);
    run(xl, closed);
    expect(JSON.stringify([{ ...localStorage }, { ...sessionStorage }])).not.toMatch(/shelly|usbNotPicked|list/);
    shareInstalls(false); shareInstalls(true);
    run(xl, closed); run(xl, closed);
    expect(await said()).toHaveLength(2);
    vi.resetModules(); // a new page load
    const fresh = await import('../src/report/installs');
    const m = new fresh.InstallMeasurement();
    for (let i = 0; i < 2; i++) { m.begin(xl); m.fail('connect', 'usbNotPicked', 'none', 'pick'); }
    expect(await said()).toHaveLength(1);
  });

  it('an install that stops and goes on is counted again, so its finish is too', async () => {
    const m = run(xl, (x) => { x.fail('app', 'apkInstall', 'copied'); });
    m.goesOn('app', 'android');
    expect(m.active).toBe(true);
    m.goesOn('app', 'android'); // still the same try
    m.success();
    m.goesOn('setup', 'installed'); // finished: a set-up step tried again is no install
    expect(m.active).toBe(false);
    expect((await said()).map((x) => [x.result, x.try])).toEqual([['failure', 1], ['success', 2]]);
  });

  it('a stop after the install finished belongs to none', async () => {
    const m = run(xl, done);
    m.fail('setup', 'wifiSetup', 'android');
    m.goesOn('setup', 'android');
    expect(m.active).toBe(false);
    expect(stopsInRow(xl)).toBe(0);
    expect((await said()).map((x) => x.result)).toEqual(['success']);
  });

  it('beginning again before it ended is the same try', async () => {
    const m = new InstallMeasurement();
    m.begin(xl); m.begin(xl, false, 'boot'); stop(m);
    expect((await said()).map((x) => x.try)).toEqual([1]);
  });

  it('is never stored, and is gone after a reload or an opt-out', async () => {
    run(xl, stop);
    expect(JSON.stringify([{ ...localStorage }, { ...sessionStorage }])).not.toMatch(/tr(y|ies)|shelly/);
    shareInstalls(false);
    run(xl, stop);
    shareInstalls(true);
    run(xl, stop);
    expect((await said()).map((x) => x.try)).toEqual([1, 1]);
    vi.resetModules(); // a new page load
    const fresh = await import('../src/report/installs');
    const m = new fresh.InstallMeasurement();
    m.begin(xl); m.fail('boot', 'usbSilent', 'connected', 'read');
    expect((await said()).map((x) => x.try)).toEqual([1]);
  });

  it('a closed device list after a stop takes no earlier try back, and the install can still go on', async () => {
    run(xl, stop);
    const m = run(xl, stop);
    closed(m); // the list opened to go on after the stop, and was closed
    m.abandon('connect', 'usbNotPicked');
    m.goesOn('app', 'android');
    m.success();
    expect((await said()).map((x) => [x.result, x.try])).toEqual([['failure', 1], ['failure', 2], ['success', 3]]);
  });

  it('another panel that was plugged in and refused is no try and no stop of this one', async () => {
    run(xl, (m) => { expect(m.fail('connect', 'wrongFrame', 'connected')).toBeUndefined(); });
    expect(stopsInRow(xl)).toBe(0);
    run(xl, stop);
    const all = await said();
    expect(all.map((x) => [x.reason, x.try])).toEqual([['wrongFrame', undefined], ['usbSilent', 1]]);
    expect(all[0]).not.toHaveProperty('try');
  });

  it('opting out in another tab forgets them too, and the try of an install under way', async () => {
    const key = 'kiln:share-install-counts:v1';
    run(xl, stop);
    const m = new InstallMeasurement();
    m.begin(xl);
    choiceElsewhere({ key: 'something else' });
    expect(stopsInRow(xl)).toBe(1);
    localStorage.setItem(key, 'no');
    choiceElsewhere({ key });
    expect(stopsInRow(xl)).toBe(0);
    localStorage.setItem(key, 'yes'); // and in again before it ends
    choiceElsewhere({ key });
    stop(m);
    run(xl, stop);
    expect((await said()).map((x) => x.try)).toEqual([1, undefined, 1]);
  });

  it('with sharing off, another tab\'s change of anything else leaves the stops alone', () => {
    shareInstalls(false);
    run(xl, stop);
    choiceElsewhere({ key: 'something else' });
    expect(stopsInRow(xl)).toBe(1);
    choiceElsewhere({ key: null }); // the site's data was cleared there
    expect(stopsInRow(xl)).toBe(0);
  });

  it('a beta counts nothing and notes nothing', async () => {
    vi.stubEnv('NEXT_PUBLIC_KILN_BETA', '1');
    vi.resetModules();
    const beta = await import('../src/report/installs');
    const tries = await import('../src/report/tries');
    for (let i = 0; i < 2; i++) {
      const m = new beta.InstallMeasurement();
      m.begin(xl, false, 'boot', 'connected');
      expect(m.fail('boot', 'usbSilent', 'connected', 'read')).toBeUndefined();
    }
    beta.countApkDownload('generic-android', 'generic', 'arm64-v8a');
    expect(tries.stopsInRow(xl)).toBe(0);
    vi.unstubAllEnvs();
    vi.resetModules();
    expect(await said()).toEqual([]);
  });

  it('a demo counts nothing', async () => {
    vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '?demo=firing' });
    run(xl, stop);
    vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '' });
    run(xl, stop);
    expect((await said()).map((x) => x.try)).toEqual([1]);
  });
});

describe('the computer\'s system', () => {
  it.each([
    ['Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/154.0.0.0 Safari/537.36', 'windows'],
    ['Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/154.0.0.0', 'macos'],
    ['Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) Chrome/154.0.0.0', 'chromeos'],
    ['Mozilla/5.0 (Linux; Android 14; Pixel 8) Chrome/154.0.0.0 Mobile', 'android'],
    ['Mozilla/5.0 (X11; Linux x86_64) Chrome/154.0.0.0', 'linux'],
    ['Something else', 'other'], ['', 'other'],
  ])('%s: %s', (ua, system) => { expect(clientSystem(ua)).toBe(system); });

  it('goes out as that one word, with nothing else of the browser', async () => {
    vi.stubGlobal('navigator', { userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/154.0.7000.1' });
    run(xl, stop);
    const [one] = await said();
    expect(one).toEqual({ frame: xl, result: 'failure', phase: 'boot', reason: 'usbSilent', last: 'connected', step: 'read', try: 1, system: 'windows' });
  });
});

describe('Kiln\'s own version', () => {
  afterEach(() => { vi.unstubAllEnvs(); vi.resetModules(); });
  const load = async (build: string) => { vi.stubEnv('NEXT_PUBLIC_KILN_BUILD', build); vi.resetModules(); return import('../src/report/installs'); };

  it('goes with results when the site has one, and never with a download', async () => {
    const x = await load('202612301942-c52a8e6');
    const m = new x.InstallMeasurement();
    m.begin(xl); m.success();
    x.countApkDownload('generic-android', 'generic', 'arm64-v8a');
    const [result, download] = await said();
    expect(result).toMatchObject({ kiln: '202612301942-c52a8e6' });
    expect(download).toEqual({ frame: 'generic-android', result: 'download', apkLine: 'generic', abi: 'arm64-v8a' });
  });

  it.each(['', 'main', '$NEXT_PUBLIC_KILN_BUILD', '20261230-c52a8e6'])('anything else is left out: %s', async (build) => {
    const x = await load(build);
    const m = new x.InstallMeasurement();
    m.begin(xl); m.success();
    expect((await said())[0]).not.toHaveProperty('kiln');
  });
});

describe('a loader that didn\'t start', () => {
  it('is counted when the person gives up after the panel came back without it', async () => {
    const m = new InstallMeasurement();
    m.begin(xl, false, 'boot', 'written');
    m.progress('boot', 'written', 'return');
    m.stuck('loaderStart');
    m.abandonCurrent('leftFlow');
    expect(await said()).toEqual([expect.objectContaining({ result: 'failure', reason: 'loaderStart', step: 'return', last: 'written' })]);
  });

  it('and not when it came back after all', async () => {
    const m = new InstallMeasurement();
    m.begin(xl, false, 'boot', 'written');
    m.stuck('loaderStart');
    m.progress('backup', 'written');
    m.abandonCurrent('tabClosed');
    expect(await said()).toEqual([expect.objectContaining({ result: 'abandoned', reason: 'tabClosed' })]);
  });
});

it('a loader that answers after all is no reason any more, before anything else is reported', async () => {
  const m = new InstallMeasurement();
  m.begin(xl, false, 'boot', 'written');
  m.stuck('loaderStart');
  m.stuck();
  m.progress('boot', 'written', 'return');
  m.abandonCurrent('tabClosed');
  expect(await said()).toEqual([expect.objectContaining({ result: 'abandoned', reason: 'tabClosed' })]);
});

describe('stops in a row, for the private report', () => {
  it('are known with sharing off too, and never sent', async () => {
    shareInstalls(false);
    run(xl, stop); run(xl, stop);
    expect(stopsInRow(xl)).toBe(2);
    expect(stopsInRow(gen2)).toBe(0);
    expect(await said()).toEqual([]);
  });

  it('a closed device list is none, and a finished install ends them', () => {
    run(xl, stop); run(xl, closed);
    expect(stopsInRow(xl)).toBe(1);
    run(xl, stop);
    expect(stopsInRow(xl)).toBe(2);
    run(xl, done);
    expect(stopsInRow(xl)).toBe(0);
  });
});

it('countApkDownload has no try and no system', async () => {
  countApkDownload('generic-android', 'generic', 'arm64-v8a');
  expect(await said()).toEqual([{ frame: 'generic-android', result: 'download', apkLine: 'generic', abi: 'arm64-v8a' }]);
});
