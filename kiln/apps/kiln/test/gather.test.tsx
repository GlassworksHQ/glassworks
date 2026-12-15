// @vitest-environment jsdom
// @vitest-environment-options {"url":"http://127.0.0.1:5174/"}
import { cleanup, fireEvent, render, screen, act, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { Bench, useBench } from '../src/report/Bench';
import { registry } from '../src/wizard/registry';
import { demoSession } from '../src/wizard/demo';
import { demoFrame } from './s1-frame';

afterEach(() => {
  cleanup();
  registry.get()?.session.close();
  registry.clear();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  vi.restoreAllMocks();
  history.replaceState(null, '', '/');
});

function Flow() {
  useBench('App', 'Your turn', undefined, { log: ['ignored'], phase: 'not shared' });
  return <Bench />;
}

class Socket {
  static OPEN = 1;
  readyState = 1;
  send = vi.fn();
  close = vi.fn();
  onopen?: () => void;
  onmessage?: (e: { data: string }) => void;
  receive(value: object) {
    act(() => {
      this.onmessage?.({ data: JSON.stringify(value) });
    });
  }
}

async function setup() {
  vi.stubEnv('NEXT_PUBLIC_KILN_BENCH', '1');
  const sockets: Socket[] = [];
  vi.stubGlobal(
    'WebSocket',
    class extends Socket {
      constructor() {
        super();
        sockets.push(this);
      }
    },
  );
  history.replaceState(null, '', '/aqara-s1-plus?demo=app#gather=' + 'a'.repeat(64));
  const session = demoSession(demoFrame, 'app');
  registry.set({ base: '/aqara-s1-plus', name: 'Aqara S1 Plus', demo: 'app', session });
  await session.route('resume');
  const shell = vi.spyOn(session.diagnosticShell!, 'run');
  render(<Flow />);
  await screen.findByText('Progress only');
  expect(location.hash).toBe('');
  expect(sockets).toHaveLength(0);
  return { sockets, shell };
}

it('shares only explicit progress after consent and ignores injected requests', async () => {
  const { sockets, shell } = await setup();
  fireEvent.click(screen.getByText('Progress only'));
  const socket = sockets[0]!;
  act(() => socket.onopen?.());
  expect(JSON.parse(socket.send.mock.calls[0]![0])).toEqual({
    op: 'progress',
    frame: 'aqara-s1-plus',
    demo: true,
    support: false,
    step: 'App',
    state: 'Your turn',
    busy: false,
    adb: false,
  });
  socket.receive({ pending: { id: 'trial', check: 'startup' } });
  expect(screen.queryByText('Approve and run once')).toBeNull();
  expect(shell).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('Stop sharing'));
  expect(socket.close).toHaveBeenCalled();
});

it('runs the fixed simulator read only once after both approval and server claim', async () => {
  const { sockets, shell } = await setup();
  fireEvent.click(screen.getByText('Share and review requests'));
  const socket = sockets[0]!;
  act(() => socket.onopen?.());
  const pending = { id: 'trial', check: 'startup' };
  socket.receive({ pending });
  socket.receive({ run: 'trial' });
  expect(shell).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('Approve and run once'));
  expect(shell).not.toHaveBeenCalled();
  socket.receive({ pending: { ...pending, running: true } });
  socket.receive({ run: 'trial' });
  socket.receive({ run: 'trial' });
  await waitFor(() =>
    expect(socket.send).toHaveBeenCalledWith(JSON.stringify({ op: 'result', id: 'trial', started: true })),
  );
  expect(shell).toHaveBeenCalledOnce();
  expect(shell.mock.calls[0]?.[0]).toBe('getprop sys.boot_completed');
});
