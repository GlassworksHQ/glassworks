// Whether Android really prepared the app for a fast start (issue 4769). An install starts a job on the device
// (compileInBackground) that asks Android to compile the methods the APK lists: its baseline profile, what a start and a
// first dashboard run. Android can answer `Success`, and name the right compile filter, with next to nothing compiled.
//
// The size of what it compiled tells: a multiple of the size those methods have in the APK. Kiln holds the APK it
// installs, so it adds that up itself, and no number has to be kept for each release: from 1.0.9 to 1.3.0-beta.2 the
// list more than doubled, and a fixed size would have been wrong within weeks.
//
// Everything here only reads the device. `docs/research/art-start-path.md` names the panels and how each was measured.
import { axmlAttribute, zipEntry, zipNames } from './apk';
import { answerLines } from './answer';
import type { PanelShell } from '@glassworks/adb';
import type { AppId } from './index';

/** Prepared from this many times the listed code on, and not prepared up to `most`. Between the two, Kiln can't tell. */
export const TIMES = { prepared: 4, notPrepared: 2 } as const;

/**
 * What was measured on real panels, in bytes: `listed` from the release's own APK, `compiled` as the panel had it. Only an
 * Android version and processor type with a good value here is ever judged (canJudge); of any other one Kiln says nothing.
 */
export const MEASURED: readonly { sdk: number; isa: Isa; release: string; listed: number; compiled: number; times: number }[] = [
  { sdk: 27, isa: 'arm64', release: '0.5.1', listed: 3_516_646, compiled: 26_700_000, times: 7.6 }, // 2026-12-19, to 0.1 MB
  { sdk: 29, isa: 'arm', release: '1.3.0-beta.2', listed: 6_924_946, compiled: 44_044_448, times: 6.4 }, // 2026-12-31
  { sdk: 30, isa: 'arm64', release: '1.3.0-beta.2', listed: 6_707_968, compiled: 41_547_160, times: 6.2 }, // 2026-12-31
];
/** And with next to nothing compiled. `listed` of the first is the nearest release's: that one was a test build. */
export const MEASURED_BAD: readonly { sdk: number; isa: Isa; what: string; listed: number; compiled: number }[] = [
  { sdk: 29, isa: 'arm', what: 'a compile that said Success and speed-profile', listed: 3_085_434, compiled: 564_000 }, // 2026-12-04
  { sdk: 27, isa: 'arm64', what: 'never compiled', listed: 3_516_646, compiled: 5_800_000 }, // 2026-12-16
];

/** Below this the list is only what a few libraries bring along (1.0.0 had 92 methods, 6 KB), which says nothing about a start. */
const LISTED_MIN = 1_000_000;

/** What the job needs at most: up to 220 s until there is memory, then the compile, 105 s at the slowest so far for a list half as long as today's; the rest is margin. */
export const JOB_MS = 10 * 60_000;
const POLL_MS = 10_000;
/** One read. `dumpsys` is slow on a panel that is busy compiling. */
const READ_MS = 20_000;

type Isa = 'arm' | 'arm64';
const ISA: Readonly<Record<string, Isa>> = { 'armeabi-v7a': 'arm', 'arm64-v8a': 'arm64' };
/** The filters that compile what the profile lists, or all of it. The others only verify, or run from the APK. */
const COMPILES = new Set(['speed-profile', 'speed', 'everything-profile', 'everything']);

/** What `dumpsys package dexopt` says of each: it starts right after the app's path, or after what was said of the one before. */
const OF_ISA: Readonly<Record<Isa, RegExp>> = {
  arm: /(?:^|\.apk|\])arm:(.*?\](?=(?:arm|arm64|x86|x86_64):)|.*$)/,
  arm64: /(?:^|\.apk|\])arm64:(.*?\](?=(?:arm|arm64|x86|x86_64):)|.*$)/,
};

/** What Kiln installed: the release it must still be, by size and version, and how much code its list names. Without one: it couldn't be read. */
export interface Prepared { bytes: number; code?: number; listed?: number }

/** The job as it was started. `isa`: the processor type the app runs as (none: its APK doesn't tell). `pid` and `uptime`: which process, and how long the device had been on (none: it didn't say). */
export interface FastStartJob { app: AppId; sdk: number; isa?: Isa; at: number; pid?: number; uptime?: number; want: Promise<Prepared> }

/** `memory`: the job gave up because the device was short of it. */
export interface FastStart { state: 'yes' | 'no' | 'unknown'; why?: 'memory'; log: string }

/** Whether Kiln can ever tell on this device: a good value was measured for its Android version and the app's processor type. */
export const canJudge = (job: Pick<FastStartJob, 'sdk' | 'isa'>): boolean => MEASURED.some((m) => m.sdk === job.sdk && m.isa === job.isa);

/** The processor type an APK is built for: one, for every release. None when it has code for several, or none Kiln knows. */
export function apkIsa(apk: Uint8Array): Isa | undefined {
  try {
    const abis = new Set(zipNames(apk).flatMap((n) => /^lib\/([^/]+)\/[^/]+\.so$/.exec(n)?.[1] ?? []));
    const [abi, ...others] = abis;
    return abi && !others.length ? ISA[abi] : undefined;
  } catch { return undefined; }
}

const uleb = (b: Uint8Array, at: { i: number }): number => {
  let out = 0;
  for (let shift = 0; shift < 35; shift += 7) {
    const x = b.at(at.i++);
    if (x === undefined) break;
    out |= (x & 0x7f) << shift;
    if (x < 0x80) return out >>> 0;
  }
  throw new Error('a number in this dex file is broken');
};

/** How many bytes of code each method of a dex file has, by its index. */
function codeSizes(dex: Uint8Array): Map<number, number> {
  const dv = new DataView(dex.buffer, dex.byteOffset, dex.byteLength);
  const out = new Map<number, number>();
  const classes = dv.getUint32(0x60, true), first = dv.getUint32(0x64, true);
  for (let i = 0; i < classes; i++) {
    const data = dv.getUint32(first + i * 32 + 24, true);
    if (!data) continue;
    const at = { i: data };
    const fields = uleb(dex, at) + uleb(dex, at), direct = uleb(dex, at), virtual = uleb(dex, at);
    for (let n = 0; n < fields * 2; n++) uleb(dex, at);
    for (const count of [direct, virtual]) {
      let method = 0;
      for (let n = 0; n < count; n++) {
        method += uleb(dex, at);
        uleb(dex, at);
        const code = uleb(dex, at);
        if (code) out.set(method, dv.getUint32(code + 12, true) * 2);
      }
    }
  }
  return out;
}

/**
 * The size of the code an APK's baseline profile lists, and how many methods those are. The profile is ART's own format
 * for Android 9 to 11 (`010`), which AndroidX puts into every APK whatever Android it is for. Throws on anything else.
 */
export async function listedCode(apk: Uint8Array): Promise<{ bytes: number; methods: number }> {
  const file = await zipEntry(apk, 'assets/dexopt/baseline.prof');
  if (!file) throw new Error('this APK has no baseline profile');
  const head = new TextDecoder('latin1').decode(file.subarray(0, 8));
  if (head !== 'pro\x00010\x00') throw new Error('this APK\'s baseline profile isn\'t in a form Kiln reads');
  const packed = new DataView(file.buffer, file.byteOffset, file.byteLength).getUint32(13, true);
  const body = new Blob([file.slice(17, 17 + packed)]).stream().pipeThrough(new DecompressionStream('deflate'));
  const prof = new Uint8Array(await new Response(body).arrayBuffer());
  const dv = new DataView(prof.buffer);
  let at = 0;
  const parts: { name: string; types: number; hot: number; methods: number }[] = [];
  for (let n = file.at(8) ?? 0; n > 0; n--) {
    const name = dv.getUint16(at, true);
    parts.push({ types: dv.getUint16(at + 2, true), hot: dv.getUint32(at + 4, true), methods: dv.getUint32(at + 12, true),
      name: new TextDecoder().decode(prof.subarray(at + 16, at + 16 + name)) });
    at += 16 + name;
  }
  const names = new Set(zipNames(apk));
  let bytes = 0, methods = 0;
  for (const p of parts) {
    const hot: number[] = [];
    const end = at + p.hot;
    for (let method = 0; at < end; at += 4) {
      method += dv.getUint16(at, true);
      if (dv.getUint16(at + 2, true)) throw new Error('this APK\'s baseline profile holds inline caches');
      hot.push(method);
    }
    at += p.types * 2 + Math.ceil((p.methods * 2) / 8);
    if (!hot.length) continue;
    const dex = names.has(p.name) ? await zipEntry(apk, p.name) : undefined;
    if (!dex || new DataView(dex.buffer, dex.byteOffset, dex.byteLength).getUint32(0x58, true) !== p.methods) throw new Error(`this APK's baseline profile is for another ${p.name}`);
    const sizes = codeSizes(dex);
    methods += hot.length;
    for (const m of hot) bytes += sizes.get(m) ?? 0;
  }
  return { bytes, methods };
}

/** What Kiln will hold the device's answer against. Never fails: an APK it can't read is one it can't check. */
export async function prepare(apk: Uint8Array): Promise<Prepared> {
  const version = async () => {
    const manifest = await zipEntry(apk, 'AndroidManifest.xml');
    const code = manifest && axmlAttribute(manifest, 'manifest', 'versionCode');
    return typeof code === 'number' ? { code } : {};
  };
  return { bytes: apk.length, ...await version().catch(() => ({})), ...await listedCode(apk).then((l) => ({ listed: l.bytes }), () => ({})) };
}

/**
 * The compile state Android names for the app (`dumpsys package dexopt`, its `[package]` block): `arm: [status=…]` from
 * Android 9 on, `arm64: …/base.odex[status=kOatUpToDate, compilation_filter=…]` on 8. Android cuts every line of this dump
 * at 120 columns, wherever that falls: inside a word too, which a long package name decides. So it is read without any
 * space or line break. Undefined when the app isn't listed, or in a way that leaves it open.
 */
export function compileFilter(dump: string, pkg: string, isa: Isa): string | undefined {
  const lines = answerLines(dump);
  const from = lines.findIndex((l) => l.trim() === `[${pkg}]`);
  if (from < 0) return undefined;
  const next = lines.findIndex((l, i) => i > from && /^\[[\w.]+\]$/.test(l.trim()));
  const block = lines.slice(from + 1, next < 0 ? undefined : next).join('').replace(/\s+/g, '').split('knownsecondarydexfiles:').at(0) ?? '';
  const own = OF_ISA[isa].exec(block)?.[1] ?? '';
  const now = /^\[status=([\w-]+)\]/.exec(own)?.[1];
  if (now) return now;
  const old = [...own.matchAll(/\[status=(\w+),compilation_filter=([\w-]+)\]/g)];
  const [, state, filter] = old.length === 1 ? old.at(0) ?? [] : [];
  return state === 'kOatUpToDate' ? filter : undefined;
}

/**
 * Asks after the job's process, then how long the device has been on: `running`, `other` (another process has the number by
 * now), or `none:` with what Android says, which is a different thing for one that ended and for one it doesn't let Kiln read.
 */
export const jobCommand = (pid: number): string =>
  `f=/proc/${pid}/cmdline; if grep -qs "log -t Kiln" $f; then echo running; elif cat $f >/dev/null 2>&1; then echo other; else echo "none: $(cat $f 2>&1 >/dev/null)"; fi; cat /proc/uptime`;

/** A shell argument from the device's own answer: only what a path there is made of, so nothing in it can be a command. */
const path = (s: string): string | undefined => (/^\/[\w./=~+-]+$/.test(s) ? s : undefined);

/**
 * What Android prepared, once the job is through. Reads only, waits for the job as long as it can take, and never throws.
 * `no` only when all of it is sure: the job ended, the app is still the release Kiln installed, and what was compiled is
 * at most `TIMES.notPrepared` times the listed code. `going`: false once nobody waits for the answer.
 */
export async function readFastStart(p: PanelShell, job: FastStartJob, o: { sleep: (ms: number) => Promise<void>; now?: () => number; going?: () => boolean }): Promise<FastStart> {
  const now = o.now ?? Date.now, going = o.going ?? (() => true);
  const unknown = (why: string): FastStart => ({ state: 'unknown', log: `fast start: couldn't check (${why})` });
  const pkg = job.app.package;
  // each read on its own limit, on this session's clock
  const run = async (cmd: string) => {
    const ac = new AbortController();
    void o.sleep(READ_MS).then(() => { ac.abort(new Error('the device didn\'t answer')); });
    return (await p.run(cmd, ac.signal)).out;
  };
  try {
    const { isa } = job;
    if (!isa || !canJudge(job)) return unknown(`no good value is known for Android API ${job.sdk}, ${isa ?? 'processor type unknown'}`);
    const want = await job.want;
    if (!want.listed || want.listed < LISTED_MIN) return unknown('the APK lists too little to go by');
    let ended = false;
    if (job.pid !== undefined && job.uptime !== undefined) for (;;) {
      if (!going()) return unknown('nobody waits for it');
      const out = await run(jobCommand(job.pid));
      const up = Number(/^(\d+\.?\d*) /m.exec(out)?.[1] ?? NaN);
      if (!/^running/m.test(out)) {
        if (!/^other|^none: .*No such (?:file|process)/m.test(out)) return unknown('whether the job is still running can\'t be read');
        // A device that restarted took the job with it, which isn't its end. One that didn't has been on for all the time
        // since, and for `uptime` before that; one that did, for less than the time since. Halfway leaves room for slow answers.
        ended = up - (now() - job.at) / 1000 > job.uptime / 2;
        break;
      }
      if (now() - job.at > JOB_MS) return unknown('the job is still running');
      await o.sleep(POLL_MS);
    }
    const info = await run(`dumpsys package ${pkg}`);
    const code = /^\s*versionCode=(\d+)/m.exec(info)?.[1];
    const versions = code !== undefined && want.code !== undefined;
    if (versions && Number(code) !== want.code) return unknown('the app isn\'t the version Kiln installed');
    if (ISA[/^\s*primaryCpuAbi=(\S+)/m.exec(info)?.[1] ?? ''] !== isa) return unknown('Android doesn\'t run the app as the processor type its APK is for');
    const apk = path(answerLines(await run(`pm path ${pkg}`)).flatMap((l) => /^package:(\/.*\/base\.apk)$/.exec(l.trim())?.[1] ?? []).at(0) ?? '');
    if (!apk) return unknown('Android didn\'t say where the app is');
    const size = async (file: string) => Number(/^\d+$/m.exec(await run(`stat -c %s ${file} 2>/dev/null`))?.[0] ?? NaN);
    if (await size(apk) !== want.bytes) return unknown('the app isn\'t the one Kiln installed');
    const compiled = await size(`${apk.slice(0, apk.lastIndexOf('/'))}/oat/${isa}/base.odex`);
    if (!Number.isFinite(compiled)) return unknown('the size of the compiled app can\'t be read');
    const filter = compileFilter(await run('dumpsys package dexopt'), pkg, isa);
    const times = compiled / want.listed;
    const said = `API ${job.sdk}, ${isa}, ${filter ?? 'filter unknown'}, ${compiled} bytes compiled of ${want.listed} listed, ${times.toFixed(1)} times`;
    if (times >= TIMES.prepared) return filter && COMPILES.has(filter) ? { state: 'yes', log: `fast start: prepared (${said})` } : unknown(said);
    if (times > TIMES.notPrepared || !ended) return unknown(ended ? said : `${said}; whether the job ended isn't known`);
    if (!versions) return unknown(`${said}; the app's version can't be read`);
    const memory = (await run('logcat -d -s Kiln').catch(() => '')).includes(`compile ${job.pid}: skipped, low memory`);
    return { state: 'no', ...(memory ? { why: 'memory' as const } : {}), log: `fast start: not prepared (${said}${memory ? '; short of memory' : ''})` };
  } catch (e) {
    return unknown(e instanceof Error ? e.message : String(e));
  }
}
