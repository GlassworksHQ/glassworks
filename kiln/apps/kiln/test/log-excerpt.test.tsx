// @vitest-environment jsdom
import { afterEach, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { logExcerpt, reviewedLog } from '../../../../tools/remote-bench/log-excerpt.mjs';
import { StoppedInstall } from '../src/report/CheckDetails';
import { previewFacts } from '../src/report/handoff';
import { drafts } from '../src/report/ReportForm';
import { ReportProblem } from '../src/report/ReportButtons';

const log = ['10:12:34 Connected', 'File /Users/example/private', 'Device serial: sample', '10:12:35 Read interrupted'];
const page = <><StoppedInstall frame="generic-android" log={log} /><ReportProblem where={() => ''} browser={() => ''} /></>;
globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
afterEach(() => { drafts.clear(); });
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  localStorage.clear();
});
it('limits recent lines, drops private-looking entries in full, strips timestamps and leaves the original alone', () => {
  const snapshot = [...log];
  expect(logExcerpt(log)).toEqual(['Connected', 'Read interrupted']);
  expect(log).toEqual(snapshot);
  const recent = logExcerpt(Array.from({ length: 42 }, (_, i) => 'Step ' + i));
  expect(recent).toHaveLength(12);
  expect(recent[0]).toBe('Step 30');
  expect(recent.at(-1)).toBe('Step 41');
  for (const raw of [
    'mail@example.invalid',
    'token=fictional',
    'key value',
    'session\nmore',
    'network 192.0.2.1',
    'a'.repeat(4096),
  ])
    expect(logExcerpt([raw])).toEqual([]);
  const text = logExcerpt(Array(12).fill('読取 '.repeat(40))).join('\n');
  expect(new TextEncoder().encode(text).length).toBeLessThanOrEqual(1600);
  expect(reviewedLog({ text, reviewed: true })).toBe(true);
});

it('has no automatic excerpt and refuses a private-looking input even with a caller-provided opt-in', () => {
  const facts = (excerpt?: string) =>
    previewFacts('aqara-s1-plus', { check: 'installStopped' }, undefined, undefined, '', '', excerpt);
  expect(facts()?.facts).not.toHaveProperty('excerpt');
  expect(facts('Read interrupted')?.facts.excerpt).toEqual({ reviewed: true, text: 'Read interrupted' });
  expect(facts('private: user@example.invalid')).toBeUndefined();
});

it('review is local, opt-in clears on removal or close and the public copy excludes the excerpt', async () => {
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', pathname: '/android' });
  const send = vi.fn().mockRejectedValue(new TypeError('offline'));
  const copy = vi.fn().mockResolvedValue(undefined);
  vi.stubGlobal('fetch', send);
  vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: copy } });
  render(page);
  const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }));
  const checked = () => screen.getByRole<HTMLInputElement>('checkbox', { name: /Include these lines/ }).checked;
  click('Report a problem');
  const contact = screen.getByRole<HTMLInputElement>('textbox', { name: 'How can we reach you? (optional)' });
  expect(contact.placeholder).toMatch(/^Email.*GitHub.*Discord/);
  expect(contact.value).toBe('');
  expect(contact.maxLength).toBe(120);
  expect(screen.getByText(/Leave it blank to check for replies on your receipt/)).toBeTruthy();
  fireEvent.change(contact, { target: { value: 'owner@example.invalid' } });
  expect(screen.queryByText('Read interrupted')).toBeNull();
  click('Review log excerpt');
  expect(checked()).toBe(false);
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.queryByText(/Users|Device serial/)).toBeNull();
  fireEvent.click(screen.getByRole('checkbox'));
  expect(checked()).toBe(true);
  click('Remove line 1');
  expect(checked()).toBe(false);
  expect(dialog.queryByText('Connected')).toBeNull();
  fireEvent.click(screen.getByRole('checkbox'));
  click('Preview');
  expect(dialog.getByText('Read interrupted')).toBeTruthy();
  click('Copy report');
  await vi.waitFor(() => expect(copy).toHaveBeenCalledOnce());
  expect(copy.mock.calls[0]?.[0]).not.toContain('Read interrupted');
  expect(copy.mock.calls[0]?.[0]).not.toContain('owner@example.invalid');
  click('Edit report');
  click('Not now');
  click('Report a problem');
  expect(screen.getByRole<HTMLInputElement>('textbox', { name: 'How can we reach you? (optional)' }).value).toBe('');
  click('Review log excerpt');
  expect(checked()).toBe(false);
  click('Discard excerpt');
  expect(screen.queryByText('Read interrupted')).toBeNull();
  // Only the question what Gather offers, which says nothing about the person or the report.
  for (const [url, init] of send.mock.calls as [string, RequestInit][])
    expect([url, init.method, init.body]).toEqual(['https://gather.glassworks.dev/kiln-reports/offers', 'GET', undefined]);
});

it('accepts ordinary writing characters and names the offending field when a character is still refused', async () => {
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', pathname: '/android' });
  const send = vi.fn(async () => new Response(JSON.stringify({ field: 'contact' }), { status: 400 }));
  vi.stubGlobal('fetch', send);
  render(page);
  const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }));
  click('Report a problem');
  const deliver = async () => { await vi.waitFor(() => expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Send private report' }).disabled).toBe(false)); click('Send private report'); };
  const contact = () => screen.getByRole<HTMLInputElement>('textbox', { name: 'How can we reach you? (optional)' });
  const note = () => document.querySelector<HTMLTextAreaElement>('.report-form textarea')!;
  const type = (field: HTMLElement, value: string) => fireEvent.change(field, { target: { value } });
  const badNote = () => screen.queryByText(/Remove any emoji or special characters from your note/);
  const badContact = () => screen.queryByText(/Remove any emoji or special characters from your contact info/);

  // Joined emoji, tab, ZWNJ, and weak direction marks stay sendable (and tab in contact previews as space).
  type(contact(), 'owner\t👩‍💻\u200e');
  type(note(), 'Step 1\t🤷‍♂️\nمی‌خواهم\u200f\u061c');
  click('Preview');
  expect(screen.getByText(/owner 👩‍💻/)).toBeTruthy();
  click('Edit report');

  // A refused character is named at its field, and holds the preview until it's gone.
  type(note(), 'bad\u202enote');
  expect(badNote()).toBeTruthy();
  click('Preview');
  expect(screen.queryByRole('button', { name: 'Send private report' })).toBeNull();
  type(note(), 'clean note');
  expect(badNote()).toBeNull();
  type(contact(), 'bad\u2066contact');
  expect(badContact()).toBeTruthy();

  // If Gather still refuses with 400 { field }, Kiln goes back to that field; editing it clears the error.
  type(contact(), 'owner@example.invalid');
  click('Preview');
  await deliver();
  await vi.waitFor(() => expect(badContact()).toBeTruthy());
  type(contact(), 'owner-fixed@example.invalid');
  expect(badContact()).toBeNull();

  // An older Gather worker returning a bare 400 without { field } still points at the field holding newly allowed marks or a tab.
  send.mockResolvedValueOnce(new Response('', { status: 400 }));
  type(note(), 'Step 1\t🤷‍♂️');
  click('Preview');
  await deliver();
  await vi.waitFor(() => expect(badNote()).toBeTruthy());
  type(note(), 'Step 1');
  expect(badNote()).toBeNull();
  expect(screen.queryByText(/Check your connection/)).toBeNull();
});
