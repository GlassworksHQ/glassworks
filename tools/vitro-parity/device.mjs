#!/usr/bin/env node
// Vitro's device parity run, the computer's side: every corpus card drawn on one Android emulator by HA's frontend in
// GeckoView (the web engine the panels run) and by Vitro, many cards per screen, for DeviceParityReportTest to
// compare. Where the host harness (capture.mjs + VitroParityHarnessTest) compares desktop Chromium with Robolectric
// on this computer, this compares the two engines as a panel draws them. README.md, "On the device".
//
// What it touches:
//   - The one emulator ANDROID_SERIAL names (it refuses a real device): installs and runs engine-vitro's androidTest
//     APK (dev.glassworks.engine.vitro.test), restarts adbd as root, sets the clock to the fake's instant before each
//     screen, turns animations and automatic time off, overrides the screen size and density (`wm size`, `wm
//     density`) for the frame, and sets two `adb reverse` ports. It resets the size and density and removes the
//     ports at the end. Use an emulator only.
//   - adb as ADB names it, through the server its environment names (ANDROID_ADB_SERVER_PORT): device.sh
//     starts one of its own with USB and mDNS off. Never a bare adb.
//   - On this computer: the fake HA (tools/perf/fakeha.py + fakehome.py) and this run's control server, both on
//     127.0.0.1 only, and --out. No real HA, no credentials.
//
//   node tools/vitro-parity/device.mjs --apk <androidTest.apk> [--frames s1] [--cases a,b|glob] [--shard 0/4]
//        [--out build/vitro-parity-device] [--max-cards 50] [--timeout 90]
import { createServer } from 'node:http';
import { execFile, spawn } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { startFakeServer } from './lib/fake.mjs';
import { planBatches, skipReason, halves, shard as shardOf, batchView } from './lib/batches.mjs';
import { probeSource } from './lib/devicepage.mjs';
import { topLevelViewCards } from './lib/slots.mjs';

const run = promisify(execFile);
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const PKG = 'dev.glassworks.engine.vitro.test';
const RUNNER = `${PKG}/androidx.test.runner.AndroidJUnitRunner`;
const TEST = 'dev.glassworks.engine.vitro.device.DeviceParityRun';

/** The screen's CSS height per frame: the batch budget. Width and density are the frame's. */
const SCREEN_CSS_HEIGHT = { s1: 2400, tablet: 2000, mirror: 2400 };

function fail(msg) {
  console.error(`device parity: ${msg}`);
  process.exit(2);
}

function parse(argv) {
  const o = { frames: 's1', out: join(ROOT, 'build', 'vitro-parity-device'), 'max-cards': '50', timeout: '60', shard: '0/1' };
  for (let i = 0; i < argv.length; i++) {
    const k = argv[i];
    if (!k.startsWith('--')) fail(`unexpected argument ${k}`);
    const name = k.slice(2);
    if (!['apk', 'frames', 'cases', 'shard', 'out', 'max-cards', 'timeout', 'no-install'].includes(name)) fail(`unknown option ${k}`);
    if (name === 'no-install') { o[name] = true; continue; }
    const v = argv[++i];
    if (v === undefined || v.startsWith('--') || v === '') fail(`${k} needs a value`);
    o[name] = v;
  }
  return o;
}

const args = parse(process.argv.slice(2));
const ADB = process.env.ADB || 'adb';
const SERIAL = process.env.ANDROID_SERIAL;
const adbArgs = (a) => (SERIAL ? ['-s', SERIAL, ...a] : a);
async function adb(...a) {
  const { stdout } = await run(ADB, adbArgs(a), { maxBuffer: 64 * 1024 * 1024 });
  return stdout.replace(/\r/g, '');
}
const shell = (cmd) => adb('shell', cmd);

/** Until Android's system answers again (boot completed and the activity manager up), up to 4 minutes. */
async function waitForSystem() {
  const t0 = Date.now();
  while (Date.now() - t0 < 240000) {
    try {
      const booted = (await withTimeout(shell('getprop sys.boot_completed'), 15000)).trim() === '1';
      if (booted && /package:/.test(await withTimeout(shell('pm path android'), 15000))) return;
    } catch { /* adbd restarting */ }
    await new Promise((r) => setTimeout(r, 3000));
  }
  throw new Error("the emulator's system didn't come back in 4 minutes");
}

/** [waitForSystem], and once more after `adb reboot` when the system stays down. */
async function waitOrReboot() {
  try {
    await waitForSystem();
    return;
  } catch (e) {
    console.warn(`  ${e.message}: rebooting the emulator`);
  }
  try {
    // A bounded wait: a wedged emulator never answers `wait-for-device`.
    await withTimeout(adb('reboot'), 30000).catch(() => {});
    await new Promise((r) => setTimeout(r, 10000));
    await withTimeout(adb('wait-for-device'), 120000);
    await waitForSystem();
    return;
  } catch (e) {
    if (!process.env.EMULATOR_CMD) throw e;
    console.warn(`  ${e.message}: starting the emulator again`);
  }
  await restartEmulator();
}

const withTimeout = (p, ms) => Promise.race([p, new Promise((_, no) => setTimeout(() => no(new Error(`no answer in ${ms / 1000} s`)), ms))]);

/**
 * The last way back from an emulator whose GPU emulation wedged (its screen grabber stuck, `adb reboot` unanswered):
 * stop its process and start the same AVD again with EMULATOR_CMD (CI passes the emulator runner's own command). The
 * AVD keeps its data, so the app stays installed.
 */
async function restartEmulator() {
  await withTimeout(adb('emu', 'kill'), 20000).catch(() => {});
  // Only this run's AVD (EMULATOR_CMD names it): another emulator on the machine is someone else's.
  const avd = (process.env.EMULATOR_CMD.match(/-avd\s+(\S+)/) || [])[1];
  if (avd) await run('pkill', ['-9', '-f', `qemu-system.*-avd ${avd}( |$)`]).catch(() => {});
  await new Promise((r) => setTimeout(r, 5000));
  const child = spawn('sh', ['-c', process.env.EMULATOR_CMD], { stdio: 'ignore', detached: true });
  child.unref();
  await withTimeout(adb('wait-for-device'), 300000);
  await waitForSystem();
  console.warn('  the emulator is back');
}

/** A case id glob (`m-tile-*`) as a RegExp. */
const globRe = (g) => new RegExp('^' + g.replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*').replace(/\?/g, '.') + '$');

function loadCases() {
  const dir = join(CORPUS, 'corpus');
  return readdirSync(dir).filter((f) => f.endsWith('.json')).sort()
    .map((f) => ({ id: f.replace(/\.json$/, ''), ...JSON.parse(readFileSync(join(dir, f), 'utf8')) }));
}

function refOf(frame, id) {
  const f = join(CORPUS, 'refs', frame, `${id}.json`);
  return existsSync(f) ? JSON.parse(readFileSync(f, 'utf8')) : null;
}

async function main() {
  const frames = JSON.parse(readFileSync(join(CORPUS, 'frames.json'), 'utf8')).frames;
  const frameIds = args.frames.split(',').map((s) => s.trim()).filter(Boolean);
  for (const id of frameIds) if (!frames.some((f) => f.id === id)) fail(`no frame ${id} in frames.json`);
  if (frameIds.length !== 1) fail('one frame per run (each frame is its own screen size): --frames s1');
  const frame = frames.find((f) => f.id === frameIds[0]);
  const [si, sn] = args.shard.split('/').map((x) => parseInt(x, 10));
  if (!(sn >= 1 && si >= 0 && si < sn)) fail(`--shard ${args.shard}: i/n with 0 <= i < n`);
  if (!args.apk || !existsSync(args.apk)) fail(`no androidTest APK at ${args.apk}: ./gradlew :engine-vitro:assembleDebugAndroidTest`);

  let cases = loadCases().filter((c) => !c.frames || c.frames.includes(frame.id));
  if (args.cases) {
    const want = args.cases.split(',').map((s) => s.trim()).filter(Boolean);
    const res = want.map(globRe);
    const unknown = want.filter((w, k) => !cases.some((c) => res[k].test(c.id)));
    if (unknown.length) fail(`no case matches ${unknown.join(', ')}`);
    cases = cases.filter((c) => res.some((r) => r.test(c.id)));
  }
  const skipped = {};
  for (const c of cases) { const why = skipReason(c); if (why) skipped[c.id] = why; }
  const runnable = cases.filter((c) => !skipped[c.id]);
  const heightOf = (c) => {
    const ref = refOf(frame.id, c.id);
    if (!ref) return 300;
    if (c.view_config) return ref.docSize?.height ?? 2000;
    return ref.clip?.height ?? (ref.slots || []).reduce((s, x) => s + x.h, 0) + 16;
  };
  const budget = SCREEN_CSS_HEIGHT[frame.id] ?? 2400;
  const all = planBatches(runnable, { heightOf, budget, maxCards: +args['max-cards'], prefix: `${frame.id}-b` });
  const mine = shardOf(all, si, sn);
  const byId = new Map(cases.map((c) => [c.id, c]));
  const out = join(resolve(args.out), frame.id);
  mkdirSync(out, { recursive: true });
  // A manifest of another shard count is an earlier run's: the report reads only the screens the manifests list.
  for (const f of readdirSync(out)) if (/^run-\d+-of-\d+\.json$/.test(f) && !f.endsWith(`-of-${sn}.json`)) rmSync(join(out, f));
  console.log(`device parity: ${frame.id}, ${cases.length} cases (${Object.keys(skipped).length} not run on the device), ${all.length} screens, shard ${si}/${sn}: ${mine.length} screens, ${mine.reduce((s, b) => s + b.cases.length, 0)} cards`);

  // The emulator, checked before anything touches it.
  const qemu = await shell('getprop ro.kernel.qemu; getprop ro.boot.qemu');
  if (!/1/.test(qemu)) fail(`${SERIAL || 'the attached device'} isn't an emulator: refusing`);
  const home = JSON.parse(readFileSync(join(CORPUS, 'home.json'), 'utf8'));
  const tz = home.config?.time_zone;
  const sizePx = `${Math.round(frame.width * frame.density)}x${Math.round(budget * frame.density)}`;
  const dpi = Math.round(frame.density * 160);
  // The emulator's setup, again after Android restarts its system (a screen that exhausted it): adbd as root, the
  // time zone, animations and automatic time off, the screen's size and density.
  let framework = 'as booted';
  const prepare = async () => {
    await withTimeout(adb('wait-for-device'), 120000).catch(() => {});
    await waitOrReboot();
    // After the boot: a reboot starts adbd as the shell user again.
    await adb('root').catch(() => {});
    await adb('wait-for-device');
    await new Promise((r) => setTimeout(r, 1500));
    const whoami = (await shell('id -u')).trim();
    if (whoami !== '0') fail('adbd could not restart as root: an image without root (Play Store images) cannot set the clock');
    // The emulator sets the app heap (`dalvik.vm.heapsize`, from the AVD's vm.heapSize) during boot, and a zygote
    // that started before it gives every app the 16 MB default: CI's shards got 576 MB or 16 MB from one config, and
    // at 16 MB a screen's screenshot runs the test app out of memory. Android's framework is started again once, so
    // zygote reads the heap the emulator set (a later system restart starts it after the property, too).
    if (framework === 'as booted' && (await shell('getprop dalvik.vm.heapsize')).trim()) {
      framework = 'restarted';
      await shell('setprop sys.boot_completed 0').catch(() => {});
      await shell('stop').catch(() => {});
      await shell('start').catch(() => {});
      await new Promise((r) => setTimeout(r, 5000));
      await waitOrReboot();
      console.log(`device parity: Android's framework started again for the app heap (${(await shell('getprop dalvik.vm.heapsize')).trim()})`);
    }
    // The app's Java heap: an AVD made without a heap size gets 16 MB, which a screen's screenshot alone outgrows,
    // and every screen then risks an OutOfMemoryError that reads as a crash. Said, so a run on one can be told apart.
    console.log(`device parity: ${(await shell('getprop').catch(() => '')).split('\n').filter((l) => /dalvik\.vm\.heap/.test(l)).map((l) => l.trim()).join(' ') || 'no dalvik.vm.heap* properties'}`);
    const heap = (await shell('getprop dalvik.vm.heapgrowthlimit')).trim() || (await shell('getprop dalvik.vm.heapsize')).trim();
    const heapMb = parseInt(heap, 10) * (/g$/i.test(heap) ? 1024 : 1);
    if (heapMb < 128) console.warn(`device parity: the emulator's app heap is ${heap}: screens will run out of memory (give the AVD vm.heapSize=512, the runner heap-size: 512M)`);
    const deviceTz = (await shell('getprop persist.sys.timezone')).trim();
    if (tz && deviceTz !== tz) {
      await shell(`setprop persist.sys.timezone ${tz}`);
      console.log(`device parity: time zone ${deviceTz || '(none)'} -> ${tz} (start the emulator with -timezone ${tz} to skip this)`);
    }
    for (const cmd of [
      'settings put global window_animation_scale 0', 'settings put global transition_animation_scale 0',
      'settings put global animator_duration_scale 0', 'settings put global auto_time 0', 'settings put global auto_time_zone 0',
      'settings put system font_scale 1.0', 'settings put global stay_on_while_plugged_in 7',
      `wm size ${sizePx}`, `wm density ${dpi}`, 'input keyevent KEYCODE_WAKEUP', 'wm dismiss-keyguard',
    ]) await shell(cmd).catch((e) => console.warn(`  ${cmd}: ${e.message}`));
  };
  await prepare();
  if (!args['no-install']) await adb('install', '-r', '-t', '-g', args.apk);

  // The fake HA with every screen of this shard as one view of the harness dashboard.
  const fake = await startFakeServer(ROOT);
  const views = new Map(mine.map((b) => [b.id, b]));
  const postHome = () => fake.post('/vitro-parity/home', {
    ...home, fixtures_dir: join(CORPUS, 'fixtures'), dashboard: { title: 'Vitro device parity', views: [...views.values()].map((b) => b.view) },
  });
  const res = await postHome();
  const nowEpoch = Math.round(res.now);
  const fakePort = new URL(fake.origin).port;

  // toybox's date (Android 10) sets MMDDhhmmCCYY.ss; -u reads it as UTC. Checked, because a date it can't parse
  // leaves the clock as it was without failing, and every relative time would then read the runner's clock.
  const setClock = async (epoch) => {
    const d = new Date(epoch * 1000);
    const p = (n) => String(n).padStart(2, '0');
    const stamp = `${p(d.getUTCMonth() + 1)}${p(d.getUTCDate())}${p(d.getUTCHours())}${p(d.getUTCMinutes())}${d.getUTCFullYear()}.${p(d.getUTCSeconds())}`;
    await shell(`date -u ${stamp}`);
    const now = parseInt((await shell('date +%s')).trim(), 10);
    if (!(Math.abs(now - epoch) < 30)) throw new Error(`the emulator's clock didn't take ${stamp} UTC (it reads ${now}, wanted ${epoch})`);
  };
  await setClock(nowEpoch);

  const queue = [...mine];
  /** Cases whose own screen Vitro handed to HA's frontend on the device. */
  const frontend = {};
  /**
   * Draws [b] again in front of the queue: in halves for a card HA's frontend draws (a quick screen each), card by card
   * after a crash or a hang (each one costs minutes, and can take the emulator with it: one more finds the culprit).
   */
  const splitAgain = async (b, why) => {
    const groups = why === 'frontend' ? halves(b.cases) : b.cases.map((id) => [id]);
    const parts = groups.map((ids, k) => {
      const cs = ids.map((id) => byId.get(id));
      const id = why === 'frontend' ? `${b.id}${'ab'[k]}` : `${b.id}-${k}`;
      return { id, key: b.key, cases: ids, fixture: b.fixture, view: batchView(id, cs) };
    });
    for (const p of parts) views.set(p.id, p);
    await postHome();
    queue.unshift(...parts);
    console.warn(`  ${b.id}: ${why} with ${b.cases.length} cards: drawing it again as ${parts.map((p) => `${p.id} (${p.cases.length})`).join(' + ')}`);
  };
  let current = null;
  let currentStart = 0;
  const done = {};
  const failures = {};
  const timeoutMs = +args.timeout * 1000;
  const probe = probeSource(topLevelViewCards);

  const body = (req) => new Promise((ok, no) => { const ch = []; req.on('data', (d) => ch.push(d)); req.on('end', () => ok(Buffer.concat(ch))); req.on('error', no); });
  // HA's page (the fake's origin) asks too, cross-origin: every answer allows it.
  const send = (res, code, obj) => { const b = Buffer.from(typeof obj === 'string' ? obj : JSON.stringify(obj)); res.writeHead(code, { 'Content-Type': typeof obj === 'string' ? 'text/plain' : 'application/json', 'Content-Length': b.length, 'Access-Control-Allow-Origin': '*', 'Cache-Control': 'no-store' }); res.end(b); };
  // The web probe: the test asks for one (POST /probe/request), HA's page picks it up (GET /probe/next), runs it and
  // posts the answer (POST /probe/result), and the test collects it (GET /probe/result).
  let probeWanted = null;
  /** The engine drawing the current screen (POST /begin): web probes are the web stage's only. */
  let stage = null;
  const probeAnswers = new Map();
  let pagePolling = null;
  const server = createServer(async (req, res) => {
    try {
      const u = new URL(req.url, 'http://x');
      if (req.method === 'GET' && u.pathname === '/plan') return send(res, 200, { origin: fake.origin, dashboard: 'vitro-harness' });
      if (req.method === 'POST' && u.pathname === '/probe/request') {
        const b = JSON.parse(await body(req) || '{}');
        const id = `p${Date.now()}${Math.random().toString(36).slice(2, 6)}`;
        probeWanted = { id, src: `(${probe})(${JSON.stringify({ freeze: !!b.freeze })})` };
        return send(res, 200, { id });
      }
      if (req.method === 'GET' && u.pathname === '/probe/next') {
        const page = u.searchParams.get('url') || '';
        if (current && pagePolling !== `${current.id} ${page}`) {
          pagePolling = `${current.id} ${page}`;
          console.log(`  ${current.id} web: the page asks for probes (${page.replace(fake.origin, '')})`);
        }
        // Only the current screen's page, in its web stage: any other page still polling (a fallback page of Vitro's,
        // one not closed yet) must not answer for it.
        const ours = current && stage === 'web' && new URL(page, 'http://x').pathname === `/vitro-harness/${current.id}`;
        if (!ours) return send(res, 200, {});
        const w = probeWanted;
        probeWanted = null;
        return send(res, 200, w || {});
      }
      if (req.method === 'POST' && u.pathname === '/probe/result') {
        const r = JSON.parse(await body(req));
        if (r.error) console.warn(`  probe error: ${String(r.error).slice(0, 500)}`);
        probeAnswers.set(r.id, r);
        if (probeAnswers.size > 50) probeAnswers.delete(probeAnswers.keys().next().value);
        return send(res, 200, {});
      }
      if (req.method === 'GET' && u.pathname === '/probe/result') {
        const r = probeAnswers.get(u.searchParams.get('id'));
        if (!r) return send(res, 202, {});
        probeAnswers.delete(r.id);
        return send(res, 200, r);
      }
      if (req.method === 'GET' && u.pathname === '/next') {
        current = queue.shift() || null;
        if (!current) return send(res, 200, { done: true });
        currentStart = Date.now();
        const expect = current.cases.filter((id) => (refOf(frame.id, id)?.slots?.length ?? 1) > 0).length;
        const c0 = byId.get(current.cases[0]);
        return send(res, 200, {
          id: current.id, url: `${fake.origin}/vitro-harness/${current.id}`, dark: c0.dark !== false,
          expect: c0.view_config ? -1 : expect, timeoutMs,
        });
      }
      if (req.method === 'POST' && u.pathname === '/begin') {
        const b = JSON.parse(await body(req));
        stage = b.engine;
        const batch = views.get(b.batch);
        await fake.post('/vitro-parity/case', { id: b.batch, fixture: batch.fixture });
        // The clock every card reads (relative times, the clock card): the fake's instant, set again before each
        // engine draws so a long batch doesn't drift a minute.
        await setClock(nowEpoch);
        return send(res, 200, {});
      }
      if (req.method === 'POST' && u.pathname === '/result') {
        const r = JSON.parse(await body(req));
        const dir = join(out, r.batch);
        mkdirSync(dir, { recursive: true });
        writeFileSync(join(dir, `${r.engine}.png`), Buffer.from(r.png, 'base64'));
        delete r.png;
        writeFileSync(join(dir, `${r.engine}.json`), JSON.stringify(r, null, 1));
        console.log(`  ${r.batch} ${r.engine}: ${r.dump?.slots?.length ?? 0} slots, ${r.dump?.texts?.length ?? 0} texts, ${r.ms} ms${r.stable ? '' : ' (not stable)'}${r.ready ? '' : ' (NOT READY)'}`);
        if (r.engine === 'vitro') {
          const batch = views.get(r.batch);
          if (r.dump && r.dump.native === false && batch.cases.length > 1) {
            // One card sent the whole view to HA's frontend: split the screen until that card is alone, and draw the
            // rest natively. Its own screen is kept and reported as drawn by HA's frontend on the device.
            try {
              await splitAgain(batch, 'frontend');
            } catch (e) {
              for (const id of batch.cases) failures[id] = { why: `HA's frontend draws one of its cards, and the redraw couldn't be set up (${e.message})`, batch: batch.id, log: '' };
            }
            current = null;
            return send(res, 200, {});
          }
          writeFileSync(join(dir, 'batch.json'), JSON.stringify({ id: batch.id, cases: batch.cases, view: batch.view, frame }, null, 1));
          done[r.batch] = Date.now() - currentStart;
          if (r.dump && r.dump.native === false) frontend[batch.cases[0]] = batch.id;
          current = null;
        }
        return send(res, 200, {});
      }
      return send(res, 404, 'not found');
    } catch (e) {
      console.error(`  control: ${e.stack || e}`);
      return send(res, 500, String(e.message || e));
    }
  });
  await new Promise((ok) => server.listen(0, '127.0.0.1', ok));
  const controlPort = server.address().port;
  const reverse = async () => {
    await adb('reverse', `tcp:${controlPort}`, `tcp:${controlPort}`);
    await adb('reverse', `tcp:${fakePort}`, `tcp:${fakePort}`);
  };
  await reverse();

  // Each app start's log, read and cleared when it ends (the clock is set back to the fake's instant before every
  // screen, so timestamps can't tell one start's lines from another's): what a crash or a hang left, its stack
  // included, can't scroll out of a ring buffer filled by later screens.
  const LAUNCH_LOG = 'logcat -d -b main,system,crash -v time VitroDeviceParity:V VitroDeviceParity.Vitro:V GeckoConsole:V Gecko:W ' +
    'AndroidRuntime:V TestRunner:V libc:V DEBUG:V ActivityManager:I lowmemorykiller:V lmkd:V *:S';
  /** The lines of a launch's log that say why a screen died: the crash, a native fault, a kill, the app's own errors. */
  const CRASH_LINE = /FATAL|AndroidRuntime|\b(libc|DEBUG|lowmemorykiller|lmkd)\b|ActivityManager.*(died|[Kk]ill|crash|ANR|not responding)|Exception|VitroDeviceParity/;
  const launchLogs = [];
  await shell('logcat -b all -c').catch(() => {});
  const t0 = Date.now();
  let launches = 0;
  let lost = null;
  try {
    while (queue.length || current) {
      launches++;
      await shell(`am force-stop ${PKG}`).catch(() => {});
      const child = spawn(ADB, adbArgs(['shell', 'am', 'instrument', '-w', '-r', '-e', 'control', `http://127.0.0.1:${controlPort}`, '-e', 'class', TEST, RUNNER]), { stdio: ['ignore', 'pipe', 'pipe'] });
      let log = '';
      child.stdout.on('data', (d) => { log += d; });
      child.stderr.on('data', (d) => { log += d; });
      // A screen that takes longer than twice its budget is stopped: the instrumentation ends, and the batch is retried.
      let stopped = false;
      const watchdog = setInterval(() => {
        // Each engine has the screen's budget (`--timeout`) inside the app; past both plus a minute, it's stuck.
        // Stopped and still running a minute later: the device doesn't answer, so the instrumentation never ends.
        if (stopped && Date.now() - currentStart > 2 * timeoutMs + 120000) { try { child.kill('SIGKILL'); } catch {} }
        if (current && !stopped && Date.now() - currentStart > 2 * timeoutMs + 60000) {
          stopped = true;
          // What the stuck screen shows and what the app logged, before it's stopped: the first place to look.
          const dir = join(out, current.id);
          mkdirSync(dir, { recursive: true });
          run(ADB, adbArgs(['exec-out', 'screencap', '-p']), { encoding: 'buffer', maxBuffer: 64 * 1024 * 1024 })
            .then(({ stdout }) => writeFileSync(join(dir, 'stuck.png'), stdout)).catch(() => {});
          shell('logcat -d -v time -t 3000').then((o) => writeFileSync(join(dir, 'stuck-logcat.txt'), o)).catch(() => {});
          shell('dumpsys meminfo -s').then((o) => writeFileSync(join(dir, 'stuck-meminfo.txt'), o)).catch(() => {});
          console.warn(`  ${current.id}: no result in ${Math.round((Date.now() - currentStart) / 1000)} s, stopping the app`);
          shell(`am force-stop ${PKG}`).catch(() => {});
        }
      }, 5000);
      const code = await new Promise((ok) => child.on('exit', ok));
      clearInterval(watchdog);
      const crashed = /INSTRUMENTATION_RESULT: shortMsg=Process crashed|Process crashed|FAILURES!!!|INSTRUMENTATION_FAILED/.test(log);
      // This start's log, before a system restart below can lose it; then cleared for the next start.
      const launchLog = await withTimeout(shell(LAUNCH_LOG), 20000).catch(() => '');
      launchLogs.push(`--------- app start ${launches}${current ? ` (stopped in ${current.id})` : ''}\n${launchLog}`);
      await withTimeout(shell('logcat -b all -c'), 15000).catch(() => {});
      // A screen can take Android's whole system down (out of memory): wait for it, set the emulator up again (a
      // restarted adbd forgets its reverse ports), and only then draw the next screen.
      if (code !== 0) {
        const up = await withTimeout(shell('pm path android'), 15000).then((o) => /package:/.test(o)).catch(() => false);
        if (!up || /Can't connect to activity manager|device offline|not found/.test(log)) {
          console.warn("  the emulator's system restarted: waiting for it, then setting it up again");
          await prepare();
          await reverse();
          await setClock(nowEpoch);
        }
      }
      if (current) {
        const b = current;
        const why = stopped || !crashed ? 'timeout' : 'crash';
        const tail = launchLog.split('\n').filter((l) => CRASH_LINE.test(l)).slice(-60).join('\n');
        b.attempts = (b.attempts || 0) + 1;
        const dir = join(out, b.id);
        mkdirSync(dir, { recursive: true });
        writeFileSync(join(dir, `${why}-logcat-${b.attempts}.txt`), launchLog);
        // What `am instrument` said: a test that threw (FAILURES!!!) has its stack here, not in the app's log.
        writeFileSync(join(dir, `${why}-instrument-${b.attempts}.txt`), log);
        const stack = log.split('\n').filter((l) => /^(INSTRUMENTATION_STATUS: stack=|\s+at |Caused by|[\w.]+(Exception|Error)\b|shortMsg|longMsg)/.test(l)).slice(0, 25);
        if (stack.length) console.warn(`  ${b.id} ${why}, what the test runner said:\n${stack.map((l) => `    ${l}`).join('\n')}`);
        if (b.cases.length === 1) {
          // A card alone is drawn once more after a fresh app start (the loop starts one for every screen): a crash
          // that follows the emulator's state after an earlier screen's crash, not the card, goes away. Twice, it
          // fails, with the last lines of its log.
          if (tail) console.warn(`  ${b.id} ${why}, its log:\n${tail.split('\n').slice(-25).map((l) => `    ${l}`).join('\n')}`);
          if (b.attempts < 2) {
            queue.unshift(b);
            console.warn(`  ${b.cases[0]}: ${why} on its own: drawing it once more after a fresh app start`);
          } else {
            failures[b.cases[0]] = { why, batch: b.id, attempts: b.attempts, log: [stack.join('\n'), tail].filter(Boolean).join('\n').slice(-4000) };
            console.warn(`  ${b.cases[0]}: ${why} on its own, twice: failed`);
          }
        } else {
          // Its cards stay the current screen's until the redraw is queued: if that fails, they're failures, not lost.
          try {
            await splitAgain(b, why);
          } catch (e) {
            for (const id of b.cases) failures[id] = { why: `${why}, and its redraw couldn't be set up (${e.message})`, batch: b.id, log: tail.slice(0, 4000) };
          }
        }
        current = null;
      } else if (code !== 0 && queue.length) {
        console.warn(`  instrumentation ended (${code}) between screens:\n${log.slice(-2000)}`);
      }
      if (launches > mine.length * 3 + 10) throw new Error('too many restarts: the app keeps dying outside any screen');
    }
  } catch (e) {
    // The emulator is gone for good: every card not drawn yet is one the run couldn't draw, said as such.
    console.error(`device parity: ${e.message}`);
    for (const b of [current, ...queue].filter(Boolean)) for (const id of b.cases) failures[id] = { why: `the emulator was lost (${e.message})`, batch: b.id, log: '' };
    current = null;
    queue.length = 0;
    lost = e;
  } finally {
    for (const cleanup of [() => adb('reverse', '--remove', `tcp:${controlPort}`), () => adb('reverse', '--remove', `tcp:${fakePort}`),
      () => shell(`am force-stop ${PKG}`), () => shell('wm size reset'), () => shell('wm density reset')]) {
      await withTimeout(cleanup(), 15000).catch(() => {});
    }
    server.close();
    try { fake.child.kill(); } catch {}
  }
  // What the app, Gecko and the page logged, app start by app start, with what Android said about a crash (the
  // stack, a native fault, a kill): the first place to look when a screen isn't ready or a card fails.
  try {
    writeFileSync(join(out, `logcat-${si}-of-${sn}.txt`), launchLogs.join('\n').split('\n').slice(-20000).join('\n'));
  } catch (e) { console.warn(`  logcat: ${e.message}`); }
  const summary = {
    frame: frame.id, shard: args.shard, screens: Object.keys(done).length, launches, ms: Date.now() - t0,
    skipped, failures, frontend, screenMs: done,
  };
  writeFileSync(join(out, `run-${si}-of-${sn}.json`), JSON.stringify(summary, null, 1));
  console.log(`device parity: ${summary.screens} screens in ${Math.round(summary.ms / 1000)} s, ${launches} app start(s), ${Object.keys(failures).length} card(s) failed on their own; ${out}`);
}

main().catch((e) => { console.error(e.stack || e); process.exit(1); });
