// @vitest-environment jsdom
// The receipt asks Gather for news every 20 s. A click while such a poll is still on its way must not get lost.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ReceiptPanel } from '../src/report/Receipt';
import { follow, remember, tickets, type Receipt, type Ticket } from '../src/report/handoff';

const created = Date.parse('2026-12-29T12:00:00Z');
const ticket: Ticket = { id: 'a'.repeat(32), key: 'b'.repeat(64), frame: 'aqara-s1-plus', expires: created + 24 * 3600_000 };
const ask = '11111111-2222-3333-4444-555555555555';
const receipt = {
  id: ticket.id, frame: ticket.frame, title: 'Report', body: 'Body', created, expires: ticket.expires, items: [],
  request: { id: ask, kind: 'checksum' },
} as unknown as Receipt;

/** What the receipt asked about the report itself. Whether Gather sends emails is a question of its own. */
const asked = () => vi.mocked(fetch).mock.calls.filter(([url]) => !String(url).endsWith('/offers'));

beforeEach(() => {
  vi.useFakeTimers({ now: created });
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', hash: '' });
});
afterEach(() => { cleanup(); localStorage.clear(); vi.unstubAllGlobals(); vi.useRealTimers(); });

it('sends the answer clicked while a background refresh is still waiting', async () => {
  const posts: unknown[] = [];
  vi.stubGlobal('fetch', vi.fn((_url: string, init: RequestInit) => {
    if (init.method === 'GET') {
      return new Promise((_, reject) => { init.signal?.addEventListener('abort', () => { reject(new DOMException('aborted', 'AbortError')); }); });
    }
    posts.push(JSON.parse(String(init.body)));
    return Promise.resolve(Response.json({ ...receipt, request: undefined }));
  }));
  render(<ReceiptPanel ticket={ticket} initial={receipt} />);
  await act(async () => { await vi.advanceTimersByTimeAsync(20_000); });
  expect(asked()).toHaveLength(1);
  await act(async () => {
    fireEvent.click(screen.getByRole('button', { name: /don.t share|decline|no thanks|not now/i }));
    await vi.advanceTimersByTimeAsync(0);
  });
  expect(posts).toEqual([{ op: 'decline', request: ask }]);
});

it.each(['fails', 'answers late'])('a replaced refresh that %s leaves the click that took its place alone', async (how) => {
  let endPoll!: () => void;
  let endPost!: () => void;
  const calls: string[] = [];
  vi.stubGlobal('fetch', vi.fn((url: string, init: RequestInit) => {
    if (url.endsWith('/offers')) return Promise.resolve(new Response(null, { status: 404 }));
    calls.push(init.method ?? 'GET');
    return new Promise((resolve, reject) => {
      if (init.method === 'POST') endPost = () => { resolve(Response.json({ ...receipt, title: 'Answered', request: undefined })); };
      else endPoll = () => { if (how === 'fails') reject(new DOMException('aborted', 'AbortError')); else resolve(Response.json({ ...receipt, title: 'Old news' })); };
    });
  }));
  render(<ReceiptPanel ticket={ticket} initial={receipt} />);
  const refresh = () => screen.getByRole<HTMLButtonElement>('button', { name: /check for replies/i });
  await act(async () => { await vi.advanceTimersByTimeAsync(20_000); });
  await act(async () => { fireEvent.click(screen.getByRole('button', { name: /decline/i })); await vi.advanceTimersByTimeAsync(0); });
  expect(calls).toEqual(['GET', 'POST']);

  await act(async () => { endPoll(); await vi.advanceTimersByTimeAsync(0); });
  expect(refresh().disabled).toBe(true); // still busy with the click
  expect(screen.queryByText('Old news')).toBeNull();
  // still running: the next refresh waits its turn
  await act(async () => { await vi.advanceTimersByTimeAsync(20_000); });
  expect(calls).toEqual(['GET', 'POST']);

  await act(async () => { endPost(); await vi.advanceTimersByTimeAsync(0); });
  expect(refresh().disabled).toBe(false);
  expect(screen.getAllByText('Answered').length).toBeGreaterThan(0);
});

const day = 24 * 3600_000;
const answers = (end: number) => vi.fn(async () => Response.json({ ...receipt, expires: end, request: undefined }));

it('a report that lives a week stays in this browser as long as a reply can keep it', async () => {
  const week = created + 7 * day, longer = created + 9 * day;
  const saved = follow(ticket, { created, expires: week });
  remember(saved);
  vi.stubGlobal('fetch', answers(longer));
  render(<ReceiptPanel ticket={saved} initial={{ ...receipt, expires: week }} />);
  expect(screen.getByText(/A late message from us can keep them longer/)).toBeTruthy(); // not "follow-ups don't extend the deadline"
  await act(async () => { await vi.advanceTimersByTimeAsync(20_000); });
  expect(tickets()[0]?.expires).toBe(longer);
  cleanup();
  // The computer was off when the reply moved the end past the one it knew.
  remember(saved);
  vi.setSystemTime(week + day);
  expect(tickets()).toHaveLength(1);
  vi.setSystemTime(created + 14 * day);
  expect(tickets()).toHaveLength(0);
});

it('a report that lives a day ends with it, as before', () => {
  remember(follow(ticket, receipt));
  expect(tickets()[0]).toEqual(ticket);
  render(<ReceiptPanel ticket={ticket} initial={receipt} />);
  expect(screen.getByText(/don.t extend the deadline/)).toBeTruthy();
  vi.setSystemTime(ticket.expires);
  expect(tickets()).toHaveLength(0);
});

it.each([[1, true], [7, true], [14, true], [0.9, false], [14.1, false]])('takes a receipt that lives %s days: %s', async (days, ok) => {
  vi.stubGlobal('fetch', answers(created + days * day));
  render(<ReceiptPanel ticket={ticket} />);
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  expect(screen.queryAllByText('Report').length > 0).toBe(ok);
  expect(!!screen.queryByRole('alert')).toBe(!ok);
});
