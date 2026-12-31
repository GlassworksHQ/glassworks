// Whether Android prepared the app for a fast start (fastStart.ts, issue 4769): what the APK lists, what the device names,
// and the three answers. Made-up dex files and devices; the measured numbers are the real ones.
import { execFileSync, spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { JOB_MS, MEASURED, MEASURED_BAD, TIMES, apkIsa, canJudge, compileFilter, jobCommand, listedCode, prepare, readFastStart, type FastStartJob } from '../src/fastStart';
import { fakeApk, zip } from './fakes';

const APP = { package: 'dev.example.app', activity: 'dev.example.app/.Main' };
const enc = new TextEncoder();

/** A dex with one class: `direct` and `virtual`, the size in code units of each of its methods (0: no code, as an abstract one). */
function dex(direct: number[], virtual: number[], methodIds = direct.length + virtual.length): Uint8Array {
  const uleb = (n: number): number[] => (n < 0x80 ? [n] : [(n & 0x7f) | 0x80, ...uleb(n >>> 7)]);
  const code = 112 + 32, units = [...direct, ...virtual];
  const at: number[] = [];
  let end = code;
  for (const n of units) { at.push(n ? end : 0); if (n) end += 16 + n * 2; }
  let next = 0;
  // one static field, so the walk has fields to pass
  const list = (n: number) => Array.from({ length: n }, (_, i) => [...uleb(i ? 1 : next), 1, ...uleb(at[next + i]!)]).flat();
  const first = list(direct.length);
  next += direct.length;
  const data = [1, 0, ...uleb(direct.length), ...uleb(virtual.length), 0, 1, ...first, ...list(virtual.length)];
  const out = new Uint8Array(end + data.length);
  const dv = new DataView(out.buffer);
  dv.setUint32(0x58, methodIds, true);
  dv.setUint32(0x60, 1, true);
  dv.setUint32(0x64, 112, true);
  dv.setUint32(112 + 24, end, true);
  units.forEach((n, i) => { if (n) dv.setUint32(at[i]! + 12, n, true); });
  out.set(data, end);
  return out;
}

/** A baseline profile, in ART's format for Android 9 to 11: each dex file's hot methods. */
async function profile(parts: { name: string; hot: number[]; methods: number; types?: number; cache?: number }[], version = '010'): Promise<Uint8Array> {
  const u16 = (n: number) => [n & 0xff, n >> 8], u32 = (n: number) => [...u16(n & 0xffff), ...u16(n >>> 16)];
  const heads = parts.flatMap((p) => [...u16(p.name.length), ...u16(p.types ?? 0), ...u32(p.hot.length * 4), ...u32(0), ...u32(p.methods), ...enc.encode(p.name)]);
  const bodies = parts.flatMap((p) => [...p.hot.flatMap((m, i) => [...u16(m - (p.hot[i - 1] ?? 0)), ...u16(p.cache ?? 0)]), ...Array<number>((p.types ?? 0) * 2 + Math.ceil((p.methods * 2) / 8)).fill(0)]);
  const raw = Uint8Array.from([...heads, ...bodies]);
  const packed = new Uint8Array(await new Response(new Blob([raw]).stream().pipeThrough(new CompressionStream('deflate'))).arrayBuffer());
  return Uint8Array.from([...enc.encode(`pro\0${version}\0`), parts.length, ...u32(raw.length), ...u32(packed.length), ...packed]);
}

describe('what the APK lists', () => {
  it('adds up the code of the listed methods, over every dex file, and nothing else', async () => {
    const apk = zip([
      ['classes.dex', dex([10, 0, 30], [400, 50])],
      ['classes2.dex', dex([7], [1000])],
      ['classes3.dex', dex([9999], [])], // nothing of it is listed
      ['assets/dexopt/baseline.prof', await profile([{ name: 'classes.dex', hot: [0, 1, 4], methods: 5, types: 3 }, { name: 'classes2.dex', hot: [1], methods: 2 }, { name: 'classes3.dex', hot: [], methods: 1 }])],
    ]);
    // methods 0, 1 (no code) and 4 of the first, 1 of the second, two bytes for each unit
    expect(await listedCode(apk)).toEqual({ bytes: (10 + 50 + 1000) * 2, methods: 4 });
    expect(await prepare(apk)).toEqual({ bytes: apk.length, listed: 2120 });
  });

  it('reads nothing into an APK without a list, in another format, for other code, or cut short', async () => {
    const code: [string, Uint8Array] = ['classes.dex', dex([10], [20])];
    const listed = await profile([{ name: 'classes.dex', hot: [0], methods: 2 }]);
    const bad: [string, Uint8Array][][] = [
      [code],
      [code, ['assets/dexopt/baseline.prof', await profile([{ name: 'classes.dex', hot: [0], methods: 2 }], '015')]],
      [code, ['assets/dexopt/baseline.prof', await profile([{ name: 'classes.dex', hot: [0], methods: 3 }])]],
      [code, ['assets/dexopt/baseline.prof', await profile([{ name: 'classes9.dex', hot: [0], methods: 2 }])]],
      [code, ['assets/dexopt/baseline.prof', await profile([{ name: 'classes.dex', hot: [0], methods: 2, cache: 1 }])]],
      [code, ['assets/dexopt/baseline.prof', listed.subarray(0, listed.length - 6)]],
      [['classes.dex', code[1].subarray(0, code[1].length - 4)], ['assets/dexopt/baseline.prof', listed]],
    ];
    for (const [i, files] of bad.entries()) {
      const apk = zip(files);
      await expect(listedCode(apk), String(i)).rejects.toThrow();
      expect(await prepare(apk)).toEqual({ bytes: apk.length }); // and never fails an install
    }
    expect(await prepare(new Uint8Array([1, 2, 3]))).toEqual({ bytes: 3 });
  });

  it('knows the version of the APK too', async () => {
    const apk = fakeApk(APP.package, { versionCode: 10_252 });
    expect(await prepare(apk)).toEqual({ bytes: apk.length, code: 10_252 });
  });
});

describe('the compile state Android names', () => {
  const block = (pkg: string, line: string) => `  [${pkg}]\n    path: /data/app/${pkg}-Ab12==/base.apk\n      ${line}\n`;
  const dump = (line: string) => `Dexopt state:\n${block('com.android.other', 'arm: [status=verify] [reason=install]')}${block(APP.package, line)}${block('com.android.third', 'arm: [status=everything] [reason=unknown]')}`;
  it.each([
    ['Android 9 to 13', 'arm: [status=speed-profile] [reason=unknown]', 'arm', 'speed-profile'],
    ['Android 14', 'arm64: [status=verify] [reason=install] [primary-abi]', 'arm64', 'verify'],
    ['Android 8.1, over two lines', `arm64: /data/app/x/oat/arm64/base.odex[status=kOatUpToDate,\n      compilation_filter=speed-profile]\n      known secondary dex files:\n        /data/x.jar\n          arm64: /x[status=kOatUpToDate, compilation_filter=quicken]`, 'arm64', 'speed-profile'],
    ['the other processor type\'s', 'arm: [status=verify] [reason=install]\n      arm64: [status=speed-profile] [reason=install]', 'arm64', 'speed-profile'],
    ['only the other processor type', 'arm: [status=speed-profile] [reason=install]', 'arm64', undefined],
    ['Android 8.1, out of date', 'arm64: /x[status=kOatBootImageOutOfDate, compilation_filter=speed-profile]', 'arm64', undefined],
    ['Android 8.1, two that differ', 'arm64: /a[status=kOatUpToDate, compilation_filter=verify] /b[status=kOatUpToDate, compilation_filter=speed-profile]', 'arm64', undefined],
    ['Android 7', 'arm64: [compilation_filter=speed-profile, status=kOatUpToDate]', 'arm64', undefined],
  ] as const)('%s', (_, line, isa, want) => {
    expect(compileFilter(dump(line), APP.package, isa)).toBe(want);
  });
  /** As Android 8.1 prints it (AOSP IndentingPrintWriter, 120 columns): each line is cut at its width, wherever that is. */
  const printed = (pkg: string, dir: string, indent: number) => {
    const line = (n: number, s: string) => {
      const width = 120 - n;
      return Array.from({ length: Math.ceil(s.length / width) }, (_, i) => `${' '.repeat(n)}${s.slice(i * width, (i + 1) * width)}\n`).join('');
    };
    const one = (p: string, filter: string) => `${line(indent - 4, `[${p}]`)}${line(indent - 2, `path: /data/app/${p}-${dir}/base.apk`)}${line(indent, `arm64: /data/app/${p}-${dir}/oat/arm64/base.odex[status=kOatUpToDate, compilation_filter=${filter}]`)}`;
    return `Dexopt state:\n${one('com.android.other', 'quicken')}${one(pkg, 'speed-profile')}${one('com.android.third', 'verify')}`;
  };
  const DIR = 'AbCdEfGhIjKlMnOpQrStUv=='; // as long as Android makes it
  it('Android 8.1 with the names of the panels that run it: the Dahua\'s is cut inside a word, the NSPanel Pro 120\'s between two', () => {
    const dahua = 'dev.glassworks.dahua_vth5341g', pro = 'dev.glassworks.nspanel_pro_120';
    expect(printed(dahua, DIR, 6)).toContain('kOatUpToDate, c\n      ompilation_filter=');
    expect(printed(pro, DIR, 6)).toContain('kOatUpToDate, \n      compilation_filter=');
    for (const pkg of [dahua, pro]) expect(compileFilter(printed(pkg, DIR, 6), pkg, 'arm64')).toBe('speed-profile');
  });
  it('Android 8.1 with a name of any length up to a full line', () => {
    for (let n = 1; n < 108; n++) for (const indent of [4, 6, 8]) {
      const pkg = `dev.${'x'.repeat(n)}`;
      expect(compileFilter(printed(pkg, DIR, indent), pkg, 'arm64'), `${n} at ${indent}`).toBe('speed-profile');
    }
  });
  it('an app that isn\'t listed', () => { expect(compileFilter(dump('x'), 'dev.example', 'arm')).toBeUndefined(); });
});

describe('the limits', () => {
  it('have every measured good value above, and every bad one below, with a gap that decides nothing', () => {
    for (const m of MEASURED) {
      expect(m.compiled / m.listed).toBeGreaterThan(TIMES.prepared * 1.5);
      expect((m.compiled / m.listed).toFixed(1)).toBe(m.times.toFixed(1));
    }
    for (const m of MEASURED_BAD) expect(m.compiled / m.listed).toBeLessThan(TIMES.notPrepared);
    expect(TIMES.prepared).toBeGreaterThan(TIMES.notPrepared);
  });
});

/** An Android 11 panel, whose job runs for `polls` looks. Any field of it can be another one. */
function device(o: { polls?: number; uptime?: number; bytes?: number; compiled?: number | string; filter?: string; abi?: string; path?: string; log?: string; gone?: RegExp; silent?: RegExp; ended?: string; code?: number | null } = {}) {
  const cmds: string[] = [];
  let polls = o.polls ?? 0;
  const isa = ({ 'armeabi-v7a': 'arm', x86_64: 'x86_64', x86: 'x86' } as Record<string, string>)[o.abi ?? ''] ?? 'arm64'; // where this device keeps it
  const dir = o.path ?? '/data/app/~~Ab1_==/dev.example.app-Cd2-==';
  const answer = (cmd: string): string => {
    if (cmd === jobCommand(4242)) return `${polls-- > 0 ? 'running' : o.ended ?? 'none: cat: /proc/4242/cmdline: No such file or directory'}\n${o.uptime ?? 500.25} 1900.10\n`;
    if (cmd === `dumpsys package ${APP.package}`) return `  Package [${APP.package}] (1a2b3c):\n    primaryCpuAbi=${o.abi ?? 'arm64-v8a'}\n${o.code === null ? '' : `    versionCode=${o.code ?? 10_252} minSdk=24\n`}`;
    if (cmd === `pm path ${APP.package}`) return `package:${dir}/base.apk\n`;
    if (cmd === `stat -c %s ${dir}/base.apk 2>/dev/null`) return `${o.bytes ?? 116_000_000}\n`;
    if (cmd === `stat -c %s ${dir}/oat/${isa}/base.odex 2>/dev/null`) return typeof o.compiled === 'string' ? o.compiled : `${o.compiled ?? 41_547_160}\n`;
    if (cmd === 'dumpsys package dexopt') return `Dexopt state:\n  [${APP.package}]\n    path: ${dir}/base.apk\n      ${isa}: [status=${o.filter ?? 'speed-profile'}] [reason=unknown]\n`;
    if (cmd === 'logcat -d -s Kiln') return o.log ?? '--------- beginning of main\n12-31 10:00:00.000  4242  4242 I Kiln    : compile 4242: Success\n';
    throw new Error(`not a read this check makes: ${cmd}`);
  };
  const p = {
    run: async (cmd: string, signal?: AbortSignal) => {
      cmds.push(cmd);
      if (o.gone?.test(cmd)) throw new Error('the device was disconnected');
      if (o.silent?.test(cmd)) return new Promise<never>((_, no) => { signal?.addEventListener('abort', () => { no(signal.reason as Error); }); });
      return { out: answer(cmd), code: 0 };
    },
    push: async () => { throw new Error('this check only reads'); },
  } as PanelShell;
  return { p, cmds };
}
const job = (o: Partial<FastStartJob> = {}): FastStartJob => ({ app: APP, sdk: 30, isa: 'arm64', at: 0, pid: 4242, uptime: 400, want: Promise.resolve({ bytes: 116_000_000, code: 10_252, listed: 6_707_968 }), ...o });
/** The clock runs only as far as the check sleeps, except for its own limits on one read. */
const clock = () => { let t = 0; const sleep = async (ms: number) => { if (ms === 20_000) return new Promise<void>((r) => { setTimeout(r, 30); }); t += ms; }; return { sleep, now: () => t }; };
const look = (d: ReturnType<typeof device>, j = job(), going?: () => boolean) => readFastStart(d.p, j, { ...clock(), ...(going ? { going } : {}) });

describe('what Android prepared', () => {
  it('waits for the job, then says yes for a good one', async () => {
    const d = device({ polls: 3 });
    expect(await look(d)).toEqual({ state: 'yes', log: 'fast start: prepared (API 30, arm64, speed-profile, 41547160 bytes compiled of 6707968 listed, 6.2 times)' });
    expect(d.cmds.filter((c) => c === jobCommand(4242))).toHaveLength(4);
  });

  it('says no only when the job ended, the app is Kiln\'s, and next to nothing was compiled, whatever Android says of it', async () => {
    const bad = { compiled: 564_000 };
    expect(await look(device(bad))).toMatchObject({ state: 'no', log: expect.stringMatching(/^fast start: not prepared \(API 30, arm64, speed-profile, 564000 bytes/) });
    expect(await look(device({ ...bad, filter: 'verify' }))).toMatchObject({ state: 'no' });
    // and each of those not sure
    expect(await look(device({ ...bad, bytes: 116_000_001 }))).toMatchObject({ state: 'unknown', log: expect.stringMatching(/isn't the one Kiln installed/) });
    expect(await look(device({ ...bad, uptime: 12 }))).toMatchObject({ state: 'unknown' }); // the panel restarted, and the job with it
    expect(await look(device(bad), job({ pid: undefined, uptime: undefined }))).toMatchObject({ state: 'unknown' });
    expect(await look(device({ ...bad, polls: 1e9 }))).toMatchObject({ state: 'unknown', log: expect.stringMatching(/still running/) });
  });

  it('a device that restarted since is never one whose job ended, however long it has been on again', async () => {
    const bad = { compiled: 564_000 };
    // the job started 120 s after a start of the device; Kiln looks `after` seconds later
    const later = (after: number, uptime: number) => readFastStart(device({ ...bad, uptime }).p, job({ uptime: 120 }), { ...clock(), now: () => after * 1000 });
    for (const [after, uptime] of [[320, 300], [600, 590], [3600, 3599], [3600, 100]] as const) expect((await later(after, uptime)).state, `${uptime} s on after ${after} s`).toBe('unknown');
    for (const after of [0, 320, 3600]) expect((await later(after, after + 120)).state, `on all the time, ${after} s`).toBe('no');
  });

  it('tells a job that ended from one it isn\'t allowed to see: that one could still be running', async () => {
    const bad = { compiled: 564_000 };
    for (const ended of ['other', 'none: cat: read error: No such process']) expect((await look(device({ ...bad, ended }))).state, ended).toBe('no');
    for (const ended of ['none: cat: /proc/4242/cmdline: Permission denied', 'none: ', '']) {
      expect(await look(device({ ...bad, ended })), ended).toMatchObject({ state: 'unknown', log: expect.stringMatching(/can't be read/) });
    }
  });

  it.runIf(existsSync('/proc/self/cmdline'))('asks a real shell so', async () => {
    const ask = (pid: number) => execFileSync('sh', ['-c', jobCommand(pid)], { encoding: 'utf8' }).split('\n');
    const running = spawn('sh', ['-c', 'sleep 30; log -t Kiln "compile"']);
    try { await expect.poll(() => ask(running.pid!)[0]).toBe('running'); } finally { running.kill(); }
    expect(ask(process.pid)[0]).toBe('other');
    expect(ask(4_194_305)).toEqual([expect.stringMatching(/^none: .*No such file/), expect.stringMatching(/^\d+\.\d+ /), '']);
  });

  it('an app of the same size but another version isn\'t the one Kiln installed', async () => {
    for (const compiled of [564_000, 41_547_160]) expect(await look(device({ compiled, code: 10_300 }))).toMatchObject({ state: 'unknown', log: expect.stringMatching(/isn't the version Kiln installed/) });
    expect((await look(device({ code: 10_300 }), job({ want: Promise.resolve({ bytes: 116_000_000, listed: 6_707_968 }) }))).state).toBe('yes'); // the APK's isn't known
  });

  it('never says no without both versions', async () => {
    const compiled = 564_000, log = expect.stringMatching(/version can't be read/);
    expect(await look(device({ compiled, code: null }))).toMatchObject({ state: 'unknown', log });
    expect(await look(device({ compiled }), job({ want: Promise.resolve({ bytes: 116_000_000, listed: 6_707_968 }) }))).toMatchObject({ state: 'unknown', log });
  });

  it('says when the device was short of memory, by this job\'s own line only', async () => {
    const line = (pid: number) => `12-31 10:00:00.000  ${pid}  ${pid} I Kiln    : compile ${pid}: skipped, low memory\n`;
    expect(await look(device({ compiled: 400_000, log: line(4242) }))).toMatchObject({ state: 'no', why: 'memory' });
    expect((await look(device({ compiled: 400_000, log: line(4000) }))).why).toBeUndefined();
    expect(await look(device({ compiled: 400_000, gone: /logcat/ }))).toMatchObject({ state: 'no' }); // only the reason is missing
  });

  it('between the limits, and at odds with itself, it couldn\'t check', async () => {
    const listed = 6_707_968;
    for (const [times, want] of [[0, 'no'], [1.65, 'no'], [2, 'no'], [2.1, 'unknown'], [3.9, 'unknown'], [4, 'yes'], [18, 'yes']] as const) {
      expect((await look(device({ compiled: Math.ceil(listed * times) - (times === 2 ? 1 : 0) }))).state, `${times} times`).toBe(want);
    }
    expect(await look(device({ filter: 'verify' }))).toMatchObject({ state: 'unknown' }); // big, and not compiled?
    expect(await look(device({ filter: '' }))).toMatchObject({ state: 'unknown' });
    expect(await look(device({ filter: 'speed' }))).toMatchObject({ state: 'yes' }); // all of it, not only the list
  });

  it('judges only an Android version and processor type with a measured good value, and doesn\'t even wait for others', async () => {
    for (const sdk of [24, 26, 28, 31, 33, 34, 35]) {
      const d = device({ polls: 5 });
      expect((await look(d, job({ sdk }))).state, `API ${sdk}`).toBe('unknown');
      expect(d.cmds).toEqual([]);
    }
    // Android 11 with a 32-bit app isn't measured, Android 10 with one is, and with a 64-bit one again isn't
    for (const o of [{ isa: 'arm' }, { isa: undefined }, { sdk: 29 }] as const) {
      const d = device();
      expect((await look(d, job(o))).state, JSON.stringify(o)).toBe('unknown');
      expect(d.cmds).toEqual([]);
    }
    expect((await look(device({ abi: 'armeabi-v7a' }), job({ sdk: 29, isa: 'arm' }))).state).toBe('yes');
    // nor one that Android runs as another type than its APK is for
    for (const abi of ['armeabi-v7a', 'x86_64', 'x86', 'null']) for (const compiled of [41_547_160, 564_000]) expect((await look(device({ abi, compiled }))).state, abi).toBe('unknown');
  });

  it('knows before it looks whether it can ever tell: by the Android version and what the APK is built for', () => {
    const apk = (...abis: string[]) => zip([['classes.dex', dex([1], [])], ...abis.map((a): [string, Uint8Array] => [`lib/${a}/libx.so`, enc.encode('x')])]);
    expect(apkIsa(apk('arm64-v8a'))).toBe('arm64');
    expect(apkIsa(apk('armeabi-v7a'))).toBe('arm');
    for (const none of [apk(), apk('x86_64'), apk('arm64-v8a', 'armeabi-v7a'), new Uint8Array([1, 2, 3])]) expect(apkIsa(none)).toBeUndefined();
    for (const m of MEASURED) expect(canJudge(m)).toBe(true);
    for (const o of [{ sdk: 34, isa: 'arm64' }, { sdk: 30, isa: 'arm' }, { sdk: 29, isa: 'arm64' }, { sdk: 30 }] as const) expect(canJudge(o)).toBe(false);
  });

  it('couldn\'t check when the APK lists nothing to go by', async () => {
    for (const listed of [undefined, 0, 5_724]) {
      const d = device({ compiled: 100 });
      expect((await look(d, job({ want: Promise.resolve({ bytes: 116_000_000, listed }) }))).state).toBe('unknown');
      expect(d.cmds).toEqual([]);
    }
  });

  it('couldn\'t check when a read gives nothing, never answers, or the cable is out: at any of them, and without an error', async () => {
    expect((await look(device({ compiled: '' }))).state).toBe('unknown');
    expect((await look(device({ compiled: 'Permission denied\n' }))).state).toBe('unknown');
    for (const read of [/^f=\/proc/, /^dumpsys package dev/, /^pm path/, /base\.apk 2/, /base\.odex/, /dexopt$/]) {
      expect((await look(device({ gone: read }))).state, `gone at ${read.source}`).toBe('unknown');
      expect((await look(device({ silent: read }))).state, `silent at ${read.source}`).toBe('unknown');
    }
  });

  it('puts nothing of the device\'s answer into a command that isn\'t a plain path', async () => {
    const d = device({ path: '/data/app/x$(reboot)' });
    expect(await look(d)).toMatchObject({ state: 'unknown' });
    expect(d.cmds.some((c) => c.includes('reboot'))).toBe(false);
  });

  it('stops asking once nobody waits, and after the longest the job can take', async () => {
    let n = 0;
    const left = device({ polls: 1e9 });
    expect((await look(left, job(), () => n++ < 3)).state).toBe('unknown');
    expect(left.cmds).toHaveLength(3);
    const long = device({ polls: 1e9 });
    await look(long);
    expect(long.cmds.length).toBeLessThanOrEqual(JOB_MS / 10_000 + 2);
  });
});
