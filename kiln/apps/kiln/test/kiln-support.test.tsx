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

async function setup({ attachment = '', busy = false, refuse = false, command = 'getprop sys.boot_completed' } = {}) {
  history.replaceState(null, '', '/example?demo=app');
  const shell = { pull: vi.fn(async () => new Uint8Array([1, 2, 3])), run: vi.fn(async () => ({ out: '1\n', code: 0 })), close: vi.fn() };
  const image = { part: 'boot', size: 3, read: vi.fn(async () => new Uint8Array([1, 2, 3])) };
  const state = { ...initial(), busy: busy ? 'install' : undefined };
  vi.spyOn(registry, 'get').mockReturnValue({
    base: '/example',
    demo: 'app',
    session: { simulated: true, diagnosticShell: shell, diagnosticImages: [image], store: { get: () => state } },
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
    kind: attachment ? 'action' : 'command',
    attachment,
    part: attachment === 'image' ? 'boot' : undefined,
    path: attachment === 'pull' ? '/data/local/tmp/example.apk' : undefined,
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
  const label = attachment ? (attachment === 'screenshot' ? 'Share screenshot' : 'Share file') : 'Approve and run';
  return { shell, image, messages, state, approve: screen.getByText(label) as HTMLButtonElement };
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

it('keeps the screen preview local when declined', async () => {
  const { shell, messages, approve } = await setup({ attachment: 'screenshot' });
  shell.run.mockResolvedValue({ out: 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', code: 0 });
  expect(approve.disabled).toBe(true);
  fireEvent.click(screen.getByText('Preview screenshot'));
  await screen.findByAltText('Panel screenshot preview');
  expect(approve.disabled).toBe(false);
  fireEvent.click(screen.getByText('Decline'));
  await screen.findByText('Request declined');
  expect(JSON.stringify(messages)).not.toContain('iVBOR');
  expect(shell.close).not.toHaveBeenCalled();
});

it('reads an APK with ADB sync, waits for Share and sends its bytes outside the log', async () => {
  const { shell, messages, approve } = await setup({ attachment: 'pull' });
  expect(shell.pull).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('Read file from device'));
  await screen.findByText('3 bytes');
  expect(shell.pull).toHaveBeenCalledWith('/data/local/tmp/example.apk', expect.anything());
  expect(shell.run).not.toHaveBeenCalled();
  expect(messages.some(m => m.op === 'file')).toBe(false);
  fireEvent.click(approve);
  await screen.findByText('File shared');
  expect(messages.find(m => m.op === 'file')).toMatchObject({ file: 'AQID', size: 3, offset: 0 });
  expect(JSON.stringify(messages.filter(m => m.op !== 'file'))).not.toContain('AQID');
});

it('lists saved partitions without reading them and shares just the approved image', async () => {
  const { shell, image, messages, approve } = await setup({ attachment: 'image' });
  expect(messages[0]).toMatchObject({ op: 'poll', images: [{ part: 'boot', size: 3 }] });
  expect(image.read).not.toHaveBeenCalled();
  expect(approve.disabled).toBe(true);
  fireEvent.click(screen.getByText('Check saved image'));
  await screen.findByText('3 bytes');
  expect(messages.some(m => m.op === 'file')).toBe(false);
  fireEvent.click(approve);
  await screen.findByText('File shared');
  expect(messages.find(m => m.op === 'file')).toMatchObject({ file: 'AQID', size: 3 });
  expect(shell.pull).not.toHaveBeenCalled();
});
