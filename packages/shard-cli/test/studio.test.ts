// @vitest-environment jsdom
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, expect, it, vi } from 'vitest';

const html = readFileSync(join(import.meta.dirname, '../../../libs/shard-studio/src/main/resources/dev/glassworks/shard/studio/studio.html'), 'utf8');
const camera = () => document.querySelector<HTMLButtonElement>('[aria-label="Camera"]')!;

function studio(getUserMedia: () => Promise<unknown>) {
  document.documentElement.innerHTML = html;
  const script = document.querySelector('script')!.textContent;
  const draw = new Function('EventSource', 'navigator', script + '\nreturn draw;')(EventTarget, { mediaDevices: { getUserMedia } });
  const state = {
    running: true, shapes: [], language: 'en',
    entities: [{ id: 'ding', name: 'Ring', kind: 'button', category: 'none' }],
    settings: [{ key: 'title', title: 'Title', kind: 'text' }],
  };
  draw(state);
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
  vi.spyOn(HTMLMediaElement.prototype, 'play').mockImplementation(() => new Promise(() => {}));
  return () => draw({ ...state, running: false, trouble: { title: 'Reload failed', lines: [] } });
}

afterEach(() => { vi.restoreAllMocks(); });

it('stops a late camera grant without touching the restarted camera', async () => {
  const grants: ((stream: unknown) => void)[] = [];
  studio(() => new Promise((resolve) => grants.push(resolve)));
  camera().click();
  camera().click();
  camera().click();
  expect(grants).toHaveLength(2);
  const old = vi.fn(), current = vi.fn();
  grants[1]!({ getTracks: () => [{ stop: current }] });
  grants[0]!({ getTracks: () => [{ stop: old }] });
  await Promise.resolve();
  expect(old).toHaveBeenCalledOnce();
  expect(current).not.toHaveBeenCalled();
  camera().click();
  expect(current).toHaveBeenCalledOnce();
});

it('releases the camera if the video cannot start', async () => {
  const stop = vi.fn();
  studio(async () => ({ getTracks: () => [{ stop }] }));
  vi.mocked(HTMLMediaElement.prototype.play).mockRejectedValue(new Error('playback unavailable'));
  camera().click();
  await vi.waitFor(() => expect(stop).toHaveBeenCalledOnce());
  expect(camera().getAttribute('aria-pressed')).toBe('false');
  expect(document.getElementById('log')!.textContent).toContain('playback unavailable');
});

it('drops the stopped session’s controls and camera even during a text edit', async () => {
  const stop = vi.fn();
  const fail = studio(async () => ({ getTracks: () => [{ stop }] }));
  camera().click();
  await Promise.resolve();
  const input = document.querySelector<HTMLInputElement>('#settings input')!;
  input.focus();
  expect(document.querySelector('#ha button')).toBeTruthy();
  fail();
  expect(document.querySelector('#ha button, #settings input, #panel button')).toBeNull();
  expect(stop).toHaveBeenCalledOnce();
});
