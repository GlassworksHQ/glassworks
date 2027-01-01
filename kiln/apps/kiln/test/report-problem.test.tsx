// @vitest-environment jsdom
// "Report a problem" on every Kiln step (src/report/ProblemDialog.tsx, in the Shell and on the picker): where Kiln is
// and the browser come filled in, the preview is the issue exactly as sent, and it goes to the route as a problem.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { registry } from '../src/wizard/registry';
import { Screens } from '../src/device/UsbPage';
import { ReportButton, routeTransportFor, type ReportTransport } from '../src/report/ReportDialog';
import { ReportProblem } from '../src/report/ProblemDialog';
import type { ReportKind } from '../src/report/problem';
import { androidDemo } from './android-frame';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  globalThis.fetch = (async () => new Response('{"error":"not-configured"}', { status: 503 })) as typeof fetch;
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(() => { cleanup(); registry.clear(); history.replaceState(null, '', '/'); });

const until = async (f: () => boolean, ms = 10_000) => {
  const end = Date.now() + ms;
  while (!f() && Date.now() < end) await act(() => new Promise((r) => setTimeout(r, 20)));
  expect(f()).toBe(true);
};
// a field's label holds its error once Preview finds one: match its start
const byLabel = (label: string) => {
  const l = [...document.querySelectorAll('label')].find((x) => (x.textContent ?? '').startsWith(label));
  if (!l) throw new Error(`no field labelled ${label}`);
  return document.getElementById(l.htmlFor)!;
};
const input = (label: string) => byLabel(label) as HTMLInputElement;
const type = (label: string, value: string) => fireEvent.change(byLabel(label), { target: { value } });

function fake() {
  const sent: { fields: unknown; kind?: ReportKind }[] = [];
  const t: ReportTransport = {
    open: async () => ({ token: 't0' }),
    send: async (fields, _token, _honeypot, kind) => {
      sent.push({ fields, kind });
      return { url: 'https://github.com/GlassworksHQ/glassworks/issues/91', number: 91 };
    },
  };
  return { t, sent };
}

describe('Report a problem', () => {
  it('is on a step of every flow, and opens with where Kiln is and the browser filled in', async () => {
    const s = await androidDemo('find', true);
    render(<Screens session={s} />);
    await until(() => !!document.querySelector('h1'));
    // On Uplight, a single Report a problem button stays mounted in the utility footer across desktop and phone.
    const reportBtn = screen.getByRole('button', { name: 'Report a problem' });
    expect(reportBtn).toBeTruthy();
    fireEvent.click(reportBtn);
    await screen.findByRole('heading', { name: 'Report a problem' });
    expect(input('Where in Kiln').value).toBe(`${document.title.replace(/ · Kiln$/, '')} · Device`);
    // jsdom's user agent is no browser Kiln names: the field is there to fill in, never the raw user agent
    expect(input('Browser').value).not.toMatch(/Mozilla|jsdom/);
    expect(input('Your GitHub or Discord name (optional)').value).toBe('');
  });

  it('asks only for what happened; the preview is the issue as sent, and Send files it as a problem', async () => {
    const { t, sent } = fake();
    render(<ReportProblem where={() => 'Android device · Connect'} browser={() => 'Chrome 142 on macOS'} transport={t} />);
    fireEvent.click(screen.getByRole('button', { name: 'Report a problem' }));
    await screen.findByRole('heading', { name: 'Report a problem' });
    fireEvent.click(screen.getByText('Preview'));
    expect(screen.getByText('Tell us what happened.')).toBeTruthy();
    type('What happened', 'Connect never finished. HA is at 192.168.1.20.');
    type('Your GitHub or Discord name (optional)', '@octocat');
    fireEvent.click(screen.getByText('Preview'));
    await screen.findByText('This goes on GitHub, in public');
    expect(document.querySelector('.report-title')!.textContent).toBe('Kiln: Android device · Connect');
    const body = document.querySelector('.report-preview pre')!.textContent!;
    expect(body).toContain('### Area\n\nWeb installer');
    expect(body).toContain('(removed)');
    expect(body).not.toContain('192.168.1.20');
    expect(body).toContain('```\n@octocat\n```');
    fireEvent.click(screen.getByText('Send report'));
    await screen.findByText('Thanks, it\'s on GitHub');
    expect(sent).toHaveLength(1);
    expect(sent[0]!.kind).toBe('problem');
    expect(sent[0]!.fields).toMatchObject({ where: 'Android device · Connect', browser: 'Chrome 142 on macOS', contact: '@octocat' });
  });

  it.each([['', true], ['   ', true], ['octo#1234', false]])('once sent with the contact "%s", says how to follow the issue: %s', async (contact, alone) => {
    const { t } = fake();
    render(<ReportProblem where={() => 'Android device · Connect'} browser={() => ''} transport={t} />);
    fireEvent.click(screen.getByRole('button', { name: 'Report a problem' }));
    await screen.findByRole('heading', { name: 'Report a problem' });
    type('What happened', 'It stopped.');
    type('Your GitHub or Discord name (optional)', contact);
    fireEvent.click(screen.getByText('Preview'));
    await screen.findByText('This goes on GitHub, in public');
    fireEvent.click(screen.getByText('Send report'));
    await screen.findByText('Thanks, it\'s on GitHub');
    expect(!!screen.queryByText(/You didn't leave a way to reach you/)).toBe(alone);
    expect(!!document.querySelector('.report-next')).toBe(alone);
    if (alone) {
      expect(screen.getByText(/When we mark it done/)).toBeTruthy();
      expect(screen.getByRole('link', { name: 'github.com/GlassworksHQ/glassworks/issues/91' }).getAttribute('href')).toBe('https://github.com/GlassworksHQ/glassworks/issues/91');
      expect(screen.getByRole('link', { name: 'hi@glassworks.dev' }).getAttribute('href')).toMatch(/^mailto:hi@glassworks\.dev\?subject=Issue%20%23\d+$/);
    } else {
      expect(screen.getByText(/we may ask a question under it\. With a GitHub account, press Subscribe/)).toBeTruthy();
    }
  });

  it('the contact field asks for a name only, and says it\'s public', async () => {
    render(<ReportProblem where={() => 'x'} browser={() => ''} transport={fake().t} />);
    fireEvent.click(screen.getByRole('button', { name: 'Report a problem' }));
    await screen.findByRole('heading', { name: 'Report a problem' });
    expect(screen.getByRole('status').textContent).toBe('This is public, so for a reply by email, write to hi@glassworks.dev instead.');
    expect(screen.getByRole('link', { name: 'hi@glassworks.dev' }).getAttribute('href')).toBe('mailto:hi@glassworks.dev');
    expect(input('Your GitHub or Discord name (optional)').placeholder).toBe('');
  });

  it('the route transport says the kind for a problem, and nothing new for a device report', async () => {
    const bodies: unknown[] = [];
    globalThis.fetch = (async (_u: unknown, init?: RequestInit) => { bodies.push(JSON.parse(String(init!.body))); return new Response('{"url":"https://github.com/GlassworksHQ/glassworks/issues/1","number":1}', { status: 201 }); }) as typeof fetch;
    const t = routeTransportFor(1000);
    await t.send({ what: 'x', steps: '', where: '', browser: '', contact: '' }, 'tok', '', 'problem');
    await t.send({ model: 'm' } as never, 'tok', '');
    expect(bodies[0]).toMatchObject({ kind: 'problem', token: 'tok' });
    expect(bodies[1]).not.toHaveProperty('kind');
    globalThis.fetch = (async () => new Response('{"error":"not-configured"}', { status: 503 })) as typeof fetch;
  });
});

describe('a demo', () => {
  it('opens one sheet, not one for each place the link is', async () => {
    history.replaceState(null, '', '/android?problem=form');
    vi.stubEnv('NODE_ENV', 'development');
    try {
      const s = await androidDemo('find', true);
      render(<Screens session={s} />);
      await until(() => !!document.querySelector('h1'));
      await screen.findByRole('heading', { name: 'Report a problem' });
      expect(document.querySelectorAll('.sheet.report')).toHaveLength(1);
      expect(input('Your GitHub or Discord name (optional)').maxLength).toBe(120);
    } finally {
      vi.unstubAllEnvs();
    }
  });
});

describe('across the phone breakpoint', () => {
  it('an open sheet and what\'s typed in it live through a resize or a rotation', async () => {
    let phone = false;
    const listeners: (() => void)[] = [];
    const before = window.matchMedia;
    window.matchMedia = ((q: string) => ({ get matches() { return q.includes('760') ? phone : false; }, media: q, addEventListener: (_: string, f: () => void) => listeners.push(f), removeEventListener() {} })) as never;
    try {
      const s = await androidDemo('find', true);
      render(<Screens session={s} />);
      await until(() => !!document.querySelector('h1'));
      fireEvent.click(screen.getByRole('button', { name: 'Report a problem' }));
      await screen.findByRole('heading', { name: 'Report a problem' });
      type('What happened', 'It stopped at Connect.');
      phone = true;
      act(() => { for (const f of listeners) f(); });
      expect(screen.getByRole('heading', { name: 'Report a problem' })).toBeTruthy();
      expect((byLabel('What happened') as HTMLTextAreaElement).value).toBe('It stopped at Connect.');
    } finally {
      window.matchMedia = before;
    }
  });
});

describe('the device report', () => {
  it('has the optional contact too, and sends it', async () => {
    const { t, sent } = fake();
    render(<ReportButton prefill={{ model: 'Teclast P20HD', android: '10 (API 29)', flow: 'usb', step: 'done' }} transport={t} />);
    fireEvent.click(screen.getByText('Tell us how it goes'));
    await screen.findByText('Tell us how it went');
    type('Stock or custom Android?', 'stock');
    type('What worked', 'All of it.');
    type('What didn\'t work', 'Nothing so far.');
    type('Your GitHub or Discord name (optional)', 'octocat on GitHub');
    fireEvent.click(screen.getByText('Preview'));
    await screen.findByText('This goes on GitHub, in public');
    expect(document.querySelector('.report-preview pre')!.textContent).toContain('They left the following contact info on Kiln:\n\n```\noctocat on GitHub\n```');
    fireEvent.click(screen.getByText('Send report'));
    await screen.findByText('Thanks, it\'s on GitHub');
    expect(sent[0]!.kind).toBeUndefined();
    expect(sent[0]!.fields).toMatchObject({ contact: 'octocat on GitHub' });
  });
});

describe('diagnostics and the complete report', () => {
  it('freezes the available summary on open, then removes it everywhere on opt-out', async () => {
    const { t, sent } = fake();
    const props = { where: () => 'Android · Install', browser: () => '', transport: t };
    const { rerender } = render(<ReportProblem {...props} diagnostic="apkCopy" />);
    fireEvent.click(screen.getByText('Report a problem'));
    await screen.findByText('Preview');
    type('What happened', 'It stopped.');
    const checkbox = screen.getByRole('checkbox') as HTMLInputElement;
    expect(checkbox.checked).toBe(false);
    fireEvent.click(checkbox);
    rerender(<ReportProblem {...props} diagnostic="done" />);
    fireEvent.click(screen.getByText('Preview'));
    expect(document.querySelector('.report-preview')?.textContent).toContain('copying the app');
    fireEvent.click(screen.getByText('Edit report'));
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(screen.getByText('Preview'));
    expect(document.querySelector('.report-preview')?.textContent).not.toContain('Diagnostic summary');
    expect(screen.getByText('Open it on GitHub instead').getAttribute('href')).not.toContain('Diagnostic');
    fireEvent.click(screen.getByText('Send report'));
    await screen.findByText("Thanks, it's on GitHub");
    expect(sent[0]?.fields).not.toHaveProperty('diagnostic');
  });

  it('copies the full scrubbed preview after a failed send, including text beyond the GitHub URL', async () => {
    const writeText = vi.fn(async () => {});
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } });
    const { t } = fake();
    t.send = vi.fn(async () => { throw new Error('offline'); });
    render(<ReportProblem where={() => 'Download'} browser={() => ''} transport={t} diagnostic="download" />);
    fireEvent.click(screen.getByText('Report a problem'));
    await screen.findByText('Preview');
    type('What happened', '192.0.2.10 ' + '漢'.repeat(3900) + ' THE END');
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(screen.getByText('Preview'));
    const body = document.querySelector('.report-preview pre')?.textContent;
    expect(body).toContain('(removed)');
    expect(body).toContain('THE END');
    expect(body).toContain('Diagnostic summary');
    expect(screen.getByText('Open it on GitHub instead').getAttribute('href')).not.toContain('THE+END');
    fireEvent.click(screen.getByText('Copy report'));
    await screen.findByText('Copied');
    expect(t.send).not.toHaveBeenCalled();
    fireEvent.click(screen.getByText('Send report'));
    await screen.findByText("Kiln couldn't send it");
    fireEvent.click(screen.getByText('Copy report'));
    await screen.findByText('Copied');
    expect(writeText).toHaveBeenCalledTimes(2);
    for (const args of writeText.mock.calls) expect(args).toEqual([`Kiln: Download\n\n${body}`]);
    expect(t.send).toHaveBeenCalledWith(expect.objectContaining({ diagnostic: 'download' }), 't0', '', 'problem');
  });
});
