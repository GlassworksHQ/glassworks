import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadNote, parseSample, startSampler, summarize } from '../lib/load.mjs';

// The shape of LOAD_CMD's output on CI's API 29 emulator (made-up numbers).
const sample = (memAvail, swapFree, cpu, mem, tabRss = []) => [
  '==meminfo',
  'MemTotal:        4028000 kB',
  `MemAvailable:    ${memAvail} kB`,
  'SwapTotal:       1048576 kB',
  `SwapFree:        ${swapFree} kB`,
  '==cpu',
  `some avg10=1.00 avg60=0.50 avg300=0.10 total=${cpu}`,
  '==memory',
  `some avg10=0.00 avg60=0.00 avg300=0.00 total=${mem}`,
  `full avg10=0.00 avg60=0.00 avg300=0.00 total=${Math.floor(mem / 2)}`,
  '==io',
  'some avg10=0.00 avg60=0.00 avg300=0.00 total=1000',
  'full avg10=0.00 avg60=0.00 avg300=0.00 total=500',
  '==ps',
  '  RSS ARGS',
  '204800 dev.glassworks.engine.vitro.test',
  '102400 dev.glassworks.engine.vitro.test:gpu_disable_art_image_',
  ...tabRss.map((kb, i) => `${kb} dev.glassworks.engine.vitro.test:sandboxed_tab_disable_art_image_${i}`),
  '  4096 /system/bin/surfaceflinger',
].join('\n');

test('a sample reads memory, swap, the pressure totals and the content processes', () => {
  const s = parseSample(sample(1500000, 1000000, 7000, 3000, [100000, 150000]));
  assert.deepEqual(s, {
    memAvailableKb: 1500000, swapUsedKb: 48576, cpuSome: 7000, memSome: 3000, memFull: 1500, ioSome: 1000, ioFull: 500,
    tabs: 2, tabsRssKb: 250000,
  });
});

test('a kernel without PSI, or a part missing, reads null', () => {
  const s = parseSample('==meminfo\nMemAvailable: 100 kB\n==cpu\n==memory\n==io\n');
  assert.equal(s.cpuSome, null);
  assert.equal(s.memSome, null);
  assert.equal(s.swapUsedKb, null);
  assert.equal(s.tabs, null);
  assert.equal(parseSample('').memAvailableKb, null);
});

test("a screen's load: stall shares from the first and last totals, the worst memory and the most content processes", () => {
  const at = (t, text) => ({ at: t, ...parseSample(text) });
  const load = summarize([
    at(0, sample(2000000, 1048576, 0, 0, [])),
    at(2000, sample(600000, 900000, 1000000, 200000, Array(12).fill(120000))),
    at(10000, sample(900000, 950000, 5000000, 1000000, Array(10).fill(110000))),
  ]);
  assert.deepEqual(load, {
    ms: 10000, samples: 3, cpuSome: 0.5, memSome: 0.1, memFull: 0.05, ioSome: 0,
    memAvailableMinMb: 586, swapUsedMaxMb: 145, tabsMax: 12, tabsRssMaxMb: 1406,
  });
  assert.equal(loadNote('b140', load),
    'b140 vitro load over 10 s: stalled on CPU 50%, on memory 10% (all tasks 5%), on I/O 0%; memory available down to 586 MB, ' +
    'swap up to 145 MB; up to 12 content processes holding 1406 MB');
  assert.equal(summarize([at(0, sample(1, 1, 0, 0))]), null);
  // The emulator restarted mid-screen: its totals start again from 0, which gives no share rather than a negative one.
  const restarted = summarize([at(0, sample(2000000, 1048576, 9000000, 4000000)), at(5000, sample(2000000, 1048576, 1000, 0))]);
  assert.equal(restarted.cpuSome, null);
  assert.equal(restarted.memSome, null);
  assert.equal(restarted.ioSome, 0);
  assert.equal(loadNote('b140', null), 'b140 vitro load: not sampled');
});

test('the sampler samples at once, then on its timer, skips failed reads, and samples once more at the end', async (t) => {
  // The test turns the timer itself: how many samples there are doesn't depend on how busy the machine is.
  t.mock.timers.enable({ apis: ['setInterval'] });
  const reads = () => new Promise((r) => setImmediate(r));
  let clock = 0;
  let n = 0;
  const read = async () => {
    n++;
    if (n === 2) throw new Error('adb restarting');
    return sample(1000000 - n, 1048576, n * 1000, 0);
  };
  const s = startSampler(read, { everyMs: 5, now: () => (clock += 1000) });
  await reads();
  assert.equal(n, 1, 'one at once');
  for (let i = 0; i < 3; i++) {
    t.mock.timers.tick(5);
    await reads();
  }
  assert.equal(n, 4, 'one each time the timer fires, a failed one too');
  const load = await s.stop();
  assert.equal(n, 5, 'and one at the end');
  assert.equal(load.samples, 4, 'the failed one is skipped');
  t.mock.timers.tick(50);
  await reads();
  assert.equal(n, 5, 'no sample after stop');
});
