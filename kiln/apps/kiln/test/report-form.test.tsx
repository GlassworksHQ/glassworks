// @vitest-environment jsdom
// The one report form (src/report/ReportForm.tsx), from every place it opens: what Kiln knows is in it, the whole report is
// shown before anything is sent, it goes to Gather alone, and GitHub's own form is the way on without Gather.
import { createHash } from 'node:crypto';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));
vi.mock('../src/basePath', async (original) => ({ ...await original<object>(), KILN_BUILD: '202612301942-c52a8e6' }));

import { identifyBrowser } from '@glassworks/generic-android-installer';
import { BROWSERS } from '@glassworks/generic-android-installer/browsers';
import { describeReport, referenceOf, type ReportFacts } from '../../../../gather/worker/public/kiln-report.mjs';
import { issueText, publicFacts } from '../../../../gather/worker/public/public-issue.mjs';
import en from '../src/i18n/catalogs/kiln/en.json';
import { Screens } from '../src/device/UsbPage';
import { reportDemo } from '../src/report/demo';
import { drop, dropped, kept, remember, shortText, tickets } from '../src/report/handoff';
import { onDeviceDevice } from '../src/report/prefill';
import { drafts } from '../src/report/ReportForm';
import { frameHere, ReportProblem, ReportResult } from '../src/report/ReportButtons';
import { stopHere } from '../src/report/stopHere';
import { StoppedInstall } from '../src/report/CheckDetails';
import { registry } from '../src/wizard/registry';
import { androidDemo } from './android-frame';

interface Call { url: string; method: string; key: string; body?: { op: string; keep?: string; mail?: string; public?: boolean; facts: Record<string, unknown> } }
let calls: Call[] = [];
let answer: (call: Call) => Response;
let offers: object;
const at = Date.now(), month = 30 * 24 * 3600_000;
/** A receipt as Gather gives it. */
const receipt = ({ key, body }: Call) => Response.json({
  id: createHash('sha256').update(key).digest('hex').slice(0, 32), reference: 'K-7F3R9Q', frame: body?.facts.frame, check: body?.facts.check, copy: 'none', title: 'Kiln', body: 'As sent', items: [], created: at, expires: at + month,
}, { status: 201 });
/** A receipt with everything that was sent, as the real one has. */
const whole = (call: Call, lives = month) => {
  const { stop, note, contact, excerpt, ...rest } = call.body!.facts as unknown as ReportFacts;
  const { title, body } = describeReport({ ...rest, stop }, en, 'Generic Android');
  return Response.json({ id: createHash('sha256').update(call.key).digest('hex').slice(0, 32), frame: rest.frame, check: rest.check, copy: 'none', title, body, note, contact, excerpt: excerpt?.text, items: [], created: at, expires: at + lives });
};
const sent = () => calls.filter((c) => c.body?.op === 'create').map((c) => c.body!);

beforeEach(() => {
  calls = []; answer = receipt; offers = { week: true, month: true, every: true, confirms: true, mail: true };
  localStorage.clear();
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  here('/');
  vi.stubGlobal('fetch', async (url: string, init: RequestInit = {}) => {
    if (!String(url).includes('/kiln-reports')) return new Response('{}', { status: 404 });
    const call: Call = { url: String(url), method: init.method ?? 'GET', key: (new Headers(init.headers).get('authorization') ?? '').slice(7), body: init.body ? JSON.parse(String(init.body)) as Call['body'] : undefined };
    if (call.url.endsWith('/offers')) return Response.json(offers);
    calls.push(call);
    return answer(call);
  });
});
afterEach(() => { drafts.clear(); kept.clear(); dropped.clear(); });
afterEach(() => { cleanup(); registry.clear(); vi.unstubAllGlobals(); vi.unstubAllEnvs(); });
function here(pathname: string, search = '', origin = 'https://kiln.glassworks.dev') {
  vi.stubGlobal('location', { origin, search, pathname, hash: '', href: origin + pathname + search });
}

const settle = async (done: () => unknown) => {
  const end = Date.now() + 5000;
  while (!done() && Date.now() < end) await act(() => new Promise((r) => { setTimeout(r, 5); }));
  expect(done()).toBeTruthy();
};
const click = (name: string) => act(async () => { fireEvent.click(screen.getAllByRole('button', { name })[0]!); await new Promise((r) => { setTimeout(r, 0); }); });
const field = (label: string | RegExp) => screen.getByLabelText<HTMLInputElement>(label);
const type = (label: string | RegExp, value: string) => { fireEvent.change(field(label), { target: { value } }); };
const sheet = () => screen.getByRole('dialog');
const dropAll = () => { for (const one of tickets()) drop(one.id); };
const preview = () => document.querySelector('.report-parts');
const body = () => document.querySelector('.report-preview pre')!.textContent.split('\n');
const github = () => new URL(screen.getByText('Open it on GitHub').getAttribute('href') ?? '');
/** What the page before GitHub's form says goes into it, field by field. */
const shownThere = () => [...document.querySelectorAll('.report-preview pre')].map((x) => x.textContent);
const send = async () => { await click('Send private report'); await settle(() => screen.queryByText('We got your report')); };

const problem = <ReportProblem where={() => 'Generic Android · Connect'} browser={() => 'Chrome 142 on macOS'} diagnostic="connection" />;

describe('"Report a problem"', () => {
  it('asks only for what happened, shows all of it, and sends just that to Gather', async () => {
    here('/android/connect');
    render(problem);
    await click('Report a problem');
    expect(sheet().textContent).toContain('Your report is private');
    expect(sheet().textContent).toContain('Kiln couldn’t connect to the device.');
    await click('Preview');
    expect(screen.getByRole('alert').textContent).toBe('Tell us what happened.');
    expect(preview()).toBeNull();
    type(/^What happened/, 'Connect never finished.\nThe panel is at 192.0.2.20.');
    expect(screen.queryByRole('alert')).toBeNull();
    type('How can we reach you? (optional)', 'robin@example.com');
    await click('Preview');
    expect(calls).toEqual([]); // nothing left this page yet
    expect(body()).toEqual([
      'A problem, reported from Generic Android · Connect', 'Kiln couldn’t connect to the device.', 'Browser · Chrome 142 on macOS', 'Computer · Other system', 'Kiln · 202612301942-c52a8e6',
    ]);
    expect(preview()!.textContent).toContain('Connect never finished.\nThe panel is at [address].');
    expect(preview()!.textContent).toContain('robin@example.com');
    expect(sheet().textContent).toMatch(/We get only what’s shown above, and no files\. The report is deleted after a month without activity/);
    await send();
    expect(sent()).toEqual([{
      op: 'create', keep: 'month', mail: 'en', confirm: true,
      facts: {
        frame: 'generic-android', check: 'problem', copy: 'none', summary: 'connection', where: 'Generic Android · Connect', browser: 'Chrome 142 on macOS',
        note: 'Connect never finished.\nThe panel is at [address].', contact: 'robin@example.com', stop: { system: 'other', kiln: '202612301942-c52a8e6' },
      },
    }]);
    expect(sheet().textContent).toMatch(/Reference K-7F3R9Q/);
    expect(sheet().textContent).toContain('Waiting for a maintainer to read your report.');
    expect(sheet().textContent).toMatch(/after a month without activity, so .* at the earliest/);
    expect(tickets()).toHaveLength(1);
    expect(calls.every((c) => c.url.startsWith('https://gather.glassworks.dev/kiln-reports/'))).toBe(true);
  });

  it('can be changed after a look at it, and is still there after a close, until it’s sent or not wanted', async () => {
    render(problem);
    await click('Report a problem');
    type(/^What happened/, 'It stopped.');
    await click('Preview');
    await click('Edit report');
    expect(field(/^What happened/).value).toBe('It stopped.');
    type(/^What happened/, 'It stopped twice.');
    await click('Preview');
    expect(preview()!.textContent).toContain('It stopped twice.');
    await act(async () => { fireEvent.keyDown(sheet(), { key: 'Escape' }); });
    await click('Report a problem');
    expect(field(/^What happened/).value).toBe('It stopped twice.');
    await click('Not now');
    await click('Report a problem');
    expect(field(/^What happened/).value).toBe('');
    type(/^What happened/, 'Once more.');
    await click('Preview');
    await send();
    await click('Close');
    await click('Report a problem');
    expect(field(/^What happened/).value).toBe('');
    expect(JSON.stringify({ ...localStorage })).not.toContain('Once more'); // only ever in this page's memory
  });

  it('goes to a contact that can’t be sent, and marks it', async () => {
    render(problem);
    await click('Report a problem');
    type(/^What happened/, 'It stopped.');
    const contact = field('How can we reach you? (optional)');
    expect(contact.getAttribute('aria-invalid')).toBeNull();
    type('How can we reach you? (optional)', 'robin\u202e');
    await click('Preview');
    await settle(() => document.activeElement === contact);
    expect(contact.getAttribute('aria-invalid')).toBe('true');
  });

  it('what was taken back stays gone after a close', async () => {
    render(problem);
    const close = () => act(async () => { fireEvent.keyDown(sheet(), { key: 'Escape' }); });
    await click('Report a problem');
    type(/^What happened/, 'deleted text');
    type(/^What happened/, '');
    await close();
    await click('Report a problem');
    expect(field(/^What happened/).value).toBe('');
    expect(drafts.size).toBe(0);
    // But not the key of a try without an answer: the next one is the same report.
    answer = () => new Response('{}', { status: 503 });
    type(/^What happened/, 'It stopped.');
    await click('Preview');
    await click('Send private report');
    await settle(() => screen.queryByRole('alert'));
    await click('Edit report');
    type(/^What happened/, '');
    await close();
    await click('Report a problem');
    type(/^What happened/, 'It stopped.');
    await click('Preview');
    answer = receipt;
    await send();
    expect(new Set(calls.map((c) => c.key)).size).toBe(1);
  });

  describe('once it is forgotten on this computer', () => {
    const stop = () => <StoppedInstall frame="generic-android" log={['adb: Connected']} stopped={{ reason: 'apkInstall', try: 1 }} />;
    const close = () => act(async () => { fireEvent.keyDown(sheet(), { key: 'Escape' }); });
    const isNew = () => { expect(sheet().textContent).not.toContain('We got your report'); expect(field(/^Anything to add/).value).toBe(''); };
    const sendStop = async () => {
      render(<>{stop()}{problem}</>);
      await click('Report a problem');
      type(/^Anything to add/, 'private words');
      await click('Preview');
      await send();
    };

    it('its screen opens a new form, and its key is used no more', async () => {
      await sendStop();
      await click('Forget on this computer');
      await click('Forget on this computer');
      expect(sheet().textContent).toContain('Forgotten on this computer.');
      await close();
      const before = calls.length;
      await click('Report a problem');
      isNew();
      expect(calls).toHaveLength(before);
      await click('Preview');
      await send();
      expect(calls.at(-1)?.key).not.toBe(calls[0]?.key);
    });

    it.each(['the list', 'another tab'])('also from %s', async (where) => {
      await sendStop();
      await close();
      if (where === 'the list') dropAll(); else localStorage.clear();
      await click('Report a problem');
      isNew();
    });

    it('a try without an answer goes with its words, and from another tab without its key', async () => {
      for (const here of [true, false]) {
        answer = () => new Response('{}', { status: 503 });
        render(problem);
        await click('Report a problem');
        type(/^What happened/, 'private words');
        await click('Preview');
        await click('Send private report');
        await settle(() => screen.queryByRole('alert'));
        const first = calls.at(-1)?.key;
        await close();
        if (here) dropAll(); else localStorage.clear();
        await click('Report a problem');
        expect(field(/^What happened/).value).toBe(here ? '' : 'private words');
        type(/^What happened/, 'More.');
        await click('Preview');
        answer = receipt;
        await send();
        expect(calls.at(-1)?.key).not.toBe(first);
        cleanup();
      }
    });

    it('a form that is still open sends a new report, not that one', async () => {
      answer = () => new Response('{}', { status: 503 });
      render(problem);
      await click('Report a problem');
      type(/^What happened/, 'It stopped.');
      await click('Preview');
      await click('Send private report');
      await settle(() => screen.queryByRole('alert'));
      const first = calls.at(-1)?.key;
      localStorage.clear();
      answer = receipt;
      await send();
      expect(calls.at(-1)?.key).not.toBe(first);
      expect(tickets().map((t) => t.key)).toEqual([calls.at(-1)?.key]);
    });
  });

  it('knows the frame from the page, and has none before one is chosen', async () => {
    expect(['/', '/reports', '/android/tablet', '/shelly-wall-display-xl', '/constructor'].map((p) => frameHere(p))).toEqual(['kiln', 'kiln', 'generic-android', 'shelly-wall-display-xl', 'kiln']);
    render(<ReportProblem where={() => en['picker.choose']} browser={() => ''} />);
    await click('Report a problem');
    type(/^What happened/, 'My panel isn’t here.');
    await click('Preview');
    await send();
    expect(sent()[0]!.facts).toMatchObject({ frame: 'kiln', check: 'problem' });
    expect(tickets()[0]!.frame).toBe('kiln');
  });

  it('is about the stop on the screen, whichever button it was', async () => {
    const log = ['adb: Connected', 'Read interrupted'];
    const { rerender } = render(<><StoppedInstall frame="generic-android" log={log} stopped={{ reason: 'apkInstall', try: 1 }} device={{ model: 'Teclast P20HD' }} />{problem}</>);
    await click('Report a problem');
    expect(field(/^Anything to add/).value).toBe('');
    await click('Review log excerpt');
    fireEvent.click(screen.getByRole('checkbox'));
    await click('Preview');
    // A look back shows the lines as they are: still chosen.
    await click('Edit report');
    expect(screen.getByRole<HTMLInputElement>('checkbox').checked).toBe(true);
    fireEvent.click(screen.getByRole('checkbox'));
    await click('Preview');
    expect(preview()!.textContent).not.toContain('Read interrupted');
    await click('Edit report');
    fireEvent.click(screen.getByRole('checkbox'));
    await click('Preview');
    expect(body()).toEqual(['Kiln stopped during installation.', 'Device · Teclast P20HD', 'Reported from · Generic Android · Connect', 'Browser · Chrome 142 on macOS', 'App installation', 'Try · 1 try', 'Computer · Other system', 'Kiln · 202612301942-c52a8e6']);
    expect(preview()!.textContent).toContain('Read interrupted');
    expect(sheet().textContent).toMatch(/We get only what’s shown above, and no files/);
    await send();
    expect(sent()[0]!.facts).toMatchObject({ check: 'installStopped', excerpt: { reviewed: true, text: 'adb: Connected\nRead interrupted' } });
    // Once sent it opens its receipt, until the screen has another stop.
    await act(async () => { fireEvent.keyDown(sheet(), { key: 'Escape' }); });
    await click('Report a problem');
    expect(sheet().textContent).toContain('We got your report');
    rerender(problem);
    expect(stopHere()).toBeUndefined();
  });

  it('is on a step of every flow, and keeps what’s typed through a resize', async () => {
    here('/android');
    const s = await androidDemo('find', true);
    render(<Screens session={s} />);
    await settle(() => document.querySelector('h1'));
    await click('Report a problem');
    type(/^What happened/, 'It stopped at Connect.');
    act(() => { window.dispatchEvent(new Event('resize')); });
    expect(field(/^What happened/).value).toBe('It stopped at Connect.');
    await click('Preview');
    expect(body()[0]).toBe('A problem, reported from Generic Android · Device');
    expect(body().join()).not.toMatch(/Mozilla|jsdom/); // never the raw user agent
  });
});

describe('"Tell us how it goes"', () => {
  const device = { model: 'Teclast P20HD', android: '10 (API 29)', abi: 'arm64-v8a', flow: 'usb', stage: 'done', app: '0.2.0' } as const;

  it('asks whether it worked, shows what Kiln read to correct, and sends it', async () => {
    render(<ReportResult frame="generic-android" device={device} />);
    await click('Tell us how it goes');
    await click('Preview');
    expect(screen.getByRole('alert').textContent).toBe('Choose one.');
    fireEvent.click(field('Yes'));
    type('Device model', 'Teclast P20HD (2021)');
    type('Stock or custom Android?', 'custom');
    type('Which custom OS?', 'LineageOS 21 <b>');
    type('Clarity grade, if you ran it', 'B');
    await click('Preview');
    expect(body().slice(0, 7)).toEqual(['It works, reported from the Done screen', 'Device · Teclast P20HD (2021)', 'System · Android 10 (API 29), custom, LineageOS 21 b', 'ABI · arm64-v8a', 'Glassworks · 0.2.0', 'Installed with · Kiln over USB from a computer', 'Clarity · B']);
    await send();
    expect(sent()[0]!.facts).toMatchObject({ frame: 'generic-android', check: 'works', device: { ...device, model: 'Teclast P20HD (2021)', os: 'custom', rom: 'LineageOS 21 b', clarity: 'B' } });
    expect(sent()[0]!.facts).not.toHaveProperty('note');
  });

  it('names the device of our list it is, until somebody says it’s another', async () => {
    render(<ReportResult frame="generic-android" device={{ ...device, id: 'google-pixel-tablet', model: 'Google Pixel Tablet' }} />);
    await click('Tell us how it goes');
    fireEvent.click(field('Yes'));
    await click('Preview');
    expect(document.querySelector('.report-title')!.textContent).toBe('Google Pixel Tablet');
    expect(body()).toContain('In our list as · google-pixel-tablet');
    await click('Edit report');
    type('Device model', 'Google Pixel C');
    await click('Preview');
    expect(document.querySelector('.report-title')!.textContent).toBe('Generic Android');
    await send();
    expect(sent()[0]!.facts.device).not.toHaveProperty('id');
  });

  it('leaves out an id of our list that another install has, and keeps the model', async () => {
    render(<ReportResult frame="amazon-fire-tablet" device={{ ...device, flow: 'browser', stage: 'get', id: 'google-pixel-tablet', model: 'Google Pixel Tablet' }} />);
    await click('Tell us how it goes');
    fireEvent.click(field('Yes'));
    await click('Preview');
    expect(body()).toContain('Device · Google Pixel Tablet');
    expect(body().join()).not.toContain('In our list as');
    await send();
    expect(sent()[0]?.facts.device).not.toHaveProperty('id');
  });

  it('never does nothing: what Kiln can’t put together it says, and keeps the words', async () => {
    render(<ReportResult frame="nowhere" device={device} />);
    await click('Tell us how it goes');
    fireEvent.click(field('Not everything'));
    type(/^What happened/, 'No sound.');
    expect(screen.queryByRole('alert')).toBeNull();
    await click('Preview');
    expect(screen.getByRole('alert').textContent).toBe('Kiln couldn’t prepare your report. What you wrote is still here. You can post it publicly on GitHub instead.');
    expect(field(/^What happened/).value).toBe('No sound.');
    await click('Post it publicly on GitHub instead');
    expect(sheet().textContent).toContain('Everyone can see this');
    expect(github().searchParams.get('didnt')).toBe('No sound.');
  });

  it('without everything working it’s a problem, and needs their words', async () => {
    render(<ReportResult frame="generic-android" device={device} />);
    await click('Tell us how it goes');
    fireEvent.click(field('Not everything'));
    await click('Preview');
    expect(screen.getByRole('alert').textContent).toBe('Tell us what happened.');
    type(/^What happened/, 'No sound.');
    await click('Preview');
    await send();
    expect(sent()[0]!.facts).toMatchObject({ check: 'problem', note: 'No sound.', device });
  });

  it('opens from Done with what Kiln read, and nothing device-unique', async () => {
    here('/android/done');
    const s = await androidDemo('done-untested', true);
    render(<Screens session={s} />);
    await settle(() => document.querySelector('h1')?.textContent === 'You’re all set');
    await click('Tell us how it goes');
    expect(field('Device model').value).toMatch(/Teclast/);
    expect(field('Android version').value).toMatch(/^[\d.]+ \(API \d+\)$/);
    fireEvent.click(field('Yes'));
    await click('Preview');
    expect(body().join('\n')).toMatch(/ABI · .*arm/);
    expect(sheet().textContent).not.toMatch(/\d+\.\d+\.\d+\.\d+|[0-9a-f]{2}:[0-9a-f]{2}:[0-9a-f]{2}|serial number:/i);
  });

  it('the device’s own browser says what it could read', () => {
    const on = identifyBrowser(BROWSERS[Object.keys(BROWSERS)[0] as keyof typeof BROWSERS]);
    const d = onDeviceDevice({ ...on, release: '14', bits: 64, modelCode: 'SM-X200' }, 'get', '1.0.0');
    expect(d).toMatchObject({ android: '14', abi: '64-bit', flow: 'browser', stage: 'get', app: '1.0.0' });
    expect(d.model).toMatch(/SM-X200/);
  });
});

describe('when it can’t be sent', () => {
  const write = async () => { render(problem); await click('Report a problem'); type(/^What happened/, 'It stopped.'); type('How can we reach you? (optional)', 'robin@example.com'); await click('Preview'); };

  it('keeps everything, promises nothing it can’t know, and the next try is the same report', async () => {
    answer = () => new Response('{}', { status: 503 });
    await write();
    await click('Send private report');
    await settle(() => screen.queryByRole('alert'));
    expect(screen.getByRole('alert').textContent).toBe('We couldn’t confirm that your report arrived. Check your connection and try again.');
    expect(preview()!.textContent).toContain('It stopped.');
    answer = receipt;
    await send();
    expect(new Set(calls.map((c) => c.key)).size).toBe(1);
  });

  it('never drops an edit when the first try arrived after all: it says so, and sends it with one press', async () => {
    // Gather stores each key's first version, and the first answer gets lost.
    const stored = new Map<string, Call>();
    let lose = true;
    answer = (call) => {
      const had = stored.get(call.key);
      if (call.method === 'POST' && !had) stored.set(call.key, call);
      if (lose) return new Response('{}', { status: 503 });
      if (call.method === 'GET') return had ? whole(had) : new Response('{}', { status: 410 });
      return had && JSON.stringify(had.body) !== JSON.stringify(call.body) ? new Response('{}', { status: 409 }) : whole(call);
    };
    await write();
    await click('Send private report');
    await settle(() => screen.queryByRole('alert'));
    lose = false;
    await click('Edit report');
    type(/^What happened/, 'It stopped, and the light is red.');
    await click('Preview');
    await click('Send private report');
    await settle(() => screen.queryByText('We already have your first version, without these changes.'));
    expect(screen.queryByText('We got your report')).toBeNull();
    expect(preview()!.textContent).toContain('the light is red');
    await click('Send as a new report');
    await settle(() => screen.queryByText('We got your report'));
    expect([...stored.values()].map((c) => c.body!.facts.note)).toEqual(['It stopped.', 'It stopped, and the light is red.']);
    expect(tickets()).toHaveLength(2); // both can be opened here
  });

  it('the same words again are no new version', async () => {
    let first: Call | undefined;
    answer = (call) => { if (call.method === 'GET') return first ? whole(first) : new Response('{}', { status: 410 }); first = call; return new Response('{}', { status: 503 }); };
    await write();
    await click('Send private report');
    await settle(() => screen.queryByText('We got your report'));
    expect(tickets()).toHaveLength(1);
  });

  it('closing the form while it sends keeps the key, and a clear no doesn’t', async () => {
    here('/android');
    let say: (r: Response) => void = () => {};
    const before = fetch;
    vi.stubGlobal('fetch', (url: string, init: RequestInit) => (init.method === 'POST' ? new Promise((r) => { calls.push({ url, method: 'POST', key: 'x' }); say = r; }) : before(url, init)));
    await write();
    await click('Send private report');
    await settle(() => calls.length);
    expect(tickets()).toMatchObject([{ unsure: true, frame: 'generic-android' }]);
    cleanup();
    expect(tickets()).toHaveLength(1);
    localStorage.clear();
    vi.stubGlobal('fetch', before);
    answer = () => new Response('{}', { status: 400 });
    await write();
    await click('Send private report');
    await settle(() => screen.queryByRole('alert'));
    expect(tickets()).toEqual([]);
    say(new Response());
  });

  it('a no after a try without an answer keeps the key: that report may be there, and nothing else opens it', async () => {
    let status = 503;
    answer = (call) => (call.method === 'GET' ? new Response('{}', { status: 503 }) : status ? new Response('{}', { status }) : receipt(call));
    await write();
    for (status of [503, 429, 403, 400]) {
      await click('Send private report');
      await settle(() => screen.queryByRole('alert'));
      expect(tickets()).toMatchObject([{ unsure: true }]);
    }
    status = 0;
    await send();
    expect(new Set(calls.map((c) => c.key)).size).toBe(1);
    expect(tickets()).toHaveLength(1);
  });

  it('a Gather from before this form gets what it takes, and no report is lost without a word', async () => {
    here('/android');
    const known = ['frame', 'check', 'during', 'loader', 'copy', 'note', 'contact', 'excerpt', 'stop'];
    answer = (call) => {
      const f = call.body?.facts;
      const takes = f && Object.keys(f).every((k) => known.includes(k)) && f.check === 'installStopped' && String(f.note ?? '').length <= 600 && f.frame !== 'kiln' && !call.body!.keep;
      return call.method === 'GET' ? new Response('{}', { status: 410 }) : takes ? whole(call, 24 * 3600_000) : new Response('{}', { status: 400 });
    };
    offers = { week: true, mail: true };
    await write();
    expect(sheet().textContent).toContain('deleted 24 hours after');
    await click('Send private report');
    await settle(() => screen.queryByText('We got your report'));
    expect(calls.at(-1)!.body!.facts.note).toBe('No stop. A problem, reported from Generic Android · Connect\nBrowser · Chrome 142 on macOS\nKiln couldn’t connect to the device.\n\nIt stopped.');
    await click('Close');
    await click('Report a problem');
    type(/^What happened/, 'x'.repeat(601));
    await click('Preview');
    const before = sent().length;
    await click('Send private report');
    await settle(() => screen.queryByRole('alert'));
    expect(sent()).toHaveLength(before + 1); // what it can't hold isn't tried, or cut
    expect(preview()!.textContent).toContain('x'.repeat(601));
    expect(tickets()).toHaveLength(1);
  });

  it('tells an older Gather all of a stopped install too, in front of the note, or sends nothing', async () => {
    offers = { week: true, mail: true };
    const known = ['frame', 'check', 'during', 'loader', 'copy', 'note', 'contact', 'excerpt', 'stop'];
    answer = (call) => (call.method === 'GET' ? new Response('{}', { status: 410 }) : Object.keys(call.body?.facts ?? {}).every((k) => known.includes(k)) ? whole(call, 24 * 3600_000) : new Response('{}', { status: 400 }));
    const stop = (log: string[]) => <><StoppedInstall frame="generic-android" log={log} stopped={{ reason: 'apkInstall', try: 1 }} device={{ model: 'Example Tablet', android: '13' }} />{problem}</>;
    render(stop(['a']));
    await click('Report a problem');
    type(/^Anything to add/, 'It stopped.');
    await click('Preview');
    const shown = body();
    await click('Send private report');
    await settle(() => screen.queryByText('We got your report'));
    const facts = calls.at(-1)?.body?.facts;
    expect(facts?.note).toBe('Browser · Chrome 142 on macOS\nDevice · Example Tablet\nReported from · Generic Android · Connect\nSystem · Android 13\n\nIt stopped.');
    const said = [...describeReport(facts as unknown as ReportFacts, en, 'Generic Android').body.split('\n'), ...String(facts?.note).split('\n')];
    for (const line of shown) expect(said).toContain(line);
    cleanup();
    render(stop(['b']));
    await click('Report a problem');
    type(/^Anything to add/, 'x'.repeat(590));
    await click('Preview');
    const before = sent().length;
    await click('Send private report');
    await settle(() => screen.queryByRole('alert'));
    expect(sent()).toHaveLength(before + 1);
    expect(tickets()).toHaveLength(1);
  });

  it('a full inbox says to come back later', async () => {
    answer = () => new Response('{}', { status: 429 });
    await write();
    await click('Send private report');
    await settle(() => screen.queryByRole('alert'));
    expect(screen.getByRole('alert').textContent).toBe('We can’t take reports right now. Please try again later.');
  });

  it('a short name that’s taken gets a new key, once, without a word', async () => {
    answer = (call) => (new Set(calls.map((c) => c.key)).size === 1 ? Response.json({ field: 'reference' }, { status: 409 }) : receipt(call));
    await write();
    await send();
    const keys = [...new Set(calls.map((c) => c.key))];
    expect(keys).toHaveLength(2);
    expect(await referenceOf(keys[0]!)).not.toBe(await referenceOf(keys[1]!));
    expect(tickets().map((t) => t.key)).toEqual([keys[1]]);
  });

  it('a custom OS that was typed and then taken back with Stock isn’t posted', async () => {
    here('/android', '', 'https://kiln.example');
    render(<ReportResult frame="generic-android" device={{ model: 'Teclast P20HD', flow: 'usb', stage: 'done' }} />);
    await click('Tell us how it goes');
    fireEvent.click(field('Yes'));
    type('Stock or custom Android?', 'custom');
    type('Which custom OS?', 'LineageOS 21');
    await click('Preview');
    expect(github().searchParams.get('custom_os')).toBe('LineageOS 21');
    await click('Edit report');
    type('Stock or custom Android?', 'stock');
    await click('Preview');
    expect(github().searchParams.has('custom_os')).toBe(false);
    expect(sheet().textContent).not.toContain('LineageOS');
  });

  it('a hidden character that only Gather refuses is no error where the report goes to GitHub', async () => {
    here('/android', '', 'https://kiln.example');
    render(problem);
    await click('Report a problem');
    type(/^What happened/, 'It sto\u00adpped.');
    expect(screen.queryByRole('alert')).toBeNull();
    await click('Preview');
    expect(github().searchParams.get('what')).toContain('It stopped.');
  });

  it('GitHub’s form has the same, without the contact', async () => {
    await write();
    expect(sheet().querySelector('a[href*="github.com"]')).toBeNull(); // never straight from a private page
    await click('Post it publicly on GitHub instead');
    expect(screen.getByRole('heading', { name: 'Everyone can see this' })).toBeTruthy();
    expect(sheet().textContent).not.toMatch(/private report|robin/i);
    const q = github().searchParams;
    expect([q.get('template'), q.get('title'), q.get('browser')]).toEqual(['bug.yml', 'Kiln: Generic Android · Connect', 'Chrome 142 on macOS']);
    expect(q.get('what')).toContain('It stopped.');
    expect(decodeURIComponent(github().search)).not.toContain('robin');
  });

  it.each([['another origin', () => { here('/android', '', 'https://kiln.example'); }], ['a hosted demo', () => { here('/android', '?demo=find'); }]])('from %s there is no Gather: GitHub and a copy', async (_, go) => {
    go();
    render(problem);
    await click('Report a problem');
    expect(sheet().textContent).toContain('Everyone can read what you write here');
    expect(sheet().textContent).not.toMatch(/is private|only Glassworks maintainers/);
    expect(screen.queryByLabelText('How can we reach you? (optional)')).toBeNull();
    await click('Preview');
    expect(screen.getByRole('alert').textContent).toBe('Tell us what happened.');
    type(/^What happened/, 'It stopped with `adb`.\n\nThe panel is at 192.0.2.20.');
    await click('Preview');
    expect(screen.getByRole('heading', { name: 'Everyone can see this' })).toBeTruthy();
    // all that is in the address is on the page, character for character
    expect(shownThere()).toEqual([...github().searchParams].filter(([k]) => k !== 'template' && k !== 'title').map(([, v]) => v));
    expect(sheet().textContent).toContain(github().searchParams.get('title') ?? 'a title');
    expect(shownThere().join()).toContain('`adb`');
    expect(github().href).not.toContain('192.0.2.20');
    expect(screen.queryByRole('button', { name: 'Send private report' })).toBeNull();
    expect(screen.getByText('Open it on GitHub').className).toContain('ember');
    expect(screen.getByRole('button', { name: 'Copy report' })).toBeTruthy();
    expect(calls).toEqual([]);
  });

  it('says when GitHub’s form gets less than was written, and the copy has it all', async () => {
    const writeText = vi.fn(async () => {});
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } });
    here('/android', '', 'https://kiln.example');
    render(problem);
    await click('Report a problem');
    type(/^What happened/, '漢'.repeat(3900) + ' THE END');
    await click('Preview');
    expect(sheet().textContent).toContain('GitHub\'s form can\'t fit all your answers.');
    expect(github().href.length).toBeLessThanOrEqual(7500);
    await click('Copy report');
    expect(writeText).toHaveBeenCalledWith(expect.stringMatching(/^Kiln: Generic Android · Connect\n[\s\S]*THE END/));
  });
});

it('waits with Send until it knows what it may promise, so an address is never sent without its mail', async () => {
  let say: (r: Response) => void = () => {};
  const before = fetch;
  vi.stubGlobal('fetch', (url: string, init: RequestInit) => (url.endsWith('/offers') ? new Promise((r) => { say = r; }) : before(url, init)));
  here('/android');
  render(problem);
  await click('Report a problem');
  type(/^What happened/, 'It stopped.');
  type('How can we reach you? (optional)', 'robin@example.com');
  await click('Preview');
  const button = () => screen.getByRole<HTMLButtonElement>('button', { name: 'Send private report' });
  expect(button().disabled).toBe(true);
  await act(async () => { say(Response.json(offers)); await new Promise((r) => { setTimeout(r, 0); }); });
  expect(button().disabled).toBe(false);
  await send();
  expect(sent()[0]).toMatchObject({ keep: 'month', mail: 'en' });
});

describe('what becomes public', () => {
  const stop = () => <><StoppedInstall frame="shelly-wall-display-xl" log={['adb: STRANGER']} stopped={{ reason: 'usbSilent', step: 'read', try: 4 }} /><ReportProblem where={() => 'STRANGER where'} browser={() => 'STRANGER browser'} /></>;
  const sendBoth = async () => { await click(screen.queryByRole('button', { name: 'Send report' }) ? 'Send report' : 'Send private report'); await settle(() => screen.queryByText('We got your report')); };
  const both = () => [...document.querySelectorAll('.report-parts')].map((p) => p.textContent);
  const open = async (ui: ReactNode, note: RegExp) => {
    offers = { ...offers, issues: true };
    here('/shelly-wall-display-xl');
    render(ui);
    await click('Report a problem');
    type(note, 'STRANGER note');
    type('How can we reach you? (optional)', 'stranger@example.com');
    await click('Preview');
    await settle(() => document.querySelector('.report-both'));
  };

  it('is shown beside the private part, word for word, before it’s sent with a yes to it', async () => {
    await open(stop(), /^Anything to add/);
    const [mine, theirs] = both();
    expect(mine).toMatch(/^Only we see this.*STRANGER note.*stranger@example\.com/s);
    expect(theirs).toMatch(/^Everyone can see this/);
    expect(sheet().textContent).not.toMatch(/private report/); // not all of it is
    expect(theirs).toContain('We also open this short issue on GitHub.');
    expect(theirs).not.toMatch(/stranger|4 tries|more tries|Computer/i);
    const shown = document.querySelectorAll('.report-both .report-preview')[1]!.cloneNode(true) as Element;
    const title = shown.querySelector('.report-title')!.textContent;
    expect([...shown.querySelectorAll('h5')].map((h) => h.textContent)).toEqual(['What happened', 'Facts', 'Reports']);
    expect(shown.textContent).not.toContain('###');
    expect([...shown.querySelectorAll('code')].map((c) => c.textContent)).toEqual(['usbSilent', expect.stringMatching(/^K-/)]);
    expect(shown.textContent).not.toContain('`');
    shown.querySelectorAll('code').forEach((c) => { c.replaceWith('`' + c.textContent + '`'); });
    // Put back together it is the text, word for word.
    const text = [...shown.querySelectorAll(':scope > div')].map((d) => [d.querySelector('h5') && '### ' + d.querySelector('h5')!.textContent, d.querySelector('pre')!.textContent].filter(Boolean).join('\n')).join('\n\n');
    await sendBoth();
    expect(sent()[0]).toMatchObject({ public: true });
    const reference = await referenceOf(calls[0]!.key);
    const facts = publicFacts(sent()[0]!.facts as unknown as ReportFacts)!;
    expect({ title, body: text }).toEqual(issueText(facts, { names: { 'shelly-wall-display-xl': 'Shelly Wall Display XL' }, words: en, last: Date.now(), references: [reference] }));
  });

  it('only a maintainer may open one without a known cause, and it says so', async () => {
    await open(problem, /^What happened/);
    expect(both()[1]).toContain('A maintainer may open this short issue on GitHub.');
    expect(both()[1]).toContain('Opened by a maintainer');
  });

  it('there is none for a good result, or when it’s off', async () => {
    render(problem);
    here('/android');
    await click('Report a problem');
    type(/^What happened/, 'x');
    await click('Preview');
    expect(document.querySelector('.report-both')).toBeNull();
    await sendBoth();
    expect(sent()[0]).not.toHaveProperty('public');
    cleanup();
    offers = { ...offers, issues: true };
    render(<ReportResult frame="generic-android" device={{ model: 'STRANGER' }} />);
    await click('Tell us how it goes');
    fireEvent.click(field('Yes'));
    await click('Preview');
    await settle(() => !screen.getByRole<HTMLButtonElement>('button', { name: 'Send private report' }).disabled);
    expect(document.querySelector('.report-both')).toBeNull();
    await sendBoth();
    expect(sent()[1]).not.toHaveProperty('public');
  });

  it('a report that needs another short name than it showed has none', async () => {
    answer = (call) => (new Set(calls.map((c) => c.key)).size === 1 ? Response.json({ field: 'reference' }, { status: 409 }) : receipt(call));
    await open(stop(), /^Anything to add/);
    await sendBoth();
    expect(sent().map((b) => 'public' in b)).toEqual([true, false]);
  });

  it('the receipt links it, or says that it comes', async () => {
    answer = (call) => Response.json({ ...JSON.parse('{}') as object, id: createHash('sha256').update(call.key).digest('hex').slice(0, 32), frame: call.body?.facts.frame, title: 'x', body: 'x', items: [], created: at, expires: at + month, issue: { state: 'open', number: 812 } });
    await open(stop(), /^Anything to add/);
    await sendBoth();
    expect(screen.getByText('Public issue #812').getAttribute('href')).toBe('https://github.com/GlassworksHQ/glassworks/issues/812');
  });
});

it('title and buttons stay outside what scrolls, on every page of it', async () => {
  here('/android');
  render(problem);
  await click('Report a problem');
  const fixed = (name: string) => { const b = screen.getByRole('button', { name }); return !b.closest('.sheet-scroll') && !!b.closest('.sheet.fixed-foot') && !screen.getByRole('heading', { level: 3 }).closest('.sheet-scroll'); };
  expect(['Preview', 'Not now'].map(fixed)).toEqual([true, true]);
  type(/^What happened/, 'It stopped.');
  await click('Preview');
  expect(['Send private report', 'Edit report'].map(fixed)).toEqual([true, true]);
  await send();
  expect(['Check for replies', 'Delete report', 'Close'].map(fixed)).toEqual([true, true, true]);
  await click('Delete report');
  expect(['Delete now', 'Keep report'].map(fixed)).toEqual([true, true]);
});

it('says once who reads it', async () => {
  here('/android');
  render(problem);
  await click('Report a problem');
  const who = () => sheet().textContent.match(/coding agents/g)?.length ?? 0;
  expect(who()).toBe(1);
  type(/^What happened/, 'It stopped.');
  type('How can we reach you? (optional)', 'robin@example.com');
  expect(who()).toBe(1);
  await click('Preview');
  expect(who()).toBe(0);
});

describe('a demo', () => {
  it('opens one form, at the stage asked for, and only in a demo build', async () => {
    expect([reportDemo('report', '?report=preview', false), reportDemo('report', '?demo=find', true), reportDemo('report', '?report=nope', true), reportDemo('problem', '?report=form', true)]).toEqual([undefined, undefined, undefined, undefined]);
    expect(reportDemo('report', '?report=form', true)).toEqual({ start: 'form' });
    vi.stubEnv('NODE_ENV', 'development');
    here('/android', '?problem=preview', 'http://127.0.0.1:5174');
    const s = await androidDemo('find', true);
    render(<Screens session={s} />);
    await settle(() => preview());
    expect(document.querySelectorAll('.sheet.report')).toHaveLength(1);
  });
});

it('a page from before this form leaves the receipt of a report without a device alone', () => {
  const ticket = { id: 'a'.repeat(32), key: 'b'.repeat(64), expires: Date.now() + month };
  remember({ ...ticket, frame: 'kiln' });
  remember({ ...ticket, id: 'c'.repeat(32), frame: 'generic-android' });
  // It looks at every name with this start, and removes a frame it doesn't know.
  expect(Object.keys({ ...localStorage }).filter((name) => name.startsWith('kiln:private-report:'))).toEqual(['kiln:private-report:' + 'c'.repeat(32)]);
  expect(tickets()).toHaveLength(2);
});

it('a short text keeps what fits it, and nothing that looks private', () => {
  expect(shortText('model', '  Galaxy\tTab A, SM-T580\u202e ')).toBe('Galaxy Tab A, SM-T580');
  expect(shortText('model', '<script>x</script>')).toBe('script x /script');
  expect(shortText('model', '00:11:22:33:44:55')).toBe('MAC-redacted');
  expect(shortText('model', 'x'.repeat(200))).toHaveLength(100);
  for (const empty of [undefined, '', '  ', '<>']) expect(shortText('android', empty)).toBeUndefined();
});
