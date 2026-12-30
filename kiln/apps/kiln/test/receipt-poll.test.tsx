// @vitest-environment jsdom
// The receipt asks Gather for news every 20 s. A click while such a poll is still on its way must not get lost.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ReceiptPanel } from '../src/report/Receipt';
import type { Receipt, Ticket } from '../src/report/handoff';

const created = Date.parse('2026-12-29T12:00:00Z');
const ticket: Ticket = { id: 'a'.repeat(32), key: 'b'.repeat(64), frame: 'aqara-s1-plus', expires: created + 24 * 3600_000 };
const ask = '11111111-2222-3333-4444-555555555555';
const receipt = {
  id: ticket.id, frame: ticket.frame, title: 'Report', body: 'Body', created, expires: ticket.expires, items: [],
  request: { id: ask, kind: 'checksum' },
} as unknown as Receipt;

beforeEach(() => {
  vi.useFakeTimers({ now: created });
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', hash: '' });
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); vi.useRealTimers(); });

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
  expect(fetch).toHaveBeenCalledOnce();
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
  vi.stubGlobal('fetch', vi.fn((_url: string, init: RequestInit) => {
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
