// Every command, stream and reply of set-up over USB, cut one at a time (test/faults/setup.ts). Whatever happens, the
// screen has a way on, says it in words for people, and Done is only shown once the panel has everything.
import { KILN } from '@glassworks/frames/kiln';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { standardOf, standardOfDevice, type StandardFrame } from '../src/standard/frame';
import { SETUP_FAULTS, SetupRun } from './faults/setup';

beforeEach(() => {
  vi.useFakeTimers();
  vi.spyOn(console, 'error').mockImplementation(() => {});
  // the real one keeps its own time
  vi.spyOn(AbortSignal, 'timeout').mockImplementation((ms) => {
    const ac = new AbortController();
    setTimeout(() => { ac.abort(new DOMException('The operation timed out.', 'TimeoutError')); }, ms);
    return ac.signal;
  });
});
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

// Set-up reads a frame's steps and whether it has touch, and nothing else of it: one frame for each combination.
const frames = new Map<string, StandardFrame>();
for (const load of Object.values(KILN)) {
  const entry = await load();
  if (entry.kind === 'usb') continue;
  const f = entry.kind === 'wizard' ? standardOf(entry.frame) : standardOfDevice(entry.frame);
  const key = `${f.steps.join(' ')} touch=${f.touch}`;
  if (!frames.has(key)) frames.set(key, f);
}

for (const [key, frame] of frames) {
  for (const joined of [false, true]) {
    it(`${key}, ${joined ? 'changing Wi-Fi' : 'no Wi-Fi yet'}`, async () => {
      const clean = await new SetupRun(frame, { joined }).complete();
      const bad: string[] = [];
      for (const [i, name] of clean.trace.entries()) {
        for (const fault of SETUP_FAULTS) {
          // before set-up has taken any device, another panel of this model is simply the one it starts on
          if (/twin|nameless/.test(fault) && i < clean.trace.findIndex((n) => n.startsWith('adb pm path'))) continue;
          // a tab that starts over before anything was set up, or after Done, starts on any panel
          if (fault === 'reload-twin' && (i < clean.underWay.from || i >= clean.underWay.to)) continue;
          try { await new SetupRun(frame, { joined, cut: { at: i + 1, fault } }).complete(); }
          catch (e) { bad.push(`${i + 1} ${name} [${fault}]: ${(e as Error).message}`); }
        }
      }
      expect(bad).toEqual([]);
    }, 60_000);
  }
}
