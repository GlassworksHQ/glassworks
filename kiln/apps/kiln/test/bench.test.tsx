// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { Bench } from '../src/report/Bench';
import { safeLines, useBench } from '../src/report/progress';

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  sessionStorage.clear();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  history.replaceState(null, '', '/');
});

it('forwards only complete, recognized technical messages', () => {
  const lines = ['12:00:00 boot read twice, hashes match', 'boot flashed and verified'];
  expect(safeLines([...lines, 'boot flashed and verified more text', 'raw exception', 'USB: private', 'token=private'])).toEqual(lines);
});

function Flow({ phase }: { phase: string }) {
  useBench('Install', 'In progress', 'backup', { phase, fraction: 0.25, log: ['private', 'boot saved, 32 MiB'] });
  return <Bench />;
}

it('requires consent and a private fragment, then stops sharing without leaving the wizard', async () => {
  vi.stubEnv('NEXT_PUBLIC_KILN_BENCH', '1');
  const send = vi.fn(async (_url: string, _request: RequestInit) => new Response('{}'));
  vi.stubGlobal('fetch', send);
  history.replaceState(null, '', '/example?demo=run#bench=' + 'a'.repeat(64));
  const view = render(<Flow phase="backup" />);
  expect(location.hash).toBe('');
  expect(send).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('Share progress'));
  await screen.findByText('Stop sharing');
  expect(send.mock.calls[0]?.[0]).toBe('/__bench');
  const body = String(send.mock.calls[0]?.[1].body);
  expect(JSON.parse(body)).toMatchObject({ frame: 'example', demo: true, step: 'Install', phase: 'backup', percent: 25 });
  expect(body).not.toContain('private');
  view.rerender(<Flow phase="verify" />);
  await waitFor(() => expect(send).toHaveBeenCalledTimes(2));
  fireEvent.click(screen.getByText('Stop sharing'));
  expect(send.mock.calls[2]?.[1].body).toBe('{"stop":true}');
  view.rerender(<Flow phase="done" />);
  expect(location.pathname).toBe('/example');
  expect(send).toHaveBeenCalledTimes(3);
});

it('does nothing in an ordinary Kiln tab', () => {
  vi.stubEnv('NEXT_PUBLIC_KILN_BENCH', '1');
  const send = vi.fn();
  vi.stubGlobal('fetch', send);
  const { container } = render(<Flow phase="backup" />);
  expect(container.childNodes).toHaveLength(0);
  expect(send).not.toHaveBeenCalled();
});

it('keeps consent on a reload, requires consent for a new invite and forgets it on decline', async () => {
  vi.stubEnv('NEXT_PUBLIC_KILN_BENCH', '1');
  const send = vi.fn(async () => new Response('{}'));
  vi.stubGlobal('fetch', send);
  history.replaceState(null, '', '/example#bench=' + 'a'.repeat(64));
  const first = render(<Flow phase="backup" />);
  fireEvent.click(screen.getByText('Share progress'));
  await screen.findByText('Sharing Kiln progress with Remote Bench');
  first.unmount();
  const second = render(<Flow phase="verify" />);
  await screen.findByText('Sharing Kiln progress with Remote Bench');
  second.unmount();
  history.replaceState(null, '', '/example#bench=' + 'b'.repeat(64));
  const third = render(<Flow phase="backup" />);
  fireEvent.click(screen.getByText('No thanks'));
  third.unmount();
  const calls = send.mock.calls.length;
  const last = render(<Flow phase="done" />);
  expect(last.container.childNodes).toHaveLength(0);
  expect(send).toHaveBeenCalledTimes(calls);
});

it('retries failed USB event delivery and does not repeat delivered lines on heartbeat', async () => {
  vi.stubEnv('NEXT_PUBLIC_KILN_BENCH', '1');
  vi.useFakeTimers();
  const events = new EventTarget();
  vi.stubGlobal('navigator', { usb: events });
  const batches: string[][] = [];
  vi.stubGlobal('fetch', async (_url: string, init: RequestInit) => {
    batches.push(JSON.parse(String(init.body)).lines);
    return new Response('{}', {status: batches.length === 2 ? 503 : 200});
  });
  history.replaceState(null, '', '/example#bench=' + 'a'.repeat(64));
  render(<Flow phase="backup" />);
  await act(async () => { fireEvent.click(screen.getByText('Share progress')); });
  events.dispatchEvent(new Event('disconnect'));
  await act(async () => { await vi.advanceTimersByTimeAsync(180); });
  await act(async () => { await vi.advanceTimersByTimeAsync(8000); });
  expect(batches[0]).toContain('boot saved, 32 MiB');
  expect(batches.slice(1)).toEqual([['USB device detached'], ['USB device detached'], []]);
  fireEvent.click(screen.getByText('Stop sharing'));
  expect(sessionStorage.getItem('kiln:bench-sharing')).toBeNull();
});

it('a support invite still lets the owner share progress only, without polling requests', async () => {
  vi.stubEnv('NEXT_PUBLIC_KILN_BENCH', '1');
  const send = vi.fn(async (_url: string) => new Response('{}'));
  vi.stubGlobal('fetch', send);
  history.replaceState(null, '', '/example#bench=' + 'a'.repeat(64) + '&requests=' + 'b'.repeat(64));
  render(<Flow phase="backup" />);
  expect(send).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('Progress only'));
  await screen.findByText('Sharing Kiln progress with Remote Bench');
  expect(send.mock.calls.map(([url]) => url)).toEqual(['/__bench']);
  expect(sessionStorage.getItem('kiln:bench-sharing')).not.toContain('requests');
  expect(screen.queryByText('Review request')).toBeNull();
});
