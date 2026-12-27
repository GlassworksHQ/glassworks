// @vitest-environment jsdom
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, expect, it, vi } from 'vitest';

const html = readFileSync(join(import.meta.dirname, '../../../libs/shard-studio/src/main/resources/dev/glassworks/shard/studio/studio.html'), 'utf8');
const camera = () => document.querySelector<HTMLButtonElement>('[aria-label="Camera"]')!;

function studio(getUserMedia: () => Promise<unknown>) {
  const page = new DOMParser().parseFromString(html, 'text/html');
  const script = page.querySelector('script')!;
  script.remove();
  document.replaceChild(page.documentElement, document.documentElement);
  const { draw, events } = new Function('EventSource', 'navigator', script.textContent + '\nreturn { draw, events };')(
    EventTarget, { mediaDevices: { getUserMedia } },
  );
  const state = {
    running: true, shapes: [], language: 'en',
    entities: [{ id: 'ding', name: 'Ring', kind: 'button', category: 'none' }],
    settings: [{ key: 'title', title: 'Title', kind: 'text' }],
  };
  draw(state);
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
  vi.spyOn(HTMLMediaElement.prototype, 'play').mockImplementation(() => new Promise(() => {}));
  return { events, fail: () => draw({ ...state, running: false, trouble: { title: 'Reload failed', lines: [] } }) };
}

afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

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
  const { fail } = studio(async () => ({ getTracks: () => [{ stop }] }));
  camera().click();
  await Promise.resolve();
  const input = document.querySelector<HTMLInputElement>('#settings input')!;
  input.focus();
  expect(document.querySelector('#ha button')).toBeTruthy();
  fail();
  expect(document.querySelector('#ha button, #settings input, #panel button')).toBeNull();
  expect(stop).toHaveBeenCalledOnce();
});

it('keeps the camera through a brief reconnect but stops it when Studio stays offline', async () => {
  vi.useFakeTimers();
  const stop = vi.fn();
  const { events } = studio(async () => ({ getTracks: () => [{ stop }] }));
  camera().click();
  await Promise.resolve();
  events.dispatchEvent(new Event('error'));
  vi.advanceTimersByTime(3_000);
  events.dispatchEvent(new Event('open'));
  vi.advanceTimersByTime(5_000);
  expect(stop).not.toHaveBeenCalled();
  expect(camera().getAttribute('aria-pressed')).toBe('true');

  events.dispatchEvent(new Event('error'));
  vi.advanceTimersByTime(3_000);
  events.dispatchEvent(new Event('error')); // A failed retry must not extend the deadline.
  vi.advanceTimersByTime(2_000);
  expect(stop).toHaveBeenCalledOnce();
  expect(document.querySelector('#panel button')).toBeNull();
  expect(document.getElementById('run')!.textContent).toContain('Studio ended');
});

it('releases a camera granted after Studio disconnected', async () => {
  vi.useFakeTimers();
  let grant!: (stream: unknown) => void;
  const stop = vi.fn();
  const { events } = studio(() => new Promise((resolve) => { grant = resolve; }));
  camera().click();
  events.dispatchEvent(new Event('error'));
  vi.advanceTimersByTime(5_000);
  grant({ getTracks: () => [{ stop }] });
  await Promise.resolve();
  expect(stop).toHaveBeenCalledOnce();
});
