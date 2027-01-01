// @vitest-environment jsdom
// The private report after a stop, on the real first start of a wall panel: it says only what this failure was, it can
// always be sent, and it shows everything that is sent. Kiln has a version here, as the deployed site does.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LoaderNotStarted, PendingReset } from '@glassworks/kiln-core';
import { kilnFrame as frame } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import * as words from '../../../../gather/worker/public/install-stats.mjs';
import { ImageFlow } from '../src/device/DevicePage';
import { imageDemo } from '../src/device/imageDemo';
import { UsbSession } from '../src/device/usbSession';
import { StoppedInstall } from '../src/report/CheckDetails';
import { ReportProblem } from '../src/report/ReportButtons';
import { stopHere } from '../src/report/stopHere';
import { forgetTries, noteStop, stopFor, stopsInRow } from '../src/report/tries';
import { explain } from '../src/wizard/explain';
import { registry } from '../src/wizard/registry';
import { Failure } from '../src/wizard/screens';
import { initial } from '../src/wizard/state';
import { Wizard } from '../src/wizard/Wizard';
import { android, androidDemo } from './android-frame';
import { device, installed } from './faults/firstStart';
import { mirrorEntry } from './mirror-frame';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));
vi.mock('../src/basePath', async (original) => ({ ...await original<object>(), KILN_BUILD: '202612301942-c52a8e6' }));

/** The report's words for each part of a stop (kiln-report.mjs describeStop). */
const { errors, places, systems, tryRanges } = words as unknown as { errors: Record<string, string>; places: Record<string, string>; systems: Record<string, string>; tryRanges: string[] };

type Facts = { screen?: string; stop?: { reason: string; step?: string; try?: number; system?: string; kiln?: string } };
let reports: Facts[] = [];
const pass = (ms: number) => vi.advanceTimersByTimeAsync(ms);
beforeEach(() => {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date', 'performance'] });
  vi.spyOn(console, 'error').mockImplementation(() => {});
  localStorage.clear(); sessionStorage.clear(); forgetTries(); reports = [];
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  Object.defineProperty(navigator, 'usb', { configurable: true, value: { getDevices: async () => [], addEventListener() {}, removeEventListener() {} } });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', pathname: '/', href: 'https://kiln.glassworks.dev/' });
  vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
    if (url.includes('/kiln-reports')) reports.push((JSON.parse(String(init.body)) as { facts: Facts }).facts);
    return new Response('{}', { status: url.includes('/kiln-reports') ? 503 : 204 });
  });
});
afterEach(() => { cleanup(); registry.clear(); vi.useRealTimers(); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const card = () => screen.queryByRole('button', { name: 'See the report' });
/** "Report a problem", which is on every screen: here it's about the stop. */
const link = () => screen.getAllByRole('button', { name: 'Report a problem' })[0]!;
const choose = (name: string) => { fireEvent.click(screen.getByRole('button', { name })); };
/** Until `done`, by the real clock: hashing takes its own time on a busy computer, whatever the simulated one says. */
const until = async (done: () => boolean) => {
  const end = process.hrtime.bigint() + 10_000_000_000n;
  while (!done() && process.hrtime.bigint() < end) await new Promise((r) => { setImmediate(r); });
  await new Promise((r) => { setImmediate(r); });
};
/** Opens the report, sends it, and gives what was shown and what was sent. */
async function send(open: HTMLElement) {
  await act(async () => { fireEvent.click(open); });
  await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Preview' })); });
  const shown = document.querySelector('.report-preview')!.textContent, before = reports.length;
  await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Send privately to Gather' })); await until(() => reports.length > before); });
  return { shown, facts: reports.at(-1)! };
}

/** The first start of a panel that never finishes starting, once or again and again. */
async function neverStarts() {
  const t = await installed({ counted: true });
  const panel = device({ serial: 'a', booted: false });
  t.usb.on = [panel];
  await pass(7 * 60_000);
  expect(t.s.store.state.screen).toBe('error');
  return { t, panel, page: () => { cleanup(); render(<Wizard session={t.s} frame={frame} base="/first-start" />); } };
}

describe('at the first start', () => {
  it('the report says what the person sees once they said it, and a second stop offers it in a card too', async () => {
    const { t, page } = await neverStarts();
    page();
    expect(card()).toBeNull();
    expect(stopHere()?.screen).toBeUndefined();
    choose('Startup logo');
    expect([card(), stopHere()?.screen]).toEqual([null, 'logo']);
    noteStop(frame.id); // another try stopped
    page();
    expect(card()).not.toBeNull();
    for (const [answer, seen] of [['Home screen', 'home'], ['A message that it’s starting', 'starting'], ['Startup logo', 'logo'], ['Blank screen', 'blank']] as const) {
      choose(answer);
      const { shown, facts } = await send(card()!);
      expect(facts).toMatchObject({ screen: seen, stop: { reason: 'startup' } });
      if (seen === 'starting') expect(shown).toContain('The owner saw a message that the panel is starting.');
      page();
    }
    t.s.close();
  });

  it('shows everything of the stop that it sends', async () => {
    const { t, page } = await neverStarts();
    page();
    choose('Blank screen');
    const { shown, facts } = await send(link());
    const said: Record<string, (v: string | number) => string | undefined> = {
      reason: (v) => errors[v], step: (v) => places[v], try: (v) => `Try · ${tryRanges[Number(v) - 1]}`,
      system: (v) => `Computer · ${systems[v]}`, kiln: (v) => `Kiln · ${v}`,
    };
    expect(facts.stop).toEqual({ reason: 'startup', try: 1, system: 'other', kiln: '202612301942-c52a8e6' });
    for (const [key, value] of Object.entries(facts.stop!)) expect(shown, key).toContain(said[key]!(value));
    t.s.close();
  });

  it('a failure that was no stop of this install says nothing of the stop before it', async () => {
    const { t, page } = await neverStarts();
    expect(stopFor(t.s.store.state.failure!)).toMatchObject({ reason: 'startup', try: 1 });
    t.usb.on = [device({ serial: 'b', id: 'aqara-s1-plus' })];
    void t.s.route('resume');
    await pass(3000);
    t.s.dismissWrongFrame();
    await pass(1000);
    const failure = t.s.store.state.failure!;
    expect(t.s.store.state.screen).toBe('error');
    expect(stopFor(failure)).toBeUndefined();
    expect(stopsInRow(frame.id)).toBe(1);
    page();
    const { shown, facts } = await send(link());
    expect(shown).not.toMatch(/Startup unconfirmed|Try ·/);
    expect(facts.stop).toEqual({ system: 'other', kiln: '202612301942-c52a8e6' });
    t.s.close();
  });
});

it('a waiting reset offers no card and is not in the report, however often it stopped before', async () => {
  const { t } = await neverStarts();
  noteStop(frame.id);
  render(<Failure s={{ ...initial(), screen: 'error', failure: explain(new PendingReset('ask-first', 'bootonce-bootloader', 'x'), 2, 'none') }} session={t.s} frame={frame} />);
  expect([card(), stopHere()]).toEqual([null, undefined]);
  t.s.close();
});

it('a loader that answers after all is no reason to stop any more', async () => {
  const { t } = await neverStarts();
  t.s.store.dispatch({ type: 'start', flow: 'install', now: Date.now() });
  const inside = t.s as unknown as { loaderStarted<T>(x: Promise<T>): Promise<T>; measurement: { known?: { code: string } } };
  await inside.loaderStarted(Promise.reject(new LoaderNotStarted('x'))).catch(() => {});
  expect(inside.measurement.known?.code).toBe('loaderStart');
  await inside.loaderStarted(Promise.resolve(undefined)); // not plugged in: still the last thing known
  expect(inside.measurement.known?.code).toBe('loaderStart');
  await inside.loaderStarted(Promise.resolve({}));
  expect(inside.measurement.known).toBeUndefined();
  t.s.close();
});

describe('on the page of an Android device', () => {
  it('its stop is the report\'s; another panel that was refused has none and is none', async () => {
    const own = await androidDemo('own-frame', true);
    expect(own.state).toMatchObject({ screen: 'error', own: { frame: 'aqara-s1-plus' } });
    expect(own.state.stopped).toBeUndefined();
    expect(stopsInRow(android.id)).toBe(0);
    const s = await androidDemo('error', true);
    expect(s).toBeInstanceOf(UsbSession);
    expect(s.state.stopped).toEqual({ reason: 'apkRestricted', try: 1 });
    render(<><StoppedInstall frame={android.id} log={s.state.log} stopped={s.state.stopped} /><ReportProblem where={() => ''} browser={() => ''} /></>);
    const { shown, facts } = await send(link());
    expect(shown).toContain(errors.apkRestricted);
    expect(facts.stop).toMatchObject({ reason: 'apkRestricted', try: 1 });
  });
});

describe('on the pages that write an image', () => {
  beforeEach(() => { vi.useRealTimers(); });
  const show = async (name: 'flash-error' | 'image-error') => {
    const { image, app } = await imageDemo(mirrorEntry, name, true);
    expect(image.state.screen).toBe('error');
    const page = () => { cleanup(); render(<ImageFlow image={image} app={app} />); };
    return { image, page };
  };

  it('Glassworks\' own is in the report, with its stop', async () => {
    const { image, page } = await show('flash-error');
    expect(image.state.stopped?.reason).toBeTruthy();
    page();
    expect([card(), stopHere()?.stopped]).toEqual([null, image.state.stopped]);
    noteStop(image.frame.id);
    page();
    expect(card()).not.toBeNull();
    expect((await send(card()!)).facts.stop).toMatchObject(image.state.stopped!);
  });

  it('somebody else\'s image has no card and no stop: its stops aren\'t ours', async () => {
    const { image, page } = await show('image-error');
    expect(image.state.stopped).toBeUndefined();
    noteStop(image.frame.id); noteStop(image.frame.id);
    page();
    expect([card(), stopHere()]).toEqual([null, undefined]);
  });
});
