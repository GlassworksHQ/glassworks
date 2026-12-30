// @vitest-environment jsdom
// Which try of an install a result was, the computer's system and Kiln's own version: what leaves Kiln, and what doesn't.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { INSTALLERS } from '@glassworks/frames/catalog';
import { validOutcome } from '../../../../gather/worker/public/install-stats.mjs';
import { InstallMeasurement, countApkDownload, shareInstalls } from '../src/report/installs';
import { clientSystem } from '../src/report/system';
import { forgetTries, lastStop, stopsInRow } from '../src/report/tries';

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
    expect(all.map((x) => [x.result, x.try])).toEqual([['abandoned', undefined], ['failure', 1], ['abandoned', undefined], ['success', 2]]);
    expect(all[0]).not.toHaveProperty('try');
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

  it('demos and betas count nothing', async () => {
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

describe('stops in a row, for the private report', () => {
  it('are known with sharing off too, and never sent', async () => {
    shareInstalls(false);
    run(xl, stop); run(xl, stop);
    expect(stopsInRow(xl)).toBe(2);
    expect(stopsInRow(gen2)).toBe(0);
    expect(lastStop(xl)).toEqual({ reason: 'usbSilent', step: 'read' });
    expect(await said()).toEqual([]);
  });

  it('a closed device list is none, and a finished install ends them', () => {
    run(xl, stop); run(xl, closed);
    expect(stopsInRow(xl)).toBe(1);
    run(xl, stop);
    expect(stopsInRow(xl)).toBe(2);
    expect(lastStop(xl)).toEqual({ reason: 'usbSilent', step: 'read', try: 2 });
    run(xl, done);
    expect(stopsInRow(xl)).toBe(0);
    expect(lastStop(xl)).toBeUndefined();
  });
});

it('countApkDownload has no try and no system', async () => {
  countApkDownload('generic-android', 'generic', 'arm64-v8a');
  expect(await said()).toEqual([{ frame: 'generic-android', result: 'download', apkLine: 'generic', abi: 'arm64-v8a' }]);
});
