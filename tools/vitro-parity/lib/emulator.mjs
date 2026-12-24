// The device parity run's emulator setup (device.mjs's `prepare`): adbd as root, the app heap, the time zone,
// animations and automatic time off, Android's full-screen notice confirmed, its error dialogs hidden, the screen's size and density. Run at the start and again after Android
// restarts its system.
//
// Touches: only what the `adb` and `shell` it's given touch. device.mjs gives it the one emulator ANDROID_SERIAL names
// (it refuses a real device before this runs); the tests give it a fake.
import { isAdbDrop, reconnect } from './adbdrop.mjs';

/** Android's app heap when neither `dalvik.vm.heap*` property is set: what an AVD made without a heap size gets. */
export const DEFAULT_HEAP_MB = 16;

// The Shelly Wall Display XL's normal app growth limit. The S1's RAM alone doesn't tell us its Java heap.
const MIN_HEAP_MB = 256;

/** Every app process reports its own limit before drawing. In #2014 getprop and memoryClass said 576 MB
 * while Runtime.maxMemory() was 16 MB. Only the latter tells us what the running zygote gave this process. */
export class ShardHeap {
  framework = 'as booted';
  problem = null;
  #canRetry = true;

  rebooted() {
    this.#canRetry = true;
    this.framework = 'as booted';
  }

  check(value) {
    const mb = Number(value);
    if (!Number.isSafeInteger(mb) || mb <= 0) {
      this.problem = 'No valid Runtime.maxMemory() from the test app. Rebuild the androidTest APK.';
      this.#canRetry = false;
    } else {
      const suffix = this.#canRetry ? '' : ' (no further framework restart)';
      this.problem = mb < MIN_HEAP_MB ? `Runtime.maxMemory() is ${mb} MB, need at least ${MIN_HEAP_MB} MB${suffix}` : null;
    }
    return this.problem;
  }

  /** The control server's GET /plan. A rejected process never gets the dashboard or a batch. */
  plan(url, dashboard, warn = console.warn) {
    const mb = url.searchParams.get('heapMb');
    const problem = this.check(mb);
    if (problem) return { status: 409, body: problem };
    console.log(`device parity: Runtime.maxMemory() verified at ${mb} MB`);
    if (Number(mb) < 512) warn(`device parity: app heap ${mb} MB is below 512 MB. Large screens may run out of memory.`);
    return { status: 200, body: dashboard };
  }

  /** Only a launch that passed the heap check can reach the screen crash and split logic. */
  async run(launch, restart) {
    let result;
    do {
      result = await launch();
    } while (await this.recover(restart));
    return result;
  }

  /** Called after instrumentation exits. Only one extra framework restart per emulator boot. */
  async recover(restart) {
    if (!this.problem) return false;
    if (!this.#canRetry) throw new Error(this.problem);
    this.#canRetry = false;
    this.framework = 'retry';
    await restart();
    this.problem = null;
    return true;
  }
}

/**
 * The app heap from `dalvik.vm.heapgrowthlimit` and `dalvik.vm.heapsize` (what `getprop` prints, `512m` or `1g`): the
 * growth limit when set (what an app without largeHeap gets), else the heap size, else Android's default, [assumed].
 */
export function heapOf(growthLimit, heapSize) {
  const heap = (growthLimit || '').trim() || (heapSize || '').trim();
  const mb = parseInt(heap, 10) * (/g$/i.test(heap) ? 1024 : 1);
  if (!heap || !Number.isFinite(mb)) return { heap: `${DEFAULT_HEAP_MB}m`, mb: DEFAULT_HEAP_MB, assumed: true };
  return { heap, mb, assumed: false };
}

/** The display's own size from `wm size` (`Physical size: 1620x8100`, then an `Override size` line once set), or null. */
export function physicalSizeOf(wmSize) {
  const m = /Physical size:\s*(\d+)x(\d+)/.exec(wmSize || '');
  return m ? `${m[1]}x${m[2]}` : null;
}

/** The active display size from `wm size`: `Override size` if present, else `Physical size`, or null. */
export function activeSizeOf(wmSize) {
  const ov = /Override size:\s*(\d+)x(\d+)/.exec(wmSize || '');
  if (ov) return `${ov[1]}x${ov[2]}`;
  return physicalSizeOf(wmSize);
}

/**
 * Switches the emulator display size via `wm size` and confirms the change by reading `wm size` back.
 * Only advances the returned `sizePx` once confirmed; if `wm size` silently drops, keeps [currentSizePx] so a later
 * batch retries rather than drawing at the wrong viewport size (#2122).
 */
export async function switchViewportSize({
  shell,
  currentSizePx,
  wantSizePx,
  sleep = (ms) => new Promise((r) => setTimeout(r, ms)),
  retries = 3,
  log = () => {},
}) {
  if (wantSizePx === currentSizePx) return { ok: true, sizePx: currentSizePx, switched: false, actual: currentSizePx };
  let actual = null;
  for (let attempt = 1; attempt <= retries; attempt++) {
    await shell(`wm size ${wantSizePx}`);
    actual = activeSizeOf(await shell('wm size').catch(() => ''));
    if (actual === wantSizePx) {
      log(`  viewport: switched wm size to ${wantSizePx}`);
      return { ok: true, sizePx: wantSizePx, switched: true, actual };
    }
    if (attempt < retries) await sleep(200);
  }
  return { ok: false, sizePx: currentSizePx, switched: false, actual };
}

/**
 * The warning for an emulator whose display isn't the canvas ([sizePx], CSS size times density), or null when it is
 * (or `wm size` printed no physical size). `wm size` lays the page out at the canvas either way, but the app's window
 * and its screenshots follow the display: an AVD at the S1's 1440x3600 captures 1620x7200, so a screen whose cards
 * run past 7200 is drawn again in halves where CI's 1620x8100 display draws it whole. The cards are the same; their neighbors and screens aren't, so a local run's list of differences can't be
 * set against CI's screen by screen (docs/research/vitro-device-parity.md, "Chart labels on GeckoView's accelerated canvas").
 */
export function displayWarning(physical, sizePx) {
  if (!physical || physical === sizePx) return null;
  return `device parity: the emulator's display is ${physical}, not the canvas's ${sizePx}: its screenshots stop short of the canvas, and screens that run past them are drawn again in halves, unlike CI's. Start it as CI does: emulator -avd <avd> -skin ${sizePx} …`;
}

/**
 * adbd as root: an emulator boots it as the shell user, and so does every reboot. Fails (through [fail]) on an image
 * whose adbd can't be root (a Play Store image), which can't set the clock.
 */
export async function rootAdbd({ adb, shell, sleep, fail, withTimeout }) {
  await adb('root').catch(() => {});
  await withTimeout(adb('wait-for-device'), 120000);
  await sleep(1500);
  const whoami = (await shell('id -u')).trim();
  if (whoami !== '0') fail('adbd could not restart as root: an image without root (Play Store images) cannot set the clock');
}

/** A dropped transport can hide the outcome of stop or start. Both are safe to repeat once. */
async function frameworkCommand({ adb, shell, withTimeout, warn }, command) {
  const run = () => withTimeout(shell(command), 30000);
  try {
    await run();
  } catch (e) {
    if (!isAdbDrop([e.stderr, e.message].join('\n'))) throw e;
    warn(`device parity: adb dropped during ${command}, reconnecting`);
    if (!await reconnect({ adb, withTimeout, warn })) throw e;
    await run();
  }
}

/**
 * The emulator's setup. [state] carries the shard's framework restart and any retry across calls.
 * [env]: `adb(...args)` and `shell(cmd)` (resolve to stdout), `waitOrReboot()` (until the
 * system answers, rebooting the emulator if it doesn't), `waitForDevice()`, `sleep(ms)`, `log`, `warn`, `fail(msg)`
 * (doesn't return), and the frame's `tz`, `sizePx` and `dpi`.
 */
export async function prepareEmulator(env, state) {
  const { adb, shell, waitOrReboot, sleep, log, warn } = env;
  await env.waitForDevice();
  if (await waitOrReboot()) state.rebooted();
  // After the boot: a reboot starts adbd as the shell user again.
  await rootAdbd(env);
  // The emulator sets the app heap (`dalvik.vm.heapsize`, from the AVD's vm.heapSize) during boot, and a zygote
  // that started before it gives every app the 16 MB default: CI's shards got 576 MB or 16 MB from one config, and
  // at 16 MB a screen's screenshot runs the test app out of memory. Android's framework is started again once, so
  // zygote reads the heap the emulator set. A process still reporting too little heap gets one more restart.
  if (state.framework === 'retry' || (state.framework === 'as booted' && (await shell('getprop dalvik.vm.heapsize')).trim())) {
    // An image whose build sets a growth limit below that heap (the `google_apis` images: 48 MB) gives the test app,
    // which asks for no large heap, the growth limit: a screen of 40 cards and its dump outgrew 48 MB. CI's `default`
    // image sets none, so the app gets the whole heap; here too, from the restart below (RAM only: a reboot undoes it).
    const growth = heapOf(await shell('getprop dalvik.vm.heapgrowthlimit'), '');
    const size = heapOf('', await shell('getprop dalvik.vm.heapsize'));
    if (!growth.assumed && growth.mb < size.mb) {
      await frameworkCommand(env, `setprop dalvik.vm.heapgrowthlimit ${size.heap}`);
      log(`device parity: the image's app heap growth limit ${growth.heap} -> ${size.heap}, as CI's image has it`);
    }
    for (const cmd of ['setprop sys.boot_completed 0', 'stop', 'start']) await frameworkCommand(env, cmd);
    await sleep(5000);
    if (await waitOrReboot()) state.rebooted();
    // waitOrReboot's fallback reboots the emulator when the system doesn't come back, and a reboot starts adbd as
    // the shell user: root again, as after the first boot (a no-op when adbd still runs as root).
    await rootAdbd(env);
    state.framework = 'restarted';
    log(`device parity: Android's framework started again for the app heap (${(await shell('getprop dalvik.vm.heapsize')).trim()})`);
  }
  // The app's Java heap: an AVD made without a heap size gets 16 MB, which a screen's screenshot alone outgrows,
  // and every screen then risks an OutOfMemoryError that reads as a crash. Said, so a run on one can be told apart.
  log(`device parity: ${(await shell('getprop').catch(() => '')).split('\n').filter((l) => /dalvik\.vm\.heap/.test(l)).map((l) => l.trim()).join(' ') || 'no dalvik.vm.heap* properties'}`);
  const heap = heapOf(await shell('getprop dalvik.vm.heapgrowthlimit'), await shell('getprop dalvik.vm.heapsize'));
  if (heap.mb < 128) {
    const what = heap.assumed ? `not set (neither dalvik.vm.heapgrowthlimit nor dalvik.vm.heapsize): Android's default, ${heap.heap}` : heap.heap;
    warn(`device parity: the emulator's app heap is ${what}: screens will run out of memory (give the AVD vm.heapSize=512)`);
  }
  const deviceTz = (await shell('getprop persist.sys.timezone')).trim();
  if (env.tz && deviceTz !== env.tz) {
    await shell(`setprop persist.sys.timezone ${env.tz}`);
    log(`device parity: time zone ${deviceTz || '(none)'} -> ${env.tz} (start the emulator with -timezone ${env.tz} to skip this)`);
  }
  for (const cmd of [
    // ParityActivity hides the bars (immersive sticky), and on an emulator that never confirmed it Android draws its
    // "Viewing full screen" notice over the top of the first screens, on both sides (ImmersiveModeConfirmation, which
    // reads this setting and shows nothing once it's `confirmed`). Before the first screen, so no capture shows it.
    'settings put secure immersive_mode_confirmations confirmed',
    // No ANR or crash dialog over the screens. A slow boot can leave System UI past its BOOT_COMPLETED broadcast's time
    // (CI shard 2 of run 46908809976: "ANR in com.android.systemui", 68% kernel CPU), and Android then draws "System UI
    // isn't responding" over the whole display: every capture of the screen it sits on is black with that box on it, and
    // the 14 cards of that screen (about 100 card widths) read as drawn by neither side. With the dialogs hidden, Android
    // doesn't draw one (the wm commands below change the configuration, which is when it reads this setting again).
    'settings put global hide_error_dialogs 1',
    'settings put global window_animation_scale 0', 'settings put global transition_animation_scale 0',
    'settings put global animator_duration_scale 0', 'settings put global auto_time 0', 'settings put global auto_time_zone 0',
    'settings put system font_scale 1.0', 'settings put global stay_on_while_plugged_in 7',
    `wm size ${env.sizePx}`, `wm density ${env.dpi}`, 'input keyevent KEYCODE_WAKEUP', 'wm dismiss-keyguard',
  ]) await shell(cmd).catch((e) => warn(`  ${cmd}: ${e.message}`));
  const display = displayWarning(physicalSizeOf(await shell('wm size').catch(() => '')), env.sizePx);
  if (display) warn(display);
}
