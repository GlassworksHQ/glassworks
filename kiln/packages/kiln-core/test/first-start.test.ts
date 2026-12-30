// How long Kiln waits for a panel's first start: six minutes of Android starting, never the person's own time.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { InstallFlow, StartupUnconfirmed } from '../src';

const SEC = 1000, MIN = 60 * SEC;
beforeEach(() => { vi.useFakeTimers({ now: 0 }); });
afterEach(() => { vi.useRealTimers(); });

interface Panel {
  /** This browser was allowed before, so it finds the panel without a pick, from `on` on. */
  known?: boolean;
  on?: number;
  /** How long after each ask the person picks it. Without it, nobody does. */
  picks?: number;
  /** When Android says it has started. */
  booted: number;
  /** The panel drops its connection after this long, each time, and is off USB for `off`; from `stays` on it doesn't. */
  drops?: number;
  off?: number | (() => number);
  stays?: number;
  /** At this moment the clock stands `by` further at once: the computer slept, or its clock was set. */
  jumps?: { at: number; by: number };
  /** It stays connected and answers no check. */
  mute?: boolean;
}

/** The end of the wait and when it came, how often the person was asked, and how often Android was. */
async function firstStart(o: Panel) {
  const log: string[] = [];
  let asked = 0, reads = 0, back = o.on ?? 0;
  const connect = () => {
    const born = Date.now();
    return {
      run: async () => {
        reads++;
        if (o.mute) throw new DOMException('timed out', 'TimeoutError');
        if (o.drops !== undefined && Date.now() - born >= o.drops && Date.now() < (o.stays ?? Infinity)) { back = Date.now() + (typeof o.off === 'function' ? o.off() : o.off ?? 0); throw new Error('gone'); }
        return { out: Date.now() >= o.booted ? '1\n' : '\n', code: 0 };
      },
      close: async () => {},
    };
  };
  const flow = new InstallFlow({} as never, {
    key: {},
    devices: { knownAdb: async () => (o.known && Date.now() >= back ? connect() : undefined), requestAdb: async () => connect() },
  } as never, {
    log: (l: string) => { log.push(l); }, progress: () => {}, partition: () => {},
    ask: (_: string, request: () => Promise<unknown>) => {
      asked++;
      return new Promise((resolve) => { if (o.picks !== undefined) setTimeout(() => { resolve(request()); }, o.picks); });
    },
  } as never);
  let end: { how: 'connected' | 'unconfirmed' | string; at: number } | undefined;
  flow.connectAdb().then(
    () => { end = { how: 'connected', at: Date.now() }; },
    (e: unknown) => { end = { how: e instanceof StartupUnconfirmed ? 'unconfirmed' : String(e), at: Date.now() }; },
  );
  for (let i = 0; i < 40 * 60 && !end; i++) {
    await vi.advanceTimersByTimeAsync(SEC);
    if (o.jumps && i === o.jumps.at / SEC) vi.setSystemTime(Date.now() + o.jumps.by);
  }
  return { how: end?.how ?? 'still waiting', at: end?.at ?? Date.now(), asked, reads, log };
}

describe('the first start after an install', () => {
  it.each([1, 7, 30])('picked after %i minutes, a panel that has started is connected', async (min) => {
    const r = await firstStart({ picks: min * MIN, booted: 90 * SEC });
    expect(r).toMatchObject({ how: 'connected', asked: 1 });
    expect(r.reads).toBeGreaterThan(0); // Android was asked, not only the clock
    expect(r.log.join('\n')).not.toMatch(/stopped answering|isn't ready/);
  });

  it('Android that is ready two minutes after a late pick is connected', async () => {
    expect(await firstStart({ picks: 10 * MIN, booted: 12.5 * MIN })).toMatchObject({ how: 'connected', asked: 1 });
  });

  it('picked after 7 minutes while it still starts: it gets its six minutes from there', async () => {
    expect(await firstStart({ picks: 7 * MIN, booted: 12 * MIN })).toMatchObject({ how: 'connected' });
    vi.setSystemTime(0);
    const never = await firstStart({ picks: 7 * MIN, booted: Infinity });
    expect(never.how).toBe('unconfirmed');
    expect(never.at / MIN).toBeCloseTo(13.5, 0);
  });

  it('plugged in again after 7 minutes, a panel this browser knows is connected too', async () => {
    expect(await firstStart({ known: true, on: 7 * MIN, booted: 90 * SEC })).toMatchObject({ how: 'connected' });
  });

  it('nobody picks it: Kiln keeps waiting, and never says that the start failed', async () => {
    expect(await firstStart({ booted: 90 * SEC })).toMatchObject({ how: 'still waiting', asked: 1, reads: 0 });
  });

  it('never finishes starting: it stops after six minutes', async () => {
    const r = await firstStart({ known: true, booted: Infinity });
    expect(r.how).toBe('unconfirmed');
    expect(r.at / MIN).toBeCloseTo(6.25, 0);
    expect(r.log.join('\n')).not.toMatch(/stopped answering/); // it did answer, each time
    expect(r.log.at(-1)).toMatch(/Android isn't ready yet$/);
  });

  it('stays connected and never answers: it stops after six minutes too, and that is what the log says', async () => {
    const r = await firstStart({ known: true, booted: 0, mute: true });
    expect(r.how).toBe('unconfirmed');
    expect(r.at).toBeLessThan(8 * MIN);
    expect(r.log.join('\n')).toMatch(/stopped answering/);
    expect(r.log.join('\n')).not.toMatch(/isn't ready/);
  });

  it.each([[20, 5], [20, 40]])('keeps restarting (%i s on, %i s off): six minutes in all, its time off USB counts too', async (on, off) => {
    const r = await firstStart({ known: true, booted: Infinity, drops: on * SEC, off: off * SEC });
    expect(r.how).toBe('unconfirmed');
    expect(r.at).toBeLessThan(8 * MIN);
  });

  it('keeps restarting on a weak port for five minutes, then is moved to another one: it gets the time to start there', async () => {
    // known to this browser, so it is found again by itself; the move takes four minutes, the start there two and a half
    let moved = false;
    const off = () => { if (moved || Date.now() < 5 * MIN) return 5 * SEC; moved = true; return 4 * MIN; };
    const r = await firstStart({ known: true, drops: 20 * SEC, off, stays: 6 * MIN, booted: 12 * MIN });
    expect(moved).toBe(true);
    expect(r.how).toBe('connected');
  });

  it.each([['in the first seconds', 5], ['between two checks', 60]])('the computer sleeps for an hour %s: the panel is asked after it, and gets its time', async (_, at) => {
    const jumps = { at: at * SEC, by: 60 * MIN };
    expect(await firstStart({ known: true, booted: 0, jumps: { ...jumps, at: 5 * SEC } })).toMatchObject({ how: 'connected' });
    vi.setSystemTime(0);
    expect(await firstStart({ known: true, booted: 63 * MIN, jumps })).toMatchObject({ how: 'connected' });
    vi.setSystemTime(0);
    const never = await firstStart({ known: true, booted: Infinity, jumps });
    expect(never.how).toBe('unconfirmed');
    expect(never.at / MIN).toBeCloseTo(66.25, 0);
  });

  it('the clock is set back an hour: still six minutes, not an hour more', async () => {
    const r = await firstStart({ known: true, booted: Infinity, jumps: { at: 60 * SEC, by: -60 * MIN } });
    expect(r.how).toBe('unconfirmed');
    expect(r.at / MIN).toBeCloseTo(-53.75, 0);
  });

  it('keeps restarting and is off USB for over a minute each time: it gets more time three times, then it stops', async () => {
    const r = await firstStart({ known: true, booted: Infinity, drops: 20 * SEC, off: 100 * SEC });
    expect(r.how).toBe('unconfirmed');
    expect(r.at).toBeGreaterThan(8 * MIN);
    expect(r.at).toBeLessThan(16 * MIN);
  });

  it('picked late for the fourth time, a panel that has started is still asked, and connected', async () => {
    const r = await firstStart({ picks: 7 * MIN, booted: 28 * MIN, drops: 10 * SEC, stays: 28 * MIN });
    expect(r).toMatchObject({ how: 'connected', asked: 4 });
  });

  it('dropped once and picked again late: the time the person took isn\'t counted', async () => {
    const r = await firstStart({ picks: 7 * MIN, booted: 9 * MIN, drops: 30 * SEC });
    expect(r).toMatchObject({ how: 'connected', asked: 2 });
  });
});
