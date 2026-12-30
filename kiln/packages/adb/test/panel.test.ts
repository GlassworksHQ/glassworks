// Panel.connect with authMs: one deadline covers every wait after the browser's list (finding the device again,
// claiming it, the key), so a stalled USB call can't hold a caller that asks again (review on PR 607).
import { describe, expect, it, vi } from 'vitest';

const never = <T>() => new Promise<T>(() => {});
const devices: { getDevices: () => Promise<unknown[]> } = { getDevices: async () => [] };
vi.mock('@yume-chan/adb-daemon-webusb', () => ({
  AdbDaemonWebUsbDeviceManager: { get BROWSER() { return devices; } },
  AdbDaemonWebUsbDevice: { DeviceBusyError: class extends Error {} },
}));

const { AdbAuthTimeout, Panel } = await import('../src/panel');
const key = { store: {} } as never;

describe('Panel pulls', () => {
  function mockPanel() {
    const dispose = vi.fn(async () => {});
    const read = () => new ReadableStream({
      start(c) { c.enqueue(Uint8Array.of(1, 2)); c.enqueue(Uint8Array.of(3)); c.close(); },
    });
    const adb = { sync: async () => ({ read, dispose }) };
    return { panel: Object.assign(Object.create(Panel.prototype), { adb }) as import('../src/panel').Panel, dispose };
  }

  it('releases sync on early exit and retains the buffered pull limit', async () => {
    const { panel, dispose } = mockPanel();
    for await (const chunk of panel.pullChunks('/sample')) {
      expect([...chunk]).toEqual([1, 2]);
      break;
    }
    expect(dispose).toHaveBeenCalledOnce();
    expect([...(await panel.pull('/sample', { maxBytes: 1 }))]).toEqual([1, 2]);
    expect([...(await panel.pull('/sample'))]).toEqual([1, 2, 3]);
    expect(dispose).toHaveBeenCalledTimes(3);
  });

  it('closes the socket once on cancellation between chunks', async () => {
    const { panel, dispose } = mockPanel();
    const abort = new AbortController();
    const stream = panel.pullChunks('/sample', abort.signal);
    await stream.next();
    abort.abort(new Error('canceled'));
    await expect(stream.next()).rejects.toThrow('canceled');
    expect(dispose).toHaveBeenCalledOnce();
  });
});

it('opens the browser\'s list at once, and the picked device only after what has to end first', async () => {
  const connect = vi.fn(async () => { throw new Error('opened'); });
  const requestDevice = vi.fn(async () => ({ raw: { close: async () => {} }, serial: 'x', connect }));
  Object.assign(devices, { requestDevice });
  let ended!: (e: Error) => void;
  const picked = Panel.connect(key, undefined, { after: new Promise((_, reject) => { ended = reject; }) });
  picked.catch(() => {});
  expect(requestDevice).toHaveBeenCalledOnce(); // in the click
  await new Promise((r) => setTimeout(r, 5));
  expect(connect).not.toHaveBeenCalled();
  ended(new Error('how it ended doesn\'t matter'));
  await expect(picked).rejects.toThrow('opened');
});

describe('a device that was let go of because it stayed silent', () => {
  /** Opens at once, never lets a key in, and takes `ms` to close (undefined: never does). */
  const silent = (ms?: number) => {
    const log: string[] = [];
    const raw = { close: () => new Promise<void>((r) => { if (ms !== undefined) setTimeout(() => { log.push('closed'); r(); }, ms); }) };
    const connect = async () => { log.push('open'); return { readable: new ReadableStream(), writable: new WritableStream() }; };
    return { log, raw: raw as unknown as USBDevice, device: { raw, serial: 'x', connect } };
  };

  it.each([['once it is closed', 60, ['open', 'closed', 'open']], ['after a second, when closing it hangs', undefined, ['open', 'open']]])('rejects on time, and the next connection opens %s', async (_, ms, order) => {
    const d = silent(ms);
    devices.getDevices = async () => [d.device];
    const started = Date.now();
    const search = Panel.connect(key, d.raw, { authMs: 30 });
    const next = search.catch(() => Panel.connect(key, d.raw, { authMs: 1500 }));
    await expect(search).rejects.toBeInstanceOf(AdbAuthTimeout);
    expect(Date.now() - started).toBeLessThan(ms === undefined ? 500 : ms + 25);
    await new Promise((r) => setTimeout(r, 15));
    expect(d.log).toEqual(['open']); // not while it is still closing
    await vi.waitFor(() => { expect(d.log).toEqual(order); }, { timeout: 1400 });
    await expect(next).rejects.toBeInstanceOf(AdbAuthTimeout);
  });
});

it('looking at what is plugged in has an end too', async () => {
  vi.useFakeTimers();
  devices.getDevices = () => never();
  const known = expect(Panel.known()).rejects.toThrow();
  await vi.advanceTimersByTimeAsync(10_000);
  await known;
  vi.useRealTimers();
});

describe('Panel.connect with authMs', () => {
  it('gives up when finding the device again stalls', async () => {
    devices.getDevices = () => never();
    await expect(Panel.connect(key, {} as USBDevice, { authMs: 20 })).rejects.toBeInstanceOf(AdbAuthTimeout);
  });

  it('gives up when claiming the device stalls, and lets go of it if the claim comes late', async () => {
    const raw = { close: vi.fn(async () => {}) };
    let claimed!: (c: unknown) => void;
    devices.getDevices = async () => [{ raw, serial: 'x', connect: () => new Promise((r) => { claimed = r; }) }];
    await expect(Panel.connect(key, raw as unknown as USBDevice, { authMs: 20 })).rejects.toBeInstanceOf(AdbAuthTimeout);
    claimed({});
    await new Promise((r) => setTimeout(r, 0));
    expect(raw.close).toHaveBeenCalled();
  });

  it('a device given but not in the list is off USB for now, not a list closed with nothing picked', async () => {
    devices.getDevices = async () => [];
    await expect(Panel.connect(key, {} as USBDevice, { authMs: 1000 })).rejects.toThrow(/isn't on USB right now/);
  });

  it('a release that stalls after a failed connect is cut at the deadline, and still rejects', async () => {
    const raw = { close: vi.fn(() => never<void>()) };
    devices.getDevices = async () => [{ raw, serial: 'x', connect: async () => ({}) }]; // a connection adb can't use
    const started = Date.now();
    await expect(Panel.connect(key, raw as unknown as USBDevice, { authMs: 300 })).rejects.toBeTruthy();
    expect(raw.close).toHaveBeenCalled();
    expect(Date.now() - started).toBeLessThan(550);
  });

  it('on a key that never comes, rejects with AdbAuthTimeout within authMs even when the release stalls', async () => {
    const raw = { close: vi.fn(() => never<void>()) };
    // a connection that takes adb's first packet and never answers: the key never comes
    const connection = { readable: new ReadableStream({}), writable: new WritableStream({}) };
    devices.getDevices = async () => [{ raw, serial: 'x', connect: async () => connection }];
    const started = Date.now();
    await expect(Panel.connect(key, raw as unknown as USBDevice, { authMs: 200 })).rejects.toBeInstanceOf(AdbAuthTimeout);
    expect(raw.close).toHaveBeenCalled();
    expect(Date.now() - started).toBeLessThan(450);
  });

  it('a restart into the bootloader with no reply counts as done after a few seconds', async () => {
    vi.useFakeTimers();
    try {
      const adb = { power: { bootloader: () => never<void>() }, close: () => never<void>() };
      const panel = Object.assign(Object.create(Panel.prototype), { adb }) as { rebootToBootloader(): Promise<void> };
      let done = false;
      const restart = panel.rebootToBootloader().then(() => { done = true; });
      await vi.advanceTimersByTimeAsync(4000);
      expect(done).toBe(false);
      await vi.advanceTimersByTimeAsync(2500);
      await restart;
      expect(done).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });

  it('a restart into RockUSB loader sends reboot:loader and settles even with no reply', async () => {
    vi.useFakeTimers();
    try {
      const reboot = vi.fn(() => never<string>());
      const adb = { power: { reboot }, close: () => never<void>() };
      const panel = Object.assign(Object.create(Panel.prototype), { adb }) as { rebootToLoader(): Promise<void> };
      let done = false;
      const restart = panel.rebootToLoader().then(() => { done = true; });
      expect(reboot).toHaveBeenCalledWith('loader');
      await vi.advanceTimersByTimeAsync(6500);
      await restart;
      expect(done).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });

  it('a restart into RockUSB loader propagates Socket open failed when adbd refuses the service', async () => {
    const close = vi.fn(async () => {});
    const adb = { power: { reboot: async () => { throw new Error('Socket open failed'); } }, close };
    const panel = Object.assign(Object.create(Panel.prototype), { adb }) as { rebootToLoader(): Promise<void> };
    await expect(panel.rebootToLoader()).rejects.toThrow('Socket open failed');
    expect(close).toHaveBeenCalledTimes(1);
  });

  it('close lets go within a second even when the release never settles', async () => {
    vi.useFakeTimers();
    try {
      const panel = Object.assign(Object.create(Panel.prototype), { adb: { close: () => never<void>() } }) as { close(): Promise<void> };
      let done = false;
      const closing = panel.close().then(() => { done = true; });
      await vi.advanceTimersByTimeAsync(1100);
      await closing;
      expect(done).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });
});
