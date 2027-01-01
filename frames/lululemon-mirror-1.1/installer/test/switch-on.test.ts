// The wait for the person to switch the Mirror on: caught in any order, through any number of starts, with slow timers too;
// each way it fails told apart; nothing but Enter sent; and nothing of what was received in a log line or an error.
import { SerialStopped, type Heard } from '@glassworks/kiln-core';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { BootEar } from '../src/bootEar';
import { WebSerialUbootLoader } from '../src/usb';
import { COUNTDOWN, FakePort, KERNEL, SECRET, UBOOT } from './uart';

const MINUTE = 60_000;
beforeEach(() => { vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] }); });
afterEach(() => { vi.unstubAllGlobals(); vi.useRealTimers(); });

/** Time passes, and what it starts on real tasks (streams, the message channel) gets its turn. */
async function pass(ms: number, step = 10) {
  for (let t = 0; t < ms; t += step) {
    await vi.advanceTimersByTimeAsync(step);
    await new Promise((r) => { setImmediate(r); });
  }
}

async function waiting(port = new FakePort()) {
  vi.stubGlobal('navigator', { serial: { requestPort: async () => port } });
  const loader = await WebSerialUbootLoader.request();
  const log: string[] = [];
  const heard: (Heard | undefined)[] = [];
  loader.log = (l) => { log.push(l); };
  loader.heard = (h) => { heard.push(h); };
  const end: { caught?: true; error?: unknown } = {};
  void (loader as unknown as { ensurePrompt(): Promise<void> }).ensurePrompt().then(() => { end.caught = true; }, (e: unknown) => { end.error = e; });
  return { port, loader, log, heard, end };
}
type Wait = Awaited<ReturnType<typeof waiting>>;
/** Only Enter went out, and nothing that came in got out of the loader. */
const clean = ({ port, log, end }: Wait) => {
  expect(port.sent).toMatch(/^\r*$/);
  const out = JSON.stringify([log, String(end.error), (end.error as Error | undefined)?.stack]);
  for (const secret of [SECRET, 'gfbe316d', 'Booting Linux']) expect(out).not.toContain(secret);
};
const why = ({ end }: Wait) => (end.error instanceof SerialStopped ? end.error.why : end);

describe('catches the Mirror', () => {
  it('already at U-Boot: without asking anyone to switch it on', async () => {
    const port = new FakePort();
    port.atPrompt = true;
    const w = await waiting(port);
    await pass(500);
    expect(w.end).toEqual({ caught: true });
    expect([w.heard, w.log]).toEqual([[], []]);
    clean(w);
  });

  it('switched on after minutes, the prompt in pieces', async () => {
    const w = await waiting();
    await pass(5 * MINUTE, 500);
    expect(w.end).toEqual({});
    void w.port.switchOn();
    await pass(1500);
    expect(w.end).toEqual({ caught: true });
    expect(w.heard).toEqual(['nothing', 'talking', undefined]);
    clean(w);
  });

  it('on the third start, after two that went past, without a new Connect', async () => {
    const w = await waiting();
    w.port.hearsKiln = false;
    await pass(1000);
    for (const now of ['started', 'passed'] as const) {
      void w.port.switchOn();
      await pass(3500);
      expect(w.heard.at(-1)).toBe(now);
      w.port.switchOff();
      await pass(5000, 50);
    }
    w.port.hearsKiln = true; // the wire is in the right place now
    void w.port.switchOn();
    await pass(1500);
    expect(w.end).toEqual({ caught: true });
    expect(w.heard).toEqual(['nothing', 'talking', 'started', 'talking', 'passed', 'talking', undefined]);
    clean(w);
  });

  it('after noise as the power comes on, which ends the stream', async () => {
    const w = await waiting();
    await pass(1000);
    w.port.say(new Uint8Array([0, 0, 0xff, 0x80]));
    w.port.glitch();
    w.port.glitch('BufferOverrunError');
    await pass(20);
    void w.port.switchOn();
    await pass(1500);
    expect(w.end).toEqual({ caught: true });
    expect(w.heard).not.toContain('unreadable');
  });

  // Chrome runs a hidden tab's timers once a second, and after 5 minutes once a minute
  it.each([1000, MINUTE])('in a hidden tab whose timers fire every %i ms', async (every) => {
    const w = await waiting();
    await pass(1000);
    const real = globalThis.setTimeout;
    const port = w.port;
    vi.stubGlobal('setTimeout', (f: () => void, ms = 0) => real(f, new Error().stack?.includes('usb.ts') ? Math.ceil((Date.now() + ms) / every) * every - Date.now() : ms));
    await pass(every, 500);
    const before = port.sent.length;
    await pass(2000);
    expect(port.sent.length - before).toBeLessThanOrEqual(3); // the timers are slow indeed
    void port.switchOn();
    await pass(2500);
    expect(port.atPrompt).toBe(true); // what came in was answered at once
    await pass(every + 1000, 500);
    expect(w.end).toEqual({ caught: true });
    clean(w);
  });

  it('switched on just before the 10 minutes are over', async () => {
    const w = await waiting();
    await pass(10 * MINUTE - 1000, 500);
    await pass(960);
    void w.port.switchOn();
    await pass(1500);
    expect(w.end).toEqual({ caught: true });
    clean(w);
  });

  // "Try again" after a read that failed: 4 KB take 1.8 s at 115200, more when U-Boot is slow to print them
  it('at the prompt where an Enter prints the last dump again: no command goes out before it ends', async () => {
    const port = new FakePort();
    port.atPrompt = true;
    port.repeats = [2100, 2100];
    const w = await waiting(port);
    await pass(4200, 8);
    expect(port).toHaveProperty('atPrompt', true);
    expect(w.end).toEqual({}); // 2 s after the first prompt
    await pass(600, 8);
    expect(w.end).toEqual({ caught: true });
    clean(w);
  });

  it('and sends no command before every prompt of an earlier Enter is in', async () => {
    const port = new FakePort();
    const w = await waiting(port);
    await pass(1000);
    void port.switchOn();
    await pass(1500);
    expect(w.end).toEqual({ caught: true });
    const { rxBuf } = w.loader as unknown as { rxBuf: string };
    await pass(1000);
    expect([rxBuf, (w.loader as unknown as { rxBuf: string }).rxBuf]).toEqual(['', '']);
  });
});

describe('says why it stopped', () => {
  const noise = (n: number) => Uint8Array.from({ length: n }, (_, i) => 0x80 + ((i * 37) % 127));
  const CASES: [string, string, (p: FakePort) => void | Promise<void>][] = [
    ['nothing', 'the wrong port, no power, or no wire from TX', () => {}],
    ['nothing', 'only Kiln\'s own Enter comes back', (p) => { p.say('\r\r\n\r'); }],
    ['nothing', 'a line without power reads as zeros', (p) => { p.say(new Uint8Array(400)); p.glitch('BreakError'); }],
    ['unreadable', 'bytes that aren\'t text', (p) => { p.say(noise(80)); }],
    ['unreadable', 'bytes the browser can\'t take', async (p) => { for (let i = 0; i < 4; i++) { p.glitch(); await pass(20); } }],
    ['started', 'it was past U-Boot already', (p) => { p.say(KERNEL); }],
    ['started', 'one start went past', (p) => { p.hearsKiln = false; void p.switchOn(); }],
    ['started', 'one start went past without a word from Linux', (p) => { p.hearsKiln = false; void p.switchOn({ text: false }); }],
    ['passed', 'two starts went past', async (p) => { p.hearsKiln = false; void p.switchOn(); await pass(4000); void p.switchOn(); }],
  ];
  it.each(CASES)('%s: %s', async (kind, _name, act) => {
    const w = await waiting();
    await pass(1000);
    await act(w.port);
    await pass(8.9 * MINUTE, 1000);
    expect(w.end).toEqual({});
    await pass(1.5 * MINUTE, 1000);
    expect(why(w)).toBe(kind);
    expect(w.heard.at(-1)).toBeUndefined();
    clean(w);
  });

  it('gone: the adapter is unplugged, at once', async () => {
    const w = await waiting();
    await pass(1000);
    w.port.unplug();
    await pass(50);
    expect(why(w)).toBe('gone');
  });

  it('held: another program has the port', async () => {
    const port = new FakePort();
    port.busy = true;
    vi.stubGlobal('navigator', { serial: { requestPort: async () => port } });
    const e = await WebSerialUbootLoader.request().catch((x: unknown) => x);
    expect(e).toBeInstanceOf(SerialStopped);
    expect(e).toMatchObject({ why: 'held', cause: { name: 'NetworkError' } });
  });

  it('a picker closed with nothing picked stays what it is', async () => {
    vi.stubGlobal('navigator', { serial: { requestPort: async () => { throw new DOMException('No port selected by the user.', 'NotFoundError'); } } });
    await expect(WebSerialUbootLoader.request()).rejects.toMatchObject({ name: 'NotFoundError' });
  });

  it('a sentence of its own for each', () => {
    const said = (['nothing', 'unreadable', 'started', 'passed', 'held', 'gone'] as const).map((k) => new SerialStopped(k).message);
    expect(new Set(said).size).toBe(6);
  });
});

it('ends at once when it is closed, and the port can be opened again', async () => {
  const w = await waiting();
  await pass(1000);
  const closed = w.loader.close();
  expect(w.loader.close()).toBe(closed);
  await pass(50);
  await closed;
  expect(w.end.error).toBeInstanceOf(Error);
  expect(why(w)).toBe(w.end);
  const again = await waiting(w.port);
  void w.port.switchOn();
  await pass(1500);
  expect(again.end).toEqual({ caught: true });
});

it('types a command at full speed in a hidden tab', async () => {
  const port = new FakePort();
  port.atPrompt = true;
  const w = await waiting(port);
  await pass(1000);
  vi.stubGlobal('document', { hidden: true });
  const line = 'x'.repeat(100);
  const t = Date.now();
  await (w.loader as unknown as { cmd(l: string): Promise<string> }).cmd(line);
  expect(Date.now() - t).toBe(0); // no timer was needed
  expect(port.sent.endsWith(`${line}\r`)).toBe(true);
});

describe('BootEar', () => {
  const enc = new TextEncoder();
  const hear = (...chunks: (string | Uint8Array)[]) => {
    const ear = new BootEar();
    chunks.forEach((c, i) => { ear.add(typeof c === 'string' ? enc.encode(c) : c, i * 20); });
    return ear;
  };
  it('reads a whole start in one piece, or letter by letter', () => {
    const all = UBOOT + COUNTDOWN + KERNEL;
    expect(hear(all)).toMatchObject({ heard: 'started', starts: 1 });
    expect(hear(...all)).toMatchObject({ heard: 'started', starts: 1 });
    expect(hear(all + all)).toMatchObject({ heard: 'passed', starts: 2 });
  });
  it('a running system that keeps talking is one start', () => {
    expect(hear(KERNEL, KERNEL, KERNEL).heard).toBe('started');
  });
  it('a new start after the wires are fixed isn\'t hidden by the noise before it', () => {
    const ear = new BootEar();
    ear.add(Uint8Array.from({ length: 2000 }, (_, i) => 0x80 + (i % 120)), 0);
    expect(ear.heard).toBe('unreadable');
    ear.add(enc.encode('Trying to boot from MMC1'), 5000);
    expect(ear.heard).toBe('talking');
  });
});
