// @vitest-environment jsdom
import { afterEach, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { logExcerpt, reviewedLog } from '../../../../tools/remote-bench/log-excerpt.mjs';
import { StoppedInstall } from '../src/report/CheckDetails';
import { previewFacts } from '../src/report/handoff';

const log = ['10:12:34 Connected', 'File /Users/example/private', 'Device serial: sample', '10:12:35 Read interrupted'];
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
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '' });
  const send = vi.fn().mockRejectedValue(new TypeError('offline'));
  const copy = vi.fn().mockResolvedValue(undefined);
  vi.stubGlobal('fetch', send);
  vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: copy } });
  render(<StoppedInstall frame="generic-android" log={log} />);
  const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }));
  const checked = () => screen.getByRole<HTMLInputElement>('checkbox', { name: /Include these lines/ }).checked;
  click('Review for Gather');
  const contact = screen.getByRole<HTMLInputElement>('textbox', { name: 'How can we reach you? (optional)' });
  expect(contact.closest('details')).toBeNull();
  expect(contact.placeholder).toMatch(/email.*GitHub.*Discord/);
  expect(contact.value).toBe('');
  expect(contact.maxLength).toBe(120);
  expect(screen.getByText(/Maintainers and their coding agents can see what you enter here/)).toBeTruthy();
  expect(screen.queryByText(/It appears with the report, in public/)).toBeNull();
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
  fireEvent.click(screen.getByRole('button', { name: /Copy report/ }));
  await vi.waitFor(() => expect(copy).toHaveBeenCalledOnce());
  expect(copy.mock.calls[0]?.[0]).not.toContain('Read interrupted');
  expect(copy.mock.calls[0]?.[0]).not.toContain('owner@example.invalid');
  click('Close');
  click('Review for Gather');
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
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '' });
  const send = vi.fn(async () => new Response(JSON.stringify({ field: 'contact' }), { status: 400 }));
  vi.stubGlobal('fetch', send);
  render(<StoppedInstall frame="generic-android" log={log} />);
  fireEvent.click(screen.getByRole('button', { name: 'Review for Gather' }));
  const contact = screen.getByRole<HTMLInputElement>('textbox', { name: 'How can we reach you? (optional)' });
  const note = screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Note' });
  const sendBtn = () => screen.getByRole<HTMLButtonElement>('button', { name: 'Send privately to Gather' });

  // Joined emoji, tab, ZWNJ, and weak direction marks stay sendable (and tab in contact previews as space).
  fireEvent.change(contact, { target: { value: 'owner\t👩‍💻\u200e' } });
  fireEvent.change(note, { target: { value: 'Step 1\t🤷‍♂️\nمی‌خواهم\u200f\u061c' } });
  expect(sendBtn().disabled).toBe(false);
  expect(screen.getByText(/owner 👩‍💻/)).toBeTruthy();

  // Refused character in note opens the section and stays visible outside <details> even if collapsed.
  fireEvent.change(note, { target: { value: 'bad\u202enote' } });
  const details = note.closest('details')!;
  expect(details.open).toBe(true);
  details.open = false;
  fireEvent(details, new Event('toggle'));
  const noteAlert = screen.getByText(/Remove any emoji or special characters from your note/);
  expect(noteAlert.closest('details')).toBeNull();
  expect(noteAlert.closest('details:not([open])')).toBeNull();
  expect(noteAlert.hidden).toBe(false);
  expect(getComputedStyle(noteAlert).display).not.toBe('none');
  expect(sendBtn().disabled).toBe(true);

  // Reopening and fixing the note clears the error without collapsing the section or stealing focus.
  details.open = true;
  fireEvent(details, new Event('toggle'));
  note.focus();
  expect(document.activeElement).toBe(note);
  fireEvent.change(note, { target: { value: 'clean note' } });
  expect(screen.queryByText(/Remove any emoji or special characters from your note/)).toBeNull();
  expect(details.open).toBe(true);
  expect(document.activeElement).toBe(note);

  // Refused character in contact names the contact field.
  fireEvent.change(contact, { target: { value: 'bad\u2066contact' } });
  expect(screen.getByText(/Remove any emoji or special characters from your contact info/)).toBeTruthy();
  expect(sendBtn().disabled).toBe(true);

  // If Gather still refuses with 400 { field }, Kiln names that field; editing it clears the error without showing a connection error.
  fireEvent.change(contact, { target: { value: 'owner@example.invalid' } });
  expect(sendBtn().disabled).toBe(false);
  fireEvent.click(sendBtn());
  await vi.waitFor(() => expect(screen.getByText(/Remove any emoji or special characters from your contact info/)).toBeTruthy());
  fireEvent.change(contact, { target: { value: 'owner-fixed@example.invalid' } });
  expect(screen.queryByText(/Remove any emoji or special characters from your contact info/)).toBeNull();
  expect(screen.queryByText(/Check your connection/)).toBeNull();

  // An older Gather worker returning a bare 400 without { field } still points at the field holding newly allowed marks or a tab.
  send.mockResolvedValueOnce(new Response('', { status: 400 }));
  fireEvent.change(note, { target: { value: 'Step 1\t🤷‍♂️' } });
  fireEvent.click(sendBtn());
  await vi.waitFor(() => expect(screen.getByText(/Remove any emoji or special characters from your note/)).toBeTruthy());
  expect(screen.queryByText(/Check your connection/)).toBeNull();
  expect(details.open).toBe(true);
  note.focus();
  fireEvent.change(note, { target: { value: 'Step 1' } });
  expect(screen.queryByText(/Remove any emoji or special characters from your note/)).toBeNull();
  expect(screen.queryByText(/Check your connection/)).toBeNull();
  expect(details.open).toBe(true);
  expect(document.activeElement).toBe(note);
});
