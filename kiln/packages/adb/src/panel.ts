// The panel over adb (Tango / ya-webadb on WebUSB), once Android is up.
import { rememberUsb } from '../../usbContext.ts';
import { Adb, AdbDaemonTransport } from '@yume-chan/adb';
import { AdbDaemonWebUsbDevice, AdbDaemonWebUsbDeviceManager } from '@yume-chan/adb-daemon-webusb';
import { ReadableStream } from '@yume-chan/stream-extra';
import { run } from './run';
import { openAdbStream } from '@glassworks/improv-serial/adb';
import type { ByteStream } from '@glassworks/improv-serial';
import type { AdbKey } from './key';

/** What provisioning needs from a panel. Panel implements it over adb; the tests use a fake. */
export interface PanelShell {
  /**
   * Runs a shell command; returns its output (stdout + stderr) and exit code. `signal` cancels it: the
   * command's stream is closed on the panel and the call rejects with the signal's reason.
   */
  run(cmd: string, signal?: AbortSignal): Promise<{ out: string; code: number }>;
  /** `onProgress`: bytes handed to adb so far, as the copy goes (a large APK takes a while over USB). */
  push(path: string, data: Uint8Array, mode?: number, onProgress?: (done: number, total: number) => void): Promise<void>;
  /** A raw stream to a service on the panel (e.g. 'localabstract:…'), if the transport has one. */
  openStream?(service: string): Promise<ByteStream>;
  /**
   * A file's bytes over adb's sync service (`adb pull`), if the transport has it: no shell tool needed (Android 6 has
   * no `sha256sum`). `signal` stops the read; `maxBytes` cuts it off there.
   */
  pull?(path: string, o?: { signal?: AbortSignal; maxBytes?: number }): Promise<Uint8Array>;
  /** Restarts the device into its bootloader (adb's `reboot:bootloader` service, as `adb reboot bootloader`), if the transport can. */
  rebootToBootloader?(): Promise<void>;
  /** Restarts the device into Rockchip's RockUSB Loader (adb's `reboot:loader` service, as `adb reboot loader`), if the transport can. */
  rebootToLoader?(): Promise<void>;
  /** Lets go of the connection, so the next connect to the same device starts clean. */
  close?(): Promise<void>;
}

/**
 * The device took the connection but didn't let this key in within the time given: it may be waiting
 * for someone to allow the key on its screen, or it trusts another computer's key only.
 */
/** How long a timed-out connect waits for the device's release before it rejects anyway. */
const RELEASE_MS = 1000;

/** How long the browser may take to say which devices are plugged in. It doesn't talk to them for that. */
const LIST_MS = 5000;

/**
 * Devices still being let go of after a timeout, each at most RELEASE_MS: opened again before that, the late close would
 * end the new connection too.
 */
const releasing = new Map<USBDevice, Promise<void>>();
function letGo(device: USBDevice, close: Promise<unknown>): Promise<void> {
  const end = Promise.race([close.catch(() => {}), new Promise((r) => setTimeout(r, RELEASE_MS))])
    .then(() => { if (releasing.get(device) === end) releasing.delete(device); });
  releasing.set(device, end);
  return end;
}

/** How much of a pushed file goes to adb at a time: small enough for a smooth count, large enough not to slow it. */
const PUSH_CHUNK = 256 * 1024;
/** How long a push may go without adb taking another piece before it counts as stopped. */
const PUSH_STALL_MS = 30_000;

/** How long a restart into the bootloader waits for adb's reply before it counts as done. */
const REBOOT_MS = 5000;

/** Another program (the computer's own adb) holds the device's adb interface: asking again won't help until it lets go. */
export class AdbBusy extends Error {
  constructor() { super('another program holds the panel\'s adb connection: run "adb kill-server" on this computer and try again'); this.name = 'AdbBusy'; }
}

export class AdbAuthTimeout extends Error {
  constructor() { super('the device didn\'t let this browser\'s adb key in'); this.name = 'AdbAuthTimeout'; }
}

export class Panel implements PanelShell {
  private constructor(private readonly adb: Adb) {}

  get serial(): string { return this.adb.serial; }

  /** The browser's list of adb devices (needs a user gesture): the device picked, not yet connected. */
  static async pick(): Promise<USBDevice> {
    const manager = AdbDaemonWebUsbDeviceManager.BROWSER;
    if (!manager) throw new Error('this browser has no WebUSB (use Chrome or Edge)');
    const d = await manager.requestDevice();
    if (!d) throw new Error('no panel selected');
    return d.raw;
  }

  /**
   * Asks for the panel's adb interface (needs a user gesture), then authenticates with `key`. With `device`, no
   * list: that device, or the permitted one with its serial number when it came back after a restart. With `authMs`, a
   * device that hasn't let the key in after that long (it waits for a tap on its screen) is closed and AdbAuthTimeout
   * thrown; without it, the wait has no end, as adb's own. A refused key closes the device too, so a later try can claim it.
   * `after`: what has to end first, once a device is picked: two connections to one device close each other.
   */
  static async connect(key: AdbKey, device?: USBDevice, o: { authMs?: number; after?: Promise<unknown> } = {}): Promise<Panel> {
    const manager = AdbDaemonWebUsbDeviceManager.BROWSER;
    if (!manager) throw new Error('this browser has no WebUSB (use Chrome or Edge)');
    // the browser's list waits on the person; with authMs, one deadline covers every wait after it (finding the device
    // again, claiming it, the key), so a stalled USB call can't hold a caller that asks again
    const picked = device ? undefined : await manager.requestDevice();
    if (o.after) await o.after.catch(() => {});
    let timer: ReturnType<typeof setTimeout> | undefined;
    const deadline = o.authMs === undefined ? undefined : Date.now() + o.authMs;
    const late = o.authMs === undefined ? undefined
      : new Promise<never>((_, reject) => { timer = setTimeout(() => reject(new AdbAuthTimeout()), o.authMs); });
    late?.catch(() => {});
    const within = <T>(p: Promise<T>): Promise<T> => (late ? Promise.race([p, late]) : p);
    let d: AdbDaemonWebUsbDevice | undefined = picked;
    try {
      if (device) {
        const known = await within(manager.getDevices());
        d = known.find((x) => x.raw === device) ?? (device.serialNumber ? known.find((x) => x.serial === device.serialNumber) : undefined);
      }
      // a device given but not in the list is off USB for now (restarting), not a list closed with nothing picked
      if (!d) throw new Error(device ? 'the device isn\'t on USB right now (it may be restarting)' : 'no panel selected');
      await within(releasing.get(d.raw) ?? Promise.resolve());
      const claiming = d.connect();
      let connection;
      try {
        connection = await within(claiming);
      } catch (e) {
        if (e instanceof AdbDaemonWebUsbDevice.DeviceBusyError) throw new AdbBusy();
        if (e instanceof AdbAuthTimeout) { const dev = d; void letGo(dev.raw, claiming.then(() => dev.raw.close())); } // claimed too late: let go
        throw e;
      }
      const auth = AdbDaemonTransport.authenticate({
        serial: d.serial, connection, credentialStore: key.store,
      });
      try {
        return rememberUsb(new Panel(new Adb(await within(auth))), d.raw);
      } catch (e) {
        // refused (adbd up before it reads its keys, or not this browser's key) or too late: let go, so a later try can claim it
        if (e instanceof AdbAuthTimeout) auth.then((t) => t.close(), () => {}); // a key allowed after all: let go of it
        // let go before throwing, so a later try can claim it. WebUSB's close has no deadline: with authMs the release gets
        // only what is left of it (nothing after a timeout: it goes on in the background), so connect rejects within
        // authMs; without, at most RELEASE_MS
        const release = letGo(d.raw, d.raw.close());
        const wait = deadline === undefined ? RELEASE_MS : Math.max(0, deadline - Date.now());
        await Promise.race([release, new Promise((r) => setTimeout(r, wait))]);
        throw e;
      }
    } catch (e) {
      throw rememberUsb(e, d?.raw ?? device, 'adb connect');
    } finally {
      clearTimeout(timer);
    }
  }


  /** Already-permitted adb devices (no prompt). */
  static async known(): Promise<USBDevice[]> {
    const m = AdbDaemonWebUsbDeviceManager.BROWSER;
    if (!m) return [];
    let timer: ReturnType<typeof setTimeout> | undefined;
    const late = new Promise<never>((_, reject) => { timer = setTimeout(() => { reject(new Error('the browser didn\'t say which devices are plugged in')); }, LIST_MS); });
    try { return (await Promise.race([m.getDevices(), late])).map((d) => d.raw); } finally { clearTimeout(timer); }
  }

  run(cmd: string, signal?: AbortSignal): Promise<{ out: string; code: number }> {
    return run(this.adb.subprocess.noneProtocol, cmd, signal);
  }

  async getProp(key: string): Promise<string> {
    return (await this.adb.getProp(key)).trim();
  }

  async push(path: string, data: Uint8Array, mode = 0o644, onProgress?: (done: number, total: number) => void): Promise<void> {
    const sync = await this.adb.sync();
    // In pieces, pulled as adb sends them (highWaterMark 0), so the count follows the USB copy, not the enqueue. A copy
    // that stops moving (adbd restarted under it, the cable pulled) fails after PUSH_STALL_MS instead of waiting forever.
    let at = 0;
    let moved = Date.now();
    let watch: ReturnType<typeof setInterval> | undefined;
    const stalled = new Promise<never>((_, reject) => {
      watch = setInterval(() => {
        if (Date.now() - moved > PUSH_STALL_MS) {
          reject(new Error(`the copy to the device stopped at ${Math.floor((at * 100) / Math.max(1, data.length))}%: its USB connection or adb restarted. Try again`));
        }
      }, 1000);
    });
    try {
      await Promise.race([stalled, sync.write({
        filename: path,
        file: new ReadableStream<Uint8Array>({
          pull(c) {
            moved = Date.now();
            if (at >= data.length) { c.close(); return; }
            const end = Math.min(at + PUSH_CHUNK, data.length);
            c.enqueue(data.subarray(at, end));
            at = end;
            onProgress?.(at, data.length);
          },
        }, { highWaterMark: 0 }),
        permission: mode,
      })]);
    } finally {
      clearInterval(watch);
      await Promise.race([sync.dispose().catch(() => {}), new Promise((r) => setTimeout(r, RELEASE_MS))]);
    }
  }

  /** Stream a large adb pull with backpressure. An early return closes the sync socket. */
  async *pullChunks(path: string, signal?: AbortSignal): AsyncGenerator<Uint8Array> {
    signal?.throwIfAborted();
    const sync = await this.adb.sync();
    let closing: Promise<void> | undefined;
    const stop = () => { closing ??= sync.dispose().catch(() => {}); };
    signal?.addEventListener('abort', stop, { once: true });
    try {
      const reader = sync.read(path).getReader();
      for (;;) {
        signal?.throwIfAborted();
        const { done, value } = await reader.read();
        signal?.throwIfAborted();
        if (done) break;
        yield value;
      }
    } finally {
      signal?.removeEventListener('abort', stop);
      stop();
      await closing;
    }
  }

  async pull(path: string, o: { signal?: AbortSignal; maxBytes?: number; onProgress?: (done: number) => void } = {}): Promise<Uint8Array> {
    const parts: Uint8Array[] = [];
    let n = 0;
    for await (const part of this.pullChunks(path, o.signal)) {
      parts.push(part);
      n += part.byteLength;
      o.onProgress?.(n);
      if (n > (o.maxBytes ?? Infinity)) break;
    }
    o.signal?.throwIfAborted();
    const out = new Uint8Array(n);
    let at = 0;
    for (const x of parts) { out.set(x, at); at += x.byteLength; }
    return out;
  }

  openStream(service: string): Promise<ByteStream> {
    // Adds the NUL terminator Android 10's adbd needs (see openAdbStream).
    return openAdbStream(this.adb, service);
  }

  /** adb's `reboot:bootloader`. The device drops the connection as it restarts, so a lost reply counts as done. */
  async rebootToBootloader(): Promise<void> {
    // a reply that never comes counts as done too (the device may be gone already), after REBOOT_MS
    await Promise.race([this.adb.power.bootloader().catch(() => {}), new Promise((r) => setTimeout(r, REBOOT_MS))]);
    await Promise.race([this.adb.close().catch(() => {}), new Promise((r) => setTimeout(r, RELEASE_MS))]);
  }

  /**
   * adb's `reboot:loader` (Rockchip RockUSB Loader). Propagates errors where adbd refused to open the reboot
   * service (`Socket open failed`); a lost reply after command acceptance counts as done, with bounded cleanup.
   */
  async rebootToLoader(): Promise<void> {
    let timer: ReturnType<typeof setTimeout> | undefined;
    try {
      await Promise.race([
        this.adb.power.reboot('loader').catch((err: unknown) => {
          const msg = err instanceof Error ? err.message : String(err);
          if (/Socket open failed/i.test(msg)) throw err;
        }),
        new Promise<void>((r) => { timer = setTimeout(() => { r(); }, REBOOT_MS); }),
      ]);
    } finally {
      if (timer !== undefined) clearTimeout(timer);
      await Promise.race([
        this.adb.close().catch(() => {}),
        new Promise<void>((r) => { setTimeout(() => { r(); }, RELEASE_MS); }),
      ]);
    }
  }

  /** Lets go of the connection; WebUSB's close has no deadline, so it waits at most RELEASE_MS. */
  async close(): Promise<void> {
    await Promise.race([this.adb.close(), new Promise((r) => setTimeout(r, RELEASE_MS))]);
  }
}
