// The headless Chromium the harness's tools use (capture.mjs, island-check.mjs, island-probe.mjs): CHROME=<path> if
// set, else Playwright's own Chromium, else the installed Google Chrome. One choice, so every tool runs wherever the
// capture does.
//
// The reference capture (capture.mjs) launches it with launchForCapture and checks it with checkCaptureEnv: a panel
// draws HA's page in GeckoView on Android, and a host's Chromium has to draw it the same way where the host differs
// (#1869). Differences found on Linux (METIS's WSL Chromium, 2026-12-10):
//   - Scrollbars. Android's are overlays and take no room; so are a Mac's. Linux Chromium's are classic ones, and
//     reserves 10 px for an element with `scrollbar-gutter: stable` (HA's More Info `.content`), even headless with
//     Playwright's --hide-scrollbars: the dialog's content and its history chart came out 10 px narrower. Chromium's
//     FluentOverlayScrollbar feature makes them overlays there (OverlayScrollbar alone doesn't, as of Chromium 141).
//   - A CJK font. Android has Noto Sans CJK; Ubuntu's minimal images have none. zrender (ECharts) takes a label's
//     line height from the width of "国", which without one is the fallback's 7.2 px at 12 px instead of 12, so HA's
//     charts placed their axis names as if the labels were a third shorter.
//   - "⸱" (U+2E31), Mushroom's joiner ("Sunny ⸱ 14.2 °C"). HA's Roboto web font lacks it; a panel's GeckoView
//     draws Android's Roboto glyph, at the text's weight. A Linux host has no font with it and drew a missing-glyph box
//     (#2907). u2e31_fallback.py builds the fallback: a subset of AOSP Roboto (U+2E31 only), named Noto so HA's font
//     stack picks it by weight, not the Noto font family.
//   - Hebrew. A panel draws it in Android's Noto Sans Hebrew, and GeckoView's normal line with Hebrew in it is that
//     font's box. A Linux host drew it in DejaVu Sans, its generic sans, a shorter line (#3086). u2e31_fallback.py
//     installs Android 10's Noto Sans Hebrew, which capture environment 5 gives HA's Roboto (lib/panel-fonts.mjs).
//   - Thai. Without Noto Sans Thai, the host drew boxes for names (#3144). Check both weights before loading the page.
// The check measures all five in the launched browser and the capture stops if any is off, rather than write wrong
// references.
//
// Touches: launches a browser with a throwaway profile; nothing else.
import { chromium } from 'playwright-core';
import { DEFAULT_CAPTURE_ENV } from './args.mjs';

/**
 * The flags a reference capture adds: overlay scrollbars, as a panel's (#1869). Chromium keeps only the last
 * `--enable-features`, so this one also names what playwright-core's own launch enables (its chromiumSwitches.js:
 * CDPScreenshotNewSurface, unless PLAYWRIGHT_LEGACY_SCREENSHOT is set), or the capture would quietly lose it.
 * test/capture-env.test.mjs reads Playwright's switches to hold the two together.
 */
export function captureArgs(env = process.env) {
  const features = [...(env.PLAYWRIGHT_LEGACY_SCREENSHOT ? [] : ['CDPScreenshotNewSurface']), 'FluentOverlayScrollbar'];
  return [`--enable-features=${features.join(',')}`];
}

export async function launch({ args = [] } = {}) {
  if (process.env.CHROME) return chromium.launch({ headless: true, executablePath: process.env.CHROME, args });
  try {
    return await chromium.launch({ headless: true, args });
  } catch {
    return chromium.launch({ headless: true, channel: 'chrome', args });
  }
}

// Linux Chromium rounds Roboto advances to whole CSS pixels by default. Hinting is a process
// option, so the HA capture and the island worker both select it before launching (#2640).
export function fontArgs(captureEnv) {
  return captureEnv >= 4 ? ['--font-render-hinting=none'] : [];
}

export function launchForCapture(captureEnv) {
  return launch({ args: [...captureArgs(), ...fontArgs(captureEnv)] });
}

export function newCaptureContext(browser, options) {
  // GeckoView reports a light OS preference even when HA's selectedTheme is dark (#3289).
  // The target picker's active row uses this media query independently of the HA theme.
  return browser.newContext({ ...options, colorScheme: 'light', serviceWorkers: 'block' });
}

export async function openCaptureDocument(page, url, fake) {
  const options = { waitUntil: 'load', timeout: 45000 };
  const response = await page.goto(url, options);
  if (!fake) return;
  // Playwright returns null for fragment-only navigation. The document still owns its old module map.
  if (!response) await page.reload(options);
  if (await page.evaluate(() => !!navigator.serviceWorker?.controller)) {
    throw new Error('A service worker controls the HA reference document');
  }
}

/**
 * What decides whether the browser [page] belongs to draws as a panel: the room a `scrollbar-gutter: stable` box
 * gives its scrollbar (CSS px), the advance of "国" at 12 px in the generic sans (zrender's line height), and the
 * advance of "⸱" (U+2E31) at 12 px in "Noto" at weights 400, 500 and 700, next to a missing glyph's
 * (U+0378, unassigned) in the same font, and the advance of "ל" (lamed) in "Noto Sans Hebrew"
 * and "ก" in "Noto Sans Thai" at 100 px, weights 400 and 700.
 */
export async function measureCaptureEnv(page) {
  return page.evaluate(() => {
    const box = document.createElement('div');
    box.style.cssText = 'position:absolute;left:0;top:0;width:200px;height:100px;overflow:auto;'
      + 'scrollbar-gutter:stable;scrollbar-width:thin';
    box.appendChild(document.createElement('div')).style.height = '50px';
    document.body.appendChild(box);
    const gutter = box.offsetWidth - box.clientWidth;
    box.remove();
    const ctx = document.createElement('canvas').getContext('2d');
    ctx.font = '12px sans-serif';
    const cjkAdvance = ctx.measureText('国').width;
    const joiner = {};
    for (const weight of [400, 500, 700]) {
      ctx.font = `${weight} 12px Noto`;
      joiner[weight] = { advance: ctx.measureText('\u2E31').width, missing: ctx.measureText('\u0378').width };
    }
    const hebrew = {};
    const thai = {};
    for (const weight of [400, 700]) {
      ctx.font = `${weight} 100px "Noto Sans Hebrew"`;
      hebrew[weight] = ctx.measureText('\u05DC').width;
      ctx.font = `${weight} 100px "Noto Sans Thai"`;
      thai[weight] = ctx.measureText('ก').width;
    }
    return { gutter, cjkAdvance, joiner, hebrew, thai };
  });
}

// "⸱" (U+2E31) in AOSP Roboto 2.138, the panel's: its advance in units of 2048 per weight (Regular, Medium, Bold),
// the faces u2e31_fallback.py cuts. At 12 px that's 2.285, 2.760 and 3.193 px; the check allows 0.02.
const JOINER_WEIGHTS = [400, 500, 700];
const JOINER_UNITS = { 400: 390, 500: 471, 700: 545 };

// "ל" (lamed) in Android 10's Noto Sans Hebrew 1.04, Regular and Bold: 1085 and 1171 units of 2048, so 52.98 and
// 57.18 px at 100 px. DejaVu Sans, the host's generic sans, is 56.84 and 60.50; the check allows half a pixel.
const HEBREW_UNITS = { 400: 1085, 700: 1171 };
// "ก" in Android 10's Noto Sans Thai 1.04, Regular and Bold, also in units of 2048.
const THAI_UNITS = { 400: 1264, 700: 1335 };

/**
 * Why a browser measured as [env] (measureCaptureEnv) on [platform] would capture references unlike a panel's; empty
 * if it won't. "国" is 12 px in Noto Sans CJK (Linux) and 12.25 in a Mac's PingFang: within half a pixel of 12.
 */
export function captureEnvProblems(env, platform = process.platform, captureEnv = DEFAULT_CAPTURE_ENV) {
  const problems = [];
  if (!(env.gutter === 0)) {
    // A Mac's scrollbars are overlays unless the system says to show them always; FluentOverlayScrollbar is a Linux
    // and Windows feature.
    const fix = platform === 'darwin'
      ? 'Set System Settings > Appearance > Show scroll bars to "Automatically" or "When scrolling"'
      : "Use a Chromium with the FluentOverlayScrollbar feature (Playwright's does; CHROME= may point at one without it)";
    problems.push(`its scrollbars take ${env.gutter} px (a panel's take none): HA's More Info content would come out `
      + `${env.gutter} px narrower. ${fix}`);
  }
  if (!(Math.abs(env.cjkAdvance - 12) <= 0.5)) {
    problems.push(`"国" is ${Number(env.cjkAdvance).toFixed(2)} px wide at 12 px, not 12: no CJK font, so ECharts `
      + 'would lay out its labels unlike a panel. Install one (Ubuntu: sudo apt-get install fonts-noto-cjk)');
  }
  const joiner = JOINER_WEIGHTS.map((weight) => env.joiner?.[weight]);
  const expected = JOINER_WEIGHTS.map((weight) => (JOINER_UNITS[weight] / 2048) * 12);
  if (!joiner.every((w, i) => Number.isFinite(w?.advance) && Math.abs(w.advance - expected[i]) <= 0.02)) {
    const px = (v) => Number(v).toFixed(2);
    const [r, m, b] = joiner.map((w) => px(w?.advance));
    problems.push(`"⸱" (U+2E31) at 12 px in "Noto" is ${r} px at 400, ${m} at 500 and ${b} at 700, not `
      + `${expected.map(px).join(', ').replace(/, (?=[^,]*$)/, ' and ')} (AOSP Roboto's `
      + `${JOINER_WEIGHTS.map((w) => JOINER_UNITS[w]).join(', ').replace(/, (?=[^,]*$)/, ' and ')} units of 2048; `
      + `a missing glyph is ${px(joiner[0]?.missing)}): no fallback picked by weight, so Mushroom's `
      + '"Sunny ⸱ 14.2 °C" would draw a box, or the wrong weight\'s dot, where a panel draws Android Roboto\'s '
      + '(#2907). Build it with tools/vitro-parity/u2e31_fallback.py (a subset of AOSP Roboto, U+2E31 only, '
      + 'named Noto so HA\'s font stack picks it by weight; not the Noto font family) and set FONTCONFIG_FILE to '
      + 'the fonts.conf it writes');
  }
  // Only revision 5 and later install the Android Hebrew and Thai faces on the page.
  if (captureEnv < 5) return problems;
  function checkFaces(measured, units, glyph, family, reason) {
    const weights = Object.keys(units);
    const advances = weights.map((w) => measured?.[w]);
    const wanted = weights.map((w) => (units[w] / 2048) * 100);
    if (advances.every((v, i) => Number.isFinite(v) && Math.abs(v - wanted[i]) <= 0.5)) return;
    const px = (v) => Number(v).toFixed(2);
    problems.push(`"${glyph}" at 100 px in "${family}" is ${px(advances[0])} px at 400 and ${px(advances[1])} at 700, not `
      + `${px(wanted[0])} and ${px(wanted[1])} (Android 10's ${family}). ${reason} Install it with `
      + 'tools/vitro-parity/u2e31_fallback.py and set FONTCONFIG_FILE to the fonts.conf it writes');
  }
  checkFaces(env.hebrew, HEBREW_UNITS, 'ל', 'Noto Sans Hebrew', 'The host may draw Hebrew on shorter lines (#3086).');
  checkFaces(env.thai, THAI_UNITS, 'ก', 'Noto Sans Thai', 'The host may draw boxes for Thai names (#3144).');
  return problems;
}

/** Throws, naming each problem, unless [browser] draws as a panel does (captureEnvProblems). */
export async function checkCaptureEnv(browser, captureEnv) {
  const page = await browser.newPage();
  try {
    const problems = captureEnvProblems(await measureCaptureEnv(page), process.platform, captureEnv);
    if (problems.length) {
      throw new Error(`this browser can't capture references as a panel draws them (#1869):\n  - ${problems.join('\n  - ')}`);
    }
  } finally {
    await page.close();
  }
}
