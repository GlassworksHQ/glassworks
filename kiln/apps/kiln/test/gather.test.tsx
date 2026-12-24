// @vitest-environment jsdom
// @vitest-environment-options {"url":"http://127.0.0.1:5174/"}
import { cleanup, fireEvent, render, screen, act, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { GatherInvite } from '../src/report/GatherInvite';
import { useBench } from '../src/report/progress';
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
  return <GatherInvite />;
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
  await screen.findByText('Share progress');
  expect(location.hash).toBe('');
  expect(sockets).toHaveLength(0);
  return { sockets, shell };
}
const opened = async (sockets: Socket[]) => {
  await waitFor(() => expect(sockets).toHaveLength(1));
  act(() => sockets[0]!.onopen?.());
  return sockets[0]!;
};

it('shares only explicit progress after consent and ignores injected requests', async () => {
  const { sockets, shell } = await setup();
  fireEvent.click(screen.getByText('Share progress'));
  const socket = await opened(sockets);
  // the step is this test's own words, not Kiln's, so it isn't sent
  expect(JSON.parse(socket.send.mock.calls[0]![0])).toEqual({ op: 'share', frame: 'aqara-s1-plus', step: 'Device', state: 'Your turn' });
  socket.receive({ pending: { id: 'trial', check: 'startup' } });
  socket.receive({ run: 'trial' });
  expect(screen.queryByText('Approve and run')).toBeNull();
  expect(shell).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('Stop sharing'));
  expect(socket.send).toHaveBeenLastCalledWith('{"op":"stop"}');
  expect(socket.close).toHaveBeenCalled();
});

it('runs the fixed simulator read only once after both approval and server claim', async () => {
  const { sockets, shell } = await setup();
  fireEvent.click(screen.getByText('Share and review requests'));
  await screen.findByText('Connecting to Gather…');
  const socket = await opened(sockets);
  const pending = { id: 'trial', check: 'startup' };
  socket.receive({ pending });
  socket.receive({ run: 'trial' });
  expect(shell).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('Approve and run'));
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
