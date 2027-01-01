// @vitest-environment jsdom
// The receipt asks Gather for news every 20 s. A click while such a poll is still on its way must not get lost.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import Reports from '../src/app/reports/page';
import { ReceiptPanel } from '../src/report/Receipt';
import { dropped, follow, kept, remember, tickets, type Receipt, type Ticket } from '../src/report/handoff';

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
afterEach(() => { cleanup(); localStorage.clear(); kept.clear(); dropped.clear(); vi.unstubAllGlobals(); vi.useRealTimers(); });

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
  expect(screen.getByText(/A message from us can keep them longer/)).toBeTruthy(); // not "follow-ups don't extend the deadline"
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

it('a report that lives a month without activity stays in this browser long after, as it may have been used elsewhere', async () => {
  const month = 30 * day, moved = created + month + 3600_000;
  const saved = follow(ticket, { created, expires: created + month });
  remember(saved);
  vi.stubGlobal('fetch', answers(moved));
  render(<ReceiptPanel ticket={saved} initial={{ ...receipt, expires: created + month }} />);
  // A browser runs a timer that is too long at once, and that would forget the report.
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  expect(screen.getByText(/after a month without activity/)).toBeTruthy();
  await act(async () => { await vi.advanceTimersByTimeAsync(20_000); });
  expect(tickets()[0]?.expires).toBe(moved);
  cleanup();
  // In the third week, and after answers by email that this browser never saw.
  for (const days of [20, 40, 100, 200]) {
    vi.setSystemTime(created + days * day);
    expect(tickets(), String(days)).toHaveLength(1);
  }
  vi.setSystemTime(created + 220 * day);
  expect(tickets()).toHaveLength(0);
});

it('the list forgets what is gone, and keeps what was used elsewhere', async () => {
  const month = 30 * day;
  const other: Ticket = { ...ticket, id: 'c'.repeat(32), key: 'd'.repeat(64) }, young: Ticket = { ...ticket, id: 'e'.repeat(32), key: 'f'.repeat(64) };
  for (const t of [ticket, other]) remember(follow(t, { created, expires: created + month }));
  remember(follow(young, { created, expires: created + 2 * month }));
  vi.setSystemTime(created + 40 * day);
  vi.stubGlobal('fetch', vi.fn(async (_url: string, init: RequestInit) =>
    new Headers(init.headers).get('authorization') === 'bearer ' + ticket.key ? new Response(null, { status: 410 }) : Response.json({ ...receipt, id: other.id, expires: created + 50 * day, request: undefined })));
  render(<Reports />);
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  expect(tickets().map((t) => t.id)).toEqual([young.id, other.id]);
  expect(asked()).toHaveLength(2); // the one that can't be over isn't asked for
  expect(document.querySelectorAll('a[href^="#"]')).toHaveLength(2);
});

it('a shared computer can forget a receipt, and all of them', async () => {
  for (const id of ['a', 'c']) remember(follow({ ...ticket, id: id.repeat(32) }, { created, expires: created + 30 * day }));
  const fetched = answers(created + 30 * day);
  vi.stubGlobal('fetch', fetched);
  render(<ReceiptPanel ticket={tickets().find((t) => t.id === ticket.id)!} initial={{ ...receipt, expires: created + 30 * day, request: undefined }} />);
  const press = (name: string) => { fireEvent.click(screen.getByRole('button', { name })); };
  press('Forget on this computer');
  // However long this one lives: some have a day, some a week or two.
  expect(screen.getByText(/can’t delete it yourself anymore\. We keep it until it expires\.$/)).toBeTruthy();
  press('Keep report');
  expect(tickets()).toHaveLength(2);
  press('Forget on this computer');
  press('Forget on this computer');
  expect(screen.getByText('Forgotten on this computer.')).toBeTruthy();
  expect(tickets().map((t) => t.id)).toEqual(['c'.repeat(32)]);
  expect(vi.mocked(fetch).mock.calls.filter(([, init]) => init?.method === 'POST')).toEqual([]); // the report itself stays
  cleanup();
  render(<Reports />);
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  press('Forget all on this computer');
  press('Forget all on this computer');
  expect(tickets()).toEqual([]);
  expect(screen.getByText('There are no active reports in this browser.')).toBeTruthy();
});

it('one that never got an answer is still there to be asked about after a reply moved its end', async () => {
  const moved = created + 50 * day;
  remember({ ...ticket, expires: created + 30 * day, unsure: true });
  vi.setSystemTime(created + 31 * day);
  vi.stubGlobal('fetch', answers(moved));
  render(<Reports />);
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  expect(tickets()).toMatchObject([{ id: ticket.id, expires: moved }]);
  expect(tickets()[0]).not.toHaveProperty('unsure');
  // Without any answer it isn't kept forever.
  remember({ ...ticket, expires: created + 30 * day, unsure: true });
  vi.setSystemTime(created + 211 * day);
  expect(tickets()).toEqual([]);
});

it('what was forgotten while the list asks about it stays forgotten', async () => {
  remember({ ...ticket, expires: created + 30 * day, unsure: true });
  let say!: () => void;
  vi.stubGlobal('fetch', vi.fn(() => new Promise((resolve) => { say = () => { resolve(Response.json({ ...receipt, expires: created + 30 * day, request: undefined })); }; })));
  render(<Reports />);
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  for (let n = 0; n < 2; n++) fireEvent.click(screen.getByRole('button', { name: 'Forget all on this computer' }));
  await act(async () => { say(); await vi.advanceTimersByTimeAsync(0); });
  expect(tickets()).toEqual([]);
  expect(localStorage).toHaveLength(0);
  expect(screen.getByText('There are no active reports in this browser.')).toBeTruthy();
});

it('a receipt that another tab forgot goes from this one, and no news brings it back', async () => {
  const saved = follow(ticket, { created, expires: created + 30 * day });
  remember(saved);
  vi.stubGlobal('fetch', answers(created + 31 * day));
  render(<ReceiptPanel ticket={saved} initial={{ ...receipt, expires: created + 30 * day, request: undefined }} />);
  localStorage.clear();
  act(() => { window.dispatchEvent(new Event('storage')); });
  expect(screen.getByText('Forgotten on this computer.')).toBeTruthy();
  await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
  expect(asked()).toEqual([]);
  expect(tickets()).toEqual([]);
});

it('the list asks about one that never got an answer, and forgets it if it never arrived', async () => {
  remember({ ...ticket, expires: created + 30 * day, unsure: true });
  vi.stubGlobal('fetch', vi.fn(async () => new Response(null, { status: 410 })));
  render(<Reports />);
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  expect(tickets()).toEqual([]);
});

it.each([[1, true], [7, true], [14, true], [30, true], [90, true], [0.9, false]])('takes a receipt that lives %s days: %s', async (days, ok) => {
  vi.stubGlobal('fetch', answers(created + days * day));
  render(<ReceiptPanel ticket={ticket} />);
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  expect(screen.queryAllByText('Report').length > 0).toBe(ok);
  expect(!!screen.queryByRole('alert')).toBe(!ok);
});
