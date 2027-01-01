// @vitest-environment jsdom
// The public reports ask for a name, never an email address (src/report/ReportDialog.tsx ContactField): an address says at
// the field where a reply by email is possible, blocks the preview, and stays as typed. After a stop, that's the private
// report on the same screen, which opens with what was written.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ReportButton, SendError, type ReportTransport } from '../src/report/ReportDialog';
import { ReportProblem } from '../src/report/ProblemDialog';
import { StoppedInstall } from '../src/report/CheckDetails';
import { CONTACT_EMAIL } from '../src/report/report';

const NAME = 'Your GitHub or Discord name (optional)';
const EMAIL = 'robin@example.com';
const MAILED = 'This is public, so for a reply by email, write to hi@glassworks.dev instead.';
const PRIVATE = 'This is public, so for a reply by email, send it privately instead.';
const NAME_ONLY = ' Here, a name is enough, or leave it blank.';
let sent: unknown[] = [];
let refuse: SendError | undefined;
const transport: ReportTransport = {
  open: async () => ({ token: 't0' }),
  send: async (fields) => { sent.push(fields); if (refuse) throw refuse; return { url: 'https://github.com/GlassworksHQ/glassworks/issues/91', number: 91 }; },
};

beforeEach(() => {
  sent = []; refuse = undefined; localStorage.clear();
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', pathname: '/', href: 'https://kiln.glassworks.dev/' });
  vi.stubGlobal('fetch', async () => new Response('{}', { status: 503 }));
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

const field = (label: string) => screen.getByLabelText<HTMLInputElement>(label);
const type = (label: string, value: string) => { fireEvent.change(field(label), { target: { value } }); };
const click = (name: string) => act(async () => { fireEvent.click(screen.getByRole('button', { name })); });
const hint = () => document.getElementById(field(NAME).getAttribute('aria-describedby')!)!;
const alert = () => screen.queryByRole('alert')?.textContent;
const note = () => document.querySelector<HTMLTextAreaElement>('.sheet.report details textarea')!;
const previewed = () => !!screen.queryByText('This goes on GitHub, in public');

const dialogs = {
  problem: {
    ui: <ReportProblem where={() => 'Android · Install'} browser={() => ''} transport={transport} />, open: 'Report a problem',
    fill: () => { type('What happened', 'It stopped.'); type('Steps to reproduce, if you know them', 'Pressed Install.'); },
    kept: () => field('What happened').value, first: 'It stopped.', note: 'It stopped.\n\nPressed Install.',
  },
  device: {
    ui: <ReportButton prefill={{ model: 'Teclast P20HD', android: '10', flow: 'usb' }} transport={transport} />, open: 'Tell us how it goes',
    fill: () => { type('Stock or custom Android?', 'stock'); type('What worked', 'Connecting.'); type('What didn\'t work', 'The install.'); },
    kept: () => field('What didn\'t work').value, first: 'The install.', note: 'What worked: Connecting.\n\nWhat didn\'t work: The install.',
  },
};
const log = ['Stopped.'];

describe.each(Object.entries(dialogs))('the %s report', (_, d) => {
  it('takes no email address: says where to write instead, keeps it, and waits until it\'s gone', async () => {
    render(d.ui);
    await click(d.open);
    d.fill();
    expect([hint().textContent, hint().className]).toEqual([MAILED, 'small']);
    type(NAME, EMAIL);
    expect([hint().textContent, hint().className, hint().getAttribute('role')]).toEqual([MAILED + NAME_ONLY, 'small contact-note', 'status']);
    expect(screen.getByRole('link', { name: 'hi@glassworks.dev' }).getAttribute('href')).toBe('mailto:hi@glassworks.dev');
    expect(field(NAME).getAttribute('aria-invalid')).toBe('true');
    await click('Preview');
    expect(previewed()).toBe(false);
    expect([field(NAME).value, d.kept()]).toEqual([EMAIL, d.first]);
    expect(document.activeElement).toBe(field(NAME));
    expect(alert()).toBeUndefined(); // the hint says it once, and calmly
    expect(decodeURIComponent(screen.getByText('Open it on GitHub instead').getAttribute('href')!)).not.toContain('robin');
    type(NAME, '@robin');
    expect([hint().textContent, hint().className]).toEqual([MAILED, 'small']);
    await click('Preview');
    expect(previewed()).toBe(true);
    await click('Send report');
    expect(sent).toMatchObject([{ contact: '@robin' }]);
  });

  it('shows the route\'s refusal at the field, with everything still there, until it\'s edited', async () => {
    refuse = new SendError('x', { contact: CONTACT_EMAIL });
    render(d.ui);
    await click(d.open);
    d.fill();
    type(NAME, 'robin, somehow');
    await click('Preview');
    await click('Send report');
    expect(alert()).toBe(CONTACT_EMAIL);
    expect([field(NAME).value, d.kept()]).toEqual(['robin, somehow', d.first]);
    type(NAME, 'robin');
    expect(alert()).toBeUndefined();
  });

  it('after a stop, opens the private report with what was written, and keeps it here too', async () => {
    render(<><StoppedInstall frame="generic-android" log={log} />{d.ui}</>);
    await click(d.open);
    d.fill();
    expect(hint().textContent).toBe(PRIVATE);
    type(NAME, EMAIL);
    expect(hint().textContent).toBe(PRIVATE + NAME_ONLY);
    await click('send it privately instead');
    await screen.findByRole('heading', { name: 'Review your private report' });
    expect(document.querySelectorAll('.sheet.report')).toHaveLength(1);
    expect(field('How can we reach you? (optional)').value).toBe(EMAIL);
    expect(note().value).toBe(d.note);
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Send privately to Gather' }).disabled).toBe(false);
    expect(document.querySelector('.sheet.report')!.contains(document.activeElement)).toBe(true);
    await click('Close');
    await click(d.open);
    expect([field(NAME).value, d.kept()]).toEqual([EMAIL, d.first]);
    // an ordinary close forgets it, as before
    await click('Not now');
    await click(d.open);
    expect([field(NAME).value, d.kept()]).toEqual(['', '']);
    // and the private report opened by its own button starts empty
    await click('Not now');
    await click('Review for Gather');
    expect(field('How can we reach you? (optional)').value).toBe('');
  });
});

it('asks for a shorter note rather than cutting one that\'s too long for the private report', async () => {
  render(<><StoppedInstall frame="generic-android" log={log} />{dialogs.problem.ui}</>);
  await click('Report a problem');
  type('What happened', 'It stopped. '.repeat(60));
  type(NAME, EMAIL);
  await click('send it privately instead');
  await screen.findByRole('heading', { name: 'Review your private report' });
  const send = () => screen.getByRole<HTMLButtonElement>('button', { name: 'Send privately to Gather' });
  expect(alert()).toBe('Keep this under 600 characters.');
  expect(send().disabled).toBe(true);
  expect(note().value.length).toBe(719);
  fireEvent.change(note(), { target: { value: 'It stopped.' } });
  expect(alert()).toBeUndefined();
  expect(send().disabled).toBe(false);
});
