// What this browser remembers of a run over USB debugging: only one that got as far as writing may have changed the device.
import { FakeAndroid } from '@glassworks/generic-android-installer/fakes';
import { kilnFrame } from '@glassworks/generic-android-installer/kiln';
import { Refused } from '@glassworks/kiln-core';
import { expect, it, vi } from 'vitest';
import type { DeviceProgress } from '../src/device/imageSession';
import { UsbSession } from '../src/device/usbSession';

function run(frame: Partial<typeof kilnFrame>, device = new FakeAndroid({ installed: 700 })) {
  const set = vi.fn<DeviceProgress['set']>();
  const s = new UsbSession({ frame: { ...kilnFrame, ...frame }, findUsb: async () => ({ vendorId: 0x18d1, productName: 'Tablet' }), connect: async () => device, progress: { get: () => undefined, set } }, true);
  return { s, set };
}

it('a device refused before anything is written leaves no mark', async () => {
  const { s, set } = run({ plan: async () => { throw new Refused('This one is too old.'); } });
  (s as unknown as { apk: Uint8Array }).apk = new Uint8Array(4);
  await s.connect();
  expect(s.state).toMatchObject({ screen: 'error', error: expect.stringMatching(/^This one is too old/) });
  expect(set).not.toHaveBeenCalled();
});

it('an install and an undo leave their mark before they start, and it stays when they stop', async () => {
  const at: unknown[] = [];
  const { s, set } = run({
    plan: async () => ({ device: {}, identified: {} }) as never,
    install: async () => { at.push(set.mock.calls.at(-1)?.[0]); throw new Error('the cable came out'); },
    undo: async () => { at.push(set.mock.calls.at(-1)?.[0]); throw new Error('the cable came out'); },
  });
  (s as unknown as { apk: Uint8Array }).apk = new Uint8Array(4);
  await s.connect();
  expect(s.state.screen).toBe('error');
  set.mockClear();
  s.setFlow('undo');
  await s.connect();
  expect(at).toEqual([{ at: 'written' }, { at: 'written' }]);
  expect(set).toHaveBeenLastCalledWith({ at: 'written' });
});
