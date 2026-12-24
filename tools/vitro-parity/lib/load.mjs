// How loaded the emulator was while Vitro drew one device-parity screen (device.mjs): the kernel's pressure stall
// counters (PSI: the time some task waited on the CPU, on memory or on I/O), the memory left and the swap in use, and
// the GeckoView content processes alive with their resident memory. A screen whose islands never draw within the wait
// (#1442's apexcharts screen) says here whether the emulator ran out of memory, of CPU, or neither.
//
// Touches: nothing itself. [LOAD_CMD] is the read-only shell command device.mjs runs over adb (as root, which the run
// already restarts adbd as): it only reads /proc. The parsing is pure: test/load.test.mjs runs it without an emulator.

/** The command one sample runs: /proc/meminfo, the three pressure files, and every process's resident size and name. */
export const LOAD_CMD =
  'echo ==meminfo; cat /proc/meminfo; for p in cpu memory io; do echo ==$p; cat /proc/pressure/$p 2>/dev/null; done; echo ==ps; ps -A -o RSS,ARGS';

/** How often device.mjs samples while Vitro draws a screen. */
export const LOAD_SAMPLE_MS = 2000;

/** The GeckoView content processes (one per island page, and HA's page on the web side). */
const TAB = /:sandboxed_tab/;

/**
 * One sample ([LOAD_CMD]'s output) as numbers: `memAvailableKb`, `swapUsedKb`, the pressure totals in µs
 * (`cpuSome`, `memSome`, `memFull`, `ioSome`, `ioFull`; null when the kernel has no PSI), and the content processes
 * (`tabs`, `tabsRssKb`). Unknown or missing parts are null.
 */
export function parseSample(text) {
  const parts = {};
  let key = null;
  for (const line of String(text || '').split('\n')) {
    const m = /^==(\w+)\s*$/.exec(line);
    if (m) { key = m[1]; parts[key] = []; continue; }
    if (key) parts[key].push(line);
  }
  const mem = {};
  for (const l of parts.meminfo || []) {
    const m = /^(\w+):\s+(\d+)\s*kB/.exec(l);
    if (m) mem[m[1]] = Number(m[2]);
  }
  const psi = (lines, kind) => {
    for (const l of lines || []) {
      const m = new RegExp(`^${kind}\\b.*\\btotal=(\\d+)`).exec(l);
      if (m) return Number(m[1]);
    }
    return null;
  };
  let tabs = null;
  let tabsRssKb = null;
  if (parts.ps) {
    tabs = 0;
    tabsRssKb = 0;
    for (const l of parts.ps) {
      const m = /^\s*(\d+)\s+(.*)$/.exec(l);
      if (m && TAB.test(m[2])) { tabs++; tabsRssKb += Number(m[1]); }
    }
  }
  return {
    memAvailableKb: mem.MemAvailable ?? null,
    swapUsedKb: mem.SwapTotal != null && mem.SwapFree != null ? mem.SwapTotal - mem.SwapFree : null,
    cpuSome: psi(parts.cpu, 'some'),
    memSome: psi(parts.memory, 'some'),
    memFull: psi(parts.memory, 'full'),
    ioSome: psi(parts.io, 'some'),
    ioFull: psi(parts.io, 'full'),
    tabs,
    tabsRssKb,
  };
}

/**
 * What [samples] ([{at: epoch ms, ...parseSample}], in order, the first taken as the screen began) say of the screen:
 * how long it ran (`ms`), the share of that time some task stalled on the CPU, on memory and on I/O (`cpuSome`,
 * `memSome`, `memFull`, `ioSome`: 0 to 1, from the first and last counters; null when a counter went down, as it does
 * when the emulator restarts), the least memory available and the most
 * swap in use (MB), and the most content processes alive with the most resident memory they held together (MB). Null
 * with fewer than two samples.
 */
export function summarize(samples) {
  const s = (samples || []).filter(Boolean);
  if (s.length < 2) return null;
  const first = s[0];
  const last = s[s.length - 1];
  const ms = last.at - first.at;
  // A total that went down started again (the emulator restarted mid-screen): no share, rather than a negative one.
  const share = (k) => (first[k] == null || last[k] == null || ms <= 0 || last[k] < first[k] ? null : round((last[k] - first[k]) / 1000 / ms, 3));
  const mb = (kb) => (kb == null ? null : Math.round(kb / 1024));
  const pick = (k, f) => { const v = s.map((x) => x[k]).filter((x) => x != null); return v.length ? f(...v) : null; };
  return {
    ms,
    samples: s.length,
    cpuSome: share('cpuSome'),
    memSome: share('memSome'),
    memFull: share('memFull'),
    ioSome: share('ioSome'),
    memAvailableMinMb: mb(pick('memAvailableKb', Math.min)),
    swapUsedMaxMb: mb(pick('swapUsedKb', Math.max)),
    tabsMax: pick('tabs', Math.max),
    tabsRssMaxMb: mb(pick('tabsRssKb', Math.max)),
  };
}

const round = (x, d) => Math.round(x * 10 ** d) / 10 ** d;

/** One log line for [load] ([summarize]) of screen [id]. */
export function loadNote(id, load) {
  if (!load) return `${id} vitro load: not sampled`;
  const pct = (x) => (x == null ? '-' : `${Math.round(x * 100)}%`);
  const n = (x, u = '') => (x == null ? '-' : `${x}${u}`);
  return `${id} vitro load over ${Math.round(load.ms / 1000)} s: stalled on CPU ${pct(load.cpuSome)}, on memory ${pct(load.memSome)} ` +
    `(all tasks ${pct(load.memFull)}), on I/O ${pct(load.ioSome)}; memory available down to ${n(load.memAvailableMinMb, ' MB')}, ` +
    `swap up to ${n(load.swapUsedMaxMb, ' MB')}; up to ${n(load.tabsMax)} content processes holding ${n(load.tabsRssMaxMb, ' MB')}`;
}

/**
 * Samples [read] (an async function returning [LOAD_CMD]'s output) every [everyMs] until [stop]: the first sample at
 * once. A failed read (the emulator restarting) is skipped. [now] is the clock (tests).
 */
export function startSampler(read, { everyMs = LOAD_SAMPLE_MS, now = Date.now } = {}) {
  const samples = [];
  let busy = false;
  let stopped = false;
  const take = async () => {
    if (busy || stopped) return;
    busy = true;
    try {
      const text = await read();
      if (!stopped) samples.push({ at: now(), ...parseSample(text) });
    } catch { /* skipped */ }
    busy = false;
  };
  const first = take();
  const timer = setInterval(take, everyMs);
  if (timer.unref) timer.unref();
  return {
    /** Takes one last sample, stops, and returns [summarize] of them all. */
    async stop() {
      clearInterval(timer);
      await first;
      while (busy) await new Promise((r) => setTimeout(r, 20));
      await take();
      stopped = true;
      return summarize(samples);
    },
  };
}
