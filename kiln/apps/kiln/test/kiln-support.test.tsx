// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import KilnSupport from '../src/report/KilnSupport';
import { registry, type Entry } from '../src/wizard/registry';
import { initial } from '../src/wizard/state';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  history.replaceState(null, '', '/');
});

async function setup({ busy = false, refuse = false, command = 'getprop sys.boot_completed' } = {}) {
  history.replaceState(null, '', '/example?demo=app');
  const shell = { run: vi.fn(async () => ({ out: '1\n', code: 0 })), close: vi.fn() };
  const state = { ...initial(), busy: busy ? 'install' : undefined };
  vi.spyOn(registry, 'get').mockReturnValue({
    base: '/example',
    demo: 'app',
    session: { simulated: true, diagnosticShell: shell, store: { get: () => state } },
  } as unknown as Entry);
  Object.assign(HTMLDialogElement.prototype, {
    showModal(this: HTMLDialogElement) {
      this.open = true;
    },
    close(this: HTMLDialogElement) {
      this.open = false;
    },
  });
  const request = {
    id: 'step',
    kind: 'command',
    transport: 'adb',
    commands: [command],
    title: 'Check startup',
    impact: 'read-only',
    explanation: 'See whether Android started.',
    timeoutMs: 5000,
  };
  const messages: { op: string; decision?: string; output?: string; busy?: boolean }[] = [];
  vi.stubGlobal('fetch', async (_url: string, init: RequestInit) => {
    const body = JSON.parse(String(init.body));
    messages.push(body);
    if (body.op === 'poll') return Response.json({ request });
    if (body.decision === 'running' && refuse) return new Response('{}', { status: 409 });
    return Response.json({});
  });
  render(<KilnSupport credential={crypto.randomUUID()} lines={[]} />);
  fireEvent.click(await screen.findByText('Review request'));
  return { shell, messages, state, approve: screen.getByText('Approve and run') as HTMLButtonElement };
}

it('requires an explicit click and a confirmed claim, streams output and leaves the wizard shell open', async () => {
  const { shell, messages, approve } = await setup();
  expect(shell.run).not.toHaveBeenCalled();
  fireEvent.click(approve);
  await screen.findByText('Result shared');
  expect(shell.run).toHaveBeenCalledOnce();
  expect(shell.close).not.toHaveBeenCalled();
  expect(messages.filter(m => m.op === 'decision').map(m => m.decision)).toEqual(['running', 'completed']);
  expect(messages.find(m => m.op === 'progress')?.output).toContain('[exit 0]');
});

it('queues a diagnostic while the wizard is using USB', async () => {
  const { shell, messages, approve } = await setup({ busy: true });
  expect(approve.disabled).toBe(true);
  expect(messages[0]?.busy).toBe(true);
  fireEvent.click(screen.getByText('Decline'));
  await screen.findByText('Request declined');
  expect(shell.run).not.toHaveBeenCalled();
});

it.each(['claim', 'busy', 'command'])('rechecks %s before sending anything to Android', async why => {
  const { shell, state, approve } = await setup({ refuse: why === 'claim', command: why === 'command' ? 'uptime; reboot' : undefined });
  if (why === 'busy') state.busy = 'install';
  fireEvent.click(approve);
  await waitFor(() => expect(screen.getByText(/Could not confirm/)).toBeTruthy());
  expect(shell.run).not.toHaveBeenCalled();
});
