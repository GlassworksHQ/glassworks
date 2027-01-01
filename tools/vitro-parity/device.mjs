#!/usr/bin/env node
// Vitro's device parity run, the computer's side: every corpus card drawn on one Android emulator by HA's frontend in
// GeckoView (the web engine the panels run) and by Vitro, many cards per screen, for DeviceParityReportTest to
// compare. It is the visual judge: one canvas and one density, not any panel's, and every card at each of a spread of
// card widths (lib/batches.mjs: CANVAS, WIDTHS). Where the host harness (capture.mjs + VitroParityHarnessTest)
// checks structure (bounds, texts, slots) against desktop Chromium, this compares what the two engines draw on
// Android. README.md, "On the device".
//
// What it touches:
//   - The one emulator ANDROID_SERIAL names (it refuses a real device): installs and runs engine-vitro's androidTest
//     APK (dev.glassworks.engine.vitro.test), restarts adbd as root, sets the clock to the fake's instant before each
//     screen, turns animations and automatic time off, confirms Android's "Viewing full screen" notice so it never
//     covers a screen, overrides the screen size and density (`wm size`, `wm density`) to the canvas, and sets two
//     `adb reverse` ports. It resets the size and density and removes the
//     ports at the end. Use an emulator only.
//   - adb as ADB names it, through the server its environment names (ANDROID_ADB_SERVER_PORT): device.sh
//     starts one of its own with USB and mDNS off. Never a bare adb.
//   - While Vitro draws each screen, it reads the emulator's /proc every 2 s (memory, swap, the kernel's pressure
//     stall counters and each process's resident size: lib/load.mjs), read-only, for the screen's `load`.
//   - On this computer: the fake HA (tools/perf/fakeha.py + fakehome.py) and this run's control server, both on
//     127.0.0.1 only, and --out. No real HA, no credentials.
//
//   node tools/vitro-parity/device.mjs --apk <androidTest.apk> [--cases a,b|glob] [--cases-file FILE] [--shard 0/4]
//        [--out build/vitro-parity-device] [--max-cards 60] [--max-islands 12]
//        [--max-island-area 600000] [--timeout 90]
//
// --cases-file: the case ids to draw, one a line (pr.yml's selection on a pull request, affected.py). A run that
// draws less than the whole corpus says so in its manifest (`partial`), and report_issues.py never closes an issue
// from it.
import { execFile, execFileSync, spawn } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { startFakeServer } from './lib/fake.mjs';
import { byRelease, frontendAppOf, ReleaseFakes } from './lib/fakerelease.mjs';
import { HARNESS, warmup } from './lib/harness.mjs';
import { ProbeLog, statisticsLogs } from './lib/capturelog.mjs';
import { ScreenGuard } from './lib/screenguard.mjs';
import { fixtureFrames } from './lib/fixtures.mjs';
import { oracleStamp } from './lib/args.mjs';
import { batchManifest, batchManifestPath, batchSlots, fixtureForEngine, buttonCardTemplates, shard as shardOf, sortByViewport, batchSections, withCaseThemes, withGridThemes, CANVAS, ISLAND_WIDTHS, MAX_ISLAND_AREA, WIDTHS, profileLanguage } from './lib/batches.mjs';
import { CULPRIT_LOG, findCulprits, SplitBudget, unsettledEntries } from './lib/culprits.mjs';
import { EDITOR_ONLY, probeActions, probeMatchesBatch, probeSource } from './lib/devicepage.mjs';
import { countKnown, emptiedNote, FRAME_RESTARTS, frameStall, freshDraw, mountChanges, mountChangesNote, redrawNote, splitBatch, vitroStep, widthLoopFailures, withoutScreens } from './lib/redraw.mjs';
import { brokenHoldFailure, configHoldNote, textsMissing } from './lib/confighold.mjs';
import { panelRebuildNote } from './lib/panelrebuild.mjs';
import { LOAD_CMD, loadNote, startSampler } from './lib/load.mjs';
import { screenCompare } from './lib/casekeys.mjs';
import { devicePlan, loadCases as loadCorpusCases, refOf as corpusRefOf } from './lib/corpus.mjs';
import { prepareEmulator, ShardHeap, switchViewportSize } from './lib/emulator.mjs';
import { topLevelViewCards } from './lib/slots.mjs';
import { interBytes } from './lib/inter.mjs';
import { HangWatch, publicLog } from './lib/hangwatch.mjs';
import { AdbWatch, adbRecord, adbRunner, drawToken, reconnect, sameDraw, settleDrops } from './lib/adbdrop.mjs';
import { cameraRecord } from './lib/camerarecord.mjs';
import { controlServer } from './lib/control.mjs';
import { finishRunFiles, startRunFiles } from './lib/runfiles.mjs';
import { ReuseCheck } from './lib/reusecheck.mjs';
import { isCacheableWebResult, isWebCacheEligible, readWebCache, webCacheGlobalHash, webCalendarScrollsFromDump, webScreenKey, webWholeTopsFromDump, writeWebCache } from './lib/webcache.mjs';

const run = promisify(execFile);
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const PKG = 'dev.glassworks.engine.vitro.test';
const RUNNER = `${PKG}/androidx.test.runner.AndroidJUnitRunner`;
const TEST = 'dev.glassworks.engine.vitro.device.DeviceParityRun';


function fail(msg) {
  console.error(`device parity: ${msg}`);
  process.exit(2);
}

function parse(argv) {
  const o = { out: join(ROOT, 'build', 'vitro-parity-device'), 'max-cards': '60', 'max-islands': '12', 'max-island-area': String(MAX_ISLAND_AREA), timeout: '90', shard: '0/1' };
  for (let i = 0; i < argv.length; i++) {
    const k = argv[i];
    if (!k.startsWith('--')) fail(`unexpected argument ${k}`);
    const name = k.slice(2);
    if (name === 'frames') fail('--frames is gone: the device run draws every card at a spread of widths on one canvas, no panel\'s');
    if (!['apk', 'cases', 'cases-file', 'shard', 'out', 'max-cards', 'max-islands', 'max-island-area', 'timeout', 'no-install', 'web-cache', 'web-cache-mode', 'web-cache-from', 'web-cache-key', 'web-cache-prove'].includes(name)) fail(`unknown option ${k}`);
    if (name === 'no-install') { o[name] = true; continue; }
    const v = argv[++i];
    if (v === undefined || v.startsWith('--') || v === '') fail(`${k} needs a value`);
    o[name] = v;
  }
  if (o['web-cache'] && CANVAS.density !== 1.5) fail(`--web-cache: the stored pictures are 1.5x, this run is ${CANVAS.density}x`);
  if (o['web-cache-mode'] && !['read', 'write', 'read-write'].includes(o['web-cache-mode'])) {
    fail(`--web-cache-mode ${o['web-cache-mode']}: read, write, or read-write`);
  }
  // A number that isn't one would plan with NaN, and every limit compared with NaN lets the screen through.
  for (const k of ['max-cards', 'max-islands', 'max-island-area', 'timeout']) {
    if (!(Number(o[k]) > 0)) fail(`--${k} ${o[k]}: a number above 0`);
  }
  return o;
}

const args = parse(process.argv.slice(2));
const ADB = process.env.ADB || 'adb';
const SERIAL = process.env.ANDROID_SERIAL;
const adbArgs = (a) => (SERIAL ? ['-s', SERIAL, ...a] : a);
/**
 * The emulator's adb connection dropping (lib/adbdrop.mjs, #1691): every adb call that fails because of it, and a poll
 * of `adb get-state` while the screens draw. A screen whose draw saw a drop is drawn again, never judged.
 */
const adbWatch = new AdbWatch();
/**
 * adb's output; the promise carries the adb process (`child`), which [withTimeout] stops if it never answers. A call
 * that fails because the connection dropped is noted in [adbWatch] (lib/adbdrop.mjs's adbRunner).
 */
const adb = adbRunner({ bin: ADB, args: adbArgs, watch: adbWatch });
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

/** [waitForSystem], and once more after `adb reboot` when the system stays down. True on a new boot. */
async function waitOrReboot() {
  try {
    await waitForSystem();
    return false;
  } catch (e) {
    console.warn(`  ${e.message}: rebooting the emulator`);
  }
  try {
    // A bounded wait: a wedged emulator never answers `wait-for-device`.
    await withTimeout(adb('reboot'), 30000).catch(() => {});
    await new Promise((r) => setTimeout(r, 10000));
    await withTimeout(adb('wait-for-device'), 120000);
    await waitForSystem();
    return true;
  } catch (e) {
    if (!process.env.EMULATOR_CMD) throw e;
    console.warn(`  ${e.message}: starting the emulator again`);
  }
  await restartEmulator();
  return true;
}

/** Redraws a shard spends finding the cards of screens with no frame after their layout (see [unframedSplits]). */
const UNFRAMED_SPLITS = 6;
/**
 * [p], or an error after [ms]. A promise of an adb call ([adb], [shell]) carries its process, which is stopped then:
 * left alone, an adb that never answers stays behind, as does every later one of a sampler that keeps asking.
 */
const withTimeout = (p, ms) => {
  let timer;
  const late = new Promise((_, no) => {
    timer = setTimeout(() => {
      try { p.child?.kill('SIGKILL'); } catch { /* gone already */ }
      no(new Error(`no answer in ${ms / 1000} s`));
    }, ms);
  });
  return Promise.race([p, late]).finally(() => clearTimeout(timer));
};

/**
 * The last way back from an emulator whose GPU emulation wedged (its screen grabber stuck, `adb reboot` unanswered):
 * stop its process and start the same AVD again with EMULATOR_CMD (draw-ci.sh passes its launch command). The
 * AVD keeps its data, so the app stays installed.
 */
async function restartEmulator() {
  if (process.env.GITHUB_ACTIONS === 'true') {
    // Use the EXIT trap's SDK, AVD and port checks. A failed stop must abort the restart.
    await run('python3', ['tools/vitro-parity/stop_ci_emulator.py'], { cwd: ROOT, timeout: 45000, killSignal: 'SIGKILL' });
  } else {
    await withTimeout(adb('emu', 'kill'), 20000).catch(() => {});
    await new Promise((r) => setTimeout(r, 5000));
  }
  const child = spawn('sh', ['-c', process.env.EMULATOR_CMD], { stdio: 'ignore', detached: true });
  child.unref();
  await adb('wait-for-device');
  await waitForSystem();
  console.warn('  the emulator is back');
}

/** A case id glob (`m-tile-*`) as a RegExp. */
const globRe = (g) => new RegExp('^' + g.replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*').replace(/\?/g, '.') + '$');

const loadCases = () => loadCorpusCases(CORPUS);

/** A host reference of case [id] (lib/corpus.mjs): its card's height and slot count plan the screens. */
const refOf = (id) => corpusRefOf(CORPUS, id);

/**
 * How many slots a transition case's card shows before its change, read from the reference of the transition the other
 * way round (`-added-to-removed` and `-removed-to-added`, `-available-to-unavailable` and `-unavailable-to-available`,
 * whose states after are this one's before), or else its own: the count only says when the first draw is ready, and a
 * count too high only waits for ScreenReadiness's LATE_MS.
 */
function slotsBefore(id) {
  const pairs = [['-added-to-removed', '-removed-to-added'], ['-available-to-unavailable', '-unavailable-to-available']];
  const counts = [refOf(id)?.slots?.length ?? 1];
  for (const [a, b] of pairs) {
    for (const [from, to] of [[a, b], [b, a]]) if (id.endsWith(from)) counts.push(refOf(id.slice(0, -from.length) + to)?.slots?.length ?? 1);
  }
  return Math.max(...counts);
}

/** The test app's own requests to the control server: signs that the run goes on ([HangWatch]). */
const APP_STEPS = new Set(['/plan', '/begin', '/clock', '/transition', '/probe/request', '/png', '/result']);

async function main() {
  // The fake serves a pinned frontend only, as the capture's does: GW_PERF_FRONTEND's stub would be served under the
  // release its home reply names (#2882), and each screen compared against a frontend no reference was drawn with.
  if (process.env.GW_PERF_FRONTEND) fail('GW_PERF_FRONTEND is set: the device run serves the pinned frontend only (unset it)');
  const [si, sn] = args.shard.split('/').map((x) => parseInt(x, 10));
  if (!(sn >= 1 && si >= 0 && si < sn)) fail(`--shard ${args.shard}: i/n with 0 <= i < n`);
  if (!args.apk || !existsSync(args.apk)) fail(`no androidTest APK at ${args.apk}: ./gradlew :engine-vitro:assembleDebugAndroidTest`);

  // Every case, whatever panels the host harness captures it at (`frames`): the device run is no panel's.
  let cases = loadCases();
  const corpusSize = cases.length;
  let want = args.cases ? args.cases.split(',').map((s) => s.trim()).filter(Boolean) : null;
  if (args['cases-file']) {
    if (!existsSync(args['cases-file'])) fail(`no --cases-file ${args['cases-file']}`);
    const listed = readFileSync(args['cases-file'], 'utf8').split('\n').map((s) => s.trim()).filter((s) => s && !s.startsWith('#'));
    if (!listed.length) fail(`--cases-file ${args['cases-file']} lists no case`);
    want = [...(want || []), ...listed];
  }
  if (want) {
    const res = want.map(globRe);
    const unknown = want.filter((w, k) => !cases.some((c) => res[k].test(c.id)));
    if (unknown.length) fail(`no case matches ${unknown.join(', ')}`);
    cases = cases.filter((c) => res.some((r) => r.test(c.id)));
  }
  // Each transition's changed entities its own, so transitions of one entity can share a screen (lib/batches.mjs).
  const { cases: aliased, skipped, screens: all } = devicePlan(CORPUS, cases, {
    maxCards: +args['max-cards'], maxIslands: +args['max-islands'], maxIslandArea: +args['max-island-area'],
  });
  cases = aliased;
  // The cases' button-card templates, at the top of the dashboard where button-card reads them, as on the one HA's
  // references were captured from (capture.mjs): without them each templated button-card was its error card, in HA and
  // in Vitro alike (#1599). Every case's, so a screen split in halves later still has its own;
  // checked here, as the cases load, so a conflict fails before the emulator or the fake server is touched.
  let templates;
  try { templates = buttonCardTemplates(cases); } catch (e) { fail(e.message); }
  const dashboardTemplates = Object.keys(templates).length ? { button_card_templates: templates } : {};
  const byId = new Map(cases.map((c) => [c.id, c]));
  // Each screen's HA release (#2882): its cases' (`"ha"`, which batchKey keeps to one per screen), else the corpus's
  // default. The fake serves one at a time, so the default release's screens come first, then each other's
  // (lib/fakerelease.mjs), and the fake starts again once per release, as the host compare's references were captured.
  const pinPy = join(ROOT, 'tools', 'vitro-parity', 'frontend_pin.py');
  const pinnedRelease = (release) => execFileSync(process.env.PYTHON || 'python3', [pinPy, ...(release ? ['--version'] : ['--default'])], {
    encoding: 'utf8', timeout: 60_000, env: release ? { ...process.env, GW_VITRO_PARITY_HA: release } : process.env,
  }).trim();
  const DEFAULT_RELEASE = pinnedRelease(null);
  const releaseOf = (b) => byId.get(b.cases[0]).ha || DEFAULT_RELEASE;
  const mine = byRelease(sortByViewport(shardOf(all, si, sn)), releaseOf, DEFAULT_RELEASE);
  const out = resolve(args.out);
  // An earlier run's summaries and plans of another shard count are gone, and this shard's own: the report reads only
  // the screens the summaries list, and fails a plan left without its summary (#2945). Then this shard's plan.
  startRunFiles(out, si, sn, mine.map((b) => b.id), [...new Set(mine.flatMap((b) => b.cases))].sort());
  const cardCount = mine.reduce((count, b) => {
    const c = byId.get(b.cases[0]);
    return count + (c.view_config || c.panel || c.more_info || c.dialog || c.toast || c.popup ? 0 : b.view.sections.length);
  }, 0);
  console.log(`device parity: ${CANVAS.width}x${CANVAS.height} CSS px at ${CANVAS.density}, widths ${WIDTHS.map((w) => w.css).join('/')} (islands ${ISLAND_WIDTHS.map((w) => w.css).join('/')}), ${cases.length} cases (${Object.keys(skipped).length} not run on the device), ${all.length} screens, shard ${si}/${sn}: ${mine.length} screens, ${mine.reduce((s, b) => s + b.cases.length, 0)} cases (${cardCount} cards, ${mine.filter((b) => byId.get(b.cases[0])?.view_config).length} views, ${mine.filter((b) => b.panel).length} panels)`);

  // Every release the shard draws is one frontend_pin.py pins: an unknown one fails here, not mid-run.
  for (const release of new Set(mine.map(releaseOf))) {
    try { pinnedRelease(release); } catch { fail(`HA ${release} (${mine.filter((b) => releaseOf(b) === release).flatMap((b) => b.cases).join(', ')}): not a release frontend_pin.py pins`); }
    // Its frontend fetched and checked now (frontend_pin.py, no flag): a switch to it is then only the fake's start.
    if (release !== DEFAULT_RELEASE) {
      try {
        execFileSync(process.env.PYTHON || 'python3', [pinPy], { encoding: 'utf8', timeout: 600_000, env: { ...process.env, GW_VITRO_PARITY_HA: release } });
      } catch (e) { fail(`HA ${release}'s frontend couldn't be fetched: ${e.message}`); }
    }
  }
  /** The app start under way (`am instrument`'s adb), for the watchdog to end. */
  let instrument = null;
  // Set by the watchdog: the emulator is started again before the next app start.
  let hung = false;
  const hang = new HangWatch({
    onHang: ({ last, quiet, hangs }) => { onHang(last, quiet, hangs).catch((e) => { console.error(`device parity: ${e.message}`); process.exit(1); }); },
  });
  const onHang = async (last, quiet, hangs) => {
    console.warn(`::warning title=Vitro device parity::nothing happened for ${Math.round(quiet / 60000)} minutes. The last thing seen: ${last}`);
    const said = async (what, ask) => console.warn(`  ${what}: ${(await withTimeout(ask(), 15000).catch((e) => `(${e.message})`)).trim()}`);
    await said("adb's state", () => adb('get-state'));
    await said('boot completed, as Android says', () => shell('getprop sys.boot_completed'));
    await said("logcat's last lines", () => shell('logcat -d -v time -t 400').then((o) => `\n${publicLog(o)}`));
    if (hangs > 1 || !instrument || !process.env.EMULATOR_CMD) {
      console.error(`::error title=Vitro device parity::the run hung${hangs > 1 ? ' again after the emulator was started again' : ''} (last seen: ${last}): stopped, so the job doesn't wait for its time limit. This says nothing about the cards.`);
      process.exit(1);
    }
    hung = true;
    try { instrument.kill('SIGKILL'); } catch { /* gone already */ }
  };
  hang.start();
  // The emulator, checked before anything touches it.
  const qemu = await shell('getprop ro.kernel.qemu; getprop ro.boot.qemu');
  if (!/1/.test(qemu)) fail(`${SERIAL || 'the attached device'} isn't an emulator: refusing`);
  const home = JSON.parse(readFileSync(join(CORPUS, 'home.json'), 'utf8'));
  const tz = home.config?.time_zone;
  const sizePxOf = (c) => `${Math.round(c.width * c.density)}x${Math.round(c.height * c.density)}`;
  const sizePx = sizePxOf(CANVAS);
  let currentSizePx = sizePx;
  const dpi = Math.round(CANVAS.density * 160);
  // The emulator's setup, again after Android restarts its system (a screen that exhausted it): adbd as root, the
  // time zone, animations and automatic time off, the screen's size and density (lib/emulator.mjs).
  const heap = new ShardHeap();
  const prepare = async () => {
    await prepareEmulator({
      adb, shell, withTimeout, waitOrReboot, fail, tz, sizePx, dpi,
      waitForDevice: () => withTimeout(adb('wait-for-device'), 120000).catch(() => {}),
      sleep: (ms) => new Promise((r) => setTimeout(r, ms)),
      log: (m) => console.log(m), warn: (m) => console.warn(m),
    }, heap);
    currentSizePx = sizePx;
  };
  const setUp = async () => {
    await prepare();
    if (!args['no-install']) await adb('install', '-r', '-t', '-g', args.apk);
  };
  await hang.during("the emulator's setup", async () => {
    try {
      await setUp();
    } catch (e) {
      if (!process.env.EMULATOR_CMD) throw e;
      console.warn(`::warning title=Vitro device parity::the emulator's setup failed (${e.message}): starting the emulator again, once`);
      await restartEmulator();
      heap.rebooted();
      await setUp();
    }
  });

  // The fake HA with every screen of this shard as one view of the harness dashboard.
  let fake = await startFakeServer(ROOT, { release: mine.length ? releaseOf(mine[0]) : DEFAULT_RELEASE });
  /** The run's fake across HA releases (#2882), set once the first fake has its home (ReleaseFakes). */
  let fakes = null;
  const views = new Map(mine.map((b) => [b.id, b]));
  // HA's themes and every case's own (#3438), with the grid theme over each (lib/batches.mjs): every card screen's view
  // picks one.
  const themes = { ...(home.themes || {}), themes: withGridThemes(withCaseThemes(cases, home.themes?.themes || {})) };
  const fakePort = new URL(fake.origin).port;
  const startView = (b) => warmup(b.id, byId.get(b.cases[0]).warmup_card);
  // With no fake given (a redraw's recovery), the one that serves once any switch under way is done (ReleaseFakes):
  // never the one a switch just stopped.
  const postHome = async (f) => {
    if (!f) {
      await fakes?.idle();
      f = fakes ? fakes.fake : fake;
    }
    const screens = [...views.values()];
    const dashboardViews = screens.map((b) => b.view);
    for (const b of screens) {
      const start = startView(b);
      if (start) dashboardViews.push(start.view);
    }
    return f.post('/vitro-parity/home', {
      ...home, themes, fixtures_dir: join(CORPUS, 'fixtures'),
      dashboard: { title: 'Vitro device parity', ...dashboardTemplates, views: dashboardViews.map((view) => fixtureFrames(view, fakePort)) },
    });
  };
  const res = await postHome();
  if (res.release !== fake.release) fail(`the fake HA serves HA ${res.release}, not ${fake.release}`);
  // The frontend build the fake's HA serves (its index's app bundle): every screen waits until Vitro's strings are this
  // build's (#2882), not the ones Vitro cached from another release's build on this origin (the run's last switch, or
  // an earlier run on a reused emulator: adb install -r keeps the app's data).
  const appOf = async (f) => {
    const app = frontendAppOf(await (await fetch(f.origin + '/')).text());
    if (!app) throw new Error(`the fake HA's index (HA ${f.release}) names no frontend build`);
    return app;
  };
  // Read with the first screen (ReleaseFakes.ready), as after a switch: an index that can't be read is that screen's
  // unreadable build (it waits, then is not ready) and is read again for the next, never the run's end (#2927 review).
  let fakeApp = null;
  fakes = new ReleaseFakes(fake, {
    start: (release) => startFakeServer(ROOT, { port: fakePort, release }),
    setup: (f) => postHome(f),
    appOf, app: null, log: (m) => console.log(`  ${m}`),
  });
  // The screen /next took while the fake starts again for its release, handed out once it serves it.
  let waiting = null;
  const nowEpoch = Math.round(res.now);
  // The instant (epoch ms) a screen's clocks stand at: the fake's, for every screen but one of cases that keep the
  // emulator's running clock (`live_clock`, lib/batches.mjs holdsClock).
  const heldNow = (b) => (b && !b.live_clock ? nowEpoch * 1000 : null);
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
  // And held there: set back every 20 s, so the clock never leaves the fake's minute (10:08, home.json's whole
  // minute). A screen can take over a minute to settle on one side, and the pin right before each capture then
  // turned the clock back from 10:09 to 10:08 only 1.5 s before the screenshot, sooner than a card that redraws its
  // time every few seconds catches up: CI read 10:08 on HA's clock card and 10:09 on Vitro's, and "35 minutes ago"
  // against "36". Kept within 20 s of the instant, every time a card shows reads the same minute whenever it last drew.
  let pinning = false;
  const pin = setInterval(() => {
    if (pinning) return;
    pinning = true;
    setClock(nowEpoch).catch(() => { /* the emulator is restarting: the next /begin sets it again */ }).finally(() => { pinning = false; });
  }, 20_000);
  pin.unref();

  const queue = [...mine];
  /** Cases whose own screen Vitro handed to HA's frontend on the device. */
  const frontend = {};
  /**
   * Redraws spent on screens where Vitro drew no frame after its layout. Each one costs about a minute (the web page,
   * then Vitro's capture waiting for frames), and a theme that stops every card's frames (CI: the glass cases) would
   * split its batch down to each card and run the shard past its time limit. Past [UNFRAMED_SPLITS] the batch isn't
   * drawn again: its cards stay unsettled (not judged), and the log says so.
   */
  let unframedSplits = 0;
  // Vitro screens with no frame after their layout, in a row in this app start, and the restarts spent on them (#2946):
  // after two, the next /next ends the app start ([restartPending]) and a fresh one draws them (lib/redraw.mjs frameStall).
  const frameState = frameStall.start();
  let restartPending = false;
  /** The app's Zoom this app start draws at: the next screen's as it started (`zoom`, #4239). */
  let startZoom = 0;
  /**
   * The halvings each original screen may spend finding the card that hands it to HA's frontend when Vitro's log names
   * none (lib/culprits.mjs). Past it, the part's cards are reported unsettled (not judged), and the shard goes on.
   */
  const frontendBisects = new SplitBudget();
  /** Cases the run couldn't settle, and why: the manifest's `unsettled` (DeviceParityReportTest lists them). */
  const unsettled = {};
  /**
   * Screens whose strategy config hold ran out of time, or whose hook was broken (lib/confighold.mjs, #1874), by screen:
   * the page's `configHold` and the screen's cases. The log has the annotation, the run's summary keeps them, and a
   * broken one fails the run once the summary is written ([brokenHoldFailure]).
   */
  const configHolds = {};
  /** The draws whose HA panel was rebuilt once (lib/panelrebuild.mjs, #5191), a note each. */
  const panelRebuilds = [];
  /** The screens drawn once more because Vitro left them empty: id -> { cases, again } (lib/redraw.mjs, emptiedNote). */
  const emptied = {};
  /**
   * Draws [b] again in front of the queue: in halves for a card HA's frontend draws (a quick screen each), card by card
   * after a crash or a hang (each one costs minutes, and can take the emulator with it: one more finds the culprit).
   */
  const splitAgain = async (b, why, named = []) => {
    const parts = splitBatch(b, byId, why, named);
    for (const p of parts) views.set(p.id, p);
    await postHome();
    queue.unshift(...parts);
    console.warn(`  ${b.id}: ${why} with ${b.cases.length} cards: drawing it again as ${parts.map((p) => `${p.id} (${p.cases.length})`).join(' + ')}`);
  };
  /**
   * The cases of [batch] that made Vitro hand it to HA's frontend (lib/culprits.mjs): the ones its log names, read once
   * more when the read times out or has no line yet, else the ones whose card is decided at run time, else none.
   */
  const frontendCulprits = (batch) => findCulprits({
    id: batch.id, cases: batch.cases.map((id) => byId.get(id)),
    read: (ms) => withTimeout(shell(CULPRIT_LOG), ms), warn: (m) => console.warn(`  ${m}`),
  });
  let current = null;
  let currentStart = 0;
  /** When the current screen's draw started (/next): the adb drops since then are its own ([adbWatch]). */
  let drawStart = 0;
  /** The screens drawn again after an adb drop, and what dropped (the manifest's `adb`). */
  const adbScreens = {};
  let done = {};
  const failures = {};
  // Screens whose canvas size never took, and planned screens a side drew empty (#2747): they fail the run.
  const guard = new ScreenGuard();
  const timeoutMs = +args.timeout * 1000;
  const probe = probeSource(topLevelViewCards);
  const inter = interBytes();
  const webCacheDir = args['web-cache'] ? resolve(args['web-cache']) : null;
  const webCacheMode = webCacheDir ? (args['web-cache-mode'] || 'read-write') : 'off';
  const webCacheRead = webCacheMode === 'read' || webCacheMode === 'read-write';
  const webCacheWrite = webCacheMode === 'write' || webCacheMode === 'read-write';
  // The key of the set to read, when it isn't this code's own: one lib/keptset.mjs found to fit, or is to prove fits.
  const webGlobalHash = webCacheDir ? args['web-cache-key'] || webCacheGlobalHash(ROOT) : null;
  const webCacheStats = { hits: 0, misses: 0, savedMs: 0, written: 0 };
  // CI's readers draw a few of the screens they could reuse all the same, to see that the set still holds.
  const reuse = webCacheMode === 'read' ? new ReuseCheck(out, {
    from: args['web-cache-from'], key: webGlobalHash, prove: args['web-cache-prove'] === 'true', ...(process.env.GITHUB_RUN_ID ? { seed: `${process.env.GITHUB_RUN_ID} ${args.shard}` } : {}),
  }) : null;
  // Android's build on the emulator: another system image can draw HA's page another way (its fonts, its GPU stack).
  const emulatorImage = webCacheDir ? (await shell('getprop ro.build.fingerprint')).trim() : null;
  if (webCacheDir) console.log(`device parity: web render cache (${webCacheMode}) at ${webCacheDir} (global ${webGlobalHash.slice(0, 12)})`);

  const body = (req) => new Promise((ok, no) => { const ch = []; req.on('data', (d) => ch.push(d)); req.on('end', () => ok(Buffer.concat(ch))); req.on('error', no); });
  // HA's page (the fake's origin) asks too, cross-origin: every answer allows it.
  const send = (res, code, obj) => { const b = Buffer.from(typeof obj === 'string' ? obj : JSON.stringify(obj)); res.writeHead(code, { 'Content-Type': typeof obj === 'string' ? 'text/plain' : 'application/json', 'Content-Length': b.length, 'Access-Control-Allow-Origin': '*', 'Cache-Control': 'no-store' }); res.end(b); };
  // The web probe: the test asks for one (POST /probe/request), HA's page picks it up (GET /probe/next), runs it and
  // posts the answer (POST /probe/result), and the test collects it (GET /probe/result).
  let probeWanted = null;
  /** The engine drawing the current screen (POST /begin): web probes are the web stage's only. */
  let stage = null;
  const probeAnswers = new Map();
  const probeLog = new ProbeLog();
  let pagePolling = null;
  // What each of Vitro's island pages on the current screen reports (the parity extension's content.js, by the island's
  // slot id: POST /island/state), for the test to wait on (GET /island/states, DeviceParityRun.waitForIslands). Each
  // engine's screen starts with none (POST /begin).
  let islandStates = new Map();
  // How loaded the emulator is while Vitro draws the current screen (lib/load.mjs): started at Vitro's /begin, read at
  // its /result. Its summary goes into the screen's batch.json (`load`, one per draw) and the log.
  let sampler = null;
  const stopSampler = async () => {
    const s = sampler;
    sampler = null;
    return s ? s.stop().catch(() => null) : null;
  };
  /** Sets the slots screen [b] plans, as DeviceParityRun is told them: what ScreenGuard holds each side's capture to. */
  const expectations = (b) => Object.assign(b, batchSlots(b, byId.get(b.cases[0]), (id) => refOf(id)?.slots?.length ?? 1, slotsBefore));
  /** Screen [b]'s key in the web render cache, once its [expectations] are set and the fake serves its release. */
  const webKeyOf = (b, globalHash = webGlobalHash) => webScreenKey({
    batch: b, casesById: byId, release: releaseOf(b), fakeApp, dashboardTemplates, home, globalHash, emulatorImage,
  });
  // Each answer closes its connection: the test app never posts on one the server dropped while it drew (#2994).
  const server = controlServer(async (req, res) => {
    try {
      const u = new URL(req.url, 'http://x');
      // What the test app does, never what a page left open keeps polling. /next counts once it hands out a screen.
      if (APP_STEPS.has(u.pathname)) hang.saw(`${current?.id ?? 'no screen'}, ${stage ?? 'no'} side: ${u.pathname}`);
      if (req.method === 'GET' && u.pathname === '/plan') {
        startZoom = (waiting || queue[0])?.zoom || 0;
        const { status, body } = heap.plan(u, { origin: fake.origin, dashboard: 'vitro-harness', zoom: startZoom });
        return send(res, status, body);
      }
      // Inter for HA's page (the parity extension adds it as a FontFace), as the host capture gives it to Chromium.
      if (req.method === 'GET' && u.pathname === '/font/inter.ttf') {
        res.writeHead(200, { 'Content-Type': 'font/ttf', 'Content-Length': inter.length, 'Access-Control-Allow-Origin': '*', 'Cache-Control': 'max-age=3600' });
        return res.end(inter);
      }
      if (req.method === 'POST' && u.pathname === '/probe/request') {
        const b = JSON.parse(await body(req) || '{}');
        const id = `p${Date.now()}${Math.random().toString(36).slice(2, 6)}`;
        // The capture's probes (freeze) also put every card at a whole device pixel (align, lib/devicepage.mjs). On a More
        // Info screen, once its cards have drawn, the test asks for the entity's dialog (`moreInfo`): the probe opens HA's
        // More Info for it and reads the dialog as the screen's one slot.
        const moreInfo = typeof b.moreInfo === 'string' && current?.more_info === b.moreInfo ? b.moreInfo : null;
        const dialogKind = typeof b.dialogKind === 'string' && current?.dialog === b.dialogKind ? b.dialogKind : null;
        // A vacuum's clean-areas view (#1907): the probe opens it in HA's dialog and picks the areas, in order.
        const dialogOpts = stage === 'vitro' && current?.more_info_handoff ? { passive: true } : moreInfo ? {
          ...(current.more_info_tab ? { moreInfoTab: current.more_info_tab, ...(current.more_info_tab === 'details-yaml' ? { editorOnly: EDITOR_ONLY } : {}) } : {}),
          ...(Array.isArray(current.more_info_clean_areas) ? { moreInfoCleanAreas: current.more_info_clean_areas } : {}),
          ...(current.more_info_light_color ? { moreInfoLightColor: true } : {}),
          // A two-way camera's Talk state (#2880): the probe sends HA's dialog its player's events.
          ...(current.more_info_camera_talk ? { moreInfoCameraTalk: current.more_info_camera_talk } : {}),
          ...(current.more_info_camera_zoom === true ? { moreInfoCameraZoom: true } : {}),
        } : (dialogKind ? { dialogKind } : {});
        const panelOpts = current?.panel ? {
          panel: current.panel,
          ...(current.panel_action ? { panelAction: current.panel_action } : {}),
          ...(current.panel_search ? { panelSearch: current.panel_search } : {}),
        } : {};
        const chromeOpts = current?.chrome ? { chrome: b.chromeAction === false ? { ...current.chrome, action: undefined } : current.chrome } : {};
        const toastOpts = b.toast && current?.toast ? { toast: current.toast } : {};
        const popUpOpts = b.popup && current?.popup ? { popup: current.popup } : {};
        const compareOpts = b.energyCompare && current?.energy_compare ? { energyCompare: screenCompare(current.cases.map((id) => byId.get(id))) } : {};
        const regionsOpt = Array.isArray(current?.regions) && current.regions.length ? { regions: current.regions } : {};
        const navigation = current && stage === 'web' ? startView(current)?.navigation : undefined;
        const referenceBatch = stage === 'web' ? current?.id : undefined;
        probeLog.request(id, current);
        probeWanted = { id, src: `(${probe})(${JSON.stringify({ referenceBatch, navigation, ...probeActions(b.freeze, current, b.toast || b.popup), ...(moreInfo ? { moreInfo } : {}), ...dialogOpts, ...panelOpts, ...chromeOpts, ...toastOpts, ...popUpOpts, ...compareOpts, ...regionsOpt, ...(b.frameMark ? { frameMark: true } : {}), ...(b.cardTap && current?.card_tap ? { cardTap: { ...current.card_tap, width: current.onlyWidth?.css } } : {}), ...(current?.card_zoom ? { cardZoom: true } : {}), ...(current?.marquee_ms ? { marqueeMs: current.marquee_ms } : {}), ...(b.chartsInView ? { chartsInView: true } : {}) })})` };
        return send(res, 200, { id });
      }
      if (req.method === 'GET' && u.pathname === '/probe/next') {
        const page = u.searchParams.get('url') || '';
        const probeBatch = u.searchParams.get('batch') || '';
        if (current && pagePolling !== `${current.id} ${page}`) {
          pagePolling = `${current.id} ${page}`;
          console.log(`  ${current.id} web: the page asks for probes (${page.replace(fake.origin, '')})`);
        }
        // The reference and a Vitro hand-off have different batch tags, even on the same dashboard and entity.
        const ours = probeMatchesBatch({ current, stage, pageUrl: page, probeBatch, origin: fake.origin });
        if (!ours) return send(res, 200, {});
        const w = probeWanted;
        probeWanted = null;
        return send(res, 200, w || {});
      }
      if (req.method === 'POST' && u.pathname === '/probe/result') {
        const r = JSON.parse(await body(req));
        if (r.error) console.warn(`  probe error: ${String(r.error).slice(0, 500)}`);
        const line = probeLog.answer(r);
        if (line) console.log(line);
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
      if (req.method === 'POST' && u.pathname === '/island/state') {
        const r = JSON.parse(await body(req) || '{}');
        if (typeof r.id === 'string' && /^[A-Za-z0-9]{1,64}$/.test(r.id) && r.state && typeof r.state === 'object') {
          if (!islandStates.has(r.id) && islandStates.size >= 200) return send(res, 200, {});
          islandStates.set(r.id, { ...r.state, at: Date.now() });
        }
        return send(res, 200, {});
      }
      if (req.method === 'GET' && u.pathname === '/island/states') {
        // Each with its age (ms), so the test can tell a page that stopped reporting (one closed) from a live one.
        const now = Date.now();
        return send(res, 200, Object.fromEntries([...islandStates].map(([k, v]) => [k, { ...v, age: now - v.at }])));
      }
      if (req.method === 'GET' && u.pathname === '/next') {
        // Vitro's window stopped handing frames for this app start (frameStall): this start draws nothing more, and the
        // driver's loop starts a fresh one for the screens still queued (a screen waiting for its release's fake waits on).
        if (restartPending) {
          restartPending = false;
          current = null;
          return send(res, 200, { done: true });
        }
        // GeckoView takes the zoom once, as its process starts: a screen of another one is the next app start's.
        const next = waiting || queue[0];
        if (next && (next.zoom || 0) !== startZoom) {
          current = null;
          return send(res, 200, { done: true });
        }
        const screen = waiting || queue.shift() || null;
        waiting = null;
        current = screen;
        if (!screen) return send(res, 200, { done: true });
        // A screen of another HA release (#2882): the fake starts again on its port, serving that one. The test asks
        // again until it does, never waiting on one request (ReleaseFakes).
        let ready;
        try {
          ready = await fakes.ready(releaseOf(screen));
        } catch (e) {
          // No fake for that release: its screens can't be drawn. They fail now, said as such, and the run goes on.
          const release = releaseOf(screen);
          const lost = [screen, ...queue.filter((b) => releaseOf(b) === release)];
          for (let k = queue.length - 1; k >= 0; k--) if (releaseOf(queue[k]) === release) queue.splice(k, 1);
          for (const b of lost) for (const id of b.cases) failures[id] = { why: `the fake HA didn't start serving HA ${release} (${e.message})`, batch: b.id, log: '' };
          console.warn(`  the fake HA didn't start serving HA ${release} (${e.message}): ${lost.length} screen(s) failed`);
          current = null;
          return send(res, 200, { wait: true, retryMs: 0 });
        }
        if (!ready) {
          waiting = screen;
          current = null;
          return send(res, 200, { wait: true, retryMs: 1000 });
        }
        fake = ready.fake;
        fakeApp = ready.app;
        currentStart = Date.now();
        drawStart = currentStart;
        hang.saw(`${current.id} handed out (${current.cases.slice(0, 3).join(', ')}${current.cases.length > 3 ? ', …' : ''})`);
        const c0 = byId.get(current.cases[0]);
        expectations(current);
        // A whole view has no planned count, and waited 15 s on each side for whatever it draws. Its first draw goes on
        // once it holds a count something knows: the committed reference's on HA's side, HA's own on Vitro's.
        // A screen of cards has one, the cards at every width, but some cards draw nothing at some widths: 133 of 1183
        // screens drew fewer on both sides, and Vitro waited out the 15 s for cards HA's page had just shown not to come.
        const count = countKnown(current, c0);
        current.byCount = count.vitro;
        // Content-addressed web render cache: skip GeckoView when an identical screen was already rendered.
        let skipWeb = false;
        let cachedWebSlots = 0;
        let webCalendarScrolls = null;
        let webWholeTops = [];
        if (webCacheDir && isWebCacheEligible(current)) {
          const cacheKey = webKeyOf(current);
          current.webCacheKey = cacheKey;
          if (webCacheRead && current.redrawn !== 'count') {
            const hit = readWebCache(webCacheDir, cacheKey, current);
            if (hit && reuse) {
              const release = releaseOf(current);
              reuse.plan(release, [current, ...queue].filter((b) => releaseOf(b) === release && isWebCacheEligible(b)
                && readWebCache(webCacheDir, webKeyOf(expectations(b)), b)).map((b) => b.id));
            }
            if (hit && reuse?.takes(current.id, hit, current.cases)) {
              console.log(`  ${current.id} web: drawn again to check the reused pictures`);
            } else if (hit) {
              const dir = join(out, current.id);
              mkdirSync(dir, { recursive: true });
              copyFileSync(hit.pngPath, join(dir, 'web.png'));
              const restored = { ...hit.json, batch: current.id, cachedWeb: true };
              writeFileSync(join(dir, 'web.json'), JSON.stringify(restored, null, 1));
              if (restored.oraclePatchSha256) current.oraclePatchSha256 = restored.oraclePatchSha256;
              guard.sized(current.id, 'web');
              guard.drew(current.id, 'web', restored.dump?.slots?.length ?? 0, current.expectSlots);
              const hold = configHoldNote(current.id, restored.dump?.configHold);
              if (hold) {
                console.warn(hold.line);
                configHolds[current.id] = { ...restored.dump.configHold, cases: current.cases || [] };
              }
              const dpr = restored.dump?.dpr ?? CANVAS.density;
              const bottom = Math.max(0, ...(restored.dump?.slots || []).map((x) => (x.y + x.h) * dpr + (restored.dump?.viewY || 0)));
              if (restored.screen?.h && bottom > restored.screen.h && current.cases.length > 1) {
                current.overflow = true;
                console.warn(`  ${current.id}: its cards run ${Math.round((bottom - restored.screen.h) / dpr)} px past the screen`);
              }
              skipWeb = true;
              cachedWebSlots = restored.dump.slots.length;
              current.webDraw = { slots: cachedWebSlots, byCount: !!restored.byCount };
              webWholeTops = webWholeTopsFromDump(restored.dump);
              webCalendarScrolls = (!current.more_info && !current.toast && !current.popup && !current.dialog) ? webCalendarScrollsFromDump(restored.dump) : {};
              webCacheStats.hits++;
              webCacheStats.savedMs += Number(restored.ms) || 0;
              console.log(`  ${current.id} web: ${cachedWebSlots} slots, ${restored.dump?.texts?.length ?? 0} texts, cached (saved ${restored.ms} ms)`);
            } else {
              webCacheStats.misses++;
            }
          }
        }
        const navigation = startView(current)?.navigation;
        const target = `/${HARNESS}/${current.id}`;
        const canvas = current.canvas || CANVAS;
        return send(res, 200, {
          id: current.id,
          url: fake.origin + (current.panel || navigation?.from || target),
          harnessUrl: fake.origin + target,
          ...(skipWeb ? { skipWeb: true, cachedWebSlots, webCalendarScrolls, webWholeTops } : {}),
          // Vitro's strings must be this build's before its screen counts (DeviceParityRun, #2882): after a switch, and
          // on a reused emulator, whose app kept the strings it cached from another release's build on this origin.
          frontendApp: fakeApp,
          dark: c0.dark !== false,
          expect: current.expectSlots, timeoutMs,
          ...(current.byCount ? { byCount: true, knownSlots: countKnown(current, byId.get(current.cases[0])).web ? refOf(current.cases[0])?.slots?.length ?? 0 : 0 } : {}),
          canvasW: Math.round(canvas.width * canvas.density),
          canvasH: Math.round(canvas.height * canvas.density),
          ...(current.viewport ? { viewport: current.viewport } : {}),
          // The screen's profile language, which GeckoView's page starts in (lib/batches.mjs profileLanguage).
          lang: profileLanguage(views.get(current.id)?.fixture, home),
          // The instant both sides' clocks are held at on this screen (epoch ms), or 0 (heldNow): Vitro's VitroClock, set
          // by DeviceParityRun; the pages' Date from the fake (POST /begin).
          now: heldNow(current) || 0,
          // A More Info screen: the entity whose More Info the test opens on each side once the cards have drawn, and
          // whose dialog is then the screen's one slot (lib/batches.mjs).
          ...(current.more_info ? { moreInfo: current.more_info } : {}),
          ...(current.more_info_handoff ? { moreInfoHandoff: true } : {}),
          ...(current.more_info && current.more_info_tab ? { moreInfoTab: current.more_info_tab } : {}),
          ...(current.dialog ? { dialog: current.dialog } : {}),
          ...(current.more_info && current.more_info_light_color ? { moreInfoLightColor: true } : {}),
          // And the vacuum's clean-areas view with its picks, which DeviceParityRun opens in Vitro's sheet (#1907).
          ...(current.more_info && Array.isArray(current.more_info_clean_areas) ? { moreInfoCleanAreas: current.more_info_clean_areas } : {}),
          // And the camera's Talk state, which DeviceParityRun tells Vitro's sheet (#2880, CameraTalkStep).
          ...(current.more_info && current.more_info_camera_talk ? { moreInfoCameraTalk: current.more_info_camera_talk } : {}),
          // Its picture zoomed, with the player's controls up (#2424).
          ...(current.more_info_camera_zoom === true ? { moreInfoCameraZoom: true } : {}),
          // A two-way camera, Talk step or not: Vitro's page gets a WebRTC player that can talk (CameraTalkProbe).
          ...(current.camera_can_talk ? { cameraCanTalk: true } : {}),
          // A native panel screen (#2122): History or Logbook, optional recorder prefs and Add target picker step.
          ...(current.panel ? { panel: current.panel } : {}),
          ...(current.panel_action ? { panelAction: current.panel_action } : {}),
          ...(current.panel_search ? { panelSearch: current.panel_search } : {}),
          ...(current.recorder ? { recorder: current.recorder } : {}),
          // Dashboard header, overflow menu, and docked/overlay sidebar chrome screens (#2211).
          ...(current.chrome ? { chrome: current.chrome } : {}),
          // Toast notification screens (#2213).
          ...(current.toast ? { toast: current.toast } : {}),
          // The `#hash` of a pop-up to open over the view (#3362).
          ...(current.popup ? { popup: current.popup } : {}),
          // A tap on the screen's card once it has drawn (lib/cardtap.mjs).
          ...(current.card_tap ? { cardTap: current.card_tap } : {}),
          // Its charts zoomed (`card_zoom`): the page's by its probe, Vitro's once they're drawn.
          ...(current.card_zoom ? { cardZoom: true } : {}),
          // Bubble marquee held partway through its scroll (`marquee_ms`, #4025).
          ...(current.marquee_ms ? { marqueeMs: current.marquee_ms } : {}),
          // The comparison the energy cards show, asked for once they have drawn (EnergyCompareStep), and HA's kept choices.
          ...(current.energy_compare ? { energyCompare: screenCompare(current.cases.map((id) => byId.get(id))) } : {}),
          ...(current.storage ? { storage: current.storage } : {}),
          ...(Array.isArray(current.regions) && current.regions.length ? { regions: current.regions } : {}),
          // A transition screen: the slots its states before draw (expectBefore), then POST /transition, then [expect].
          ...(current.transition ? { transition: true, expectBefore: current.expectBefore } : {}),
        });
      }
      if (req.method === 'POST' && u.pathname === '/begin') {
        const b = JSON.parse(await body(req));
        stage = b.engine;
        probeWanted = null;
        probeAnswers.clear();
        islandStates = new Map();
        await stopSampler();
        if (b.engine === 'vitro') sampler = startSampler(() => withTimeout(shell(LOAD_CMD), 10000));
        const batch = views.get(b.batch);
        // Switch the emulator display size when this screen uses another viewport profile (#2122). Shards are sorted
        // by viewport so this runs at most four times per shard. Only advance currentSizePx once `wm size` confirms
        // the change, so a dropped command is retried on the next batch rather than silently drawing at the wrong size.
        const wantSizePx = sizePxOf(batch.canvas || CANVAS);
        const sw = await switchViewportSize({
          shell,
          currentSizePx,
          wantSizePx,
          log: (m) => console.log(`${m} (${batch.viewport || 'default'})`),
        });
        currentSizePx = sw.sizePx;
        // This side's attempt at the screen: a redraw sets the size again, and its own outcome is what counts.
        if (sw.ok) {
          guard.sized(b.batch, b.engine);
        } else {
          // Drawn anyway, for what the captures show, but the screen fails: the cards aren't at the canvas's size.
          guard.refused(b.batch, b.engine, wantSizePx, sw.actual);
          console.warn(`  viewport: wm size ${wantSizePx} did not take effect (actual ${sw.actual || 'unknown'})`);
        }
        // With the screen's stylesheets (a case's `resources`), which the fake lists as Lovelace resources until the next
        // screen: HA's page adds each as its loadLovelaceResources does, and Vitro loads the fonts they declare.
        const selected = await fake.post('/vitro-parity/case', {
          id: b.batch, fixture: fixtureForEngine(batch, b.engine), resources: batch.resources || [],
          ...(batch.chrome_dashboard ? { dashboard: batch.chrome_dashboard } : {}),
        });
        if (b.engine === 'web') batch.oraclePatchSha256 = selected.oraclePatchSha256;
        // The screen's held clock (heldNow), or none: the parity extension holds HA's page's Date there before its first
        // script, asking the fake (GET /api/vitro-parity/held), and DeviceParityRun holds Vitro's own clock (VitroClock)
        // at the same instant, which Vitro writes into each of its island pages too (WebIslandCardView.heldClockScript).
        await fake.post('/vitro-parity/held', { now: heldNow(batch) });
        // The clock every card reads (relative times, the clock card): the fake's instant, set again before each
        // engine draws so a long batch doesn't drift a minute.
        await setClock(nowEpoch);
        return send(res, 200, {});
      }
      if (req.method === 'POST' && u.pathname === '/transition') {
        // A transition screen, once the engine drew its states before (DeviceParityRun): the fake changes them as HA
        // does (a removed entity by id, a changed one in full, then each subscribed condition checked again), and the
        // page draws again. The next engine's /begin sets the states before again.
        if (!current?.transition) return send(res, 400, 'not a transition screen');
        const r = await fake.post('/vitro-parity/transition', { states: current.transition });
        console.log(`  ${current.id} ${stage}: the change pushed (${(r.added || []).length} changed, ${(r.removed || []).length} removed)`);
        return send(res, 200, r);
      }
      if (req.method === 'POST' && u.pathname === '/clock') {
        // Right before each engine's capture (DeviceParityRun): the clock back to the fake's instant, so a clock card, a
        // relative time or a graph's time axis reads the same minute on both sides however long each page took to settle.
        await setClock(nowEpoch);
        return send(res, 200, {});
      }
      if (req.method === 'POST' && u.pathname === '/png') {
        // Each engine's screenshot, raw, before its result (the test posts it apart to keep its heap small).
        const batch = u.searchParams.get('batch') || '';
        const engine = u.searchParams.get('engine') || '';
        if (!views.has(batch) || !['web', 'vitro'].includes(engine)) return send(res, 400, 'unknown batch or engine');
        // Only the current screen's: a late one would overwrite its next draw's (see /result).
        if (!current || current.id !== batch) return send(res, 200, {});
        mkdirSync(join(out, batch), { recursive: true });
        writeFileSync(join(out, batch, `${engine}.png`), await body(req));
        return send(res, 200, {});
      }
      if (req.method === 'POST' && u.pathname === '/result') {
        const r = JSON.parse(await body(req));
        if (r.viewportError) currentSizePx = null;
        // A result for a screen that isn't the current one any more (a late one from an app start that already ended,
        // its screen queued again after an adb drop) is dropped: the screen's next draw writes its own.
        if (!current || current.id !== r.batch) {
          console.warn(`  ${r.batch} ${r.engine}: a result for a screen not being drawn now: dropped`);
          return send(res, 200, {});
        }
        // This draw's identity, checked again after the waits below (lib/adbdrop.mjs, sameDraw).
        const draw = drawToken(current, drawStart);
        const dir = join(out, r.batch);
        mkdirSync(dir, { recursive: true });
        if (r.png) writeFileSync(join(dir, `${r.engine}.png`), Buffer.from(r.png, 'base64'));
        delete r.png;
        if (r.engine === 'web') {
          const batch = views.get(r.batch);
          Object.assign(r, oracleStamp(batch.fixture?.oracle_patch, batch.oraclePatchSha256));
        }
        // What the fake's camera transports served by then (lib/camerarecord.mjs), on a screen that streamed one.
        const cameras = cameraRecord(await fetch(`${fake.origin}/clarity/cameras`).then((x) => x.json()).catch(() => null));
        if (cameras) r.fakeCameras = cameras;
        writeFileSync(join(dir, `${r.engine}.json`), JSON.stringify(r, null, 1));
        console.log(`  ${r.batch} ${r.engine}: ${r.dump?.slots?.length ?? 0} slots, ${r.dump?.texts?.length ?? 0} texts, ${r.ms} ms${r.stable ? '' : ' (not stable)'}${r.framed === false ? ' (NO FRAME after its layout)' : ''}${r.ready ? '' : ' (NOT READY)'}${r.dump?.popUpCover ? ` (its pop-up is under a ${r.dump.popUpCover})` : ''}`);
        if (r.cardTapBars?.length > 1) console.warn(`  ${r.batch} ${r.engine}: the box was for another bar than the one under the tap, tapped again: ${JSON.stringify(r.cardTapBars)}`);
        // Gecko pressed the menu button again after its tap (HeaderOverflowTap.kt, #5681): said each time, to see how often.
        if (r.pressEnded) console.warn(`  ${r.batch} ${r.engine}: ${(views.get(r.batch)?.cases || []).join(', ')}: the menu button was ${r.pressEnded}, ended with a touch cancel`);
        if (r.overflowRetaps) console.warn(`  ${r.batch} ${r.engine}: ${(views.get(r.batch)?.cases || []).join(', ')}: the overflow menu stayed closed, tapped ${r.overflowRetaps} more time(s)`);
        guard.drew(r.batch, r.engine, r.dump?.slots?.length ?? 0, views.get(r.batch)?.expectSlots);
        if (r.blank) {
          // A capture of one flat fill while the page held cards (DeviceParityRun): the screen is drawn once more.
          views.get(r.batch).blank = true;
          console.warn(`  ${r.batch} ${r.engine}: the capture stayed blank`);
        }
        if (r.engine === 'web' && r.dump) {
          // The dump paired with the retained screenshot, even when a later capture was discarded (#1309).
          if (r.dump.lockPulse) console.log(`  ${r.batch} web: retained lock probe ${JSON.stringify(r.dump.lockPulse)}`);
          // The parity extension's strategy config hold, out of time or broken: said where CI shows it (#1874).
          const hold = configHoldNote(r.batch, r.dump.configHold);
          if (hold) {
            console.warn(hold.line);
            configHolds[r.batch] = { ...r.dump.configHold, cases: views.get(r.batch)?.cases || [] };
          }
          const rebuilt = panelRebuildNote(r.batch, views.get(r.batch)?.cases || [], r.dump.panelRebuild);
          if (rebuilt) {
            console.warn(`::warning title=Vitro device parity::${rebuilt}`);
            panelRebuilds.push(rebuilt);
          }
          // Cards that run past the screen's bottom aren't in its screenshot: the screen is drawn again in halves (the
          // Vitro side of this one still runs, and is dropped). A card taller than the whole screen stays as it is.
          const batch = views.get(r.batch);
          batch.textsLate = textsMissing(r.dump);
          batch.webDraw = { slots: r.dump.slots?.length ?? 0, byCount: !!r.byCount, missingStrategyText: r.dump.missingStrategyText };
          const dpr = r.dump.dpr ?? CANVAS.density;
          const bottom = Math.max(0, ...(r.dump.slots || []).map((x) => (x.y + x.h) * dpr + (r.dump.viewY || 0)));
          if (bottom > r.screen.h && batch.cases.length > 1) {
            batch.overflow = true;
            console.warn(`  ${r.batch}: its cards run ${Math.round((bottom - r.screen.h) / dpr)} px past the screen`);
          }
          reuse?.drew(r.batch, r, join(dir, 'web.png'));
          if (webCacheWrite && batch.webCacheKey && isCacheableWebResult(batch, r) && existsSync(join(dir, 'web.png'))) {
            try {
              // What the screen shows, whatever drew it: a later set finds it by this (compareSets, lib/keptset.mjs).
              const named = { ...r, screenId: webKeyOf(batch, ''), cases: batch.cases };
              if (writeWebCache(webCacheDir, batch.webCacheKey, join(dir, 'web.png'), named)) webCacheStats.written++;
            } catch (e) {
              console.warn(`  ${r.batch} web: couldn't write cache (${e.message})`);
            }
          }
        }
        if (r.engine === 'vitro') {
          const batch = views.get(r.batch);
          const load = await stopSampler();
          console.log(`  ${loadNote(r.batch, load)}`);
          (batch.loads ||= []).push(load);
          // First of all: a draw that saw the emulator's adb connection drop (#1691). Its pages lost the fake HA and this
          // server with the reverse ports, so its capture shows that, not the cards: drawn again once adb is back, at most
          // MAX_ADB_REDRAWS times, its flags from this draw (blank, overflow) dropped with it. Never judged. The connection
          // is checked once more first, for a drop in the draw's last seconds, which the poll may not have seen yet.
          await adbWatch.idle();
          await adbWatch.check(() => withTimeout(adb('get-state'), 15000));
          // The waits above can take 20 s: if its app start ended meanwhile, its screen was settled there, and another
          // draw (another screen, or this one again) may have begun. Then this result is stale, and judging it would set
          // current to null under the new draw, whose results would all be dropped and its cards never reported.
          if (!sameDraw(draw, current, drawStart)) {
            console.warn(`  ${r.batch} vitro: its draw ended while its result was checked (another draw began): dropped`);
            return send(res, 200, {});
          }
          const drops = adbWatch.since(draw.at);
          if (drops.length) {
            // The screen is claimed here, with nothing awaited since it was found still current: its app start ending
            // while adb is recovered below mustn't queue it a second time.
            current = null;
            await settleDrops({ batch, drops, queue, failures, adbScreens, recover: recoverAdb, warn: (m) => console.warn(`  ${m}`) });
            return send(res, 200, {});
          }
          // What to do with the result, in lib/redraw.mjs's order: drawn once more (at most once a screen) for a capture
          // that stayed blank, at once; split for an overflow, no frame or HA's frontend; drawn once more for an island
          // not drawn, or islands that hadn't gone still (#1721), once the screen isn't split for another reason; else kept.
          // Two Vitro screens in a row with no frame after their layout, a screen's own redraw included: its window stopped
          // handing frames for this app start (#2946: CI's shard 18 drew 7 cards blank, each redraw in the same start blank
          // too). This screen goes back on the queue, never kept, and the app starts again before it. An earlier screen of
          // the run that was kept is drawn again too; one split or drawn again already has its parts on the queue.
          const stall = frameStall(frameState, batch.id, r);
          if (stall.restart) {
            const again = stall.screens.filter((id) => id !== batch.id && done[id] !== undefined);
            done = withoutScreens(done, again);
            // Each drawn afresh: the stalled start's retries (a blank capture drawn once more) don't carry over.
            queue.unshift(...[batch, ...again.map((id) => views.get(id))].map(freshDraw));
            restartPending = true;
            console.warn(`::warning title=Vitro device parity::${batch.id}: Vitro drew no frame after its layout on ${stall.screens.length > 1 ? `${stall.screens.length} screens` : 'two draws'} in a row (${stall.screens.join(', ')}): its window stopped handing frames for this app start (#2946). Starting the app again, then drawing ${[batch.id, ...again].join(', ')} again`);
            current = null;
            return send(res, 200, {});
          }
          if (stall.spent) console.warn(`  ${batch.id}: no frame after its layout again, and this shard's ${FRAME_RESTARTS} app restarts for that are spent`);
          const unframedSpent = unframedSplits >= UNFRAMED_SPLITS;
          const step = vitroStep(batch, r, { unframedSpent });
          // How many times each island's mount changed width on this draw (the parity extension's count, #1840). A screen
          // drawn once more (a blank capture, an island missed, islands not gone still) logs it on each draw, and a card
          // whose island ran a width loop (#1721) on either draw fails: the redraw's result is kept whatever it shows, so
          // a loop on the first draw alone would otherwise pass.
          const counts = mountChanges(islandStates);
          if (batch.redrawn) console.log(`  ${batch.id}: drawn once more, ${mountChangesNote(counts)}`);
          const sections = batchSections(batch.cases.map((c) => byId.get(c)), batch.onlyWidth);
          for (const line of statisticsLogs(batch.id, sections, r.dump?.charts)) console.log(line);
          for (const [id, why] of Object.entries(widthLoopFailures({ batch, step, r, counts, sections }))) {
            if (failures[id]) continue;
            failures[id] = { why, batch: batch.id, log: '' };
            console.warn(`::error title=Vitro device parity::${id}: ${why}`);
          }
          const redraw = (why) => {
            batch.blank = false;
            batch.textsLate = false;
            batch.redrawn = why;
            queue.unshift(batch);
            console.warn(`  ${redrawNote(r.batch, why, r, counts)}`);
            if (why === 'empty') {
              emptied[r.batch] = { cases: batch.cases, again: true };
              console.warn(`::warning title=Vitro device parity::${emptiedNote(r.batch, emptied[r.batch])}`);
            }
            current = null;
            return send(res, 200, {});
          };
          if (emptied[batch.id] && r.ready && r.dump?.slots?.length) emptied[batch.id].again = false;
          if (step === 'blank' || step === 'texts' || step === 'count') return redraw(step);
          if (step === 'missing-strategy-text') {
            const why = "Home Assistant's panel still has a blank heading or button after a redraw";
            for (const id of batch.cases) failures[id] = { why, batch: batch.id, log: '' };
            current = null;
            return send(res, 200, {});
          }
          if (step === 'untexted') {
            const why = `HA's page went on without its texts on two draws (${r.batch}), so its cards may show an empty or a raw one`;
            Object.assign(unsettled, unsettledEntries(batch.cases.map((id) => byId.get(id)), batch.id, why));
            console.warn(`::warning title=Vitro device parity::${batch.id}: ${why}: ${batch.cases.length} card(s) not judged (${batch.cases.join(', ')})`);
            current = null;
            return send(res, 200, {});
          }
          if (step === 'overflow') {
            try {
              await splitAgain(batch, 'overflow');
            } catch (e) {
              for (const id of batch.cases) failures[id] = { why: `its screen ran past the canvas, and the redraw couldn't be set up (${e.message})`, batch: batch.id, log: '' };
            }
            current = null;
            return send(res, 200, {});
          }
          if (r.ready && r.framed === false && batch.cases.length > 1 && unframedSpent) {
            console.warn(`  ${batch.id}: unframed with ${batch.cases.length} cards, and this shard's ${UNFRAMED_SPLITS} redraws for that are spent: its cards stay unsettled`);
          }
          if (step === 'unframed') {
            unframedSplits++;
            // Vitro's window handed the screen no frame after its last layout (DeviceParityRun's `framed`): every crop
            // below the card that changed would be off. Drawn again in halves until that card is alone; the screens
            // without it capture as usual, and a lone card that still stops the frames is reported unsettled.
            try {
              await splitAgain(batch, 'unframed');
            } catch (e) {
              for (const id of batch.cases) failures[id] = { why: `Vitro drew no frame after its layout, and the redraw couldn't be set up (${e.message})`, batch: batch.id, log: '' };
            }
            current = null;
            return send(res, 200, {});
          }
          if (step === 'frontend') {
            // One card sent the whole view to HA's frontend: split the screen until that card is alone, and draw the
            // rest natively. Its own screen is kept and reported as drawn by HA's frontend on the device.
            try {
              // The log read can take most of a minute on a slow emulator: not a stuck screen for the watchdog (this
              // screen is never recorded as drawn, so its time isn't kept).
              currentStart = Date.now();
              const { named } = await frontendCulprits(batch);
              const root = batch.root || batch.id;
              if (named.length || frontendBisects.take(root)) {
                await splitAgain(batch, 'frontend', named);
              } else {
                // No card named and this screen's halvings spent: the part's cards are reported unsettled, not judged,
                // instead of halving on until the shard's time limit ends the whole run.
                const why = `Vitro hands its screen to HA's frontend, its log named no card, and ${root}'s halvings to find the card are spent (${frontendBisects.describe(root)})`;
                Object.assign(unsettled, unsettledEntries(batch.cases.map((id) => byId.get(id)), batch.id, why));
                console.warn(`::warning title=Vitro device parity::${batch.id}: ${why}: ${batch.cases.length} card(s) unsettled (${batch.cases.join(', ')})`);
              }
            } catch (e) {
              for (const id of batch.cases) failures[id] = { why: `HA's frontend draws one of its cards, and the redraw couldn't be set up (${e.message})`, batch: batch.id, log: '' };
            }
            current = null;
            return send(res, 200, {});
          }
          if (step === 'empty' || step === 'islands' || step === 'unsettled') return redraw(step);
          if (!batch.redrawn && reuse?.wantsAnother(batch.id)) return redraw('reuse');
          batchManifestPath(out, batch.id);
          writeFileSync(join(dir, 'batch.json'), JSON.stringify({
            ...batchManifest(batch, batch.cases.map((id) => byId.get(id)), { adb: adbRecord(batch) }),
          }, null, 1));
          reuse?.settle(batch.id, batchManifest(batch, batch.cases.map((id) => byId.get(id)), { adb: adbRecord(batch) }));
          if (adbRecord(batch)) adbScreens[batch.id] = adbRecord(batch);
          // What each island's page last said of itself (its card, its icons: lib/../parity-extension's islandReport), and
          // how old that report was at the capture (`age`, ms, as /island/states says it): a page that stopped reporting
          // long before tells nothing of what the capture shows (#1721).
          if (islandStates.size) {
            const now = Date.now();
            // eslint-disable-next-line security/detect-non-literal-fs-filename -- the run's own output dir, not user input
            writeFileSync(join(dir, 'islands.json'), JSON.stringify(Object.fromEntries([...islandStates].map(([k, v]) => [k, { ...v, age: now - v.at }])), null, 1));
          }
          done[r.batch] = Date.now() - currentStart;
          if (r.dump && r.dump.native === false) frontend[batch.cases[0]] = batch.id;
          guard.kept(batch.id, { frontend: r.dump?.native === false });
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
  /** adb back after a drop, with the reverse ports and the clock a dropped connection loses (lib/adbdrop.mjs). */
  const recoverAdb = () => reconnect({
    adb, withTimeout, warn: (m) => console.warn(`  ${m}`),
    after: async () => { await reverse(); await setClock(nowEpoch); },
  });
  adbWatch.start(() => withTimeout(adb('get-state'), 5000), 3000);

  // Each app start's log, read and cleared when it ends (the clock is set back to the fake's instant before every
  // screen, so timestamps can't tell one start's lines from another's): what a crash or a hang left, its stack
  // included, can't scroll out of a ring buffer filled by later screens. HWUI's warnings (OpenGLRenderer) and Vitro's
  // own say when a window lost its surface and when Vitro asked for a new one (#1318).
  const LAUNCH_LOG = 'logcat -d -b main,system,crash -v time VitroDeviceParity:V VitroDeviceParity.Vitro:V GeckoConsole:V Gecko:W ' +
    'Glassworks.Vitro:W OpenGLRenderer:W AndroidRuntime:V TestRunner:V libc:V DEBUG:V ActivityManager:I lowmemorykiller:V lmkd:V ' +
    // Vitro's camera players (#2880): its feed's fallbacks, and what Media3 and Android's codecs say when a stream
    // loads, fails or never draws. Warnings only from the codecs, which are chatty at info.
    'VitroCamera:V ExoPlayerImpl:V ExoPlayerImplInternal:V MediaCodecRenderer:V MediaCodecVideoRenderer:V ' +
    'MediaCodecUtil:W HlsPlaylistTracker:V DefaultHttpDataSource:V MediaCodec:W CCodec:W *:S';
  /** The lines of a launch's log that say why a screen died: the crash, a native fault, a kill, the app's own errors. */
  const CRASH_LINE = /FATAL|AndroidRuntime|\b(libc|DEBUG|lowmemorykiller|lmkd)\b|ActivityManager.*(died|[Kk]ill|crash|ANR|not responding)|Exception|VitroDeviceParity/;
  const launchLogs = [];
  await shell('logcat -b all -c').catch(() => {});
  const t0 = Date.now();
  let launches = 0;
  const launch = async () => {
    if (launches > mine.length * 3 + 10) throw new Error('too many restarts: the app keeps dying outside any screen');
    launches++;
    // A fresh app start: a fresh window, so a run of screens with no frame starts over.
    frameStall.newStart(frameState);
    const launchStart = Date.now();
    await shell(`am force-stop ${PKG}`).catch(() => {});
    const child = spawn(ADB, adbArgs(['shell', 'am', 'instrument', '-w', '-r', '-e', 'control', `http://127.0.0.1:${controlPort}`, '-e', 'class', TEST, RUNNER]), { stdio: ['ignore', 'pipe', 'pipe'] });
    instrument = child;
    hang.saw(`app start ${launches}`);
    let log = '';
    // adb's own stderr apart too: its lines are what can say the connection dropped, and a chunk of the test's stdout
    // with no newline before one would hide its prefix in [log].
    let adbErr = '';
    child.stdout.on('data', (d) => { log += d; });
    child.stderr.on('data', (d) => { log += d; adbErr += d; });
    // A screen that takes longer than twice its budget is stopped: the instrumentation ends, and the batch is retried.
    let stopped = false;
    const watchdog = setInterval(() => {
      // Each engine has the screen's budget (`--timeout`) inside the app; past both plus a minute, it's stuck.
      // Stopped and still running a minute later: the device doesn't answer, so the instrumentation never ends.
      // A transition screen waits twice on each side: its states before, then after the change.
      const budget = (current?.transition ? 2 : 1) * 2 * timeoutMs;
      if (stopped && Date.now() - currentStart > budget + 120000) { try { child.kill('SIGKILL'); } catch {} }
      if (current && !stopped && Date.now() - currentStart > budget + 60000) {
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
    instrument = null;
    hang.saw(`app start ${launches}, ended`);
    if (hung) {
      hung = false;
      await hang.during('starting the emulator again after a hang', async () => {
        await restartEmulator();
        heap.rebooted();
        await prepare();
        await reverse();
        await setClock(nowEpoch);
      });
    }
    // The adb drops while the screen drew, read before anything below restarts adbd (prepare's `adb root` is a drop
    // of its own): what adb wrote to `am instrument`'s stderr counts too (its connection is adb's).
    adbWatch.note(adbErr);
    // And the connection checked now: an adb server or transport that went away ends `am instrument` at once, before
    // any other call or the poll could see it (the next call starts the server again, saying so on stderr).
    await adbWatch.idle();
    await adbWatch.check(() => withTimeout(adb('get-state'), 15000));
    // The current screen's draw's, or between screens this app start's: either way adb is recovered below.
    const screenDrops = adbWatch.since(current ? drawStart : launchStart);
    const crashed = /INSTRUMENTATION_RESULT: shortMsg=Process crashed|Process crashed|FAILURES!!!|INSTRUMENTATION_FAILED/.test(log);
    // This start's log, before a system restart below can lose it; then cleared for the next start.
    const launchLog = await withTimeout(shell(LAUNCH_LOG), 20000).catch(() => '');
    launchLogs.push(`--------- app start ${launches}${current ? ` (stopped in ${current.id})` : ''}\n${launchLog}`);
    await withTimeout(shell('logcat -b all -c'), 15000).catch(() => {});
    return { code, log, stopped, screenDrops, crashed, launchLog };
  };
  // A rejected /plan took no screen. Restore the ports and clock a framework restart can lose.
  const restart = async () => {
    console.warn(`device parity: ${heap.problem}. Restarting Android's framework once more.`);
    await prepare();
    await reverse();
    await setClock(nowEpoch);
  };
  let heapFailure;
  try {
    while (queue.length || current || waiting) {
      const { code, log, stopped, screenDrops, crashed, launchLog } = await heap.run(launch, restart);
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
      if (screenDrops.length) {
        // The app start ended while adb's connection dropped: the drop, not the card. The screen it was drawing is drawn
        // again as it is (no split, no crash counted) once adb is back, at most MAX_ADB_REDRAWS times, or fails past
        // that; between screens adb is recovered all the same (lib/adbdrop.mjs, settleDrops). What the app and
        // `am instrument` said is kept next to the screen anyway, in case the app crashed too.
        const b = current;
        current = null;
        if (b) {
          const dir = join(out, b.id);
          mkdirSync(dir, { recursive: true });
          const n = (b.adbRedraws || 0) + 1;
          writeFileSync(join(dir, `adb-logcat-${n}.txt`), launchLog);
          writeFileSync(join(dir, `adb-instrument-${n}.txt`), log);
        }
        await settleDrops({ batch: b, drops: screenDrops, queue, failures, adbScreens, recover: recoverAdb, warn: (m) => console.warn(`  ${m}`) });
      } else if (current) {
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
    }
  } catch (e) {
    // A bad heap is a shard setup failure. Never record the queued cards as failures of their own.
    if (heap.problem) {
      heapFailure = e;
    } else {
      // The emulator is gone for good: every card not drawn yet is one the run couldn't draw, said as such.
      console.error(`device parity: ${e.message}`);
      for (const b of [current, waiting, ...queue].filter(Boolean)) for (const id of b.cases) failures[id] = { why: `the emulator was lost (${e.message})`, batch: b.id, log: '' };
      current = null;
      waiting = null;
      queue.length = 0;
    }
  } finally {
    hang.stop();
    clearInterval(pin);
    adbWatch.stop();
    for (const cleanup of [() => adb('reverse', '--remove', `tcp:${controlPort}`), () => adb('reverse', '--remove', `tcp:${fakePort}`),
      () => shell(`am force-stop ${PKG}`), () => shell('wm size reset'), () => shell('wm density reset')]) {
      await withTimeout(cleanup(), 15000).catch(() => {});
    }
    server.close();
    // Whatever fake ReleaseFakes owns now, one a switch under way just started included (#2927 review); the kill stays as
    // the last resort.
    await withTimeout(fakes ? fakes.stop() : fake.stop(), 30000).catch(() => {});
    try { fake.child.kill(); } catch {}
  }
  // What the app, Gecko and the page logged, app start by app start, with what Android said about a crash (the
  // stack, a native fault, a kill): the first place to look when a screen isn't ready or a card fails.
  try {
    writeFileSync(join(out, `logcat-${si}-of-${sn}.txt`), launchLogs.join('\n').split('\n').slice(-20000).join('\n'));
  } catch (e) { console.warn(`  logcat: ${e.message}`); }
  // Before the summary: a refused canvas or an empty planned screen fails its cards by name, as any card failure does.
  const casesOf = Object.fromEntries([...views].map(([id, b]) => [id, b.cases || []]));
  Object.assign(failures, guard.failures(casesOf, failures));
  const summary = {
    canvas: CANVAS, widths: WIDTHS.map((w) => w.css), shard: args.shard, screens: Object.keys(done).length, launches, ms: Date.now() - t0,
    skipped, failures, frontend, unsettled, screenMs: done,
    ...(heapFailure ? { heapError: heapFailure.message } : {}),
    ...(Object.keys(configHolds).length ? { configHolds } : {}),
    ...(panelRebuilds.length ? { panelRebuilds } : {}),
    ...(Object.keys(emptied).length ? { emptied: Object.entries(emptied).map(([id, e]) => emptiedNote(id, e, true)) } : {}),
    // The screens drawn again because adb's connection dropped while they drew (#1691), and any that never drew without.
    ...(Object.keys(adbScreens).length ? { adb: adbScreens } : {}),
    ...(webCacheDir ? { webCache: { mode: webCacheMode, ...webCacheStats } } : {}),
    // A run of selected cases (--cases, --cases-file): how many of the corpus's it drew. Never a run that shows an
    // issue fixed (report_issues.py).
    ...(want ? { partial: { cases: cases.length, corpus: corpusSize } } : {}),
  };
  finishRunFiles(out, si, sn, summary);
  if (webCacheStats.hits || reuse?.releases.size) reuse?.finish(webCacheStats.hits);
  if (heapFailure) throw heapFailure;
  const adbRedrawn = Object.keys(adbScreens).length;
  console.log(`device parity: ${summary.screens} screens in ${Math.round(summary.ms / 1000)} s, ${launches} app start(s), ${Object.keys(failures).length} card(s) failed on their own${adbRedrawn ? `, ${adbRedrawn} screen(s) drawn again after an adb drop` : ''}; ${out}`);
  // A broken strategy config hold (lib/confighold.mjs): the summary above is written, and the run fails.
  const broken = brokenHoldFailure(configHolds);
  if (broken) {
    console.error(`::error title=Vitro device parity::${broken}`);
    process.exit(1);
  }
  // A screen drawn at a size the emulator refused, or a planned screen captured empty (#2747): named, and the run fails.
  if (guard.failed) {
    for (const line of guard.errors()) console.error(line);
    process.exit(1);
  }
}

main().catch((e) => { console.error(e.stack || e); process.exit(1); });
