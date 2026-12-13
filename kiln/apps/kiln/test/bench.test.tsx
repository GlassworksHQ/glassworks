// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { Bench, safeLines, useBench } from '../src/report/Bench';

afterEach(() => {
  cleanup();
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
